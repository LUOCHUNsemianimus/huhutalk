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

}
