package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.core.social.SocialPolicyStore.WorldContact;
import com.huhutalk.core.social.WorldEventDecision.Outlet;
import com.huhutalk.core.social.WorldFactData.KnownFact;
import com.huhutalk.core.social.WorldFactData.Kind;
import com.huhutalk.core.social.WorldFactData.Knowledge;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class WorldEventDecisionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final Scope maid = new Scope(UUID.randomUUID(), "maid");
    private final Scope otherWitness = new Scope(maid.owner(), "other");
    private final WorldEventDecision decisions = new WorldEventDecision();
    private final Set<Outlet> choices = Set.of(Outlet.SILENT, Outlet.PRIVATE, Outlet.VOICE);

    @Test
    public void oneDecisionAcrossWitnessesAndAfterWorldReload() throws Exception {
        Path world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        enable(store);
        var fact = absence();
        var modelCalls = new AtomicInteger();
        var deliveries = new AtomicInteger();
        var response = new CompletableFuture<SocialModel.Reply>();
        SocialModel model = (instruction, input) -> {
            assertTrue(input.contains("DURATION_ONLY"));
            assertTrue(input.contains("24000"));
            assertFalse(input.contains("dimension"));
            modelCalls.incrementAndGet();
            return response;
        };
        WorldEventDecision.Delivery deliver = (id, outlet, body) -> {
            assertEquals(Outlet.VOICE, outlet);
            assertNull(body);
            deliveries.incrementAndGet();
            return true;
        };
        assertTrue(consider(store, maid, fact, model, deliver, 0));
        assertTrue(decisions.busy(maid.owner()));
        assertFalse(consider(store, otherWitness, fact, model, deliver, 0));
        response.complete(new SocialModel.Reply(Status.SUCCEEDED, "{\"outlet\":\"VOICE\"}", "response", new Usage(17)));
        assertFalse(decisions.busy(maid.owner()));
        var reopened = new SocialPolicyStore(world);
        var receipt = reopened.worldEventReceipt(maid.owner(), fact.id()).orElseThrow();
        assertEquals(Status.SUCCEEDED, receipt.status());
        assertEquals(new Usage(17), receipt.usage());
        assertEquals("fixture/model", receipt.lifeResult().reason());
        assertEquals(receipt.id(), receipt.lifeResult().deliveredId());
        assertEquals(1, reopened.usedToday(400_000));
        assertFalse(consider(reopened, otherWitness, absence(), model, deliver, 1000));
        assertFalse(consider(reopened, otherWitness, fact, model, deliver, 400_000));
        assertEquals(1, modelCalls.get());
        assertEquals(1, deliveries.get());
    }

    @Test
    public void silenceAndUnavailableChoicesHaveNoDeliveryAndUseBudget() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        enable(store);
        store.setWorld(store.world().withDailyLimit(2));
        var silent = absence();
        var invalid = absence();
        WorldEventDecision.Delivery neverDeliver = (id, outlet, body) -> {
            throw new AssertionError("Unexpected delivery: " + outlet);
        };
        assertTrue(consider(store, maid, silent, model("SILENT"), neverDeliver, 0));
        assertEquals("silent", store.worldEventReceipt(maid.owner(), silent.id()).orElseThrow().result());
        assertTrue(consider(store, maid, invalid, model("VIDEO"), neverDeliver, 400_000));
        var failed = store.worldEventReceipt(maid.owner(), invalid.id()).orElseThrow();
        assertEquals(Status.FAILED, failed.status());
        assertEquals("invalid_decision", failed.result());
        assertEquals(new Usage(11), failed.usage());
        assertFalse(consider(store, maid, absence(), model("VOICE"), neverDeliver, 800_000));
        assertEquals(2, store.usedToday(800_000));
    }

    @Test
    public void optInsAndPrivateChatAreIndependentAndPersistent() throws Exception {
        var world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        assertFalse(store.allowsWorldContact(maid, WorldContact.GREETING));
        assertFalse(store.allowsWorldContact(maid, WorldContact.VOICE));
        enable(store);
        store.setMaidRestrictions(maid, store.maidRestrictions(maid).withBlocked(Channel.PRIVATE_CHAT, true));
        var reopened = new SocialPolicyStore(world);
        assertFalse(reopened.allowsWorldContact(maid, WorldContact.GREETING));
        assertTrue(reopened.allowsWorldContact(maid, WorldContact.VOICE));
        assertFalse(reopened.allowsWorldContact(maid, WorldContact.VIDEO));
        reopened.setOwnerRestrictions(maid.owner(), reopened.ownerRestrictions(maid.owner())
                .withWorldContact(WorldContact.GREETING, false));
        assertFalse(reopened.allowsWorldContact(maid, WorldContact.VOICE));
    }

    @Test
    public void onlyPrivateCanHaveExactlyOneTextBody() {
        assertEquals(new WorldEventDecision.Choice(Outlet.PRIVATE, "Hello"),
                WorldEventDecision.parse("{\"outlet\":\"PRIVATE\",\"body\":\" Hello \"}", choices));
        assertNull(WorldEventDecision.parse("{\"outlet\":\"PRIVATE\",\"body\":123}", choices));
        assertNull(WorldEventDecision.parse("{\"outlet\":\"VOICE\",\"body\":\"Hello\"}", choices));
        assertNull(WorldEventDecision.parse("[{\"outlet\":\"VOICE\"},{\"outlet\":\"PRIVATE\"}]", choices));
    }

    private boolean consider(SocialPolicyStore store, Scope scope, KnownFact fact, SocialModel model,
                             WorldEventDecision.Delivery delivery, long now) throws Exception {
        return decisions.consider(store, scope, fact, choices, "en_us", "fixture", "model", model, Runnable::run,
                () -> now, delivery);
    }

    private void enable(SocialPolicyStore store) throws Exception {
        store.setOwnerRestrictions(maid.owner(), store.ownerRestrictions(maid.owner())
                .withWorldContact(WorldContact.GREETING, true).withWorldContact(WorldContact.VOICE, true));
    }

    private static KnownFact absence() {
        return new KnownFact(UUID.randomUUID(), Kind.LONG_ABSENCE, Knowledge.DURATION_ONLY, 24_000, null);
    }

    private static SocialModel model(String outlet) {
        return (instruction, input) -> CompletableFuture.completedFuture(
                new SocialModel.Reply(Status.SUCCEEDED, "{\"outlet\":\"" + outlet + "\"}", "response", new Usage(11)));
    }
}
