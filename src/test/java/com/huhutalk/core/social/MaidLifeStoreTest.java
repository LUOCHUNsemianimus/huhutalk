package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.MaidLifeFacts.Reason;
import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Company;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidLifeProfile.Situation;
import com.huhutalk.core.social.MaidLifeProfile.Terrain;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class MaidLifeStoreTest {
    private static final int INTERVAL = 200;
    private static final String MAID = "maid";
    private static final Sample CONFIGURED = new Sample(false, null, false, "touhou_little_maid:farm",
            true, false, true, new Situation(Company.OWNER_NEARBY, Terrain.FARMLAND_NEARBY, null));

    @Rule public TemporaryFolder folders = new TemporaryFolder();

    @Test
    public void archivedFactsKeepTheirOriginalReceiptAndAudienceAcrossReload() throws Exception {
        Path world = folders.newFolder().toPath();
        UUID owner = UUID.randomUUID();
        var scope = new SocialPolicyStore.Scope(owner, MAID);
        var store = new MaidLifeStore(world);
        observe(store, owner, 200, 0);
        assertTrue(store.pending(scope).isEmpty());

        var ownerMessage = new Event(Kind.OWNER_MESSAGE, Audience.OWNER_ONLY, "message", 201);
        var reply = new Event(Kind.MAID_REPLY, Audience.OWNER_ONLY, "reply", 202);
        var image = new Event(Kind.OWNER_IMAGE, Audience.OWNER_ONLY, "message", 203);
        var post = new Event(Kind.SPACE_POST, Audience.SPACE_POLICY, "post", 204);
        var privatePhoto = new MaidLifeFacts.Photo(image.kind().source(), image.audience(),
                image.reference(), "a".repeat(64), image.at());
        var spacePhoto = new MaidLifeFacts.Photo(post.kind().source(), post.audience(),
                post.reference(), "b".repeat(64), post.at());
        store.record(owner, MAID, ownerMessage);
        store.record(owner, MAID, reply);
        store.record(owner, MAID, image, List.of(), List.of(privatePhoto));
        store.record(owner, MAID, post, List.of(), List.of(spacePhoto));
        store.flush();

        var reopened = new MaidLifeStore(world);
        reopened.record(owner, MAID, new Event(Kind.OWNER_IMAGE, Audience.OWNER_ONLY, image.reference(), 205),
                List.of(), List.of(privatePhoto));
        var events = reopened.profile(owner, MAID, 205, INTERVAL).orElseThrow().recentEvents();
        assertEquals(4, events.size());
        assertTrue(events.containsAll(List.of(ownerMessage, reply, image, post)));
        observe(reopened, owner, 400, 0);
        assertEquals(List.of(privatePhoto, spacePhoto), reopened.pending(scope).orElseThrow().photos());
        assertTrue(reopened.pending(new SocialPolicyStore.Scope(UUID.randomUUID(), MAID)).isEmpty());
    }

    @Test
    public void inventoryChangesDoNotEstablishCompletedWork() throws Exception {
        var store = new MaidLifeStore(folders.newFolder().toPath());
        UUID owner = UUID.randomUUID();
        observe(store, owner, 200, 0);
        observe(store, owner, 400, 8);
        var facts = store.pending(new SocialPolicyStore.Scope(owner, MAID)).orElseThrow();
        assertEquals(Set.of(Reason.STORAGE), facts.reasons());
        assertEquals(1, facts.storageChanges().size());
        assertEquals(8L, facts.storageChanges().get(0).after());
        assertTrue(facts.outputs().isEmpty());
        assertNull(facts.work());
        assertEquals(CONFIGURED.taskId(), store.profile(owner, MAID, 400, INTERVAL).orElseThrow()
                .recentWorkModes().get(0).taskId());
    }

    @Test
    public void gapsAndReloadsKeepHistoryWithoutExtendingLiveIntervals() throws Exception {
        Path world = folders.newFolder().toPath();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var store = new MaidLifeStore(world);
        observe(store, owner, 200, 0);
        observe(store, owner, 400, 0);
        assertEquals(200L, store.profile(owner, MAID, 400, INTERVAL).orElseThrow().current().observedTaskTicks());
        assertNull(store.profile(owner, MAID, 600, INTERVAL).orElseThrow().current());

        observe(store, owner, 800, 0);
        assertEquals(0L, store.profile(owner, MAID, 800, INTERVAL).orElseThrow().current().observedTaskTicks());
        store.flush();

        var reopened = new MaidLifeStore(world);
        assertNull(reopened.profile(owner, MAID, 800, INTERVAL).orElseThrow().current());
        assertEquals(800L, reopened.profile(owner, MAID, 800, INTERVAL).orElseThrow().lastObserved().at());
        assertTrue(new MaidLifeStore(folders.newFolder().toPath()).profile(owner, MAID, 800, INTERVAL).isEmpty());
        assertTrue(reopened.profile(other, MAID, 800, INTERVAL).isEmpty());

        observe(reopened, other, 1000, 8);
        assertTrue(reopened.pending(new SocialPolicyStore.Scope(other, MAID)).isEmpty());
        observe(reopened, owner, 1200, 0);
        assertEquals(0L, reopened.profile(owner, MAID, 1200, INTERVAL).orElseThrow().current().observedTaskTicks());
        assertNull(reopened.profile(other, MAID, 1200, INTERVAL).orElseThrow().current());
    }

    @Test
    public void storageRejectionIsOwnerScopedAndSuccessfulRetryClearsItAfterReload() throws Exception {
        Path world = folders.newFolder().toPath();
        UUID owner = UUID.randomUUID();
        var scope = new SocialPolicyStore.Scope(owner, MAID);
        var wrongOwner = new SocialPolicyStore.Scope(UUID.randomUUID(), MAID);
        var target = new MaidStorageTasks.Target("minecraft:overworld", 1, 64, 2);
        var store = new MaidLifeStore(world);
        observe(store, owner, 200, 4);
        store.flush();

        var reopened = new MaidLifeStore(world);
        var refused = Map.of("minecraft:wheat", new MaidStorageTasks.Transfer(0, 4));
        reopened.observeStorage(scope, target, refused, 400);
        var todo = reopened.storageTodos(scope, 400).get(0);
        reopened.observeStorage(scope, target, refused, 401);
        assertEquals(List.of(todo), reopened.storageTodos(scope, 401));
        assertTrue(reopened.storageTodos(wrongOwner, 401).isEmpty());

        reopened.observeStorage(scope, target, Map.of("minecraft:wheat", new MaidStorageTasks.Transfer(4, 0)), 402);
        assertTrue(reopened.storageTodos(scope, 402).isEmpty());
    }

    private static void observe(MaidLifeStore store, UUID owner, long tick, int wheat) {
        List<ItemCount> items = wheat == 0 ? List.of() : List.of(new ItemCount("minecraft:wheat", wheat));
        store.observe(owner, MAID, tick, CONFIGURED, INTERVAL, true,
                new Inventory(tick, items.size(), 9, items), 0L, null,
                SocialPolicyStore.Preferences.DEFAULT, false);
    }
}
