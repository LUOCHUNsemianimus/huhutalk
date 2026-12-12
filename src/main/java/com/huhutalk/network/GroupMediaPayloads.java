package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

public final class GroupMediaPayloads {
    private GroupMediaPayloads() {}

    public enum Operation { BEGIN, CHUNK, COMMIT, READ, OK, ERROR, CAPTURE_BEGIN, AVATAR_BEGIN, AVATAR_READ }

    /** Use the transfer id to correlate results, and group + sequence + attachment to authorize reads. */
    public record Packet(Operation operation, UUID request, UUID group, long sequence, UUID attachment,
                         MessageType mediaType, String text, int size, String hash, int index, byte[] bytes)
            implements CustomPacketPayload {
        public static final Type<Packet> TYPE = new Type<>(
                new ResourceLocation("huhutalk", "group_media"));
        public static final StreamCodec<FriendlyByteBuf, Packet> CODEC = StreamCodec.of(Packet::write, Packet::read);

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

        private static void write(FriendlyByteBuf buf, Packet p) {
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

        private static Packet read(FriendlyByteBuf buf) {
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

    public record VisionBegin(Packet packet) implements CustomPacketPayload {
        public VisionBegin {
            if (packet.operation() != Operation.BEGIN || packet.mediaType() != MessageType.IMAGE) {
                throw new IllegalArgumentException("Vision requires an ordinary image upload");
            }
        }

        public static final Type<VisionBegin> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_media_vision_begin"));
        public static final StreamCodec<FriendlyByteBuf, VisionBegin> CODEC = StreamCodec.of(
                (buf, begin) -> Packet.write(buf, begin.packet()), buf -> new VisionBegin(Packet.read(buf)));

        @Override public Type<VisionBegin> type() { return TYPE; }
    }

    public record Result(Packet packet) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_media_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of(
                (buf, result) -> Packet.write(buf, result.packet()), buf -> new Result(Packet.read(buf)));
        @Override public Type<Result> type() { return TYPE; }
    }

    public record Capture(UUID request, UUID group, String maid, int entityId, UUID entityUuid)
            implements CustomPacketPayload {
        public static final Type<Capture> TYPE = new Type<>(
                new ResourceLocation("huhutalk", "group_maid_capture"));
        public static final StreamCodec<FriendlyByteBuf, Capture> CODEC = StreamCodec.of((buf, capture) -> {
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
                new ResourceLocation("huhutalk", "group_avatar_changed"));
        public static final StreamCodec<FriendlyByteBuf, AvatarChanged> CODEC = StreamCodec.of(
                (buf, update) -> buf.writeUUID(update.group()), buf -> new AvatarChanged(buf.readUUID()));

        @Override public Type<AvatarChanged> type() { return TYPE; }
    }

}
