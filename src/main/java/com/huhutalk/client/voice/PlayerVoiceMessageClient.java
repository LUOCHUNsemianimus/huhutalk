package com.huhutalk.client.voice;

import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.ErrorCode;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.UploadStage;
import com.huhutalk.common.voice.VoiceProtocol;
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
    private static final Map<UUID, LinkedHashMap<UUID, PlayerVoiceMessage>> messages = new HashMap<>();
    private static final List<UploadResult> results = new ArrayList<>();
    private static final List<NewVoice> events = new ArrayList<>();
    private static Upload active;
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
        if (u == null) return;
        if (!current(u)) finish(u, Status.DISCONNECTED, null, null);
        else if (System.nanoTime() >= u.deadline) {
            send(u, new C2SPlayerVoiceMessagePacket.Cancel());
            finish(u, Status.TIMEOUT, null, null);
        }
    }
    public static void onConnectionReset() {
        Upload u = active;
        messages.clear(); events.clear(); results.clear();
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
            if (delivery.message().sender().equals(packet.peer())) add(packet.peer(), delivery.message());
            return;
        }
        Upload u = active;
        if (u == null || !current(u) || !u.request.equals(packet.requestId()) || !u.peer.equals(packet.peer())) return;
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
    private static void add(UUID peer, PlayerVoiceMessage message) {
        if (messages.computeIfAbsent(peer, ignored -> new LinkedHashMap<>()).putIfAbsent(message.messageId(), message) == null)
            events.add(new NewVoice(peer, message));
    }
    public static List<PlayerVoiceMessage> messages(UUID peer) {
        var list = messages.get(peer);
        return list == null ? List.of() : list.values().stream().sorted(Comparator.comparingLong(PlayerVoiceMessage::sequence)).toList();
    }
    public static List<UploadResult> drainResults() { var copy = List.copyOf(results); results.clear(); return copy; }
    public static List<NewVoice> drainEvents() { var copy = List.copyOf(events); events.clear(); return copy; }
}
