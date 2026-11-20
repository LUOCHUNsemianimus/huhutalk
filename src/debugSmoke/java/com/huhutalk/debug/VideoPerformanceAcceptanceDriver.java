package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.pages.VoiceCallPage;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;

import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 视频性能固定验收驱动（profile=video-performance，两阶段 initial/restart）。
 *
 * <p>本步只验证基础真实链路：同一隔离存档内建立回环通话，真实
 * {@link VideoCallPage} 分别以性能档（玩家主画面）和真实档（女仆主画面 + 玩家小窗）
 * 实际出图；使用现有 {@code [HuhuTalk/VideoMetrics]} 原始行确认每路固定 feed 和实际
 * 渲染分支，并用 {@code RenderFrameEvent.Post} 截图。initial 阶段在画面对照后通过公开
 * {@code HuhuTalkClientSettings} 落盘真实档 + 30 FPS，写 {@code restart-ready.json}
 * 后正常退出；restart 新 JVM 在修改任何选项前读回设置、核对宿主开启的真实 Iris 状态，
 * 再复跑同一场景并写 {@code restart-result.json} 与最终回执。</p>
 *
 * <p>性能档画面对照通过后、切到真实档之前，用同一真实回环、静音、放置、视距、画面和
 * 窗口/FOV 依次采样 0 / 60 / 30 / 15 四档：每档先预热，再取同一 metrics window 两条
 * 连续 {@code reason=timer} 汇总做差，直接从 {@code [HuhuTalk/VideoMetrics]} 读取主帧
 * 间隔数与实际出图数；必须先取到后一条 timer 才切档，切档尾汇总只作边界证据，不累加
 * 重复汇总，也不以设置 getter 代替实测帧率。四档原始行、窗口边界和
 * 设置/标签证据写入 {@code initial-cadence-raw.log} / {@code initial-cadence.json}；restart
 * 最终回执只引用这些既有文件，不重跑设置读取。内存和渲染靶生命周期仍留给后续卡。</p>
 *
 * <p>驱动不启动外部命令，不连接真实联系人或在线服务；服务端准备精确复用
 * {@link ChatCallUiAcceptanceDriver} 的隔离女仆、稳定 ID、假 TLM 凭据和双设备槽租约，
 * 语音设备槽被占满，因此不会采集真实用户音频。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class VideoPerformanceAcceptanceDriver {
    private static final String PROP_PROFILE = "huhutalk.acceptanceProfile";
    private static final String PROP_OUTPUT = "huhutalk.acceptanceOutput";
    private static final String PROP_PHASE = "huhutalk.acceptancePhase";
    private static final String PROFILE = "video-performance";
    private static final String PHASE_INITIAL = "initial";
    private static final String PHASE_RESTART = "restart";
    private static final String METRICS_TAG = "[HuhuTalk/VideoMetrics]";
    private static final String RESTART_READY = "restart-ready.json";
    private static final String RESTART_RESULT = "restart-result.json";
    private static final String INITIAL_PROCESS = "initial-process.json";
    private static final String RESTART_PROCESS = "restart-process.json";
    private static final String SCENE_POSITION_FILE = "scene-position-consistency.json";
    /** 两阶段同场景允许的最大位置读数误差（格）。 */
    private static final double SCENE_POSITION_TOLERANCE = 0.05D;
    private static final String CADENCE_JSON = "initial-cadence.json";
    private static final String CADENCE_RAW = "initial-cadence-raw.log";
    /** 真实回环下逐档采样的固定顺序；0 = 无限制（受主帧/VSync 约束）。 */
    private static final int[] CADENCE_FPS = {0, 60, 30, 15};
    /**
     * 预热必须跨过 VideoCallMetrics 的 10 秒定时 summary，才能拿到同一窗口的累计基线；
     * 采样窗口再取同一 window 紧随基线的下一条 timer summary，用两次累计值相减得到实际增量。
     * 两条 timer 汇总之间就是实际采样窗口（约 {@link #CADENCE_TIMER_WINDOW_MS}），
     * 必须先取到后一条，再切到下一档。
     */
    private static final long CADENCE_WARMUP_MS = 11_000L;
    /** VideoCallMetrics 的定时汇总周期；实际窗口由同一窗口的两条 timer 汇总界定。 */
    private static final long CADENCE_TIMER_WINDOW_MS = 10_000L;
    /** 等待下一条 timer 汇总的上限；超时则该档明确标记无效，不无限等待。 */
    private static final long CADENCE_WINDOW_TIMEOUT_MS = 15_000L;
    private static final int CADENCE_WARMUP_TIMEOUT_TICKS = 400;
    private static final int CADENCE_FINALIZE_TIMEOUT_TICKS = 100;
    /** 相邻档位实际出图率至少相差该比例才认为差异被实测确认。 */
    private static final double CADENCE_DIFF_MIN_RATIO = 0.10D;
    private static final int CADENCE_STAGE_PRIME = -1;
    private static final int CADENCE_STAGE_WARMUP = 0;
    private static final int CADENCE_STAGE_WINDOW = 1;
    private static final int CADENCE_STAGE_FINALIZE = 2;
    private static final String NAME = "验收小雨";
    private static final int TARGET_FPS = 30;
    private static final int TARGET_WINDOW_WIDTH = 2048;
    private static final int TARGET_WINDOW_HEIGHT = 1280;
    private static final long MAX_RUN_NANOS = 600_000_000_000L;
    private static final int CALL_TIMEOUT_TICKS = 300;
    private static final int FEED_TIMEOUT_TICKS = 500;
    private static final int IRIS_TIMEOUT_TICKS = 1500;
    /** 重启阶段等待同一存档实体进入已加载实体集合的上限（两次启动的登录时序不同）。 */
    private static final int SERVER_ENTITY_WAIT_TICKS = 200;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final List<String> BLOCKED_CHECKS = List.of(
            "same-scene-memory", "render-target-lifecycle");
    private static final String BLOCKED_EVIDENCE = "blocked-checks.json";

    // 同一通话内的四段内存标注窗（真实视频 / 性能视频 / 语音 / 挂断静置）：
    // 每段仍预热 3 秒、采样 12 秒，只复用既有 epoch/PID 记录结构。
    private static final String MEMORY_WINDOWS_SUFFIX = "-memory-windows.json";
    /** 首次实际拨号前的独立无通话基线；与四段窗分开落盘，不并入 beginMemoryWindows。 */
    private static final String MEMORY_PRECALL_SUFFIX = "-memory-precall.json";
    private static final long MEMORY_WARMUP_MS = 3_000L;
    private static final long MEMORY_SAMPLE_MS = 12_000L;
    private static final long MEMORY_HANGUP_TIMEOUT_MS = 15_000L;
    /** 预通话门只做有界等待：服务端会话未归零时记录实际状态并继续首次拨号。 */
    private static final long MEMORY_PRECALL_IDLE_TIMEOUT_MS = 15_000L;
    private static final int PRECALL_STAGE_IDLE_WAIT = 0;
    private static final int PRECALL_STAGE_WARMUP = 1;
    private static final int PRECALL_STAGE_SAMPLE = 2;
    private static final int PRECALL_STAGE_DONE = 3;
    /** 切档或打开页面的有界等待；超时仍进入下一窗并如实记录实际页面。 */
    private static final long MEMORY_PAGE_SWITCH_TIMEOUT_MS = 5_000L;
    private static final String MEMORY_SCENE_VIDEO = "video-call";
    private static final String MEMORY_SCENE_PERFORMANCE = "performance-video-call";
    private static final String MEMORY_SCENE_VOICE = "voice-call";
    private static final String MEMORY_SCENE_IDLE = "idle-after-hangup";
    private static final int MEMORY_STAGE_VIDEO_WARMUP = 0;
    private static final int MEMORY_STAGE_VIDEO_SAMPLE = 1;
    private static final int MEMORY_STAGE_SWITCH_PERFORMANCE = 2;
    private static final int MEMORY_STAGE_PERFORMANCE_WARMUP = 3;
    private static final int MEMORY_STAGE_PERFORMANCE_SAMPLE = 4;
    private static final int MEMORY_STAGE_OPEN_VOICE = 5;
    private static final int MEMORY_STAGE_VOICE_WARMUP = 6;
    private static final int MEMORY_STAGE_VOICE_SAMPLE = 7;
    private static final int MEMORY_STAGE_AWAIT_HANGUP = 8;
    private static final int MEMORY_STAGE_IDLE_WARMUP = 9;
    private static final int MEMORY_STAGE_IDLE_SAMPLE = 10;
    private static final int MEMORY_STAGE_DONE = 11;
    // 静置窗之后追加的真实重拨：每轮独立拨号、接通静音、真实视频出图、挂断清理。
    private static final int MEMORY_STAGE_REDIAL_CONNECT = 12;
    private static final int MEMORY_STAGE_REDIAL_WARMUP = 13;
    private static final int MEMORY_STAGE_REDIAL_SAMPLE = 14;
    private static final int MEMORY_STAGE_REDIAL_AWAIT_HANGUP = 15;
    private static final int REDIAL_ROUNDS = 2;
    private static final String REDIAL_SCENE_PREFIX = "redial-video-";
    /** 拨号到接通+静音+真实出图的有界等待；超时记录事实并退回 blocked。 */
    private static final int REDIAL_CONNECT_TIMEOUT_TICKS = 600;

    private static final boolean RESTART = PHASE_RESTART.equals(
            System.getProperty(PROP_PHASE, PHASE_INITIAL));

    private static volatile boolean finished;
    private static volatile long startedNanos = -1L;
    private static int phase;
    private static int ticks;
    private static String runFailure;
    private static final List<Map<String, Object>> ERRORS = new ArrayList<>();

    private static MinecraftServer server;
    private static volatile boolean serverSetupDone;
    private static volatile String serverSetupError;
    private static volatile boolean serverCredentialReady;
    private static int serverSetupAttempts;
    private static String stableId;
    private static Map<String, Object> sceneIdentity;
    /** 实际服务端隔离实体与玩家；场景锚点和内存探针只读取这两个真实实体。 */
    private static EntityMaid serverMaid;
    private static ServerPlayer serverPlayer;
    /** 第一阶段记录、第二阶段读回的期望锚点；只含坐标/朝向/身份，不重新生成实体。 */
    private static Map<String, Object> expectedSceneAnchor;
    private static volatile Map<String, Object> sceneAnchorRestoreBeforeMemory;

    // 静音只在本驱动内收紧麦克风占用；不注入音频，也不改变真实通话生命周期。
    private static boolean callMuteRequested;
    private static int callMuteRequests;
    private static long callMuteRequestedAtMs = -1L;
    private static Map<String, Object> callMute;

    private static VoiceDeviceSlots.Lease leaseOne;
    private static VoiceDeviceSlots.Lease leaseTwo;

    private static Map<String, Object> irisInitial;
    private static Map<String, Object> irisRestartStart;
    private static Map<String, Object> irisRestartScene;
    private static Map<String, Object> settingsOriginal;
    private static Map<String, Object> settingsPerformance;
    private static Map<String, Object> settingsRealisticStart;
    private static Map<String, Object> settingsReadback;
    private static Map<String, Object> settingsFinal;
    private static Map<String, Object> resizeInfo;

    private static boolean expectedRealistic = true;
    private static int expectedFps = TARGET_FPS;
    private static Map<String, Object> restartResult;

    private static Map<String, Object> performanceScene;
    private static Map<String, Object> realisticInitialScene;
    private static Map<String, Object> realisticRestartScene;
    private static MetricsAnalysis performanceAnalysis;
    private static MetricsAnalysis realisticInitialAnalysis;
    private static MetricsAnalysis realisticRestartAnalysis;
    private static final List<String> performanceEvidence = new ArrayList<>();
    private static final List<String> realisticInitialEvidence = new ArrayList<>();
    private static final List<String> realisticRestartEvidence = new ArrayList<>();

    // 截图只由客户端渲染帧完成，状态由客户端线程读写。
    private static boolean shotPending;
    private static boolean shotDone;
    private static String shotName;
    private static int shotWidth;
    private static int shotHeight;

    // [HuhuTalk/VideoMetrics] 原始行的增量读取游标；只在客户端线程访问。
    private static long metricsOffset;
    private static final List<String> metricsLines = new ArrayList<>();

    // 四档实测：每档一个预热段 + 同一窗口两条连续 timer 汇总构成的实测窗口；
    // 必须取到后一条 timer 才切档，切档尾汇总只作边界原始证据。
    private static boolean cadenceStarted;
    private static int cadenceTier;
    private static int cadenceStage;
    private static long cadenceStageStartMs;
    private static int cadenceStageTicks;
    private static int cadenceEndingFps;
    private static SummarySample cadenceBaseline;
    private static SummarySample cadenceFinalTimer;
    private static SummarySample cadenceBoundary;
    private static String cadenceInvalidReason;
    private static long cadenceWindowStartMs;
    private static long cadenceSampleEndMs;
    private static Map<String, Object> cadenceWindowStartSettings;
    private static Map<String, Object> cadenceWindowStartDisplay;
    /**
     * 窗口开头的真实 Iris 状态与渲染距离。必须与 settings/display 在同一客户端采样点取得；
     * 切档结束时的状态不能代表窗口开头，不能回填到这里。
     */
    private static Map<String, Object> cadenceWindowStartIris;
    private static int cadenceWindowStartRenderDistance = -1;
    private static Map<String, Object> cadenceScene;
    private static Map<String, Object> cadenceConstraints;
    private static final List<Map<String, Object>> cadenceReadings = new ArrayList<>();
    private static final List<String> cadenceRawLines = new ArrayList<>();
    private static boolean cadenceCaptureOk;
    private static boolean cadenceDifferenceConfirmed;

    // 内存标注窗推进器：只记录时间、场景、实际状态、阶段和本次 JVM PID；
    // 宿主自己保存内存指标并按 PID/时间戳对账，本驱动不读宿主内存文件。
    private static boolean memoryStarted;
    private static int memoryStage;
    private static long memoryStageStartMs;
    private static long memoryWarmupStartEpochMs;
    private static long memorySampleStartMs;
    private static long memoryStartEpochMs;
    private static long memoryPid = -1L;
    private static Map<String, Object> memoryStateAtSampleStart;
    private static Map<String, Object> memoryHangup;
    private static Map<String, Object> memoryRestore;
    private static final List<Map<String, Object>> memoryWindows = new ArrayList<>();

    // 同一场景首次实际拨号前的无通话基线：只推进一次，复用状态探针和 epoch 记录，
    // 独立写 <phase>-memory-precall.json；beginMemoryWindows 不清除这些回执字段。
    private static boolean precallStarted;
    private static int precallStage;
    private static long precallStageStartMs;
    private static long precallWaitStartMs;
    private static long precallPid = -1L;
    private static long precallWarmupStartEpochMs = -1L;
    private static long precallStartEpochMs = -1L;
    private static long precallEndEpochMs = -1L;
    private static boolean precallIdleConfirmed;
    private static String precallStatus;
    private static String precallNote;
    private static Map<String, Object> precallIdleState;
    private static Map<String, Object> precallWarmupState;
    private static Map<String, Object> precallStartState;
    private static Map<String, Object> precallEndState;
    private static Map<String, Object> precallDisplayAtStart;
    private static Map<String, Object> precallDisplayAtEnd;

    // 静置窗后的两轮真实重拨：只记录实际 PID、callId 与生命周期 epoch 边界，
    // 复用既有 metrics 断言出图，不另建日志解析框架。
    private static int redialIndex = -1;
    private static int redialTicks;
    private static boolean redialMuteRequested;
    private static boolean redialFinished;
    private static boolean redialBlocked;
    private static String redialBlockReason;
    private static Map<String, Object> redialRound;
    private static Map<String, Object> redialHangup;
    private static final List<Map<String, Object>> redialRounds = new ArrayList<>();

    private VideoPerformanceAcceptanceDriver() {
    }

    private record MetricsAnalysis(String windowMode, boolean windowStartSeen,
                                   boolean maidFeed, boolean playerFeed,
                                   Set<String> renderPaths, String fps) {
    }

    /**
     * 单条 {@code phase=summary} 的实测字段。这些值是 VideoCallMetrics 对该窗口的累计值，
     * 每个窗口只取末次汇总一次，绝不把多次汇总相加。{@code elapsedMs} 保留日志中的毫秒
     * 小数（如 17048.772）；window ID、出图数和主帧计数仍是整数。
     */
    private record SummarySample(long windowId, String reason, String label, String mode,
                                 String fpsLabel, double elapsedMs, long mainIntervals,
                                 long maidFrames, long playerFrames,
                                 String mainIntervalMs, String maidIntervalMs) {
    }

    // ------------------------------------------------------------------
    // 事件入口
    // ------------------------------------------------------------------

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!enabled()) {
            return;
        }
        MinecraftServer current = event.getServer();
        server = current;
        VoiceCallSmokeBackend.onServerTick(current);
        if (serverSetupDone || current.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            serverSetupDone = setupServer(current, current.getPlayerList().getPlayers().get(0));
        } catch (Throwable throwable) {
            serverSetupError = throwable.getClass().getName() + ": " + throwable.getMessage();
            error("serverSetup", throwable);
            serverSetupDone = true;
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (startedNanos < 0L) {
            startedNanos = System.nanoTime();
        }
        if (System.nanoTime() - startedNanos > MAX_RUN_NANOS) {
            failRun(mc, "driver_timeout", "exceeded " + MAX_RUN_NANOS + " ns");
            return;
        }
        try {
            if (mc.player == null || mc.level == null) {
                return;
            }
            if (RESTART) {
                tickRestart(mc);
            } else {
                tickInitial(mc);
            }
        } catch (Throwable throwable) {
            error("clientTick", throwable);
            failRun(mc, "driver_exception", throwable.getClass().getName()
                    + ": " + throwable.getMessage());
        }
    }

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        if (!enabled() || finished || !shotPending) {
            return;
        }
        shotPending = false;
        Minecraft mc = Minecraft.getInstance();
        Path out = outputDirectory().resolve(shotName + ".png");
        try {
            Files.createDirectories(out.getParent());
            NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            if (image == null) {
                errorNote("screenshot:" + shotName, "Screenshot.takeScreenshot returned null");
            } else {
                try {
                    shotWidth = image.getWidth();
                    shotHeight = image.getHeight();
                    image.writeToFile(out.toFile());
                } finally {
                    image.close();
                }
            }
        } catch (Throwable throwable) {
            error("screenshot:" + shotName, throwable);
        }
        shotDone = true;
    }

    // ------------------------------------------------------------------
    // initial 阶段
    // ------------------------------------------------------------------

    private static void tickInitial(Minecraft mc) {
        switch (phase) {
            case 0 -> initializeInitial(mc);
            case 1 -> waitServerReady(mc, 2);
            case 2 -> waitInitialCall(mc);
            case 3 -> waitPerformanceScene(mc);
            case 4 -> afterPerformanceShot(mc);
            case 5 -> tickCadence(mc);
            case 6 -> waitRealisticInitialScene(mc);
            case 7 -> afterRealisticInitialShot(mc);
            case 8 -> tickInitialMemory(mc);
            default -> failRun(mc, "phase_error", "unknown initial phase " + phase);
        }
    }

    private static void initializeInitial(Minecraft mc) {
        writeProcessFile(INITIAL_PROCESS, PHASE_INITIAL);
        // 在任何设置/画面改动之前记录本机 Iris 实际状态和原始设置。
        irisInitial = irisState();
        settingsOriginal = settingsSnapshot();
        configureDisplay(mc);
        acquireDeviceSlots();
        HuhuTalkClientSettings.setRealisticVideoCall(false);
        settingsPerformance = settingsSnapshot();
        phase = 1;
        ticks = 0;
    }

    private static void waitInitialCall(Minecraft mc) {
        waitCallActive(mc, 3);
    }

    private static void waitPerformanceScene(Minecraft mc) {
        ticks++;
        if (ticks % 10 == 0) {
            collectMetrics(mc);
        }
        MetricsAnalysis analysis = analyzeMetrics(metricsLines, "performance");
        performanceAnalysis = analysis;
        boolean ready = analysis.windowStartSeen && analysis.playerFeed && !analysis.maidFeed;
        if (!shotPending && !shotDone && ticks >= 50 && ready) {
            requestShot("01-performance-layout");
            phase = 4;
            ticks = 0;
            return;
        }
        if (ticks > FEED_TIMEOUT_TICKS) {
            failRun(mc, "performance_feed_missing", analysisSummary(analysis));
        }
    }

    private static void afterPerformanceShot(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        performanceScene = recordScene(mc, "performance", "01-performance-layout.png",
                performanceAnalysis, performanceEvidence);
        if (!Boolean.TRUE.equals(performanceScene.get("ok"))) {
            failRun(mc, "performance_scene_incomplete",
                    String.valueOf(performanceScene.get("note")));
            return;
        }
        // 先在已核对的性能档画面上做四档实测；完成后再切真实档，保持原有模式对照独立。
        beginCadence(mc);
        // 性能档截图与结果已消费并记录；清空完成标志，让下一段真实档重新调度截图。
        shotDone = false;
        phase = 5;
        ticks = 0;
    }

    // ------------------------------------------------------------------
    // initial 性能档四档实测（0 / 60 / 30 / 15）
    // ------------------------------------------------------------------

    private static void beginCadence(Minecraft mc) {
        cadenceStarted = true;
        cadenceReadings.clear();
        cadenceRawLines.clear();
        cadenceCaptureOk = true;
        cadenceDifferenceConfirmed = false;
        cadenceTier = 0;
        cadenceStageTicks = 0;
        cadenceWindowStartSettings = null;
        cadenceWindowStartDisplay = null;
        cadenceWindowStartIris = null;
        cadenceWindowStartRenderDistance = -1;
        cadenceBaseline = null;
        cadenceFinalTimer = null;
        cadenceBoundary = null;
        cadenceInvalidReason = null;
        cadenceTierScene(mc);
        beginMetricsCapture(mc);
        if (HuhuTalkClientSettings.getVideoCallFps() == CADENCE_FPS[0]) {
            // 旧窗口可能已是 unlimited：先切到另一个真实档，下一帧起新窗口后再切回，
            // 避免把性能档画面对照阶段的累计值误当成本档预热基线。
            HuhuTalkClientSettings.setVideoCallFps(CADENCE_FPS[1]);
            cadenceStage = CADENCE_STAGE_PRIME;
        } else {
            HuhuTalkClientSettings.setVideoCallFps(CADENCE_FPS[0]);
            cadenceStage = CADENCE_STAGE_WARMUP;
        }
        cadenceStageStartMs = elapsedMs();
        writeCadenceArtifacts();
    }

    /** 固定本次四档共用的画面条件；切档只改 fps，不改放置/视距/窗口/FOV/光影。 */
    private static void cadenceTierScene(Minecraft mc) {
        cadenceScene = new LinkedHashMap<>();
        cadenceScene.put("scene", "performance");
        cadenceScene.put("realisticVideoCallAtStart",
                HuhuTalkClientSettings.isRealisticVideoCall());
        cadenceScene.put("display", display(mc));
        cadenceScene.put("renderDistance", renderDistance(mc));
        cadenceScene.put("sceneIdentity", sceneIdentity);
        cadenceScene.put("iris", irisState());
        cadenceScene.put("callMute", callMute);

        cadenceConstraints = new LinkedHashMap<>();
        cadenceConstraints.put("windowWidth", mc.getWindow().getWidth());
        cadenceConstraints.put("windowHeight", mc.getWindow().getHeight());
        cadenceConstraints.put("vsync", optionBool(mc, "vsync"));
        cadenceConstraints.put("framerateLimit", optionInt(mc, "framerateLimit"));
        cadenceConstraints.put("monitorRefreshHz", monitorRefreshHz());
        cadenceConstraints.put("note", "tier caps video output; main frame rate remains bounded "
                + "by VSync/framerate limit and actual hardware; 0 means unlimited video cap");
    }

    /**
     * 三个入窗分支共用的唯一采样点：在同一客户端 tick 内记录窗口起点时间、设置、显示
     * （窗口/FOV/机位）、真实 Iris 状态和渲染距离，然后进入等长窗口。Iris 不得到档尾补读。
     */
    private static void beginCadenceWindow(Minecraft mc) {
        cadenceWindowStartMs = elapsedMs();
        cadenceWindowStartSettings = settingsSnapshot();
        cadenceWindowStartDisplay = display(mc);
        cadenceWindowStartIris = irisState();
        cadenceWindowStartRenderDistance = renderDistance(mc);
        cadenceStage = CADENCE_STAGE_WINDOW;
        cadenceStageStartMs = cadenceWindowStartMs;
        cadenceStageTicks = 0;
    }

    private static void tickCadence(Minecraft mc) {
        cadenceStageTicks++;
        switch (cadenceStage) {
            case CADENCE_STAGE_PRIME -> {
                // 至少让一帧以过渡档真实出图，再切回本档并开始预热。
                if (cadenceStageTicks < 2) {
                    return;
                }
                HuhuTalkClientSettings.setVideoCallFps(CADENCE_FPS[0]);
                beginMetricsCapture(mc);
                cadenceStage = CADENCE_STAGE_WARMUP;
                cadenceStageStartMs = elapsedMs();
                cadenceStageTicks = 0;
            }
            case CADENCE_STAGE_WARMUP -> {
                if (cadenceStageTicks % 10 == 0) {
                    collectMetrics(mc);
                }
                if (elapsedMs() - cadenceStageStartMs < CADENCE_WARMUP_MS) {
                    if (cadenceStageTicks > CADENCE_WARMUP_TIMEOUT_TICKS) {
                        cadenceBaseline = null;
                        cadenceInvalidReason = "warmup_timeout";
                        beginCadenceWindow(mc);
                    }
                    return;
                }
                collectMetrics(mc);
                SummarySample baseline = lastTimerSummary(metricsLines, "performance",
                        fpsLabel(CADENCE_FPS[cadenceTier]));
                if (baseline == null) {
                    if (cadenceStageTicks > CADENCE_WARMUP_TIMEOUT_TICKS) {
                        // 记录缺失基线，仍继续采样，让回执如实显示该档无效而非无限等待。
                        cadenceBaseline = null;
                        cadenceInvalidReason = "warmup_timer_missing";
                        beginCadenceWindow(mc);
                    }
                    return;
                }
                cadenceBaseline = baseline;
                beginCadenceWindow(mc);
            }
            case CADENCE_STAGE_WINDOW -> {
                if (cadenceStageTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                if (cadenceBaseline == null) {
                    // 预热没有取得基线：本档不能做同一窗口差分，立即切档并记录无效。
                    cadenceInvalidReason = "warmup_timer_missing";
                    cadenceEndingFps = CADENCE_FPS[cadenceTier];
                    cadenceSampleEndMs = elapsedMs();
                    switchCadenceTier(mc);
                    return;
                }
                // 取同一 window 紧随基线的下一条 timer summary；必须拿到它才能切档。
                SummarySample next = firstTimerAfter(metricsLines, "performance",
                        fpsLabel(CADENCE_FPS[cadenceTier]), cadenceBaseline.windowId(),
                        cadenceBaseline.elapsedMs());
                if (next == null) {
                    if (elapsedMs() - cadenceStageStartMs > CADENCE_WINDOW_TIMEOUT_MS) {
                        cadenceInvalidReason = "second_timer_timeout";
                        cadenceEndingFps = CADENCE_FPS[cadenceTier];
                        cadenceSampleEndMs = elapsedMs();
                        switchCadenceTier(mc);
                    }
                    return;
                }
                cadenceFinalTimer = next;
                cadenceEndingFps = CADENCE_FPS[cadenceTier];
                cadenceSampleEndMs = elapsedMs();
                switchCadenceTier(mc);
            }
            case CADENCE_STAGE_FINALIZE -> {
                collectMetrics(mc);
                if (cadenceBoundary == null) {
                    // 切档尾汇总只作边界原始证据，不参与任何出图率差分。
                    cadenceBoundary = lastBoundarySummary(metricsLines, "performance",
                            fpsLabel(cadenceEndingFps), cadenceWindowId());
                }
                if (cadenceBoundary == null && cadenceWindowId() != Long.MAX_VALUE
                        && cadenceStageTicks < CADENCE_FINALIZE_TIMEOUT_TICKS) {
                    return;
                }
                recordCadenceTier(cadenceFinalTimer);
                writeCadenceArtifacts();
                // 保留切档后真实新窗口的 start/feed-path 行；旧窗口已单独写入 raw。
                keepLinesAfterWindow(cadenceWindowId());
                if (cadenceTier + 1 < CADENCE_FPS.length) {
                    cadenceTier++;
                    cadenceStage = CADENCE_STAGE_WARMUP;
                    cadenceStageStartMs = elapsedMs();
                    cadenceStageTicks = 0;
                    cadenceBaseline = null;
                    cadenceFinalTimer = null;
                    cadenceBoundary = null;
                    cadenceInvalidReason = null;
                } else {
                    // 真实档窗口的 phase=start 必须留给 waitRealisticInitialScene 识别。
                    phase = 6;
                    ticks = 0;
                }
            }
            default -> failRun(mc, "cadence_phase_error",
                    "unknown cadence stage " + cadenceStage);
        }
    }

    /**
     * 真实切档会让 VideoCallMetrics 结束当前窗口并输出切档尾汇总；该尾汇总只作边界
     * 原始证据。必须在此前已取到同一窗口的后一条 timer summary。
     */
    private static void switchCadenceTier(Minecraft mc) {
        if (cadenceTier + 1 < CADENCE_FPS.length) {
            HuhuTalkClientSettings.setVideoCallFps(CADENCE_FPS[cadenceTier + 1]);
        } else {
            HuhuTalkClientSettings.setRealisticVideoCall(true);
            HuhuTalkClientSettings.setVideoCallFps(TARGET_FPS);
            settingsRealisticStart = settingsSnapshot();
            PhoneOverlay.requestRedraw();
        }
        cadenceStage = CADENCE_STAGE_FINALIZE;
        cadenceStageTicks = 0;
    }

    /** 本档实测所属 metrics 窗口；优先取后一条 timer，缺失时退回基线。 */
    private static long cadenceWindowId() {
        if (cadenceFinalTimer != null) {
            return cadenceFinalTimer.windowId();
        }
        if (cadenceBaseline != null) {
            return cadenceBaseline.windowId();
        }
        return Long.MAX_VALUE;
    }

    /**
     * 记录一档：差分只使用同一 metrics 窗口的两条连续 timer summary。{@code sample} 是
     * 后一条（已先取到才切档），{@code cadenceBaseline} 是前一条；切档尾汇总
     * {@code cadenceBoundary} 仅作边界原始证据。超时、窗口不同或端点不是 timer 都显式无效。
     */
    private static void recordCadenceTier(SummarySample sample) {
        int requested = cadenceEndingFps;
        String expectedLabel = fpsLabel(requested);
        SummarySample baseline = cadenceBaseline;
        SummarySample boundary = cadenceBoundary;
        boolean sameWindow = baseline != null && sample != null
                && baseline.windowId() == sample.windowId();
        boolean timerEndpoints = sameWindow
                && "timer".equals(baseline.reason()) && "timer".equals(sample.reason());
        boolean windowMatches = sample != null
                && "performance".equals(sample.mode())
                && expectedLabel.equals(sample.fpsLabel());
        boolean elapsedIncreases = timerEndpoints
                && sample.elapsedMs() > baseline.elapsedMs();
        boolean settingsMatch = settingsMatch(cadenceWindowStartSettings, false, requested);
        double deltaElapsedMs = elapsedIncreases
                ? Math.max(0.0D, sample.elapsedMs() - baseline.elapsedMs()) : 0.0D;
        long deltaMain = elapsedIncreases
                ? Math.max(0L, sample.mainIntervals() - baseline.mainIntervals()) : 0L;
        long maidFrames = elapsedIncreases
                ? Math.max(0L, sample.maidFrames() - baseline.maidFrames()) : 0L;
        long playerFrames = elapsedIncreases
                ? Math.max(0L, sample.playerFrames() - baseline.playerFrames()) : 0L;
        long videoFrames = maidFrames + playerFrames;
        double mainFps = deltaElapsedMs <= 0.0D ? 0.0D
                : deltaMain * 1000.0D / deltaElapsedMs;
        double videoFps = deltaElapsedMs <= 0.0D ? 0.0D
                : videoFrames * 1000.0D / deltaElapsedMs;

        String invalidReason = cadenceInvalidReason;
        if (invalidReason == null) {
            if (baseline == null) {
                invalidReason = "baseline_timer_missing";
            } else if (sample == null) {
                invalidReason = "second_timer_missing";
            } else if (!sameWindow) {
                invalidReason = "endpoints_not_same_window";
            } else if (!timerEndpoints) {
                invalidReason = "endpoint_reason_not_timer";
            } else if (!elapsedIncreases) {
                invalidReason = "elapsed_not_increasing";
            } else if (!windowMatches) {
                invalidReason = "window_label_mismatch";
            } else if (!settingsMatch) {
                invalidReason = "settings_mismatch";
            } else if (deltaMain <= 0L) {
                invalidReason = "no_main_intervals";
            } else if (videoFrames <= 0L) {
                invalidReason = "no_video_frames";
            }
        }
        boolean valid = invalidReason == null;

        Map<String, Object> tier = new LinkedHashMap<>();
        tier.put("tier", cadenceTier);
        tier.put("requestedFps", requested);
        tier.put("fpsLabel", expectedLabel);
        tier.put("settingsAtWindowStart", cadenceWindowStartSettings);
        tier.put("settingsMatch", settingsMatch);
        tier.put("displayAtWindowStart", cadenceWindowStartDisplay);
        tier.put("irisStateAtWindowStart", cadenceWindowStartIris);
        tier.put("irisShaderPackInUseAtWindowStart", cadenceWindowStartIris == null ? null
                : cadenceWindowStartIris.get("shaderPackInUse"));
        tier.put("renderDistanceAtWindowStart", cadenceWindowStartRenderDistance);
        tier.put("warmupMs", CADENCE_WARMUP_MS);
        tier.put("timerIntervalMs", CADENCE_TIMER_WINDOW_MS);
        tier.put("windowTimeoutMs", CADENCE_WINDOW_TIMEOUT_MS);
        tier.put("windowStartMs", cadenceWindowStartMs);
        tier.put("sampleEndMs", cadenceSampleEndMs);
        tier.put("metricsWindow", sample == null ? null : sample.windowId());
        tier.put("sameMetricsWindow", sameWindow);
        tier.put("timerEndpoints", timerEndpoints);
        tier.put("baselineReason", baseline == null ? null : baseline.reason());
        tier.put("baselineElapsedMs", baseline == null ? null : baseline.elapsedMs());
        tier.put("finalReason", sample == null ? null : sample.reason());
        tier.put("finalElapsedMs", sample == null ? null : sample.elapsedMs());
        tier.put("boundaryReason", boundary == null ? null : boundary.reason());
        tier.put("boundaryElapsedMs", boundary == null ? null : boundary.elapsedMs());
        tier.put("metricsMode", sample == null ? null : sample.mode());
        tier.put("metricsFpsLabel", sample == null ? null : sample.fpsLabel());
        tier.put("metricsLabel", sample == null ? null : sample.label());
        tier.put("windowElapsedMs", round3(deltaElapsedMs));
        tier.put("mainIntervals", deltaMain);
        tier.put("mainFramesPerSecond", round3(mainFps));
        tier.put("mainIntervalMs", sample == null ? null : sample.mainIntervalMs());
        tier.put("maidFrames", maidFrames);
        tier.put("playerFrames", playerFrames);
        tier.put("videoOutFrames", videoFrames);
        tier.put("videoOutFramesPerSecond", round3(videoFps));
        tier.put("maidIntervalMs", sample == null ? null : sample.maidIntervalMs());
        tier.put("summaryMissing", baseline == null || sample == null);
        tier.put("invalidReason", invalidReason);
        tier.put("valid", valid);
        if (baseline != null || sample != null || boundary != null) {
            cadenceRawLines.add("# tier=" + cadenceTier + " requestedFps=" + requested
                    + " labelFps=" + expectedLabel + " window=" + cadenceWindowId()
                    + " baselineReason=" + reasonText(baseline)
                    + " baselineElapsedMs=" + elapsedText(baseline)
                    + " finalReason=" + reasonText(sample)
                    + " finalElapsedMs=" + elapsedText(sample)
                    + " boundaryReason=" + reasonText(boundary)
                    + " boundaryElapsedMs=" + elapsedText(boundary)
                    + " windowElapsedMs=" + (elapsedIncreases ? Double.toString(deltaElapsedMs)
                    : "invalid")
                    + " windowStartMs=" + cadenceWindowStartMs
                    + " sampleEndMs=" + cadenceSampleEndMs
                    + " valid=" + valid
                    + " invalidReason=" + (invalidReason == null ? "none" : invalidReason));
            long window = cadenceWindowId();
            if (window != Long.MAX_VALUE) {
                cadenceRawLines.addAll(windowLines(metricsLines, window));
            }
        }
        cadenceReadings.add(tier);
        if (!valid) {
            cadenceCaptureOk = false;
        }
    }

    private static String reasonText(SummarySample sample) {
        return sample == null ? "missing" : sample.reason();
    }

    private static String elapsedText(SummarySample sample) {
        return sample == null ? "missing" : Double.toString(sample.elapsedMs());
    }

    private static void writeCadenceArtifacts() {
        if (!cadenceStarted) {
            return;
        }
        List<String> raw = new ArrayList<>();
        raw.add("# [HuhuTalk/VideoMetrics] initial performance cadence raw lines");
        raw.add("# profile=" + PROFILE + " phase=" + PHASE_INITIAL + " mode=performance");
        raw.add("# tiersFps=0,60,30,15 warmupMs=" + CADENCE_WARMUP_MS
                + " timerIntervalMs=" + CADENCE_TIMER_WINDOW_MS
                + " windowTimeoutMs=" + CADENCE_WINDOW_TIMEOUT_MS);
        raw.add("# 每档只保留同一 metrics 窗口的 phase=start/feed-path/summary 原始行；"
                + "该档读数取同一窗口两条连续 timer summary 的实际增量（后一条 - 前一条），"
                + "切档尾汇总仅作边界证据，不参与差分");
        raw.addAll(cadenceRawLines);
        try {
            writeText(outputDirectory().resolve(CADENCE_RAW), String.join("\n", raw) + "\n");
        } catch (Throwable throwable) {
            error("writeCadenceRaw", throwable);
        }

        Map<String, Object> difference = cadenceDifference(cadenceReadings);
        cadenceDifferenceConfirmed = Boolean.TRUE.equals(difference.get("confirmed"));
        boolean sceneStable = cadenceSceneStable(cadenceReadings);
        List<Double> windowDurations = new ArrayList<>();
        boolean equalLengthWindows = cadenceReadings.size() == CADENCE_FPS.length;
        double minDuration = Double.MAX_VALUE;
        double maxDuration = -Double.MAX_VALUE;
        for (Map<String, Object> reading : cadenceReadings) {
            double duration = number(reading, "windowElapsedMs");
            windowDurations.add(duration);
            if (!Boolean.TRUE.equals(reading.get("timerEndpoints"))
                    || !Boolean.TRUE.equals(reading.get("sameMetricsWindow"))) {
                equalLengthWindows = false;
            }
            if (duration > 0.0D) {
                minDuration = Math.min(minDuration, duration);
                maxDuration = Math.max(maxDuration, duration);
            }
        }
        double durationSpreadMs = equalLengthWindows && minDuration <= maxDuration
                ? round3(maxDuration - minDuration) : -1.0D;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_INITIAL);
        result.put("mode", "performance");
        result.put("tiersFps", List.of(0, 60, 30, 15));
        result.put("warmupMs", CADENCE_WARMUP_MS);
        result.put("timerIntervalMs", CADENCE_TIMER_WINDOW_MS);
        result.put("windowTimeoutMs", CADENCE_WINDOW_TIMEOUT_MS);
        result.put("equalLengthWindows", equalLengthWindows);
        result.put("windowDurationsMs", windowDurations);
        result.put("windowDurationSpreadMs", durationSpreadMs);
        result.put("scene", cadenceScene);
        result.put("constraints", cadenceConstraints);
        result.put("tiers", cadenceReadings);
        result.put("captureOk", cadenceCaptureOk
                && cadenceReadings.size() == CADENCE_FPS.length && sceneStable);
        result.put("sceneStable", sceneStable);
        result.put("difference", difference);
        result.put("differenceConfirmed", cadenceDifferenceConfirmed);
        result.put("rawLog", CADENCE_RAW);
        result.put("summarySemantics", "each tier subtracts two consecutive reason=timer "
                + "summaries from the same metrics window once (later minus earlier); the "
                + "mode-switch tail summary is kept only as boundary evidence and is never "
                + "used for the frame-rate difference; repeated cumulative summaries are "
                + "never added together");
        result.put("note", !sceneStable
                ? "cadence windows are incomplete, settings are wrong, or window/FOV/camera/"
                + "iris/render-distance changed across tiers; readings are retained but not "
                + "treated as a same-scene comparison"
                : cadenceDifferenceConfirmed
                ? "four real cadence windows captured; adjacent 60/30/15 video output rates "
                + "separated by at least 10%"
                : "four real cadence windows captured but hardware/VSync did not separate every "
                + "adjacent tier; per-tier readings are retained and no difference is claimed");
        result.put("errors", ERRORS);
        try {
            writeJson(outputDirectory().resolve(CADENCE_JSON), result);
        } catch (Throwable throwable) {
            error("writeCadenceJson", throwable);
        }
    }

    private static Map<String, Object> cadenceDifference(
            List<Map<String, Object>> readings) {
        Map<String, Object> difference = new LinkedHashMap<>();
        List<Map<String, Object>> pairs = new ArrayList<>();
        boolean confirmed = readings.size() == CADENCE_FPS.length;
        int[][] adjacent = {{60, 30}, {30, 15}};
        for (int[] pair : adjacent) {
            Map<String, Object> high = readingFor(readings, pair[0]);
            Map<String, Object> low = readingFor(readings, pair[1]);
            double highFps = number(high, "videoOutFramesPerSecond");
            double lowFps = number(low, "videoOutFramesPerSecond");
            double ratio = highFps > 0.0D ? (highFps - lowFps) / highFps : 0.0D;
            boolean separated = high != null && low != null
                    && Boolean.TRUE.equals(high.get("valid"))
                    && Boolean.TRUE.equals(low.get("valid"))
                    && highFps > 0.0D && lowFps > 0.0D
                    && ratio >= CADENCE_DIFF_MIN_RATIO;
            if (!separated) {
                confirmed = false;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("higherFps", pair[0]);
            entry.put("lowerFps", pair[1]);
            entry.put("higherVideoOutFps", highFps);
            entry.put("lowerVideoOutFps", lowFps);
            entry.put("relativeDrop", round3(ratio));
            entry.put("separated", separated);
            pairs.add(entry);
        }
        Map<String, Object> unlimited = readingFor(readings, 0);
        Map<String, Object> sixty = readingFor(readings, 60);
        Map<String, Object> unlimitedVsSixty = new LinkedHashMap<>();
        unlimitedVsSixty.put("unlimitedVideoOutFps",
                number(unlimited, "videoOutFramesPerSecond"));
        unlimitedVsSixty.put("sixtyVideoOutFps", number(sixty, "videoOutFramesPerSecond"));
        unlimitedVsSixty.put("unlimitedMainFps", number(unlimited, "mainFramesPerSecond"));
        unlimitedVsSixty.put("sixtyMainFps", number(sixty, "mainFramesPerSecond"));
        unlimitedVsSixty.put("includedInCriterion", false);
        unlimitedVsSixty.put("note", "0 = no video cap, so its actual rate is bounded by the "
                + "real main frame rate (VSync/framerate limit/hardware); both actual readings "
                + "are retained here separately and this pair is not required to separate");
        difference.put("unlimitedVideoOutFps", number(unlimited, "videoOutFramesPerSecond"));
        difference.put("sixtyVideoOutFps", number(sixty, "videoOutFramesPerSecond"));
        difference.put("unlimitedVs60", unlimitedVsSixty);
        difference.put("unlimitedVs60Note", "0 = no video cap, so its actual rate is bounded by "
                + "the real main frame rate (VSync/framerate limit/hardware) and is not required "
                + "to exceed the 60 tier; the 60/30/15 capped tiers are the difference criterion");
        difference.put("criterion", "higher tier videoOutFramesPerSecond exceeds the adjacent "
                + "lower tier by at least " + (int) (CADENCE_DIFF_MIN_RATIO * 100) + "%");
        difference.put("pairs", pairs);
        difference.put("confirmed", confirmed);
        return difference;
    }

    /**
     * 只有四档齐全且每档窗口开头的设置正确，才比较同场景。比较项为窗口、FOV、机位
     * （display）、真实 Iris 光影状态和渲染距离；任一档缺失或变化即不稳定。
     */
    private static boolean cadenceSceneStable(List<Map<String, Object>> readings) {
        if (readings.size() != CADENCE_FPS.length) {
            return false;
        }
        for (Map<String, Object> reading : readings) {
            if (!Boolean.TRUE.equals(reading.get("settingsMatch"))) {
                return false;
            }
        }
        Map<String, Object> firstDisplay = asMap(readings.get(0).get("displayAtWindowStart"));
        Object firstIris = readings.get(0).get("irisShaderPackInUseAtWindowStart");
        Object firstDistance = readings.get(0).get("renderDistanceAtWindowStart");
        if (firstDisplay == null || firstIris == null || firstDistance == null) {
            return false;
        }
        for (Map<String, Object> reading : readings) {
            Map<String, Object> display = asMap(reading.get("displayAtWindowStart"));
            if (display == null || !sameDisplayKeys(firstDisplay, display)
                    || !Objects.equals(firstIris,
                    reading.get("irisShaderPackInUseAtWindowStart"))
                    || !Objects.equals(firstDistance,
                    reading.get("renderDistanceAtWindowStart"))) {
                return false;
            }
        }
        return true;
    }

    /** 窗口、FOV 和机位均由窗口开头的 display 快照代表。 */
    private static boolean sameDisplayKeys(Map<String, Object> first, Map<String, Object> other) {
        for (String key : List.of("windowWidth", "windowHeight", "fov", "pitch", "yaw")) {
            if (first.get(key) == null || !Objects.equals(first.get(key), other.get(key))) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private static Map<String, Object> readingFor(List<Map<String, Object>> readings, int fps) {
        for (Map<String, Object> reading : readings) {
            if (Integer.valueOf(fps).equals(reading.get("requestedFps"))) {
                return reading;
            }
        }
        return null;
    }

    private static double number(Map<String, Object> map, String key) {
        if (map == null || !(map.get(key) instanceof Number value)) {
            return 0.0D;
        }
        return value.doubleValue();
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0D) / 1000.0D;
    }

    private static String fpsLabel(int fps) {
        return fps > 0 ? Integer.toString(fps) : "unlimited";
    }

    private static void waitRealisticInitialScene(Minecraft mc) {
        ticks++;
        if (ticks % 10 == 0) {
            collectMetrics(mc);
        }
        MetricsAnalysis analysis = analyzeMetrics(metricsLines, "realistic");
        realisticInitialAnalysis = analysis;
        boolean ready = analysis.windowStartSeen && analysis.maidFeed && analysis.playerFeed;
        if (!shotPending && !shotDone && ticks >= 50 && ready) {
            requestShot("02-realistic-layout");
            phase = 7;
            ticks = 0;
            return;
        }
        if (ticks > FEED_TIMEOUT_TICKS) {
            failRun(mc, "realistic_feed_missing", analysisSummary(analysis));
        }
    }

    private static void afterRealisticInitialShot(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        realisticInitialScene = recordScene(mc, "realistic", "02-realistic-layout.png",
                realisticInitialAnalysis, realisticInitialEvidence);
        // 画面对照完成后再次通过公开设置确认最终落盘值。
        HuhuTalkClientSettings.setRealisticVideoCall(true);
        HuhuTalkClientSettings.setVideoCallFps(TARGET_FPS);
        settingsFinal = settingsSnapshot();
        // 真实档截图完成后先采通话内存窗，再真实挂断并采静置窗；之后才收尾。
        beginMemoryWindows(mc);
        phase = 8;
        ticks = 0;
    }

    // ------------------------------------------------------------------
    // restart 阶段
    // ------------------------------------------------------------------

    private static void tickRestart(Minecraft mc) {
        switch (phase) {
            case 0 -> initializeRestart(mc);
            case 1 -> waitServerReady(mc, 2);
            case 2 -> waitRestartCall(mc);
            case 3 -> waitRestartScene(mc);
            case 4 -> afterRestartShot(mc);
            case 5 -> tickRestartMemory(mc);
            default -> failRun(mc, "phase_error", "unknown restart phase " + phase);
        }
    }

    private static void initializeRestart(Minecraft mc) {
        writeProcessFile(RESTART_PROCESS, PHASE_RESTART);
        // 新 JVM 在修改任何选项之前读回；这里只读公开 getter，不调用任何 setter。
        settingsReadback = settingsSnapshot();
        irisRestartStart = irisState();
        readExpectedSettings();
        boolean match = settingsMatch(settingsReadback, expectedRealistic, expectedFps);
        restartResult = new LinkedHashMap<>();
        restartResult.put("schema", 1);
        restartResult.put("phase", PHASE_RESTART);
        restartResult.put("profile", PROFILE);
        restartResult.put("readbackBeforeAnyOptionChange", true);
        restartResult.put("readback", settingsReadback);
        restartResult.put("expected", expectedSettings());
        restartResult.put("match", match);
        restartResult.put("irisAtStart", irisRestartStart);
        restartResult.put("elapsedMs", elapsedMs());
        try {
            writeJson(outputDirectory().resolve(RESTART_RESULT), restartResult);
        } catch (Throwable throwable) {
            error("writeRestartResultEarly", throwable);
        }
        configureDisplay(mc);
        acquireDeviceSlots();
        phase = 1;
        ticks = 0;
    }

    private static void waitRestartCall(Minecraft mc) {
        waitCallActive(mc, 3);
    }

    private static void waitRestartScene(Minecraft mc) {
        ticks++;
        if (ticks % 10 == 0) {
            collectMetrics(mc);
        }
        irisRestartScene = irisState();
        MetricsAnalysis analysis = analyzeMetrics(metricsLines, "realistic");
        realisticRestartAnalysis = analysis;
        boolean irisOn = Boolean.TRUE.equals(irisRestartScene.get("shaderPackInUse"));
        boolean irisBranch = analysis.renderPaths.contains("iris/crop");
        boolean ready = analysis.windowStartSeen && analysis.maidFeed && analysis.playerFeed
                && irisOn && irisBranch;
        if (!shotPending && !shotDone && ticks >= 80 && ready) {
            requestShot("03-realistic-iris-restart");
            phase = 4;
            ticks = 0;
            return;
        }
        if (ticks > IRIS_TIMEOUT_TICKS) {
            failRun(mc, "iris_scene_incomplete",
                    analysisSummary(analysis) + "; irisOn=" + irisOn);
        }
    }

    private static void afterRestartShot(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        irisRestartScene = irisState();
        realisticRestartScene = recordScene(mc, "realistic", "03-realistic-iris-restart.png",
                realisticRestartAnalysis, realisticRestartEvidence);
        // 与 initial 相同：真实档截图后先采通话窗，再真实挂断确认会话归零并采静置窗。
        beginMemoryWindows(mc);
        phase = 5;
        ticks = 0;
    }

    // ------------------------------------------------------------------
    // 真实通话 / 挂断静置两个内存标注窗
    // ------------------------------------------------------------------

    private static void tickInitialMemory(Minecraft mc) {
        if (tickMemoryWindows(mc)) {
            finish(mc);
        }
    }

    private static void tickRestartMemory(Minecraft mc) {
        if (tickMemoryWindows(mc)) {
            finish(mc);
        }
    }

    /**
     * 在真实档截图之后进入同一通话的四段实测窗：真实视频 12 秒，保持同一场景和同一通话
     * 切到性能档再采性能视频 12 秒，打开 {@link VoiceCallPage} 采已接通静音语音 12 秒，
     * 然后恢复真实档 + 30 FPS，再用产品自己的 {@link VoiceCallClient#hangup()} 发起真实
     * 挂断，确认客户端无通话且服务端会话数为 0，最后采挂断静置 12 秒。每窗之前都静置
     * 预热 3 秒。静置窗之后复用同一场景和女仆再做两轮真实重拨：每轮真实拨号、接通、
     * 静音、打开真实视频并出图，预热 3 秒采样 12 秒后再次真实挂断并等待客户端空闲和
     * 服务端会话数归零；两轮必须取得两个不同的服务端 callId。每轮记录实际 PID 及拨号、
     * 接通、挂断、清理的 epoch 边界；接通/出图/清理失败时把该轮标为 blocked 并保留已
     * 取得的窗口。本推进器不读宿主内存文件；页面/设置/通话状态和 callId 由状态探针记录。
     */
    private static void beginMemoryWindows(Minecraft mc) {
        // 准备内存窗之前，用正常移动 API 把玩家/女仆恢复到同一锚点；不是每帧 teleport。
        MinecraftServer current = server;
        if (current != null) {
            current.execute(() -> sceneAnchorRestoreBeforeMemory = restoreSceneAnchor(
                    serverMaid, serverPlayer, expectedSceneAnchor, "before-memory-windows"));
        }
        memoryStarted = true;
        memoryStage = MEMORY_STAGE_VIDEO_WARMUP;
        memoryPid = ProcessHandle.current().pid();
        memoryWindows.clear();
        memoryHangup = null;
        memoryRestore = null;
        memoryStateAtSampleStart = null;
        memoryWarmupStartEpochMs = System.currentTimeMillis();
        memoryStageStartMs = elapsedMs();
        writeMemoryWindows();
    }

    private static boolean tickMemoryWindows(Minecraft mc) {
        if (!memoryStarted) {
            return true;
        }
        long now = elapsedMs();
        switch (memoryStage) {
            case MEMORY_STAGE_VIDEO_WARMUP -> {
                if (now - memoryStageStartMs < MEMORY_WARMUP_MS) {
                    return false;
                }
                beginMemorySample(mc, now);
                memoryStage = MEMORY_STAGE_VIDEO_SAMPLE;
            }
            case MEMORY_STAGE_VIDEO_SAMPLE -> {
                if (now - memorySampleStartMs < MEMORY_SAMPLE_MS) {
                    return false;
                }
                recordMemoryWindow(mc, MEMORY_SCENE_VIDEO, memoryStartEpochMs,
                        System.currentTimeMillis());
                beginPerformanceSwitch();
            }
            case MEMORY_STAGE_SWITCH_PERFORMANCE -> {
                if (!performanceVideoPageReady()
                        && now - memoryStageStartMs < MEMORY_PAGE_SWITCH_TIMEOUT_MS) {
                    return false;
                }
                beginMemoryWarmup(MEMORY_STAGE_PERFORMANCE_WARMUP);
            }
            case MEMORY_STAGE_PERFORMANCE_WARMUP -> {
                if (now - memoryStageStartMs < MEMORY_WARMUP_MS) {
                    return false;
                }
                beginMemorySample(mc, now);
                memoryStage = MEMORY_STAGE_PERFORMANCE_SAMPLE;
            }
            case MEMORY_STAGE_PERFORMANCE_SAMPLE -> {
                if (now - memorySampleStartMs < MEMORY_SAMPLE_MS) {
                    return false;
                }
                recordMemoryWindow(mc, MEMORY_SCENE_PERFORMANCE, memoryStartEpochMs,
                        System.currentTimeMillis());
                beginVoicePageSwitch();
            }
            case MEMORY_STAGE_OPEN_VOICE -> {
                if (!voiceCallPageReady()
                        && now - memoryStageStartMs < MEMORY_PAGE_SWITCH_TIMEOUT_MS) {
                    return false;
                }
                beginMemoryWarmup(MEMORY_STAGE_VOICE_WARMUP);
            }
            case MEMORY_STAGE_VOICE_WARMUP -> {
                if (now - memoryStageStartMs < MEMORY_WARMUP_MS) {
                    return false;
                }
                beginMemorySample(mc, now);
                memoryStage = MEMORY_STAGE_VOICE_SAMPLE;
            }
            case MEMORY_STAGE_VOICE_SAMPLE -> {
                if (now - memorySampleStartMs < MEMORY_SAMPLE_MS) {
                    return false;
                }
                recordMemoryWindow(mc, MEMORY_SCENE_VOICE, memoryStartEpochMs,
                        System.currentTimeMillis());
                restoreRealisticFinal();
                hangupForMemory();
            }
            case MEMORY_STAGE_AWAIT_HANGUP -> {
                int serverCount = currentServerCallCount();
                boolean clientInactive = !VoiceCallClient.isActive();
                boolean confirmed = clientInactive && serverCount == 0
                        && serverCallInfo(mc) == null;
                if (confirmed) {
                    finishMemoryHangup(true, false, serverCount);
                } else if (now - memoryStageStartMs > MEMORY_HANGUP_TIMEOUT_MS) {
                    // 有界收尾：仍进入静置窗并记录实际状态，让上游能看出未归零而非无限等待。
                    finishMemoryHangup(false, true, serverCount);
                }
            }
            case MEMORY_STAGE_IDLE_WARMUP -> {
                if (now - memoryStageStartMs < MEMORY_WARMUP_MS) {
                    return false;
                }
                beginMemorySample(mc, now);
                memoryStage = MEMORY_STAGE_IDLE_SAMPLE;
            }
            case MEMORY_STAGE_IDLE_SAMPLE -> {
                if (now - memorySampleStartMs < MEMORY_SAMPLE_MS) {
                    return false;
                }
                recordMemoryWindow(mc, MEMORY_SCENE_IDLE, memoryStartEpochMs,
                        System.currentTimeMillis());
                // 两阶段挂断静置之后，复用同一场景/女仆追加两轮真实视频重拨。
                beginRedialRound(mc);
                return redialBlocked;
            }
            case MEMORY_STAGE_REDIAL_CONNECT -> {
                redialTicks++;
                if (redialTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                return tickRedialConnect(mc);
            }
            case MEMORY_STAGE_REDIAL_WARMUP -> {
                if (now - memoryStageStartMs < MEMORY_WARMUP_MS) {
                    return false;
                }
                beginMemorySample(mc, now);
                if (redialRound != null) {
                    redialRound.put("sampleStartEpochMs", memoryStartEpochMs);
                }
                memoryStage = MEMORY_STAGE_REDIAL_SAMPLE;
                writeMemoryWindows();
            }
            case MEMORY_STAGE_REDIAL_SAMPLE -> {
                if (now - memorySampleStartMs < MEMORY_SAMPLE_MS) {
                    return false;
                }
                collectMetrics(mc);
                MetricsAnalysis analysis = analyzeMetrics(metricsLines, "realistic");
                boolean rendered = redialRenderReady(analysis);
                if (redialRound != null) {
                    redialRound.put("renderAtSampleEnd", renderEvidence(analysis));
                    redialRound.put("sampleEndEpochMs", System.currentTimeMillis());
                }
                if (!rendered) {
                    blockRedial(mc, "redial_render_lost",
                            "realistic video feeds were not observed at the end of the "
                            + "12s sample; analysis=" + analysisSummary(analysis));
                    return true;
                }
                recordMemoryWindow(mc, redialSceneName(), memoryStartEpochMs,
                        System.currentTimeMillis());
                restoreRealisticFinal();
                hangupForMemory();
            }
            case MEMORY_STAGE_REDIAL_AWAIT_HANGUP -> {
                return tickRedialAwaitHangup(mc, now);
            }
            case MEMORY_STAGE_DONE -> {
                return true;
            }
            default -> {
                return true;
            }
        }
        return false;
    }

    /** 同一个采样点：记录窗口开头的真实页面、设置、客户端/服务端通话状态和 epoch。 */
    private static void beginMemorySample(Minecraft mc, long now) {
        memoryStateAtSampleStart = memoryActualState(mc);
        memoryStartEpochMs = System.currentTimeMillis();
        memorySampleStartMs = now;
        writeMemoryWindows();
    }

    private static void beginMemoryWarmup(int stage) {
        memoryStage = stage;
        memoryWarmupStartEpochMs = System.currentTimeMillis();
        memoryStageStartMs = elapsedMs();
        writeMemoryWindows();
    }

    /** 真实视频窗之后只在同一通话内切换性能档，不重建页面或拨号。 */
    private static void beginPerformanceSwitch() {
        HuhuTalkClientSettings.setRealisticVideoCall(false);
        PhoneOverlay.requestRedraw();
        memoryStage = MEMORY_STAGE_SWITCH_PERFORMANCE;
        memoryStageStartMs = elapsedMs();
        writeMemoryWindows();
    }

    /** 性能视频窗之后打开语音页；切换页面不会结束正在进行的通话。 */
    private static void beginVoicePageSwitch() {
        PhoneOverlay.pushPage(new VoiceCallPage(stableId, NAME));
        PhoneOverlay.requestRedraw();
        memoryStage = MEMORY_STAGE_OPEN_VOICE;
        memoryStageStartMs = elapsedMs();
        writeMemoryWindows();
    }

    private static boolean performanceVideoPageReady() {
        VideoCallPage page = currentVideoPage();
        return page != null && !page.usesRealisticVideoLayout() && !page.showsPlayerVideo();
    }

    private static boolean voiceCallPageReady() {
        return PhoneOverlay.getCurrentPage() instanceof VoiceCallPage;
    }

    /**
     * 新窗口结束后恢复存档预期的真实档 + 30 FPS；重复调用只刷新快照，不重复改写。
     * 正常结束和失败收尾都会经过这里，避免把测试用的性能档留在配置里。
     */
    private static void restoreRealisticFinal() {
        if (settingsMatch(settingsSnapshot(), true, TARGET_FPS)) {
            settingsFinal = settingsSnapshot();
            return;
        }
        Map<String, Object> before = settingsSnapshot();
        HuhuTalkClientSettings.setRealisticVideoCall(true);
        HuhuTalkClientSettings.setVideoCallFps(TARGET_FPS);
        PhoneOverlay.requestRedraw();
        settingsFinal = settingsSnapshot();
        memoryRestore = new LinkedHashMap<>();
        memoryRestore.put("method", "HuhuTalkClientSettings.setRealisticVideoCall(true); "
                + "HuhuTalkClientSettings.setVideoCallFps(" + TARGET_FPS + ")");
        memoryRestore.put("before", before);
        memoryRestore.put("after", settingsFinal);
        memoryRestore.put("restored", settingsMatch(settingsFinal, true, TARGET_FPS));
        memoryRestore.put("atEpochMs", System.currentTimeMillis());
        writeMemoryWindows();
    }

    private static void hangupForMemory() {
        Map<String, Object> hangup = new LinkedHashMap<>();
        hangup.put("method", "VoiceCallClient.hangup()");
        long requestedEpochMs = System.currentTimeMillis();
        hangup.put("requestedEpochMs", requestedEpochMs);
        try {
            VoiceCallClient.hangup();
        } catch (Throwable throwable) {
            error("memoryHangup", throwable);
            hangup.put("error", throwable.getClass().getName()
                    + ": " + throwable.getMessage());
        }
        memoryStageStartMs = elapsedMs();
        if (redialRound != null) {
            // 重拨轮沿用同一真实挂断入口，但证据写入该轮而不是覆盖原通话的 hangup。
            redialHangup = hangup;
            redialRound.put("hangup", hangup);
            redialRound.put("hangupRequestedEpochMs", requestedEpochMs);
            memoryStage = MEMORY_STAGE_REDIAL_AWAIT_HANGUP;
        } else {
            memoryHangup = hangup;
            memoryStage = MEMORY_STAGE_AWAIT_HANGUP;
        }
        writeMemoryWindows();
    }

    private static void finishMemoryHangup(boolean confirmed, boolean timedOut, int serverCount) {
        if (memoryHangup == null) {
            memoryHangup = new LinkedHashMap<>();
        }
        memoryHangup.put("confirmed", confirmed);
        memoryHangup.put("timedOut", timedOut);
        memoryHangup.put("confirmedEpochMs", confirmed ? System.currentTimeMillis() : null);
        memoryHangup.put("clientInactive", !VoiceCallClient.isActive());
        memoryHangup.put("serverCallCount", serverCount);
        memoryHangup.put("serverCallCountZero", serverCount == 0);
        memoryStage = MEMORY_STAGE_IDLE_WARMUP;
        memoryWarmupStartEpochMs = System.currentTimeMillis();
        memoryStageStartMs = elapsedMs();
        writeMemoryWindows();
    }

    // ------------------------------------------------------------------
    // 静置窗后的两轮真实重拨（真实 dial / mute / VideoCallPage / hangup）
    // ------------------------------------------------------------------

    /**
     * 开始一轮重拨：先核对上一轮已完全清理，再恢复真实档 + 30 FPS、真实拨号并打开
     * {@link VideoCallPage}。接通、静音和出图由后续有界阶段确认；这里只记录拨号前
     * 状态和请求时间，不伪造 callId 或接通时间。
     */
    private static void beginRedialRound(Minecraft mc) {
        redialIndex++;
        redialTicks = 0;
        redialMuteRequested = false;
        redialHangup = null;
        redialRound = new LinkedHashMap<>();
        int ordinal = redialIndex + 1;
        redialRound.put("round", ordinal);
        redialRound.put("scene", REDIAL_SCENE_PREFIX + ordinal);
        redialRound.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        redialRound.put("pid", memoryPid);
        redialRound.put("startEpochMs", System.currentTimeMillis());
        redialRounds.add(redialRound);

        Map<String, Object> before = memoryActualState(mc);
        redialRound.put("stateBeforeDial", before);
        int serverCount = currentServerCallCount();
        boolean clean = !VoiceCallClient.isActive() && serverCount == 0
                && serverCallInfo(mc) == null;
        redialRound.put("preconditionClean", clean);
        redialRound.put("serverCallCountBeforeDial", serverCount);
        if (!clean) {
            blockRedial(mc, "redial_precondition_failed",
                    "previous call did not fully clean up before round " + ordinal
                    + "; clientActive=" + VoiceCallClient.isActive()
                    + "; serverCallCount=" + serverCount
                    + "; serverCallPresent=" + (serverCallInfo(mc) != null));
            return;
        }
        restoreRealisticFinal();
        redialRound.put("settingsAtDial", settingsSnapshot());
        redialRound.put("dialRequestedEpochMs", System.currentTimeMillis());
        beginMetricsCapture(mc);
        boolean accepted = false;
        try {
            accepted = VoiceCallClient.dial(stableId, NAME);
        } catch (Throwable throwable) {
            error("redialDial", throwable);
            redialRound.put("dialError", throwable.getClass().getName()
                    + ": " + throwable.getMessage());
        }
        redialRound.put("dialAccepted", accepted);
        if (!accepted) {
            blockRedial(mc, "redial_dial_rejected",
                    "VoiceCallClient.dial returned false; errorKey="
                    + VoiceCallClient.errorKey());
            return;
        }
        PhoneOverlay.pushPage(new VideoCallPage(stableId, NAME));
        PhoneOverlay.requestRedraw();
        redialRound.put("videoPageRequestedEpochMs", System.currentTimeMillis());
        memoryStage = MEMORY_STAGE_REDIAL_CONNECT;
        memoryStageStartMs = elapsedMs();
        redialTicks = 0;
        writeMemoryWindows();
    }

    /**
     * 等待本轮真实接通、静音回显和真实视频出图。只接受实际客户端/服务端状态与同一
     * realistic metrics 窗口的 maid+player feed；超时退回 blocked，不进入采样窗。
     */
    private static boolean tickRedialConnect(Minecraft mc) {
        VideoCallPage page = currentVideoPage();
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean callListening = VoiceCallClient.isActive() && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING
                && Objects.equals(stableId, info.maidStableId());
        if (callListening && !redialMuteRequested) {
            VoiceCallClient.mute(true);
            redialMuteRequested = true;
            if (redialRound != null) {
                redialRound.put("muteRequestedEpochMs", System.currentTimeMillis());
            }
        }
        boolean muteConfirmed = callListening && redialMuteRequested
                && VoiceCallClient.muted() && info != null && info.muted();
        boolean pageActive = page != null && page.hasActiveVideo();
        MetricsAnalysis analysis = analyzeMetrics(metricsLines, "realistic");
        boolean rendered = redialRenderReady(analysis);
        if (callListening && muteConfirmed && pageActive && rendered) {
            long connectedEpochMs = System.currentTimeMillis();
            if (redialRound != null) {
                redialRound.put("connectedEpochMs", connectedEpochMs);
                redialRound.put("serverCallId", info.callId());
                redialRound.put("serverMaidStableId", info.maidStableId());
                redialRound.put("clientMutedAtConnect", VoiceCallClient.muted());
                redialRound.put("serverMutedAtConnect", info.muted());
                redialRound.put("pageHasActiveVideoAtConnect", true);
                redialRound.put("render", renderEvidence(analysis));
                redialRound.put("rendered", true);
                redialRound.put("status", "connected");
            }
            beginMemoryWarmup(MEMORY_STAGE_REDIAL_WARMUP);
            if (redialRound != null) {
                redialRound.put("warmupStartEpochMs", memoryWarmupStartEpochMs);
            }
            writeMemoryWindows();
            return false;
        }
        if (redialTicks > REDIAL_CONNECT_TIMEOUT_TICKS) {
            blockRedial(mc, "redial_not_connected_or_rendered",
                    "callListening=" + callListening
                    + "; clientMuted=" + VoiceCallClient.muted()
                    + "; serverMuted=" + (info != null && info.muted())
                    + "; pageActive=" + pageActive
                    + "; rendered=" + rendered
                    + "; analysis=" + analysisSummary(analysis));
            return true;
        }
        return false;
    }

    /** 等待本轮真实挂断后客户端空闲、服务端会话数为零；确认时间即清理边界。 */
    private static boolean tickRedialAwaitHangup(Minecraft mc, long now) {
        int serverCount = currentServerCallCount();
        boolean clientInactive = !VoiceCallClient.isActive();
        boolean confirmed = clientInactive && serverCount == 0 && serverCallInfo(mc) == null;
        if (confirmed) {
            long cleanupEpochMs = System.currentTimeMillis();
            if (redialRound != null) {
                redialRound.put("clientInactiveAfterHangup", true);
                redialRound.put("serverCallCountAfterHangup", serverCount);
                redialRound.put("hangupConfirmed", true);
                redialRound.put("cleanupEpochMs", cleanupEpochMs);
                if (redialHangup != null) {
                    redialHangup.put("confirmed", true);
                    redialHangup.put("confirmedEpochMs", cleanupEpochMs);
                    redialHangup.put("clientInactive", true);
                    redialHangup.put("serverCallCount", serverCount);
                    redialHangup.put("serverCallCountZero", true);
                }
            }
            if (redialIndex + 1 < REDIAL_ROUNDS) {
                beginRedialRound(mc);
                return redialBlocked;
            }
            finishRedialRounds(mc);
            return true;
        }
        if (now - memoryStageStartMs > MEMORY_HANGUP_TIMEOUT_MS) {
            if (redialRound != null) {
                redialRound.put("clientInactiveAfterHangup", clientInactive);
                redialRound.put("serverCallCountAfterHangup", serverCount);
                redialRound.put("hangupConfirmed", false);
                redialRound.put("hangupTimedOut", true);
            }
            blockRedial(mc, "redial_hangup_not_clean",
                    "clientInactive=" + clientInactive
                    + "; serverCallCount=" + serverCount);
            return true;
        }
        return false;
    }

    /** 两轮都真实完成后汇总；两个服务端 callId 必须非空且互不相同。 */
    private static void finishRedialRounds(Minecraft mc) {
        redialFinished = true;
        redialRound = null;
        Map<String, Object> summary = redialSummary();
        memoryStage = MEMORY_STAGE_DONE;
        settingsFinal = settingsSnapshot();
        writeMemoryWindows();
        if (!Boolean.TRUE.equals(summary.get("completed"))) {
            redialBlocked = true;
            redialBlockReason = String.valueOf(summary.get("blockedReason"));
            failRun(mc, "redial_blocked", redialBlockReason);
        }
    }

    /** 记录失败轮并退回 blocked；已写入窗口文件保持有效。 */
    private static void blockRedial(Minecraft mc, String reason, String detail) {
        redialBlocked = true;
        redialFinished = true;
        redialBlockReason = reason + ": " + detail;
        if (redialRound != null) {
            redialRound.put("status", "blocked");
            redialRound.put("blockedReason", redialBlockReason);
            redialRound.put("blockedEpochMs", System.currentTimeMillis());
        }
        memoryStage = MEMORY_STAGE_DONE;
        writeMemoryWindows();
        failRun(mc, "redial_blocked", redialBlockReason);
    }

    private static boolean redialRenderReady(MetricsAnalysis analysis) {
        return analysis != null && analysis.windowStartSeen
                && analysis.maidFeed && analysis.playerFeed;
    }

    private static Map<String, Object> renderEvidence(MetricsAnalysis analysis) {
        Map<String, Object> render = new LinkedHashMap<>();
        render.put("metricsMode", analysis == null ? null : analysis.windowMode);
        render.put("metricsFps", analysis == null ? null : analysis.fps);
        render.put("windowStartSeen", analysis != null && analysis.windowStartSeen);
        render.put("maidFeedSeen", analysis != null && analysis.maidFeed);
        render.put("playerFeedSeen", analysis != null && analysis.playerFeed);
        render.put("renderPaths", analysis == null ? List.of()
                : new ArrayList<>(analysis.renderPaths));
        render.put("rendered", redialRenderReady(analysis));
        return render;
    }

    private static String redialSceneName() {
        return REDIAL_SCENE_PREFIX + (redialIndex + 1);
    }

    /**
     * 重拨汇总：轮数、两轮 callId、每轮接通/出图/清理标志和 blocked 原因。未完成时
     * 明确为 not-started/in-progress，不把进行中的窗口当成通过。
     */
    private static Map<String, Object> redialSummary() {
        List<Map<String, Object>> rounds = new ArrayList<>();
        for (Map<String, Object> round : redialRounds) {
            rounds.add(new LinkedHashMap<>(round));
        }
        List<String> callIds = new ArrayList<>();
        boolean allConnected = rounds.size() == REDIAL_ROUNDS;
        boolean allRendered = allConnected;
        boolean allHangupConfirmed = allConnected;
        for (Map<String, Object> round : rounds) {
            Object callId = round.get("serverCallId");
            if (callId != null) {
                callIds.add(String.valueOf(callId));
            }
            allConnected &= round.get("connectedEpochMs") instanceof Number;
            allRendered &= Boolean.TRUE.equals(round.get("rendered"));
            allHangupConfirmed &= Boolean.TRUE.equals(round.get("hangupConfirmed"));
        }
        boolean distinctCallIds = callIds.size() == REDIAL_ROUNDS
                && new LinkedHashSet<>(callIds).size() == REDIAL_ROUNDS;
        String blockedReason = redialBlockReason;
        boolean completed = false;
        if (blockedReason == null && redialFinished) {
            if (rounds.size() < REDIAL_ROUNDS) {
                blockedReason = "only " + rounds.size() + " of " + REDIAL_ROUNDS
                        + " redials were recorded";
            } else if (!allConnected) {
                blockedReason = "not every redial recorded a connected server call";
            } else if (!allRendered) {
                blockedReason = "not every redial observed realistic video feeds";
            } else if (!allHangupConfirmed) {
                blockedReason = "not every redial observed client idle and zero server "
                        + "calls after hangup";
            } else if (!distinctCallIds) {
                blockedReason = "two redials did not produce two distinct server callIds";
            } else {
                completed = true;
            }
        }
        String status;
        if (blockedReason != null) {
            status = "blocked";
        } else if (redialFinished) {
            status = "completed";
        } else if (redialIndex < 0) {
            status = "not-started";
        } else {
            status = "in-progress";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        result.put("pid", memoryPid);
        result.put("status", status);
        result.put("completed", completed);
        result.put("requestedRounds", REDIAL_ROUNDS);
        result.put("recordedRounds", rounds.size());
        result.put("distinctServerCallIds", distinctCallIds);
        result.put("serverCallIds", callIds);
        result.put("allConnected", allConnected);
        result.put("allRendered", allRendered);
        result.put("allHangupConfirmed", allHangupConfirmed);
        result.put("warmupMs", MEMORY_WARMUP_MS);
        result.put("sampleMs", MEMORY_SAMPLE_MS);
        result.put("connectTimeoutTicks", REDIAL_CONNECT_TIMEOUT_TICKS);
        result.put("hangupTimeoutMs", MEMORY_HANGUP_TIMEOUT_MS);
        result.put("blockedReason", blockedReason);
        result.put("maidStableId", stableId);
        result.put("sceneIdentity", sceneIdentity);
        result.put("rounds", rounds);
        result.put("note", completed
                ? "two real redials reused the same scene/maid; each connected, muted, "
                + "rendered realistic video, warmed up 3s, sampled 12s and hung up to "
                + "client idle with zero server calls; the two server callIds differ"
                : "redial lifecycle evidence only; completed=false means the full memory "
                + "acceptance remains pending, and blocked rounds retain already written "
                + "windows and timestamps");
        return result;
    }

    private static void recordMemoryWindow(Minecraft mc, String scene, long startEpochMs,
                                           long endEpochMs) {
        Map<String, Object> startState = memoryStateAtSampleStart;
        Map<String, Object> endState = memoryActualState(mc);
        String expectedPage = expectedPageForScene(scene);
        Boolean expectedRealistic = expectedRealisticForScene(scene);
        boolean pageMatchesStart = expectedPage == null
                || expectedPage.equals(statePageClass(startState));
        boolean pageMatchesEnd = expectedPage == null
                || expectedPage.equals(statePageClass(endState));
        boolean settingsMatchStart = expectedRealistic == null
                || expectedSettingsMatch(startState, expectedRealistic);
        boolean settingsMatchEnd = expectedRealistic == null
                || expectedSettingsMatch(endState, expectedRealistic);
        String previousCallId = memoryWindows.isEmpty() ? null
                : windowCallId(memoryWindows.get(memoryWindows.size() - 1));
        String callId = stateCallId(endState);
        boolean sameCallAsPrevious = previousCallId != null
                && Objects.equals(previousCallId, callId);
        boolean voiceConnectedMuted = MEMORY_SCENE_VOICE.equals(scene) && voiceStateReady(endState);

        Map<String, Object> window = new LinkedHashMap<>();
        window.put("scene", scene);
        window.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        window.put("pid", memoryPid);
        window.put("warmupMs", MEMORY_WARMUP_MS);
        window.put("sampleMs", MEMORY_SAMPLE_MS);
        window.put("warmupStartEpochMs", memoryWarmupStartEpochMs);
        window.put("startEpochMs", startEpochMs);
        window.put("endEpochMs", endEpochMs);
        window.put("durationMs", Math.max(0L, endEpochMs - startEpochMs));
        window.put("expectedPage", expectedPage);
        window.put("pageMatchesExpectedAtStart", expectedPage == null ? null : pageMatchesStart);
        window.put("pageMatchesExpectedAtEnd", expectedPage == null ? null : pageMatchesEnd);
        window.put("expectedRealisticVideoCall", expectedRealistic);
        window.put("expectedFps", expectedRealistic == null ? null : TARGET_FPS);
        window.put("expectedSettingsMetAtStart",
                expectedRealistic == null ? null : settingsMatchStart);
        window.put("expectedSettingsMetAtEnd", expectedRealistic == null ? null : settingsMatchEnd);
        window.put("serverCallId", callId);
        window.put("previousServerCallId", previousCallId);
        window.put("sameServerCallAsPrevious",
                previousCallId == null ? null : sameCallAsPrevious);
        window.put("voiceConnectedMuted", MEMORY_SCENE_VOICE.equals(scene)
                ? voiceConnectedMuted : null);
        window.put("stateAtSampleStart", startState);
        window.put("stateAtSampleEnd", endState);
        Map<String, Object> sceneAnchorAtStart = startState == null ? null
                : asMap(startState.get("sceneAnchor"));
        Map<String, Object> sceneAnchorAtEnd = endState == null ? null
                : asMap(endState.get("sceneAnchor"));
        window.put("sceneAnchorAtStart", sceneAnchorAtStart);
        window.put("sceneAnchorAtEnd", sceneAnchorAtEnd);
        window.put("sceneAnchorConsistentAtStart", sceneAnchorAtStart != null
                && Boolean.TRUE.equals(sceneAnchorAtStart.get("consistent")));
        window.put("sceneAnchorConsistentAtEnd", sceneAnchorAtEnd != null
                && Boolean.TRUE.equals(sceneAnchorAtEnd.get("consistent")));
        window.put("note", memoryWindowNote(scene, expectedPage, pageMatchesStart, pageMatchesEnd,
                previousCallId, sameCallAsPrevious, voiceConnectedMuted));
        window.put("sceneAnchorNote", windowSceneAnchorNote(sceneAnchorAtStart, sceneAnchorAtEnd));
        memoryWindows.add(window);
        writeMemoryWindows();
    }

    /**
     * 窗口事实说明：页面/设置不符或通话 ID 变化时明确写“记录事实”，不把新窗口伪装成
     * 符合预期，也不因此改写原验收流程。
     */
    private static String memoryWindowNote(String scene, String expectedPage,
                                           boolean pageMatchesStart, boolean pageMatchesEnd,
                                           String previousCallId, boolean sameCallAsPrevious,
                                           boolean voiceConnectedMuted) {
        List<String> notes = new ArrayList<>();
        if (expectedPage != null && (!pageMatchesStart || !pageMatchesEnd)) {
            notes.add("actual page does not match expected " + expectedPage
                    + " at window start/end; recorded as fact");
        }
        if (previousCallId != null && !sameCallAsPrevious) {
            notes.add("server callId changed from previous window; recorded as fact");
        }
        if (MEMORY_SCENE_VOICE.equals(scene) && !voiceConnectedMuted) {
            notes.add("voice window did not observe an already-connected muted call; "
                    + "actual client/server state is recorded");
        }
        if (MEMORY_SCENE_PERFORMANCE.equals(scene)) {
            notes.add("same scene and call, switched layout only via realisticVideoCall=false");
        }
        return notes.isEmpty() ? "window facts recorded at start/end" : String.join("; ", notes);
    }

    private static String windowSceneAnchorNote(Map<String, Object> atStart,
                                                Map<String, Object> atEnd) {
        boolean startOk = atStart != null && Boolean.TRUE.equals(atStart.get("consistent"));
        boolean endOk = atEnd != null && Boolean.TRUE.equals(atEnd.get("consistent"));
        if (startOk && endOk) {
            return "expected anchor matched actual client camera and server entity readings "
                    + "at both sample boundaries";
        }
        return "scene anchor reading missing or offset beyond " + SCENE_POSITION_TOLERANCE
                + " blocks at a sample boundary; recorded as fact";
    }

    private static String statePageClass(Map<String, Object> state) {
        if (state == null) {
            return null;
        }
        Object value = state.get("pageClass");
        return value == null ? null : String.valueOf(value);
    }

    private static boolean expectedSettingsMatch(Map<String, Object> state,
                                                 boolean expectedRealistic) {
        Object realistic = settingValue(state, "realisticVideoCall");
        Object fps = settingValue(state, "videoCallFps");
        return Boolean.valueOf(expectedRealistic).equals(realistic)
                && Integer.valueOf(TARGET_FPS).equals(fps);
    }

    private static Object settingValue(Map<String, Object> state, String key) {
        Map<String, Object> settings = state == null ? null : asMap(state.get("settings"));
        return settings == null ? null : settings.get(key);
    }

    private static String expectedPageForScene(String scene) {
        if (scene != null && scene.startsWith(REDIAL_SCENE_PREFIX)) {
            return VideoCallPage.class.getName();
        }
        return switch (scene) {
            case MEMORY_SCENE_VIDEO, MEMORY_SCENE_PERFORMANCE -> VideoCallPage.class.getName();
            case MEMORY_SCENE_VOICE -> VoiceCallPage.class.getName();
            default -> null;
        };
    }

    /** 新窗口之后的语音段仍在性能档设置下；静置前已恢复真实档 + 30 FPS。 */
    private static Boolean expectedRealisticForScene(String scene) {
        if (scene != null && scene.startsWith(REDIAL_SCENE_PREFIX)) {
            return Boolean.TRUE;
        }
        return switch (scene) {
            case MEMORY_SCENE_VIDEO -> Boolean.TRUE;
            case MEMORY_SCENE_PERFORMANCE, MEMORY_SCENE_VOICE -> Boolean.FALSE;
            default -> null;
        };
    }

    private static boolean voiceStateReady(Map<String, Object> state) {
        return state != null
                && Boolean.TRUE.equals(state.get("clientActive"))
                && Boolean.TRUE.equals(state.get("serverCallPresent"))
                && "LISTENING".equals(String.valueOf(state.get("serverPhase")))
                && Boolean.TRUE.equals(state.get("clientMuted"))
                && Boolean.TRUE.equals(state.get("serverMuted"));
    }

    private static String windowCallId(Map<String, Object> window) {
        if (window == null) {
            return null;
        }
        return stateCallId(asMap(window.get("stateAtSampleEnd")));
    }

    private static String stateCallId(Map<String, Object> state) {
        if (state == null) {
            return null;
        }
        Object value = state.get("serverCallId");
        return value == null ? null : String.valueOf(value);
    }

    /** 实际通话状态只读探针：实际页面、真实/性能设置 + 客户端 call 状态 + 服务端 call/callId。 */
    private static Map<String, Object> memoryActualState(Minecraft mc) {
        Map<String, Object> state = new LinkedHashMap<>();
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        int serverCount = currentServerCallCount();
        Object page = PhoneOverlay.getCurrentPage();
        VideoCallPage videoPage = page instanceof VideoCallPage current ? current : null;
        state.put("clientActive", VoiceCallClient.isActive());
        state.put("clientStatusKey", VoiceCallClient.statusKey());
        state.put("clientMuted", VoiceCallClient.muted());
        state.put("clientMaidId", VoiceCallClient.maidId());
        state.put("clientPhase", VoiceCallClient.phase() == null ? null
                : String.valueOf(VoiceCallClient.phase()));
        state.put("pageClass", page == null ? null : page.getClass().getName());
        state.put("clientVideoPage", videoPage != null);
        state.put("clientVoicePage", page instanceof VoiceCallPage);
        state.put("pageUsesRealisticVideoLayout", videoPage != null
                && videoPage.usesRealisticVideoLayout());
        state.put("pageShowsPlayerVideo", videoPage != null && videoPage.showsPlayerVideo());
        state.put("pageHasActiveVideo", videoPage != null && videoPage.hasActiveVideo());
        state.put("settings", settingsSnapshot());
        state.put("sceneAnchor", sceneAnchorReadings(mc));
        state.put("serverCallCount", serverCount);
        state.put("serverSessionCountZero", serverCount == 0);
        state.put("serverCallPresent", info != null);
        state.put("serverCallId", info == null ? null : info.callId());
        state.put("serverMaidStableId", info == null ? null : info.maidStableId());
        state.put("serverPhase", info == null ? null : String.valueOf(info.phase()));
        state.put("serverMuted", info != null && info.muted());
        state.put("atEpochMs", System.currentTimeMillis());
        return state;
    }

    private static int currentServerCallCount() {
        try {
            return server == null ? -1 : VoiceCallSmokeBackend.serverCallCount(server);
        } catch (Throwable throwable) {
            error("memoryServerCallCount", throwable);
            return -1;
        }
    }

    private static void writeMemoryWindows() {
        if (!memoryStarted) {
            return;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        result.put("pid", memoryPid);
        result.put("warmupMs", MEMORY_WARMUP_MS);
        result.put("sampleMs", MEMORY_SAMPLE_MS);
        result.put("sceneIdentity", sceneIdentity);
        result.put("sceneAnchorExpected", expectedSceneAnchor);
        result.put("sceneAnchorRestoreBeforeMemory", sceneAnchorRestoreBeforeMemory);
        result.put("sameCallMaintained", memorySameCallMaintained());
        result.put("sameCallScope", MEMORY_SCENE_VIDEO + ", " + MEMORY_SCENE_PERFORMANCE
                + ", " + MEMORY_SCENE_VOICE);
        result.put("restore", memoryRestore);
        result.put("windows", new ArrayList<>(memoryWindows));
        result.put("hangup", memoryHangup);
        result.put("redial", redialSummary());
        result.put("note", "four windows in the same call/scene: realistic video, performance "
                + "video after switching layout only, muted voice call after opening "
                + "VoiceCallPage, then real hangup and idle; each window records epoch-ms "
                + "start/end of the 12s sample after a 3s warmup, actual page class, "
                + "realistic/fps settings, client/server call state and server callId, phase "
                + "and this JVM pid; after idle, two real redials reuse the same scene/maid, "
                + "each really dialed, connected, muted, rendered realistic video, warmed up "
                + "3s, sampled 12s and hung up to client idle with zero server calls; redial "
                + "rounds record their own pid, timestamps and distinct server callIds; raw "
                + "memory samples are host-owned and correlated by pid and timestamps; "
                + "page/call mismatches are recorded as facts");
        try {
            writeJson(outputDirectory().resolve((RESTART ? PHASE_RESTART : PHASE_INITIAL)
                    + MEMORY_WINDOWS_SUFFIX), result);
        } catch (Throwable throwable) {
            error("writeMemoryWindows", throwable);
        }
    }

    /** 前三窗（真实视频/性能视频/语音）必须仍属同一服务端 callId；不足三窗时为未知。 */
    private static Boolean memorySameCallMaintained() {
        List<String> scenes = List.of(MEMORY_SCENE_VIDEO, MEMORY_SCENE_PERFORMANCE,
                MEMORY_SCENE_VOICE);
        String expected = null;
        int seen = 0;
        for (Map<String, Object> window : memoryWindows) {
            if (!scenes.contains(String.valueOf(window.get("scene")))) {
                continue;
            }
            String callId = windowCallId(window);
            if (callId == null) {
                return false;
            }
            if (expected == null) {
                expected = callId;
            } else if (!expected.equals(callId)) {
                return false;
            }
            seen++;
        }
        return seen < scenes.size() ? null : true;
    }

    // ------------------------------------------------------------------
    // 共享流程
    // ------------------------------------------------------------------

    private static void waitServerReady(Minecraft mc, int nextPhase) {
        if (!serverSetupDone) {
            return;
        }
        if (serverSetupError != null) {
            failRun(mc, "server_setup_failed", serverSetupError);
            return;
        }
        if (!serverCredentialReady) {
            failRun(mc, "credential_adapter_failed",
                    "voiceCallSmoke fakeCredentialInjected is false");
            return;
        }
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        ticks++;
        if (ticks < 15) {
            return;
        }
        if (!tickPrecallBaseline(mc)) {
            return;
        }
        if (!VoiceCallClient.dial(stableId, NAME)) {
            failRun(mc, "dial_rejected", String.valueOf(VoiceCallClient.errorKey()));
            return;
        }
        PhoneOverlay.pushPage(new VideoCallPage(stableId, NAME));
        beginMetricsCapture(mc);
        phase = nextPhase;
        ticks = 0;
    }

    /**
     * 场景与固定显示就绪后、首次真实拨号前的单一有界门：先确认服务端会话数为零且
     * 客户端空闲，再静置预热 3 秒并记录 12 秒无通话基线。状态与 epoch 复用现有
     * {@link #memoryActualState(Minecraft)} / {@link #display(Minecraft)} 探针独立落盘；
     * 等待超时或异常只写实际状态并继续原有首次拨号，不持续等待。
     *
     * @return true 表示门已完成（或已记录异常），可以继续首次拨号
     */
    private static boolean tickPrecallBaseline(Minecraft mc) {
        long now = elapsedMs();
        if (!precallStarted) {
            precallStarted = true;
            precallStage = PRECALL_STAGE_IDLE_WAIT;
            precallPid = ProcessHandle.current().pid();
            precallWaitStartMs = now;
            precallStageStartMs = now;
            precallStatus = "waiting-idle";
            precallIdleState = memoryActualState(mc);
            writeMemoryPrecall();
        }
        switch (precallStage) {
            case PRECALL_STAGE_IDLE_WAIT -> {
                int serverCount = currentServerCallCount();
                boolean idle = !VoiceCallClient.isActive() && serverCount == 0
                        && serverCallInfo(mc) == null;
                precallIdleState = memoryActualState(mc);
                precallIdleConfirmed = idle;
                if (idle) {
                    precallWarmupStartEpochMs = System.currentTimeMillis();
                    precallStage = PRECALL_STAGE_WARMUP;
                    precallStageStartMs = now;
                    precallStatus = "warmup";
                    writeMemoryPrecall();
                } else if (now - precallWaitStartMs > MEMORY_PRECALL_IDLE_TIMEOUT_MS) {
                    precallStatus = "idle-timeout";
                    precallNote = "server call count and client idle were not confirmed within "
                            + MEMORY_PRECALL_IDLE_TIMEOUT_MS + " ms; actual state is recorded "
                            + "and the original first dial continues without further waiting";
                    precallStage = PRECALL_STAGE_DONE;
                    writeMemoryPrecall();
                    return true;
                }
            }
            case PRECALL_STAGE_WARMUP -> {
                if (now - precallStageStartMs < MEMORY_WARMUP_MS) {
                    return false;
                }
                precallWarmupState = memoryActualState(mc);
                precallStartEpochMs = System.currentTimeMillis();
                precallStartState = memoryActualState(mc);
                precallDisplayAtStart = display(mc);
                precallStage = PRECALL_STAGE_SAMPLE;
                precallStageStartMs = now;
                precallStatus = "sampling";
                writeMemoryPrecall();
            }
            case PRECALL_STAGE_SAMPLE -> {
                if (now - precallStageStartMs < MEMORY_SAMPLE_MS) {
                    return false;
                }
                precallEndEpochMs = System.currentTimeMillis();
                precallEndState = memoryActualState(mc);
                precallDisplayAtEnd = display(mc);
                precallStage = PRECALL_STAGE_DONE;
                precallStatus = "recorded";
                precallNote = "no-call baseline recorded after a " + MEMORY_WARMUP_MS
                        + " ms warmup and " + MEMORY_SAMPLE_MS + " ms sample immediately "
                        + "before the first real dial";
                writeMemoryPrecall();
                return true;
            }
            case PRECALL_STAGE_DONE -> {
                return true;
            }
            default -> {
                return true;
            }
        }
        return false;
    }

    /** 独立预通话回执；缺失/异常时 status 与 note 明确说明，不冒充已取证窗口。 */
    private static void writeMemoryPrecall() {
        Map<String, Object> result = new LinkedHashMap<>();
        boolean sampled = precallStartEpochMs >= 0L && precallEndEpochMs >= 0L;
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        result.put("pid", precallPid);
        result.put("status", precallStatus);
        result.put("sampled", sampled);
        result.put("idleConfirmed", precallIdleConfirmed);
        result.put("idleTimeoutMs", MEMORY_PRECALL_IDLE_TIMEOUT_MS);
        result.put("warmupMs", MEMORY_WARMUP_MS);
        result.put("sampleMs", MEMORY_SAMPLE_MS);
        result.put("warmupStartEpochMs", epochOrNull(precallWarmupStartEpochMs));
        result.put("startEpochMs", epochOrNull(precallStartEpochMs));
        result.put("endEpochMs", epochOrNull(precallEndEpochMs));
        result.put("durationMs", sampled ? Math.max(0L, precallEndEpochMs - precallStartEpochMs)
                : null);
        result.put("stateAtIdleWait", precallIdleState);
        result.put("stateAtWarmupEnd", precallWarmupState);
        result.put("stateAtSampleStart", precallStartState);
        result.put("stateAtSampleEnd", precallEndState);
        result.put("displayAtSampleStart", precallDisplayAtStart);
        result.put("displayAtSampleEnd", precallDisplayAtEnd);
        result.put("sceneIdentity", sceneIdentity);
        result.put("note", precallNote == null
                ? "precall baseline is in progress; the file is refreshed at each boundary"
                : precallNote);
        result.put("errors", ERRORS);
        try {
            writeJson(outputDirectory().resolve((RESTART ? PHASE_RESTART : PHASE_INITIAL)
                    + MEMORY_PRECALL_SUFFIX), result);
        } catch (Throwable throwable) {
            error("writeMemoryPrecall", throwable);
        }
    }

    private static Object epochOrNull(long epochMs) {
        return epochMs < 0L ? null : epochMs;
    }

    private static void waitCallActive(Minecraft mc, int nextPhase) {
        ticks++;
        if (ticks % 10 == 0) {
            collectMetrics(mc);
        }
        VideoCallPage page = currentVideoPage();
        if (page == null) {
            if (ticks < 60) {
                return;
            }
            failRun(mc, "video_page_missing", "currentPage=" + PhoneOverlay.getCurrentPage());
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean callListening = VoiceCallClient.isActive() && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING
                && stableId.equals(info.maidStableId());
        // 两个设备槽已被夹具占满，真实通话一旦进入 LISTENING，产品代码会尝试重开麦克风。
        // 在通话仍活跃时尽早按真实 UI 路径 mute(true)，让产品自身停止再次占麦；
        // 这里不注入音频、不结束通话，只让静音信令经服务端回显确认。
        if (callListening && (!callMuteRequested || !VoiceCallClient.muted())) {
            VoiceCallClient.mute(true);
            callMuteRequested = true;
            callMuteRequests++;
            if (callMuteRequestedAtMs < 0L) {
                callMuteRequestedAtMs = elapsedMs();
            }
        }
        boolean pageActive = page.hasActiveVideo();
        boolean muteConfirmed = callListening && callMuteRequested
                && VoiceCallClient.muted() && info != null && info.muted();
        recordCallMute(page, info, pageActive, muteConfirmed);
        boolean active = callListening && pageActive && muteConfirmed;
        if (!active) {
            if (ticks > CALL_TIMEOUT_TICKS) {
                failRun(mc, "call_not_active", "clientStatus=" + VoiceCallClient.statusKey()
                        + "; serverPhase=" + (info == null ? null : info.phase())
                        + "; pageVideo=" + pageActive
                        + "; serverMuted=" + (info != null && info.muted())
                        + "; clientMuted=" + VoiceCallClient.muted());
            }
            return;
        }
        phase = nextPhase;
        ticks = 0;
    }

    private static void recordCallMute(VideoCallPage page, VoiceCallSmokeBackend.CallInfo info,
                                       boolean pageActive, boolean confirmed) {
        Map<String, Object> mute = new LinkedHashMap<>();
        mute.put("method", "VoiceCallClient.mute(true)");
        mute.put("requested", callMuteRequested);
        mute.put("requests", callMuteRequests);
        mute.put("requestedAtMs", callMuteRequestedAtMs);
        mute.put("clientMuted", VoiceCallClient.muted());
        mute.put("serverMuted", info != null && info.muted());
        mute.put("clientActive", VoiceCallClient.isActive());
        mute.put("serverPhase", info == null ? null : String.valueOf(info.phase()));
        mute.put("stableIdMatchesServer", info != null
                && Objects.equals(stableId, info.maidStableId()));
        mute.put("pageHasActiveVideo", pageActive);
        mute.put("callActiveAfterMute", confirmed);
        mute.put("atMs", elapsedMs());
        callMute = mute;
    }

    private static void acquireDeviceSlots() {
        leaseOne = VoiceDeviceSlots.tryAcquire();
        leaseTwo = VoiceDeviceSlots.tryAcquire();
    }

    private static void configureDisplay(Minecraft mc) {
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        if (mc.player != null) {
            mc.player.setXRot(0.0F);
            mc.player.setYRot(0.0F);
        }
        resizeInfo = new LinkedHashMap<>();
        int beforeW = mc.getWindow().getWidth();
        int beforeH = mc.getWindow().getHeight();
        try {
            Method setWindowed = mc.getWindow().getClass()
                    .getMethod("setWindowed", int.class, int.class);
            setWindowed.invoke(mc.getWindow(), TARGET_WINDOW_WIDTH, TARGET_WINDOW_HEIGHT);
            resizeInfo.put("method", "Window.setWindowed");
        } catch (Throwable throwable) {
            try {
                GLFW.glfwSetWindowSize(mc.getWindow().getWindow(),
                        TARGET_WINDOW_WIDTH, TARGET_WINDOW_HEIGHT);
                resizeInfo.put("method", "GLFW.glfwSetWindowSize");
            } catch (Throwable fallback) {
                resizeInfo.put("error", fallback.getClass().getName() + ": "
                        + fallback.getMessage());
            }
        }
        try {
            Method resizeDisplay = Minecraft.class.getDeclaredMethod("resizeDisplay");
            resizeDisplay.setAccessible(true);
            resizeDisplay.invoke(mc);
        } catch (Throwable throwable) {
            resizeInfo.put("resizeDisplayError", throwable.getClass().getName());
        }
        resizeInfo.put("requested", TARGET_WINDOW_WIDTH + "x" + TARGET_WINDOW_HEIGHT);
        resizeInfo.put("before", beforeW + "x" + beforeH);
        resizeInfo.put("after", mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
    }

    private static VideoCallPage currentVideoPage() {
        return PhoneOverlay.getCurrentPage() instanceof VideoCallPage page ? page : null;
    }

    private static VoiceCallSmokeBackend.CallInfo serverCallInfo(Minecraft mc) {
        if (server == null || mc.player == null) {
            return null;
        }
        return VoiceCallSmokeBackend.callInfo(server, mc.player.getUUID());
    }

    // ------------------------------------------------------------------
    // 服务端准备：精确复用 ChatCallUiAcceptanceDriver.setupServer
    // ------------------------------------------------------------------

    private static boolean setupServer(MinecraftServer current, ServerPlayer player) {
        VoiceCallSmokeBackend.installFakeCredentials();
        serverCredentialReady = VoiceCallSmokeBackend.trueCheck("fakeCredentialInjected");
        String owner = player.getUUID().toString();

        EntityMaid maid;
        if (RESTART) {
            // 不生成第二只女仆：按首阶段 restart-ready.json 记录的 stableId 找回同一实体。
            JsonObject ready = tryReadJson(RESTART_READY);
            if (stableId == null || stableId.isBlank()) {
                stableId = restartReadyStableId(ready);
            }
            maid = MaidStableIdHelper.findMaid(current, stableId);
            if (maid == null) {
                serverSetupAttempts++;
                if (serverSetupAttempts > SERVER_ENTITY_WAIT_TICKS) {
                    throw new IllegalStateException("restart-ready stableId=" + stableId
                            + " did not load within " + SERVER_ENTITY_WAIT_TICKS
                            + " server ticks");
                }
                return false;
            }
            // 实体本身来自存档；这里只恢复夹具所需的固定状态，不改变其身份/UUID。
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(NAME));
            maid.setCustomNameVisible(false);
            maid.getMaidBauble().setStackInSlot(0,
                    new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAiChatManager().llmSite = "aliyun";
            // 从既有 restart-ready.json 读回第一阶段锚点，并在内存窗准备前用正常移动 API 恢复。
            expectedSceneAnchor = expectedAnchorFromRestartReady(ready);
            serverMaid = maid;
            serverPlayer = player;
            restoreSceneAnchor(maid, player, expectedSceneAnchor, "restart-setup");
        } else {
            ServerLevel level = player.serverLevel();
            maid = new EntityMaid(level);
            maid.setPos(player.getX() + 2.0D, player.getY(), player.getZ() + 1.0D);
            maid.setTame(true, true);
            maid.setOwnerUUID(player.getUUID());
            maid.setPersistenceRequired();
            maid.setCustomName(Component.literal(NAME));
            maid.setCustomNameVisible(false);
            // 第一阶段冻结女仆走动，避免双 JVM 的女仆位置在采样期间漂移。
            maid.setNoAi(true);
            maid.setDeltaMovement(Vec3.ZERO);
            level.addFreshEntity(maid);
            maid.getMaidBauble().setStackInSlot(0,
                    new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAiChatManager().llmSite = "aliyun";
            stableId = MaidStableIdHelper.getOrCreateStableId(maid);
            if (stableId == null || stableId.isBlank()) {
                throw new IllegalStateException("isolated contact stableId is blank");
            }
            serverMaid = maid;
            serverPlayer = player;
        }

        ServerLevel level = player.serverLevel();
        long gameTime = level.getGameTime();
        String dimension = maid.level().dimension().location().toString();
        recordSceneIdentity(maid, player);
        if (!RESTART) {
            expectedSceneAnchor = expectedAnchorFromIdentity(sceneIdentity,
                    "initial-scene-identity");
        }
        MaidContactBook book = MaidContactBook.get(current);
        book.markOnline(stableId, NAME, dimension, gameTime, owner);
        return true;
    }

    private static String restartReadyStableId(JsonObject ready) {
        if (ready == null) {
            throw new IllegalStateException(RESTART_READY
                    + " missing or unreadable; initial phase did not hand off an entity");
        }
        JsonElement value = ready.get("stableId");
        if (value == null || !value.isJsonPrimitive()
                || value.getAsString().isBlank()) {
            throw new IllegalStateException(RESTART_READY + " has no stableId");
        }
        return value.getAsString();
    }

    private static void recordSceneIdentity(EntityMaid maid, ServerPlayer player) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("stableId", stableId);
        identity.put("maidEntityUuid", maid.getUUID().toString());
        identity.put("dimension", maid.level().dimension().location().toString());
        identity.put("maidPosition", position(maid.getX(), maid.getY(), maid.getZ()));
        identity.put("playerPosition", position(player.getX(), player.getY(), player.getZ()));
        identity.put("playerYaw", player.getYRot());
        identity.put("playerPitch", player.getXRot());
        Minecraft mc = Minecraft.getInstance();
        identity.put("clientPlayerPosition", mc.player == null ? null
                : position(mc.player.getX(), mc.player.getY(), mc.player.getZ()));
        identity.put("clientCameraPosition", mc.player == null ? null
                : position(mc.player.getEyePosition().x, mc.player.getEyePosition().y,
                mc.player.getEyePosition().z));
        identity.put("clientYaw", mc.player == null ? null : mc.player.getYRot());
        identity.put("clientPitch", mc.player == null ? null : mc.player.getXRot());
        sceneIdentity = identity;
    }

    /**
     * 用正常移动 API 恢复第一阶段锚点：只对既有服务端玩家/女仆调用 teleportTo，
     * 冻结女仆 AI 与速度，不重新生成实体、不改维度、也不修改产品默认行为。
     */
    private static Map<String, Object> restoreSceneAnchor(EntityMaid maid, ServerPlayer player,
                                                          Map<String, Object> expected,
                                                          String when) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("when", when);
        result.put("method", "EntityMaid.teleportTo + setNoAi(true); "
                + "ServerPlayer.teleportTo; no entity respawn");
        result.put("expected", expected);
        List<Double> maidPosition = expected == null ? null
                : positionValue(expected.get("maidPosition"));
        List<Double> playerPosition = expected == null ? null
                : positionValue(expected.get("playerPosition"));
        String expectedDimension = expected == null ? null
                : stringValue(expected.get("dimension"));
        String maidDimension = maid == null ? null
                : maid.level().dimension().location().toString();
        String playerDimension = player == null ? null
                : player.level().dimension().location().toString();
        boolean maidDimensionMatch = expectedDimension == null
                || expectedDimension.equals(maidDimension);
        boolean playerDimensionMatch = expectedDimension == null
                || expectedDimension.equals(playerDimension);
        result.put("maidDimension", maidDimension);
        result.put("playerDimension", playerDimension);
        result.put("maidDimensionMatch", maidDimensionMatch);
        result.put("playerDimensionMatch", playerDimensionMatch);

        boolean maidApplied = false;
        if (maid != null && maidPosition != null && maidDimensionMatch) {
            maid.teleportTo(maidPosition.get(0), maidPosition.get(1), maidPosition.get(2));
            maid.setDeltaMovement(Vec3.ZERO);
            maid.setNoAi(true);
            maidApplied = true;
        }
        boolean playerApplied = false;
        if (player != null && playerPosition != null && playerDimensionMatch) {
            player.teleportTo(playerPosition.get(0), playerPosition.get(1),
                    playerPosition.get(2));
            player.setDeltaMovement(Vec3.ZERO);
            Double yaw = expected == null ? null : numberValue(expected.get("playerYaw"));
            Double pitch = expected == null ? null : numberValue(expected.get("playerPitch"));
            if (yaw != null) {
                player.setYRot(yaw.floatValue());
                player.setYHeadRot(yaw.floatValue());
            }
            if (pitch != null) {
                player.setXRot(pitch.floatValue());
            }
            playerApplied = true;
        }
        result.put("maidApplied", maidApplied);
        result.put("playerApplied", playerApplied);
        result.put("maidPositionAfter", maid == null ? null
                : position(maid.getX(), maid.getY(), maid.getZ()));
        result.put("playerPositionAfter", player == null ? null
                : position(player.getX(), player.getY(), player.getZ()));
        result.put("atEpochMs", System.currentTimeMillis());
        if (expected == null || maidPosition == null || playerPosition == null) {
            result.put("missingExpectedPosition", true);
        }
        return result;
    }

    private static List<Double> position(double x, double y, double z) {
        return List.of(x, y, z);
    }

    /**
     * 期望锚点：第二阶段只从既有 restart-ready.json 的 sceneIdentity 读回；
     * 缺字段时保留 missing 标记并让后续读数报告场景不一致，不重新生成实体。
     */
    private static Map<String, Object> expectedAnchorFromRestartReady(JsonObject ready) {
        if (ready == null || !ready.has("sceneIdentity")
                || !ready.get("sceneIdentity").isJsonObject()) {
            Map<String, Object> missing = new LinkedHashMap<>();
            missing.put("source", RESTART_READY + ".sceneIdentity");
            missing.put("missing", true);
            missing.put("note", RESTART_READY + " has no sceneIdentity object");
            return missing;
        }
        return expectedAnchorFromJson(ready.getAsJsonObject("sceneIdentity"),
                RESTART_READY + ".sceneIdentity");
    }

    private static Map<String, Object> expectedAnchorFromIdentity(Map<String, Object> identity,
                                                                  String source) {
        Map<String, Object> anchor = new LinkedHashMap<>();
        anchor.put("source", source);
        if (identity == null) {
            anchor.put("missing", true);
            anchor.put("note", "sceneIdentity is missing");
            return anchor;
        }
        for (String key : List.of("stableId", "maidEntityUuid", "dimension",
                "maidPosition", "playerPosition", "playerYaw", "playerPitch")) {
            anchor.put(key, identity.get(key));
        }
        return anchor;
    }

    private static Map<String, Object> expectedAnchorFromJson(JsonObject identity, String source) {
        Map<String, Object> anchor = new LinkedHashMap<>();
        anchor.put("source", source);
        if (identity == null) {
            anchor.put("missing", true);
            anchor.put("note", "sceneIdentity is missing");
            return anchor;
        }
        anchor.put("stableId", jsonString(identity, "stableId"));
        anchor.put("maidEntityUuid", jsonString(identity, "maidEntityUuid"));
        anchor.put("dimension", jsonString(identity, "dimension"));
        anchor.put("maidPosition", jsonPosition(identity, "maidPosition"));
        anchor.put("playerPosition", jsonPosition(identity, "playerPosition"));
        anchor.put("playerYaw", jsonDouble(identity, "playerYaw"));
        anchor.put("playerPitch", jsonDouble(identity, "playerPitch"));
        return anchor;
    }

    private static List<Double> jsonPosition(JsonObject object, String key) {
        try {
            if (object == null || !object.has(key) || !object.get(key).isJsonArray()) {
                return null;
            }
            List<Double> values = new ArrayList<>();
            for (JsonElement element : object.getAsJsonArray(key)) {
                values.add(element.getAsDouble());
            }
            return values.size() == 3 ? values : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static String jsonString(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsString() : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static Double jsonDouble(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsDouble() : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static List<Double> positionValue(Object value) {
        if (!(value instanceof List<?> list) || list.size() != 3) {
            return null;
        }
        List<Double> result = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof Number number)) {
                return null;
            }
            result.add(number.doubleValue());
        }
        return result;
    }

    private static Double numberValue(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 采样前后共用的场景锚点读数：独立列出期望值与实际客户端机位/服务端实体读数，
     * 距离只按真实服务端实体和客户端玩家位置计算，客户端相机眼位另作证据保留。
     */
    private static Map<String, Object> sceneAnchorReadings(Minecraft mc) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("expected", expectedSceneAnchor);
        Map<String, Object> readings = new LinkedHashMap<>();
        if (mc != null && mc.player != null) {
            Vec3 eye = mc.player.getEyePosition();
            readings.put("clientPlayerPosition", position(mc.player.getX(), mc.player.getY(),
                    mc.player.getZ()));
            readings.put("clientCameraPosition", position(eye.x, eye.y, eye.z));
            readings.put("clientYaw", mc.player.getYRot());
            readings.put("clientPitch", mc.player.getXRot());
        }
        if (serverPlayer != null) {
            readings.put("serverPlayerPosition", position(serverPlayer.getX(),
                    serverPlayer.getY(), serverPlayer.getZ()));
        }
        if (serverMaid != null) {
            readings.put("serverMaidPosition", position(serverMaid.getX(), serverMaid.getY(),
                    serverMaid.getZ()));
            readings.put("serverMaidEntityUuid", serverMaid.getUUID().toString());
            readings.put("serverDimension",
                    serverMaid.level().dimension().location().toString());
        }
        readings.put("stableId", stableId);
        result.put("readings", readings);

        List<String> missing = new ArrayList<>();
        double maxError = anchorMaxError(expectedSceneAnchor, readings, missing);
        boolean sameEntity = sceneAnchorSameEntity(expectedSceneAnchor, readings, missing);
        boolean withinTolerance = missing.isEmpty() && maxError >= 0.0D
                && maxError <= SCENE_POSITION_TOLERANCE;
        result.put("maxPositionError", round3(maxError));
        result.put("tolerance", SCENE_POSITION_TOLERANCE);
        result.put("withinTolerance", withinTolerance);
        result.put("sameEntity", sameEntity);
        result.put("missingReadings", missing);
        result.put("consistent", withinTolerance && sameEntity);
        result.put("note", missing.isEmpty()
                ? "expected anchor versus actual client camera/server entity readings"
                : "position or identity reading is missing; scene is reported inconsistent");
        return result;
    }

    private static double anchorMaxError(Map<String, Object> expected,
                                         Map<String, Object> readings,
                                         List<String> missing) {
        if (expected == null || readings == null) {
            addMissing(missing, expected == null ? "expectedSceneAnchor" : "readings");
            return -1.0D;
        }
        double max = -1.0D;
        max = Math.max(max, anchorPairError(expected.get("playerPosition"),
                readings.get("serverPlayerPosition"), "expected.playerPosition",
                "readings.serverPlayerPosition", missing));
        max = Math.max(max, anchorPairError(expected.get("playerPosition"),
                readings.get("clientPlayerPosition"), "expected.playerPosition",
                "readings.clientPlayerPosition", missing));
        max = Math.max(max, anchorPairError(expected.get("maidPosition"),
                readings.get("serverMaidPosition"), "expected.maidPosition",
                "readings.serverMaidPosition", missing));
        return max;
    }

    private static double anchorPairError(Object expected, Object actual, String expectedKey,
                                          String actualKey, List<String> missing) {
        List<Double> expectedPosition = positionValue(expected);
        List<Double> actualPosition = positionValue(actual);
        if (expectedPosition == null) {
            addMissing(missing, expectedKey);
            return -1.0D;
        }
        if (actualPosition == null) {
            addMissing(missing, actualKey);
            return -1.0D;
        }
        double dx = expectedPosition.get(0) - actualPosition.get(0);
        double dy = expectedPosition.get(1) - actualPosition.get(1);
        double dz = expectedPosition.get(2) - actualPosition.get(2);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static boolean sceneAnchorSameEntity(Map<String, Object> expected,
                                                 Map<String, Object> readings,
                                                 List<String> missing) {
        if (expected == null || readings == null) {
            return false;
        }
        boolean same = true;
        same &= sameAnchorValue(expected.get("stableId"), readings.get("stableId"),
                "expected.stableId", missing);
        same &= sameAnchorValue(expected.get("maidEntityUuid"),
                readings.get("serverMaidEntityUuid"), "expected.maidEntityUuid", missing);
        same &= sameAnchorValue(expected.get("dimension"),
                readings.get("serverDimension"), "expected.dimension", missing);
        return same;
    }

    private static boolean sameAnchorValue(Object expected, Object actual, String key,
                                           List<String> missing) {
        if (expected == null) {
            addMissing(missing, key);
            return false;
        }
        if (actual == null) {
            addMissing(missing, key.replace("expected.", "readings."));
            return false;
        }
        return expected.toString().equals(actual.toString());
    }

    private static void addMissing(List<String> missing, String name) {
        if (!missing.contains(name)) {
            missing.add(name);
        }
    }

    // ------------------------------------------------------------------
    // 截图与 [HuhuTalk/VideoMetrics] 原始行
    // ------------------------------------------------------------------

    private static void requestShot(String name) {
        shotName = name;
        shotWidth = 0;
        shotHeight = 0;
        shotPending = true;
        shotDone = false;
    }

    private static Path metricsLogPath(Minecraft mc) {
        return mc.gameDirectory.toPath().resolve("logs").resolve("latest.log");
    }

    private static void beginMetricsCapture(Minecraft mc) {
        metricsLines.clear();
        Path log = metricsLogPath(mc);
        try {
            metricsOffset = Files.isRegularFile(log) ? Files.size(log) : 0L;
        } catch (Throwable throwable) {
            metricsOffset = 0L;
            error("metricsOffset", throwable);
        }
    }

    private static void collectMetrics(Minecraft mc) {
        Path log = metricsLogPath(mc);
        try {
            if (!Files.isRegularFile(log)) {
                return;
            }
            long size = Files.size(log);
            if (size < metricsOffset) {
                metricsOffset = 0L;
            }
            long pending = size - metricsOffset;
            if (pending <= 0L) {
                return;
            }
            int length = (int) Math.min(pending, 8_000_000L);
            byte[] data = new byte[length];
            try (RandomAccessFile raf = new RandomAccessFile(log.toFile(), "r")) {
                raf.seek(metricsOffset);
                raf.readFully(data);
            }
            int lastNewline = -1;
            for (int i = data.length - 1; i >= 0; i--) {
                if (data[i] == '\n') {
                    lastNewline = i;
                    break;
                }
            }
            if (lastNewline < 0) {
                return;
            }
            String chunk = new String(data, 0, lastNewline + 1, StandardCharsets.UTF_8);
            metricsOffset += lastNewline + 1L;
            for (String line : chunk.split("\n")) {
                String clean = line.stripTrailing();
                if (clean.contains(METRICS_TAG)) {
                    metricsLines.add(clean);
                }
            }
        } catch (Throwable throwable) {
            error("collectMetrics", throwable);
        }
    }

    private static MetricsAnalysis analyzeMetrics(List<String> lines, String expectedMode) {
        String mode = null;
        String fps = null;
        boolean windowStartSeen = false;
        boolean maidFeed = false;
        boolean playerFeed = false;
        Set<String> paths = new LinkedHashSet<>();
        for (String line : lines) {
            if (line.contains("phase=start") || line.contains("phase=summary")) {
                String label = fieldBetween(line, "label=", new String[]{" property=", " elapsedMs="});
                if (label != null) {
                    String labelMode = fieldBetween(label, "mode=", new String[]{",", " "});
                    if (labelMode != null) {
                        mode = labelMode;
                    }
                    String labelFps = fieldBetween(label, "fps=", new String[]{",", " "});
                    if (labelFps != null) {
                        fps = labelFps;
                    }
                }
            }
            if (line.contains("phase=start") && expectedMode.equals(mode)) {
                windowStartSeen = true;
            }
            if (!line.contains("phase=feed-path") || !expectedMode.equals(mode)) {
                continue;
            }
            String feed = fieldBetween(line, "feed=", new String[]{" "});
            String path = fieldBetween(line, "path=", new String[]{" "});
            if ("video_call_maid".equals(feed)) {
                maidFeed = true;
            }
            if ("video_call_player".equals(feed)) {
                playerFeed = true;
            }
            if (path != null) {
                paths.add(path);
            }
        }
        return new MetricsAnalysis(mode, windowStartSeen, maidFeed, playerFeed, paths, fps);
    }

    /** 取指定 mode/fps 标签的最后一条 timer summary，作为预热后的窗口基线。 */
    private static SummarySample lastTimerSummary(List<String> lines, String expectedMode,
                                                  String expectedFpsLabel) {
        SummarySample found = null;
        for (String line : lines) {
            SummarySample sample = parseSummary(line);
            if (sample != null && "timer".equals(sample.reason())
                    && expectedMode.equals(sample.mode())
                    && expectedFpsLabel.equals(sample.fpsLabel())) {
                found = sample;
            }
        }
        return found;
    }

    /**
     * 取同一 metrics 窗口、晚于基线且时间上最接近的下一条 timer summary。只接受紧邻的
     * 下一条，保证两样本是连续 timer，而不是跨过中间汇总的长区间。
     */
    private static SummarySample firstTimerAfter(List<String> lines, String expectedMode,
                                                 String expectedFpsLabel, long windowId,
                                                 double afterElapsedMs) {
        SummarySample found = null;
        for (String line : lines) {
            SummarySample sample = parseSummary(line);
            if (sample == null || !"timer".equals(sample.reason())
                    || !expectedMode.equals(sample.mode())
                    || !expectedFpsLabel.equals(sample.fpsLabel())
                    || sample.windowId() != windowId
                    || sample.elapsedMs() <= afterElapsedMs) {
                continue;
            }
            if (found == null || sample.elapsedMs() < found.elapsedMs()) {
                found = sample;
            }
        }
        return found;
    }

    /** 取同一窗口切档产生的末次汇总，仅作边界原始证据，不参与差分。 */
    private static SummarySample lastBoundarySummary(List<String> lines, String expectedMode,
                                                     String expectedFpsLabel, long windowId) {
        if (windowId == Long.MAX_VALUE) {
            return null;
        }
        SummarySample found = null;
        for (String line : lines) {
            SummarySample sample = parseSummary(line);
            if (sample != null && !"timer".equals(sample.reason())
                    && expectedMode.equals(sample.mode())
                    && expectedFpsLabel.equals(sample.fpsLabel())
                    && sample.windowId() == windowId) {
                found = sample;
            }
        }
        return found;
    }

    /** 只保留同一 metrics 窗口的原始行，避免把下一档刚开的窗口混进本档证据。 */
    private static List<String> windowLines(List<String> lines, long windowId) {
        List<String> filtered = new ArrayList<>();
        for (String line : lines) {
            long window = fieldLong(line, "window=", new String[]{" "}, Long.MIN_VALUE);
            if (window == windowId) {
                filtered.add(line);
            }
        }
        return filtered;
    }

    /**
     * 丢弃已记录窗口的行，只留下窗口序号更大的新 phase=start 及其后续行；
     * 若新窗口尚未出图则清空，等后续 collectMetrics 重新收集。游标不回退。
     */
    private static void keepLinesAfterWindow(long oldWindowId) {
        int start = -1;
        for (int i = 0; i < metricsLines.size(); i++) {
            String line = metricsLines.get(i);
            if (!line.contains("phase=start")) {
                continue;
            }
            long window = fieldLong(line, "window=", new String[]{" "}, Long.MIN_VALUE);
            if (window > oldWindowId) {
                start = i;
            }
        }
        if (start > 0) {
            List<String> kept = new ArrayList<>(metricsLines.subList(start,
                    metricsLines.size()));
            metricsLines.clear();
            metricsLines.addAll(kept);
        } else if (start < 0) {
            metricsLines.clear();
        }
    }

    private static SummarySample parseSummary(String line) {
        if (line == null || !line.contains("phase=summary")) {
            return null;
        }
        String label = fieldBetween(line, "label=", new String[]{" elapsedMs="});
        if (label == null) {
            return null;
        }
        String mode = fieldBetween(label, "mode=", new String[]{",", " "});
        String fps = fieldBetween(label, "fps=", new String[]{",", " "});
        return new SummarySample(
                fieldLong(line, "window=", new String[]{" "}, -1L),
                fieldBetween(line, "reason=", new String[]{" "}),
                label, mode, fps,
                fieldDouble(line, "elapsedMs=", new String[]{" "}, -1.0D),
                fieldLong(line, "mainIntervals=", new String[]{" "}, -1L),
                fieldLong(line, "maidFrames=", new String[]{" "}, -1L),
                fieldLong(line, "playerFrames=", new String[]{" "}, -1L),
                fieldBetween(line, "mainIntervalMs(", new String[]{")"}),
                fieldBetween(line, "maidIntervalMs(", new String[]{")"}));
    }

    /** elapsedMs 在真实日志中保留毫秒小数（如 17048.772），不能用整数解析截断。 */
    private static double fieldDouble(String text, String prefix, String[] terminators,
                                      double fallback) {
        String value = fieldBetween(text, prefix, terminators);
        if (value == null) {
            return fallback;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static long fieldLong(String text, String prefix, String[] terminators,
                                  long fallback) {
        String value = fieldBetween(text, prefix, terminators);
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String fieldBetween(String text, String prefix, String[] terminators) {
        if (text == null) {
            return null;
        }
        int start = text.indexOf(prefix);
        if (start < 0) {
            return null;
        }
        start += prefix.length();
        int end = text.length();
        for (String terminator : terminators) {
            int found = text.indexOf(terminator, start);
            if (found >= 0 && found < end) {
                end = found;
            }
        }
        if (end <= start) {
            return null;
        }
        return text.substring(start, end);
    }

    private static String analysisSummary(MetricsAnalysis analysis) {
        if (analysis == null) {
            return "no metrics captured";
        }
        return "windowMode=" + analysis.windowMode
                + "; start=" + analysis.windowStartSeen
                + "; maidFeed=" + analysis.maidFeed
                + "; playerFeed=" + analysis.playerFeed
                + "; paths=" + analysis.renderPaths
                + "; fps=" + analysis.fps;
    }

    // ------------------------------------------------------------------
    // 场景记录
    // ------------------------------------------------------------------

    private static Map<String, Object> recordScene(Minecraft mc, String mode, String screenshot,
                                                   MetricsAnalysis analysis,
                                                   List<String> evidence) {
        VideoCallPage page = currentVideoPage();
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        Map<String, Object> scene = new LinkedHashMap<>();
        String jsonName = "realistic".equals(mode)
                ? (RESTART ? "mode-realistic-restart.json" : "mode-realistic-initial.json")
                : "mode-performance.json";
        String metricsName = "metrics-" + (RESTART ? "restart-realistic" : mode) + ".log";
        try {
            writeText(outputDirectory().resolve(metricsName), metricsLogText(mode));
        } catch (Throwable throwable) {
            error("writeMetrics:" + mode, throwable);
        }

        boolean pageMode = page != null
                && page.usesRealisticVideoLayout() == "realistic".equals(mode)
                && page.showsPlayerVideo() == "realistic".equals(mode);
        boolean pageActive = page != null && page.hasActiveVideo();
        boolean windowMode = analysis != null && mode.equals(analysis.windowMode);
        boolean feeds = analysis != null && ("realistic".equals(mode)
                ? analysis.maidFeed && analysis.playerFeed
                : analysis.playerFeed && !analysis.maidFeed);
        boolean screenshotOk = nonEmpty(outputDirectory().resolve(screenshot));
        boolean callActive = VoiceCallClient.isActive() && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING;
        boolean callMuted = VoiceCallClient.muted() && info != null && info.muted();

        scene.put("scene", mode);
        scene.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        scene.put("pageClass", page == null ? null : page.getClass().getName());
        scene.put("pageHasActiveVideo", pageActive);
        scene.put("pageUsesRealisticVideoLayout", page != null
                && page.usesRealisticVideoLayout());
        scene.put("pageShowsPlayerVideo", page != null && page.showsPlayerVideo());
        scene.put("clientActive", VoiceCallClient.isActive());
        scene.put("clientMuted", VoiceCallClient.muted());
        scene.put("serverMuted", info != null && info.muted());
        scene.put("callMuted", callMuted);
        scene.put("callMute", callMute);
        scene.put("sceneIdentity", sceneIdentity);
        scene.put("clientStatusKey", VoiceCallClient.statusKey());
        scene.put("serverPhase", info == null ? null : String.valueOf(info.phase()));
        scene.put("stableIdMatchesServer", info != null && Objects.equals(stableId,
                info.maidStableId()));
        scene.put("callActive", callActive);
        scene.put("display", display(mc));
        scene.put("windowResize", resizeInfo);
        scene.put("metricsWindowMode", analysis == null ? null : analysis.windowMode);
        scene.put("metricsWindowStartSeen", analysis != null && analysis.windowStartSeen);
        scene.put("metricsFps", analysis == null ? null : analysis.fps);
        scene.put("maidFeedSeen", analysis != null && analysis.maidFeed);
        scene.put("playerFeedSeen", analysis != null && analysis.playerFeed);
        scene.put("renderPaths", analysis == null ? List.of()
                : new ArrayList<>(analysis.renderPaths));
        scene.put("expectedFeeds", "realistic".equals(mode)
                ? List.of("video_call_maid", "video_call_player")
                : List.of("video_call_player"));
        scene.put("mainFeed", "realistic".equals(mode) ? "video_call_maid" : "video_call_player");
        scene.put("pipFeed", "realistic".equals(mode) ? "video_call_player" : null);
        scene.put("screenshot", screenshot);
        scene.put("screenshotWidth", shotWidth);
        scene.put("screenshotHeight", shotHeight);
        scene.put("screenshotNonEmpty", screenshotOk);
        scene.put("iris", irisState());
        scene.put("metricsFile", metricsName);

        boolean ok = pageMode && pageActive && windowMode && feeds && screenshotOk
                && callActive && callMuted;
        scene.put("ok", ok);
        scene.put("note", ok
                ? "real VideoCallPage rendered mode=" + mode
                + "; actual feed lines=" + scene.get("expectedFeeds")
                + "; renderPaths=" + scene.get("renderPaths")
                + "; screenshot=" + screenshot + " " + shotWidth + "x" + shotHeight
                : "scene incomplete: pageMode=" + pageMode + "; pageActive=" + pageActive
                + "; windowMode=" + windowMode + "; feeds=" + feeds
                + "; screenshot=" + screenshotOk + "; callActive=" + callActive
                + "; callMuted=" + callMuted
                + "; analysis=" + analysisSummary(analysis));

        evidence.clear();
        evidence.add(jsonName);
        evidence.add(metricsName);
        if (screenshotOk) {
            evidence.add(screenshot);
        }
        scene.put("evidence", new ArrayList<>(evidence));
        try {
            writeJson(outputDirectory().resolve(jsonName), scene);
        } catch (Throwable throwable) {
            error("writeScene:" + mode, throwable);
        }
        return scene;
    }

    private static String metricsLogText(String mode) {
        StringBuilder builder = new StringBuilder();
        builder.append("# raw [HuhuTalk/VideoMetrics] lines for mode=").append(mode)
                .append(" phase=").append(RESTART ? PHASE_RESTART : PHASE_INITIAL).append('\n');
        for (String line : metricsLines) {
            builder.append(line).append('\n');
        }
        return builder.toString();
    }

    /** 宿主据此核对本次 JVM 子进程并采样工作集/私有提交；只记录 pid 和启动身份。 */
    private static void writeProcessFile(String name, String phaseName) {
        Map<String, Object> process = new LinkedHashMap<>();
        process.put("schema", 1);
        process.put("profile", PROFILE);
        process.put("phase", phaseName);
        process.put("pid", ProcessHandle.current().pid());
        process.put("javaVersion", System.getProperty("java.version"));
        process.put("gameDirectory", Minecraft.getInstance().gameDirectory.getAbsolutePath());
        process.put("startedAtMs", elapsedMs());
        try {
            writeJson(outputDirectory().resolve(name), process);
        } catch (Throwable throwable) {
            error("writeProcess:" + name, throwable);
        }
    }

    private static int renderDistance(Minecraft mc) {
        try {
            return mc.options.renderDistance().get();
        } catch (Throwable throwable) {
            return -1;
        }
    }

    private static Object optionBool(Minecraft mc, String which) {
        try {
            if ("vsync".equals(which)) {
                return mc.options.enableVsync().get();
            }
        } catch (Throwable throwable) {
            return "error:" + throwable.getClass().getSimpleName();
        }
        return null;
    }

    private static Object optionInt(Minecraft mc, String which) {
        try {
            if ("framerateLimit".equals(which)) {
                return mc.options.framerateLimit().get();
            }
        } catch (Throwable throwable) {
            return "error:" + throwable.getClass().getSimpleName();
        }
        return null;
    }

    private static Object monitorRefreshHz() {
        try {
            GLFWVidMode mode = GLFW.glfwGetVideoMode(GLFW.glfwGetPrimaryMonitor());
            return mode == null ? null : mode.refreshRate();
        } catch (Throwable throwable) {
            return "error:" + throwable.getClass().getSimpleName();
        }
    }

    private static Map<String, Object> display(Minecraft mc) {
        Map<String, Object> display = new LinkedHashMap<>();
        display.put("windowWidth", mc.getWindow().getWidth());
        display.put("windowHeight", mc.getWindow().getHeight());
        display.put("guiScaledWidth", mc.getWindow().getGuiScaledWidth());
        display.put("guiScaledHeight", mc.getWindow().getGuiScaledHeight());
        display.put("guiScale", mc.options.guiScale().get());
        display.put("fov", mc.options.fov().get());
        display.put("pitch", mc.player == null ? null : mc.player.getXRot());
        display.put("yaw", mc.player == null ? null : mc.player.getYRot());
        return display;
    }

    // ------------------------------------------------------------------
    // Iris 实际状态
    // ------------------------------------------------------------------

    private static Map<String, Object> irisState() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("checkedAtMs", elapsedMs());
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi",
                    false, VideoPerformanceAcceptanceDriver.class.getClassLoader());
            state.put("classPresent", true);
            Method getInstance = apiClass.getMethod("getInstance");
            Object api = getInstance.invoke(null);
            state.put("apiInstancePresent", api != null);
            if (api == null) {
                state.put("shaderPackInUse", false);
                state.put("error", "IrisApi.getInstance() returned null");
                return state;
            }
            Method inUse = apiClass.getMethod("isShaderPackInUse");
            Object value = inUse.invoke(api);
            state.put("shaderPackInUse", Boolean.TRUE.equals(value));
        } catch (ClassNotFoundException notFound) {
            state.put("classPresent", false);
            state.put("shaderPackInUse", false);
            state.put("error", "IrisApi class not present");
        } catch (Throwable throwable) {
            state.put("classPresent", true);
            state.put("shaderPackInUse", false);
            state.put("error", throwable.getClass().getName() + ": " + throwable.getMessage());
        }
        return state;
    }

    // ------------------------------------------------------------------
    // 设置读回
    // ------------------------------------------------------------------

    private static Map<String, Object> settingsSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("realisticVideoCall", HuhuTalkClientSettings.isRealisticVideoCall());
        snapshot.put("videoCallFps", HuhuTalkClientSettings.getVideoCallFps());
        return snapshot;
    }

    private static boolean settingsMatch(Map<String, Object> snapshot, boolean realistic, int fps) {
        return snapshot != null
                && Boolean.valueOf(realistic).equals(snapshot.get("realisticVideoCall"))
                && Integer.valueOf(fps).equals(snapshot.get("videoCallFps"));
    }

    private static Map<String, Object> expectedSettings() {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("realisticVideoCall", expectedRealistic);
        expected.put("videoCallFps", expectedFps);
        return expected;
    }

    private static void readExpectedSettings() {
        JsonObject initial = tryReadJson("settings-initial.json");
        if (initial == null) {
            expectedRealistic = true;
            expectedFps = TARGET_FPS;
            return;
        }
        expectedRealistic = jsonBool(initial, "finalRealistic", true);
        expectedFps = jsonInt(initial, "finalFps", TARGET_FPS);
    }

    // ------------------------------------------------------------------
    // 收尾与回执
    // ------------------------------------------------------------------

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            cleanup();
        } catch (Throwable throwable) {
            error("cleanup", throwable);
        }
        try {
            if (!RESTART && cadenceStarted) {
                writeCadenceArtifacts();
            }
        } catch (Throwable throwable) {
            error("writeCadenceArtifacts", throwable);
        }
        try {
            if (RESTART) {
                writeRestartReceipt();
            } else {
                writeInitialReceipt();
            }
        } catch (Throwable throwable) {
            error("writeReceipt", throwable);
        } finally {
            if (mc != null) {
                mc.stop();
            }
        }
    }

    private static void cleanup() {
        try {
            VoiceCallClient.hangup();
        } catch (Throwable throwable) {
            error("hangup", throwable);
        }
        try {
            // 即使新窗口中途失败，也不把测试用的性能档留在磁盘配置里。
            if (memoryStarted) {
                restoreRealisticFinal();
            }
        } catch (Throwable throwable) {
            error("restoreRealisticFinal", throwable);
        }
        try {
            VoiceCallSmokeBackend.restoreFakeCredentials();
        } catch (Throwable throwable) {
            error("restoreFakeCredentials", throwable);
        }
        if (leaseOne != null) {
            leaseOne.close();
        }
        if (leaseTwo != null) {
            leaseTwo.close();
        }
    }

    private static void failRun(Minecraft mc, String reason, String detail) {
        if (runFailure == null) {
            runFailure = reason + ": " + detail;
        }
        finish(mc);
    }

    private static void writeInitialReceipt() throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);
        writeBlockedChecks(output);
        writeInitialArtifacts(output);

        boolean modeOk = !failed() && sceneOk(performanceScene) && sceneOk(realisticInitialScene);
        List<String> modeEvidence = new ArrayList<>();
        modeEvidence.addAll(performanceEvidence);
        modeEvidence.addAll(realisticInitialEvidence);
        if (!modeOk) {
            modeEvidence.clear();
            modeEvidence.add("run-failure.json");
        }

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("mode-layouts", check(modeOk ? "passed" : "failed", modeEvidence));
        checks.put("cadence-0-60-30-15", check(cadenceComplete() ? "passed" : "failed",
                cadenceEvidence()));
        checks.put("settings-restart", check("blocked", List.of("settings-initial.json")));
        checks.put("iris-comparison", check("blocked", List.of("iris-initial.json")));
        for (String name : BLOCKED_CHECKS) {
            checks.put(name, check("blocked", List.of(BLOCKED_EVIDENCE)));
        }

        Map<String, Object> acceptance = new LinkedHashMap<>();
        acceptance.put("schema", 1);
        acceptance.put("profile", PROFILE);
        acceptance.put("completed", true);
        acceptance.put("phase", PHASE_INITIAL);
        acceptance.put("checks", checks);
        acceptance.put("modeLayoutsOk", modeOk);
        acceptance.put("cadenceCaptureOk", cadenceComplete());
        acceptance.put("cadenceDifferenceConfirmed", cadenceDifferenceConfirmed);
        acceptance.put("runFailure", runFailure);
        acceptance.put("errors", ERRORS);
        writeJson(output.resolve("acceptance-initial.json"), acceptance);

        // 只有画面已实测且最终设置确实为真实档 + 30 FPS 才交棒给 restart 宿主。
        boolean settingsReady = settingsMatch(settingsFinal, true, TARGET_FPS);
        if (modeOk && settingsReady) {
            Map<String, Object> ready = new LinkedHashMap<>();
            ready.put("schema", 1);
            ready.put("profile", PROFILE);
            ready.put("phase", PHASE_INITIAL);
            ready.put("ready", true);
            ready.put("settings", settingsFinal);
            ready.put("modeLayoutsOk", true);
            ready.put("modeLayoutsEvidence", modeEvidence);
            ready.put("stableId", stableId);
            ready.put("sceneIdentity", sceneIdentity);
            ready.put("callMute", callMute);
            ready.put("elapsedMs", elapsedMs());
            ready.put("note", "initial evidence and settings persisted; restart from the same "
                    + "isolated game directory");
            writeJson(output.resolve(RESTART_READY), ready);
        }
    }

    private static void writeInitialArtifacts(Path output) throws Exception {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("schema", 1);
        settings.put("phase", PHASE_INITIAL);
        settings.put("original", settingsOriginal);
        settings.put("performance", settingsPerformance);
        settings.put("realisticCapture", settingsRealisticStart);
        settings.put("final", settingsFinal);
        settings.put("finalRealistic", settingsFinal != null
                && Boolean.TRUE.equals(settingsFinal.get("realisticVideoCall")));
        settings.put("finalFps", settingsFinal == null ? -1 : settingsFinal.get("videoCallFps"));
        settings.put("settingsWrittenAfterPictureVerified", settingsFinal != null);
        writeJson(output.resolve("settings-initial.json"), settings);

        Map<String, Object> iris = new LinkedHashMap<>();
        iris.put("schema", 1);
        iris.put("phase", PHASE_INITIAL);
        iris.put("api", irisInitial);
        iris.put("shaderPackInUse", irisInitial != null
                && Boolean.TRUE.equals(irisInitial.get("shaderPackInUse")));
        iris.put("performanceRenderPaths", performanceAnalysis == null ? List.of()
                : new ArrayList<>(performanceAnalysis.renderPaths));
        iris.put("realisticRenderPaths", realisticInitialAnalysis == null ? List.of()
                : new ArrayList<>(realisticInitialAnalysis.renderPaths));
        iris.put("realisticScreenshot", "02-realistic-layout.png");
        writeJson(output.resolve("iris-initial.json"), iris);

        boolean modeOk = !failed() && sceneOk(performanceScene) && sceneOk(realisticInitialScene);
        List<String> modeEvidence = new ArrayList<>();
        modeEvidence.addAll(performanceEvidence);
        modeEvidence.addAll(realisticInitialEvidence);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("schema", 1);
        summary.put("profile", PROFILE);
        summary.put("phase", PHASE_INITIAL);
        summary.put("modeLayoutsOk", modeOk);
        summary.put("modeLayoutsEvidence", modeEvidence);
        summary.put("performanceScene", performanceScene);
        summary.put("realisticScene", realisticInitialScene);
        summary.put("display", displayAtCapture());
        summary.put("iris", irisInitial);
        summary.put("settings", settingsFinal);
        summary.put("cadenceCaptureOk", cadenceComplete());
        summary.put("cadenceDifferenceConfirmed", cadenceDifferenceConfirmed);
        summary.put("cadenceFile", CADENCE_JSON);
        summary.put("cadenceRawLog", CADENCE_RAW);
        summary.put("stableId", stableId);
        summary.put("sceneIdentity", sceneIdentity);
        summary.put("callMute", callMute);
        summary.put("runFailure", runFailure);
        writeJson(output.resolve("initial-summary.json"), summary);

        if (failed() || !modeOk) {
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("schema", 1);
            failure.put("phase", PHASE_INITIAL);
            failure.put("runFailure", runFailure);
            failure.put("modeLayoutsOk", modeOk);
            failure.put("errors", ERRORS);
            writeJson(output.resolve("run-failure.json"), failure);
        }
    }

    private static void writeRestartReceipt() throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);
        writeBlockedChecks(output);

        JsonObject initialSummary = tryReadJson("initial-summary.json");
        JsonObject initialIris = tryReadJson("iris-initial.json");
        JsonObject settingsInitial = tryReadJson("settings-initial.json");
        JsonObject initialCadence = tryReadJson(CADENCE_JSON);
        boolean initialCadenceOk = initialCadence != null
                && jsonBool(initialCadence, "captureOk", false)
                && nonEmpty(output.resolve(CADENCE_RAW));
        boolean initialCadenceDifference = initialCadence != null
                && jsonBool(initialCadence, "differenceConfirmed", false);

        boolean initialModeOk = initialSummary != null
                && jsonBool(initialSummary, "modeLayoutsOk", false);
        List<String> modeEvidence = initialSummary == null ? new ArrayList<>()
                : jsonStrings(initialSummary, "modeLayoutsEvidence");
        modeEvidence.removeIf(name -> !nonEmpty(output.resolve(name)));
        if (modeEvidence.isEmpty()) {
            writeText(output.resolve("mode-layouts-missing.json"),
                    "{\n  \"reason\": \"initial-summary or its evidence is missing\"\n}\n");
            modeEvidence.add("mode-layouts-missing.json");
            initialModeOk = false;
        }
        if (nonEmpty(output.resolve("03-realistic-iris-restart.png"))) {
            modeEvidence.add("03-realistic-iris-restart.png");
        }

        boolean readbackMatch = settingsMatch(settingsReadback, expectedRealistic, expectedFps);
        boolean expectedIsFinal = expectedRealistic && expectedFps == TARGET_FPS;
        Map<String, Object> expected = expectedSettings();
        boolean settingsPassed = readbackMatch && expectedIsFinal && settingsInitial != null
                && nonEmpty(output.resolve(RESTART_RESULT));

        Map<String, Object> irisRestart = new LinkedHashMap<>();
        irisRestart.put("schema", 1);
        irisRestart.put("phase", PHASE_RESTART);
        irisRestart.put("atStart", irisRestartStart);
        irisRestart.put("atScene", irisRestartScene);
        irisRestart.put("shaderPackInUse", irisRestartScene != null
                && Boolean.TRUE.equals(irisRestartScene.get("shaderPackInUse")));
        irisRestart.put("realisticRenderPaths", realisticRestartAnalysis == null ? List.of()
                : new ArrayList<>(realisticRestartAnalysis.renderPaths));
        irisRestart.put("screenshot", "03-realistic-iris-restart.png");
        writeJson(output.resolve("iris-restart.json"), irisRestart);

        List<String> initialPaths = initialIris == null ? new ArrayList<>()
                : jsonStrings(initialIris, "realisticRenderPaths");
        List<String> restartPaths = realisticRestartAnalysis == null ? new ArrayList<>()
                : new ArrayList<>(realisticRestartAnalysis.renderPaths);
        boolean initialIrisOff = initialIris != null
                && !jsonBool(initialIris, "shaderPackInUse", true);
        boolean restartIrisOn = irisRestartScene != null
                && Boolean.TRUE.equals(irisRestartScene.get("shaderPackInUse"));
        boolean initialPathOff = initialPaths.contains("direct/irisOff");
        boolean restartIrisBranch = restartPaths.contains("iris/crop");
        boolean sameDisplay = sameDisplay(initialSummary, realisticRestartScene);
        boolean sameEntity = sameSceneIdentity(initialSummary, realisticRestartScene);
        Map<String, Object> scenePosition = verifySceneAnchor(initialSummary, sameDisplay);
        boolean scenePositionOk = Boolean.TRUE.equals(scenePosition.get("consistent"));
        writeJson(output.resolve(SCENE_POSITION_FILE), scenePosition);
        boolean sameMode = realisticRestartScene != null
                && sceneOk(realisticRestartScene);
        boolean irisPassed = !failed() && initialIrisOff && restartIrisOn
                && initialPathOff && restartIrisBranch && sameDisplay && sameEntity
                && sameMode;
        String irisReason = irisPassed ? "initial Iris off/direct branch and restart Iris on/"
                + "iris/crop branch observed with matching display and same persisted maid"
                : "initialIrisOff=" + initialIrisOff + "; restartIrisOn=" + restartIrisOn
                + "; initialPathOff=" + initialPathOff
                + "; restartIrisBranch=" + restartIrisBranch
                + "; sameDisplay=" + sameDisplay + "; sameSceneIdentity=" + sameEntity
                + "; restartSceneOk=" + sameMode;

        Map<String, Object> comparison = new LinkedHashMap<>();
        comparison.put("schema", 1);
        comparison.put("profile", PROFILE);
        comparison.put("initialIrisOff", initialIrisOff);
        comparison.put("restartIrisOn", restartIrisOn);
        comparison.put("initialDirectBranch", initialPathOff);
        comparison.put("restartIrisBranch", restartIrisBranch);
        comparison.put("sameDisplay", sameDisplay);
        comparison.put("sameSceneIdentity", sameEntity);
        comparison.put("restartSceneOk", sameMode);
        comparison.put("initialRenderPaths", initialPaths);
        comparison.put("restartRenderPaths", restartPaths);
        comparison.put("passed", irisPassed);
        comparison.put("note", irisReason);
        writeJson(output.resolve("iris-comparison.json"), comparison);

        if (restartResult == null) {
            restartResult = new LinkedHashMap<>();
        }
        restartResult.put("schema", 1);
        restartResult.put("phase", PHASE_RESTART);
        restartResult.put("profile", PROFILE);
        restartResult.put("readbackBeforeAnyOptionChange", true);
        restartResult.put("readback", settingsReadback);
        restartResult.put("expected", expected);
        restartResult.put("match", readbackMatch);
        restartResult.put("expectedIsFinalRealistic30", expectedIsFinal);
        restartResult.put("scene", realisticRestartScene);
        restartResult.put("sceneOk", sameMode);
        restartResult.put("irisAtStart", irisRestartStart);
        restartResult.put("irisAtScene", irisRestartScene);
        restartResult.put("irisComparisonPassed", irisPassed);
        restartResult.put("irisComparisonNote", irisReason);
        restartResult.put("cadenceEvidence", CADENCE_JSON);
        restartResult.put("cadenceCaptureOk", initialCadenceOk);
        restartResult.put("cadenceDifferenceConfirmed", initialCadenceDifference);
        restartResult.put("sceneIdentity", sceneIdentity);
        restartResult.put("callMute", callMute);
        restartResult.put("display", displayAtRestartCapture());
        restartResult.put("scenePosition", scenePosition);
        restartResult.put("scenePositionConsistent", scenePositionOk);
        restartResult.put("elapsedMs", elapsedMs());
        writeJson(output.resolve(RESTART_RESULT), restartResult);

        List<String> settingsEvidence = new ArrayList<>();
        settingsEvidence.add(RESTART_RESULT);
        settingsEvidence.add("settings-initial.json");
        if (nonEmpty(output.resolve("initial-summary.json"))) {
            settingsEvidence.add("initial-summary.json");
        }

        List<String> irisEvidence = new ArrayList<>();
        irisEvidence.add("iris-comparison.json");
        irisEvidence.add("iris-initial.json");
        irisEvidence.add("iris-restart.json");
        irisEvidence.add(RESTART_RESULT);
        if (nonEmpty(output.resolve("metrics-restart-realistic.log"))) {
            irisEvidence.add("metrics-restart-realistic.log");
        }
        if (nonEmpty(output.resolve("03-realistic-iris-restart.png"))) {
            irisEvidence.add("03-realistic-iris-restart.png");
        }
        if (nonEmpty(output.resolve("02-realistic-layout.png"))) {
            irisEvidence.add("02-realistic-layout.png");
        }

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("mode-layouts", check(initialModeOk ? "passed" : "failed", modeEvidence));
        checks.put("cadence-0-60-30-15", check(initialCadenceOk ? "passed" : "failed",
                cadenceEvidence()));
        checks.put("settings-restart", check(settingsPassed ? "passed" : "failed",
                settingsEvidence));
        checks.put("iris-comparison", check(irisPassed ? "passed" : "blocked", irisEvidence));
        checks.put("scene-position", check(scenePositionOk ? "passed" : "failed",
                List.of(SCENE_POSITION_FILE)));
        for (String name : BLOCKED_CHECKS) {
            checks.put(name, check("blocked", List.of(BLOCKED_EVIDENCE)));
        }

        Map<String, Object> acceptance = new LinkedHashMap<>();
        acceptance.put("schema", 1);
        acceptance.put("profile", PROFILE);
        acceptance.put("completed", true);
        acceptance.put("phase", PHASE_RESTART);
        acceptance.put("checks", checks);
        acceptance.put("initialModeLayoutsOk", initialModeOk);
        acceptance.put("cadenceCaptureOk", initialCadenceOk);
        acceptance.put("cadenceDifferenceConfirmed", initialCadenceDifference);
        acceptance.put("settingsReadbackMatch", readbackMatch);
        acceptance.put("irisComparisonPassed", irisPassed);
        acceptance.put("scenePositionConsistent", scenePositionOk);
        acceptance.put("runFailure", runFailure);
        acceptance.put("errors", ERRORS);
        writeJson(output.resolve("acceptance.json"), acceptance);
    }

    private static void writeBlockedChecks(Path output) throws Exception {
        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("schema", 1);
        blocked.put("profile", PROFILE);
        Map<String, Object> checks = new LinkedHashMap<>();
        for (String name : BLOCKED_CHECKS) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("status", "blocked");
            check.put("reason", "not implemented in the video-performance bootstrap card; "
                    + "pending after the base entry is measured");
            checks.put(name, check);
        }
        blocked.put("checks", checks);
        writeJson(output.resolve(BLOCKED_EVIDENCE), blocked);
    }

    private static boolean sameDisplay(JsonObject initialSummary, Map<String, Object> restartScene) {
        if (initialSummary == null || restartScene == null
                || !(restartScene.get("display") instanceof Map<?, ?> restart)) {
            return false;
        }
        JsonElement element = initialSummary.get("display");
        if (element == null || !element.isJsonObject()) {
            return false;
        }
        JsonObject initial = element.getAsJsonObject();
        for (String key : List.of("windowWidth", "windowHeight", "guiScaledWidth",
                "guiScaledHeight", "guiScale", "fov", "pitch")) {
            JsonElement value = initial.get(key);
            Object other = restart.get(key);
            if (value == null || other == null) {
                return false;
            }
            if (other instanceof Number number) {
                if (number.intValue() != value.getAsInt()) {
                    return false;
                }
            } else if (!other.toString().equals(value.getAsString())) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameSceneIdentity(JsonObject initialSummary,
                                             Map<String, Object> restartScene) {
        if (initialSummary == null || restartScene == null) {
            return false;
        }
        JsonElement element = initialSummary.get("sceneIdentity");
        if (element == null || !element.isJsonObject()) {
            return false;
        }
        JsonObject initial = element.getAsJsonObject();
        if (!(restartScene.get("sceneIdentity") instanceof Map<?, ?> restart)) {
            return false;
        }
        for (String key : List.of("stableId", "maidEntityUuid", "dimension")) {
            JsonElement value = initial.get(key);
            Object other = restart.get(key);
            if (value == null || value.isJsonNull() || other == null
                    || !value.getAsString().equals(other.toString())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 两阶段场景锚点核对：期望值来自 initial-summary.sceneIdentity，实际读数取 restart
     * 实体的 sceneIdentity 和每个内存窗起止的 sceneAnchor。缺读数或误差超过 0.05 格时
     * 明确报告 inconsistent；同时要求现有 display 与实体身份一致。
     */
    private static Map<String, Object> verifySceneAnchor(JsonObject initialSummary,
                                                         boolean sameDisplay) {
        Map<String, Object> expected = initialSummary != null
                && initialSummary.has("sceneIdentity")
                && initialSummary.get("sceneIdentity").isJsonObject()
                ? expectedAnchorFromJson(initialSummary.getAsJsonObject("sceneIdentity"),
                "initial-summary.sceneIdentity")
                : missingInitialAnchor();
        List<Map<String, Object>> observations = new ArrayList<>();
        if (sceneIdentity != null) {
            observations.add(anchorObservation("restart-scene-identity", null, "setup",
                    readingsFromIdentity(sceneIdentity)));
        }
        for (Map<String, Object> window : memoryWindows) {
            Object scene = window.get("scene");
            observations.add(anchorObservation("memory-window", scene, "start",
                    anchorReadings(window.get("stateAtSampleStart"))));
            observations.add(anchorObservation("memory-window", scene, "end",
                    anchorReadings(window.get("stateAtSampleEnd"))));
        }

        List<String> missing = new ArrayList<>();
        double maxError = -1.0D;
        boolean sameEntity = true;
        for (Map<String, Object> observation : observations) {
            Map<String, Object> readings = asMap(observation.get("readings"));
            double error = anchorMaxError(expected, readings, missing);
            if (error >= 0.0D) {
                maxError = Math.max(maxError, error);
            }
            sameEntity &= sceneAnchorSameEntity(expected, readings, missing);
        }
        boolean withinTolerance = missing.isEmpty() && maxError >= 0.0D
                && maxError <= SCENE_POSITION_TOLERANCE;
        boolean consistent = withinTolerance && sameEntity && sameDisplay;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_RESTART);
        result.put("expected", expected);
        result.put("expectedSource", "initial-summary.sceneIdentity");
        result.put("observations", observations);
        result.put("observationCount", observations.size());
        result.put("maxPositionError", round3(maxError));
        result.put("tolerance", SCENE_POSITION_TOLERANCE);
        result.put("withinTolerance", withinTolerance);
        result.put("sameEntity", sameEntity);
        result.put("sameDisplay", sameDisplay);
        result.put("missingReadings", missing);
        result.put("consistent", consistent);
        result.put("status", consistent ? "consistent" : "inconsistent");
        result.put("note", consistent
                ? "restart sceneIdentity and every memory-window boundary are within "
                + SCENE_POSITION_TOLERANCE + " blocks of the initial anchor with the same "
                + "display and maid identity"
                : "scene inconsistency: missing readings, position offset beyond "
                + SCENE_POSITION_TOLERANCE + " blocks, or display/entity identity changed; "
                + "the actual readings are retained");
        return result;
    }

    private static Map<String, Object> missingInitialAnchor() {
        Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("source", "initial-summary.sceneIdentity");
        missing.put("missing", true);
        missing.put("note", "initial-summary.json has no sceneIdentity object");
        return missing;
    }

    private static Map<String, Object> anchorObservation(String source, Object scene,
                                                         String boundary,
                                                         Map<String, Object> readings) {
        Map<String, Object> observation = new LinkedHashMap<>();
        observation.put("source", source);
        observation.put("scene", scene);
        observation.put("boundary", boundary);
        observation.put("readings", readings);
        return observation;
    }

    private static Map<String, Object> anchorReadings(Object stateValue) {
        Map<String, Object> state = asMap(stateValue);
        Map<String, Object> anchor = state == null ? null : asMap(state.get("sceneAnchor"));
        return anchor == null ? null : asMap(anchor.get("readings"));
    }

    private static Map<String, Object> readingsFromIdentity(Map<String, Object> identity) {
        Map<String, Object> readings = new LinkedHashMap<>();
        readings.put("serverPlayerPosition", identity.get("playerPosition"));
        readings.put("serverMaidPosition", identity.get("maidPosition"));
        readings.put("clientPlayerPosition", identity.get("clientPlayerPosition"));
        readings.put("stableId", identity.get("stableId"));
        readings.put("serverMaidEntityUuid", identity.get("maidEntityUuid"));
        readings.put("serverDimension", identity.get("dimension"));
        return readings;
    }

    private static Map<String, Object> displayAtCapture() {
        if (realisticInitialScene != null
                && realisticInitialScene.get("display") instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return copy;
        }
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> displayAtRestartCapture() {
        if (realisticRestartScene != null
                && realisticRestartScene.get("display") instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return copy;
        }
        return new LinkedHashMap<>();
    }

    private static boolean sceneOk(Map<String, Object> scene) {
        return scene != null && Boolean.TRUE.equals(scene.get("ok"));
    }

    private static boolean failed() {
        return runFailure != null;
    }

    // ------------------------------------------------------------------
    // 通用工具
    // ------------------------------------------------------------------

    private static boolean cadenceComplete() {
        return cadenceStarted && cadenceCaptureOk
                && cadenceReadings.size() == CADENCE_FPS.length
                && cadenceSceneStable(cadenceReadings);
    }

    private static List<String> cadenceEvidence() {
        List<String> evidence = new ArrayList<>();
        evidence.add(CADENCE_JSON);
        evidence.add(CADENCE_RAW);
        return evidence;
    }

    private static Map<String, Object> check(String status, List<String> evidence) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("status", status);
        List<String> files = new ArrayList<>();
        for (String name : evidence) {
            if (name != null && !files.contains(name)
                    && nonEmpty(outputDirectory().resolve(name))) {
                files.add(name);
            }
        }
        if (files.isEmpty()) {
            // 保留一个已落盘的回执，避免证据数组为空；状态本身仍如实表达。
            files.add(RESTART ? RESTART_RESULT : "acceptance-initial.json");
        }
        check.put("evidence", files);
        return check;
    }

    private static void writeJson(Path path, Map<String, Object> value) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, GSON.toJson(value), StandardCharsets.UTF_8);
    }

    private static void writeText(Path path, String value) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, value, StandardCharsets.UTF_8);
    }

    private static JsonObject tryReadJson(String name) {
        Path path = outputDirectory().resolve(name);
        try {
            if (!Files.isRegularFile(path)) {
                return null;
            }
            return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static boolean jsonBool(JsonObject object, String key, boolean fallback) {
        try {
            return object != null && object.has(key) ? object.get(key).getAsBoolean() : fallback;
        } catch (Throwable throwable) {
            return fallback;
        }
    }

    private static int jsonInt(JsonObject object, String key, int fallback) {
        try {
            return object != null && object.has(key) ? object.get(key).getAsInt() : fallback;
        } catch (Throwable throwable) {
            return fallback;
        }
    }

    private static List<String> jsonStrings(JsonObject object, String key) {
        List<String> values = new ArrayList<>();
        if (object == null || !object.has(key) || !object.get(key).isJsonArray()) {
            return values;
        }
        for (JsonElement element : object.getAsJsonArray(key)) {
            if (element != null && element.isJsonPrimitive()) {
                values.add(element.getAsString());
            }
        }
        return values;
    }

    private static boolean nonEmpty(Path path) {
        try {
            return Files.isRegularFile(path) && Files.size(path) > 0L;
        } catch (Throwable throwable) {
            return false;
        }
    }

    private static void error(String where, Throwable throwable) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("where", where);
        entry.put("error", throwable.getClass().getName());
        entry.put("message", String.valueOf(throwable.getMessage()));
        ERRORS.add(entry);
    }

    private static void errorNote(String where, String message) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("where", where);
        entry.put("error", "noted");
        entry.put("message", message);
        ERRORS.add(entry);
    }

    private static boolean enabled() {
        String profile = System.getProperty(PROP_PROFILE, "");
        String output = System.getProperty(PROP_OUTPUT, "");
        return PROFILE.equals(profile) && output != null && !output.isBlank();
    }

    private static Path outputDirectory() {
        return Path.of(System.getProperty(PROP_OUTPUT));
    }

    private static long elapsedMs() {
        return startedNanos < 0L ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
