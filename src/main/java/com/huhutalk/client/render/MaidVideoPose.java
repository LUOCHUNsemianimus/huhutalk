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
    // Voice call: reuse the existing huhutalk_phone_hold arm channels to bring the
    // phone up to the ear. The animation loader negates keyframe X/Y for Gecko bones
    // but keeps Z, so the code-space values below are the JSON values with X/Y flipped.
    // The head channel is intentionally not touched here; the base animation keeps
    // driving it.
    private static final float GECKO_VOICE_ARM_X = (float) Math.toRadians(25.0F);
    private static final float GECKO_VOICE_ARM_Z = (float) Math.toRadians(-14.0F);
    private static final float GECKO_VOICE_FOREARM_X = (float) Math.toRadians(65.638F);
    private static final float GECKO_VOICE_FOREARM_Y = (float) Math.toRadians(7.181F);
    private static final float GECKO_VOICE_FOREARM_Z = (float) Math.toRadians(-16.924F);

    private MaidVideoPose() {}

    /**
     * Bedrock 旧模型在离屏相机/探针上沿用原有完整构图；正常世界视频没有 Gecko
     * 手机层托底，直接保留原世界动画，不猜测手臂旋转。
     */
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
        if (VideoCallView.isMaidCamera(maid)) {
            // 离屏主体/探针沿用此前的完整相机姿势，保留头部清除与手臂构图。
            applyGeckoVideo(model);
            return;
        }
        if (!canApplyWorldCallPose(maid, model)) {
            return;
        }
        if (PhoneInHandLayer.isCallVideoPose(maid)) {
            applyGeckoWorldVideo(model);
        } else if (PhoneInHandLayer.isCallVoicePose(maid)) {
            applyGeckoVoice(model);
        }
    }

    /**
     * 世界通话只在手机本帧实际可绘制时改骨骼：佩戴手机、右臂所需骨骼齐全、
     * {@code RightHandLocator} 可落笔。缺任一项都让基础动画和原手持物保持原样。
     */
    private static boolean canApplyWorldCallPose(EntityMaid maid, AnimatedGeoModel model) {
        return (PhoneInHandLayer.isCallVideoPose(maid) || PhoneInHandLayer.isCallVoicePose(maid))
                && PhoneInHandLayer.hasPhone(maid)
                && PhoneInHandLayer.hasDrawableAttachment(model)
                && PhoneInHandLayer.hasCallArmBones(model);
    }

    /** 既有离屏视频/探针构图，参数保持不变。 */
    private static void applyGeckoVideo(AnimatedGeoModel model) {
        var bones = model.bones();
        rotate(bones.get("RightArm"), GECKO_ARM_FORWARD, GECKO_ARM_INWARD, 0.0F);
        rotate(bones.get("RightForeArm"), 0.0F, 0.0F, 0.0F);
        // Clear sitting/pose leftovers on the hand so the palm faces the camera too.
        rotate(bones.get("RightHand"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("AllHead"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("MHead"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("Head"), 0.0F, 0.0F, 0.0F);
    }

    /**
     * 正常世界视频：与离屏构图共用前举方向，但只更新右臂/前臂/手，
     * 头部继续由原世界动画驱动，避免覆盖转头。
     */
    private static void applyGeckoWorldVideo(AnimatedGeoModel model) {
        var bones = model.bones();
        rotate(bones.get("RightArm"), GECKO_ARM_FORWARD, GECKO_ARM_INWARD, 0.0F);
        rotate(bones.get("RightForeArm"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("RightHand"), 0.0F, 0.0F, 0.0F);
    }

    /** 语音贴耳：只驱动右臂/右前臂，手机仍由 RightHandLocator 挂点绘制。 */
    private static void applyGeckoVoice(AnimatedGeoModel model) {
        var bones = model.bones();
        rotate(bones.get("RightArm"), GECKO_VOICE_ARM_X, 0.0F, GECKO_VOICE_ARM_Z);
        rotate(bones.get("RightForeArm"), GECKO_VOICE_FOREARM_X,
                GECKO_VOICE_FOREARM_Y, GECKO_VOICE_FOREARM_Z);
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
