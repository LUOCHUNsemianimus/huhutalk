package com.huhutalk.client.render;

import com.huhutalk.client.voice.VoiceCallClient;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage;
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
 *       玩家小窗和实际渲染分支变化都会结束旧窗口并另起一段，避免跨条件混算。非视频页面的
 *       持续通话仍归 idle 窗口，但标签带 {@code call=none/dialing/active}（读现有
 *       {@link VoiceCallClient} 状态），不把有通话误记成无通话，也不把拨号/接通混成一段；</li>
 *   <li><b>逐路 Feed 尺寸</b>：每个固定 Feed（{@code video_call_maid}/{@code video_call_player}）
 *       在自己的离屏 pass 成功后单独记录实际 source world/输出靶宽高、裁切与是否借用主靶。
 *       逐路观测不决定 video 窗口归属，因此真实档双路同帧不会来回切同一诊断窗口；未成功出图的
 *       Feed 不产生该路观测；</li>
 *   <li><b>女仆新画面</b>：{@code VideoCallView} 中 {@code MAID.render} 成功返回的次数，
 *       重复 GUI 纹理 blit 与抛出异常的未完成离屏渲染都不计入；</li>
 *   <li><b>玩家路新画面</b>：性能档主画面或真实档玩家小窗的 {@code PLAYER.render} 成功返回次数；
 *       blit 与抛出异常的未完成离屏渲染都不计入；</li>
 *   <li><b>女仆离屏耗时</b>：包住该次 {@code MAID.render} 的墙钟时间（含该 Feed 的建靶/裁切
 *       配置，但<b>不含</b>其前面的 {@code MaidVideoCamera.probe} 前置挂点探针）；</li>
 *   <li><b>模式与档位</b>：video 窗口标签带 {@code mode=realistic/performance} 与
 *       {@code fps=...}，来自本帧同一份画面/帧率配置；</li>
 *   <li><b>实际渲染分支</b>：真实/性能档取 {@code SelfieCameraTarget} 当次
 *       {@code configureShaderCrop} 的真实分支，区分光影裁切、Iris 未启用直渲和主靶尺寸不足回退；
 *       极高性能前摄则由 {@link VideoCallPortrait} 直接记为 {@code portrait/entity-offscreen}，
 *       此时 worldTarget 就是 Feed 自己的输出靶，不借用主靶，也不表示性能或“真实模式”。</li>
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
    /** 两个固定 Feed 的逐路当前分支/尺寸；只为窗口内已成功出图的 Feed 保留一份，不缓存历史。 */
    private static final FeedPath MAID_PATH = new FeedPath(VideoCallView.FEED_MAID);
    private static final FeedPath PLAYER_PATH = new FeedPath(VideoCallView.FEED_PLAYER);

    /** 诊断靶序号：只在开启时递增；同一靶的创建与释放共用该序号。 */
    private static long nextTargetSerial;
    /** 已记录但尚未记录释放的靶数量；只随创建/释放变化，不做每帧统计。 */
    private static int activeTargets;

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
     * 不会被计成 idle，也不会让 idle 窗口每帧重建。非视频页面即使仍在通话，也按
     * {@code call=none/dialing/active} 另起 idle 段，不把有通话混进无通话样本。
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
            started = enterWindow(WindowKind.IDLE,
                    "scene=idle,world=" + worldLabel + ",call=" + callClass());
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
        enterWindow(WindowKind.VIDEO, windowLabel(uiSegment, playerPreview, renderPath));
    }

    /**
     * 同一 video 窗口入口，附带本帧实际世界渲染靶与输出靶尺寸。
     *
     * <p>直渲路径的世界渲染靶就是 Feed 自己的输出靶；Iris 裁切路径的世界渲染靶是本客户端
     * <b>不拥有</b>的真实主靶，只读取其已有宽高与裁切区域，不创建、不 resize、不做 GPU 查询。
     * 尺寸或分支变化会进入窗口标签并另起一段，避免把不同尺寸混进同一摘要。
     *
     * @param cropped       本帧是否走 Iris 中央裁切
     * @param worldWidth    实际承载世界渲染的靶宽（直渲为 Feed 靶，裁切为主靶）
     * @param worldHeight   实际承载世界渲染的靶高
     * @param outputWidth   最终视频输出靶宽
     * @param outputHeight  最终视频输出靶高
     * @param cropX/cropY/cropWidth/cropHeight 仅裁切路径有效的中央裁切区域
     */
    static void enterVideoWindow(String uiSegment, boolean playerPreview, String renderPath,
                                 boolean cropped, int worldWidth, int worldHeight,
                                 int outputWidth, int outputHeight,
                                 int cropX, int cropY, int cropWidth, int cropHeight) {
        if (!ENABLED) {
            return;
        }
        StringBuilder labelBuilder = new StringBuilder(windowLabel(uiSegment, playerPreview, renderPath));
        labelBuilder.append(",worldTarget=").append(worldWidth).append('x').append(worldHeight)
                .append(",worldOwner=").append(cropped ? "external-main" : "feed")
                .append(",outputTarget=").append(outputWidth).append('x').append(outputHeight);
        if (cropped) {
            labelBuilder.append(",crop=").append(cropX).append(',').append(cropY)
                    .append(',').append(cropWidth).append(',').append(cropHeight);
        }
        enterWindow(WindowKind.VIDEO, labelBuilder.toString());
    }

    /**
     * 记录一路 Feed 成功出图后的实际分支与尺寸。只按固定 Feed 标识更新一份当前状态：
     * 条件不变时除计数外不做任何日志或分配；变化时才输出一行，汇总时再各采样一行。
     * 尺寸来自本帧已实际用于渲染的靶字段，<b>不是</b>显存、留存或进程读数。
     *
     * @param feed          固定 Feed 标识，见 {@code VideoCallView.FEED_MAID/FEED_PLAYER}
     * @param renderPath    本帧实际分支（直渲/Iris 裁切/尺寸回退）
     * @param cropped       本帧是否借用真实主靶并中央裁切
     * @param worldWidth    实际承载世界渲染的靶宽
     * @param worldHeight   实际承载世界渲染的靶高
     * @param outputWidth   该 Feed 最终输出靶宽
     * @param outputHeight  该 Feed 最终输出靶高
     * @param cropX/cropY/cropWidth/cropHeight 裁切区域；非裁切路径传 0
     */
    static void recordFeedRendered(String feed, String renderPath, boolean cropped,
                                   int worldWidth, int worldHeight,
                                   int outputWidth, int outputHeight,
                                   int cropX, int cropY, int cropWidth, int cropHeight) {
        if (!ENABLED) {
            return;
        }
        // 只在当前有效的 video 诊断窗口内记录逐路成功状态；窗口外的复用出图
        //（例如玩家小窗不单独计段或窗口刚结束）不更新 Feed 状态，也不产生孤立观测。
        if (!windowActive || windowKind != WindowKind.VIDEO) {
            return;
        }
        FeedPath state = feedPath(feed);
        if (state == null) {
            return;
        }
        state.frames++;
        boolean changed = !state.initialized
                || state.cropped != cropped
                || !state.renderPath.equals(renderPath)
                || state.worldWidth != worldWidth
                || state.worldHeight != worldHeight
                || state.outputWidth != outputWidth
                || state.outputHeight != outputHeight
                || (cropped && (state.cropX != cropX || state.cropY != cropY
                || state.cropWidth != cropWidth || state.cropHeight != cropHeight));
        if (!changed) {
            return;
        }
        state.initialized = true;
        state.renderPath = renderPath;
        state.cropped = cropped;
        state.worldWidth = worldWidth;
        state.worldHeight = worldHeight;
        state.outputWidth = outputWidth;
        state.outputHeight = outputHeight;
        state.cropX = cropX;
        state.cropY = cropY;
        state.cropWidth = cropWidth;
        state.cropHeight = cropHeight;
        logFeedPath("change", state);
    }

    private static FeedPath feedPath(String feed) {
        if (VideoCallView.FEED_MAID.equals(feed)) {
            return MAID_PATH;
        }
        if (VideoCallView.FEED_PLAYER.equals(feed)) {
            return PLAYER_PATH;
        }
        return null;
    }

    /** 逐路日志只在条件变化或汇总采样时输出；明确尺寸来自渲染靶配置字段。 */
    private static void logFeedPath(String reason, FeedPath state) {
        LOGGER.info("[HuhuTalk/VideoMetrics] phase=feed-path window={} reason={} feed={} path={} "
                        + "cropped={} worldTarget={}x{} worldOwner={} outputTarget={}x{}{} "
                        + "frames={} note=renderedFeedTargets;notVram;notRetained",
                windowId, reason, state.feed, state.renderPath, state.cropped,
                state.worldWidth, state.worldHeight,
                state.cropped ? "external-main" : "feed",
                state.outputWidth, state.outputHeight,
                state.cropped
                        ? ",crop=" + state.cropX + ',' + state.cropY + ','
                        + state.cropWidth + ',' + state.cropHeight
                        : "",
                state.frames);
    }

    // Only the two named video feeds arm this render-thread trace. Stage events
    // delimit wall time including other listeners and driver waits, not GPU time.
    private static final StageTrace TRACE = ENABLED ? new StageTrace() : null;

    static void beginWorldPass(String feed, long start) {
        if (hasVideoWindow()) TRACE.begin(feed, windowId, start);
    }

    public static void onWorldStage(Stage stage) {
        if (!ENABLED || !TRACE.collecting) return;
        if (stage == Stage.AFTER_SKY) TRACE.mark(1, System.nanoTime());
        else if (stage == Stage.AFTER_SOLID_BLOCKS) TRACE.mark(2, System.nanoTime());
        else if (stage == Stage.AFTER_CUTOUT_BLOCKS) TRACE.mark(3, System.nanoTime());
        else if (stage == Stage.AFTER_ENTITIES) TRACE.mark(4, System.nanoTime());
        else if (stage == Stage.AFTER_BLOCK_ENTITIES) TRACE.mark(5, System.nanoTime());
        else if (stage == Stage.AFTER_PARTICLES) TRACE.mark(6, System.nanoTime());
        else if (stage == Stage.AFTER_WEATHER) TRACE.mark(7, System.nanoTime());
        else if (stage == Stage.AFTER_LEVEL) TRACE.mark(8, System.nanoTime());
    }

    static void finishWorldPass(long rendered, long output) {
        TRACE.finish(rendered, output);
    }

    static void commitWorldPass(String feed) {
        FeedPath path = feedPath(feed);
        if (path == null || !hasVideoWindow() || !TRACE.matches(feed, windowId)) return;
        path.world.add(TRACE.times[StageTrace.NAMES.length] - TRACE.times[0]);
        path.output.add(TRACE.outputNanos);
        if (TRACE.earlyLayers) path.earlyLayerFrames++;
        if (TRACE.invalid) {
            path.unordered++;
            return;
        }
        for (int i = 0; i < path.intervals.length; i++) {
            long elapsed = TRACE.interval(i);
            if (elapsed >= 0) path.intervals[i].add(elapsed);
        }
    }

    static void discardWorldPass() {
        TRACE.reset();
    }

    static void recordProbe(long elapsed) {
        if (hasVideoWindow()) MAID_PATH.probe.add(elapsed);
    }

    static final class StageTrace {
        static final String[] NAMES = {"throughSky", "throughSolid", "cutouts", "entities",
                "blockEntities", "throughParticles", "throughWeather", "throughLevel", "return"};
        private final long[] times = new long[NAMES.length + 1];
        private String feed;
        private long window, outputNanos;
        private int seen, last;
        private boolean collecting, invalid, earlyLayers;

        void begin(String name, long id, long start) {
            if (feed != null) {
                // Nested entry cannot safely be attributed to either camera.
                reset();
                return;
            }
            feed = name;
            window = id;
            collecting = true;
            invalid = false;
            earlyLayers = false;
            seen = 1;
            last = 0;
            times[0] = start;
        }

        void mark(int index, long now) {
            if (!collecting) return;
            // Shader shadow passes may emit terrain events before AFTER_SKY.
            // Without that boundary the main terrain layers cannot be identified.
            if (last == 0 && (index == 2 || index == 3)) {
                earlyLayers = true;
                return;
            }
            if (index <= last || now - times[last] < 0) invalid = true;
            times[index] = now;
            seen |= 1 << index;
            last = index;
        }

        void finish(long rendered, long output) {
            if (!collecting) return;
            mark(NAMES.length, rendered);
            outputNanos = output - rendered;
            collecting = false;
        }

        boolean matches(String name, long id) {
            return !collecting && name.equals(feed) && window == id;
        }

        long interval(int index) {
            // Require both adjacent boundaries. Do not fold missing work into the next bucket.
            if (invalid || feed == null || collecting || ((seen >> index) & 3) != 3) return -1L;
            return times[index + 1] - times[index];
        }

        void reset() {
            collecting = false;
            feed = null;
        }
    }

    private static void logFeedPaths(String reason) {
        if (MAID_PATH.initialized) {
            logFeedPath(reason, MAID_PATH);
        }
        if (PLAYER_PATH.initialized) {
            logFeedPath(reason, PLAYER_PATH);
        }
    }

    private static void clearFeedPaths() {
        MAID_PATH.clear();
        PLAYER_PATH.clear();
    }

    private static String windowLabel(String uiSegment, boolean playerPreview, String renderPath) {
        return "scene=video,world=" + worldLabel
                + ",ui=" + (uiSegment == null || uiSegment.isEmpty() ? "?" : uiSegment)
                + ",playerPreview=" + (playerPreview ? "on" : "off")
                + ",path=" + renderPath;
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

    /**
     * 记录一个视频渲染靶的真实创建。返回的序号必须在同一靶销毁时原样传回
     * {@link #recordTargetReleased}，使创建/释放可对账。关闭诊断时返回 0 且不建记录。
     *
     * @param kind  固定为 feed 名称，如 {@code video_call_maid}/{@code video_call_player}
     * @param depth 该靶是否带深度附件（与 {@code TextureTarget} 构造参数一致）
     */
    static long recordTargetCreated(String kind, int width, int height, boolean depth) {
        if (!ENABLED) {
            return 0L;
        }
        long serial = ++nextTargetSerial;
        activeTargets++;
        LOGGER.info("[HuhuTalk/VideoMetrics] phase=target-create serial={} kind={} "
                        + "size={}x{} depth={} activeTargets={}",
                serial, kind, width, height, depth, activeTargets);
        return serial;
    }

    /** 记录同一序号视频靶的真实释放；关闭诊断或序号为 0 时立即返回。 */
    static void recordTargetReleased(long serial, String kind, int width, int height,
                                     boolean depth, String reason) {
        if (!ENABLED || serial == 0L) {
            return;
        }
        if (activeTargets > 0) {
            activeTargets--;
        }
        LOGGER.info("[HuhuTalk/VideoMetrics] phase=target-release serial={} kind={} "
                        + "size={}x{} depth={} activeTargets={} reason={}",
                serial, kind, width, height, depth, activeTargets, reason);
    }

    /**
     * 非视频页面帧的通话分类：只读现有 {@link VoiceCallClient} 状态，区分无通话、拨号和已接通。
     * 不按语音轮次/子状态细分，避免诊断窗口随每轮对话抖动；也不把视频页当成另一种通话状态。
     */
    private static String callClass() {
        return switch (VoiceCallClient.status()) {
            case IDLE -> "none";
            case DIALING -> "dialing";
            case ACTIVE -> "active";
        };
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
        // 逐路观测跟随窗口：旧窗口已在 endWindow 汇总；新窗口只保留本窗实际出图的 Feed。
        clearFeedPaths();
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
        logHeapSnapshot(reason);
        // 汇总采样：只输出窗口内实际成功出过图的固定 Feed，条件未变化也不做额外统计。
        logFeedPaths(reason);
        MAID_PATH.logTimes(reason);
        PLAYER_PATH.logTimes(reason);
    }

    /**
     * Java 堆快照单独成行，只报 {@link Runtime} 的 used/committed。
     * 不强制 GC，因此 used 是采样时刻的实际占用；不声称 retained、进程 RSS 或显存。
     */
    private static void logHeapSnapshot(String reason) {
        Runtime runtime = Runtime.getRuntime();
        long committed = runtime.totalMemory();
        long used = committed - runtime.freeMemory();
        LOGGER.info("[HuhuTalk/VideoMetrics] phase=heap-snapshot window={} reason={} "
                        + "usedBytes={} committedBytes={} "
                        + "note=runtimeHeapUsed;notRetained;notProcessRss;notVram",
                windowId, reason, used, committed);
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String ms(long nanos) {
        return fmt(nanos / 1_000_000.0D);
    }

    /** 单个固定 Feed 的当前观测；只有固定两个实例，不按实体/历史增长。 */
    private static final class FeedPath {
        final String feed;
        final Samples world = ENABLED ? new Samples() : null;
        final Samples output = ENABLED ? new Samples() : null;
        final Samples probe;
        final Samples[] intervals = ENABLED ? new Samples[StageTrace.NAMES.length] : null;
        long unordered, earlyLayerFrames;
        boolean initialized;
        String renderPath = "";
        boolean cropped;
        int worldWidth;
        int worldHeight;
        int outputWidth;
        int outputHeight;
        int cropX;
        int cropY;
        int cropWidth;
        int cropHeight;
        long frames;

        FeedPath(String feed) {
            this.feed = feed;
            probe = ENABLED && VideoCallView.FEED_MAID.equals(feed) ? new Samples() : null;
            if (ENABLED) Arrays.setAll(intervals, i -> new Samples());
        }

        void logTimes(String reason) {
            if (ENABLED && world.total() > 0) {
                LOGGER.info("[HuhuTalk/VideoMetrics] phase=world-pass window={} reason={} feed={} worldMs({}) outputMs({})",
                        windowId, reason, feed, world.summary(), output.summary());
                for (int i = 0; i < intervals.length; i++) {
                    Samples sample = intervals[i];
                    LOGGER.info("[HuhuTalk/VideoMetrics] phase=stage window={} reason={} feed={} part={} unavailable={} unordered={} earlyLayerFrames={} ms({})",
                            windowId, reason, feed, StageTrace.NAMES[i], world.total() - sample.total(),
                            unordered, earlyLayerFrames, sample.summary());
                }
            }
            if (probe != null && probe.total() > 0) {
                LOGGER.info("[HuhuTalk/VideoMetrics] phase=probe window={} reason={} feed={} ms({})",
                        windowId, reason, feed, probe.summary());
            }
        }

        void clear() {
            if (ENABLED) {
                world.clear();
                output.clear();
                if (probe != null) probe.clear();
                for (Samples interval : intervals) interval.clear();
                unordered = 0L;
                earlyLayerFrames = 0L;
            }
            initialized = false;
            renderPath = "";
            cropped = false;
            worldWidth = 0;
            worldHeight = 0;
            outputWidth = 0;
            outputHeight = 0;
            cropX = 0;
            cropY = 0;
            cropWidth = 0;
            cropHeight = 0;
            frames = 0L;
        }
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
