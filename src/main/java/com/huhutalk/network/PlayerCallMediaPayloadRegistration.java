package com.huhutalk.network;

import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.core.voice.PlayerCallMediaRelay;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerCallMediaPayloadRegistration {
    private PlayerCallMediaPayloadRegistration() {}
    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerCallMediaPacket.TYPE, C2SPlayerCallMediaPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) PlayerCallMediaRelay.handle(player, packet);
                }));
        optional.playToClient(S2CPlayerCallMediaPacket.TYPE, S2CPlayerCallMediaPacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> {
                    if (net.minecraft.client.Minecraft.getInstance().player == player
                            && !com.huhutalk.client.voice.GroupVideoClient.receiveMedia(packet.frame())) {
                        PlayerCallMediaClient.receive(packet);
                    }
                });
            }
        });
    }
}
