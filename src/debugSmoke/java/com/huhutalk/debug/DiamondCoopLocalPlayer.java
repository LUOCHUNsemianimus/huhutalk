package com.huhutalk.debug;

import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import net.minecraft.core.Registry;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.PacketBundlePacker;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundCustomReportDetailsPacket;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPopPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ClientboundServerLinksPacket;
import net.minecraft.network.protocol.common.ClientboundStoreCookiePacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundResetChatPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.login.ClientLoginPacketListener;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.ClientboundGameProfilePacket;
import net.minecraft.network.protocol.login.ClientboundHelloPacket;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.payload.CommonRegisterPayload;
import net.neoforged.neoforge.network.payload.CommonVersionPayload;
import net.neoforged.neoforge.network.payload.KnownRegistryDataMapsPayload;
import net.neoforged.neoforge.network.payload.KnownRegistryDataMapsReplyPayload;
import net.neoforged.neoforge.network.payload.MinecraftRegisterPayload;
import net.neoforged.neoforge.network.payload.MinecraftUnregisterPayload;
import net.neoforged.neoforge.network.payload.ModdedNetworkPayload;
import net.neoforged.neoforge.network.payload.ModdedNetworkQueryPayload;
import net.neoforged.neoforge.network.payload.ModdedNetworkSetupFailedPayload;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/** Headless client for the integrated server's standard local login. */
final class DiamondCoopLocalPlayer implements AutoCloseable, ClientLoginPacketListener, ClientConfigurationPacketListener {
    private final ConcurrentLinkedQueue<String> transportStages = new ConcurrentLinkedQueue<>();
    private final MinecraftServer server;
    private final Connection peer;
    private final Consumer<CustomPacketPayload> observePayload;
    private final Map<UUID, Response> replies = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<TeamNotice> teamNotices = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> textSourceNotices = new ConcurrentLinkedQueue<>();
    private ConnectionProtocol protocol = ConnectionProtocol.LOGIN;
    private UUID profileId;
    private boolean negotiated;
    private volatile JoinedPlayer joined;
    private volatile String disconnectReason;
    private volatile int keepAliveReplies;
    private Vec3 position = Vec3.ZERO;
    private float yaw;
    private float pitch;

    private record JoinedPlayer(UUID id, int entityId) {}
    record TeamNotice(String key, String text, List<String> arguments) {}

    List<String> textSourceNotices() {
        return List.copyOf(textSourceNotices);
    }

    DiamondCoopLocalPlayer(MinecraftServer server, String name) {
        this(server, name, payload -> {});
    }

    DiamondCoopLocalPlayer(MinecraftServer server, String name, Consumer<CustomPacketPayload> observePayload) {
        this.server = server;
        this.observePayload = observePayload;
        peer = Connection.connectToLocalServer(server.getConnection().startMemoryChannel());
        transportStages.add("memory_connected");
        try {
            peer.initiateServerboundPlayConnection("localhost", 0, this);
            send(new ServerboundHelloPacket(name, UUIDUtil.createOfflinePlayerUUID(name)));
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    List<String> transportStages() {
        return List.copyOf(transportStages);
    }

    String transportLoss() {
        if (disconnectReason != null) return disconnectReason;
        if (peer.isConnected()) return "";
        var details = peer.getDisconnectionDetails();
        return details == null ? "end of stream" : details.reason().getString();
    }

    boolean hasPlayChannel(ResourceLocation id) {
        return NetworkRegistry.hasChannel(peer, ConnectionProtocol.PLAY, id);
    }

    ServerPlayer joinedPlayer() {
        requireConnected();
        var accepted = joined;
        if (accepted == null) return null;
        var player = server.getPlayerList().getPlayer(accepted.id());
        if (player != null && player.getId() != accepted.entityId()) {
            throw new IllegalStateException("owner_play_join_entity_mismatch");
        }
        return player;
    }

    void send(Request request) {
        sendPayload(request.payload());
    }

    void sendPayload(CustomPacketPayload payload) {
        requireConnected();
        if (joined == null || !NetworkRegistry.hasChannel(peer, ConnectionProtocol.PLAY, payload.type().id())) {
            throw new IllegalStateException("local_peer_play_channel_not_ready: " + payload.type().id());
        }
        send(new ServerboundCustomPayloadPacket(payload));
    }

    Response take(UUID request) {
        requireConnected();
        return replies.remove(request);
    }

    TeamNotice takeTeamNotice() {
        return teamNotices.poll();
    }

    int keepAliveReplies() {
        return keepAliveReplies;
    }

    void requireConnected() {
        if (!peer.isConnected() || disconnectReason != null) {
            var details = peer.getDisconnectionDetails();
            var reason = disconnectReason != null ? disconnectReason : details == null ? "end of stream" : details.reason().getString();
            throw new IllegalStateException("owner_local_peer_disconnected: " + reason);
        }
    }

    @Override
    public void close() {
        peer.disconnect(Component.literal("Diamond coop fixture finished"));
    }

    @Override
    public void handleGameProfile(ClientboundGameProfilePacket packet) {
        transportStages.add("game_profile");
        profileId = packet.gameProfile().getId();
        protocol = ConnectionProtocol.CONFIGURATION;
        peer.setupInboundProtocol(ConfigurationProtocols.CLIENTBOUND, this);
        send(ServerboundLoginAcknowledgedPacket.INSTANCE);
        peer.setupOutboundProtocol(ConfigurationProtocols.SERVERBOUND);
        send(new ServerboundClientInformationPacket(ClientInformation.createDefault()));
    }

    @Override
    public void handleConfigurationFinished(ClientboundFinishConfigurationPacket packet) {
        if (!negotiated) throw new IllegalStateException("owner_configuration_has_no_negotiated_channels");

        var buffers = RegistryFriendlyByteBuf.decorator(server.registryAccess(), getConnectionType());
        var incoming = GameProtocols.CLIENTBOUND_TEMPLATE.bind(buffers);
        var channel = peer.channel();
        channel.pipeline().addBefore(HandlerNames.PACKET_HANDLER, "diamond_owner_play", new SimpleChannelInboundHandler<Packet<?>>() {
            @Override
            protected void channelRead0(ChannelHandlerContext context, Packet<?> playPacket) {
                handlePlayPacket(playPacket);
            }
        });
        // The finish packet removed the configuration decoder. Install PLAY before acknowledging it.
        channel.writeAndFlush(UnconfiguredPipelineHandler.setupInboundProtocol(incoming).andThen(
                context -> context.pipeline().addAfter(HandlerNames.DECODER, "bundler",
                        new PacketBundlePacker(incoming.bundlerInfo())))).syncUninterruptibly();
        NetworkRegistry.onConfigurationFinished(this);
        transportStages.add("configuration_finished");
        send(ServerboundFinishConfigurationPacket.INSTANCE);
        peer.setupOutboundProtocol(GameProtocols.SERVERBOUND_TEMPLATE.bind(buffers));
    }

    private void handlePlayPacket(Packet<?> packet) {
        switch (packet) {
            case ClientboundBundlePacket bundle -> bundle.subPackets().forEach(this::handlePlayPacket);
            case ClientboundLoginPacket login -> {
                transportStages.add("game_login:" + profileId + ":" + login.playerId());
                joined = new JoinedPlayer(profileId, login.playerId());
            }
            case ClientboundKeepAlivePacket keepAlive -> peer.send(new ServerboundKeepAlivePacket(keepAlive.getId()),
                    PacketSendListener.thenRun(() -> keepAliveReplies++));
            case ClientboundPingPacket ping -> handlePing(ping);
            case ClientboundPlayerPositionPacket teleport -> confirmPosition(teleport);
            case ClientboundChunkBatchFinishedPacket batch -> send(new ServerboundChunkBatchReceivedPacket(8));
            case ClientboundCustomPayloadPacket custom -> {
                if (custom.payload() instanceof Response response && response.request() != null) {
                    replies.put(response.request(), response);
                }
                observePayload.accept(custom.payload());
            }
            case ClientboundSystemChatPacket chat -> {
                var message = chat.content();
                if (message.getContents() instanceof TranslatableContents translated
                        && translated.getKey().startsWith("huhutalk.group.dialogue.source.")) {
                    textSourceNotices.add(translated.getKey());
                }
                if (message.getContents() instanceof TranslatableContents translated
                        && translated.getKey().startsWith("message.huhutalk.team.")) {
                    teamNotices.add(new TeamNotice(translated.getKey(), message.getString(),
                            java.util.Arrays.stream(translated.getArgs()).map(String::valueOf).toList()));
                }
            }
            case ClientboundDisconnectPacket disconnect -> handleDisconnect(disconnect);
            case ClientboundStartConfigurationPacket reconfigure -> unexpected(reconfigure);
            default -> {
                // World, inventory and rendering updates have no client-side consumer in this fixture.
            }
        }
    }

    private void confirmPosition(ClientboundPlayerPositionPacket packet) {
        var relative = packet.getRelativeArguments();
        position = new Vec3(packet.getX() + (relative.contains(RelativeMovement.X) ? position.x : 0),
                packet.getY() + (relative.contains(RelativeMovement.Y) ? position.y : 0),
                packet.getZ() + (relative.contains(RelativeMovement.Z) ? position.z : 0));
        yaw = packet.getYRot() + (relative.contains(RelativeMovement.Y_ROT) ? yaw : 0);
        pitch = packet.getXRot() + (relative.contains(RelativeMovement.X_ROT) ? pitch : 0);
        send(new ServerboundAcceptTeleportationPacket(packet.getId()));
        send(new ServerboundMovePlayerPacket.PosRot(position.x, position.y, position.z, yaw, pitch, false));
    }

    @Override
    public void handleCustomPayload(ClientboundCustomPayloadPacket packet) {
        switch (packet.payload()) {
            case ModdedNetworkQueryPayload query -> NetworkRegistry.onNetworkQuery(this);
            case ModdedNetworkPayload result -> {
                NetworkRegistry.initializeNeoForgeConnection(this, result.setup());
                transportStages.add("neoforge_channels_negotiated");
                negotiated = true;
            }
            case ModdedNetworkSetupFailedPayload failed ->
                    disconnect(Component.literal("Diamond owner channel negotiation failed: " + failed.failureReasons()));
            case MinecraftRegisterPayload register -> NetworkRegistry.onMinecraftRegister(peer, register.newChannels());
            case MinecraftUnregisterPayload unregister -> NetworkRegistry.onMinecraftUnregister(peer, unregister.forgottenChannels());
            case CommonVersionPayload version -> NetworkRegistry.checkCommonVersion(this, version);
            case CommonRegisterPayload register -> NetworkRegistry.onCommonRegister(this, register);
            case KnownRegistryDataMapsPayload maps -> replyToDataMaps(maps);
            default -> {
                // The local peer already shares the process's registries and config.
            }
        }
    }

    private void replyToDataMaps(KnownRegistryDataMapsPayload maps) {
        // The integrated server and peer share the same set of registered data maps.
        Map<ResourceKey<? extends Registry<?>>, Collection<ResourceLocation>> known = new HashMap<>();
        maps.dataMaps().forEach((registry, entries) ->
                known.put(registry, entries.stream().map(KnownRegistryDataMapsPayload.KnownDataMap::id).toList()));
        send(new KnownRegistryDataMapsReplyPayload(known));
    }

    @Override
    public void handleSelectKnownPacks(ClientboundSelectKnownPacks packet) {
        // Use the integrated server's live registries for play decoding, without opening client packs.
        send(new ServerboundSelectKnownPacks(List.of()));
    }

    @Override public void handleKeepAlive(ClientboundKeepAlivePacket packet) { send(new ServerboundKeepAlivePacket(packet.getId())); }
    @Override public void handlePing(ClientboundPingPacket packet) { send(new ServerboundPongPacket(packet.getId())); }
    @Override public void handleDisconnect(ClientboundDisconnectPacket packet) { disconnect(packet.reason()); }
    @Override public void handleDisconnect(ClientboundLoginDisconnectPacket packet) { disconnect(packet.getReason()); }
    @Override public void handleHello(ClientboundHelloPacket packet) { unexpected(packet); }
    @Override public void handleCompression(ClientboundLoginCompressionPacket packet) { unexpected(packet); }
    @Override public void handleCustomQuery(ClientboundCustomQueryPacket packet) { unexpected(packet); }
    @Override public void handleRequestCookie(ClientboundCookieRequestPacket packet) { unexpected(packet); }
    @Override public void handleResourcePackPush(ClientboundResourcePackPushPacket packet) { unexpected(packet); }
    @Override public void handleTransfer(ClientboundTransferPacket packet) { unexpected(packet); }

    // Configuration data for client features that this headless peer does not initialize.
    @Override public void handleRegistryData(ClientboundRegistryDataPacket packet) {}
    @Override public void handleEnabledFeatures(ClientboundUpdateEnabledFeaturesPacket packet) {}
    @Override public void handleUpdateTags(ClientboundUpdateTagsPacket packet) {}
    @Override public void handleResetChat(ClientboundResetChatPacket packet) {}
    @Override public void handleResourcePackPop(ClientboundResourcePackPopPacket packet) {}
    @Override public void handleStoreCookie(ClientboundStoreCookiePacket packet) {}
    @Override public void handleCustomReportDetails(ClientboundCustomReportDetailsPacket packet) {}
    @Override public void handleServerLinks(ClientboundServerLinksPacket packet) {}

    @Override public ConnectionProtocol protocol() { return protocol; }
    @Override public ConnectionType getConnectionType() { return ConnectionType.NEOFORGE; }
    @Override public Connection getConnection() { return peer; }
    @Override public boolean isAcceptingMessages() { return peer.isConnected(); }
    @Override public void send(Packet<?> packet) { peer.send(packet); }
    @Override public void onDisconnect(DisconnectionDetails details) { disconnectReason = details.reason().getString(); }

    @Override
    public void disconnect(Component reason) {
        disconnectReason = reason.getString();
        peer.disconnect(reason);
    }

    private void unexpected(Packet<?> packet) {
        throw new IllegalStateException("owner_unexpected_local_packet: " + packet.type());
    }
}
