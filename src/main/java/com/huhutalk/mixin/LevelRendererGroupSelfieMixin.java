package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.client.render.PhonePlayerPose;
import com.huhutalk.client.render.SelfieCameraTarget;
import net.minecraft.client.player.AbstractClientPlayer;
import com.huhutalk.integration.maid.MaidModPresence;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelRenderer.class)
abstract class LevelRendererGroupSelfieMixin {
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z"))
    private boolean huhutalk$framePhotoActors(EntityRenderDispatcher dispatcher, Entity entity, Frustum frustum,
                                               double x, double y, double z, Operation<Boolean> original) {
        var photo = MaidModPresence.isLoaded() ? VideoCallView.groupSnapshotPose() : null;
        if (photo != null) {
            if (photo.actors().containsKey(entity)) return true;
            if (entity instanceof Player || entity instanceof EntityMaid) return false;
        }
        return original.call(dispatcher, entity, frustum, x, y, z);
    }

    @WrapMethod(method = "renderEntity")
    private void huhutalk$posePhotoActor(Entity entity, double x, double y, double z, float tick,
                                         PoseStack stack, MultiBufferSource buffers, Operation<Void> original) {
        if (entity instanceof AbstractClientPlayer player && !SelfieCameraTarget.isRendering()
                && (!MaidModPresence.isLoaded() || VideoCallView.groupSnapshotPose() == null)) {
            var previous = PhonePlayerPose.current;
            PhonePlayerPose.current = player;
            try {
                original.call(entity, x, y, z, tick, stack, buffers);
            } finally {
                PhonePlayerPose.current = previous;
            }
            return;
        }
        var photo = MaidModPresence.isLoaded() ? VideoCallView.groupSnapshotPose() : null;
        var pose = photo == null ? null : photo.actors().get(entity);
        if (pose == null || !(entity instanceof LivingEntity actor)) {
            original.call(entity, x, y, z, tick, stack, buffers);
            return;
        }

        float body = actor.yBodyRot;
        float previousBody = actor.yBodyRotO;
        float head = actor.yHeadRot;
        float previousHead = actor.yHeadRotO;
        float yaw = actor.getYRot();
        float previousYaw = actor.yRotO;
        float pitch = actor.getXRot();
        float previousPitch = actor.xRotO;
        try {
            actor.yBodyRot = actor.yBodyRotO = actor.yHeadRot = actor.yHeadRotO = pose.yaw();
            actor.setYRot(pose.yaw());
            actor.yRotO = pose.yaw();
            actor.setXRot(pose.pitch());
            actor.xRotO = pose.pitch();
            var offset = pose.offset();
            // The original renderer subtracts these camera coordinates from the interpolated model origin.
            original.call(entity, x - offset.x, y - offset.y, z - offset.z, tick, stack, buffers);
            photo.rendered().add(entity);
        } finally {
            actor.yBodyRot = body;
            actor.yBodyRotO = previousBody;
            actor.yHeadRot = head;
            actor.yHeadRotO = previousHead;
            actor.setYRot(yaw);
            actor.yRotO = previousYaw;
            actor.setXRot(pitch);
            actor.xRotO = previousPitch;
        }
    }
}
