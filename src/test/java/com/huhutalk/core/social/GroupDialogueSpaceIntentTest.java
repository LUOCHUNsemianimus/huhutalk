package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.network.GroupMediaOutletPayloads;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupDialogueSpaceIntentTest {
    @Rule public TemporaryFolder worlds = new TemporaryFolder();

    @Test public void requiresBooleanAndPreservesOtherOutlets() {
        for (String value : List.of("true", "false", "\"true\"", "1", "null", "{\"text\":\"injected\"}")) {
            var envelope = GroupDialoguePrivateIntent.envelope("""
                    {"mode":"public","text":"Public","private_owner":{"text":"Private"},"video_owner":true,"space_owner":%s}
                    """.formatted(value));
            assertEquals(value.equals("true"), GroupDialogueSpaceIntent.takeFlag(envelope));
            assertFalse(envelope.has("space_owner"));
            assertTrue(GroupDialogueVideoIntent.takeFlag(envelope));
            assertEquals("Private", GroupDialoguePrivateIntent.take(envelope).text());
            assertEquals("Public", GroupChatScheduler.publicOpeningText(envelope.toString()));
        }
    }

    @Test public void committedReplyPublishesOnceAndRespectsOwnerHistoryAndTempo() throws Exception {
        var root = worlds.newFolder().toPath();
        var store = new GroupChatStore(root);
        var player = Actor.player(UUID.randomUUID());
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", player.id());
        var group = store.create(new Member(player, "Owner", null), UUID.randomUUID(), "Group",
                List.of(maid.actor()), actor -> maid).group().id();
        for (int round = 0; round < 4; round++) {
            var source = store.send(group, player, null, UUID.randomUUID(), "Question").message();
            store.startHighProfile(store.dialogueSnapshot(group), source, List.of(maid.actor()));
            var request = UUID.randomUUID();
            var bound = store.bindDialogueReply(store.dialogueSnapshot(group), maid.actor(), UUID.randomUUID(),
                    request, source);
            var posted = store.send(group, maid.actor(), maid.owner(), request, "Reply", List.of(),
                    GroupChatStore.archiveId(group, source.sequence()), null, bound, false).message();
            if (round == 1) assertTrue(store.changeSpaceOutlet(group, maid.actor().id(), maid.owner(), false, true));
            if (round == 3) store.clear(group, player, source.sequence());
            var post = UUID.randomUUID();
            int currentRound = round;
            GroupDialogueSpaceIntent.submit(store, bound, posted, maid, source, event -> {
                assertTrue(currentRound == 1 || currentRound == 2);
                return store.tryClaimOutletTempo(group, GroupMediaOutletPayloads.Kind.SPACE, 100, 10)
                        ? Optional.of(post) : Optional.empty();
            });
            var reopened = new GroupChatStore(root);
            var receipts = reopened.spaceOutletReceipts(group, bound.cycle().id());
            assertEquals(1, receipts.size());
            assertEquals(round == 1 ? GroupDialogueSpaceIntent.State.PUBLISHED : GroupDialogueSpaceIntent.State.REJECTED,
                    receipts.get(0).state());
            assertEquals(round == 1 ? post : null, receipts.get(0).postId());
            GroupDialogueSpaceIntent.submit(reopened, bound, posted, maid, source, event -> {
                throw new AssertionError("Duplicate publication");
            });
            if (round < 3) store.transitionDialogue(group, store.dialogueSnapshot(group), GroupDialogueCycle.State.ENDED);
        }
    }
}
