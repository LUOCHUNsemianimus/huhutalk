package com.huhutalk.client.render;

import com.github.tartaricacid.simplebedrockmodel.client.bedrock.model.BedrockPart;
import com.github.tartaricacid.touhoulittlemaid.client.model.bedrock.BedrockModel;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.util.RenderUtils;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.joml.Vector3f;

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
    /**
     * {@code huhutalk_phone_hold} 的静止位置基准（动画 0.0 秒关键帧）。
     * <p>
     * 该循环的 RightForeArm position 会周期性在 y=±0.5、z=-0.15/-0.75 之间推拉，
     * 那是「打字」占用的小臂位移；RightArm position 则是恒定的 z=-0.6。视频持机姿势
     * 必须把这两根骨骼的位移钉回循环起始基准，否则真实世界和离屏探针都会带到这段
     * 无意的循环推拉。<b>只改视频分支</b>，普通聊天/语音动画继续读取原曲线。
     */
    private static final float GECKO_VIDEO_ARM_POSITION_Z = -0.6F;
    private static final float GECKO_VIDEO_FOREARM_POSITION_Z = -0.3F;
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
        var photo = VideoCallView.groupSnapshotPose();
        var actor = photo == null ? null : photo.actors().get(maid);
        if (!VideoCallView.isMaidCamera(maid) && actor == null) {
            return;
        }
        var bones = model.getModelMap();
        BedrockPart arm = bones.get("armRight");
        if (arm == null) {
            arm = bones.get("RightArm");
        }
        if (actor == null || photo.photographer() == maid) {
            rotate(arm, actor == null ? ARM_FORWARD : -0.7F, ARM_INWARD, 0.0F);
        }
        BedrockPart head = bones.get("head");
        if (head == null) {
            head = bones.get("Head");
        }
        rotate(head, actor == null ? 0.0F : rad(actor.pitch()), 0.0F, 0.0F);
    }

    public static void applyGecko(EntityMaid maid, AnimatedGeoModel model) {
        var photo = VideoCallView.groupSnapshotPose();
        var actor = photo == null ? null : photo.actors().get(maid);
        if (actor != null) {
            var bones = model.bones();
            rotate(bones.get("AllHead"), 0.0F, 0.0F, 0.0F);
            rotate(bones.get("MHead"), 0.0F, 0.0F, 0.0F);
            rotate(bones.get("Head"), -rad(actor.pitch()), 0.0F, 0.0F);
            if (photo.photographer() == maid) {
                setPosition(bones.get("RightArm"), 0.0F, 0.0F, GECKO_VIDEO_ARM_POSITION_Z);
                setPosition(bones.get("RightForeArm"), 0.0F, 0.0F, GECKO_VIDEO_FOREARM_POSITION_Z);
                rotate(bones.get("RightArm"), rad(55), 0.0F, rad(35));
                rotate(bones.get("RightForeArm"), rad(20), 0.0F, 0.0F);
                rotate(bones.get("RightHand"), rad(-20), 0.0F, 0.0F);
            }
            return;
        }
        if (VideoCallView.isMaidCamera(maid)) {
            // 实时视频、离屏主体/探针与普通女仆自拍快照沿用同一套完整相机姿势。
            applyGeckoVideo(maid, model);
            return;
        }
        if (!canApplyWorldCallPose(maid, model)) {
            return;
        }
        if (PhoneInHandLayer.isCallVideoPose(maid)) {
            applyGeckoWorldVideo(maid, model);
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
    private static void applyGeckoVideo(EntityMaid maid, AnimatedGeoModel model) {
        var bones = model.bones();
        applyGeckoVideoArm(maid, model);
        rotate(bones.get("AllHead"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("MHead"), 0.0F, 0.0F, 0.0F);
        rotate(bones.get("Head"), 0.0F, 0.0F, 0.0F);
        MaidCallExpression.applyVideoGeometry(maid, model);
        alignHeadToPhone(maid, model);
    }

    /**
     * 正常世界视频：与离屏构图共用前举方向，但只更新右臂/前臂/手，
     * 适用的酒狐模型使用共享的手机对视校准，其余模型保留原世界头部动画。
     */
    private static void applyGeckoWorldVideo(EntityMaid maid, AnimatedGeoModel model) {
        applyGeckoVideoArm(maid, model);
        if (MaidVideoPhoneRig.usesSharedCalibration(maid)) {
            rotate(model.bones().get("AllHead"), 0, 0, 0);
            rotate(model.bones().get("MHead"), 0, 0, 0);
            rotate(model.bones().get("Head"), 0, 0, 0);
        }
        MaidCallExpression.applyVideoGeometry(maid, model);
        alignHeadToPhone(maid, model);
    }

    private static void alignHeadToPhone(EntityMaid maid, AnimatedGeoModel model) {
        if (!MaidVideoPhoneRig.usesSharedCalibration(maid) || model.headBones().isEmpty()
                || model.rightHandBones().isEmpty()) return;
        AnimatedGeoBone head = model.bones().get("Head");
        if (head == null) return;
        PoseStack headStack = new PoseStack();
        PoseStack handStack = new PoseStack();
        if (RenderUtils.prepMatrixForLocator(headStack, model.headBones())
                || RenderUtils.prepMatrixForLocator(handStack, model.rightHandBones())) return;
        Matrix4f headMatrix = new Matrix4f(headStack.last().pose());
        MaidVideoPhoneRig.apply(handStack, headMatrix);
        Vector3f lens = handStack.last().pose().transformPosition(new Vector3f(0, 0.095F, 0.019F));
        Vector3f local = new Matrix4f(headMatrix).invert().transformPosition(lens)
                .sub(0, 2.0F / 16.0F, -3.55F / 16.0F);
        float yaw = (float) Math.atan2(-local.x, -local.z);
        float pitch = (float) Math.atan2(local.y, Math.sqrt(local.x * local.x + local.z * local.z));
        if (Float.isFinite(yaw) && Float.isFinite(pitch)) {
            rotate(head, head.getRotationX() + Math.max(-0.45F, Math.min(0.45F, pitch)),
                    head.getRotationY() + Math.max(-0.6F, Math.min(0.6F, yaw)), head.getRotationZ());
        }
    }

    /**
     * 视频/自拍快照共用的持机骨骼写入。
     */
    private static void applyGeckoVideoArm(EntityMaid maid, AnimatedGeoModel model) {
        var bones = model.bones();
        // 视频持机：右臂/前臂位移取 hold 循环的静止基准，隔离普通聊天打字的周期性小臂推拉。
        // 旋转仍由下面的视频手势绝对写入；普通聊天/语音分支不经过这里。
        setPosition(bones.get("RightArm"), 0.0F, 0.0F, GECKO_VIDEO_ARM_POSITION_Z);
        setPosition(bones.get("RightForeArm"), 0.0F, 0.0F, GECKO_VIDEO_FOREARM_POSITION_Z);
        if (MaidVideoPhoneRig.usesSharedCalibration(maid)) {
            float approach = MaidCallExpression.handApproach(maid);
            boolean squint = MaidCallExpression.isSquintLean(maid);
            float shrug = MaidCallExpression.shrugAmount(maid);
            float x = 86 + ((squint ? 54 : 52) - 86) * approach;
            float y = 0.2F + ((squint ? 1.6F : 3) - 0.2F) * approach;
            float z = 47 + ((squint ? 51 : 48) - 47) * approach;
            float bend = 31 + ((squint ? 97 : 103) - 31) * approach;
            x += (86 - x) * shrug; y += (-11.4F - y) * shrug;
            z += (68 - z) * shrug; bend += (33.3F - bend) * shrug;
            rotate(bones.get("RightArm"), rad(x), rad(y), rad(z));
            rotate(bones.get("RightForeArm"), rad(bend), 0.0F, 0.0F);
            rotate(bones.get("RightHand"), -rad(bend), 0.0F, 0.0F);
            return;
        }
        float approach = MaidCallExpression.handApproach(maid);
        boolean squintLean = MaidCallExpression.isSquintLean(maid);
        float forearmBend = squintLean ? 0.88F : 1.10F;
        rotate(bones.get("RightArm"), GECKO_ARM_FORWARD + (squintLean ? -0.12F : -0.33F) * approach,
                GECKO_ARM_INWARD + (squintLean ? 0.10F : -0.15F) * approach, 0.0F);
        rotate(bones.get("RightForeArm"), forearmBend * approach, 0.0F, 0.0F);
        rotate(bones.get("RightHand"), -forearmBend * approach, (squintLean ? -0.10F : 0.12F) * approach, 0.0F);
    }

    /** 语音贴耳：只驱动右臂/右前臂，手机仍由 RightHandLocator 挂点绘制。 */
    private static void applyGeckoVoice(AnimatedGeoModel model) {
        var bones = model.bones();
        rotate(bones.get("RightArm"), GECKO_VOICE_ARM_X, 0.0F, GECKO_VOICE_ARM_Z);
        rotate(bones.get("RightForeArm"), GECKO_VOICE_FOREARM_X,
                GECKO_VOICE_FOREARM_Y, GECKO_VOICE_FOREARM_Z);
    }

    private static float rad(float degrees) { return (float) Math.toRadians(degrees); }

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

    /** 与 {@link #rotate} 相同的作用域恢复，但写入骨骼本地位移。 */
    private static void setPosition(AnimatedGeoBone bone, float x, float y, float z) {
        if (bone == null) {
            return;
        }
        float oldX = bone.getPositionX();
        float oldY = bone.getPositionY();
        float oldZ = bone.getPositionZ();
        if (MaidMouthRenderer.restoreAfterRender(
                () -> bone.setPosition(oldX, oldY, oldZ))) {
            bone.setPosition(x, y, z);
        }
    }
}
