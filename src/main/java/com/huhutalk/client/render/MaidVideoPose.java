package com.huhutalk.client.render;

import com.github.tartaricacid.simplebedrockmodel.client.bedrock.model.BedrockPart;
import com.github.tartaricacid.touhoulittlemaid.client.model.bedrock.BedrockModel;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.client.voice.MaidMouthRenderer;

/** Camera-facing pose applied after the base maid animations and restored after that entity render. */
public final class MaidVideoPose {
    // Match the player selfie: extend one arm forward with a slight inward angle.
    private static final float ARM_FORWARD = -1.3F;
    private static final float ARM_INWARD = -0.15F;
    // Gecko model space mirrors X, so the same forward reach is a positive pitch.
    // The right shoulder's local +X lies away from the body; positive yaw turns the
    // forward-extended arm back toward the face.
    private static final float GECKO_ARM_FORWARD = 1.72F;
    private static final float GECKO_ARM_INWARD = 0.15F;

    private MaidVideoPose() {}

    public static void applyBedrock(EntityMaid maid, BedrockModel<?> model) {
        if (!VideoCallView.isMaidCamera(maid)) {
            return;
        }
        var bones = model.getModelMap();
        BedrockPart arm = bones.get("armRight");
        if (arm == null) {
            arm = bones.get("RightArm");
        }
        rotate(arm, ARM_FORWARD, ARM_INWARD, 0.0F);
        BedrockPart head = bones.get("head");
        if (head == null) {
            head = bones.get("Head");
        }
        rotate(head, 0.0F, 0.0F, 0.0F);
    }

    public static void applyGecko(EntityMaid maid, AnimatedGeoModel model) {
        if (!VideoCallView.isMaidCamera(maid)) {
            return;
        }
        var bones = model.bones();
        rotate(bones.get("RightArm"), GECKO_ARM_FORWARD, GECKO_ARM_INWARD, 0.0F);
        rotate(bones.get("RightForeArm"), 0.0F, 0.0F, 0.0F);
        // Clear sitting/pose leftovers on the hand so the palm faces the camera too.
        rotate(bones.get("RightHand"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("AllHead"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("MHead"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("Head"), 0.0F, 0.0F, 0.0F);
    }

    private static void rotate(BedrockPart bone, float x, float y, float z) {
        if (bone == null) {
            return;
        }
        float oldX = bone.xRot;
        float oldY = bone.yRot;
        float oldZ = bone.zRot;
        if (MaidMouthRenderer.restoreAfterRender(() -> {
            bone.xRot = oldX;
            bone.yRot = oldY;
            bone.zRot = oldZ;
        })) {
            bone.xRot = x;
            bone.yRot = y;
            bone.zRot = z;
        }
    }

    private static void rotate(AnimatedGeoBone bone, float x, float y, float z) {
        if (bone == null) {
            return;
        }
        float oldX = bone.getRotationX();
        float oldY = bone.getRotationY();
        float oldZ = bone.getRotationZ();
        if (MaidMouthRenderer.restoreAfterRender(() -> bone.setRotation(oldX, oldY, oldZ))) {
            bone.setRotation(x, y, z);
        }
    }
}
