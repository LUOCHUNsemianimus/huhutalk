package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

public final class ServerFeaturePayloads {
    public static final int MAID_VOICE_UPLOAD = 1 << 14;
    public static final int GROUP_PAYMENT_DEEPSEEK = 1 << 13;
    public static final int MAID_TIMELINE_REPLY = 1 << 12;
    private static final java.util.Set<Connection> MAID_TIMELINE_CLIENTS =
            java.util.Collections.newSetFromMap(new WeakHashMap<>());

    public static boolean supportsMaidTimelineReply(ServerPlayer player) {
        return isCurrentPlayer(player) && MAID_TIMELINE_CLIENTS.contains(player.connection.connection);
    }

    public record MaidTimelineReady() implements CustomPacketPayload {
        public static final Type<MaidTimelineReady> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "maid_timeline_reply_ready"));
        public static final StreamCodec<FriendlyByteBuf, MaidTimelineReady> CODEC =
                StreamCodec.of((buf, ready) -> {}, buf -> new MaidTimelineReady());

        @Override public Type<MaidTimelineReady> type() { return TYPE; }
    }

    static void registerMaidTimelineClient(ServerPlayer player) {
        if (isCurrentPlayer(player)) MAID_TIMELINE_CLIENTS.add(player.connection.connection);
    }

    public static final int CONVERSATION_WINDOWS_V1 = 1 << 11;
    public static final int GROUP_IDLE_ROSTER = 1 << 10;
    public static final int GROUP_OUTING = 1 << 9;

    public static final int GROUP_IMAGE_VISION = 1;
    public static final int GROUP_QUICK_SETUP = 1 << 1;

    public static final int SOCIAL_SETTINGS = 1 << 2;

    public static final int ASK_AI_MAID_DIRECTORY = 1 << 3;

    public static final int GROUP_REMINDER = 1 << 4;

    public static final int GROUP_SPACE_FORWARD = 1 << 5;

    public static final int MAID_SPACE_FORWARD = 1 << 6;

    public static final int MAID_FRAMED_SELFIE = 1 << 7;

    private static final java.util.Set<net.minecraft.network.Connection> SELFIE_CLIENTS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    public static void registerSelfieClient(net.minecraft.server.level.ServerPlayer owner) {
        if (owner.getServer() != null && owner.getServer().getPlayerList().getPlayer(owner.getUUID()) == owner
                && owner.connection.connection.isConnected()) {
            SELFIE_CLIENTS.add(owner.connection.connection);
        }
    }

    public static boolean supportsFramedSelfie(net.minecraft.server.level.ServerPlayer owner) {
        return owner.connection.connection.isConnected() && SELFIE_CLIENTS.contains(owner.connection.connection);
    }

    public record FramedSelfieReady() implements CustomPacketPayload {
        public static final Type<FramedSelfieReady> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "maid_framed_selfie_ready"));
        public static final StreamCodec<FriendlyByteBuf, FramedSelfieReady> CODEC =
                StreamCodec.of((buf, packet) -> {}, buf -> new FramedSelfieReady());

        @Override public Type<FramedSelfieReady> type() { return TYPE; }
    }

    public static final int MAID_VIDEO_CAMERA = 1 << 8;

    private static final Map<Connection, CameraReadiness> CAMERA_CLIENTS = new WeakHashMap<>();

    static final class CameraReadiness {
        private final UUID nonce;
        private boolean ready;

        CameraReadiness(UUID nonce) {
            this.nonce = nonce;
        }

        void acknowledge(UUID acknowledgedNonce) {
            if (nonce.equals(acknowledgedNonce)) ready = true;
        }

        boolean isReady() {
            return ready;
        }
    }

    static boolean isCurrentPlayer(ServerPlayer player) {
        return player.connection != null && player.connection.connection.isConnected()
                && player.getServer() != null
                && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }

    public static void offerVideoCamera(ServerPlayer player, UUID nonce) {
        if (isCurrentPlayer(player)) {
            CAMERA_CLIENTS.computeIfAbsent(player.connection.connection, connection -> new CameraReadiness(nonce));
        }
    }

    public static void acknowledgeVideoCamera(ServerPlayer player, UUID nonce) {
        if (!isCurrentPlayer(player)) return;
        var readiness = CAMERA_CLIENTS.get(player.connection.connection);
        if (readiness != null) readiness.acknowledge(nonce);
    }

    public static boolean supportsVideoCamera(ServerPlayer player) {
        if (!isCurrentPlayer(player)) return false;
        var readiness = CAMERA_CLIENTS.get(player.connection.connection);
        return readiness != null && readiness.isReady();
    }

    public record VideoCameraReady(UUID nonce) implements CustomPacketPayload {
        public static final Type<VideoCameraReady> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "maid_video_camera_ready"));
        public static final StreamCodec<FriendlyByteBuf, VideoCameraReady> CODEC = StreamCodec.of(
                (buf, packet) -> buf.writeUUID(packet.nonce()), buf -> new VideoCameraReady(buf.readUUID()));

        @Override public Type<VideoCameraReady> type() { return TYPE; }
    }

    private ServerFeaturePayloads() {}

    public record ReminderReady() implements CustomPacketPayload {
        public static final Type<ReminderReady> TYPE = new Type<>(new ResourceLocation("huhutalk", "reminder_ready"));
        public static final StreamCodec<FriendlyByteBuf, ReminderReady> CODEC = StreamCodec.of(
                (buf, ready) -> {}, buf -> new ReminderReady());

        @Override public Type<ReminderReady> type() { return TYPE; }
    }

    public record FeatureQuery(UUID nonce) implements CustomPacketPayload {
        public static final Type<FeatureQuery> TYPE = new Type<>(new ResourceLocation("huhutalk", "feature_query"));
        public static final StreamCodec<FriendlyByteBuf, FeatureQuery> CODEC = StreamCodec.of(
                (buf, query) -> buf.writeUUID(query.nonce()), buf -> new FeatureQuery(buf.readUUID()));

        @Override public Type<FeatureQuery> type() { return TYPE; }
    }

    public record FeatureReply(UUID nonce, int features) implements CustomPacketPayload {
        public static final Type<FeatureReply> TYPE = new Type<>(new ResourceLocation("huhutalk", "feature_reply"));
        public static final StreamCodec<FriendlyByteBuf, FeatureReply> CODEC = StreamCodec.of(
                (buf, reply) -> {
                    buf.writeUUID(reply.nonce());
                    buf.writeVarInt(reply.features());
                }, buf -> new FeatureReply(buf.readUUID(), buf.readVarInt()));

        @Override public Type<FeatureReply> type() { return TYPE; }
    }
}
