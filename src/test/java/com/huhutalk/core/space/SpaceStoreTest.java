package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.PrivacySettings;
import com.huhutalk.common.space.SpaceSubject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpaceStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void batchSnapshotsMatchSingleReadsAndRejectRevokedOwnership() throws Exception {
        UUID owner = UUID.randomUUID();
        var owners = new java.util.HashMap<String, UUID>();
        var first = SpaceSubject.maid("first");
        var second = SpaceSubject.maid("second");
        owners.put(first.id(), owner);
        owners.put(second.id(), owner);
        var player = SpaceSubject.player(owner);
        var store = new SpaceStore(folder.getRoot().toPath(), owners::get);
        store.setMaidVisibility(player, first, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        var post = store.publishPlayer(owner, UUID.randomUUID(), "public", null);
        var maids = List.of(first, second);
        var visibility = store.explicitMaidVisibilities(player, maids);
        var threads = store.smartThreads(owner, maids, post.id(), null, true);
        for (var maid : maids) {
            assertEquals(store.explicitMaidVisibility(player, maid), visibility.get(maid));
            assertEquals(store.smartThread(owner, maid, post.id(), null, true), Optional.ofNullable(threads.get(maid)));
        }
        owners.put(second.id(), UUID.randomUUID());
        assertFalse(store.explicitMaidVisibilities(player, maids).containsKey(second));
        assertFalse(store.smartThreads(owner, maids, post.id(), null, true).containsKey(second));
        store.setMaidVisibility(player, first, MaidVisibilityChange.OWNER_ONLY);
        assertFalse(visibility.get(first).equals(store.explicitMaidVisibilities(player, maids).get(first)));
    }

    @Test public void likerPagesFollowPreviewOrderAndRecheckVisibility() throws Exception {
        var owner = UUID.randomUUID();
        var reader = SpaceSubject.player(UUID.randomUUID());
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        var post = store.publishPlayer(owner, UUID.randomUUID(), "public", null);
        int pageSize = SpaceModels.LIKER_PAGE_SIZE;
        var empty = store.likers(reader, post.id(), 0).orElseThrow();
        assertTrue(empty.entries().isEmpty());
        assertEquals(0L, empty.nextCursor());
        for (int i = pageSize; i >= 0; i--) {
            store.setLiked(SpaceSubject.player(new UUID(0, i)), post.id(), true).orElseThrow();
        }
        var first = store.likers(reader, post.id(), 0).orElseThrow();
        assertEquals(pageSize, first.entries().size());
        assertEquals((long) pageSize, first.nextCursor());
        assertEquals(store.detail(reader, post.id()).orElseThrow().likers(),
                first.entries().subList(0, SpaceModels.MAX_LIKER_PREVIEW));
        var second = store.likers(reader, post.id(), pageSize).orElseThrow();
        assertEquals(1, second.entries().size());
        assertEquals(SpaceSubject.player(new UUID(0, pageSize)), second.entries().get(0).subject());
        assertEquals(0L, second.nextCursor());
        assertTrue(store.likers(reader, post.id(), pageSize * 2).isEmpty());
        assertTrue(store.likers(reader, post.id(), 1).isEmpty());
        assertTrue(store.likers(reader, post.id(), -1).isEmpty());

        store.setContactPrivacy(owner, UUID.fromString(reader.id()), new ContactPrivacy(true, true));
        assertEquals(store.likers(reader, UUID.randomUUID(), pageSize), store.likers(reader, post.id(), pageSize));
        assertTrue(store.likers(reader, post.id(), 0).isEmpty());
        var privatePost = store.publishPlayer(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE, "private", null);
        assertTrue(store.likers(reader, privatePost.id(), 0).isEmpty());
    }

    @Test public void groupActivityNoteIsFixedOwnerOnlyAndIdempotent() throws Exception {
        var owner = UUID.randomUUID();
        var stranger = UUID.randomUUID();
        var maid = SpaceSubject.maid("group-maid");
        var event = UUID.randomUUID();
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        var template = com.huhutalk.common.space.SpaceModels.AutonomousGroupNote.GROUP_ACTIVITY_UPDATE;
        var created = new ArrayList<UUID>();
        assertTrue(store.publishAutonomousGroupNote(maid, stranger, event, template, saved -> created.add(saved.id()))
                .isEmpty());
        var post = store.publishAutonomousGroupNote(maid, owner, event, template, saved -> created.add(saved.id()))
                .orElseThrow();
        assertEquals(template.body(), post.text());
        assertEquals(post, store.publishAutonomousGroupNote(maid, owner, event, template,
                saved -> created.add(saved.id())).orElseThrow());
        assertEquals(List.of(post.id()), created);
        assertTrue(store.detail(SpaceSubject.player(owner), post.id()).isPresent());
        assertTrue(store.detail(SpaceSubject.player(stranger), post.id()).isEmpty());
        assertFalse(store.hasSmartCommentPlan(owner, post.id()));
    }

    @Test public void maidVisibilityPersistsHistoryBoundariesAcrossAllThreeChoices() throws Exception {
        UUID owner = UUID.randomUUID();
        var operator = SpaceSubject.player(owner);
        var visitor = SpaceSubject.player(UUID.randomUUID());
        var maid = SpaceSubject.maid("visibility-maid");
        var root = folder.getRoot().toPath();
        var store = new SpaceStore(root, id -> owner);
        store.updatePrivacySettings(owner, current -> new PrivacySettings(MaidTopicVisibility.PUBLIC,
                current.maidFeed(), current.playerFeed()));
        assertTrue(store.setMaidVisibility(operator, maid, MaidVisibilityChange.OWNER_ONLY));
        var oldPost = store.publishMaidFromConversation(maid, owner, UUID.randomUUID(), "Old", null, false)
                .orElseThrow();
        assertTrue(store.detail(operator, oldPost.id()).isPresent());
        assertTrue(store.detail(visitor, oldPost.id()).isEmpty());

        assertFalse(store.setMaidVisibility(visitor, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        assertTrue(store.setMaidVisibility(operator, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        var newPost = store.publishMaidFromConversation(maid, owner, UUID.randomUUID(), "New", null, false)
                .orElseThrow();
        store = new SpaceStore(root, id -> owner);
        assertTrue(store.detail(visitor, oldPost.id()).isEmpty());
        assertTrue(store.detail(visitor, newPost.id()).isPresent());

        assertTrue(store.setMaidVisibility(operator, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        store = new SpaceStore(root, id -> owner);
        assertTrue(store.detail(visitor, oldPost.id()).isPresent());
        assertTrue(store.detail(visitor, newPost.id()).isPresent());

        assertTrue(store.setMaidVisibility(operator, maid, MaidVisibilityChange.OWNER_ONLY));
        var privatePost = store.publishMaidFromConversation(maid, owner, UUID.randomUUID(), "Private", null, false)
                .orElseThrow();
        store = new SpaceStore(root, id -> owner);
        for (var post : List.of(oldPost, newPost, privatePost)) {
            assertTrue(store.detail(visitor, post.id()).isEmpty());
            assertTrue(store.detail(operator, post.id()).isPresent());
        }
    }

    @Test public void privatePublicationReceiptPreservesScopeAndFiresOnce() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        var maid = SpaceSubject.maid("publishing-maid");
        var root = folder.getRoot().toPath();
        var store = new SpaceStore(root, id -> owner);
        var request = UUID.randomUUID();
        store.setMaidVisibility(SpaceSubject.player(owner), maid,
                com.huhutalk.common.space.SpaceModels.MaidVisibilityChange.OWNER_ONLY);
        var created = new ArrayList<UUID>();
        assertTrue(store.publishMaidFromConversation(maid, stranger, request, "Text", null, false).isEmpty());
        var post = store.publishMaidFromConversation(maid, owner, request, "Text", null, false,
                true, saved -> created.add(saved.id())).orElseThrow();
        var reopened = new SpaceStore(root, id -> owner);
        assertEquals(post, reopened.publishMaidFromConversation(maid, owner, request, "Text", null, false,
                true, saved -> created.add(saved.id())).orElseThrow());
        assertEquals(List.of(post.id()), created);
        assertTrue(reopened.detail(SpaceSubject.player(owner), post.id()).isPresent());
        assertTrue(reopened.detail(SpaceSubject.player(stranger), post.id()).isEmpty());
        assertTrue(reopened.hasSmartCommentPlan(owner, post.id()));
        assertTrue(reopened.smartThread(stranger, SpaceSubject.maid("another-maid"), post.id(), null,
                java.util.Set.of()).isEmpty());
    }

    @Test public void participationPlansSurviveReloadAndReceiptsAreAuthorScoped() throws Exception {
        var root = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var explicit = SpaceSubject.maid("explicit");
        var ordinary = SpaceSubject.maid("ordinary");
        var ordinaryOwner = new AtomicReference<>(owner);
        var store = new SpaceStore(root, id -> id.equals(ordinary.id()) ? ordinaryOwner.get() : owner);
        var timing = new SpaceParticipationSettings.Timing(3, 5);
        UUID post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "A post", MediaKind.IMAGE, List.of(), List.of(explicit.id()), () -> 1_000L,
                () -> List.of(explicit.id(), ordinary.id()), timing).id();

        var restored = new SpaceStore(root, id -> id.equals(ordinary.id()) ? ordinaryOwner.get() : owner);
        var explicitPlan = new SpaceStore.ScheduledReminder(owner, post, explicit.id(), 4_000L);
        var ordinaryPlan = new SpaceStore.ScheduledReminder(owner, post, ordinary.id(), 9_000L);
        assertEquals(2, restored.scheduledReminders().size());
        assertTrue(restored.scheduledReminders().containsAll(List.of(explicitPlan, ordinaryPlan)));
        assertFalse(explicitPlan.isDue(3_999L));
        assertTrue(explicitPlan.isDue(4_000L));
        assertFalse(restored.isAutomaticReminder(owner, post, explicit.id()));
        assertTrue(restored.isAutomaticReminder(owner, post, ordinary.id()));

        assertTrue(restored.participationOutcomes(other, post, 0, 10).isEmpty());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, restored.finishReminder(owner, post, explicit, "Reply"));
        assertFalse(restored.finishReminder(owner, post, explicit, "Duplicate") == SpaceStore.MaidCommentResult.PUBLISHED);
        ordinaryOwner.set(other);
        assertTrue(restored.reminderTarget(owner, post, ordinary).isEmpty());
        var denied = com.huhutalk.common.space.SpaceModels.ReminderOutcome.NOT_ELIGIBLE;
        restored.recordReminderOutcome(owner, post, ordinary.id(), denied);
        restored.recordReminderOutcome(owner, post, ordinary.id(),
                com.huhutalk.common.space.SpaceModels.ReminderOutcome.FAILED);
        var receipts = store.participationOutcomes(owner, post, 0, 10).orElseThrow().outcomes();
        assertEquals(com.huhutalk.common.space.SpaceModels.ReminderOutcome.REPLIED, receipts.get(explicit.id()));
        assertEquals(denied, receipts.get(ordinary.id()));
        assertTrue(store.scheduledReminders().isEmpty());
    }

    @Test public void participationOutcomePagesCoverLargePersistedRoster() throws Exception {
        var root = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var roster = java.util.stream.IntStream.range(0, 270)
                .mapToObj(i -> new UUID(0, i + 1).toString()).toList();
        var store = new SpaceStore(root, id -> owner);
        UUID post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Large roster", MediaKind.IMAGE, List.of(), List.of(), () -> 1_000L,
                () -> roster, SpaceParticipationSettings.DEFAULT_TIMING).id();
        var terminal = com.huhutalk.common.space.SpaceModels.ReminderOutcome.NOT_ELIGIBLE;
        store.recordReminderOutcome(owner, post, roster.get(269), terminal);

        var restored = new SpaceStore(root, id -> owner);
        int limit = com.huhutalk.network.SpaceParticipationOutcomePayloads.PAGE_SIZE;
        var first = restored.participationOutcomes(owner, post, 0, limit).orElseThrow();
        var second = restored.participationOutcomes(owner, post, first.nextCursor(), limit).orElseThrow();
        var last = restored.participationOutcomes(owner, post, second.nextCursor(), limit).orElseThrow();
        assertEquals(128, first.nextCursor());
        assertEquals(256, second.nextCursor());
        assertEquals(0, last.nextCursor());
        var all = new ArrayList<>(first.outcomes().keySet());
        all.addAll(second.outcomes().keySet());
        all.addAll(last.outcomes().keySet());
        assertEquals(roster, all);
        assertEquals(terminal, last.outcomes().get(roster.get(269)));
        assertEquals(first, restored.participationOutcomes(owner, post, 0, limit).orElseThrow());
        assertTrue(restored.participationOutcomes(UUID.randomUUID(), post, 128, limit).isEmpty());
        assertTrue(restored.participationOutcomes(owner, UUID.randomUUID(), 0, limit).isEmpty());
        assertTrue(restored.participationOutcomes(owner, post, -1, limit).isEmpty());
        assertTrue(restored.participationOutcomes(owner, post, 270, limit).isEmpty());
    }

    @Test public void randomLikePlansPersistAndSettleOnlyOnceAtTheirDueTime() throws Exception {
        var world = folder.newFolder().toPath();
        var otherWorld = folder.newFolder().toPath();
        UUID owner = UUID.randomUUID();
        UUID otherOwner = UUID.randomUUID();
        var player = SpaceSubject.player(owner);
        var maid = SpaceSubject.maid("maid");
        var store = new SpaceStore(world, id -> owner);
        var settings = new SpaceParticipationSettings.RandomLike(true, 100, 3);
        SpaceParticipationSettings.writeRandomLike(world, owner, settings);
        assertFalse(SpaceParticipationSettings.readRandomLike(world, otherOwner).enabled());
        assertFalse(SpaceParticipationSettings.readRandomLike(otherWorld, owner).enabled());

        var scheduledPosts = new ArrayList<UUID>();
        UUID draft = UUID.randomUUID();
        for (int replay = 0; replay < 2; replay++) {
            store.publishRemindedPost(owner, draft, PlayerVisibility.PUBLIC, "Public post", MediaKind.IMAGE,
                    List.of(), List.of(), () -> 1_000L, SpaceParticipationSettings.DEFAULT_TIMING,
                    post -> scheduledPosts.add(post.id()), () -> List.of(maid.id()),
                    SpaceParticipationSettings.readRandomLike(world, owner), () -> {});
        }
        assertEquals(1, scheduledPosts.size());
        UUID post = scheduledPosts.get(0);
        var reopened = new SpaceStore(world, id -> owner);
        assertTrue(reopened.dueRandomLikes(3_999L).isEmpty());
        var plan = new SpaceStore.ScheduledLike(owner, post, maid.id(), 4_000L);
        assertEquals(List.of(plan), reopened.dueRandomLikes(4_000L));
        assertTrue(new SpaceStore(otherWorld, id -> owner).dueRandomLikes(Long.MAX_VALUE).isEmpty());
        assertFalse(reopened.completeRandomLike(plan, 3_999L, true));
        assertTrue(reopened.completeRandomLike(plan, 4_000L, true));
        assertFalse(reopened.completeRandomLike(plan, 9_000L, true));
        assertEquals(1, reopened.detail(player, post).orElseThrow().likeCount());

        var cancelled = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Cancelled plan", MediaKind.IMAGE, List.of(), List.of(), () -> 5_000L,
                SpaceParticipationSettings.DEFAULT_TIMING, ignored -> {}, () -> List.of(maid.id()), settings, () -> {});
        var cancelledPlan = new SpaceStore.ScheduledLike(owner, cancelled.id(), maid.id(), 8_000L);
        assertFalse(reopened.completeRandomLike(cancelledPlan, 8_000L, false));
        assertTrue(reopened.dueRandomLikes(Long.MAX_VALUE).isEmpty());
        assertEquals(0, reopened.detail(player, cancelled.id()).orElseThrow().likeCount());
        assertTrue(reopened.setLiked(player, cancelled.id(), true).orElseThrow().likedByViewer());
    }

    @Test public void smartContinuationRetainsSubmittedRowsAndDeduplicatesByReplyTarget() throws Exception {
        UUID owner = UUID.randomUUID();
        var player = SpaceSubject.player(owner);
        var first = SpaceSubject.maid("first");
        var second = SpaceSubject.maid("second");
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        UUID post = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Smart post", MediaKind.IMAGE, List.of(), List.of(), () -> 1L,
                SpaceParticipationSettings.DEFAULT_TIMING, ignored -> {}, List::of,
                SpaceParticipationSettings.DEFAULT_RANDOM_LIKE, () -> {}, true).id();

        var older = store.writeComment(player, post, UUID.randomUUID(), "Earlier context", null)
                .orElseThrow().comment();
        assertTrue(store.claimSmartOpportunity(owner, first, post, null));
        var comment = store.writeSmartComment(owner, first, post, null,
                new SpaceInteractionDecision("First comment", null, second.id())).orElseThrow();
        var submitted = store.smartThread(owner, second, post, comment.id()).orElseThrow();
        assertTrue(submitted.comments().contains(older));
        for (int index = 0; index < 13; index++) {
            store.writeComment(player, post, UUID.randomUUID(), "Later comment " + index, null).orElseThrow();
        }
        assertFalse(store.smartThread(owner, second, post, comment.id()).orElseThrow().comments().contains(older));
        var submittedIds = submitted.comments().stream().map(row -> row.id())
                .collect(java.util.stream.Collectors.toSet());
        assertTrue(store.smartThread(owner, second, post, comment.id(), submittedIds)
                .orElseThrow().comments().containsAll(submitted.comments()));

        var reply = new SpaceInteractionDecision("Reply to earlier context", older.id(), null);
        assertTrue(store.writeSmartComment(owner, second, post, comment.id(), reply, post).isPresent());
        assertTrue(store.writeSmartComment(owner, second, post, comment.id(), reply, post).isEmpty());
        assertTrue(store.writeSmartComment(owner, first, post, comment.id(), reply, post).isPresent());
    }

    @Test public void automaticCommentAndReplyPersistOnceAcrossReplays() throws Exception {
        var root = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var player = SpaceSubject.player(owner);
        var maid = SpaceSubject.maid("maid");
        var ownership = new AtomicReference<>(owner);
        var store = new SpaceStore(root, id -> ownership.get());
        var created = new ArrayList<UUID>();
        UUID draft = UUID.randomUUID();
        for (int i = 0; i < 2; i++) {
            store.publishRemindedPost(owner, draft, PlayerVisibility.PUBLIC, "Public post", MediaKind.IMAGE,
                    List.of(), List.of(), () -> 1L, SpaceParticipationSettings.DEFAULT_TIMING,
                    post -> created.add(post.id()));
        }
        assertEquals(1, created.size());
        UUID post = created.get(0);
        var claim = store.claimAutomaticComment(owner, post, List.of(maid)).orElseThrow();
        assertTrue(store.finishAutomaticComment(owner, post, claim, Optional.of("Maid comment")));

        var reloaded = new SpaceStore(root, id -> ownership.get());
        assertFalse(reloaded.finishAutomaticComment(owner, post, claim, Optional.of("Duplicate")));
        var parent = reloaded.comments(player, post, 0, 10).orElseThrow().entries().get(0);
        UUID request = UUID.randomUUID();
        var incoming = reloaded.writeComment(player, post, request, "Player reply", parent.id()).orElseThrow();
        var replay = reloaded.writeComment(player, post, request, "Player reply", parent.id()).orElseThrow();
        assertTrue(incoming.created());
        assertFalse(replay.created());
        assertEquals(incoming.comment(), replay.comment());
        UUID comment = incoming.comment().id();
        assertEquals(Optional.of(maid), reloaded.automaticReplyRecipient(post, incoming.comment()));
        assertTrue(reloaded.automaticReplyTarget(owner, post, comment, maid).isPresent());
        ownership.set(UUID.randomUUID());
        assertFalse(reloaded.finishAutomaticReply(owner, post, comment, maid, "Stale reply"));
        ownership.set(owner);
        assertTrue(reloaded.finishAutomaticReply(owner, post, comment, maid, "Maid reply"));
        var saved = new SpaceStore(root, id -> owner);
        assertFalse(saved.finishAutomaticReply(owner, post, comment, maid, "Duplicate reply"));
        assertEquals(3, saved.comments(player, post, 0, 10).orElseThrow().entries().size());
    }

    @Test public void requestedMaidReplyAddressesAnotherOwnersMaidFromSavedDiscussion() throws Exception {
        var root = folder.getRoot().toPath();
        UUID firstOwner = UUID.randomUUID();
        UUID secondOwner = UUID.randomUUID();
        var firstMaid = SpaceSubject.maid("first");
        var secondMaid = SpaceSubject.maid("second");
        var currentFirstOwner = new AtomicReference<>(firstOwner);
        var store = new SpaceStore(root, id -> id.equals(firstMaid.id()) ? currentFirstOwner.get() : secondOwner);
        var post = store.publishRemindedPost(firstOwner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Public post", MediaKind.IMAGE, List.of(), List.of());
        var writes = new ArrayList<com.huhutalk.common.space.SpaceModels.Comment>();
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addRequestedMaidComment(
                firstOwner, firstMaid, post.id(), "First maid comment", writes::add));
        var parent = writes.get(0);
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addRequestedMaidReply(
                secondOwner, secondMaid, post.id(), parent.id(), "Second maid reply", writes::add));
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED, store.addRequestedMaidReply(
                secondOwner, secondMaid, post.id(), parent.id(), "Duplicate", writes::add));
        assertEquals(2, writes.size());
        var incoming = writes.get(1);
        var reopened = new SpaceStore(root, id -> id.equals(firstMaid.id()) ? currentFirstOwner.get() : secondOwner);
        assertEquals(Optional.of(firstMaid), reopened.automaticReplyRecipient(post.id(), incoming));
        assertEquals(parent, reopened.automaticReplyTarget(firstOwner, post.id(), incoming.id(), firstMaid)
                .orElseThrow().parent());
        reopened.setContactPrivacy(firstOwner, secondOwner,
                new com.huhutalk.common.space.SpaceModels.ContactPrivacy(false, true));
        assertTrue(reopened.automaticReplyTarget(firstOwner, post.id(), incoming.id(), firstMaid).isEmpty());
        reopened.setContactPrivacy(firstOwner, secondOwner,
                com.huhutalk.common.space.SpaceModels.ContactPrivacy.DEFAULT);
        currentFirstOwner.set(UUID.randomUUID());
        assertTrue(reopened.automaticReplyTarget(firstOwner, post.id(), incoming.id(), firstMaid).isEmpty());
        currentFirstOwner.set(firstOwner);
        assertTrue(reopened.finishAutomaticReply(firstOwner, post.id(), incoming.id(), firstMaid, "Automatic reply"));
        assertFalse(reopened.finishAutomaticReply(firstOwner, post.id(), incoming.id(), firstMaid, "Duplicate"));
        assertEquals(3, reopened.comments(SpaceSubject.player(secondOwner), post.id(), 0, 10)
                .orElseThrow().entries().size());
    }

    @Test public void groupShareRequiresBothViewersAndAnExistingPost() throws Exception {
        UUID owner = UUID.randomUUID();
        var sender = SpaceSubject.player(owner);
        var recipient = SpaceSubject.player(UUID.randomUUID());
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        var shared = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Public post", MediaKind.IMAGE, List.of(), List.of());
        var restricted = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE,
                "Private post", MediaKind.IMAGE, List.of(), List.of());
        assertTrue(store.forwardablePost(sender, recipient, shared.id()).isPresent());
        assertTrue(store.detail(recipient, shared.id()).isPresent());
        assertTrue(store.forwardablePost(sender, sender, restricted.id()).isPresent());
        assertTrue(store.forwardablePost(sender, recipient, restricted.id()).isEmpty());
        assertTrue(store.forwardablePost(recipient, sender, restricted.id()).isEmpty());
        assertTrue(store.detail(recipient, restricted.id()).isEmpty());
        assertTrue(store.detail(recipient, UUID.randomUUID()).isEmpty());
    }

    @Test public void privatePlayerPostCannotBeClaimedForAutomaticComment() throws Exception {
        UUID owner = UUID.randomUUID();
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        var post = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE,
                "Private post", MediaKind.IMAGE, List.of(), List.of());
        assertFalse(SpaceStore.isAutomaticCommentPost(post));
        assertTrue(store.claimAutomaticComment(owner, post.id(), List.of(SpaceSubject.maid("maid"))).isEmpty());
    }
}
