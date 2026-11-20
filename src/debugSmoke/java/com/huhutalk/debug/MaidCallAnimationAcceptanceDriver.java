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
import com.huhutalk.client.render.PhoneInHandLayer;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.mixin.EntityMaidVideoRendererAccessor;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.pages.VoiceCallPage;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
 * <p>本步只验证基础采样：真实通话进入 LISTENING 后按产品路径静音并由服务端回显确认，
 * 完成语音/视频第三人称截图和真实挂断恢复。伪断线序列已移除，组合项
 * hangup-disconnect-reset 保持 blocked；conflict-recovery、mouth-priority、
 * real-video-framing 同样 blocked 留待后续卡。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class MaidCallAnimationAcceptanceDriver {
    private static final String PROP_PROFILE = "huhutalk.acceptanceProfile";
    private static final String PROP_OUTPUT = "huhutalk.acceptanceOutput";
    private static final String PROFILE = "maid-call-animation";
    private static final String NAME = "验收小雨";
    private static final String MODEL_ID = "geckolib:winefox_mini";

    private static final List<String> REQUIRED = List.of(
            "voice-ear-pose", "video-front-pose", "mode-switch", "conflict-recovery",
            "hangup-disconnect-reset", "mouth-priority", "real-video-framing");
    private static final List<String> BLOCKED = List.of(
            "conflict-recovery", "mouth-priority", "real-video-framing");
    private static final String BLOCKED_EVIDENCE = "blocked-checks.json";

    private static final long MAX_RUN_NANOS = 300_000_000_000L;
    private static final int CALL_TIMEOUT_TICKS = 250;
    private static final int PHASE_TIMEOUT_TICKS = 180;
    // 拨号/采样前等待真实配饰同步：先给 TLM 开始追踪全量同步留时间，再单次夹具增量同步兜底。
    private static final int PHONE_SYNC_FALLBACK_TICKS = 20;
    private static final int PHONE_SYNC_TIMEOUT_TICKS = 100;
    // 退出世界后的有限观察窗口：足够看到 LoggingOut、连接关闭与服务端清理，不允许无限等重进。
    private static final int POST_EXIT_WAIT_TICKS = 80;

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
    private static final Map<String, Object> SCENE = new LinkedHashMap<>();

    private static volatile boolean finished;
    private static volatile long startedNanos = -1L;
    private static int phase;
    private static int ticks;
    private static MinecraftServer server;
    private static EntityMaid serverMaid;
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

    private static boolean callMuteRequested;
    private static int callMuteRequests;
    private static long callMuteRequestedAtMs = -1L;
    private static Map<String, Object> callMute;

    private static Map<String, Object> idleProbe;
    private static Map<String, Object> voiceProbe;
    private static Map<String, Object> videoProbe;
    private static Map<String, Object> hangupProbe;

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

    /** 真实客户端登出事件：只记录事件本身和当时状态，不在此处替代产品做任何清理。 */
    @SubscribeEvent
    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        if (!enabled()) {
            return;
        }
        loggingOutObserved = true;
        loggingOutAtMs = elapsedMs();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("event", "ClientPlayerNetworkEvent.LoggingOut");
        entry.put("atMs", loggingOutAtMs);
        entry.put("levelPresentAtEvent", Minecraft.getInstance().level != null);
        entry.put("connectionPresentAtEvent", Minecraft.getInstance().getConnection() != null);
        entry.put("serverCallCountAtEvent", serverCallCount());
        entry.put("note", "the driver does not call VoiceCallClient.onConnectionReset; the real "
                + "HuhuTalk LoggingOut handler performs the client cleanup");
        SCENE.put("loggingOutEvent", entry);
        recordTransition("clientLoggingOut");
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

    // ------------------------------------------------------------------
    // 主状态机
    // ------------------------------------------------------------------

    private static void tickClient(Minecraft mc) {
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
        SCENE.put("controlledCamera", "spectator player behind the maid, fixed yaw/pitch/FOV");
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
        SCENE.put("maidPosition", position(clientMaid.position()));
        SCENE.put("cameraPosition", position(mc.player.position()));
        SCENE.put("cameraYaw", mc.player.getYRot());
        SCENE.put("cameraPitch", mc.player.getXRot());
        SCENE.put("display", display(mc));
        SCENE.put("fakeCredentialReady", fakeCredentialReady);
        SCENE.put("idleCallActive", VoiceCallClient.isActive());
        SCENE.put("idleStatus", String.valueOf(VoiceCallClient.status()));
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
        recordTransition("videoPageHidden");
        requestShot("03-video-front");
        phase = 7;
        ticks = 0;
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
        before.put("driverCalledOnConnectionReset", false);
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
        if (mc.player != null && mc.level != null && mc.getConnection() != null
                && !redialAfterReentryAttempted) {
            SCENE.put("sameProcessReentryObserved", true);
            redialAfterReentryStatus = "attempting";
            redialAfterReentryReason = "same-process re-entry observed; a real redial follows";
            recordTransition("sameProcessReentryObserved");
            phase = 12;
            ticks = 0;
            return;
        }
        if (ticks >= POST_EXIT_WAIT_TICKS) {
            SCENE.put("sameProcessReentryObserved", false);
            redialAfterReentryStatus = "unverified";
            redialAfterReentryReason = "no same-process re-entry into the isolated world was observed "
                    + "within " + POST_EXIT_WAIT_TICKS + " ticks after the normal exit; no manual "
                    + "state was synthesized";
            finalizeDisconnectEvidence();
            phase = 13;
            ticks = 0;
        }
    }

    /** 同一进程内只有真实观察到重进世界时，才用真实 dial 记录新的 call ID。 */
    private static void redialAfterReentry(Minecraft mc) {
        ticks++;
        if (mc.player == null || mc.level == null) {
            if (ticks > PHASE_TIMEOUT_TICKS) {
                redialAfterReentryStatus = "failed";
                redialAfterReentryReason =
                        "same-process re-entry disappeared before the real redial";
                finalizeDisconnectEvidence();
                phase = 13;
                ticks = 0;
            }
            return;
        }
        if (!redialAfterReentryAttempted) {
            redialAfterReentryAttempted = true;
            clientMaid = findClientMaid(mc);
            if (clientMaid == null) {
                redialAfterReentryStatus = "failed";
                redialAfterReentryReason =
                        "persisted isolated maid with the recorded stableId was not found after re-entry";
                finalizeDisconnectEvidence();
                phase = 13;
                ticks = 0;
                return;
            }
            boolean dialed = VoiceCallClient.dial(stableId, NAME);
            SCENE.put("reentryDialRequested", dialed);
            SCENE.put("reentryDialErrorKey", VoiceCallClient.errorKey());
            if (!dialed) {
                redialAfterReentryStatus = "failed";
                redialAfterReentryReason = "real redial after same-process re-entry was rejected: "
                        + VoiceCallClient.errorKey();
                finalizeDisconnectEvidence();
                phase = 13;
                ticks = 0;
            }
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean listening = VoiceCallClient.isActive()
                && VoiceCallClient.status() == VoiceCallClientState.Status.ACTIVE
                && VoiceCallClient.phase() == VoiceCallState.Phase.LISTENING
                && info != null && stableId.equals(info.maidStableId());
        if (listening) {
            redialAfterReentryCallId = info.callId();
            redialAfterReentryStatus = "verified";
            redialAfterReentryReason =
                    "real redial after same-process re-entry reached an active server call";
            SCENE.put("reentryRedialCallId", redialAfterReentryCallId);
            SCENE.put("reentryRedialNewCallId", videoCallId == null
                    || !videoCallId.equals(redialAfterReentryCallId));
            recordTransition("reentryRedialListening");
            finalizeDisconnectEvidence();
            phase = 13;
            ticks = 0;
            return;
        }
        if (ticks > CALL_TIMEOUT_TICKS) {
            redialAfterReentryStatus = "failed";
            redialAfterReentryReason =
                    "real redial after same-process re-entry did not reach LISTENING";
            finalizeDisconnectEvidence();
            phase = 13;
            ticks = 0;
        }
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
            SCENE.put("serverDisconnectLastTick", snapshot);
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
        disconnectAfter = disconnectAfterEvidence(mc, serverCallCount(), serverPlayerCount(),
                serverRunning);
        SCENE.put("disconnectAfter", disconnectAfter);
        SCENE.put("sameProcessReentryObserved", redialAfterReentryAttempted
                || Boolean.TRUE.equals(SCENE.get("sameProcessReentryObserved")));
        SCENE.put("reentryRedialStatus", redialAfterReentryStatus);
        SCENE.put("reentryRedialCallId", redialAfterReentryCallId);
        SCENE.put("reentryRedialReason", redialAfterReentryReason);
        boolean passed = disconnectEvidencePassed();
        SCENE.put("disconnectCheckStatus",
                passed ? "passed" : (disconnectRequested ? "failed" : "blocked"));
        SCENE.put("disconnectNotRunReason", passed ? null : disconnectFailureReason());
        recordTransition("disconnectFinalized");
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

    private static void stabilizeCamera(Minecraft mc, EntityMaid maid) {
        if (mc.player == null || maid == null) {
            return;
        }
        Vec3 target = new Vec3(maid.getX(), maid.getY(), maid.getZ() - 3.0D);
        if (mc.player.position().distanceToSqr(target) > 0.0025D) {
            mc.player.setPos(target.x, target.y, target.z);
            mc.player.setDeltaMovement(Vec3.ZERO);
        }
        mc.player.setYRot(0.0F);
        mc.player.setXRot(10.0F);
        mc.player.setYHeadRot(0.0F);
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
        try (MaidMouthRenderer.Scope ignored = MaidMouthRenderer.openScope()) {
            MaidMouthRenderer.applyGecko(maid, model);
            MaidVideoPose.applyGecko(maid, model);
            MaidCallExpression.applyGecko(maid, model);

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
                // Same head lift used by MaidVideoCamera so the distance is to the face, not neck.
                head.y += 3.0F / 16.0F;
                Vector3f faceFront = headMatrix.transformDirection(new Vector3f(0.0F, 0.0F, -1.0F))
                        .normalize();
                float dx = hand.x - head.x;
                float dy = hand.y - head.y;
                float dz = hand.z - head.z;
                float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                float frontDot = dx * faceFront.x + dy * faceFront.y + dz * faceFront.z;
                probe.put("handRelative", vector(hand));
                probe.put("headRelative", vector(head));
                probe.put("faceFront", vector(faceFront));
                probe.put("handHeadDistance", distance);
                probe.put("handInFrontOfFace", frontDot);
            }
        } catch (Throwable throwable) {
            error("capturePose", throwable);
            probe.put("error", throwable.getClass().getName() + ": " + throwable.getMessage());
        }
        probe.put("voiceRotationsMatch", matchesVoice(probe));
        probe.put("videoRotationsMatch", matchesVideo(probe));
        probe.put("rotationMatchSource", "recomputed-diagnostic");
        return probe;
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

    private static boolean matchesVoice(Map<String, Object> probe) {
        return numberNear(probe, "rightArmXDeg", VOICE_ARM_X_DEG)
                && numberNear(probe, "rightArmZDeg", VOICE_ARM_Z_DEG)
                && numberNear(probe, "rightForeArmXDeg", VOICE_FOREARM_X_DEG)
                && numberNear(probe, "rightForeArmYDeg", VOICE_FOREARM_Y_DEG)
                && numberNear(probe, "rightForeArmZDeg", VOICE_FOREARM_Z_DEG);
    }

    private static boolean matchesVideo(Map<String, Object> probe) {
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

    private static void writeAcceptance() throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);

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
        for (String id : BLOCKED) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("status", "blocked");
            check.put("evidence", List.of(BLOCKED_EVIDENCE));
            checks.put(id, check);
        }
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
        acceptance.put("callId", voiceCallId);
        acceptance.put("voiceCallId", voiceCallId);
        acceptance.put("videoCallId", videoCallId);
        acceptance.put("callMute", callMute);
        acceptance.put("hangupObserved", hangupObserved);
        acceptance.put("hangupActualPassed", hangupActualPassed());
        acceptance.put("disconnectObserved", disconnectObserved);
        acceptance.put("disconnectStatus", SCENE.get("disconnectCheckStatus"));
        acceptance.put("disconnectNotRunReason", SCENE.get("disconnectNotRunReason"));
        acceptance.put("transitions", TRANSITIONS);
        acceptance.put("probes", PROBES.keySet());
        acceptance.put("screenshots", SHOTS.keySet());
        acceptance.put("errors", ERRORS);
        acceptance.put("elapsedMs", elapsedMs());
        writeJson(output.resolve("acceptance.json"), acceptance);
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
        scenario.put("ok", false);
        scenario.put("status", "blocked");
        scenario.put("blocked", true);
        scenario.put("hangupActualPassed", hangupActualPassed());
        scenario.put("hangupObserved", hangupObserved);
        scenario.put("disconnectObserved", false);
        scenario.put("disconnectNotRunReason", SCENE.get("disconnectNotRunReason"));
        scenario.put("note", "actual hangup and restored screenshot were recorded, but the combined "
                + "hangup/disconnect/reset check stays blocked because no real network disconnect "
                + "was run; the old onConnectionReset + synthetic HANGUP sequence did not disconnect "
                + "the network and is no longer treated as disconnect evidence");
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
        return check("blocked", evidence);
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
        return nonEmpty(outputDirectory().resolve("03-video-front.png"))
                && probeBody(videoProbe);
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

    private static long elapsedMs() {
        return startedNanos < 0L ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
