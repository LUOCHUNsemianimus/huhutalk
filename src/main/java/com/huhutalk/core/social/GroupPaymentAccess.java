package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.network.transport.PacketTransport;
import java.io.IOException;
import java.time.Clock;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

public final class GroupPaymentAccess {
    private static final Map<MinecraftServer, GroupPaymentService> SERVICES = new IdentityHashMap<>();

    private GroupPaymentAccess() {}

    public static boolean paymentConnection(ServerPlayer player) {
        var server = player.getServer();
        var connection = player.connection.connection;
        if (server == null || !server.isSameThread() || !connection.isConnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player
                || !PacketTransport.supports(connection)) return false;
        return GroupPaymentService.trustedManagementTransport(server.isSingleplayer(), server.isDedicatedServer(),
                server.isSingleplayerOwner(player.getGameProfile()), connection.isMemoryConnection(),
                server.usesAuthentication(), connection.isEncrypted());
    }

    public static boolean paymentGroupMember(ServerPlayer player, UUID group) throws IOException {
        var state = GroupChatService.store(player.getServer()).group(group);
        return state != null && state.member(Actor.player(player.getUUID())) != null;
    }

    public static GroupPaymentService payments(MinecraftServer server) throws IOException {
        if (!server.isSameThread()) throw new IllegalStateException("Group payments require the server thread");
        var service = SERVICES.get(server);
        if (service == null) {
            service = GroupPaymentService.open(server.getWorldPath(LevelResource.ROOT).resolve("huhutalk-group-payments"),
                    new ServerAuthority(server), Clock.systemUTC());
            SERVICES.put(server, service);
        }
        return service;
    }

    public static void stop(MinecraftServer server) {
        var service = SERVICES.remove(server);
        if (service == null) return;
        try {
            service.close();
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not close group payments", failure);
        }
    }

    private record ServerAuthority(MinecraftServer server) implements GroupPaymentService.Authority {
        @Override
        public Optional<UUID> credentialOwner(Object connection) {
            if (!(connection instanceof ServerPlayer player) || player.getServer() != server
                    || !paymentConnection(player)) return Optional.empty();
            return Optional.of(player.getUUID());
        }

        @Override
        public boolean maySponsor(UUID groupId, UUID playerId) {
            if (!server.isSameThread()) return false;
            var player = server.getPlayerList().getPlayer(playerId);
            try {
                var group = GroupChatService.store(server).group(groupId);
                var actor = Actor.player(playerId);
                return group != null && group.member(actor) != null
                        && (GroupChatStore.isOwner(group, actor)
                            || player != null && (server.isSingleplayerOwner(player.getGameProfile())
                                || player.hasPermissions(4)));
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not verify group sponsor authority", failure);
                return false;
            }
        }

        @Override
        public boolean maySend(GroupDialogueScheduler.Request request, Stage stage, UUID maid) {
            return request.scope().call().isPresent()
                    ? GroupVideoService.maySend(server, request, stage, maid)
                    : GroupChatScheduler.maySend(server, request, stage, maid);
        }
    }
}
