package com.huhutalk.mixin;

import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.PhonePlayerPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 自拍 pass 里给玩家（且只给本地玩家）摆一个「举手机」的姿态：
 * <b>只抬真正持机的那条物理手臂</b>，前抬并叠加头部角度跟随镜头。
 *
 * <h2>为什么注入 {@code HumanoidModel.setupAnim} 的 TAIL</h2>
 * {@code PlayerModel.setupAnim} 先 {@code super.setupAnim(...)}，<b>之后</b>才
 * {@code leftSleeve/rightSleeve.copyFrom(leftArm/rightArm)}（1.21.1 PlayerModel L142-146）。
 * 注入 HumanoidModel 的 TAIL 正好落在袖子复制之前，于是袖子/护甲层会跟着这条手臂一起动，
 * 不会出现「光手臂抬了、袖子还在原地」。
 *
 * <p>出手条件是 {@code entity == Minecraft.getInstance().player}：只影响自拍里的本地玩家，
 * 其他玩家、以及护甲层（ArmorModel 同样继承 HumanoidModel 且传入同一 player）自然一致。
 * 持机侧由 {@link SelfieCameraTarget#selfieArm} 选择，两个 mixin 共用同一判据；
 * 左右偏航以身体中线对称，副手/左撇子不会再把空着的手抬起来。
 *
 * <p>姿态只在自拍 pass 生效。{@code setupAnim} 每帧都会重算全部骨骼旋转，
 * 退出自拍 pass 后正常帧自然恢复，无需显式保存/回写。
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelSelfieMixin {

    /** 持机臂前抬 ≈ -1.3 rad（负 xRot = 向身前抬起）。镜头俯仰会在此基础上叠加 */
    private static final float SELFIE_ARM_FORWARD = -1.3F;
    private static final float SELFIE_ARM_INWARD = -0.15F;
    // The raised arm points toward model -Z. Positive yaw moves its tip toward -X (the right arm's side).
    private static final float VIDEO_ARM_OUTWARD = 0.16F;

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void huhutalk$selfieArmPose(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                        float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci) {
        if (entity instanceof AbstractClientPlayer player && PhonePlayerPose.current == player) {
            int code = PhonePlayerPose.code(player);
            HumanoidArm phoneArm = SelfieCameraTarget.selfieArm(player);
            if (code != 0 && phoneArm != null) {
                HumanoidModel<?> model = (HumanoidModel<?>) (Object) this;
                boolean front = (code & 1) == 0;
                float pitch = (front ? -1.3F : -1.6F) + Mth.clamp(model.head.xRot, -0.5F, 0.5F);
                float yaw = Mth.clamp(model.head.yRot, -0.6F, 0.6F);
                HumanoidArm usedArm = player.getUsedItemHand() == InteractionHand.MAIN_HAND
                        ? player.getMainArm() : player.getMainArm().getOpposite();
                boolean otherBusy = player.isUsingItem() && usedArm != phoneArm;
                if (front) {
                    var arm = phoneArm == HumanoidArm.RIGHT ? model.rightArm : model.leftArm;
                    arm.xRot = pitch;
                    arm.yRot = yaw + (phoneArm == HumanoidArm.RIGHT ? 0.16F : -0.16F);
                    arm.zRot = 0.0F;
                } else {
                    float inward = Mth.lerp(PhonePlayerPose.gripProgress(player, code), 0.26F, 0.12F);
                    if (!otherBusy || phoneArm == HumanoidArm.RIGHT) {
                        model.rightArm.xRot = pitch;
                        model.rightArm.yRot = yaw - inward;
                        model.rightArm.zRot = 0.0F;
                    }
                    if (!otherBusy || phoneArm == HumanoidArm.LEFT) {
                        model.leftArm.xRot = pitch;
                        model.leftArm.yRot = yaw + inward;
                        model.leftArm.zRot = 0.0F;
                    }
                }
            }
            return;
        }
        if (!SelfieCameraTarget.isPlayerSelfiePass()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || entity != mc.player) {
            return;
        }
        HumanoidArm arm = SelfieCameraTarget.selfieArm(mc.player);
        if (arm == null) {
            if (!SelfieCameraTarget.isPlayerVideoFrontPass()) return;
            arm = mc.player.getMainArm();
        }
        HumanoidModel<?> self = (HumanoidModel<?>) (Object) this;
        float rightArmYaw = SelfieCameraTarget.isPlayerVideoFrontPass() ? VIDEO_ARM_OUTWARD : SELFIE_ARM_INWARD;
        // 仿原版弓/准星姿态：在固定偏置上叠加头部（= 镜头）角度，让手臂指向跟着镜头转。
        // head.xRot / head.yRot 在 setupAnim 里已经算好（含玩家真实俯仰与偏航），此处直接复用，
        // 不引入任何额外 clamp 或开关，也完全不碰玩家服务器状态。
        if (arm == HumanoidArm.RIGHT) {
            self.rightArm.xRot = SELFIE_ARM_FORWARD + self.head.xRot;
            self.rightArm.yRot = rightArmYaw + self.head.yRot;
            self.rightArm.zRot = 0.0F;
        } else {
            self.leftArm.xRot = SELFIE_ARM_FORWARD + self.head.xRot;
            self.leftArm.yRot = -rightArmYaw + self.head.yRot;
            self.leftArm.zRot = 0.0F;
        }
    }
}
