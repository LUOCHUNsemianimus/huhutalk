package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerTextMessage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class PlayerTextMessageStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void authorizedArchiveAndQuoteUsePersistedAuthorAndMessageId() throws Exception {
        var root = folder.getRoot().toPath();
        var store = new PlayerTextMessageStore(root);
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(), other = UUID.randomUUID();
        var original = store.send(alice, bob, UUID.randomUUID(), "Authentic Original");
        java.util.function.Function<UUID, String> author = id -> id.equals(alice) ? "Alice" : "Bob";
        for (int index = 0; index < 30; index++) store.send(bob, alice, UUID.randomUUID(), "Later " + index);
        var rows = store.archive(bob, alice, author);
        var search = com.huhutalk.common.chat.ConversationArchive.search(rows, "ALICE", 0);
        assertEquals(List.of(rows.getFirst()), search.rows());
        var found = com.huhutalk.common.chat.ConversationArchive.search(rows, "authentic original", 0).rows().getFirst();
        assertEquals(original.messageId().toString(), found.id());
        assertEquals(found, com.huhutalk.common.chat.ConversationArchive.around(rows, found.id()).rows().getFirst());
        assertTrue(store.archive(bob, other, author).isEmpty());
        assertThrows(SecurityException.class,
                () -> store.send(bob, other, UUID.randomUUID(), "wrong peer", original.messageId(), author));
        assertThrows(SecurityException.class,
                () -> store.send(bob, alice, UUID.randomUUID(), "forged", UUID.randomUUID(), author));
        UUID request = UUID.randomUUID();
        var reply = store.send(bob, alice, request, "Reply", original.messageId(), author);
        assertEquals("Alice", reply.quote().author());
        assertEquals(original.text(), reply.quote().preview());
        var reopened = new PlayerTextMessageStore(root);
        assertEquals(reply, reopened.history(alice, bob, reply.sequence() - 1, 1).getFirst());
        assertEquals(reply, reopened.send(bob, alice, request, "Reply", original.messageId(), author));
        assertThrows(IllegalStateException.class, () -> reopened.send(bob, alice, request, "Reply"));
    }

    @Test public void offlinePostReferenceSharesHistoryWithoutMakingPlainTextClickable() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID sender = UUID.randomUUID(), recipient = UUID.randomUUID(), post = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        var store = new PlayerTextMessageStore(root);
        String forged = "{\"type\":\"space_post\",\"postId\":\"" + post + "\"}";
        var text = store.send(sender, recipient, UUID.randomUUID(), forged);
        var reference = store.sendForwardedPost(sender, recipient, request, post);

        var reopened = new PlayerTextMessageStore(root);
        assertEquals(List.of(sender), reopened.conversations(recipient, "", 20));
        assertEquals(List.of(text, reference), reopened.history(recipient, sender, 0, 100));
        assertEquals(forged, text.text());
        assertNull(text.postId());
        assertNull(reference.text());
        assertEquals(post, reference.postId());
        assertEquals(List.of(reference), reopened.history(recipient, sender, text.sequence(), 1));
        assertEquals(reference, reopened.sendForwardedPost(sender, recipient, request, post));
        assertThrows(IllegalStateException.class, () -> reopened.send(sender, recipient, request, forged));
        assertThrows(IllegalStateException.class, () -> reopened.sendForwardedPost(sender, recipient, request, UUID.randomUUID()));
        try (var files = Files.list(root.resolve("huhutalk_player_messages"))) {
            var conversation = com.google.gson.JsonParser.parseString(Files.readString(files.findFirst().orElseThrow()))
                    .getAsJsonObject();
            var row = conversation.getAsJsonArray("messages").get(1).getAsJsonObject();
            assertEquals(java.util.Set.of("requestId", "messageId", "sequence", "sender", "type", "postId", "timestampMillis"), row.keySet());
        }
    }

    @Test public void persistenceDeduplicationPaginationAndIsolation() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), request = UUID.randomUUID();
        PlayerTextMessageStore store = new PlayerTextMessageStore(root);
        PlayerTextMessage first = store.send(a, b, request, "hello");
        assertEquals(first, store.send(a, b, request, "hello"));
        assertThrows(IllegalStateException.class, () -> store.send(a, b, request, "changed"));
        PlayerTextMessage second = store.send(b, a, request, "reply");
        assertEquals(2, second.sequence());
        for (int i = 0; i < 101; i++) store.send(a, b, UUID.randomUUID(), "m" + i);
        PlayerTextMessageStore reopened = new PlayerTextMessageStore(root);
        assertEquals(first, reopened.send(a, b, request, "hello"));
        List<PlayerTextMessage> page = reopened.history(b, a, 0, 100);
        assertEquals(100, page.size());
        assertEquals(first, page.get(0));
        assertEquals(second, page.get(1));
        assertEquals(3, reopened.history(a, b, page.get(99).sequence(), 100).size());
        assertTrue(reopened.history(c, a, 0, 100).isEmpty());
        assertTrue(reopened.history(c, b, 0, 100).isEmpty());
        assertEquals(104, reopened.send(b, a, UUID.randomUUID(), "next").sequence());
    }

    @Test public void discoveryIsParticipantScopedAndPaged() throws Exception {
        var store = new PlayerTextMessageStore(folder.getRoot().toPath());
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), outsider = UUID.randomUUID();
        store.send(a, b, UUID.randomUUID(), "offline");
        store.send(c, b, UUID.randomUUID(), "also offline");
        var first = store.conversations(b, "", 1);
        var second = store.conversations(b, first.get(0).toString(), 1);
        assertEquals(2, java.util.Set.of(first.get(0), second.get(0)).size());
        assertTrue(store.conversations(outsider, "", 20).isEmpty());
        assertEquals(List.of(b), store.conversations(a, "", 20));
        assertTrue(store.hasConversation(b, a));
        assertFalse(store.hasConversation(outsider, a));
        assertEquals("offline", store.history(b, a, 0, 1).get(0).text());
    }

    @Test public void aConnectedCallIsDiscoveredAfterRestartWithoutAnyMessages() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(), outsider = UUID.randomUUID();
        var store = new PlayerTextMessageStore(root);
        store.recordConnectedCall(alice, bob);
        store.recordConnectedCall(bob, alice);
        var reopened = new PlayerTextMessageStore(root);
        assertEquals(List.of(bob), reopened.conversations(alice, "", 20));
        assertEquals(List.of(alice), reopened.conversations(bob, "", 20));
        assertTrue(reopened.conversations(outsider, "", 20).isEmpty());
        assertTrue(reopened.history(alice, bob, 0, 20).isEmpty());
        reopened.send(alice, bob, UUID.randomUUID(), "follow-up");
        assertEquals(List.of(bob), reopened.conversations(alice, "", 20));
    }

    @Test public void validationAndUnreadableFilesDoNotOverwrite() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), request = UUID.randomUUID();
        PlayerTextMessageStore store = new PlayerTextMessageStore(root);
        assertThrows(IllegalArgumentException.class, () -> store.send(a, a, request, "x"));
        assertThrows(IllegalArgumentException.class, () -> store.send(a, b, request, "  "));
        assertThrows(IllegalArgumentException.class, () -> store.send(a, b, request, "x".repeat(2049)));
        assertThrows(IllegalArgumentException.class, () -> store.history(a, b, 0, 101));
        store.send(a, b, request, "x");
        Path file;
        try (var paths = Files.list(root.resolve("huhutalk_player_messages"))) { file = paths.findFirst().orElseThrow(); }
        Files.writeString(file, "{\"schema\":2}");
        assertThrows(IOException.class, () -> store.send(a, b, UUID.randomUUID(), "y"));
        assertEquals("{\"schema\":2}", Files.readString(file));
        Files.writeString(file, "broken");
        assertThrows(IOException.class, () -> store.history(a, b, 0, 1));
        assertThrows(IOException.class, () -> store.send(a, b, UUID.randomUUID(), "y"));
        assertEquals("broken", Files.readString(file));
    }
    @Test public void discoverySkipsCorruptEntriesAndContinuesToFillPage() throws Exception {
        Path root = folder.getRoot().toPath();
        var store = new PlayerTextMessageStore(root);
        UUID operator = UUID.fromString("00000000-0000-0000-0000-000000000000");
        UUID bad = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID good = UUID.fromString("00000000-0000-0000-0000-000000000002");
        store.send(operator, bad, UUID.randomUUID(), "bad");
        store.send(operator, good, UUID.randomUUID(), "good");
        Path corrupt = root.resolve("huhutalk_player_messages").resolve(operator + "_" + bad + ".json");
        Files.writeString(corrupt, "broken");
        assertEquals(List.of(good), store.conversations(operator, "", 1));
        assertThrows(IOException.class, () -> store.history(operator, bad, 0, 1));
        assertThrows(IOException.class, () -> store.send(operator, bad, UUID.randomUUID(), "replacement"));
        assertEquals("broken", Files.readString(corrupt));
    }

    private static byte[] wav() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(364).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R','I','F','F'}).putInt(356).put(new byte[]{'W','A','V','E','f','m','t',' '});
        b.putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000);
        b.putShort((short) 2).putShort((short) 16).put(new byte[]{'d','a','t','a'}).putInt(320);
        return b.array();
    }

    @Test public void mixedVoicePersistenceIsolationAndDeduplication() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        UUID textRequest = UUID.randomUUID(), voiceRequest = UUID.randomUUID();
        var store = new PlayerTextMessageStore(root);
        var text = store.send(a, b, textRequest, "old text");
        var voice = store.sendVoice(a, b, voiceRequest, wav());
        assertEquals(2, voice.sequence());
        assertEquals(voice, store.sendVoice(a, b, voiceRequest, wav()));
        assertThrows(IllegalStateException.class, () -> store.send(a, b, voiceRequest, "conflict"));
        assertThrows(IllegalStateException.class, () -> store.sendVoice(a, b, textRequest, wav()));
        byte[] changed = wav(); changed[44] = 1;
        assertThrows(IllegalStateException.class, () -> store.sendVoice(a, b, voiceRequest, changed));
        assertEquals(3, store.send(b, a, UUID.randomUUID(), "after").sequence());
        var reopened = new PlayerTextMessageStore(root);
        assertEquals(List.of(text, reopened.history(a, b, 2, 10).get(0)), reopened.history(a, b, 0, 10));
        assertEquals(List.of(voice), reopened.voiceHistory(b, a, 0, 1));
        assertTrue(reopened.voiceHistory(a, b, 2, 1).isEmpty());
        assertArrayEquals(wav(), reopened.readVoice(b, a, voice.messageId()));
        assertThrows(IOException.class, () -> reopened.readVoice(c, a, voice.messageId()));
        assertThrows(IOException.class, () -> reopened.readVoice(c, b, voice.messageId()));
        Path audio = audioPath(root, a, b, voice.contentHash());
        Files.write(audio, changed);
        assertThrows(IOException.class, () -> reopened.readVoice(a, b, voice.messageId()));
        assertThrows(RuntimeException.class, () -> reopened.sendVoice(a, b, UUID.randomUUID(), new byte[4]));
    }

    @Test public void voiceOnlyDiscoveryAndCorruptMetadataPreservesDocument() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var store = new PlayerTextMessageStore(root);
        var voice = store.sendVoice(a, b, UUID.randomUUID(), wav());
        assertEquals(List.of(b), store.conversations(a, "", 20));
        assertTrue(store.history(a, b, 0, 10).isEmpty());
        Path doc;
        try (var paths = Files.list(root.resolve("huhutalk_player_messages"))) {
            doc = paths.filter(p -> p.toString().endsWith(".json")).findFirst().orElseThrow();
        }
        String corrupt = Files.readString(doc).replace(voice.contentHash(), "bad");
        Files.writeString(doc, corrupt);
        assertThrows(IOException.class, () -> store.readVoice(a, b, voice.messageId()));
        assertThrows(IOException.class, () -> store.send(a, b, UUID.randomUUID(), "x"));
        assertEquals(corrupt, Files.readString(doc));
    }

    private static Path audioPath(Path root, UUID a, UUID b, String hash) {
        String first = a.compareTo(b) < 0 ? a.toString() : b.toString();
        String second = first.equals(a.toString()) ? b.toString() : a.toString();
        return root.resolve("huhutalk_player_messages").resolve(first + "_" + second + "_" + hash + ".wav");
    }

    @Test public void preexistingAudioCanBeRetriedOnlyThroughConversationMetadata() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        UUID request = UUID.randomUUID(), unknownMessage = UUID.randomUUID();
        byte[] bytes = wav();
        String hash = com.huhutalk.common.voice.VoiceUploadProtocol.sha256Hex(bytes);
        Path audio = audioPath(root, a, b, hash);
        Files.createDirectories(audio.getParent());
        Files.write(audio, bytes);
        var store = new PlayerTextMessageStore(root);
        assertThrows(IOException.class, () -> store.readVoice(a, b, unknownMessage));
        var voice = store.sendVoice(a, b, request, bytes);
        assertArrayEquals(bytes, store.readVoice(b, a, voice.messageId()));
        assertThrows(IOException.class, () -> store.readVoice(a, c, voice.messageId()));
        assertArrayEquals(bytes, Files.readAllBytes(audio));
        Files.write(audio, new byte[bytes.length + 1]);
        assertThrows(IOException.class, () -> store.readVoice(a, b, voice.messageId()));
    }

    @Test public void mismatchedPreexistingAudioIsNotOverwritten() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        byte[] bytes = wav(), corrupt = wav();
        corrupt[44] = 1;
        Path audio = audioPath(root, a, b, com.huhutalk.common.voice.VoiceUploadProtocol.sha256Hex(bytes));
        Files.createDirectories(audio.getParent());
        Files.write(audio, corrupt);
        var store = new PlayerTextMessageStore(root);
        assertThrows(IOException.class, () -> store.sendVoice(a, b, UUID.randomUUID(), bytes));
        assertArrayEquals(corrupt, Files.readAllBytes(audio));
        assertTrue(store.voiceHistory(a, b, 0, 10).isEmpty());
    }

    private static byte[] png() {
        return java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aQAAAABJRU5ErkJggg==");
    }

    @Test public void mixedImageStorageIsScopedOrderedAndIdempotent() throws Exception {
        Path root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        UUID textRequest = UUID.randomUUID(), voiceRequest = UUID.randomUUID(), imageRequest = UUID.randomUUID();
        var store = new PlayerTextMessageStore(root);
        var text = store.send(a, b, textRequest, "text");
        var voice = store.sendVoice(b, a, voiceRequest, wav());
        var image = store.sendImage(a, b, imageRequest, "caption", png());
        assertEquals(3, image.sequence());
        assertEquals(image, store.sendImage(a, b, imageRequest, "caption", png()));
        assertThrows(IllegalStateException.class, () -> store.sendImage(a, b, imageRequest, "changed", png()));
        byte[] changed = png(); changed[changed.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> store.sendImage(a, b, imageRequest, "caption", changed));
        assertThrows(IllegalStateException.class, () -> store.sendImage(a, b, textRequest, "caption", png()));
        assertThrows(IllegalStateException.class, () -> store.send(a, b, imageRequest, "text"));
        assertThrows(IllegalStateException.class, () -> store.sendVoice(a, b, imageRequest, wav()));
        assertEquals(4, store.send(b, a, UUID.randomUUID(), "after").sequence());
        var reopened = new PlayerTextMessageStore(root);
        assertEquals(text, reopened.history(b, a, 0, 10).get(0));
        assertEquals(List.of(voice), reopened.voiceHistory(a, b, 0, 10));
        assertEquals(List.of(image), reopened.imageHistory(b, a, 0, 1));
        assertTrue(reopened.imageHistory(a, b, 3, 1).isEmpty());
        assertArrayEquals(png(), reopened.readImage(b, a, image.messageId()));
        assertThrows(IOException.class, () -> reopened.readImage(c, a, image.messageId()));
        assertThrows(IOException.class, () -> reopened.readImage(c, b, image.messageId()));
        assertThrows(IllegalArgumentException.class, () -> reopened.imageHistory(a, b, 0, 101));
        assertThrows(RuntimeException.class, () -> reopened.sendImage(a, b, UUID.randomUUID(), "", new byte[4]));
        assertThrows(IllegalArgumentException.class, () -> reopened.sendImage(a, b, UUID.randomUUID(), "", new byte[1_000_001]));
        Path asset;
        try (var paths = Files.list(root.resolve("huhutalk_player_messages"))) {
            asset = paths.filter(p -> p.toString().endsWith(".png")).findFirst().orElseThrow();
        }
        Files.write(asset, changed);
        assertThrows(IOException.class, () -> reopened.readImage(a, b, image.messageId()));
        Files.write(asset, new byte[png().length + 1]);
        assertThrows(IOException.class, () -> reopened.readImage(a, b, image.messageId()));
        assertThrows(IOException.class, () -> reopened.sendImage(a, b, UUID.randomUUID(), "", png()));
    }

}
