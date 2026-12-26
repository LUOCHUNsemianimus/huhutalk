package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.core.social.SocialPolicyStore.UsageStatus;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SocialPolicyTest {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long NOW = 12 * DAY;
    private static final String TEMPLATE = "A curious and caring maid who enjoys her owner's company. %owner%";
    private static final String FINGERPRINT = SocialPersona.fingerprint(TEMPLATE);
    private static final String ANSWER = """
            {"groupChatActivity":0.8,"contactInitiative":0.3,"lifeSharing":0.9,"playerCare":0.4,
             "adventureInclination":0.8,"homeInclination":0.3,"groupParticipation":0.9}
            """;
    private final Scope maid = new Scope(UUID.randomUUID(), "fixture-maid");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void releasedGroupOpeningCanRetryAfterReopenWithFreshOperation() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var group = UUID.randomUUID();
        var turn = UUID.randomUUID();
        var originalId = UUID.randomUUID();
        var retryId = UUID.randomUUID();
        var stage = Stage.GROUP_OPENING;
        long retryAt = NOW + DAY;

        var original = store.reserveGroupModel(maid, stage, group, turn, originalId, retryAt - 1).request();
        assertEquals(Admission.DUPLICATE, store.reserveGroupModel(maid, stage, group, turn, retryId, retryAt - 1).admission());
        assertTrue(store.releaseKnownUnsentGroupModel(original));
        assertEquals(0, store.usedToday(retryAt - 1));

        store = new SocialPolicyStore(world);
        var released = store.receipt(originalId).orElseThrow();
        assertEquals(SocialPolicyStore.DispatchState.RELEASED, released.dispatch().state());
        assertFalse(store.groupCoolingDown(maid, retryAt, 60_000));
        assertFalse(store.groupOpeningCoolingDown(retryAt, 60_000));
        assertEquals(Admission.DUPLICATE, store.reserveGroupModel(maid, stage, group, turn, originalId, retryAt).admission());
        store.setWorld(new WorldPolicy(Activity.OFF, 1));
        assertEquals(Admission.DISABLED, store.reserveGroupModel(maid, stage, group, turn, retryId, retryAt).admission());
        store.setWorld(new WorldPolicy(Activity.DAILY, 0));
        assertEquals(Admission.LIMIT, store.reserveGroupModel(maid, stage, group, turn, retryId, retryAt).admission());
        store.setWorld(new WorldPolicy(Activity.DAILY, 3));

        var retry = store.reserveGroupModel(maid, stage, group, turn, retryId, retryAt).request();
        assertEquals(original.reference(), retry.reference());
        assertEquals(original.day() + 1, retry.day());
        assertEquals(released, store.receipt(originalId).orElseThrow());
        assertFalse(store.groupCoolingDown(maid, retryAt, 60_000, retryId));
        assertTrue(store.groupOpeningCoolingDown(retryAt, 60_000));
        var otherOwner = new Scope(UUID.randomUUID(), maid.maidId());
        var other = store.reserveGroupModel(otherOwner, Stage.GROUP_AUTONOMOUS_REPLY, group, UUID.randomUUID(),
                UUID.randomUUID(), retryAt).request();
        assertTrue(store.groupCoolingDown(maid, retryAt, 60_000, retryId));
        assertEquals(2, store.usedToday(retryAt));

        assertTrue(store.beginGroupModelDispatch(retry, retryAt, "provider", "model"));
        assertFalse(store.releaseKnownUnsentGroupModel(retry));
        assertEquals(SocialPolicyStore.DispatchState.UNKNOWN, store.receipt(retryId).orElseThrow().dispatch().state());
        assertEquals(Admission.DUPLICATE, store.reserveGroupModel(maid, stage, group, turn, UUID.randomUUID(), retryAt).admission());
        store.observeGroupModelResponse(retry, 503, null);
        assertEquals(SocialPolicyStore.DispatchState.RESPONDED, store.receipt(retryId).orElseThrow().dispatch().state());
        assertEquals(Admission.DUPLICATE, store.reserveGroupModel(maid, stage, group, turn, UUID.randomUUID(), retryAt).admission());
        assertTrue(store.releaseKnownUnsentGroupModel(other));
        assertTrue(store.groupCoolingDown(maid, retryAt, 60_000));
        assertTrue(store.groupOpeningCoolingDown(retryAt, 60_000));
        assertEquals(1, store.usedToday(retryAt));
    }

    @Test public void hierarchyPersistsAndNeverGrantsOverrideAcrossOwnersOrWorlds() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        assertEquals(WorldPolicy.DEFAULT, policy.world());
        assertEquals(64, policy.world().dailyLimit());
        policy.setWorld(new WorldPolicy(Activity.DAILY, 0));
        assertEquals(Admission.LIMIT, new SocialPolicyStore(world).reservePersona(maid, FINGERPRINT, NOW).admission());
        policy.setWorld(new WorldPolicy(Activity.DAILY, 3));
        policy.setOwnerRestrictions(maid.owner(), new Restrictions(false, true));
        policy.setMaidRestrictions(maid, Restrictions.INHERIT);
        assertTrue(policy.effective(maid).social());
        assertFalse(policy.effective(maid).privateChat());
        assertEquals(Admission.DISABLED, policy.reserveOuting(maid, UUID.randomUUID(), NOW).admission());

        policy.setMaidRestrictions(maid, new Restrictions(true, false));
        var restarted = new SocialPolicyStore(world);
        assertFalse(restarted.effective(maid).social());
        assertEquals(Admission.DISABLED, restarted.reservePersona(maid, FINGERPRINT, NOW).admission());
        assertTrue(restarted.effective(new Scope(UUID.randomUUID(), maid.maidId())).privateChat());
        restarted.setWorld(new WorldPolicy(Activity.OFF, 3));
        assertFalse(restarted.effective(new Scope(UUID.randomUUID(), maid.maidId())).social());
        assertTrue(new SocialPolicyStore(temporary.newFolder().toPath()).effective(maid).social());
    }

    @Test public void legacyWorldBudgetRemainsFinite() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_social/policy.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"schema":1,"world":{"activity":"ACTIVE","dailyLimit":0,"blockSpacePost":true},
                 "restrictions":{},"requests":{},"personas":{},"lastOuting":{},"outings":{},
                 "day":12,"used":2}
                """);
        var store = new SocialPolicyStore(world);
        assertEquals(0, store.world().dailyLimit());
        assertTrue(store.world().blockSpacePost());
        assertFalse(store.world().unlimited());
        assertFalse(store.world().budgetPaused());
        assertEquals(2, store.usedToday(NOW));
        assertEquals(Admission.LIMIT, store.reservePersona(maid, FINGERPRINT, NOW).admission());
    }

    @Test public void worldBudgetModesPreserveReservationsAndDailyCount() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        UUID group = UUID.randomUUID();
        store.setWorld(store.world().withBudget(0, false, false));
        assertEquals(Admission.LIMIT, store.reserveGroup(maid, Stage.GROUP_OPENING, group,
                UUID.randomUUID(), NOW).admission());

        store.setWorld(store.world().withBudget(13, false, false));
        SocialPolicyStore.Request last = null;
        for (int i = 0; i < 13; i++) {
            var reserved = store.reserveGroup(maid, Stage.GROUP_OPENING, group, UUID.randomUUID(), NOW);
            assertEquals(Admission.RESERVED, reserved.admission());
            last = reserved.request();
        }
        assertFalse(store.hasBudgetForNewRequest(NOW));
        assertTrue(store.canDeliverRequest(last, NOW));
        store.setWorld(store.world().withBudget(12, false, false));
        assertFalse(store.canDeliverRequest(last, NOW));

        store.setWorld(store.world().withBudget(12, true, false));
        assertTrue(store.canDeliverRequest(last, NOW));
        assertEquals(Admission.RESERVED, store.reserveGroup(maid, Stage.GROUP_OPENING, group,
                UUID.randomUUID(), NOW).admission());
        store.setWorld(store.world().withBudget(12, true, true).withFriendlyResources(false));
        assertFalse(store.canDeliverRequest(last, NOW));
        assertFalse(store.hasBudgetForNewRequest(NOW));
        assertTrue(store.settle(last.id(), Status.SUCCEEDED, "sent", null, null));
        var explicit = store.reserveGroup(maid, Stage.GROUP_PLAYER, group, UUID.randomUUID(), NOW);
        assertEquals(Admission.RESERVED, explicit.admission());
        assertTrue(store.canDeliverRequest(explicit.request(), NOW));
        store.setWorld(store.world().withActivity(Activity.OFF));
        assertFalse(store.canDeliverRequest(explicit.request(), NOW));
        store.setWorld(store.world().withActivity(Activity.DAILY));

        var reopened = new SocialPolicyStore(world);
        assertEquals(store.world(), reopened.world());
        assertTrue(reopened.world().budgetPaused());
        assertTrue(reopened.world().unlimited());
        assertEquals(12, reopened.world().dailyLimit());
        assertEquals(14, reopened.usedToday(NOW));
        assertFalse(reopened.hasBudgetForNewRequest(NOW + DAY));
        reopened.setWorld(reopened.world().withBudget(12, true, false));
        assertTrue(reopened.hasBudgetForNewRequest(NOW));
        reopened.setWorld(reopened.world().withBudget(12, false, false));
        assertFalse(reopened.hasBudgetForNewRequest(NOW));
        assertEquals(Admission.RESERVED, reopened.reserveGroup(maid, Stage.GROUP_OPENING, group,
                UUID.randomUUID(), NOW + DAY).admission());
        assertEquals(1, reopened.usedToday(NOW + DAY));
    }

    @Test public void concurrentStagesShareOneDailyLimitAndInterruptionKeepsTheCharge() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.ACTIVE, 1));
        var episode = UUID.randomUUID();
        var start = new CountDownLatch(1);
        var threads = Executors.newFixedThreadPool(2);
        try {
            var persona = threads.submit(() -> {
                start.await();
                return policy.reservePersona(maid, FINGERPRINT, NOW);
            });
            var outing = threads.submit(() -> {
                start.await();
                return policy.reserveOuting(maid, episode, NOW);
            });
            start.countDown();
            var winner = persona.get().request() != null ? persona.get() : outing.get();
            var loser = winner.request().stage() == Stage.PERSONA ? outing.get() : persona.get();
            assertEquals(Admission.RESERVED, winner.admission());
            assertEquals(Admission.LIMIT, loser.admission());

            var restored = new SocialPolicyStore(world);
            assertEquals(1, restored.usedToday(NOW));
            var recovered = restored.receipt(winner.request().id()).orElseThrow();
            assertEquals(Status.UNKNOWN, recovered.status());
            assertEquals(UsageStatus.UNKNOWN, recovered.usageStatus());
            assertEquals("interrupted", recovered.result());
            assertFalse(restored.settle(recovered.id(), Status.FAILED, "late", null, null));
            assertEquals(1, restored.usedToday(NOW - DAY));
            assertEquals(0, restored.usedToday(NOW + DAY));
        } finally {
            threads.shutdown();
        }
    }

    @Test public void failedResponsesKeepReceiptsAndRetryOnlyAfterBackoff() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 2));
        var initial = policy.reservePersona(maid, FINGERPRINT, NOW).request();
        assertFalse(policy.settle(initial.id(), Status.FAILED, "invalid_persona", new Usage(123), null));
        var receipt = new SocialPolicyStore(world).receipt(initial.id()).orElseThrow();
        assertEquals(123, receipt.usage().totalTokens());
        assertEquals(UsageStatus.REPORTED, receipt.usageStatus());
        assertEquals(Status.FAILED, receipt.status());
        assertEquals(Admission.COOLDOWN, policy.reservePersona(maid, FINGERPRINT,
                NOW + SocialPolicyStore.RETRY_DELAY - 1).admission());

        long retryAt = NOW + SocialPolicyStore.RETRY_DELAY;
        var retry = policy.reservePersona(maid, FINGERPRINT, retryAt).request();
        assertNotEquals(initial.id(), retry.id());
        policy.setWorld(new WorldPolicy(Activity.OFF, 2));
        assertFalse(policy.settle(retry.id(), Status.SUCCEEDED, "response", null, SocialPersona.parse(ANSWER)));
        assertEquals("disabled", policy.receipt(retry.id()).orElseThrow().result());
        assertEquals(2, policy.usedToday(retryAt));
        assertTrue(policy.persona(maid, FINGERPRINT).isEmpty());
    }

    @Test public void outingCooldownAppliesPerMaidAndEpisodeDedupSurvivesMidnight() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 5));
        var id = UUID.randomUUID();
        var otherId = UUID.randomUUID();
        var first = policy.reserveOuting(maid, id, NOW + DAY - 1).request();
        assertTrue(policy.settle(first.id(), Status.SUCCEEDED, "response", null, null));
        var restored = new SocialPolicyStore(world);
        assertEquals(Admission.DUPLICATE, restored.reserveOuting(maid, id, NOW + DAY).admission());
        assertEquals(Admission.COOLDOWN, restored.reserveOuting(maid, otherId, NOW + DAY).admission());
        var otherMaid = new Scope(maid.owner(), "another-maid");
        assertEquals(Admission.RESERVED, restored.reserveOuting(otherMaid, otherId, NOW + DAY).admission());
    }

    @Test public void productionOrchestratorSendsOnlySettingOnceAndCachesByFingerprintAndOwner() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 6));
        var service = new SocialPersonaService(policy);
        var calls = new AtomicInteger();
        var response = new CompletableFuture<Reply>();
        SocialModel model = (instruction, input) -> {
            assertTrue(instruction.contains("Return only a JSON object"));
            assertEquals(TEMPLATE, input);
            calls.incrementAndGet();
            return response;
        };
        service.consider(maid, TEMPLATE, NOW, () -> Optional.of(model), Runnable::run, () -> true, () -> true);
        service.consider(maid, TEMPLATE, NOW, () -> Optional.of(model), Runnable::run, () -> true, () -> true);
        assertEquals(1, calls.get());
        response.complete(new Reply(Status.SUCCEEDED, ANSWER, "response", new Usage(90)));
        var restarted = new SocialPolicyStore(world);
        new SocialPersonaService(restarted).consider(maid, TEMPLATE, NOW, () -> Optional.of(model),
                Runnable::run, () -> true, () -> true);
        assertEquals(1, calls.get());
        assertEquals(SocialPersona.parse(ANSWER), restarted.persona(maid, FINGERPRINT).orElseThrow());
        assertTrue(restarted.persona(new Scope(UUID.randomUUID(), maid.maidId()), FINGERPRINT).isEmpty());

        String newSetting = "An expressive traveler";
        new SocialPersonaService(restarted).consider(maid, newSetting, NOW,
                () -> Optional.of((instruction, input) -> {
                    assertEquals(newSetting, input);
                    calls.incrementAndGet();
                    return CompletableFuture.completedFuture(new Reply(Status.SUCCEEDED, ANSWER, "response", null));
                }), Runnable::run, () -> true, () -> false);
        assertEquals(2, calls.get());
        assertTrue(restarted.persona(maid, SocialPersona.fingerprint(newSetting)).isEmpty());
        assertEquals(2, restarted.usedToday(NOW));
    }

    @Test public void unavailableModelBacksOffWithoutSpendingAndInvalidPersonaIsRejected() throws Exception {
        var policy = new SocialPolicyStore(temporary.newFolder().toPath());
        policy.setWorld(new WorldPolicy(Activity.DAILY, 4));
        var service = new SocialPersonaService(policy);
        var checks = new AtomicInteger();
        for (long now : new long[]{NOW, NOW + 1, NOW + SocialPolicyStore.RETRY_DELAY}) {
            service.consider(maid, TEMPLATE, now, () -> {
                checks.incrementAndGet();
                return Optional.empty();
            }, Runnable::run, () -> true, () -> true);
        }
        assertEquals(2, checks.get());
        assertEquals(0, policy.usedToday(NOW));
        assertThrows(IllegalArgumentException.class, () -> SocialPersona.parse("{}"));
        assertThrows(IllegalArgumentException.class, () -> SocialPersona.parse(ANSWER.replace("0.8", "1.2")));
        assertThrows(IllegalArgumentException.class, () -> SocialPersona.parse(ANSWER.replace("0.8", "\"0.8\"")));
    }

    @Test public void persistenceFailureCannotAdmitASpend() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 1));
        var path = world.resolve("huhutalk_social/policy.json");
        Files.delete(path);
        Files.createDirectory(path);
        assertThrows(IOException.class, () -> policy.reservePersona(maid, FINGERPRINT, NOW));
        assertEquals(0, policy.usedToday(NOW));
        assertTrue(policy.personaDue(maid, FINGERPRINT, NOW));
    }
}
