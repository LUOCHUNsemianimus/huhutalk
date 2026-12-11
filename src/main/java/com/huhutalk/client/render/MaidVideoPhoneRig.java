package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.blaze3d.vertex.PoseStack;
import com.huhutalk.common.voice.MaidVideoCalibration;
import com.huhutalk.common.voice.VideoCameraAngles;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Shared physical phone pose; all matrices use the same renderer base coordinates. */
final class MaidVideoPhoneRig {
    private MaidVideoPhoneRig() {}
    static boolean isWineFox(EntityMaid maid) {
        return "geckolib:winefox".equals(maid.getModelId());
    }
    static boolean usesSharedCalibration(EntityMaid maid) {
        return MaidVideoCalibration.usesSharedWineFoxPose(maid.getModelId());
    }

    static void applyOffsets(PoseStack stack, VideoCameraAngles angles) {
        if (angles.equals(VideoCameraAngles.ZERO)) return;
        Matrix4f phone = stack.last().pose();
        Vector3f forward = phone.transformDirection(new Vector3f(0, 0, 1)).normalize();
        double baseYaw = Math.atan2(-forward.x, forward.z);
        double basePitch = -Math.atan2(forward.y, Math.hypot(forward.x, forward.z));
        Quaternionf desired = new Quaternionf().rotationYXZ(
                (float) (-baseYaw - Math.toRadians(angles.yaw())),
                (float) (basePitch - Math.toRadians(angles.pitch())),
                (float) Math.toRadians(angles.roll()));
        Quaternionf relative = phone.getUnnormalizedRotation(new Quaternionf()).invert().mul(desired);
        stack.translate(0.0F, 0.095F, 0.019F);
        stack.mulPose(relative);
        stack.translate(0.0F, -0.095F, -0.019F);
    }
    static void apply(PoseStack stack, Matrix4f head) {
        Matrix4f hand = new Matrix4f(stack.last().pose());
        Vector3f wrist = hand.getTranslation(new Vector3f());
        Vector3f target = head.transformPosition(new Vector3f(0, 2.0F / 16.0F, -3.55F / 16.0F));
        Vector3f up = new Vector3f(0, 1, 0);
        Vector3f direction = new Vector3f(target).sub(wrist).sub(0, 0.17F, 0).normalize();
        Vector3f center = new Vector3f(wrist).add(0, 0.045F, 0).fma(-0.065F, direction);
        // Refine from the actual front camera instead of the wrist estimate.
        for (int i = 0; i < 2; i++) {
            Vector3f right = new Vector3f(up).cross(direction).normalize();
            Vector3f vertical = new Vector3f(direction).cross(right).normalize();
            Vector3f optical = new Vector3f(center).fma(0.095F * 1.35F, vertical)
                    .fma(0.019F * 1.35F, direction);
            direction.set(target).sub(optical).normalize();
            center.set(wrist).add(0, 0.045F, 0).fma(-0.065F, direction);
        }
        Vector3f right = new Vector3f(up).cross(direction).normalize();
        Vector3f vertical = new Vector3f(direction).cross(right).normalize();
        Matrix4f orientation = new Matrix4f().m00(right.x).m01(right.y).m02(right.z)
                .m10(vertical.x).m11(vertical.y).m12(vertical.z)
                .m20(direction.x).m21(direction.y).m22(direction.z);
        Quaternionf desired = orientation.getNormalizedRotation(new Quaternionf());
        Quaternionf relative = hand.getUnnormalizedRotation(new Quaternionf()).invert().mul(desired);
        Vector3f local = new Matrix4f(hand).invert().transformPosition(center);
        stack.translate(local.x, local.y, local.z);
        stack.mulPose(relative);
        stack.scale(1.35F, 1.35F, 1.35F);
    }
}
