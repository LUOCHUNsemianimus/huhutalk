package com.huhutalk.client.render;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.Locale;

/**
 * 视频通话基线测量（默认关闭）。
 *
 * <p>显式打开：JVM 参数 {@code -Dhuhutalk.video.metrics=true}。关闭时所有入口立即返回，
 * 不采样、不统计、不打印，也不改变视频渲染路径。
 *
 * <p>只测量已有渲染分支的真实结果：
 * <ul>
 *   <li><b>主帧窗口</b>：{@code RenderFrameEvent.Pre} 中每次真实主帧记录与前一次主帧的墙钟差，
 *       不是 GPU 时间。诊断开启时，正常世界（已加载、未暂停、无菜单遮挡、非离屏重入）会形成
 *       idle 窗口；视频页活跃时由女仆出图改为 video 窗口。世界、页面/通话、idle/video 状态、
 *       玩家小窗和实际渲染分支变化都会结束旧窗口并另起一段，避免跨条件混算；</li>
 *   <li><b>女仆新画面</b>：{@code VideoCallView} 中 {@code MAID.render} 成功返回的次数，
 *       重复 GUI 纹理 blit 与抛出异常的未完成离屏渲染都不计入；</li>
 *   <li><b>玩家路新画面</b>：性能档主画面或真实档玩家小窗的 {@code PLAYER.render} 成功返回次数；
 *       blit 与抛出异常的未完成离屏渲染都不计入；</li>
 *   <li><b>女仆离屏耗时</b>：包住该次 {@code MAID.render} 的墙钟时间（含该 Feed 的建靶/裁切
 *       配置，但<b>不含</b>其前面的 {@code MaidVideoCamera.probe} 前置挂点探针）；</li>
 *   <li><b>模式与档位</b>：video 窗口标签带 {@code mode=realistic/performance} 与
 *       {@code fps=...}，来自本帧同一份画面/帧率配置；</li>
 *   <li><b>实际渲染分支</b>：取 {@code SelfieCameraTarget} 当次 {@code configureShaderCrop}
 *       的真实分支，区分光影裁切、Iris 未启用直渲和主靶尺寸不足回退；不表示性能或“真实模式”。</li>
 * </ul>
 *
 * <p>数据有界：每类最多保留 {@link Samples#CAPACITY} 个单调时钟样本，其余只累计计数与均值；
 * 日志每 10 秒汇总一次并在换页/切世界/通话结束时输出最终汇总，绝不逐帧打印，
 * 不做每帧读盘、截图或 GPU 同步。
 */
public final class VideoCallMetrics {
    /** 显式开启属性；未设置时默认关闭。 */
    static final String ENABLE_PROPERTY = "huhutalk.video.metrics";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean ENABLED = Boolean.getBoolean(ENABLE_PROPERTY);
    private static final long FLUSH_INTERVAL_NANOS = 10_000_000_000L;

    private static final Samples MAIN_INTERVAL = new Samples();
    private static final Samples MAID_INTERVAL = new Samples();
    private static final Samples MAID_RENDER = new Samples();
    private static final Samples PLAYER_RENDER = new Samples();

    private enum WindowKind {
        IDLE,
        VIDEO
    }

    private static boolean windowActive;
    private static WindowKind windowKind;
    private static long windowId;
    private static long windowStartNanos;
    private static long lastFlushNanos;
    private static long lastMainFrameNanos;
    private static long lastMaidFrameNanos;
    private static long maidFrames;
    private static long maidFailures;
    private static long playerFrames;
    private static long playerFailures;
    private static long noMaidUpdates;
    private static long previewFailures;
    private static String label;

    /** 当前世界身份；世界引用变化即换段，并让世界序号进入标签。 */
    private static Object world;
    private static long worldSerial;
    private static String worldLabel = "none#0";

    private VideoCallMetrics() {
    }

    static boolean isEnabled() {
        return ENABLED;
    }

    /**
     * 每个真实主渲染帧调用一次（已排除自拍离屏重入）。
     *
     * <p>idle 与 video 都在这里做“是否需要换段”的判断；真正的 video 窗口由
     * {@link #enterVideoWindow} 在实际女仆出图分支上打开。菜单/暂停/无世界等非空闲帧
     * 不会被计成 idle，也不会让 idle 窗口每帧重建。
     */
    public static void onMainFrame(Minecraft mc) {
        if (!ENABLED) {
            return;
        }
        trackWorld(mc);
        long now = System.nanoTime();
        boolean videoActive = VideoCallView.isVideoCallActive(mc);
        boolean started = false;
        if (videoActive) {
            // video 窗口稍后由实际出图分支开启；这里只结束仍在延续的 idle 段。
            if (windowActive && windowKind == WindowKind.IDLE) {
                endWindow("video-start");
            }
        } else if (isIdleEligible(mc)) {
            started = enterWindow(WindowKind.IDLE, "scene=idle,world=" + worldLabel);
        } else if (windowActive) {
            // 菜单、暂停、无世界或非本地玩家视角：任何窗口都结束，不把这段间隔算进空闲或通话。
            endWindow("not-idle");
        }
        if (windowActive && !started && lastMainFrameNanos != 0L) {
            MAIN_INTERVAL.add(now - lastMainFrameNanos);
        }
        if (windowActive && now - lastFlushNanos >= FLUSH_INTERVAL_NANOS) {
            flush("timer");
        }
        lastMainFrameNanos = now;
    }

    /**
     * 进入/保持 video 窗口。只在实际渲染分支已确定后调用，因此标签来自
     * {@link SelfieCameraTarget} 的真实分支，而不是另查一次 Iris。
     *
     * @param uiSegment    页面/通话段（如 {@code VideoCallPage/<callId>}）
     * @param playerPreview 玩家小窗是否开启
     * @param renderPath   当次实际分支标签
     */
    static void enterVideoWindow(String uiSegment, boolean playerPreview, String renderPath) {
        if (!ENABLED) {
            return;
        }
        enterWindow(WindowKind.VIDEO, "scene=video,world=" + worldLabel
                + ",ui=" + (uiSegment == null || uiSegment.isEmpty() ? "?" : uiSegment)
                + ",playerPreview=" + (playerPreview ? "on" : "off")
                + ",path=" + renderPath);
    }

    /** 换页、切世界或通话结束时清空 video 基线；idle 窗口由主帧资格自行结束。 */
    static void reset(String reason) {
        if (!ENABLED) {
            return;
        }
        if (windowActive && windowKind == WindowKind.VIDEO) {
            endWindow(reason);
        }
    }

    /** 当前是否有 video 窗口；供异常路径在完全没有出图分支时补一个可解释的失败段。 */
    static boolean hasVideoWindow() {
        return ENABLED && windowActive && windowKind == WindowKind.VIDEO;
    }

    /** 从探针之后、{@code MAID.render} 之前开始计时；关闭诊断时返回 0。 */
    static long beginMaidFrame() {
        return ENABLED ? System.nanoTime() : 0L;
    }

    /**
     * 只统计成功完成的离屏女仆帧；失败只累加 maidFailures，不产生视频 FPS 或帧间隔样本。
     * 女仆渲染抛异常时，VideoCallView 还会同时累加 previewFailures（两者语义不同，见下）。
     */
    static void endMaidFrame(long startNanos, boolean success) {
        if (!ENABLED || startNanos == 0L) {
            return;
        }
        long now = System.nanoTime();
        if (!success) {
            if (windowActive && windowKind == WindowKind.VIDEO) {
                maidFailures++;
            }
            return;
        }
        if (!windowActive || windowKind != WindowKind.VIDEO) {
            return;
        }
        MAID_RENDER.add(now - startNanos);
        if (lastMaidFrameNanos != 0L) {
            MAID_INTERVAL.add(now - lastMaidFrameNanos);
        }
        lastMaidFrameNanos = now;
        maidFrames++;
    }

    /** 玩家路出图计时开始；性能档主画面与真实档小窗共用这一出口。关闭诊断时返回 0。 */
    static long beginPlayerFrame() {
        return ENABLED ? System.nanoTime() : 0L;
    }

    /**
     * 只统计成功完成的玩家离屏帧（性能档主画面或真实档小窗都算同一路），
     * 失败只累加 playerFailures；blit 与未出图不计成功。
     */
    static void endPlayerFrame(long startNanos, boolean success) {
        if (!ENABLED || startNanos == 0L) {
            return;
        }
        long now = System.nanoTime();
        if (!success) {
            if (windowActive && windowKind == WindowKind.VIDEO) {
                playerFailures++;
            }
            return;
        }
        if (!windowActive || windowKind != WindowKind.VIDEO) {
            return;
        }
        PLAYER_RENDER.add(now - startNanos);
        playerFrames++;
    }

    /** 当前通话找不到可渲染女仆；与离屏失败捕获分开计数。 */
    static void recordNoMaid() {
        if (ENABLED && windowActive && windowKind == WindowKind.VIDEO) {
            noMaidUpdates++;
        }
    }

    /**
     * 视频预览调度抛出异常。它覆盖整段 update（女仆/玩家小窗/调度），
     * 因此女仆离屏失败会同时增加 maidFailures 和 previewFailures，而玩家小窗失败只增加后者。
     */
    static void recordPreviewFailure() {
        if (ENABLED && windowActive && windowKind == WindowKind.VIDEO) {
            previewFailures++;
        }
    }

    private static boolean isIdleEligible(Minecraft mc) {
        // 正常世界主帧：没有可见菜单/输入屏遮挡，非暂停，且主相机仍是本地玩家。
        return mc != null && mc.level != null && mc.player != null
                && mc.getCameraEntity() == mc.player
                && !mc.noRender && !mc.isPaused()
                && mc.screen == null;
    }

    private static void trackWorld(Minecraft mc) {
        Object level = mc == null ? null : mc.level;
        if (level == world) {
            return;
        }
        world = level;
        worldSerial++;
        String dimension = (mc != null && mc.level != null)
                ? mc.level.dimension().location().toString()
                : "none";
        worldLabel = dimension + "#" + worldSerial;
        if (windowActive) {
            endWindow("world-switch");
        }
    }

    /** @return true 表示刚新建了一段窗口，本帧不应再累计跨窗口的首个间隔 */
    private static boolean enterWindow(WindowKind kind, String newLabel) {
        if (windowActive && windowKind == kind && newLabel.equals(label)) {
            return false;
        }
        if (windowActive) {
            endWindow("mode-switch");
        }
        windowActive = true;
        windowKind = kind;
        windowId++;
        windowStartNanos = System.nanoTime();
        lastFlushNanos = windowStartNanos;
        // 新窗口的首个主帧间隔从窗口起点重新开始，绝不跨窗口。
        lastMainFrameNanos = windowStartNanos;
        lastMaidFrameNanos = 0L;
        maidFrames = 0L;
        maidFailures = 0L;
        playerFrames = 0L;
        playerFailures = 0L;
        noMaidUpdates = 0L;
        previewFailures = 0L;
        label = newLabel;
        MAIN_INTERVAL.clear();
        MAID_INTERVAL.clear();
        MAID_RENDER.clear();
        PLAYER_RENDER.clear();
        LOGGER.info("[HuhuTalk/VideoMetrics] phase=start window={} label={} property={}",
                windowId, label, ENABLE_PROPERTY);
        return true;
    }

    private static void endWindow(String reason) {
        if (!ENABLED || !windowActive) {
            return;
        }
        flush(reason);
        windowActive = false;
        windowKind = null;
        label = null;
        lastMainFrameNanos = 0L;
        lastMaidFrameNanos = 0L;
        MAIN_INTERVAL.clear();
        MAID_INTERVAL.clear();
        MAID_RENDER.clear();
        PLAYER_RENDER.clear();
    }

    private static void flush(String reason) {
        long now = System.nanoTime();
        long elapsed = Math.max(1L, now - windowStartNanos);
        lastFlushNanos = now;
        double maidFps = maidFrames * 1_000_000_000.0D / elapsed;
        LOGGER.info("[HuhuTalk/VideoMetrics] phase=summary window={} reason={} label={} "
                        + "elapsedMs={} mainIntervals={} mainIntervalMs({}) "
                        + "maidFrames={} maidFps={} maidIntervalMs({}) maidRenderMs({}) "
                        + "playerFrames={} playerRenderMs({}) "
                        + "maidFailures={} playerFailures={} noMaidUpdates={} previewFailures={}",
                windowId, reason, label, ms(elapsed), MAIN_INTERVAL.total(),
                MAIN_INTERVAL.summary(), maidFrames, fmt(maidFps),
                MAID_INTERVAL.summary(), MAID_RENDER.summary(),
                playerFrames, PLAYER_RENDER.summary(),
                maidFailures, playerFailures, noMaidUpdates, previewFailures);
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String ms(long nanos) {
        return fmt(nanos / 1_000_000.0D);
    }

    /** 固定容量样本环 + 全量计数/均值；汇总时才排序求分位数。 */
    private static final class Samples {
        static final int CAPACITY = 4096;
        private final long[] values = new long[CAPACITY];
        private int size;
        private int next;
        private long total;
        private long sum;
        private long min = Long.MAX_VALUE;
        private long max = Long.MIN_VALUE;

        void add(long valueNanos) {
            values[next] = valueNanos;
            next = (next + 1) % CAPACITY;
            if (size < CAPACITY) {
                size++;
            }
            total++;
            sum += valueNanos;
            if (valueNanos < min) {
                min = valueNanos;
            }
            if (valueNanos > max) {
                max = valueNanos;
            }
        }

        long total() {
            return total;
        }

        void clear() {
            size = 0;
            next = 0;
            total = 0;
            sum = 0;
            min = Long.MAX_VALUE;
            max = Long.MIN_VALUE;
        }

        String summary() {
            if (total == 0) {
                return "n=0";
            }
            long[] sorted = Arrays.copyOf(values, size);
            Arrays.sort(sorted);
            return "n=" + total + ",retained=" + size
                    + ",min=" + ms(min)
                    + ",p50=" + ms(percentile(sorted, 0.50D))
                    + ",p95=" + ms(percentile(sorted, 0.95D))
                    + ",p99=" + ms(percentile(sorted, 0.99D))
                    + ",max=" + ms(max)
                    + ",mean=" + fmt((double) sum / total / 1_000_000.0D);
        }

        private static long percentile(long[] sorted, double fraction) {
            int index = (int) Math.ceil(fraction * sorted.length) - 1;
            index = Math.max(0, Math.min(sorted.length - 1, index));
            return sorted[index];
        }
    }
}
