package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

public class LifePendingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void privateHeadYieldsAndReturnsAfterReloadAndClaim() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 10));
        var scope = new Scope(UUID.randomUUID(), "maid");
        long start = 1_000_000L;
        policy.reserveLifeFacts(scope, UUID.randomUUID(), start, false, true);
        long due = start + LifeSharingSchedule.interval(Activity.DAILY, scope, start);
        var store = new MaidLifeStore(world);
        var sample = new MaidLifeProfile.Sample(false, null, false, "idle", false, false, false);
        var empty = new MaidLifeFacts.Inventory(0, 0, 10, List.of());
        var full = new MaidLifeFacts.Inventory(200, 1, 10,
                List.of(new MaidLifeFacts.ItemCount("minecraft:stone", 64)));
        store.observe(scope.owner(), scope.maidId(), 0, sample, 200, false, empty);
        store.observe(scope.owner(), scope.maidId(), 200, sample, 200, false, full);
        var original = store.pending(scope).orElseThrow();
        assertEquals(Set.of(MaidLifeFacts.Reason.STORAGE), original.reasons());
        store.record(scope.owner(), scope.maidId(), new MaidLifeProfile.Event(MaidLifeProfile.Kind.CRAFT_OUTPUT,
                MaidLifeProfile.Audience.OWNER_ONLY, "craft", 220),
                List.of(new MaidLifeFacts.ItemCount("minecraft:torch", 1)), List.of());
        var publicBatch = store.yieldPrivateForSpace(scope, due, policy).orElseThrow();
        assertNotEquals(original.id(), publicBatch.id());
        assertEquals(original.sequence(), publicBatch.sequence());
        assertEquals(Set.of(MaidLifeFacts.Reason.VERIFIED_OUTPUT), publicBatch.reasons());
        assertNull(publicBatch.inventory());
        assertNull(publicBatch.relationship());
        assertNull(publicBatch.lastMeeting());
        assertNull(publicBatch.lastOwnerMessageAt());
        assertTrue(publicBatch.storageChanges().isEmpty());
        assertTrue(publicBatch.photos().isEmpty());
        store.flush();
        store = new MaidLifeStore(world);
        assertEquals(publicBatch, store.pending(scope).orElseThrow());
        assertTrue(store.claim(scope, publicBatch.id(), due, policy, false, true, false).isPresent());
        var restored = new MaidLifeStore(world).pending(scope).orElseThrow();
        assertEquals(original.id(), restored.id());
        assertEquals(publicBatch.sequence() + 1, restored.sequence());
        assertEquals(original.storageChanges(), restored.storageChanges());
        assertTrue(store.consumed(scope, publicBatch));
    }

    @Test public void disabledSpaceAndExistingReceiptDoNotYield() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 10));
        var scope = new Scope(UUID.randomUUID(), "maid");
        var store = new MaidLifeStore(world);
        var sample = new MaidLifeProfile.Sample(false, null, false, "idle", false, false, false);
        store.observe(scope.owner(), scope.maidId(), 0, sample, 200, false,
                new MaidLifeFacts.Inventory(0, 0, 10, List.of()));
        store.observe(scope.owner(), scope.maidId(), 200, sample, 200, false,
                new MaidLifeFacts.Inventory(200, 1, 10, List.of(new MaidLifeFacts.ItemCount("minecraft:stone", 64))));
        var original = store.pending(scope).orElseThrow();
        store.record(scope.owner(), scope.maidId(), new MaidLifeProfile.Event(MaidLifeProfile.Kind.AGENT_ARRIVAL,
                MaidLifeProfile.Audience.OWNER_ONLY, "arrival", 220));
        long start = 1_000_000L;
        policy.reserveLifeFacts(scope, UUID.randomUUID(), start, false, true);
        long due = start + LifeSharingSchedule.interval(Activity.DAILY, scope, start);
        policy.setWorld(policy.world().withChannels(false, true, Interaction.COMMENT_AND_REPLY));
        assertEquals(original, store.yieldPrivateForSpace(scope, due, policy).orElseThrow());
        policy.setWorld(policy.world().withChannels(false, false, Interaction.COMMENT_AND_REPLY));
        assertEquals(Admission.RESERVED, policy.reserveLifeFacts(scope, original.id(), due, false, true).admission());
        assertTrue(policy.lifeFactsReceipt(scope, original.id()).isPresent());
        int used = policy.usedToday(due);
        assertEquals(Admission.DUPLICATE, policy.reserveLifeFacts(scope, original.id(), due, false, true).admission());
        assertEquals(used, policy.usedToday(due));
        assertEquals(original, store.yieldPrivateForSpace(scope, due, policy).orElseThrow());
        assertEquals(used, policy.usedToday(due));
    }

    @Test public void optimisticSpaceCandidateDoesNotRelaxFinalPrivateAdmission() throws Exception {
        var policy = new SocialPolicyStore(temporary.newFolder().toPath());
        policy.setWorld(new WorldPolicy(Activity.DAILY, 10));
        var scope = new Scope(UUID.randomUUID(), "maid");
        var decision = new MaidLifeDecision(policy);
        long now = 1_000_000L;
        var first = UUID.randomUUID();
        assertEquals(Admission.RESERVED, policy.reserveLifeFacts(scope, first, now, false, true).admission());
        var next = UUID.randomUUID();
        long due = now + LifeSharingSchedule.interval(Activity.DAILY, scope, now);
        assertFalse(decision.ready(scope, next, due - 1, true));
        assertTrue(decision.ready(scope, next, due, true));
        assertFalse(decision.ready(scope, next, due, false));
        assertTrue(decision.ready(scope, first, now, true));
        policy.setWorld(policy.world().withChannels(false, true, Interaction.COMMENT_AND_REPLY));
        assertFalse(decision.ready(scope, next, due, true));
    }
}
