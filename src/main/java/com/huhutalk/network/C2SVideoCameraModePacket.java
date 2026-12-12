package com.huhutalk.network;

import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.UUID;

public record C2SVideoCameraModePacket(UUID callId, int revision, boolean enabled) implements CustomPacketPayload {
    public static final Type<C2SVideoCameraModePacket> TYPE = new Type<>(new ResourceLocation("huhutalk", "video_camera_mode"));
    public static final StreamCodec<FriendlyByteBuf, C2SVideoCameraModePacket> STREAM_CODEC =
            StreamCodec.of((buf, p) -> {
                buf.writeUUID(p.callId());
                buf.writeVarInt(p.revision());
                buf.writeBoolean(p.enabled());
            }, buf -> new C2SVideoCameraModePacket(buf.readUUID(), buf.readVarInt(), buf.readBoolean()));
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
