package com.huhutalk.client.voice;

import com.github.tartaricacid.simplebedrockmodel.client.bedrock.model.BedrockPart;
import com.github.tartaricacid.touhoulittlemaid.client.model.bedrock.BedrockModel;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.LipSyncController.MouthPose;
import com.huhutalk.common.voice.MouthPoseSelector;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 把当前真实播放口型应用到女仆 Bedrock/Gecko 模型。
 *
 * <p>渲染入口用 {@link #openScope()} 建立线程本地的短生命周期 Frame；口型在基础动画
 * 计算后、实际绘制前应用，绘制结束由 scope 的 finally 逆序恢复所有被修改骨骼的原始
 * 可见状态。Frame 按线程隔离并支持嵌套，因此共享模型的其他女仆、自拍/嵌套渲染不会
 * 继承上一只女仆的嘴型。这里不写模型文件，也不改 eyes/arms/controller。</p>
 */
public final class MaidMouthRenderer {

    private static final ThreadLocal<Deque<MouthPoseSelector.Frame>> FRAMES =
            ThreadLocal.withInitial(ArrayDeque::new);

    private MaidMouthRenderer() {
    }

    /** 在完整 render 外层创建恢复 scope；必须 try/finally 或 try-with-resources 关闭。 */
    public static Scope openScope() {
        MouthPoseSelector.Frame frame = new MouthPoseSelector.Frame();
        FRAMES.get().push(frame);
        return new Scope(frame);
    }

    /**
     * Gecko 路径在 {@code setCustomAnimations} 之后取实际 currentModel 调用。只切换嘴型
     * 叶骨骼自身的 cubes 可见性，保留 hidden/childBones 状态。
     */
    public static void applyGecko(EntityMaid maid, AnimatedGeoModel model) {
        MouthPoseSelector.Frame frame = currentFrame();
        if (frame == null || maid == null || model == null) {
            return;
        }
        Optional<MouthPose> pose = poseFor(maid);
        if (pose.isEmpty()) {
            return;
        }
        Map<String, MouthPoseSelector.BoneVisibility> bones = new HashMap<>();
        for (Map.Entry<String, AnimatedGeoBone> entry : model.bones().entrySet()) {
            if (MouthPoseSelector.isMouthBone(entry.getKey())) {
                bones.put(entry.getKey(), new GeckoBone(entry.getValue()));
            }
        }
        frame.applyCubes(bones, pose.get());
    }

    /**
     * Bedrock 路径在 {@code setupAnim} 末尾对实际 {@code this} 模型调用。只改 alias 命中的
     * BedrockPart.visible；若模型已在前置步骤更换，这里仍使用当前实际模型的 modelMap。
     */
    public static void applyBedrock(EntityMaid maid, BedrockModel<?> model) {
        MouthPoseSelector.Frame frame = currentFrame();
        if (frame == null || maid == null || model == null) {
            return;
        }
        Optional<MouthPose> pose = poseFor(maid);
        if (pose.isEmpty()) {
            return;
        }
        Map<String, MouthPoseSelector.BoneVisibility> bones = new HashMap<>();
        for (Map.Entry<String, BedrockPart> entry : model.getModelMap().entrySet()) {
            if (MouthPoseSelector.isMouthBone(entry.getKey())) {
                bones.put(entry.getKey(), new BedrockBone(entry.getValue()));
            }
        }
        frame.applyVisible(bones, pose.get());
    }

    private static Optional<MouthPose> poseFor(EntityMaid maid) {
        if (!(maid instanceof StableIdProvider provider)) {
            return Optional.empty();
        }
        String stableId = provider.getStableId();
        if (stableId == null || stableId.isBlank()) {
            return Optional.empty();
        }
        return MaidLipSyncManager.poseIfPresent(stableId);
    }

    private static MouthPoseSelector.Frame currentFrame() {
        return FRAMES.get().peek();
    }

    /** 渲染入口持有的恢复句柄。 */
    public static final class Scope implements AutoCloseable {
        private final MouthPoseSelector.Frame frame;
        private boolean closed;

        private Scope(MouthPoseSelector.Frame frame) {
            this.frame = frame;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Deque<MouthPoseSelector.Frame> frames = FRAMES.get();
            try {
                frame.close();
            } finally {
                frames.remove(frame);
                if (frames.isEmpty()) {
                    FRAMES.remove();
                }
            }
        }
    }

    private record GeckoBone(AnimatedGeoBone bone)
            implements MouthPoseSelector.BoneVisibility {
        @Override
        public boolean isVisible() {
            return !bone.isHidden();
        }

        @Override
        public boolean isCubesHidden() {
            return bone.cubesAreHidden();
        }

        @Override
        public boolean childBonesHidden() {
            return bone.childBonesAreHiddenToo();
        }

        @Override
        public void setHidden(boolean hidden, boolean childBonesHidden) {
            bone.setHidden(hidden, childBonesHidden);
        }

        @Override
        public void setCubesHidden(boolean hidden) {
            bone.setCubesHidden(hidden);
        }
    }

    private record BedrockBone(BedrockPart bone)
            implements MouthPoseSelector.BoneVisibility {
        @Override
        public boolean isVisible() {
            return bone.visible;
        }

        @Override
        public boolean isCubesHidden() {
            return !bone.visible;
        }

        @Override
        public boolean childBonesHidden() {
            return false;
        }

        @Override
        public void setHidden(boolean hidden, boolean childBonesHidden) {
            bone.visible = !hidden;
        }

        @Override
        public void setCubesHidden(boolean hidden) {
            bone.visible = !hidden;
        }
    }
}
