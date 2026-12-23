package com.huhutalk.network;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.C2SSpacePacket.PrivacyPacket;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class SpacePayloadRegistration {
    private SpacePayloadRegistration() {}

    public static void register(PayloadRegistrar registrar) {
        SpaceParticipationPayloads.register(registrar);
        SpaceParticipationOutcomePayloads.register(registrar);
        SpaceInteractionTimingPayloads.register(registrar);
        SpaceLikeSettingsPayloads.register(registrar);
        SpaceLikersPayloads.register(registrar);
        var optional = registrar.versioned("huhutalk-space-interactions-v4").optional();
        optional.playToServer(C2SSpacePacket.TYPE, C2SSpacePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) SpaceService.handle(player, packet);
                }));
        optional.playToServer(PrivacyPacket.TYPE, PrivacyPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) SpaceService.handle(player, packet.request());
                }));
        var profile = registrar.versioned("huhutalk-profile-album-v1").optional();
        profile.playToServer(C2SSpacePacket.ProfilePacket.TYPE, C2SSpacePacket.ProfilePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) SpaceService.handle(player, packet.request());
                }));
        optional.playToClient(S2CSpacePacket.TYPE, S2CSpacePacket.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SpaceClient.receive(packet, player));
            }
        });
    }
}
