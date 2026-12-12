package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

final class GroupHistorySummaryStore {
    private static final int SCHEMA = 1;
    private final Path root;
    private final Gson json;

    GroupHistorySummaryStore(Path root, Gson json) {
        this.root = root.resolve("summaries");
        this.json = json;
    }

    record Recipient(UUID maid, UUID owner, long joinedAfter, long clearedThrough) {}

    record PublicPlayer(UUID id, boolean online, long clearedThrough) {}

    // A missing publicPlayers field preserves the original general-view JSON and file key.
    record View(UUID group, List<Recipient> audience, List<PublicPlayer> publicPlayers) {
        View {
            Objects.requireNonNull(group);
            audience = List.copyOf(audience);
            if (publicPlayers != null) publicPlayers = List.copyOf(publicPlayers);
            if (audience.isEmpty()) throw new IllegalArgumentException("Empty summary audience");
        }

        long floor() {
            long maidFloor = audience.stream().mapToLong(member -> Math.max(member.joinedAfter(), member.clearedThrough()))
                    .max().orElseThrow();
            return publicPlayers == null ? maidFloor : Math.max(maidFloor,
                    publicPlayers.stream().mapToLong(PublicPlayer::clearedThrough).max().orElse(0));
        }
    }

    record Content(String text, List<String> facts, List<String> openTopics) {
        Content {
            Objects.requireNonNull(text);
            facts = List.copyOf(facts);
            openTopics = List.copyOf(openTopics);
        }
    }

    record Summary(UUID version, View view, long through, String historyDigest, Content content) {
        Summary {
            Objects.requireNonNull(version);
            Objects.requireNonNull(view);
            Objects.requireNonNull(content);
            if (through <= view.floor() || historyDigest == null || !historyDigest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid summary coverage");
            }
        }
    }

    private record Stored(int schema, String payload, String checksum) {}

    Summary read(View view) throws IOException {
        Path file = file(view);
        String data;
        try {
            data = Files.readString(file);
        } catch (NoSuchFileException missing) {
            return null;
        }
        try {
            var stored = json.fromJson(data, Stored.class);
            if (stored == null || stored.schema() != SCHEMA || stored.payload() == null
                    || !digest(stored.payload()).equals(stored.checksum())) {
                throw new IllegalArgumentException("Invalid summary envelope");
            }
            var summary = json.fromJson(stored.payload(), Summary.class);
            if (summary == null || !view.equals(summary.view())) {
                throw new IllegalArgumentException("Invalid summary view");
            }
            return summary;
        } catch (JsonParseException | IllegalArgumentException | NullPointerException malformed) {
            throw new IOException("Unreadable group history summary " + file, malformed);
        }
    }

    void write(Summary summary) throws IOException {
        Path file = file(summary.view());
        Files.createDirectories(file.getParent());
        String payload = json.toJson(summary);
        Path temp = Files.createTempFile(file.getParent(), ".summary-", ".tmp");
        try {
            Files.writeString(temp, json.toJson(new Stored(SCHEMA, payload, digest(payload))));
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    String historyDigest(List<GroupChatStore.HistoryLine> messages) {
        return digest(json.toJson(messages));
    }

    private Path file(View view) {
        return root.resolve(view.group().toString()).resolve(digest(json.toJson(view)) + ".json");
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
