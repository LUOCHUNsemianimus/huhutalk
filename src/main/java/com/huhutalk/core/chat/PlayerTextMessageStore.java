package com.huhutalk.core.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.PlayerTimelineEntry;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.common.contact.PlayerConversationKey;
import com.huhutalk.common.contact.PlayerIdentity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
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
import java.util.function.Function;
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
        return send(operator, peer, requestId, text, null, UUID::toString);
    }

    PlayerTextMessage send(UUID operator, UUID peer, UUID requestId, String text, UUID quote,
                           Function<UUID, String> name) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(text, "text");
        if (text.isBlank() || text.length() > 2048) throw new IllegalArgumentException("Invalid message text");
        return send(key, operator, requestId, text, null, quote, name);
    }

    public PlayerTextMessage sendForwardedPost(UUID operator, UUID peer, UUID requestId, UUID postId) throws IOException {
        return send(key(operator, peer), operator, Objects.requireNonNull(requestId, "requestId"), null,
                Objects.requireNonNull(postId, "postId"), null, UUID::toString);
    }

    private PlayerTextMessage send(PlayerConversationKey key, UUID operator, UUID requestId, String text, UUID postId,
                                   UUID quoteId, Function<UUID, String> name) throws IOException {
        List<Entry> entries = load(key);
        for (Entry entry : entries) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.text == null || !Objects.equals(entry.text.text(), text)
                        || !Objects.equals(entry.text.postId(), postId)
                        || !Objects.equals(entry.text.quote() == null ? null : entry.text.quote().id(),
                                quoteId == null ? null : quoteId.toString())) {
                    throw new IllegalStateException("Request ID conflicts with existing message");
                }
                return entry.text;
            }
        }
        ConversationArchive.Quote quote = null;
        if (quoteId != null) {
            var source = entries.stream().filter(entry -> entry.id().equals(quoteId))
                    .findFirst().orElseThrow(() -> new SecurityException("Player quote unavailable"));
            quote = ConversationArchive.Quote.from(archiveRow(source, name));
        }
        long sequence = entries.isEmpty() ? 1 : Math.addExact(entries.get(entries.size() - 1).sequence(), 1);
        PlayerTextMessage message = new PlayerTextMessage(UUID.randomUUID(), sequence, operator, text,
                System.currentTimeMillis(), postId, quote);
        entries.add(new Entry(requestId, message, null, null, null));
        write(key, entries);
        return message;
    }

    List<Row> archive(UUID operator, UUID peer, Function<UUID, String> name) throws IOException {
        return load(key(operator, peer)).stream().map(message -> archiveRow(message, name)).toList();
    }

    private static Row archiveRow(Entry entry, Function<UUID, String> name) {
        return new Row(entry.id().toString(), entry.sequence(), name.apply(entry.sender()), entry.timeline().archiveText());
    }

    ConversationArchive.Window<PlayerTimelineEntry> timeline(UUID operator, UUID peer,
            ConversationArchive.Direction direction, long sequence, String target) throws IOException {
        return ConversationArchive.window(load(key(operator, peer)), direction, sequence,
                Entry::sequence, entry -> true, entry -> entry.id().toString().equals(target), Entry::timeline);
    }

    /** Returns at most limit messages after the exclusive sequence cursor. */
    public List<PlayerTextMessage> history(UUID operator, UUID peer, long afterSequence, int limit) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        if (afterSequence < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        List<PlayerTextMessage> result = new ArrayList<>();
        for (Entry entry : load(key)) {
            if (entry.text != null && entry.sequence() > afterSequence) {
                result.add(entry.text);
                if (result.size() == limit) break;
            }
        }
        return List.copyOf(result);
    }

    /** Persist a validated WAV before making its metadata visible. */
    public PlayerVoiceMessage sendVoice(UUID operator, UUID peer, UUID requestId, byte[] audio) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        Objects.requireNonNull(requestId, "requestId");
        byte[] bytes = Objects.requireNonNull(audio, "audio").clone();
        VoiceAudioInfo info = VoiceAudioInfo.parseWav(bytes);
        String hash = VoiceUploadProtocol.sha256Hex(bytes);
        List<Entry> entries = load(key);
        for (Entry entry : entries) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.voice == null || !entry.voice.contentHash().equals(hash)
                        || !java.util.Arrays.equals(readVoice(operator, peer, entry.voice.messageId()), bytes))
                    throw new IllegalStateException("Request ID conflicts with existing message");
                return entry.voice;
            }
        }
        long sequence = entries.isEmpty() ? 1 : Math.addExact(entries.get(entries.size() - 1).sequence(), 1);
        PlayerVoiceMessage message = new PlayerVoiceMessage(UUID.randomUUID(), sequence, operator,
                System.currentTimeMillis(), bytes.length, info.durationMillis(), hash);
        Files.createDirectories(root);
        Path audioPath = audioFile(key, hash);
        if (Files.exists(audioPath)) {
            if (!java.util.Arrays.equals(readBounded(audioPath, bytes.length), bytes))
                throw new IOException("Existing voice content does not match");
        } else {
            Path temp = Files.createTempFile(root, ".player-voice-", ".tmp");
            try {
                Files.write(temp, bytes);
                Files.move(temp, audioPath, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(temp); }
        }
        entries.add(new Entry(requestId, null, message, null, null));
        write(key, entries);
        return message;
    }

    public List<PlayerVoiceMessage> voiceHistory(UUID operator, UUID peer, long afterSequence, int limit) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        if (afterSequence < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        List<PlayerVoiceMessage> result = new ArrayList<>();
        for (Entry entry : load(key)) {
            if (entry.voice != null && entry.sequence() > afterSequence) {
                result.add(entry.voice);
                if (result.size() == limit) break;
            }
        }
        return List.copyOf(result);
    }

    /** Find only voice metadata recorded in this authenticated conversation. */
    public PlayerVoiceMessage voiceMessage(UUID operator, UUID peer, UUID messageId) throws IOException {
        Objects.requireNonNull(messageId, "messageId");
        for (Entry entry : load(key(operator, peer))) {
            if (entry.voice != null && entry.voice.messageId().equals(messageId)) return entry.voice;
        }
        throw new NoSuchFileException("Voice message not found in conversation");
    }

    /** Locate a previously persisted upload for an idempotent commit retry. */
    public PlayerVoiceMessage voiceByRequest(UUID operator, UUID peer, UUID requestId) throws IOException {
        Objects.requireNonNull(requestId, "requestId");
        for (Entry entry : load(key(operator, peer))) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.voice == null) throw new IllegalStateException("Request ID belongs to text");
                return entry.voice;
            }
        }
        throw new NoSuchFileException("Voice request not found in conversation");
    }

    public byte[] readVoice(UUID operator, UUID peer, UUID messageId) throws IOException {
        Objects.requireNonNull(messageId, "messageId");
        PlayerConversationKey conversation = key(operator, peer);
        for (Entry entry : load(conversation)) {
            if (entry.voice != null && entry.voice.messageId().equals(messageId)) {
                PlayerVoiceMessage voice = entry.voice;
                Path path = audioFile(conversation, voice.contentHash());
                byte[] bytes = readBounded(path, voice.byteSize());
                try {
                    VoiceAudioInfo info = VoiceAudioInfo.parseWav(bytes);
                    if (info.byteSize() != voice.byteSize() || info.durationMillis() != voice.durationMillis()
                            || !VoiceUploadProtocol.sha256Hex(bytes).equals(voice.contentHash()))
                        throw new IOException("Invalid voice content");
                } catch (com.huhutalk.core.voice.VoiceException invalid) {
                    throw new IOException("Invalid voice content", invalid);
                }
                return bytes;
            }
        }
        throw new NoSuchFileException("Voice message not found in conversation");
    }

    /** Persist PNG content before publishing its conversation metadata. */
    public PlayerImageMessage sendImage(UUID operator, UUID peer, UUID requestId, String caption, byte[] image) throws IOException {
        return sendImage(operator, peer, requestId, caption, image, PlayerImageMessage.Kind.IMAGE);
    }

    public PlayerImageMessage sendImage(UUID operator, UUID peer, UUID requestId, String caption, byte[] image, PlayerImageMessage.Kind kind) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(caption, "caption");
        Objects.requireNonNull(kind, "kind");
        byte[] bytes = Objects.requireNonNull(image, "image").clone();
        if (bytes.length > 1_000_000) throw new IllegalArgumentException("Image exceeds size limit");
        ArchiveAssetStore.validatePngBytes(bytes);
        String hash = VoiceUploadProtocol.sha256Hex(bytes);
        List<Entry> entries = load(key);
        for (Entry entry : entries) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.image == null || entry.image.kind() != kind || !entry.image.caption().equals(caption) || !entry.image.contentHash().equals(hash)
                        || !java.util.Arrays.equals(readImage(operator, peer, entry.image.messageId()), bytes))
                    throw new IllegalStateException("Request ID conflicts with existing message");
                return entry.image;
            }
        }
        long sequence = entries.isEmpty() ? 1 : Math.addExact(entries.get(entries.size() - 1).sequence(), 1);
        PlayerImageMessage message = new PlayerImageMessage(UUID.randomUUID(), sequence, operator,
                System.currentTimeMillis(), bytes.length, hash, caption, kind);
        Files.createDirectories(root);
        Path path = imageFile(key, hash);
        if (Files.exists(path)) {
            if (!java.util.Arrays.equals(readBounded(path, bytes.length), bytes))
                throw new IOException("Existing image content does not match");
        } else {
            Path temp = Files.createTempFile(root, ".player-image-", ".tmp");
            try {
                Files.write(temp, bytes);
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(temp); }
        }
        entries.add(new Entry(requestId, null, null, message, null));
        write(key, entries);
        return message;
    }

    public List<PlayerImageMessage> imageHistory(UUID operator, UUID peer, long afterSequence, int limit) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        if (afterSequence < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        List<PlayerImageMessage> result = new ArrayList<>();
        for (Entry entry : load(key)) {
            if (entry.image != null && entry.sequence() > afterSequence) {
                result.add(entry.image);
                if (result.size() == limit) break;
            }
        }
        return List.copyOf(result);
    }

    /** Find image metadata only within the authenticated conversation. */
    public PlayerImageMessage imageMessage(UUID operator, UUID peer, UUID messageId) throws IOException {
        Objects.requireNonNull(messageId, "messageId");
        for (Entry entry : load(key(operator, peer))) {
            if (entry.image != null && entry.image.messageId().equals(messageId)) return entry.image;
        }
        throw new NoSuchFileException("Image message not found in conversation");
    }

    /** Locate the sender's persisted request for an idempotent commit retry. */
    public PlayerImageMessage imageByRequest(UUID operator, UUID peer, UUID requestId) throws IOException {
        Objects.requireNonNull(requestId, "requestId");
        for (Entry entry : load(key(operator, peer))) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.image == null) throw new IllegalStateException("Request ID belongs to another message type");
                return entry.image;
            }
        }
        throw new NoSuchFileException("Image request not found in conversation");
    }

    public byte[] readImage(UUID operator, UUID peer, UUID messageId) throws IOException {
        Objects.requireNonNull(messageId, "messageId");
        PlayerConversationKey conversation = key(operator, peer);
        for (Entry entry : load(conversation)) {
            if (entry.image != null && entry.image.messageId().equals(messageId)) {
                PlayerImageMessage image = entry.image;
                byte[] bytes = readBounded(imageFile(conversation, image.contentHash()), image.byteSize());
                try {
                    ArchiveAssetStore.validatePngBytes(bytes);
                    if (!VoiceUploadProtocol.sha256Hex(bytes).equals(image.contentHash())) throw new IOException("Invalid image content");
                } catch (ArchiveException invalid) {
                    throw new IOException("Invalid image content", invalid);
                }
                return bytes;
            }
        }
        throw new NoSuchFileException("Image message not found in conversation");
    }

    /** Append an item transfer to the same sequence as all other message types. */
    public PlayerItemMessage sendItem(UUID operator, UUID peer, UUID requestId, List<PlayerItemMessage.Stack> stacks) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        Objects.requireNonNull(requestId, "requestId");
        List<PlayerItemMessage.Stack> copy = List.copyOf(stacks);
        List<Entry> entries = load(key);
        for (Entry entry : entries) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.item == null || !entry.item.stacks().equals(copy)) throw new IllegalStateException("Request ID conflicts with existing message");
                return entry.item;
            }
        }
        long sequence = entries.isEmpty() ? 1 : Math.addExact(entries.get(entries.size() - 1).sequence(), 1);
        PlayerItemMessage item = new PlayerItemMessage(UUID.randomUUID(), sequence, operator, peer, requestId, System.currentTimeMillis(), copy, null);
        entries.add(new Entry(requestId, null, null, null, item));
        write(key, entries);
        return item;
    }

    public List<PlayerItemMessage> itemHistory(UUID operator, UUID peer, long afterSequence, int limit) throws IOException {
        PlayerConversationKey key = key(operator, peer);
        if (afterSequence < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        List<PlayerItemMessage> result = new ArrayList<>();
        for (Entry entry : load(key)) {
            if (entry.item != null && entry.sequence() > afterSequence) {
                result.add(entry.item);
                if (result.size() == limit) break;
            }
        }
        return List.copyOf(result);
    }

    public PlayerItemMessage itemByRequest(UUID operator, UUID peer, UUID requestId) throws IOException {
        for (Entry entry : load(key(operator, peer))) {
            if (entry.requestId.equals(requestId) && entry.sender().equals(operator)) {
                if (entry.item == null) throw new IllegalStateException("Request belongs to another message type");
                return entry.item;
            }
        }
        return null;
    }

    public PlayerItemMessage itemMessage(UUID operator, UUID peer, UUID messageId) throws IOException {
        Objects.requireNonNull(messageId, "messageId");
        for (Entry entry : load(key(operator, peer))) if (entry.item != null && entry.id().equals(messageId)) return entry.item;
        throw new NoSuchFileException("Item message not found in conversation");
    }

    /** Record a completed claim; retries must use the same claim request ID. */
    public PlayerItemMessage claimItem(UUID operator, UUID peer, UUID messageId, UUID claimRequestId) throws IOException {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(claimRequestId, "claimRequestId");
        PlayerConversationKey key = key(operator, peer);
        List<Entry> entries = load(key);
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.item != null && entry.id().equals(messageId)) {
                PlayerItemMessage item = entry.item;
                if (!item.recipient().equals(operator)) throw new SecurityException("Only the recipient may claim");
                if (item.claimRequestId() != null) {
                    if (!item.claimRequestId().equals(claimRequestId)) throw new IllegalStateException("Item already claimed by another request");
                    return item;
                }
                for (Entry other : entries) if (other.item != null && claimRequestId.equals(other.item.claimRequestId()) && operator.equals(other.item.recipient()))
                    throw new IllegalStateException("Claim request ID conflicts with another item");
                PlayerItemMessage claimed = new PlayerItemMessage(item.messageId(), item.sequence(), item.sender(), item.recipient(), item.requestId(), item.timestampMillis(), item.stacks(), claimRequestId);
                entries.set(i, new Entry(entry.requestId, null, null, null, claimed));
                write(key, entries);
                return claimed;
            }
        }
        throw new NoSuchFileException("Item message not found in conversation");
    }

    private Path imageFile(PlayerConversationKey key, String hash) {
        return root.resolve(key.first().uuid() + "_" + key.second().uuid() + "_" + hash + ".png");
    }

    private Path audioFile(PlayerConversationKey key, String hash) {
        return root.resolve(key.first().uuid() + "_" + key.second().uuid() + "_" + hash + ".wav");
    }

    private static byte[] readBounded(Path path, int size) throws IOException {
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(size);
            if (bytes.length != size || input.read() != -1) throw new IOException("Invalid voice size");
            return bytes;
        }
    }

    /** Discover only nonempty, validated conversations containing the authenticated player. */
    public List<UUID> conversations(UUID operator, String after, int limit) throws IOException {
        Objects.requireNonNull(operator, "operator");
        if (after == null || limit < 1 || limit > 20) throw new IllegalArgumentException("Invalid page");
        if (!after.isEmpty() && !UUID.fromString(after).toString().equals(after)) throw new IllegalArgumentException("Invalid cursor");
        Set<UUID> peers = new java.util.TreeSet<>(java.util.Comparator.comparing(UUID::toString));
        if (!Files.isDirectory(root)) return List.of();
        try (var paths = Files.list(root)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                String name = path.getFileName().toString();
                if (name.length() != 78 || name.charAt(36) != '_'
                        || !(name.endsWith(".json") || name.endsWith(".call"))) continue;
                UUID first, second;
                try { first = UUID.fromString(name.substring(0, 36)); second = UUID.fromString(name.substring(37, 73)); }
                catch (IllegalArgumentException invalid) { continue; }
                if (!first.equals(operator) && !second.equals(operator)) continue;
                UUID peer = first.equals(operator) ? second : first;
                if (peer.equals(operator)) continue;
                PlayerConversationKey conversation = key(operator, peer);
                if (!(file(conversation).equals(path) || callMarker(conversation).equals(path))
                        || peer.toString().compareTo(after) <= 0) continue;
                peers.add(peer);
            }
        }
        List<UUID> result = new ArrayList<>();
        for (UUID peer : peers) {
            try {
                if (hasConversation(operator, peer)) result.add(peer);
            } catch (IOException invalid) {
                LOG.warning("Skipping unreadable player conversation: " + file(key(operator, peer)));
            }
            if (result.size() == limit) break;
        }
        return List.copyOf(result);
    }

    public boolean hasConversation(UUID operator, UUID peer) throws IOException {
        PlayerConversationKey conversation = key(operator, peer);
        return Files.isRegularFile(callMarker(conversation)) || !load(conversation).isEmpty();
    }

    public void recordConnectedCall(UUID operator, UUID peer) throws IOException {
        Path path = callMarker(key(operator, peer));
        Files.createDirectories(root);
        try {
            Files.createFile(path);
        } catch (FileAlreadyExistsException exists) {
            if (!Files.isRegularFile(path)) throw exists;
        }
    }

    private Path callMarker(PlayerConversationKey conversation) {
        return root.resolve(conversation.first().uuid() + "_" + conversation.second().uuid() + ".call");
    }

    private static PlayerConversationKey key(UUID operator, UUID peer) {
        return new PlayerConversationKey(new PlayerIdentity(operator), new PlayerIdentity(peer));
    }

    private Path file(PlayerConversationKey key) {
        return root.resolve(key.first().uuid() + "_" + key.second().uuid() + ".json");
    }

    private record Entry(UUID requestId, PlayerTextMessage text, PlayerVoiceMessage voice, PlayerImageMessage image, PlayerItemMessage item) {
        PlayerTimelineEntry timeline() { return new PlayerTimelineEntry(text, voice, image, item); }
        UUID sender() { return text != null ? text.sender() : voice != null ? voice.sender() : image != null ? image.sender() : item.sender(); }
        UUID id() { return text != null ? text.messageId() : voice != null ? voice.messageId() : image != null ? image.messageId() : item.messageId(); }
        long sequence() { return text != null ? text.sequence() : voice != null ? voice.sequence() : image != null ? image.sequence() : item.sequence(); }
    }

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
                UUID id = UUID.fromString(string(obj, "messageId"));
                long sequence = number(obj, "sequence"), timestamp = number(obj, "timestampMillis");
                Entry entry;
                if (!obj.has("type")) {
                    var message = new PlayerTextMessage(id, sequence, sender, string(obj, "text"), timestamp);
                    if (obj.has("quote")) {
                        var quote = obj.getAsJsonObject("quote");
                        message = message.withQuote(new ConversationArchive.Quote(string(quote, "id"),
                                number(quote, "sequence"), string(quote, "author"), string(quote, "preview")));
                    }
                    entry = new Entry(request, message, null, null, null);
                } else if (string(obj, "type").equals("space_post")) {
                    entry = new Entry(request, PlayerTextMessage.forwardedPost(id, sequence, sender, timestamp,
                            UUID.fromString(string(obj, "postId"))), null, null, null);
                } else if (string(obj, "type").equals("voice")) {
                    entry = new Entry(request, null, new PlayerVoiceMessage(id, sequence, sender, timestamp,
                            Math.toIntExact(number(obj, "byteSize")), number(obj, "durationMillis"), string(obj, "contentHash")), null, null);
                } else if (string(obj, "type").equals("image")) {
                    entry = new Entry(request, null, null, new PlayerImageMessage(id, sequence, sender, timestamp,
                            Math.toIntExact(number(obj, "byteSize")), string(obj, "contentHash"), string(obj, "caption"),
                            obj.has("kind") ? PlayerImageMessage.Kind.valueOf(string(obj, "kind")) : PlayerImageMessage.Kind.IMAGE), null);
                } else if (string(obj, "type").equals("item")) {
                    List<PlayerItemMessage.Stack> stacks = new ArrayList<>();
                    for (JsonElement value : obj.getAsJsonArray("stacks")) {
                        JsonObject stack = value.getAsJsonObject();
                        stacks.add(new PlayerItemMessage.Stack(string(stack, "id"), Math.toIntExact(number(stack, "count")), string(stack, "nbt")));
                    }
                    UUID recipient = UUID.fromString(string(obj, "recipient"));
                    if (recipient.equals(sender) || (!recipient.equals(key.first().uuid()) && !recipient.equals(key.second().uuid())))
                        throw new IllegalArgumentException("Invalid recipient");
                    String claim = string(obj, "claimRequestId");
                    entry = new Entry(request, null, null, null, new PlayerItemMessage(id, sequence, sender, recipient, request, timestamp, stacks,
                            claim.isEmpty() ? null : UUID.fromString(claim)));
                } else throw new IllegalArgumentException("Unknown message type");
                if ((!sender.equals(key.first().uuid()) && !sender.equals(key.second().uuid()))
                        || sequence <= previous || !requests.add(sender + ":" + request) || !ids.add(id))
                    throw new IllegalArgumentException("Invalid message identity or sequence");
                previous = sequence;
                result.add(entry);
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
            JsonObject row = new JsonObject();
            row.addProperty("requestId", entry.requestId.toString());
            row.addProperty("messageId", entry.id().toString());
            row.addProperty("sequence", entry.sequence());
            row.addProperty("sender", entry.sender().toString());
            if (entry.text != null) {
                if (entry.text.postId() == null) {
                    row.addProperty("text", entry.text.text());
                    if (entry.text.quote() != null) {
                        var quote = entry.text.quote();
                        var data = new JsonObject();
                        data.addProperty("id", quote.id());
                        data.addProperty("sequence", quote.sequence());
                        data.addProperty("author", quote.author());
                        data.addProperty("preview", quote.preview());
                        row.add("quote", data);
                    }
                } else {
                    row.addProperty("type", "space_post");
                    row.addProperty("postId", entry.text.postId().toString());
                }
                row.addProperty("timestampMillis", entry.text.timestampMillis());
            } else if (entry.voice != null) {
                row.addProperty("type", "voice");
                row.addProperty("timestampMillis", entry.voice.timestampMillis());
                row.addProperty("byteSize", entry.voice.byteSize());
                row.addProperty("durationMillis", entry.voice.durationMillis());
                row.addProperty("contentHash", entry.voice.contentHash());
            } else if (entry.image != null) {
                row.addProperty("type", "image");
                row.addProperty("kind", entry.image.kind().name());
                row.addProperty("timestampMillis", entry.image.createdAtMillis());
                row.addProperty("byteSize", entry.image.byteSize());
                row.addProperty("contentHash", entry.image.contentHash());
                row.addProperty("caption", entry.image.caption());
            } else {
                PlayerItemMessage item = entry.item;
                row.addProperty("type", "item");
                row.addProperty("timestampMillis", item.timestampMillis());
                row.addProperty("recipient", item.recipient().toString());
                row.addProperty("claimRequestId", item.claimRequestId() == null ? "" : item.claimRequestId().toString());
                JsonArray stacks = new JsonArray();
                for (PlayerItemMessage.Stack stack : item.stacks()) {
                    JsonObject value = new JsonObject();
                    value.addProperty("id", stack.itemId()); value.addProperty("count", stack.count()); value.addProperty("nbt", stack.stackNbt());
                    stacks.add(value);
                }
                row.add("stacks", stacks);
            }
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
