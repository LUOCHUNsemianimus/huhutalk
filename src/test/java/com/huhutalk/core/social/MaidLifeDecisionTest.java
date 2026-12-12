package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeDecision.Options;
import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.MaidLifeFacts.Photo;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidLifeProfile.Source;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class MaidLifeDecisionTest {
    private static final Sample FAR = new Sample(false, null, false, null, false, false, false);
    private static final Sample NEAR = new Sample(false, null, false, null, false, false, true);
    private static final SocialPersona PERSONA = new SocialPersona(.1, .5, .3, .9, 0, .8, .5);
    private static final Options BOTH = new Options(true, true, false, false);
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void revokedOfferedOutletRejectsTrackedSendAndConsumesBatchOnce() throws Exception {
        var world = temporary.newFolder().toPath();
        var scope = new Scope(UUID.randomUUID(), "maid");
        var archive = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        var service = new MaidLifeDecision(policy);
        var batch = outputBatch(archive, scope);
        var calls = new AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> {
            calls.incrementAndGet();
            try {
                assertFalse(observer.beforeSend("provider", "model"));
            } catch (java.io.IOException failure) {
                return CompletableFuture.failedFuture(failure);
            }
            return CompletableFuture.completedFuture(reply("{\"outlet\":\"space\",\"body\":\"fixture\"}"));
        };
        for (int attempt = 0; attempt < 2; attempt++) {
            service.consider(archive, scope, batch, BOTH, "Character", PERSONA, "zh_cn",
                    () -> Optional.of(model), Runnable::run, () -> true, () -> 1,
                    decision -> decision.outlet() != MaidLifeDecision.Outlet.PRIVATE,
                    (id, decision) -> { throw new AssertionError("Unexpected delivery"); });
        }
        var receipt = policy.lifeFactsReceipt(scope, batch.id()).orElseThrow();
        assertEquals("not_dispatched", receipt.result());
        assertNull(receipt.lifeResult());
        assertTrue(new MaidLifeStore(world).pending(scope).isEmpty());
        assertEquals(1, calls.get());
        assertEquals(0, policy.usedToday(1));
    }

    @Test public void oneCallProducesEachOutletAndPersistsItsReceipt() throws Exception {
        for (String outlet : List.of("private", "space", "silent")) {
            var world = temporary.newFolder().toPath();
            var scope = new Scope(UUID.randomUUID(), "maid");
            var archive = new MaidLifeStore(world);
            var policy = new SocialPolicyStore(world);
            var service = new MaidLifeDecision(policy);
            var batch = outputBatch(archive, scope);
            var calls = new AtomicInteger();
            var delivered = new ArrayList<MaidLifeDecision.Decision>();
            UUID deliveryId = UUID.randomUUID();
            String body = "做完啦。--- 晚点再收拾。";
            String raw = outlet.equals("silent") ? "{\"outlet\":\"silent\"}"
                    : "{\"outlet\":\"%s\",\"body\":\"%s\"}".formatted(outlet, body);
            SocialModel model = (instruction, input) -> {
                calls.incrementAndGet();
                assertTrue(input.contains("verified_own_outputs"));
                assertTrue(input.contains("性格设定"));
                assertTrue(input.contains("personality"));
                assertTrue(input.contains("中文"));
                return CompletableFuture.completedFuture(reply(raw));
            };
            MaidLifeDecision.Deliver sender = (id, decision) -> {
                assertEquals(batch.id(), id);
                delivered.add(decision);
                return new MaidLifeDecision.Delivery(deliveryId, outlet);
            };
            service.consider(archive, scope, batch, BOTH, "性格设定", PERSONA, "中文", () -> Optional.of(model),
                    Runnable::run, () -> true, () -> 1, ignored -> true, sender);
            service.consider(archive, scope, batch, BOTH, "性格设定", PERSONA, "中文", () -> Optional.of(model),
                    Runnable::run, () -> true, () -> 1, ignored -> true, sender);

            var reopened = new SocialPolicyStore(world);
            var receipt = reopened.lifeFactsReceipt(scope, batch.id()).orElseThrow();
            assertEquals(Status.SUCCEEDED, receipt.status());
            assertEquals(1, reopened.usedToday(Stage.LIFE_FACTS, 1));
            assertEquals(1, calls.get());
            assertEquals(raw, receipt.lifeResult().modelResponse());
            assertTrue(new MaidLifeStore(world).pending(scope).isEmpty());
            if (outlet.equals("silent")) {
                assertTrue(delivered.isEmpty());
                assertNull(receipt.lifeResult().reason());
                assertNull(receipt.lifeResult().deliveredId());
            } else {
                assertEquals(1, delivered.size());
                assertEquals(body, delivered.get(0).body());
                assertEquals(body, receipt.lifeResult().body());
                assertEquals(deliveryId, receipt.lifeResult().deliveredId());
            }
        }
    }

    @Test public void queuedHttpEvidenceSurvivesInvalidatedDelivery() throws Exception {
        var world = temporary.newFolder().toPath();
        var scope = new Scope(UUID.randomUUID(), "maid");
        var archive = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        var service = new MaidLifeDecision(policy);
        var batch = outputBatch(archive, scope);
        var queue = new java.util.ArrayDeque<Runnable>();
        var current = new java.util.concurrent.atomic.AtomicBoolean(true);
        SocialModel.Tracked model = (instruction, input, observer) -> {
            try {
                assertTrue(observer.beforeSend("provider", "model"));
                observer.response(200, new SocialPolicyStore.Usage(15));
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
            return CompletableFuture.completedFuture(reply("{\"outlet\":\"private\",\"body\":\"fixture\"}"));
        };
        service.consider(archive, scope, batch, BOTH, "Character", PERSONA, "zh_cn",
                () -> Optional.of(model), queue::addLast, () -> true, () -> 1,
                decision -> current.get(),
                (id, decision) -> { throw new AssertionError("Stale delivery"); });
        current.set(false);
        assertEquals(2, queue.size());
        while (!queue.isEmpty()) queue.removeFirst().run();

        var receipt = new SocialPolicyStore(world).lifeFactsReceipt(scope, batch.id()).orElseThrow();
        assertEquals("eligibility_changed", receipt.result());
        assertEquals(Integer.valueOf(200), receipt.dispatch().httpStatus());
        assertEquals(new SocialPolicyStore.Usage(15), receipt.usage());
    }

    @Test public void mixedContextHasOnlyShareableFactsAndRevocationAfterDispatchPreventsDelivery() throws Exception {
        var world = temporary.newFolder().toPath();
        var scope = new Scope(UUID.randomUUID(), "maid");
        var archive = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        var service = new MaidLifeDecision(policy);
        observe(archive, scope, 200, NEAR, new Inventory(200, 0, 10, List.of()));
        record(archive, scope, Kind.OWNER_MESSAGE, "private-message-reference", 201);
        var photo = new Photo(Source.PRIVATE_CHAT, Audience.OWNER_ONLY, "private-image-reference", "a".repeat(64), 202);
        archive.record(scope.owner(), scope.maidId(), new Event(Kind.OWNER_IMAGE, Audience.OWNER_ONLY,
                photo.parentReference(), 202), List.of(), List.of(photo));
        recordOutput(archive, scope, 6_300);
        observe(archive, scope, 6_400, FAR, new Inventory(6_400, 1, 10, List.of(new ItemCount("minecraft:diamond", 9))));
        var batch = archive.pending(scope).orElseThrow();
        assertTrue(batch.reasons().containsAll(Set.of(Reason.VERIFIED_OUTPUT, Reason.STORAGE, Reason.RELATIONSHIP)));
        var pending = new CompletableFuture<SocialModel.Reply>();
        var attempted = new AtomicInteger();
        service.consider(archive, scope, batch, BOTH, "Character", PERSONA, "zh_cn",
                () -> Optional.of((instruction, input) -> {
                    attempted.incrementAndGet();
                    assertTrue(input.contains("minecraft:bread"));
                    for (String forbidden : List.of("private-message-reference", "private-image-reference",
                            photo.sha256(), "minecraft:diamond", "relationship_elapsed", "inventory_changes")) {
                        assertFalse(forbidden, input.contains(forbidden));
                    }
                    return pending;
                }), Runnable::run, () -> true, () -> 1, ignored -> true, (id, decision) -> {
                    throw new AssertionError("Revoked callback delivered a message");
                });
        policy.setOwnerRestrictions(scope.owner(), new SocialPolicyStore.Restrictions(false, true));
        pending.complete(reply("{\"outlet\":\"private\",\"body\":\"还留了一份给你。\"}"));
        assertEquals(1, attempted.get());
        var receipt = new SocialPolicyStore(world).lifeFactsReceipt(scope, batch.id()).orElseThrow();
        assertEquals(Status.FAILED, receipt.status());
        assertEquals("eligibility_changed", receipt.result());
        assertNull(receipt.lifeResult().deliveredId());
    }

    @Test public void disablingPrivateDuringDecisionDoesNotCancelTheSpacePost() throws Exception {
        var world = temporary.newFolder().toPath();
        var scope = new Scope(UUID.randomUUID(), "maid");
        var archive = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        var service = new MaidLifeDecision(policy);
        var batch = outputBatch(archive, scope);
        var pending = new CompletableFuture<SocialModel.Reply>();
        var delivered = new AtomicInteger();
        service.consider(archive, scope, batch, BOTH, "Character", PERSONA, "en_us",
                () -> Optional.of((instruction, input) -> pending), Runnable::run, () -> true, () -> 1,
                ignored -> true, (id, decision) -> {
                    delivered.incrementAndGet();
                    return new MaidLifeDecision.Delivery(id, "space_post");
                });
        policy.setOwnerRestrictions(scope.owner(), new SocialPolicyStore.Restrictions(false, true));
        pending.complete(reply("{\"outlet\":\"space\",\"body\":\"Finished the bread.\"}"));
        assertEquals(1, delivered.get());
        var receipt = policy.lifeFactsReceipt(scope, batch.id()).orElseThrow();
        assertEquals("space_post", receipt.result());
        assertEquals(Status.SUCCEEDED, receipt.status());
        assertTrue(archive.pending(scope).isEmpty());
    }

    @Test public void relationshipAndStorageCanTriggerIndependentlyWithoutWork() throws Exception {
        var scope = new Scope(UUID.randomUUID(), "maid");
        var world = temporary.newFolder().toPath();
        var archive = new MaidLifeStore(world);
        observe(archive, scope, 200, NEAR, new Inventory(200, 0, 10, List.of()));
        observe(archive, scope, 6_400, FAR, new Inventory(6_400, 0, 10, List.of()));
        var relation = archive.pending(scope).orElseThrow();
        assertEquals(Set.of(Reason.RELATIONSHIP), relation.reasons());
        assertFalse(MaidLifeDecision.shareable(relation, false));
        assertTrue(MaidLifeDecision.facts(relation, new Options(true, false, false, false))
                .containsKey("relationship_elapsed_tick_buckets"));
        assertNull(MaidLifeDecision.parse("{\"outlet\":\"space\",\"body\":\"test\"}",
                new Options(true, false, false, false)));
        archive.discard(scope, relation);
        archive = new MaidLifeStore(world);
        observe(archive, scope, 6_600, FAR, new Inventory(6_600, 1, 10, List.of(new ItemCount("minecraft:wheat", 8))));
        var storage = archive.pending(scope).orElseThrow();
        assertEquals(Set.of(Reason.STORAGE), storage.reasons());
        assertEquals(List.of(new MaidLifeFacts.StorageChange("minecraft:wheat", 0, 8)), storage.storageChanges());
        archive.discard(scope, storage);
        observe(archive, scope, 6_800, FAR, new Inventory(6_800, 1, 10, List.of(new ItemCount("minecraft:wheat", 8))));
        assertTrue(archive.pending(scope).isEmpty());
    }

    @Test public void malformedAndFailedResponsesConsumeOneAttemptWithoutDelivery() throws Exception {
        for (var response : List.of(reply("{\"outlet\":\"space\",\"body\":\"text\",\"photo\":\"invented\"}"),
                new SocialModel.Reply(Status.FAILED, null, "http_503", null))) {
            var world = temporary.newFolder().toPath();
            var scope = new Scope(UUID.randomUUID(), "maid");
            var archive = new MaidLifeStore(world);
            var policy = new SocialPolicyStore(world);
            var service = new MaidLifeDecision(policy);
            var batch = outputBatch(archive, scope);
            service.consider(archive, scope, batch, BOTH, "Character", PERSONA, "zh_cn",
                    () -> Optional.of((instruction, input) -> CompletableFuture.completedFuture(response)),
                    Runnable::run, () -> true, () -> 1, ignored -> true, (id, decision) -> {
                        throw new AssertionError("Invalid response reached formal delivery");
                    });
            var receipt = new SocialPolicyStore(world).lifeFactsReceipt(scope, batch.id()).orElseThrow();
            assertEquals(Status.FAILED, receipt.status());
            assertEquals(1, policy.usedToday(1));
            assertTrue(new MaidLifeStore(world).claim(scope, batch.id(), 99_999_999, policy).isEmpty());
        }
    }

    @Test public void thirdMaidCanInitializeWithinThePlayerConfiguredSharedLimit() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.DAILY, 4));
        var owner = UUID.randomUUID();
        String fingerprint = SocialPersona.fingerprint("Character");
        for (String maid : List.of("first", "second", "third")) {
            assertEquals(SocialPolicyStore.Admission.RESERVED,
                    policy.reservePersona(new Scope(owner, maid), fingerprint, 1).admission());
        }
        var scope = new Scope(owner, "fourth");
        assertEquals(SocialPolicyStore.Admission.RESERVED,
                policy.reserveLifeFacts(scope, UUID.randomUUID(), 1).admission());
        assertEquals(SocialPolicyStore.Admission.LIMIT, policy.reservePersona(scope, fingerprint, 1).admission());
        assertEquals(3, policy.usedToday(Stage.PERSONA, 1));
        assertEquals(1, policy.usedToday(Stage.LIFE_FACTS, 1));
        assertEquals(4, policy.usedToday(1));
    }

    private static MaidLifeFacts.Batch outputBatch(MaidLifeStore archive, Scope scope) {
        recordOutput(archive, scope, 200);
        observe(archive, scope, 200, FAR, null);
        return archive.pending(scope).orElseThrow();
    }

    private static void recordOutput(MaidLifeStore archive, Scope scope, long at) {
        archive.record(scope.owner(), scope.maidId(), new Event(Kind.CRAFT_OUTPUT, Audience.OWNER_ONLY,
                "craft-receipt", at), List.of(new ItemCount("minecraft:bread", 3)), List.of());
    }

    private static void record(MaidLifeStore archive, Scope scope, Kind kind, String reference, long at) {
        archive.record(scope.owner(), scope.maidId(), new Event(kind, Audience.OWNER_ONLY, reference, at));
    }

    private static void observe(MaidLifeStore archive, Scope scope, long at, Sample sample, Inventory inventory) {
        archive.observe(scope.owner(), scope.maidId(), at, sample, 200, false, inventory);
    }

    private static SocialModel.Reply reply(String text) {
        return new SocialModel.Reply(Status.SUCCEEDED, text, "response", new SocialPolicyStore.Usage(15));
    }
}
