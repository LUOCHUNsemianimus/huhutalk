package com.huhutalk.mixin;

import com.huhutalk.common.AgentViewDistanceSource;
import net.minecraft.network.protocol.game.ServerboundClientInformationPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
abstract class ServerPlayerAgentView implements AgentViewDistanceSource {
    @Unique private int huhutalk$requestedView = 2;

    @Inject(method = "updateOptions", at = @At("TAIL"))
    private void huhutalk$rememberView(ServerboundClientInformationPacket packet, CallbackInfo callback) {
        huhutalk$requestedView = Mth.clamp(packet.viewDistance(), 2, 32);
    }

    @Override
    public int huhutalk$requestedAgentView() {
        return huhutalk$requestedView;
    }
}
