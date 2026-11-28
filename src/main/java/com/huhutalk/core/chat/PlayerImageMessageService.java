package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.UploadStage;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.network.C2SPlayerImageMessagePacket;
import com.huhutalk.network.S2CPlayerImageMessagePacket;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-thread-only entry points; registration and lifecycle wiring belong to the caller. */
public final class PlayerImageMessageService {
    private static final long EXPIRY_NANOS = 60_000_000_000L;
    private static final long RATE_NANOS = 250_000_000L;
    private static final Map<MinecraftServer, State> STATES = new IdentityHashMap<>();
    private PlayerImageMessageService() {}

    public static void handle(ServerPlayer player, C2SPlayerImageMessagePacket packet) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        if (!NetworkRegistry.hasChannel(player.connection, S2CPlayerImageMessagePacket.TYPE.id())) return;
        State state = STATES.computeIfAbsent(server, ignored -> new State());
        purge(server, state);
        UUID owner = player.getUUID(), peer = packet.peer();
        var op = packet.operation();
        try {
            if (owner.equals(peer)) { error(player, packet, ErrorCode.INVALID_REQUEST); return; }
            PlayerTextMessageStore store = new PlayerTextMessageStore(server.getWorldPath(LevelResource.ROOT));
            if (op instanceof C2SPlayerImageMessagePacket.Begin || op instanceof C2SPlayerImageMessagePacket.History || op instanceof C2SPlayerImageMessagePacket.Read) {
                if (!rate(state, player, op.getClass())) { error(player, packet, ErrorCode.RATE_LIMITED); return; }
                if (server.getPlayerList().getPlayer(peer) == null && server.getProfileCache().get(peer).isEmpty()
                        && !PlayerContactBook.get(server).list(new PlayerIdentity(owner)).containsKey(new PlayerIdentity(peer))
                        && !store.hasConversation(owner, peer)) { error(player, packet, ErrorCode.UNKNOWN_PLAYER); return; }
            }
            if (op instanceof C2SPlayerImageMessagePacket.Begin begin) {
                if (state.uploads.containsKey(owner) || state.uploads.size() >= 8) { error(player, packet, ErrorCode.BUSY); return; }
                state.uploads.put(owner, new Upload(player, peer, packet.requestId(), begin));
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.UploadReceipt(UploadStage.BEGIN, null));
            } else if (op instanceof C2SPlayerImageMessagePacket.Chunk chunk) {
                Upload upload = matching(state, player, packet);
                if (upload == null) { error(player, packet, ErrorCode.NOT_FOUND); return; }
                upload.accept(chunk.index(), chunk.data());
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.UploadReceipt(UploadStage.CHUNK, null));
            } else if (op instanceof C2SPlayerImageMessagePacket.Cancel) {
                Upload upload = matching(state, player, packet);
                if (upload == null) { error(player, packet, ErrorCode.NOT_FOUND); return; }
                state.uploads.remove(owner);
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.UploadReceipt(UploadStage.CANCEL, null));
            } else if (op instanceof C2SPlayerImageMessagePacket.Commit) {
                Upload upload = matching(state, player, packet);
                PlayerImageMessage message;
                boolean delivered = false;
                if (upload == null) {
                    if (!rate(state, player, C2SPlayerImageMessagePacket.Commit.class)) { error(player, packet, ErrorCode.RATE_LIMITED); return; }
                    message = store.imageByRequest(owner, peer, packet.requestId());
                    store.readImage(owner, peer, message.messageId());
                } else {
                    byte[] image = upload.assemble();
                    try {
                        store.imageByRequest(owner, peer, packet.requestId());
                    } catch (NoSuchFileException absent) {
                        delivered = true;
                    }
                    message = store.sendImage(owner, peer, packet.requestId(), upload.begin.caption(), image, upload.begin.kind());
                    state.uploads.remove(owner);
                }
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.UploadReceipt(UploadStage.COMMIT, message));
                ServerPlayer target = server.getPlayerList().getPlayer(peer);
                if (delivered && target != null) reply(target, packet.requestId(), owner, new S2CPlayerImageMessagePacket.Delivery(message));
            } else if (op instanceof C2SPlayerImageMessagePacket.History history) {
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.HistoryPage(store.imageHistory(owner, peer, history.afterSequence(), history.limit())));
            } else if (op instanceof C2SPlayerImageMessagePacket.Read read) {
                PlayerImageMessage message = store.imageMessage(owner, peer, read.messageId());
                byte[] image = store.readImage(owner, peer, read.messageId());
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.ReadBegin(message));
                for (int i = 0; i < PlayerImageMessageProtocol.chunkCount(image.length); i++) {
                    int start = i * PlayerImageMessageProtocol.MAX_CHUNK_BYTES;
                    reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.ReadChunk(i, Arrays.copyOfRange(image, start, start + PlayerImageMessageProtocol.chunkLength(image.length, i))));
                }
                reply(player, packet.requestId(), peer, new S2CPlayerImageMessagePacket.ReadEnd());
            }
        } catch (NoSuchFileException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.NOT_FOUND); }
        catch (ArchiveException e) { releaseFailed(state, player, packet); error(player, packet, e.code() == ArchiveException.Code.VALIDATION ? ErrorCode.IMAGE_INVALID : ErrorCode.INTERNAL); }
        catch (IllegalArgumentException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.IMAGE_INVALID); }
        catch (IllegalStateException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.CONFLICT); }
        catch (IOException e) { releaseFailed(state, player, packet); error(player, packet, ErrorCode.INTERNAL); }
    }

    private static void releaseFailed(State state, ServerPlayer player, C2SPlayerImageMessagePacket packet) {
        if ((packet.operation() instanceof C2SPlayerImageMessagePacket.Chunk || packet.operation() instanceof C2SPlayerImageMessagePacket.Commit)
                && matching(state, player, packet) != null) state.uploads.remove(player.getUUID());
    }
    private static Upload matching(State state, ServerPlayer player, C2SPlayerImageMessagePacket p) {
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
    private static void error(ServerPlayer player, C2SPlayerImageMessagePacket p, ErrorCode code) { reply(player, p.requestId(), p.peer(), new S2CPlayerImageMessagePacket.Error(code)); }
    private static void reply(ServerPlayer player, UUID request, UUID peer, S2CPlayerImageMessagePacket.Result result) {
        if (NetworkRegistry.hasChannel(player.connection, S2CPlayerImageMessagePacket.TYPE.id())) PacketDistributor.sendToPlayer(player, new S2CPlayerImageMessagePacket(request, peer, result));
    }
    private static final class State {
        final Map<UUID, Upload> uploads = new HashMap<>();
        final Map<ServerPlayer, Map<Class<?>, Long>> rates = new IdentityHashMap<>();
    }
    private static final class Upload {
        final ServerPlayer player; final UUID peer, request; final C2SPlayerImageMessagePacket.Begin begin;
        final byte[][] chunks; final long started = System.nanoTime(); int received;
        Upload(ServerPlayer player, UUID peer, UUID request, C2SPlayerImageMessagePacket.Begin begin) {
            this.player = player; this.peer = peer; this.request = request; this.begin = begin;
            this.chunks = new byte[PlayerImageMessageProtocol.chunkCount(begin.byteSize())][];
        }
        void accept(int index, byte[] data) {
            if (data.length != PlayerImageMessageProtocol.chunkLength(begin.byteSize(), index)) throw new IllegalArgumentException("Invalid chunk length");
            if (chunks[index] != null) {
                if (!Arrays.equals(chunks[index], data)) throw new IllegalArgumentException("Conflicting duplicate chunk");
                return;
            }
            chunks[index] = data; received++;
        }
        byte[] assemble() {
            if (received != chunks.length) throw new IllegalArgumentException("Incomplete image");
            byte[] image = new byte[begin.byteSize()]; int offset = 0;
            for (byte[] chunk : chunks) { System.arraycopy(chunk, 0, image, offset, chunk.length); offset += chunk.length; }
            if (!VoiceUploadProtocol.sha256Hex(image).equals(begin.contentHash())) throw new IllegalArgumentException("Invalid image hash");
            return image;
        }
    }
}
