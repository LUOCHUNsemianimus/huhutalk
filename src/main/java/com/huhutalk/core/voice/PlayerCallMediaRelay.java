package com.huhutalk.core.voice;

import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.core.social.GroupVideoService;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import com.huhutalk.network.GroupVideoPayloads.MaidFrame;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-thread relay. The host registers handle, disconnect, tick and stop. */
public final class PlayerCallMediaRelay {
    static final long SECOND = 1_000_000_000L;
    static final int AUDIO_BYTES_PER_SECOND = PlayerCallMediaFrame.AUDIO_FRAME_BYTES * 60;
    static final int VIDEO_FRAMES_PER_SECOND = 120;
    static final int VIDEO_BYTES_PER_SECOND = 6 * 1024 * 1024;
    private static final Map<MinecraftServer, Map<ServerPlayer, State>> STATES = new HashMap<>();
    private static final Map<ServerPlayer, Map<UUID, State>> MAIDS = new HashMap<>();
    private PlayerCallMediaRelay() { }

    private record Usage(long time, int bytes) { }
    static final class State {
        UUID callId;
        UUID peer;
        long audioSequence = -1, videoSequence = -1;
        int nextFragment, fragmentCount;
        final ArrayDeque<Usage> audio = new ArrayDeque<>(), video = new ArrayDeque<>();
        final ArrayDeque<Long> videoFrames = new ArrayDeque<>();
        int audioBytes, videoBytes;

        void expire(long now) {
            while (!audio.isEmpty() && now - audio.peekFirst().time() >= SECOND) audioBytes -= audio.removeFirst().bytes();
            while (!video.isEmpty() && now - video.peekFirst().time() >= SECOND) videoBytes -= video.removeFirst().bytes();
            while (!videoFrames.isEmpty() && now - videoFrames.peekFirst() >= SECOND) videoFrames.removeFirst();
        }
        boolean accept(PlayerCallMediaFrame f, long now) {
            expire(now);
            if (!f.callId().equals(callId) || !f.peer().equals(peer)) {
                callId = f.callId(); peer = f.peer();
                audioSequence = -1; videoSequence = -1; nextFragment = 0; fragmentCount = 0;
            }
            int size = f.data().length;
            if (f.kind() == PlayerCallMediaFrame.Kind.AUDIO) {
                if (f.sequence() <= audioSequence || audioBytes + size > AUDIO_BYTES_PER_SECOND) return false;
                audioSequence = f.sequence(); audio.addLast(new Usage(now, size)); audioBytes += size;
                return true;
            }
            boolean first = f.sequence() > videoSequence && f.fragmentIndex() == 0;
            boolean continuation = f.sequence() == videoSequence && f.fragmentIndex() == nextFragment
                    && f.fragmentCount() == fragmentCount && nextFragment < fragmentCount;
            if ((!first && !continuation) || videoBytes + size > VIDEO_BYTES_PER_SECOND
                    || first && videoFrames.size() >= VIDEO_FRAMES_PER_SECOND) return false;
            if (first) {
                videoSequence = f.sequence(); fragmentCount = f.fragmentCount();
                videoFrames.addLast(now);
            }
            nextFragment = f.fragmentIndex() + 1;
            video.addLast(new Usage(now, size)); videoBytes += size;
            return true;
        }
        boolean idle() { return audio.isEmpty() && video.isEmpty() && videoFrames.isEmpty(); }
    }

    private static boolean negotiated(ServerPlayer player) {
        return NetworkRegistry.hasChannel(player.connection, C2SPlayerCallMediaPacket.TYPE.id())
                && NetworkRegistry.hasChannel(player.connection, S2CPlayerCallMediaPacket.TYPE.id());
    }
    /** Must be invoked on the logical server thread by the packet handler. */
    public static void handle(ServerPlayer sender, C2SPlayerCallMediaPacket packet) {
        MinecraftServer server = sender.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(sender.getUUID()) != sender) return;
        PlayerCallMediaFrame frame = packet.frame();
        if (frame.callId().equals(frame.peer()) && negotiated(sender)) {
            var receivers = GroupVideoService.mediaRecipients(sender, frame);
            if (receivers.isEmpty() && !GroupVideoService.acceptsRecognitionMedia(sender, frame)) return;
            State state = STATES.computeIfAbsent(server, ignored -> new HashMap<>())
                    .computeIfAbsent(sender, ignored -> new State());
            if (!state.accept(frame, System.nanoTime())) return;
            var forwarded = forwarded(sender, frame);
            for (ServerPlayer receiver : receivers) PacketDistributor.sendToPlayer(receiver, forwarded);
            if (frame.kind() == PlayerCallMediaFrame.Kind.AUDIO) GroupVideoService.recognitionMedia(sender, frame);
            return;
        }
        ServerPlayer receiver = server.getPlayerList().getPlayer(frame.peer());
        if (receiver == null || !negotiated(sender) || !negotiated(receiver)) return;
        PlayerCallState.Kind kind = frame.kind() == PlayerCallMediaFrame.Kind.AUDIO
                ? PlayerCallState.Kind.VOICE : PlayerCallState.Kind.VIDEO;
        if (!PlayerCallSignalService.permitsMedia(server, frame.callId(), sender.getUUID(), receiver.getUUID(), kind)) return;
        State state = STATES.computeIfAbsent(server, ignored -> new HashMap<>()).computeIfAbsent(sender, ignored -> new State());
        if (!state.accept(frame, System.nanoTime())) return;
        PacketDistributor.sendToPlayer(receiver, forwarded(sender, frame));
    }
    private static S2CPlayerCallMediaPacket forwarded(ServerPlayer sender, PlayerCallMediaFrame frame) {
        return new S2CPlayerCallMediaPacket(new PlayerCallMediaFrame(frame.callId(), sender.getUUID(),
                frame.kind(), frame.sequence(), frame.fragmentIndex(), frame.fragmentCount(), frame.data()));
    }
    /** Called only after the group coordinator authenticates the owning camera client. */
    public static void relayMaid(ServerPlayer owner, MaidFrame packet, List<ServerPlayer> receivers) {
        PlayerCallMediaFrame frame = packet.frame();
        State state = MAIDS.computeIfAbsent(owner, ignored -> new HashMap<>())
                .computeIfAbsent(frame.peer(), ignored -> new State());
        if (!state.accept(frame, System.nanoTime())) return;
        for (ServerPlayer receiver : receivers) PacketDistributor.sendToPlayer(receiver, packet);
    }

    public static void disconnect(ServerPlayer player) {
        MAIDS.remove(player);
        MinecraftServer server = player.getServer();
        if (server == null) return;
        Map<ServerPlayer, State> states = STATES.get(server);
        if (states != null) states.remove(player);
    }
    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % 20 == 0) {
            long time = System.nanoTime();
            MAIDS.entrySet().removeIf(entry -> {
                if (entry.getKey().getServer() != server) return false;
                entry.getValue().values().removeIf(state -> {
                    state.expire(time);
                    return state.idle();
                });
                return entry.getValue().isEmpty();
            });
        }
        Map<ServerPlayer, State> states = STATES.get(server);
        if (states == null) return;
        long now = System.nanoTime();
        states.entrySet().removeIf(e -> {
            ServerPlayer player = e.getKey(); State state = e.getValue(); state.expire(now);
            if (server.getPlayerList().getPlayer(player.getUUID()) != player) return true;
            return state.idle() && !GroupVideoService.hasActiveCall(server, player.getUUID())
                    && !PlayerCallSignalService.permitsMedia(server, state.callId, player.getUUID(), state.peer, PlayerCallState.Kind.VOICE);
        });
        if (states.isEmpty()) STATES.remove(server);
    }
    public static void stop(MinecraftServer server) {
        STATES.remove(server);
        MAIDS.keySet().removeIf(player -> player.getServer() == server);
    }
}
