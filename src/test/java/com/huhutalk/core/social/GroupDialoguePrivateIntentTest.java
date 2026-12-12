package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.List;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GroupDialoguePrivateIntentTest {
    @Rule public TemporaryFolder worlds = new TemporaryFolder();

    @Test
    public void committedHighProfileReplyClearsPendingFieldsAndStillAuthorizesOwnerOutlet() throws Exception {
        var store = new GroupChatStore(worlds.newFolder().toPath());
        var owner = new Member(Actor.player(UUID.randomUUID()), "Owner", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", owner.actor().id());
        var group = store.create(owner, UUID.randomUUID(), "Test", List.of(maid.actor()), actor -> maid).group().id();
        var source = store.send(group, owner.actor(), null, UUID.randomUUID(), "Source question").message();
        store.startHighProfile(store.dialogueSnapshot(group), source, List.of(maid.actor()));
        var request = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(group), maid.actor(), UUID.randomUUID(), request, source);
        assertFalse(GroupDialoguePrivateIntent.committed(store, bound, source, maid));

        var posted = store.send(group, maid.actor(), maid.owner(), request, "Reply", List.of(),
                GroupChatStore.archiveId(group, source.sequence()), null, bound, false).message();
        assertNull(store.dialogueSnapshot(group).cycle().paymentOperation());
        assertTrue(GroupDialoguePrivateIntent.committed(store, bound, posted, maid));

        store.send(group, owner.actor(), null, UUID.randomUUID(), "New topic");
        assertFalse(GroupDialoguePrivateIntent.committed(store, bound, posted, maid));
    }

    @Test
    public void separatesPublicReplyFromOwnerText() {
        var envelope = GroupDialoguePrivateIntent.envelope("""
                {"mode":"public","text":"Public reply","private_owner":{"text":" Owner only "}}
                """);
        assertEquals("Owner only", GroupDialoguePrivateIntent.take(envelope).text());
        assertFalse(envelope.toString().contains("Owner only"));
        assertEquals("Public reply", GroupChatScheduler.publicOpeningText(envelope.toString()));
    }

    @Test
    public void rejectsExtraParametersAndSuppressesPrivateTextEcho() {
        var envelope = GroupDialoguePrivateIntent.envelope("""
                {"mode":"public","text":"Echo: Owner only","messages":["Owner only"],
                 "private_owner":{"text":"Owner only","recipient":"other","video":true}}
                """);
        assertNull(GroupDialoguePrivateIntent.take(envelope));
        assertEquals("", GroupChatScheduler.publicOpeningText(envelope.toString()));
        assertFalse(envelope.toString().contains("Owner only"));
    }

    @Test
    public void boundsOwnerText() {
        var envelope = GroupDialoguePrivateIntent.envelope(
                "{\"private_owner\":{\"text\":\"" + "a".repeat(241) + "\"}}");
        assertNull(GroupDialoguePrivateIntent.take(envelope));
    }

    @Test
    public void stableKeyBindsTheGroupCycleMaidAndOwner() {
        var group = UUID.randomUUID();
        var cycle = UUID.randomUUID();
        var actor = Actor.maid(UUID.randomUUID());
        var member = new Member(actor, "Maid", UUID.randomUUID());
        var id = GroupDialoguePrivateIntent.key(group, cycle, member);
        assertEquals(id, GroupDialoguePrivateIntent.key(group, cycle, member));
        assertNotEquals(id, GroupDialoguePrivateIntent.key(group, cycle,
                new Member(actor, "Maid", UUID.randomUUID())));
        assertNotEquals(id, GroupDialoguePrivateIntent.key(UUID.randomUUID(), cycle, member));
    }
}
