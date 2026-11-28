package com.huhutalk.integration.maid.mixin.mouth;

import com.github.tartaricacid.touhoulittlemaid.client.entity.GeckoMaidEntity;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.core.AnimatableEntity;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.GeoReplacedEntityRenderer;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.render.MaidCallExpression;
import com.huhutalk.client.render.MaidVideoCamera;
import com.huhutalk.client.render.MaidVideoPose;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gecko 女仆嘴型：完整 render 外层建立恢复 scope，在 TLM 的
 * {@code setCustomAnimations} 返回后、真正绘制前应用当前口型。
 *
 * <p>目标方法在原版 TLM 1.5.3 中先调用 setCustomAnimations，再 getCurrentModel 并绘制；
 * 因此注入点既能看到本帧最终动画骨骼，也能在绘制前只切嘴型叶骨骼的 cubes 可见性。</p>
 */
@Mixin(GeoReplacedEntityRenderer.class)
public abstract class MaidMouthGeckoRendererMixin {

    private static final String RENDER =
            "render(Lnet/minecraft/world/entity/LivingEntity;"
                    + "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/core/AnimatableEntity;"
                    + "FFLcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V";

    @WrapMethod(method = RENDER)
    private void huhutalk$scopeMouth(LivingEntity entity, AnimatableEntity<?> animatable,
                                     float entityYaw, float partialTick, PoseStack poseStack,
                                     MultiBufferSource bufferSource, int packedLight,
                                     Operation<Void> original) {
        if (!(animatable instanceof GeckoMaidEntity<?>)) {
            original.call(entity, animatable, entityYaw, partialTick, poseStack,
                    bufferSource, packedLight);
            return;
        }
        try (MaidMouthRenderer.Scope ignored = MaidMouthRenderer.openScope()) {
            original.call(entity, animatable, entityYaw, partialTick, poseStack,
                    bufferSource, packedLight);
        }
    }

    @Inject(
            method = RENDER,
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/core/"
                            + "AnimatableEntity;setCustomAnimations("
                            + "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/core/molang/"
                            + "context/AnimationContext;"
                            + "Lcom/github/tartaricacid/touhoulittlemaid/geckolib3/core/event/"
                            + "predicate/AnimationEvent;)Z",
                    shift = At.Shift.AFTER
            ),
            cancellable = true,
            remap = false
    )
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void huhutalk$applyMouth(LivingEntity entity, AnimatableEntity<?> animatable,
                                     float entityYaw, float partialTick, PoseStack poseStack,
                                     MultiBufferSource bufferSource, int packedLight,
                                     CallbackInfo ci) {
        if (!(animatable instanceof GeckoMaidEntity<?>)
                || !(entity instanceof EntityMaid maid)) {
            return;
        }
        AnimatedGeoModel model = animatable.getCurrentModel();
        if (model == null) {
            return;
        }
        MaidMouthRenderer.applyGecko(maid, model);
        MaidVideoPose.applyGecko(maid, model);
        // 在视频姿势（含离屏头部归正）之后叠加思考阶段表情；探针在表达式内部排除。
        MaidCallExpression.applyGecko(maid, model);
        if (!MaidVideoCamera.isProbeSubject(maid)) {
            return;
        }
        // 探针帧：姿势和挂点已就绪，在真正提交几何之前取消。poseStack 是探针自己的
        // identity 世界原点栈，取消后由 wrap scope 的 finally 统一恢复骨骼旋转。
        try {
            GeoReplacedEntityRenderer renderer = (GeoReplacedEntityRenderer) (Object) this;
            MaidVideoCamera.captureProbe(maid, model, poseStack,
                    renderer.getWidthScale(maid), renderer.getHeightScale(maid));
        } finally {
            ci.cancel();
        }
    }
}
