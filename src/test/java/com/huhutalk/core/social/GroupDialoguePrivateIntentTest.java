package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.MessageType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupDialoguePrivateIntentTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void acceptsOnlyBoundedTextWithoutModelSelectedTarget() {
        assertEquals("secret", GroupDialoguePrivateIntent.parse(
                "{\"private_owner\":{\"text\":\"secret\"}}").text());
        assertNull(GroupDialoguePrivateIntent.parse("{\"private_owner\":{\"text\":\"secret\",\"owner\":\"other\"}}"));
        assertNull(GroupDialoguePrivateIntent.parse("{\"private_owner\":{\"text\":true}}"));
        assertNull(GroupDialoguePrivateIntent.parse("{\"private_owner\":{\"text\":\"" + "x".repeat(241) + "\"}}"));
        assertEquals("{\"mode\":\"public\",\"text\":\"hello\"}", GroupDialoguePrivateIntent.publicReply(
                "{\"mode\":\"public\",\"text\":\"hello\",\"private_owner\":{\"text\":\"secret\"}}"));
    }

    @Test public void outletRequiresExplicitGroupSetting() throws Exception {
        var root = temporary.getRoot().toPath();
        UUID group = UUID.randomUUID();
        assertFalse(GroupChatSchedulingSettings.load(root, true).privateOutlet(group));
        var file = root.resolve("huhutalk_group_scheduling.json");
        var document = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var groups = new com.google.gson.JsonArray();
        groups.add(group.toString());
        document.add("privateOutletGroups", groups);
        Files.writeString(file, document.toString());
        var settings = GroupChatSchedulingSettings.load(root, false);
        assertTrue(settings.privateOutlet(group));
        assertFalse(settings.privateOutlet(UUID.randomUUID()));
    }

    @Test public void closedOutletPersistsRejectionOnlyAfterMatchingPublicCommit() throws Exception {
        var root = temporary.getRoot().toPath();
        var store = new GroupChatStore(root);
        var player = new Member(Actor.player(UUID.randomUUID()), "Player", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", player.actor().id());
        var group = store.create(player, UUID.randomUUID(), "Dialogue", List.of(maid.actor()), actor -> maid)
                .group().id();
        var prompt = store.send(group, player.actor(), null, UUID.randomUUID(), "Prompt").message();
        var cycle = store.startHighProfile(store.dialogueSnapshot(group), prompt, List.of(maid.actor()));
        var request = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(group), maid.actor(), UUID.randomUUID(),
                request, prompt);
        var posted = store.send(group, maid.actor(), maid.owner(), request, "Public reply", List.of(),
                GroupChatStore.archiveId(group, prompt.sequence()), null, bound).message();
        var intent = new GroupDialoguePrivateIntent("secret");

        GroupDialoguePrivateIntent.deliver(null, store, store.dialogueSnapshot(group), posted, maid, null, intent, false);
        assertTrue(store.privateOutletLedger(group, cycle.id()).receipts().isEmpty());
        GroupDialoguePrivateIntent.deliver(null, store, bound, posted, maid, null, intent, false);
        var reopened = new GroupChatStore(root);
        GroupDialoguePrivateIntent.deliver(null, reopened, bound, posted, maid, null, intent, true);
        var rejected = GroupDialoguePrivateIntent.State.REJECTED;
        var key = GroupDialoguePrivateIntent.key(group, cycle.id(), maid.actor(), maid.owner());
        assertEquals(List.of(new GroupDialoguePrivateIntent.Receipt(key, maid.actor(), posted.sequence(), rejected)),
                reopened.privateOutletLedger(group, cycle.id()).receipts());

        var history = reopened.publicAuthorizedHistory(group, maid, owner -> true);
        var snapshot = reopened.dialogueSnapshot(group);
        assertEquals(List.of(new GroupDialoguePrivateIntent.Status(posted.sequence(), rejected)),
                GroupDialoguePrivateIntent.visible(null, reopened, snapshot, history, false));
        assertTrue(GroupDialoguePrivateIntent.visible(null, reopened, snapshot,
                new GroupChatStore.AuthorizedHistory(history.committedThrough(), List.of()), false).isEmpty());
        reopened.transitionDialogue(group, snapshot, GroupDialogueCycle.State.ENDED);
        assertTrue(GroupDialoguePrivateIntent.visible(null, reopened, reopened.dialogueSnapshot(group),
                history, false).isEmpty());
    }

    @Test public void visibleSourceRequiresMatchingGroupRoundAndAuthorForEveryState() {
        var player = new Member(Actor.player(UUID.randomUUID()), "Player", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", player.actor().id());
        var roster = new Group(UUID.randomUUID(), "Dialogue", List.of(player, maid));
        var other = new Group(UUID.randomUUID(), "Other", roster.members());
        var cycle = UUID.randomUUID();
        var key = GroupDialoguePrivateIntent.key(roster.id(), cycle, maid.actor(), maid.owner());
        var history = new GroupChatStore.AuthorizedHistory(7, List.of(new GroupChatStore.HistoryLine(
                maid.actor(), maid.name(), 7, 1, MessageType.TEXT, "Public", null)));
        var wrongAuthor = new GroupChatStore.AuthorizedHistory(7, List.of(new GroupChatStore.HistoryLine(
                player.actor(), player.name(), 7, 1, MessageType.TEXT, "Public", null)));
        for (var state : GroupDialoguePrivateIntent.State.values()) {
            var receipt = new GroupDialoguePrivateIntent.Receipt(key, maid.actor(), 7, state);
            assertTrue(GroupDialoguePrivateIntent.visibleSource(roster, cycle, receipt, history));
            assertFalse(GroupDialoguePrivateIntent.visibleSource(other, cycle, receipt, history));
            assertFalse(GroupDialoguePrivateIntent.visibleSource(roster, UUID.randomUUID(), receipt, history));
            assertFalse(GroupDialoguePrivateIntent.visibleSource(roster, cycle, receipt, wrongAuthor));
        }
    }

    @Test public void reopensReceiptWithoutBodyAndKeepsStableOwnerScopedKey() throws Exception {
        var root = temporary.getRoot().toPath();
        UUID group = UUID.randomUUID();
        UUID cycle = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        Actor maid = Actor.maid(UUID.randomUUID());
        UUID key = GroupDialoguePrivateIntent.key(group, cycle, maid, owner);
        assertEquals(key, GroupDialoguePrivateIntent.key(group, cycle, maid, owner));
        assertNotEquals(key, GroupDialoguePrivateIntent.key(group, cycle, maid, UUID.randomUUID()));
        var receipt = new GroupDialoguePrivateIntent.Receipt(key, maid, 7,
                GroupDialoguePrivateIntent.State.ARCHIVE_UNKNOWN);
        new GroupChatStore(root).writePrivateOutletLedger(group,
                new GroupDialoguePrivateIntent.Ledger(cycle, List.of(receipt)));
        var reopened = new GroupChatStore(root);
        assertEquals(List.of(receipt), reopened.privateOutletLedger(group, cycle).receipts());
        assertTrue(reopened.privateOutletLedger(group, UUID.randomUUID()).receipts().isEmpty());
        try (var paths = Files.walk(root)) {
            var file = paths.filter(Files::isRegularFile).findFirst().orElseThrow();
            String saved = Files.readString(file);
            assertFalse(saved.contains("text"));
            assertFalse(saved.contains(owner.toString()));
        }
    }
}
