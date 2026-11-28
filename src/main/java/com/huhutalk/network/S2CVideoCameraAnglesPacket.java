package com.huhutalk.network;

import com.huhutalk.common.voice.VideoCameraAngles;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record S2CVideoCameraAnglesPacket(UUID callId, int revision, VideoCameraAngles angles) implements CustomPacketPayload {
    public static final Type<S2CVideoCameraAnglesPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "video_camera_angles"));
    private static final StreamCodec<ByteBuf, VideoCameraAngles> ANGLES_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, VideoCameraAngles::pitch, ByteBufCodecs.VAR_INT, VideoCameraAngles::yaw,
            ByteBufCodecs.VAR_INT, VideoCameraAngles::roll, VideoCameraAngles::new);
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CVideoCameraAnglesPacket> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, S2CVideoCameraAnglesPacket::callId,
            ByteBufCodecs.VAR_INT, S2CVideoCameraAnglesPacket::revision,
            ANGLES_CODEC, S2CVideoCameraAnglesPacket::angles, S2CVideoCameraAnglesPacket::new);
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
