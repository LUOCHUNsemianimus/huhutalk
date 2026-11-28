package com.huhutalk.core.agent;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;

import java.util.Map;
import java.util.UUID;

final class ProbeOwner {
    @SuppressWarnings("unchecked")
    static ServerPlayer register(ServerLevel level) {
        var server = level.getServer();
        var owner = new ServerPlayer(server, level,
                new GameProfile(UUID.randomUUID(), "probe-owner"), ClientInformation.createDefault());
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
    static void unregister(ServerPlayer owner) {
        try {
            var field = PlayerList.class.getDeclaredField("playersByUUID");
            field.setAccessible(true);
            ((Map<UUID, ServerPlayer>) field.get(owner.getServer().getPlayerList())).remove(owner.getUUID(), owner);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }
}
