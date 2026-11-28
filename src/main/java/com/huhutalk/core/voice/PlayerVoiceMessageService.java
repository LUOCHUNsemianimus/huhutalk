package com.huhutalk.core.voice;

import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.*;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.ErrorCode;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.UploadStage;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.network.C2SPlayerVoiceMessagePacket;
import com.huhutalk.network.S2CPlayerVoiceMessagePacket;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-thread-only entry points; registration and lifecycle wiring belong to the caller. */
public final class PlayerVoiceMessageService {
    private static final long EXPIRY_NANOS = 60_000_000_000L;
    private static final long RATE_NANOS = 250_000_000L;
    private static final Map<MinecraftServer, State> STATES = new IdentityHashMap<>();
    private PlayerVoiceMessageService() {}

    public static void handle(ServerPlayer player, C2SPlayerVoiceMessagePacket packet) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        if (!NetworkRegistry.hasChannel(player.connection, S2CPlayerVoiceMessagePacket.TYPE.id())) return;
        State state = STATES.computeIfAbsent(server, ignored -> new State());
        purge(server, state);
        UUID owner = player.getUUID(), peer = packet.peer();
        var op = packet.operation();
        try {
            if (owner.equals(peer)) { error(player, packet, ErrorCode.INVALID_REQUEST); return; }
            PlayerTextMessageStore store = new PlayerTextMessageStore(server.getWorldPath(LevelResource.ROOT));
            if (op instanceof C2SPlayerVoiceMessagePacket.Begin || op instanceof C2SPlayerVoiceMessagePacket.History || op instanceof C2SPlayerVoiceMessagePacket.Read) {
                if (!rate(state, player, op.getClass())) { error(player, packet, ErrorCode.RATE_LIMITED); return; }
                if (server.getPlayerList().getPlayer(peer) == null && server.getProfileCache().get(peer).isEmpty()
                        && !PlayerContactBook.get(server).list(new PlayerIdentity(owner)).containsKey(new PlayerIdentity(peer))
                        && !store.hasConversation(owner, peer)) { error(player, packet, ErrorCode.UNKNOWN_PLAYER); return; }
            }
            if (op instanceof C2SPlayerVoiceMessagePacket.Begin begin) {
                if (state.uploads.containsKey(owner) || state.uploads.size() >= 8) { error(player, packet, ErrorCode.BUSY); return; }
                VoiceMessageRef ref = new VoiceMessageRef(packet.requestId().toString(), begin.contentHash(), begin.byteSize(), 1, "player");
                state.uploads.put(owner, new Upload(player, peer, packet.requestId(), ref, System.nanoTime()));
                reply(player, packet.requestId(), peer, new S2CPlayerVoiceMessagePacket.UploadReceipt(UploadStage.BEGIN, null));
            } else if (op instanceof C2SPlayerVoiceMessagePacket.Chunk chunk) {
                Upload upload = matching(state, player, packet);
                if (upload == null) { error(player, packet, ErrorCode.NOT_FOUND); return; }
                upload.assembler.accept(chunk.index(), VoiceProtocol.chunkCount(upload.ref.byteSize()), upload.ref, chunk.data());
                reply(player, packet.requestId(), peer, new S2CPlayerVoiceMessagePacket.UploadReceipt(UploadStage.CHUNK, null));
            } else if (op instanceof C2SPlayerVoiceMessagePacket.Cancel) {
                Upload upload = matching(state, player, packet);
                if (upload == null) { error(player, packet, ErrorCode.NOT_FOUND); return; }
                state.uploads.remove(owner);
                reply(player, packet.requestId(), peer, new S2CPlayerVoiceMessagePacket.UploadReceipt(UploadStage.CANCEL, null));
            } else if (op instanceof C2SPlayerVoiceMessagePacket.Commit) {
                Upload upload = matching(state, player, packet);
                PlayerVoiceMessage message;
                boolean delivered = false;
                if (upload == null) {
                    if (!rate(state, player, C2SPlayerVoiceMessagePacket.Commit.class)) { error(player, packet, ErrorCode.RATE_LIMITED); return; }
                    message = store.voiceByRequest(owner, peer, packet.requestId());
                    store.readVoice(owner, peer, message.messageId());
                } else {
                    if (!upload.assembler.isComplete()) { error(player, packet, ErrorCode.AUDIO_INVALID); return; }
                    message = store.sendVoice(owner, peer, packet.requestId(), upload.assembler.audio());
                    state.uploads.remove(owner);
                    delivered = true;
                }
                reply(player, packet.requestId(), peer, new S2CPlayerVoiceMessagePacket.UploadReceipt(UploadStage.COMMIT, message));
                ServerPlayer target = server.getPlayerList().getPlayer(peer);
                if (delivered && target != null) reply(target, packet.requestId(), owner, new S2CPlayerVoiceMessagePacket.Delivery(message));
            } else if (op instanceof C2SPlayerVoiceMessagePacket.History history) {
                reply(player, packet.requestId(), peer, new S2CPlayerVoiceMessagePacket.HistoryPage(store.voiceHistory(owner, peer, history.afterSequence(), history.limit())));
            } else if (op instanceof C2SPlayerVoiceMessagePacket.Read read) {
                PlayerVoiceMessage message = store.voiceMessage(owner, peer, read.messageId());
                byte[] audio = store.readVoice(owner, peer, read.messageId());
                int count = VoiceProtocol.chunkCount(audio.length);
                for (int i = 0; i < count; i++) {
                    int start = i * VoiceProtocol.MAX_CHUNK_BYTES;
                    reply(player, packet.requestId(), peer, new S2CPlayerVoiceMessagePacket.PlaybackChunk(message, i, count, Arrays.copyOfRange(audio, start, start + VoiceProtocol.chunkLength(audio.length, i))));
                }
            }
        } catch (NoSuchFileException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.NOT_FOUND); }
        catch (VoiceException e) { releaseFailed(state, player, packet); error(player, packet, e.code() == VoiceException.Code.AUDIO_TOO_LARGE ? ErrorCode.AUDIO_TOO_LARGE : ErrorCode.AUDIO_INVALID); }
        catch (IllegalArgumentException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.AUDIO_INVALID); }
        catch (IllegalStateException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.CONFLICT); }
        catch (IOException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.INTERNAL); }
    }

    private static void releaseFailed(State state, ServerPlayer player, C2SPlayerVoiceMessagePacket packet) {
        if ((packet.operation() instanceof C2SPlayerVoiceMessagePacket.Chunk || packet.operation() instanceof C2SPlayerVoiceMessagePacket.Commit)
                && matching(state, player, packet) != null) state.uploads.remove(player.getUUID());
    }
    private static Upload matching(State state, ServerPlayer player, C2SPlayerVoiceMessagePacket p) {
        Upload u = state.uploads.get(player.getUUID());
        return u != null && u.player == player && u.peer.equals(p.peer()) && u.request.equals(p.requestId()) ? u : null;
    }
    private static boolean rate(State state, ServerPlayer player, Class<?> operation) {
        Map<Class<?>, Long> times = state.rates.computeIfAbsent(player, ignored -> new HashMap<>());
        long now = System.nanoTime(); Long previous = times.get(operation);
        if (previous != null && now - previous < RATE_NANOS) return false;
        times.put(operation, now); return true;
    }
    private static void purge(MinecraftServer server, State state) {
        long now = System.nanoTime();
        state.uploads.values().removeIf(u -> now - u.started >= EXPIRY_NANOS || server.getPlayerList().getPlayer(u.player.getUUID()) != u.player);
        state.rates.keySet().removeIf(p -> server.getPlayerList().getPlayer(p.getUUID()) != p);
    }
    public static void tick(MinecraftServer server) { State state = STATES.get(server); if (state != null) purge(server, state); }
    public static void onPlayerGone(ServerPlayer player) {
        State state = STATES.get(player.getServer());
        if (state != null) { state.uploads.values().removeIf(u -> u.player == player); state.rates.remove(player); }
    }
    public static void onServerStopping(MinecraftServer server) { STATES.remove(server); }
    private static void error(ServerPlayer player, C2SPlayerVoiceMessagePacket p, ErrorCode code) { reply(player, p.requestId(), p.peer(), new S2CPlayerVoiceMessagePacket.Error(code)); }
    private static void reply(ServerPlayer player, UUID request, UUID peer, S2CPlayerVoiceMessagePacket.Result result) {
        if (NetworkRegistry.hasChannel(player.connection, S2CPlayerVoiceMessagePacket.TYPE.id())) PacketDistributor.sendToPlayer(player, new S2CPlayerVoiceMessagePacket(request, peer, result));
    }
    private static final class State {
        final Map<UUID, Upload> uploads = new HashMap<>();
        final Map<ServerPlayer, Map<Class<?>, Long>> rates = new IdentityHashMap<>();
    }
    private static final class Upload {
        final ServerPlayer player; final UUID peer, request; final VoiceMessageRef ref; final VoiceChunkAssembler assembler; final long started;
        Upload(ServerPlayer player, UUID peer, UUID request, VoiceMessageRef ref, long started) {
            this.player = player; this.peer = peer; this.request = request; this.ref = ref; this.started = started; this.assembler = new VoiceChunkAssembler(ref);
        }
    }
}
