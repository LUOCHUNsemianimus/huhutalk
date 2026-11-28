package com.huhutalk.integration.maid.mixin.mouth;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Bedrock 女仆渲染入口：只在真实 {@link EntityMaid} 的完整 render 外建立恢复 scope。
 * 具体口型在 {@code BedrockModel.setupAnim} TAIL 应用于当前实际模型，渲染结束由 scope
 * 的 finally 恢复；Gecko/YSM 路径不会被这里改动骨骼。
 */
@Mixin(EntityMaidRenderer.class)
public abstract class MaidMouthBedrockRendererMixin {

    private static final String RENDER =
            "render(Lnet/minecraft/world/entity/Mob;"
                    + "FFLcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V";

    @WrapMethod(method = RENDER)
    private void huhutalk$scopeMouth(Mob entity, float entityYaw, float partialTicks,
                                     PoseStack poseStack, MultiBufferSource bufferIn,
                                     int packedLightIn, Operation<Void> original) {
        if (!(entity instanceof EntityMaid)) {
            original.call(entity, entityYaw, partialTicks, poseStack, bufferIn, packedLightIn);
            return;
        }
        try (MaidMouthRenderer.Scope ignored = MaidMouthRenderer.openScope()) {
            original.call(entity, entityYaw, partialTicks, poseStack, bufferIn, packedLightIn);
        }
    }
}
