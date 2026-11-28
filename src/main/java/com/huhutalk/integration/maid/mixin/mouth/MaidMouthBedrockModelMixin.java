package com.huhutalk.integration.maid.mixin.mouth;

import com.github.tartaricacid.touhoulittlemaid.client.model.bedrock.BedrockModel;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.render.MaidVideoPose;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Bedrock 基础动画计算完后，对当前 {@code this} 的实际 modelMap 应用口型。
 *
 * <p>不缓存渲染器上固定的模型实例：若前置步骤已更换模型，TAIL 时读取的仍是本帧真正
 * 参与绘制的 BedrockPart。只改 alias 命中的嘴型叶骨骼 visible，scope 关闭时恢复。</p>
 */
@Mixin(BedrockModel.class)
public abstract class MaidMouthBedrockModelMixin {

    @Inject(
            method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
            at = @At("TAIL")
    )
    private void huhutalk$applyMouth(LivingEntity entity, float limbSwing,
                                     float limbSwingAmount, float ageInTicks,
                                     float netHeadYaw, float headPitch, CallbackInfo ci) {
        if (entity instanceof EntityMaid maid) {
            BedrockModel<?> model = (BedrockModel<?>) (Object) this;
            MaidMouthRenderer.applyBedrock(maid, model);
            MaidVideoPose.applyBedrock(maid, model);
        }
    }
}
