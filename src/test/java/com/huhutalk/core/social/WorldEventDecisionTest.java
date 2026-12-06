package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
        assertNull(receipt.dispatch());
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

    @Test
    public void provenPreSendFailureAndPausedRecheckReleaseTheirReservations() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        enable(store);
        var invalid = absence();
        SocialModel.Tracked broken = (instruction, input, observer) -> {
            throw new IllegalArgumentException("invalid HTTP request");
        };
        assertTrue(consider(store, maid, invalid, broken, (id, outlet, body) -> false, 0));
        assertEquals(DispatchState.RELEASED, store.worldEventReceipt(maid.owner(), invalid.id())
                .orElseThrow().dispatch().state());
        assertEquals(0, store.usedToday(0));
        assertFalse(consider(store, maid, invalid, broken, (id, outlet, body) -> false, 400_000));

        var paused = absence();
        SocialModel.Tracked revoked = (instruction, input, observer) -> {
            try {
                store.setWorld(store.world().withBudget(1, false, true));
                assertFalse(observer.beforeSend("actual", "model"));
                return CompletableFuture.completedFuture(new SocialModel.Reply(Status.FAILED, null, "denied", null));
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
        };
        assertTrue(consider(store, maid, paused, revoked, (id, outlet, body) -> false, 400_000));
        assertEquals(DispatchState.RELEASED, store.worldEventReceipt(maid.owner(), paused.id())
                .orElseThrow().dispatch().state());
        assertEquals(0, store.usedToday(400_000));
        assertEquals(0L, store.usedToday(SocialPolicyStore.Stage.WORLD_EVENT, 400_000));
    }

    @Test
    public void attemptedRequestsKeepBudgetAndObservedResponseAcrossBusinessOutcomes() throws Exception {
        var world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        enable(store);
        store.setWorld(store.world().withDailyLimit(4));
        for (int scenario = 0; scenario < 4; scenario++) {
            int http = scenario == 0 ? 0 : scenario == 1 ? 503 : 200;
            String outlet = scenario == 2 ? "SILENT" : "VOICE";
            var fact = absence();
            SocialModel.Tracked tracked = (instruction, input, observer) -> {
                try {
                    assertTrue(observer.beforeSend("actual", "actual-model"));
                    if (http == 0) return CompletableFuture.failedFuture(new java.util.concurrent.TimeoutException());
                    observer.response(http, null);
                    if (http == 200) {
                        observer.response(http, new Usage(19));
                        observer.response(http, new Usage(99));
                        return model(outlet).request(instruction, input);
                    }
                    return CompletableFuture.completedFuture(new SocialModel.Reply(Status.FAILED, null, "http_503", null));
                } catch (java.io.IOException failure) {
                    throw new AssertionError(failure);
                }
            };
            long now = scenario * 400_000L;
            assertTrue(consider(store, maid, fact, tracked, (id, selected, body) -> false, now));
            var receipt = new SocialPolicyStore(world).worldEventReceipt(maid.owner(), fact.id()).orElseThrow();
            assertEquals(http == 0 ? DispatchState.UNKNOWN : DispatchState.RESPONDED, receipt.dispatch().state());
            assertEquals("actual", receipt.dispatch().provider());
            assertEquals("actual-model", receipt.dispatch().model());
            assertEquals(http == 0 ? null : Integer.valueOf(http), receipt.dispatch().httpStatus());
            assertEquals(http == 200 ? new Usage(19) : null, receipt.usage());
            assertEquals(switch (scenario) {
                case 0 -> "no_callback";
                case 1 -> "http_503";
                case 2 -> "silent";
                default -> "delivery_unavailable";
            }, receipt.result());
            assertEquals(scenario + 1, store.usedToday(now));
        }
    }

    @Test
    public void recoveryKeepsAttemptedRequestsAndLateReleaseCannotReduceNextDay() throws Exception {
        var world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        enable(store);
        var pending = absence();
        var attempted = absence();
        var before = store.reserveWorldEvent(maid, pending.id(), 0, null, true).request();
        var during = store.reserveWorldEvent(maid, attempted.id(), 400_000, null, true).request();
        assertTrue(store.beginWorldDispatch(during, 400_000, "actual", "model"));
        var reopened = new SocialPolicyStore(world);
        assertEquals(DispatchState.RELEASED, reopened.receipt(before.id()).orElseThrow().dispatch().state());
        assertEquals(Status.UNKNOWN, reopened.receipt(during.id()).orElseThrow().status());
        assertEquals(DispatchState.UNKNOWN, reopened.receipt(during.id()).orElseThrow().dispatch().state());
        assertEquals(1, reopened.usedToday(400_000));

        long tomorrow = java.time.Duration.ofDays(1).toMillis();
        // Continue on the original in-memory store to simulate a late completion across a day rollover.
        var next = store.reserveWorldEvent(maid, absence().id(), tomorrow, null, true).request();
        assertNotNull(next);
        assertFalse(store.beginWorldDispatch(before, tomorrow, "actual", "model"));
        assertFalse(store.settleLifeFacts(before, Status.FAILED, "stale_day", null, null));
        assertFalse(store.settleLifeFacts(before, Status.FAILED, "duplicate", null, null));
        assertEquals(1, store.usedToday(tomorrow));
    }

    @Test
    public void retiredWorldReceiptsCannotOverwriteTheReopenedSave() throws Exception {
        for (boolean arriveBeforeStop : new boolean[]{true, false}) {
            var world = temp.newFolder().toPath();
            var oldPolicy = new SocialPolicyStore(world);
            enable(oldPolicy);
            var currentPolicy = new AtomicReference<>(oldPolicy);
            var queue = new ArrayDeque<Runnable>();
            Executor server = task -> {
                if (currentPolicy.get() != oldPolicy) throw new RejectedExecutionException("Stopped server");
                queue.add(() -> {
                    if (currentPolicy.get() == oldPolicy) task.run();
                });
            };
            var observer = new AtomicReference<SocialModel.DispatchObserver>();
            var result = new CompletableFuture<SocialModel.Reply>();
            var fact = absence();
            assertTrue(new WorldEventDecision().consider(oldPolicy, maid, fact, choices, "en_us", "fixture", "model",
                    captureDispatch(observer, result), server, () -> 0, (id, outlet, body) -> {
                        fail("Retired world delivered a result");
                        return false;
                    }));
            if (arriveBeforeStop) finishDispatch(observer.get(), result);
            currentPolicy.set(null);
            var reopened = new SocialPolicyStore(world);
            currentPolicy.set(reopened);
            reopened.setWorld(reopened.world().withDailyLimit(9));
            var newRequest = reopened.reserveWorldEvent(maid, absence().id(), 400_000, null, true).request();
            assertNotNull(newRequest);
            var policyFile = world.resolve("huhutalk_social/policy.json");
            byte[] expected = Files.readAllBytes(policyFile);
            if (!arriveBeforeStop) finishDispatch(observer.get(), result);
            while (!queue.isEmpty()) queue.remove().run();
            assertArrayEquals(expected, Files.readAllBytes(policyFile));
            assertEquals(DispatchState.UNKNOWN,
                    oldPolicy.worldEventReceipt(maid.owner(), fact.id()).orElseThrow().dispatch().state());
            assertEquals(Status.RESERVED, oldPolicy.worldEventReceipt(maid.owner(), fact.id()).orElseThrow().status());
        }
    }

    @Test
    public void currentWorldRetainsHeadersAndUsageAfterBodyTimeout() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        enable(store);
        var fact = absence();
        var queue = new ArrayDeque<Runnable>();
        var observer = new AtomicReference<SocialModel.DispatchObserver>();
        var result = new CompletableFuture<SocialModel.Reply>();
        assertTrue(decisions.consider(store, maid, fact, choices, "en_us", "fixture", "model",
                captureDispatch(observer, result), queue::add, () -> 0, (id, outlet, body) -> false));
        observer.get().response(200, null);
        result.completeExceptionally(new java.util.concurrent.TimeoutException());
        assertEquals(DispatchState.UNKNOWN, store.worldEventReceipt(maid.owner(), fact.id()).orElseThrow().dispatch().state());
        while (!queue.isEmpty()) queue.remove().run();
        var timedOut = store.worldEventReceipt(maid.owner(), fact.id()).orElseThrow();
        assertEquals(DispatchState.RESPONDED, timedOut.dispatch().state());
        assertEquals(Integer.valueOf(200), timedOut.dispatch().httpStatus());
        assertEquals("no_callback", timedOut.result());
        observer.get().response(200, new Usage(19));
        observer.get().response(200, new Usage(99));
        while (!queue.isEmpty()) queue.remove().run();
        var late = store.worldEventReceipt(maid.owner(), fact.id()).orElseThrow();
        assertEquals(new Usage(19), late.usage());
        assertEquals("no_callback", late.result());
        assertEquals(1, store.usedToday(0));
    }

    private static SocialModel.Tracked captureDispatch(AtomicReference<SocialModel.DispatchObserver> captured,
                                                       CompletableFuture<SocialModel.Reply> result) {
        return (instruction, input, observer) -> {
            try {
                assertTrue(observer.beforeSend("actual", "model"));
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
            captured.set(observer);
            return result;
        };
    }

    private static void finishDispatch(SocialModel.DispatchObserver observer,
                                       CompletableFuture<SocialModel.Reply> result) throws Exception {
        observer.response(200, null);
        observer.response(200, new Usage(19));
        result.complete(new SocialModel.Reply(Status.SUCCEEDED, "{\"outlet\":\"VOICE\"}", "response", new Usage(19)));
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
