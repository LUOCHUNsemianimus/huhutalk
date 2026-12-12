package com.huhutalk.mixin;

import com.huhutalk.client.render.SelfieCameraTarget;
import net.minecraft.client.Camera;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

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
 * 退出的距离由 {@link SelfieCameraTarget#adjustCameraDistance(double)} 在
 * {@code getMaxZoom} 入参处设为约 1.35 格，随后仍交给原版做碰撞裁剪。
 *
 * <p>非自拍 pass 原样返回实参，正常第一/第三人称完全不受影响。
 * 相机不修改玩家实体自身的 {@code xRot/yRot}（{@code setRotation} 只写相机字段）。
 */
@Mixin(Camera.class)
public abstract class CameraSelfieMixin {
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "setup", at = @At("RETURN"))
    private void huhutalk$maidLens(BlockGetter level, Entity subject, boolean detached, boolean mirrored,
                                  float tick, CallbackInfo ci) {
        var view = SelfieCameraTarget.maidVideoView();
        if (view != null && SelfieCameraTarget.usesCallSubject(subject)) {
            setPosition(view.position().x, view.position().y, view.position().z);
            setRotation(view.yaw(), view.pitch());
        }
    }

    /** {@code setup} 的第 1 个 boolean 实参：detached */
    @ModifyVariable(method = "setup", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean huhutalk$selfieDetached(boolean detached) {
        return SelfieCameraTarget.isRendering() ? !SelfieCameraTarget.isRearViewPass() : detached;
    }

    /** {@code setup} 的第 2 个 boolean 实参：thirdPersonReverse（正面/镜像） */
    @ModifyVariable(method = "setup", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private boolean huhutalk$selfieFlipped(boolean thirdPersonReverse) {
        return SelfieCameraTarget.isRendering() ? !SelfieCameraTarget.isRearViewPass() : thirdPersonReverse;
    }

    /**
     * 在传入原版 {@code getMaxZoom} 之前把期望距离收到约 1.35 格。
     * <p>
     * {@code getMaxZoom} 会沿视线做方块/实体碰撞裁剪；这里只改入参，
     * 不覆盖它返回的结果，所以自拍不会穿墙。
     */
    @ModifyArg(
            method = "setup",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/Camera;getMaxZoom(D)D"),
            index = 0)
    private double huhutalk$selfieDistance(double distance) {
        return SelfieCameraTarget.adjustCameraDistance(distance);
    }
}
