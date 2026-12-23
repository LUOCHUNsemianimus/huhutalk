package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.resource.CustomPackLoader;
import com.github.tartaricacid.touhoulittlemaid.client.resource.pojo.MaidModelInfo;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.GeoReplacedEntityRenderer;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoBone;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.util.RenderUtils;
import com.github.tartaricacid.touhoulittlemaid.network.message.SyncBaublePackage;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.client.render.MaidCallExpression;
import com.huhutalk.client.render.MaidVideoPose;
import com.huhutalk.client.render.MaidVideoCamera;
import com.huhutalk.client.render.PhoneInHandLayer;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.CallAudioPlayer;
import com.huhutalk.client.voice.MaidLipSyncManager;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.LipSyncController;
import com.huhutalk.common.voice.MouthPoseSelector;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.mixin.targets.EntityMaidVideoRendererAccessor;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.pages.VoiceCallPage;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderArmEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import javax.sound.sampled.Clip;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 女仆通话动作固定第三人称验收驱动（profile=maid-call-animation）。
 *
 * <p>本步只采集同一代表 Gecko 女仆的空闲、语音贴耳、视频举机、挂断和断线后的
 * 第三人称实际画面与现有挂点数据。服务端准备复用
 * {@link ChatCallUiAcceptanceDriver} 的隔离女仆、稳定 ID、电话配饰、假 TLM 凭据和双设备
 * 槽租约；客户端通过真实 {@link VoiceCallClient} 拨号/挂断，真实
 * {@link VoiceCallPage}/{@link VideoCallPage} 决定语音/视频模式，不连接外网 LLM、TTS
 * 或真实麦克风。</p>
 *
 * <p>动作检查不新增正式渲染插桩：每张截图同一客户端 tick 内临时打开现有
 * {@link MaidMouthRenderer.Scope}，按 {@code MaidMouthGeckoRendererMixin} 的顺序调用
 * {@link MaidMouthRenderer#applyGecko}、{@link MaidVideoPose#applyGecko}、
 * {@link MaidCallExpression#applyGecko}，读取当前 {@code AnimatedGeoModel} 的右臂旋转与
 * {@code RightHandLocator}/{@code Head} 变换后立即关闭 scope 恢复骨骼。该复算只是诊断证据，
 * 不写成渲染回调捕获；截图仍由真实 {@link RenderFrameEvent.Post} 世界渲染帧取得，
 * 正式源码和旧烟测均不修改。</p>
 *
 * <p>本步在原有基础采样上补实际验收证据：一是按女仆 body yaw 计算的真正右前斜侧
 * 第三人称机位（旧全局 +X/+Z 对面向 -Z 的女仆实际是右后方），镜头光心围绕实际头部高度，
 * 语音/视频/挂断截图同时记录手机相对耳和脸的诊断值，遮脸或未贴耳只标记画面偏差并保留
 * 截图；二是真实可见视频页的整帧截图，保留女仆主画面口部/袖口现状、玩家小窗、真实/性能档、
 * Iris 光影和世界光照状态，不拿第三人称截图替代页内构图，也不改正式外观参数。主手另放
 * 一件可辨道具：服务端真实装备，等客户端装备同步后取通话前/持机中/挂断后三段实际截图，
 * 核对同一主手槽在持机时只画手机、挂断后原物品和数量恢复。原四轮通过后再追加独立副手
 * 盾用例：服务端真实 {@code OFFHAND} 装备，等客户端同步后用同一 transcript 语义通路触发
 * thinking，核对头表情、口型、副手道具仍在以及左臂/左前臂未被表情改写。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class MaidCallAnimationAcceptanceDriver {
    private static final String PROP_PROFILE = "huhutalk.acceptanceProfile";
    private static final String PROP_OUTPUT = "huhutalk.acceptanceOutput";
    private static final String PROP_WORLD = "huhutalk.voiceBubbleSmokeWorld";
    private static final String PROFILE = "maid-call-animation";
    private static final String NAME = "验收小雨";
    private static final String PROP_MODEL = "huhutalk.maidCallAnimationModel";
    // 本卡以大正女仆酒狐 geckolib:winefox 为唯一首验模型。
    private static final String DEFAULT_MODEL_ID = "geckolib:winefox";
    private static final String MODEL_ID = modelIdFromProperty();

    private static final List<String> REQUIRED = List.of(
            "voice-ear-pose", "video-front-pose", "mode-switch", "conflict-recovery",
            "hangup-disconnect-reset", "mouth-priority", "real-video-framing",
            "tts-visual-smile2", "tts-visual-curious", "tts-visual-look-around",
            "tts-visual-thinking", "tts-visual-nod", "tts-visual-shake",
            "tts-visual-wave", "tts-visual-shrug", "tts-visual-point",
            "tts-visual-yawn", "tts-visual-squint_lean",
            "gesture-cue-lifecycle", "gesture-interrupt-cleanup",
            "expression-reset", "offhand-thinking-item",
            "video-idle-loop-stability");
    private static final List<String> BLOCKED = List.of();
    private static final String BLOCKED_EVIDENCE = "blocked-checks.json";
    // 持机待机稳定性的实际样本回执；checks 与 acceptance 都引用这个真实写出的文件。
    private static final String VIDEO_IDLE_EVIDENCE = "video-idle-loop-stability.json";

    // 固定验收用实际右前斜侧第三人称机位：偏移按女仆 body yaw 的右向/正向旋转。
    private static final double OBLIQUE_SIDE_OFFSET = 2.6D;
    private static final double OBLIQUE_FORWARD_OFFSET = 1.8D;
    // 女仆约 1 格高；以包围盒 85% 作为脸/头中心，镜头光心略高于该中心。
    private static final double HEAD_HEIGHT_FACTOR = 0.85D;
    private static final double CAMERA_EYE_ABOVE_HEAD_FACTOR = 0.08D;
    // 贴耳画面偏差判据：只用于标记并保留截图，不改变正式姿势或正式默认机位。
    private static final double VOICE_AT_EAR_MAX_DISTANCE = 0.80D;
    private static final double VOICE_AT_EAR_MIN_LATERAL = 0.08D;
    private static final double VOICE_COVER_FACE_MAX_FRONT = 0.18D;
    private static final double VOICE_AT_EAR_MAX_VERTICAL = 0.55D;
    private static final Item DISTINCT_MAIN_HAND_ITEM = Items.DIAMOND_SWORD;
    private static final Item DISTINCT_OFF_HAND_ITEM = Items.SHIELD;
    private static final int OFFHAND_SYNC_TIMEOUT_TICKS = 120;
    private static final int VIDEO_FRAMING_MIN_TICKS = 30;
    private static final int VIDEO_FRAMING_FEED_WAIT_TICKS = 80;
    // 视频持机待机稳定性：至少覆盖两个 1.9s 的 huhutalk_phone_hold 循环。
    private static final long PHONE_HOLD_LOOP_NANOS = 1_900_000_000L;
    private static final long VIDEO_IDLE_MIN_SAMPLES_NANOS = PHONE_HOLD_LOOP_NANOS * 2L
            + 300_000_000L;
    private static final int VIDEO_IDLE_MIN_SAMPLES = 80;
    private static final int VIDEO_IDLE_MAX_TICKS = 260;
    private static final double VIDEO_IDLE_HAND_RANGE_BLOCKS = 0.012D;
    private static final double VIDEO_IDLE_POSITION_RANGE = 0.0005D;

    private static final List<VoiceExpression.Visual> TTS_VISUALS = List.of(
            VoiceExpression.Visual.SMILE2,
            VoiceExpression.Visual.CURIOUS,
            VoiceExpression.Visual.LOOK_AROUND,
            VoiceExpression.Visual.THINKING,
            // 大正显式动作场景：沿用同一 TtsRound/本地回环/TTS_VISUALS 队列。
            VoiceExpression.Visual.NOD,
            VoiceExpression.Visual.SHAKE,
            VoiceExpression.Visual.WAVE,
            VoiceExpression.Visual.SHRUG,
            VoiceExpression.Visual.POINT,
            VoiceExpression.Visual.SQUINT_LEAN,
            VoiceExpression.Visual.YAWN,
            VoiceExpression.Visual.WINK, VoiceExpression.Visual.KISS);
    private static final String TTS_TRANSCRIPT_PREFIX =
            VoiceConversationSmokeBackend.VISUAL_TRANSCRIPT_PREFIX;
    private static final int TTS_STEP_TIMEOUT_TICKS = 400;
    // 哈欠只在确认安静的间隙启动；取抬头峰值附近作为有效帧。
    private static final long YAWN_PEAK_MIN_MILLIS = 400L;
    private static final long YAWN_PEAK_MAX_MILLIS = 820L;
    private static final long MAX_RUN_NANOS = 300_000_000_000L;
    private static final int CALL_TIMEOUT_TICKS = 250;
    private static final int PHASE_TIMEOUT_TICKS = 180;
    // 拨号/采样前等待真实配饰同步：先给 TLM 开始追踪全量同步留时间，再单次夹具增量同步兜底。
    private static final int PHONE_SYNC_FALLBACK_TICKS = 20;
    private static final int PHONE_SYNC_TIMEOUT_TICKS = 100;
    // 退出世界后的有限观察窗口：足够看到 LoggingOut、连接关闭与服务端清理，不允许无限等重进。
    private static final int POST_EXIT_WAIT_TICKS = 80;
    // 重进世界的有限等待：只用于真实 openWorld 后的存档加载和 LoggingIn，不合成重进状态。
    private static final int REENTRY_OPEN_WAIT_TICKS = 600;
    private static final int REENTRY_SERVER_SETUP_WAIT_TICKS = 200;

    // 与 MaidVideoPose 中公开可见的正式姿势常量一致，用于核对实际骨骼值。
    private static final double VOICE_ARM_X_DEG = 25.0D;
    private static final double VOICE_ARM_Z_DEG = -14.0D;
    private static final double VOICE_FOREARM_X_DEG = 65.638D;
    private static final double VOICE_FOREARM_Y_DEG = 7.181D;
    private static final double VOICE_FOREARM_Z_DEG = -16.924D;
    private static final double VIDEO_ARM_X_RAD = 1.72D;
    private static final double VIDEO_ARM_Y_RAD = 0.15D;
    private static final double ROTATION_EPSILON = 0.006D;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, Map<String, Object>> SCENARIOS = new LinkedHashMap<>();
    private static final Map<String, Map<String, Object>> PROBES = new LinkedHashMap<>();
    private static final Map<String, Map<String, Object>> SHOTS = new LinkedHashMap<>();
    private static final List<Map<String, Object>> TRANSITIONS = new ArrayList<>();
    private static final List<Map<String, Object>> ERRORS = new ArrayList<>();
    private static final List<Map<String, Object>> LOGGING_IN_EVENTS = new ArrayList<>();
    private static final Map<String, Object> SCENE = new LinkedHashMap<>();
    private static final Map<String, Object> REENTRY = Collections.synchronizedMap(new LinkedHashMap<>());

    private static volatile boolean finished;
    private static volatile long startedNanos = -1L;
    private static int phase;
    private static int ticks;
    private static MinecraftServer server;
    private static EntityMaid serverMaid;
    private static HandheldVideoAcceptance handheldVideo;
    private static Integer framingAvatarCaptureResult;
    private static EntityMaid clientMaid;
    private static int phoneSyncTicks;
    private static boolean phoneSyncFallbackRequested;

    private static volatile boolean serverSetupDone;
    private static volatile String serverSetupError;
    private static volatile boolean fakeCredentialReady;
    private static String stableId;
    private static VoiceDeviceSlots.Lease leaseOne;
    private static VoiceDeviceSlots.Lease leaseTwo;

    private static int originalGuiScale;
    private static int originalFov;
    private static boolean originalHideGui;
    private static boolean originalRealisticVideo;
    private static VoiceCallSmokeBackend.LocalTtsFixture localTtsFixture;
    private static QwenTtsClient localTtsClient;
    private static byte[] probeMp3;
    private static String probeHash;
    private static final List<TtsRound> TTS_ROUNDS = new ArrayList<>();
    private static int ttsRoundIndex;
    private static int ttsStep;
    private static int ttsStepTicks;
    private static TtsRound ttsRound;
    private static int ttsMicNoiseCount;
    private static int ttsLastRecognitionFailures;

    private static VoiceCallPage voicePage;
    private static VideoCallPage videoPage;
    private static String voiceCallId;
    private static String videoCallId;
    private static boolean dialRequested;
    private static boolean dialAccepted;
    private static boolean hangupObserved;
    private static boolean disconnectObserved;
    private static volatile boolean loggingOutObserved;
    private static long loggingOutAtMs = -1L;
    private static boolean disconnectRequested;
    private static long disconnectRequestedAtMs = -1L;
    private static boolean disconnectFinalized;
    private static Map<String, Object> disconnectBefore;
    private static Map<String, Object> disconnectAfter;
    private static boolean serverStoppedObserved;
    private static boolean redialAfterReentryAttempted;
    private static String redialAfterReentryCallId;
    private static String redialAfterReentryStatus = "not_attempted";
    private static String redialAfterReentryReason = "same-process re-entry was not observed";

    // 真实断线后的同 JVM 重进：只通过原版 openWorld 打开夹具已绑定的隔离存档。
    private static boolean reentryOpenRequested;
    private static boolean reentryOpenIssued;
    private static volatile boolean reentryOpenFailed;
    private static int reentryWaitTicks;
    private static volatile boolean reentryLoggingInObserved;
    private static long reentryLoggingInAtMs = -1L;
    private static String originalConnectionIdentity;
    private static String originalServerIdentity;
    private static String originalWorldPath;
    private static UUID originalMaidUuid;
    private static long originalJvmPid = -1L;
    private static volatile boolean reentryServerSetupDone;
    private static volatile String reentryServerSetupError;
    private static boolean reentryHangupIssued;

    private static boolean callMuteRequested;
    private static int callMuteRequests;
    private static long callMuteRequestedAtMs = -1L;
    private static Map<String, Object> callMute;

    private static Map<String, Object> idleProbe;
    private static Map<String, Object> voiceProbe;
    private static Map<String, Object> videoProbe;
    private static Map<String, Object> hangupProbe;
    private static Map<String, Object> videoFramingProbe;
    private static Map<String, Object> videoIdleLoopProbe;
    private static boolean videoIdleEvidenceWritten;
    private static final List<Map<String, Object>> VIDEO_IDLE_SAMPLES = new ArrayList<>();
    private static int videoIdleSampleTicks;
    private static Map<String, Object> itemBeforeCall;
    private static Map<String, Object> itemDuringVoice;
    private static Map<String, Object> itemDuringVideo;
    private static Map<String, Object> itemAfterHangup;
    private static boolean clientMainHandSynced;

    // 独立副手道具用例：原四轮通过后，服务端真实装盾，等客户端同步再走同一 thinking 语义通路。
    private static boolean offHandEquipAttempted;
    private static boolean offHandClientSynced;
    private static int offHandSyncTicks;
    private static TtsRound offHandRound;
    private static boolean offHandRoundFinished;
    private static String offHandBlockedReason;
    private static volatile Map<String, Object> offHandEquipServerAction;
    private static volatile String offHandEquipDispatchError;
    private static boolean offHandEquipActionRecorded;
    private static Map<String, Object> offHandPre;
    private static Map<String, Object> offHandActive;
    private static Map<String, Object> offHandAfter;

    private static boolean shotPending;
    private static boolean shotDone;
    private static String shotName;
    private static int shotWidth;
    private static int shotHeight;

    private MaidCallAnimationAcceptanceDriver() {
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
        if (disconnectRequested) {
            recordServerDisconnectState(current);
        }
        if (disconnectRequested && reentryOpenRequested && !reentryServerSetupDone
                && !current.getPlayerList().getPlayers().isEmpty()) {
            try {
                if (setupReentryServer(current, current.getPlayerList().getPlayers().get(0))) {
                    reentryServerSetupDone = true;
                }
            } catch (Throwable throwable) {
                reentryServerSetupError = throwable.getClass().getName() + ": "
                        + throwable.getMessage();
                error("reentryServerSetup", throwable);
                reentryServerSetupDone = true;
            }
        }
        if (serverSetupDone || current.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        try {
            setupServer(current, current.getPlayerList().getPlayers().get(0));
            serverSetupDone = true;
        } catch (Throwable throwable) {
            serverSetupError = throwable.getClass().getName() + ": " + throwable.getMessage();
            error("serverSetup", throwable);
            serverSetupDone = true;
        }
    }

    /** 世界停止时兜底恢复本地 mock/TTS 常量；正式源码不感知这些夹具。 */
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!enabled()) {
            return;
        }
        restoreServerAdapters(event.getServer());
    }

    /** 真实客户端登出事件：只记录事件本身和当时状态，不在此处替代产品做任何清理。 */
    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        if (!enabled()) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("event", "ClientPlayerNetworkEvent.LoggingOut");
        entry.put("atMs", elapsedMs());
        entry.put("jvmPid", currentPid());
        entry.put("connectionIdentity", identity(event.getConnection()));
        entry.put("levelPresentAtEvent", Minecraft.getInstance().level != null);
        entry.put("connectionPresentAtEvent", Minecraft.getInstance().getConnection() != null);
        entry.put("serverCallCountAtEvent", serverCallCount());
        entry.put("note", "the driver does not call VoiceCallClient.onConnectionReset; the real "
                + "HuhuTalk LoggingOut handler performs the client cleanup");
        if (!disconnectRequested) {
            // 原版新建集成服务器时也可能触发 LoggingOut；不能把它当成驱动发起的断线。
            SCENE.put("preDisconnectLoggingOutEvent", entry);
            return;
        }
        if (loggingOutObserved) {
            // 原版在新建集成服务器时也可能再次触发 LoggingOut；原始断线事件必须保留。
            REENTRY.put("additionalLoggingOutEvent", entry);
            return;
        }
        loggingOutObserved = true;
        loggingOutAtMs = elapsedMs();
        SCENE.put("loggingOutEvent", entry);
        recordTransition("clientLoggingOut");
    }

    /** 真实客户端登录事件：记录首登和重进时的新连接身份，不修改连接。 */
    @SubscribeEvent
    public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        if (!enabled()) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("event", "ClientPlayerNetworkEvent.LoggingIn");
        entry.put("atMs", elapsedMs());
        entry.put("jvmPid", currentPid());
        entry.put("connectionIdentity", identity(event.getConnection()));
        entry.put("remoteAddress", remoteAddress(event.getConnection()));
        entry.put("connectionConnected", event.getConnection() != null
                && event.getConnection().isConnected());
        entry.put("playerUuid", event.getPlayer() == null
                ? null : event.getPlayer().getUUID().toString());
        entry.put("duringReentry", disconnectRequested);
        entry.put("phase", phase);
        LOGGING_IN_EVENTS.add(entry);
        SCENE.put("loggingInEvents", LOGGING_IN_EVENTS);
        if (!disconnectRequested) {
            return;
        }
        reentryLoggingInObserved = true;
        reentryLoggingInAtMs = elapsedMs();
        String connectionIdentity = identity(event.getConnection());
        REENTRY.put("loggingInObserved", true);
        REENTRY.put("loggingInAtMs", reentryLoggingInAtMs);
        REENTRY.put("newConnectionIdentity", connectionIdentity);
        REENTRY.put("differentConnectionIdentity", originalConnectionIdentity != null
                && !originalConnectionIdentity.equals(connectionIdentity));
        REENTRY.put("newConnectionRemoteAddress", remoteAddress(event.getConnection()));
        recordTransition("reentryLoggingIn");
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
            errorNote("driverTimeout", "exceeded " + MAX_RUN_NANOS + " ns");
            finish(mc);
            return;
        }
        if (mc.player == null || mc.level == null) {
            // 退出世界后的阶段必须在这里之前处理，否则收尾阶段永远不会再被驱动。
            if (phase < 11) {
                return;
            }
        }
        try {
            tickClient(mc);
        } catch (Throwable throwable) {
            error("clientTick", throwable);
            finish(mc);
        }
    }

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        if (dialogueRecording && (!dialogueLive || localTtsFixture.dialogueReady()))
            captureDialogueFrame(Minecraft.getInstance());
        if (phase == 24 && handheldVideo != null) {
            Minecraft mc = Minecraft.getInstance();
            try {
                int previousStep = handheldVideo.step();
                if (handheldVideo.afterFrame(mc, server, serverMaid, outputDirectory())) {
                    handheldVideo.restore(server, serverMaid, mc.player.getUUID());
                    startVideoIdleSampling();
                } else if (handheldVideo.step() != previousStep) {
                    ticks = 0;
                }
            } catch (Exception exception) {
                error("handheldVideo", exception);
                recordHandheldStop(mc, "error");
                finish(mc);
            }
        }
        if (!shotPending) return;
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
            if (nonEmpty(out)) {
                Map<String, Object> shot = new LinkedHashMap<>();
                shot.put("file", out.getFileName().toString());
                shot.put("width", shotWidth);
                shot.put("height", shotHeight);
                shot.put("bytes", Files.size(out));
                shot.put("source", "RenderFrameEvent.Post actual third-person world frame");
                shot.put("actualWorldScreenshot", true);
                shot.put("recomputedPoseDiagnostic", false);
                SHOTS.put(shotName, shot);
            }
        } catch (Throwable throwable) {
            error("screenshot:" + shotName, throwable);
        }
        shotDone = true;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onHandheldFov(ViewportEvent.ComputeFov event) {
        if (phase == 24 && handheldVideo != null) handheldVideo.fov(event);
    }

    @SubscribeEvent
    public static void onHandheldWorldRendered(RenderLevelStageEvent event) {
        if (phase == 24 && handheldVideo != null) handheldVideo.rendered(event);
    }

    @SubscribeEvent
    public static void onHandheldPlayerRendered(RenderPlayerEvent.Post event) {
        if (phase == 24 && handheldVideo != null) handheldVideo.playerRendered(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onHandheldHandRendered(RenderHandEvent event) {
        if (phase == 24 && handheldVideo != null) handheldVideo.handRendered(event);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onHandheldArmRendered(RenderArmEvent event) {
        if (phase == 24 && handheldVideo != null) handheldVideo.armRendered(event);
    }

    // ------------------------------------------------------------------
    // 主状态机
    // ------------------------------------------------------------------

    private static void tickClient(Minecraft mc) throws Exception {
        switch (phase) {
            case 0 -> initialize(mc);
            case 1 -> waitReady(mc);
            case 2 -> afterIdleShotAndDial(mc);
            case 3 -> waitCallAccepted(mc);
            case 4 -> waitVoicePage(mc);
            case 5 -> afterVoiceShotAndSwitch(mc);
            case 6 -> waitVideoPage(mc);
            case 7 -> afterVideoShotAndHangup(mc);
            case 8 -> waitHangupCleanup(mc);
            case 9 -> afterHangupShotAndRedial(mc);
            case 10 -> waitDisconnectCallAccepted(mc);
            case 11 -> waitWorldExitCleanup(mc);
            case 12 -> redialAfterReentry(mc);
            case 13 -> finish(mc);
            case 14 -> waitVideoPageFraming(mc);
            case 15 -> afterVideoPageFramingShot(mc);
            case 16 -> waitReentryHangupCleanup(mc);
            case 20 -> tickTtsRounds(mc);
            case 21 -> waitOffHandSyncAndRunThinking(mc);
            case 22 -> sampleVideoIdleLoop(mc);
            case 23 -> tickDialogueRecording(mc);
            case 24 -> {
                if (++ticks > PHASE_TIMEOUT_TICKS) {
                    errorNote("handheldVideo", "camera or input evidence did not settle");
                    recordHandheldStop(mc, "timeout");
                    finish(mc);
                }
            }
            default -> {
                errorNote("phase", "unknown phase " + phase);
                finish(mc);
            }
        }
    }

    private static void initialize(Minecraft mc) {
        originalGuiScale = mc.options.guiScale().get();
        originalFov = mc.options.fov().get();
        originalHideGui = mc.options.hideGui;
        originalRealisticVideo = HuhuTalkClientSettings.isRealisticVideoCall();
        // hideGui stays off: it also suppresses GUI layers; we only need the phone overlay hidden.
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        try {
            var resize = mc.getClass().getDeclaredMethod("resizeDisplay");
            resize.setAccessible(true);
            resize.invoke(mc);
        } catch (Throwable ignored) {
            // Actual display values are recorded in scene.json.
        }
        try {
            VoiceCallClient.hangup();
        } catch (Throwable throwable) {
            errorNote("initialHangup", throwable.getClass().getName());
        }
        leaseOne = VoiceDeviceSlots.tryAcquire();
        leaseTwo = VoiceDeviceSlots.tryAcquire();
        if (PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        mc.setCameraEntity(mc.player);
        SCENE.put("profile", PROFILE);
        SCENE.put("maidName", NAME);
        SCENE.put("requestedModelId", MODEL_ID);
        SCENE.put("modelIdProperty", PROP_MODEL);
        SCENE.put("modelIdSource", System.getProperty(PROP_MODEL) == null
                || System.getProperty(PROP_MODEL).isBlank() ? "default" : "jvmProperty");
        SCENE.put("controlledCamera", "spectator player at the maid's actual right-front oblique "
                + "position computed from body yaw; fixed yaw/pitch/FOV; same actual "
                + "RenderFrameEvent.Post screenshot path");
        SCENE.put("cameraOblique", true);
        SCENE.put("cameraSideOffset", OBLIQUE_SIDE_OFFSET);
        SCENE.put("cameraForwardOffset", OBLIQUE_FORWARD_OFFSET);
        SCENE.put("cameraOffsetBasis", "body yaw: forward=[-sin(yaw),cos(yaw)], "
                + "right=[-forwardZ,forwardX]; camera = maid + right*side + forward*forward");
        SCENE.put("cameraAngleNote", "third-person actual right-front oblique so the right ear, "
                + "face and right-hand item/phone are all visible; camera eye is placed at the "
                + "maid's actual head height (bounding-box based), and the formal maid pose, "
                + "product default camera, model and appearance parameters are not changed");
        SCENE.put("distinctMainHandItem",
                BuiltInRegistries.ITEM.getKey(DISTINCT_MAIN_HAND_ITEM).toString());
        SCENE.put("offHandItem", BuiltInRegistries.ITEM.getKey(DISTINCT_OFF_HAND_ITEM).toString());
        SCENE.put("offHandItemCoverage", "separate_case_after_original_tts_rounds");
        SCENE.put("offHandItemNote", "a distinguishable off-hand item is equipped by the real "
                + "server after the original four visual rounds, the client sync is awaited, then "
                + "the same real transcript semantic path triggers thinking and the item must stay "
                + "in the off-hand while left arm bones remain unwritten");
        SCENE.put("deviceSlotsHeld", leaseOne != null && leaseTwo != null
                && !leaseOne.isClosed() && !leaseTwo.isClosed());
        SCENE.put("hideGui", originalHideGui);
        phase = 1;
        ticks = 0;
    }

    private static void waitReady(Minecraft mc) {
        ticks++;
        if (!serverSetupDone) {
            return;
        }
        if (serverSetupError != null) {
            blockAll("server_setup_failed", serverSetupError);
            finish(mc);
            return;
        }
        clientMaid = findClientMaid(mc);
        if (clientMaid == null) {
            if (ticks < 200) {
                return;
            }
            blockAll("client_maid_missing", "stableId=" + stableId);
            finish(mc);
            return;
        }
        // 夹具前置条件：客户端必须真实读到同一女仆配饰栏里的手机，姿势测试才有意义。
        // 全量同步未及时覆盖时，只在服务端槽位确有物品的情况下单次增量同步兜底。
        phoneSyncTicks++;
        if (!PhoneHelper.hasPhone(clientMaid)) {
            if (!phoneSyncFallbackRequested && phoneSyncTicks >= PHONE_SYNC_FALLBACK_TICKS) {
                phoneSyncFallbackRequested = true;
                requestPhoneFallbackSync();
            }
            if (phoneSyncTicks >= PHONE_SYNC_TIMEOUT_TICKS) {
                SCENE.put("clientPhoneSynced", false);
                SCENE.put("phoneSyncFallbackRequested", phoneSyncFallbackRequested);
                SCENE.put("phoneSyncTicks", phoneSyncTicks);
                SCENE.put("serverPhoneEquipped", serverMaid != null
                        && PhoneHelper.hasPhone(serverMaid));
                blockAll("client_phone_unsynced", "stableId=" + stableId
                        + " clientMaid=" + clientMaid.getId()
                        + " phoneSyncTicks=" + phoneSyncTicks
                        + " fallbackRequested=" + phoneSyncFallbackRequested);
                finish(mc);
                return;
            }
            return;
        }
        SCENE.put("clientPhoneSynced", true);
        SCENE.put("phoneSyncFallbackRequested", phoneSyncFallbackRequested);
        SCENE.put("phoneSyncTicks", phoneSyncTicks);
        SCENE.put("serverPhoneEquipped", serverMaid != null && PhoneHelper.hasPhone(serverMaid));
        // 主手道具必须由真实服务端装备并等客户端装备同步，后续截图才代表实际手持物。
        clientMainHandSynced = clientMainHandMatchesServer();
        SCENE.put("clientMainHandSynced", clientMainHandSynced);
        if (!clientMainHandSynced && ticks < PHONE_SYNC_TIMEOUT_TICKS) {
            return;
        }
        if (!clientMainHandSynced) {
            SCENE.put("clientMainHandSyncNote", "server main-hand item was not observed on the "
                    + "client before the call; conflict-recovery is left blocked rather than "
                    + "synthesizing a client item");
        }
        if (ticks < 25) {
            return;
        }
        stabilizeCamera(mc, clientMaid);
        if (!uiSettled() || PhoneOverlay.isVisible()) {
            if (ticks < 70) {
                return;
            }
            if (PhoneOverlay.isVisible()) {
                PhoneOverlay.toggle();
            }
        }
        if (ticks < 45) {
            return;
        }
        SCENE.put("stableId", stableId);
        SCENE.put("maidEntityUuid", clientMaid.getUUID().toString());
        SCENE.put("clientModelId", clientMaid.getModelId());
        SCENE.put("clientModelIdMatchesRequested", modelSyncPassed());
        SCENE.put("maidPosition", position(clientMaid.position()));
        SCENE.put("cameraPosition", position(mc.player.position()));
        SCENE.put("cameraYaw", mc.player.getYRot());
        SCENE.put("cameraPitch", mc.player.getXRot());
        SCENE.put("display", display(mc));
        SCENE.put("fakeCredentialReady", fakeCredentialReady);
        SCENE.put("idleCallActive", VoiceCallClient.isActive());
        SCENE.put("idleStatus", String.valueOf(VoiceCallClient.status()));
        Map<String, Object> idleCamera = cameraState(mc, clientMaid);
        SCENE.put("cameraState", idleCamera);
        SCENE.put("maidBodyYaw", clientMaid.yBodyRot);
        SCENE.put("maidBbHeight", clientMaid.getBbHeight());
        SCENE.put("cameraRelativeForwardDot", idleCamera.get("cameraRelativeForwardDot"));
        SCENE.put("cameraRelativeRightDot", idleCamera.get("cameraRelativeRightDot"));
        SCENE.put("cameraOnForwardSide", idleCamera.get("cameraOnForwardSide"));
        SCENE.put("cameraOnRightSide", idleCamera.get("cameraOnRightSide"));
        itemBeforeCall = captureItemState(mc, "beforeCall", null);
        SCENE.put("itemBeforeCall", itemBeforeCall);
        recordTransition("idle");
        requestShot("01-idle");
        phase = 2;
        ticks = 0;
    }

    private static void afterIdleShotAndDial(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ticks++;
        if (ticks < 5) {
            return;
        }
        idleProbe = capturePose(mc, clientMaid, "idle");
        PROBES.put("idle", idleProbe);
        SCENE.put("idleProbe", idleProbe);
        dialRequested = VoiceCallClient.dial(stableId, NAME);
        SCENE.put("dialRequested", dialRequested);
        SCENE.put("dialErrorKey", VoiceCallClient.errorKey());
        if (!dialRequested) {
            blockAll("dial_request_rejected", "errorKey=" + VoiceCallClient.errorKey());
            finish(mc);
            return;
        }
        recordTransition("dialRequested");
        phase = 3;
        ticks = 0;
    }

    private static void waitCallAccepted(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean listening = VoiceCallClient.isActive()
                && VoiceCallClient.status() == VoiceCallClientState.Status.ACTIVE
                && VoiceCallClient.phase() == VoiceCallState.Phase.LISTENING
                && info != null && stableId.equals(info.maidStableId());
        if (listening) {
            // 两个设备槽已由夹具占满，真实通话进入 LISTENING 后产品会尝试重开麦克风。
            // 与视频夹具一致：按产品 UI 路径 mute(true)，让产品自己停止采集，
            // 不注入音频、不改通话状态，只等同一服务端通话回显 muted=true 再截图。
            if (!callMuteRequested || !VoiceCallClient.muted()) {
                VoiceCallClient.mute(true);
                callMuteRequested = true;
                callMuteRequests++;
                if (callMuteRequestedAtMs < 0L) {
                    callMuteRequestedAtMs = elapsedMs();
                }
                recordTransition("callMuteRequested");
            }
            boolean muteConfirmed = VoiceCallClient.muted() && info.muted();
            recordCallMute(info, muteConfirmed);
            SCENE.put("callMute", callMute);
            if (!muteConfirmed) {
                if (ticks > CALL_TIMEOUT_TICKS) {
                    blockAll("call_mute_not_confirmed", "status=" + VoiceCallClient.status()
                            + " active=" + VoiceCallClient.isActive()
                            + " clientMuted=" + VoiceCallClient.muted()
                            + " serverMuted=" + info.muted()
                            + " server=" + info.phase());
                    finish(mc);
                }
                return;
            }
            dialAccepted = true;
            voiceCallId = info.callId();
            SCENE.put("callId", voiceCallId);
            SCENE.put("callStatus", String.valueOf(VoiceCallClient.status()));
            SCENE.put("serverPhase", String.valueOf(info.phase()));
            recordTransition("voiceListening");
            if (!showPage(new VoiceCallPage(stableId, NAME))) {
                blockAll("voice_page_push_failed", "PhoneOverlay did not accept VoiceCallPage");
                finish(mc);
                return;
            }
            voicePage = (VoiceCallPage) PhoneOverlay.getCurrentPage();
            phase = 4;
            ticks = 0;
            return;
        }
        if (ticks > CALL_TIMEOUT_TICKS) {
            blockAll("call_not_accepted", "status=" + VoiceCallClient.status()
                    + " active=" + VoiceCallClient.isActive()
                    + " server=" + (info == null ? "none" : info.phase())
                    + " error=" + VoiceCallClient.errorKey());
            finish(mc);
        }
    }

    private static void recordCallMute(VoiceCallSmokeBackend.CallInfo info, boolean confirmed) {
        String previousCallId = callMute == null ? null : (String) callMute.get("serverCallId");
        Map<String, Object> mute = new LinkedHashMap<>();
        mute.put("method", "VoiceCallClient.mute(true)");
        mute.put("requested", callMuteRequested);
        mute.put("requests", callMuteRequests);
        mute.put("requestedAtMs", callMuteRequestedAtMs);
        mute.put("clientMuted", VoiceCallClient.muted());
        mute.put("serverMuted", info != null && info.muted());
        mute.put("clientActive", VoiceCallClient.isActive());
        mute.put("serverPhase", info == null ? null : String.valueOf(info.phase()));
        mute.put("serverCallId", info == null ? null : info.callId());
        mute.put("sameServerCall", info != null && info.callId() != null
                && (previousCallId == null || previousCallId.equals(info.callId())));
        mute.put("stableIdMatchesServer", info != null
                && stableId.equals(info.maidStableId()));
        mute.put("callActiveAfterMute", confirmed);
        mute.put("evidenceSource", "real VoiceCallClient mute request confirmed by server STATE muted=true; "
                + "no real audio capture is opened");
        mute.put("atMs", elapsedMs());
        callMute = mute;
    }

    private static void waitVoicePage(Minecraft mc) {
        ticks++;
        if (ticks == 6 && !(PhoneOverlay.getCurrentPage() instanceof VoiceCallPage)) {
            blockAll("voice_page_missing", "currentPage=" + PhoneOverlay.getCurrentPage());
            finish(mc);
            return;
        }
        if (ticks == 10 && PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        if (ticks < 20 || PhoneOverlay.isVisible() || !uiSettled()) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                blockAll("voice_page_not_settled", "visible=" + PhoneOverlay.isVisible()
                        + " currentPage=" + PhoneOverlay.getCurrentPage());
                finish(mc);
            }
            return;
        }
        stabilizeCamera(mc, clientMaid);
        voiceProbe = capturePose(mc, clientMaid, "voice");
        PROBES.put("voice", voiceProbe);
        SCENE.put("voiceProbe", voiceProbe);
        SCENE.put("voiceDisplay", display(mc));
        SCENE.put("voiceCameraState", cameraState(mc, clientMaid));
        itemDuringVoice = captureItemState(mc, "duringVoice", voiceProbe);
        SCENE.put("itemDuringVoice", itemDuringVoice);
        recordTransition("voicePageHidden");
        requestShot("02-voice-ear");
        phase = 5;
        ticks = 0;
    }

    private static void afterVoiceShotAndSwitch(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ticks++;
        if (ticks < 5) {
            return;
        }
        if (!showPage(new VideoCallPage(stableId, NAME))) {
            blockAll("video_page_push_failed", "PhoneOverlay did not accept VideoCallPage");
            finish(mc);
            return;
        }
        videoPage = (VideoCallPage) PhoneOverlay.getCurrentPage();
        phase = 6;
        ticks = 0;
    }

    private static void waitVideoPage(Minecraft mc) {
        ticks++;
        if (ticks == 6 && !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && page.callMaidId().equals(stableId))) {
            blockAll("video_page_missing", "currentPage=" + PhoneOverlay.getCurrentPage());
            finish(mc);
            return;
        }
        if (ticks == 10 && PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        if (ticks < 20 || PhoneOverlay.isVisible() || !uiSettled()) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                blockAll("video_page_not_settled", "visible=" + PhoneOverlay.isVisible()
                        + " currentPage=" + PhoneOverlay.getCurrentPage());
                finish(mc);
            }
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        videoCallId = info == null ? voiceCallId : info.callId();
        stabilizeCamera(mc, clientMaid);
        videoProbe = capturePose(mc, clientMaid, "video");
        PROBES.put("video", videoProbe);
        SCENE.put("videoProbe", videoProbe);
        SCENE.put("videoCallId", videoCallId);
        SCENE.put("videoPageActiveVideo", videoPage != null && videoPage.hasActiveVideo());
        SCENE.put("videoDisplay", display(mc));
        SCENE.put("videoCameraState", cameraState(mc, clientMaid));
        itemDuringVideo = captureItemState(mc, "duringVideo", videoProbe);
        SCENE.put("itemDuringVideo", itemDuringVideo);
        recordTransition("videoPageHidden");
        requestShot("03-video-front");
        // 下一步重新打开真实视频页，单独留取主画面+玩家小窗的页内构图。
        phase = 14;
        ticks = 0;
    }

    /**
     * 真实可见视频页的固定构图截图：强制真实档（女仆主画面+玩家小窗），
     * 等两路离屏 feed 实际就绪后从 RenderFrameEvent.Post 取整帧。
     */
    private static void waitVideoPageFraming(Minecraft mc) {
        // 03-video-front 必须先在手机界面隐藏时落盘，才能和页内构图截图区分开。
        if (!shotDone) {
            return;
        }
        ticks++;
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && stableId.equals(page.callMaidId()))) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                blockAll("video_framing_page_missing",
                        "currentPage=" + PhoneOverlay.getCurrentPage());
                finish(mc);
            }
            return;
        }
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
            return;
        }
        if (!HuhuTalkClientSettings.isRealisticVideoCall()) {
            HuhuTalkClientSettings.setRealisticVideoCall(true);
            SCENE.put("framingForcedRealisticVideo", true);
            recordTransition("videoFramingRealisticForced");
            return;
        }
        if (!uiSettled()) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                blockAll("video_framing_not_settled", "ui did not settle");
                finish(mc);
            }
            return;
        }
        if (ticks < VIDEO_FRAMING_MIN_TICKS) {
            return;
        }
        boolean feedsReady = videoFeedsReady();
        if (!feedsReady && ticks < VIDEO_FRAMING_FEED_WAIT_TICKS) {
            return;
        }
        stabilizeCamera(mc, clientMaid);
        if (framingAvatarCaptureResult == null) {
            framingAvatarCaptureResult = com.huhutalk.client.MaidAvatarManager.hasAvatar(stableId)
                    ? 1 : com.huhutalk.client.MaidAvatarManager.captureIfLoaded(stableId);
        }
        videoFramingProbe = captureVideoFraming(mc, page, feedsReady);
        videoFramingProbe.put("contactPortraitCaptureResult", framingAvatarCaptureResult);
        videoFramingProbe.put("contactPortrait",
                com.huhutalk.client.MaidAvatarManager.getOrLoadTexture(stableId) != null);
        SCENE.put("videoFramingProbe", videoFramingProbe);
        SCENE.put("videoFramingCameraState", cameraState(mc, clientMaid));
        recordTransition("videoPageFraming");
        requestShot("08-video-page-framing");
        phase = 15;
        ticks = 0;
    }

    private static void afterVideoPageFramingShot(Minecraft mc) throws Exception {
        if (!shotDone) {
            return;
        }
        ticks++;
        if (ticks < 3) {
            return;
        }
        recordTransition("videoFramingCaptured");
        handheldVideo = new HandheldVideoAcceptance();
        handheldVideo.prepare(mc, server, serverMaid);
        handheldVideo.recordProgress(mc, outputDirectory(), "setup-requested");
        phase = 24;
        ticks = 0;
    }

    private static void recordHandheldStop(Minecraft mc, String branch) {
        try {
            handheldVideo.recordProgress(mc, outputDirectory(), branch);
            if (mc.player != null) handheldVideo.restore(server, serverMaid, mc.player.getUUID());
        } catch (Exception exception) {
            error("handheldVideoStop", exception);
        }
    }

    private static void startVideoIdleSampling() {
        // 视频页仍保持当前通话；先连续采样两个以上 hold 循环，确认没有聊天打字的周期推拉，
        // 再在同一可见视频页内验证 TTS 语义、口型和退场复位。
        VIDEO_IDLE_SAMPLES.clear();
        videoIdleSampleTicks = 0;
        videoIdleLoopProbe = null;
        videoIdleEvidenceWritten = false;
        recordTransition("videoIdleLoopSamplingStarted");
        phase = 22;
        ticks = 0;
    }

    /**
     * 在可见视频页、无 TTS 动作的待机窗口连续采样右手挂点/右臂/右前臂位移。
     * <p>覆盖至少两个 1.9s 的 {@code huhutalk_phone_hold} 循环；若仍读取普通聊天打字的
     * 周期性小臂位移，右手挂点会在 y/z 上出现约 0.03~0.04 格的循环推拉。</p>
     */
    private static void sampleVideoIdleLoop(Minecraft mc) {
        ticks++;
        videoIdleSampleTicks++;
        boolean pageReady = PhoneOverlay.isVisible()
                && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && stableId.equals(page.callMaidId())
                && VoiceCallClient.isActive();
        if (!pageReady) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                blockAll("video_idle_loop_page_missing",
                        "visible=" + PhoneOverlay.isVisible()
                                + " currentPage=" + PhoneOverlay.getCurrentPage());
                finish(mc);
            }
            return;
        }
        Map<String, Object> sample = captureVideoIdlePoseSample(mc);
        if (sample != null) {
            VIDEO_IDLE_SAMPLES.add(sample);
        }
        long firstAt = firstSampleAtMs();
        long lastAt = VIDEO_IDLE_SAMPLES.isEmpty()
                ? -1L : ((Number) VIDEO_IDLE_SAMPLES.get(VIDEO_IDLE_SAMPLES.size() - 1)
                .get("atMs")).longValue();
        long durationMs = firstAt < 0L || lastAt < 0L ? -1L : lastAt - firstAt;
        boolean enough = VIDEO_IDLE_SAMPLES.size() >= VIDEO_IDLE_MIN_SAMPLES
                && durationMs >= VIDEO_IDLE_MIN_SAMPLES_NANOS / 1_000_000L;
        if (!enough && videoIdleSampleTicks <= VIDEO_IDLE_MAX_TICKS) {
            return;
        }
        videoIdleLoopProbe = buildVideoIdleLoopEvidence(durationMs, enough);
        SCENE.put("videoIdleLoopProbe", videoIdleLoopProbe);
        writeVideoIdleLoopEvidence();
        recordTransition(Boolean.TRUE.equals(videoIdleLoopProbe.get("idleLoopStable"))
                ? "videoIdleLoopStable" : "videoIdleLoopNotStable");
        String dialogueSamplePath = System.getenv("HUHUTALK_DIALOGUE_SAMPLE_MP3");
        if (holdDialogue() || (dialogueSamplePath != null && !dialogueSamplePath.isBlank())
                || ("1".equals(System.getenv("HUHUTALK_DIALOGUE_NATURAL_WAVE"))
                    && System.getenv("HUHUTALK_DIALOGUE_QWEN_KEY_FILE") != null
                    && !System.getenv("HUHUTALK_DIALOGUE_QWEN_KEY_FILE").isBlank())) {
            try {
                String keyFile = System.getenv("HUHUTALK_DIALOGUE_QWEN_KEY_FILE");
                dialogueLive = holdDialogue() ? "live".equals(System.getenv("HUHUTALK_DIALOGUE_HOLD_SAMPLE"))
                        : !replayDialogue() && keyFile != null && !keyFile.isBlank();
                if (dialogueLive) {
                    localTtsFixture.beginLiveDialogue(outputDirectory().resolve("dialogue-qwen.mp3"));
                } else {
                    dialogueAudio = Files.readAllBytes(Path.of(dialogueSamplePath));
                    if (dialogueAudio.length == 0) throw new IllegalStateException("empty dialogue MP3");
                    localTtsFixture.beginDialogue(dialogueAudio);
                }
                phase = 23;
            } catch (Exception exception) {
                dialogueFailure = exception.toString();
                writeDialogueRecording();
                phase = 20;
            }
        } else {
            phase = 20;
        }
        ticks = 0;
    }

    private static final String DIALOGUE_CLEAN =
            "如果主人想的话，我现在去你那边也不是不行，需要我过去嘛。";
    private static final String HOLD_CLEAN = "嗯——，我听得清，你继续说。";
    private static boolean holdDialogue() {
        String mode = System.getenv("HUHUTALK_DIALOGUE_HOLD_SAMPLE");
        return "live".equals(mode) || "replay".equals(mode);
    }
    private static final List<Map<String, Object>> DIALOGUE_FRAMES = new ArrayList<>();
    private static boolean replayDialogue() {
        return "1".equals(System.getenv("HUHUTALK_DIALOGUE_REPLAY_WAVE"));
    }
    private static boolean naturalDialogue() {
        return !holdDialogue() && dialogueLive && ("1".equals(System.getenv("HUHUTALK_DIALOGUE_NATURAL_WAVE"))
                || "1".equals(System.getenv("HUHUTALK_DIALOGUE_MIXED")));
    }
    private static String naturalTranscript() {
        return "1".equals(System.getenv("HUHUTALK_DIALOGUE_MIXED"))
                ? "能听得见吗？先清一下嗓子，再用好奇的语气问我听清了吗，同时向我挥挥手。"
                : "能听得见我的话吗？听得见的话挥挥手。";
    }
    private static volatile boolean naturalReady;
    private static volatile String naturalError;
    private static String previousSite, previousModel;
    private static final List<Map<String, String>> NATURAL_EVENTS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile String naturalSite, naturalModel;
    private static boolean naturalSetupRequested;

    private static void prepareNaturalTurn(String callId, int turn) {
        server.execute(() -> {
            var manager = serverMaid.getAiChatManager();
            previousSite = manager.llmSite;
            previousModel = manager.llmModel;
            manager.llmSite = "deepseek";
            manager.llmModel = "deepseek-v4-flash";
            var site = manager.getLLMSite();
            if (site == null || !site.enabled() || !"deepseek-v4-flash".equals(manager.getLLMModel())) {
                manager.llmSite = previousSite;
                manager.llmModel = previousModel;
                naturalError = "configured deepseek site or model unavailable";
                return;
            }
            naturalSite = site.id();
            naturalModel = manager.getLLMModel();
            com.huhutalk.core.chat.VoiceCallChatCallback.observeTurn(
                    new com.huhutalk.core.voice.VoiceCallService.CallToken(UUID.fromString(callId), turn + 1),
                    NATURAL_EVENTS::add);
            naturalReady = true;
        });
    }

    private static void restoreNaturalTurn() {
        if (!naturalSetupRequested || server == null) return;
        server.execute(() -> {
            com.huhutalk.core.chat.VoiceCallChatCallback.observeTurn(null, null);
            if (previousSite != null && serverMaid != null) {
                serverMaid.getAiChatManager().llmSite = previousSite;
                serverMaid.getAiChatManager().llmModel = previousModel;
            }
        });
    }

    private static boolean dialogueRecording;
    private static boolean dialogueLive;
    private static boolean dialogueReadyObserved;
    private static byte[] dialogueAudio;
    private static long dialogueFirstNanos = -1L;
    private static long dialogueLastNanos = -1L;
    private static long dialogueAudioStartMs = -1L;
    private static long dialogueQuietNanos = -1L;
    private static int dialogueTurn = -1;
    private static boolean dialogueSent;
    private static boolean dialoguePlayed;
    private static boolean dialogueCompleted;
    private static boolean dialogueUnmuteRequested;
    private static String dialogueFailure;

    private static void tickDialogueRecording(Minecraft mc) {
        ticks++;
        suppressTtsDeviceNoise();
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        if (!PhoneOverlay.isVisible() || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage)
                || !VoiceCallClient.isActive()) {
            endDialogue("video call page became unavailable");
            return;
        }
        if (!dialogueRecording) {
            if (VoiceCallClient.muted() || (info != null && info.muted())) {
                if (!dialogueUnmuteRequested) { VoiceCallClient.mute(false); dialogueUnmuteRequested = true; }
            } else if (info != null && info.phase() == VoiceCallState.Phase.LISTENING && uiSettled()) {
                dialogueRecording = true;
                ticks = 0;
            }
            if (ticks > 900) endDialogue("could not restore listening and unmuted state");
            return;
        }
        if (VoiceCallClient.muted() || (info != null && info.muted())) {
            endDialogue("video call became muted during recording");
            return;
        }
        if (dialogueLive && localTtsFixture.dialogueFailure() != null) {
            endDialogue(localTtsFixture.dialogueFailure());
            return;
        }
        if (dialogueLive && localTtsFixture.dialogueReady() && !dialogueReadyObserved) {
            dialogueReadyObserved = true;
            ticks = 0;
        }
        if (naturalError != null) { endDialogue(naturalError); return; }
        if (naturalDialogue() && !naturalSetupRequested && ticks >= 20 && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING && !info.muted()) {
            naturalSetupRequested = true;
            prepareNaturalTurn(info.callId(), info.turn());
        }
        if (!dialogueSent && (!naturalDialogue() || naturalReady) && ticks >= 20 && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING && !info.muted()) {
            dialogueTurn = info.turn();
            PacketDistributor.sendToServer(new C2SVoiceCallPacket(
                    VoiceCallProtocol.Request.transcript(clientNonce(), info.callId(), stableId,
                            dialogueTurn, naturalDialogue() ? naturalTranscript()
                                    : "MAIDCALL-DIALOGUE:" + UUID.randomUUID()).toJson()));
            dialogueSent = true;
        }
        long position = VoiceCallClient.playbackPositionMillis();
        if (position > 0) dialoguePlayed = true;
        if (dialogueSent && info != null && info.completedTurn() >= dialogueTurn + 1) dialogueCompleted = true;
        if (dialoguePlayed && dialogueCompleted && position < 0 && !audioActivePiece()
                && MaidCallExpression.activeGestureWire() == null
                && VoiceCallClient.currentExpression() == null) {
            if (dialogueQuietNanos < 0) dialogueQuietNanos = System.nanoTime();
            if (System.nanoTime() - dialogueQuietNanos >= 1_000_000_000L) {
                endDialogue(null);
            }
        } else dialogueQuietNanos = -1L;
        if (ticks > (dialogueLive && dialogueSent && !dialogueReadyObserved ? 2400 : 900))
            endDialogue("recording timed out");
    }

    private static void endDialogue(String failure) {
        dialogueFailure = failure;
        dialogueRecording = false;
        if (dialogueLive) dialogueAudio = localTtsFixture.dialogueAudio();
        localTtsFixture.endDialogue();
        restoreNaturalTurn();
        writeDialogueRecording();
        phase = 20;
        ticks = 0;
    }

    private static void captureDialogueFrame(Minecraft mc) {
        long now = System.nanoTime();
        if (dialogueLastNanos >= 0 && now - dialogueLastNanos < 45_000_000L) return;
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            if (image == null) throw new IllegalStateException("screenshot unavailable");
            if (dialogueFirstNanos < 0) dialogueFirstNanos = now;
            long timeMs = (now - dialogueFirstNanos) / 1_000_000L;
            long positionMs = VoiceCallClient.playbackPositionMillis();
            if (positionMs > 0 && dialogueAudioStartMs < 0) dialogueAudioStartMs = timeMs - positionMs;
            int width = image.getWidth(), height = image.getHeight();
            double scale = Math.min(1.0, 960.0 / Math.max(width, height));
            int w = Math.max(1, (int) (width * scale)), h = Math.max(1, (int) (height * scale));
            java.awt.image.BufferedImage frame = new java.awt.image.BufferedImage(w, h,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int pixel = image.getPixelRGBA(x * width / w, y * height / h);
                frame.setRGB(x, y, ((pixel & 255) << 16) | (pixel & 0xff00) | ((pixel >>> 16) & 255));
            }
            String file = String.format(java.util.Locale.ROOT, "dialogue-frames/%06d.jpg", DIALOGUE_FRAMES.size());
            Path path = outputDirectory().resolve(file);
            Files.createDirectories(path.getParent());
            if (!javax.imageio.ImageIO.write(frame, "jpg", path.toFile()))
                throw new IllegalStateException("JPEG writer unavailable");
            Map<String, Object> observed = new LinkedHashMap<>();
            observed.put("expression", VoiceCallClient.currentExpression() == null ? null
                    : VoiceCallClient.currentExpression().wireName());
            observed.put("cue", VoiceCallClient.currentPlaybackCueId());
            observed.put("gesture", MaidCallExpression.activeGestureWire());
            observed.put("mouth", mouthPoseName());
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("file", file); entry.put("timeMs", timeMs); entry.put("positionMs", positionMs);
            entry.put("observed", observed);
            DIALOGUE_FRAMES.add(entry);
            dialogueLastNanos = now;
        } catch (Exception exception) {
            endDialogue("frame capture failed: " + exception);
        }
    }

    private static void writeDialogueRecording() {
        Map<String, Object> result = new LinkedHashMap<>();
        List<String> requests = localTtsFixture == null ? List.of() : localTtsFixture.dialogueRequests();
        int downloads = localTtsFixture == null ? 0 : localTtsFixture.dialogueDownloads();
        result.put("frames", DIALOGUE_FRAMES);
        result.put("audioStartMs", dialogueAudioStartMs);
        result.put("audioFile", dialogueLive ? outputDirectory().resolve("dialogue-qwen.mp3").toString()
                : System.getenv("HUHUTALK_DIALOGUE_SAMPLE_MP3"));
        result.put("audioSha256", dialogueAudio == null ? null : VoiceUploadProtocol.sha256Hex(dialogueAudio));
        String mouthTrial = System.getenv("HUHUTALK_MOUTH_TRIAL");
        result.put("mouthTrial", "A".equals(mouthTrial) || "B".equals(mouthTrial) ? mouthTrial : "H");
        if (holdDialogue()) result.put("holdSample", System.getenv("HUHUTALK_DIALOGUE_HOLD_SAMPLE"));
        if (dialogueLive) {
            result.put("model", com.huhutalk.common.voice.VoiceIds.PLUS_MODEL);
            result.put("voice", com.huhutalk.core.voice.DialogueQwenBridge.VOICE);
            result.put("qwenRequests", localTtsFixture == null ? 0 : localTtsFixture.qwenRequests());
        }
        if (holdDialogue() && !dialogueLive) result.put("qwenRequests", localTtsFixture == null ? 0 : localTtsFixture.qwenRequests());
        if (replayDialogue()) result.put("replayWave", true);
        result.put("ttsRequests", requests);
        result.put("ttsInstructions", localTtsFixture == null ? List.of() : localTtsFixture.dialogueInstructions());
        if (naturalDialogue()) {
            result.put("natural", true);
            result.put("site", naturalSite);
            result.put("llmModel", naturalModel);
            result.put("transcript", naturalTranscript());
            result.put("callTurnEvents", NATURAL_EVENTS);
        }
        result.put("cleanSingleRequest", requests.size() == 1 && (naturalDialogue() || (holdDialogue() ? HOLD_CLEAN : replayDialogue() ? "Hear you loud and clear, Master! Look, I'm waving right here!" : "1".equals(System.getenv("HUHUTALK_DIALOGUE_SOUND_TAGS"))
                ? "[clears throat]如果主人想的话，[cough]我现在去你那边也不是不行，[curious]需要我过去嘛。" : DIALOGUE_CLEAN).equals(requests.get(0))));
        result.put("audioDownloads", downloads);
        result.put("singleAudio", downloads == 1);
        result.put("playbackObserved", dialoguePlayed);
        result.put("playedAcknowledged", dialogueCompleted);
        result.put("transcriptSent", dialogueSent);
        result.put("failure", dialogueFailure);
        result.put("targetFps", 15);
        try { writeJson(outputDirectory().resolve("dialogue-recording.json"), result); }
        catch (Exception exception) { error("dialogueRecording", exception); }
    }

    private static long firstSampleAtMs() {
        if (VIDEO_IDLE_SAMPLES.isEmpty()) {
            return -1L;
        }
        Object value = VIDEO_IDLE_SAMPLES.get(0).get("atMs");
        return value instanceof Number number ? number.longValue() : -1L;
    }

    private static Map<String, Object> captureVideoIdlePoseSample(Minecraft mc) {
        if (clientMaid == null) {
            return null;
        }
        try {
            AnimatedGeoModel model = currentModel(mc, clientMaid);
            if (model == null) {
                return null;
            }
            Map<String, Object> sample = new LinkedHashMap<>();
            try (MaidMouthRenderer.Scope ignored = MaidMouthRenderer.openScope()) {
                MaidMouthRenderer.applyGecko(clientMaid, model);
                MaidVideoPose.applyGecko(clientMaid, model);
                MaidCallExpression.applyGecko(clientMaid, model);
                sample.put("atMs", elapsedMs());
                sample.put("expression", VoiceCallClient.currentExpression() == null
                        ? null : VoiceCallClient.currentExpression().wireName());
                sample.put("rightArmPosition", bonePosition(model.bones().get("RightArm")));
                sample.put("rightForeArmPosition",
                        bonePosition(model.bones().get("RightForeArm")));
                if (!model.rightHandBones().isEmpty()) {
                    // Keep parent motion separate from local arm offsets in the idle diagnostic.
                    Map<String, Object> chain = new LinkedHashMap<>();
                    for (var bone : model.rightHandBones()) {
                        String name = model.bones().entrySet().stream()
                                .filter(entry -> entry.getValue() == bone).map(Map.Entry::getKey)
                                .findFirst().orElse("#" + chain.size());
                        chain.put(name, List.of(bonePosition(bone), boneRotation(bone),
                                List.of(bone.getScaleX(), bone.getScaleY(), bone.getScaleZ())));
                    }
                    sample.put("rightHandChain", chain);
                    PoseStack handStack = new PoseStack();
                    boolean handZero = RenderUtils.prepMatrixForLocator(handStack,
                            model.rightHandBones());
                    sample.put("rightHandRelative", handZero ? null
                            : vector(handStack.last().pose().getTranslation(new Vector3f())));
                } else {
                    sample.put("rightHandRelative", null);
                }
                // 当前这一帧真实生效的视频相机位姿（相对女仆实体坐标，避免世界坐标抖动冒充镜头抖动）。
                // 相机位姿缺失时明确标 null 和来源标签，不用重新计算的骨骼样本冒充实帧相机。
                MaidVideoCamera.Pose cameraPose = MaidVideoCamera.cameraPose(clientMaid);
                if (cameraPose != null) {
                    sample.put("cameraRelativePosition", List.of(
                            cameraPose.x() - clientMaid.getX(),
                            cameraPose.y() - clientMaid.getY(),
                            cameraPose.z() - clientMaid.getZ()));
                    sample.put("cameraYaw", (double) cameraPose.yaw());
                    sample.put("cameraPitch", (double) cameraPose.pitch());
                    sample.put("cameraRoll", (double) cameraPose.roll());
                    sample.put("cameraPoseSource",
                            "actual MaidVideoCamera.cameraPose relative to maid entity");
                } else {
                    sample.put("cameraRelativePosition", null);
                    sample.put("cameraPoseSource", "camera_pose_unavailable");
                }
            }
            return sample;
        } catch (Throwable throwable) {
            error("captureVideoIdlePoseSample", throwable);
            return null;
        }
    }

    private static List<Float> bonePosition(AnimatedGeoBone bone) {
        return bone == null ? null
                : List.of(bone.getPositionX(), bone.getPositionY(), bone.getPositionZ());
    }

    private static Map<String, Object> buildVideoIdleLoopEvidence(long durationMs,
                                                                   boolean enoughSamples) {
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("source", "actual Gecko video pose recomputed on consecutive client ticks");
        probe.put("poseEvidenceSource", "manual_pose_recompute_diagnostic");
        probe.put("loopLengthNanos", PHONE_HOLD_LOOP_NANOS);
        probe.put("requiredLoops", 2.0D);
        probe.put("minimumSampledNanos", VIDEO_IDLE_MIN_SAMPLES_NANOS);
        probe.put("minimumSamples", VIDEO_IDLE_MIN_SAMPLES);
        probe.put("sampleCount", VIDEO_IDLE_SAMPLES.size());
        probe.put("durationMs", durationMs);
        probe.put("loopCount", durationMs < 0L ? 0.0D : durationMs * 1_000_000.0D
                / PHONE_HOLD_LOOP_NANOS);
        probe.put("sampleStatus", sampleStatus(durationMs, enoughSamples));
        probe.put("enoughSamples", enoughSamples);
        double handRange = rangeOf("rightHandRelative", VIDEO_IDLE_HAND_RANGE_BLOCKS);
        double armRange = rangeOf("rightArmPosition", VIDEO_IDLE_POSITION_RANGE);
        double foreArmRange = rangeOf("rightForeArmPosition", VIDEO_IDLE_POSITION_RANGE);
        // 缺失数据写 null，不把 Infinity 序列化进 JSON；null 明确表示没有可用样本。
        probe.put("handRangeBlocks", finiteOrNull(handRange));
        probe.put("rightArmPositionRange", finiteOrNull(armRange));
        probe.put("rightForeArmPositionRange", finiteOrNull(foreArmRange));
        probe.put("cameraRelativePositionRange", finiteOrNull(
                rangeOf("cameraRelativePosition", VIDEO_IDLE_POSITION_RANGE)));
        probe.put("cameraYawRange", finiteOrNull(scalarRange("cameraYaw")));
        probe.put("cameraPitchRange", finiteOrNull(scalarRange("cameraPitch")));
        probe.put("cameraRollRange", finiteOrNull(scalarRange("cameraRoll")));
        probe.put("cameraPoseSource",
                "actual MaidVideoCamera.cameraPose relative to maid entity; "
                        + "null range means the pose was unavailable");
        probe.put("handPositionRangeThresholdBlocks", VIDEO_IDLE_HAND_RANGE_BLOCKS);
        probe.put("bonePositionRangeThreshold", VIDEO_IDLE_POSITION_RANGE);
        boolean handStable = handRange <= VIDEO_IDLE_HAND_RANGE_BLOCKS;
        boolean armStable = armRange <= VIDEO_IDLE_POSITION_RANGE;
        boolean foreArmStable = foreArmRange <= VIDEO_IDLE_POSITION_RANGE;
        probe.put("handStable", handStable);
        probe.put("rightArmPositionStable", armStable);
        probe.put("rightForeArmPositionStable", foreArmStable);
        probe.put("idleLoopStable", enoughSamples && handStable && armStable && foreArmStable);
        probe.put("samples", VIDEO_IDLE_SAMPLES);
        return probe;
    }

    /** 采样结果的显式状态：完整、样本不足/超时、完全没有样本。 */
    private static String sampleStatus(long durationMs, boolean enoughSamples) {
        if (VIDEO_IDLE_SAMPLES.isEmpty() || durationMs < 0L) {
            return "missing_samples";
        }
        return enoughSamples ? "complete" : "insufficient_samples_or_timeout";
    }

    /** 把实际采样回执写到固定输出目录，checks 只引用真正存在的文件。 */
    private static void writeVideoIdleLoopEvidence() {
        videoIdleEvidenceWritten = false;
        if (videoIdleLoopProbe == null) {
            return;
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("schema", 1);
        raw.put("profile", PROFILE);
        raw.put("check", "video-idle-loop-stability");
        String sampleStatus = String.valueOf(videoIdleLoopProbe.get("sampleStatus"));
        raw.put("status", "complete".equals(sampleStatus)
                ? (Boolean.TRUE.equals(videoIdleLoopProbe.get("idleLoopStable"))
                        ? "passed" : "failed")
                : "blocked");
        raw.put("sampleStatus", sampleStatus);
        raw.put("probe", videoIdleLoopProbe);
        try {
            writeJson(outputDirectory().resolve(VIDEO_IDLE_EVIDENCE), raw);
            videoIdleEvidenceWritten = true;
        } catch (Exception exception) {
            error("writeVideoIdleLoopEvidence", exception);
        }
    }

    /** 缺失值写 null，绝不把 Infinity/NaN 序列化进回执。 */
    private static Object finiteOrNull(double value) {
        return Double.isFinite(value) ? value : null;
    }

    /** 返回某采样字段在 x/y/z 三轴上的最大跨度；缺失值视为无穷大。 */
    private static double rangeOf(String key, double missing) {
        if (VIDEO_IDLE_SAMPLES.isEmpty()) {
            return Double.POSITIVE_INFINITY;
        }
        double maxRange = 0.0D;
        for (int axis = 0; axis < 3; axis++) {
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            for (Map<String, Object> sample : VIDEO_IDLE_SAMPLES) {
                Object value = sample.get(key);
                if (!(value instanceof List<?> list) || list.size() <= axis
                        || !(list.get(axis) instanceof Number number)
                        || !Double.isFinite(number.doubleValue())) {
                    return Double.POSITIVE_INFINITY;
                }
                min = Math.min(min, number.doubleValue());
                max = Math.max(max, number.doubleValue());
            }
            maxRange = Math.max(maxRange, max - min);
        }
        return maxRange;
    }

    /** 标量采样字段（如相机 yaw/pitch）的取值范围；缺失值视为无穷大。 */
    private static double scalarRange(String key) {
        if (VIDEO_IDLE_SAMPLES.isEmpty()) {
            return Double.POSITIVE_INFINITY;
        }
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (Map<String, Object> sample : VIDEO_IDLE_SAMPLES) {
            Object value = sample.get(key);
            if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
                return Double.POSITIVE_INFINITY;
            }
            min = Math.min(min, number.doubleValue());
            max = Math.max(max, number.doubleValue());
        }
        return max - min;
    }

    private static double numberValue(Object value) {
        return value instanceof Number number ? number.doubleValue()
                : Double.POSITIVE_INFINITY;
    }

    private static void afterVideoShotAndHangup(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ticks++;
        if (ticks < 5) {
            return;
        }
        boolean sameCall = voiceCallId != null && voiceCallId.equals(videoCallId);
        SCENE.put("modeSwitchSameCallId", sameCall);
        VoiceCallClient.hangup();
        SCENE.put("hangupIssued", true);
        recordTransition("hangupIssued");
        phase = 8;
        ticks = 0;
    }

    private static void waitHangupCleanup(Minecraft mc) {
        ticks++;
        boolean inactive = !VoiceCallClient.isActive();
        int serverCount = serverCallCount();
        if ((!inactive || serverCount != 0) && ticks < CALL_TIMEOUT_TICKS) {
            return;
        }
        hangupObserved = inactive && serverCount == 0;
        SCENE.put("hangupClientInactive", inactive);
        SCENE.put("hangupServerCallCount", serverCount);
        SCENE.put("hangupObserved", hangupObserved);
        recordTransition("hangupObserved");
        if (PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        if (ticks < 15 || !uiSettled()) {
            return;
        }
        stabilizeCamera(mc, clientMaid);
        hangupProbe = capturePose(mc, clientMaid, "idle");
        PROBES.put("afterHangup", hangupProbe);
        SCENE.put("hangupProbe", hangupProbe);
        SCENE.put("hangupCameraState", cameraState(mc, clientMaid));
        itemAfterHangup = captureItemState(mc, "afterHangup", hangupProbe);
        SCENE.put("itemAfterHangup", itemAfterHangup);
        requestShot("04-after-hangup");
        phase = 9;
        ticks = 0;
    }

    private static void afterHangupShotAndRedial(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ticks++;
        if (ticks < 5) {
            return;
        }
        // 正常挂断截图之后，再发起一次真实回环，用于沿正常退出路径验证断线复位。
        SCENE.put("hangupSequenceDone", true);
        recordTransition("redialAfterHangupRequested");
        boolean dialed = VoiceCallClient.dial(stableId, NAME);
        SCENE.put("disconnectRedialRequested", dialed);
        SCENE.put("disconnectRedialErrorKey", VoiceCallClient.errorKey());
        if (!dialed) {
            SCENE.put("disconnectCheckStatus", "blocked");
            SCENE.put("disconnectNotRunReason",
                    "post-hangup real redial for the disconnect check was rejected: "
                            + VoiceCallClient.errorKey());
            blockAll("disconnect_redial_rejected", "errorKey=" + VoiceCallClient.errorKey());
            phase = 13;
            ticks = 0;
            return;
        }
        phase = 10;
        ticks = 0;
    }

    private static void waitDisconnectCallAccepted(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean listening = VoiceCallClient.isActive()
                && VoiceCallClient.status() == VoiceCallClientState.Status.ACTIVE
                && VoiceCallClient.phase() == VoiceCallState.Phase.LISTENING
                && info != null && stableId.equals(info.maidStableId())
                && info.phase() == VoiceCallState.Phase.LISTENING;
        if (listening) {
            if (!VoiceCallClient.muted()) {
                VoiceCallClient.mute(true);
            }
            boolean muteConfirmed = VoiceCallClient.muted() && info.muted();
            SCENE.put("disconnectCallMuted", muteConfirmed);
            if (!muteConfirmed) {
                if (ticks > CALL_TIMEOUT_TICKS) {
                    SCENE.put("disconnectCheckStatus", "blocked");
                    SCENE.put("disconnectNotRunReason",
                            "post-hangup loopback call did not confirm mute before the normal exit");
                    blockAll("disconnect_call_mute_not_confirmed",
                            "clientMuted=" + VoiceCallClient.muted()
                                    + " serverMuted=" + info.muted());
                    phase = 13;
                    ticks = 0;
                }
                return;
            }
            disconnectBefore = captureDisconnectBefore(mc, info);
            SCENE.put("disconnectBefore", disconnectBefore);
            recordTransition("disconnectCallListening");
            disconnectThroughNormalExit(mc);
            phase = 11;
            ticks = 0;
            return;
        }
        if (ticks > CALL_TIMEOUT_TICKS) {
            SCENE.put("disconnectCheckStatus", "blocked");
            SCENE.put("disconnectNotRunReason",
                    "post-hangup real redial never reached an active server LISTENING call");
            blockAll("disconnect_call_not_accepted", "status=" + VoiceCallClient.status()
                    + " active=" + VoiceCallClient.isActive()
                    + " server=" + (info == null ? "none" : info.phase())
                    + " error=" + VoiceCallClient.errorKey());
            phase = 13;
            ticks = 0;
        }
    }

    private static Map<String, Object> captureDisconnectBefore(
            Minecraft mc, VoiceCallSmokeBackend.CallInfo info) {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("source", "real post-hangup loopback call, captured immediately before the "
                + "normal client world-exit path");
        before.put("atMs", elapsedMs());
        before.put("callId", info.callId());
        before.put("previousVideoCallId", videoCallId);
        before.put("newCallIdAfterHangup", videoCallId == null || !videoCallId.equals(info.callId()));
        before.put("clientCallActive", VoiceCallClient.isActive());
        before.put("clientStatus", String.valueOf(VoiceCallClient.status()));
        before.put("clientPhase", VoiceCallClient.phase() == null
                ? null : VoiceCallClient.phase().name());
        before.put("clientMuted", VoiceCallClient.muted());
        before.put("clientMaidId", VoiceCallClient.maidId());
        before.put("serverCallActive", info.phase() == VoiceCallState.Phase.LISTENING);
        before.put("serverPhase", String.valueOf(info.phase()));
        before.put("serverMuted", info.muted());
        before.put("serverCallId", info.callId());
        before.put("serverStableIdMatches", stableId.equals(info.maidStableId()));
        before.put("serverCallCount", serverCallCount());
        before.put("serverPlayerCount", serverPlayerCount());
        before.put("serverRunning", serverRunning());
        before.put("levelPresent", mc.level != null);
        before.put("playerPresent", mc.player != null);
        before.put("connectionPresent", mc.getConnection() != null);
        before.put("connectionConnected", connectionConnected(mc));
        before.put("connectionIdentity", identity(mc.getConnection()));
        before.put("jvmPid", currentPid());
        before.put("driverCalledOnConnectionReset", false);
        originalConnectionIdentity = identity(mc.getConnection());
        return before;
    }

    /**
     * 沿当前游戏暂停菜单的“保存并退出到标题”客户端路径断开。
     *
     * <p>这里只调用原版客户端方法；HuhuTalk 的 VoiceCallClient.onConnectionReset 由真实的
     * ClientPlayerNetworkEvent.LoggingOut 事件处理链调用，驱动不直接调用它。</p>
     */
    private static void disconnectThroughNormalExit(Minecraft mc) {
        disconnectRequested = true;
        disconnectRequestedAtMs = elapsedMs();
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("method", "ClientLevel.disconnect() then Minecraft.disconnect(saving screen)"
                + " and TitleScreen, following the integrated-server pause menu");
        request.put("directOnConnectionResetCall", false);
        request.put("requestedAtMs", disconnectRequestedAtMs);
        boolean issued = false;
        try {
            if (mc.level != null) {
                mc.level.disconnect();
            }
            mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
            mc.setScreen(new TitleScreen());
            issued = true;
        } catch (Throwable throwable) {
            error("disconnectNormalExit", throwable);
            request.put("error", throwable.getClass().getName() + ": " + throwable.getMessage());
        }
        request.put("exitPathIssued", issued);
        SCENE.put("disconnectRequest", request);
        recordTransition("disconnectRequested");
    }

    private static void waitWorldExitCleanup(Minecraft mc) {
        ticks++;
        boolean connectionClosed = mc.getConnection() == null;
        boolean levelClosed = mc.level == null;
        boolean playerClosed = mc.player == null;
        boolean clientInactive = !VoiceCallClient.isActive();
        int serverCount = serverCallCount();
        int serverPlayers = serverPlayerCount();
        boolean serverRunning = serverRunning();
        if (server != null && !serverRunning) {
            serverStoppedObserved = true;
        }
        if (!disconnectObserved && loggingOutObserved && connectionClosed && levelClosed
                && playerClosed && clientInactive && serverCount == 0
                && (serverPlayers <= 0 || !serverRunning)) {
            disconnectObserved = true;
            disconnectAfter = disconnectAfterEvidence(mc, serverCount, serverPlayers, serverRunning);
            SCENE.put("disconnectAfter", disconnectAfter);
            recordTransition("disconnectCleanupObserved");
        }
        if (ticks < 10) {
            return;
        }
        if (!disconnectObserved) {
            if (ticks >= POST_EXIT_WAIT_TICKS) {
                SCENE.put("sameProcessReentryObserved", false);
                redialAfterReentryStatus = "unverified";
                redialAfterReentryReason = "the original real disconnect cleanup was not observed "
                        + "within " + POST_EXIT_WAIT_TICKS + " ticks; no openWorld was issued and no "
                        + "manual state was synthesized";
                REENTRY.put("failureBoundary", "original_disconnect_cleanup");
                REENTRY.put("failureDetail", redialAfterReentryReason);
                finalizeDisconnectEvidence();
                phase = 13;
                ticks = 0;
            }
            return;
        }
        if (!reentryOpenRequested) {
            // 只有原单机连接关闭且原集成服务端确实停止后，才允许打开已知隔离存档。
            if (!serverStoppedObserved || !connectionClosed || !levelClosed || !playerClosed) {
                if (ticks >= POST_EXIT_WAIT_TICKS) {
                    String detail = "openWorld was withheld because the original integrated "
                            + "connection/server did not close: serverStopped="
                            + serverStoppedObserved + " connectionClosed=" + connectionClosed
                            + " levelClosed=" + levelClosed + " playerClosed=" + playerClosed;
                    failReentry("original_connection_or_server_close", detail);
                    phase = 13;
                    ticks = 0;
                }
                return;
            }
            requestReentryOpen(mc);
            return;
        }
        if (reentryOpenFailed) {
            failReentry("world_open", "Minecraft.createWorldOpenFlows().openWorld reported a "
                    + "failure for the known isolated save" + (REENTRY.containsKey("failureDetail")
                    ? ": " + REENTRY.get("failureDetail") : ""));
            phase = 13;
            ticks = 0;
            return;
        }
        boolean newWorld = mc.player != null && mc.level != null && mc.getConnection() != null;
        if (newWorld && reentryLoggingInObserved) {
            SCENE.put("sameProcessReentryObserved", true);
            redialAfterReentryStatus = "attempting";
            redialAfterReentryReason = "same-process LoggingIn and a new connection were observed "
                    + "after openWorld; a real redial follows";
            recordTransition("sameProcessReentryObserved");
            phase = 12;
            ticks = 0;
            return;
        }
        reentryWaitTicks++;
        if (reentryWaitTicks > REENTRY_OPEN_WAIT_TICKS) {
            String detail = "openWorld was issued for the known isolated save, but no new "
                    + "LoggingIn/new connection/world appeared within " + REENTRY_OPEN_WAIT_TICKS
                    + " ticks; world=" + (mc.level != null) + " player=" + (mc.player != null)
                    + " connection=" + (mc.getConnection() != null)
                    + " loggingIn=" + reentryLoggingInObserved;
            failReentry("world_reentry_logging_in", detail);
            phase = 13;
            ticks = 0;
        }
    }

    /** 记录并发出原版 openWorld；世界名来自夹具绑定存档，且必须仍是原集成服务端加载的路径。 */
    private static void requestReentryOpen(Minecraft mc) {
        reentryOpenRequested = true;
        reentryWaitTicks = 0;
        REENTRY.put("method", "Minecraft.createWorldOpenFlows().openWorld(worldName, onFail) "
                + "after the original integrated connection and server closed");
        REENTRY.put("requestedAtMs", elapsedMs());
        REENTRY.put("jvmPid", currentPid());
        REENTRY.put("originalJvmPid", originalJvmPid);
        REENTRY.put("sameJvm", originalJvmPid > 0L && originalJvmPid == currentPid());
        Path bound = boundWorldPath();
        String worldName = bound != null
                ? bound.getFileName().toString()
                : (originalWorldPath == null ? null : Path.of(originalWorldPath).getFileName().toString());
        REENTRY.put("worldName", worldName);
        if (worldName == null || worldName.isBlank()) {
            reentryOpenFailed = true;
            REENTRY.put("openFailed", true);
            REENTRY.put("failureBoundary", "world_name");
            REENTRY.put("failureDetail", "no bound isolated save name was available");
            return;
        }
        Path expected;
        try {
            expected = mc.getLevelSource().getLevelPath(worldName).toAbsolutePath().normalize();
        } catch (Throwable throwable) {
            reentryOpenFailed = true;
            REENTRY.put("openFailed", true);
            REENTRY.put("failureBoundary", "world_path");
            REENTRY.put("failureDetail", throwable.getClass().getName() + ": "
                    + throwable.getMessage());
            return;
        }
        REENTRY.put("requestedWorldPath", expected.toString());
        REENTRY.put("originalWorldPath", originalWorldPath);
        boolean sameWorldPath = originalWorldPath != null && originalWorldPath.equals(expected.toString());
        REENTRY.put("sameWorldPath", sameWorldPath);
        if (!sameWorldPath) {
            reentryOpenFailed = true;
            REENTRY.put("openFailed", true);
            REENTRY.put("failureBoundary", "same_world_path");
            REENTRY.put("failureDetail", "the bound save path does not match the original integrated "
                    + "server world path; openWorld was not issued to avoid opening a different world");
            return;
        }
        try {
            mc.createWorldOpenFlows().openWorld(worldName, () -> {
                reentryOpenFailed = true;
                REENTRY.put("openFailed", true);
                REENTRY.put("openFailureAtMs", elapsedMs());
                REENTRY.put("failureBoundary", "world_open_onFail");
                REENTRY.put("failureDetail", "openWorld onFail callback for the known isolated save");
            });
            reentryOpenIssued = true;
            REENTRY.put("openIssued", true);
            recordTransition("reentryOpenWorldIssued");
        } catch (Throwable throwable) {
            error("reentryOpenWorld", throwable);
            reentryOpenFailed = true;
            REENTRY.put("openFailed", true);
            REENTRY.put("failureBoundary", "world_open_exception");
            REENTRY.put("failureDetail", throwable.getClass().getName() + ": "
                    + throwable.getMessage());
        }
    }

    private static Path boundWorldPath() {
        try {
            String property = System.getProperty(PROP_WORLD, "");
            return property == null || property.isBlank()
                    ? null : Path.of(property).toAbsolutePath().normalize();
        } catch (Throwable throwable) {
            error("boundWorldPath", throwable);
            return null;
        }
    }

    /** 同一进程内只有真实观察到重进世界时，才用真实 dial 记录新的 call ID。 */
    private static void redialAfterReentry(Minecraft mc) {
        ticks++;
        if (mc.player == null || mc.level == null) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                failReentry("reentry_world_disappeared",
                        "same-process re-entry disappeared before the real redial");
                phase = 13;
                ticks = 0;
            }
            return;
        }
        if (!reentryServerSetupDone) {
            if (reentryServerSetupError != null) {
                failReentry("new_server_setup", "the new integrated server failed to reinstall "
                        + "the isolated voice credential or observe the saved maid: "
                        + reentryServerSetupError);
                phase = 13;
                ticks = 0;
                return;
            }
            if (ticks > REENTRY_SERVER_SETUP_WAIT_TICKS) {
                failReentry("new_server_setup", "the new integrated server did not finish the "
                        + "credential-only setup and saved-maid observation within "
                        + REENTRY_SERVER_SETUP_WAIT_TICKS + " ticks");
                phase = 13;
                ticks = 0;
            }
            return;
        }
        if (!redialAfterReentryAttempted) {
            clientMaid = findClientMaid(mc);
            captureReentryWorldAndMaid(mc);
            if (clientMaid == null) {
                failReentry("saved_maid_not_observed",
                        "persisted isolated maid with the recorded stableId was not found on the "
                                + "client after re-entry");
                phase = 13;
                ticks = 0;
                return;
            }
            if (!reentryIdentityPassed()) {
                failReentry("saved_world_or_maid_identity", "the re-entered world/maid identity did "
                        + "not match the original save path, maid UUID and stableId (see reentry "
                        + "evidence); no real dial was issued");
                phase = 13;
                ticks = 0;
                return;
            }
            redialAfterReentryAttempted = true;
            boolean dialed = VoiceCallClient.dial(stableId, NAME);
            REENTRY.put("dialRequested", dialed);
            REENTRY.put("dialAtMs", elapsedMs());
            SCENE.put("reentryDialRequested", dialed);
            SCENE.put("reentryDialErrorKey", VoiceCallClient.errorKey());
            if (!dialed) {
                failReentry("reentry_dial_rejected", "real redial after same-process re-entry was "
                        + "rejected: " + VoiceCallClient.errorKey());
                phase = 13;
                ticks = 0;
                return;
            }
            recordTransition("reentryDialRequested");
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean listening = VoiceCallClient.isActive()
                && VoiceCallClient.status() == VoiceCallClientState.Status.ACTIVE
                && VoiceCallClient.phase() == VoiceCallState.Phase.LISTENING
                && info != null && stableId.equals(info.maidStableId())
                && info.phase() == VoiceCallState.Phase.LISTENING;
        if (listening) {
            if (!VoiceCallClient.muted()) {
                VoiceCallClient.mute(true);
                REENTRY.put("muteRequested", true);
            }
            redialAfterReentryCallId = info.callId();
            Object beforeCallId = disconnectBefore == null ? null : disconnectBefore.get("callId");
            String comparedCallId = beforeCallId instanceof String value ? value : null;
            boolean newCallId = comparedCallId != null
                    && !comparedCallId.equals(redialAfterReentryCallId);
            REENTRY.put("beforeDisconnectCallId", comparedCallId);
            REENTRY.put("redialCallId", redialAfterReentryCallId);
            REENTRY.put("newCallIdVsBeforeDisconnect", newCallId);
            REENTRY.put("maidStableIdMatchesServer", stableId.equals(info.maidStableId()));
            SCENE.put("reentryRedialCallId", redialAfterReentryCallId);
            SCENE.put("reentryRedialComparedCallId", comparedCallId);
            SCENE.put("reentryRedialNewCallId", newCallId);
            recordTransition("reentryRedialListening");
            reentryHangupIssued = true;
            VoiceCallClient.hangup();
            SCENE.put("reentryHangupIssued", true);
            recordTransition("reentryHangupIssued");
            phase = 16;
            ticks = 0;
            return;
        }
        if (ticks > CALL_TIMEOUT_TICKS) {
            failReentry("reentry_dial_listening",
                    "real redial after same-process re-entry did not reach an active server "
                            + "LISTENING call: status=" + VoiceCallClient.status()
                            + " active=" + VoiceCallClient.isActive()
                            + " server=" + (info == null ? "none" : info.phase())
                            + " error=" + VoiceCallClient.errorKey());
            phase = 13;
            ticks = 0;
        }
    }

    /** 记录客户端重进后的世界/女仆身份；服务端身份已在 setupReentryServer 记录。 */
    private static void captureReentryWorldAndMaid(Minecraft mc) {
        String clientUuid = clientMaid == null ? null : clientMaid.getUUID().toString();
        String clientStable = clientMaid instanceof StableIdProvider provider
                ? provider.getStableId() : null;
        REENTRY.put("clientMaidUuid", clientUuid);
        REENTRY.put("clientMaidStableId", clientStable);
        REENTRY.put("sameClientMaidUuid", originalMaidUuid != null
                && originalMaidUuid.toString().equals(clientUuid));
        REENTRY.put("sameClientStableId", stableId != null && stableId.equals(clientStable));
        REENTRY.put("clientMaidPosition", clientMaid == null ? null : position(clientMaid.position()));
        REENTRY.put("clientPhonePresent", clientMaid != null && PhoneHelper.hasPhone(clientMaid));
        REENTRY.put("clientWorldPath", originalWorldPath);
        REENTRY.put("clientLevelPresent", mc.level != null);
        REENTRY.put("clientConnectionPresent", mc.getConnection() != null);
    }

    /** 只有同 JVM、同存档路径、同女仆 UUID/stableId 且新服务端线程已重装凭据才允许重拨。 */
    private static boolean reentryIdentityPassed() {
        return Boolean.TRUE.equals(REENTRY.get("sameJvm"))
                && Boolean.TRUE.equals(REENTRY.get("sameWorldPath"))
                && Boolean.TRUE.equals(REENTRY.get("sameMaidUuid"))
                && Boolean.TRUE.equals(REENTRY.get("sameStableId"))
                && Boolean.TRUE.equals(REENTRY.get("differentServerIdentity"))
                && Boolean.TRUE.equals(REENTRY.get("serverCredentialReinstalled"));
    }

    /** 重拨成功后的真实挂断与两端复位，结束新通话链。 */
    private static void waitReentryHangupCleanup(Minecraft mc) {
        ticks++;
        boolean inactive = !VoiceCallClient.isActive();
        int serverCount = serverCallCount();
        boolean statusIdle = VoiceCallClient.status() == VoiceCallClientState.Status.IDLE;
        if ((!inactive || serverCount != 0 || !statusIdle) && ticks < CALL_TIMEOUT_TICKS) {
            return;
        }
        boolean reset = inactive && serverCount == 0 && statusIdle;
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("source", "observed after the real VoiceCallClient.hangup on the re-entry call");
        after.put("atMs", elapsedMs());
        after.put("hangupIssued", reentryHangupIssued);
        after.put("clientCallInactive", inactive);
        after.put("clientStatus", String.valueOf(VoiceCallClient.status()));
        after.put("clientPhase", VoiceCallClient.phase() == null
                ? null : VoiceCallClient.phase().name());
        after.put("clientMuted", VoiceCallClient.muted());
        after.put("serverCallCount", serverCount);
        after.put("serverCleanup", serverCount == 0);
        after.put("serverPlayerCount", serverPlayerCount());
        after.put("serverRunning", serverRunning());
        after.put("maidStableId", stableId);
        after.put("maidUuid", serverMaid == null ? null : serverMaid.getUUID().toString());
        after.put("reset", reset);
        REENTRY.put("afterHangup", after);
        REENTRY.put("afterHangupReset", reset);
        SCENE.put("reentryAfterHangup", after);
        SCENE.put("reentryHangupObserved", reset);
        redialAfterReentryStatus = reset ? "verified" : "failed";
        redialAfterReentryReason = reset
                ? "real redial after same-process re-entry reached a new server call ID, then a "
                + "real hangup returned the client and the new integrated server to reset"
                : "real redial after same-process re-entry was accepted, but the real hangup did "
                + "not return both ends to reset within " + CALL_TIMEOUT_TICKS + " ticks";
        recordTransition("reentryHangupObserved");
        finalizeDisconnectEvidence();
        phase = 13;
        ticks = 0;
    }

    private static void failReentry(String boundary, String detail) {
        redialAfterReentryStatus = "failed";
        redialAfterReentryReason = detail;
        REENTRY.put("failureBoundary", boundary);
        REENTRY.put("failureDetail", detail);
        recordTransition("reentryFailed:" + boundary);
        finalizeDisconnectEvidence();
    }

    private static void recordServerDisconnectState(MinecraftServer current) {
        try {
            int players = current.getPlayerList().getPlayers().size();
            int calls = VoiceCallSmokeBackend.serverCallCount(current);
            boolean running = current.isRunning();
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("atMs", elapsedMs());
            snapshot.put("serverPlayerCount", players);
            snapshot.put("serverCallCount", calls);
            snapshot.put("serverRunning", running);
            // 重进后新服务端仍会 tick；保留原服务端断线清理的最后一帧，不覆盖旧证据。
            if (!reentryOpenRequested || !disconnectObserved) {
                SCENE.put("serverDisconnectLastTick", snapshot);
            }
            if (!running) {
                serverStoppedObserved = true;
            }
            if (players == 0 && calls == 0) {
                SCENE.put("serverCleanupTickObserved", true);
                SCENE.put("serverCleanupTickAtMs", elapsedMs());
            }
        } catch (Throwable throwable) {
            error("serverDisconnectState", throwable);
        }
    }

    private static Map<String, Object> disconnectAfterEvidence(Minecraft mc, int serverCount,
                                                               int serverPlayers,
                                                               boolean serverRunning) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("source", "observed after the real normal client world-exit path");
        after.put("atMs", elapsedMs());
        after.put("loggingOutObserved", loggingOutObserved);
        after.put("loggingOutAtMs", loggingOutAtMs);
        after.put("connectionClosed", mc.getConnection() == null);
        after.put("levelClosed", mc.level == null);
        after.put("playerClosed", mc.player == null);
        after.put("clientCallActive", VoiceCallClient.isActive());
        after.put("clientCallInactive", !VoiceCallClient.isActive());
        after.put("clientStatus", String.valueOf(VoiceCallClient.status()));
        after.put("clientPhase", VoiceCallClient.phase() == null
                ? null : VoiceCallClient.phase().name());
        after.put("clientMuted", VoiceCallClient.muted());
        after.put("serverCallCount", serverCount);
        after.put("serverPlayerCount", serverPlayers);
        after.put("serverRunning", serverRunning);
        after.put("serverStoppedObserved", serverStoppedObserved);
        after.put("serverCleanup", serverCount == 0
                && (serverPlayers <= 0 || !serverRunning));
        after.put("driverCalledOnConnectionReset", false);
        after.put("clientResetSource", "real ClientPlayerNetworkEvent.LoggingOut dispatched "
                + "HuhuTalk ClientCacheEvents.onPlayerLogout -> VoiceCallClient.onConnectionReset");
        return after;
    }

    private static void finalizeDisconnectEvidence() {
        if (disconnectFinalized) {
            return;
        }
        disconnectFinalized = true;
        boolean serverRunning = serverRunning();
        if (server != null && !serverRunning) {
            serverStoppedObserved = true;
        }
        Minecraft mc = Minecraft.getInstance();
        // 原断线清理快照必须保留：重进后新服务端/新玩家会让当前状态看起来不再是“已清理”。
        if (disconnectAfter == null) {
            disconnectAfter = disconnectAfterEvidence(mc, serverCallCount(), serverPlayerCount(),
                    serverRunning);
        }
        SCENE.put("disconnectAfter", disconnectAfter);
        SCENE.put("sameProcessReentryObserved", redialAfterReentryAttempted
                || Boolean.TRUE.equals(SCENE.get("sameProcessReentryObserved")));
        SCENE.put("reentryRedialStatus", redialAfterReentryStatus);
        SCENE.put("reentryRedialCallId", redialAfterReentryCallId);
        SCENE.put("reentryRedialReason", redialAfterReentryReason);
        boolean reentryPassed = reentryEvidencePassed();
        SCENE.put("reentry", REENTRY);
        SCENE.put("reentryPassed", reentryPassed);
        SCENE.put("reentryCheckStatus", reentryPassed ? "passed"
                : (reentryOpenRequested ? "failed" : "blocked"));
        SCENE.put("reentryFailureBoundary", REENTRY.get("failureBoundary"));
        SCENE.put("reentryFailureDetail", REENTRY.get("failureDetail"));
        boolean passed = disconnectEvidencePassed();
        SCENE.put("disconnectCheckStatus",
                passed ? "passed" : (disconnectRequested ? "failed" : "blocked"));
        SCENE.put("disconnectNotRunReason", passed ? null : disconnectFailureReason());
        recordTransition("disconnectFinalized");
    }

    private static boolean reentryEvidencePassed() {
        return Boolean.TRUE.equals(REENTRY.get("openIssued"))
                && Boolean.TRUE.equals(REENTRY.get("loggingInObserved"))
                && Boolean.TRUE.equals(REENTRY.get("differentConnectionIdentity"))
                && Boolean.TRUE.equals(REENTRY.get("sameJvm"))
                && Boolean.TRUE.equals(REENTRY.get("sameWorldPath"))
                && Boolean.TRUE.equals(REENTRY.get("sameMaidUuid"))
                && Boolean.TRUE.equals(REENTRY.get("sameStableId"))
                && Boolean.TRUE.equals(REENTRY.get("serverCredentialReinstalled"))
                && Boolean.TRUE.equals(REENTRY.get("dialRequested"))
                && Boolean.TRUE.equals(REENTRY.get("newCallIdVsBeforeDisconnect"))
                && Boolean.TRUE.equals(REENTRY.get("afterHangupReset"))
                && "verified".equals(redialAfterReentryStatus);
    }

    private static boolean disconnectEvidencePassed() {
        return hangupActualPassed()
                && disconnectBefore != null
                && Boolean.TRUE.equals(disconnectBefore.get("connectionConnected"))
                && Boolean.TRUE.equals(disconnectBefore.get("clientCallActive"))
                && Boolean.TRUE.equals(disconnectBefore.get("serverCallActive"))
                && loggingOutObserved
                && disconnectAfter != null
                && Boolean.TRUE.equals(disconnectAfter.get("connectionClosed"))
                && Boolean.TRUE.equals(disconnectAfter.get("clientCallInactive"))
                && Boolean.TRUE.equals(disconnectAfter.get("serverCleanup"))
                && !Boolean.TRUE.equals(disconnectAfter.get("driverCalledOnConnectionReset"));
    }

    private static String disconnectFailureReason() {
        if (!disconnectRequested) {
            return "the normal client world-exit path was not requested";
        }
        if (disconnectBefore == null) {
            return "no active post-hangup loopback call was captured before the exit";
        }
        if (!loggingOutObserved) {
            return "ClientPlayerNetworkEvent.LoggingOut was not observed";
        }
        if (disconnectAfter == null) {
            return "post-disconnect cleanup snapshot is missing";
        }
        if (!Boolean.TRUE.equals(disconnectAfter.get("connectionClosed"))) {
            return "client connection was still present after the exit";
        }
        if (!Boolean.TRUE.equals(disconnectAfter.get("clientCallInactive"))) {
            return "client call state was still active after the exit";
        }
        if (!Boolean.TRUE.equals(disconnectAfter.get("serverCleanup"))) {
            return "server call state was not observed clean after the exit";
        }
        return "real disconnect evidence is incomplete";
    }

    // ------------------------------------------------------------------
    // 服务端准备
    // ------------------------------------------------------------------

    private static void setupServer(MinecraftServer current, ServerPlayer player) {
        VoiceCallSmokeBackend.installFakeCredentials();
        fakeCredentialReady = VoiceCallSmokeBackend.trueCheck("fakeCredentialInjected");
        startLocalTtsAdapters(current);
        ServerLevel level = player.serverLevel();
        level.setDayTime(6000L);
        level.setWeatherParameters(6000, 0, false, false);
        current.setDifficulty(Difficulty.PEACEFUL, true);

        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();

        EntityMaid maid = new EntityMaid(level);
        maid.setPos(px, py, pz + 3.0D);
        maid.setTame(true, true);
        maid.setOwnerUUID(player.getUUID());
        maid.setPersistenceRequired();
        maid.setCustomName(Component.literal(NAME));
        maid.setCustomNameVisible(false);
        maid.setModelId(MODEL_ID);
        maid.setNoAi(true);
        maid.setNoGravity(true);
        maid.setInSittingPose(false);
        maid.setDeltaMovement(Vec3.ZERO);
        // 真实配饰槽必须在 addFreshEntity 之前写入：TLM 在开始追踪时用
        // MaidTrackEvent 全量同步 getSyncClientBauble，晚写会赶不上这次快照。
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        // 真实服务端主手装备：同一女仆、同一库存条目，用于验证持机时只画手机、挂断后恢复。
        maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(DISTINCT_MAIN_HAND_ITEM));
        level.addFreshEntity(maid);
        maid.setYRot(180.0F);
        maid.setYHeadRot(180.0F);
        maid.setYBodyRot(180.0F);
        maid.setDeltaMovement(Vec3.ZERO);
        serverMaid = maid;
        maid.getAiChatManager().llmSite = "aliyun";
        stableId = MaidStableIdHelper.getOrCreateStableId(maid);
        if (stableId == null || stableId.isBlank()) {
            throw new IllegalStateException("isolated maid stableId is blank");
        }
        originalMaidUuid = maid.getUUID();
        originalServerIdentity = identity(current);
        originalWorldPath = current.getWorldPath(LevelResource.ROOT)
                .toAbsolutePath().normalize().toString();
        originalJvmPid = currentPid();
        SCENE.put("originalMaidEntityUuid", originalMaidUuid.toString());
        SCENE.put("originalServerIdentity", originalServerIdentity);
        SCENE.put("originalWorldPath", originalWorldPath);
        SCENE.put("jvmPid", originalJvmPid);
        VoiceConversationSmokeBackend.installMockLlm(current, maid, player, stableId);
        SCENE.put("mockLlmInstalled", VoiceConversationSmokeBackend.llmInstalled());
        SCENE.put("localTtsInjected", VoiceCallSmokeBackend.localTtsInjected());
        SCENE.put("probeMp3Bytes", probeMp3 == null ? 0 : probeMp3.length);
        SCENE.put("probeMp3Sha256", probeHash);

        String dimension = level.dimension().location().toString();
        MaidContactBook.get(current).markOnline(stableId, NAME, dimension,
                level.getGameTime(), player.getUUID().toString());

        for (EntityMaid other : level.getEntitiesOfClass(EntityMaid.class,
                maid.getBoundingBox().inflate(24.0D))) {
            if (other != maid) {
                other.teleportTo(other.getX() + 64.0D, other.getY(), other.getZ());
                other.setDeltaMovement(Vec3.ZERO);
            }
        }

        player.setNoGravity(true);
        player.setDeltaMovement(Vec3.ZERO);
        player.setGameMode(GameType.SPECTATOR);
        player.teleportTo(px, py, pz);
        player.setYRot(0.0F);
        player.setXRot(10.0F);
        player.setYHeadRot(0.0F);
        player.setDeltaMovement(Vec3.ZERO);
    }

    /**
     * 新集成服务器的最小装配：只重装隔离假语音凭据，并只读观察存档里原有的女仆。
     *
     * <p>不创建女仆、不改 UUID/stableId、不调用正式登录逻辑，也不接管 TTS 或正式网络。</p>
     */
    private static boolean setupReentryServer(MinecraftServer current, ServerPlayer player) {
        VoiceCallSmokeBackend.installFakeCredentials();
        fakeCredentialReady = VoiceCallSmokeBackend.trueCheck("fakeCredentialInjected");
        boolean credentials = fakeCredentialReady
                && VoiceCallSmokeBackend.fakeCredentialInjected();
        String serverWorldPath = current.getWorldPath(LevelResource.ROOT)
                .toAbsolutePath().normalize().toString();
        String serverIdentity = identity(current);
        REENTRY.put("newServerIdentity", serverIdentity);
        REENTRY.put("originalServerIdentity", originalServerIdentity);
        REENTRY.put("differentServerIdentity", originalServerIdentity != null
                && !originalServerIdentity.equals(serverIdentity));
        REENTRY.put("newServerWorldPath", serverWorldPath);
        REENTRY.put("originalWorldPath", originalWorldPath);
        REENTRY.put("sameWorldPath", originalWorldPath != null
                && originalWorldPath.equals(serverWorldPath));
        REENTRY.put("newServerLevelName", current.getWorldData().getLevelName());
        REENTRY.put("jvmPid", currentPid());
        REENTRY.put("originalJvmPid", originalJvmPid);
        REENTRY.put("sameJvm", originalJvmPid > 0L && originalJvmPid == currentPid());
        REENTRY.put("serverCredentialReinstalled", credentials);

        EntityMaid savedMaid = null;
        for (ServerLevel level : current.getAllLevels()) {
            if (originalMaidUuid != null) {
                Entity entity = level.getEntity(originalMaidUuid);
                if (entity instanceof EntityMaid maid) {
                    savedMaid = maid;
                    break;
                }
            }
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof EntityMaid maid && maid instanceof StableIdProvider provider
                        && stableId != null && stableId.equals(provider.getStableId())) {
                    savedMaid = maid;
                    break;
                }
            }
            if (savedMaid != null) {
                break;
            }
        }
        REENTRY.put("savedMaidFound", savedMaid != null);
        if (savedMaid == null) {
            // 玩家刚登录时实体表可能还没装好；由有界客户端等待继续重试，不在这里伪造女仆。
            return false;
        }
        serverMaid = savedMaid;
        String savedStableId = savedMaid instanceof StableIdProvider provider
                ? provider.getStableId() : null;
        REENTRY.put("savedMaidUuid", savedMaid.getUUID().toString());
        REENTRY.put("savedMaidStableId", savedStableId);
        REENTRY.put("sameMaidUuid", originalMaidUuid != null
                && originalMaidUuid.equals(savedMaid.getUUID()));
        REENTRY.put("sameStableId", stableId != null && stableId.equals(savedStableId));
        REENTRY.put("savedMaidPhonePresent", PhoneHelper.hasPhone(savedMaid));
        REENTRY.put("savedMaidPosition", position(savedMaid.position()));
        REENTRY.put("note", "the new integrated server only reinstalls the isolated fake voice "
                + "credential and observes the saved maid; no maid is created and no UUID/stableId "
                + "is reassigned");
        return true;
    }

    /** 从输出目录或同批 voice-v1-cloud-probe 读取既有 probe.mp3，并启动 127.0.0.1 TTS。 */
    private static void startLocalTtsAdapters(MinecraftServer server) {
        try {
            Path path = probePath();
            if (path == null || !Files.isRegularFile(path)) {
                throw new IllegalStateException("probe.mp3 missing");
            }
            probeMp3 = Files.readAllBytes(path);
            probeHash = VoiceUploadProtocol.sha256Hex(probeMp3);
            localTtsFixture = VoiceCallSmokeBackend.startLocalTtsFixture(probeMp3);
            localTtsClient = VoiceCallSmokeBackend.newLoopbackTtsClient(localTtsFixture);
            VoiceCallSmokeBackend.installLocalTts(server, localTtsClient);
        } catch (Throwable throwable) {
            error("startLocalTtsAdapters", throwable);
            throw new IllegalStateException("local TTS fixture preparation failed", throwable);
        }
    }

    private static Path probePath() {
        Path direct = outputDirectory().resolve("probe.mp3");
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        Path parent = outputDirectory().getParent();
        Path fallback = parent == null ? null
                : parent.resolve("voice-v1-cloud-probe").resolve("probe.mp3");
        return fallback != null && Files.isRegularFile(fallback) ? fallback : direct;
    }

    /** 恢复服务端本地适配器；重复调用幂等。 */
    private static void restoreServerAdapters(MinecraftServer current) {
        if (current == null) {
            return;
        }
        try {
            VoiceConversationSmokeBackend.restoreMockLlm(current);
        } catch (Throwable throwable) {
            error("restoreMockLlm", throwable);
        }
        try {
            VoiceCallSmokeBackend.restoreLocalTts(current);
        } catch (Throwable throwable) {
            error("restoreLocalTts", throwable);
        }
        try {
            VoiceCallSmokeBackend.restoreFakeCredentials();
        } catch (Throwable throwable) {
            error("restoreFakeCredentials", throwable);
        }
    }

    /**
     * 夹具兜底：把服务端槽位 0 的实际手机副本按 TLM 增量协议同步给当前跟踪玩家。
     *
     * <p>只有槽位确有物品时才发包；不是替客户端伪造配饰，也不改变正常全量同步路径。</p>
     */
    private static void requestPhoneFallbackSync() {
        VoiceCallSmokeBackend.requestServer(current -> {
            EntityMaid maid = serverMaid;
            if (maid == null) {
                return;
            }
            ItemStack phone = maid.getMaidBauble().getStackInSlot(0).copy();
            if (phone.isEmpty()) {
                return;
            }
            PacketDistributor.sendToPlayersTrackingEntity(maid,
                    SyncBaublePackage.partialSync(maid.getId(), 0, phone));
        });
    }

    private static VoiceCallSmokeBackend.CallInfo serverCallInfo(Minecraft mc) {
        if (server == null || mc.player == null) {
            return null;
        }
        return VoiceCallSmokeBackend.callInfo(server, mc.player.getUUID());
    }

    private static int serverCallCount() {
        return server == null ? -1 : VoiceCallSmokeBackend.serverCallCount(server);
    }

    private static int serverPlayerCount() {
        try {
            return server == null ? -1 : server.getPlayerList().getPlayers().size();
        } catch (Throwable throwable) {
            error("serverPlayerCount", throwable);
            return -1;
        }
    }

    private static boolean serverRunning() {
        try {
            return server != null && server.isRunning();
        } catch (Throwable throwable) {
            error("serverRunning", throwable);
            return false;
        }
    }

    private static boolean connectionConnected(Minecraft mc) {
        try {
            return mc.getConnection() != null
                    && mc.getConnection().getConnection().isConnected();
        } catch (Throwable throwable) {
            error("connectionConnected", throwable);
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 页面、相机与探针
    // ------------------------------------------------------------------

    private static boolean showPage(Object page) {
        try {
            if (!PhoneOverlay.isVisible()) {
                PhoneOverlay.toggle();
            }
            if (page instanceof VoiceCallPage voice) {
                PhoneOverlay.pushPage(voice);
            } else if (page instanceof VideoCallPage video) {
                PhoneOverlay.pushPage(video);
            } else {
                return false;
            }
            return PhoneOverlay.getCurrentPage() == page;
        } catch (Throwable throwable) {
            error("showPage", throwable);
            return false;
        }
    }

    /**
     * 按女仆 body yaw 取实际右前斜侧第三人称机位，并把镜头光心放在实际头部高度。
     *
     * <p>旧实现固定使用全局 +X/+Z，而女仆朝向 -Z 时 +Z 是背后，实际得到右后方机位；
     * 这里改用 body yaw 的水平正向 {@code [-sin,cos]} 与右向 {@code [-forwardZ,forwardX]}，
     * 相对当前女仆取景。只改调试驱动的观察机位；女仆朝向、动画角度、模型和正式默认
     * 画质/相机都不改。</p>
     */
    private static void stabilizeCamera(Minecraft mc, EntityMaid maid) {
        if (mc.player == null || maid == null) {
            return;
        }
        double bodyYawRad = Math.toRadians(maid.yBodyRot);
        double forwardX = -Math.sin(bodyYawRad);
        double forwardZ = Math.cos(bodyYawRad);
        double rightX = -forwardZ;
        double rightZ = forwardX;
        double cameraX = maid.getX() + rightX * OBLIQUE_SIDE_OFFSET
                + forwardX * OBLIQUE_FORWARD_OFFSET;
        double cameraZ = maid.getZ() + rightZ * OBLIQUE_SIDE_OFFSET
                + forwardZ * OBLIQUE_FORWARD_OFFSET;
        // 镜头光心围绕实际头部高度：以女仆包围盒高度估算脸/头中心，再略高一点。
        double headY = maid.getY() + maid.getBbHeight() * HEAD_HEIGHT_FACTOR;
        double eyeY = headY + Math.max(0.05D,
                maid.getBbHeight() * CAMERA_EYE_ABOVE_HEAD_FACTOR);
        // 本地观察玩家是相机实体，其眼高决定实际镜头 Y；允许其脚部位置低于地面。
        double cameraY = eyeY - mc.player.getEyeHeight();
        mc.player.setPos(cameraX, cameraY, cameraZ);
        mc.player.setDeltaMovement(Vec3.ZERO);
        double dx = maid.getX() - cameraX;
        double dz = maid.getZ() - cameraZ;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
        double targetY = headY;
        float pitch = (float) (-Mth.atan2(targetY - eyeY, horizontal) * (180.0D / Math.PI));
        mc.player.setYRot(yaw);
        mc.player.setXRot(pitch);
        mc.player.setYHeadRot(yaw);
        if (mc.getCameraEntity() != mc.player) {
            mc.setCameraEntity(mc.player);
        }
    }

    private static EntityMaid findClientMaid(Minecraft mc) {
        if (mc.level == null || stableId == null) {
            return null;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof EntityMaid maid && entity instanceof StableIdProvider provider
                    && stableId.equals(provider.getStableId())) {
                return maid;
            }
        }
        return null;
    }

    private static AnimatedGeoModel currentModel(Minecraft mc, EntityMaid maid) {
        if (mc == null || maid == null) {
            return null;
        }
        var renderer = mc.getEntityRenderDispatcher().getRenderer(maid);
        if (renderer instanceof EntityMaidRenderer wrapper) {
            GeckoEntityMaidRenderer<Mob> gecko =
                    ((EntityMaidVideoRendererAccessor) wrapper).huhutalk$geckoEntityMaidRenderer();
            if (gecko == null) {
                return null;
            }
            var info = CustomPackLoader.MAID_MODELS.getInfo(maid.getModelId());
            if (info.isEmpty() || !info.get().isGeckoModel()) {
                return null;
            }
            var animatable = gecko.getAnimatableEntity(maid);
            if (animatable == null) {
                return null;
            }
            animatable.setMaidInfo(info.get());
            return animatable.getCurrentModel();
        }
        if (renderer instanceof GeoReplacedEntityRenderer replaced) {
            var animatable = replaced.getAnimatableEntity(maid);
            return animatable == null ? null : animatable.getCurrentModel();
        }
        return null;
    }

    /**
     * 只在临时 scope 内按正式渲染调用顺序手动复算姿势并读取骨骼/挂点，供诊断。
     *
     * <p>这不是渲染回调捕获：复算结果不能写成“渲染路径已捕获”。实际第三人称画面来自
     * 独立的 {@link RenderFrameEvent.Post} 截图，实际模型绑定与通话状态也分别记录。</p>
     */
    private static Map<String, Object> capturePose(Minecraft mc, EntityMaid maid, String expected) {
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("expectedMode", expected);
        probe.put("atMs", elapsedMs());
        // 证据来源边界：以下骨骼旋转、挂点矩阵和 phoneInUse 都是本 tick 手动复算的诊断值。
        probe.put("poseEvidenceSource", "manual_pose_recompute_diagnostic");
        probe.put("poseRecomputed", true);
        probe.put("diagnosticOnly", true);
        probe.put("capturedByRenderCallback", false);
        probe.put("renderedFrameCaptured", false);
        probe.put("actualWorldScreenshot", false);
        probe.put("evidenceNote", "bone rotations and locator matrices were recomputed by invoking "
                + "MaidMouthRenderer.applyGecko + MaidVideoPose.applyGecko + "
                + "MaidCallExpression.applyGecko inside a temporary Scope; they were NOT captured "
                + "from the render callback. Actual frames are separate RenderFrameEvent.Post PNGs; "
                + "actual model availability and call state are recorded independently below.");
        if (maid == null) {
            probe.put("modelAvailable", false);
            probe.put("error", "client maid missing");
            return probe;
        }
        AnimatedGeoModel model;
        try {
            model = currentModel(mc, maid);
        } catch (Throwable throwable) {
            error("currentModel", throwable);
            probe.put("modelAvailable", false);
            probe.put("error", throwable.getClass().getName());
            return probe;
        }
        if (model == null) {
            probe.put("modelAvailable", false);
            probe.put("error", "no AnimatedGeoModel for " + maid.getModelId());
            return probe;
        }
        probe.put("modelAvailable", true);
        probe.put("modelId", maid.getModelId());
        probe.put("actualModelBinding", true);
        probe.put("page", PhoneOverlay.getCurrentPage() == null
                ? "none" : PhoneOverlay.getCurrentPage().getClass().getSimpleName());
        probe.put("callStatus", String.valueOf(VoiceCallClient.status()));
        probe.put("callActive", VoiceCallClient.isActive());
        probe.put("callMuted", VoiceCallClient.muted());
        probe.put("callMaidId", VoiceCallClient.maidId());
        VoiceCallSmokeBackend.CallInfo actualInfo = serverCallInfo(mc);
        probe.put("actualServerPhase", actualInfo == null ? null : String.valueOf(actualInfo.phase()));
        probe.put("actualServerMuted", actualInfo != null && actualInfo.muted());
        probe.put("actualCallEvidence", "client VoiceCallClient state + server VoiceCallSmokeBackend STATE");
        VoiceExpression.Visual expression = VoiceCallClient.currentExpression();
        probe.put("expression", expression == null ? null : expression.wireName());
        probe.put("expressionVisible", expression != null);
        Optional<LipSyncController.MouthPose> lipPose = MaidLipSyncManager.poseIfPresent(stableId);
        probe.put("lipSyncSourcePresent", lipPose.isPresent());
        probe.put("mouthPose", lipPose.map(Enum::name).orElse("NONE"));
        MouthPoseSelector.Selection<AnimatedGeoBone> mouthSelection = lipPose
                .map(pose -> MouthPoseSelector.selectForModel(model.bones(), pose,
                        maid.getModelId()))
                .orElse(null);
        AnimatedGeoBone mouthBone = mouthSelection == null
                ? null : mouthSelection.target().bone();
        probe.put("mouthBone", mouthBone == null ? null : mouthSelection.target().boneName());
        probe.put("mouthBoneFallback", mouthSelection != null && mouthSelection.fallback());
        probe.put("mouthBoneSelectionSource", "MouthPoseSelector.selectForModel(modelId) "
                + "matches the video offscreen pass; actual frames are the separate "
                + "video-page screenshots");
        boolean mouthHiddenBefore = mouthBone != null && mouthBone.isHidden();
        boolean mouthCubesHiddenBefore = mouthBone != null && mouthBone.cubesAreHidden();
        float mouthScaleBefore = mouthBone == null ? 0.0F : mouthBone.getScaleY();
        try (MaidMouthRenderer.Scope ignored = MaidMouthRenderer.openScope()) {
            MaidMouthRenderer.applyGecko(maid, model);
            MaidVideoPose.applyGecko(maid, model);
            boolean hiddenBefore = mouthBone != null && mouthBone.isHidden();
            boolean cubesHiddenBefore = mouthBone != null && mouthBone.cubesAreHidden();
            float scaleBefore = mouthBone == null ? 0.0F : mouthBone.getScaleY();
            probe.put("mouthBoneHiddenBeforeExpression", hiddenBefore);
            probe.put("mouthBoneCubesHiddenBeforeExpression", cubesHiddenBefore);
            probe.put("mouthBoneScaleYBeforeExpression", mouthBone == null ? null : scaleBefore);
            AnimatedGeoBone leftArmBone = model.bones().get("LeftArm");
            AnimatedGeoBone leftForeArmBone = model.bones().get("LeftForeArm");
            List<Float> leftArmBeforeExpression = boneRotation(leftArmBone);
            List<Float> leftForeArmBeforeExpression = boneRotation(leftForeArmBone);
            Map<String, Float> lashBefore = new LinkedHashMap<>();
            for (String side : List.of("Left", "Right")) {
                AnimatedGeoBone lash = model.bones().get(side + "Eyebrow");
                lashBefore.put(side, lash == null ? null : lash.getPositionY());
            }
            MaidCallExpression.applyGecko(maid, model);
            Map<String, Float> lashAfter = new LinkedHashMap<>();
            for (String side : List.of("Left", "Right")) {
                AnimatedGeoBone lash = model.bones().get(side + "Eyebrow");
                lashAfter.put(side, lash == null ? null : lash.getPositionY());
            }
            probe.put("lashPositionYBeforeExpression", lashBefore);
            probe.put("lashPositionYAfterExpression", lashAfter);
            Map<String, Object> mouthSubtrees = new LinkedHashMap<>();
            for (String name : List.of("xiao", "weixiao", "jingya", "kongju")) {
                AnimatedGeoBone root = model.bones().get(name);
                if (root != null) {
                    mouthSubtrees.put(name, Map.of("hidden", root.isHidden(),
                            "cubesHidden", root.cubesAreHidden(),
                            "childrenHidden", root.childBonesAreHiddenToo()));
                }
            }
            probe.put("mouthRootSubtreesAfterExpression", mouthSubtrees);
            List<Float> leftArmAfterExpression = boneRotation(leftArmBone);
            List<Float> leftForeArmAfterExpression = boneRotation(leftForeArmBone);
            probe.put("leftArmRotationBeforeExpression", leftArmBeforeExpression);
            probe.put("leftArmRotationAfterExpression", leftArmAfterExpression);
            probe.put("leftArmUnchangedByExpression",
                    sameBoneRotation(leftArmBeforeExpression, leftArmAfterExpression));
            probe.put("leftForeArmRotationBeforeExpression", leftForeArmBeforeExpression);
            probe.put("leftForeArmRotationAfterExpression", leftForeArmAfterExpression);
            probe.put("leftForeArmUnchangedByExpression",
                    sameBoneRotation(leftForeArmBeforeExpression, leftForeArmAfterExpression));

            if (mouthBone != null) {
                boolean hiddenAfter = mouthBone.isHidden();
                boolean cubesHiddenAfter = mouthBone.cubesAreHidden();
                float scaleAfter = mouthBone.getScaleY();
                probe.put("mouthBoneHiddenAfterExpression", hiddenAfter);
                probe.put("mouthBoneCubesHiddenAfterExpression", cubesHiddenAfter);
                probe.put("mouthBoneScaleYAfterExpression", scaleAfter);
                probe.put("mouthBoneUnchangedByExpression",
                        hiddenBefore == hiddenAfter
                                && cubesHiddenBefore == cubesHiddenAfter
                                && Float.compare(scaleBefore, scaleAfter) == 0);
            } else {
                probe.put("mouthBoneUnchangedByExpression", false);
            }
            putRotation(probe, "head", firstBone(model.bones(), "Head", "MHead", "AllHead"));
            putRotation(probe, "leftArm", model.bones().get("LeftArm"));
            putRotation(probe, "leftForeArm", model.bones().get("LeftForeArm"));
            probe.put("rightEyelidScaleY", boneScaleY(model.bones().get("RightEyelid")));
            probe.put("leftEyelidScaleY", boneScaleY(model.bones().get("LeftEyelid")));
            AnimatedGeoBone smileBone = model.bones().get("xiao");
            probe.put("smile1Bone", smileBone == null ? null : "xiao");
            probe.put("smile1CubesHidden", smileBone == null ? null : smileBone.cubesAreHidden());

            probe.put("phoneInUse", PhoneInHandLayer.isUsingPhone(maid, model));
            putRotation(probe, "rightArm", model.bones().get("RightArm"));
            putRotation(probe, "rightForeArm", model.bones().get("RightForeArm"));
            putRotation(probe, "rightHand", model.bones().get("RightHand"));

            PoseStack handStack = new PoseStack();
            boolean handZero = model.rightHandBones().isEmpty()
                    || RenderUtils.prepMatrixForLocator(handStack, model.rightHandBones());
            PoseStack headStack = new PoseStack();
            boolean headZero = model.headBones().isEmpty()
                    || RenderUtils.prepMatrixForLocator(headStack, model.headBones());
            probe.put("handBoneCount", model.rightHandBones().size());
            probe.put("headBoneCount", model.headBones().size());
            probe.put("attachWritable", !model.rightHandBones().isEmpty() && !handZero);
            probe.put("headWritable", !model.headBones().isEmpty() && !headZero);
            if (!handZero && !headZero) {
                Matrix4f handMatrix = new Matrix4f(handStack.last().pose());
                Matrix4f headMatrix = new Matrix4f(headStack.last().pose());
                Vector3f hand = handMatrix.getTranslation(new Vector3f());
                Vector3f head = headMatrix.getTranslation(new Vector3f());
                MaidVideoCamera.Pose cameraPose = MaidVideoCamera.cameraPose(maid);
                if (cameraPose != null) {
                    probe.put("opticalWorld", List.of(cameraPose.x(), cameraPose.y(), cameraPose.z()));
                    probe.put("cameraYaw", cameraPose.yaw());
                    probe.put("cameraPitch", cameraPose.pitch());
                    probe.put("cameraRoll", cameraPose.roll());
                    probe.put("cameraDefaultYaw", cameraPose.defaultYaw());
                    probe.put("cameraDefaultPitch", cameraPose.defaultPitch());
                    var offsets = VoiceCallClient.videoCameraAngles(stableId);
                    probe.put("cameraOffsets", List.of(offsets.pitch(), offsets.yaw(), offsets.roll()));
                    probe.put("opticalFaceDistance", cameraPose.opticalFaceDistance());
                    probe.put("faceAlignmentCosine", cameraPose.faceAlignmentCosine());
                    probe.put("opticalMetricSource", "actual captured video camera pose, world coordinates");
                }
                int shoulderIndex = model.rightHandBones().indexOf(model.bones().get("RightArm"));
                int elbowIndex = model.rightHandBones().indexOf(model.bones().get("RightForeArm"));
                if (shoulderIndex >= 0) {
                    PoseStack shoulderStack = new PoseStack();
                    RenderUtils.prepMatrixForLocator(shoulderStack, model.rightHandBones().subList(0, shoulderIndex + 1));
                    probe.put("rightShoulderRelative", vector(shoulderStack.last().pose().getTranslation(new Vector3f())));
                }
                if (elbowIndex >= 0) {
                    PoseStack elbowStack = new PoseStack();
                    RenderUtils.prepMatrixForLocator(elbowStack, model.rightHandBones().subList(0, elbowIndex + 1));
                    probe.put("rightElbowRelative", vector(elbowStack.last().pose().getTranslation(new Vector3f())));
                }
                probe.put("rightHandRelative", vector(hand));
                if (!model.leftHandBones().isEmpty()) {
                    PoseStack leftHandStack = new PoseStack();
                    RenderUtils.prepMatrixForLocator(leftHandStack, model.leftHandBones());
                    probe.put("leftHandRelative", vector(leftHandStack.last().pose().getTranslation(new Vector3f())));
                }
                probe.put("limbPositionSource", "recomputed model bone locator matrices, model coordinates");
                // Same head lift used by MaidVideoCamera so the distance is to the face, not neck.
                head.y += 3.0F / 16.0F;
                Vector3f faceFront = headMatrix.transformDirection(new Vector3f(0.0F, 0.0F, -1.0F))
                        .normalize();
                float dx = hand.x - head.x;
                float dy = hand.y - head.y;
                float dz = hand.z - head.z;
                float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                float frontDot = dx * faceFront.x + dy * faceFront.y + dz * faceFront.z;
                Vector3f sideAxis = new Vector3f(faceFront)
                        .cross(new Vector3f(0.0F, 1.0F, 0.0F));
                if (sideAxis.lengthSquared() > 1.0E-6F) {
                    sideAxis.normalize();
                }
                float sideDot = dx * sideAxis.x + dy * sideAxis.y + dz * sideAxis.z;
                probe.put("handRelative", vector(hand));
                probe.put("headRelative", vector(head));
                probe.put("faceFront", vector(faceFront));
                probe.put("handHeadDistance", distance);
                probe.put("handInFrontOfFace", frontDot);
                probe.put("handSideOffset", sideDot);
                probe.put("handFrontOffset", frontDot);
                probe.put("handVerticalOffset", dy);
                probe.put("phonePlacementMetricSource",
                        "recomputed hand/head locator matrices; front/side/vertical are in blocks "
                                + "relative to the lifted face center, same head lift as MaidVideoCamera");
                if ("voice".equals(expected)) {
                    List<String> deviations = voiceVisualDeviationReasons(probe);
                    probe.put("voiceVisualDeviation", !deviations.isEmpty());
                    probe.put("voiceVisualDeviationReasons", deviations);
                    probe.put("voiceVisualDeviationThresholds", Map.of(
                            "maxDistance", VOICE_AT_EAR_MAX_DISTANCE,
                            "minAbsLateral", VOICE_AT_EAR_MIN_LATERAL,
                            "maxFront", VOICE_COVER_FACE_MAX_FRONT,
                            "maxAbsVertical", VOICE_AT_EAR_MAX_VERTICAL));
                    probe.put("voiceVisualDeviationNote",
                            "actual oblique screenshot is retained in all cases; this flag only "
                                    + "marks a phone-over-face or not-at-ear layout for visual review");
                }
            }
        } catch (Throwable throwable) {
            error("capturePose", throwable);
            probe.put("error", throwable.getClass().getName() + ": " + throwable.getMessage());
        }
        probe.put("mouthBoneRestoredAfterScope", mouthBone != null
                && mouthHiddenBefore == mouthBone.isHidden()
                && mouthCubesHiddenBefore == mouthBone.cubesAreHidden()
                && Float.compare(mouthScaleBefore, mouthBone.getScaleY()) == 0);
        probe.put("voiceRotationsMatch", matchesVoice(probe));
        probe.put("videoRotationsMatch", matchesVideo(probe));
        probe.put("rotationMatchSource", "recomputed-diagnostic");
        return probe;
    }

    private static AnimatedGeoBone firstBone(Map<String, AnimatedGeoBone> bones,
                                              String... names) {
        for (String name : names) {
            AnimatedGeoBone bone = bones.get(name);
            if (bone != null) {
                return bone;
            }
        }
        return null;
    }

    private static Float boneScaleY(AnimatedGeoBone bone) {
        return bone == null ? null : bone.getScaleY();
    }

    private static List<Float> boneRotation(AnimatedGeoBone bone) {
        return bone == null ? null
                : List.of(bone.getRotationX(), bone.getRotationY(), bone.getRotationZ());
    }

    private static boolean sameBoneRotation(List<Float> first, List<Float> second) {
        if (first == null || second == null || first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            if (Math.abs(first.get(index) - second.get(index)) > ROTATION_EPSILON) {
                return false;
            }
        }
        return true;
    }

    private static void putRotation(Map<String, Object> probe, String prefix, AnimatedGeoBone bone) {
        if (bone == null) {
            probe.put(prefix + "Present", false);
            return;
        }
        probe.put(prefix + "Present", true);
        probe.put(prefix + "XRad", bone.getRotationX());
        probe.put(prefix + "YRad", bone.getRotationY());
        probe.put(prefix + "ZRad", bone.getRotationZ());
        probe.put(prefix + "XDeg", Math.toDegrees(bone.getRotationX()));
        probe.put(prefix + "YDeg", Math.toDegrees(bone.getRotationY()));
        probe.put(prefix + "ZDeg", Math.toDegrees(bone.getRotationZ()));
    }

    private static Map<String, Object> rotationOf(Map<String, Object> probe, String prefix) {
        if (probe == null) {
            return null;
        }
        Map<String, Object> rotation = new LinkedHashMap<>();
        rotation.put("present", probe.get(prefix + "Present"));
        rotation.put("xRad", probe.get(prefix + "XRad"));
        rotation.put("yRad", probe.get(prefix + "YRad"));
        rotation.put("zRad", probe.get(prefix + "ZRad"));
        rotation.put("xDeg", probe.get(prefix + "XDeg"));
        rotation.put("yDeg", probe.get(prefix + "YDeg"));
        rotation.put("zDeg", probe.get(prefix + "ZDeg"));
        return rotation;
    }

    private static boolean matchesVoice(Map<String, Object> probe) {
        return numberNear(probe, "rightArmXDeg", VOICE_ARM_X_DEG)
                && numberNear(probe, "rightArmZDeg", VOICE_ARM_Z_DEG)
                && numberNear(probe, "rightForeArmXDeg", VOICE_FOREARM_X_DEG)
                && numberNear(probe, "rightForeArmYDeg", VOICE_FOREARM_Y_DEG)
                && numberNear(probe, "rightForeArmZDeg", VOICE_FOREARM_Z_DEG);
    }

    private static boolean matchesVideo(Map<String, Object> probe) {
        if ("geckolib:winefox".equals(probe.get("modelId"))) {
            return numberNear(probe, "rightArmXRad", Math.toRadians(86))
                    && numberNear(probe, "rightArmYRad", Math.toRadians(0.2))
                    && numberNear(probe, "rightArmZRad", Math.toRadians(47))
                    && numberNear(probe, "rightForeArmXRad", Math.toRadians(31));
        }
        return numberNear(probe, "rightArmXRad", VIDEO_ARM_X_RAD)
                && numberNear(probe, "rightArmYRad", VIDEO_ARM_Y_RAD)
                && numberNear(probe, "rightForeArmXRad", 0.0D)
                && numberNear(probe, "rightForeArmYRad", 0.0D)
                && numberNear(probe, "rightForeArmZRad", 0.0D);
    }

    private static boolean numberNear(Map<String, Object> probe, String key, double expected) {
        Object value = probe.get(key);
        return value instanceof Number number
                && Math.abs(number.doubleValue() - expected) <= ROTATION_EPSILON;
    }

    private static List<Float> vector(Vector3f value) {
        return List.of(value.x, value.y, value.z);
    }

    /** 仅用于标记实际截图里的贴耳/遮脸偏差；不改变正式姿势或检查判定阈值来源。 */
    private static List<String> voiceVisualDeviationReasons(Map<String, Object> probe) {
        double distance = number(probe, "handHeadDistance");
        double lateral = number(probe, "handSideOffset");
        double front = number(probe, "handFrontOffset");
        double vertical = number(probe, "handVerticalOffset");
        if (!Double.isFinite(distance) || !Double.isFinite(lateral)
                || !Double.isFinite(front) || !Double.isFinite(vertical)) {
            return List.of("hand_face_metrics_missing");
        }
        List<String> reasons = new ArrayList<>();
        if (distance > VOICE_AT_EAR_MAX_DISTANCE) {
            reasons.add("phone_not_at_ear:distance=" + distance);
        }
        if (Math.abs(lateral) < VOICE_AT_EAR_MIN_LATERAL) {
            reasons.add("phone_not_lateral_to_face:lateral=" + lateral);
        }
        if (front > VOICE_COVER_FACE_MAX_FRONT) {
            reasons.add("phone_covers_face:front=" + front);
        }
        if (Math.abs(vertical) > VOICE_AT_EAR_MAX_VERTICAL) {
            reasons.add("phone_not_at_ear_height:vertical=" + vertical);
        }
        return reasons;
    }

    // ------------------------------------------------------------------
    // 主手道具 / 真实视频页 / 机位与环境证据
    // ------------------------------------------------------------------

    private static Map<String, Object> captureItemState(Minecraft mc, String label,
                                                        Map<String, Object> poseProbe) {
        Map<String, Object> state = new LinkedHashMap<>();
        ItemStack clientStack = mainHandStackOf(clientMaid);
        ItemStack serverStack = mainHandStackOf(serverMaid);
        state.put("label", label);
        state.put("atMs", elapsedMs());
        state.put("clientMaidPresent", clientMaid != null);
        state.put("serverMaidPresent", serverMaid != null);
        state.put("clientMainHand", stackInfo(clientStack));
        state.put("serverMainHand", stackInfo(serverStack));
        state.put("clientMatchesServer", sameStack(clientStack, serverStack));
        state.put("clientMatchesDistinctItem", clientStack.is(DISTINCT_MAIN_HAND_ITEM));
        state.put("clientMainHandNonEmpty", !clientStack.isEmpty());
        state.put("clientPhonePresent", clientMaid != null && PhoneHelper.hasPhone(clientMaid));
        Object posePhone = poseProbe == null ? null : poseProbe.get("phoneInUse");
        boolean phoneInUse = posePhone instanceof Boolean value ? value : phoneInUseNow(mc);
        state.put("phoneInUse", phoneInUse);
        state.put("phoneInUseSource", poseProbe == null
                ? "PhoneInHandLayer.isUsingPhone on the current client model"
                : "same actual pose probe used for this screenshot phase");
        state.put("heldItemSuppressedForPhone", phoneInUse && !clientStack.isEmpty());
        state.put("heldItemRenderPolicy", "GeckoLayerMaidHeldMixin cancels RIGHT renderArmWithItem "
                + "when PhoneInHandLayer.isUsingPhone(entity, model) is true; the identical stack "
                + "stays in the real equipment slot");
        state.put("cameraOblique", true);
        state.put("cameraState", cameraState(mc, clientMaid));
        return state;
    }

    private static boolean clientMainHandMatchesServer() {
        if (clientMaid == null || serverMaid == null) {
            return false;
        }
        return sameStack(mainHandStackOf(clientMaid), mainHandStackOf(serverMaid));
    }

    /**
     * 独立副手用例的阶段快照：真实客户端/服务端副手槽、实际姿势复算中的左臂骨骼，
     * 用于确认 thinking 期间道具仍在副手且左臂/左前臂未被空手捂嘴动作改写。
     */
    private static Map<String, Object> captureOffHandState(Minecraft mc, String label,
                                                           Map<String, Object> poseProbe) {
        Map<String, Object> state = new LinkedHashMap<>();
        ItemStack clientStack = offHandStackOf(clientMaid);
        ItemStack serverStack = offHandStackOf(serverMaid);
        state.put("label", label);
        state.put("atMs", elapsedMs());
        state.put("clientMaidPresent", clientMaid != null);
        state.put("serverMaidPresent", serverMaid != null);
        state.put("clientOffHand", stackInfo(clientStack));
        state.put("serverOffHand", stackInfo(serverStack));
        state.put("clientMatchesServer", sameStack(clientStack, serverStack));
        state.put("clientMatchesDistinctItem", clientStack.is(DISTINCT_OFF_HAND_ITEM));
        state.put("clientOffHandNonEmpty", !clientStack.isEmpty());
        state.put("poseProbeAvailable", poseProbe != null);
        if (poseProbe != null) {
            state.put("expression", poseProbe.get("expression"));
            state.put("mouthPose", poseProbe.get("mouthPose"));
            state.put("mouthBone", poseProbe.get("mouthBone"));
            state.put("phoneInUse", poseProbe.get("phoneInUse"));
            state.put("leftArmUnchangedByExpression",
                    poseProbe.get("leftArmUnchangedByExpression"));
            state.put("leftForeArmUnchangedByExpression",
                    poseProbe.get("leftForeArmUnchangedByExpression"));
            state.put("leftArmRotationBeforeExpression",
                    poseProbe.get("leftArmRotationBeforeExpression"));
            state.put("leftArmRotationAfterExpression",
                    poseProbe.get("leftArmRotationAfterExpression"));
            state.put("leftForeArmRotationBeforeExpression",
                    poseProbe.get("leftForeArmRotationBeforeExpression"));
            state.put("leftForeArmRotationAfterExpression",
                    poseProbe.get("leftForeArmRotationAfterExpression"));
            for (String prefix : List.of("leftArm", "leftForeArm")) {
                state.put(prefix + "Present", poseProbe.get(prefix + "Present"));
                state.put(prefix + "XRad", poseProbe.get(prefix + "XRad"));
                state.put(prefix + "YRad", poseProbe.get(prefix + "YRad"));
                state.put(prefix + "ZRad", poseProbe.get(prefix + "ZRad"));
                state.put(prefix + "XDeg", poseProbe.get(prefix + "XDeg"));
                state.put(prefix + "YDeg", poseProbe.get(prefix + "YDeg"));
                state.put(prefix + "ZDeg", poseProbe.get(prefix + "ZDeg"));
            }
        }
        state.put("cameraState", cameraState(mc, clientMaid));
        return state;
    }

    private static boolean offHandItemOk(Map<String, Object> state) {
        return state != null
                && Boolean.TRUE.equals(state.get("clientMatchesServer"))
                && Boolean.TRUE.equals(state.get("clientMatchesDistinctItem"))
                && Boolean.TRUE.equals(state.get("clientOffHandNonEmpty"));
    }

    /** 对比 thinking 活动前后左臂/左前臂骨骼是否保持同一实际旋转。 */
    private static boolean offHandLeftArmUnchanged(Map<String, Object> baseline,
                                                    Map<String, Object> compared) {
        if (baseline == null || compared == null) {
            return false;
        }
        for (String prefix : List.of("leftArm", "leftForeArm")) {
            if (!Boolean.TRUE.equals(baseline.get(prefix + "Present"))
                    || !Boolean.TRUE.equals(compared.get(prefix + "Present"))) {
                return false;
            }
            for (String axis : List.of("XRad", "YRad", "ZRad")) {
                Object first = baseline.get(prefix + axis);
                Object second = compared.get(prefix + axis);
                if (!(first instanceof Number a) || !(second instanceof Number b)
                        || Math.abs(a.doubleValue() - b.doubleValue()) > ROTATION_EPSILON) {
                    return false;
                }
            }
        }
        return true;
    }

    private static ItemStack mainHandStackOf(EntityMaid maid) {
        return maid == null ? ItemStack.EMPTY : maid.getItemBySlot(EquipmentSlot.MAINHAND);
    }

    private static ItemStack offHandStackOf(EntityMaid maid) {
        return maid == null ? ItemStack.EMPTY : maid.getItemBySlot(EquipmentSlot.OFFHAND);
    }

    private static Map<String, Object> stackInfo(ItemStack stack) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("empty", stack.isEmpty());
        info.put("id", stack.isEmpty() ? null
                : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        info.put("count", stack.getCount());
        return info;
    }

    private static boolean sameStack(ItemStack first, ItemStack second) {
        if (first.isEmpty() || second.isEmpty()) {
            return first.isEmpty() && second.isEmpty();
        }
        return first.is(second.getItem()) && first.getCount() == second.getCount();
    }

    private static boolean phoneInUseNow(Minecraft mc) {
        try {
            AnimatedGeoModel model = currentModel(mc, clientMaid);
            return model != null && PhoneInHandLayer.isUsingPhone(clientMaid, model);
        } catch (Throwable throwable) {
            error("phoneInUseNow", throwable);
            return false;
        }
    }

    private static Map<String, Object> captureVideoFraming(Minecraft mc, VideoCallPage page,
                                                           boolean feedsReady) {
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("source", "actual visible VideoCallPage in the RenderFrameEvent.Post whole frame; "
                + "the third-person world screenshot above is not used as the page framing");
        probe.put("atMs", elapsedMs());
        probe.put("page", page.getClass().getSimpleName());
        probe.put("pageVisible", PhoneOverlay.isVisible());
        probe.put("videoEnabled", page.hasActiveVideo());
        probe.put("realisticLayout", page.usesRealisticVideoLayout());
        probe.put("showsPlayerVideo", page.showsPlayerVideo());
        probe.put("realisticVideoSetting", HuhuTalkClientSettings.isRealisticVideoCall());
        probe.put("mainPicture", "maid main picture via VideoCallView.drawMaid (realistic layout)");
        probe.put("playerSmallWindow", "player picture-in-picture via VideoCallView.drawPlayer");
        probe.put("feedsReady", feedsReady);
        probe.put("feeds", videoFeedState());
        probe.put("call", callInfoMap(serverCallInfo(mc)));
        probe.put("videoCallId", videoCallId);
        probe.put("environment", environmentState(mc));
        probe.put("lighting", lightingState(mc));
        probe.put("iris", irisState());
        probe.put("display", display(mc));
        probe.put("camera", cameraState(mc, clientMaid));
        // 本卡不改正式外观参数：只记录视频主画面当前口部/袖口状态和玩家小窗实际出图情况。
        Map<String, Object> mainPose = capturePose(mc, clientMaid, "video");
        probe.put("mainPictureMouthPose", mainPose.get("mouthPose"));
        probe.put("mainPictureMouthSourcePresent", mainPose.get("lipSyncSourcePresent"));
        probe.put("mainPictureExpression", mainPose.get("expression"));
        probe.put("mainPictureMouthBone", mainPose.get("mouthBone"));
        probe.put("mainPicturePhoneInUse", mainPose.get("phoneInUse"));
        probe.put("mainPicturePhoneToFaceDistance", mainPose.get("handHeadDistance"));
        probe.put("mainPicturePhoneFrontOffset", mainPose.get("handFrontOffset"));
        probe.put("mainPictureRightForeArm", rotationOf(mainPose, "rightForeArm"));
        probe.put("mainPictureRightHand", rotationOf(mainPose, "rightHand"));
        probe.put("mainPictureCuffNote", "the video main picture uses the same formal pose and "
                + "camera pipeline; the cuff/right forearm values above are the current actual "
                + "bone state, and no formal appearance parameter is changed by this card");
        probe.put("mainPictureMouthNote", "at framing capture no TTS clip is active, so the "
                + "mouth/lip-sync state is recorded as-is; later tts-*-active screenshots cover "
                + "the speaking mouth. This card does not change the formal mouth or cuff look");
        probe.put("playerSmallWindowStatus", Map.of(
                "showsPlayerVideo", page.showsPlayerVideo(),
                "playerFeedReady", Boolean.TRUE.equals(videoFeedState().get("playerReady")),
                "realisticLayout", page.usesRealisticVideoLayout()));
        probe.put("screenshot", "08-video-page-framing.png");
        probe.put("screenshotSource", "RenderFrameEvent.Post actual whole frame including GUI");
        return probe;
    }

    private static boolean videoFeedsReady() {
        Map<String, Object> feeds = videoFeedState();
        return Boolean.TRUE.equals(feeds.get("maidReady"))
                && Boolean.TRUE.equals(feeds.get("playerReady"));
    }

    /**
     * 只读反射 VideoCallView 的固定两路 Feed 当前 ready 状态；
     * 用于证明截图时主画面/小窗确已实际出图，而不是仅靠页面配置推断。
     */
    private static Map<String, Object> videoFeedState() {
        Map<String, Object> state = new LinkedHashMap<>();
        try {
            Object maidFeed = staticField(VideoCallView.class, "MAID");
            Object playerFeed = staticField(VideoCallView.class, "PLAYER");
            state.put("maidReady", field(maidFeed, "ready"));
            state.put("maidWidth", field(maidFeed, "width"));
            state.put("maidHeight", field(maidFeed, "height"));
            state.put("playerReady", field(playerFeed, "ready"));
            state.put("playerWidth", field(playerFeed, "width"));
            state.put("playerHeight", field(playerFeed, "height"));
            state.put("source", "VideoCallView MAID/PLAYER feed ready flags read reflectively");
        } catch (Throwable throwable) {
            state.put("error", throwable.getClass().getName() + ": " + throwable.getMessage());
            error("videoFeedState", throwable);
        }
        return state;
    }

    private static Map<String, Object> cameraState(Minecraft mc, EntityMaid maid) {
        Map<String, Object> camera = new LinkedHashMap<>();
        camera.put("mode", "third-person actual right-front oblique from body yaw");
        camera.put("controlledEntity", "local spectator player");
        camera.put("sideOffset", OBLIQUE_SIDE_OFFSET);
        camera.put("forwardOffset", OBLIQUE_FORWARD_OFFSET);
        camera.put("headHeightFactor", HEAD_HEIGHT_FACTOR);
        camera.put("cameraEyeAboveHeadFactor", CAMERA_EYE_ABOVE_HEAD_FACTOR);
        camera.put("offsetBasis", "forward=[-sin(bodyYaw),cos(bodyYaw)], "
                + "right=[-forwardZ,forwardX]");
        camera.put("position", mc.player == null ? null : position(mc.player.position()));
        camera.put("yaw", mc.player == null ? null : mc.player.getYRot());
        camera.put("pitch", mc.player == null ? null : mc.player.getXRot());
        camera.put("fov", mc.options.fov().get());
        camera.put("guiScale", mc.options.guiScale().get());
        camera.put("maidPosition", maid == null ? null : position(maid.position()));
        if (maid != null) {
            double bodyYawRad = Math.toRadians(maid.yBodyRot);
            double forwardX = -Math.sin(bodyYawRad);
            double forwardZ = Math.cos(bodyYawRad);
            double rightX = -forwardZ;
            double rightZ = forwardX;
            double headY = maid.getY() + maid.getBbHeight() * HEAD_HEIGHT_FACTOR;
            double cameraY = mc.player == null
                    ? Double.NaN : mc.player.getY() + mc.player.getEyeHeight();
            double offsetX = mc.player == null ? Double.NaN : mc.player.getX() - maid.getX();
            double offsetZ = mc.player == null ? Double.NaN : mc.player.getZ() - maid.getZ();
            double forwardDot = offsetX * forwardX + offsetZ * forwardZ;
            double rightDot = offsetX * rightX + offsetZ * rightZ;
            camera.put("maidBodyYaw", maid.yBodyRot);
            camera.put("maidBbHeight", maid.getBbHeight());
            camera.put("headTargetY", headY);
            camera.put("cameraEyeY", Double.isFinite(cameraY) ? cameraY : null);
            camera.put("forward", List.of(forwardX, forwardZ));
            camera.put("right", List.of(rightX, rightZ));
            camera.put("cameraRelativeForwardDot", Double.isFinite(forwardDot)
                    ? forwardDot : null);
            camera.put("cameraRelativeRightDot", Double.isFinite(rightDot) ? rightDot : null);
            camera.put("cameraOnForwardSide", Double.isFinite(forwardDot) && forwardDot > 0.0D);
            camera.put("cameraOnRightSide", Double.isFinite(rightDot) && rightDot > 0.0D);
        }
        camera.put("screenshotSource", "RenderFrameEvent.Post actual third-person world frame");
        return camera;
    }

    private static Map<String, Object> environmentState(Minecraft mc) {
        Map<String, Object> environment = new LinkedHashMap<>();
        if (mc.level == null) {
            environment.put("levelPresent", false);
            return environment;
        }
        environment.put("levelPresent", true);
        environment.put("dimension", mc.level.dimension().location().toString());
        environment.put("dayTime", mc.level.getDayTime());
        environment.put("gameTime", mc.level.getGameTime());
        environment.put("raining", mc.level.isRaining());
        environment.put("thundering", mc.level.isThundering());
        environment.put("difficulty", String.valueOf(mc.level.getDifficulty()));
        environment.put("localRawBrightness", clientMaid == null ? null
                : mc.level.getMaxLocalRawBrightness(clientMaid.blockPosition()));
        environment.put("weatherAtMaid", clientMaid == null ? null
                : (mc.level.isRainingAt(clientMaid.blockPosition()) ? "rain" : "clear"));
        return environment;
    }

    private static Map<String, Object> lightingState(Minecraft mc) {
        Map<String, Object> lighting = new LinkedHashMap<>();
        lighting.put("localRawBrightness", clientMaid == null || mc.level == null ? null
                : mc.level.getMaxLocalRawBrightness(clientMaid.blockPosition()));
        lighting.put("dayTime", mc.level == null ? null : mc.level.getDayTime());
        lighting.put("mainRenderTargetWidth", mc.getMainRenderTarget().width);
        lighting.put("mainRenderTargetHeight", mc.getMainRenderTarget().height);
        lighting.put("iris", irisState());
        lighting.put("source", "world light at the maid + actual main render target + Iris shader state");
        return lighting;
    }

    /** 实际 Iris 光影状态；未安装 Iris 时明确记录为 false，不改变视频路径。 */
    private static Map<String, Object> irisState() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("checkedAtMs", elapsedMs());
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi",
                    false, MaidCallAnimationAcceptanceDriver.class.getClassLoader());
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
            state.put("shaderPackInUse", Boolean.TRUE.equals(inUse.invoke(api)));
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
    // TTS 语义 / 口型 / 退场固定场景
    // ------------------------------------------------------------------

    private static void tickTtsRounds(Minecraft mc) {
        suppressTtsDeviceNoise();
        if (ttsRound == null) {
            if (ttsRoundIndex >= TTS_VISUALS.size()) {
                finishTtsRounds(mc);
                return;
            }
            ttsRound = new TtsRound(TTS_VISUALS.get(ttsRoundIndex));
            TTS_ROUNDS.add(ttsRound);
            ttsStep = 0;
            ttsStepTicks = 0;
        }
        ttsStepTicks++;
        if (ttsStepTicks > TTS_STEP_TIMEOUT_TICKS) {
            ttsTimeout(mc);
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        switch (ttsStep) {
            case 0 -> ttsPrepare(mc, info);
            case 1 -> ttsSendTranscript(mc);
            case 2 -> ttsWaitActive(mc, info);
            case 3 -> ttsWaitActiveShot(mc);
            case 4 -> ttsWaitExit(mc, info);
            case 5 -> ttsWaitAfterShot(mc);
            case 6 -> ttsWaitQuietGap(mc, info);
            case 7 -> ttsWaitQuietGestureDone(mc);
            case 8 -> ttsWaitCueLifecycle(mc);
            case 9 -> ttsWaitKissBlink(mc);
            default -> ttsTimeout(mc);
        }
    }

    /** 可见视频页 + 真实未静音 + 未播放状态，作为每轮“播放前”基线。 */
    private static void ttsPrepare(Minecraft mc, VoiceCallSmokeBackend.CallInfo info) {
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage)) {
            ttsRound.blockedReason = "VideoCallPage is not current at TTS round start";
            ttsTimeout(mc);
            return;
        }
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
            ttsStepTicks = 0;
            return;
        }
        if (!HuhuTalkClientSettings.isRealisticVideoCall()) {
            // 只有真实布局会离屏绘制女仆主画面；诊断同时记录强制值，收尾恢复。
            HuhuTalkClientSettings.setRealisticVideoCall(true);
            SCENE.put("ttsForcedRealisticVideo", true);
            recordTransition("ttsRealisticVideoForced");
            ttsStepTicks = 0;
            return;
        }
        if (ttsStepTicks < 15) {
            return;
        }
        if (info == null || info.phase() != VoiceCallState.Phase.LISTENING
                || !VoiceCallClient.isActive()) {
            return;
        }
        if (VoiceCallClient.muted() || info.muted()) {
            if (!ttsRound.unmuteRequested) {
                ttsRound.unmuteRequested = true;
                VoiceCallClient.mute(false);
                recordTransition("ttsUnmuteRequested");
            }
            return;
        }
        ttsRound.preProbe = captureTtsProbe(mc, "pre", ttsRound);
        if (ttsRound == offHandRound) {
            offHandPre = captureOffHandState(mc, "pre", ttsRound.preProbe);
            SCENE.put("offHandPre", offHandPre);
        }
        requestShot(ttsRound.shotPre);
        ttsStep = 1;
        ttsStepTicks = 0;
    }

    private static void ttsSendTranscript(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        if (info == null || info.phase() != VoiceCallState.Phase.LISTENING
                || info.muted() || !VoiceCallClient.isActive()) {
            ttsRound.blockedReason = "server was not LISTENING and unmuted before transcript";
            ttsTimeout(mc);
            return;
        }
        ttsRound.callId = info.callId();
        ttsRound.turn = info.turn();
        ttsRound.transcript = TTS_TRANSCRIPT_PREFIX + ttsRound.wire + ":" + UUID.randomUUID();
        ttsRound.attachBefore = VoiceConversationSmokeBackend.visualAttachApplied();
        ttsRound.attachRejectedBefore = VoiceConversationSmokeBackend.visualAttachRejected();
        try {
            PacketDistributor.sendToServer(new C2SVoiceCallPacket(
                    VoiceCallProtocol.Request.transcript(clientNonce(), ttsRound.callId,
                            stableId, ttsRound.turn, ttsRound.transcript).toJson()));
            ttsRound.transcriptSent = true;
            recordTransition("ttsTranscriptSent:" + ttsRound.wire);
        } catch (Throwable throwable) {
            error("ttsTranscript", throwable);
            ttsRound.blockedReason = "transcript send failed: "
                    + throwable.getClass().getName();
            ttsTimeout(mc);
            return;
        }
        ttsStep = 2;
        ttsStepTicks = 0;
    }

    /** 等待服务端 turn 前进到 SPEAKING，且客户端实际片段已开始播放并发布口型。 */
    private static void ttsWaitActive(Minecraft mc, VoiceCallSmokeBackend.CallInfo info) {
        if (info == null) {
            return;
        }
        if (info.turn() == ttsRound.turn + 1) {
            if (info.phase() == VoiceCallState.Phase.THINKING) {
                ttsRound.sawThinking = true;
            } else if (info.phase() == VoiceCallState.Phase.SYNTHESIZING) {
                ttsRound.sawSynth = true;
            } else if (info.phase() == VoiceCallState.Phase.SPEAKING) {
                ttsRound.sawSpeaking = true;
                ttsRound.part = info.part();
                ttsRound.serverRefId = info.refMessageId();
                ttsRound.serverRefHash = info.refContentHash();
                ttsRound.serverRefBytes = info.refByteSize();
                ttsRound.serverRefDurationMillis = info.refDurationMillis();
                ttsRound.serverExpression = info.visualExpression();
                long frame = clipFrame();
                if (frame > 0L && ttsRound.firstFrame < 0L) {
                    ttsRound.firstFrame = frame;
                }
                if (frame > 0L) {
                    ttsRound.lastFrame = Math.max(ttsRound.lastFrame, frame);
                }
                // 哈欠是安静间隙动作：确认渲染层已收到 yawn 提示后，等待音频/口型源
                // 真正安静，再在抬头峰值取有效帧。其余手势继续走并行活动帧。
                if (ttsRound.visual == VoiceExpression.Visual.YAWN) {
                    boolean cueSeen = MaidCallExpression.gestureAwaitingQuiet()
                            || "yawn".equals(MaidCallExpression.activeGestureWire())
                            || VoiceCallClient.currentExpression()
                                    == VoiceExpression.Visual.YAWN;
                    if (cueSeen && frame > 0L && VoiceCallClient.currentPlaybackCueId() != null) {
                        ttsRound.yawnCueSeen = true;
                        ttsRound.yawnPlaybackCue = VoiceCallClient.currentPlaybackCueId();
                        VoiceCallClient.mute(true);
                        ttsRound.yawnMuteRequested = true;
                        recordTransition("ttsYawnMuteRequested");
                        ttsRound.attachAfter =
                                VoiceConversationSmokeBackend.visualAttachApplied();
                        ttsRound.attachRejectedAfter =
                                VoiceConversationSmokeBackend.visualAttachRejected();
                        recordTransition("ttsYawnCueSeen");
                        ttsStep = 6;
                        ttsStepTicks = 0;
                    }
                    return;
                }
                String mouth = mouthPoseName();
                boolean mouthActive = !"NONE".equals(mouth) && !"REST_CHILL".equals(mouth);
                boolean expressionActive =
                        VoiceCallClient.currentExpression() == ttsRound.visual;
                // 旧四表情必须同时有口型；新手势只要 token 与实际动作都在，就尽早抓帧，
                // 口型仍可并行，但不作为手势有效帧的硬前提。
                boolean mouthRequired = !ttsRound.visual.isGesture();
                long gestureMs = MaidCallExpression.activeGestureElapsedMillis();
                long markerMin = switch (ttsRound.visual) {
                    case NOD, SHAKE -> 325L;
                    case WAVE, SHRUG, POINT, SQUINT_LEAN, WINK -> 400L;
                    case KISS -> 620L;
                    default -> 0L;
                };
                long markerMax = switch (ttsRound.visual) {
                    case NOD, SHAKE -> 420L;
                    case WAVE, SHRUG, POINT, SQUINT_LEAN, WINK -> 550L;
                    case KISS -> 780L;
                    default -> Long.MAX_VALUE;
                };
                boolean markerReady = !ttsRound.visual.isGesture()
                        || (ttsRound.wire.equals(MaidCallExpression.activeGestureWire())
                        && gestureMs >= markerMin && gestureMs <= markerMax);
                if (frame > 0L && expressionActive && markerReady
                        && (mouthActive || !mouthRequired)) {
                    ttsRound.attachAfter = VoiceConversationSmokeBackend.visualAttachApplied();
                    ttsRound.attachRejectedAfter =
                            VoiceConversationSmokeBackend.visualAttachRejected();
                    ttsRound.activeProbe = captureTtsProbe(mc, "active", ttsRound);
                    if (ttsRound == offHandRound) {
                        offHandActive = captureOffHandState(mc, "active", ttsRound.activeProbe);
                        SCENE.put("offHandActive", offHandActive);
                    }
                    ttsRound.frameAtActive = frame;
                    ttsRound.microsAtActive = clipMicros();
                    ttsRound.clipRunningAtActive = clipRunning();
                    recordTransition("ttsActive:" + ttsRound.wire);
                    requestShot(ttsRound.shotActive);
                    ttsStep = 3;
                    ttsStepTicks = 0;
                }
            }
        } else if (info.turn() == ttsRound.turn
                && info.phase() == VoiceCallState.Phase.LISTENING
                && ttsStepTicks > 100) {
            ttsRound.blockedReason = "server returned LISTENING without advancing turn";
            ttsTimeout(mc);
        }
    }

    /** 活动截图后，代表轮 curious 走真实 interrupt；其余轮等待自然播完。 */
    private static void ttsWaitActiveShot(Minecraft mc) {
        long frame = clipFrame();
        if (frame > 0L) {
            ttsRound.lastFrame = Math.max(ttsRound.lastFrame, frame);
        }
        if (!shotDone) {
            return;
        }
        if (ttsRound.visual == VoiceExpression.Visual.CURIOUS && !ttsRound.interrupted) {
            ttsRound.interrupted = true;
            VoiceCallClient.interrupt();
            recordTransition("ttsInterruptIssued:" + ttsRound.wire);
        }
        // 用代表手势轮真实验证主动打断：同一时刻读取打断前后的渲染层状态。
        if (ttsRound.visual == VoiceExpression.Visual.SQUINT_LEAN && !ttsRound.interrupted) {
            ttsRound.interruptAttempted = true;
            ttsRound.gestureAtInterrupt = MaidCallExpression.activeGestureWire();
            ttsRound.gestureAwaitingQuietAtInterrupt =
                    MaidCallExpression.gestureAwaitingQuiet();
            ttsRound.gestureStartsAtInterrupt = MaidCallExpression.gestureStartCount();
            ttsRound.interrupted = true;
            VoiceCallClient.interrupt();
            ttsRound.gestureAfterInterrupt = MaidCallExpression.activeGestureWire();
            ttsRound.gestureAwaitingQuietAfterInterrupt =
                    MaidCallExpression.gestureAwaitingQuiet();
            ttsRound.gestureStartsAfterInterrupt = MaidCallExpression.gestureStartCount();
            recordTransition("ttsGestureInterruptIssued:" + ttsRound.wire);
            ttsStep = 4;
            ttsStepTicks = 0;
            return;
        }
        if (ttsRound.visual == VoiceExpression.Visual.KISS && ttsRound.blinkProbe == null) {
            ttsStep = 9;
            ttsStepTicks = 0;
            return;
        }
        if (ttsRound.visual == VoiceExpression.Visual.NOD && !ttsRound.lifecycleStarted) {
            ttsRound.lifecycleStarted = true;
            ttsRound.lifecycleCueAtStart = MaidCallExpression.activeGestureCueId();
            ttsRound.lifecycleStartsAtStart = MaidCallExpression.gestureStartCount();
            ttsStep = 8;
            ttsStepTicks = 0;
            return;
        }
        ttsStep = 4;
        ttsStepTicks = 0;
    }

    private static void ttsWaitKissBlink(Minecraft mc) {
        long ms = MaidCallExpression.activeGestureElapsedMillis();
        if ("kiss".equals(MaidCallExpression.activeGestureWire()) && ms >= 1540L && ms <= 1650L) {
            ttsRound.blinkProbe = captureTtsProbe(mc, "kiss-return-blink", ttsRound);
            recordTransition("ttsKissReturnBlink");
            requestShot(ttsRound.shotBlink);
            ttsStep = 3;
            ttsStepTicks = 0;
        } else if (ms > 1650L || (ms < 0L && ttsStepTicks > 10)) {
            ttsRound.blockedReason = "kiss return blink frame was missed";
            ttsTimeout(mc);
        }
    }

    /**
     * 同一实际播放 cue 只启动一次动作：等点头在音频仍播放时自然结束，再继续采样
     * 一段时间；若动作重新出现或启动次数增加，说明旧实现的长句重播问题仍在。
     */
    private static void ttsWaitCueLifecycle(Minecraft mc) {
        VoiceCallClientState state = clientState();
        String cue = VoiceCallClient.currentPlaybackCueId();
        long starts = MaidCallExpression.gestureStartCount();
        if (ttsRound.lifecycleCueAtStart == null) {
            ttsRound.lifecycleBlockedReason = "no gesture cue id was visible at the active frame";
            finishCueLifecycle();
            return;
        }
        if (cue == null || !cue.equals(ttsRound.lifecycleCueAtStart)) {
            if (!ttsRound.lifecycleCompletedWithinCue) {
                ttsRound.lifecycleBlockedReason = "the playback cue ended before the nod action "
                        + "finished naturally";
            }
            finishCueLifecycle();
            return;
        }
        if ("nod".equals(MaidCallExpression.activeGestureWire())) {
            ttsRound.lifecycleSawActive = true;
            if (ttsRound.lifecycleCompletedWithinCue) {
                ttsRound.lifecycleReplayedWithinCue = true;
                ttsRound.lifecycleStartsAfterWait = starts;
            }
        } else if (!ttsRound.lifecycleCompletedWithinCue
                && cue.equals(MaidCallExpression.lastConsumedGestureCue())) {
            ttsRound.lifecycleSawActive = true;
            ttsRound.lifecycleCompletedWithinCue = true;
            ttsRound.lifecycleCompletedAtMs = elapsedMs();
            ttsRound.lifecycleConsumedCue = MaidCallExpression.lastConsumedGestureCue();
            ttsRound.lifecycleCueStillPlayingAtCompletion = cue;
            ttsRound.lifecycleStartsAtCompletion = starts;
            recordTransition("ttsGestureCueCompleted:" + ttsRound.wire);
        }
        if (ttsRound.lifecycleCompletedWithinCue) {
            ttsRound.lifecycleWaitTicks++;
            if (starts != ttsRound.lifecycleStartsAtStart
                    || MaidCallExpression.activeGestureWire() != null) {
                ttsRound.lifecycleReplayedWithinCue = true;
            }
            if (ttsRound.lifecycleWaitTicks >= 16) {
                ttsRound.lifecycleStartsAfterWait = starts;
                ttsRound.lifecycleCueAfterWait = cue;
                finishCueLifecycle();
                return;
            }
        }
        if (ttsStepTicks > 220) {
            ttsRound.lifecycleBlockedReason = "cue lifecycle sampling timed out with state="
                    + (state == null ? "none" : state.turn() + "/" + state.part())
                    + " cue=" + cue + " gesture=" + MaidCallExpression.activeGestureWire();
            finishCueLifecycle();
        }
    }

    private static void finishCueLifecycle() {
        ttsRound.lifecycleProbe = captureTtsProbe(Minecraft.getInstance(), "lifecycle", ttsRound);
        recordTransition("ttsGestureCueLifecycleDone:" + ttsRound.wire);
        ttsStep = 4;
        ttsStepTicks = 0;
    }

    /** 等待清音/表情消失/口型源撤销；自然结束要求服务端 completedTurn 前进到本轮 turn + 1。 */
    private static void ttsWaitExit(Minecraft mc, VoiceCallSmokeBackend.CallInfo info) {
        long frame = clipFrame();
        if (frame > 0L) {
            ttsRound.lastFrame = Math.max(ttsRound.lastFrame, frame);
        }
        if (info == null) {
            ttsRound.returnFrameArmed = false;
            ttsRound.returnFramePose = null;
            return;
        }
        boolean expressionClear = VoiceCallClient.currentExpression() == null;
        String mouth = mouthPoseName();
        boolean mouthClear = "NONE".equals(mouth) || "REST_CHILL".equals(mouth);
        boolean audioClear = !audioActivePiece() && !clipOpen() && !clipRunning();
        boolean serverReady;
        if (ttsRound.interrupted) {
            serverReady = info.phase() == VoiceCallState.Phase.LISTENING;
        } else {
            // transcript 发送前记录的是旧 turn；服务端 completedTurn 在真实 PLAYED 后为 turn + 1。
            serverReady = info.phase() == VoiceCallState.Phase.LISTENING
                    && info.completedTurn() == ttsRound.turn + 1;
            if (serverReady) {
                ttsRound.completedNaturally = true;
            }
        }
        boolean freshReturnRequired = clientMaid != null
                && "geckolib:winefox".equals(clientMaid.getModelId())
                && (ttsRound.visual == VoiceExpression.Visual.KISS
                || ttsRound.visual == VoiceExpression.Visual.SQUINT_LEAN);
        boolean ready = serverReady && expressionClear && mouthClear && audioClear
                && (!freshReturnRequired || (!MaidLipSyncManager.hasSource(stableId)
                && MaidCallExpression.activeGestureWire() == null));
        if (!ready) {
            ttsRound.returnFrameArmed = false;
            ttsRound.returnFramePose = null;
            return;
        }
        if (freshReturnRequired) {
            MaidVideoCamera.Pose pose = MaidVideoCamera.cameraPose(clientMaid);
            if (!ttsRound.returnFrameArmed) {
                ttsRound.returnFrameArmed = true;
                ttsRound.returnFramePose = pose;
                return;
            }
            if (pose == null || pose == ttsRound.returnFramePose) {
                return;
            }
        }
        if (ready) {
            ttsRound.afterProbe = captureTtsProbe(mc, "after", ttsRound);
            requestShot(ttsRound.shotAfter);
            ttsStep = 5;
            ttsStepTicks = 0;
        }
    }

    /**
     * 哈欠专属：等真实播放源消失后的安静间隙，在抬头峰值附近抓一张有效帧。
     * 音频未真正安静时绝不伪造动作帧，超时由统一 ttsTimeout 记录阻塞原因。
     */
    private static void ttsWaitQuietGap(Minecraft mc, VoiceCallSmokeBackend.CallInfo info) {
        long frame = clipFrame();
        if (frame > 0L) {
            ttsRound.lastFrame = Math.max(ttsRound.lastFrame, frame);
        }
        ttsRound.yawnClientMuted = VoiceCallClient.muted();
        ttsRound.yawnServerMuted = info != null && info.muted();
        ttsRound.yawnSourceAbsent |= !MaidLipSyncManager.hasSource(stableId);
        var receipt = MaidCallExpression.yawnVideoMouthReceipt();
        if (receipt != null) {
            ttsRound.yawnLatestReceipt = captureYawnReceipt(receipt);
        }
        if ("yawn".equals(MaidCallExpression.activeGestureWire())) {
            long elapsed = MaidCallExpression.activeGestureElapsedMillis();
            ttsRound.yawnSawActive = true;
            ttsRound.yawnMaxElapsedMillis = Math.max(ttsRound.yawnMaxElapsedMillis, elapsed);
            if (elapsed >= YAWN_PEAK_MIN_MILLIS && elapsed <= YAWN_PEAK_MAX_MILLIS
                    && receipt != null && receipt.cueId() != null
                    && receipt.cueId().equals(MaidCallExpression.activeGestureCueId())
                    && receipt.cueId().equals(ttsRound.yawnPlaybackCue)
                    && elapsed >= receipt.elapsedMillis() && elapsed - receipt.elapsedMillis() <= 120L
                    && "jingya".equals(receipt.bone()) && !receipt.hidden()
                    && !receipt.cubesHidden() && receipt.scaleX() != 0.0F
                    && receipt.scaleY() != 0.0F && receipt.scaleZ() != 0.0F) {
                ttsRound.quietGesture = true;
                ttsRound.yawnMouthApplied = true;
                ttsRound.activeProbe = captureTtsProbe(mc, "active", ttsRound);
                ttsRound.frameAtActive = frame > 0L ? frame : ttsRound.lastFrame;
                recordTransition("ttsQuietGestureActive:yawn");
                requestShot(ttsRound.shotActive);
                ttsStep = 7;
                ttsStepTicks = 0;
            }
            return;
        }
        if (info != null && info.phase() == VoiceCallState.Phase.LISTENING
                && !MaidLipSyncManager.hasSource(stableId)
                && !MaidCallExpression.gestureAwaitingQuiet()
                && ttsStepTicks > 100) {
            ttsRound.blockedReason = !ttsRound.yawnSawActive
                    ? "yawn cue was seen but no quiet-gap gesture became active"
                    : ttsRound.yawnLatestReceipt == null
                    ? "yawn became active but no offscreen mouth frame was recorded"
                    : "yawn became active but no recent visible jingya frame met the capture window";
            ttsTimeout(mc);
        }
    }

    /** 哈欠有效帧后等待动作自然回落，再走原有退场/复位检查。 */
    private static void ttsWaitQuietGestureDone(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        if (MaidCallExpression.gestureAwaitingQuiet()
                || "yawn".equals(MaidCallExpression.activeGestureWire())) {
            return;
        }
        ttsStep = 4;
        ttsStepTicks = 0;
    }

    private static void ttsWaitAfterShot(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ttsRound.screenshotsOk = nonEmpty(outputDirectory().resolve(ttsRound.shotPre + ".png"))
                && nonEmpty(outputDirectory().resolve(ttsRound.shotActive + ".png"))
                && nonEmpty(outputDirectory().resolve(ttsRound.shotAfter + ".png"))
                && (ttsRound.visual != VoiceExpression.Visual.KISS
                || nonEmpty(outputDirectory().resolve(ttsRound.shotBlink + ".png")));
        if (ttsRound == offHandRound) {
            offHandAfter = captureOffHandState(mc, "after", ttsRound.afterProbe);
            offHandRoundFinished = true;
            SCENE.put("offHandAfter", offHandAfter);
            SCENE.put("offHandRoundFinished", true);
        }
        ttsRound.finished = true;
        recordTransition("ttsRoundFinished:" + ttsRound.wire);
        ttsRound = null;
        ttsRoundIndex++;
        ttsStep = 0;
        ttsStepTicks = 0;
    }

    private static void ttsTimeout(Minecraft mc) {
        if (ttsRound != null) {
            if (ttsRound.blockedReason == null) {
                ttsRound.blockedReason = "timeout at step " + ttsStep + " after "
                        + ttsStepTicks + " ticks; " + describeCall(serverCallInfo(mc));
            }
            ttsRound.finished = true;
            recordTransition("ttsRoundBlocked:" + ttsRound.wire);
            if (ttsRound == offHandRound) {
                offHandBlockedReason = ttsRound.blockedReason;
                SCENE.put("offHandBlockedReason", offHandBlockedReason);
            }
            if (VoiceCallClient.isActive()
                    && VoiceCallClient.phase() == VoiceCallState.Phase.SPEAKING) {
                VoiceCallClient.interrupt();
            }
            ttsRound = null;
            ttsRoundIndex++;
        }
        ttsStep = 0;
        ttsStepTicks = 0;
        if (!VoiceCallClient.isActive()) {
            while (ttsRoundIndex < TTS_VISUALS.size()) {
                TtsRound skipped = new TtsRound(TTS_VISUALS.get(ttsRoundIndex));
                skipped.blockedReason = "call was not active when this visual would run";
                skipped.finished = true;
                TTS_ROUNDS.add(skipped);
                ttsRoundIndex++;
            }
            finishTtsRounds(mc);
            return;
        }
        if (ttsRoundIndex >= TTS_VISUALS.size()) {
            finishTtsRounds(mc);
        }
    }

    private static void finishTtsRounds(Minecraft mc) {
        // 原四轮通过后追加一次独立副手道具 thinking 用例；装备/同步失败不阻断原余项退场。
        if (!offHandEquipAttempted) {
            offHandEquipAttempted = true;
            offHandSyncTicks = 0;
            if (!VoiceCallClient.isActive()) {
                offHandBlockedReason = "the call was not active when the independent off-hand "
                        + "thinking case would start";
                SCENE.put("offHandBlockedReason", offHandBlockedReason);
            } else {
                equipOffHand();
                recordTransition("offHandEquipRequested");
                phase = 21;
                ticks = 0;
                return;
            }
        }
        if (PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        HuhuTalkClientSettings.setRealisticVideoCall(originalRealisticVideo);
        SCENE.put("ttsForcedRealisticVideo", false);
        SCENE.put("ttsMicNoiseCount", ttsMicNoiseCount);
        SCENE.put("ttsRounds", ttsRoundEvidence());
        SCENE.put("offHandCheckStatus", offHandCheckStatus());
        SCENE.put("offHandBlockedReason", offHandBlockedReason);
        SCENE.put("offHandClientSynced", offHandClientSynced);
        SCENE.put("offHandSyncTicks", offHandSyncTicks);
        SCENE.put("offHandPre", offHandPre);
        SCENE.put("offHandActive", offHandActive);
        SCENE.put("offHandAfter", offHandAfter);
        SCENE.put("offHandMessageId", offHandRound == null ? null : offHandRound.serverRefId);
        recordTransition("ttsRoundsDone");
        phase = 7;
        ticks = 0;
    }

    /**
     * 独立副手用例准备：在服务端真实 {@link EquipmentSlot#OFFHAND} 写入可辨识盾，
     * 只使用正常实体装备同步，不替客户端伪造物品。
     *
     * <p>本 profile 不驱动 {@link VoiceCallSmokeBackend#onServerTick}，因此不能把动作排进
     * 该后端的通用队列；这里改为在当前绑定的隔离服务器上直接 {@code execute}，仍由服务端
     * 线程写入原 {@code serverMaid}，并在写入后立刻回读真实槽位留证。</p>
     */
    private static void equipOffHand() {
        MinecraftServer current = server;
        EntityMaid maid = serverMaid;
        SCENE.put("offHandEquipDispatchMethod", "MinecraftServer.execute");
        SCENE.put("offHandEquipDispatchScope",
                "currently bound isolated integrated server and original serverMaid");
        if (current == null) {
            offHandEquipDispatchError = "server was not bound when the off-hand equip action "
                    + "would be dispatched";
            SCENE.put("offHandEquipDispatchError", offHandEquipDispatchError);
        } else {
            long requestedAtMs = elapsedMs();
            current.execute(() -> {
                Map<String, Object> action = new LinkedHashMap<>();
                action.put("method", "MinecraftServer.execute");
                action.put("requestedAtMs", requestedAtMs);
                action.put("atMs", elapsedMs());
                action.put("thread", Thread.currentThread().getName());
                action.put("ranOnServerThread", current.isSameThread());
                action.put("sameBoundServer", current == server);
                action.put("sameServerMaid", maid == serverMaid);
                action.put("serverMaidPresent", maid != null);
                try {
                    if (maid == null) {
                        action.put("executed", false);
                        action.put("error", "serverMaid was missing when the queued action ran");
                    } else {
                        maid.setItemSlot(EquipmentSlot.OFFHAND,
                                new ItemStack(DISTINCT_OFF_HAND_ITEM));
                        action.put("executed", true);
                        action.put("slot", EquipmentSlot.OFFHAND.getName());
                        // 写入后立即回读真实服务端槽位，不用客户端值或预期值代替。
                        action.put("stackImmediatelyAfterWrite",
                                stackInfo(maid.getItemBySlot(EquipmentSlot.OFFHAND)));
                    }
                } catch (Throwable throwable) {
                    action.put("executed", false);
                    action.put("error", throwable.getClass().getName() + ": "
                            + throwable.getMessage());
                    error("offHandEquipServerAction", throwable);
                }
                offHandEquipServerAction = action;
            });
        }
        SCENE.put("offHandEquipRequested", true);
        SCENE.put("offHandItem", BuiltInRegistries.ITEM.getKey(DISTINCT_OFF_HAND_ITEM).toString());
    }

    /** 等客户端真实同步到服务端副手盾后，用同一 TTS transcript 语义通路人造 thinking。 */
    private static void waitOffHandSyncAndRunThinking(Minecraft mc) {
        offHandSyncTicks++;
        // 服务端回调只登记 volatile 字段；这里在客户端线程汇入既有证据集合，避免并发写。
        Map<String, Object> equipAction = offHandEquipServerAction;
        if (equipAction != null) {
            SCENE.put("offHandEquipServerAction", equipAction);
            if (!offHandEquipActionRecorded) {
                offHandEquipActionRecorded = true;
                recordTransition("offHandEquipServerActionExecuted");
            }
        }
        if (offHandEquipDispatchError != null) {
            SCENE.put("offHandEquipDispatchError", offHandEquipDispatchError);
        }
        if (clientMaid == null || serverMaid == null) {
            if (offHandSyncTicks >= OFFHAND_SYNC_TIMEOUT_TICKS) {
                offHandBlockedReason = "client or server maid was missing before the independent "
                        + "off-hand thinking case";
                finishTtsRounds(mc);
            }
            return;
        }
        ItemStack serverStack = serverMaid.getItemBySlot(EquipmentSlot.OFFHAND);
        ItemStack clientStack = clientMaid.getItemBySlot(EquipmentSlot.OFFHAND);
        boolean synced = !serverStack.isEmpty()
                && serverStack.is(DISTINCT_OFF_HAND_ITEM)
                && sameStack(clientStack, serverStack);
        SCENE.put("offHandServerStack", stackInfo(serverStack));
        SCENE.put("offHandClientStack", stackInfo(clientStack));
        if (!synced) {
            if (offHandSyncTicks >= OFFHAND_SYNC_TIMEOUT_TICKS) {
                offHandBlockedReason = "real server off-hand item was not observed on the client "
                        + "within " + OFFHAND_SYNC_TIMEOUT_TICKS + " ticks; no synthesized client "
                        + "item was used";
                SCENE.put("offHandSyncTimeout", true);
                finishTtsRounds(mc);
            }
            return;
        }
        offHandClientSynced = true;
        SCENE.put("offHandClientSynced", true);
        SCENE.put("offHandSyncTicks", offHandSyncTicks);
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage)) {
            offHandBlockedReason = "VideoCallPage was no longer current before the independent "
                    + "off-hand thinking case";
            finishTtsRounds(mc);
            return;
        }
        offHandRound = new TtsRound(VoiceExpression.Visual.THINKING, "09-offhand-thinking");
        TTS_ROUNDS.add(offHandRound);
        ttsRound = offHandRound;
        ttsStep = 0;
        ttsStepTicks = 0;
        recordTransition("offHandThinkingRoundStarted");
        phase = 20;
        ticks = 0;
    }

    private static String offHandCheckStatus() {
        if (offHandBlockedReason != null) {
            return "blocked";
        }
        if (!offHandEquipAttempted) {
            return "blocked";
        }
        boolean passed = offHandRound != null && offHandRound.passed()
                && offHandItemOk(offHandPre)
                && offHandItemOk(offHandActive)
                && offHandItemOk(offHandAfter)
                && Boolean.TRUE.equals(offHandActive == null
                        ? null : offHandActive.get("leftArmUnchangedByExpression"))
                && Boolean.TRUE.equals(offHandActive == null
                        ? null : offHandActive.get("leftForeArmUnchangedByExpression"));
        return passed ? "passed" : "failed";
    }

    /** 设备槽已被夹具占满；把真实麦克风 busy 噪声计数并清零，避免误结束通话。 */
    private static void suppressTtsDeviceNoise() {
        if (!VoiceCallClient.isActive()) {
            ttsLastRecognitionFailures = 0;
            return;
        }
        try {
            Field field = VoiceCallClient.class.getDeclaredField("recognitionFailures");
            field.setAccessible(true);
            int value = field.getInt(null);
            if (value > ttsLastRecognitionFailures) {
                ttsMicNoiseCount += value - ttsLastRecognitionFailures;
            } else if (value < ttsLastRecognitionFailures) {
                ttsMicNoiseCount += value;
            }
            ttsLastRecognitionFailures = 0;
            if (value != 0) {
                field.setInt(null, 0);
            }
        } catch (Throwable throwable) {
            error("suppressTtsDeviceNoise", throwable);
        }
    }

    private static Map<String, Object> captureTtsProbe(
            Minecraft mc, String label, TtsRound round) {
        var yawnReceipt = MaidCallExpression.yawnVideoMouthReceipt();
        Map<String, Object> probe = capturePose(mc, clientMaid, label);
        probe.put("yawnVideoMouthElapsedMillis", yawnReceipt == null ? null : yawnReceipt.elapsedMillis());
        probe.put("yawnVideoMouthCueId", yawnReceipt == null ? null : yawnReceipt.cueId());
        probe.put("clientMuted", VoiceCallClient.muted());
        probe.put("yawnVideoMouthBone", yawnReceipt == null ? null : yawnReceipt.bone());
        probe.put("yawnVideoMouthHidden", yawnReceipt == null ? null : yawnReceipt.hidden());
        probe.put("yawnVideoMouthCubesHidden", yawnReceipt == null ? null : yawnReceipt.cubesHidden());
        probe.put("yawnVideoMouthScale", yawnReceipt == null ? null : List.of(
                yawnReceipt.scaleX(), yawnReceipt.scaleY(), yawnReceipt.scaleZ()));
        probe.put("ttsLabel", label);
        probe.put("expectedVisual", round.wire);
        // 显式动作证据：模型 ID、动作 ID、渲染分支和关键帧时刻在同一条探针里。
        probe.put("activeGesture", MaidCallExpression.activeGestureWire());
        probe.put("gestureElapsedMillis", MaidCallExpression.activeGestureElapsedMillis());
        probe.put("gestureAwaitingQuiet", MaidCallExpression.gestureAwaitingQuiet());
        probe.put("gestureCueId", MaidCallExpression.activeGestureCueId());
        probe.put("lastConsumedGestureCue", MaidCallExpression.lastConsumedGestureCue());
        probe.put("gestureStartCount", MaidCallExpression.gestureStartCount());
        probe.put("playbackCueId", VoiceCallClient.currentPlaybackCueId());
        probe.put("yawnMouthApplied", yawnReceipt != null
                && yawnReceipt.cueId() != null
                && yawnReceipt.cueId().equals(MaidCallExpression.activeGestureCueId()));
        probe.put("yawnMouthChecked", true);
        probe.put("renderBranch", "gecko video offscreen feed: MaidMouthRenderer.applyGecko -> "
                + "MaidVideoPose.applyGecko -> MaidCallExpression.applyGecko");
        probe.put("serverState", callInfoMap(serverCallInfo(mc)));
        VoiceCallClientState state = clientState();
        probe.put("clientCallId", state == null ? null : state.callId());
        probe.put("clientTurn", state == null ? -1 : state.turn());
        probe.put("clientPart", state == null ? -1 : state.part());
        probe.put("clientPhase", state == null || state.phase() == null
                ? null : state.phase().name());
        probe.put("clipFrame", clipFrame());
        probe.put("clipMicros", clipMicros());
        probe.put("clipRunning", clipRunning());
        probe.put("clipOpen", clipOpen());
        probe.put("audioActivePiece", audioActivePiece());
        probe.put("playedTurn", playedTurn());
        probe.put("attachAttempts", VoiceConversationSmokeBackend.visualAttachAttempts());
        probe.put("attachApplied", VoiceConversationSmokeBackend.visualAttachApplied());
        probe.put("attachRejected", VoiceConversationSmokeBackend.visualAttachRejected());
        probe.put("expressionCleared", VoiceCallClient.currentExpression() == null);
        probe.put("mouthSourceAbsent", !MaidLipSyncManager.hasSource(stableId));
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        probe.put("serverListening", info != null
                && info.phase() == VoiceCallState.Phase.LISTENING);
        probe.put("callActive", VoiceCallClient.isActive());
        return probe;
    }

    private static Map<String, Object> captureYawnReceipt(MaidCallExpression.YawnMouthReceipt receipt) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("bone", receipt.bone());
        result.put("hidden", receipt.hidden());
        result.put("cubesHidden", receipt.cubesHidden());
        result.put("scale", List.of(receipt.scaleX(), receipt.scaleY(), receipt.scaleZ()));
        result.put("cueId", receipt.cueId());
        result.put("elapsedMillis", receipt.elapsedMillis());
        return result;
    }

    private static Map<String, Object> callInfoMap(VoiceCallSmokeBackend.CallInfo info) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("present", info != null);
        if (info == null) {
            return map;
        }
        map.put("callId", info.callId());
        map.put("maidStableId", info.maidStableId());
        map.put("turn", info.turn());
        map.put("part", info.part());
        map.put("phase", info.phase() == null ? null : info.phase().name());
        map.put("muted", info.muted());
        map.put("completedTurn", info.completedTurn());
        map.put("completedPart", info.completedPart());
        map.put("pieceCount", info.pieceCount());
        map.put("refMessageId", info.refMessageId());
        map.put("refContentHash", info.refContentHash());
        map.put("refByteSize", info.refByteSize());
        map.put("refDurationMillis", info.refDurationMillis());
        map.put("visualExpression", info.visualExpression());
        return map;
    }

    private static String describeCall(VoiceCallSmokeBackend.CallInfo info) {
        if (info == null) {
            return "no-server-call";
        }
        return "callId=" + info.callId() + " turn=" + info.turn() + " part=" + info.part()
                + " phase=" + info.phase() + " muted=" + info.muted()
                + " completedTurn=" + info.completedTurn();
    }

    private static String mouthPoseName() {
        if (stableId == null) {
            return "NONE";
        }
        try {
            Optional<LipSyncController.MouthPose> pose = MaidLipSyncManager.poseIfPresent(stableId);
            return pose.map(Enum::name).orElse("NONE");
        } catch (Throwable throwable) {
            error("mouthPoseName", throwable);
            return "NONE";
        }
    }

    private static CallAudioPlayer audioPlayer() {
        try {
            Object value = staticField(VoiceCallClient.class, "AUDIO");
            return value instanceof CallAudioPlayer player ? player : null;
        } catch (Throwable throwable) {
            error("audioPlayer", throwable);
            return null;
        }
    }

    private static Clip readClip() {
        try {
            CallAudioPlayer player = audioPlayer();
            if (player == null) {
                return null;
            }
            Object session = field(player, "session");
            Object handle = field(session, "handle");
            if (handle == null) {
                return null;
            }
            Object clip = field(handle, "clip");
            return clip instanceof Clip audio ? audio : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static long clipFrame() {
        Clip clip = readClip();
        return clip == null ? -1L : clip.getLongFramePosition();
    }

    private static long clipMicros() {
        Clip clip = readClip();
        return clip == null ? -1L : clip.getMicrosecondPosition();
    }

    private static boolean clipRunning() {
        Clip clip = readClip();
        return clip != null && clip.isRunning();
    }

    private static boolean clipOpen() {
        Clip clip = readClip();
        return clip != null && clip.isOpen();
    }

    private static boolean audioActivePiece() {
        CallAudioPlayer player = audioPlayer();
        return player != null && player.hasActivePiece();
    }

    private static int playedTurn() {
        try {
            Object value = field(clientState(), "playedTurn");
            return value instanceof Number number ? number.intValue() : -1;
        } catch (Throwable throwable) {
            return -1;
        }
    }

    private static TtsRound ttsRoundFor(VoiceExpression.Visual visual) {
        for (TtsRound round : TTS_ROUNDS) {
            if (round.visual == visual) {
                return round;
            }
        }
        return null;
    }

    private static List<Map<String, Object>> ttsRoundEvidence() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (TtsRound round : TTS_ROUNDS) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("visual", round.wire);
            entry.put("passed", round.passed());
            entry.put("attempted", round.transcriptSent);
            entry.put("blockedReason", round.blockedReason);
            entry.put("callId", round.callId);
            entry.put("turn", round.turn);
            entry.put("part", round.part);
            entry.put("transcript", round.transcript);
            entry.put("cameraToolResult", VoiceConversationSmokeBackend.cameraToolResult(round.transcript));
            entry.put("screenshots", List.of(round.shotPre + ".png", round.shotActive + ".png", round.shotAfter + ".png"));
            entry.put("unmuteRequested", round.unmuteRequested);
            entry.put("sawThinking", round.sawThinking);
            entry.put("sawSynthesizing", round.sawSynth);
            entry.put("sawSpeaking", round.sawSpeaking);
            entry.put("serverVisualExpression", round.serverExpression);
            entry.put("serverRefMessageId", round.serverRefId);
            entry.put("serverRefContentHash", round.serverRefHash);
            entry.put("serverRefByteSize", round.serverRefBytes);
            entry.put("serverRefDurationMillis", round.serverRefDurationMillis);
            entry.put("attachAppliedBefore", round.attachBefore);
            entry.put("attachAppliedAfter", round.attachAfter);
            entry.put("attachRejectedBefore", round.attachRejectedBefore);
            entry.put("attachRejectedAfter", round.attachRejectedAfter);
            entry.put("clipFirstFrame", round.firstFrame);
            entry.put("clipLastFrame", round.lastFrame);
            entry.put("clipFrameAtActive", round.frameAtActive);
            entry.put("clipMicrosAtActive", round.microsAtActive);
            entry.put("clipRunningAtActive", round.clipRunningAtActive);
            entry.put("interrupted", round.interrupted);
            entry.put("completedNaturally", round.completedNaturally);
            entry.put("screenshotsOk", round.screenshotsOk);
            entry.put("quietGesture", round.quietGesture);
            entry.put("yawnCueSeen", round.yawnCueSeen);
            entry.put("yawnPlaybackCue", round.yawnPlaybackCue);
            entry.put("yawnMuteRequested", round.yawnMuteRequested);
            entry.put("yawnClientMuted", round.yawnClientMuted);
            entry.put("yawnServerMuted", round.yawnServerMuted);
            entry.put("yawnSourceAbsent", round.yawnSourceAbsent);
            entry.put("yawnSawActive", round.yawnSawActive);
            entry.put("yawnMaxElapsedMillis", round.yawnMaxElapsedMillis);
            entry.put("yawnLatestReceipt", round.yawnLatestReceipt);
            entry.put("yawnMouthApplied", round.yawnMouthApplied);
            entry.put("interruptAttempted", round.interruptAttempted);
            entry.put("gestureAtInterrupt", round.gestureAtInterrupt);
            entry.put("gestureAfterInterrupt", round.gestureAfterInterrupt);
            entry.put("gestureAwaitingQuietAfterInterrupt",
                    round.gestureAwaitingQuietAfterInterrupt);
            entry.put("gestureStartsAtInterrupt", round.gestureStartsAtInterrupt);
            entry.put("gestureStartsAfterInterrupt", round.gestureStartsAfterInterrupt);
            entry.put("lifecycleStarted", round.lifecycleStarted);
            entry.put("lifecycleCueAtStart", round.lifecycleCueAtStart);
            entry.put("lifecycleCompletedWithinCue", round.lifecycleCompletedWithinCue);
            entry.put("lifecycleReplayedWithinCue", round.lifecycleReplayedWithinCue);
            entry.put("lifecycleConsumedCue", round.lifecycleConsumedCue);
            entry.put("lifecycleCueStillPlayingAtCompletion",
                    round.lifecycleCueStillPlayingAtCompletion);
            entry.put("lifecycleCueAfterWait", round.lifecycleCueAfterWait);
            entry.put("lifecycleStartsAtStart", round.lifecycleStartsAtStart);
            entry.put("lifecycleStartsAtCompletion", round.lifecycleStartsAtCompletion);
            entry.put("lifecycleStartsAfterWait", round.lifecycleStartsAfterWait);
            entry.put("lifecycleBlockedReason", round.lifecycleBlockedReason);
            entry.put("lifecycleProbe", round.lifecycleProbe);
            entry.put("activeGesture", round.activeProbe == null
                    ? null : round.activeProbe.get("activeGesture"));
            entry.put("gestureElapsedMillis", round.activeProbe == null
                    ? null : round.activeProbe.get("gestureElapsedMillis"));
            entry.put("renderBranch", round.activeProbe == null
                    ? null : round.activeProbe.get("renderBranch"));
            entry.put("modelId", round.activeProbe == null
                    ? null : round.activeProbe.get("modelId"));
            entry.put("preProbe", round.preProbe);
            entry.put("activeProbe", round.activeProbe);
            entry.put("blinkProbe", round.blinkProbe);
            entry.put("afterProbe", round.afterProbe);
            list.add(entry);
        }
        return list;
    }

    private static Map<String, Object> ttsVisualCheck(TtsRound round) {
        String id = "tts-visual-" + round.wire;
        Map<String, Object> scenario = scenario(id);
        boolean passed = round.passed() && approachReceiptPasses(round) && limbReceiptPasses(round);
        String status = passed ? "passed"
                : (round.blockedReason != null ? "blocked" : "failed");
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("visual", round.wire);
        scenario.put("blockedReason", round.blockedReason);
        scenario.put("callId", round.callId);
        scenario.put("turn", round.turn);
        scenario.put("part", round.part);
        scenario.put("clipFrameAtActive", round.frameAtActive);
        scenario.put("serverVisualExpression", round.serverExpression);
        scenario.put("modelId", round.activeProbe == null
                ? null : round.activeProbe.get("modelId"));
        scenario.put("renderBranch", round.activeProbe == null
                ? null : round.activeProbe.get("renderBranch"));
        scenario.put("activeGesture", round.activeProbe == null
                ? null : round.activeProbe.get("activeGesture"));
        scenario.put("gestureElapsedMillis", round.activeProbe == null
                ? null : round.activeProbe.get("gestureElapsedMillis"));
        scenario.put("preProbe", round.preProbe);
        scenario.put("activeProbe", round.activeProbe);
        scenario.put("afterProbe", round.afterProbe);
        scenario.put("approachReceiptPassed", approachReceiptPasses(round));
        scenario.put("limbReceiptPassed", limbReceiptPasses(round));
        scenario.put("quietGesture", round.quietGesture);
        scenario.put("yawnMouthApplied", round.yawnMouthApplied);
        scenario.put("note", "explicit action frame captured from the actual video-page offscreen "
                + "Gecko feed; model id/action id/render branch/keyframe time are kept in the probe "
                + "and tts-rounds.json. Point is a visible示意 only and never claims a locked target.");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of("tts-rounds.json", "scene.json", "render-probes.json",
                round.shotPre + ".png", round.shotActive + ".png", round.shotAfter + ".png")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add(id + ".json");
        }
        if (round.visual == VoiceExpression.Visual.KISS && nonEmpty(outputDirectory().resolve(round.shotBlink + ".png"))) {
            evidence.add(round.shotBlink + ".png");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    private static boolean approachReceiptPasses(TtsRound round) {
        if (round.visual != VoiceExpression.Visual.KISS
                && round.visual != VoiceExpression.Visual.SQUINT_LEAN) return true;
        if (round.activeProbe == null) return false;
        double pre = number(round.preProbe, "handHeadDistance");
        double active = number(round.activeProbe, "handHeadDistance");
        double after = number(round.afterProbe, "handHeadDistance");
        double preArm = number(round.preProbe, "rightForeArmXRad");
        double activeArm = number(round.activeProbe, "rightForeArmXRad");
        double afterArm = number(round.afterProbe, "rightForeArmXRad");
        if ("geckolib:winefox".equals(round.activeProbe.get("modelId"))) {
            double opticalPre = number(round.preProbe, "opticalFaceDistance");
            double opticalActive = number(round.activeProbe, "opticalFaceDistance");
            double opticalAfter = number(round.afterProbe, "opticalFaceDistance");
            return Double.isFinite(pre) && Double.isFinite(active) && Double.isFinite(after)
                    && opticalPre - opticalActive > 0.055D && Math.abs(opticalAfter - opticalPre) < 0.08D
                    && number(round.activeProbe, "faceAlignmentCosine") > 0.85D
                    && active < pre && activeArm - preArm > Math.toRadians(45)
                    && (coordinate(round.activeProbe, "rightElbowRelative", 0)
                    - coordinate(round.activeProbe, "rightShoulderRelative", 0))
                    - (coordinate(round.preProbe, "rightElbowRelative", 0)
                    - coordinate(round.preProbe, "rightShoulderRelative", 0)) >= 0.07D
                    && Math.abs(after - pre) < 0.08D && Math.abs(afterArm - preArm) < 0.1D;
        }
        TtsRound kiss = ttsRoundFor(VoiceExpression.Visual.KISS);
        TtsRound squint = ttsRoundFor(VoiceExpression.Visual.SQUINT_LEAN);
        double kissReduction = kiss == null ? Double.NaN
                : number(kiss.preProbe, "handHeadDistance") - number(kiss.activeProbe, "handHeadDistance");
        double squintReduction = squint == null ? Double.NaN
                : number(squint.preProbe, "handHeadDistance") - number(squint.activeProbe, "handHeadDistance");
        return Double.isFinite(pre) && Double.isFinite(active) && Double.isFinite(after)
                && Double.isFinite(preArm) && Double.isFinite(activeArm) && Double.isFinite(afterArm)
                && active < pre && activeArm > preArm
                && Math.abs(after - pre) < 0.08D && Math.abs(afterArm - preArm) < 0.1D
                && squintReduction > 0.0D && kissReduction > squintReduction;
    }

    private static boolean limbReceiptPasses(TtsRound round) {
        if (round.visual != VoiceExpression.Visual.WAVE
                && round.visual != VoiceExpression.Visual.SHRUG) return true;
        if (round.activeProbe == null) return false;
        if (!"geckolib:winefox".equals(round.activeProbe.get("modelId"))) return true;
        if (round.visual == VoiceExpression.Visual.WAVE) {
            return coordinate(round.activeProbe, "leftHandRelative", 1)
                    >= coordinate(round.activeProbe, "headRelative", 1) - 0.06D
                    && Math.abs(coordinate(round.activeProbe, "leftHandRelative", 0)) >= 0.20D;
        }
        return coordinate(round.activeProbe, "rightHandRelative", 1)
                - coordinate(round.preProbe, "rightHandRelative", 1) > 0.05D
                && coordinate(round.activeProbe, "leftHandRelative", 1)
                - coordinate(round.preProbe, "leftHandRelative", 1) > 0.20D;
    }

    private static double coordinate(Map<String, Object> probe, String key, int index) {
        if (probe == null || !(probe.get(key) instanceof List<?> values)
                || values.size() <= index || !(values.get(index) instanceof Number value)) {
            return Double.NaN;
        }
        return value.doubleValue();
    }

    private static Map<String, Object> mouthPriorityCheck() {
        Map<String, Object> scenario = scenario("mouth-priority");
        boolean attempted = false;
        boolean passed = false;
        List<String> evidence = new ArrayList<>();
        for (TtsRound round : TTS_ROUNDS) {
            if (round.activeProbe == null) {
                continue;
            }
            attempted = true;
            String mouth = String.valueOf(round.activeProbe.get("mouthPose"));
            boolean mouthActive = !"NONE".equals(mouth) && !"REST_CHILL".equals(mouth);
            boolean ok = mouthActive
                    && round.activeProbe.get("mouthBone") != null
                    && Boolean.TRUE.equals(
                            round.activeProbe.get("mouthBoneUnchangedByExpression"))
                    && Boolean.TRUE.equals(
                            round.activeProbe.get("mouthBoneRestoredAfterScope"))
                    && Boolean.TRUE.equals(round.activeProbe.get("expressionVisible"))
                    && round.frameAtActive > 0L
                    && nonEmpty(outputDirectory().resolve(round.shotActive + ".png"));
            passed |= ok;
            if (ok) {
                evidence.add(round.shotActive + ".png");
            }
        }
        for (String name : List.of("tts-rounds.json", "scene.json", "render-probes.json")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        String status = passed ? "passed" : (attempted ? "failed" : "blocked");
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("checkedRounds", TTS_ROUNDS.size());
        scenario.put("note", "active probe requires non-REST local lip-sync pose + selected "
                + "video-pass mouth bone + live expression token; expression must not change "
                + "that mouth bone, and the mouth bone must be restored after the render scope. "
                + "Actual frames are the video call offscreen feed screenshots.");
        if (evidence.isEmpty()) {
            evidence.add("mouth-priority.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    /** 同一实际播放 cue 内点头自然结束后，剩余音频不得再次启动同一动作。 */
    private static Map<String, Object> gestureCueLifecycleCheck() {
        Map<String, Object> scenario = scenario("gesture-cue-lifecycle");
        TtsRound round = ttsRoundFor(VoiceExpression.Visual.NOD);
        boolean attempted = round != null && round.lifecycleStarted;
        boolean sameCue = attempted && round.lifecycleCueAtStart != null
                && round.lifecycleCueAtStart.equals(round.lifecycleCueStillPlayingAtCompletion)
                && round.lifecycleCueAtStart.equals(round.lifecycleConsumedCue)
                && round.lifecycleCueAtStart.equals(round.lifecycleCueAfterWait);
        boolean noReplay = attempted && !round.lifecycleReplayedWithinCue
                && round.lifecycleStartsAfterWait == round.lifecycleStartsAtStart;
        boolean passed = attempted && round.lifecycleCompletedWithinCue && sameCue && noReplay
                && round.lifecycleWaitTicks >= 16
                && round.lifecycleStartsAtCompletion == round.lifecycleStartsAtStart;
        String status = passed ? "passed"
                : (round != null && round.lifecycleBlockedReason != null ? "blocked"
                        : (attempted ? "failed" : "blocked"));
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("blockedReason", round == null ? "nod round did not run"
                : round.lifecycleBlockedReason);
        scenario.put("cueAtStart", round == null ? null : round.lifecycleCueAtStart);
        scenario.put("cueStillPlayingAtCompletion", round == null
                ? null : round.lifecycleCueStillPlayingAtCompletion);
        scenario.put("consumedCue", round == null ? null : round.lifecycleConsumedCue);
        scenario.put("cueAfterWait", round == null ? null : round.lifecycleCueAfterWait);
        scenario.put("completedWithinCue", round != null && round.lifecycleCompletedWithinCue);
        scenario.put("replayedWithinCue", round != null && round.lifecycleReplayedWithinCue);
        scenario.put("startsAtActive", round == null ? -1L : round.lifecycleStartsAtStart);
        scenario.put("startsAtCompletion", round == null ? -1L : round.lifecycleStartsAtCompletion);
        scenario.put("startsAfterWait", round == null ? -1L : round.lifecycleStartsAfterWait);
        scenario.put("sampledWaitTicks", round == null ? 0 : round.lifecycleWaitTicks);
        scenario.put("note", "the fixed probe.mp3 is longer than the nod action. After the node "
                + "finished naturally, the driver keeps sampling the same callId/turn/part; a "
                + "second start or changed consumed cue fails this check. The cue identity is never "
                + "the action enum itself.");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of("tts-rounds.json", "scene.json", "render-probes.json",
                "06-tts-nod-active.png", "07-tts-nod-after.png")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("gesture-cue-lifecycle.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    /** 主动打断必须立刻清空正在播放的手势和待播哈欠，不能等下一次渲染帧。 */
    private static Map<String, Object> gestureInterruptCheck() {
        Map<String, Object> scenario = scenario("gesture-interrupt-cleanup");
        TtsRound round = ttsRoundFor(VoiceExpression.Visual.SQUINT_LEAN);
        boolean attempted = round != null && round.interruptAttempted;
        boolean activeBefore = attempted && round.wire.equals(round.gestureAtInterrupt);
        boolean passed = activeBefore && round.gestureAfterInterrupt == null
                && !round.gestureAwaitingQuietAfterInterrupt
                && round.gestureStartsAfterInterrupt == round.gestureStartsAtInterrupt
                && round.interrupted && round.afterProbe != null
                && Boolean.TRUE.equals(round.afterProbe.get("serverListening"));
        String status = passed ? "passed" : (attempted ? "failed" : "blocked");
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("blockedReason", attempted ? null
                : "gesture interrupt round did not run");
        scenario.put("gestureAtInterrupt", round == null ? null : round.gestureAtInterrupt);
        scenario.put("gestureAfterInterrupt", round == null ? null : round.gestureAfterInterrupt);
        scenario.put("gestureAwaitingQuietAtInterrupt", round != null
                && round.gestureAwaitingQuietAtInterrupt);
        scenario.put("gestureAwaitingQuietAfterInterrupt", round != null
                && round.gestureAwaitingQuietAfterInterrupt);
        scenario.put("startsAtInterrupt", round == null ? -1L : round.gestureStartsAtInterrupt);
        scenario.put("startsAfterInterrupt", round == null
                ? -1L : round.gestureStartsAfterInterrupt);
        scenario.put("note", "real VoiceCallClient.interrupt() is issued while the gesture is "
                + "active; the render-layer gesture and any pending quiet gesture must be null in "
                + "the same client tick, and the call must stay active in LISTENING afterwards.");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of("tts-rounds.json", "scene.json", "render-probes.json",
                "06-tts-squint_lean-active.png", "07-tts-squint_lean-after.png")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("gesture-interrupt-cleanup.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    private static Map<String, Object> expressionResetCheck() {
        Map<String, Object> scenario = scenario("expression-reset");
        int attempted = 0;
        boolean allReset = true;
        List<String> evidence = new ArrayList<>();
        for (TtsRound round : TTS_ROUNDS) {
            if (!round.transcriptSent) {
                continue;
            }
            attempted++;
            boolean reset = round.afterProbe != null
                    && Boolean.TRUE.equals(round.afterProbe.get("expressionCleared"))
                    && Boolean.TRUE.equals(round.afterProbe.get("mouthSourceAbsent"))
                    && Boolean.TRUE.equals(round.afterProbe.get("callActive"));
            allReset &= reset;
            if (reset) {
                evidence.add(round.shotAfter + ".png");
            }
        }
        boolean passed = attempted > 0 && allReset;
        String status = passed ? "passed" : (attempted > 0 ? "failed" : "blocked");
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("attemptedRounds", attempted);
        scenario.put("note", "after natural PLAYED or real INTERRUPT, client expression must be "
                + "null and the local lip-sync source absent while the call stays active.");
        for (String name : List.of("tts-rounds.json", "scene.json", "render-probes.json")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("expression-reset.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    private static final class TtsRound {
        private final VoiceExpression.Visual visual;
        private final String wire;
        private final String shotPre;
        private final String shotActive;
        private final String shotAfter;
        private final String shotBlink;
        private boolean unmuteRequested;
        private boolean transcriptSent;
        private int turn = -1;
        private int part = -1;
        private String callId;
        private String transcript;
        private int attachBefore = -1;
        private int attachAfter = -1;
        private int attachRejectedBefore = -1;
        private int attachRejectedAfter = -1;
        private boolean sawThinking;
        private boolean sawSynth;
        private boolean sawSpeaking;
        private String serverRefId;
        private String serverRefHash;
        private int serverRefBytes;
        private long serverRefDurationMillis;
        private String serverExpression;
        private long firstFrame = -1L;
        private long lastFrame = -1L;
        private long frameAtActive = -1L;
        private long microsAtActive = -1L;
        private boolean clipRunningAtActive;
        private Map<String, Object> preProbe;
        private Map<String, Object> activeProbe;
        private Map<String, Object> blinkProbe;
        private Map<String, Object> afterProbe;
        private boolean returnFrameArmed;
        private MaidVideoCamera.Pose returnFramePose;
        private boolean interrupted;
        private boolean completedNaturally;
        private boolean screenshotsOk;
        private boolean finished;
        private boolean quietGesture;
        private boolean yawnCueSeen;
        private String yawnPlaybackCue;
        private boolean yawnMuteRequested;
        private boolean yawnClientMuted;
        private boolean yawnServerMuted;
        private boolean yawnSourceAbsent;
        private boolean yawnSawActive;
        private long yawnMaxElapsedMillis = -1L;
        private Map<String, Object> yawnLatestReceipt;
        private boolean yawnMouthApplied;
        private boolean interruptAttempted;
        private String gestureAtInterrupt;
        private boolean gestureAwaitingQuietAtInterrupt;
        private long gestureStartsAtInterrupt;
        private String gestureAfterInterrupt;
        private boolean gestureAwaitingQuietAfterInterrupt;
        private long gestureStartsAfterInterrupt;
        private boolean lifecycleStarted;
        private boolean lifecycleSawActive;
        private String lifecycleCueAtStart;
        private long lifecycleStartsAtStart;
        private boolean lifecycleCompletedWithinCue;
        private boolean lifecycleReplayedWithinCue;
        private long lifecycleCompletedAtMs = -1L;
        private String lifecycleConsumedCue;
        private String lifecycleCueStillPlayingAtCompletion;
        private long lifecycleStartsAtCompletion;
        private long lifecycleStartsAfterWait = -1L;
        private String lifecycleCueAfterWait;
        private int lifecycleWaitTicks;
        private String lifecycleBlockedReason;
        private Map<String, Object> lifecycleProbe;
        private String blockedReason;

        private TtsRound(VoiceExpression.Visual visual) {
            this.visual = visual;
            this.wire = visual.wireName();
            // 原四轮沿用既有文件名，避免改变已审核证据的命名。
            this.shotPre = "05-tts-" + wire + "-pre";
            this.shotActive = "06-tts-" + wire + "-active";
            this.shotAfter = "07-tts-" + wire + "-after";
            this.shotBlink = "06-tts-" + wire + "-return-blink";
        }

        private TtsRound(VoiceExpression.Visual visual, String shotPrefix) {
            this.visual = visual;
            this.wire = visual.wireName();
            this.shotPre = shotPrefix + "-pre";
            this.shotActive = shotPrefix + "-active";
            this.shotAfter = shotPrefix + "-after";
            this.shotBlink = shotPrefix + "-return-blink";
        }

        private boolean passed() {
            if (blockedReason != null || !finished || !screenshotsOk
                    || !transcriptSent || callId == null || turn < 0) {
                return false;
            }
            if (serverExpression == null || !serverExpression.equals(wire)
                    || serverRefId == null || serverRefHash == null
                    || serverRefDurationMillis <= 0L) {
                return false;
            }
            if (visual == VoiceExpression.Visual.YAWN) {
                // 哈欠不要求在 SPEAKING 帧出现，而要求真实安静间隙里手势确实激活。
                if (!quietGesture || activeProbe == null
                        || !"yawn".equals(activeProbe.get("activeGesture"))
                        || !Boolean.TRUE.equals(activeProbe.get("yawnMouthApplied"))
                        || !"jingya".equals(activeProbe.get("yawnVideoMouthBone"))
                        || !Boolean.FALSE.equals(activeProbe.get("yawnVideoMouthHidden"))
                        || !Boolean.FALSE.equals(activeProbe.get("yawnVideoMouthCubesHidden"))
                        || !(activeProbe.get("yawnVideoMouthScale") instanceof List<?> scale)
                        || scale.size() != 3 || scale.stream().anyMatch(
                                value -> !(value instanceof Number n) || n.floatValue() == 0.0F)) {
                    return false;
                }
                if (afterProbe == null
                        || !Boolean.TRUE.equals(afterProbe.get("expressionCleared"))
                        || !Boolean.TRUE.equals(afterProbe.get("mouthSourceAbsent"))
                        || !Boolean.TRUE.equals(afterProbe.get("callActive"))) {
                    return false;
                }
                return completedNaturally
                        && attachAfter > attachBefore
                        && attachRejectedAfter == attachRejectedBefore;
            }
            if (firstFrame <= 0L || frameAtActive <= 0L || lastFrame < firstFrame) {
                return false;
            }
            if (activeProbe == null
                    || !Boolean.TRUE.equals(activeProbe.get("expressionVisible"))
                    || !wire.equals(activeProbe.get("expression"))) {
                return false;
            }
            if (visual.isGesture() && !wire.equals(activeProbe.get("activeGesture"))) {
                return false;
            }
            if (!visual.isGesture()) {
                String mouth = String.valueOf(activeProbe.get("mouthPose"));
                if ("NONE".equals(mouth) || "REST_CHILL".equals(mouth)
                        || activeProbe.get("mouthBone") == null
                        || !Boolean.TRUE.equals(
                                activeProbe.get("mouthBoneUnchangedByExpression"))) {
                    return false;
                }
            }
            if (afterProbe == null
                    || !Boolean.TRUE.equals(afterProbe.get("expressionCleared"))
                    || !Boolean.TRUE.equals(afterProbe.get("mouthSourceAbsent"))
                    || !Boolean.TRUE.equals(afterProbe.get("callActive"))) {
                return false;
            }
            if (interrupted ? !Boolean.TRUE.equals(afterProbe.get("serverListening"))
                    : !completedNaturally) {
                return false;
            }
            return attachAfter > attachBefore
                    && attachRejectedAfter == attachRejectedBefore;
        }
    }

    // ------------------------------------------------------------------
    // 收尾与回执
    // ------------------------------------------------------------------

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        if (dialogueRecording) {
            dialogueFailure = "fixture stopped before recording completed";
            dialogueRecording = false;
            if (localTtsFixture != null) localTtsFixture.endDialogue();
            restoreNaturalTurn();
            writeDialogueRecording();
        }
        try {
            cleanup();
            writeAcceptance();
        } catch (Throwable throwable) {
            error("writeAcceptance", throwable);
        } finally {
            if (mc != null) {
                mc.stop();
            }
        }
    }

    private static void cleanup() {
        try {
            VoiceCallClient.hangup();
        } catch (Throwable ignored) {
            // Cleanup does not change the observed scene status.
        }
        try {
            VoiceCallSmokeBackend.restoreFakeCredentials();
        } catch (Throwable ignored) {
            // Cleanup does not change the observed scene status.
        }
        try {
            restoreServerAdapters(server);
        } catch (Throwable ignored) {
            // Cleanup does not change the observed scene status.
        }
        if (localTtsFixture != null) {
            localTtsFixture.close();
            localTtsFixture = null;
        }
        try {
            HuhuTalkClientSettings.setRealisticVideoCall(originalRealisticVideo);
        } catch (Throwable ignored) {
            // Cleanup does not change the observed scene status.
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            mc.options.guiScale().set(originalGuiScale);
            mc.options.fov().set(originalFov);
            mc.options.hideGui = originalHideGui;
        } catch (Throwable ignored) {
            // Cleanup does not change the observed scene status.
        }
        if (leaseOne != null) {
            leaseOne.close();
        }
        if (leaseTwo != null) {
            leaseTwo.close();
        }
    }

    private static Map<String, Object> dialogueRecordingCheck(Path output) {
        List<String> evidence = new ArrayList<>();
        boolean ok = false;
        try {
            Path result = output.resolve("dialogue-recording.json");
            var json = com.google.gson.JsonParser.parseString(Files.readString(result)).getAsJsonObject();
            evidence.add("dialogue-recording.json");
            var frames = json.getAsJsonArray("frames");
            java.util.Set<String> files = new java.util.HashSet<>();
            long previous = -1, first = -1, last = -1;
            int stage = 0, thinkingRuns = 0, nodRuns = 0, smileRuns = 0;
            String lastExpression = "", lastGesture = "";
            boolean continuous = frames.size() > 1;
            for (var element : frames) {
                var frame = element.getAsJsonObject();
                String file = frame.get("file").getAsString();
                long time = frame.get("timeMs").getAsLong();
                if (!files.add(file) || !nonEmpty(output.resolve(file)) || time <= previous
                        || (previous >= 0 && time - previous > 200)) continuous = false;
                if (first < 0) first = time;
                previous = last = time;
                var observed = frame.getAsJsonObject("observed");
                String expression = !observed.has("expression") || observed.get("expression").isJsonNull() ? "" : observed.get("expression").getAsString();
                String gesture = !observed.has("gesture") || observed.get("gesture").isJsonNull() ? "" : observed.get("gesture").getAsString();
                if ("thinking".equals(expression) && !expression.equals(lastExpression)) thinkingRuns++;
                if ("nod".equals(gesture) && !gesture.equals(lastGesture)) nodRuns++;
                if ("smile2".equals(expression) && !expression.equals(lastExpression)) smileRuns++;
                lastExpression = expression; lastGesture = gesture;
                if (stage == 0 && "thinking".equals(expression)) { stage++; evidence.add(file); }
                else if (stage == 1 && "nod".equals(gesture)) { stage++; evidence.add(file); }
                else if (stage == 2 && "smile2".equals(expression)) { stage++; evidence.add(file); }
            }
            boolean rate = last > first && (frames.size() - 1) * 1000.0 / (last - first) >= 15.0;
            ok = (!json.has("failure") || json.get("failure").isJsonNull()) && json.get("cleanSingleRequest").getAsBoolean()
                    && json.get("singleAudio").getAsBoolean() && json.get("transcriptSent").getAsBoolean()
                    && json.get("playbackObserved").getAsBoolean() && json.get("playedAcknowledged").getAsBoolean()
                    && json.get("audioStartMs").getAsLong() > first && json.get("audioStartMs").getAsLong() < last
                    && (json.has("natural") && json.get("natural").getAsBoolean()
                        ? json.has("callTurnEvents") && json.getAsJsonArray("callTurnEvents").size() > 0
                            && json.get("qwenRequests").getAsInt() == 1
                        : holdDialogue() ? json.get("qwenRequests").getAsInt() == (dialogueLive ? 1 : 0)
                            && smileRuns >= 1 && thinkingRuns == 0 && nodRuns == 0
                        : replayDialogue() ? json.has("replayWave") && json.get("replayWave").getAsBoolean() && smileRuns >= 1
                        : stage == 3 && thinkingRuns == 1 && nodRuns == 1 && smileRuns == 1)
                    && continuous && rate;
        } catch (Exception exception) {
            errorNote("dialogueRecordingCheck", exception.toString());
        }
        return check(ok ? "passed" : "failed", evidence);
    }

    private static void writeAcceptance() throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);

        // 独立实际 TTS 轮次证据：每轮 token/服务端引用/命中骨骼/首中尾帧和截图文件名。
        Map<String, Object> ttsRounds = new LinkedHashMap<>();
        ttsRounds.put("schema", 1);
        ttsRounds.put("profile", PROFILE);
        ttsRounds.put("rounds", ttsRoundEvidence());
        writeJson(output.resolve("tts-rounds.json"), ttsRounds);

        for (String id : REQUIRED) {
            writeJson(output.resolve(id + ".json"), scenario(id));
        }
        writeBlockedChecks(output);
        writeJson(output.resolve("hangup-actual.json"), hangupActualEvidence());
        writeJson(output.resolve("scene.json"), SCENE);
        writeJson(output.resolve("render-probes.json"), probes());
        writeJson(output.resolve("screenshots.json"), new LinkedHashMap<>(SHOTS));

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("voice-ear-pose", poseCheck("voice-ear-pose", voicePassed(),
                voiceBody(), "voice ear pose"));
        checks.put("video-front-pose", poseCheck("video-front-pose", videoPassed(),
                videoBody(), "video front pose"));
        checks.put("mode-switch", poseCheck("mode-switch", modeSwitchPassed(),
                voiceBody() && videoBody(), "voice/video switch"));
        checks.put("hangup-disconnect-reset", hangupDisconnectCheck());
        checks.put("conflict-recovery", conflictRecoveryCheck());
        Map<String, Object> handheldResult = handheldVideo == null
                ? check("failed", List.of()) : handheldVideo.result(output);
        Map<String, Object> framingResult = realVideoFramingCheck();
        if (!"passed".equals(handheldResult.get("status"))) {
            framingResult.put("status", "failed");
            scenario("real-video-framing").put("ok", false);
            scenario("real-video-framing").put("status", "failed");
        }
        checks.put("real-video-framing", framingResult);
        checks.put("video-idle-loop-stability", videoIdleLoopCheck());
        checks.put(HandheldVideoAcceptance.CHECK, handheldResult);
        checks.put(HandheldVideoAcceptance.FULL_SURFACE_CHECK, handheldVideo == null
                ? check("failed", List.of()) : handheldVideo.fullSurfaceResult(output));
        if (holdDialogue() || (System.getenv("HUHUTALK_DIALOGUE_SAMPLE_MP3") != null
                && !System.getenv("HUHUTALK_DIALOGUE_SAMPLE_MP3").isBlank())) {
            checks.put("dialogue-recording", dialogueRecordingCheck(output));
        }
        for (String id : BLOCKED) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("status", "blocked");
            check.put("evidence", List.of(BLOCKED_EVIDENCE));
            checks.put(id, check);
        }
        // TTS 四轮按真实结果汇总；缺失轮次保持 blocked，不能借用其他轮截图或空证据通过。
        for (VoiceExpression.Visual visual : TTS_VISUALS) {
            String id = "tts-visual-" + visual.wireName();
            TtsRound round = ttsRoundFor(visual);
            if (round == null) {
                Map<String, Object> scenario = scenario(id);
                scenario.put("ok", false);
                scenario.put("status", "blocked");
                scenario.put("blocked", true);
                scenario.put("visual", visual.wireName());
                scenario.put("blockedReason", "tts round did not start before the driver finished");
                List<String> evidence = new ArrayList<>();
                if (nonEmpty(output.resolve("tts-rounds.json"))) {
                    evidence.add("tts-rounds.json");
                }
                if (evidence.isEmpty()) {
                    evidence.add(id + ".json");
                }
                scenario.put("evidence", evidence);
                checks.put(id, check("blocked", evidence));
            } else {
                checks.put(id, ttsVisualCheck(round));
            }
        }
        checks.put("video-camera-tool", videoCameraToolCheck());
        checks.put("mouth-priority", mouthPriorityCheck());
        checks.put("gesture-cue-lifecycle", gestureCueLifecycleCheck());
        checks.put("gesture-interrupt-cleanup", gestureInterruptCheck());
        checks.put("expression-reset", expressionResetCheck());
        checks.put("offhand-thinking-item", offHandThinkingCheck());
        // 上面的检查会补充 status/evidence，回写一次确保单项场景文件与总回执一致。
        for (String id : REQUIRED) {
            writeJson(output.resolve(id + ".json"), scenario(id));
        }

        Map<String, Object> acceptance = new LinkedHashMap<>();
        acceptance.put("schema", 1);
        acceptance.put("profile", PROFILE);
        acceptance.put("completed", true);
        acceptance.put("checks", checks);
        acceptance.put("stableId", stableId);
        acceptance.put("modelId", SCENE.get("clientModelId"));
        acceptance.put("requestedModelId", MODEL_ID);
        acceptance.put("clientModelIdMatchesRequested", modelSyncPassed());
        acceptance.put("callId", voiceCallId);
        acceptance.put("voiceCallId", voiceCallId);
        acceptance.put("videoCallId", videoCallId);
        acceptance.put("callMute", callMute);
        acceptance.put("hangupObserved", hangupObserved);
        acceptance.put("hangupActualPassed", hangupActualPassed());
        acceptance.put("cameraState", SCENE.get("cameraState"));
        acceptance.put("distinctMainHandItem", SCENE.get("distinctMainHandItem"));
        acceptance.put("clientMainHandSynced", clientMainHandSynced);
        acceptance.put("itemBeforeCall", itemBeforeCall);
        acceptance.put("itemDuringVoice", itemDuringVoice);
        acceptance.put("itemDuringVideo", itemDuringVideo);
        acceptance.put("itemAfterHangup", itemAfterHangup);
        acceptance.put("videoFramingProbe", videoFramingProbe);
        acceptance.put("videoPageFramingScreenshot", "08-video-page-framing.png");
        acceptance.put("offHandItemCoverage", SCENE.get("offHandItemCoverage"));
        acceptance.put("offHandItemNote", SCENE.get("offHandItemNote"));
        acceptance.put("offHandItem", SCENE.get("offHandItem"));
        acceptance.put("offHandEquipDispatchMethod", SCENE.get("offHandEquipDispatchMethod"));
        acceptance.put("offHandEquipServerAction", offHandEquipServerAction);
        acceptance.put("offHandEquipDispatchError", offHandEquipDispatchError);
        acceptance.put("offHandClientSynced", offHandClientSynced);
        acceptance.put("offHandCheckStatus", offHandCheckStatus());
        acceptance.put("offHandBlockedReason", offHandBlockedReason);
        acceptance.put("offHandMessageId", offHandRound == null ? null : offHandRound.serverRefId);
        acceptance.put("offHandPre", offHandPre);
        acceptance.put("offHandActive", offHandActive);
        acceptance.put("offHandAfter", offHandAfter);
        acceptance.put("disconnectObserved", disconnectObserved);
        acceptance.put("disconnectStatus", SCENE.get("disconnectCheckStatus"));
        acceptance.put("disconnectNotRunReason", SCENE.get("disconnectNotRunReason"));
        acceptance.put("reentry", REENTRY);
        acceptance.put("reentryPassed", reentryEvidencePassed());
        acceptance.put("reentryStatus", SCENE.get("reentryCheckStatus"));
        acceptance.put("reentryFailureBoundary", SCENE.get("reentryFailureBoundary"));
        acceptance.put("reentryRedialCallId", redialAfterReentryCallId);
        acceptance.put("reentryRedialReason", redialAfterReentryReason);
        acceptance.put("transitions", TRANSITIONS);
        acceptance.put("probes", PROBES.keySet());
        acceptance.put("screenshots", SHOTS.keySet());
        acceptance.put("errors", ERRORS);
        acceptance.put("elapsedMs", elapsedMs());
        writeJson(output.resolve("acceptance.json"), acceptance);
    }

    private static Map<String, Object> videoCameraToolCheck() {
        List<String> evidence = new ArrayList<>();
        evidence.add("tts-rounds.json");
        boolean passed = true;
        List<Map<String, Object>> rounds = new ArrayList<>();
        VoiceExpression.Visual[] visuals = {VoiceExpression.Visual.SMILE2, VoiceExpression.Visual.CURIOUS, VoiceExpression.Visual.LOOK_AROUND};
        List<List<Integer>> expected = List.of(List.of(0, -10, 0), List.of(30, -30, 30), List.of(0, 0, 0));
        for (int i = 0; i < visuals.length; i++) {
            TtsRound round = ttsRoundFor(visuals[i]);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("visual", visuals[i].wireName());
            String result = round == null ? null : VoiceConversationSmokeBackend.cameraToolResult(round.transcript);
            Map<String, Object> before = round == null ? null : round.preProbe;
            Map<String, Object> after = round == null ? null : round.activeProbe;
            List<Integer> target = expected.get(i);
            boolean offsets = after != null && target.equals(after.get("cameraOffsets"));
            boolean receipt = result != null && result.contains("pitch=" + target.get(0))
                    && result.contains("yaw=" + target.get(1)) && result.contains("roll=" + target.get(2));
            boolean direction = false;
            if (before != null && after != null) {
                for (String axis : List.of("cameraYaw", "cameraPitch", "cameraRoll")) {
                    if (before.get(axis) instanceof Number a && after.get(axis) instanceof Number b) {
                        double delta = Math.abs(((b.doubleValue() - a.doubleValue() + 540.0) % 360.0) - 180.0);
                        direction |= delta > 2.0;
                    }
                }
            }
            boolean axes = false;
            if (after != null && after.get("cameraYaw") instanceof Number yaw
                    && after.get("cameraPitch") instanceof Number pitch
                    && after.get("cameraRoll") instanceof Number roll
                    && after.get("cameraDefaultYaw") instanceof Number defaultYaw
                    && after.get("cameraDefaultPitch") instanceof Number defaultPitch) {
                double yawError = Math.IEEEremainder(yaw.doubleValue() - defaultYaw.doubleValue() - target.get(1), 360.0);
                double pitchError = defaultPitch.doubleValue() - pitch.doubleValue() - target.get(0);
                double rollError = Math.IEEEremainder(roll.doubleValue() - target.get(2), 360.0);
                item.put("axisErrors", List.of(pitchError, yawError, rollError));
                axes = Math.abs(yawError) <= 0.6 && Math.abs(pitchError) <= 0.6 && Math.abs(rollError) <= 0.6;
            }
            String shot = round == null ? null : round.shotActive + ".png";
            boolean screenshot = shot != null && nonEmpty(outputDirectory().resolve(shot));
            if (screenshot) evidence.add(shot);
            item.put("toolResult", result);
            item.put("expectedOffsets", target);
            item.put("before", before);
            item.put("active", after);
            item.put("directionChanged", direction);
            item.put("axesMatch", axes);
            item.put("screenshot", shot);
            item.put("passed", offsets && receipt && direction && axes && screenshot);
            passed &= offsets && receipt && direction && axes && screenshot;
            rounds.add(item);
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("mode", "standard TLM tool_calls through real voice callback and video client");
        raw.put("rounds", rounds);
        raw.put("status", passed ? "passed" : "failed");
        try { writeJson(outputDirectory().resolve("video-camera-tool.json"), raw); }
        catch (Exception exception) { throw new RuntimeException(exception); }
        evidence.add("video-camera-tool.json");
        return check(passed ? "passed" : "failed", evidence);
    }

    private static Map<String, Object> hangupActualEvidence() {
        Map<String, Object> hangup = new LinkedHashMap<>();
        hangup.put("schema", 1);
        hangup.put("profile", PROFILE);
        hangup.put("status", hangupActualPassed() ? "passed" : "blocked");
        hangup.put("source", "actual VoiceCallClient.hangup() after the real video call; "
                + "client inactive and server call count 0");
        hangup.put("hangupObserved", hangupObserved);
        hangup.put("clientInactive", SCENE.get("hangupClientInactive"));
        hangup.put("serverCallCount", SCENE.get("hangupServerCallCount"));
        hangup.put("screenshot", "04-after-hangup.png");
        hangup.put("screenshotPresent",
                nonEmpty(outputDirectory().resolve("04-after-hangup.png")));
        hangup.put("probeAvailable", probeBody(hangupProbe));
        hangup.put("phoneInUseAfterHangup", hangupProbe == null
                ? null : hangupProbe.get("phoneInUse"));
        hangup.put("poseEvidenceSource", "manual_pose_recompute_diagnostic");
        hangup.put("note", "this records the real hangup and restored idle pose only; it is not "
                + "evidence for a simulated network disconnect");
        return hangup;
    }

    private static boolean hangupActualPassed() {
        return hangupObserved && probeBody(hangupProbe)
                && !Boolean.TRUE.equals(hangupProbe.get("phoneInUse"))
                && nonEmpty(outputDirectory().resolve("04-after-hangup.png"));
    }

    private static Map<String, Object> hangupDisconnectCheck() {
        Map<String, Object> scenario = scenario("hangup-disconnect-reset");
        boolean hangupPassed = hangupActualPassed();
        boolean disconnectPassed = disconnectEvidencePassed();
        boolean reentryPassed = reentryEvidencePassed();
        boolean passed = hangupPassed && disconnectPassed && reentryPassed;
        boolean disconnectAttempted = disconnectRequested || disconnectBefore != null;
        boolean reentryAttempted = reentryOpenRequested || reentryOpenIssued;
        boolean attempted = disconnectAttempted || reentryAttempted;
        String status = passed ? "passed" : (attempted ? "failed" : "blocked");
        scenario.put("ok", passed);
        scenario.put("status", status);
        if ("blocked".equals(status)) {
            scenario.put("blocked", true);
        } else {
            scenario.remove("blocked");
        }
        scenario.put("hangupActualPassed", hangupPassed);
        scenario.put("hangupObserved", hangupObserved);
        scenario.put("disconnectObserved", disconnectObserved);
        scenario.put("disconnectAttempted", disconnectAttempted);
        scenario.put("disconnectEvidencePassed", disconnectPassed);
        scenario.put("disconnectCheckStatus", SCENE.get("disconnectCheckStatus"));
        scenario.put("disconnectNotRunReason", SCENE.get("disconnectNotRunReason"));
        scenario.put("disconnectBefore", disconnectBefore);
        scenario.put("disconnectAfter", disconnectAfter);
        scenario.put("sameProcessReentryObserved",
                Boolean.TRUE.equals(SCENE.get("sameProcessReentryObserved")));
        scenario.put("reentryAttempted", reentryAttempted);
        scenario.put("reentryEvidencePassed", reentryPassed);
        scenario.put("reentryCheckStatus", SCENE.get("reentryCheckStatus"));
        scenario.put("reentryFailureBoundary", SCENE.get("reentryFailureBoundary"));
        scenario.put("reentryFailureDetail", SCENE.get("reentryFailureDetail"));
        scenario.put("reentry", REENTRY);
        scenario.put("reentryRedialStatus", redialAfterReentryStatus);
        scenario.put("reentryRedialCallId", redialAfterReentryCallId);
        scenario.put("reentryRedialReason", redialAfterReentryReason);
        scenario.put("reentryVerified", "verified".equals(redialAfterReentryStatus));
        scenario.put("note", passed
                ? "actual hangup, the original real normal world-exit disconnect, and the same-JVM "
                + "openWorld re-entry with the same save path/maid UUID/stableId and a real new "
                + "call ID followed by a real hangup/reset all passed"
                : "actual hangup and/or the original real disconnect and/or the same-JVM re-entry "
                + "redial chain did not pass; the original before/after state, re-entry identity "
                + "and the unverified boundary are recorded separately");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of("hangup-disconnect-reset.json", "hangup-actual.json",
                "scene.json", "render-probes.json", "04-after-hangup.png")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("hangup-actual.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    /**
     * 主手道具互斥与恢复：同一服务端道具槽、客户端实际同步、持机截图只看到手机、
     * 挂断后原物品和数量恢复。三段截图都来自同一斜侧实际第三人称渲染帧。
     */
    private static Map<String, Object> conflictRecoveryCheck() {
        Map<String, Object> scenario = scenario("conflict-recovery");
        boolean beforeOk = itemBeforeCall != null
                && Boolean.TRUE.equals(itemBeforeCall.get("clientMatchesDistinctItem"))
                && Boolean.TRUE.equals(itemBeforeCall.get("clientMatchesServer"))
                && !Boolean.TRUE.equals(itemBeforeCall.get("phoneInUse"))
                && nonEmpty(outputDirectory().resolve("01-idle.png"));
        boolean voiceOk = itemDuringVoice != null
                && Boolean.TRUE.equals(itemDuringVoice.get("phoneInUse"))
                && Boolean.TRUE.equals(itemDuringVoice.get("clientMatchesDistinctItem"))
                && Boolean.TRUE.equals(itemDuringVoice.get("clientMatchesServer"))
                && Boolean.TRUE.equals(itemDuringVoice.get("heldItemSuppressedForPhone"))
                && nonEmpty(outputDirectory().resolve("02-voice-ear.png"));
        boolean videoOk = itemDuringVideo != null
                && Boolean.TRUE.equals(itemDuringVideo.get("phoneInUse"))
                && Boolean.TRUE.equals(itemDuringVideo.get("clientMatchesDistinctItem"))
                && Boolean.TRUE.equals(itemDuringVideo.get("clientMatchesServer"))
                && Boolean.TRUE.equals(itemDuringVideo.get("heldItemSuppressedForPhone"))
                && nonEmpty(outputDirectory().resolve("03-video-front.png"));
        boolean afterOk = itemAfterHangup != null
                && !Boolean.TRUE.equals(itemAfterHangup.get("phoneInUse"))
                && Boolean.TRUE.equals(itemAfterHangup.get("clientMatchesDistinctItem"))
                && Boolean.TRUE.equals(itemAfterHangup.get("clientMatchesServer"))
                && sameStackInfo(itemBeforeCall == null ? null : itemBeforeCall.get("clientMainHand"),
                        itemAfterHangup.get("clientMainHand"))
                && nonEmpty(outputDirectory().resolve("04-after-hangup.png"));
        boolean attempted = itemBeforeCall != null || itemDuringVoice != null
                || itemDuringVideo != null || itemAfterHangup != null;
        boolean passed = beforeOk && voiceOk && videoOk && afterOk;
        String status = passed ? "passed" : (attempted ? "failed" : "blocked");
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("beforeOk", beforeOk);
        scenario.put("voiceOk", voiceOk);
        scenario.put("videoOk", videoOk);
        scenario.put("afterOk", afterOk);
        scenario.put("clientMainHandSynced", clientMainHandSynced);
        scenario.put("distinctItem", SCENE.get("distinctMainHandItem"));
        scenario.put("beforeCall", itemBeforeCall);
        scenario.put("duringVoice", itemDuringVoice);
        scenario.put("duringVideo", itemDuringVideo);
        scenario.put("afterHangup", itemAfterHangup);
        scenario.put("screenshots", List.of("01-idle.png", "02-voice-ear.png",
                "03-video-front.png", "04-after-hangup.png"));
        scenario.put("note", "the distinguishable main-hand item is equipped by the real server "
                + "before the maid is tracked and is observed on the client before dialing. The "
                + "phone/held-item mutual exclusion comes from PhoneInHandLayer.isUsingPhone + "
                + "GeckoLayerMaidHeldMixin, not from deleting the inventory stack; the same stack "
                + "and count must remain after hangup");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of("01-idle.png", "02-voice-ear.png", "03-video-front.png",
                "04-after-hangup.png", "scene.json", "render-probes.json",
                "conflict-recovery.json")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("conflict-recovery.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    /**
     * 独立副手道具 thinking：服务端真实副手槽、客户端同步、同一 transcript 语义通路、
     * 活动帧头表情/口型、道具仍在副手，以及左臂/左前臂同一 tick 内未被表情改写。
     */
    private static Map<String, Object> offHandThinkingCheck() {
        Map<String, Object> scenario = scenario("offhand-thinking-item");
        boolean attempted = offHandEquipAttempted;
        boolean roundOk = offHandRound != null && offHandRound.passed();
        boolean itemPreOk = offHandItemOk(offHandPre);
        boolean itemActiveOk = offHandItemOk(offHandActive);
        boolean itemAfterOk = offHandItemOk(offHandAfter);
        boolean leftArmOk = offHandActive != null
                && Boolean.TRUE.equals(offHandActive.get("leftArmUnchangedByExpression"))
                && Boolean.TRUE.equals(offHandActive.get("leftForeArmUnchangedByExpression"));
        String prefix = "09-offhand-thinking";
        boolean shots = nonEmpty(outputDirectory().resolve(prefix + "-pre.png"))
                && nonEmpty(outputDirectory().resolve(prefix + "-active.png"))
                && nonEmpty(outputDirectory().resolve(prefix + "-after.png"));
        String status = offHandBlockedReason != null
                ? "blocked"
                : (attempted && roundOk && itemPreOk && itemActiveOk && itemAfterOk
                        && leftArmOk && shots ? "passed" : (attempted ? "failed" : "blocked"));
        boolean passed = "passed".equals(status);
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("blocked", "blocked".equals(status));
        scenario.put("blockedReason", offHandBlockedReason);
        scenario.put("attempted", attempted);
        scenario.put("clientOffHandSynced", offHandClientSynced);
        scenario.put("offHandItem", SCENE.get("offHandItem"));
        scenario.put("equipDispatchMethod", SCENE.get("offHandEquipDispatchMethod"));
        scenario.put("equipServerAction", offHandEquipServerAction);
        scenario.put("equipDispatchError", offHandEquipDispatchError);
        scenario.put("offHandSyncTicks", offHandSyncTicks);
        scenario.put("roundPassed", roundOk);
        scenario.put("messageId", offHandRound == null ? null : offHandRound.serverRefId);
        scenario.put("callId", offHandRound == null ? null : offHandRound.callId);
        scenario.put("turn", offHandRound == null ? null : offHandRound.turn);
        scenario.put("transcript", offHandRound == null ? null : offHandRound.transcript);
        scenario.put("serverVisualExpression", offHandRound == null
                ? null : offHandRound.serverExpression);
        scenario.put("headExpression", offHandActive == null
                ? null : offHandActive.get("expression"));
        scenario.put("mouthPose", offHandActive == null ? null : offHandActive.get("mouthPose"));
        scenario.put("leftArmUnchangedByExpression", offHandActive == null
                ? null : offHandActive.get("leftArmUnchangedByExpression"));
        scenario.put("leftForeArmUnchangedByExpression", offHandActive == null
                ? null : offHandActive.get("leftForeArmUnchangedByExpression"));
        scenario.put("itemBefore", offHandPre);
        scenario.put("itemActive", offHandActive);
        scenario.put("itemAfter", offHandAfter);
        scenario.put("screenshots", List.of(prefix + "-pre.png", prefix + "-active.png",
                prefix + "-after.png"));
        scenario.put("note", "real server OFFHAND item is equipped after the original four visual "
                + "rounds; the client equipment sync is awaited before the same real transcript "
                + "path triggers thinking. The active shot must show a thinking head expression, an "
                + "active mouth, the same off-hand item still present, and left arm/forearm bone "
                + "rotations unchanged by the expression in the same tick");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of(prefix + "-pre.png", prefix + "-active.png",
                prefix + "-after.png", "tts-rounds.json", "scene.json",
                "render-probes.json", "offhand-thinking-item.json")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("offhand-thinking-item.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    /**
     * 视频持机待机稳定性：引用连续采样实际写出的样本回执。
     * <p>缺样本/超时与真实不稳定分别给出 blocked/failed，绝不把缺失数据当成通过。</p>
     */
    private static Map<String, Object> videoIdleLoopCheck() {
        Map<String, Object> scenario = scenario("video-idle-loop-stability");
        List<String> evidence = new ArrayList<>();
        Path sampleFile = outputDirectory().resolve(VIDEO_IDLE_EVIDENCE);
        if (nonEmpty(sampleFile)) {
            evidence.add(VIDEO_IDLE_EVIDENCE);
        } else {
            // 采样未完成时仍引用已写出的场景回执，明确记录阻塞原因。
            evidence.add("video-idle-loop-stability.json");
        }
        String status;
        if (videoIdleLoopProbe == null) {
            status = "blocked";
            scenario.put("note", "idle-loop sampling did not complete (page missing or aborted); "
                    + "no pose samples were written");
        } else {
            boolean stable = Boolean.TRUE.equals(videoIdleLoopProbe.get("idleLoopStable"));
            String sampleStatus = String.valueOf(videoIdleLoopProbe.get("sampleStatus"));
            if (!"complete".equals(sampleStatus)) {
                status = "blocked";
                scenario.put("note", "idle-loop sampling ended with sampleStatus=" + sampleStatus
                        + "; missing samples or timeout must not be treated as stable");
            } else if (!stable) {
                status = "failed";
                scenario.put("note", "idle-loop pose ranges exceeded the existing thresholds");
            } else if (!videoIdleEvidenceWritten || !nonEmpty(sampleFile)) {
                status = "failed";
                scenario.put("note", "pose samples were stable but the evidence file was not written");
            } else {
                status = "passed";
                scenario.put("note", "two or more phone-hold loops sampled on consecutive client "
                        + "ticks; hand and arm ranges stayed within the existing thresholds");
            }
            scenario.put("sampleStatus", sampleStatus);
            scenario.put("idleLoopStable", stable);
            scenario.put("sampleCount", videoIdleLoopProbe.get("sampleCount"));
            scenario.put("durationMs", videoIdleLoopProbe.get("durationMs"));
            scenario.put("loopCount", videoIdleLoopProbe.get("loopCount"));
            scenario.put("cameraPoseSource", videoIdleLoopProbe.get("cameraPoseSource"));
            scenario.put("cameraRelativePositionRange",
                    videoIdleLoopProbe.get("cameraRelativePositionRange"));
            scenario.put("probe", videoIdleLoopProbe);
        }
        boolean passed = "passed".equals(status);
        scenario.put("ok", passed);
        scenario.put("status", status);
        if ("blocked".equals(status)) {
            scenario.put("blocked", true);
        } else {
            scenario.remove("blocked");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    /** 真实视频页整帧：女仆主画面+玩家小窗，附档位、环境、光照和 Iris 状态。 */
    private static Map<String, Object> realVideoFramingCheck() {
        Map<String, Object> scenario = scenario("real-video-framing");
        Map<?, ?> feeds = videoFramingProbe != null
                && videoFramingProbe.get("feeds") instanceof Map<?, ?> map ? map : null;
        boolean pageShot = nonEmpty(outputDirectory().resolve("08-video-page-framing.png"));
        boolean passed = modelSyncPassed()
                && videoFramingProbe != null
                && Boolean.TRUE.equals(videoFramingProbe.get("videoEnabled"))
                && Boolean.TRUE.equals(videoFramingProbe.get("realisticLayout"))
                && Boolean.TRUE.equals(videoFramingProbe.get("showsPlayerVideo"))
                && Boolean.TRUE.equals(videoFramingProbe.get("realisticVideoSetting"))
                && Boolean.TRUE.equals(videoFramingProbe.get("contactPortrait"))
                && feeds != null
                && Boolean.TRUE.equals(feeds.get("maidReady"))
                && Boolean.TRUE.equals(feeds.get("playerReady"))
                && videoFramingProbe.get("environment") != null
                && videoFramingProbe.get("lighting") != null
                && videoFramingProbe.get("iris") != null
                && pageShot;
        boolean attempted = videoFramingProbe != null || pageShot;
        String status = passed ? "passed" : (attempted ? "failed" : "blocked");
        scenario.put("ok", passed);
        scenario.put("status", status);
        scenario.put("videoEnabled", videoFramingProbe == null
                ? null : videoFramingProbe.get("videoEnabled"));
        scenario.put("realisticLayout", videoFramingProbe == null
                ? null : videoFramingProbe.get("realisticLayout"));
        scenario.put("showsPlayerVideo", videoFramingProbe == null
                ? null : videoFramingProbe.get("showsPlayerVideo"));
        scenario.put("contactPortrait", videoFramingProbe != null && Boolean.TRUE.equals(videoFramingProbe.get("contactPortrait")));
        scenario.put("contactPortraitCaptureResult", videoFramingProbe == null
                ? null : videoFramingProbe.get("contactPortraitCaptureResult"));
        scenario.put("mainPicture", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPicture"));
        scenario.put("playerSmallWindow", videoFramingProbe == null
                ? null : videoFramingProbe.get("playerSmallWindow"));
        scenario.put("playerSmallWindowStatus", videoFramingProbe == null
                ? null : videoFramingProbe.get("playerSmallWindowStatus"));
        scenario.put("mainPictureMouthPose", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureMouthPose"));
        scenario.put("mainPictureMouthSourcePresent", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureMouthSourcePresent"));
        scenario.put("mainPictureExpression", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureExpression"));
        scenario.put("mainPicturePhoneInUse", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPicturePhoneInUse"));
        scenario.put("mainPicturePhoneToFaceDistance", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPicturePhoneToFaceDistance"));
        scenario.put("mainPicturePhoneFrontOffset", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPicturePhoneFrontOffset"));
        scenario.put("mainPictureRightForeArm", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureRightForeArm"));
        scenario.put("mainPictureRightHand", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureRightHand"));
        scenario.put("mainPictureMouthNote", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureMouthNote"));
        scenario.put("mainPictureCuffNote", videoFramingProbe == null
                ? null : videoFramingProbe.get("mainPictureCuffNote"));
        scenario.put("feeds", feeds);
        scenario.put("environment", videoFramingProbe == null
                ? null : videoFramingProbe.get("environment"));
        scenario.put("lighting", videoFramingProbe == null
                ? null : videoFramingProbe.get("lighting"));
        scenario.put("iris", videoFramingProbe == null
                ? null : videoFramingProbe.get("iris"));
        scenario.put("call", videoFramingProbe == null
                ? null : videoFramingProbe.get("call"));
        scenario.put("screenshot", "08-video-page-framing.png");
        scenario.put("requestedModelId", MODEL_ID);
        scenario.put("clientModelId", SCENE.get("clientModelId"));
        scenario.put("clientModelIdMatchesRequested", modelSyncPassed());
        scenario.put("note", "actual visible real-layout VideoCallPage whole frame, not the "
                + "third-person world screenshot; requires both the maid main feed and the player "
                + "pip feed to be ready at capture time");
        List<String> evidence = new ArrayList<>();
        for (String name : List.of("08-video-page-framing.png", "scene.json",
                "render-probes.json", "real-video-framing.json")) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                evidence.add(name);
            }
        }
        if (evidence.isEmpty()) {
            evidence.add("real-video-framing.json");
        }
        scenario.put("evidence", evidence);
        return check(status, evidence);
    }

    private static boolean sameStackInfo(Object first, Object second) {
        if (!(first instanceof Map<?, ?> a) || !(second instanceof Map<?, ?> b)) {
            return false;
        }
        return java.util.Objects.equals(a.get("empty"), b.get("empty"))
                && java.util.Objects.equals(a.get("id"), b.get("id"))
                && java.util.Objects.equals(a.get("count"), b.get("count"));
    }

    private static void writeBlockedChecks(Path output) throws Exception {
        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("schema", 1);
        blocked.put("profile", PROFILE);
        Map<String, Object> checks = new LinkedHashMap<>();
        for (String id : BLOCKED) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("status", "blocked");
            check.put("reason", "not implemented in the maid-call-animation bootstrap card; "
                    + "reserved for the later per-scenario cards");
            check.put("required_before_unblock", switch (id) {
                case "conflict-recovery" -> "overlap with existing hand-held action and recovery";
                case "mouth-priority" -> "non-mouth expression plus mouth-priority and scope rollback";
                default -> "real video framing evidence";
            });
            checks.put(id, check);
        }
        blocked.put("checks", checks);
        blocked.put("note", checks.isEmpty()
                ? "no blocked checks remain in this card; conflict-recovery and "
                        + "real-video-framing are now backed by actual evidence"
                : "remaining checks are not implemented in this card");
        writeJson(output.resolve(BLOCKED_EVIDENCE), blocked);
    }

    private static Map<String, Object> probes() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("probes", PROBES);
        return result;
    }

    private static Map<String, Object> poseCheck(String id, boolean passed, boolean body,
                                                 String label) {
        Map<String, Object> scenario = scenario(id);
        scenario.put("ok", passed);
        scenario.put("bodyEvidence", body);
        scenario.put("status", passed ? "passed" : (body ? "failed" : "blocked"));
        if ("voice-ear-pose".equals(id) && voiceProbe != null) {
            scenario.put("cameraAngle", "third-person oblique right-front");
            scenario.put("cameraState", SCENE.get("voiceCameraState"));
            scenario.put("handHeadDistance", voiceProbe.get("handHeadDistance"));
            scenario.put("handSideOffset", voiceProbe.get("handSideOffset"));
            scenario.put("handFrontOffset", voiceProbe.get("handFrontOffset"));
            scenario.put("handVerticalOffset", voiceProbe.get("handVerticalOffset"));
            scenario.put("visualDeviation",
                    Boolean.TRUE.equals(voiceProbe.get("voiceVisualDeviation")));
            scenario.put("visualDeviationReasons", voiceProbe.get("voiceVisualDeviationReasons"));
            scenario.put("visualDeviationNote", "the actual oblique screenshot 02-voice-ear.png "
                    + "is retained even when a phone-over-face or not-at-ear deviation is marked; "
                    + "upstream still decides from the image");
        }
        if (!passed) {
            scenario.put("blocked", !body);
            scenario.put("note", body
                    ? label + " did not reach the required actual pose evidence"
                    : label + " has no actual screenshot/probe body evidence");
        } else {
            scenario.remove("blocked");
        }
        List<String> evidence = new ArrayList<>();
        evidence.add(id + ".json");
        evidence.add("render-probes.json");
        evidence.add("scene.json");
        if (id.equals("voice-ear-pose")) {
            evidence.add("02-voice-ear.png");
        } else if (id.equals("video-front-pose")) {
            evidence.add("03-video-front.png");
        } else if (id.equals("mode-switch")) {
            evidence.add("02-voice-ear.png");
            evidence.add("03-video-front.png");
        } else {
            evidence.add("04-after-hangup.png");
        }
        List<String> existing = new ArrayList<>();
        for (String name : evidence) {
            if (nonEmpty(outputDirectory().resolve(name))) {
                existing.add(name);
            }
        }
        if (existing.isEmpty()) {
            existing.add(id + ".json");
        }
        scenario.put("evidence", existing);
        return check(scenario.get("status") instanceof String status ? status : "blocked", existing);
    }

    private static boolean voicePassed() {
        double voiceDistance = number(voiceProbe, "handHeadDistance");
        double idleDistance = number(idleProbe, "handHeadDistance");
        boolean closerToHead = Double.isFinite(idleDistance)
                ? voiceDistance < idleDistance - 0.05D
                : voiceDistance < 0.75D;
        return voiceBody()
                && Boolean.TRUE.equals(voiceProbe.get("phoneInUse"))
                && Boolean.TRUE.equals(voiceProbe.get("voiceRotationsMatch"))
                && closerToHead;
    }

    private static boolean videoPassed() {
        return videoBody()
                && Boolean.TRUE.equals(videoProbe.get("phoneInUse"))
                && Boolean.TRUE.equals(videoProbe.get("videoRotationsMatch"))
                && number(videoProbe, "handInFrontOfFace") > 0.05D;
    }

    private static boolean modeSwitchPassed() {
        return voiceBody() && videoBody()
                && Boolean.TRUE.equals(voiceProbe.get("phoneInUse"))
                && Boolean.TRUE.equals(videoProbe.get("phoneInUse"))
                && Boolean.TRUE.equals(SCENE.get("modeSwitchSameCallId"))
                && !numberEquals(voiceProbe, videoProbe, "rightArmXRad");
    }

    private static boolean voiceBody() {
        return Boolean.TRUE.equals(SCENE.get("dialRequested"))
                && nonEmpty(outputDirectory().resolve("02-voice-ear.png"))
                && probeBody(voiceProbe);
    }

    private static boolean videoBody() {
        return modelSyncPassed()
                && nonEmpty(outputDirectory().resolve("03-video-front.png"))
                && probeBody(videoProbe);
    }

    /** 显式选择的模型必须在客户端真实同步为同一 ID，否则视频取证不能判通过。 */
    private static boolean modelSyncPassed() {
        return MODEL_ID.equals(SCENE.get("clientModelId"));
    }

    private static String modelIdFromProperty() {
        String configured = System.getProperty(PROP_MODEL);
        return configured == null || configured.isBlank() ? DEFAULT_MODEL_ID : configured.trim();
    }

    private static boolean probeBody(Map<String, Object> probe) {
        return probe != null && Boolean.TRUE.equals(probe.get("modelAvailable"))
                && Boolean.TRUE.equals(probe.get("attachWritable"));
    }

    private static double number(Map<String, Object> probe, String key) {
        if (probe == null) {
            return Double.NaN;
        }
        Object value = probe.get(key);
        return value instanceof Number number ? number.doubleValue() : Double.NaN;
    }

    private static boolean numberEquals(Map<String, Object> first, Map<String, Object> second,
                                        String key) {
        double a = number(first, key);
        double b = number(second, key);
        return Double.isFinite(a) && Double.isFinite(b)
                && Math.abs(a - b) <= ROTATION_EPSILON;
    }

    private static void blockAll(String reason, String detail) {
        for (String id : REQUIRED) {
            Map<String, Object> scenario = scenario(id);
            if (!Boolean.TRUE.equals(scenario.get("ok"))) {
                scenario.put("blocked", true);
                scenario.put("status", "blocked");
                scenario.put("note", reason + ": " + detail);
            }
        }
    }

    private static void recordTransition(String label) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("label", label);
        entry.put("atMs", elapsedMs());
        entry.put("callActive", VoiceCallClient.isActive());
        entry.put("callStatus", String.valueOf(VoiceCallClient.status()));
        entry.put("phase", VoiceCallClient.phase() == null
                ? null : VoiceCallClient.phase().name());
        entry.put("substatus", String.valueOf(VoiceCallClient.substatus()));
        entry.put("serverCallCount", serverCallCount());
        entry.put("page", PhoneOverlay.getCurrentPage() == null
                ? "none" : PhoneOverlay.getCurrentPage().getClass().getSimpleName());
        entry.put("phoneVisible", PhoneOverlay.isVisible());
        TRANSITIONS.add(entry);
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
        display.put("cameraPosition", mc.player == null ? null : position(mc.player.position()));
        return display;
    }

    private static Map<String, Object> check(String status, List<String> evidence) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("status", status);
        check.put("evidence", evidence);
        return check;
    }

    private static Map<String, Object> scenario(String id) {
        return SCENARIOS.computeIfAbsent(id, key -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("check", key);
            value.put("ok", false);
            value.put("evidence", new ArrayList<String>());
            return value;
        });
    }

    private static void requestShot(String name) {
        shotName = name;
        shotPending = true;
        shotDone = false;
    }

    private static boolean uiSettled() {
        try {
            Object transTween = staticField(PhoneOverlay.class, "transTween");
            Object launchActive = staticField(PhoneOverlay.class, "launchActive");
            Object dragging = staticField(PhoneOverlay.class, "dragging");
            Object containerAnim = staticField(PhoneOverlay.class, "containerAnim");
            boolean launching = launchActive instanceof Boolean value && value;
            boolean isDragging = dragging instanceof Boolean value && value;
            String anim = containerAnim == null ? "IDLE" : containerAnim.toString();
            return transTween == null && !launching && !isDragging && "IDLE".equals(anim);
        } catch (Throwable throwable) {
            return true;
        }
    }

    private static VoiceCallClientState clientState() {
        try {
            Object value = staticField(VoiceCallClient.class, "STATE");
            if (value instanceof VoiceCallClientState state) {
                return state;
            }
        } catch (Throwable throwable) {
            error("clientState", throwable);
        }
        return null;
    }

    private static String clientNonce() {
        VoiceCallClientState state = clientState();
        return state == null ? null : state.nonce();
    }

    private static Object staticField(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object field(Object instance, String name) throws ReflectiveOperationException {
        if (instance == null) {
            return null;
        }
        Field field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }

    private static List<Double> position(Vec3 position) {
        return List.of(position.x, position.y, position.z);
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

    private static void writeJson(Path path, Map<String, Object> value) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, GSON.toJson(value), StandardCharsets.UTF_8);
    }

    private static boolean nonEmpty(Path path) {
        try {
            return Files.isRegularFile(path) && Files.size(path) > 0L;
        } catch (Throwable throwable) {
            return false;
        }
    }

    private static boolean enabled() {
        String profile = System.getProperty(PROP_PROFILE, "");
        String output = System.getProperty(PROP_OUTPUT, "");
        return PROFILE.equals(profile) && output != null && !output.isBlank();
    }

    private static Path outputDirectory() {
        return Path.of(System.getProperty(PROP_OUTPUT));
    }

    private static long currentPid() {
        try {
            return ProcessHandle.current().pid();
        } catch (Throwable throwable) {
            return -1L;
        }
    }

    private static String identity(Object value) {
        return value == null ? null : "0x" + Integer.toHexString(System.identityHashCode(value));
    }

    private static String remoteAddress(Connection connection) {
        if (connection == null) {
            return null;
        }
        try {
            SocketAddress address = connection.getRemoteAddress();
            return address == null ? null : address.toString();
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static long elapsedMs() {
        return startedNanos < 0L ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
