package com.huhutalk.network;

import com.huhutalk.client.chat.PlayerImageMessageClient;
import com.huhutalk.core.chat.PlayerImageMessageService;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class PlayerImageMessagePayloadRegistration {
    private PlayerImageMessagePayloadRegistration() {}

    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.optional();
        optional.playToServer(C2SPlayerImageMessagePacket.TYPE, C2SPlayerImageMessagePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) PlayerImageMessageService.handle(player, packet);
                }));
        optional.playToClient(S2CPlayerImageMessagePacket.TYPE, S2CPlayerImageMessagePacket.STREAM_CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) {
                        var player = context.player();
                        context.enqueueWork(() -> PlayerImageMessageClient.receive(packet, player));
                    }
                });
    }
}
