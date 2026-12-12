package com.huhutalk.common.voice;

/**
 * 单音源、确定性的口型状态机。
 *
 * <p>dBFS 是幅度主导信号：先做 attack≈30ms / release≈100ms 的一阶平滑，再用约 3dB
 * 滞回与最短 80ms 保持决定幅度档位。静音（≤-100 dBFS）或任何非 PLAYING 状态立即
 * 回到 {@link MouthPose#REST_CHILL}。只有低幅档位会在 SOFT/OPEN 之间按约 160ms
 * 节拍做相邻轮换，不会从闭嘴随机跳到惊讶；高响度稳定停在 WIDE_SURPRISE。</p>
 *
 * <p>播放位置没有前进时（暂停/设备未走帧）不推进平滑、保持与轮换，避免暂停时嘴型
 * 继续动画。位置回退视为换了一条音频，重置后从当前值重新开始。所有时间均由调用者
 * 传入，便于纯 JUnit 复现。</p>
 *
 * <p>线程安全：主线程调用即可；同步只用于保护单实例状态。</p>
 */
public final class LipSyncController {

    /** 口型顺序按用户指定：REST≈SOFT &lt; OPEN &lt; WIDE。 */
    public enum MouthPose {
        REST_CHILL,
        SOFT_SMILE2,
        OPEN_SMILE1,
        WIDE_SURPRISE,
        OPEN_SMILE1_INVERTED
    }

    public static final float SILENCE_DBFS = PcmEnvelope.SILENCE_DBFS;
    public static final long ATTACK_MILLIS = 30L;
    public static final long RELEASE_MILLIS = 100L;
    public static final float HYSTERESIS_DB = 3.0F;
    public static final long MIN_HOLD_MILLIS = 80L;
    public static final long ROTATION_MILLIS = 160L;

    /** 幅度档位 1..3 的上升门限；下降时使用门限-滞回。 */
    private static final float[] THRESHOLDS = {SILENCE_DBFS, -36.0F, -24.0F, -14.0F};

    private MouthPose pose = MouthPose.REST_CHILL;
    private int amplitudeLevel;
    private float smoothedDbfs = SILENCE_DBFS;
    private long lastPositionMillis = Long.MIN_VALUE;
    private long lastUpdateMillis = Long.MIN_VALUE;
    private long levelSinceMillis;
    private long rotationSinceMillis;
    private boolean rotationOpen;

    /**
     * 推进一步口型。
     *
     * @param state          播放状态；非 {@link VoicePlaybackSession.State#PLAYING} 立即闭嘴
     * @param dbfs           当前实际播放响度（dBFS），非 finite 视为静音
     * @param positionMillis 当前实际播放位置；相同位置表示播放时钟暂停
     * @param nowMillis      调用方单调时钟
     * @return 更新后的口型
     */
    public synchronized MouthPose update(VoicePlaybackSession.State state, float dbfs,
                                         long positionMillis, long nowMillis) {
        if (state != VoicePlaybackSession.State.PLAYING) {
            resetToRest();
            return pose;
        }
        if (!Float.isFinite(dbfs) || dbfs <= SILENCE_DBFS) {
            restAt(nowMillis, positionMillis);
            return pose;
        }
        float targetDbfs = Math.min(0.0F, dbfs);

        if (lastUpdateMillis == Long.MIN_VALUE) {
            // 首个有效数据点只建立基准，先保持闭嘴，避免一开播就跳到高口型。
            lastUpdateMillis = nowMillis;
            lastPositionMillis = positionMillis;
            smoothedDbfs = targetDbfs;
            levelSinceMillis = nowMillis;
            rotationSinceMillis = nowMillis;
            rotationOpen = false;
            amplitudeLevel = 0;
            pose = MouthPose.REST_CHILL;
            return pose;
        }

        if (positionMillis < lastPositionMillis) {
            // 播放位置回退=换了一条音频；从当前响度重新建立，不继承上一段的轮换相位。
            lastUpdateMillis = nowMillis;
            lastPositionMillis = positionMillis;
            smoothedDbfs = targetDbfs;
            levelSinceMillis = nowMillis;
            rotationSinceMillis = nowMillis;
            rotationOpen = false;
            amplitudeLevel = 0;
            pose = MouthPose.REST_CHILL;
            return pose;
        }

        if (positionMillis == lastPositionMillis) {
            // 播放时钟暂停：只把暂停时长补到计时器上，平滑/轮换/保持都不前进。
            long pausedMillis = nowMillis - lastUpdateMillis;
            if (pausedMillis > 0L) {
                levelSinceMillis += pausedMillis;
                rotationSinceMillis += pausedMillis;
                lastUpdateMillis = nowMillis;
            }
            return pose;
        }

        long elapsedMillis = nowMillis - lastUpdateMillis;
        if (elapsedMillis <= 0L) {
            lastPositionMillis = positionMillis;
            return pose;
        }
        long smoothingMillis = Math.min(250L, elapsedMillis);
        double tau = targetDbfs > smoothedDbfs ? ATTACK_MILLIS : RELEASE_MILLIS;
        double alpha = 1.0d - Math.exp(-smoothingMillis / tau);
        smoothedDbfs += (float) ((targetDbfs - smoothedDbfs) * alpha);
        if (!Float.isFinite(smoothedDbfs)) {
            smoothedDbfs = targetDbfs;
        }
        smoothedDbfs = Math.max(SILENCE_DBFS, Math.min(0.0F, smoothedDbfs));

        lastPositionMillis = positionMillis;
        lastUpdateMillis = nowMillis;

        int candidateLevel = levelFor(smoothedDbfs, amplitudeLevel);
        if (candidateLevel != amplitudeLevel
                && nowMillis - levelSinceMillis >= MIN_HOLD_MILLIS) {
            amplitudeLevel = candidateLevel;
            levelSinceMillis = nowMillis;
            rotationSinceMillis = nowMillis;
            rotationOpen = false;
        }
        pose = poseForLevel(nowMillis);
        return pose;
    }

    /** 当前口型；未播放/静音时为 REST。 */
    public synchronized MouthPose pose() {
        return pose;
    }

    /** 平滑后的 dBFS，仅用于诊断/测试；始终 finite 且落在 [-100, 0]。 */
    public synchronized float smoothedDbfs() {
        return smoothedDbfs;
    }

    /** 显式复位（离页/关闭/换源）。 */
    public synchronized void reset() {
        resetToRest();
    }

    private MouthPose poseForLevel(long nowMillis) {
        if (amplitudeLevel <= 0) {
            return MouthPose.REST_CHILL;
        }
        if (amplitudeLevel == 1) {
            long beats = (nowMillis - rotationSinceMillis) / ROTATION_MILLIS;
            if (beats > 0L) {
                if ((beats & 1L) == 1L) {
                    rotationOpen = !rotationOpen;
                }
                rotationSinceMillis += beats * ROTATION_MILLIS;
            }
            // 只在低幅的相邻口型之间微动，绝不直接跳到 WIDE。
            return rotationOpen ? MouthPose.OPEN_SMILE1 : MouthPose.SOFT_SMILE2;
        }
        if (amplitudeLevel == 2) {
            return MouthPose.OPEN_SMILE1;
        }
        return MouthPose.WIDE_SURPRISE;
    }

    private static int levelFor(float dbfs, int currentLevel) {
        for (int level = 3; level >= 1; level--) {
            float threshold = THRESHOLDS[level];
            if (currentLevel >= level) {
                // 已经在该档位以上时，要跌破门限-3dB 才允许下降，避免边界抖动。
                threshold -= HYSTERESIS_DB;
            }
            if (dbfs >= threshold) {
                return level;
            }
        }
        return 0;
    }

    private void restAt(long nowMillis, long positionMillis) {
        pose = MouthPose.REST_CHILL;
        amplitudeLevel = 0;
        smoothedDbfs = SILENCE_DBFS;
        levelSinceMillis = nowMillis;
        rotationSinceMillis = nowMillis;
        rotationOpen = false;
        lastPositionMillis = positionMillis;
        lastUpdateMillis = nowMillis;
    }

    private void resetToRest() {
        pose = MouthPose.REST_CHILL;
        amplitudeLevel = 0;
        smoothedDbfs = SILENCE_DBFS;
        lastPositionMillis = Long.MIN_VALUE;
        lastUpdateMillis = Long.MIN_VALUE;
        levelSinceMillis = 0L;
        rotationSinceMillis = 0L;
        rotationOpen = false;
    }
}
