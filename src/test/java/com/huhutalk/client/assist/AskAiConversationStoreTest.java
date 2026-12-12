package com.huhutalk.client.assist;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AskAiConversationStoreTest {
    private static final String PLAYER = "3f4a6b8c-1111-2222-3333-444455556666";
    private static final String WORLD = "server/example.org:25565";

    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void reopeningTheSameScopeRestoresCompletedTurns() {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        assertNotNull(store.append(PLAYER, WORLD, "general",
                new AskAiClient.Turn("How do I open the phone?", "Use the phone item.")));
        assertNotNull(store.append(PLAYER, WORLD, "general",
                new AskAiClient.Turn("And voice?", "Open Voice Platform.")));

        // A fresh store instance models reopening the page or restarting the client.
        var reopened = new AskAiConversationStore(folder.getRoot().toPath());
        assertEquals(List.of(
                new AskAiClient.Turn("How do I open the phone?", "Use the phone item."),
                new AskAiClient.Turn("And voice?", "Open Voice Platform.")),
                reopened.load(PLAYER, WORLD, "general"));
    }

    @Test
    public void keepsOnlyTheMostRecentBoundedTurnsAndCapsStrings() {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        String longQuestion = "q".repeat(AskAiConversationStore.MAX_QUESTION_LENGTH + 120);
        String longAnswer = "a".repeat(AskAiConversationStore.MAX_ANSWER_LENGTH + 500);
        int count = AskAiConversationStore.MAX_TURNS + 3;
        for (int i = 0; i < count; i++) {
            assertNotNull("append " + i, store.append(PLAYER, WORLD, "general",
                    new AskAiClient.Turn(i + "-" + longQuestion, i + "-" + longAnswer)));
        }
        List<AskAiClient.Turn> turns = store.load(PLAYER, WORLD, "general");
        assertEquals(AskAiConversationStore.MAX_TURNS, turns.size());
        int oldestIndex = count - AskAiConversationStore.MAX_TURNS;
        assertEquals(3, oldestIndex);
        AskAiClient.Turn oldest = turns.get(0);
        assertTrue(oldest.question().startsWith(oldestIndex + "-"));
        assertEquals(AskAiConversationStore.MAX_QUESTION_LENGTH, oldest.question().length());
        assertEquals(AskAiConversationStore.MAX_ANSWER_LENGTH, oldest.answer().length());
        assertTrue(turns.get(turns.size() - 1).question().startsWith((count - 1) + "-"));
    }

    @Test
    public void identicalGroupNamesStaySeparateByUuid() {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        UUID first = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
        UUID second = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002");
        // Both groups display the same name; only the UUID differs.
        String firstName = "Picnic Group";
        String secondName = "Picnic Group";
        store.append(PLAYER, WORLD, "group:" + first,
                new AskAiClient.Turn(firstName + " opening?", "First group answer."));
        store.append(PLAYER, WORLD, "group:" + second,
                new AskAiClient.Turn(secondName + " opening?", "Second group answer."));

        assertNotEquals(store.file(PLAYER, WORLD, "group:" + first),
                store.file(PLAYER, WORLD, "group:" + second));
        assertEquals(List.of(new AskAiClient.Turn(firstName + " opening?", "First group answer.")),
                store.load(PLAYER, WORLD, "group:" + first));
        assertEquals(List.of(new AskAiClient.Turn(secondName + " opening?", "Second group answer.")),
                store.load(PLAYER, WORLD, "group:" + second));
    }

    @Test
    public void accountsWorldsAndScopesAreIsolated() {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        store.append(PLAYER, WORLD, "general", new AskAiClient.Turn("world question", "world answer"));
        assertEquals(List.of(), store.load("another-player", WORLD, "general"));
        assertEquals(List.of(), store.load(PLAYER, "single/C:\\saves\\one", "general"));
        assertEquals(List.of(), store.load(PLAYER, WORLD, "maid:stable-id"));
        assertEquals(List.of(), store.load(PLAYER, WORLD, "group:some-uuid"));
        assertEquals(1, store.load(PLAYER, WORLD, "general").size());
    }

    @Test
    public void malformedFileIsEmptyAndTheNextWriteRecovers() throws IOException {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        Path file = store.file(PLAYER, WORLD, "general");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{not json at all", StandardCharsets.UTF_8);
        assertEquals(List.of(), store.load(PLAYER, WORLD, "general"));

        assertNotNull(store.append(PLAYER, WORLD, "general",
                new AskAiClient.Turn("after corruption", "still usable")));
        assertEquals(List.of(new AskAiClient.Turn("after corruption", "still usable")),
                store.load(PLAYER, WORLD, "general"));
    }

    @Test
    public void oversizedFileIsTreatedAsEmpty() throws IOException {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        Path file = store.file(PLAYER, WORLD, "general");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"version\":1,\"turns\":[{\"question\":\"q\",\"answer\":\"a\"}]}"
                + " ".repeat(512 * 1024), StandardCharsets.UTF_8);
        assertEquals(List.of(), store.load(PLAYER, WORLD, "general"));
    }

    @Test
    public void writeFailureKeepsLiveHistoryInTheCaller() throws IOException {
        Path blocked = folder.newFile("not-a-directory").toPath();
        var store = new AskAiConversationStore(blocked);
        assertNull(store.append(PLAYER, WORLD, "general",
                new AskAiClient.Turn("question", "answer")));
        assertEquals(List.of(), store.load(PLAYER, WORLD, "general"));
    }

    @Test
    public void filenameIsStableSafeAndScopeSpecific() {
        String first = AskAiConversationStore.fileKey(PLAYER, WORLD, "group:uuid-one");
        String again = AskAiConversationStore.fileKey(PLAYER, WORLD, "group:uuid-one");
        String second = AskAiConversationStore.fileKey(PLAYER, WORLD, "group:uuid-two");
        assertEquals(first, again);
        assertNotEquals(first, second);
        assertTrue(first.endsWith(".json"));
        assertTrue(first.matches("[0-9a-f]{64}\\.json"));
        assertFalse(first.contains(":"));
        assertFalse(first.contains("\\"));
        assertFalse(first.contains("/"));
    }

    @Test
    public void storedFileContainsOnlyQuestionAndAnswer() throws IOException {
        var store = new AskAiConversationStore(folder.getRoot().toPath());
        store.append(PLAYER, WORLD, "group:uuid", new AskAiClient.Turn(
                "Ask about sk-secret1234567890 settings",
                "Answer with snapshot detail"));
        Path file = store.file(PLAYER, WORLD, "group:uuid");
        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("Ask about"));
        assertTrue(json.contains("Answer with snapshot detail"));
        assertFalse(json.contains("apiKey"));
        assertFalse(json.contains("Authorization"));
        assertFalse(json.contains("sk-secret1234567890"));
        assertTrue(json.contains("[redacted]"));
    }
}
