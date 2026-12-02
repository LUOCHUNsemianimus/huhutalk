package com.huhutalk.mixin;

import com.huhutalk.client.render.MaidVideoCamera;
import com.huhutalk.client.render.PlayerVideoCamera;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.integration.maid.MaidModPresence;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Camera;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 自拍 pass 把相机强制成「第三人称正面」（等价原版 {@code CameraType.THIRD_PERSON_FRONT}）。
 *
 * <h2>为什么改这里而不是改 cameraType 选项</h2>
 * {@code GameRenderer.renderLevel} 在调用 {@code camera.setup(level, entity, detached, mirrored, tick)}
 * 时，两个布尔值直接取自 {@code options.getCameraType().isFirstPerson()} 与 {@code isMirrored()}。
 * 直接改选项会写盘 / 触发回调，有持久化风险；这里只在这两个实参上进方法级替换：
 * <ul>
 *   <li>{@code detached = true} —— 相机会沿视线反向退到玩家身前（可见本地玩家模型 + 原版碰撞裁剪）；</li>
 *   <li>{@code thirdPersonReverse = true} —— 视角翻 180°，相机朝玩家看。</li>
 * </ul>
 * 退出的距离由 {@code CalculateDetachedCameraDistanceEvent} 在 {@link SelfieCameraTarget} 里设置。
 *
 * <p>女仆自拍额外替换第 0 个实体实参：pass 内 {@code Minecraft.getCameraEntity()} 仍是本地玩家，
 * 只有这里把 {@code Camera.setup} 的取景主体换成女仆。这样 {@code renderLevel} 的其余管线、
 * F5 设置、主相机恢复和 {@code setCameraEntity → checkEntityPostEffect} 重建风险全部保持原样。
 *
 * <p>非自拍 pass 原样返回实参，正常第一/第三人称完全不受影响。
 * 相机不修改玩家实体自身的 {@code xRot/yRot}（{@code setRotation} 只写相机字段）。
 */
@Mixin(Camera.class)
public abstract class CameraSelfieMixin {

    @Shadow
    protected abstract void setRotation(float yRot, float xRot, float roll);

    @Shadow
    protected abstract void setPosition(double x, double y, double z);

    @Shadow public abstract Vec3 getPosition();
    @Shadow public abstract float getYRot();
    @Shadow public abstract float getXRot();
    @Shadow public abstract float getRoll();

    /** {@code setup} 的实体实参：只在女仆 pass 内换成女仆，玩家 pass 仍用本地玩家 */
    @ModifyVariable(method = "setup", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Entity huhutalk$selfieSubject(Entity entity) {
        Entity subject = SelfieCameraTarget.selfiePassSubject();
        return subject != null ? subject : entity;
    }

    /**
     * 女仆离屏 pass 的眼高：{@code Camera.setup} 内唯一的 {@code Mth.lerp(FFF)F}
     * 原版用于在缓存眼高与实体眼高之间插值。女仆 pass 直接取女仆当前
     * {@link Entity#getEyeHeight()}，不写永久字段；玩家自拍、主相机及其他调用
     * 仍返回原插值结果。
     */
    @ModifyExpressionValue(method = "setup",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Mth;lerp(FFF)F"))
    private float huhutalk$selfieEyeHeight(float original) {
        Entity subject = SelfieCameraTarget.selfiePassSubject();
        if (SelfieCameraTarget.isRearCameraPass()) {
            return subject != null ? subject.getEyeHeight() : original;
        }
        if (MaidModPresence.isLoaded() && VideoCallView.isMaidCamera(subject)) {
            return subject.getEyeHeight() - subject.getBbHeight() * 0.19F;
        }
        return subject != null ? subject.getEyeHeight() : original;
    }

    /** {@code setup} 的第 1 个 boolean 实参：detached */
    @ModifyVariable(method = "setup", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean huhutalk$selfieDetached(boolean detached) {
        return SelfieCameraTarget.isRendering() ? !SelfieCameraTarget.isRearCameraPass() : detached;
    }

    /** {@code setup} 的第 2 个 boolean 实参：thirdPersonReverse（正面/镜像） */
    @ModifyVariable(method = "setup", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private boolean huhutalk$selfieFlipped(boolean thirdPersonReverse) {
        return SelfieCameraTarget.isRendering() ? !SelfieCameraTarget.isRearCameraPass() : thirdPersonReverse;
    }

    /** Apply the video lens before the renderers read the camera from this pass. */
    @Inject(method = "setup", at = @At("TAIL"))
    private void huhutalk$applyVideoCamera(BlockGetter level, Entity entity, boolean detached,
                                          boolean thirdPersonReverse, float partialTick, CallbackInfo ci) {
        if (!SelfieCameraTarget.isRendering()) return;
        if (SelfieCameraTarget.isPlayerVideoFrontPass() && entity instanceof AbstractClientPlayer player) {
            var pose = PlayerVideoCamera.pose(level, player, partialTick);
            if (pose != null) {
                var position = pose.position();
                setPosition(position.x, position.y, position.z);
                setRotation(pose.yaw(), pose.pitch(), 0.0F);
            }
            return;
        }
        if (!MaidModPresence.isLoaded()) return;
        Entity subject = SelfieCameraTarget.selfiePassSubject();
        if (SelfieCameraTarget.isRearCameraPass()) {
            if (VideoCallView.isMaidRearCamera(subject)) {
                var look = MaidVideoCamera.rearLook(level, subject, getPosition(), getYRot(), getXRot());
                setRotation(look.yaw(), look.pitch(), getRoll());
            }
            return;
        }
        var groupPose = VideoCallView.groupSnapshotPose();
        if (groupPose != null) {
            var position = groupPose.position();
            this.setPosition(position.x, position.y, position.z);
            this.setRotation(groupPose.yaw(), groupPose.pitch(), groupPose.roll());
            return;
        }
        if (!VideoCallView.isMaidCamera(subject)) {
            return;
        }
        MaidVideoCamera.Pose pose = MaidVideoCamera.cameraPose(subject);
        if (pose == null) {
            return;
        }
        this.setPosition(pose.x(), pose.y(), pose.z());
        this.setRotation(pose.yaw(), pose.pitch(), pose.roll());
    }
}
