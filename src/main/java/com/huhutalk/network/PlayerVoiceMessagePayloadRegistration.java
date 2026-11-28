package com.huhutalk.network;

import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.core.voice.PlayerVoiceMessageService;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerVoiceMessagePayloadRegistration {
    private PlayerVoiceMessagePayloadRegistration() {}
    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerVoiceMessagePacket.TYPE, C2SPlayerVoiceMessagePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) PlayerVoiceMessageService.handle(player, packet);
                }));
        optional.playToClient(S2CPlayerVoiceMessagePacket.TYPE, S2CPlayerVoiceMessagePacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) {
                        var player = context.player();
                        context.enqueueWork(() -> PlayerVoiceMessageClient.receive(packet, player));
                    }
                });
    }
}
