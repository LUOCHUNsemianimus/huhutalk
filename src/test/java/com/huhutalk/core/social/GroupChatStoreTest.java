package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupChatStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private final Member alice = player("Alice");
    private final Member bob = player("Bob");
    private final Member outsider = player("Outsider");
    private final Member first = maid("First", alice);
    private final Member second = maid("Second", bob);

    @Test public void groupNamesAndNicknamesPersistFromLegacyDocumentsWithoutChangingMentionIdentity() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID creation = UUID.randomUUID();
        var selected = List.of(bob.actor());
        UUID id = store.create(alice, creation, "Original", selected, ignored -> bob).group().id();
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var legacy = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        legacy.remove("creationName");
        Files.writeString(file, legacy.toString());

        assertThrows(SecurityException.class, () -> store.updateName(id, bob.actor(), "Forged", true));
        assertThrows(SecurityException.class, () -> store.updateName(id, outsider.actor(), "Forged", false));
        assertThrows(IllegalArgumentException.class, () -> store.updateName(id, bob.actor(), "  ", false));
        assertThrows(IllegalArgumentException.class, () -> store.updateName(id, alice.actor(),
                "a".repeat(GroupChat.MAX_NAME + 1), true));
        assertTrue(store.updateName(id, alice.actor(), "Renamed", true).changed());
        assertTrue(store.updateName(id, bob.actor(), "  Nickname  ", false).changed());
        assertFalse(store.updateName(id, bob.actor(), "Nickname", false).changed());

        var reopened = new GroupChatStore(world);
        var loaded = reopened.history(id, bob.actor(), null, 0).group();
        assertEquals("Renamed", loaded.name());
        assertEquals("Nickname", loaded.member(bob.actor()).name());
        assertEquals(alice.name(), loaded.member(alice.actor()).name());
        assertEquals(loaded, reopened.create(alice, creation, "Original", selected, ignored -> failResolve()).group());
        var sent = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "@Nickname!",
                List.of(new Mention(bob.actor(), 0)));
        assertTrue(sent.targets().contains(bob.actor()));
    }

    @Test public void groupMediaSharesHistoryWithTextAndEnforcesCurrentMembershipAndMessageIdentity() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = store.create(alice, UUID.randomUUID(), "Media", List.of(bob.actor()), ignored -> bob).group().id();
        UUID other = store.create(alice, UUID.randomUUID(), "Other", List.of(bob.actor()), ignored -> bob).group().id();
        var pngOut = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", pngOut));
        byte[] png = pngOut.toByteArray();
        ByteBuffer wav = ByteBuffer.allocate(44 + 3200).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(wav.capacity() - 8);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000);
        wav.putShort((short) 2).putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(3200);
        var text = store.send(group, alice.actor(), null, UUID.randomUUID(), "Text").message();
        var sticker = store.sendMedia(group, alice.actor(), UUID.randomUUID(), GroupChat.MessageType.STICKER, "", png).message();
        UUID request = UUID.randomUUID();
        var picture = store.sendMedia(group, alice.actor(), request, GroupChat.MessageType.IMAGE, "Caption", png).message();
        var recording = store.sendMedia(group, bob.actor(), UUID.randomUUID(), GroupChat.MessageType.VOICE, "", wav.array()).message();

        var reopened = new GroupChatStore(world);
        assertEquals(List.of(text, sticker, picture, recording), reopened.history(group, bob.actor(), null, 0).messages());
        assertArrayEquals(png, reopened.readMedia(group, bob.actor(), sticker.sequence(), sticker.attachment()).bytes());
        assertArrayEquals(png, reopened.readMedia(group, bob.actor(), picture.sequence(), picture.attachment()).bytes());
        assertArrayEquals(wav.array(), reopened.readMedia(group, alice.actor(), recording.sequence(), recording.attachment()).bytes());
        assertFalse(reopened.sendMedia(group, alice.actor(), request, GroupChat.MessageType.IMAGE, "Caption", png).appended());
        assertThrows(IllegalStateException.class,
                () -> reopened.sendMedia(group, alice.actor(), request, GroupChat.MessageType.IMAGE, "Different", png));
        assertThrows(SecurityException.class,
                () -> reopened.sendMedia(group, outsider.actor(), UUID.randomUUID(), GroupChat.MessageType.IMAGE, "", png));
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, outsider.actor(), picture.sequence(), picture.attachment()));
        assertThrows(SecurityException.class, () -> reopened.readMedia(other, bob.actor(), picture.sequence(), picture.attachment()));
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), sticker.sequence(), picture.attachment()));
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), text.sequence(), picture.attachment()));
        reopened.clear(group, bob.actor(), picture.sequence());
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), picture.sequence(), picture.attachment()));
        reopened.remove(group, alice.actor(), bob.actor());
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), recording.sequence(), recording.attachment()));
        assertArrayEquals(png, reopened.readMedia(group, alice.actor(), picture.sequence(), picture.attachment()).bytes());
    }

    @Test public void fourMembersShareOneSequenceAcrossReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID createRequest = UUID.randomUUID();
        var initial = List.of(bob.actor(), first.actor());
        var group = store.create(alice, createRequest, "Test group", initial, Map.of(bob.actor(), bob, first.actor(), first)::get).group();
        UUID gid = group.id();
        assertEquals(List.of(group), store.groups(bob.actor(), null, null));
        var withBothMaids = store.addMaids(bob.actor().id(), gid, List.of(second.actor()), ignored -> second).group();
        assertEquals(List.of(alice, bob, first, second), withBothMaids.members());
        var repeatedAddition = store.addMaids(bob.actor().id(), gid, List.of(second.actor()), ignored -> failResolve());
        assertEquals(withBothMaids, repeatedAddition.group());
        assertFalse(repeatedAddition.changed());

        UUID request = UUID.randomUUID();
        var a = store.send(gid, alice.actor(), null, request, "Alice");
        var b = store.send(gid, bob.actor(), null, request, "Bob");
        var m1 = store.send(gid, first.actor(), first.owner(), request, "First maid");
        var m2 = store.send(gid, second.actor(), second.owner(), request, "Second maid");
        assertTrue(m2.appended());

        var reopened = new GroupChatStore(world);
        assertEquals(withBothMaids, reopened.create(alice, createRequest, "Test group", initial, ignored -> failResolve()).group());
        assertThrows(IllegalStateException.class,
                () -> reopened.create(alice, createRequest, "Different name", initial, ignored -> failResolve()));
        var retry = reopened.send(gid, second.actor(), second.owner(), request, "Second maid");
        assertFalse(retry.appended());
        assertEquals(m2.message(), retry.message());
        assertThrows(IllegalStateException.class, () -> reopened.send(gid, second.actor(), second.owner(), request, "changed"));
        List<Message> expected = List.of(a.message(), b.message(), m1.message(), m2.message());
        assertEquals(List.of(1L, 2L, 3L, 4L), expected.stream().map(Message::sequence).toList());
        for (Member member : withBothMaids.members()) {
            assertEquals(expected, reopened.history(gid, member.actor(), member.owner(), 0).messages());
        }
        var other = reopened.create(alice, UUID.randomUUID(), "Independent", List.of(bob.actor()), ignored -> bob).group();
        assertNotEquals(gid, other.id());
        assertEquals(1L, reopened.send(other.id(), alice.actor(), null, request, "Independent").message().sequence());
        assertEquals(5L, reopened.send(gid, bob.actor(), null, UUID.randomUUID(), "After restart").message().sequence());
    }

    @Test public void membershipAndActorKindPreventUnauthorizedReadsAndWrites() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        assertThrows(SecurityException.class, () -> store.create(alice, UUID.randomUUID(), "Forbidden",
                List.of(second.actor()), ignored -> second));
        assertThrows(SecurityException.class, () -> store.create(alice, UUID.randomUUID(), "Forged",
                List.of(outsider.actor()), ignored -> bob));
        var group = store.create(alice, UUID.randomUUID(), "Private", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group();
        UUID id = group.id();
        assertTrue(store.groups(outsider.actor(), null, null).isEmpty());
        assertThrows(SecurityException.class, () -> store.history(id, outsider.actor(), null, 0));
        assertThrows(SecurityException.class, () -> store.send(id, outsider.actor(), null, UUID.randomUUID(), "intrusion"));
        assertThrows(SecurityException.class, () -> store.history(id, first.actor(), bob.actor().id(), 0));
        assertThrows(SecurityException.class, () -> store.send(id, first.actor(), null, UUID.randomUUID(), "wrong owner"));
        assertThrows(SecurityException.class, () -> store.send(id, Actor.player(first.actor().id()), null, UUID.randomUUID(), "wrong kind"));
        assertThrows(SecurityException.class, () -> store.addMaids(outsider.actor().id(), id, List.of(second.actor()), ignored -> second));
        assertThrows(SecurityException.class, () -> store.addMaids(alice.actor().id(), id, List.of(second.actor()), ignored -> second));
        assertTrue(store.history(id, alice.actor(), null, 0).messages().isEmpty());
    }

    @Test public void historyCursorIsExclusiveAndReturnsAscendingPages() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var id = store.create(alice, UUID.randomUUID(), "Pages", List.of(bob.actor()), ignored -> bob).group().id();
        for (int index = 0; index < GroupChat.PAGE_SIZE + 1; index++) {
            store.send(id, alice.actor(), null, UUID.randomUUID(), "message " + index);
        }
        var latest = store.history(id, bob.actor(), null, 0);
        assertTrue(latest.more());
        assertEquals(GroupChat.PAGE_SIZE, latest.messages().size());
        assertEquals(2, latest.messages().getFirst().sequence());
        assertEquals(GroupChat.PAGE_SIZE + 1, latest.messages().getLast().sequence());
        var older = store.history(id, bob.actor(), null, latest.messages().getFirst().sequence());
        assertFalse(older.more());
        assertEquals(List.of(1L), older.messages().stream().map(Message::sequence).toList());
    }

    @Test public void autoNamedCreationAndInboxReusePersistedAuthorizationAndReadReceipts() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var old = store.create(alice, UUID.randomUUID(), "Old group", List.of(bob.actor()), ignored -> bob).group();
        UUID request = UUID.randomUUID();
        assertThrows(SecurityException.class, () -> store.create(alice, request, "", List.of(outsider.actor()),
                Map.of(bob.actor(), bob)::get, true));
        var created = store.create(alice, request, "", List.of(bob.actor()), Map.of(bob.actor(), bob)::get, true);
        assertEquals("Alice, Bob", created.group().name());
        var latest = store.send(created.group().id(), bob.actor(), null, UUID.randomUUID(), "Latest").message();
        var reopened = new GroupChatStore(world);
        assertFalse(reopened.create(alice, request, "", List.of(bob.actor()), ignored -> failResolve(), true).changed());
        var rows = reopened.inbox(alice.actor(), null);
        assertTrue(rows.stream().anyMatch(row -> row.group().equals(old) && row.latest() == null));
        var summary = rows.stream().filter(row -> row.group().equals(created.group())).findFirst().orElseThrow();
        assertEquals(latest, summary.latest());
        assertEquals(latest.timestampMillis(), summary.activity());
        assertEquals(1, summary.unread());
        assertTrue(reopened.inbox(outsider.actor(), null).isEmpty());
        reopened.markRead(created.group().id(), alice.actor(), latest.sequence());
        assertTrue(reopened.inbox(alice.actor(), null).stream().allMatch(row -> row.unread() == 0));
    }

    @Test public void clearIsPersonalMonotonicAndSurvivesRestart() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = store.create(alice, UUID.randomUUID(), "Clear", List.of(bob.actor()), ignored -> bob).group().id();
        UUID original = UUID.randomUUID();
        var old = store.send(group, alice.actor(), null, original, "Before clear").message();
        store.clear(group, alice.actor(), old.sequence());
        assertThrows(SecurityException.class, () -> store.clear(group, outsider.actor(), old.sequence()));
        assertThrows(IllegalArgumentException.class, () -> store.clear(group, alice.actor(), 100));

        var reopened = new GroupChatStore(world);
        assertNull(reopened.inbox(alice.actor(), null).getFirst().latest());
        assertEquals(0, reopened.inbox(alice.actor(), null).getFirst().unread());
        assertTrue(reopened.history(group, alice.actor(), null, 0).messages().isEmpty());
        assertNull(reopened.send(group, alice.actor(), null, original, old.text()).message());
        assertEquals(List.of(old), reopened.history(group, bob.actor(), null, 0).messages());

        var next = reopened.send(group, bob.actor(), null, UUID.randomUUID(), "New after clear").message();
        reopened.clear(group, alice.actor(), old.sequence());
        var history = reopened.history(group, alice.actor(), null, 0);
        assertEquals(List.of(next), history.messages());
        assertFalse(history.more());
        assertTrue(reopened.history(group, alice.actor(), null, next.sequence()).messages().isEmpty());
        assertEquals(1, reopened.inbox(alice.actor(), null).getFirst().unread());
        assertEquals(List.of(old, next), reopened.history(group, bob.actor(), null, 0).messages());
    }

    @Test public void ownerRemovalRetainsHistoryAndTransfersMembershipAuthority() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID creation = UUID.randomUUID();
        UUID group = store.create(alice, creation, "Members", List.of(first.actor(), bob.actor()),
                Map.of(first.actor(), first, bob.actor(), bob)::get).group().id();
        assertThrows(SecurityException.class, () -> store.remove(group, bob.actor(), first.actor()));
        assertThrows(SecurityException.class, () -> store.remove(group, outsider.actor(), bob.actor()));
        var old = store.send(group, first.actor(), first.owner(), UUID.randomUUID(), "Earlier maid message").message();
        assertEquals(List.of(bob), store.remove(group, alice.actor(), alice.actor()).members());
        assertThrows(SecurityException.class,
                () -> store.create(alice, creation, "Members", List.of(first.actor(), bob.actor()), ignored -> failResolve()));
        assertThrows(SecurityException.class, () -> store.history(group, first.actor(), first.owner(), 0));

        var reopened = new GroupChatStore(world);
        assertEquals(List.of(old), reopened.history(group, bob.actor(), null, 0).messages());
        assertEquals(List.of(first), reopened.options(group, bob.actor(), List.of(old)).former());
        assertThrows(SecurityException.class, () -> reopened.invite(bob.actor().id(), group,
                List.of(first.actor()), ignored -> first));
        var withNewMembers = reopened.invite(bob.actor().id(), group, List.of(outsider.actor(), second.actor()),
                Map.of(outsider.actor(), outsider, second.actor(), second)::get).group();
        assertEquals(List.of(bob, outsider, second), withNewMembers.members());
        assertEquals(List.of(bob, second), reopened.remove(group, bob.actor(), outsider.actor()).members());
        assertThrows(SecurityException.class, () -> reopened.history(group, outsider.actor(), null, 0));
        assertNull(reopened.remove(group, bob.actor(), bob.actor()));
        assertNull(new GroupChatStore(world).group(group));
    }

    @Test public void mentionsUseValidatedRangesAndTypedIdentityForTargetedDelivery() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var sameName = new Member(Actor.maid(bob.actor().id()), bob.name(), alice.actor().id());
        UUID group = store.create(alice, UUID.randomUUID(), "Mentions", List.of(bob.actor(), sameName.actor(), outsider.actor()),
                Map.of(bob.actor(), bob, sameName.actor(), sameName, outsider.actor(), outsider)::get).group().id();
        store.setMuted(group, bob.actor(), true);
        store.setMuted(group, outsider.actor(), true);
        assertThrows(SecurityException.class, () -> store.setMuted(group, first.actor(), false));

        var reopened = new GroupChatStore(world);
        assertTrue(reopened.options(group, bob.actor(), List.of()).muted());
        var plain = reopened.send(group, alice.actor(), null, UUID.randomUUID(), "@Bob");
        assertFalse(plain.reminderAdded());
        assertTrue(plain.targets().isEmpty());
        var maidOnly = reopened.send(group, alice.actor(), null, UUID.randomUUID(), "@Bob",
                List.of(new Mention(sameName.actor(), 0)));
        assertEquals(java.util.Set.of(sameName.actor()), maidOnly.targets());
        assertFalse(maidOnly.reminderAdded());
        assertEquals(Notice.NONE, GroupChatStore.notice(maidOnly.muted().contains(bob.actor().id()),
                bob.actor(), maidOnly.targets()));
        var otherMaid = new Member(Actor.maid(UUID.randomUUID()), bob.name(), alice.actor().id());
        var roster = new GroupChat.Group(group, "Same names", List.of(alice, bob, sameName, otherMaid));
        var mixedTargets = GroupChatStore.validateMentions(roster, alice.actor(), "@Bob @Bob @Bob @Bob",
                List.of(new Mention(sameName.actor(), 0), new Mention(bob.actor(), 5),
                        new Mention(otherMaid.actor(), 10), new Mention(sameName.actor(), 15)));
        assertEquals(java.util.Set.of(sameName.actor(), otherMaid.actor()), GroupChatSelection.addressedMaids(mixedTargets));

        var request = UUID.randomUUID();
        var selectedPlayer = List.of(new Mention(bob.actor(), 0));
        var playerOnly = reopened.send(group, alice.actor(), null, request, "@Bob", selectedPlayer);
        assertEquals(java.util.Set.of(bob.actor()), playerOnly.targets());
        assertEquals(Notice.MENTION, GroupChatStore.notice(playerOnly.muted().contains(bob.actor().id()),
                bob.actor(), playerOnly.targets()));
        assertEquals(Notice.NONE, GroupChatStore.notice(playerOnly.muted().contains(outsider.actor().id()),
                outsider.actor(), playerOnly.targets()));
        assertEquals(Notice.NORMAL, GroupChatStore.notice(false, outsider.actor(), playerOnly.targets()));
        assertTrue(playerOnly.reminderAdded());
        assertEquals(List.of(bob.actor().id()), reopened.reminders(group, playerOnly.message().timestampMillis())
                .sources().stream().map(GroupReminderSource::recipient).toList());
        assertFalse(reopened.send(group, alice.actor(), null, request, "@Bob", selectedPlayer).appended());
        assertThrows(IllegalStateException.class, () -> reopened.send(group, alice.actor(), null, request, "@Bob",
                List.of(new Mention(sameName.actor(), 0))));

        assertThrows(IllegalArgumentException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "@Not Bob", selectedPlayer));
        assertThrows(IllegalArgumentException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "a@Bob", List.of(new Mention(bob.actor(), 1))));
        assertThrows(IllegalArgumentException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "@Bobcat", selectedPlayer));
        reopened.remove(group, alice.actor(), bob.actor());
        assertThrows(SecurityException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "@Bob", selectedPlayer));
    }

    private static Member player(String name) {
        return new Member(Actor.player(UUID.randomUUID()), name, null);
    }

    private static Member maid(String name, Member owner) {
        return new Member(Actor.maid(UUID.randomUUID()), name, owner.actor().id());
    }

    private static Member failResolve() {
        throw new AssertionError("A persisted retry must not resolve candidates again");
    }
}
