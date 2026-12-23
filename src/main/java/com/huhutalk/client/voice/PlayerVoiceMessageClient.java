package com.huhutalk.client.voice;

import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.ErrorCode;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.UploadStage;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceMessageRef;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.C2SPlayerVoiceMessagePacket;
import com.huhutalk.network.S2CPlayerVoiceMessagePacket;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Client-thread, connection-scoped upload and online message state. */
public final class PlayerVoiceMessageClient {
    public enum Status { SUCCESS, ERROR, CANCELLED, TIMEOUT, DISCONNECTED }
    public record UploadResult(UUID requestId, UUID peer, Status status, ErrorCode error, PlayerVoiceMessage message) {}
    public record NewVoice(UUID peer, PlayerVoiceMessage message) {}
    private static final long TIMEOUT = 55_000_000_000L;
    private static final Map<UUID, List<PlayerVoiceMessage>> sortedMessages = new HashMap<>();
    private static final Map<UUID, LinkedHashMap<UUID, PlayerVoiceMessage>> messages = new HashMap<>();
    private static final List<UploadResult> results = new ArrayList<>();
    private static final List<NewVoice> events = new ArrayList<>();
    private static Upload active;
    private static final Map<UUID, HistoryRequest> histories = new HashMap<>();
    private static Download download;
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
        final Object connection; final PlayerVoiceMessage message; final VoiceMessageRef ref;
        final VoiceChunkAssembler assembler; final CompletableFuture<byte[]> future = new CompletableFuture<>();
        final long deadline = System.nanoTime() + TIMEOUT;
        Download(UUID peer, UUID owner, Object connection, PlayerVoiceMessage message) {
            this.peer = peer; this.owner = owner; this.connection = connection; this.message = message;
            ref = new VoiceMessageRef(message.messageId().toString(), message.contentHash(), message.byteSize(), message.durationMillis(), "player");
            assembler = new VoiceChunkAssembler(ref);
        }
    }
    private static boolean current(Object connection, UUID owner) {
        var mc = Minecraft.getInstance();
        return mc.getConnection() == connection && mc.player != null && mc.player.getUUID().equals(owner);
    }
    public static boolean available(UUID peer) {
        var mc = Minecraft.getInstance(); var connection = mc.getConnection();
        return peer != null && mc.player != null && !peer.equals(mc.player.getUUID()) && connection != null
                && NetworkRegistry.hasChannel(connection, C2SPlayerVoiceMessagePacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, S2CPlayerVoiceMessagePacket.TYPE.id());
    }
    /** Client-thread API. Cursor is the previous raw page cursor, not the displayed count. */
    public static CompletableFuture<HistoryResult> history(UUID peer, long cursor, int limit) {
        if (!available(peer) || cursor < 0 || limit < 1 || limit > PlayerVoiceMessageProtocol.MAX_HISTORY || histories.size() >= 4 || histories.containsKey(peer))
            return CompletableFuture.failedFuture(new IllegalStateException("History request unavailable"));
        var mc = Minecraft.getInstance();
        var h = new HistoryRequest(peer, mc.player.getUUID(), mc.getConnection(), cursor, limit);
        histories.put(peer, h);
        h.future.whenComplete((v, e) -> { if (h.future.isCancelled()) mc.execute(() -> histories.remove(peer, h)); });
        try { PacketDistributor.sendToServer(new C2SPlayerVoiceMessagePacket(h.request, peer, new C2SPlayerVoiceMessagePacket.History(cursor, limit))); }
        catch (RuntimeException e) { histories.remove(peer, h); h.future.completeExceptionally(e); }
        return h.future;
    }
    /** One bounded read at a time; cancel the future or call cancelPeer on leaving the page. */
    public static CompletableFuture<byte[]> read(UUID peer, UUID messageId) {
        var cached = messages.get(peer);
        var message = cached == null ? null : cached.get(messageId);
        if (!available(peer) || message == null || download != null)
            return CompletableFuture.failedFuture(new IllegalStateException("Voice read unavailable"));
        var mc = Minecraft.getInstance(); var d = new Download(peer, mc.player.getUUID(), mc.getConnection(), message);
        download = d;
        d.future.whenComplete((v, e) -> { if (d.future.isCancelled()) mc.execute(() -> { if (download == d) download = null; }); });
        try { PacketDistributor.sendToServer(new C2SPlayerVoiceMessagePacket(d.request, peer, new C2SPlayerVoiceMessagePacket.Read(messageId))); }
        catch (RuntimeException e) { if (download == d) download = null; d.future.completeExceptionally(e); }
        return d.future;
    }
    /** Cancel pending page and audio work when leaving a conversation. */
    public static void cancelPeer(UUID peer) {
        var h = histories.remove(peer); if (h != null) h.future.cancel(false);
        var d = download; if (d != null && d.peer.equals(peer)) { download = null; d.future.cancel(false); }
    }
    private static boolean participant(PlayerVoiceMessage m, UUID owner, UUID peer) {
        return m.sender().equals(owner) || m.sender().equals(peer);
    }
    private static void failDownload(Download d, Throwable error) {
        if (download == d) { download = null; d.future.completeExceptionally(error); }
    }
    private PlayerVoiceMessageClient() {}
    private static final class Upload {
        final UUID request, peer, owner; final Object connection; final byte[] wav; final String hash;
        final long deadline = System.nanoTime() + TIMEOUT;
        UploadStage stage = UploadStage.BEGIN; int index;
        Upload(UUID request, UUID peer, UUID owner, Object connection, byte[] wav) {
            this.request = request; this.peer = peer; this.owner = owner; this.connection = connection;
            this.wav = wav.clone(); this.hash = VoiceUploadProtocol.sha256Hex(wav);
        }
    }
    public static boolean upload(UUID request, UUID peer, byte[] wav) {
        var mc = Minecraft.getInstance(); var connection = mc.getConnection();
        if (request == null || peer == null || wav == null || wav.length < 1 || wav.length > PlayerVoiceMessageProtocol.MAX_AUDIO_BYTES
                || active != null || mc.player == null || peer.equals(mc.player.getUUID()) || connection == null
                || !NetworkRegistry.hasChannel(connection, C2SPlayerVoiceMessagePacket.TYPE.id())
                || !NetworkRegistry.hasChannel(connection, S2CPlayerVoiceMessagePacket.TYPE.id())) return false;
        active = new Upload(request, peer, mc.player.getUUID(), connection, wav);
        send(active, new C2SPlayerVoiceMessagePacket.Begin(wav.length, active.hash));
        return true;
    }
    private static void send(Upload u, C2SPlayerVoiceMessagePacket.Operation op) {
        PacketDistributor.sendToServer(new C2SPlayerVoiceMessagePacket(u.request, u.peer, op));
    }
    private static boolean current(Upload u) {
        var mc = Minecraft.getInstance();
        return mc.getConnection() == u.connection && mc.player != null && mc.player.getUUID().equals(u.owner);
    }
    public static void cancel(UUID request) {
        Upload u = active;
        if (u == null || !u.request.equals(request)) return;
        if (current(u)) send(u, new C2SPlayerVoiceMessagePacket.Cancel());
        finish(u, Status.CANCELLED, null, null);
    }
    public static void tick() {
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
                failDownload(d, new TimeoutException("Voice read disconnected or timed out"));
        }
        if (u == null) return;
        if (!current(u)) finish(u, Status.DISCONNECTED, null, null);
        else if (System.nanoTime() >= u.deadline) {
            send(u, new C2SPlayerVoiceMessagePacket.Cancel());
            finish(u, Status.TIMEOUT, null, null);
        }
    }
    public static void onConnectionReset() {
        Upload u = active;
        var pendingHistories = List.copyOf(histories.values());
        histories.clear();
        for (var h : pendingHistories) h.future.completeExceptionally(new IllegalStateException("Disconnected"));
        var d = download; if (d != null) failDownload(d, new IllegalStateException("Disconnected"));
        messages.clear(); sortedMessages.clear(); events.clear(); results.clear();
        if (u != null) finish(u, Status.DISCONNECTED, null, null);
    }
    private static void finish(Upload u, Status status, ErrorCode error, PlayerVoiceMessage message) {
        if (active != u) return;
        active = null; results.add(new UploadResult(u.request, u.peer, status, error, message));
    }
    public static void receive(S2CPlayerVoiceMessagePacket packet, Player source) {
        var mc = Minecraft.getInstance();
        if (source == null || source != mc.player || mc.getConnection() == null) return;
        UUID owner = source.getUUID();
        if (packet.peer().equals(owner)) return;
        if (packet.result() instanceof S2CPlayerVoiceMessagePacket.Delivery delivery) {
            if (delivery.message().sender().equals(packet.peer()) && add(packet.peer(), delivery.message())) events.add(new NewVoice(packet.peer(), delivery.message()));
            return;
        }
        var h = histories.get(packet.peer());
        if (h != null && h.request.equals(packet.requestId()) && System.nanoTime() >= h.deadline) {
            histories.remove(h.peer, h); h.future.completeExceptionally(new TimeoutException("History timed out")); return;
        }
        if (h != null && h.request.equals(packet.requestId()) && current(h.connection, h.owner) && !h.future.isDone()) {
            if (packet.result() instanceof S2CPlayerVoiceMessagePacket.Error error) {
                histories.remove(h.peer, h); h.future.completeExceptionally(new IllegalStateException("History: " + error.code()));
            } else if (packet.result() instanceof S2CPlayerVoiceMessagePacket.HistoryPage page) {
                var rows = page.messages();
                boolean valid = rows.size() <= h.limit;
                var pageIds = new HashMap<UUID, PlayerVoiceMessage>();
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
            failDownload(d, new TimeoutException("Voice read timed out")); return;
        }
        if (d != null && d.request.equals(packet.requestId()) && d.peer.equals(packet.peer()) && current(d.connection, d.owner) && !d.future.isDone()) {
            if (packet.result() instanceof S2CPlayerVoiceMessagePacket.Error error) failDownload(d, new IllegalStateException("Voice read: " + error.code()));
            else if (packet.result() instanceof S2CPlayerVoiceMessagePacket.PlaybackChunk chunk) {
                if (!d.message.equals(chunk.message())) { failDownload(d, new IllegalArgumentException("Voice metadata mismatch")); return; }
                try {
                    if (d.assembler.accept(chunk.index(), chunk.count(), d.ref, chunk.data()) == VoiceChunkAssembler.Result.COMPLETE) {
                        download = null; d.future.complete(d.assembler.audio());
                    }
                } catch (IllegalArgumentException e) { failDownload(d, e); }
            }
            return;
        }
        Upload u = active;
        if (u == null || !current(u) || !u.request.equals(packet.requestId()) || !u.peer.equals(packet.peer())) return;
        if (System.nanoTime() >= u.deadline) { finish(u, Status.TIMEOUT, null, null); return; }
        if (packet.result() instanceof S2CPlayerVoiceMessagePacket.Error error) {
            finish(u, Status.ERROR, error.code(), null); return;
        }
        if (!(packet.result() instanceof S2CPlayerVoiceMessagePacket.UploadReceipt receipt) || receipt.stage() != u.stage) return;
        if (u.stage == UploadStage.COMMIT) {
            var message = receipt.message();
            if (!message.sender().equals(owner) || message.byteSize() != u.wav.length || !message.contentHash().equals(u.hash)) return;
            add(u.peer, message); finish(u, Status.SUCCESS, null, message); return;
        }
        if (u.stage == UploadStage.CHUNK) u.index++;
        if (u.index < VoiceProtocol.chunkCount(u.wav.length)) {
            int start = u.index * VoiceProtocol.MAX_CHUNK_BYTES;
            u.stage = UploadStage.CHUNK;
            send(u, new C2SPlayerVoiceMessagePacket.Chunk(u.index, Arrays.copyOfRange(u.wav, start, start + VoiceProtocol.chunkLength(u.wav.length, u.index))));
        } else {
            u.stage = UploadStage.COMMIT; send(u, new C2SPlayerVoiceMessagePacket.Commit());
        }
    }
    private static boolean add(UUID peer, PlayerVoiceMessage message) {
        if (messages.computeIfAbsent(peer, ignored -> new LinkedHashMap<>()).putIfAbsent(message.messageId(), message) != null) return false;
        sortedMessages.remove(peer);
        return true;
    }
    public static List<PlayerVoiceMessage> messages(UUID peer) {
        var list = messages.get(peer);
        if (list == null || list.isEmpty()) return List.of();
        return sortedMessages.computeIfAbsent(peer, ignored ->
                list.values().stream().sorted(Comparator.comparingLong(PlayerVoiceMessage::sequence)).toList());
    }
    public static List<UploadResult> drainResults() { var copy = List.copyOf(results); results.clear(); return copy; }
    public static List<NewVoice> drainEvents() { var copy = List.copyOf(events); events.clear(); return copy; }
}
