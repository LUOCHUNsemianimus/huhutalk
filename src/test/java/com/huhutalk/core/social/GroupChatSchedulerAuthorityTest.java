package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupChatSchedulerAuthorityTest {
    @Test
    public void savedScopeBindsOnlyEligibleActorsToTheLatestPublicInput() throws Exception {
        var world = java.nio.file.Files.createTempDirectory("ordinary-scope-test");
        var store = new GroupChatStore(world);
        var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Player", null);
        var first = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "First", player.actor().id());
        var second = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Second", player.actor().id());
        var group = store.create(player, UUID.randomUUID(), "Group", List.of(first.actor(), second.actor()),
                actor -> actor.equals(first.actor()) ? first : second).group();
        var id = group.id();
        var old = store.send(id, player.actor(), null, UUID.randomUUID(), "Old input").message();
        var stale = store.dialogueSnapshot(id);
        var current = store.send(id, player.actor(), null, UUID.randomUUID(), "Latest input");
        assertTrue(GroupChatScheduler.directorTrigger(current, player.actor().id()));
        GroupChatSchedulingSettings.updateOrdinaryScope(world, id, 0, GroupOrdinaryParticipationPayloads.OrdinaryMode.SELECTED,
                List.of(first.actor().id()));
        var scope = GroupChatSchedulingSettings.ordinaryScope(world, id);
        var roster = group.members().stream().map(GroupChat.Member::actor)
                .filter(actor -> actor.kind() == GroupChat.Kind.MAID && scope.includes(actor.id())).toList();
        assertEquals(List.of(first.actor()), roster);
        var snapshot = store.dialogueSnapshot(id);
        assertThrows(IllegalStateException.class, () -> store.startOrdinaryContext(stale, old, roster, 1, 1, 1));
        var cycle = store.startOrdinaryContext(snapshot, current.message(), roster, 1, 1, 1);
        var expected = new GroupDialogueCycle.Snapshot(id, cycle, snapshot.ledgerThrough());
        var request = UUID.randomUUID();
        var operation = UUID.randomUUID();
        assertThrows(SecurityException.class, () -> store.bindOrdinaryReply(
                expected, second.actor(), operation, request, current.message(), current.message().sequence()));
        var binding = store.bindOrdinaryReply(expected, first.actor(), operation, request,
                current.message(), current.message().sequence());
        var result = GroupChatScheduler.commitOrdinaryResult(store, binding, first, request, operation,
                "Answer to latest input", List.of());
        assertEquals(current.message().sequence(), result.messages().get(0).message().quote().sequence());

        GroupChatSchedulingSettings.updateOrdinaryScope(world, id, scope.version(),
                GroupOrdinaryParticipationPayloads.OrdinaryMode.ALL, List.of());
        var all = GroupChatSchedulingSettings.ordinaryScope(world, id);
        assertTrue(all.includes(first.actor().id()));
        assertTrue(all.includes(second.actor().id()));
    }

    @Test
    public void ordinaryFirstReplyPersistsChosenPublicQuoteAndClosesCycle() throws Exception {
        var world = java.nio.file.Files.createTempDirectory("ordinary-reply-test");
        var store = new GroupChatStore(world);
        var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Player", null);
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Maid", player.actor().id());
        var group = store.create(player, UUID.randomUUID(), "Group", List.of(maid.actor()), ignored -> maid).group().id();
        var quote = store.send(group, player.actor(), null, UUID.randomUUID(), "Earlier context").message();
        var source = store.send(group, player.actor(), null, UUID.randomUUID(), "Current question").message();
        var expected = store.dialogueSnapshot(group);
        var cycle = store.startOrdinaryContext(expected, source, List.of(maid.actor()), 2, 2, 3);
        var request = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var binding = store.bindOrdinaryReply(new GroupDialogueCycle.Snapshot(group, cycle, expected.ledgerThrough()),
                maid.actor(), operation, request, source, quote.sequence());
        var bubbles = GroupTextDirector.replyBubbles("""
                {"mode":"public","messages":[{"type":"text","text":"One answer"},
                {"type":"sticker","id":"unoffered"},{"type":"text","text":"Second answer"}]}
                """);
        assertThrows(SecurityException.class, () -> store.sendOrdinaryFirstReply(
                binding, maid.actor(), maid.owner(), request, UUID.randomUUID(), bubbles));
        assertThrows(IllegalArgumentException.class, () -> store.sendOrdinaryFirstReply(
                binding, maid.actor(), maid.owner(), request, operation, List.of("Valid first", " ")));
        assertEquals(source.sequence(), store.dialogueSnapshot(group).ledgerThrough());

        var batch = store.sendOrdinaryFirstReply(binding, maid.actor(), maid.owner(), request, operation, bubbles);
        assertEquals(List.of("One answer", "Second answer"), batch.stream().map(row -> row.message().text()).toList());
        var sent = batch.get(0);
        assertEquals(source.sequence() + 1, sent.message().sequence());
        assertEquals(source.sequence() + 2, batch.get(1).message().sequence());
        assertNull(batch.get(1).message().quote());
        assertTrue(sent.appended());
        assertEquals(quote.sequence(), sent.message().quote().sequence());
        assertEquals(player.actor(), sent.quotedSender());
        var reopened = new GroupChatStore(world);
        var completed = reopened.dialogueSnapshot(group);
        assertEquals(cycle.id(), completed.cycle().id());
        assertEquals(1, completed.cycle().successfulTurns());
        assertEquals(GroupDialogueCycle.State.ENDED, completed.cycle().state());
        assertEquals(source.sequence() + 2, completed.ledgerThrough());
        assertFalse(reopened.sendOrdinaryFirstReply(binding, maid.actor(), maid.owner(), request,
                operation, bubbles).get(0).appended());
        assertThrows(IllegalStateException.class, () -> reopened.sendOrdinaryFirstReply(binding,
                maid.actor(), maid.owner(), request, operation, List.of("One answer", "Different second answer")));
        assertThrows(IllegalStateException.class, () -> reopened.sendOrdinaryFirstReply(binding,
                maid.actor(), maid.owner(), request, operation, List.of("One answer")));
        assertEquals(source.sequence() + 2, reopened.dialogueSnapshot(group).ledgerThrough());

        var next = reopened.send(group, player.actor(), null, UUID.randomUUID(), "Next question").message();
        var beforeNext = reopened.dialogueSnapshot(group);
        var nextCycle = reopened.startOrdinaryContext(beforeNext, next, List.of(maid.actor()), 2, 2, 3);
        var nextRequest = UUID.randomUUID();
        var nextBinding = reopened.bindOrdinaryReply(
                new GroupDialogueCycle.Snapshot(group, nextCycle, beforeNext.ledgerThrough()), maid.actor(),
                UUID.randomUUID(), nextRequest, next, quote.sequence());
        var stale = new GroupDialogueCycle.Snapshot(group, nextBinding.cycle(), nextBinding.ledgerThrough() - 1);
        assertThrows(IllegalStateException.class, () -> reopened.sendOrdinaryFirstReply(stale,
                maid.actor(), maid.owner(), nextRequest, nextBinding.cycle().paymentOperation(), bubbles));
        reopened.clear(group, player.actor(), quote.sequence());
        assertThrows(SecurityException.class, () ->
                reopened.sendOrdinaryFirstReply(nextBinding, maid.actor(), maid.owner(), nextRequest,
                        nextBinding.cycle().paymentOperation(), List.of("Hidden first", "Hidden second")));
        assertEquals(next.sequence(), reopened.dialogueSnapshot(group).ledgerThrough());
    }

    @Test
    public void plainReplyIsOneBubbleAndInvalidStructuredRepliesStayOut() {
        assertEquals(List.of("One plain answer."), GroupTextDirector.replyBubbles(" One plain answer. "));
        assertEquals(List.of(), GroupTextDirector.replyBubbles(
                "{\"messages\":[{\"type\":\"text\",\"text\":\"First\"},{\"type\":\"file\"}]}"));
        assertEquals(List.of(), GroupTextDirector.replyBubbles(
                "{\"mode\":\"private\",\"messages\":[{\"type\":\"text\",\"text\":\"Private\"}]}"));
    }

    @Test
    public void newerPlayerMessageDisplacesJudgmentAndLateCleanupPreservesSuccessor() throws Exception {
        var store = new GroupChatStore(java.nio.file.Files.createTempDirectory("judgment-priority-test"));
        var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Player", null);
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Maid", player.actor().id());
        var group = store.create(player, UUID.randomUUID(), "Group", List.of(maid.actor()), ignored -> maid).group().id();
        var event = UUID.randomUUID();
        var first = store.send(group, player.actor(), null, event, "First question");
        var old = new GroupChatScheduler.Judgment(null, null, first, null, 0);
        var active = new java.util.HashMap<>(java.util.Map.of(group, old));

        var repeated = store.send(group, player.actor(), null, event, "First question");
        assertFalse(repeated.appended());
        GroupChatScheduler.retireOlderJudgment(active, repeated, player.actor().id());
        GroupChatScheduler.retireOlderJudgment(active, first, player.actor().id());
        assertSame(old, active.get(group));

        var next = store.send(group, player.actor(), null, UUID.randomUUID(), "Next question");
        GroupChatScheduler.retireOlderJudgment(active, next, player.actor().id());
        assertTrue(GroupChatScheduler.directorTrigger(next, player.actor().id()));
        var successor = new GroupChatScheduler.Judgment(null, null, next, null, 0);
        assertNull(active.putIfAbsent(group, successor));
        assertFalse(active.remove(group, old));
        assertSame(successor, active.get(group));

        var explicit = store.send(group, player.actor(), null, UUID.randomUUID(), "Maid, hello");
        assertFalse(GroupChatScheduler.directorTrigger(explicit, player.actor().id()));
        GroupChatScheduler.retireOlderJudgment(active, explicit, player.actor().id());
        assertFalse(active.containsKey(group));
    }

    @Test
    public void sponsoredTriggerExcludesPersonalAndReplayedMessages() {
        var player = GroupChat.Actor.player(UUID.randomUUID());
        var maid = new GroupChat.Actor(GroupChat.Kind.MAID, UUID.randomUUID());
        var group = new GroupChat.Group(UUID.randomUUID(), "Group", List.of(
                new GroupChat.Member(player, "Player", null),
                new GroupChat.Member(maid, "Maid", player.id())));
        var message = new GroupChat.Message(1, player, "Hello everyone", 0);
        var publicText = new GroupChatStore.Sent(group, message, true, false, Set.of(), Set.of());
        assertTrue(GroupChatScheduler.directorTrigger(publicText, player.id()));
        assertFalse(GroupChatScheduler.directorTrigger(publicText, UUID.randomUUID()));
        assertFalse(GroupChatScheduler.directorTrigger(
                new GroupChatStore.Sent(group, message, false, false, Set.of(), Set.of()), player.id()));
        var explicit = new GroupChatStore.Sent(group, message, true, false, Set.of(maid), Set.of());
        assertEquals(maid, GroupChatScheduler.admittedTarget(explicit).orElseThrow());
        assertFalse(GroupChatScheduler.directorTrigger(explicit, player.id()));
        var named = new GroupChatStore.Sent(group, new GroupChat.Message(2, player, "Maid, hello", 0),
                true, false, Set.of(), Set.of());
        assertEquals(maid, GroupChatScheduler.admittedTarget(named).orElseThrow());
        assertFalse(GroupChatScheduler.directorTrigger(named, player.id()));
    }
}
