package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class GroupDialogueVideoIntentTest {
    @Rule public TemporaryFolder worlds = new TemporaryFolder();

    @Test
    public void onlyBooleanTrueRequestsVideoAndPrivateFieldSurvives() {
        for (String value : List.of("true", "false", "\"true\"", "1", "null", "{}")) {
            var envelope = GroupDialoguePrivateIntent.envelope("""
                    {"mode":"public","text":"Public","private_owner":{"text":"Private"},"video_owner":%s}
                    """.formatted(value));
            assertEquals(value.equals("true"), GroupDialogueVideoIntent.takeFlag(envelope));
            assertFalse(envelope.has("video_owner"));
            assertEquals("Private", GroupDialoguePrivateIntent.take(envelope).text());
            assertEquals("Public", GroupChatScheduler.publicOpeningText(envelope.toString()));
        }
    }

    @Test
    public void persistedReplyOffersOnceWithStableIdAndLiveAnswerGuard() throws Exception {
        var turn = turn();
        var permitted = new AtomicBoolean(true);
        var answerGuard = new AtomicReference<BooleanSupplier>();
        GroupDialogueVideoIntent.submit(turn.store(), turn.bound(), turn.posted(), turn.maid(), permitted::get,
                (id, guard) -> {
                    assertEquals(turn.key(), id);
                    assertEquals(GroupDialogueVideoIntent.State.SUBMISSION_UNKNOWN, turn.state());
                    answerGuard.set(guard);
                    return true;
                });
        assertEquals(GroupDialogueVideoIntent.State.INVITATION_SUBMITTED, turn.state());
        assertTrue(answerGuard.get().getAsBoolean());
        permitted.set(false);
        assertFalse(answerGuard.get().getAsBoolean());
        GroupDialogueVideoIntent.submit(new GroupChatStore(turn.root()), turn.bound(), turn.posted(), turn.maid(),
                () -> true, (id, guard) -> { throw new AssertionError("Duplicate offer"); });
    }

    @Test
    public void deniedStaleAndWrongOwnerNeverReachOffer() throws Exception {
        var turn = turn();
        GroupDialogueVideoIntent.Invitation unexpected = (id, guard) -> { throw new AssertionError("Unexpected offer"); };
        var wrongOwner = new Member(turn.maid().actor(), "Maid", UUID.randomUUID());
        GroupDialogueVideoIntent.submit(turn.store(), turn.bound(), turn.posted(), wrongOwner, () -> true, unexpected);
        assertTrue(turn.store().videoOutletReceipts(turn.bound().group(), turn.bound().cycle().id()).isEmpty());
        GroupDialogueVideoIntent.submit(turn.store(), turn.bound(), turn.posted(), turn.maid(), () -> false, unexpected);
        assertEquals(GroupDialogueVideoIntent.State.REJECTED, turn.state());

        var stale = turn();
        stale.store().send(stale.bound().group(), stale.owner().actor(), null, UUID.randomUUID(), "New topic");
        GroupDialogueVideoIntent.submit(stale.store(), stale.bound(), stale.posted(), stale.maid(), () -> true, unexpected);
        assertTrue(stale.store().videoOutletReceipts(stale.bound().group(), stale.bound().cycle().id()).isEmpty());
    }

    @Test
    public void unknownOutcomeIsNeverReofferedAfterReopening() throws Exception {
        var turn = turn();
        assertThrows(IllegalStateException.class, () -> GroupDialogueVideoIntent.submit(turn.store(), turn.bound(),
                turn.posted(), turn.maid(), () -> true, (id, guard) -> { throw new IllegalStateException(); }));
        GroupDialogueVideoIntent.submit(new GroupChatStore(turn.root()), turn.bound(), turn.posted(), turn.maid(),
                () -> true, (id, guard) -> { throw new AssertionError("Unknown outcome was retried"); });
        assertEquals(GroupDialogueVideoIntent.State.SUBMISSION_UNKNOWN, turn.state());
    }

    private Turn turn() throws Exception {
        var root = worlds.newFolder().toPath();
        var store = new GroupChatStore(root);
        var owner = new Member(Actor.player(UUID.randomUUID()), "Owner", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", owner.actor().id());
        var group = store.create(owner, UUID.randomUUID(), "Group", List.of(maid.actor()), actor -> maid).group().id();
        var source = store.send(group, owner.actor(), null, UUID.randomUUID(), "Question").message();
        store.startHighProfile(store.dialogueSnapshot(group), source, List.of(maid.actor()));
        var request = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(group), maid.actor(), UUID.randomUUID(), request, source);
        var posted = store.send(group, maid.actor(), maid.owner(), request, "Reply", List.of(),
                GroupChatStore.archiveId(group, source.sequence()), null, bound, false).message();
        return new Turn(root, store, owner, maid, bound, posted);
    }

    private record Turn(java.nio.file.Path root, GroupChatStore store, Member owner, Member maid,
                        GroupDialogueCycle.Snapshot bound, Message posted) {
        UUID key() {
            return GroupDialogueVideoIntent.key(bound.group(), bound.cycle().id(), maid);
        }

        GroupDialogueVideoIntent.State state() throws java.io.IOException {
            return store.videoOutletReceipts(bound.group(), bound.cycle().id()).get(0).state();
        }
    }
}

