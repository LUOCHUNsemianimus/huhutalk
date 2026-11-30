package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidStorageTasks.Target;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class MaidCareerPolicyTest {
    private static final Target CHEST = new Target("minecraft:overworld", 10, 64, 5);
    private static final String WHEAT = "minecraft:wheat";
    private static final String PASTURE = "touhou_little_maid:feed";
    private static final String FARM = "touhou_little_maid:farm";
    private final Scope scope = new Scope(UUID.randomUUID(), "wine-fox");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void careerSurvivesOffShiftReloadAndTransferWithoutCountingGaps() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        work(store, 0, 2, PASTURE, true);
        work(store, 200, 2, PASTURE, true);
        work(store, 400, 2, PASTURE, false);
        store.flush();
        var reopened = new MaidLifeStore(world);
        work(reopened, 60_000, 7, PASTURE, true);
        work(reopened, 60_200, 7, PASTURE, true);
        reopened.forget(scope.maidId());
        work(reopened, 60_400, 7, PASTURE, true);
        work(reopened, 60_600, 8, FARM, true);
        for (int i = 1; i <= 3; i++) work(reopened, 60_600 + 200 * i, 8, FARM, true);
        var career = reopened.profile(scope.owner(), scope.maidId(), 61_200, 200).orElseThrow().career();
        assertEquals(FARM, career.current().taskId());
        assertEquals(600, career.current().observedTicks());
        assertEquals(1, career.previous().size());
        var pasture = career.previous().getFirst();
        assertEquals(PASTURE, pasture.taskId());
        assertEquals(Long.valueOf(2), pasture.firstDay());
        assertEquals(Long.valueOf(7), pasture.lastDay());
        assertEquals(400, pasture.observedTicks());
        assertEquals(FARM, reopened.pending(scope).orElseThrow().work().taskId());
        reopened.flush();
        assertEquals(career, new MaidLifeStore(world).profile(scope.owner(), scope.maidId(), 61_200, 200)
                .orElseThrow().career());
    }

    @Test public void storageSilenceSurvivesRestartAndPermissionTighteningDoesNotDeliver() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        var decision = new MaidLifeDecision(policy);
        block(store, 500);
        var todo = store.storageTodos(scope, 500).getFirst();
        var sent = new AtomicInteger();
        var reply = new CompletableFuture<SocialModel.Reply>();
        decide(decision, store, todo, 1, reply, sent);
        reply.complete(new SocialModel.Reply(Status.SUCCEEDED, "{\"outlet\":\"silent\"}", "ok", null));
        assertEquals(todo, store.storageTodos(scope, 500).getFirst());
        assertEquals(1, policy.usedToday(Stage.STORAGE_NOTICE, 1));
        assertFalse(decision.storageReady(scope, todo.id(), 2));

        var reopened = new MaidLifeStore(world);
        var recoveredPolicy = new SocialPolicyStore(world);
        var recoveredDecision = new MaidLifeDecision(recoveredPolicy);
        assertTrue(reopened.storageTodos(scope, 500).isEmpty());
        block(reopened, 1_000);
        assertEquals(todo.id(), reopened.storageTodos(scope, 1_000).getFirst().id());
        assertTrue(reopened.storageTodos(new Scope(UUID.randomUUID(), scope.maidId()), 1_000).isEmpty());
        long retry = 1 + SocialPolicyStore.RETRY_DELAY;
        recoveredPolicy.setOwnerRestrictions(scope.owner(), new Restrictions(false, true));
        assertFalse(recoveredDecision.storageReady(scope, todo.id(), retry));
        recoveredPolicy.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT);
        var inFlight = new CompletableFuture<SocialModel.Reply>();
        decide(recoveredDecision, reopened, todo, retry, inFlight, sent);
        recoveredPolicy.setMaidRestrictions(scope, new Restrictions(false, true));
        inFlight.complete(new SocialModel.Reply(Status.SUCCEEDED,
                "{\"outlet\":\"private\",\"body\":\"Please check the chest.\"}", "ok", null));
        assertEquals(0, sent.get());
        assertEquals(todo, reopened.storageTodos(scope, 1_000).getFirst());
        assertEquals(2, recoveredPolicy.usedToday(Stage.STORAGE_NOTICE, retry));
        recoveredPolicy.setMaidRestrictions(scope, Restrictions.INHERIT);
        assertFalse(recoveredDecision.storageReady(scope, todo.id(), retry * 2));
    }

    @Test public void storageAcknowledgementAndVerifiedRecoveryAreIndependent() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        block(store, 100);
        var todo = store.storageTodos(scope, 100).getFirst();
        store.acknowledgeStorage(scope, todo);
        var reopened = new MaidLifeStore(world);
        block(reopened, 200);
        assertTrue(reopened.storageTodos(scope, 200).isEmpty());
        reopened.observeStorage(scope, CHEST, Map.of(WHEAT, new Transfer(2, 3)), 300);
        assertTrue(reopened.storageTodos(scope, 300).isEmpty());
        reopened.observeStorage(scope, CHEST, Map.of(WHEAT, new Transfer(3, 0)), 400);
        block(reopened, 500);
        assertNotEquals(todo.id(), reopened.storageTodos(scope, 500).getFirst().id());
    }

    private void work(MaidLifeStore store, long tick, long day, String task, boolean scheduled) {
        store.observe(scope.owner(), scope.maidId(), tick,
                new Sample(false, null, false, task, scheduled, false, false),
                200, true, null, day, null, new Preferences(1, 0), true);
    }

    private void block(MaidLifeStore store, long tick) throws Exception {
        store.observeStorage(scope, CHEST, Map.of(WHEAT, new Transfer(0, 5)), tick);
    }

    private void decide(MaidLifeDecision service, MaidLifeStore store, MaidStorageTasks.Todo todo, long now,
                        CompletableFuture<SocialModel.Reply> reply, AtomicInteger sent) throws Exception {
        service.considerStorage(store, scope, todo, "character", "English", (instruction, input) -> reply,
                Runnable::run, () -> true, () -> now, () -> true, (id, message) -> {
                    sent.incrementAndGet();
                    return new MaidLifeDecision.Delivery(id, "private");
                });
    }
}
