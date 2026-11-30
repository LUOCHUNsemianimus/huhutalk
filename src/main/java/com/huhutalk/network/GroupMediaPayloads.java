package com.huhutalk.network;

import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.core.social.GroupMediaService;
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

    public enum Operation { BEGIN, CHUNK, COMMIT, READ, OK, ERROR }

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
                case CHUNK -> {
                    buf.writeVarInt(p.index);
                    buf.writeByteArray(p.bytes);
                }
                case READ -> {
                    buf.writeVarLong(p.sequence);
                    buf.writeUUID(p.attachment);
                }
                case COMMIT, OK, ERROR -> { }
            }
        }

        private static Packet read(RegistryFriendlyByteBuf buf) {
            Operation op = buf.readEnum(Operation.class);
            UUID request = buf.readUUID();
            UUID group = buf.readUUID();
            Packet packet = switch (op) {
                case BEGIN -> begin(request, group, buf.readEnum(MessageType.class), buf.readUtf(GroupChat.MAX_TEXT),
                        buf.readVarInt(), buf.readUtf(64));
                case CHUNK -> chunk(request, group, buf.readVarInt(),
                        buf.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
                case READ -> readRequest(request, group, buf.readVarLong(), buf.readUUID());
                case COMMIT, OK, ERROR -> signal(op, request, group);
            };
            if (buf.isReadable()) throw new IllegalArgumentException("Unexpected group media packet data");
            return packet;
        }
    }

    static void register(PayloadRegistrar registrar) {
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
