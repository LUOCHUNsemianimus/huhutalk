package com.huhutalk.common.voice;

import com.huhutalk.common.voice.LipSyncController.MouthPose;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 女仆嘴型骨骼的纯 Java 选择/回退/恢复工具。
 *
 * <p>只识别明确的嘴型叶骨骼别名，绝不把通用 {@code Mouth} 容器当成可隐藏对象：
 * <ul>
 *   <li>REST_CHILL: {@code chill}, {@code Mouth_chill}</li>
 *   <li>SOFT_SMILE2: {@code smile2}, {@code Mouth_smile2}</li>
 *   <li>OPEN_SMILE1: {@code smile1}, {@code Mouth_smile1}, {@code Mouth_smile}</li>
 *   <li>WIDE_SURPRISE: {@code surprise}, {@code Mouth_surprise}</li>
 * </ul>
 * 名称比较不区分大小写。目标口型缺失时按枚举顺序的最近距离回退；完全没有匹配时
 * {@link #select} 返回 null，调用方必须保持模型原样。{@link Frame} 只记录被修改骨骼的
 * 完整可见状态，关闭时逆序恢复，支持同帧嵌套/多实体/共享模型。</p>
 */
public final class MouthPoseSelector {

    private static final String WINE_FOX = "geckolib:winefox";
    private static final String WINE_FOX_SAINT = "geckolib:winefox_saint";
    private static final String WINE_FOX_MINI = "geckolib:winefox_mini";
    private static final String WINE_FOX_MATURED = "geckolib:winefox_matured";

    private static final Map<MouthPose, List<String>> ALIASES;
    private static final Map<String, MouthPose> BY_ALIAS;
    private static final Map<String, ModelMouth> MODEL_MOUTHS;

    static {
        Map<MouthPose, List<String>> aliases = new EnumMap<>(MouthPose.class);
        aliases.put(MouthPose.REST_CHILL, List.of("chill", "mouth_chill"));
        aliases.put(MouthPose.SOFT_SMILE2, List.of("smile2", "mouth_smile2"));
        aliases.put(MouthPose.OPEN_SMILE1,
                List.of("smile1", "mouth_smile1", "mouth_smile"));
        aliases.put(MouthPose.WIDE_SURPRISE, List.of("surprise", "mouth_surprise"));

        Map<MouthPose, List<String>> frozen = new EnumMap<>(MouthPose.class);
        Map<String, MouthPose> lookup = new java.util.HashMap<>();
        for (Map.Entry<MouthPose, List<String>> entry : aliases.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
            for (String alias : entry.getValue()) {
                lookup.put(alias, entry.getKey());
            }
        }
        ALIASES = Collections.unmodifiableMap(frozen);
        BY_ALIAS = Collections.unmodifiableMap(lookup);
        MODEL_MOUTHS = createModelMouths();
    }

    private static Map<String, ModelMouth> createModelMouths() {
        Map<MouthPose, String> fox = new EnumMap<>(MouthPose.class);
        fox.put(MouthPose.REST_CHILL, "weixiao");
        fox.put(MouthPose.SOFT_SMILE2, "weixiao");
        fox.put(MouthPose.OPEN_SMILE1, "xiao");
        fox.put(MouthPose.WIDE_SURPRISE, "jingya");
        Map<MouthPose, String> frozenFox = Collections.unmodifiableMap(fox);

        Map<MouthPose, String> mini = new EnumMap<>(MouthPose.class);
        mini.put(MouthPose.REST_CHILL, "w");
        mini.put(MouthPose.SOFT_SMILE2, "v");
        mini.put(MouthPose.OPEN_SMILE1, "daov");
        mini.put(MouthPose.WIDE_SURPRISE, "ww");

        Map<String, ModelMouth> models = new HashMap<>();
        // 大正酒狐 geckolib:winefox 的实际嘴叶：weixiao / xiao / jingya / kongju。
        // 复用与其余酒狐一致的短名映射，但这些短名仍只在该模型 ID 下解析。
        models.put(WINE_FOX, new ModelMouth(frozenFox,
                List.of("weixiao", "xiao", "jingya", "kongju"), true));
        models.put(WINE_FOX_SAINT, new ModelMouth(frozenFox,
                List.of("weixiao", "xiao", "jingya", "kongju", "yinchang"), false));
        models.put(WINE_FOX_MATURED, new ModelMouth(frozenFox,
                List.of("weixiao", "xiao", "jingya", "kongju", "mao_zui_xiao"), false));
        models.put(WINE_FOX_MINI, new ModelMouth(Collections.unmodifiableMap(mini),
                List.of("w", "v", "daov", "ww", "LIUKOUSHUI"), true));
        return Collections.unmodifiableMap(models);
    }

    private MouthPoseSelector() {
    }

    /** 骨骼名对应的口型；不是已知嘴型叶骨骼时返回 null。 */
    public static MouthPose poseForBoneName(String boneName) {
        if (boneName == null) {
            return null;
        }
        return BY_ALIAS.get(normalize(boneName));
    }

    public static boolean isMouthBone(String boneName) {
        return poseForBoneName(boneName) != null;
    }

    /** 该骨骼是否是登记模型专属映射中的嘴叶；未知模型恒为 false。 */
    public static boolean isModelMouthBone(String modelId, String boneName) {
        if (modelId == null || boneName == null) {
            return false;
        }
        ModelMouth mapping = MODEL_MOUTHS.get(modelId.trim());
        return mapping != null && mapping.containsNormalized(normalize(boneName));
    }

    /** 某个口型的全部可识别别名（小写、不可变）。 */
    public static List<String> aliases(MouthPose pose) {
        return pose == null ? List.of() : ALIASES.get(normalizePose(pose));
    }

    /**
     * 从模型骨骼表中选出目标口型。没有任何嘴型骨骼时返回 null；目标缺失时选择与目标
     * 枚举距离最近的可用口型，距离相同取更闭嘴的一档。
     */
    public static <T> Selection<T> select(Map<String, T> bones, MouthPose desired) {
        if (bones == null || bones.isEmpty() || desired == null) {
            return null;
        }
        desired = normalizePose(desired);
        Map<MouthPose, List<Entry<T>>> grouped = new EnumMap<>(MouthPose.class);
        for (Map.Entry<String, T> bone : bones.entrySet()) {
            if (bone.getValue() == null) {
                continue;
            }
            MouthPose pose = poseForBoneName(bone.getKey());
            if (pose == null) {
                continue;
            }
            grouped.computeIfAbsent(pose, ignored -> new ArrayList<>())
                    .add(new Entry<>(bone.getKey(), pose, bone.getValue()));
        }
        if (grouped.isEmpty()) {
            return null;
        }
        MouthPose chosen = nearestPose(grouped.keySet(), desired);
        List<Entry<T>> candidates = new ArrayList<>(grouped.get(chosen));
        // 同一口型有多个别名时固定选择字典序最小的骨骼，避免 HashMap 顺序造成闪烁。
        candidates.sort(Comparator.comparing(entry -> normalize(entry.boneName())));
        Entry<T> target = candidates.get(0);

        List<Entry<T>> all = new ArrayList<>();
        for (List<Entry<T>> entries : grouped.values()) {
            all.addAll(entries);
        }
        all.sort(Comparator.comparingInt((Entry<T> entry) -> entry.pose().ordinal())
                .thenComparing(entry -> normalize(entry.boneName())));
        return new Selection<>(desired, chosen, target, List.copyOf(all),
                chosen != desired);
    }

    /**
     * 只在明确视频模型 ID 下使用的嘴叶映射。未登记模型返回 null，由调用方继续走原有
     * 通用别名逻辑；不会把 {@code w}/{@code v}/{@code xiao} 等短名注册成全局别名。
     */
    public static <T> Selection<T> selectForModel(Map<String, T> bones, MouthPose desired,
                                                  String modelId) {
        ModelMouth mapping = modelId == null ? null : MODEL_MOUTHS.get(modelId.trim());
        if (mapping == null || bones == null || bones.isEmpty() || desired == null) {
            return null;
        }
        desired = normalizePose(desired);
        Map<String, Entry<T>> byName = new HashMap<>();
        List<Entry<T>> controlled = new ArrayList<>();
        for (Map.Entry<String, T> bone : bones.entrySet()) {
            if (bone.getValue() == null) {
                continue;
            }
            String name = normalize(bone.getKey());
            if (!mapping.containsNormalized(name)) {
                continue;
            }
            Entry<T> entry = new Entry<>(bone.getKey(), desired, bone.getValue());
            byName.put(name, entry);
            controlled.add(entry);
        }
        if (controlled.isEmpty()) {
            return null;
        }
        controlled.sort(Comparator
                .comparingInt((Entry<T> entry) -> mapping.normalizedIndex(normalize(entry.boneName())))
                .thenComparing(entry -> normalize(entry.boneName())));
        Entry<T> target = byName.get(normalize(mapping.targets().get(desired)));
        boolean fallback = false;
        if (target == null) {
            // 模型缺少该档嘴叶时保持有源可见，选映射表里第一个实际存在的候选。
            target = controlled.get(0);
            fallback = true;
        }
        return new Selection<>(desired, desired, target, List.copyOf(controlled), fallback);
    }

    private static MouthPose normalizePose(MouthPose pose) {
        return pose == MouthPose.OPEN_SMILE1_INVERTED ? MouthPose.OPEN_SMILE1 : pose;
    }

    private static MouthPose nearestPose(Set<MouthPose> available, MouthPose desired) {
        MouthPose best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (MouthPose pose : MouthPose.values()) {
            if (!available.contains(pose)) {
                continue;
            }
            int distance = Math.abs(pose.ordinal() - desired.ordinal());
            if (distance < bestDistance) {
                best = pose;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static String normalize(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    public record Entry<T>(String boneName, MouthPose pose, T bone) {
    }

    public record Selection<T>(MouthPose requested, MouthPose pose, Entry<T> target,
                               List<Entry<T>> matches, boolean fallback) {
    }

    private record ModelMouth(Map<MouthPose, String> targets, List<String> bones,
                              boolean resetTargetScale) {
        boolean containsNormalized(String name) {
            for (String bone : bones) {
                if (normalize(bone).equals(name)) {
                    return true;
                }
            }
            return false;
        }

        int normalizedIndex(String name) {
            for (int i = 0; i < bones.size(); i++) {
                if (normalize(bones.get(i)).equals(name)) {
                    return i;
                }
            }
            return Integer.MAX_VALUE;
        }
    }

    /** 渲染层对骨骼可见状态的统一抽象。 */
    public interface BoneVisibility {
        boolean isVisible();

        boolean isCubesHidden();

        boolean childBonesHidden();

        void setHidden(boolean hidden, boolean childBonesHidden);

        void setCubesHidden(boolean hidden);
    }

    /**
     * 可选能力：个别模型动画会把候选嘴叶 scale 到 0。只有实际选中的目标才恢复其
     * 初始 scale，返回的句柄在帧结束时写回原 scale。
     */
    public interface ScalableBone extends BoneVisibility {
        AutoCloseable resetScaleToInitial();
    }

    /** 单个骨骼修改前的完整可见状态；关闭时恢复。 */
    public static final class VisibilitySnapshot implements AutoCloseable {
        private final BoneVisibility bone;
        private final boolean visible;
        private final boolean cubesHidden;
        private final boolean childHidden;

        private VisibilitySnapshot(BoneVisibility bone) {
            this.bone = bone;
            this.visible = bone.isVisible();
            this.cubesHidden = bone.isCubesHidden();
            this.childHidden = bone.childBonesHidden();
        }

        public static VisibilitySnapshot capture(BoneVisibility bone) {
            if (bone == null) {
                throw new IllegalArgumentException("bone is null");
            }
            return new VisibilitySnapshot(bone);
        }

        public void restore() {
            bone.setHidden(!visible, childHidden);
            bone.setCubesHidden(cubesHidden);
        }

        @Override
        public void close() {
            restore();
        }
    }

    /**
     * 一个渲染帧的修改集合。{@link #close()} 逆序恢复；同模型多个实体/嵌套渲染各自
     * 使用独立 Frame，外层关闭不会误恢复内层仍需要的状态。
     */
    public static final class Frame implements AutoCloseable {
        private final List<VisibilitySnapshot> snapshots = new ArrayList<>();
        private final List<AutoCloseable> scaleRestores = new ArrayList<>();
        private boolean closed;

        public <T extends BoneVisibility> void applyCubes(Map<String, T> bones,
                                                          MouthPose desired) {
            apply(bones, desired, false);
        }

        public <T extends BoneVisibility> void applyVisible(Map<String, T> bones,
                                                            MouthPose desired) {
            apply(bones, desired, true);
        }

        /**
         * 已知视频模型优先走模型专属映射；未登记模型/无对应骨骼仍走原通用别名逻辑。
         */
        public <T extends BoneVisibility> void applyCubesForModel(Map<String, T> bones,
                                                                  MouthPose desired,
                                                                  String modelId) {
            if (closed) {
                throw new IllegalStateException("frame is already closed");
            }
            Selection<T> selection = selectForModel(bones, desired, modelId);
            if (selection == null) {
                apply(bones, desired, false);
                return;
            }
            applySelection(selection, false, modelResetTargetScale(modelId), WINE_FOX.equals(modelId));
        }

        private boolean modelResetTargetScale(String modelId) {
            ModelMouth mapping = modelId == null ? null : MODEL_MOUTHS.get(modelId.trim());
            return mapping != null && mapping.resetTargetScale();
        }

        private <T extends BoneVisibility> void apply(Map<String, T> bones,
                                                      MouthPose desired,
                                                      boolean visibleMode) {
            if (closed) {
                throw new IllegalStateException("frame is already closed");
            }
            Selection<T> selection = select(bones, desired);
            if (selection == null) {
                return;
            }
            applySelection(selection, visibleMode, false, false);
        }

        private <T extends BoneVisibility> void applySelection(Selection<T> selection,
                                                               boolean visibleMode,
                                                               boolean resetTargetScale, boolean wholeSubtree) {
            Set<BoneVisibility> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            BoneVisibility target = selection.target().bone();
            for (Entry<T> entry : selection.matches()) {
                BoneVisibility bone = entry.bone();
                if (!seen.add(bone)) {
                    continue;
                }
                snapshots.add(VisibilitySnapshot.capture(bone));
                boolean show = bone == target;
                if (visibleMode) {
                    if (show) {
                        bone.setHidden(false, bone.childBonesHidden());
                    } else {
                        bone.setHidden(true, false);
                    }
                } else {
                    // Gecko 的 renderCubesOfBone 先看 isHidden 再看 cubesHidden：只清
                    // cubesHidden 无法显示原本 hidden=true 的目标。选中目标同时解除自身
                    // hidden（保留原子骨骼状态），非选中只隐藏自身方块并保留子树。
                    if (show) {
                        bone.setHidden(false, wholeSubtree ? false : bone.childBonesHidden());
                        bone.setCubesHidden(false);
                        if (resetTargetScale && bone instanceof ScalableBone scalable) {
                            scaleRestores.add(scalable.resetScaleToInitial());
                        }
                    } else {
                        if (wholeSubtree) {
                            bone.setHidden(true, true);
                        }
                        bone.setCubesHidden(true);
                    }
                }
            }
        }

        public void restore() {
            if (closed) {
                return;
            }
            closed = true;
            RuntimeException failure = null;
            for (int i = snapshots.size() - 1; i >= 0; i--) {
                try {
                    snapshots.get(i).restore();
                } catch (RuntimeException exception) {
                    if (failure == null) {
                        failure = exception;
                    }
                }
            }
            for (int i = scaleRestores.size() - 1; i >= 0; i--) {
                try {
                    scaleRestores.get(i).close();
                } catch (Exception exception) {
                    if (failure == null) {
                        failure = exception instanceof RuntimeException runtime
                                ? runtime : new RuntimeException(exception);
                    }
                }
            }
            snapshots.clear();
            scaleRestores.clear();
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void close() {
            restore();
        }
    }
}
