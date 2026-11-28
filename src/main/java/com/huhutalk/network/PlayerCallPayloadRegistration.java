package com.huhutalk.network;

import com.huhutalk.client.voice.PlayerCallClient;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerCallPayloadRegistration {
    private PlayerCallPayloadRegistration() {}
    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerCallPacket.TYPE, C2SPlayerCallPacket.STREAM_CODEC, C2SPlayerCallPacket::handle);
        optional.playToClient(S2CPlayerCallPacket.TYPE, S2CPlayerCallPacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> {
                    if (net.minecraft.client.Minecraft.getInstance().player == player) PlayerCallClient.receive(packet);
                });
            }
        });
    }
}
