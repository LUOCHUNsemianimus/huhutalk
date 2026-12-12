package com.huhutalk.network;

import com.huhutalk.common.voice.VideoCameraAngles;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record S2CVideoCameraAnglesPacket(UUID callId, int revision, VideoCameraAngles angles) implements CustomPacketPayload {
    public static final Type<S2CVideoCameraAnglesPacket> TYPE = new Type<>(new ResourceLocation("huhutalk", "video_camera_angles"));
    public static final StreamCodec<FriendlyByteBuf, S2CVideoCameraAnglesPacket> STREAM_CODEC =
            StreamCodec.of((buf, p) -> {
                buf.writeUUID(p.callId());
                buf.writeVarInt(p.revision());
                buf.writeVarInt(p.angles().pitch());
                buf.writeVarInt(p.angles().yaw());
                buf.writeVarInt(p.angles().roll());
            }, buf -> new S2CVideoCameraAnglesPacket(
                    buf.readUUID(), buf.readVarInt(), new VideoCameraAngles(buf.readVarInt(), buf.readVarInt(), buf.readVarInt())));
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
