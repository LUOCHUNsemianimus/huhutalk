package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.social.LifePostHint;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static com.huhutalk.common.space.SpaceModels.MaidVisibilityChange.*;
import static org.junit.Assert.*;

public class LifeHistoryTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final UUID owner = UUID.randomUUID();
    private final AtomicReference<UUID> current = new AtomicReference<>(owner);
    private final SpaceSubject maid = SpaceSubject.maid("history-maid");
    private final LifePostHint hint = new LifePostHint("work", "feeling", false);
    private SpaceStore store() { return new SpaceStore(folder.getRoot().toPath(), id -> current.get()); }

    @Test public void replayAndFailedMediaLeaveTheCommittedSnapshotIntact() throws Exception {
        var store = store();
        UUID batch = UUID.randomUUID();
        long now = 100_000_000L;
        var post = store.publishLifeDecision(maid, owner, batch, "one", null, hint, now);
        var metadata = folder.getRoot().toPath().resolve("huhutalk_space/space.json");
        String committed = Files.readString(metadata);
        assertEquals(post, store().publishLifeDecision(maid, owner, batch, "one", null, hint, now + 1));
        try {
            store.publishLifeDecision(maid, owner, UUID.randomUUID(), "invalid", new byte[]{1}, hint, now);
            fail("Invalid media must prevent publication");
        } catch (ArchiveException expected) {
            assertEquals(ArchiveException.Code.VALIDATION, expected.code());
            assertEquals(committed, Files.readString(metadata));
        }
        assertEquals(List.of(post.id()), store().lifeHistory(maid, owner, now + 1).ids());
    }

    @Test public void storesBoundedHistoryAndChecksTextAndAge() throws Exception {
        var store = store();
        long now = 100_000_000L;
        var a = store.publishLifeDecision(maid, owner, UUID.randomUUID(), " one ", null, hint, now - 8_000_000);
        var b = store.publishLifeDecision(maid, owner, UUID.randomUUID(), "two", null, hint, now - 2_000_000);
        var c = store.publishLifeDecision(maid, owner, UUID.randomUUID(), "three", null, hint, now - 1000);
        var d = store.publishLifeDecision(maid, owner, UUID.randomUUID(), "four", null, hint, now);
        var reopened = store();
        var history = reopened.lifeHistory(maid, owner, now);
        assertEquals(List.of(d.id(), c.id(), b.id()), history.ids());
        assertEquals(List.of("just_now", "just_now", "earlier"), history.recent().stream().map(LifePostHint.Recent::age).toList());
        assertTrue(reopened.repeatedLifeText(maid, owner, " two ", now));
        assertFalse(reopened.repeatedLifeText(maid, owner, "one", now));
        assertFalse(reopened.repeatedLifeText(maid, owner, " ", now));
        assertTrue(reopened.lifeHistory(maid, owner, now + 86_400_000L).ids().isEmpty());
    }

    @Test public void respectsOwnershipPoliciesAndLegacyPosts() throws Exception {
        var store = store();
        long now = 100_000_000L;
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "legacy", null);
        assertTrue(store.lifeHistory(maid, owner, now).ids().isEmpty());
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "private", null, hint, now);
        assertTrue(store.setMaidVisibility(SpaceSubject.player(owner), maid, PUBLIC_NEW_POSTS));
        assertTrue(store.lifeHistory(maid, owner, now).ids().isEmpty());
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "public", null, hint, now);
        assertTrue(store.repeatedLifeText(maid, owner, "public", now));
        assertTrue(store.setMaidVisibility(SpaceSubject.player(owner), maid, OWNER_ONLY));
        assertTrue(store.lifeHistory(maid, owner, now).ids().isEmpty());
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "owner", null, hint, now);
        current.set(UUID.randomUUID());
        assertTrue(store.lifeHistory(maid, owner, now).ids().isEmpty());
    }

    @Test public void missingFieldAndFutureEntriesAreSafe() throws Exception {
        var store = store();
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "old", null);
        var file = folder.getRoot().toPath().resolve("huhutalk_space/space.json");
        var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        json.remove("lifeHistory");
        Files.writeString(file, json.toString());
        assertTrue(store().lifeHistory(maid, owner, 100).ids().isEmpty());
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "future", null, hint, 200);
        assertTrue(store.lifeHistory(maid, owner, 100).ids().isEmpty());
    }

    @Test public void oldOwnerCannotEraseNewOwnersHistory() throws Exception {
        var store = store();
        long now = 100_000_000L;
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "old", null, hint, now);
        UUID newOwner = UUID.randomUUID();
        current.set(newOwner);
        assertTrue(store.lifeHistory(maid, newOwner, now).ids().isEmpty());
        var post = store.publishLifeDecision(maid, newOwner, UUID.randomUUID(), "new", null, hint, now);
        assertTrue(store.lifeHistory(maid, owner, now).ids().isEmpty());
        assertEquals(List.of(post.id()), store().lifeHistory(maid, newOwner, now).ids());
    }

    @Test public void currentHistoryChecksAuthorizationHintsAndExpiryWithoutAgeSensitivity() throws Exception {
        var store = store();
        long now = 100_000_000L;
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "one", null, hint, now);
        var history = store.lifeHistory(maid, owner, now);
        assertTrue(store.lifeHistoryCurrent(maid, owner, Optional.empty(), history, now + 2_000_000L));
        var changedHint = new SpaceStore.LifeHistory(history.ids(), List.of(
                new LifePostHint.Recent(new LifePostHint("arrival", "feeling", false), "just_now")));
        assertFalse(store.lifeHistoryCurrent(maid, owner, Optional.empty(), changedHint, now));
        current.set(UUID.randomUUID());
        assertFalse(store.lifeHistoryCurrent(maid, owner, Optional.empty(), history, now));
        current.set(owner);
        assertTrue(store.setMaidVisibility(SpaceSubject.player(owner), maid, OWNER_ONLY));
        assertFalse(store.lifeHistoryCurrent(maid, owner, Optional.empty(), history, now));
        store.publishLifeDecision(maid, owner, UUID.randomUUID(), "two", null, hint, now);
        var explicit = store.explicitMaidVisibility(SpaceSubject.player(owner), maid);
        var latest = store.lifeHistory(maid, owner, now);
        assertFalse(store.lifeHistoryCurrent(maid, owner, explicit, latest, now + 86_400_000L));
    }
}
