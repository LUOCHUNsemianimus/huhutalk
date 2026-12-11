package com.huhutalk.common.voice;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 单通道语音播放状态机（纯 Java，可单测）。
 *
 * <p>一个实例只允许一条主语音通道：点击同一条在 加载→取消、播放→暂停、暂停→继续之间切换；
 * 点击另一条会先关闭旧通道，再从 0 加载新条。异步完成用递增 token 作废旧回调，被作废的
 * 新 {@link AudioHandle} 会立即关闭，绝不因为旧下载/解码完成而在已离开的页面发声。</p>
 *
 * <p>生产适配器负责真正的 MP3 解码与 JavaSound Clip；本类不依赖 Minecraft/声卡。</p>
 */
public final class VoicePlaybackSession {

    /** 相对满幅的静音电平；未播放、暂停、失败和旧适配器都返回该值。 */
    public static final float SILENCE_DBFS = -100.0F;

    public enum State {
        IDLE,
        LOADING,
        PLAYING,
        PAUSED,
        FAILED
    }

    /** 播放器适配器只暴露真正需要的五个动作；暂停必须保留当前帧。 */
    public interface AudioHandle {
        void start();

        void pause();

        long positionMillis();

        long durationMillis();

        void close();

        default PcmEnvelope envelope() { return null; }

        /** 生产适配器可覆盖；默认空实现供不需要音量控制的测试/旧实现使用。 */
        default void setVolume(float volume) {
        }

        /**
         * 当前实际播放响度（dBFS，相对满幅）。生产适配器可按播放位置查询预计算包络；
         * 默认返回静音，旧实现/不需要口型的测试无需改动。
         */
        default float levelDbfs() {
            return SILENCE_DBFS;
        }
    }

    @FunctionalInterface
    public interface AudioOpener {
        CompletableFuture<AudioHandle> open(String key);
    }

    private final Executor callbackExecutor;
    private State state = State.IDLE;
    private String currentKey;
    private AudioHandle handle;
    private CompletableFuture<AudioHandle> pendingFuture;
    private long token;
    private long positionMillis;

    public VoicePlaybackSession(Executor callbackExecutor) {
        this.callbackExecutor = Objects.requireNonNull(callbackExecutor, "callbackExecutor");
    }

    /**
     * 切换一条语音。
     *
     * @return 操作后的状态；加载失败时返回 {@link State#FAILED}
     */
    public synchronized State toggle(String key, AudioOpener opener) {
        Objects.requireNonNull(opener, "opener");
        if (key == null || key.isBlank()) {
            return state;
        }
        if (key.equals(currentKey)) {
            return switch (state) {
                case LOADING -> {
                    cancelLoading();
                    yield State.IDLE;
                }
                case PLAYING -> pauseCurrent();
                case PAUSED -> resumeCurrent();
                case FAILED, IDLE -> startLoading(key, opener);
            };
        }
        return startLoading(key, opener);
    }

    /** 每客户端 tick 调用；自然播放结束后回到 IDLE 并关闭旧 Clip。 */
    public State tick() {
        return tick(true);
    }

    /** Tracked calls sample position here and leave completion to the audio device receipt. */
    public synchronized State tick(boolean finishAtDuration) {
        if (state != State.PLAYING || handle == null) {
            return state;
        }
        try {
            positionMillis = Math.max(0L, handle.positionMillis());
            long duration = finishAtDuration ? Math.max(0L, handle.durationMillis()) : 0L;
            // 短音频设备启动有延迟：不能只看 future/start 完成，必须在 PLAYING 中
            // 观测到真实帧位置走到结尾。保留 10ms 容差，避免设备按帧取整卡在末尾。
            if (duration > 0L && positionMillis >= Math.max(0L, duration - 10L)) {
                closeHandle();
                state = State.IDLE;
                currentKey = null;
                positionMillis = 0L;
            }
        } catch (RuntimeException exception) {
            failCurrent();
        }
        return state;
    }

    /** 切页/收起手机/登出/进入相机：停止、释放并清零。 */
    public synchronized void reset() {
        token++;
        cancelPending();
        closeHandle();
        state = State.IDLE;
        currentKey = null;
        positionMillis = 0L;
    }

    public synchronized void close() {
        reset();
    }

    public synchronized State state() {
        return state;
    }

    public synchronized String currentKey() {
        return currentKey;
    }

    public synchronized PcmEnvelope envelope() {
        return state == State.PLAYING && handle != null ? handle.envelope() : null;
    }

    public synchronized long positionMillis() {
        return positionMillis;
    }

    /**
     * 仅 PLAYING 且真实 handle 给出 finite 电平时返回该值（夹在 [-100, 0]）；
     * IDLE/LOADING/PAUSED/FAILED、旧适配器默认值和异常读取一律返回静音。
     */
    public synchronized float levelDbfs() {
        if (state != State.PLAYING || handle == null) {
            return SILENCE_DBFS;
        }
        try {
            float level = handle.levelDbfs();
            if (!Float.isFinite(level)) {
                return SILENCE_DBFS;
            }
            return Math.max(SILENCE_DBFS, Math.min(0.0F, level));
        } catch (RuntimeException exception) {
            // 设备已关闭/查询失败只影响口型，不改变播放状态机。
            return SILENCE_DBFS;
        }
    }

    public synchronized State stateFor(String key) {
        return key != null && key.equals(currentKey) ? state : State.IDLE;
    }

    private State startLoading(String key, AudioOpener opener) {
        token++;
        // 先递增 token 再取消，确保取消回调即使同步执行也会被当作过期结果丢弃。
        cancelPending();
        closeHandle();
        currentKey = key;
        state = State.LOADING;
        positionMillis = 0L;
        long requestToken = token;
        CompletableFuture<AudioHandle> future;
        try {
            future = opener.open(key);
        } catch (RuntimeException exception) {
            failCurrent();
            return state;
        }
        if (future == null) {
            failCurrent();
            return state;
        }
        pendingFuture = future;
        future.whenComplete((opened, failure) ->
                deliver(new LoadResult(requestToken, key, opened, failure, future)));
        return state;
    }

    private void deliver(LoadResult result) {
        try {
            callbackExecutor.execute(() -> completeLoad(result));
        } catch (RejectedExecutionException exception) {
            closeQuietly(result.handle());
        }
    }

    private synchronized void completeLoad(LoadResult result) {
        if (pendingFuture == result.source()) {
            pendingFuture = null;
        }
        if (result.token() != token || state != State.LOADING
                || !result.key().equals(currentKey)) {
            // 过期回调：不能只丢引用，必须关闭新分配的 Clip/解码资源。
            closeQuietly(result.handle());
            return;
        }
        if (result.failure() != null || result.handle() == null) {
            closeQuietly(result.handle());
            state = State.FAILED;
            positionMillis = 0L;
            return;
        }
        handle = result.handle();
        try {
            handle.start();
            state = State.PLAYING;
            positionMillis = Math.max(0L, handle.positionMillis());
        } catch (RuntimeException exception) {
            closeQuietly(handle);
            handle = null;
            state = State.FAILED;
            positionMillis = 0L;
        }
    }

    private State pauseCurrent() {
        try {
            handle.pause();
            positionMillis = Math.max(0L, handle.positionMillis());
            state = State.PAUSED;
        } catch (RuntimeException exception) {
            failCurrent();
        }
        return state;
    }

    private State resumeCurrent() {
        try {
            handle.start();
            state = State.PLAYING;
        } catch (RuntimeException exception) {
            failCurrent();
        }
        return state;
    }

    private void cancelLoading() {
        token++;
        cancelPending();
        closeHandle();
        currentKey = null;
        state = State.IDLE;
        positionMillis = 0L;
    }

    /**
     * 取消尚未完成的加载。取消只是尽力传播；已经运行中的 opener 仍须自行清理
     * 晚到资源（生产 loader 在下一卡落实），本类负责关闭晚到本类的 handle。
     */
    private void cancelPending() {
        CompletableFuture<AudioHandle> pending = pendingFuture;
        pendingFuture = null;
        if (pending != null && !pending.isDone()) {
            pending.cancel(true);
        }
    }

    private void failCurrent() {
        closeHandle();
        state = State.FAILED;
        positionMillis = 0L;
    }

    private void closeHandle() {
        closeQuietly(handle);
        handle = null;
    }

    private static void closeQuietly(AudioHandle target) {
        if (target == null) {
            return;
        }
        try {
            target.close();
        } catch (RuntimeException ignored) {
            // 释放失败不能把一个已经离开的页面重新拉回可播放状态。
        }
    }

    private record LoadResult(
            long token,
            String key,
            AudioHandle handle,
            Throwable failure,
            CompletableFuture<AudioHandle> source) {
    }
}
