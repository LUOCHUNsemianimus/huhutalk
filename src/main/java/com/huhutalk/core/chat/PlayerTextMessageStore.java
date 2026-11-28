package com.huhutalk.core.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.contact.PlayerConversationKey;
import com.huhutalk.common.contact.PlayerIdentity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/** Server-thread-only player message store, rooted in the server's world directory. */
public final class PlayerTextMessageStore {
    private static final Logger LOG = Logger.getLogger("huhutalk.player-chat");
    private final Path root;

    public PlayerTextMessageStore(Path worldRoot) {
        this.root = Objects.requireNonNull(worldRoot, "worldRoot").toAbsolutePath().normalize()
                .resolve("huhutalk_player_messages");
    }

    /** The authenticated operator is always the sender; requestId is scoped to that sender and conversation. */
    public PlayerTextMessage send(UUID operator, UUID peer, UUID requestId, String text) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(text, "text");
        if (text.isBlank() || text.length() > 2048) throw new IllegalArgumentException("Invalid message text");
        List<Entry> entries = load(key);
        for (Entry entry : entries) {
            if (entry.requestId.equals(requestId) && entry.message.sender().equals(operator)) {
                if (!entry.message.text().equals(text)) throw new IllegalStateException("Request ID conflicts with existing message");
                return entry.message;
            }
        }
        long sequence = entries.isEmpty() ? 1 : Math.addExact(entries.get(entries.size() - 1).message.sequence(), 1);
        PlayerTextMessage message = new PlayerTextMessage(UUID.randomUUID(), sequence, operator, text, System.currentTimeMillis());
        entries.add(new Entry(requestId, message));
        write(key, entries);
        return message;
    }

    /** Returns at most limit messages after the exclusive sequence cursor. */
    public List<PlayerTextMessage> history(UUID operator, UUID peer, long afterSequence, int limit) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        if (afterSequence < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        List<PlayerTextMessage> result = new ArrayList<>();
        for (Entry entry : load(key)) {
            if (entry.message.sequence() > afterSequence) {
                result.add(entry.message);
                if (result.size() == limit) break;
            }
        }
        return List.copyOf(result);
    }

    /** Discover only nonempty, validated conversations containing the authenticated player. */
    public List<UUID> conversations(UUID operator, String after, int limit) throws IOException {
        Objects.requireNonNull(operator, "operator");
        if (after == null || limit < 1 || limit > 20) throw new IllegalArgumentException("Invalid page");
        if (!after.isEmpty() && !UUID.fromString(after).toString().equals(after)) throw new IllegalArgumentException("Invalid cursor");
        List<UUID> peers = new ArrayList<>();
        if (!Files.isDirectory(root)) return List.of();
        try (var paths = Files.list(root)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                String name = path.getFileName().toString();
                if (name.length() != 78 || name.charAt(36) != '_' || !name.endsWith(".json")) continue;
                UUID first, second;
                try { first = UUID.fromString(name.substring(0, 36)); second = UUID.fromString(name.substring(37, 73)); }
                catch (IllegalArgumentException invalid) { continue; }
                if (!first.equals(operator) && !second.equals(operator)) continue;
                UUID peer = first.equals(operator) ? second : first;
                if (peer.equals(operator)) continue;
                PlayerConversationKey conversation = key(operator, peer);
                if (!file(conversation).equals(path) || peer.toString().compareTo(after) <= 0) continue;
                peers.add(peer);
            }
        }
        peers.sort(java.util.Comparator.comparing(UUID::toString));
        List<UUID> result = new ArrayList<>();
        for (UUID peer : peers) {
            try {
                if (!load(key(operator, peer)).isEmpty()) result.add(peer);
            } catch (IOException invalid) {
                LOG.warning("Skipping unreadable player conversation: " + file(key(operator, peer)));
            }
            if (result.size() == limit) break;
        }
        return List.copyOf(result);
    }

    public boolean hasConversation(UUID operator, UUID peer) throws IOException {
        return !load(key(operator, peer)).isEmpty();
    }

    private static PlayerConversationKey key(UUID operator, UUID peer) {
        return new PlayerConversationKey(new PlayerIdentity(operator), new PlayerIdentity(peer));
    }

    private Path file(PlayerConversationKey key) {
        return root.resolve(key.first().uuid() + "_" + key.second().uuid() + ".json");
    }

    private record Entry(UUID requestId, PlayerTextMessage message) { }

    private List<Entry> load(PlayerConversationKey key) throws IOException {
        String json;
        try { json = Files.readString(file(key), StandardCharsets.UTF_8); }
        catch (NoSuchFileException absent) { return new ArrayList<>(); }
        try {
            JsonObject doc = JsonParser.parseString(json).getAsJsonObject();
            if (number(doc, "schema") != 1 || !string(doc, "first").equals(key.first().uuid().toString())
                    || !string(doc, "second").equals(key.second().uuid().toString())) throw new IllegalArgumentException("Schema or conversation mismatch");
            JsonElement rows = doc.get("messages");
            if (rows == null || !rows.isJsonArray()) throw new IllegalArgumentException("Missing messages");
            List<Entry> result = new ArrayList<>();
            Set<String> requests = new HashSet<>();
            Set<UUID> ids = new HashSet<>();
            long previous = 0;
            for (JsonElement row : rows.getAsJsonArray()) {
                JsonObject obj = row.getAsJsonObject();
                UUID request = UUID.fromString(string(obj, "requestId"));
                UUID sender = UUID.fromString(string(obj, "sender"));
                PlayerTextMessage message = new PlayerTextMessage(UUID.fromString(string(obj, "messageId")),
                        number(obj, "sequence"), sender, string(obj, "text"), number(obj, "timestampMillis"));
                if ((!sender.equals(key.first().uuid()) && !sender.equals(key.second().uuid()))
                        || message.sequence() <= previous || !requests.add(sender + ":" + request) || !ids.add(message.messageId()))
                    throw new IllegalArgumentException("Invalid message identity or sequence");
                previous = message.sequence();
                result.add(new Entry(request, message));
            }
            return result;
        } catch (RuntimeException invalid) {
            throw new IOException("Unreadable or incompatible player conversation: " + file(key), invalid);
        }
    }

    private static String string(JsonObject obj, String name) {
        JsonElement value = obj.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Invalid " + name);
        return value.getAsString();
    }

    private static long number(JsonObject obj, String name) {
        JsonElement value = obj.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Invalid " + name);
        return new java.math.BigDecimal(value.getAsString()).longValueExact();
    }

    private void write(PlayerConversationKey key, List<Entry> entries) throws IOException {
        JsonObject doc = new JsonObject();
        doc.addProperty("schema", 1);
        doc.addProperty("first", key.first().uuid().toString());
        doc.addProperty("second", key.second().uuid().toString());
        JsonArray rows = new JsonArray();
        for (Entry entry : entries) {
            PlayerTextMessage message = entry.message;
            JsonObject row = new JsonObject();
            row.addProperty("requestId", entry.requestId.toString());
            row.addProperty("messageId", message.messageId().toString());
            row.addProperty("sequence", message.sequence());
            row.addProperty("sender", message.sender().toString());
            row.addProperty("text", message.text());
            row.addProperty("timestampMillis", message.timestampMillis());
            rows.add(row);
        }
        doc.add("messages", rows);
        Files.createDirectories(root);
        Path temp = Files.createTempFile(root, ".player-chat-", ".tmp");
        try {
            Files.writeString(temp, doc.toString(), StandardCharsets.UTF_8);
            try { Files.move(temp, file(key), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) {
                LOG.warning("Atomic player conversation replacement unavailable; using ordinary replacement");
                Files.move(temp, file(key), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temp); }
    }
}
