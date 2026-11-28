package com.huhutalk.network;

import com.huhutalk.client.chat.PlayerItemTransferClient;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerItemPayloadRegistration {
    private PlayerItemPayloadRegistration() {}
    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerItemTransferPacket.TYPE, C2SPlayerItemTransferPacket.STREAM_CODEC, C2SPlayerItemTransferPacket::handle);
        optional.playToClient(S2CPlayerItemTransferPacket.TYPE, S2CPlayerItemTransferPacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> PlayerItemTransferClient.receive(packet, player));
            }
        });
    }
}
