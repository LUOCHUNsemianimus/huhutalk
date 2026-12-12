package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/** Private task camera request and owner-client receipt. Local photo filenames stay on the client. */
public final class AgentTaskSelfiePayloads {
    private AgentTaskSelfiePayloads() {}

    public record Request(UUID request, UUID event, String maid, int entityId, UUID entityUuid, String framing)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "agent_task_selfie"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buffer, packet) -> {
                    buffer.writeUUID(packet.request());
                    buffer.writeUUID(packet.event());
                    buffer.writeUtf(packet.maid(), 128);
                    buffer.writeVarInt(packet.entityId());
                    buffer.writeUUID(packet.entityUuid());
                    buffer.writeUtf(packet.framing(), 32);
                },
                buffer -> new Request(buffer.readUUID(), buffer.readUUID(), buffer.readUtf(128),
                        buffer.readVarInt(), buffer.readUUID(), buffer.readUtf(32)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Receipt(UUID request, boolean stored) implements CustomPacketPayload {
        public static final Type<Receipt> TYPE = new Type<>(new ResourceLocation("huhutalk", "agent_task_selfie_receipt"));
        public static final StreamCodec<FriendlyByteBuf, Receipt> CODEC = StreamCodec.of(
                (buffer, packet) -> {
                    buffer.writeUUID(packet.request());
                    buffer.writeBoolean(packet.stored());
                },
                buffer -> new Receipt(buffer.readUUID(), buffer.readBoolean()));

        @Override public Type<Receipt> type() { return TYPE; }
    }
}
