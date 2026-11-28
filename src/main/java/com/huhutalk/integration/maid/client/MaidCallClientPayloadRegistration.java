package com.huhutalk.integration.maid.client;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidCallClientPayloadRegistration {
    private MaidCallClientPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        // 服务端 → 客户端：即时语音通话 STATE/AUDIO_CHUNK/ERROR
        registrar.playToClient(S2CVoiceCallPacket.TYPE,
                S2CVoiceCallPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleVoiceCall(packet, context);
                });
        registrar.optional().playToClient(S2CVideoCameraAnglesPacket.TYPE, S2CVideoCameraAnglesPacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) handleVideoCameraAngles(packet, context);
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
