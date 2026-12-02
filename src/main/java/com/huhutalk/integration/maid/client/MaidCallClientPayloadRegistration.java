package com.huhutalk.integration.maid.client;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.network.S2CVoiceCallCuesPacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidCallClientPayloadRegistration {
    private MaidCallClientPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.versioned(S2CMaidCallInvitationPacket.VERSION).optional().playToClient(S2CMaidCallInvitationPacket.TYPE,
                S2CMaidCallInvitationPacket.STREAM_CODEC, (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) {
                        var player = context.player();
                        context.enqueueWork(() -> {
                            if (net.minecraft.client.Minecraft.getInstance().player == player) {
                                PlayerIncomingCallUi.receiveMaidInvitation(packet);
                            }
                        });
                    }
                });
        // 服务端 → 客户端：即时语音通话 STATE/AUDIO_CHUNK/ERROR
        registrar.playToClient(S2CVoiceCallPacket.TYPE,
                S2CVoiceCallPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleVoiceCall(packet, context);
                });
        registrar.optional().playToClient(S2CVoiceCallCuesPacket.TYPE, S2CVoiceCallCuesPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> {
                        if (context.player() instanceof LocalPlayer) VoiceCallClient.onCues(packet);
                    });
                });
        registrar.optional().playToClient(S2CVideoCameraAnglesPacket.TYPE, S2CVideoCameraAnglesPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleVideoCameraAngles(packet, context);
                });
        registrar.optional().playToClient(S2CMaidVideoCameraFacingPacket.TYPE, S2CMaidVideoCameraFacingPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleFacing(packet, context);
                });
    }

    private static void handleFacing(S2CMaidVideoCameraFacingPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof LocalPlayer) VoiceCallClient.onMaidVideoCameraFacing(packet);
        });
    }

    private static void handleVideoCameraAngles(S2CVideoCameraAnglesPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof LocalPlayer) VoiceCallClient.onVideoCameraAngles(packet);
        });
    }

    /** 通话包解析失败只记录固定类别，不记录 metadata/text/ref/音频内容。 */
    private static void handleVoiceCall(S2CVoiceCallPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            try {
                VoiceCallProtocol.Response response = VoiceCallProtocol.Response.decodeJson(
                        packet.metadataJson(), packet.data());
                VoiceCallClient.onResponse(response);
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] ignored malformed voice call response: {}",
                        exception.getClass().getSimpleName());
            }
        });
    }

}
