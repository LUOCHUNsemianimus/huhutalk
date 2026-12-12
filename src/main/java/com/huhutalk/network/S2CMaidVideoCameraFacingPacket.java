package com.huhutalk.network;

import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record S2CMaidVideoCameraFacingPacket(UUID callId, int revision, boolean rear) implements CustomPacketPayload {
    public static final Type<S2CMaidVideoCameraFacingPacket> TYPE = new Type<>(new ResourceLocation("huhutalk", "maid_video_camera_facing"));
    public static final StreamCodec<FriendlyByteBuf, S2CMaidVideoCameraFacingPacket> STREAM_CODEC =
            StreamCodec.of((buf, p) -> {
                buf.writeUUID(p.callId());
                buf.writeVarInt(p.revision());
                buf.writeBoolean(p.rear());
            }, buf -> new S2CMaidVideoCameraFacingPacket(buf.readUUID(), buf.readVarInt(), buf.readBoolean()));
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
