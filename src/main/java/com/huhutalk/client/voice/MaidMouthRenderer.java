package com.huhutalk.client.voice;

import com.github.tartaricacid.simplebedrockmodel.client.bedrock.model.BedrockPart;
import com.github.tartaricacid.touhoulittlemaid.client.model.bedrock.BedrockModel;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.core.snapshot.BoneSnapshot;
import com.huhutalk.client.render.MaidVideoCamera;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.LipSyncController.MouthPose;
import com.huhutalk.common.voice.MouthPoseSelector;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/**
 * 把当前真实播放口型应用到女仆 Bedrock/Gecko 模型。
 *
 * <p>渲染入口用 {@link #openScope()} 建立线程本地的短生命周期 Frame；口型在基础动画
 * 计算后、实际绘制前应用，绘制结束由 scope 的 finally 逆序恢复所有被修改骨骼的原始
 * 可见状态。Frame 按线程隔离并支持嵌套，因此共享模型的其他女仆、自拍/嵌套渲染不会
 * 继承上一只女仆的嘴型。这里不写模型文件，也不改 eyes/arms/controller。</p>
 */
public final class MaidMouthRenderer {

    private static final ThreadLocal<Deque<Scope>> FRAMES =
            ThreadLocal.withInitial(ArrayDeque::new);

    // The base Gecko model has a fixed bone table. Reloaded model instances get fresh indices.
    private static final ThreadLocal<Map<AnimatedGeoModel, Map<String, MouthIndex>>> MOUTH_INDICES =
            ThreadLocal.withInitial(WeakHashMap::new);

    /** 视频 pass 中按模型调整嘴叶本地 Z，避免部分几何仍埋在脸部。 */
    private static final String WINE_FOX = "geckolib:winefox";
    private static final String WINE_FOX_SAINT = "geckolib:winefox_saint";
    private static final String WINE_FOX_MINI = "geckolib:winefox_mini";
    private static final String WINE_FOX_MATURED = "geckolib:winefox_matured";
    /** 小小酒狐嘴叶在视频 pass 中抬高的模型单位，避免袖口遮挡。 */
    private static final float MINI_MOUTH_Y_OFFSET = 0.35F;

    private MaidMouthRenderer() {
    }

    public static <T extends Entity> void renderScoped(EntityRenderer<T> renderer, T entity,
            float yaw, float tick, PoseStack stack, MultiBufferSource buffers, int light) {
        if (entity instanceof EntityMaid) {
            try (var scope = openScope()) {
                renderer.render(entity, yaw, tick, stack, buffers, light);
            }
        } else {
            renderer.render(entity, yaw, tick, stack, buffers, light);
        }
    }

    /** 在完整 render 外层创建恢复 scope；必须 try/finally 或 try-with-resources 关闭。 */
    public static Scope openScope() {
        Scope scope = new Scope();
        FRAMES.get().push(scope);
        return scope;
    }

    /** Registers a temporary model change in the current entity render scope. */
    public static boolean restoreAfterRender(Runnable restore) {
        Scope scope = FRAMES.get().peek();
        if (scope == null) {
            return false;
        }
        scope.restores.push(restore);
        return true;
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
        boolean camera = SelfieCameraTarget.usesCallSubject(maid);
        String modelId = camera ? maid.getModelId() : null;
        if (MaidVideoCamera.isProbing(maid) && mouthIndex(maid.getModelId(), model).independentProbe()) return;
        MouthIndex index = mouthIndex(modelId, model);
        if (camera && pose.get() == MouthPose.OPEN_SMILE1_INVERTED && WINE_FOX.equals(modelId)
                && index.smile() != null) {
            AnimatedGeoBone bone = index.smile();
            float rotation = bone.getRotationZ();
            float y = bone.getPositionY();
            if (restoreAfterRender(() -> { bone.setRotationZ(rotation); bone.setPositionY(y); })) {
                bone.setRotationZ(rotation + (float) Math.PI);
                // Geometry Y is opposite the Gecko position Y axis.
                bone.setPositionY(y - 0.075F);
            }
        }
        var bones = index.prepare(camera ? modelId : null);
        var selection = MouthPoseSelector.selectForModel(bones, pose.get(), modelId);
        if (pose.get() != MouthPose.REST_CHILL || selection != null && selection.pose() == MouthPose.REST_CHILL) {
            frame.applyCubesForModel(bones, pose.get(), modelId);
        }
    }

    /**
     * 显式动作的嘴型入口：只在同一 render scope 内使用。哈欠调用方须确认没有
     * 口型播放源；wink 仅在短标志帧选择笑嘴。模型没有登记任何可识别嘴叶时返回 false，调用方据此保守回退，
     * 不写口部骨骼，也不退到通用别名。
     */
    public static boolean applyModelMouth(EntityMaid maid, AnimatedGeoModel model,
                                          MouthPose desired) {
        MouthPoseSelector.Frame frame = currentFrame();
        if (frame == null || maid == null || model == null || desired == null) {
            return false;
        }
        String modelId = maid.getModelId();
        var bones = mouthIndex(modelId, model).prepare(SelfieCameraTarget.usesCallSubject(maid) ? modelId : null);
        if (MouthPoseSelector.selectForModel(bones, desired, modelId) == null) {
            return false;
        }
        frame.applyCubesForModel(bones, desired, modelId);
        return true;
    }

    private record MouthIndex(Map<String, GeckoBone> bones, AnimatedGeoBone smile, boolean independentProbe) {
        Map<String, GeckoBone> prepare(String videoModel) {
            if (videoModel != null) {
                bones.forEach((name, bone) -> applyMouthDepth(videoModel, name, bone.bone()));
            }
            return bones;
        }
    }

    private static MouthIndex mouthIndex(String modelId, AnimatedGeoModel model) {
        if (model.getClass() != AnimatedGeoModel.class) return buildMouthIndex(modelId, model);
        return MOUTH_INDICES.get().computeIfAbsent(model, ignored -> new HashMap<>())
                .computeIfAbsent(modelId, id -> buildMouthIndex(id, model));
    }

    private static MouthIndex buildMouthIndex(String modelId, AnimatedGeoModel model) {
        Map<String, GeckoBone> bones = new HashMap<>();
        AnimatedGeoBone smile = null;
        boolean independent = WINE_FOX.equals(modelId) && model.getClass() == AnimatedGeoModel.class
                && !model.headBones().isEmpty() && !model.rightHandBones().isEmpty();
        for (var entry : model.bones().entrySet()) {
            String name = entry.getKey();
            AnimatedGeoBone bone = entry.getValue();
            boolean isSmile = "xiao".equalsIgnoreCase(name);
            if (isSmile && smile == null) smile = bone;
            boolean isMouth = MouthPoseSelector.isMouthBone(name) || MouthPoseSelector.isModelMouthBone(modelId, name);
            if (isMouth) bones.put(name, new GeckoBone(bone));
            if (independent && (isMouth || isSmile)
                    && (model.headBones().contains(bone) || model.rightHandBones().contains(bone))) {
                independent = false;
            }
        }
        return new MouthIndex(bones, smile, independent);
    }

    /**
     * 只在三模型视频 pass 中按嘴叶名临时调整本地 Y/Z；返回 null 的叶保持原位置。
     * RenderUtils 把 positionZ 正向加到网格，负值把几何送到模型脸前；小小酒狐另加
     * 固定 Y 抬高，同一 restore 一起恢复。
     */
    private static void applyMouthDepth(String modelId, String boneName, AnimatedGeoBone bone) {
        if (modelId == null || boneName == null || bone == null) {
            return;
        }
        String id = modelId.trim();
        String boneKey = boneName.trim().toLowerCase(Locale.ROOT);
        Float depth = mouthDepth(id, boneKey);
        if (depth == null) {
            return;
        }
        float yOffset = mouthYOffset(id, boneKey);
        float previousZ = bone.getPositionZ();
        float previousY = bone.getPositionY();
        if (previousZ == depth && yOffset == 0.0F) {
            return;
        }
        float targetY = previousY + yOffset;
        if (restoreAfterRender(() -> {
            bone.setPositionZ(previousZ);
            bone.setPositionY(previousY);
        })) {
            bone.setPositionZ(depth);
            if (yOffset != 0.0F) {
                bone.setPositionY(targetY);
            }
        }
    }

    private static Float mouthDepth(String modelId, String boneName) {
        if (WINE_FOX_MINI.equals(modelId)) {
            return switch (boneName) {
                case "w", "daov", "ww" -> -1.16F;
                case "v" -> -0.16F;
                default -> null;
            };
        }
        if (WINE_FOX_MATURED.equals(modelId)) {
            return switch (boneName) {
                case "xiao" -> -1.86F;
                case "weixiao", "jingya" -> -0.9F;
                default -> null;
            };
        }
        if (WINE_FOX.equals(modelId)) {
            return switch (boneName) {
                case "weixiao", "xiao", "jingya" -> -1.0F;
                default -> null;
            };
        }
        if (WINE_FOX_SAINT.equals(modelId)) {
            return switch (boneName) {
                case "weixiao", "xiao", "jingya" -> -0.95F;
                default -> null;
            };
        }
        return null;
    }

    /** 只有小小酒狐的候选嘴叶需要抬高；其他模型维持原 Y。 */
    private static float mouthYOffset(String modelId, String boneName) {
        if (!WINE_FOX_MINI.equals(modelId)) {
            return 0.0F;
        }
        return switch (boneName) {
            case "w", "v", "daov", "ww" -> MINI_MOUTH_Y_OFFSET;
            default -> 0.0F;
        };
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
        var selection = MouthPoseSelector.select(bones, pose.get());
        if (pose.get() != MouthPose.REST_CHILL || selection != null && selection.pose() == MouthPose.REST_CHILL) {
            frame.applyVisible(bones, pose.get());
        }
    }

    private static Optional<MouthPose> poseFor(EntityMaid maid) {
        if (!(maid instanceof StableIdProvider provider)) {
            return Optional.empty();
        }
        String stableId = provider.getStableId();
        if (stableId == null || stableId.isBlank()) {
            return Optional.empty();
        }
        if (SelfieCameraTarget.usesCallSubject(maid)) {
            return Optional.of(MaidLipSyncManager.poseFor(stableId));
        }
        return MaidLipSyncManager.poseIfPresent(stableId);
    }

    private static MouthPoseSelector.Frame currentFrame() {
        Scope scope = FRAMES.get().peek();
        return scope == null ? null : scope.frame;
    }

    /** 渲染入口持有的恢复句柄。 */
    public static final class Scope implements AutoCloseable {
        private final MouthPoseSelector.Frame frame = new MouthPoseSelector.Frame();
        private final Deque<Runnable> restores = new ArrayDeque<>();
        private boolean closed;

        private Scope() {}

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            Deque<Scope> frames = FRAMES.get();
            try {
                try {
                    frame.close();
                } finally {
                    while (!restores.isEmpty()) {
                        restores.pop().run();
                    }
                }
            } finally {
                frames.remove(this);
                if (frames.isEmpty()) {
                    FRAMES.remove();
                }
            }
        }
    }

    private record GeckoBone(AnimatedGeoBone bone)
            implements MouthPoseSelector.ScalableBone {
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

        @Override
        public AutoCloseable resetScaleToInitial() {
            float x = bone.getScaleX();
            float y = bone.getScaleY();
            float z = bone.getScaleZ();
            BoneSnapshot initial = bone.getInitialSnapshot();
            bone.setScaleX(initial.scaleValueX);
            bone.setScaleY(initial.scaleValueY);
            bone.setScaleZ(initial.scaleValueZ);
            return () -> {
                bone.setScaleX(x);
                bone.setScaleY(y);
                bone.setScaleZ(z);
            };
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
