package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.VoiceCallClientState;

import java.util.Map;

/**
 * 发起端女仆通话的轻量阶段表情。
 *
 * <p>只读 {@link VoiceCallClient} 已有的 ACTIVE/THINKING 与 stableId，不解析台词、不改协议。
 * 思考阶段在基础动画之后给一根头部骨骼（优先 {@code Head}，缺失时退到 {@code MHead}/
 * {@code AllHead}）叠加小幅旋转；模型没有头骨时再保守退到已登记的双眉。不写口腔骨骼、
 * 嘴型、可见性或时间轴，因此原口型在播放期间仍优先。</p>
 *
 * <p>叠加值只在当前实体 render scope 内有效，并由 {@link MaidMouthRenderer#restoreAfterRender}
 * 在绘制结束后恢复原旋转，不在渲染之间累积。探针帧保持原姿势，避免表情影响挂点/相机读取；
 * 合成、说话、挂断、超时、断线与改拨阶段不满足条件，骨骼自然回到基础姿势。</p>
 */
public final class MaidCallExpression {
    /** 思考时轻微低头侧倾；单位弧度，约 3°/5°。 */
    private static final float THINKING_HEAD_X = (float) Math.toRadians(-3.0F);
    private static final float THINKING_HEAD_Z = (float) Math.toRadians(5.0F);
    /** 无头骨时双眉对称内收的保守幅度。 */
    private static final float THINKING_BROW_Z = (float) Math.toRadians(4.0F);

    private MaidCallExpression() {}

    public static void applyGecko(EntityMaid maid, AnimatedGeoModel model) {
        if (!isThinkingCallFor(maid) || model == null || MaidVideoCamera.isProbeSubject(maid)) {
            return;
        }
        Map<String, AnimatedGeoBone> bones = model.bones();
        AnimatedGeoBone head = firstPresent(bones, "Head", "MHead", "AllHead");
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

    private static AnimatedGeoBone firstPresent(Map<String, AnimatedGeoBone> bones, String... names) {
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
}
