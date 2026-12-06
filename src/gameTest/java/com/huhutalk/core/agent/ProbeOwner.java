package com.huhutalk.core.agent;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.Map;
import java.util.UUID;

public final class ProbeOwner {
    public record Connected(ServerPlayer player, EmbeddedChannel channel) implements AutoCloseable {
        @Override
        public void close() {
            unregister(player);
            player.discard();
            channel.finishAndReleaseAll();
        }
    }

    public static Connected connect(ServerLevel level, BlockPos stand) {
        var connected = connectWithoutWorldJoin(level, stand);
        level.addNewPlayer(connected.player());
        return connected;
    }

    /** Connects the server-side test inventory and packet sink without a player join. */
    public static Connected connectWithoutWorldJoin(ServerLevel level, BlockPos stand) {
        var server = level.getServer();
        UUID playerId = UUID.randomUUID();
        var profile = new GameProfile(playerId, "probe-" + playerId.toString().substring(0, 8));
        var settings = ClientInformation.createDefault();
        var owner = new ServerPlayer(server, level, profile, settings);
        owner.setPos(stand.getX() + .5, stand.getY(), stand.getZ() + .5);
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        NetworkRegistry.configureMockConnection(connection);
        new ServerGamePacketListenerImpl(server, connection, owner,
                new CommonListenerCookie(profile, 0, settings, false, ConnectionType.NEOFORGE));
        register(owner);
        return new Connected(owner, channel);
    }

    static ServerPlayer register(ServerLevel level) {
        var server = level.getServer();
        var owner = new ServerPlayer(server, level,
                new GameProfile(UUID.randomUUID(), "probe-owner"), ClientInformation.createDefault());
        return register(owner);
    }

    @SuppressWarnings("unchecked")
    public static ServerPlayer register(ServerPlayer owner) {
        var server = owner.getServer();
        // Model only the already-authenticated owner lookup. GameTest mock connections lack
        // TLM's negotiated payloads, and these probes do not test a network connection.
        try {
            var field = PlayerList.class.getDeclaredField("playersByUUID");
            field.setAccessible(true);
            var players = (Map<UUID, ServerPlayer>) field.get(server.getPlayerList());
            players.put(owner.getUUID(), owner);
            return owner;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }
    @SuppressWarnings("unchecked")
    public static void unregister(ServerPlayer owner) {
        try {
            var field = PlayerList.class.getDeclaredField("playersByUUID");
            field.setAccessible(true);
            ((Map<UUID, ServerPlayer>) field.get(owner.getServer().getPlayerList())).remove(owner.getUUID(), owner);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }
}
