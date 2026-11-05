package com.huhutalk.common.voice;

import com.huhutalk.common.voice.LipSyncController.MouthPose;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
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

    private static final Map<MouthPose, List<String>> ALIASES;
    private static final Map<String, MouthPose> BY_ALIAS;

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

    /** 某个口型的全部可识别别名（小写、不可变）。 */
    public static List<String> aliases(MouthPose pose) {
        return pose == null ? List.of() : ALIASES.get(pose);
    }

    /**
     * 从模型骨骼表中选出目标口型。没有任何嘴型骨骼时返回 null；目标缺失时选择与目标
     * 枚举距离最近的可用口型，距离相同取更闭嘴的一档。
     */
    public static <T> Selection<T> select(Map<String, T> bones, MouthPose desired) {
        if (bones == null || bones.isEmpty() || desired == null) {
            return null;
        }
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

    /** 渲染层对骨骼可见状态的统一抽象。 */
    public interface BoneVisibility {
        boolean isVisible();

        boolean isCubesHidden();

        boolean childBonesHidden();

        void setHidden(boolean hidden, boolean childBonesHidden);

        void setCubesHidden(boolean hidden);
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
        private boolean closed;

        public <T extends BoneVisibility> void applyCubes(Map<String, T> bones,
                                                          MouthPose desired) {
            apply(bones, desired, false);
        }

        public <T extends BoneVisibility> void applyVisible(Map<String, T> bones,
                                                            MouthPose desired) {
            apply(bones, desired, true);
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
                        bone.setHidden(false, bone.childBonesHidden());
                        bone.setCubesHidden(false);
                    } else {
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
            snapshots.clear();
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
