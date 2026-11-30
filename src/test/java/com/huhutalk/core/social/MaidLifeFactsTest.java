package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.MaidLifeFacts.Photo;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidLifeProfile.Source;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class MaidLifeFactsTest {
    private static final int POLL = 200;
    private static final Sample FARM = new Sample(false, null, false, "fixture:farm", true, false, false);
    private static final Sample FISH = new Sample(false, null, false, "fixture:fish", true, false, false);
    private static final Sample MEETING = new Sample(false, null, false, "fixture:idle", true, false, true);
    private static final ItemCount WHEAT = new ItemCount("minecraft:wheat", 4);
    private final Scope scope = new Scope(UUID.randomUUID(), "test-maid");
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void sustainedWorkQualifiesWithoutHomeAndSameModeDoesNotReopenAfterRestart() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        for (int tick = 0; tick < 1_200; tick += POLL) observe(store, tick, FARM, true, null);
        assertTrue(store.pending(scope).isEmpty());
        observe(store, 1_200, FARM, true, null);
        var batch = store.pending(scope).orElseThrow();
        assertEquals(Set.of(Reason.SUSTAINED_WORK), batch.reasons());
        assertEquals(1_200, batch.work().lastAt() - batch.work().firstAt());
        var request = store.claim(scope, batch.id(), 1, policy).orElseThrow().request();
        assertTrue(policy.settle(request.id(), Status.SUCCEEDED, "silent", null, null));
        assertTrue(store.claim(scope, batch.id(), 1, policy).isEmpty());

        store = new MaidLifeStore(world);
        for (int tick = 1_400; tick <= 3_000; tick += POLL) observe(store, tick, FARM, true, null);
        assertTrue(store.pending(scope).isEmpty());
        for (int tick = 3_200; tick <= 4_400; tick += POLL) observe(store, tick, FISH, true, null);
        var next = store.pending(scope).orElseThrow();
        assertEquals("fixture:fish", next.work().taskId());
        assertEquals(batch.sequence() + 1, next.sequence());
        assertEquals(1, new SocialPolicyStore(world).usedToday(1));
    }

    @Test public void accumulatesOnlyProvenOutputAndKeepsMeetingChatInventoryAndPhotoDistinct() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        var inventory = new Inventory(400, 1, 10, List.of(new ItemCount("minecraft:wheat", 64)));
        observe(store, 200, MEETING, false, null);
        record(store, Kind.OWNER_MESSAGE, "owner-message", 205);
        record(store, Kind.MAID_REPLY, "maid-reply", 210);
        record(store, Kind.ITEM_PICKED_UP, "pickup-without-production-proof", 220);
        output(store, "gather-1", 230);
        observe(store, 400, MEETING, false, inventory);
        assertTrue(store.pending(scope).isEmpty());
        output(store, "gather-1", 230);
        output(store, "gather-2", 450);
        var photo = new Photo(Source.PRIVATE_CHAT, Audience.OWNER_ONLY, "image-message", "a".repeat(64), 460);
        store.record(scope.owner(), scope.maidId(), new Event(Kind.OWNER_IMAGE, Audience.OWNER_ONLY,
                photo.parentReference(), photo.observedAt()), List.of(), List.of(photo));
        var inventoryAtBatch = new Inventory(600, 1, 10, inventory.items());
        observe(store, 600, MEETING, false, inventoryAtBatch);
        store.flush();

        var batch = new MaidLifeStore(world).pending(scope).orElseThrow();
        assertEquals(Set.of(Reason.VERIFIED_OUTPUT, Reason.ARCHIVED_PHOTO), batch.reasons());
        assertEquals(8, batch.outputs().getFirst().item().count());
        assertEquals(Kind.GATHER_OUTPUT, batch.outputs().getFirst().kind());
        assertEquals(600, batch.lastMeeting().lastSeenAt());
        assertEquals(400, batch.lastMeeting().observedTogetherTicks());
        assertEquals(Long.valueOf(205), batch.lastOwnerMessageAt());
        assertEquals(Long.valueOf(210), batch.lastMaidReplyAt());
        assertEquals(inventoryAtBatch, batch.inventory());
        assertEquals(List.of(photo), batch.photos());
    }

    @Test public void usesSharedBudgetAndCooldownWhileKeepingPendingAndLaterFacts() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.ACTIVE, 1));
        assertNotNull(policy.reserveOuting(scope, UUID.randomUUID(), 1).request());
        recordCraft(store, "craft-1", 10);
        observe(store, 200, FARM, true, null);
        var first = store.pending(scope).orElseThrow();
        assertTrue(store.claim(scope, first.id(), 2, policy).isEmpty());
        recordCraft(store, "craft-2", 220);
        observe(store, 400, FARM, true, null);
        store.flush();
        store = new MaidLifeStore(world);
        assertEquals(first, store.pending(scope).orElseThrow());
        long tomorrow = Duration.ofDays(1).toMillis();
        assertTrue(store.claim(scope, first.id(), tomorrow, policy).isPresent());

        observe(store, 600, FARM, true, null);
        var second = store.pending(scope).orElseThrow();
        assertEquals(1, second.outputs().getFirst().item().count());
        policy.setWorld(new WorldPolicy(Activity.ACTIVE, 2));
        assertTrue(store.claim(scope, second.id(), tomorrow + 1, policy).isEmpty());
        assertTrue(store.claim(scope, second.id(), tomorrow + Duration.ofHours(6).toMillis(), policy).isPresent());
    }

    @Test public void interruptedClaimIsReconciledAcrossRestartAndScopeBoundaries() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        var policy = new SocialPolicyStore(world);
        recordCraft(store, "craft-1", 10);
        observe(store, 200, FARM, true, null);
        var batch = store.pending(scope).orElseThrow();
        store.flush();
        // Crash window after policy commit and before the life cursor commit.
        var reservation = policy.reserveLifeFacts(scope, batch.id(), 1);
        store = new MaidLifeStore(world);
        policy = new SocialPolicyStore(world);
        assertEquals(Status.UNKNOWN, policy.receipt(reservation.request().id()).orElseThrow().status());
        assertTrue(store.pending(new Scope(UUID.randomUUID(), scope.maidId())).isEmpty());
        assertTrue(store.pending(new Scope(scope.owner(), "another-maid")).isEmpty());
        assertTrue(new MaidLifeStore(temporary.newFolder().toPath()).pending(scope).isEmpty());
        assertTrue(store.claim(scope, batch.id(), 2, policy).isEmpty());
        assertTrue(new MaidLifeStore(world).pending(scope).isEmpty());
        assertEquals(1, policy.usedToday(2));
    }

    @Test public void readsOriginalSnapshotWithoutInventingOutputAmounts() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_social/maid-life.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"schema":1,"profiles":{"%s":{"recentWorkModes":[],"recentEvents":[
                {"kind":"OWNER_MESSAGE","audience":"OWNER_ONLY","reference":"old-chat","at":10},
                {"kind":"CRAFT_OUTPUT","audience":"OWNER_ONLY","reference":"old-craft","at":20}]}}}
                """.formatted(scope.key()));
        var store = new MaidLifeStore(world);
        observe(store, 200, FARM, true, null);
        assertTrue(store.pending(scope).isEmpty());
        recordCraft(store, "new-craft", 210);
        observe(store, 400, FARM, true, null);
        var batch = store.pending(scope).orElseThrow();
        assertEquals(Long.valueOf(10), batch.lastOwnerMessageAt());
        assertNull(batch.lastMaidReplyAt());
        assertEquals(1, batch.outputs().getFirst().item().count());
    }

    private void observe(MaidLifeStore store, long tick, Sample sample, boolean work, Inventory inventory) {
        store.observe(scope.owner(), scope.maidId(), tick, sample, POLL, work, inventory);
    }

    private void record(MaidLifeStore store, Kind kind, String reference, long tick) {
        store.record(scope.owner(), scope.maidId(), new Event(kind, Audience.OWNER_ONLY, reference, tick));
    }

    private void output(MaidLifeStore store, String reference, long tick) {
        store.record(scope.owner(), scope.maidId(), new Event(Kind.GATHER_OUTPUT, Audience.OWNER_ONLY, reference, tick),
                List.of(WHEAT), List.of());
    }

    private void recordCraft(MaidLifeStore store, String reference, long tick) {
        store.record(scope.owner(), scope.maidId(), new Event(Kind.CRAFT_OUTPUT, Audience.OWNER_ONLY, reference, tick),
                List.of(new ItemCount("minecraft:crafting_table", 1)), List.of());
    }
}
