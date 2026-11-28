package com.huhutalk.network;

import com.huhutalk.client.chat.PlayerTextMessageClient;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerTextPayloadRegistration {
    private PlayerTextPayloadRegistration() {}
    public static void register(PayloadRegistrar registrar) {
        PlayerItemPayloadRegistration.register(registrar);
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerConversationListPacket.TYPE, C2SPlayerConversationListPacket.STREAM_CODEC, C2SPlayerConversationListPacket::handle);
        optional.playToClient(S2CPlayerConversationListPacket.TYPE, S2CPlayerConversationListPacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> PlayerTextMessageClient.receive(packet));
        });
        optional.playToServer(C2SPlayerTextSendPacket.TYPE, C2SPlayerTextSendPacket.STREAM_CODEC, C2SPlayerTextSendPacket::handle);
        optional.playToServer(C2SPlayerTextHistoryPacket.TYPE, C2SPlayerTextHistoryPacket.STREAM_CODEC, C2SPlayerTextHistoryPacket::handle);
        optional.playToClient(S2CPlayerTextPacket.TYPE, S2CPlayerTextPacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> PlayerTextMessageClient.receive(packet));
        });
    }
}
