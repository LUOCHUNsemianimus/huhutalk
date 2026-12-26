package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.client.voice.MaidLipSyncManager;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.LipSyncController.MouthPose;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.MouthPoseSelector;
import net.minecraft.client.Minecraft;

import java.util.Map;
import java.util.Objects;

/**
 * 发起端女仆通话的表情叠加层。
 *
 * <p>三类来源严格分开：</p>
 * <ul>
 *   <li><b>显式 TTS 视觉 token（旧四表情）</b>：只读 {@link VoiceCallClient#currentExpression()}，
 *       它已经校验了本地实际播放中的片段、当前通话主体和 turn/part。{@code curious} 做疑惑歪头，
 *       {@code look_around} 在头部偏航上做左右张望，{@code smile2} 压窄眼睑形成眯眼笑，
 *       {@code thinking} 微皱眉并用空闲左手捂嘴思考。</li>
 *   <li><b>显式手势 token（本批追加）</b>：{@code nod}/{@code shake}/{@code wave}/{@code shrug}/
 *       {@code point}/{@code yawn}/{@code squint_lean} 走同一 wire 字段。点头与摇头分别写头部
 *       俯仰和偏航；挥手、摊手、指方向只写空闲左臂；眯眼凑近写眼睑/眉骨和有限前倾。哈欠是
 *       短暂安静动作，先眯眼、抬头再自然回落，只有确认没有口型播放源时才启动，真实语音开始
 *       立即中止；缺少模型嘴叶时只保守保留眼/头部分。</li>
 *   <li><b>既有 THINKING 阶段</b>：仍是原来的轻量歪头/眉骨回退，只在没有 token 时应用，
 *       因此不依赖 TTS 也能独立验证。</li>
 * </ul>
 *
 * <p>所有写入都只落在头部、眼睑/眉骨、空闲左臂和受控的哈欠嘴叶；旧四表情绝不写口部骨骼。
 * 修改只在当前实体 render scope 内生效，并由 {@link MaidMouthRenderer#restoreAfterRender}
 * 在绘制结束后逆序恢复，不跨帧累积。手势要求右手确实在持机、左手没有副手道具且没有正在
 * 使用的物品；副手有物品时挥手回退轻点头，摊手/指方向让位并保留装备。模型缺某种骨骼时
 * 自然跳过。手部镜头探针明确排除；合成、说话结束、挂断、打断、断线与改拨阶段 token
 * 立即消失，未完成的一发手势在下一次 render 清理。</p>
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

    // ------------------------------------------------------------------
    // 本批手势：时间轴与骨位
    // ------------------------------------------------------------------

    /** 点头/摇头：两次半周期摆动。 */
    private static final long HEAD_GESTURE_NANOS = 1_000_000_000L;
    private static final long HEAD_SWING_PERIOD_NANOS = 500_000_000L;
    private static final float NOD_PITCH = (float) Math.toRadians(14.0F);
    private static final float SHAKE_YAW = (float) Math.toRadians(18.0F);
    /** 退出淡出时间；动作结束时平滑回到基础姿势。 */
    private static final long GESTURE_FADE_NANOS = 220_000_000L;

    /** 挥手：抬起左臂并摆动前臂/手，随后回落。 */
    private static final long WAVE_NANOS = 1_400_000_000L;
    private static final float WAVE_ARM_X = (float) Math.toRadians(58.0F);
    private static final float WAVE_ARM_Y = (float) Math.toRadians(-20.0F);
    private static final float WAVE_ARM_Z = (float) Math.toRadians(-48.0F);
    private static final float WAVE_FOREARM_X = (float) Math.toRadians(72.0F);
    private static final float WAVE_SWING = (float) Math.toRadians(22.0F);
    private static final long WAVE_SWING_PERIOD_NANOS = 280_000_000L;
    /**
     * 普通女仆自拍快照的定格时刻：取既有 Wink 时间轴内笑嘴平台期（300–700ms）的中点。
     * 单帧不读取通话 token / cue，也不推进实时手势状态。
     */
    private static final long SELFIE_WINK_ELAPSED_NANOS = 500_000_000L;

    /** 摊手：左手向外抬起、掌心向上，头略侧。 */
    private static final long SHRUG_NANOS = 1_200_000_000L;
    private static final float SHRUG_ARM_X = (float) Math.toRadians(12.0F);
    private static final float SHRUG_ARM_Z = (float) Math.toRadians(-62.0F);
    private static final float SHRUG_FOREARM_X = (float) Math.toRadians(88.0F);
    private static final float SHRUG_FOREARM_Y = (float) Math.toRadians(18.0F);
    private static final float SHRUG_HEAD_Z = (float) Math.toRadians(5.0F);

    /** 指方向：左臂向前侧伸直并短暂保持；不锁定任何游戏目标。 */
    private static final long POINT_NANOS = 1_300_000_000L;
    private static final float POINT_ARM_X = (float) Math.toRadians(76.0F);
    private static final float POINT_ARM_Y = (float) Math.toRadians(-58.0F);
    private static final float POINT_ARM_Z = (float) Math.toRadians(-12.0F);
    private static final float POINT_FOREARM_X = (float) Math.toRadians(8.0F);
    private static final float POINT_HAND_Z = (float) Math.toRadians(-10.0F);

    /** 哈欠：先眯眼、再抬头、自然回落；只在安静间隙启动。 */
    private static final long YAWN_NANOS = 1_300_000_000L;
    private static final long YAWN_PENDING_NANOS = 4_000_000_000L;
    private static final float YAWN_EYELID_SCALE_Y = 0.35F;
    private static final float YAWN_HEAD_UP = (float) Math.toRadians(15.0F);
    private static final float YAWN_HEAD_DOWN = (float) Math.toRadians(-3.0F);
    private static final float YAWN_BROW_Z = (float) Math.toRadians(3.0F);

    /** 眯眼凑近：眼睑压窄、眉骨内侧下压并有限前倾，区别于 smile2 的笑。 */
    private static final long SQUINT_LEAN_NANOS = 1_100_000_000L;
    private static final float SQUINT_LEAN_EYELID_SCALE_Y = 0.45F;
    private static final float SQUINT_LEAN_HEAD_X = (float) Math.toRadians(-7.0F);
    private static final float SQUINT_LEAN_BODY_X = (float) Math.toRadians(-5.0F);
    private static final float SQUINT_LEAN_BROW_Z = (float) Math.toRadians(5.0F);

    private static final long KISS_NANOS = 2_000_000_000L;
    private static final long WINK_NANOS = 1_100_000_000L;
    private static final long WINK_SMILE_START_NANOS = 300_000_000L;
    private static final long WINK_SMILE_END_NANOS = 700_000_000L;

    /** 仅用于让 look_around 等时间曲线从 token 首次可见时开始，不参与通话状态。 */
    private static VoiceExpression.Visual motionVisual;
    private static String motionMaidId;
    private static long motionStartedNanos;

    /** 当前一发显式手势；同一时刻只保留一个，旧动作播完或让位后才接受新动作。 */
    private static VoiceExpression.Visual gestureVisual;
    private static String gestureMaidId;
    /** 当前手势所属的实际播放 cue：callId + turn + part，而不是动作枚举本身。 */
    private static String gestureCueId;
    /**
     * 已经自然播完（或主动让位）的最后一个手势 cue。自然结束后仍保留，保证同一 cue
     * 在剩余播放时间里被多帧采样时不会重播；只有主动中断、结束通话或另起通话才清空。
     */
    private static String lastConsumedGestureCue;
    private static long gestureStartNanos;
    private static long gesturePendingDeadlineNanos;
    private static long gestureStartCount;
    private static boolean gestureAwaitingQuiet;
    private static boolean yawnMouthAppliedThisFrame;
    private static YawnMouthReceipt yawnVideoMouthReceipt;

    public record YawnMouthReceipt(String bone, boolean hidden, boolean cubesHidden,
                                   float scaleX, float scaleY, float scaleZ,
                                   String cueId, long elapsedMillis) {}

    public static YawnMouthReceipt yawnVideoMouthReceipt() {
        return yawnVideoMouthReceipt;
    }
    private static GestureFrame frameGesture;
    private static String frameMaidId;

    private MaidCallExpression() {}

    public static void applyGecko(EntityMaid maid, AnimatedGeoModel model) {
        if (model == null || MaidVideoCamera.isProbing(maid) || com.huhutalk.client.MaidAvatarManager.isCapturingAvatarOf(maid)) {
            return;
        }
        var photo = SelfieCameraTarget.groupActor(maid);
        if (photo != null) {
            MaidMouthRenderer.applyModelMouth(maid, model, MouthPose.OPEN_SMILE1);
            return;
        }
        // 普通自拍定格既有 Wink，不读取通话 token/cue，也不推进实时手势时间轴。
        if (SelfieCameraTarget.isMaidSnapshot(maid)) {
            applyWink(maid, model, model.bones(), SELFIE_WINK_ELAPSED_NANOS);
            return;
        }
        String callMaidId = VoiceCallClient.maidId();
        if (!VoiceCallClient.isActive() || callMaidId == null) {
            resetGestureState();
            return;
        }
        if (!(maid instanceof StableIdProvider provider)
                || !callMaidId.equals(provider.getStableId())) {
            // 旁边的其它女仆也会进入此渲染钩子，不能清空当前通话女仆的动画。
            return;
        }
        if (gestureMaidId != null && !gestureMaidId.equals(callMaidId)) {
            // 换了通话对象：旧 cue 身份不再有参考价值。
            resetGestureState();
        }
        Map<String, AnimatedGeoBone> bones = model.bones();
        VoiceExpression.Visual token = VoiceCallClient.currentExpression();
        long elapsedNanos = animationElapsed(token, callMaidId);
        GestureFrame gesture = frameGesture;
        if (gesture != null && gesture.active()) {
            if (token == VoiceExpression.Visual.THINKING) {
                addBrows(bones, THINKING_TOKEN_BROW_Z * easeIn(elapsedNanos));
                if (!gesture.visual().usesFreeLeftHand()) applyFreeHand(maid, model, bones, easeIn(elapsedNanos));
            } else if (token != null && !token.isGesture()) {
                applyVisual(maid, model, bones, token, elapsedNanos);
            }
            applyGesture(maid, model, bones, gesture);
            return;
        }
        if (token == null) {
            motionVisual = null;
            motionMaidId = null;
            if (isThinkingCallFor(maid)) {
                applyPhaseThinking(bones);
            }
            return;
        }
        if (token.isGesture()) {
            // 哈欠等待安静间隙时只保持待机，不提前写任何骨骼。
            return;
        }
        applyVisual(maid, model, bones, token, elapsedNanos);
    }

    /** Capture the one-shot cue once before the probe and all geometry passes of this frame. */
    static void sampleFrame(boolean videoActive) {
        yawnMouthAppliedThisFrame = false;
        String maidId = VoiceCallClient.maidId();
        if (!VoiceCallClient.isActive() || maidId == null) {
            resetGestureState();
            return;
        }
        if (gestureMaidId != null && !gestureMaidId.equals(maidId)) {
            resetGestureState();
        }
        frameMaidId = maidId;
        if (VoiceCallClient.hasPlaybackCues()) {
            var current = videoActive ? VoiceCallClient.currentGesturePlayback() : null;
            if (current == null || current.elapsedMillis() * 1_000_000L >= gestureDurationNanos(current.action()) + GESTURE_FADE_NANOS
                    || (current.action().isQuietGesture() && quietWindowBusy(maidId))) {
                if (gestureVisual != null) completeGestureCue();
                frameGesture = null;
            } else {
                if (!current.id().equals(gestureCueId) && !current.id().equals(lastConsumedGestureCue)) {
                    if (gestureVisual != null) completeGestureCue();
                    startGesture(maidId, current.action(), current.id(), System.nanoTime() - current.elapsedMillis() * 1_000_000L);
                    gestureAwaitingQuiet = false;
                }
                frameGesture = current.id().equals(gestureCueId)
                        ? new GestureFrame(current.action(), true, current.elapsedMillis() * 1_000_000L) : null;
            }
        } else {
            frameGesture = advanceGesture(maidId, VoiceCallClient.currentExpression(),
                    VoiceCallClient.currentPlaybackCueId(), videoActive, System.nanoTime());
        }
    }

    private static GestureFrame frameFor(EntityMaid maid) {
        // 自拍快照用固定 Wink 定格，不叠加实时通话动作，避免改变手部前摄位姿。
        if (SelfieCameraTarget.isMaidSnapshot(maid)) {
            return null;
        }
        return maid instanceof StableIdProvider provider && frameMaidId != null
                && frameMaidId.equals(provider.getStableId()) ? frameGesture : null;
    }

    static float handApproach(EntityMaid maid) {
        GestureFrame frame = frameFor(maid);
        if (frame == null || !frame.active() || !com.huhutalk.common.voice.MaidVideoCalibration.usesSharedWineFoxPose(maid.getModelId())) {
            return 0.0F;
        }
        return switch (frame.visual()) {
            case KISS -> kissApproach(frame.elapsedNanos());
            case SQUINT_LEAN -> gestureEnvelope(frame.elapsedNanos(), SQUINT_LEAN_NANOS);
            default -> 0.0F;
        };
    }

    static float shrugAmount(EntityMaid maid) {
        GestureFrame frame = frameFor(maid);
        return frame != null && frame.active() && frame.visual() == VoiceExpression.Visual.SHRUG
                ? gestureEnvelope(frame.elapsedNanos(), SHRUG_NANOS) : 0.0F;
    }

    static boolean isSquintLean(EntityMaid maid) {
        GestureFrame frame = frameFor(maid);
        return frame != null && frame.active() && frame.visual() == VoiceExpression.Visual.SQUINT_LEAN;
    }

    /** Geometry only: the probe must not apply eyes, mouth, or advance the cue. */
    static void applyVideoGeometry(EntityMaid maid, AnimatedGeoModel model) {
        GestureFrame frame = frameFor(maid);
        if (frame == null || !frame.active()) return;
        Map<String, AnimatedGeoBone> bones = model.bones();
        float amount;
        float head;
        float body;
        if (frame.visual() == VoiceExpression.Visual.SQUINT_LEAN) {
            amount = gestureEnvelope(frame.elapsedNanos(), SQUINT_LEAN_NANOS);
            head = SQUINT_LEAN_HEAD_X;
            body = SQUINT_LEAN_BODY_X;
        } else if (frame.visual() == VoiceExpression.Visual.KISS) {
            amount = handApproach(maid);
            head = (float) Math.toRadians(4.0F);
            body = (float) Math.toRadians(-5.0F);
        } else {
            return;
        }
        addRotation(headBone(bones), head * amount, 0.0F, 0.0F);
        if (com.huhutalk.common.voice.MaidVideoCalibration.usesSharedWineFoxPose(maid.getModelId())) {
            AnimatedGeoBone headBone = headBone(bones);
            if (headBone != null) {
                float oldZ = headBone.getPositionZ();
                if (MaidMouthRenderer.restoreAfterRender(() -> headBone.setPositionZ(oldZ))) {
                    headBone.setPositionZ(oldZ - (frame.visual() == VoiceExpression.Visual.SQUINT_LEAN ? 1.8F : 0.5F) * amount);
                }
            }
        }
        addRotation(firstPresent(bones, "UpperBody", "UpBody"), body * amount, 0.0F, 0.0F);
    }

    /**
     * 供验收驱动读取当前实际渲染中的显式手势；不在通话中或没有手势时为 null。
     * 只反映本渲染层的时间轴状态，不改变通话协议或存档。
     */
    public static synchronized String activeGestureWire() {
        return gestureVisual == null || gestureAwaitingQuiet
                ? null : gestureVisual.wireName();
    }

    /** 当前手势已经过的毫秒数；无手势返回 -1。 */
    public static synchronized long activeGestureElapsedMillis() {
        if (gestureVisual == null || gestureAwaitingQuiet) {
            return -1L;
        }
        return Math.max(0L, (System.nanoTime() - gestureStartNanos) / 1_000_000L);
    }

    /** 当前手势是否处于安静间隙等待（仅哈欠会短暂进入）。 */
    public static synchronized boolean gestureAwaitingQuiet() {
        return gestureVisual != null && gestureAwaitingQuiet;
    }

    /** 本帧哈欠是否真的应用了模型嘴型；没有合适嘴叶时为 false。 */
    public static synchronized boolean yawnMouthApplied() {
        return yawnMouthAppliedThisFrame;
    }

    /** 当前手势所属的实际播放 cue；没有活动手势时为 null。 */
    public static synchronized String activeGestureCueId() {
        return gestureVisual == null ? null : gestureCueId;
    }

    /** 最后一个已消费的手势 cue；仅用于验收取证，不参与通话协议。 */
    public static synchronized String lastConsumedGestureCue() {
        return lastConsumedGestureCue;
    }

    /** 手势启动次数；验收用它在同一 cue 内检查是否发生重播。 */
    public static synchronized long gestureStartCount() {
        return gestureStartCount;
    }

    /**
     * 通话结束/挂断/断线/主动打断时由客户端立即调用，不必等待下一帧渲染。
     * 同时清空已消费 cue，让下一次通话可以重新使用相同的 turn/part 编号。
     */
    public static synchronized void resetGestureState() {
        lastConsumedGestureCue = null;
        frameGesture = null;
        frameMaidId = null;
        clearActiveGesture();
    }

    /** 仅在对应音频自然播放完成并由通话状态确认后排入哈欠。 */
    public static void onYawnPlayed(String maidId, String cueId) {
        if (!MaidCallVideoView.isPrivateVideoMaid(maidId)
                || maidId == null || cueId == null || cueId.equals(lastConsumedGestureCue)) {
            return;
        }
        if (gestureVisual != null) {
            if (cueId.equals(gestureCueId)) {
                return;
            }
            completeGestureCue();
        }
        startGesture(maidId, VoiceExpression.Visual.YAWN, cueId, System.nanoTime());
    }

    private static void clearActiveGesture() {
        gestureVisual = null;
        gestureMaidId = null;
        gestureCueId = null;
        gestureStartNanos = 0L;
        gesturePendingDeadlineNanos = 0L;
        gestureAwaitingQuiet = false;
        yawnMouthAppliedThisFrame = false;
        yawnVideoMouthReceipt = null;
    }

    /**
     * 当前手势自然结束或被后续 cue/旧表情取代：记下该 cue 已消费，再清空活动状态。
     * 已消费标记不会随渲染帧消失，因此同一 cue 剩余播放时间不会再次启动同一动作。
     */
    private static void completeGestureCue() {
        if (gestureCueId != null) {
            lastConsumedGestureCue = gestureCueId;
        }
        clearActiveGesture();
    }

    /**
     * 推进一发手势的时间轴。手势 token 只在 SPEAKING 出现，但动作本身可以继续到
     * 片段结束后；同一实际播放 cue 只启动一次，后续 cue 才能独立启动。
     *
     * <p>离开视频页、主动打断、错误回退或结束通话会立即清理活动手势和待播哈欠；
     * 自然播完则保留已消费 cue，允许原动作在有限淡出内收尾但不重播。</p>
     */
    private static GestureFrame advanceGesture(String maidId, VoiceExpression.Visual token,
                                               String cueId, boolean videoPageActive,
                                               long nowNanos) {
        if (!videoPageActive) {
            // 离开视频页：立即停止当前动作和待播哈欠；已消费标记保留，回到同一 cue 不重播。
            if (gestureVisual != null) {
                completeGestureCue();
            }
            return null;
        }
        if (gestureVisual != null && cueId != null && !cueId.equals(gestureCueId)) {
            // 后续 cue 已开始：先收束旧动作，保证连续 cue 不叠加两套骨位。
            completeGestureCue();
        }
        if (gestureVisual == null) {
            if (token == null || !token.isGesture() || token == VoiceExpression.Visual.YAWN || cueId == null
                    || cueId.equals(lastConsumedGestureCue)) {
                return null;
            }
            startGesture(maidId, token, cueId, nowNanos);
        } else if (token != null && !token.isGesture()) {
            // 旧四表情是明确的另一种动作，优先于正在消退的手势。
            completeGestureCue();
            return null;
        }

        if (gestureVisual == null) {
            return null;
        }
        if (gestureAwaitingQuiet) {
            if (nowNanos > gesturePendingDeadlineNanos) {
                completeGestureCue();
                return null;
            }
            if (inputOrSynthesisBusy()) {
                // 录音/识别/合成/新语音开始：待播哈欠让位，且该 cue 不再重排。
                completeGestureCue();
                return null;
            }
            if (MaidLipSyncManager.hasSource(maidId)) {
                // 本 cue 的语音仍在播放，安静间隙尚未出现；不提前动作，也不写任何骨骼。
                return new GestureFrame(gestureVisual, false, 0L);
            }
            gestureAwaitingQuiet = false;
            gestureStartNanos = nowNanos;
        }
        if (gestureVisual.isQuietGesture() && quietWindowBusy(maidId)) {
            // 真实语音开始：中止哈欠，嘴部立即交还原口型仲裁。
            completeGestureCue();
            return null;
        }
        long elapsed = Math.max(0L, nowNanos - gestureStartNanos);
        long duration = gestureDurationNanos(gestureVisual);
        if (elapsed >= duration + GESTURE_FADE_NANOS) {
            completeGestureCue();
            return null;
        }
        return new GestureFrame(gestureVisual, true, elapsed);
    }

    /** 识别、合成或新语音开始都会结束待播哈欠；播放源本身另由呼吸式检查处理。 */
    private static boolean inputOrSynthesisBusy() {
        return switch (VoiceCallClient.substatus()) {
            case RECOGNIZING, THINKING, SYNTHESIZING -> true;
            default -> false;
        };
    }

    private static boolean quietWindowBusy(String maidId) {
        return inputOrSynthesisBusy() || MaidLipSyncManager.hasSource(maidId);
    }

    private static void startGesture(String maidId, VoiceExpression.Visual visual, String cueId,
                                     long nowNanos) {
        gestureVisual = visual;
        gestureMaidId = maidId;
        gestureCueId = cueId;
        gestureStartCount++;
        gestureStartNanos = nowNanos;
        gestureAwaitingQuiet = visual.isQuietGesture();
        gesturePendingDeadlineNanos = nowNanos + YAWN_PENDING_NANOS;
        yawnMouthAppliedThisFrame = false;
    }

    private static long gestureDurationNanos(VoiceExpression.Visual visual) {
        return switch (visual) {
            case NOD, SHAKE -> HEAD_GESTURE_NANOS;
            case WAVE -> WAVE_NANOS;
            case SHRUG -> SHRUG_NANOS;
            case POINT -> POINT_NANOS;
            case YAWN -> YAWN_NANOS;
            case SQUINT_LEAN -> SQUINT_LEAN_NANOS;
            case WINK -> WINK_NANOS;
            case KISS -> KISS_NANOS;
            default -> 0L;
        };
    }

    private static void applyGesture(EntityMaid maid, AnimatedGeoModel model,
                                     Map<String, AnimatedGeoBone> bones, GestureFrame gesture) {
        long elapsed = gesture.elapsedNanos();
        switch (gesture.visual()) {
            case NOD -> applyNod(bones, elapsed);
            case SHAKE -> applyShake(bones, elapsed);
            case WAVE -> applyWave(maid, model, bones, elapsed);
            case SHRUG -> applyShrug(maid, model, bones, elapsed);
            case POINT -> applyPoint(maid, model, bones, elapsed);
            case YAWN -> applyYawn(maid, model, bones, elapsed);
            case SQUINT_LEAN -> applySquintLean(maid, bones, elapsed);
            case WINK -> applyWink(maid, model, bones, elapsed);
            case KISS -> applyKiss(maid, bones, elapsed);
            default -> {
                // 旧表情不经过手势时间轴。
            }
        }
    }

    /** 点头：头部 X 轴俯仰，两次清晰下点。 */
    private static void applyNod(Map<String, AnimatedGeoBone> bones, long elapsed) {
        AnimatedGeoBone head = headBone(bones);
        if (head == null) {
            return;
        }
        float envelope = gestureEnvelope(elapsed, HEAD_GESTURE_NANOS);
        if (envelope <= 0.0F) {
            return;
        }
        double phase = (double) (elapsed % HEAD_SWING_PERIOD_NANOS)
                / (double) HEAD_SWING_PERIOD_NANOS;
        float swing = (float) Math.sin(phase * Math.PI * 2.0D);
        addRotation(head, swing * NOD_PITCH * envelope, 0.0F, 0.0F);
    }

    /** 摇头：头部 Y 轴偏航，和点头使用不同轴，画面可区分。 */
    private static void applyShake(Map<String, AnimatedGeoBone> bones, long elapsed) {
        AnimatedGeoBone head = headBone(bones);
        if (head == null) {
            return;
        }
        float envelope = gestureEnvelope(elapsed, HEAD_GESTURE_NANOS);
        if (envelope <= 0.0F) {
            return;
        }
        double phase = (double) (elapsed % HEAD_SWING_PERIOD_NANOS)
                / (double) HEAD_SWING_PERIOD_NANOS;
        float swing = (float) Math.sin(phase * Math.PI * 2.0D);
        addRotation(head, 0.0F, swing * SHAKE_YAW * envelope, 0.0F);
    }

    /** 挥手：只使用空闲左手；副手占用时回退轻点头并保留装备。 */
    private static void applyWave(EntityMaid maid, AnimatedGeoModel model,
                                  Map<String, AnimatedGeoBone> bones, long elapsed) {
        float envelope = gestureEnvelope(elapsed, WAVE_NANOS);
        if (envelope <= 0.0F) {
            return;
        }
        if (!freeHandAvailable(maid, model)) {
            applyLightNod(bones, envelope);
            return;
        }
        AnimatedGeoBone arm = bones.get("LeftArm");
        AnimatedGeoBone foreArm = bones.get("LeftForeArm");
        if (arm == null || foreArm == null) {
            applyLightNod(bones, envelope);
            return;
        }
        double phase = (double) (elapsed % WAVE_SWING_PERIOD_NANOS)
                / (double) WAVE_SWING_PERIOD_NANOS;
        float swing = (float) Math.sin(phase * Math.PI * 2.0D);
        boolean wineFox = "geckolib:winefox".equals(maid.getModelId());
        blendRotation(arm, wineFox ? (float) Math.toRadians(92.6) : WAVE_ARM_X,
                wineFox ? (float) Math.toRadians(58) : WAVE_ARM_Y,
                wineFox ? (float) Math.toRadians(0.3) : WAVE_ARM_Z, envelope);
        blendRotation(foreArm, wineFox ? (float) Math.toRadians(118.4) : WAVE_FOREARM_X,
                wineFox ? 0.0F : swing * WAVE_SWING, 0.0F, envelope);
        blendRotation(bones.get("LeftHand"), 0.0F, swing * WAVE_SWING * 0.5F,
                swing * WAVE_SWING, envelope);
    }

    /** 摊手：左手向外抬起，掌心向上；副手占用时整段让位。 */
    private static void applyShrug(EntityMaid maid, AnimatedGeoModel model,
                                   Map<String, AnimatedGeoBone> bones, long elapsed) {
        float envelope = gestureEnvelope(elapsed, SHRUG_NANOS);
        if (envelope <= 0.0F || !freeHandAvailable(maid, model)) {
            return;
        }
        AnimatedGeoBone arm = bones.get("LeftArm");
        AnimatedGeoBone foreArm = bones.get("LeftForeArm");
        if (arm == null || foreArm == null) {
            return;
        }
        boolean wineFox = "geckolib:winefox".equals(maid.getModelId());
        blendRotation(arm, wineFox ? (float) Math.toRadians(73.5) : SHRUG_ARM_X,
                wineFox ? (float) Math.toRadians(61.7) : 0.0F,
                wineFox ? (float) Math.toRadians(9.1) : SHRUG_ARM_Z, envelope);
        blendRotation(foreArm, wineFox ? (float) Math.toRadians(137.7) : SHRUG_FOREARM_X,
                wineFox ? 0.0F : SHRUG_FOREARM_Y, 0.0F, envelope);
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, 0.0F, 0.0F, SHRUG_HEAD_Z * envelope);
        }
    }

    /** 指方向：左臂向前侧伸直并短暂保持；只是示意，不声明锁定任何目标。 */
    private static void applyPoint(EntityMaid maid, AnimatedGeoModel model,
                                   Map<String, AnimatedGeoBone> bones, long elapsed) {
        float envelope = gestureEnvelope(elapsed, POINT_NANOS);
        if (envelope <= 0.0F || !freeHandAvailable(maid, model)) {
            return;
        }
        AnimatedGeoBone arm = bones.get("LeftArm");
        AnimatedGeoBone foreArm = bones.get("LeftForeArm");
        if (arm == null || foreArm == null) {
            return;
        }
        blendRotation(arm, POINT_ARM_X, POINT_ARM_Y, POINT_ARM_Z, envelope);
        blendRotation(foreArm, POINT_FOREARM_X, 0.0F, 0.0F, envelope);
        blendRotation(bones.get("LeftHand"), 0.0F, 0.0F, POINT_HAND_Z, envelope);
    }

    /**
     * 哈欠：先眯眼，再抬头，最后自然回落。只有嘴型仲裁确认没有口型播放源时才应用
     * 模型实际嘴叶；缺合适嘴叶时只保留眼/头部分，不写口部骨骼。
     */
    private static void applyYawn(EntityMaid maid, AnimatedGeoModel model,
                                  Map<String, AnimatedGeoBone> bones, long elapsed) {
        float envelope = gestureEnvelope(elapsed, YAWN_NANOS);
        if (envelope <= 0.0F) {
            return;
        }
        float squintAmount = yawnSquintAmount(elapsed);
        if (squintAmount > 0.0F) {
            squint(maid, bones, YAWN_EYELID_SCALE_Y, squintAmount);
            addBrows(bones, YAWN_BROW_Z * squintAmount);
        }
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            float pitch = yawnHeadPitch(elapsed);
            addRotation(head, pitch * envelope, 0.0F, 0.0F);
        }
        // 嘴型只在真实安静窗口内、且模型确实有登记嘴叶时应用。
        if (yawnMouthPhase(elapsed) && !MaidLipSyncManager.hasSource(gestureMaidId)) {
            boolean applied = MaidMouthRenderer.applyModelMouth(
                    maid, model, MouthPose.WIDE_SURPRISE);
            yawnMouthAppliedThisFrame |= applied;
            if (applied && SelfieCameraTarget.usesCallSubject(maid)) {
                var selection = MouthPoseSelector.selectForModel(bones, MouthPose.WIDE_SURPRISE,
                        maid.getModelId());
                if (selection != null) {
                    AnimatedGeoBone target = selection.target().bone();
                    yawnVideoMouthReceipt = new YawnMouthReceipt(selection.target().boneName(),
                            target.isHidden(), target.cubesAreHidden(), target.getScaleX(),
                            target.getScaleY(), target.getScaleZ(), gestureCueId,
                            elapsed / 1_000_000L);
                }
            }
        }
    }

    /** 眯眼凑近：压窄眼睑、眉骨内侧下压并有 5° 的有限前倾，不写口部。 */
    private static void applySquintLean(EntityMaid maid, Map<String, AnimatedGeoBone> bones, long elapsed) {
        float envelope = gestureEnvelope(elapsed, SQUINT_LEAN_NANOS);
        if (envelope <= 0.0F) {
            return;
        }
        boolean squinted = squint(maid, bones, SQUINT_LEAN_EYELID_SCALE_Y, envelope);
        if (!squinted) {
            addBrows(bones, SQUINT_LEAN_BROW_Z * envelope);
        }
    }

    /** 右眼子树局部闭合，标志帧短暂选择模型笑嘴。 */
    private static void applyWink(EntityMaid maid, AnimatedGeoModel model,
                                  Map<String, AnimatedGeoBone> bones, long elapsed) {
        float envelope = gestureEnvelope(elapsed, WINK_NANOS);
        if (envelope <= 0.0F) {
            return;
        }
        closeEye(maid, bones, "Right", envelope);
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, 0.0F, (float) Math.toRadians(-3.0F) * envelope,
                    (float) Math.toRadians(-12.0F) * envelope);
        }
        if (freeHandAvailable(maid, model)) {
            blendRotation(bones.get("LeftArm"), WAVE_ARM_X, WAVE_ARM_Y, WAVE_ARM_Z, envelope);
            blendRotation(bones.get("LeftForeArm"), WAVE_FOREARM_X, 0.0F, 0.0F, envelope);
        }
        if (!MaidLipSyncManager.hasSource(gestureMaidId) && elapsed >= WINK_SMILE_START_NANOS && elapsed <= WINK_SMILE_END_NANOS) {
            MaidMouthRenderer.applyModelMouth(maid, model, MouthPose.OPEN_SMILE1);
        }
    }

    private static void closeEye(EntityMaid maid, Map<String, AnimatedGeoBone> bones, String side, float amount) {
        scaleY(bones.get(side + "Eyelid"), 1.0F - 0.95F * amount);
        moveLash(maid, bones, side, amount);
    }

    // Original local curve: descendants follow the lid, with a small independent iris/highlight contraction.
    private static void kissEye(EntityMaid maid, Map<String, AnimatedGeoBone> bones, String side, float amount) {
        closeEye(maid, bones, side, amount);
        scaleY(bones.get(side + "EyelidBase"), 1.0F - 0.10F * amount);
        scaleY(bones.get(side + "EyePublic"), 1.0F - 0.12F * amount);
        scaleY(bones.get(side + "EyeDot"), 1.0F - 0.15F * amount);
    }

    private static float kissApproach(long elapsed) {
        float ms = elapsed / 1_000_000.0F;
        return smooth01((ms - 250.0F) / 350.0F) * (1.0F - smooth01((ms - 800.0F) / 450.0F));
    }

    private static void applyKiss(EntityMaid maid, Map<String, AnimatedGeoBone> bones, long elapsed) {
        float ms = elapsed / 1_000_000.0F;
        float closed = smooth01(ms / 200.0F) * (1.0F - smooth01((ms - 1150.0F) / 180.0F));
        float blink = smooth01((ms - 1450.0F) / 100.0F) * (1.0F - smooth01((ms - 1580.0F) / 140.0F));
        float eye = Math.max(closed, blink);
        kissEye(maid, bones, "Right", eye);
        kissEye(maid, bones, "Left", eye);
    }

    private static void applyLightNod(Map<String, AnimatedGeoBone> bones, float envelope) {
        AnimatedGeoBone head = headBone(bones);
        if (head != null) {
            addRotation(head, (float) Math.toRadians(8.0F) * envelope, 0.0F, 0.0F);
        }
    }

    private static float yawnSquintAmount(long elapsed) {
        double phase = (double) elapsed / (double) YAWN_NANOS;
        if (phase < 0.12D) {
            return (float) (phase / 0.12D);
        }
        if (phase < 0.72D) {
            return 1.0F;
        }
        if (phase < 0.92D) {
            return (float) ((0.92D - phase) / 0.20D);
        }
        return 0.0F;
    }

    private static float yawnHeadPitch(long elapsed) {
        double phase = (double) elapsed / (double) YAWN_NANOS;
        if (phase < 0.18D) {
            return 0.0F;
        }
        if (phase < 0.42D) {
            return YAWN_HEAD_UP * (float) ((phase - 0.18D) / 0.24D);
        }
        if (phase < 0.58D) {
            return YAWN_HEAD_UP;
        }
        if (phase < 0.82D) {
            return YAWN_HEAD_UP * (float) ((0.82D - phase) / 0.24D);
        }
        return YAWN_HEAD_DOWN * (float) ((phase - 0.82D) / 0.18D);
    }

    private static boolean yawnMouthPhase(long elapsed) {
        double phase = (double) elapsed / (double) YAWN_NANOS;
        return phase >= 0.20D && phase <= 0.70D;
    }

    /** 动作包络：短进入、平台、短淡出；超过总时长后为 0。 */
    private static float gestureEnvelope(long elapsed, long duration) {
        if (elapsed < 0L || elapsed >= duration + GESTURE_FADE_NANOS) {
            return 0.0F;
        }
        float enter = smooth01((float) elapsed / (float) GESTURE_EASE_NANOS);
        long remaining = duration + GESTURE_FADE_NANOS - elapsed;
        float exit = smooth01((float) remaining / (float) GESTURE_FADE_NANOS);
        return Math.min(enter, Math.min(1.0F, exit));
    }

    private static float smooth01(float value) {
        float clamped = Math.max(0.0F, Math.min(1.0F, value));
        return clamped * clamped * (3.0F - 2.0F * clamped);
    }

    private static void applyVisual(EntityMaid maid, AnimatedGeoModel model,
                                    Map<String, AnimatedGeoBone> bones,
                                    VoiceExpression.Visual visual, long elapsedNanos) {
        float ease = easeIn(elapsedNanos);
        switch (visual) {
            case CURIOUS -> applyCurious(bones, ease);
            case LOOK_AROUND -> applyLookAround(bones, elapsedNanos);
            case SMILE2 -> applySmile(maid, bones, ease);
            case THINKING -> applyThinkingToken(maid, model, bones, ease);
            default -> {
                // 手势走独立时间轴，不会到达这里。
            }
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
    private static void applySmile(EntityMaid maid, Map<String, AnimatedGeoBone> bones, float ease) {
        if (ease <= 0.0F) {
            return;
        }
        boolean squinted = squint(maid, bones, SMILE_EYELID_SCALE_Y, ease);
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
        return PhoneInHandLayer.isUsingPhone(maid);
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
    private static boolean squint(EntityMaid maid, Map<String, AnimatedGeoBone> bones, float factor, float ease) {
        float appliedFactor = 1.0F + (factor - 1.0F) * ease;
        boolean applied = scaleY(bones.get("RightEyelid"), appliedFactor);
        applied |= scaleY(bones.get("LeftEyelid"), appliedFactor);
        if (applied) {
            moveLash(maid, bones, "Right", 1.0F - appliedFactor);
            moveLash(maid, bones, "Left", 1.0F - appliedFactor);
            return true;
        }
        if (scaleY(bones.get("Eyelid"), appliedFactor)) {
            return true;
        }
        applied = scaleY(bones.get("RightEyesBase"), appliedFactor);
        applied |= scaleY(bones.get("LeftEyesBase"), appliedFactor);
        return applied;
    }

    private static void moveLash(EntityMaid maid, Map<String, AnimatedGeoBone> bones,
                                 String side, float amount) {
        if (!"geckolib:winefox".equals(maid.getModelId()) || amount <= 0.0F) return;
        AnimatedGeoBone lash = bones.get(side + "Eyebrow");
        if (lash == null) return;
        float oldY = lash.getPositionY();
        float targetY = Math.min(oldY, -1.4F * amount);
        if (targetY != oldY && MaidMouthRenderer.restoreAfterRender(() -> lash.setPositionY(oldY))) {
            lash.setPositionY(targetY);
        }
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

    private record GestureFrame(VoiceExpression.Visual visual, boolean active, long elapsedNanos) {
    }
}
