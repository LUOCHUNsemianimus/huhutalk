package com.huhutalk.network;

import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** A proactive phone message with its server archive ID. */
public record S2CMaidOutingPacket(String stableId, UUID messageId, String body) implements CustomPacketPayload {
    public static final Type<S2CMaidOutingPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_outing"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidOutingPacket> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(128), S2CMaidOutingPacket::stableId,
            UUIDUtil.STREAM_CODEC, S2CMaidOutingPacket::messageId,
            ByteBufCodecs.stringUtf8(280), S2CMaidOutingPacket::body,
            S2CMaidOutingPacket::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
