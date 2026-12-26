package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Slot;
import com.huhutalk.core.vision.VisionSites;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.integration.maid.MaidModPresence;
import java.io.IOException;
import java.net.URI;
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
        if (player.connection == null) return false;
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

    /** Only the official DeepSeek HTTPS endpoint without userinfo qualifies for inherited text reuse. */
    static boolean officialDeepSeekEndpoint(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            URI uri = URI.create(value.trim());
            return "https".equalsIgnoreCase(uri.getScheme())
                    && "api.deepseek.com".equalsIgnoreCase(uri.getHost())
                    && uri.getUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static void membershipChanged(MinecraftServer server, UUID group) {
        GroupBudgetService.membershipChanged(server, group);
        var service = SERVICES.get(server);
        if (service != null) service.membershipChanged(group);
        GroupChatScheduler.audienceChanged(server, group);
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
        public Optional<UUID> soleGroupPayer(UUID id) {
            if (!server.isSameThread()) return Optional.empty();
            try {
                var group = GroupChatService.store(server).group(id);
                if (group == null) return Optional.empty();
                return group.solePlayer().filter(owner -> {
                    ServerPlayer player = server.getPlayerList().getPlayer(owner);
                    return player != null && player.connection != null && paymentConnection(player);
                });
            } catch (IOException unavailable) {
                return Optional.empty();
            }
        }

        @Override
        public boolean requiresDeepSeekText() {
            return true;
        }

        @Override
        public String inheritedGroupKey(UUID identity, Slot slot) {
            if (identity == null || slot == null || !server.isSameThread() || !MaidModPresence.isLoaded()
                    || !platformOwner(identity)) return null;
            return slot == Slot.LLM ? deepSeekPlatformKey() : VoiceSettingsService.inheritedPlatformKey(server);
        }

        /** Server-side platform ownership only; group ownership alone never inherits a shared site key. */
        private boolean platformOwner(UUID identity) {
            ServerPlayer player = server.getPlayerList().getPlayer(identity);
            if (player != null) {
                if (!paymentConnection(player)) return false;
                if (server.isSingleplayer()) return server.isSingleplayerOwner(player.getGameProfile());
                return server.isDedicatedServer() && server.usesAuthentication() && player.hasPermissions(4);
            }
            if (!server.isDedicatedServer() || !server.usesAuthentication()) return false;
            var profile = server.getProfileCache().get(identity);
            if (profile.isEmpty()) return false;
            var entry = server.getPlayerList().getOps().get(profile.get());
            return entry != null && entry.getLevel() >= 4;
        }

        private String deepSeekPlatformKey() {
            try {
                var site = VisionSites.resolve("deepseek");
                return "deepseek".equals(site.siteId()) && site.hasKey()
                        && officialDeepSeekEndpoint(site.url()) ? site.apiKey() : null;
            } catch (RuntimeException unavailable) {
                return null;
            }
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
