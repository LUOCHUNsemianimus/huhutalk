package com.huhutalk.client.assist;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.huhutalk.client.WorldKeyHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Client-local, bounded history of completed Ask AI exchanges.
 *
 * <p>The identity is the player UUID, the world (online server address or canonical integrated
 * save path) and the assistant scope (general, a maid stable id or a group UUID). The filename is
 * a SHA-256 of that identity so arbitrary ids never become unsafe paths and two identically named
 * groups or saves never share a file.</p>
 *
 * <p>Only the already redacted question and the safe answer are stored. Sources, settings
 * snapshots, credentials and provider errors never reach this file. A missing or corrupt file is
 * treated as empty; writes go through a sibling temporary file with an atomic move fallback.</p>
 */
public final class AskAiConversationStore {
    public static final int MAX_TURNS = 32;
    public static final int MAX_QUESTION_LENGTH = 400;
    public static final int MAX_ANSWER_LENGTH = 3600;
    private static final int MAX_FILE_BYTES = 512 * 1024;
    private static final int VERSION = 1;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Path directory;

    public AskAiConversationStore(Path directory) {
        this.directory = directory;
    }

    public static AskAiConversationStore clientStore() {
        return new AskAiConversationStore(clientDirectory());
    }

    public static Path clientDirectory() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("huhutalk").resolve("ask_ai");
    }

    /**
     * World identity for history isolation. Online servers use the existing
     * {@link WorldKeyHelper} address key; integrated worlds use the canonical save path so two
     * saves with the same display name remain separate.
     */
    public static String currentWorldKey() {
        Minecraft client = Minecraft.getInstance();
        if (client.getCurrentServer() != null) {
            if (client.player == null) return "server/" + client.getCurrentServer().ip;
            String worldKey = WorldKeyHelper.getCurrentWorldKey(client.player);
            String dimensionSuffix = "/" + client.player.level().dimension().location();
            return worldKey.substring(0, worldKey.length() - dimensionSuffix.length());
        }
        var integrated = client.getSingleplayerServer();
        if (integrated != null) {
            return "single/" + integrated.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        }
        return "single/unknown";
    }

    /** Pure filename resolver; safe for arbitrary player, world and scope strings. */
    public static String fileKey(String playerId, String worldKey, String scope) {
        String identity = String.valueOf(playerId) + '\n' + String.valueOf(worldKey) + '\n'
                + String.valueOf(scope);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest) + ".json";
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    public static Path file(Path directory, String playerId, String worldKey, String scope) {
        return directory.resolve(fileKey(playerId, worldKey, scope));
    }

    public Path file(String playerId, String worldKey, String scope) {
        return file(directory, playerId, worldKey, scope);
    }

    /** Completed turns for this identity, oldest first; absent or malformed data yields an empty list. */
    public List<AskAiClient.Turn> load(String playerId, String worldKey, String scope) {
        Path file = file(playerId, worldKey, scope);
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES) return List.of();
            FileData data = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), FileData.class);
            if (data == null || data.version != VERSION || data.turns == null) return List.of();
            List<AskAiClient.Turn> turns = new ArrayList<>();
            for (Entry entry : data.turns) {
                AskAiClient.Turn turn = normalize(entry == null ? null : entry.question,
                        entry == null ? null : entry.answer);
                if (turn != null) turns.add(turn);
            }
            trim(turns);
            return List.copyOf(turns);
        } catch (IOException | JsonParseException malformed) {
            return List.of();
        }
    }

    /**
     * Appends one completed exchange, keeping the most recent {@link #MAX_TURNS}.
     *
     * @return the stored history, or {@code null} when the write failed. Callers keep their live
     *         page history in that case.
     */
    public List<AskAiClient.Turn> append(String playerId, String worldKey, String scope,
                                         AskAiClient.Turn turn) {
        AskAiClient.Turn safe = normalize(turn == null ? null : turn.question(),
                turn == null ? null : turn.answer());
        if (safe == null) return null;
        List<AskAiClient.Turn> turns = new ArrayList<>(load(playerId, worldKey, scope));
        turns.add(safe);
        trim(turns);
        return write(playerId, worldKey, scope, turns) ? List.copyOf(turns) : null;
    }

    private boolean write(String playerId, String worldKey, String scope, List<AskAiClient.Turn> turns) {
        Path target = file(playerId, worldKey, scope);
        FileData data = new FileData();
        data.version = VERSION;
        data.turns = new ArrayList<>();
        for (AskAiClient.Turn turn : turns) data.turns.add(new Entry(turn.question(), turn.answer()));
        String json = GSON.toJson(data);
        while (turns.size() > 1 && json.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            turns.remove(0);
            data.turns = new ArrayList<>();
            for (AskAiClient.Turn turn : turns) data.turns.add(new Entry(turn.question(), turn.answer()));
            json = GSON.toJson(data);
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) return false;
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.createDirectories(directory);
            Files.writeString(temporary, json, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    private static void trim(List<AskAiClient.Turn> turns) {
        while (turns.size() > MAX_TURNS) turns.remove(0);
    }

    private static AskAiClient.Turn normalize(String question, String answer) {
        if (question == null || answer == null) return null;
        String safeQuestion = truncate(AskAiClient.redact(question.strip()), MAX_QUESTION_LENGTH);
        String safeAnswer = truncate(AskAiClient.redact(answer.strip()), MAX_ANSWER_LENGTH);
        if (safeQuestion.isEmpty() || safeAnswer.isEmpty()) return null;
        return new AskAiClient.Turn(safeQuestion, safeAnswer);
    }

    private static String truncate(String text, int max) {
        int points = text.codePointCount(0, text.length());
        if (points <= max) return text;
        return text.substring(0, text.offsetByCodePoints(0, max));
    }

    private static final class FileData {
        int version;
        List<Entry> turns;
    }

    private static final class Entry {
        String question;
        String answer;

        Entry() {}

        Entry(String question, String answer) {
            this.question = question;
            this.answer = answer;
        }
    }
}
