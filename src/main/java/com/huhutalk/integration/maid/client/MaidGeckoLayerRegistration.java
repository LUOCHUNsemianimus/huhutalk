package com.huhutalk.integration.maid.client;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import com.huhutalk.client.render.PhoneInHandLayer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.Mob;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class MaidGeckoLayerRegistration {
    private MaidGeckoLayerRegistration() {
    }

    public static void register(GeckoEntityMaidRenderer<? extends Mob> renderer,
                                EntityRendererProvider.Context context) {
        renderer.addGeoLayerRenderer(new PhoneInHandLayer<>(renderer, context.getItemInHandRenderer()));
    }
}
