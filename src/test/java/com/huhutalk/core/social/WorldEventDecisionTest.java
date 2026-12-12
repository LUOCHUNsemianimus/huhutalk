package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.social.WorldEventDecision.Outlet;
import com.huhutalk.core.social.WorldFactData.*;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class WorldEventDecisionTest {
    @Rule public TemporaryFolder worlds = new TemporaryFolder();
    private static final long NOW = 10_000;
    private static final Set<Outlet> OUTLETS = Set.of(Outlet.SILENT, Outlet.PRIVATE, Outlet.VOICE, Outlet.VIDEO);

    @Test
    public void privateDeliveryFitsWireWithoutSplittingSupplementaryCharacter() {
        String emoji = new String(Character.toChars(0x1f642));
        String boundary = "a".repeat(278) + emoji;
        assertEquals(boundary, WorldEventDecision.privateBody(boundary));
        assertEquals(boundary, WorldEventDecision.privateBody(boundary + "z"));
        String prefix = "a".repeat(279);
        String oversized = prefix + emoji + "z";
        var choice = WorldEventDecision.parse(
                new Gson().toJson(new WorldEventDecision.Choice(Outlet.PRIVATE, oversized)), OUTLETS);
        assertEquals(oversized, choice.body());
        assertEquals(prefix, WorldEventDecision.privateBody(choice.body()));
        assertNull(WorldEventDecision.parse("{\"outlet\":\"VOICE\",\"body\":\"hello\"}", OUTLETS));
    }

    @Test
    public void separateOwnersRetainTheirOwnFactRouteAndUsageOnRevocation() throws Exception {
        var policy = new SocialPolicyStore(worlds.newFolder().toPath());
        policy.setWorld(new WorldPolicy(Activity.ACTIVE, 10));
        var first = new Scope(UUID.randomUUID(), "first");
        var second = new Scope(UUID.randomUUID(), "second");
        var facts = new WorldFactData();
        var firstMaid = UUID.randomUUID();
        var secondMaid = UUID.randomUUID();
        var dimension = new net.minecraft.resources.ResourceLocation("minecraft", "overworld");
        facts.recordIncident(first.owner(), Kind.DEATH, 0, dimension, net.minecraft.core.BlockPos.ZERO,
                new net.minecraft.resources.ResourceLocation("minecraft", "zombie"), () -> java.util.List.of(firstMaid));
        facts.recordIncident(second.owner(), Kind.DEATH, 0, dimension, net.minecraft.core.BlockPos.ZERO,
                new net.minecraft.resources.ResourceLocation("minecraft", "skeleton"), () -> java.util.List.of(secondMaid));
        var firstFact = facts.knownFacts(first.owner(), firstMaid, 1).get(0);
        var secondFact = facts.knownFacts(second.owner(), secondMaid, 1).get(0);
        assertTrue(facts.knownFacts(first.owner(), secondMaid, 1).isEmpty());
        for (var scope : Set.of(first, second)) {
            policy.setOwnerRestrictions(scope.owner(), policy.ownerRestrictions(scope.owner())
                    .withWorldContact(WorldContact.GREETING, true)
                    .withWorldContact(WorldContact.VIDEO, true));
        }
        var decisions = new WorldEventDecision();
        var ready = new AtomicBoolean();
        var firstModel = new Model("zombie");
        var secondModel = new Model("skeleton");
        var delivered = new AtomicInteger();
        WorldEventDecision.Delivery privateDelivery = (id, outlet, body) -> {
            assertEquals(policy.worldEventReceipt(first.owner(), firstFact.id()).orElseThrow().id(), id);
            assertEquals(Outlet.PRIVATE, outlet);
            assertEquals("a".repeat(280), body);
            delivered.incrementAndGet();
            return true;
        };
        assertFalse(decisions.consider(policy, first, firstFact, OUTLETS, "en_us", "fixture", "model",
                firstModel, Runnable::run, () -> NOW, ready::get, privateDelivery));
        ready.set(true);
        var offered = Set.of(Outlet.SILENT, Outlet.PRIVATE, Outlet.VIDEO);
        assertTrue(decisions.consider(policy, first, firstFact, offered, "en_us", "fixture", "model",
                firstModel, Runnable::run, () -> NOW, ready::get, privateDelivery));
        assertFalse(decisions.consider(policy, first, firstFact, offered, "en_us", "fixture", "model",
                firstModel, Runnable::run, () -> NOW, ready::get, privateDelivery));
        assertTrue(decisions.consider(policy, second, secondFact, offered, "en_us", "fixture", "model",
                secondModel, Runnable::run, () -> NOW, ready::get, (id, outlet, body) -> {
                    fail("Revoked invitation must not be routed");
                    return false;
                }));
        policy.setOwnerRestrictions(second.owner(), policy.ownerRestrictions(second.owner())
                .withWorldContact(WorldContact.VIDEO, false));
        secondModel.complete("{\"outlet\":\"VIDEO\"}");
        firstModel.complete("{\"outlet\":\"PRIVATE\",\"body\":\"" + "a".repeat(300) + "\"}");
        assertEquals(1, delivered.get());
        assertEquals(1, firstModel.calls);
        assertEquals(1, secondModel.calls);
        var revoked = policy.worldEventReceipt(second.owner(), secondFact.id()).orElseThrow();
        assertEquals("delivery_unavailable", revoked.result());
        assertEquals(new Usage(17), revoked.usage());
        assertEquals(2, policy.usedToday(NOW));
    }

    private static final class Model implements SocialModel.Tracked {
        private final String subject;
        private final CompletableFuture<SocialModel.Reply> reply = new CompletableFuture<>();
        private int calls;

        Model(String subject) {
            this.subject = subject;
        }

        @Override
        public CompletableFuture<SocialModel.Reply> request(String instruction, String input,
                                                           SocialModel.DispatchObserver observer) {
            calls++;
            assertTrue(input.contains(subject));
            assertFalse(input.contains("dimension"));
            try {
                assertTrue(observer.beforeSend("fixture", "model"));
                observer.response(200, new Usage(17));
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
            return reply;
        }

        void complete(String text) {
            reply.complete(new SocialModel.Reply(Status.SUCCEEDED, text, "response", new Usage(17)));
        }
    }
}
