package com.huhutalk.network;

import com.huhutalk.client.contact.PlayerContactClient;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerContactPayloadRegistration {
    private PlayerContactPayloadRegistration() {}
    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerContactPacket.TYPE, C2SPlayerContactPacket.STREAM_CODEC, C2SPlayerContactPacket::handle);
        optional.playToClient(S2CPlayerContactPacket.TYPE, S2CPlayerContactPacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> PlayerContactClient.receive(packet));
        });
    }
}
