package com.huhutalk.network;

import com.huhutalk.core.voice.VoiceCallService;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import java.util.UUID;

public record C2SVideoCameraModePacket(UUID callId, int revision, boolean enabled) implements CustomPacketPayload {
    public static final Type<C2SVideoCameraModePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "video_camera_mode"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SVideoCameraModePacket> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, C2SVideoCameraModePacket::callId,
            ByteBufCodecs.VAR_INT, C2SVideoCameraModePacket::revision,
            ByteBufCodecs.BOOL, C2SVideoCameraModePacket::enabled, C2SVideoCameraModePacket::new);
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SVideoCameraModePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                VoiceCallService.setVideoCameraMode(player, packet.callId(), packet.revision(), packet.enabled());
            }
        });
    }
}
