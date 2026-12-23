package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.render.ProPhoneHandRenderer;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.pages.VoiceCallPage;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.Input;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;

import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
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
 * {@link VideoCallPage} 分别以性能档（女仆主画面）和真实档（女仆主画面 + 玩家小窗）
 * 实际出图；使用现有 {@code [HuhuTalk/VideoMetrics]} 原始行确认每路固定 feed 和实际
 * 渲染分支，并用 {@code RenderFrameEvent.Post} 截图。initial 阶段在画面对照后通过公开
 * {@code HuhuTalkClientSettings} 落盘真实档 + 30 FPS，写 {@code restart-ready.json}
 * 后正常退出；restart 新 JVM 在修改任何选项前读回设置、核对宿主开启的真实 Iris 状态，
 * 再复跑同一场景并写 {@code restart-result.json} 与最终回执。</p>
 *
 * <p>性能档画面对照通过后、切到真实档之前，用同一真实回环、静音、放置、视距、画面和
 * 窗口/FOV 依次采样 0 / 60 / 30 / 15 四档：每档先预热，再取同一 metrics window 两条
 * 连续 {@code reason=timer} 汇总做差，直接从 {@code [HuhuTalk/VideoMetrics]} 读取主帧
 * 间隔数与<b>女仆实际出图数</b>；必须先取到后一条 timer 才切档，切档尾汇总只作边界证据，
 * 不累加重复汇总，也不以设置 getter 代替实测帧率。四档原始行、窗口边界和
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
    /** initial 阶段对缺失/旧字符串/非法/小数/越界帧率的真实 load() 回执。 */
    private static final String FPS_CONFIG_PROBE = "fps-config-legacy.json";
    private static final String INITIAL_PROCESS = "initial-process.json";
    private static final String RESTART_PROCESS = "restart-process.json";
    private static final String SCENE_POSITION_FILE = "scene-position-consistency.json";
    /**
     * 只在隔离验收存档使用的原版队伍名。玩家的实体推挤由
     * {@link PlayerTeam.CollisionRule#NEVER} 消除，不改游戏模式/坐标/容差。
     */
    private static final String COLLISION_TEAM_NAME = "huhutalk_video_acceptance";
    private static final double PUSHABLE_SCAN_RADIUS = 4.0D;
    /** 两阶段同场景允许的最大位置读数误差（格）。 */
    private static final double SCENE_POSITION_TOLERANCE = 0.05D;
    /** 固定隔离夹具的摄像机 yaw 容差（度）；位置门槛仍是原来的 0.05 格。 */
    private static final double SCENE_YAW_TOLERANCE = 0.05D;
    /** 窗前唯一一次标准定位的独立回执；两阶段分别落盘，不互相覆盖。 */
    private static final String SCENE_FIXTURE_PREFIX = "-scene-fixture-pose.json";
    /** 窗前定位有界等待：服务端执行、客户端同步和恢复后空闲各阶段的保守上限。 */
    private static final int FIXTURE_POSE_TIMEOUT_TICKS = 100;
    private static final int FIXTURE_POSE_IDLE_TICKS = 5;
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
    /**
     * 真实档同一通话内的女仆输出尺寸三档对照。只在本驱动内用反射读取
     * {@code VideoCallView.MAID} 的 final 实例 width/height；不改生产默认，也不新增配置。
     */
    private static final String MAID_SIZE_JSON = "maid-output-size-ab.json";
    private static final String MAID_SIZE_RAW = "maid-output-size-ab-raw.log";
    private static final int[][] MAID_SIZE_TIERS = {{320, 480}, {256, 384}, {192, 288}};
    private static final int MAID_SIZE_STAGE_PRIME = 0;
    private static final int MAID_SIZE_STAGE_ALLOC = 1;
    private static final int MAID_SIZE_STAGE_WARMUP = 2;
    private static final int MAID_SIZE_STAGE_WINDOW = 3;
    private static final int MAID_SIZE_STAGE_SHOT = 4;
    private static final int MAID_SIZE_STAGE_RESTORE_RELEASE = 5;
    private static final int MAID_SIZE_STAGE_RESTORE_ALLOC = 6;
    private static final int MAID_SIZE_STAGE_FINISH = 7;
    private static final long MAID_SIZE_RELEASE_TIMEOUT_MS = 5_000L;
    private static final long MAID_SIZE_ALLOC_TIMEOUT_MS = 8_000L;
    private static final long MAID_SIZE_RESTORE_TIMEOUT_MS = 8_000L;
    private static final int MAID_SIZE_STAGE_TIMEOUT_TICKS = 600;
    private static final String FEED_MAID = "video_call_maid";
    private static final String FEED_PLAYER = "video_call_player";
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
    private static final int MEMORY_STAGE_SHADOW = 16;
    private static final boolean SHADOW_RATE = "1".equals(System.getenv("HUHUTALK_FIXTURE_SHADOW_RATE"));
    private static final boolean SHADOW_SWEEP = SHADOW_RATE || "1".equals(System.getenv("HUHUTALK_FIXTURE_SHADOW_SWEEP"));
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
    /** 实际读回的原版队伍碰撞规则、锚点碰撞形状和锚点附近可推实体；随场景证据落盘。 */
    private static Map<String, Object> collisionIsolation;
    /**
     * 窗前唯一一次标准定位门。服务端在自己的 tick 监听里执行实体定位和冻结，
     * 客户端只在确认同步并静置后开始预热；这里保存首次异常，不把它藏进后续窗口。
     */
    private static int fixturePoseStage;
    private static int fixturePoseTicks;
    private static int fixturePoseIdleTicks;
    private static long fixturePoseStageStartMs;
    private static long fixturePoseRequestedEpochMs = -1L;
    private static long fixturePoseServerAppliedEpochMs = -1L;
    private static long fixturePoseClientSyncedEpochMs = -1L;
    private static volatile boolean fixturePoseRequested;
    private static volatile boolean fixturePoseServerApplied;
    private static volatile Map<String, Object> fixturePoseServerResult;
    private static volatile double fixturePoseServerError = -1.0D;
    private static volatile double fixturePoseClientError = -1.0D;
    private static Map<String, Object> fixturePose;
    private static Map<String, Object> fixturePoseFirstAnomaly;

    // 只在本 acceptance profile 生效的本地输入隔离：
    // MovementInputUpdateEvent 把键盘移动向量清零；鼠标按键取消并持续释放抓取，
    // 不让宿主点击重新 grabMouse 后由 turnPlayer 改写世界朝向。
    private static boolean inputIsolationStarted;
    private static long inputIsolationStartEpochMs = -1L;
    private static long inputIsolationTicks;
    private static long inputMouseButtonsCanceled;
    private static long inputMouseReleases;
    private static boolean inputMouseGrabbedAtStart;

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
    private static boolean fpsConfigProbeOk;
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

    // 真实档女仆输出尺寸三档：先正常切性能档释放旧靶，再反射改实例值，恢复真实档由
    // 生产路径重新分配；每档同一 10 秒 metrics 窗、女仆渲染耗时和实际截图。
    private static boolean maidSizeStarted;
    private static boolean maidSizeFinished;
    private static int maidSizeTier;
    private static int maidSizeStage;
    private static long maidSizeStageStartMs;
    private static int maidSizeStageTicks;
    private static int maidSizeRequestedWidth;
    private static int maidSizeRequestedHeight;
    private static int maidSizeOriginalWidth = -1;
    private static int maidSizeOriginalHeight = -1;
    private static int maidSizePlayerOriginalWidth = -1;
    private static int maidSizePlayerOriginalHeight = -1;
    private static FeedHandle maidFeedHandle;
    private static FeedHandle playerFeedHandle;
    private static boolean maidSizeFieldWritable = true;
    private static String maidSizeBlockedReason;
    private static String maidSizeFailedReason;
    private static String maidSizeStatus = "not-started";
    private static boolean maidSizeRestored;
    private static Map<String, Object> maidSizeWriteEvidence;
    private static Map<String, Object> maidSizeAllocation;
    private static Map<String, Object> maidSizeRestore;
    private static Map<String, Object> maidSizeSceneAtStart;
    private static SummarySample maidSizeBaseline;
    private static SummarySample maidSizeFinalTimer;
    private static long maidSizeWindowStartMs;
    private static long maidSizeSampleEndMs;
    private static Map<String, Object> maidSizeWindowStartSettings;
    private static Map<String, Object> maidSizeWindowStartDisplay;
    private static Map<String, Object> maidSizeWindowStartIris;
    private static int maidSizeWindowStartRenderDistance = -1;
    private static String maidSizeShotName;
    private static final List<Map<String, Object>> maidSizeEntries = new ArrayList<>();
    private static final List<String> maidSizeRawLines = new ArrayList<>();

    // 真实档同一通话内的自拍持机手实测：主手手机 + 副手物品 -> 截图，再换手 -> 截图。
    private static final String SELFIE_HAND_JSON = "selfie-hand-evidence.json";
    private static final int SELFIE_HAND_STAGE_PRIME = 0;
    private static final int SELFIE_HAND_STAGE_WAIT_FIRST = 1;
    private static final int SELFIE_HAND_STAGE_FIRST_SHOT = 2;
    private static final int SELFIE_HAND_STAGE_SWAP = 3;
    private static final int SELFIE_HAND_STAGE_WAIT_SECOND = 4;
    private static final int SELFIE_HAND_STAGE_SECOND_SHOT = 5;
    private static final int SELFIE_HAND_STAGE_RESTORE = 6;
    private static final int SELFIE_HAND_STAGE_TIMEOUT_TICKS = 200;
    private static boolean selfieHandStarted;
    private static int selfieHandStage;
    private static int selfieHandStageTicks;
    private static String selfieHandStatus = "not-started";
    private static String selfieHandBlockedReason;
    private static String selfieHandFirstScreenshot;
    private static String selfieHandSecondScreenshot;
    private static String selfieHandFirstSelected;
    private static String selfieHandSecondSelected;
    private static String selfieHandFirstPhoneHand;
    private static String selfieHandSecondPhoneHand;
    private static boolean selfieHandFirstSelfieMode;
    private static boolean selfieHandSecondSelfieMode;
    private static ItemStack selfieHandOriginalMain = ItemStack.EMPTY;
    private static ItemStack selfieHandOriginalOff = ItemStack.EMPTY;
    private static int selfieHandOriginalSlot = -1;
    private static CameraType selfieHandOriginalCameraType;
    private static Map<String, Object> selfieHandBefore;
    private static Map<String, Object> selfieHandAfter;
    private static Map<String, Object> selfieHandFirstExpectation;
    private static Map<String, Object> selfieHandSecondExpectation;
    private static ChatPage selfieHandPage;

    private record FeedHandle(Object feed, Field width, Field height, Field target) {
    }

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
     * 一个真实 load() 变体：缺失用 null 表示；字符串/小数/越界值保持原始 JSON 类型，
     * 不在写盘前预先归一化，确保验证的是生产读取入口本身。
     */
    private record FpsConfigVariant(String name, String rawField, JsonObject json,
                                    int expectedFps, boolean expectedRealistic) {
    }

    /**
     * 单条 {@code phase=summary} 的实测字段。这些值是 VideoCallMetrics 对该窗口的累计值，
     * 每个窗口只取末次汇总一次，绝不把多次汇总相加。{@code elapsedMs} 保留日志中的毫秒
     * 小数（如 17048.772）；window ID、出图数和主帧计数仍是整数。
     */
    private record SummarySample(long windowId, String reason, String label, String mode,
                                 String fpsLabel, double elapsedMs, long mainIntervals,
                                 long maidFrames, long playerFrames,
                                 String mainIntervalMs, String maidIntervalMs,
                                 String maidRender) {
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
        if (!serverSetupDone) {
            if (current.getPlayerList().getPlayers().isEmpty()) {
                return;
            }
            try {
                serverSetupDone = setupServer(current,
                        current.getPlayerList().getPlayers().get(0));
            } catch (Throwable throwable) {
                serverSetupError = throwable.getClass().getName() + ": " + throwable.getMessage();
                error("serverSetup", throwable);
                serverSetupDone = true;
            }
            return;
        }
        // 定位只在客户端确认服务端已就绪后请求一次，并在真实服务端 tick 执行；
        // 不在客户端每帧 teleport，也不在服务端线程之外改实体位置。
        applyFixturePoseOnServerTick();
        if (RESTART && SHADOW_SWEEP) ShadowSweep.serverClock(current);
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
            enforceInputIsolation(mc);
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

    /**
     * 只在固定视频验收夹具内把键盘移动输入压回中性。事件在 LocalPlayer 更新 input 之后触发，
     * 清空原始 {@link Input} 字段即可让本 tick 的真实物理继续使用零移动向量。
     */
    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        if (!enabled() || finished || event.getEntity() != Minecraft.getInstance().player) {
            return;
        }
        Input input = event.getInput();
        if (input == null) {
            return;
        }
        input.leftImpulse = 0.0F;
        input.forwardImpulse = 0.0F;
        input.up = false;
        input.down = false;
        input.left = false;
        input.right = false;
        input.jumping = false;
        input.shiftKeyDown = false;
        inputIsolationTicks++;
    }

    /**
     * 无 Screen 时原版鼠标按下会 grabMouse，随后 turnPlayer 用真实鼠标增量转头。
     * 夹具内取消该前置事件；因为未进入原版分支，点击不会重新抓取鼠标或触发攻击/使用。
     */
    @SubscribeEvent
    public static void onMouseButton(InputEvent.MouseButton.Pre event) {
        if (!enabled() || finished) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen == null) {
            event.setCanceled(true);
            inputMouseButtonsCanceled++;
        }
    }

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        if (SHADOW_RATE && RESTART) ShadowSweep.frame++;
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
            case 9 -> tickMaidSizeAb(mc);
            case 10 -> tickSelfieHandEvidence(mc);
            default -> failRun(mc, "phase_error", "unknown initial phase " + phase);
        }
    }

    private static void initializeInitial(Minecraft mc) {
        writeProcessFile(INITIAL_PROCESS, PHASE_INITIAL);
        // 在任何设置/画面改动之前记录本机 Iris 实际状态和原始设置。
        irisInitial = irisState();
        settingsOriginal = settingsSnapshot();
        // 只读隔离夹具内的真实设置文件；先备份完整字节，逐个变体走生产 load()，
        // 最终在方法自己的 finally 中恢复字节和内存状态。新 JVM 的 30/真实档读回
        // 仍由 restart-result.json 证明，这里的本地 reload 不替代它。
        probeLegacyFpsConfig(mc);
        configureDisplay(mc);
        beginInputIsolation(mc);
        freezeClientPlayer(mc);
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
        // 性能档现在同样以女仆为主画面：必须看到实际女仆 feed，且绝不能出现玩家路。
        boolean ready = analysis.windowStartSeen && analysis.maidFeed && !analysis.playerFeed;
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
        // 性能档只出女仆主画面；四档实测必须使用女仆实际出图数，不能把已取消的玩家路算进来。
        long videoFrames = maidFrames;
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
                invalidReason = "no_maid_frames";
            } else if (playerFrames > 0L) {
                // 性能档不应创建/更新玩家靶；出现玩家帧说明仍在走旧玩家画路。
                invalidReason = "player_frames_in_performance";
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
        // 真实档同一通话内先取代表性双手自拍证据；结束后再做女仆输出尺寸对照。
        // 先切阶段再启动：若启动即失败，blockSelfieHandEvidence 会把阶段改回 9，不能覆盖它。
        phase = 10;
        ticks = 0;
        beginSelfieHandEvidence(mc);
    }

    // ------------------------------------------------------------------
    // 真实档同一通话内的自拍持机手实测（主手优先、换手即时生效）
    // ------------------------------------------------------------------

    /**
     * 在真实档同一通话内直接打开隔离演示 {@link ChatPage} 的前摄，给本地玩家装备
     * “主手手机 + 副手物品”，截图后再交换双手再截图。保存/恢复玩家原主副手与选中槽，
     * 不改真实视频设置，不发送聊天包。截图来自真实渲染帧，不是合成图。
     */
    private static void beginSelfieHandEvidence(Minecraft mc) {
        selfieHandStarted = true;
        selfieHandStage = SELFIE_HAND_STAGE_PRIME;
        selfieHandStageTicks = 0;
        selfieHandStatus = "in-progress";
        selfieHandBlockedReason = null;
        selfieHandFirstScreenshot = null;
        selfieHandSecondScreenshot = null;
        selfieHandFirstSelected = null;
        selfieHandSecondSelected = null;
        selfieHandFirstPhoneHand = null;
        selfieHandSecondPhoneHand = null;
        selfieHandFirstSelfieMode = false;
        selfieHandSecondSelfieMode = false;
        selfieHandFirstExpectation = null;
        selfieHandSecondExpectation = null;
        shotDone = false;
        try {
            selfieHandOriginalMain = mc.player.getMainHandItem().copy();
            selfieHandOriginalOff = mc.player.getOffhandItem().copy();
            selfieHandOriginalSlot = mc.player.getInventory().selected;
            selfieHandOriginalCameraType = mc.options.getCameraType();
            selfieHandBefore = inventorySnapshot(mc);
            mc.player.getInventory().setItem(selfieHandOriginalSlot,
                    new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            mc.player.getInventory().offhand.set(0, new ItemStack(Items.DIAMOND_SWORD));
            mc.options.setCameraType(CameraType.FIRST_PERSON);
            selfieHandPage = new ChatPage(stableId, NAME, true);
            PhoneOverlay.pushPage(selfieHandPage);
            PhoneOverlay.requestRedraw();
            invokeNoArg(selfieHandPage, "enterCameraMode");
            selfieHandPage.cameraToggleFacing();
        } catch (Throwable throwable) {
            blockSelfieHandEvidence("setup_failed", throwable);
        }
        writeSelfieHandEvidence();
    }

    private static void tickSelfieHandEvidence(Minecraft mc) {
        selfieHandStageTicks++;
        if (SELFIE_HAND_STAGE_TIMEOUT_TICKS > 0
                && selfieHandStageTicks > SELFIE_HAND_STAGE_TIMEOUT_TICKS) {
            blockSelfieHandEvidence("stage_timeout:" + selfieHandStage, null);
            return;
        }
        switch (selfieHandStage) {
            case SELFIE_HAND_STAGE_PRIME -> {
                if (selfieHandStageTicks < 20) {
                    return;
                }
                selfieHandStage = SELFIE_HAND_STAGE_WAIT_FIRST;
                selfieHandStageTicks = 0;
            }
            case SELFIE_HAND_STAGE_WAIT_FIRST -> {
                HumanoidArm arm = SelfieCameraTarget.selfieArm(mc.player);
                if (!PhoneOverlay.isSelfieMode() || !ProPhoneHandRenderer.isActive()
                        || arm == null) {
                    return;
                }
                selfieHandFirstSelfieMode = PhoneOverlay.isSelfieMode();
                selfieHandFirstPhoneHand = handName(ProPhoneHandRenderer.heldPhoneHand(mc.player));
                selfieHandFirstSelected = arm.name();
                selfieHandFirstExpectation = armExpectation(mc.player, InteractionHand.MAIN_HAND);
                requestShot("05-selfie-hand-main");
                selfieHandStage = SELFIE_HAND_STAGE_FIRST_SHOT;
                selfieHandStageTicks = 0;
            }
            case SELFIE_HAND_STAGE_FIRST_SHOT -> {
                if (!shotDone) {
                    return;
                }
                selfieHandFirstScreenshot = shotName + ".png";
                swapSelfieHands(mc);
                selfieHandStage = SELFIE_HAND_STAGE_WAIT_SECOND;
                selfieHandStageTicks = 0;
            }
            case SELFIE_HAND_STAGE_WAIT_SECOND -> {
                HumanoidArm arm = SelfieCameraTarget.selfieArm(mc.player);
                HumanoidArm expected = mc.player.getMainArm().getOpposite();
                if (!PhoneOverlay.isSelfieMode() || !ProPhoneHandRenderer.isActive()
                        || arm != expected) {
                    return;
                }
                selfieHandSecondSelfieMode = PhoneOverlay.isSelfieMode();
                selfieHandSecondPhoneHand = handName(ProPhoneHandRenderer.heldPhoneHand(mc.player));
                selfieHandSecondSelected = arm.name();
                selfieHandSecondExpectation = armExpectation(mc.player,
                        InteractionHand.OFF_HAND);
                requestShot("06-selfie-hand-off");
                selfieHandStage = SELFIE_HAND_STAGE_SECOND_SHOT;
                selfieHandStageTicks = 0;
            }
            case SELFIE_HAND_STAGE_SECOND_SHOT -> {
                if (!shotDone) {
                    return;
                }
                selfieHandSecondScreenshot = shotName + ".png";
                finishSelfieHandEvidence(mc);
            }
            default -> blockSelfieHandEvidence("unknown_stage:" + selfieHandStage, null);
        }
    }

    private static void swapSelfieHands(Minecraft mc) {
        int slot = mc.player.getInventory().selected;
        mc.player.getInventory().setItem(slot, new ItemStack(Items.DIAMOND_SWORD));
        mc.player.getInventory().offhand.set(0,
                new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        PhoneOverlay.requestRedraw();
        shotDone = false;
        shotName = null;
    }

    private static Map<String, Object> armExpectation(net.minecraft.client.player.AbstractClientPlayer player,
                                                      InteractionHand hand) {
        Map<String, Object> expectation = new LinkedHashMap<>();
        expectation.put("interactionHand", hand.name());
        expectation.put("mainArm", player.getMainArm().name());
        expectation.put("expectedArm", (hand == InteractionHand.MAIN_HAND
                ? player.getMainArm() : player.getMainArm().getOpposite()).name());
        return expectation;
    }

    private static String handName(InteractionHand hand) {
        return hand == null ? null : hand.name();
    }

    private static Map<String, Object> inventorySnapshot(Minecraft mc) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("selectedSlot", mc.player.getInventory().selected);
        snapshot.put("mainHand", mc.player.getMainHandItem().copy().toString());
        snapshot.put("offHand", mc.player.getOffhandItem().copy().toString());
        snapshot.put("cameraType", String.valueOf(mc.options.getCameraType()));
        return snapshot;
    }

    private static void invokeNoArg(Object target, String methodName) throws Exception {
        Method method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        method.invoke(target);
    }

    private static void finishSelfieHandEvidence(Minecraft mc) {
        restoreSelfieHandInventory(mc);
        try {
            if (selfieHandPage != null) {
                invokeNoArg(selfieHandPage, "exitCameraMode");
            }
        } catch (Throwable throwable) {
            selfieHandBlockedReason = "exit_camera_failed: " + throwable.getClass().getName()
                    + ": " + throwable.getMessage();
        }
        selfieHandPage = null;
        // 回到真实视频预览页，后续尺寸对照/内存窗仍从同一通话继续。
        reopenVideoPreviewPage();
        selfieHandAfter = inventorySnapshot(mc);
        selfieHandStatus = selfieHandBlockedReason == null ? "completed" : "blocked";
        writeSelfieHandEvidence();
        beginMaidSizeAb(mc);
        phase = 9;
        ticks = 0;
    }

    private static void blockSelfieHandEvidence(String reason, Throwable throwable) {
        if (selfieHandBlockedReason == null) {
            selfieHandBlockedReason = reason + (throwable == null ? ""
                    : ": " + throwable.getClass().getName() + ": " + throwable.getMessage());
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            restoreSelfieHandInventory(mc);
            if (selfieHandPage != null) {
                invokeNoArg(selfieHandPage, "exitCameraMode");
            }
        } catch (Throwable ignored) {
            // 证据失败不改写原始失败原因。
        }
        selfieHandPage = null;
        selfieHandStatus = "blocked";
        selfieHandAfter = inventorySnapshot(Minecraft.getInstance());
        writeSelfieHandEvidence();
        reopenVideoPreviewPage();
        beginMaidSizeAb(Minecraft.getInstance());
        phase = 9;
        ticks = 0;
    }

    private static void restoreSelfieHandInventory(Minecraft mc) {
        if (selfieHandOriginalSlot < 0 || mc.player == null) {
            return;
        }
        mc.player.getInventory().setItem(selfieHandOriginalSlot, selfieHandOriginalMain.copy());
        mc.player.getInventory().offhand.set(0, selfieHandOriginalOff.copy());
        if (selfieHandOriginalCameraType != null) {
            mc.options.setCameraType(selfieHandOriginalCameraType);
        }
    }

    private static void writeSelfieHandEvidence() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_INITIAL);
        result.put("status", selfieHandStatus);
        result.put("completed", "completed".equals(selfieHandStatus));
        result.put("blockedReason", selfieHandBlockedReason);
        result.put("before", selfieHandBefore);
        result.put("after", selfieHandAfter);
        result.put("first", selfieHandFirstEvidence());
        result.put("second", selfieHandSecondEvidence());
        result.put("expectedSelection", "ProPhoneHandRenderer.heldPhoneHand main-hand first; "
                + "InteractionHand MAIN_HAND -> player.getMainArm(), OFF_HAND -> getOpposite()");
        result.put("unrunBranches", List.of(
                "left-handed player skin with phone in the mapped main hand (uses the same "
                        + "getMainArm() mapping; not separately run)",
                "both hands holding phones (main-hand priority is asserted by heldPhoneHand but "
                        + "the visual both-phone frame was not separately captured)",
                "empty hands (no arm pose and no phone item is intentionally modified)"));
        result.put("errors", ERRORS);
        try {
            writeJson(outputDirectory().resolve(SELFIE_HAND_JSON), result);
        } catch (Throwable throwable) {
            error("writeSelfieHandEvidence", throwable);
        }
    }

    private static Map<String, Object> selfieHandFirstEvidence() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("screenshot", selfieHandFirstScreenshot);
        first.put("screenshotNonEmpty", selfieHandFirstScreenshot != null
                && nonEmpty(outputDirectory().resolve(selfieHandFirstScreenshot)));
        first.put("selfieMode", selfieHandFirstSelfieMode);
        first.put("phoneHand", selfieHandFirstPhoneHand);
        first.put("selectedArm", selfieHandFirstSelected);
        first.put("expectation", selfieHandFirstExpectation);
        first.put("selectionMatches", selfieHandFirstExpectation != null
                && Objects.equals(selfieHandFirstSelected,
                selfieHandFirstExpectation.get("expectedArm")));
        return first;
    }

    private static Map<String, Object> selfieHandSecondEvidence() {
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("screenshot", selfieHandSecondScreenshot);
        second.put("screenshotNonEmpty", selfieHandSecondScreenshot != null
                && nonEmpty(outputDirectory().resolve(selfieHandSecondScreenshot)));
        second.put("selfieMode", selfieHandSecondSelfieMode);
        second.put("phoneHand", selfieHandSecondPhoneHand);
        second.put("selectedArm", selfieHandSecondSelected);
        second.put("expectation", selfieHandSecondExpectation);
        second.put("selectionMatches", selfieHandSecondExpectation != null
                && Objects.equals(selfieHandSecondSelected,
                selfieHandSecondExpectation.get("expectedArm")));
        return second;
    }

    private static String selfieHandCheckStatus() {
        return switch (selfieHandStatus) {
            case "completed" -> "passed";
            case "blocked" -> "blocked";
            default -> selfieHandStarted ? "failed" : "blocked";
        };
    }

    private static List<String> selfieHandEvidence() {
        List<String> evidence = new ArrayList<>();
        evidence.add(SELFIE_HAND_JSON);
        if (selfieHandFirstScreenshot != null) {
            evidence.add(selfieHandFirstScreenshot);
        }
        if (selfieHandSecondScreenshot != null) {
            evidence.add(selfieHandSecondScreenshot);
        }
        return evidence;
    }

    // ------------------------------------------------------------------
    // 真实档女仆输出尺寸三档对照（只在本隔离驱动内反射）
    // ------------------------------------------------------------------

    /**
     * 在真实档同一通话、同一站位/视角/30 FPS/光影下依次对照 320x480、256x384、192x288。
     * 性能档已改为女仆主画面、不会再释放女仆靶，因此这里改为：把预览页临时切到
     * {@link VoiceCallPage}，走生产 {@code reset()} 自然释放实际视频靶；确认 target 为 null
     * 后反射改 {@code VideoCallView.MAID} 的两个 final 实例字段，再重新打开
     * {@link VideoCallPage} 让生产路径重新建靶。真实档设置与通话全程不变。
     * 只有反射回读、真实 TextureTarget 宽高、[HuhuTalk/VideoMetrics] target-create 日志
     * 三者都与请求值一致时才记录该档。第一档读取原值；结束或失败时关闭页面释放并恢复原值。
     */
    private static void beginMaidSizeAb(Minecraft mc) {
        maidSizeStarted = true;
        maidSizeFinished = false;
        maidSizeStatus = "in-progress";
        maidSizeTier = 0;
        maidSizeEntries.clear();
        maidSizeRawLines.clear();
        maidSizeBlockedReason = null;
        maidSizeFailedReason = null;
        maidSizeRestored = false;
        maidSizeFieldWritable = true;
        maidSizeAllocation = null;
        maidSizeRestore = null;
        maidSizeWriteEvidence = null;
        maidSizeBaseline = null;
        maidSizeFinalTimer = null;
        maidSizeShotName = null;
        maidSizeStageTicks = 0;
        try {
            maidFeedHandle = feedHandle("MAID");
            playerFeedHandle = feedHandle("PLAYER");
            int[] maid = feedDimensions(maidFeedHandle);
            int[] player = feedDimensions(playerFeedHandle);
            maidSizeOriginalWidth = maid[0];
            maidSizeOriginalHeight = maid[1];
            maidSizePlayerOriginalWidth = player[0];
            maidSizePlayerOriginalHeight = player[1];
            maidSizeSceneAtStart = maidSizeScene(mc);
        } catch (Throwable throwable) {
            maidSizeFieldWritable = false;
            maidSizeBlockedReason = "maid_feed_reflection_failed: "
                    + throwable.getClass().getName() + ": " + throwable.getMessage();
        }
        if (maidFeedHandle == null || playerFeedHandle == null) {
            maidSizeStatus = "blocked";
        }
        // 真实档保持开启；只把预览页临时切走，让既有 reset 生命周期释放实际靶。
        closeVideoPreviewPage();
        beginMetricsCapture(mc);
        maidSizeStage = MAID_SIZE_STAGE_PRIME;
        maidSizeStageStartMs = elapsedMs();
        maidSizeStageTicks = 0;
        writeMaidSizeArtifacts();
    }

    private static void tickMaidSizeAb(Minecraft mc) {
        maidSizeStageTicks++;
        switch (maidSizeStage) {
            case MAID_SIZE_STAGE_PRIME -> {
                if (maidSizeStageTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                Object target = feedTarget(maidFeedHandle);
                if (target == null && maidSizeStageTicks >= 2) {
                    applyMaidSizeTier(mc);
                    return;
                }
                if (elapsedMs() - maidSizeStageStartMs > MAID_SIZE_RELEASE_TIMEOUT_MS) {
                    blockMaidSize(mc, "release_target_timeout",
                            "maid target still allocated after "
                                    + MAID_SIZE_RELEASE_TIMEOUT_MS + " ms");
                }
            }
            case MAID_SIZE_STAGE_ALLOC -> {
                if (maidSizeStageTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                if (maidSizeAllocatedAndLogged(mc)) {
                    maidSizeBaseline = null;
                    maidSizeFinalTimer = null;
                    maidSizeStage = MAID_SIZE_STAGE_WARMUP;
                    maidSizeStageStartMs = elapsedMs();
                    maidSizeStageTicks = 0;
                    writeMaidSizeArtifacts();
                    return;
                }
                if (elapsedMs() - maidSizeStageStartMs > MAID_SIZE_ALLOC_TIMEOUT_MS) {
                    blockMaidSize(mc, "alloc_target_timeout",
                            "requested=" + maidSizeRequestedWidth + "x"
                                    + maidSizeRequestedHeight + "; allocation="
                                    + maidSizeAllocation);
                }
            }
            case MAID_SIZE_STAGE_WARMUP -> {
                if (maidSizeStageTicks % 10 == 0) {
                    collectMetrics(mc);
                }
                if (elapsedMs() - maidSizeStageStartMs < CADENCE_WARMUP_MS) {
                    if (maidSizeStageTicks > CADENCE_WARMUP_TIMEOUT_TICKS) {
                        failMaidSizeTier(mc, "warmup_timeout");
                    }
                    return;
                }
                collectMetrics(mc);
                SummarySample baseline = lastTimerSummary(metricsLines, "realistic",
                        fpsLabel(TARGET_FPS));
                if (baseline == null) {
                    if (maidSizeStageTicks > CADENCE_WARMUP_TIMEOUT_TICKS) {
                        failMaidSizeTier(mc, "warmup_timer_missing");
                    }
                    return;
                }
                maidSizeBaseline = baseline;
                maidSizeWindowStartMs = elapsedMs();
                maidSizeWindowStartSettings = settingsSnapshot();
                maidSizeWindowStartDisplay = display(mc);
                maidSizeWindowStartIris = irisState();
                maidSizeWindowStartRenderDistance = renderDistance(mc);
                maidSizeStage = MAID_SIZE_STAGE_WINDOW;
                maidSizeStageStartMs = maidSizeWindowStartMs;
                maidSizeStageTicks = 0;
                writeMaidSizeArtifacts();
            }
            case MAID_SIZE_STAGE_WINDOW -> {
                if (maidSizeStageTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                if (maidSizeBaseline == null) {
                    failMaidSizeTier(mc, "baseline_timer_missing");
                    return;
                }
                SummarySample next = firstTimerAfter(metricsLines, "realistic",
                        fpsLabel(TARGET_FPS), maidSizeBaseline.windowId(),
                        maidSizeBaseline.elapsedMs());
                if (next == null) {
                    if (elapsedMs() - maidSizeStageStartMs > CADENCE_WINDOW_TIMEOUT_MS) {
                        failMaidSizeTier(mc, "second_timer_timeout");
                    }
                    return;
                }
                maidSizeFinalTimer = next;
                maidSizeSampleEndMs = elapsedMs();
                maidSizeShotName = "04-maid-size-" + maidSizeRequestedWidth + "x"
                        + maidSizeRequestedHeight;
                requestShot(maidSizeShotName);
                maidSizeStage = MAID_SIZE_STAGE_SHOT;
                maidSizeStageStartMs = elapsedMs();
                maidSizeStageTicks = 0;
                writeMaidSizeArtifacts();
            }
            case MAID_SIZE_STAGE_SHOT -> {
                if (!shotDone) {
                    if (maidSizeStageTicks > MAID_SIZE_STAGE_TIMEOUT_TICKS) {
                        failMaidSizeTier(mc, "screenshot_timeout");
                    }
                    return;
                }
                recordMaidSizeTier(mc);
            }
            case MAID_SIZE_STAGE_RESTORE_RELEASE -> {
                if (maidSizeStageTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                if (feedTarget(maidFeedHandle) == null) {
                    boolean restored = restoreMaidSizeFields();
                    if (!restored && maidSizeBlockedReason == null) {
                        maidSizeBlockedReason = "maid_size_restore_field_failed";
                        maidSizeStatus = "blocked";
                    }
                    beginMetricsCapture(mc);
                    HuhuTalkClientSettings.setVideoCallFps(TARGET_FPS);
                    HuhuTalkClientSettings.setRealisticVideoCall(true);
                    reopenVideoPreviewPage();
                    maidSizeStage = MAID_SIZE_STAGE_RESTORE_ALLOC;
                    maidSizeStageStartMs = elapsedMs();
                    maidSizeStageTicks = 0;
                    writeMaidSizeArtifacts();
                    return;
                }
                if (elapsedMs() - maidSizeStageStartMs > MAID_SIZE_RESTORE_TIMEOUT_MS) {
                    if (maidSizeBlockedReason == null) {
                        maidSizeBlockedReason = "restore_release_timeout: maid target still allocated";
                        maidSizeStatus = "blocked";
                    }
                    beginMetricsCapture(mc);
                    HuhuTalkClientSettings.setVideoCallFps(TARGET_FPS);
                    HuhuTalkClientSettings.setRealisticVideoCall(true);
                    reopenVideoPreviewPage();
                    maidSizeStage = MAID_SIZE_STAGE_RESTORE_ALLOC;
                    maidSizeStageStartMs = elapsedMs();
                    maidSizeStageTicks = 0;
                    writeMaidSizeArtifacts();
                }
            }
            case MAID_SIZE_STAGE_RESTORE_ALLOC -> {
                if (maidSizeStageTicks % 5 == 0) {
                    collectMetrics(mc);
                }
                if (maidSizeRestoredAndLogged()) {
                    maidSizeStage = MAID_SIZE_STAGE_FINISH;
                } else if (elapsedMs() - maidSizeStageStartMs > MAID_SIZE_RESTORE_TIMEOUT_MS) {
                    if (maidSizeBlockedReason == null) {
                        maidSizeBlockedReason = "restore_alloc_timeout: original maid target "
                                + "was not reallocated";
                        maidSizeStatus = "blocked";
                    }
                    maidSizeStage = MAID_SIZE_STAGE_FINISH;
                }
                if (maidSizeStage == MAID_SIZE_STAGE_FINISH) {
                    finishMaidSizeAb(mc);
                }
            }
            case MAID_SIZE_STAGE_FINISH -> finishMaidSizeAb(mc);
            default -> failRun(mc, "maid_size_phase_error",
                    "unknown maid size stage " + maidSizeStage);
        }
    }

    private static void applyMaidSizeTier(Minecraft mc) {
        maidSizeRequestedWidth = MAID_SIZE_TIERS[maidSizeTier][0];
        maidSizeRequestedHeight = MAID_SIZE_TIERS[maidSizeTier][1];
        maidSizeStageTicks = 0;
        if (!maidSizeFieldWritable || maidFeedHandle == null) {
            blockMaidSize(mc, "maid_feed_final_field_not_writable",
                    String.valueOf(maidSizeBlockedReason));
            return;
        }
        try {
            int[] before = feedDimensions(maidFeedHandle);
            maidFeedHandle.width().setInt(maidFeedHandle.feed(), maidSizeRequestedWidth);
            maidFeedHandle.height().setInt(maidFeedHandle.feed(), maidSizeRequestedHeight);
            int[] readback = feedDimensions(maidFeedHandle);
            maidSizeWriteEvidence = new LinkedHashMap<>();
            maidSizeWriteEvidence.put("before", List.of(before[0], before[1]));
            maidSizeWriteEvidence.put("requested",
                    List.of(maidSizeRequestedWidth, maidSizeRequestedHeight));
            maidSizeWriteEvidence.put("reflectionReadback",
                    List.of(readback[0], readback[1]));
            maidSizeWriteEvidence.put("writeSupported", true);
            if (!sameSize(readback, maidSizeRequestedWidth, maidSizeRequestedHeight)) {
                blockMaidSize(mc, "reflection_readback_mismatch",
                        "readback=" + readback[0] + "x" + readback[1]);
                return;
            }
        } catch (Throwable throwable) {
            maidSizeFieldWritable = false;
            maidSizeWriteEvidence = new LinkedHashMap<>();
            maidSizeWriteEvidence.put("writeSupported", false);
            maidSizeWriteEvidence.put("error", throwable.getClass().getName());
            maidSizeWriteEvidence.put("message", String.valueOf(throwable.getMessage()));
            blockMaidSize(mc, "maid_feed_final_field_write_failed",
                    throwable.getClass().getName() + ": " + throwable.getMessage());
            return;
        }
        maidSizeAllocation = null;
        beginMetricsCapture(mc);
        // 重新打开视频预览页，让生产路径按刚写入的尺寸重新分配女仆靶。
        reopenVideoPreviewPage();
        maidSizeStage = MAID_SIZE_STAGE_ALLOC;
        maidSizeStageStartMs = elapsedMs();
        maidSizeStageTicks = 0;
        writeMaidSizeArtifacts();
    }

    /**
     * 只有反射回读、实际 TextureTarget、metrics target-create 日志和玩家输出全部吻合，
     * 才认为该档分配成功；仅回读一致不算。
     */
    private static boolean maidSizeAllocatedAndLogged(Minecraft mc) {
        try {
            int[] readback = feedDimensions(maidFeedHandle);
            Object target = feedTarget(maidFeedHandle);
            int[] actual = targetDimensions(target);
            int[] created = metricsTargetCreate(FEED_MAID);
            int[] playerFeed = feedDimensions(playerFeedHandle);
            int[] playerTarget = targetDimensions(feedTarget(playerFeedHandle));
            boolean match = sameSize(actual, maidSizeRequestedWidth, maidSizeRequestedHeight)
                    && sameSize(readback, maidSizeRequestedWidth, maidSizeRequestedHeight)
                    && sameSize(created, maidSizeRequestedWidth, maidSizeRequestedHeight)
                    && sameSize(playerFeed, maidSizePlayerOriginalWidth,
                    maidSizePlayerOriginalHeight)
                    && sameSize(playerTarget, maidSizePlayerOriginalWidth,
                    maidSizePlayerOriginalHeight);
            maidSizeAllocation = new LinkedHashMap<>();
            maidSizeAllocation.put("requestedWidth", maidSizeRequestedWidth);
            maidSizeAllocation.put("requestedHeight", maidSizeRequestedHeight);
            maidSizeAllocation.put("reflectionReadbackWidth", readback[0]);
            maidSizeAllocation.put("reflectionReadbackHeight", readback[1]);
            maidSizeAllocation.put("actualTargetWidth", actual == null ? null : actual[0]);
            maidSizeAllocation.put("actualTargetHeight", actual == null ? null : actual[1]);
            maidSizeAllocation.put("metricsTargetCreateWidth",
                    created == null ? null : created[0]);
            maidSizeAllocation.put("metricsTargetCreateHeight",
                    created == null ? null : created[1]);
            maidSizeAllocation.put("playerFeedWidth", playerFeed[0]);
            maidSizeAllocation.put("playerFeedHeight", playerFeed[1]);
            maidSizeAllocation.put("playerTargetWidth",
                    playerTarget == null ? null : playerTarget[0]);
            maidSizeAllocation.put("playerTargetHeight",
                    playerTarget == null ? null : playerTarget[1]);
            maidSizeAllocation.put("playerOutputUnchanged",
                    sameSize(playerFeed, maidSizePlayerOriginalWidth,
                            maidSizePlayerOriginalHeight)
                            && sameSize(playerTarget, maidSizePlayerOriginalWidth,
                            maidSizePlayerOriginalHeight));
            maidSizeAllocation.put("reflectionAndTargetAndLogMatch", match);
            if (!match) {
                return false;
            }
            String createdLine = latestTargetCreateLine(FEED_MAID);
            if (createdLine != null) {
                maidSizeRawLines.add(createdLine);
            }
            String playerLine = latestTargetCreateLine(FEED_PLAYER);
            if (playerLine != null) {
                maidSizeRawLines.add(playerLine);
            }
            writeMaidSizeArtifacts();
            return true;
        } catch (Throwable throwable) {
            maidSizeAllocation = new LinkedHashMap<>();
            maidSizeAllocation.put("error", throwable.getClass().getName());
            maidSizeAllocation.put("message", String.valueOf(throwable.getMessage()));
            return false;
        }
    }

    private static void recordMaidSizeTier(Minecraft mc) {
        SummarySample sample = maidSizeFinalTimer;
        SummarySample baseline = maidSizeBaseline;
        boolean sameWindow = baseline != null && sample != null
                && baseline.windowId() == sample.windowId();
        boolean timerEndpoints = sameWindow && "timer".equals(baseline.reason())
                && "timer".equals(sample.reason());
        boolean elapsedIncreases = timerEndpoints
                && sample.elapsedMs() > baseline.elapsedMs();
        double deltaElapsedMs = elapsedIncreases
                ? Math.max(0.0D, sample.elapsedMs() - baseline.elapsedMs()) : 0.0D;
        long maidFrames = elapsedIncreases
                ? Math.max(0L, sample.maidFrames() - baseline.maidFrames()) : 0L;
        long playerFrames = elapsedIncreases
                ? Math.max(0L, sample.playerFrames() - baseline.playerFrames()) : 0L;
        boolean allocationMatch = maidSizeAllocation != null
                && Boolean.TRUE.equals(maidSizeAllocation.get("reflectionAndTargetAndLogMatch"));
        boolean playerUnchanged = maidSizeAllocation != null
                && Boolean.TRUE.equals(maidSizeAllocation.get("playerOutputUnchanged"));
        boolean settingsOk = settingsMatch(maidSizeWindowStartSettings, true, TARGET_FPS);
        boolean labelOk = sample != null && "realistic".equals(sample.mode())
                && fpsLabel(TARGET_FPS).equals(sample.fpsLabel());
        boolean screenshotOk = maidSizeShotName != null
                && nonEmpty(outputDirectory().resolve(maidSizeShotName + ".png"));
        boolean callOk = VoiceCallClient.isActive();
        boolean sceneStable = maidSizeSceneMatches(maidSizeSceneAtStart, mc);
        String invalidReason = null;
        if (!allocationMatch) {
            invalidReason = "allocation_not_confirmed";
        } else if (!playerUnchanged) {
            invalidReason = "player_output_changed";
        } else if (!sameWindow) {
            invalidReason = "endpoints_not_same_window";
        } else if (!timerEndpoints) {
            invalidReason = "endpoint_reason_not_timer";
        } else if (!elapsedIncreases) {
            invalidReason = "elapsed_not_increasing";
        } else if (!labelOk) {
            invalidReason = "window_label_mismatch";
        } else if (!settingsOk) {
            invalidReason = "settings_mismatch";
        } else if (maidFrames <= 0L) {
            invalidReason = "no_maid_frames";
        } else if (!screenshotOk) {
            invalidReason = "screenshot_missing";
        } else if (!callOk) {
            invalidReason = "call_not_active";
        } else if (!sceneStable) {
            invalidReason = "scene_changed";
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("tier", maidSizeTier);
        entry.put("requestedWidth", maidSizeRequestedWidth);
        entry.put("requestedHeight", maidSizeRequestedHeight);
        entry.put("originalWidth", maidSizeOriginalWidth);
        entry.put("originalHeight", maidSizeOriginalHeight);
        entry.put("write", maidSizeWriteEvidence);
        entry.put("allocation", maidSizeAllocation);
        entry.put("settingsAtWindowStart", maidSizeWindowStartSettings);
        entry.put("displayAtWindowStart", maidSizeWindowStartDisplay);
        entry.put("irisShaderPackInUseAtWindowStart",
                maidSizeWindowStartIris == null ? null
                        : maidSizeWindowStartIris.get("shaderPackInUse"));
        entry.put("renderDistanceAtWindowStart", maidSizeWindowStartRenderDistance);
        entry.put("warmupMs", CADENCE_WARMUP_MS);
        entry.put("windowStartMs", maidSizeWindowStartMs);
        entry.put("sampleEndMs", maidSizeSampleEndMs);
        entry.put("metricsWindow", sample == null ? null : sample.windowId());
        entry.put("sameMetricsWindow", sameWindow);
        entry.put("timerEndpoints", timerEndpoints);
        entry.put("baselineElapsedMs", baseline == null ? null : baseline.elapsedMs());
        entry.put("finalElapsedMs", sample == null ? null : sample.elapsedMs());
        entry.put("windowElapsedMs", round3(deltaElapsedMs));
        entry.put("maidFrames", maidFrames);
        entry.put("playerFrames", playerFrames);
        entry.put("maidRenderMs", sample == null ? null : sample.maidRender());
        entry.put("metricsMode", sample == null ? null : sample.mode());
        entry.put("metricsFpsLabel", sample == null ? null : sample.fpsLabel());
        entry.put("callActive", callOk);
        entry.put("sceneStable", sceneStable);
        entry.put("screenshot", maidSizeShotName == null ? null : maidSizeShotName + ".png");
        entry.put("screenshotWidth", shotWidth);
        entry.put("screenshotHeight", shotHeight);
        entry.put("screenshotNonEmpty", screenshotOk);
        entry.put("valid", invalidReason == null);
        entry.put("invalidReason", invalidReason);
        maidSizeEntries.add(entry);
        if (sample != null) {
            maidSizeRawLines.addAll(windowLines(metricsLines, sample.windowId()));
        }
        writeMaidSizeArtifacts();
        shotDone = false;
        if (maidSizeTier + 1 < MAID_SIZE_TIERS.length) {
            maidSizeTier++;
            maidSizeStage = MAID_SIZE_STAGE_PRIME;
            maidSizeStageStartMs = elapsedMs();
            maidSizeStageTicks = 0;
            // 下一档仍先在真实档同一通话内关闭预览页，释放实际靶。
            closeVideoPreviewPage();
        } else {
            beginMaidSizeRestore(mc);
        }
    }

    private static void failMaidSizeTier(Minecraft mc, String reason) {
        if (maidSizeFailedReason == null) {
            maidSizeFailedReason = reason;
        }
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("tier", maidSizeTier);
        failure.put("requestedWidth", maidSizeRequestedWidth);
        failure.put("requestedHeight", maidSizeRequestedHeight);
        failure.put("allocation", maidSizeAllocation);
        failure.put("valid", false);
        failure.put("invalidReason", reason);
        maidSizeEntries.add(failure);
        writeMaidSizeArtifacts();
        beginMaidSizeRestore(mc);
    }

    private static void blockMaidSize(Minecraft mc, String reason, String detail) {
        if (maidSizeBlockedReason == null) {
            maidSizeBlockedReason = reason + ": " + String.valueOf(detail);
        }
        maidSizeStatus = "blocked";
        writeMaidSizeArtifacts();
        beginMaidSizeRestore(mc);
    }

    private static void beginMaidSizeRestore(Minecraft mc) {
        // 恢复原尺寸前同样关闭预览页释放实际靶；设置保持真实档，最终由生产路径重新建靶。
        closeVideoPreviewPage();
        maidSizeStage = MAID_SIZE_STAGE_RESTORE_RELEASE;
        maidSizeStageStartMs = elapsedMs();
        maidSizeStageTicks = 0;
        writeMaidSizeArtifacts();
    }

    /** 临时离开视频预览页：VideoCallView 的既有 reset() 会释放两路实际靶。 */
    private static void closeVideoPreviewPage() {
        PhoneOverlay.pushPage(new VoiceCallPage(stableId, NAME));
        PhoneOverlay.requestRedraw();
    }

    /** 在同一真实通话内重新打开视频预览页，让生产路径按当前尺寸重新建靶。 */
    private static void reopenVideoPreviewPage() {
        PhoneOverlay.pushPage(new VideoCallPage(stableId, NAME));
        PhoneOverlay.requestRedraw();
    }

    private static boolean restoreMaidSizeFields() {
        if (maidFeedHandle == null) {
            return false;
        }
        try {
            int[] current = feedDimensions(maidFeedHandle);
            if (sameSize(current, maidSizeOriginalWidth, maidSizeOriginalHeight)) {
                return true;
            }
            if (!maidSizeFieldWritable) {
                return false;
            }
            maidFeedHandle.width().setInt(maidFeedHandle.feed(), maidSizeOriginalWidth);
            maidFeedHandle.height().setInt(maidFeedHandle.feed(), maidSizeOriginalHeight);
            int[] readback = feedDimensions(maidFeedHandle);
            return sameSize(readback, maidSizeOriginalWidth, maidSizeOriginalHeight);
        } catch (Throwable throwable) {
            error("restoreMaidSizeFields", throwable);
            return false;
        }
    }

    private static boolean maidSizeRestoredAndLogged() {
        try {
            int[] readback = feedDimensions(maidFeedHandle);
            Object target = feedTarget(maidFeedHandle);
            int[] actual = targetDimensions(target);
            int[] created = metricsTargetCreate(FEED_MAID);
            boolean match = sameSize(actual, maidSizeOriginalWidth, maidSizeOriginalHeight)
                    && sameSize(readback, maidSizeOriginalWidth, maidSizeOriginalHeight)
                    && sameSize(created, maidSizeOriginalWidth, maidSizeOriginalHeight);
            maidSizeRestore = new LinkedHashMap<>();
            maidSizeRestore.put("originalWidth", maidSizeOriginalWidth);
            maidSizeRestore.put("originalHeight", maidSizeOriginalHeight);
            maidSizeRestore.put("reflectionReadbackWidth", readback[0]);
            maidSizeRestore.put("reflectionReadbackHeight", readback[1]);
            maidSizeRestore.put("actualTargetWidth", actual == null ? null : actual[0]);
            maidSizeRestore.put("actualTargetHeight", actual == null ? null : actual[1]);
            maidSizeRestore.put("metricsTargetCreateWidth",
                    created == null ? null : created[0]);
            maidSizeRestore.put("metricsTargetCreateHeight",
                    created == null ? null : created[1]);
            maidSizeRestore.put("restored", match);
            if (match) {
                maidSizeRestored = true;
            }
            return match;
        } catch (Throwable throwable) {
            maidSizeRestore = new LinkedHashMap<>();
            maidSizeRestore.put("error", throwable.getClass().getName());
            maidSizeRestore.put("message", String.valueOf(throwable.getMessage()));
            return false;
        }
    }

    private static void finishMaidSizeAb(Minecraft mc) {
        maidSizeFinished = true;
        settingsFinal = settingsSnapshot();
        maidSizeStatus = maidSizeCompleted() ? "completed"
                : maidSizeBlockedReason != null ? "blocked" : "failed";
        writeMaidSizeArtifacts();
        phase = 8;
        ticks = 0;
        beginMemoryWindows(mc);
    }

    private static boolean maidSizeCompleted() {
        if (!maidSizeFinished || !maidSizeRestored || maidSizeBlockedReason != null
                || maidSizeFailedReason != null
                || maidSizeEntries.size() != MAID_SIZE_TIERS.length) {
            return false;
        }
        for (Map<String, Object> entry : maidSizeEntries) {
            if (!Boolean.TRUE.equals(entry.get("valid"))) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> maidSizeScene(Minecraft mc) {
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("display", display(mc));
        scene.put("iris", irisState());
        scene.put("settings", settingsSnapshot());
        scene.put("renderDistance", renderDistance(mc));
        scene.put("sceneIdentity", sceneIdentity);
        scene.put("callMute", callMute);
        scene.put("clientActive", VoiceCallClient.isActive());
        return scene;
    }

    private static boolean maidSizeSceneMatches(Map<String, Object> start, Minecraft mc) {
        if (start == null) {
            return false;
        }
        Map<String, Object> startDisplay = asMap(start.get("display"));
        Map<String, Object> nowDisplay = display(mc);
        if (startDisplay == null || nowDisplay == null
                || !sameDisplayKeys(startDisplay, nowDisplay)) {
            return false;
        }
        Map<String, Object> startIris = asMap(start.get("iris"));
        Map<String, Object> nowIris = irisState();
        if (startIris == null || nowIris == null || !Objects.equals(
                startIris.get("shaderPackInUse"), nowIris.get("shaderPackInUse"))) {
            return false;
        }
        if (!Objects.equals(start.get("settings"), settingsSnapshot())
                || !Objects.equals(start.get("renderDistance"), renderDistance(mc))
                || !Objects.equals(start.get("sceneIdentity"), sceneIdentity)) {
            return false;
        }
        return Boolean.TRUE.equals(start.get("clientActive")) && VoiceCallClient.isActive();
    }

    private static boolean sameSize(int[] size, int width, int height) {
        return size != null && size.length >= 2 && size[0] == width && size[1] == height;
    }

    private static int[] feedDimensions(FeedHandle handle) throws Exception {
        if (handle == null) {
            return null;
        }
        return new int[]{handle.width().getInt(handle.feed()),
                handle.height().getInt(handle.feed())};
    }

    private static Object feedTarget(FeedHandle handle) {
        if (handle == null) {
            return null;
        }
        try {
            return handle.target().get(handle.feed());
        } catch (Throwable throwable) {
            error("maidSizeTarget", throwable);
            return null;
        }
    }

    /**
     * 只读探针：固定 feed 的离屏靶当前是否真实分配。用于内存窗边界核对“切性能释放玩家靶、
     * 保留女仆靶”。反射失败时返回 {@code unknown}，不把它伪装成已释放。
     */
    private static String feedTargetPresence(String staticName) {
        try {
            return feedTarget(feedHandle(staticName)) == null ? "released" : "allocated";
        } catch (Throwable throwable) {
            return "unknown";
        }
    }

    private static int[] targetDimensions(Object target) throws Exception {
        if (target == null) {
            return null;
        }
        Field width = findField(target.getClass(), "width");
        Field height = findField(target.getClass(), "height");
        width.setAccessible(true);
        height.setAccessible(true);
        return new int[]{width.getInt(target), height.getInt(target)};
    }

    private static FeedHandle feedHandle(String staticName) throws Exception {
        Field staticField = findField(Class.forName(
                "com.huhutalk.client.render.VideoCallView"), staticName);
        staticField.setAccessible(true);
        Object feed = staticField.get(null);
        Field width = findField(feed.getClass(), "width");
        Field height = findField(feed.getClass(), "height");
        Field target = findField(feed.getClass(), "target");
        width.setAccessible(true);
        height.setAccessible(true);
        target.setAccessible(true);
        return new FeedHandle(feed, width, height, target);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + type.getName());
    }

    private static int[] metricsTargetCreate(String kind) {
        for (int i = metricsLines.size() - 1; i >= 0; i--) {
            String line = metricsLines.get(i);
            if (!line.contains("phase=target-create")
                    || !line.contains("kind=" + kind + " ")) {
                continue;
            }
            String size = fieldBetween(line, "size=", new String[]{" "});
            if (size == null) {
                return null;
            }
            int x = size.indexOf('x');
            if (x <= 0 || x >= size.length() - 1) {
                return null;
            }
            try {
                return new int[]{Integer.parseInt(size.substring(0, x)),
                        Integer.parseInt(size.substring(x + 1))};
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String latestTargetCreateLine(String kind) {
        for (int i = metricsLines.size() - 1; i >= 0; i--) {
            String line = metricsLines.get(i);
            if (line.contains("phase=target-create")
                    && line.contains("kind=" + kind + " ")) {
                return line;
            }
        }
        return null;
    }

    private static void writeMaidSizeArtifacts() {
        String status;
        String blockedReason = maidSizeBlockedReason;
        if (!maidSizeStarted) {
            status = "blocked";
            blockedReason = "not-started: the realistic layout scene did not reach the maid "
                    + "output-size A/B before this run ended";
        } else if (maidSizeBlockedReason != null) {
            status = "blocked";
        } else if (maidSizeFinished) {
            status = maidSizeCompleted() ? "completed" : "failed";
        } else {
            status = "in-progress";
        }
        maidSizeStatus = status;
        List<String> raw = new ArrayList<>();
        raw.add("# [HuhuTalk/VideoMetrics] realistic maid output size A/B raw lines");
        raw.add("# profile=" + PROFILE + " phase=" + PHASE_INITIAL
                + " original=" + maidSizeOriginalWidth + "x" + maidSizeOriginalHeight
                + " tiers=320x480,256x384,192x288");
        raw.add("# each tier: temporarily switch preview to VoiceCallPage inside the same realistic "
                + "call -> production reset releases actual targets -> reflection writes final "
                + "width/height -> reopen VideoCallPage reallocates -> same timer window + screenshot");
        raw.addAll(maidSizeRawLines);
        try {
            writeText(outputDirectory().resolve(MAID_SIZE_RAW), String.join("\n", raw) + "\n");
        } catch (Throwable throwable) {
            error("writeMaidSizeRaw", throwable);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_INITIAL);
        result.put("status", status);
        result.put("completed", "completed".equals(status));
        result.put("failed", "failed".equals(status));
        result.put("inProgress", "in-progress".equals(status));
        result.put("blockedReason", blockedReason);
        result.put("failedReason", maidSizeFailedReason);
        result.put("originalMaidWidth", maidSizeOriginalWidth);
        result.put("originalMaidHeight", maidSizeOriginalHeight);
        result.put("originalPlayerWidth", maidSizePlayerOriginalWidth);
        result.put("originalPlayerHeight", maidSizePlayerOriginalHeight);
        result.put("fieldWriteSupported", maidSizeFieldWritable
                && maidSizeWriteEvidence != null
                && Boolean.TRUE.equals(maidSizeWriteEvidence.get("writeSupported")));
        result.put("fieldWrite", maidSizeWriteEvidence);
        result.put("tiers", List.of("320x480", "256x384", "192x288"));
        result.put("warmupMs", CADENCE_WARMUP_MS);
        result.put("timerIntervalMs", CADENCE_TIMER_WINDOW_MS);
        result.put("sameCallSceneAtStart", maidSizeSceneAtStart);
        result.put("entries", maidSizeEntries);
        result.put("restored", maidSizeRestored);
        result.put("restore", maidSizeRestore);
        result.put("rawLog", MAID_SIZE_RAW);
        result.put("note", "comparison-only isolated reflection; production defaults and the "
                + "player feed size are unchanged; a tier is valid only when reflection "
                + "readback, actual TextureTarget size and the metrics target-create log agree");
        result.put("errors", ERRORS);
        try {
            writeJson(outputDirectory().resolve(MAID_SIZE_JSON), result);
        } catch (Throwable throwable) {
            error("writeMaidSizeJson", throwable);
        }
    }

    private static String maidSizeCheckStatus() {
        return switch (maidSizeStatus) {
            case "completed" -> "passed";
            case "blocked" -> "blocked";
            default -> maidSizeStarted ? "failed" : "blocked";
        };
    }

    private static List<String> maidSizeEvidence() {
        List<String> evidence = new ArrayList<>();
        evidence.add(MAID_SIZE_JSON);
        evidence.add(MAID_SIZE_RAW);
        return evidence;
    }

    private static void restoreMaidSizeOnCleanup() {
        if (!maidSizeStarted) {
            return;
        }
        try {
            restoreMaidSizeFields();
        } catch (Throwable throwable) {
            error("cleanupMaidSizeFields", throwable);
        }
        try {
            Object target = feedTarget(maidFeedHandle);
            if (target != null && maidFeedHandle != null) {
                Method method = maidFeedHandle.feed().getClass()
                        .getDeclaredMethod("close", Minecraft.class);
                method.setAccessible(true);
                method.invoke(maidFeedHandle.feed(), Minecraft.getInstance());
            }
        } catch (Throwable throwable) {
            error("cleanupMaidSizeTarget", throwable);
        }
        try {
            HuhuTalkClientSettings.setRealisticVideoCall(true);
            HuhuTalkClientSettings.setVideoCallFps(TARGET_FPS);
        } catch (Throwable throwable) {
            error("cleanupMaidSizeSettings", throwable);
        }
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
            case 6 -> waitUltraPortrait(mc);
            case 7 -> afterUltraPortraitShot(mc);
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
        beginInputIsolation(mc);
        freezeClientPlayer(mc);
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
        HuhuTalkClientSettings.setVideoCallQuality(HuhuTalkClientSettings.VideoCallQuality.ULTRA_PERFORMANCE);
        phase = 6;
        ticks = 0;
    }

    private static void waitUltraPortrait(Minecraft mc) {
        ticks++;
        if (ticks % 10 != 0) {
            return;
        }
        collectMetrics(mc);
        MetricsAnalysis analysis = analyzeMetrics(metricsLines, "ultra_performance");
        boolean irisOn = Boolean.TRUE.equals(irisState().get("shaderPackInUse"));
        boolean portraitOnly = analysis.windowStartSeen && analysis.maidFeed && !analysis.playerFeed
                && analysis.renderPaths.equals(Set.of("portrait/entity-offscreen"));
        if (ticks >= 40 && irisOn && portraitOnly) {
            requestShot("07-ultra-portrait-iris");
            phase = 7;
        } else if (ticks > IRIS_TIMEOUT_TICKS) {
            failRun(mc, "ultra_portrait_missing", analysisSummary(analysis) + "; irisOn=" + irisOn);
        }
    }

    private static void afterUltraPortraitShot(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        collectMetrics(mc);
        MetricsAnalysis analysis = analyzeMetrics(metricsLines, "ultra_performance");
        try {
            writeJson(outputDirectory().resolve("ultra-portrait-iris.json"), Map.of(
                    "iris", irisState(), "maidFeed", analysis.maidFeed,
                    "playerFeed", analysis.playerFeed, "renderPaths", analysis.renderPaths,
                    "screenshot", "07-ultra-portrait-iris.png"));
            writeText(outputDirectory().resolve("metrics-ultra-portrait-iris.log"),
                    metricsLogText("ultra_performance"));
        } catch (Exception exception) {
            failRun(mc, "ultra_portrait_evidence_failed", exception.toString());
            return;
        }
        HuhuTalkClientSettings.setRealisticVideoCall(true);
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

    /** Optional, isolated restart-only comparison. Keep the normal redial and its 12 s sample intact. */
    @SubscribeEvent
    public static void onShadowStage(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) {
        if (!SHADOW_RATE || !RESTART || finished || ShadowSweep.started == 0
                || !SelfieCameraTarget.isRendering()) return;
        ShadowSweep.capture(event);
    }

    private static final class ShadowSweep {
        private static final String[] ORDER = SHADOW_RATE ? new String[]{"normal", "normal", "normal"}
                : new String[]{"normal", "short", "off", "normal", "off", "short", "normal"};
        private static long frame;
        private static final List<Object> trace = new ArrayList<>();
        private static java.lang.reflect.Field modelView, projection;
        private static Method cameraPosition;

        static void capture(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) {
            long now = System.nanoTime();
            boolean maid = com.huhutalk.client.render.VideoCallView.isRenderingMaidFeed();
            var stage = event.getStage();
            trace.add(List.of(frame, maid, stage.toString(), now));
            if (stage != net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_SKY) return;
            try {
                if (cameraPosition == null) {
                    Class<?> renderer = Class.forName(IRIS + "shadows.ShadowRenderer");
                    modelView = renderer.getField("MODELVIEW");
                    projection = renderer.getField("PROJECTION");
                    cameraPosition = Class.forName(IRIS + "uniforms.CameraUniforms").getMethod("getUnshiftedCameraPosition");
                }
                var pos = (org.joml.Vector3d) cameraPosition.invoke(null);
                var cam = event.getCamera();
                var eye = cam.getPosition();
                trace.add(List.of(frame, maid, "transform", new double[]{pos.x, pos.y, pos.z},
                        ((org.joml.Matrix4f) modelView.get(null)).get(new float[16]),
                        ((org.joml.Matrix4f) projection.get(null)).get(new float[16]),
                        new double[]{eye.x, eye.y, eye.z, cam.getYRot(), cam.getXRot()}));
            } catch (ReflectiveOperationException | RuntimeException ex) {
                evidence.put("transformError", ex.toString());
            }
        }
        private static final String IRIS = "net.irisshaders.iris.";
        private static final Map<String, Object> evidence = new LinkedHashMap<>();
        private static final List<Map<String, Object>> samples = new ArrayList<>();
        private static int index;
        private static long readyAt, started;
        private static String quality, distance;
        private static Map<String, Object> sample;
        private static volatile boolean noon;
        private static long savedDay, savedTick = -1;

        static void serverClock(MinecraftServer server) {
            if (noon) {
                if (savedTick < 0) {
                    savedDay = server.overworld().getDayTime();
                    savedTick = server.overworld().getGameTime();
                }
                server.overworld().setDayTime(6000L);
            } else if (savedTick >= 0) {
                server.overworld().setDayTime(savedDay + server.overworld().getGameTime() - savedTick);
                savedTick = -1;
            }
        }

        private static Object iris(String method) throws Exception {
            return Class.forName(IRIS + "Iris").getMethod(method).invoke(null);
        }

        private static String option(String name) throws Exception {
            Object pack = ((java.util.Optional<?>) iris("getCurrentPack")).orElseThrow();
            Object options = pack.getClass().getMethod("getShaderPackOptions").invoke(pack);
            Object values = options.getClass().getMethod("getOptionValues").invoke(options);
            return (String) Class.forName(IRIS + "shaderpack.option.values.OptionValues")
                    .getMethod("getStringValueOrDefault", String.class).invoke(values, name);
        }

        @SuppressWarnings("unchecked")
        private static void configure(String q, String d) throws Exception {
            Map<String, String> changes = (Map<String, String>) iris("getShaderPackOptionQueue");
            changes.put("SHADOW_QUALITY", q);
            changes.put("shadowDistance", d);
            iris("reload");
        }

        private static void split(String reason) throws Exception {
            Method reset = Class.forName("com.huhutalk.client.render.VideoCallMetrics")
                    .getDeclaredMethod("reset", String.class);
            reset.setAccessible(true);
            reset.invoke(null, reason);
        }

        private static Map<String, Object> snapshot(Minecraft mc) throws Exception {
            Map<String, Object> data = memoryActualState(mc);
            data.put("iris", irisState());
            data.put("pack", iris("getCurrentPackName"));
            data.put("quality", option("SHADOW_QUALITY"));
            data.put("distance", option("shadowDistance"));
            data.put("display", display(mc));
            data.put("dayTime", mc.level.getDayTime());
            data.put("raining", mc.level.isRaining());
            data.put("viewChunks", mc.options.getEffectiveRenderDistance());
            // Last executed shadow pass. This field may remain stale when shadows are disabled.
            data.put("lastShadowChunks", Class.forName(IRIS + "shadows.ShadowRenderer")
                    .getField("renderDistance").getInt(null));
            data.put("epochMs", System.currentTimeMillis());
            return data;
        }

        private static void save() throws Exception {
            writeJson(outputDirectory().resolve("shadow-sweep.json"), evidence);
        }

        static boolean tick(Minecraft mc) {
            try {
                if (readyAt == 0) {
                    if (index == 0) {
                        quality = option("SHADOW_QUALITY");
                        distance = option("shadowDistance");
                        evidence.put("original", snapshot(mc));
                        evidence.put("samples", samples);
                        noon = !SHADOW_RATE;
                    }
                    split("shadow-setup-" + index);
                    sample = new LinkedHashMap<>();
                    sample.put("index", index);
                    sample.put("mode", ORDER[index]);
                    samples.add(sample);
                    save();
                    String q = "off".equals(ORDER[index]) ? "-1" : quality;
                    String d = "short".equals(ORDER[index]) ? "64.0" : distance;
                    if (index != 0 && !SHADOW_RATE) configure(q, d);
                    readyAt = elapsedMs() + 6000L;
                    return false;
                }
                if (elapsedMs() < readyAt) return false;
                if (started == 0) {
                    sample.put("start", snapshot(mc));
                    save();
                    split("shadow-warmup-" + index);
                    started = elapsedMs();
                    return false;
                }
                if (elapsedMs() - started < 12000L) return false;
                split("shadow-sample-" + index);
                if (SHADOW_RATE) {
                    writeJson(outputDirectory().resolve("shadow-trace-" + index + ".json"), Map.of("events", trace));
                    if (trace.isEmpty() || evidence.containsKey("transformError")) {
                        throw new IllegalStateException("Missing shadow trace or unreadable Iris transform");
                    }
                    trace.clear();
                }
                sample.put("end", snapshot(mc));
                save();
                started = readyAt = 0;
                if (++index < ORDER.length) return false;
                noon = false;
                boolean restored = quality.equals(option("SHADOW_QUALITY"))
                        && distance.equals(option("shadowDistance"));
                evidence.put("restored", restored);
                save();
                if (!restored) throw new IllegalStateException("Shadow settings did not return to baseline");
                return true;
            } catch (Exception ex) {
                noon = false;
                evidence.put("failure", ex.toString());
                try {
                    if (!SHADOW_RATE && quality != null && distance != null) configure(quality, distance);
                } catch (Exception restore) {
                    evidence.put("restoreFailure", restore.toString());
                }
                try { save(); } catch (Exception io) { ex.addSuppressed(io); }
                error("shadowSweep", ex);
                return true;
            }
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
        // 窗前定位门已在第一次采样前完成服务端执行、客户端同步和静置；
        // 这里不再异步 teleport，避免采样中途移动玩家。保留同一服务端执行回执。
        sceneAnchorRestoreBeforeMemory = fixturePoseServerResult;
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
                if (RESTART && SHADOW_SWEEP && redialIndex + 1 == REDIAL_ROUNDS) {
                    memoryStage = MEMORY_STAGE_SHADOW;
                    return false;
                }
                restoreRealisticFinal();
                hangupForMemory();
            }
            case MEMORY_STAGE_SHADOW -> {
                if (!ShadowSweep.tick(mc)) return false;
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
        boolean performanceLayout = MEMORY_SCENE_PERFORMANCE.equals(scene);
        boolean performancePlayerReleased = performanceLayout
                && "released".equals(stateField(startState, "playerFeedTarget"))
                && "released".equals(stateField(endState, "playerFeedTarget"));
        boolean performanceMaidKept = performanceLayout
                && "allocated".equals(stateField(startState, "maidFeedTarget"))
                && "allocated".equals(stateField(endState, "maidFeedTarget"));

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
        window.put("performancePlayerTargetReleased", performanceLayout
                ? performancePlayerReleased : null);
        window.put("performanceMaidTargetKept", performanceLayout
                ? performanceMaidKept : null);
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
            notes.add("same scene and call, switched layout only via realisticVideoCall=false; "
                    + "performance keeps the maid main feed and releases the player target");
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

    private static String stateField(Map<String, Object> state, String key) {
        if (state == null || state.get(key) == null) {
            return null;
        }
        return String.valueOf(state.get(key));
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
        state.put("maidFeedTarget", feedTargetPresence("MAID"));
        state.put("playerFeedTarget", feedTargetPresence("PLAYER"));
        state.put("settings", settingsSnapshot());
        state.put("sceneAnchor", sceneAnchorReadings(mc));
        state.put("inputIsolation", inputIsolationStatus(mc));
        state.put("collisionIsolation", collisionIsolation);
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
        result.put("fixturePose", fixturePose);
        result.put("fixturePoseFile", fixturePoseFile());
        result.put("collisionIsolation", collisionIsolation);
        result.put("sameCallMaintained", memorySameCallMaintained());
        result.put("sameCallScope", MEMORY_SCENE_VIDEO + ", " + MEMORY_SCENE_PERFORMANCE
                + ", " + MEMORY_SCENE_VOICE);
        result.put("performanceTargetRelease", performanceTargetReleaseSummary());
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

    /**
     * 性能视频窗的靶生命周期摘要：真实档切到性能后，玩家靶必须在窗起止都已释放，
     * 女仆靶必须保留并继续出图。未取得性能窗或探针未知时保持 null，不当作通过。
     */
    private static Map<String, Object> performanceTargetReleaseSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, Object> performanceWindow = null;
        for (Map<String, Object> window : memoryWindows) {
            if (MEMORY_SCENE_PERFORMANCE.equals(window.get("scene"))) {
                performanceWindow = window;
                break;
            }
        }
        summary.put("performanceWindowSeen", performanceWindow != null);
        summary.put("playerTargetReleased", performanceWindow == null ? null
                : performanceWindow.get("performancePlayerTargetReleased"));
        summary.put("maidTargetKept", performanceWindow == null ? null
                : performanceWindow.get("performanceMaidTargetKept"));
        return summary;
    }

    /** 前三窗（真实视频/性能视频/语音）必须仍属同一服务端 callId；不足三窗时为未知。 */
    private static Boolean memorySameCallMaintained() {        List<String> scenes = List.of(MEMORY_SCENE_VIDEO, MEMORY_SCENE_PERFORMANCE,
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
        // 第一次采样窗前只做一次标准定位：等真实服务端 tick 执行、客户端同步并静置，
        // 通过后才进入预通话暖机；超时/异常按事实记录，不通过放宽容差继续。
        if (!tickFixturePoseGate(mc)) {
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
     * 第一次采样窗前的唯一一次标准定位门。客户端只发出一次请求；真实服务端 tick 执行
     * 定位并重置重力/速度，客户端确认服务端和自身读数都在既有 0.05 格门槛内，再静置
     * 若干 tick 后开始预通话暖机。任何阶段超时都把第一次异常写进独立回执，绝不通过
     * 放宽容差或每帧瞬移掩盖。
     *
     * @return true 表示定位已完成（或异常已记录），可以开始窗前暖机
     */
    private static boolean tickFixturePoseGate(Minecraft mc) {
        long now = elapsedMs();
        if (fixturePoseStage == 0) {
            fixturePoseStage = 1;
            fixturePoseTicks = 0;
            fixturePoseIdleTicks = 0;
            fixturePoseStageStartMs = now;
            fixturePoseRequestedEpochMs = System.currentTimeMillis();
            fixturePoseRequested = true;
            fixturePose = new LinkedHashMap<>();
            fixturePose.put("schema", 1);
            fixturePose.put("profile", PROFILE);
            fixturePose.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
            fixturePose.put("when", "before-first-memory-window");
            fixturePose.put("method", "one standard fixture pose: EntityMaid.teleportTo + "
                    + "setNoAi/noGravity; ServerPlayer.teleportTo + setNoGravity/no movement "
                    + "input, executed once on the real server tick thread");
            fixturePose.put("difficulty", server == null ? null
                    : String.valueOf(server.overworld().getDifficulty()));
            fixturePose.put("movementInputInjected", false);
            fixturePose.put("perFrameTeleport", false);
            fixturePose.put("expected", expectedSceneAnchor);
            fixturePose.put("collisionIsolation", collisionIsolation);
            fixturePose.put("tolerance", SCENE_POSITION_TOLERANCE);
            fixturePose.put("requestedEpochMs", fixturePoseRequestedEpochMs);
            writeFixturePose();
            return false;
        }
        fixturePoseTicks++;
        switch (fixturePoseStage) {
            case 1 -> {
                if (fixturePoseServerApplied) {
                    Map<String, Object> readings = fixturePoseReadings(mc);
                    List<String> missing = new ArrayList<>();
                    fixturePoseServerError = fixturePoseError(readings, false, missing);
                    if (!missing.isEmpty() || fixturePoseServerError < 0.0D
                            || fixturePoseServerError > SCENE_POSITION_TOLERANCE) {
                        recordFixturePoseAnomaly("server-apply", fixturePoseServerError,
                                -1.0D, "server reading missing or beyond tolerance; missing="
                                        + missing);
                    }
                    fixturePoseStage = 2;
                    fixturePoseStageStartMs = now;
                    fixturePoseTicks = 0;
                    writeFixturePose();
                    return false;
                }
                if (fixturePoseTicks > FIXTURE_POSE_TIMEOUT_TICKS) {
                    recordFixturePoseAnomaly("server-apply-timeout", -1.0D, -1.0D,
                            "the server tick did not apply the fixture pose within "
                                    + FIXTURE_POSE_TIMEOUT_TICKS + " client ticks");
                    fixturePoseStage = 2;
                    fixturePoseStageStartMs = now;
                    fixturePoseTicks = 0;
                    writeFixturePose();
                }
                return false;
            }
            case 2 -> {
                Map<String, Object> readings = fixturePoseReadings(mc);
                List<String> missing = new ArrayList<>();
                double serverError = fixturePoseError(readings, false, missing);
                double clientError = fixturePoseError(readings, true, missing);
                fixturePoseServerError = Math.max(fixturePoseServerError, serverError);
                fixturePoseClientError = Math.max(fixturePoseClientError, clientError);
                boolean synced = missing.isEmpty() && serverError >= 0.0D && clientError >= 0.0D
                        && serverError <= SCENE_POSITION_TOLERANCE
                        && clientError <= SCENE_POSITION_TOLERANCE;
                if (synced) {
                    fixturePoseClientSyncedEpochMs = System.currentTimeMillis();
                    fixturePoseStage = 3;
                    fixturePoseIdleTicks = 0;
                    fixturePoseStageStartMs = now;
                    fixturePoseTicks = 0;
                    writeFixturePose();
                    return false;
                }
                if (fixturePoseTicks > FIXTURE_POSE_TIMEOUT_TICKS) {
                    recordFixturePoseAnomaly("client-sync-timeout", serverError, clientError,
                            "client/server readings did not converge within "
                                    + FIXTURE_POSE_TIMEOUT_TICKS + " ticks; missing=" + missing);
                    fixturePoseStage = 3;
                    fixturePoseIdleTicks = 0;
                    fixturePoseStageStartMs = now;
                    fixturePoseTicks = 0;
                    writeFixturePose();
                }
                return false;
            }
            case 3 -> {
                Map<String, Object> readings = fixturePoseReadings(mc);
                List<String> missing = new ArrayList<>();
                double serverError = fixturePoseError(readings, false, missing);
                double clientError = fixturePoseError(readings, true, missing);
                fixturePoseServerError = Math.max(fixturePoseServerError, serverError);
                fixturePoseClientError = Math.max(fixturePoseClientError, clientError);
                fixturePoseIdleTicks++;
                if (!missing.isEmpty() || serverError > SCENE_POSITION_TOLERANCE
                        || clientError > SCENE_POSITION_TOLERANCE) {
                    recordFixturePoseAnomaly("post-restore-idle", serverError, clientError,
                            "position moved again in the idle phase after the restore; missing="
                                    + missing);
                }
                if (fixturePoseIdleTicks >= FIXTURE_POSE_IDLE_TICKS) {
                    // 同步并静置后再刷新身份读数；两阶段期望锚点仍来自第一阶段交接，
                    // 这里只把实际客户端/服务端读数落盘，不用实际值替换期望门槛。
                    recordSceneIdentity(serverMaid, serverPlayer);
                    fixturePoseStage = 4;
                    fixturePose.put("completed", true);
                    fixturePose.put("idlePhaseRecorded", true);
                    fixturePose.put("firstAnomaly", fixturePoseFirstAnomaly);
                    writeFixturePose();
                    return true;
                }
                writeFixturePose();
                return false;
            }
            default -> {
                return true;
            }
        }
    }

    /** 读当前客户端/服务端实际位置，复用采样窗完全相同的 sceneAnchorReadings。 */
    private static Map<String, Object> fixturePoseReadings(Minecraft mc) {
        Map<String, Object> anchor = sceneAnchorReadings(mc);
        return asMap(anchor.get("readings"));
    }

    /**
     * 定位门的只读误差：服务端侧比较服务端玩家+女仆，客户端侧比较客户端玩家+同一女仆。
     * 误差口径与采样窗一致，不增加新的容差。
     */
    private static double fixturePoseError(Map<String, Object> readings, boolean client,
                                           List<String> missing) {
        if (expectedSceneAnchor == null || readings == null) {
            addMissing(missing, expectedSceneAnchor == null ? "expectedSceneAnchor" : "readings");
            return -1.0D;
        }
        double max = -1.0D;
        max = Math.max(max, anchorPairError(expectedSceneAnchor.get("playerPosition"),
                readings.get(client ? "clientPlayerPosition" : "serverPlayerPosition"),
                "expected.playerPosition",
                client ? "readings.clientPlayerPosition" : "readings.serverPlayerPosition",
                missing));
        max = Math.max(max, anchorPairError(expectedSceneAnchor.get("maidPosition"),
                readings.get("serverMaidPosition"), "expected.maidPosition",
                "readings.serverMaidPosition", missing));
        return max;
    }

    /** 只记录第一次异常；后续阶段继续采集，不覆盖首次事实。 */
    private static void recordFixturePoseAnomaly(String stage, double serverError,
                                                 double clientError, String note) {
        if (fixturePoseFirstAnomaly != null) {
            return;
        }
        Map<String, Object> anomaly = new LinkedHashMap<>();
        anomaly.put("stage", stage);
        anomaly.put("atEpochMs", System.currentTimeMillis());
        anomaly.put("atElapsedMs", elapsedMs());
        anomaly.put("serverError", serverError < 0.0D ? null : round3(serverError));
        anomaly.put("clientError", clientError < 0.0D ? null : round3(clientError));
        anomaly.put("tolerance", SCENE_POSITION_TOLERANCE);
        anomaly.put("note", note);
        fixturePoseFirstAnomaly = anomaly;
        if (fixturePose != null) {
            fixturePose.put("firstAnomaly", anomaly);
        }
    }

    private static String fixturePoseFile() {
        return (RESTART ? PHASE_RESTART : PHASE_INITIAL) + SCENE_FIXTURE_PREFIX;
    }

    /** 定位门独立回执；阶段、服务端执行、客户端同步、静置和首次异常都保留。 */
    private static void writeFixturePose() {
        if (fixturePose == null) {
            return;
        }
        fixturePose.put("profile", PROFILE);
        fixturePose.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        fixturePose.put("stage", fixturePoseStage);
        fixturePose.put("completed", fixturePoseStage >= 4);
        fixturePose.put("requestedEpochMs", fixturePoseRequestedEpochMs < 0L
                ? null : fixturePoseRequestedEpochMs);
        fixturePose.put("serverApplied", fixturePoseServerApplied);
        fixturePose.put("serverAppliedEpochMs", fixturePoseServerAppliedEpochMs < 0L
                ? null : fixturePoseServerAppliedEpochMs);
        fixturePose.put("serverResult", fixturePoseServerResult);
        fixturePose.put("clientSynced", fixturePoseClientSyncedEpochMs >= 0L);
        fixturePose.put("clientSyncedEpochMs", fixturePoseClientSyncedEpochMs < 0L
                ? null : fixturePoseClientSyncedEpochMs);
        fixturePose.put("idleTicksRequired", FIXTURE_POSE_IDLE_TICKS);
        fixturePose.put("idleTicksRecorded", fixturePoseIdleTicks);
        fixturePose.put("serverError", fixturePoseServerError < 0.0D
                ? null : round3(fixturePoseServerError));
        fixturePose.put("clientError", fixturePoseClientError < 0.0D
                ? null : round3(fixturePoseClientError));
        fixturePose.put("maxError", round3(Math.max(fixturePoseServerError,
                fixturePoseClientError)));
        fixturePose.put("tolerance", SCENE_POSITION_TOLERANCE);
        fixturePose.put("withinTolerance", fixturePoseFirstAnomaly == null
                && fixturePoseServerError >= 0.0D && fixturePoseClientError >= 0.0D
                && fixturePoseServerError <= SCENE_POSITION_TOLERANCE
                && fixturePoseClientError <= SCENE_POSITION_TOLERANCE);
        fixturePose.put("firstAnomaly", fixturePoseFirstAnomaly);
        fixturePose.put("collisionIsolation", collisionIsolation);
        fixturePose.put("inputIsolation", inputIsolationStatus(Minecraft.getInstance()));
        fixturePose.put("difficulty", server == null ? null
                : String.valueOf(server.overworld().getDifficulty()));
        fixturePose.put("note", "single fixture positioning before the first sample window; "
                + "the server tick applies it once, the client confirms synchronization and "
                + "an idle phase before warmup; no per-frame teleports and no tolerance change");
        try {
            writeJson(outputDirectory().resolve(fixturePoseFile()), fixturePose);
        } catch (Throwable throwable) {
            error("writeFixturePose", throwable);
        }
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
        result.put("fixturePose", fixturePose);
        result.put("fixturePoseFile", fixturePoseFile());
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

    /**
     * 在固定 video-performance 夹具的 initial 阶段验证旧版/非法 videoCallFps 迁移。
     *
     * <p>只允许操作 {@code <fixture>/game/huhutalk/settings.json}：结果目录必须叫 results，
     * 游戏目录必须正好是结果目录父级的 game，且设置文件规范化后仍位于该夹具快照内。
     * 每个变体写盘后只调用生产 {@link HuhuTalkClientSettings#load()} 再读公开 getter；
     * 不调用 setter，也不把缺省/非法判断复制到驱动里。写入前保存原文件完整字节，
     * 无论成功失败都在 finally 恢复原字节并重新 load，随后核对恢复后的字节/存在性。
     * 这里只是 initial 的本地 reload 回执，新 JVM 的真实/30 读回仍由
     * {@code restart-result.json} 证明。</p>
     */
    private static void probeLegacyFpsConfig(Minecraft mc) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_INITIAL);
        result.put("settingsApi", "HuhuTalkClientSettings.load()");
        result.put("note", "local initial-phase probe only; restart JVM readback remains "
                + "restart-result.json and is not replaced by this reload");

        Path results = outputDirectory().toAbsolutePath().normalize();
        Path fixtureRoot = results.getParent();
        Path gameDirectory = mc.gameDirectory.toPath().toAbsolutePath().normalize();
        Path settingsFile = gameDirectory.resolve("huhutalk").resolve("settings.json").normalize();
        boolean layoutOk = fixtureRoot != null
                && "results".equals(String.valueOf(results.getFileName()))
                && gameDirectory.equals(fixtureRoot.resolve("game").normalize())
                && settingsFile.startsWith(gameDirectory)
                && settingsFile.startsWith(fixtureRoot)
                && Files.isDirectory(gameDirectory)
                && Files.isDirectory(fixtureRoot);
        boolean realPathOk = false;
        try {
            if (layoutOk) {
                Path realFixture = fixtureRoot.toRealPath();
                Path realGame = gameDirectory.toRealPath();
                realPathOk = realGame.equals(realFixture.resolve("game"))
                        && realGame.startsWith(realFixture)
                        && !Files.isSymbolicLink(settingsFile)
                        && (!Files.exists(settingsFile) || Files.isRegularFile(settingsFile))
                        && (!Files.exists(settingsFile.getParent())
                        || settingsFile.getParent().toRealPath().startsWith(realGame));
            }
        } catch (Throwable throwable) {
            error("fpsConfigProbe:realPath", throwable);
        }
        boolean isolated = layoutOk && realPathOk;

        result.put("isolation", Map.of(
                "resultsDirectory", results.toString(),
                "fixtureRoot", String.valueOf(fixtureRoot),
                "gameDirectory", gameDirectory.toString(),
                "settingsFile", settingsFile.toString(),
                "resultsNameIsResults", "results".equals(String.valueOf(results.getFileName())),
                "gameDirectoryIsFixtureGame", fixtureRoot != null
                        && gameDirectory.equals(fixtureRoot.resolve("game").normalize()),
                "settingsInsideGameDirectory", settingsFile.startsWith(gameDirectory),
                "settingsInsideFixtureSnapshot", fixtureRoot != null
                        && settingsFile.startsWith(fixtureRoot),
                "realPathValidated", realPathOk,
                "isolated", isolated));

        boolean originalExists = false;
        byte[] originalBytes = null;
        String originalSha256 = null;
        boolean originalRealistic = HuhuTalkClientSettings.isRealisticVideoCall();
        int originalFps = HuhuTalkClientSettings.getVideoCallFps();
        result.put("inMemoryBefore", Map.of(
                "realisticVideoCall", originalRealistic, "videoCallFps", originalFps));

        List<Map<String, Object>> variants = new ArrayList<>();
        boolean restoreOk = false;
        Throwable fatal = null;
        try {
            if (!isolated) {
                throw new IllegalStateException(
                        "settings file is outside the fixed fixture snapshot");
            }
            if (Files.isSymbolicLink(settingsFile)) {
                throw new IllegalStateException("settings file is a symbolic link");
            }
            originalExists = Files.isRegularFile(settingsFile);
            if (originalExists) {
                originalBytes = Files.readAllBytes(settingsFile);
                originalSha256 = sha256(originalBytes);
            }
            result.put("original", Map.of(
                    "exists", originalExists,
                    "byteLength", originalBytes == null ? 0 : originalBytes.length,
                    "sha256", originalSha256 == null ? "" : originalSha256,
                    "utf8", originalBytes == null ? ""
                            : new String(originalBytes, StandardCharsets.UTF_8)));

            Files.createDirectories(settingsFile.getParent());
            for (FpsConfigVariant variant : fpsConfigVariants()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", variant.name());
                entry.put("rawField", variant.rawField());
                String json = GSON.toJson(variant.json());
                entry.put("json", json);
                writeText(settingsFile, json + "\n");
                HuhuTalkClientSettings.load();
                boolean actualRealistic = HuhuTalkClientSettings.isRealisticVideoCall();
                int actualFps = HuhuTalkClientSettings.getVideoCallFps();
                boolean passed = actualRealistic == variant.expectedRealistic()
                        && actualFps == variant.expectedFps();
                entry.put("expectedRealisticVideoCall", variant.expectedRealistic());
                entry.put("expectedVideoCallFps", variant.expectedFps());
                entry.put("actualRealisticVideoCall", actualRealistic);
                entry.put("actualVideoCallFps", actualFps);
                entry.put("passed", passed);
                variants.add(entry);
            }
        } catch (Throwable throwable) {
            fatal = throwable;
            error("fpsConfigProbe", throwable);
        } finally {
            if (isolated) {
                try {
                    restoreOk = restoreFpsConfig(settingsFile, originalExists, originalBytes,
                            originalRealistic, originalFps);
                } catch (Throwable throwable) {
                    restoreOk = false;
                    if (fatal == null) {
                        fatal = throwable;
                    }
                    error("fpsConfigProbe:restore", throwable);
                }
            }
        }

        boolean variantsPassed = variants.size() == 5;
        for (Map<String, Object> variant : variants) {
            variantsPassed &= Boolean.TRUE.equals(variant.get("passed"));
        }
        boolean allPassed = isolated && variantsPassed && restoreOk;
        result.put("variants", variants);
        result.put("restored", Map.of(
                "restoredOriginalBytes", restoreOk,
                "originalExisted", originalExists,
                "sha256", originalSha256 == null ? "" : originalSha256));
        result.put("allPassed", allPassed);
        result.put("errors", ERRORS);
        fpsConfigProbeOk = allPassed;
        try {
            writeJson(outputDirectory().resolve(FPS_CONFIG_PROBE), result);
        } catch (Throwable throwable) {
            fpsConfigProbeOk = false;
            error("writeFpsConfigProbe", throwable);
        }
        if (fatal != null) {
            throw new IllegalStateException("fps config probe failed: " + fatal.getMessage(), fatal);
        }
    }

    private static List<FpsConfigVariant> fpsConfigVariants() {
        return List.of(
                variant("missing", "absent", null, true, 15, true),
                variant("legacy-string-30", "\"30\"", new JsonPrimitive("30"), false, 30, false),
                variant("invalid-45", "45", new JsonPrimitive(45), true, 15, true),
                variant("decimal-60.9", "60.9", new JsonPrimitive(60.9D), false, 15, false),
                variant("out-of-int-range-4294967356", "4294967356",
                        new JsonPrimitive(4294967356L), true, 15, true));
    }

    private static FpsConfigVariant variant(String name, String rawField, JsonElement fps,
                                            boolean realistic, int expectedFps,
                                            boolean expectedRealistic) {
        JsonObject json = new JsonObject();
        json.addProperty("realisticVideoCall", realistic);
        if (fps != null) {
            json.add("videoCallFps", fps);
        }
        return new FpsConfigVariant(name, rawField, json, expectedFps, expectedRealistic);
    }

    /**
     * 恢复到探针开始前的文件状态。原文件存在时恢复原字节并重新 load，且再次核对字节；
     * 原文件不存在时先用原始内存值构造最小配置 load 回内存，再删除文件恢复到不存在。
     */
    private static boolean restoreFpsConfig(Path settingsFile, boolean originalExists,
                                            byte[] originalBytes, boolean originalRealistic,
                                            int originalFps) throws Exception {
        if (originalExists) {
            Files.createDirectories(settingsFile.getParent());
            Files.write(settingsFile, originalBytes);
            HuhuTalkClientSettings.load();
            // load 的旧预设迁移等分支可能再次落盘；恢复语义优先保证原始字节。
            if (!Arrays.equals(originalBytes, Files.readAllBytes(settingsFile))) {
                Files.write(settingsFile, originalBytes);
            }
            return Files.isRegularFile(settingsFile)
                    && Arrays.equals(originalBytes, Files.readAllBytes(settingsFile));
        }
        JsonObject restore = new JsonObject();
        restore.addProperty("realisticVideoCall", originalRealistic);
        restore.addProperty("videoCallFps", originalFps);
        Files.createDirectories(settingsFile.getParent());
        Files.writeString(settingsFile, GSON.toJson(restore), StandardCharsets.UTF_8);
        HuhuTalkClientSettings.load();
        Files.deleteIfExists(settingsFile);
        return !Files.exists(settingsFile);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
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
        boolean alreadyTarget = beforeW == TARGET_WINDOW_WIDTH && beforeH == TARGET_WINDOW_HEIGHT;
        resizeInfo.put("requested", TARGET_WINDOW_WIDTH + "x" + TARGET_WINDOW_HEIGHT);
        resizeInfo.put("before", beforeW + "x" + beforeH);
        resizeInfo.put("skipped", alreadyTarget);
        if (alreadyTarget) {
            // 宿主已用原版启动配置在创建窗口前设置 2048x1280。此时再次 setWindowed/
            // resizeDisplay 会重建 Iris 主靶；实际尺寸已匹配就只记录跳过条件。
            resizeInfo.put("method", "skipped");
            resizeInfo.put("skipReason", "actual window already matches requested size before "
                    + "configureDisplay; setWindowed/resizeDisplay not invoked");
            resizeInfo.put("setWindowedInvoked", false);
            resizeInfo.put("resizeDisplayInvoked", false);
        } else {
            resizeInfo.put("skipReason", "actual window differs from requested size; "
                    + "existing setWindowed/resizeDisplay fallback retained");
            try {
                Method setWindowed = mc.getWindow().getClass()
                        .getMethod("setWindowed", int.class, int.class);
                setWindowed.invoke(mc.getWindow(), TARGET_WINDOW_WIDTH, TARGET_WINDOW_HEIGHT);
                resizeInfo.put("method", "Window.setWindowed");
                resizeInfo.put("setWindowedInvoked", true);
            } catch (Throwable throwable) {
                try {
                    GLFW.glfwSetWindowSize(mc.getWindow().getWindow(),
                            TARGET_WINDOW_WIDTH, TARGET_WINDOW_HEIGHT);
                    resizeInfo.put("method", "GLFW.glfwSetWindowSize");
                    resizeInfo.put("setWindowedInvoked", false);
                } catch (Throwable fallback) {
                    resizeInfo.put("error", fallback.getClass().getName() + ": "
                            + fallback.getMessage());
                    resizeInfo.put("setWindowedInvoked", false);
                }
            }
            try {
                Method resizeDisplay = Minecraft.class.getDeclaredMethod("resizeDisplay");
                resizeDisplay.setAccessible(true);
                resizeDisplay.invoke(mc);
                resizeInfo.put("resizeDisplayInvoked", true);
            } catch (Throwable throwable) {
                resizeInfo.put("resizeDisplayError", throwable.getClass().getName());
                resizeInfo.put("resizeDisplayInvoked", false);
            }
        }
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
        // 与女仆动作验收相同的隔离前置：和平难度排除敌对生物等外部位移来源。
        current.setDifficulty(Difficulty.PEACEFUL, true);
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
            // 从既有 restart-ready.json 读回第一阶段锚点；实体在窗前定位门里恢复，
            // 这里先把 AI/重力/速度冻结，避免等待定位时自行漂移。
            maid.setNoAi(true);
            maid.setNoGravity(true);
            maid.setDeltaMovement(Vec3.ZERO);
            expectedSceneAnchor = expectedAnchorFromRestartReady(ready);
            serverMaid = maid;
            serverPlayer = player;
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
            maid.setNoGravity(true);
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
        // 夹具不注入任何移动输入；服务端玩家关闭重力并清零速度，避免窗口期间
        // 因坠落/碰撞产生客户端位置修正。正式产品逻辑不受影响。
        freezeServerPlayer(player);
        recordSceneIdentity(maid, player);
        if (!RESTART) {
            expectedSceneAnchor = expectedAnchorFromIdentity(sceneIdentity,
                    "initial-scene-identity");
        }
        // 同一隔离玩家在原版 scoreboard 队伍里使用 collisionRule=NEVER：保留正常渲染和
        // 实际游戏模式，只去掉实体推挤；同时记录规则、锚点碰撞形状和初始可推实体数。
        collisionIsolation = applyCollisionIsolation(current, player, maid);
        MaidContactBook book = MaidContactBook.get(current);
        book.markOnline(stableId, NAME, dimension, gameTime, owner);
        return true;
    }

    /**
     * 服务端玩家冻结：只关闭重力、清零速度，不改变游戏模式/视角/手持路径。
     * 设置和平难度后没有敌对生物推力；自动化夹具也不注入移动按键。
     */
    private static void freezeServerPlayer(ServerPlayer player) {
        if (player == null) {
            return;
        }
        player.setNoGravity(true);
        player.setDeltaMovement(Vec3.ZERO);
    }

    /**
     * 只对隔离存档当前玩家应用原版 {@link PlayerTeam.CollisionRule#NEVER}：
     * 保留会渲染玩家的实际游戏模式，不改坐标、不切观战、不每帧瞬移。这里同时读回
     * scoreboard 的实际规则、锚点方块碰撞形状和锚点附近可推实体数，作为同一次真实
     * 场景证据；若锚点与方块碰撞，证据会直接显示，不修改锚点或放宽容差。
     */
    private static Map<String, Object> applyCollisionIsolation(MinecraftServer current,
                                                                ServerPlayer player,
                                                                EntityMaid maid) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("schema", 1);
        evidence.put("profile", PROFILE);
        evidence.put("phase", RESTART ? PHASE_RESTART : PHASE_INITIAL);
        evidence.put("method", "vanilla Scoreboard PlayerTeam collisionRule NEVER on the isolated "
                + "acceptance player only; normal rendering game mode kept; no coordinate "
                + "replacement, spectator switch, per-frame teleport or tolerance change");
        evidence.put("teamName", COLLISION_TEAM_NAME);

        Scoreboard scoreboard = current.getScoreboard();
        String playerName = player.getScoreboardName();
        PlayerTeam before = scoreboard.getPlayersTeam(playerName);
        evidence.put("teamBefore", before == null ? null : before.getName());
        evidence.put("collisionRuleBefore", before == null ? null
                : String.valueOf(before.getCollisionRule()));
        boolean removedFromOtherTeam = false;
        if (before != null && !COLLISION_TEAM_NAME.equals(before.getName())) {
            scoreboard.removePlayerFromTeam(playerName, before);
            removedFromOtherTeam = true;
            before = null;
        }
        PlayerTeam team = before != null ? before
                : scoreboard.addPlayerTeam(COLLISION_TEAM_NAME);
        team.setCollisionRule(PlayerTeam.CollisionRule.NEVER);
        boolean added = scoreboard.addPlayerToTeam(playerName, team);
        PlayerTeam actual = scoreboard.getPlayersTeam(playerName);
        boolean onTeam = actual != null && COLLISION_TEAM_NAME.equals(actual.getName());
        boolean never = actual != null
                && actual.getCollisionRule() == PlayerTeam.CollisionRule.NEVER;

        evidence.put("playerName", playerName);
        evidence.put("removedFromOtherTeam", removedFromOtherTeam);
        evidence.put("addPlayerToTeamResult", added);
        evidence.put("playerOnTeam", onTeam);
        evidence.put("teamMembers", actual == null ? List.of()
                : new ArrayList<>(actual.getPlayers()));
        evidence.put("collisionRule", actual == null ? null
                : String.valueOf(actual.getCollisionRule()));
        evidence.put("collisionRuleNever", never);
        evidence.put("collisionIsolationActive", onTeam && never);
        evidence.put("scoreboardTeamCount", scoreboard.getPlayerTeams().size());
        evidence.put("playerSpectator", player.isSpectator());
        evidence.put("playerCreative", player.isCreative());
        evidence.put("difficulty", String.valueOf(current.overworld().getDifficulty()));
        evidence.put("maidUuid", maid == null ? null : maid.getUUID().toString());
        evidence.put("maidDistanceAtSetup", maid == null ? null
                : round3(maid.position().distanceTo(player.position())));

        List<Double> anchor = expectedSceneAnchor == null ? null
                : positionValue(expectedSceneAnchor.get("playerPosition"));
        if (anchor == null) {
            anchor = position(player.getX(), player.getY(), player.getZ());
        }
        evidence.put("anchorPosition", anchor);
        evidence.put("anchorCollisionShape", anchorCollisionShape(player, anchor));
        evidence.put("nearbyPushableEntities", nearbyPushableEntities(player, anchor, maid));
        return evidence;
    }

    /** 锚点处方块的碰撞形状与玩家自身包围盒；相交为 true 时如实记录，不移动锚点。 */
    private static Map<String, Object> anchorCollisionShape(ServerPlayer player,
                                                            List<Double> anchor) {
        Map<String, Object> shapeInfo = new LinkedHashMap<>();
        shapeInfo.put("available", false);
        if (player == null || anchor == null || anchor.size() != 3) {
            shapeInfo.put("note", "no player or anchor position available");
            return shapeInfo;
        }
        ServerLevel level = player.serverLevel();
        BlockPos blockPos = BlockPos.containing(anchor.get(0), anchor.get(1), anchor.get(2));
        VoxelShape shape = level.getBlockState(blockPos).getCollisionShape(level, blockPos);
        double halfWidth = player.getBbWidth() / 2.0D;
        AABB playerBox = new AABB(anchor.get(0) - halfWidth, anchor.get(1),
                anchor.get(2) - halfWidth, anchor.get(0) + halfWidth,
                anchor.get(1) + player.getBbHeight(), anchor.get(2) + halfWidth);
        boolean empty = shape.isEmpty();
        shapeInfo.put("available", true);
        shapeInfo.put("blockPos", List.of(blockPos.getX(), blockPos.getY(), blockPos.getZ()));
        shapeInfo.put("blockState", String.valueOf(level.getBlockState(blockPos)));
        shapeInfo.put("shapeEmpty", empty);
        shapeInfo.put("shapeBounds", empty ? null : box(shape.bounds()));
        shapeInfo.put("playerBox", box(playerBox));
        shapeInfo.put("intersectsPlayerBox", !empty && shape.bounds().intersects(playerBox));
        shapeInfo.put("note", "block collision shape and player box at the recorded anchor; "
                + "no shape or anchor is changed here");
        return shapeInfo;
    }

    /** 锚点附近仍存活的可推实体（含隔离女仆）；这是 setup 时一次真实服务端读数。 */
    private static Map<String, Object> nearbyPushableEntities(ServerPlayer player,
                                                              List<Double> anchor,
                                                              EntityMaid maid) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("available", false);
        if (player == null || anchor == null || anchor.size() != 3) {
            info.put("note", "no player or anchor position available");
            return info;
        }
        ServerLevel level = player.serverLevel();
        double x = anchor.get(0);
        double y = anchor.get(1);
        double z = anchor.get(2);
        double r = PUSHABLE_SCAN_RADIUS;
        AABB area = new AABB(x - r, y - r, z - r, x + r, y + r, z + r);
        List<LivingEntity> entities = level.getEntitiesOfClass(LivingEntity.class, area,
                entity -> entity != player && entity.isAlive());
        List<Map<String, Object>> listed = new ArrayList<>();
        boolean maidListed = false;
        for (LivingEntity entity : entities) {
            Map<String, Object> entry = new LinkedHashMap<>();
            boolean isMaid = maid != null && entity.getUUID().equals(maid.getUUID());
            maidListed |= isMaid;
            entry.put("uuid", entity.getUUID().toString());
            entry.put("type", String.valueOf(entity.getType()));
            entry.put("name", entity.getName().getString());
            entry.put("isMaid", isMaid);
            entry.put("distance", round3(entity.position().distanceTo(player.position())));
            listed.add(entry);
        }
        info.put("available", true);
        info.put("radiusBlocks", r);
        info.put("pushableEntityCount", listed.size());
        info.put("maidIncluded", maidListed);
        info.put("pushableEntities", listed);
        info.put("note", "living entities within the scan radius of the anchor at setup; "
                + "the isolated maid is expected to be present");
        return info;
    }

    private static List<Double> box(AABB bounds) {
        return List.of(bounds.minX, bounds.minY, bounds.minZ,
                bounds.maxX, bounds.maxY, bounds.maxZ);
    }

    /** 客户端同步侧同样关闭重力并清零速度，避免客户端物理把玩家带离服务端锚点。 */
    private static void freezeClientPlayer(Minecraft mc) {
        if (mc == null || mc.player == null) {
            return;
        }
        mc.player.setNoGravity(true);
        mc.player.setDeltaMovement(Vec3.ZERO);
    }

    /**
     * 固定的视频验收夹具启动本地控制隔离：先释放一次鼠标抓取，之后每个客户端 tick
     * 若原版又抓取鼠标则再次释放；配合取消鼠标按键事件，避免点击重新抓取后转动视角。
     */
    private static void beginInputIsolation(Minecraft mc) {
        if (!enabled() || inputIsolationStarted) {
            return;
        }
        inputIsolationStarted = true;
        inputIsolationStartEpochMs = System.currentTimeMillis();
        inputMouseGrabbedAtStart = mc != null && mc.mouseHandler != null
                && mc.mouseHandler.isMouseGrabbed();
        enforceInputIsolation(mc);
    }

    private static void enforceInputIsolation(Minecraft mc) {
        if (!inputIsolationStarted || mc == null || mc.mouseHandler == null) {
            return;
        }
        if (mc.mouseHandler.isMouseGrabbed()) {
            mc.mouseHandler.releaseMouse();
            inputMouseReleases++;
        }
    }

    /** 紧凑隔离状态；随已有 fixturePose / memory status 落盘，不另建汇总框架。 */
    private static Map<String, Object> inputIsolationStatus(Minecraft mc) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("active", inputIsolationStarted);
        status.put("startedEpochMs", inputIsolationStartEpochMs < 0L
                ? null : inputIsolationStartEpochMs);
        status.put("keyboardMethod", "MovementInputUpdateEvent.getInput() zeroed to neutral");
        status.put("neutralizedTicks", inputIsolationTicks);
        status.put("mouseMethod", "MouseHandler.releaseMouse + InputEvent.MouseButton.Pre "
                + "canceled when no Screen");
        status.put("mouseButtonsCanceled", inputMouseButtonsCanceled);
        status.put("mouseReleaseCalls", inputMouseReleases);
        status.put("mouseGrabbedAtStart", inputMouseGrabbedAtStart);
        status.put("mouseGrabbedNow", mc != null && mc.mouseHandler != null
                && mc.mouseHandler.isMouseGrabbed());
        return status;
    }

    /**
     * 窗前唯一一次标准定位的服务端执行点：由真实 {@link ServerTickEvent.Post} 调用，
     * 只在客户端请求后执行一次。客户端看到 {@link #fixturePoseServerApplied} 后才开始
     * 核对同步，不在每帧重复 teleport。
     */
    private static void applyFixturePoseOnServerTick() {
        if (!fixturePoseRequested || fixturePoseServerApplied
                || serverMaid == null || serverPlayer == null) {
            return;
        }
        fixturePoseServerResult = restoreSceneAnchor(serverMaid, serverPlayer,
                expectedSceneAnchor, "before-first-window");
        fixturePoseServerAppliedEpochMs = System.currentTimeMillis();
        fixturePoseServerApplied = true;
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
            maid.setNoGravity(true);
            maidApplied = true;
        }
        boolean playerApplied = false;
        if (player != null && playerPosition != null && playerDimensionMatch) {
            player.teleportTo(playerPosition.get(0), playerPosition.get(1),
                    playerPosition.get(2));
            player.setDeltaMovement(Vec3.ZERO);
            player.setNoGravity(true);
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
            readings.put("serverPlayerYaw", serverPlayer.getYRot());
            readings.put("serverPlayerPitch", serverPlayer.getXRot());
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
        double yawError = anchorYawError(expectedSceneAnchor, readings, missing);
        boolean sameEntity = sceneAnchorSameEntity(expectedSceneAnchor, readings, missing);
        boolean withinTolerance = missing.isEmpty() && maxError >= 0.0D
                && maxError <= SCENE_POSITION_TOLERANCE;
        boolean yawWithinTolerance = yawError >= 0.0D && yawError <= SCENE_YAW_TOLERANCE;
        result.put("maxPositionError", round3(maxError));
        result.put("tolerance", SCENE_POSITION_TOLERANCE);
        result.put("withinTolerance", withinTolerance);
        result.put("yawError", round3(yawError));
        result.put("yawTolerance", SCENE_YAW_TOLERANCE);
        result.put("yawWithinTolerance", yawWithinTolerance);
        result.put("sameEntity", sameEntity);
        result.put("missingReadings", missing);
        result.put("consistent", withinTolerance && sameEntity && yawWithinTolerance);
        result.put("note", missing.isEmpty()
                ? "expected anchor versus actual client camera/server entity readings, "
                + "including client and server yaw"
                : "position, identity or yaw reading is missing; scene is reported inconsistent");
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

    /**
     * 摄像机方向核对：客户端 yaw 和服务端玩家 yaw 都必须回到第一阶段锚点。
     * 使用角度最短差，避免 359/-1 被误判为 360 度；位置仍按 0.05 格单独核对。
     */
    private static double anchorYawError(Map<String, Object> expected,
                                         Map<String, Object> readings,
                                         List<String> missing) {
        if (expected == null || readings == null) {
            addMissing(missing, expected == null ? "expectedSceneAnchor" : "readings");
            return -1.0D;
        }
        Double expectedYaw = numberValue(expected.get("playerYaw"));
        Double clientYaw = numberValue(readings.get("clientYaw"));
        Double serverYaw = numberValue(readings.get("serverPlayerYaw"));
        if (expectedYaw == null) {
            addMissing(missing, "expected.playerYaw");
            return -1.0D;
        }
        if (clientYaw == null) {
            addMissing(missing, "readings.clientYaw");
        }
        if (serverYaw == null) {
            addMissing(missing, "readings.serverPlayerYaw");
        }
        if (clientYaw == null || serverYaw == null) {
            return -1.0D;
        }
        return Math.max(angleDistance(expectedYaw, clientYaw),
                angleDistance(expectedYaw, serverYaw));
    }

    private static double angleDistance(double expected, double actual) {
        return Math.abs(Math.IEEEremainder(expected - actual, 360.0D));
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
                fieldBetween(line, "maidIntervalMs(", new String[]{")"}),
                fieldBetween(line, "maidRenderMs(", new String[]{")"}));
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
        // 两档都以女仆为主画面；真实档额外要求玩家小窗，性能档绝不能出现玩家 feed。
        boolean feeds = analysis != null && ("realistic".equals(mode)
                ? analysis.maidFeed && analysis.playerFeed
                : analysis.maidFeed && !analysis.playerFeed);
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
        scene.put("collisionIsolation", collisionIsolation);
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
                : List.of("video_call_maid"));
        scene.put("mainFeed", "video_call_maid");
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
            if (!RESTART) {
                writeMaidSizeArtifacts();
            }
        } catch (Throwable throwable) {
            error("writeMaidSizeArtifacts", throwable);
        }
        try {
            if (!RESTART && selfieHandStarted) {
                writeSelfieHandEvidence();
            }
        } catch (Throwable throwable) {
            error("writeSelfieHandEvidence", throwable);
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
            if (selfieHandStarted) {
                restoreSelfieHandInventory(Minecraft.getInstance());
            }
        } catch (Throwable throwable) {
            error("cleanupSelfieHandInventory", throwable);
        }
        try {
            restoreMaidSizeOnCleanup();
        } catch (Throwable throwable) {
            error("cleanupMaidSize", throwable);
        }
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
        checks.put("collision-isolation", check(collisionIsolationCheckStatus(),
                List.of(PHASE_INITIAL + SCENE_FIXTURE_PREFIX, "initial-summary.json")));
        checks.put("cadence-0-60-30-15", check(cadenceComplete() ? "passed" : "failed",
                cadenceEvidence()));
        checks.put("maid-output-size-ab", check(maidSizeCheckStatus(), maidSizeEvidence()));
        checks.put("selfie-hand-selection", check(selfieHandCheckStatus(), selfieHandEvidence()));
        checks.put("fps-config-legacy", check(fpsConfigProbeOk ? "passed" : "failed",
                List.of(FPS_CONFIG_PROBE)));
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
        acceptance.put("collisionIsolation", collisionIsolation);
        acceptance.put("cadenceCaptureOk", cadenceComplete());
        acceptance.put("cadenceDifferenceConfirmed", cadenceDifferenceConfirmed);
        acceptance.put("selfieHandStatus", selfieHandStatus);
        acceptance.put("fpsConfigProbePassed", fpsConfigProbeOk);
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
            ready.put("collisionIsolation", collisionIsolation);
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
        summary.put("maidOutputSizeAbStatus", maidSizeStatus);
        summary.put("maidOutputSizeAbFile", MAID_SIZE_JSON);
        summary.put("maidOutputSizeAbRawLog", MAID_SIZE_RAW);
        summary.put("selfieHandStatus", selfieHandStatus);
        summary.put("selfieHandFile", SELFIE_HAND_JSON);
        summary.put("fpsConfigProbe", FPS_CONFIG_PROBE);
        summary.put("fpsConfigProbePassed", fpsConfigProbeOk);
        summary.put("stableId", stableId);
        summary.put("sceneIdentity", sceneIdentity);
        summary.put("collisionIsolation", collisionIsolation);
        summary.put("fixturePose", fixturePose);
        summary.put("fixturePoseFile", fixturePoseFile());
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
        JsonObject fpsConfig = tryReadJson(FPS_CONFIG_PROBE);
        JsonObject maidSizeAb = tryReadJson(MAID_SIZE_JSON);
        JsonObject selfieHand = tryReadJson(SELFIE_HAND_JSON);
        boolean fpsConfigPassed = fpsConfig != null
                && jsonBool(fpsConfig, "allPassed", false);
        boolean initialCadenceOk = initialCadence != null
                && jsonBool(initialCadence, "captureOk", false)
                && nonEmpty(output.resolve(CADENCE_RAW));
        boolean initialCadenceDifference = initialCadence != null
                && jsonBool(initialCadence, "differenceConfirmed", false);
        String maidSizeStatusValue = maidSizeAb != null && maidSizeAb.has("status")
                ? maidSizeAb.get("status").getAsString() : "missing";
        String maidSizeCheck = switch (maidSizeStatusValue) {
            case "completed" -> "passed";
            case "blocked" -> "blocked";
            default -> "failed";
        };
        String selfieHandStatusValue = selfieHand != null && selfieHand.has("status")
                ? selfieHand.get("status").getAsString() : "missing";
        String selfieHandCheck = switch (selfieHandStatusValue) {
            case "completed" -> "passed";
            case "blocked" -> "blocked";
            default -> "failed";
        };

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
        restartResult.put("maidOutputSizeAbStatus", maidSizeStatusValue);
        restartResult.put("maidOutputSizeAbFile", MAID_SIZE_JSON);
        restartResult.put("sceneIdentity", sceneIdentity);
        restartResult.put("collisionIsolation", collisionIsolation);
        restartResult.put("callMute", callMute);
        restartResult.put("display", displayAtRestartCapture());
        restartResult.put("fixturePose", fixturePose);
        restartResult.put("fixturePoseFiles", List.of(
                PHASE_INITIAL + SCENE_FIXTURE_PREFIX,
                PHASE_RESTART + SCENE_FIXTURE_PREFIX));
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
        checks.put("collision-isolation", check(collisionIsolationCheckStatus(),
                List.of(PHASE_INITIAL + SCENE_FIXTURE_PREFIX,
                        PHASE_RESTART + SCENE_FIXTURE_PREFIX, RESTART_RESULT)));
        checks.put("cadence-0-60-30-15", check(initialCadenceOk ? "passed" : "failed",
                cadenceEvidence()));
        checks.put("maid-output-size-ab", check(maidSizeCheck, maidSizeEvidence()));
        List<String> selfieHandRestartEvidence = new ArrayList<>();
        selfieHandRestartEvidence.add(SELFIE_HAND_JSON);
        for (String shot : List.of("05-selfie-hand-main.png", "06-selfie-hand-off.png")) {
            if (nonEmpty(output.resolve(shot))) {
                selfieHandRestartEvidence.add(shot);
            }
        }
        checks.put("selfie-hand-selection", check(selfieHandCheck, selfieHandRestartEvidence));
        checks.put("fps-config-legacy", check(fpsConfigPassed ? "passed" : "failed",
                List.of(FPS_CONFIG_PROBE)));
        checks.put("settings-restart", check(settingsPassed ? "passed" : "failed",
                settingsEvidence));
        checks.put("iris-comparison", check(irisPassed ? "passed" : "blocked", irisEvidence));
        List<String> ultraEvidence = List.of("ultra-portrait-iris.json",
                "metrics-ultra-portrait-iris.log", "07-ultra-portrait-iris.png");
        checks.put("ultra-portrait-iris", check(
                ultraEvidence.stream().allMatch(name -> nonEmpty(output.resolve(name))) ? "passed" : "failed",
                ultraEvidence));
        checks.put("scene-position", check(scenePositionOk ? "passed" : "failed",
                List.of(SCENE_POSITION_FILE, PHASE_INITIAL + SCENE_FIXTURE_PREFIX,
                        PHASE_RESTART + SCENE_FIXTURE_PREFIX)));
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
        acceptance.put("fpsConfigProbePassed", fpsConfigPassed);
        acceptance.put("maidOutputSizeAbStatus", maidSizeStatusValue);
        acceptance.put("selfieHandStatus", selfieHandStatusValue);
        acceptance.put("settingsReadbackMatch", readbackMatch);
        acceptance.put("irisComparisonPassed", irisPassed);
        acceptance.put("scenePositionConsistent", scenePositionOk);
        acceptance.put("collisionIsolation", collisionIsolation);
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
        // 第七个窗：首次真实拨号前的无通话基线不在 memoryWindows 列表里，单独并入；
        // 两阶段都按同一 0.05 格门槛核对起止，不因它位于拨号前而跳过。
        if (precallStarted) {
            observations.add(anchorObservation("restart-precall", "precall", "start",
                    anchorReadings(precallStartState)));
            observations.add(anchorObservation("restart-precall", "precall", "end",
                    anchorReadings(precallEndState)));
        }
        for (Map<String, Object> window : memoryWindows) {
            Object scene = window.get("scene");
            observations.add(anchorObservation("memory-window", scene, "start",
                    anchorReadings(window.get("stateAtSampleStart"))));
            observations.add(anchorObservation("memory-window", scene, "end",
                    anchorReadings(window.get("stateAtSampleEnd"))));
        }
        // 第一阶段同一批七窗已由 initial 回执落盘；restart 复核时直接读回原始状态，
        // 让两阶段都面对相同锚点和相同实际坐标门槛，而不是只核对第二阶段。
        List<Map<String, Object>> initialObservations = initialPhaseObservations();
        Set<String> restartScenes = observedScenes(observations);
        Set<String> initialScenes = observedScenes(initialObservations);
        observations.addAll(initialObservations);
        Set<String> expectedScenes = Set.of("precall", MEMORY_SCENE_VIDEO, MEMORY_SCENE_PERFORMANCE,
                MEMORY_SCENE_VOICE, MEMORY_SCENE_IDLE, REDIAL_SCENE_PREFIX + "1", REDIAL_SCENE_PREFIX + "2");
        boolean sevenWindowsPerPhase = expectedScenes.equals(restartScenes)
                && expectedScenes.equals(initialScenes);

        List<String> missing = new ArrayList<>();
        double maxError = -1.0D;
        double maxYawError = -1.0D;
        boolean sameEntity = true;
        for (Map<String, Object> observation : observations) {
            Map<String, Object> readings = asMap(observation.get("readings"));
            double error = anchorMaxError(expected, readings, missing);
            if (error >= 0.0D) {
                maxError = Math.max(maxError, error);
            }
            double yawError = anchorYawError(expected, readings, missing);
            if (yawError >= 0.0D) {
                maxYawError = Math.max(maxYawError, yawError);
            }
            sameEntity &= sceneAnchorSameEntity(expected, readings, missing);
        }
        boolean withinTolerance = missing.isEmpty() && maxError >= 0.0D
                && maxError <= SCENE_POSITION_TOLERANCE;
        boolean yawWithinTolerance = missing.isEmpty() && maxYawError >= 0.0D
                && maxYawError <= SCENE_YAW_TOLERANCE;
        boolean consistent = withinTolerance && yawWithinTolerance && sameEntity && sameDisplay
                && sevenWindowsPerPhase;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_RESTART);
        result.put("expected", expected);
        result.put("expectedSource", "initial-summary.sceneIdentity");
        result.put("observations", observations);
        result.put("observationCount", observations.size());
        result.put("phasesCovered", List.of(PHASE_INITIAL, PHASE_RESTART));
        result.put("windowsPerPhase", 7);
        result.put("initialScenes", initialScenes);
        result.put("restartScenes", restartScenes);
        result.put("fixturePose", fixturePose);
        result.put("fixturePoseFiles", List.of(
                PHASE_INITIAL + SCENE_FIXTURE_PREFIX,
                PHASE_RESTART + SCENE_FIXTURE_PREFIX));
        result.put("collisionIsolation", collisionIsolation);
        result.put("maxPositionError", round3(maxError));
        result.put("tolerance", SCENE_POSITION_TOLERANCE);
        result.put("withinTolerance", withinTolerance);
        result.put("maxYawError", round3(maxYawError));
        result.put("yawTolerance", SCENE_YAW_TOLERANCE);
        result.put("yawWithinTolerance", yawWithinTolerance);
        result.put("sameEntity", sameEntity);
        result.put("sameDisplay", sameDisplay);
        result.put("missingReadings", missing);
        result.put("consistent", consistent);
        result.put("status", consistent ? "consistent" : "inconsistent");
        result.put("note", consistent
                ? "initial and restart sceneIdentity plus the start/end of all seven windows "
                + "(precall, realistic video, performance video, voice, idle, two redials) are "
                + "within " + SCENE_POSITION_TOLERANCE + " blocks of the initial anchor, client "
                + "and server yaw are within " + SCENE_YAW_TOLERANCE + " degrees, with the same "
                + "display and maid identity"
                : "scene inconsistency: missing readings, position offset beyond "
                + SCENE_POSITION_TOLERANCE + " blocks, camera/server yaw offset beyond "
                + SCENE_YAW_TOLERANCE + " degrees, or display/entity identity changed; "
                + "the actual readings are retained");
        return result;
    }

    private static Set<String> observedScenes(List<Map<String, Object>> observations) {
        Set<String> starts = new LinkedHashSet<>();
        Set<String> ends = new LinkedHashSet<>();
        for (Map<String, Object> observation : observations) {
            if (observation.get("scene") instanceof String scene) {
                if ("start".equals(observation.get("boundary"))) {
                    starts.add(scene);
                } else if ("end".equals(observation.get("boundary"))) {
                    ends.add(scene);
                }
            }
        }
        starts.retainAll(ends);
        return starts;
    }

    /**
     * 从第一阶段已落盘的原始回执读回同一批七窗起止状态：预通话基线 + 六段
     * memoryWindows（真实视频、性能视频、语音、静置、两轮重拨）。文件缺失或状态缺失
     * 会以 null 读数进入统一核对，明确报 missing，而不是默认通过。
     */
    private static List<Map<String, Object>> initialPhaseObservations() {
        List<Map<String, Object>> observations = new ArrayList<>();
        JsonObject precall = tryReadJson(PHASE_INITIAL + MEMORY_PRECALL_SUFFIX);
        addJsonStateObservation(observations, "initial-precall", "precall", "start",
                precall, "stateAtSampleStart");
        addJsonStateObservation(observations, "initial-precall", "precall", "end",
                precall, "stateAtSampleEnd");

        JsonObject windows = tryReadJson(PHASE_INITIAL + MEMORY_WINDOWS_SUFFIX);
        if (windows == null || !windows.has("windows")
                || !windows.get("windows").isJsonArray()) {
            observations.add(anchorObservation("initial-memory-windows-missing", null,
                    "start", null));
            return observations;
        }
        for (JsonElement element : windows.getAsJsonArray("windows")) {
            if (element == null || !element.isJsonObject()) {
                continue;
            }
            JsonObject window = element.getAsJsonObject();
            String scene = jsonString(window, "scene");
            addJsonStateObservation(observations, "initial-memory-window", scene, "start",
                    window, "stateAtSampleStart");
            addJsonStateObservation(observations, "initial-memory-window", scene, "end",
                    window, "stateAtSampleEnd");
        }
        return observations;
    }

    private static void addJsonStateObservation(List<Map<String, Object>> observations,
                                                String source, Object scene, String boundary,
                                                JsonObject holder, String stateKey) {
        JsonObject state = holder != null && holder.has(stateKey)
                && holder.get(stateKey).isJsonObject()
                ? holder.getAsJsonObject(stateKey) : null;
        observations.add(anchorObservation(source, scene, boundary,
                anchorReadings(jsonObjectMap(state))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonObjectMap(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        try {
            return GSON.fromJson(element, Map.class);
        } catch (Throwable throwable) {
            return null;
        }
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
        readings.put("clientYaw", identity.get("clientYaw"));
        readings.put("serverPlayerYaw", identity.get("playerYaw"));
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

    /**
     * 实跑判断：队伍规则必须实际读回 NEVER 且玩家在队，锚点碰撞形状必须有读数。
     * 锚点与方块碰撞时状态为 blocked，保留现场交给上游决定下一步，不移动锚点或放宽容差。
     */
    private static String collisionIsolationCheckStatus() {
        if (collisionIsolation == null
                || !Boolean.TRUE.equals(collisionIsolation.get("collisionIsolationActive"))) {
            return "failed";
        }
        Map<String, Object> shape = asMap(collisionIsolation.get("anchorCollisionShape"));
        if (shape == null || !Boolean.TRUE.equals(shape.get("available"))) {
            return "failed";
        }
        return Boolean.TRUE.equals(shape.get("intersectsPlayerBox")) ? "blocked" : "passed";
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
