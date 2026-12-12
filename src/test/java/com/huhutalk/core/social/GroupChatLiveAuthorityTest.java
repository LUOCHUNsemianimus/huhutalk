package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.huhutalk.core.social.GroupDialogueScheduler.*;

import static org.junit.Assert.*;

public class GroupChatLiveAuthorityTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void persistedTextSelectsOneMaidAndReplayDoesNotReadmit() throws Exception {
        var player = new Member(Actor.player(UUID.randomUUID()), "Player", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Alice", player.actor().id());
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var group = store.create(player, UUID.randomUUID(), "Group", List.of(maid.actor()), ignored -> maid).group().id();
        var clientId = UUID.randomUUID();
        var sent = store.send(group, player.actor(), null, clientId, "Alice: hello");
        assertEquals(Optional.of(maid.actor()), GroupChatScheduler.admittedTarget(sent));
        assertTrue(GroupChatScheduler.admittedTarget(
                store.send(group, player.actor(), null, clientId, "Alice: hello")).isEmpty());

        var event = new Event(Source.GROUP_MESSAGE, sent.message().sequence());
        var target = Optional.of(maid.actor().id());
        var scope = new Scope(group, Optional.empty());
        var request = new Request(UUID.randomUUID(), scope, player.actor().id(), event, Trigger.EXPLICIT, target);
        assertTrue(GroupChatScheduler.matches(request, request, Stage.REPLY, maid.actor().id()));
        assertFalse(GroupChatScheduler.matches(request, request, Stage.SUMMARY, maid.actor().id()));
        assertFalse(GroupChatScheduler.matches(request, request, Stage.REPLY, UUID.randomUUID()));
        var copy = new Request(request.id(), scope, request.player(), event, request.trigger(), target);
        assertFalse(GroupChatScheduler.matches(request, copy, Stage.REPLY, maid.actor().id()));
        var wrongGroup = new Request(request.id(), new Scope(UUID.randomUUID(), Optional.empty()),
                request.player(), event, request.trigger(), target);
        assertFalse(GroupChatScheduler.matches(request, wrongGroup, Stage.REPLY, maid.actor().id()));
    }

    @Test
    public void persistedBindingAllowsOneQuotedReplyAndRejectsStaleCallbacks() throws Exception {
        var root = temporary.newFolder().toPath();
        var player = new Member(Actor.player(UUID.randomUUID()), "Player", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Alice", player.actor().id());
        var store = new GroupChatStore(root);
        var group = store.create(player, UUID.randomUUID(), "Group", List.of(maid.actor()), ignored -> maid).group().id();
        var sent = store.send(group, player.actor(), null, UUID.randomUUID(), "Alice: hello");
        var request = new Request(UUID.randomUUID(), new Scope(group, Optional.empty()), player.actor().id(),
                new Event(Source.GROUP_MESSAGE, sent.message().sequence()), Trigger.EXPLICIT, Optional.of(maid.actor().id()));
        assertTrue(GroupChatScheduler.currentDialogue(store, sent, maid.actor(), request, null));
        var operation = UUID.randomUUID();
        var binding = store.startLiveDialogue(store.dialogueSnapshot(group), request.id(),
                sent.message(), maid.actor(), operation);
        var reopened = new GroupChatStore(root);
        assertEquals(operation, reopened.dialogueSnapshot(group).cycle().paymentOperation());
        assertTrue(GroupChatScheduler.currentDialogue(reopened, sent, maid.actor(), request, binding));
        assertFalse(GroupChatScheduler.currentDialogue(reopened, sent, maid.actor(), request, null));

        var quote = GroupChatStore.archiveId(group, sent.message().sequence());
        var reply = reopened.send(group, maid.actor(), maid.owner(), request.id(), "Hello", List.of(), quote, null, binding);
        assertTrue(reply.appended());
        assertEquals(quote, reply.message().quote().id());
        assertEquals(GroupDialogueCycle.State.ENDED, reopened.dialogueSnapshot(group).cycle().state());
        assertFalse(GroupChatScheduler.currentDialogue(reopened, sent, maid.actor(), request, binding));
        assertFalse(reopened.send(group, maid.actor(), maid.owner(), request.id(), "Hello", List.of(), quote, null, binding).appended());

        var next = reopened.send(group, player.actor(), null, UUID.randomUUID(), "Alice: again");
        var nextRequest = new Request(UUID.randomUUID(), request.scope(), request.player(),
                new Event(Source.GROUP_MESSAGE, next.message().sequence()), Trigger.EXPLICIT, request.targetMaid());
        var pending = reopened.startLiveDialogue(reopened.dialogueSnapshot(group), nextRequest.id(),
                next.message(), maid.actor(), UUID.randomUUID());
        reopened.remove(group, player.actor(), maid.actor());
        assertFalse(GroupChatScheduler.currentDialogue(reopened, next, maid.actor(), nextRequest, pending));
        assertEquals(next.message(), reopened.latestMessage(group));
    }

    @Test
    public void textSettingReplacementAndDisableRevokeCurrentTurn() throws Exception {
        var root = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var initial = GroupChatSchedulingSettings.load(root, false).textSnapshot(group);
        GroupChatSchedulingSettings.updateTextOverride(root, group, initial,
                new com.huhutalk.common.chat.GroupChat.TextProfile(1, 1));
        var enabled = GroupChatSchedulingSettings.load(root, false);
        var admitted = enabled.textSnapshot(group);
        assertTrue(GroupChatScheduler.currentSettings(enabled, group, maid, admitted));
        GroupChatSchedulingSettings.updateTextOverride(root, group, admitted,
                new com.huhutalk.common.chat.GroupChat.TextProfile(1, 2));
        var replaced = GroupChatSchedulingSettings.load(root, false);
        assertFalse(GroupChatScheduler.currentSettings(replaced, group, maid, admitted));
        var replacement = replaced.textSnapshot(group);
        var file = root.resolve("huhutalk_group_scheduling.json");
        var document = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonObject();
        var disabled = new com.google.gson.JsonArray();
        disabled.add(group.toString());
        document.add("disabledGroups", disabled);
        java.nio.file.Files.writeString(file, document.toString());
        assertFalse(GroupChatScheduler.currentSettings(
                GroupChatSchedulingSettings.load(root, false), group, maid, replacement));
    }

    @Test
    public void directAddressRequiresAnUnambiguousMaid() {
        var player = UUID.randomUUID();
        var maid = Actor.maid(UUID.randomUUID());
        var contact = new Member(maid, "Alice", player);
        var owner = new Member(Actor.player(player), "Owner", null);
        assertEquals(Optional.of(maid), GroupChatScheduler.directMaid("Hi, Alice: hello", List.of(contact, owner)));
        assertEquals(Optional.of(maid), GroupChatScheduler.directMaid("＠Alice hello", List.of(contact, owner)));
        assertEquals(Optional.empty(), GroupChatScheduler.directMaid("Alice-like", List.of(contact, owner)));
        var renamedOwner = new Member(owner.actor(), "Alice", null);
        assertEquals(Optional.empty(), GroupChatScheduler.directMaid("Alice: hello", List.of(contact, renamedOwner)));
        assertEquals(Optional.empty(), GroupChatScheduler.directMaid("Alice: hello", List.of(renamedOwner)));
    }
}
