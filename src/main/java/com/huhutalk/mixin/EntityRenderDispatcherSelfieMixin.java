package com.huhutalk.mixin;

import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.PhonePlayerPose;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.integration.maid.MaidModPresence;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherSelfieMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void huhutalk$keepFramedActor(Entity entity, Frustum frustum, double x, double y, double z,
                                        CallbackInfoReturnable<Boolean> result) {
        if (SelfieCameraTarget.groupActor(entity) != null) result.setReturnValue(true);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private <T extends Entity> void huhutalk$renderFramedActor(EntityRenderer<T> renderer, T entity,
            float yaw, float tick, PoseStack stack, MultiBufferSource buffers, int light) {
        PhonePlayerPose.renderDispatched(entity,
                () -> huhutalk$renderActor(renderer, entity, yaw, tick, stack, buffers, light));
    }

    @Unique
    private static <T extends Entity> void huhutalk$renderActor(EntityRenderer<T> renderer, T entity,
            float yaw, float tick, PoseStack stack, MultiBufferSource buffers, int light) {
        var pose = SelfieCameraTarget.groupActor(entity);
        if (pose == null || !(entity instanceof LivingEntity actor)) {
            huhutalk$renderWithMouthScope(renderer, entity, yaw, tick, stack, buffers, light);
            return;
        }
        float body = actor.yBodyRot;
        float oldBody = actor.yBodyRotO;
        float head = actor.yHeadRot;
        float oldHead = actor.yHeadRotO;
        float pitch = actor.getXRot();
        float oldPitch = actor.xRotO;
        stack.pushPose();
        try {
            stack.translate(pose.offset().x, pose.offset().y, pose.offset().z);
            actor.yBodyRot = actor.yBodyRotO = pose.yaw();
            actor.yHeadRot = actor.yHeadRotO = pose.yaw();
            actor.setXRot(pose.pitch());
            actor.xRotO = pose.pitch();
            huhutalk$renderWithMouthScope(renderer, entity, pose.yaw(), tick, stack, buffers, light);
            SelfieCameraTarget.recordGroupActor(entity);
        } finally {
            actor.yBodyRot = body;
            actor.yBodyRotO = oldBody;
            actor.yHeadRot = head;
            actor.yHeadRotO = oldHead;
            actor.setXRot(pitch);
            actor.xRotO = oldPitch;
            stack.popPose();
        }
    }

    @Unique
    private static <T extends Entity> void huhutalk$renderWithMouthScope(EntityRenderer<T> renderer, T entity,
            float yaw, float tick, PoseStack stack, MultiBufferSource buffers, int light) {
        if (MaidModPresence.isLoaded()) {
            MaidMouthRenderer.renderScoped(renderer, entity, yaw, tick, stack, buffers, light);
        } else {
            renderer.render(entity, yaw, tick, stack, buffers, light);
        }
    }
}
