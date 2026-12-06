package com.huhutalk.core.voice;

import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallState.Kind;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SPlayerCallPacket;
import com.huhutalk.network.S2CPlayerCallPacket;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Server-thread adapter. Register handle, tick, logout and stop with the host lifecycle. */
public final class PlayerCallSignalService {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final long TIMEOUT = 30_000_000_000L;
    private static final long DIAL_INTERVAL = 1_000_000_000L;
    private static final Map<MinecraftServer, PlayerCallSessions> SESSIONS = new HashMap<>();
    private static final Map<ServerPlayer, Long> LAST_DIAL = new WeakHashMap<>();
    private PlayerCallSignalService() {}

    private static PlayerCallSessions sessions(MinecraftServer server) {
        return SESSIONS.computeIfAbsent(server, s -> new PlayerCallSessions(
                id -> s.getPlayerList().getPlayer(id.uuid()) != null, System::nanoTime, TIMEOUT));
    }
    private static boolean negotiated(ServerPlayer p) {
        return NetworkRegistry.hasChannel(p.connection, C2SPlayerCallPacket.TYPE.id())
                && NetworkRegistry.hasChannel(p.connection, S2CPlayerCallPacket.TYPE.id());
    }
    private static boolean maidBusy(MinecraftServer server, UUID id) {
        return com.huhutalk.core.social.GroupVideoService.hasActiveCall(server, id)
                || MaidModPresence.isLoaded() && VoiceCallService.occupiesPlayer(server, id);
    }
    public static void handle(ServerPlayer player, C2SPlayerCallPacket packet) {
        MinecraftServer server = player.getServer();
        if (server == null) return;
        if (!server.isSameThread()) { server.execute(() -> handle(player, packet)); return; }
        if (server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        PlayerCallSessions calls = sessions(server);
        publish(server, calls.tick());
        if (!negotiated(player)) return;
        PlayerIdentity actor = new PlayerIdentity(player.getUUID());
        PlayerCallSessions.Result result;
        if (packet.operation() == C2SPlayerCallPacket.Operation.DIAL) {
            long now = System.nanoTime(); Long last = LAST_DIAL.get(player);
            if (last != null && now - last < DIAL_INTERVAL) result = new PlayerCallSessions.Result(PlayerCallSessions.Code.RATE_LIMITED, null);
            else {
                LAST_DIAL.put(player, now);
                ServerPlayer target = server.getPlayerList().getPlayer(packet.subject());
                if (target == null) result = new PlayerCallSessions.Result(PlayerCallSessions.Code.OFFLINE, null);
                else if (!negotiated(target)) result = new PlayerCallSessions.Result(PlayerCallSessions.Code.UNSUPPORTED, null);
                else if (maidBusy(server, player.getUUID()) || maidBusy(server, target.getUUID())) result = new PlayerCallSessions.Result(PlayerCallSessions.Code.BUSY, null);
                else result = calls.invite(actor, new PlayerIdentity(target.getUUID()), packet.kind());
            }
        } else {
            result = switch (packet.operation()) {
                case ACCEPT -> calls.accept(actor, packet.subject());
                case REJECT -> calls.reject(actor, packet.subject());
                case CANCEL -> calls.cancel(actor, packet.subject());
                case HANGUP -> calls.hangup(actor, packet.subject());
                case DIAL -> throw new IllegalStateException();
            };
        }
        PlayerCallState accepted = result.state();
        if (packet.operation() == C2SPlayerCallPacket.Operation.ACCEPT
                && result.code() == PlayerCallSessions.Code.OK && accepted != null
                && accepted.phase() == PlayerCallState.Phase.CONNECTED) {
            try {
                new PlayerTextMessageStore(server.getWorldPath(LevelResource.ROOT))
                        .recordConnectedCall(accepted.caller().uuid(), accepted.recipient().uuid());
            } catch (IOException failure) {
                LOGGER.warn("Failed to persist a connected HuhuTalk call", failure);
            }
        }
        send(player, new S2CPlayerCallPacket(packet.requestId(), result.code(), result.state()));
        if (result.state() != null) {
            PlayerCallState s = result.state();
            UUID peer = s.caller().equals(actor) ? s.recipient().uuid() : s.caller().uuid();
            ServerPlayer recipient = server.getPlayerList().getPlayer(peer);
            if (recipient != null) send(recipient, new S2CPlayerCallPacket(null, result.code(), s));
        }
    }
    private static void send(ServerPlayer player, S2CPlayerCallPacket packet) {
        if (negotiated(player)) PacketDistributor.sendToPlayer(player, packet);
    }
    private static void publish(MinecraftServer server, Iterable<PlayerCallState> states) {
        for (PlayerCallState s : states) {
            ServerPlayer a = server.getPlayerList().getPlayer(s.caller().uuid());
            ServerPlayer b = server.getPlayerList().getPlayer(s.recipient().uuid());
            if (a != null) send(a, new S2CPlayerCallPacket(null, PlayerCallSessions.Code.OK, s));
            if (b != null) send(b, new S2CPlayerCallPacket(null, PlayerCallSessions.Code.OK, s));
        }
    }
    public static void tick(MinecraftServer server) {
        PlayerCallSessions calls = SESSIONS.get(server);
        if (calls != null) publish(server, calls.tick());
    }
    public static void logout(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        LAST_DIAL.remove(player);
        if (server == null) return;
        PlayerCallSessions calls = SESSIONS.get(server);
        if (calls != null) calls.logout(new PlayerIdentity(player.getUUID())).ifPresent(s -> publish(server, java.util.List.of(s)));
    }
    public static void stop(MinecraftServer server) {
        PlayerCallSessions calls = SESSIONS.remove(server);
        if (calls != null) publish(server, calls.stop());
        LAST_DIAL.keySet().removeIf(p -> p.getServer() == server);
    }
    public static boolean hasActiveCall(MinecraftServer server, UUID player) {
        PlayerCallSessions calls = SESSIONS.get(server);
        if (calls == null) return false;
        publish(server, calls.tick());
        return calls.hasCall(new PlayerIdentity(player));
    }
    public static boolean permitsMedia(MinecraftServer server, UUID callId, UUID sender, UUID receiver, Kind kind) {
        PlayerCallSessions calls = SESSIONS.get(server);
        if (calls == null) return false;
        return calls.permitsMedia(callId, new PlayerIdentity(sender), new PlayerIdentity(receiver), kind);
    }
}
