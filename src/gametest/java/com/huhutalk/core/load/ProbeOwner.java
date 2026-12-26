package com.huhutalk.core.load;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Joins a test player through the server's normal post-handshake player placement. */
record ProbeOwner(ServerPlayer player, EmbeddedChannel channel) implements AutoCloseable {
    static ProbeOwner connect(ServerLevel level, BlockPos stand) {
        UUID id = UUID.randomUUID();
        var player = new ServerPlayer(level.getServer(), level,
                new GameProfile(id, "supply-" + id.toString().substring(0, 8)));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        var probe = new ProbeOwner(player, channel);
        try {
            connection.setProtocol(ConnectionProtocol.PLAY);
            level.getServer().getPlayerList().placeNewPlayer(connection, player);
            player.connection.teleport(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 0, 0);
            player.setNoGravity(true);
            player.setInvulnerable(true);
            return probe;
        } catch (RuntimeException | AssertionError failure) {
            try {
                probe.close();
            } catch (RuntimeException | AssertionError cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    @Override
    public void close() {
        try {
            if (player.getServer().getPlayerList().getPlayer(player.getUUID()) == player) {
                player.connection.onDisconnect(Component.literal("Supply GameTest finished"));
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
