package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.common.voice.VoiceExpression;

import java.util.Map;
import java.util.Objects;

/**
 * 发起端女仆通话的表情叠加层。
 *
 * <p>两类来源严格分开：</p>
 * <ul>
 *   <li><b>显式 TTS 视觉 token</b>：只读 {@link VoiceCallClient#currentExpression()}，它已经
 *       校验了本地实际播放中的片段、当前通话主体和 turn/part。{@code curious} 做疑惑歪头，
 *       {@code look_around} 在头部偏航上做左右张望，{@code smile2} 压窄眼睑形成眯眼笑，
 *       {@code thinking} 微皱眉并用空闲左手捂嘴思考。</li>
 *   <li><b>既有 THINKING 阶段</b>：仍是原来的轻量歪头/眉骨回退，只在没有 token 时应用，
 *       因此不依赖 TTS 也能独立验证。</li>
 * </ul>
 *
 * <p>所有写入都只落在头部、眼睑/眉骨和空闲左臂，绝不写口部骨骼；修改只在当前实体
 * render scope 内生效，并由 {@link MaidMouthRenderer#restoreAfterRender} 在绘制结束后
 * 逆序恢复，不跨帧累积。手势要求右手确实在持机（{@link PhoneInHandLayer#isUsingPhone}）、
 * 左手没有副手道具且没有正在使用的物品；缺左臂骨骼时只保留头/眉表情，模型缺某种骨骼时
 * 自然跳过。手部镜头探针明确排除，避免表情污染挂点/相机读取；合成、说话结束、挂断、
 * 打断、断线与改拨阶段 token 立即消失，骨骼回到基础姿势。</p>
 */
public final class MaidCallExpression {
    /** 思考时轻微低头侧倾；单位弧度，约 3°/5°。 */
    private static final float THINKING_HEAD_X = (float) Math.toRadians(-3.0F);
    private static final float THINKING_HEAD_Z = (float) Math.toRadians(5.0F);
    /** 无头骨时双眉对称内收的保守幅度。 */
    private static final float THINKING_BROW_Z = (float) Math.toRadians(4.0F);

    /** curious：疑惑歪头，约 10° 侧倾。 */
    private static final float CURIOUS_HEAD_X = (float) Math.toRadians(-2.0F);
    private static final float CURIOUS_HEAD_Z = (float) Math.toRadians(10.0F);
    /** 无头骨时的眉骨回退。 */
    private static final float CURIOUS_BROW_Z = (float) Math.toRadians(3.0F);

    /** look_around：头部偏航左右扫视，约 20°、3 秒一个来回。 */
    private static final float LOOK_AROUND_YAW = (float) Math.toRadians(20.0F);
    private static final long LOOK_AROUND_PERIOD_NANOS = 3_000_000_000L;
    private static final float LOOK_AROUND_BROW_Z = (float) Math.toRadians(2.0F);

    /** smile2：压窄眼睑形成眯眼笑，约保留 55% 高度。 */
    private static final float SMILE_EYELID_SCALE_Y = 0.55F;
    private static final float SMILE_HEAD_Z = (float) Math.toRadians(4.0F);
    private static final float SMILE_BROW_Z = (float) Math.toRadians(2.0F);
    /** 没有眼睑/眼骨时轻微歪头并放松眉骨。 */
    private static final float SMILE_FALLBACK_HEAD_Z = (float) Math.toRadians(6.0F);

    /** thinking token：微皱眉并让空闲左手抬到嘴前。 */
    private static final float THINKING_TOKEN_HEAD_X = (float) Math.toRadians(-3.0F);
    private static final float THINKING_TOKEN_HEAD_Z = (float) Math.toRadians(2.0F);
    private static final float THINKING_TOKEN_BROW_Z = (float) Math.toRadians(4.0F);

    /** 表情与手势在短时间内的平滑进入；token 消失时立即回到基础姿势。 */
    private static final long GESTURE_EASE_NANOS = 250_000_000L;

    /**
     * 空闲左手的思考姿势：复用基础酒狐 {@code use_offhand} 抬手的峰值角度。
     * Gecko 加载器对关键帧 X/Y 取反、保留 Z，因此这里是 JSON 值的相反数。
     */
    private static final float FREE_HAND_ARM_X = (float) Math.toRadians(40.5F);
    private static final float FREE_HAND_ARM_Y = (float) Math.toRadians(-27.0F);
    private static final float FREE_HAND_ARM_Z = (float) Math.toRadians(-28.0F);
    private static final float FREE_HAND_FOREARM_X = (float) Math.toRadians(122.5F);

    /** 仅用于让 look_around 等时间曲线从 token 首次可见时开始，不参与通话状态。 */
    private static VoiceExpression.Visual motionVisual;
    private static String motionMaidId;
    private static long motionStartedNanos;

    private MaidCallExpression() {}

    public static void applyGecko(EntityMaid maid, AnimatedGeoModel model) {
        if (model == null || MaidVideoCamera.isProbeSubject(maid)) {
            return;
        }
        Map<String, AnimatedGeoBone> bones = model.bones();
        VoiceExpression.Visual visual = visualFor(maid);
        if (visual == null) {
            // 旁边的其它女仆也会进入此渲染钩子，不能清空当前通话女仆的动画。
            if (VoiceCallClient.currentExpression() == null) {
                motionVisual = null;
                motionMaidId = null;
            }
            if (isThinkingCallFor(maid)) {
                applyPhaseThinking(bones);
            }
            return;
        }
        long elapsedNanos = animationElapsed(visual, VoiceCallClient.maidId());
        applyVisual(maid, model, bones, visual, elapsedNanos);
    }

    /** 只有当前实际本地播放的片段显式携带 token，且当前通话主体匹配时才成立。 */
    private static VoiceExpression.Visual visualFor(EntityMaid maid) {
        if (!(maid instanceof StableIdProvider provider)) {
            return null;
        }
        String maidId = VoiceCallClient.maidId();
        if (maidId == null || !maidId.equals(provider.getStableId())) {
            return null;
        }
        // currentExpression 自身已校验 ACTIVE/SPEAKING、turn/part 与本地播放片段。
        return VoiceCallClient.currentExpression();
    }

    private static void applyVisual(EntityMaid maid, AnimatedGeoModel model,
                                    Map<String, AnimatedGeoBone> bones,
                                    VoiceExpression.Visual visual, long elapsedNanos) {
        float ease = easeIn(elapsedNanos);
        switch (visual) {
            case CURIOUS -> applyCurious(bones, ease);
            case LOOK_AROUND -> applyLookAround(bones, elapsedNanos);
            case SMILE2 -> applySmile(bones, ease);
            case THINKING -> applyThinkingToken(maid, model, bones, ease);
        }
    }

    /** curious：头部侧倾；没有头骨时退到眉骨。 */
    private static void applyCurious(Map<String, AnimatedGeoBone> bones, float ease) {
        if (ease <= 0.0F) {
            return;
        }
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, CURIOUS_HEAD_X * ease, 0.0F, CURIOUS_HEAD_Z * ease);
            return;
        }
        addBrows(bones, CURIOUS_BROW_Z * ease);
    }

    /** look_around：在头部偏航上做平滑左右扫视；无头骨时不猜骨骼。 */
    private static void applyLookAround(Map<String, AnimatedGeoBone> bones, long elapsedNanos) {
        float ease = easeIn(elapsedNanos);
        if (ease <= 0.0F) {
            return;
        }
        long period = Math.max(1L, elapsedNanos % LOOK_AROUND_PERIOD_NANOS);
        double phase = (double) period / (double) LOOK_AROUND_PERIOD_NANOS;
        float wave = (float) Math.sin(phase * Math.PI * 2.0D);
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, 0.0F, wave * LOOK_AROUND_YAW * ease, 0.0F);
            return;
        }
        // 没有头骨时只让双眉同步轻移，保持保守的“张望”提示。
        addRotation(bones.get("RightEyebrow"), 0.0F, 0.0F,
                wave * LOOK_AROUND_BROW_Z * ease);
        addRotation(bones.get("LeftEyebrow"), 0.0F, 0.0F,
                wave * LOOK_AROUND_BROW_Z * ease);
    }

    /**
     * smile2：压窄眼睑形成眯眼笑。优先左右眼睑，其次公共 Eyelid/眼骨；
     * 都没有时用眉骨和轻微歪头回退，不写任何口部骨骼。
     */
    private static void applySmile(Map<String, AnimatedGeoBone> bones, float ease) {
        if (ease <= 0.0F) {
            return;
        }
        boolean squinted = squint(bones, SMILE_EYELID_SCALE_Y, ease);
        if (!squinted) {
            addRotation(bones.get("RightEyebrow"), 0.0F, 0.0F, -SMILE_BROW_Z * ease);
            addRotation(bones.get("LeftEyebrow"), 0.0F, 0.0F, SMILE_BROW_Z * ease);
        }
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            float tilt = squinted ? SMILE_HEAD_Z : SMILE_FALLBACK_HEAD_Z;
            addRotation(head, 0.0F, 0.0F, tilt * ease);
        }
    }

    /** thinking token：微皱眉 + 空闲左手捂嘴；两者各自缺骨骼时独立回退。 */
    private static void applyThinkingToken(EntityMaid maid, AnimatedGeoModel model,
                                           Map<String, AnimatedGeoBone> bones, float ease) {
        if (ease <= 0.0F) {
            return;
        }
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, THINKING_TOKEN_HEAD_X * ease, 0.0F,
                    THINKING_TOKEN_HEAD_Z * ease);
        }
        addBrows(bones, THINKING_TOKEN_BROW_Z * ease);
        applyFreeHand(maid, model, bones, ease);
    }

    /**
     * 空闲左手捂嘴：只在右手确实持机、左手没有副手道具、没有正在使用物品且模型有
     * 左臂/左前臂时应用。任一冲突都只保留头/眉表情。
     */
    private static void applyFreeHand(EntityMaid maid, AnimatedGeoModel model,
                                      Map<String, AnimatedGeoBone> bones, float ease) {
        AnimatedGeoBone arm = bones.get("LeftArm");
        AnimatedGeoBone foreArm = bones.get("LeftForeArm");
        if (arm == null || foreArm == null || !freeHandAvailable(maid, model)) {
            return;
        }
        blendRotation(arm, FREE_HAND_ARM_X, FREE_HAND_ARM_Y, FREE_HAND_ARM_Z, ease);
        blendRotation(foreArm, FREE_HAND_FOREARM_X, 0.0F, 0.0F, ease);
    }

    private static boolean freeHandAvailable(EntityMaid maid, AnimatedGeoModel model) {
        if (maid == null || model == null || maid.isUsingItem()) {
            return false;
        }
        if (!maid.getOffhandItem().isEmpty()) {
            return false;
        }
        // 右手必须真的在通话姿势里持机，左手才是安全的空闲手。
        return PhoneInHandLayer.isUsingPhone(maid, model);
    }

    /** 既有 THINKING 阶段行为保持原样，不读取 token。 */
    private static void applyPhaseThinking(Map<String, AnimatedGeoBone> bones) {
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, THINKING_HEAD_X, 0.0F, THINKING_HEAD_Z);
            return;
        }
        // 头骨缺失时只用眉骨，且不叠加其父级 EyeBrow，避免父子同时改旋转。
        addRotation(bones.get("RightEyebrow"), 0.0F, 0.0F, THINKING_BROW_Z);
        addRotation(bones.get("LeftEyebrow"), 0.0F, 0.0F, -THINKING_BROW_Z);
    }

    /** 仅本地已接通且正处思考阶段、stableId 匹配当前通话女仆时成立。 */
    private static boolean isThinkingCallFor(EntityMaid maid) {
        if (maid == null
                || VoiceCallClient.status() != VoiceCallClientState.Status.ACTIVE
                || VoiceCallClient.substatus() != VoiceCallClient.Substatus.THINKING) {
            return false;
        }
        String maidId = VoiceCallClient.maidId();
        return maidId != null && maid instanceof StableIdProvider provider
                && maidId.equals(provider.getStableId());
    }

    private static long animationElapsed(VoiceExpression.Visual visual, String maidId) {
        long now = System.nanoTime();
        if (visual != motionVisual || !Objects.equals(maidId, motionMaidId)) {
            motionVisual = visual;
            motionMaidId = maidId;
            motionStartedNanos = now;
            return 0L;
        }
        return Math.max(0L, now - motionStartedNanos);
    }

    private static float easeIn(long elapsedNanos) {
        if (elapsedNanos <= 0L) {
            return 0.0F;
        }
        if (elapsedNanos >= GESTURE_EASE_NANOS) {
            return 1.0F;
        }
        float t = (float) elapsedNanos / (float) GESTURE_EASE_NANOS;
        return t * t * (3.0F - 2.0F * t);
    }

    private static AnimatedGeoBone headBone(Map<String, AnimatedGeoBone> bones) {
        return firstPresent(bones, "Head", "MHead", "AllHead");
    }

    private static void addBrows(Map<String, AnimatedGeoBone> bones, float amount) {
        if (amount == 0.0F) {
            return;
        }
        addRotation(bones.get("RightEyebrow"), 0.0F, 0.0F, amount);
        addRotation(bones.get("LeftEyebrow"), 0.0F, 0.0F, -amount);
    }

    /** 压窄眼睑；有左右眼睑时分别处理，否则退到公共眼睑/眼骨。 */
    private static boolean squint(Map<String, AnimatedGeoBone> bones, float factor, float ease) {
        float appliedFactor = 1.0F + (factor - 1.0F) * ease;
        boolean applied = scaleY(bones.get("RightEyelid"), appliedFactor);
        applied |= scaleY(bones.get("LeftEyelid"), appliedFactor);
        if (applied) {
            return true;
        }
        if (scaleY(bones.get("Eyelid"), appliedFactor)) {
            return true;
        }
        applied = scaleY(bones.get("RightEyesBase"), appliedFactor);
        applied |= scaleY(bones.get("LeftEyesBase"), appliedFactor);
        return applied;
    }

    private static AnimatedGeoBone firstPresent(Map<String, AnimatedGeoBone> bones,
                                                String... names) {
        for (String name : names) {
            AnimatedGeoBone bone = bones.get(name);
            if (bone != null) {
                return bone;
            }
        }
        return null;
    }

    private static void addRotation(AnimatedGeoBone bone, float dx, float dy, float dz) {
        if (bone == null) {
            return;
        }
        float oldX = bone.getRotationX();
        float oldY = bone.getRotationY();
        float oldZ = bone.getRotationZ();
        if (MaidMouthRenderer.restoreAfterRender(() -> bone.setRotation(oldX, oldY, oldZ))) {
            bone.setRotation(oldX + dx, oldY + dy, oldZ + dz);
        }
    }

    private static void blendRotation(AnimatedGeoBone bone, float x, float y, float z,
                                      float amount) {
        if (bone == null || amount <= 0.0F) {
            return;
        }
        float oldX = bone.getRotationX();
        float oldY = bone.getRotationY();
        float oldZ = bone.getRotationZ();
        if (MaidMouthRenderer.restoreAfterRender(() -> bone.setRotation(oldX, oldY, oldZ))) {
            bone.setRotation(oldX + (x - oldX) * amount,
                    oldY + (y - oldY) * amount,
                    oldZ + (z - oldZ) * amount);
        }
    }

    private static boolean scaleY(AnimatedGeoBone bone, float factor) {
        if (bone == null) {
            return false;
        }
        float oldScaleY = bone.getScaleY();
        if (!MaidMouthRenderer.restoreAfterRender(() -> bone.setScaleY(oldScaleY))) {
            return false;
        }
        bone.setScaleY(oldScaleY * factor);
        return true;
    }
}
