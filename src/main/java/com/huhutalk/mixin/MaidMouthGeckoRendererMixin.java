package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.core.AnimatableEntity;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.GeoReplacedEntityRenderer;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.render.MaidVideoPose;
import com.huhutalk.client.render.MaidVideoCamera;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GeoReplacedEntityRenderer.class)
public abstract class MaidMouthGeckoRendererMixin {
    @Inject(method = "render(Lnet/minecraft/world/entity/LivingEntity;"
            + "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/core/AnimatableEntity;"
            + "FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/core/AnimatableEntity;getCurrentModel()"
                            + "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/geo/animated/AnimatedGeoModel;",
                    remap = false), remap = false, cancellable = true)
    private void huhutalk$applyMouthAfterAnimation(LivingEntity entity, AnimatableEntity<?> animation,
            float yaw, float partialTick, PoseStack stack, MultiBufferSource buffers, int light, CallbackInfo ci) {
        if (entity instanceof EntityMaid maid) {
            var model = animation.getCurrentModel();
            boolean probing = MaidVideoCamera.isProbing(maid);
            if (model != null) MaidVideoPose.apply(maid, model, probing || SelfieCameraTarget.usesCallSubject(maid));
            if (probing) {
                GeoReplacedEntityRenderer renderer = (GeoReplacedEntityRenderer) (Object) this;
                MaidVideoCamera.capture(maid, model, stack, renderer.getWidthScale(maid), renderer.getHeightScale(maid));
                ci.cancel();
            } else {
                MaidMouthRenderer.applyGecko(maid, model);
                com.huhutalk.client.render.MaidCallExpression.applyGecko(maid, model);
            }
        }
    }
}
