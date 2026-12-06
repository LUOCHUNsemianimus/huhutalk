package com.huhutalk.network;

import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Private task camera request and owner-client receipt. Local photo filenames stay on the client. */
public final class AgentTaskSelfiePayloads {
    private AgentTaskSelfiePayloads() {}

    public record Request(UUID request, UUID event, String maid, int entityId, UUID entityUuid, String framing)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "agent_task_selfie"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Request::request, UUIDUtil.STREAM_CODEC, Request::event,
                ByteBufCodecs.stringUtf8(128), Request::maid, ByteBufCodecs.VAR_INT, Request::entityId,
                UUIDUtil.STREAM_CODEC, Request::entityUuid, ByteBufCodecs.stringUtf8(32), Request::framing,
                Request::new);

        @Override
        public Type<Request> type() { return TYPE; }
    }

    public record Receipt(UUID request, boolean stored) implements CustomPacketPayload {
        public static final Type<Receipt> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "agent_task_selfie_receipt"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Receipt> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Receipt::request, ByteBufCodecs.BOOL, Receipt::stored, Receipt::new);

        @Override
        public Type<Receipt> type() { return TYPE; }
    }
}
