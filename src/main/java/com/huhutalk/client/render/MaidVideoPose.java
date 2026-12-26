package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.util.RenderUtils;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.common.voice.MaidVideoCalibration;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

public final class MaidVideoPose {
    private MaidVideoPose() {}

    public static void apply(EntityMaid maid, AnimatedGeoModel model, boolean cameraSubject) {
        boolean calibrated = MaidVideoCalibration.usesSharedWineFoxPose(maid.getModelId());
        if (!cameraSubject && !(calibrated && PhoneInHandLayer.usesVideoPhone(maid))) return;
        var bones = model.bones();
        if (!cameraSubject && (model.rightHandBones().isEmpty() || model.headBones().isEmpty()
                || bones.get("RightArm") == null || bones.get("RightForeArm") == null
                || bones.get("RightHand") == null)) return;
        rotate(bones.get("RightArm"), calibrated ? radians(86) : 1.72F,
                calibrated ? radians(0.2F) : 0.15F, calibrated ? radians(47) : 0);
        rotate(bones.get("RightForeArm"), calibrated ? radians(31) : 0, 0, 0);
        rotate(bones.get("RightHand"), calibrated ? radians(-31) : 0, 0, 0);
        position(bones.get("RightArm"), -0.6F);
        position(bones.get("RightForeArm"), -0.3F);
        rotate(bones.get("AllHead"), 0, 0, 0);
        rotate(bones.get("MHead"), 0, 0, 0);
        AnimatedGeoBone head = bones.get("Head");
        rotate(head, 0, 0, 0);
        if (cameraSubject && !com.huhutalk.client.MaidAvatarManager.isCapturingAvatarOf(maid)) {
            MaidCallExpression.applyVideoGeometry(maid, model);
        }
        if (!calibrated || head == null || model.headBones().isEmpty() || model.rightHandBones().isEmpty()) return;
        PoseStack headStack = new PoseStack();
        PoseStack phone = new PoseStack();
        if (RenderUtils.prepMatrixForLocator(headStack, model.headBones())
                || RenderUtils.prepMatrixForLocator(phone, model.rightHandBones())) return;
        Matrix4f headMatrix = headStack.last().pose();
        if (!MaidVideoPhoneRig.align(phone, headMatrix)) return;
        var local = new Matrix4f(headMatrix).invert().transformPosition(MaidVideoPhoneRig.lens(phone.last().pose(), false))
                .sub(0, 0.125F, -3.55F / 16);
        rotate(head, Mth.clamp((float) Math.atan2(local.y, Math.hypot(local.x, local.z)), -0.45F, 0.45F),
                Mth.clamp((float) Math.atan2(-local.x, -local.z), -0.6F, 0.6F), 0);
    }

    private static float radians(float degrees) {
        return (float) Math.toRadians(degrees);
    }

    private static void rotate(AnimatedGeoBone bone, float x, float y, float z) {
        if (bone == null) return;
        float oldX = bone.getRotationX(), oldY = bone.getRotationY(), oldZ = bone.getRotationZ();
        if (MaidMouthRenderer.restoreAfterRender(() -> {
            bone.setRotationX(oldX);
            bone.setRotationY(oldY);
            bone.setRotationZ(oldZ);
        })) {
            bone.setRotationX(x);
            bone.setRotationY(y);
            bone.setRotationZ(z);
        }
    }

    private static void position(AnimatedGeoBone bone, float z) {
        if (bone == null) return;
        float oldX = bone.getPositionX(), oldY = bone.getPositionY(), oldZ = bone.getPositionZ();
        if (MaidMouthRenderer.restoreAfterRender(() -> {
            bone.setPositionX(oldX);
            bone.setPositionY(oldY);
            bone.setPositionZ(oldZ);
        })) {
            bone.setPositionX(0);
            bone.setPositionY(0);
            bone.setPositionZ(z);
        }
    }
}
