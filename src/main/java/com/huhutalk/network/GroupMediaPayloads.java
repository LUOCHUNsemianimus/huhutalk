package com.huhutalk.network;

import com.huhutalk.client.MaidSelfieClient;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.core.social.GroupMediaService;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.UUID;

public final class GroupMediaPayloads {
    private GroupMediaPayloads() {}

    public enum Operation { BEGIN, CHUNK, COMMIT, READ, OK, ERROR, CAPTURE_BEGIN, AVATAR_BEGIN, AVATAR_READ }

    /** Use the transfer id to correlate results, and group + sequence + attachment to authorize reads. */
    public record Packet(Operation operation, UUID request, UUID group, long sequence, UUID attachment,
                         MessageType mediaType, String text, int size, String hash, int index, byte[] bytes)
            implements CustomPacketPayload {
        public static final Type<Packet> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_media"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Packet> CODEC = StreamCodec.of(Packet::write, Packet::read);

        @Override public Type<Packet> type() { return TYPE; }

        public static Packet signal(Operation op, UUID request, UUID group) {
            return new Packet(op, request, group, 0, null, null, "", 0, "", 0, null);
        }

        public static Packet begin(UUID request, UUID group, MessageType type, String caption, int size, String hash) {
            if (!type.media()) throw new IllegalArgumentException("Invalid group media type");
            PlayerImageMessageProtocol.requireSize(size);
            PlayerImageMessageProtocol.requireHash(hash);
            return new Packet(Operation.BEGIN, request, group, 0, null, type, caption, size, hash, 0, null);
        }

        public static Packet captureBegin(UUID request, UUID group, int size, String hash) {
            return imageBegin(Operation.CAPTURE_BEGIN, request, group, size, hash);
        }

        public static Packet avatarBegin(UUID request, UUID group, int size, String hash) {
            return imageBegin(Operation.AVATAR_BEGIN, request, group, size, hash);
        }

        private static Packet imageBegin(Operation op, UUID request, UUID group, int size, String hash) {
            PlayerImageMessageProtocol.requireSize(size);
            PlayerImageMessageProtocol.requireHash(hash);
            return new Packet(op, request, group, 0, null, MessageType.IMAGE, "", size, hash, 0, null);
        }

        public static Packet chunk(UUID request, UUID group, int index, byte[] bytes) {
            PlayerImageMessageProtocol.requireIndex(index);
            return new Packet(Operation.CHUNK, request, group, 0, null, null, "", 0, "", index,
                    PlayerImageMessageProtocol.copyChunk(bytes));
        }

        public static Packet readRequest(UUID request, UUID group, long sequence, UUID attachment) {
            return new Packet(Operation.READ, request, group, sequence, attachment, null, "", 0, "", 0, null);
        }

        private static void write(RegistryFriendlyByteBuf buf, Packet p) {
            buf.writeEnum(p.operation);
            buf.writeUUID(p.request);
            buf.writeUUID(p.group);
            switch (p.operation) {
                case BEGIN -> {
                    buf.writeEnum(p.mediaType);
                    buf.writeUtf(p.text, GroupChat.MAX_TEXT);
                    buf.writeVarInt(p.size);
                    buf.writeUtf(p.hash, 64);
                }
                case CAPTURE_BEGIN, AVATAR_BEGIN -> {
                    buf.writeVarInt(p.size);
                    buf.writeUtf(p.hash, 64);
                }
                case CHUNK -> {
                    buf.writeVarInt(p.index);
                    buf.writeByteArray(p.bytes);
                }
                case READ -> {
                    buf.writeVarLong(p.sequence);
                    buf.writeUUID(p.attachment);
                }
                case COMMIT, OK, ERROR, AVATAR_READ -> { }
            }
        }

        private static Packet read(RegistryFriendlyByteBuf buf) {
            Operation op = buf.readEnum(Operation.class);
            UUID request = buf.readUUID();
            UUID group = buf.readUUID();
            Packet packet = switch (op) {
                case BEGIN -> begin(request, group, buf.readEnum(MessageType.class), buf.readUtf(GroupChat.MAX_TEXT),
                        buf.readVarInt(), buf.readUtf(64));
                case CAPTURE_BEGIN -> captureBegin(request, group, buf.readVarInt(), buf.readUtf(64));
                case AVATAR_BEGIN -> avatarBegin(request, group, buf.readVarInt(), buf.readUtf(64));
                case CHUNK -> chunk(request, group, buf.readVarInt(),
                        buf.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
                case READ -> readRequest(request, group, buf.readVarLong(), buf.readUUID());
                case COMMIT, OK, ERROR, AVATAR_READ -> signal(op, request, group);
            };
            if (buf.isReadable()) throw new IllegalArgumentException("Unexpected group media packet data");
            return packet;
        }
    }

    public record Capture(UUID request, UUID group, String maid, int entityId, UUID entityUuid)
            implements CustomPacketPayload {
        public static final Type<Capture> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_maid_capture"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Capture> CODEC = StreamCodec.of((buf, capture) -> {
            buf.writeUUID(capture.request);
            buf.writeUUID(capture.group);
            buf.writeUtf(capture.maid, 36);
            buf.writeVarInt(capture.entityId);
            buf.writeUUID(capture.entityUuid);
        }, buf -> new Capture(buf.readUUID(), buf.readUUID(), buf.readUtf(36), buf.readVarInt(), buf.readUUID()));

        @Override public Type<Capture> type() { return TYPE; }
    }

    public record AvatarChanged(UUID group) implements CustomPacketPayload {
        public static final Type<AvatarChanged> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_avatar_changed"));
        static final StreamCodec<RegistryFriendlyByteBuf, AvatarChanged> CODEC = StreamCodec.of(
                (buf, update) -> buf.writeUUID(update.group()), buf -> new AvatarChanged(buf.readUUID()));

        @Override public Type<AvatarChanged> type() { return TYPE; }
    }

    public record VisionBegin(Packet upload) implements CustomPacketPayload {
        public static final Type<VisionBegin> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_image_vision"));
        static final StreamCodec<RegistryFriendlyByteBuf, VisionBegin> CODEC = StreamCodec.of(
                (buf, value) -> Packet.CODEC.encode(buf, value.upload()), buf -> new VisionBegin(Packet.CODEC.decode(buf)));

        public VisionBegin {
            if (upload.operation() != Operation.BEGIN || upload.mediaType() != MessageType.IMAGE) {
                throw new IllegalArgumentException("An image upload is required");
            }
        }

        @Override public Type<VisionBegin> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(VisionBegin.TYPE, VisionBegin.CODEC, (value, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) GroupMediaService.handle(player, value.upload(), true);
        }));
        registrar.playToClient(AvatarChanged.TYPE, AvatarChanged.CODEC, (update, context) ->
                context.enqueueWork(() -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) GroupMediaClient.avatarChanged(update.group());
                }));
        registrar.playToClient(Capture.TYPE, Capture.CODEC, (capture, context) -> context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT && MaidModPresence.isLoaded()) {
                MaidSelfieClient.onGroupRequest(capture);
            }
        }));
        registrar.playBidirectional(Packet.TYPE, Packet.CODEC, (packet, context) -> {
            var player = context.player();
            context.enqueueWork(() -> {
                if (player instanceof ServerPlayer serverPlayer) {
                    GroupMediaService.handle(serverPlayer, packet);
                } else if (FMLEnvironment.dist == Dist.CLIENT) {
                    GroupMediaClient.receive(player, packet);
                }
            });
        });
    }
}
