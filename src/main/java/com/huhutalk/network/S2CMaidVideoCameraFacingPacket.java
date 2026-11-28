package com.huhutalk.network;

import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record S2CMaidVideoCameraFacingPacket(UUID callId, int revision, boolean rear) implements CustomPacketPayload {
    public static final Type<S2CMaidVideoCameraFacingPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_video_camera_facing"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidVideoCameraFacingPacket> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, S2CMaidVideoCameraFacingPacket::callId,
            ByteBufCodecs.VAR_INT, S2CMaidVideoCameraFacingPacket::revision,
            ByteBufCodecs.BOOL, S2CMaidVideoCameraFacingPacket::rear, S2CMaidVideoCameraFacingPacket::new);
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
