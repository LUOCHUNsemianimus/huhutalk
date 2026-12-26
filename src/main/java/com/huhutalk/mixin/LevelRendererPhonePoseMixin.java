package com.huhutalk.mixin;

import com.huhutalk.client.render.PhonePlayerPose;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererPhonePoseMixin {
    @Redirect(method = "renderEntity(Lnet/minecraft/world/entity/Entity;DDDFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"),
            require = 1)
    private void huhutalk$renderWorldPlayer(EntityRenderDispatcher dispatcher, Entity entity,
            double x, double y, double z, float yaw, float tick, PoseStack poses,
            MultiBufferSource buffers, int light) {
        var grip = !SelfieCameraTarget.isRendering() && entity instanceof AbstractClientPlayer player
                ? PhonePlayerPose.capture(player) : null;
        if (grip == null) {
            dispatcher.render(entity, x, y, z, yaw, tick, poses, buffers, light);
            return;
        }

        // The vanilla dispatcher can throw before popping its own frames.
        PoseStack scopedPoses = new PoseStack();
        scopedPoses.last().pose().set(poses.last().pose());
        scopedPoses.last().normal().set(poses.last().normal());
        PhonePlayerPose.dispatchWorld(grip,
                () -> dispatcher.render(entity, x, y, z, yaw, tick, scopedPoses, buffers, light));
    }
}
