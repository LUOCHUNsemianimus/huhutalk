package com.huhutalk.client.voice;

import com.huhutalk.common.voice.LipSyncController;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.common.voice.PcmEnvelope;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * 按 owner scope + maidStableId 发布的短寿命口型播放源。
 *
 * <p>只有真正 PLAYING 的本地播放器应调用 {@link #publish}；每个 (owner, maid) 组合有
 * 独立 {@link LipSyncController}，因此不同女仆/同模型多实例不会共享口型相位。owner
 * 撤销时 {@link #clear(Object)} 立即移除；任何源超过 250ms 未更新会在下一次查询/发布
 * 时自动过期；世界重置调用 {@link #clearAll()}。这里只保存短寿命运行态，不写实体或
 * 模型文件。后续通话播放器复用同一发布入口即可。</p>
 *
 * <p>线程安全：客户端主线程调用，同步保护静态表。</p>
 */
public final class MaidLipSyncManager {

    public static final long SOURCE_TIMEOUT_MILLIS = 250L;
    private static final long SOURCE_TIMEOUT_NANOS =
            TimeUnit.MILLISECONDS.toNanos(SOURCE_TIMEOUT_MILLIS);

    private static final Map<SourceKey, Source> SOURCES = new HashMap<>();

    private MaidLipSyncManager() {
    }

    /**
     * 发布/刷新一个实际播放源。owner 用以撤销作用域，maidId 为女仆 stableId；每次客户端
     * tick 调用一次即可。无效 maidId 被忽略，非 finite 响度由控制器按静音处理。
     */
    public static synchronized void publish(Object owner, String maidId, float dbfs,
                                            long positionMillis) {
        Objects.requireNonNull(owner, "owner");
        if (maidId == null || maidId.isBlank()) {
            return;
        }
        long nowNanos = System.nanoTime();
        expire(nowNanos);
        SourceKey key = new SourceKey(owner, maidId);
        Source source = SOURCES.get(key);
        if (source == null) {
            source = new Source(maidId, new LipSyncController());
            SOURCES.put(key, source);
        }
        source.update(dbfs, positionMillis, nowNanos);
    }

    /** 通话使用解码包络预计算口型；无包络时兼容原有响度控制器。 */
    public static synchronized void publish(Object owner, String maidId, float dbfs,
                                            long positionMillis, PcmEnvelope envelope) {
        if (envelope == null) {
            publish(owner, maidId, dbfs, positionMillis);
            return;
        }
        Objects.requireNonNull(owner, "owner");
        if (maidId == null || maidId.isBlank()) return;
        long nowNanos = System.nanoTime();
        expire(nowNanos);
        SourceKey key = new SourceKey(owner, maidId);
        Source source = SOURCES.computeIfAbsent(key, ignored -> new Source(maidId, new LipSyncController()));
        source.lastUpdateNanos = nowNanos;
        source.currentPose = !Float.isFinite(dbfs) || dbfs <= VoicePlaybackSession.SILENCE_DBFS
                ? LipSyncController.MouthPose.REST_CHILL : envelope.mouthPoseAtMillis(positionMillis);
    }

    /** 撤销某个页面/播放器的全部口型源（reset、离页、暂停、关闭）。 */
    public static synchronized void clear(Object owner) {
        Objects.requireNonNull(owner, "owner");
        Iterator<Map.Entry<SourceKey, Source>> iterator = SOURCES.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getKey().owner == owner) {
                iterator.remove();
            }
        }
    }

    /**
     * 查询某位女仆当前口型。没有有效播放源（未发布、已撤销、超过 250ms 未刷新）时
     * 返回 {@link LipSyncController.MouthPose#REST_CHILL}。
     */
    public static synchronized LipSyncController.MouthPose poseFor(String maidId) {
        return bestSource(maidId)
                .map(source -> source.currentPose)
                .orElse(LipSyncController.MouthPose.REST_CHILL);
    }

    /**
     * 有有效播放源时返回其当前口型；没有源（含刚刚超过 250ms 过期）时返回空。
     * 渲染层据此避免把“无源”误当成 REST 去改原模型。
     */
    public static synchronized Optional<LipSyncController.MouthPose> poseIfPresent(
            String maidId) {
        return bestSource(maidId).map(source -> source.currentPose);
    }

    /** 是否仍有未过期的播放源；无源时渲染层不得改任何骨骼。 */
    public static synchronized boolean hasSource(String maidId) {
        return bestSource(maidId).isPresent();
    }

    /** 登录/登出/换世界：清空全部短寿命源。 */
    public static synchronized void clearAll() {
        SOURCES.clear();
    }

    private static Optional<Source> bestSource(String maidId) {
        if (maidId == null || maidId.isBlank()) {
            return Optional.empty();
        }
        long nowNanos = System.nanoTime();
        expire(nowNanos);
        Source best = null;
        for (Source source : SOURCES.values()) {
            if (maidId.equals(source.maidId)
                    && (best == null || source.lastUpdateNanos > best.lastUpdateNanos)) {
                best = source;
            }
        }
        return Optional.ofNullable(best);
    }

    private static void expire(long nowNanos) {
        Iterator<Map.Entry<SourceKey, Source>> iterator = SOURCES.entrySet().iterator();
        while (iterator.hasNext()) {
            Source source = iterator.next().getValue();
            if (nowNanos - source.lastUpdateNanos > SOURCE_TIMEOUT_NANOS) {
                iterator.remove();
            }
        }
    }

    private static final class Source {
        private final String maidId;
        private final LipSyncController controller;
        private long lastUpdateNanos;
        private LipSyncController.MouthPose currentPose = LipSyncController.MouthPose.REST_CHILL;

        private Source(String maidId, LipSyncController controller) {
            this.maidId = maidId;
            this.controller = controller;
        }

        private void update(float dbfs, long positionMillis, long nowNanos) {
            lastUpdateNanos = nowNanos;
            currentPose = controller.update(VoicePlaybackSession.State.PLAYING,
                    dbfs, positionMillis, TimeUnit.NANOSECONDS.toMillis(nowNanos));
        }
    }

    private static final class SourceKey {
        private final Object owner;
        private final String maidId;

        private SourceKey(Object owner, String maidId) {
            this.owner = owner;
            this.maidId = maidId;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof SourceKey key)) {
                return false;
            }
            return owner == key.owner && maidId.equals(key.maidId);
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(owner) * 31 + maidId.hashCode();
        }
    }
}
