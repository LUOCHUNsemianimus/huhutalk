package com.huhutalk.client.chat;

import com.huhutalk.client.ChatDraftStore;

import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.UploadStage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.network.C2SPlayerImageMessagePacket;
import com.huhutalk.network.S2CPlayerImageMessagePacket;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import com.huhutalk.network.transport.PacketDistributor;

/** Client-thread, connection-scoped upload and online message state. */
public final class PlayerImageMessageClient {
    public enum Status { SUCCESS, ERROR, CANCELLED, TIMEOUT, DISCONNECTED }
    public record UploadResult(UUID requestId, UUID peer, Status status, ErrorCode error, PlayerImageMessage message) {}
    public record NewImage(UUID peer, PlayerImageMessage message) {}
    private static final long TIMEOUT = 55_000_000_000L;
    private static final Map<UUID, LinkedHashMap<UUID, PlayerImageMessage>> messages = new HashMap<>();
    private static final Map<UUID, List<PlayerImageMessage>> sortedMessages = new HashMap<>();
    private static final List<UploadResult> results = new ArrayList<>();
    private static final List<NewImage> events = new ArrayList<>();
    private static Upload active;
    private static ChatDraftStore.Draft submittedDraft;
    private static final Map<UUID, HistoryRequest> histories = new HashMap<>();
    private static Download download;
    private static Object sessionConnection;
    private static UUID sessionOwner;
    private static void syncConnection() {
        var mc = Minecraft.getInstance();
        Object connection = mc == null ? null : mc.getConnection();
        UUID owner = mc == null || mc.player == null ? null : mc.player.getUUID();
        if (sessionConnection != connection || !Objects.equals(sessionOwner, owner)) {
            reset();
            sessionConnection = connection; sessionOwner = owner;
        }
    }
    public record HistoryResult(long nextCursor, int inserted, boolean end) {}
    private static final class HistoryRequest {
        final UUID request = UUID.randomUUID(), peer, owner;
        final Object connection; final long cursor, deadline = System.nanoTime() + TIMEOUT;
        final int limit; final CompletableFuture<HistoryResult> future = new CompletableFuture<>();
        HistoryRequest(UUID peer, UUID owner, Object connection, long cursor, int limit) {
            this.peer = peer; this.owner = owner; this.connection = connection; this.cursor = cursor; this.limit = limit;
        }
    }
    private static final class Download {
        final UUID request = UUID.randomUUID(), peer, owner;
        final Object connection; final PlayerImageMessage message;
        byte[] bytes; int index;
        final CompletableFuture<byte[]> future = new CompletableFuture<>();
        final long deadline = System.nanoTime() + TIMEOUT;
        Download(UUID peer, UUID owner, Object connection, PlayerImageMessage message) {
            this.peer = peer; this.owner = owner; this.connection = connection; this.message = message;
        }
    }
    private static boolean current(Object connection, UUID owner) {
        var mc = Minecraft.getInstance();
        return mc.getConnection() == connection && mc.player != null && mc.player.getUUID().equals(owner);
    }
    public static boolean available(UUID peer) {
        syncConnection();
        var mc = Minecraft.getInstance(); var connection = mc.getConnection();
        return peer != null && mc.player != null && !peer.equals(mc.player.getUUID()) && connection != null;
    }
    /** Client-thread API. Cursor is the previous raw page cursor, not the displayed count. */
    public static CompletableFuture<HistoryResult> history(UUID peer, long cursor, int limit) {
        if (!available(peer) || cursor < 0 || limit < 1 || limit > PlayerImageMessageProtocol.MAX_HISTORY || histories.size() >= 4 || histories.containsKey(peer))
            return CompletableFuture.failedFuture(new IllegalStateException("History request unavailable"));
        var mc = Minecraft.getInstance();
        var h = new HistoryRequest(peer, mc.player.getUUID(), mc.getConnection(), cursor, limit);
        histories.put(peer, h);
        h.future.whenComplete((v, e) -> { if (h.future.isCancelled()) mc.execute(() -> histories.remove(peer, h)); });
        try { PacketDistributor.sendToServer(new C2SPlayerImageMessagePacket(h.request, peer, new C2SPlayerImageMessagePacket.History(cursor, limit))); }
        catch (RuntimeException e) { histories.remove(peer, h); h.future.completeExceptionally(e); }
        return h.future;
    }
    /** One bounded read at a time; cancel the future or call cancelPeer on leaving the page. */
    public static CompletableFuture<byte[]> read(UUID peer, UUID messageId) {
        if (!available(peer)) return CompletableFuture.failedFuture(new IllegalStateException("Image read unavailable"));
        var cached = messages.get(peer);
        var message = cached == null ? null : cached.get(messageId);
        if (message == null || download != null)
            return CompletableFuture.failedFuture(new IllegalStateException("Image read unavailable"));
        var mc = Minecraft.getInstance(); var d = new Download(peer, mc.player.getUUID(), mc.getConnection(), message);
        download = d;
        d.future.whenComplete((v, e) -> { if (d.future.isCancelled()) mc.execute(() -> { if (download == d) download = null; }); });
        try { PacketDistributor.sendToServer(new C2SPlayerImageMessagePacket(d.request, peer, new C2SPlayerImageMessagePacket.Read(messageId))); }
        catch (RuntimeException e) { if (download == d) download = null; d.future.completeExceptionally(e); }
        return d.future;
    }
    /** Cancel pending page and image work when leaving a conversation. */
    public static void cancelPeer(UUID peer) {
        var h = histories.remove(peer); if (h != null) h.future.cancel(false);
        var d = download; if (d != null && d.peer.equals(peer)) { download = null; d.future.cancel(false); }
    }
    private static boolean participant(PlayerImageMessage m, UUID owner, UUID peer) {
        return m.sender().equals(owner) || m.sender().equals(peer);
    }
    private static void failDownload(Download d, Throwable error) {
        if (download == d) { download = null; d.future.completeExceptionally(error); }
    }
    private PlayerImageMessageClient() {}
    private static final class Upload {
        final UUID request, peer, owner; final Object connection; final byte[] png; final String hash, caption; final PlayerImageMessage.Kind kind;
        final long deadline = System.nanoTime() + TIMEOUT;
        UploadStage stage = UploadStage.BEGIN; int index;
        Upload(UUID request, UUID peer, UUID owner, Object connection, String caption, byte[] png, PlayerImageMessage.Kind kind) {
            this.request = request; this.peer = peer; this.owner = owner; this.connection = connection;
            this.png = png.clone(); this.hash = VoiceUploadProtocol.sha256Hex(this.png); this.caption = caption; this.kind = kind;
        }
    }
    public static boolean upload(UUID request, UUID peer, String caption, byte[] png) {
        return upload(request, peer, caption, png, PlayerImageMessage.Kind.IMAGE);
    }
    public static boolean upload(UUID request, UUID peer, String caption, byte[] png, PlayerImageMessage.Kind kind) {
        syncConnection();
        var mc = Minecraft.getInstance(); var connection = mc.getConnection();
        if (request == null || peer == null || kind == null || caption == null || caption.length() > PlayerImageMessageProtocol.MAX_CAPTION_CHARS || png == null || png.length < 1 || png.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES
                || active != null || mc.player == null || peer.equals(mc.player.getUUID()) || connection == null) return false;
        try { ArchiveAssetStore.validatePngBytes(png); } catch (ArchiveException e) { return false; }
        active = new Upload(request, peer, mc.player.getUUID(), connection, caption, png, kind);
        var draft = ChatDraftStore.player(peer);
        submittedDraft = kind == PlayerImageMessage.Kind.IMAGE && draft.text().equals(caption) ? draft : null;
        send(active, new C2SPlayerImageMessagePacket.Begin(png.length, active.hash, caption, kind));
        return true;
    }
    private static void send(Upload u, C2SPlayerImageMessagePacket.Operation op) {
        PacketDistributor.sendToServer(new C2SPlayerImageMessagePacket(u.request, u.peer, op));
    }
    private static boolean current(Upload u) {
        var mc = Minecraft.getInstance();
        return mc.getConnection() == u.connection && mc.player != null && mc.player.getUUID().equals(u.owner);
    }
    public static void cancel(UUID request) {
        Upload u = active;
        if (u == null || !u.request.equals(request)) return;
        if (current(u)) send(u, new C2SPlayerImageMessagePacket.Cancel());
        finish(u, Status.CANCELLED, null, null);
    }
    public static void tick() {
        syncConnection();
        Upload u = active;
        for (var h : List.copyOf(histories.values())) {
            if (h.future.isDone()) histories.remove(h.peer, h);
            else if (!current(h.connection, h.owner) || System.nanoTime() >= h.deadline) {
                histories.remove(h.peer, h);
                h.future.completeExceptionally(new TimeoutException("History disconnected or timed out"));
            }
        }
        var d = download;
        if (d != null) {
            if (d.future.isDone()) download = null;
            else if (!current(d.connection, d.owner) || System.nanoTime() >= d.deadline)
                failDownload(d, new TimeoutException("Image read disconnected or timed out"));
        }
        if (u == null) return;
        if (!current(u)) finish(u, Status.DISCONNECTED, null, null);
        else if (System.nanoTime() >= u.deadline) {
            send(u, new C2SPlayerImageMessagePacket.Cancel());
            finish(u, Status.TIMEOUT, null, null);
        }
    }
    public static void reset() {
        Upload u = active;
        var pendingHistories = List.copyOf(histories.values());
        histories.clear();
        for (var h : pendingHistories) h.future.completeExceptionally(new IllegalStateException("Disconnected"));
        var d = download; if (d != null) failDownload(d, new IllegalStateException("Disconnected"));
        messages.clear(); sortedMessages.clear(); events.clear(); results.clear();
        if (u != null) finish(u, Status.DISCONNECTED, null, null);
    }
    private static void finish(Upload u, Status status, ErrorCode error, PlayerImageMessage message) {
        if (active != u) return;
        if (status == Status.SUCCESS) ChatDraftStore.acknowledge(u.peer, submittedDraft);
        submittedDraft = null;
        active = null; results.add(new UploadResult(u.request, u.peer, status, error, message));
    }
    public static void receive(S2CPlayerImageMessagePacket packet, Player source) {
        var mc = Minecraft.getInstance();
        if (source == null || source != mc.player || mc.getConnection() == null) return;
        syncConnection();
        if (!available(packet.peer())) return;
        UUID owner = source.getUUID();
        if (packet.peer().equals(owner)) return;
        if (packet.result() instanceof S2CPlayerImageMessagePacket.Delivery delivery) {
            if (delivery.message().sender().equals(packet.peer()) && add(packet.peer(), delivery.message())) {
                events.add(new NewImage(packet.peer(), delivery.message()));
                com.huhutalk.client.chat.PlayerConversationClient.incoming(packet.peer(), 1);
            }
            return;
        }
        var h = histories.get(packet.peer());
        if (h != null && h.request.equals(packet.requestId()) && System.nanoTime() >= h.deadline) {
            histories.remove(h.peer, h); h.future.completeExceptionally(new TimeoutException("History timed out")); return;
        }
        if (h != null && h.request.equals(packet.requestId()) && current(h.connection, h.owner) && !h.future.isDone()) {
            if (packet.result() instanceof S2CPlayerImageMessagePacket.Error error) {
                histories.remove(h.peer, h); h.future.completeExceptionally(new IllegalStateException("History: " + error.code()));
            } else if (packet.result() instanceof S2CPlayerImageMessagePacket.HistoryPage page) {
                var rows = page.messages();
                boolean valid = rows.size() <= h.limit;
                var pageIds = new HashMap<UUID, PlayerImageMessage>();
                for (var m : rows) {
                    var previous = pageIds.putIfAbsent(m.messageId(), m);
                    if (previous != null && !previous.equals(m)) valid = false;
                    var known = messages.get(h.peer);
                    if (m.sequence() <= h.cursor || !participant(m, h.owner, h.peer)
                            || (known != null && known.containsKey(m.messageId()) && !known.get(m.messageId()).equals(m))) valid = false;
                }
                histories.remove(h.peer, h);
                if (!valid) h.future.completeExceptionally(new IllegalArgumentException("Invalid history metadata"));
                else {
                    int before = messages.getOrDefault(h.peer, new LinkedHashMap<>()).size();
                    for (var m : rows) add(h.peer, m);
                    int inserted = messages.getOrDefault(h.peer, new LinkedHashMap<>()).size() - before;
                    h.future.complete(new HistoryResult(rows.isEmpty() ? h.cursor : rows.get(rows.size() - 1).sequence(), inserted, rows.isEmpty()));
                }
            }
            return;
        }
        var d = download;
        if (d != null && d.request.equals(packet.requestId()) && System.nanoTime() >= d.deadline) {
            failDownload(d, new TimeoutException("Image read timed out")); return;
        }
        if (d != null && d.request.equals(packet.requestId()) && d.peer.equals(packet.peer()) && current(d.connection, d.owner) && !d.future.isDone()) {
            if (packet.result() instanceof S2CPlayerImageMessagePacket.Error error) failDownload(d, new IllegalStateException("Image read: " + error.code()));
            else if (packet.result() instanceof S2CPlayerImageMessagePacket.ReadBegin begin) {
                if (d.bytes != null || !d.message.equals(begin.message())) {
                    failDownload(d, new IllegalArgumentException("Image metadata mismatch")); return;
                }
                d.bytes = new byte[d.message.byteSize()];
            } else if (packet.result() instanceof S2CPlayerImageMessagePacket.ReadChunk chunk) {
                if (d.bytes == null || chunk.index() != d.index || d.index >= PlayerImageMessageProtocol.chunkCount(d.bytes.length)) {
                    failDownload(d, new IllegalArgumentException("Unexpected image chunk")); return;
                }
                byte[] data = chunk.data();
                if (data.length != PlayerImageMessageProtocol.chunkLength(d.bytes.length, d.index)) {
                    failDownload(d, new IllegalArgumentException("Invalid image chunk length")); return;
                }
                System.arraycopy(data, 0, d.bytes, d.index * PlayerImageMessageProtocol.MAX_CHUNK_BYTES, data.length);
                d.index++;
            } else if (packet.result() instanceof S2CPlayerImageMessagePacket.ReadEnd) {
                if (d.bytes == null || d.index != PlayerImageMessageProtocol.chunkCount(d.bytes.length)
                        || !VoiceUploadProtocol.sha256Hex(d.bytes).equals(d.message.contentHash())) {
                    failDownload(d, new IllegalArgumentException("Invalid image content")); return;
                }
                try { ArchiveAssetStore.validatePngBytes(d.bytes); }
                catch (ArchiveException e) { failDownload(d, e); return; }
                download = null; d.future.complete(d.bytes);
            }
            return;
        }
        Upload u = active;
        if (u == null || !current(u) || !u.request.equals(packet.requestId()) || !u.peer.equals(packet.peer())) return;
        if (System.nanoTime() >= u.deadline) { finish(u, Status.TIMEOUT, null, null); return; }
        if (packet.result() instanceof S2CPlayerImageMessagePacket.Error error) {
            finish(u, Status.ERROR, error.code(), null); return;
        }
        if (!(packet.result() instanceof S2CPlayerImageMessagePacket.UploadReceipt receipt) || receipt.stage() != u.stage) return;
        if (u.stage == UploadStage.COMMIT) {
            var message = receipt.message();
            if (!message.sender().equals(owner) || message.byteSize() != u.png.length || !message.contentHash().equals(u.hash) || !message.caption().equals(u.caption) || message.kind() != u.kind) return;
            add(u.peer, message); finish(u, Status.SUCCESS, null, message); return;
        }
        if (u.stage == UploadStage.CHUNK) u.index++;
        if (u.index < PlayerImageMessageProtocol.chunkCount(u.png.length)) {
            int start = u.index * PlayerImageMessageProtocol.MAX_CHUNK_BYTES;
            u.stage = UploadStage.CHUNK;
            send(u, new C2SPlayerImageMessagePacket.Chunk(u.index, Arrays.copyOfRange(u.png, start, start + PlayerImageMessageProtocol.chunkLength(u.png.length, u.index))));
        } else {
            u.stage = UploadStage.COMMIT; send(u, new C2SPlayerImageMessagePacket.Commit());
        }
    }
    private static boolean add(UUID peer, PlayerImageMessage message) {
        var conversation = messages.computeIfAbsent(peer, ignored -> new LinkedHashMap<>());
        if (conversation.putIfAbsent(message.messageId(), message) != null) return false;
        sortedMessages.remove(peer);
        return true;
    }
    public static java.util.Set<UUID> knownPeers() { return java.util.Set.copyOf(messages.keySet()); }

    public static List<PlayerImageMessage> messages(UUID peer) {
        syncConnection();
        var conversation = messages.get(peer);
        if (conversation == null) return List.of();
        return sortedMessages.computeIfAbsent(peer, ignored -> conversation.values().stream()
                .sorted(Comparator.comparingLong(PlayerImageMessage::sequence))
                .toList());
    }
    public static List<UploadResult> drainResults() { syncConnection(); var copy = List.copyOf(results); results.clear(); return copy; }
    public static List<NewImage> drainEvents() { syncConnection(); var copy = List.copyOf(events); events.clear(); return copy; }
}
