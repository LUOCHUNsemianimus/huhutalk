package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.inventory.container.backpack.BaubleContainer.BaubleSlot;
import com.huhutalk.init.MaidPhoneTier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.core.chat.ImmersiveBubbleController;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidConversationArchive;
import com.huhutalk.network.C2SVideoCameraModePacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.network.S2CVoiceCallPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.ContactListPage;
import com.huhutalk.phone.pages.VideoCallPage;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 聊天附件栏通话/联系人验收驱动（固定入口 profile=chat-call-ui）。
 *
 * <p>客户端在同一隔离存档内打开真实 {@link ChatPage}，只通过
 * {@link PhoneOverlay#handlePhoneLocalMouse} 的公开鼠标路径（左键按下 + 释放，坐标含顶部
 * 状态栏）点击附件栏；音频/视频的拨号由真实 {@code ChatPage.mouseClicked} 工具分支触发，
 * 驱动不直接调用 dial。服务端复用 {@link VoiceCallSmokeBackend} 的只读 call 探针、假 TLM
 * 凭据与电话装卸，不连接真实联系人、在线服务或真实密钥。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class ChatCallUiAcceptanceDriver {
    private static final String PROP_PROFILE = "huhutalk.acceptanceProfile";
    private static final String PROP_OUTPUT = "huhutalk.acceptanceOutput";
    private static final String PROP_PHASE = "huhutalk.acceptancePhase";
    private static final String PROFILE = "chat-call-ui";
    private static final String PHASE_INITIAL = "initial";
    private static final String PHASE_RESTART = "restart";
    private static final boolean RESTART = PHASE_RESTART.equals(
            System.getProperty(PROP_PHASE, PHASE_INITIAL));
    private static final String RESTART_READY = "restart-ready.json";
    private static final String RESTART_RESULT = "restart-result.json";
    private static final String RESTART_CHECK = "contact-names-restart";
    private static final long PROCESS_PID = ProcessHandle.current().pid();
    private static final boolean DEMO_ADDON = !RESTART && Boolean.getBoolean("huhutalk.fixture.demoAddon");
    private static final List<String> REQUIRED = requiredChecks();

    private static List<String> requiredChecks() {
        List<String> checks = List.of(
            "bauble-sync", "attachment-audio", "attachment-video", "camera-payloads", "single-request", "narrow-layout",
            "back-cancel", "failure-retry", "repeat-click", "contact-names", "dialing-cancel", "desktop-illustrated-icons",
            "maid-video-call-history",
            PhoneDropdownAcceptance.SETTINGS_CHECK, PhoneDropdownAcceptance.NARROW_CHECK,
            PhoneDropdownAcceptance.GROUPS_CHECK, PhoneDropdownAcceptance.SOS_CHECK,
            GroupSelfieAcceptance.GROUP, GroupSelfieAcceptance.SOLO, GroupSelfieAcceptance.FAR,
            GroupSelfieAcceptance.OCCLUDED, GroupSelfieAcceptance.OTHER_DIMENSION,
            ProfileSlideAcceptance.FLOATING, ProfileSlideAcceptance.HELD, ProfileSlideAcceptance.INPUT,
            ImageDrawerAcceptance.FLOATING, ImageDrawerAcceptance.HELD, ImageDrawerAcceptance.ENTRYPOINTS,
            AnchoredMenuAcceptance.PLUS, AnchoredMenuAcceptance.MEMBER, AnchoredMenuAcceptance.MODEL,
            ChatBottomPanelsAcceptance.FLOATING, ChatBottomPanelsAcceptance.HELD, ChatBottomPanelsAcceptance.INPUT,
            GroupVideoPagerAcceptance.FLOATING, GroupVideoPagerAcceptance.HELD,
            ComposePostAcceptance.FLOATING, ComposePostAcceptance.HELD, ComposePostAcceptance.PUBLISH,
            DemoHostAcceptance.SPACE, DemoHostAcceptance.ISOLATION,
            DemoGroupCallAcceptance.GROUP, DemoGroupCallAcceptance.CALL, DemoPhoneOwnershipAcceptance.CHECK
        );
        if (!DEMO_ADDON && !ProfileSlideAcceptance.customSkinRequested()) return checks;
        List<String> jointChecks = new ArrayList<>(checks);
        if (ProfileSlideAcceptance.customSkinRequested()) jointChecks.add(ProfileSlideAcceptance.SKIN_LAYERS);
        if (DEMO_ADDON) jointChecks.addAll(List.of(DemoAddonAcceptance.CHECK, DemoAddonEntryAcceptance.CHECK,
                DemoAddonCallAcceptance.CHECK, DemoAddonStoryAcceptance.CHECK, DemoAddonHistoryMediaAcceptance.CHECK));
        return List.copyOf(jointChecks);
    }
    private static final long MAX_RUN_NANOS = 330_000_000_000L;
    private static final String DIAL_OBSERVER_NAME = "huhutalk_acceptance_dial_observer";
    private static final Object DIAL_LOCK = new Object();
    private static final List<DialObservation> DIAL_OBSERVATIONS = new ArrayList<>();
    private static final List<InboundObservation> INBOUND_OBSERVATIONS = new ArrayList<>();
    private static final List<HangupObservation> HANGUP_OBSERVATIONS = new ArrayList<>();
    private static final List<C2SVideoCameraModePacket> CAMERA_MODES = new ArrayList<>();
    private static final List<S2CVideoCameraAnglesPacket> CAMERA_ANGLES = new ArrayList<>();
    private static final VideoCameraAngles PROBE_ANGLES = new VideoCameraAngles(12, -17, 5);
    private static volatile UUID cameraPlayerId;
    private static volatile VoiceCallSmokeBackend.CameraInfo cameraServerInfo;
    private static volatile boolean cameraSendDone;
    private static volatile String cameraSendError;
    private static C2SVideoCameraModePacket cameraEnabledPacket;
    private static boolean cameraApplied;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final String NAME_A = "验收小雨";
    private static final String NAME_B = "长名测试女仆·这是一个很长的联系人名称用于窄屏省略验证";
    private static final String FILE_TRANSFER_KEY = "gui.huhutalk.file_transfer.title";
    private static final String AUDIO_CALL_KEY = "gui.huhutalk.chat.tool_audio_call";
    private static final String VIDEO_CALL_KEY = "gui.huhutalk.chat.tool_video_call";

    private static final Map<String, Map<String, Object>> SCENARIOS = new LinkedHashMap<>();
    private static final List<Map<String, Object>> TRANSITIONS = new ArrayList<>();

    private static volatile boolean finished;
    private static volatile long startedNanos = -1L;
    private static int phase;
    private static long profileStartedNanos;
    private static int ticks;
    private static MinecraftServer server;
    private static ChatPage chatA;
    private static ChatPage chatB;
    private static GroupSelfieAcceptance groupSelfie;
    private static ProfileSlideAcceptance profileSlide;
    private static ChatBottomPanelsAcceptance bottomPanels;
    private static ImageDrawerAcceptance imageDrawer;
    private static java.util.concurrent.CompletableFuture<ImageDrawerAcceptance.GroupSeed> menuGroup;
    private static AnchoredMenuAcceptance anchoredMenus;
    private static GroupVideoPagerAcceptance groupVideoPager;
    private static ComposePostAcceptance composePost;
    private static DemoHostAcceptance demoHost;
    private static DemoGroupCallAcceptance demoGroupCall;
    private static DemoPhoneOwnershipAcceptance demoOwnership;
    private static DemoAddonAcceptance demoAddon;
    private static long imageDrawerStartedNanos;
    private static int normalPhoneWidth;
    private static int normalPhoneHeight;
    private static int narrowPhoneWidth;
    private static int narrowPhoneHeight;
    private static VoiceDeviceSlots.Lease leaseOne;
    private static VoiceDeviceSlots.Lease leaseTwo;
    private static String stableA;
    private static String stableB;
    private static HuhuTalkClientSettings.CallMicrophone originalMic;
    private static String originalAspect;
    private static float originalSize;
    private static boolean cleanupsDone;

    // 集成服务器与客户端同进程；以下状态只由服务端线程写、客户端线程读。
    private static EntityMaid bubbleMaid;
    private static final Map<String, Object> BUBBLE_RESULTS = new LinkedHashMap<>();
    private static final Map<String, Object> BUBBLE_EXPIRY = new LinkedHashMap<>();
    private static final Map<String, Object> BUBBLE_LOGOUT = new LinkedHashMap<>();
    private static final Map<String, Object> BUBBLE_STOP = new LinkedHashMap<>();
    private static long bubbleStartTick = -1;
    private static volatile boolean bubbleExpiryComplete;

    private static volatile EntityMaid baubleProbeMaid;
    private static volatile int baubleProbeId = -1;
    private static volatile int baubleActionDone;
    private static volatile String baubleActionError;
    private static volatile String baubleServerEvidence;
    private static int baubleStage;
    private static int baubleWait;
    private static boolean baubleActionPending;
    private static final List<String> BAUBLE_OBSERVATIONS = new ArrayList<>();

    private static volatile boolean serverSetupStarted;
    private static volatile boolean serverSetupDone;
    private static volatile String serverSetupError;
    private static volatile boolean serverCredentialReady;
    private static volatile boolean phoneRemovedByServer;
    private static volatile boolean phoneRestoredByServer;

    // 两阶段持久化回读：initial 写入 restart-ready，restart 只读 ContactBook。
    private static volatile boolean restartServerReady;
    private static boolean contactsCreated;
    private static boolean restartResultReady;
    private static boolean restartVerificationPassed;
    private static String restartFailure = "";
    private static long initialPid = -1L;

    /** 联系人列表双宽度截图子阶段：0 窄屏、1 切宽屏、2 宽屏、3 恢复窄屏。 */
    private static int contactShotStage;

    // 截图。
    private static boolean shotPending;
    private static boolean shotDone;
    // At 2048 x 1280 RGBA, 24 queued images plus one encoding image retain 250 MiB.
    private static final int ANIMATION_QUEUE_CAPACITY = 24;
    private static int animationQueuePeak;
    private static int animationRejected;
    private static int animationCompleted;
    private static boolean animationDrainPending;
    private static boolean animationDrainTimedOut;
    private static final ThreadPoolExecutor ANIMATION_ENCODER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(ANIMATION_QUEUE_CAPACITY), runnable -> {
                Thread thread = new Thread(runnable, "chat-call-ui-animation-encoder");
                thread.setDaemon(true);
                return thread;
            });
    private static final List<AnimationShot> ANIMATION_SHOTS = new ArrayList<>();
    private static String shotName;
    private static String shotScenario;

    // 回环发起记录。
    private static int observedDialAcceptances;
    private static String firstAudioCallId;
    private static String repeatCallId;
    private static String videoCallId;
    private static String retryCallId;
    private static String failedErrorKey;
    private static boolean audioAccepted;
    private static boolean videoAccepted;
    private static boolean retryAccepted;
    private static boolean faultObserved;
    private static int faultDialStart;
    private static int faultReplyStart;
    private static int retryDialStart;
    private static DialObservation rejectedDial;

    // 真实 C2S DIAL 发包观察器；counts 只在客户端连接 pipeline 内累加。
    private static volatile Channel dialChannel;
    private static volatile boolean dialObserverInstalled;
    private static volatile boolean dialObserverEverInstalled;
    private static volatile boolean dialObserverRemoved;
    private static volatile String dialObserverError;
    private static int firstClickDialBefore = -1;
    private static int firstClickDialAfter = -1;
    private static int repeatClickDialBefore = -1;
    private static int repeatClickDialAfter = -1;
    private static boolean repeatClickPerformed;

    // DIALING 阶段取消：同一客户端 tick 内先点真实音频入口，再点通话页取消。
    private static final int PANEL_WAIT_TICKS = 40;
    private static long renderedFrames;
    private static long panelClickFrame;
    private static boolean dialingCancelPhaseCaptured;
    private static boolean dialingCancelCancelled;
    private static boolean dialingCancelClientStayedInactive = true;
    private static int dialingCancelDialBefore = -1;
    private static int dialingCancelDialDelta = -1;
    private static boolean dialingCancelDialTargetMatches;
    private static String dialingCancelNonce;
    private static String dialingCancelServerCallId;
    private static String dialingCancelServerPhase;
    private static int dialingCancelServerPeakCount = -1;
    private static int dialingCancelServerFinalCount = -1;
    private static int dialingCancelServerZeroTicks;
    private static boolean dialingCancelWireAccepted;
    private static String dialingCancelWireCallId;
    private static String dialingCancelWirePhase;
    private static String dialingCancelWireErrorCode;
    private static boolean dialingCancelWireHangupObserved;
    private static String dialingCancelWireHangupCallId;
    private static int dialingCancelWireHangupCount;
    private static boolean dialingCancelWireCallIdMatches;
    private static int dialingCancelRedialDialBefore = -1;
    private static int dialingCancelRedialDialDelta = -1;
    private static boolean dialingCancelRedialTargetMatches;
    private static String dialingCancelRedialNonce;
    private static String dialingCancelRedialCallId;
    private static boolean dialingCancelRedialAccepted;
    private static boolean dialingCancelRedialClean;

    private ChatCallUiAcceptanceDriver() {
    }

    /** Answer only the expected video invitation using the normal incoming-call UI action. */
    static boolean acceptVideoInvitation(UUID invitationId, String maidId) {
        var incoming = com.huhutalk.client.voice.PlayerIncomingCallUi.fullscreen();
        if (incoming == null) incoming = com.huhutalk.client.voice.PlayerIncomingCallUi.bubble();
        if (incoming == null || !incoming.video() || incoming.maid() == null
                || !invitationId.equals(incoming.id()) || !maidId.equals(incoming.maid().maidId())) return false;
        com.huhutalk.client.voice.PlayerIncomingCallUi.accept();
        return true;
    }

    /** 只保存路由所需字段；不保存请求 JSON、凭据或音频。 */
    private record DialObservation(String maidStableId, String dialNonce, long atMillis) {
    }

    /** 入站 S2C 回包：取消场景只需要真实 STATE/ERROR 的 nonce、callId 与阶段。 */
    private record InboundObservation(String dialNonce, String callId, String maidStableId,
                                      String phase, String errorCode, long atMillis) {
    }

    /** 客户端真实写出的 HANGUP；用于证明迟到 ACCEPTED 后确实补发了一次。 */
    private record HangupObservation(String dialNonce, String callId, String maidStableId,
                                     long atMillis) {
    }

    /**
     * 同一 Netty handler 双向观察本地测试通道：
     * <ul>
     *   <li>出站：只统计真实 DIAL / HANGUP，始终把原 msg/promise 交给 {@code ctx.write}；</li>
     *   <li>入站：只读取真实 S2C STATE/ERROR，随后原样 {@code fireChannelRead}。</li>
     * </ul>
     * 不消费、不改写、不延迟、不阻断任何包；观察失败只记录到检查证据。
     * 入站必须挂在 {@code packet_handler} 之前，因为 MC 的 Connection 是
     * {@code SimpleChannelInboundHandler}，在其之后追加的 handler 收不到入站包。
     */
    private static final class VoiceCallWireObserver extends ChannelDuplexHandler {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise)
                throws Exception {
            try {
                if (msg instanceof ServerboundCustomPayloadPacket cameraPacket
                        && cameraPacket.payload() instanceof C2SVideoCameraModePacket payload) {
                    synchronized (DIAL_LOCK) { CAMERA_MODES.add(payload); }
                }
                if (msg instanceof ServerboundCustomPayloadPacket packet
                        && packet.payload() instanceof C2SVoiceCallPacket payload) {
                    VoiceCallProtocol.Request request =
                            VoiceCallProtocol.Request.decodeJson(payload.payloadJson());
                    if (request.op() == VoiceCallProtocol.Operation.DIAL) {
                        synchronized (DIAL_LOCK) {
                            DIAL_OBSERVATIONS.add(new DialObservation(request.maidStableId(),
                                    request.dialNonce(), elapsedMs()));
                        }
                    } else if (request.op() == VoiceCallProtocol.Operation.HANGUP) {
                        synchronized (DIAL_LOCK) {
                            HANGUP_OBSERVATIONS.add(new HangupObservation(request.dialNonce(),
                                    request.callId(), request.maidStableId(), elapsedMs()));
                        }
                    }
                }
            } catch (Throwable throwable) {
                synchronized (DIAL_LOCK) {
                    dialObserverError = "observe_outbound_failed: "
                            + throwable.getClass().getName() + ": " + throwable.getMessage();
                }
            } finally {
                ctx.write(msg, promise);
            }
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            try {
                if (msg instanceof ClientboundCustomPayloadPacket cameraPacket
                        && cameraPacket.payload() instanceof S2CVideoCameraAnglesPacket payload) {
                    synchronized (DIAL_LOCK) { CAMERA_ANGLES.add(payload); }
                }
                if (msg instanceof ClientboundCustomPayloadPacket packet
                        && packet.payload() instanceof S2CVoiceCallPacket payload) {
                    VoiceCallProtocol.Response response =
                            VoiceCallProtocol.Response.decodeJson(payload.metadataJson(),
                                    payload.data());
                    if (response.type() == VoiceCallProtocol.Type.STATE) {
                        synchronized (DIAL_LOCK) {
                            INBOUND_OBSERVATIONS.add(new InboundObservation(
                                    response.dialNonce(), response.callId(),
                                    response.maidStableId(), String.valueOf(response.phase()),
                                    null, elapsedMs()));
                        }
                    } else if (response.type() == VoiceCallProtocol.Type.ERROR) {
                        synchronized (DIAL_LOCK) {
                            INBOUND_OBSERVATIONS.add(new InboundObservation(
                                    response.dialNonce(), response.callId(),
                                    response.maidStableId(), null,
                                    String.valueOf(response.errorCode()), elapsedMs()));
                        }
                    }
                }
            } catch (Throwable throwable) {
                synchronized (DIAL_LOCK) {
                    dialObserverError = "observe_inbound_failed: "
                            + throwable.getClass().getName() + ": " + throwable.getMessage();
                }
            } finally {
                ctx.fireChannelRead(msg);
            }
        }
    }

    private static boolean installDialObserver(Minecraft mc) {
        if (dialObserverInstalled) {
            return true;
        }
        try {
            if (mc.getConnection() == null || mc.getConnection().getConnection() == null) {
                dialObserverError = "client connection unavailable";
                return false;
            }
            Channel channel = mc.getConnection().getConnection().channel();
            if (channel == null || !channel.isOpen()) {
                dialObserverError = "client channel unavailable or closed";
                return false;
            }
            if (channel.pipeline().get(DIAL_OBSERVER_NAME) != null) {
                channel.pipeline().remove(DIAL_OBSERVER_NAME);
            }
            channel.pipeline().addBefore("packet_handler", DIAL_OBSERVER_NAME,
                    new VoiceCallWireObserver());
            if (channel.pipeline().get(DIAL_OBSERVER_NAME) == null) {
                dialObserverError = "pipeline observer not present after install";
                return false;
            }
            dialChannel = channel;
            dialObserverInstalled = true;
            dialObserverEverInstalled = true;
            dialObserverError = null;
            return true;
        } catch (Throwable throwable) {
            dialObserverError = "install_failed: " + throwable.getClass().getName()
                    + ": " + throwable.getMessage();
            dialObserverInstalled = false;
            return false;
        }
    }

    private static boolean removeDialObserver() {
        Channel channel = dialChannel;
        if (channel == null) {
            dialObserverRemoved = true;
            return true;
        }
        try {
            if (channel.pipeline().get(DIAL_OBSERVER_NAME) != null) {
                channel.pipeline().remove(DIAL_OBSERVER_NAME);
            }
            dialObserverRemoved = channel.pipeline().get(DIAL_OBSERVER_NAME) == null;
        } catch (Throwable throwable) {
            dialObserverError = "remove_failed: " + throwable.getClass().getName()
                    + ": " + throwable.getMessage();
            dialObserverRemoved = false;
        } finally {
            dialObserverInstalled = false;
            dialChannel = null;
        }
        return dialObserverRemoved;
    }

    private static int dialCount() {
        synchronized (DIAL_LOCK) {
            return DIAL_OBSERVATIONS.size();
        }
    }

    private static List<DialObservation> dialsBetween(int fromInclusive, int toExclusive) {
        synchronized (DIAL_LOCK) {
            int from = Math.max(0, Math.min(fromInclusive, DIAL_OBSERVATIONS.size()));
            int to = Math.max(from, Math.min(toExclusive, DIAL_OBSERVATIONS.size()));
            return new ArrayList<>(DIAL_OBSERVATIONS.subList(from, to));
        }
    }

    private static List<String> dialTargets(List<DialObservation> observations) {
        Set<String> targets = new LinkedHashSet<>();
        for (DialObservation observation : observations) {
            targets.add(observation.maidStableId());
        }
        return new ArrayList<>(targets);
    }

    private static List<InboundObservation> inboundObservations() {
        synchronized (DIAL_LOCK) {
            return new ArrayList<>(INBOUND_OBSERVATIONS);
        }
    }

    private static List<HangupObservation> hangupObservations() {
        synchronized (DIAL_LOCK) {
            return new ArrayList<>(HANGUP_OBSERVATIONS);
        }
    }

    private static String dialObserverState() {
        synchronized (DIAL_LOCK) {
            return dialObserverError;
        }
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
        if (RESTART) {
            // 重启阶段只等待既有 SavedData 加载；不重建联系人、不安装假凭据。
            restartServerReady = true;
            return;
        }
        if (BUBBLE_RESULTS.isEmpty()) {
            BUBBLE_RESULTS.put("phase", PHASE_INITIAL);
            BUBBLE_RESULTS.put("expiry", BUBBLE_EXPIRY);
            BUBBLE_RESULTS.put("logout", BUBBLE_LOGOUT);
            BUBBLE_RESULTS.put("stopping", BUBBLE_STOP);
            for (Map<String, Object> result : List.of(BUBBLE_EXPIRY, BUBBLE_LOGOUT, BUBBLE_STOP)) {
                result.put("status", "missing");
            }
            bubbleWrite();
        }
        VoiceCallSmokeBackend.onServerTick(current);
        UUID probePlayer = cameraPlayerId;
        if (probePlayer != null) {
            cameraServerInfo = VoiceCallSmokeBackend.cameraInfo(current, probePlayer);
        }
        if (serverSetupStarted) {
            return;
        }
        if (current.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        serverSetupStarted = true;
        try {
            setupServer(current, current.getPlayerList().getPlayers().get(0));
        } catch (Throwable throwable) {
            serverSetupError = throwable.getClass().getName() + ": " + throwable.getMessage();
            error("serverSetup", throwable);
        } finally {
            serverSetupDone = true;
        }
    }

    private static void bubbleWrite() {
        try {
            writeJson(outputDirectory().resolve("maid-bubble-results.json"), BUBBLE_RESULTS);
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot write bubble evidence", exception);
        }
    }

    private static void bubbleStart(MinecraftServer current, EntityMaid maid) {
        bubbleMaid = maid;
        BUBBLE_RESULTS.put("maidUuid", maid.getUUID().toString());
        maid.getConfigManager().setChatBubbleShow(true);
        BUBBLE_EXPIRY.put("before", maid.getConfigManager().isChatBubbleShow());
        bubbleStartTick = current.getTickCount();
        BUBBLE_EXPIRY.put("suppressTick", bubbleStartTick);
        BUBBLE_EXPIRY.put("expectedRecoveryTick", bubbleStartTick + 500);
        ImmersiveBubbleController.suppress(maid);
        BUBBLE_EXPIRY.put("afterSuppress", maid.getConfigManager().isChatBubbleShow());
        bubbleWrite();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void observeBubbleTick(ServerTickEvent.Post event) {
        if (!enabled() || RESTART || bubbleMaid == null || bubbleExpiryComplete) return;
        try {
            long now = event.getServer().getTickCount();
            boolean value = bubbleMaid.getConfigManager().isChatBubbleShow();
            if (now == bubbleStartTick + 499) {
                BUBBLE_EXPIRY.put("beforeExpiryTick", now);
                BUBBLE_EXPIRY.put("beforeExpiryValue", value);
            }
            if (now >= bubbleStartTick + 500) {
                BUBBLE_EXPIRY.put("observedRecoveryTick", now);
                BUBBLE_EXPIRY.put("recoveredValue", value);
                boolean passed = Boolean.TRUE.equals(BUBBLE_EXPIRY.get("before"))
                        && Boolean.FALSE.equals(BUBBLE_EXPIRY.get("afterSuppress"))
                        && Boolean.FALSE.equals(BUBBLE_EXPIRY.get("beforeExpiryValue"))
                        && now == bubbleStartTick + 500 && value;
                BUBBLE_EXPIRY.put("status", passed ? "passed" : "failed");
                // Fresh suppression remains active until the actual logout event.
                BUBBLE_LOGOUT.put("suppressTick", now);
                BUBBLE_LOGOUT.put("beforeSuppress", value);
                ImmersiveBubbleController.suppress(bubbleMaid);
                BUBBLE_LOGOUT.put("afterSuppress", bubbleMaid.getConfigManager().isChatBubbleShow());
                bubbleExpiryComplete = true;
                bubbleWrite();
            }
        } catch (Throwable throwable) {
            BUBBLE_EXPIRY.put("status", "failed");
            BUBBLE_EXPIRY.put("error", throwable.toString());
            bubbleExpiryComplete = true;
            bubbleWrite();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void beforeBubbleLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!enabled() || RESTART || bubbleMaid == null) return;
        BUBBLE_LOGOUT.put("eventTick", event.getEntity().getServer().getTickCount());
        BUBBLE_LOGOUT.put("playerUuid", event.getEntity().getUUID().toString());
        BUBBLE_LOGOUT.put("eventBefore", bubbleMaid.getConfigManager().isChatBubbleShow());
        bubbleWrite();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void afterBubbleLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!enabled() || RESTART || bubbleMaid == null) return;
        long now = event.getEntity().getServer().getTickCount();
        boolean after = bubbleMaid.getConfigManager().isChatBubbleShow();
        BUBBLE_LOGOUT.put("eventAfterTick", now);
        BUBBLE_LOGOUT.put("eventAfter", after);
        Object start = BUBBLE_LOGOUT.get("suppressTick");
        boolean passed = start instanceof Number number && now < number.longValue() + 500
                && Boolean.TRUE.equals(BUBBLE_LOGOUT.get("beforeSuppress"))
                && Boolean.FALSE.equals(BUBBLE_LOGOUT.get("afterSuppress"))
                && Boolean.FALSE.equals(BUBBLE_LOGOUT.get("eventBefore")) && after;
        BUBBLE_LOGOUT.put("status", passed ? "passed" : "failed");
        bubbleWrite();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void beforeBubbleStop(ServerStoppingEvent event) {
        if (!enabled() || RESTART || bubbleMaid == null) return;
        long now = event.getServer().getTickCount();
        BUBBLE_STOP.put("eventTick", now);
        BUBBLE_STOP.put("beforeSuppress", bubbleMaid.getConfigManager().isChatBubbleShow());
        ImmersiveBubbleController.suppress(bubbleMaid);
        BUBBLE_STOP.put("suppressTick", now);
        BUBBLE_STOP.put("eventBefore", bubbleMaid.getConfigManager().isChatBubbleShow());
        bubbleWrite();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void afterBubbleStop(ServerStoppingEvent event) {
        if (!enabled() || RESTART || bubbleMaid == null) return;
        boolean after = bubbleMaid.getConfigManager().isChatBubbleShow();
        BUBBLE_STOP.put("eventAfterTick", event.getServer().getTickCount());
        BUBBLE_STOP.put("eventAfter", after);
        boolean passed = Boolean.TRUE.equals(BUBBLE_STOP.get("beforeSuppress"))
                && Boolean.FALSE.equals(BUBBLE_STOP.get("eventBefore")) && after;
        BUBBLE_STOP.put("status", passed ? "passed" : "failed");
        bubbleWrite();
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        if (startedNanos < 0L) {
            startedNanos = System.nanoTime();
        }
        Minecraft mc = Minecraft.getInstance();
        if (animationDrainPending && System.nanoTime() - startedNanos > MAX_RUN_NANOS) {
            animationDrainTimedOut = true;
            markAllPending("animation_encoder_drain_timeout");
            finish(mc);
            return;
        }
        if (!animationDrainPending && phase != 52 && phase != 54 && (phase == 51 ? System.nanoTime() - imageDrawerStartedNanos > 34_000_000_000L
                : phase == 50 ? System.nanoTime() - profileStartedNanos > 34_000_000_000L
                : System.nanoTime() - startedNanos > MAX_RUN_NANOS)) {
            if (RESTART) {
                restartFailure = "driver_timeout";
            } else {
                markAllPending("driver_timeout");
            }
            finish(mc);
            return;
        }
        try {
            tickClient(mc);
        } catch (Throwable throwable) {
            error("clientTick", throwable);
            if (RESTART) {
                restartFailure = "driver_exception:"
                        + throwable.getClass().getSimpleName();
            } else {
                markAllPending("driver_exception");
            }
            finish(mc);
        }
    }

    private static final long DIAL_LIMIT_NANOS = 3_000_000_000L;
    private static long dialStarted;
    private static long dialFrame;
    private static long dialSent;
    private static long dialAcceptedAt;
    private static Object dialSession;
    private static String listeningDialCallId;
    private static long dialEntry;
    private static long endFrame;
    private static long originFrame;

    private static void startDialObservation() {
        dialStarted = System.nanoTime();
        dialFrame = dialSent = dialAcceptedAt = 0L;
        dialSession = null;
        listeningDialCallId = null;
        dialEntry = 0L;
    }

    private static void observeCallFrame() throws Exception {
        String check = switch (phase) {
            case 6 -> "attachment-audio";
            case 20 -> "attachment-video";
            default -> null;
        };
        if (check != null) observeDialEntry();
        if (check != null && PhoneOverlay.getCurrentPage() == chatA && PhoneOverlay.isVisible()
                && fieldValue(chatA, "maidDialFirstFrame") instanceof Long frame && frame > 0L) {
            var dial = VoiceCallClient.outgoingDial(stableA);
            if (dial != null && dial.sentAtNanos() >= dialStarted) {
                if (dialFrame == 0L) {
                    dialFrame = frame;
                    dialSent = dial.sentAtNanos();
                    dialSession = dial.session();
                    put(check, "dialSentNanos", dialSent);
                    put(check, "dialFirstRenderedNanos", dialFrame);
                    put(check, "dialSession", dialSession);
                    requestShot("dialing-" + check, check);
                }
                if (dial.session().equals(dialSession) && dial.acceptedAtNanos() > 0L) {
                    dialAcceptedAt = dial.acceptedAtNanos();
                    put(check, "dialAcceptedNanos", dialAcceptedAt);
                    var info = serverCallInfo(Minecraft.getInstance());
                    if (info != null && stableA.equals(info.maidStableId())
                            && info.phase() == VoiceCallState.Phase.LISTENING) {
                        listeningDialCallId = info.callId();
                    }
                }
            }
        }
        if (phase == 15) {
            var end = VoiceCallClient.lastEnd();
            if (end == null || !firstAudioCallId.equals(end.callId())) return;
            Object visibleEnd = staticField(PhoneOverlay.class, "visibleCallEnd");
            if (endFrame == 0L && end.equals(visibleEnd)
                    && Boolean.TRUE.equals(staticField(PhoneOverlay.class, "callEndDrawn"))) {
                endFrame = System.nanoTime();
                put("back-cancel", "terminalNanos", end.endedAtNanos());
                put("back-cancel", "endRenderedNanos", endFrame);
                requestShot("call-ended-audio", "back-cancel");
            } else if (endFrame != 0L && originFrame == 0L && visibleEnd == null
                    && PhoneOverlay.getCurrentPage() == chatA) {
                originFrame = System.nanoTime();
                put("back-cancel", "originRenderedNanos", originFrame);
            }
        }
    }

    private static void observeDialEntry() {
        if (dialEntry == 0L && PhoneOverlay.getCurrentPage() instanceof VideoCallPage) {
            dialEntry = System.nanoTime();
        }
    }

    private static boolean hasScreenshot(String check, String file) {
        return scenario(check).get("evidence") instanceof List<?> evidence && evidence.contains(file);
    }

    private static boolean dialEntryValid(String check, String callId) {
        put(check, "dialEntryObservedNanos", dialEntry);
        put(check, "dialListeningCallId", listeningDialCallId);
        return hasScreenshot(check, "dialing-" + check + ".png")
                && dialSent > 0L && dialFrame >= dialSent && callId.equals(listeningDialCallId)
                && dialAcceptedAt >= dialSent && dialAcceptedAt <= dialEntry
                && dialEntry - dialFrame >= 1_000_000_000L
                && dialEntry - dialStarted <= DIAL_LIMIT_NANOS;
    }

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        if (!enabled() || finished) return;
        renderedFrames++;
        try {
            observeCallFrame();
        } catch (Exception exception) {
            error("observeCallFrame", exception);
        }
        capturePendingShot();
        if (StyleProbe.running()) StyleProbe.frame();
        if (profileSlide != null) profileSlide.frame(Minecraft.getInstance());
        if (imageDrawer != null) imageDrawer.frame();
        if (bottomPanels != null) bottomPanels.frame();
        if (anchoredMenus != null) anchoredMenus.frame();
        if (groupVideoPager != null) groupVideoPager.frame(Minecraft.getInstance());
    }

    private static final Map<String, Object> CALL_SURFACE_PROBE = new LinkedHashMap<>();
    private static final long VIDEO_SURFACE_WAIT_NANOS = 1_000_000_000L;
    private static final List<Map<String, Object>> VIDEO_SURFACE_CANDIDATES = new ArrayList<>();
    private static long videoSurfaceArmed;
    private static long videoSurfaceConfirmed;
    private static long videoFirstCameraResult;
    private static VideoCallPage witnessedVideoPage;
    private static SurfaceFrame videoEntrance;
    private static SurfaceFrame videoSteady;
    private static boolean desktopIconsShotRequested;

    private record SurfaceFrame(VideoCallPage page, String callId, Object session,
                                long nanos, long order, int[] bounds) {}

    private static void setSurfaceObserver(boolean install) throws ReflectiveOperationException {
        var field = PhoneOverlay.class.getDeclaredField("callSurfaceObserver");
        field.setAccessible(true);
        java.util.function.BiConsumer<com.huhutalk.phone.IPhonePage, int[]> observer =
                ChatCallUiAcceptanceDriver::observeCallSurface;
        field.set(null, install ? observer : null);
    }

    private static void observeCallSurface(com.huhutalk.phone.IPhonePage page, int[] bounds) {
        if (videoSurfaceArmed == 0L || (phase != 20 && phase != 48)
                || PhoneOverlay.getRenderMode() != PhoneOverlay.RenderMode.FLOATING) return;
        long now = System.nanoTime();
        if (videoSurfaceConfirmed != 0L && now - videoSurfaceConfirmed >= VIDEO_SURFACE_WAIT_NANOS) return;
        boolean entering = bounds[0] == 1;
        String key = entering ? "transition" : "steady";
        var top = PhoneOverlay.getCurrentPage();
        Minecraft mc = Minecraft.getInstance();
        var dial = VoiceCallClient.outgoingDial(stableA);
        String callId = VoiceCallClient.connectedCallId();
        String rejection = null;
        VideoCallPage video = page instanceof VideoCallPage candidatePage ? candidatePage : null;
        if (video == null || video.isVoiceCall() || video.isDemoCall()
                || video.isPlayerCall() || video.isGroupCall() || !stableA.equals(video.callMaidId())
                || !video.hasActiveVideo()) {
            rejection = "not the active private maid video";
        } else if (top != page || (witnessedVideoPage != null && witnessedVideoPage != page)
                || (videoEntrance != null && videoEntrance.page() != page)) {
            rejection = "drawn page differs from top or tracked video page";
        } else if (dial == null || !dial.session().equals(dialSession)
                || dial.sentAtNanos() != dialSent || dialSent < videoSurfaceArmed
                || dial.acceptedAtNanos() != dialAcceptedAt || dialAcceptedAt <= 0L
                || callId == null || !callId.equals(listeningDialCallId)) {
            rejection = "draw lacks the accepted tile dial session and verified call ID";
        } else if (entering && (bounds[1] == bounds[5]
                || bounds[1] >= bounds[5] + bounds[7] || bounds[1] + bounds[3] <= bounds[5])) {
            rejection = "entrance is aligned or outside the surface clip";
        }
        long order = renderedFrames + 1;
        if (VIDEO_SURFACE_CANDIDATES.size() < 32) {
            Map<String, Object> candidate = new LinkedHashMap<>();
            candidate.put("stage", key);
            candidate.put("nanos", now);
            candidate.put("frame", order);
            candidate.put("phase", phase);
            candidate.put("callId", callId);
            candidate.put("drawnPageId", System.identityHashCode(page));
            candidate.put("topPageId", System.identityHashCode(top));
            candidate.put("bounds", bounds);
            candidate.put("rejection", rejection);
            VIDEO_SURFACE_CANDIDATES.add(candidate);
        }
        if (rejection != null || (entering ? videoEntrance != null : videoSteady != null)) return;
        if (!entering && (witnessedVideoPage != page || (videoEntrance != null
                && (order <= videoEntrance.order() || now <= videoEntrance.nanos())))) return;
        SurfaceFrame frame = new SurfaceFrame(video, callId, dial.session(), now, order, bounds);
        if (entering) videoEntrance = frame;
        else videoSteady = frame;
        Map<String, Object> sample = display(mc);
        sample.put("framebufferWidth", mc.getWindow().getScreenWidth());
        sample.put("framebufferHeight", mc.getWindow().getScreenHeight());
        sample.put("actualGuiScale", mc.getWindow().getGuiScale());
        sample.put("mainArm", mc.player == null ? null : String.valueOf(mc.player.getMainArm()));
        sample.put("hand", mc.player == null ? null : String.valueOf(
                com.huhutalk.client.render.ProPhoneHandRenderer.heldPhoneHand(mc.player)));
        sample.put("renderMode", String.valueOf(PhoneOverlay.getRenderMode()));
        sample.put("activePage", String.valueOf(PhoneOverlay.getCurrentPage()));
        sample.put("drawnPage", page.getClass().getSimpleName());
        sample.put("transitioning", bounds[0] == 1);
        sample.put("drawBounds", List.of(bounds[1], bounds[2], bounds[3], bounds[4]));
        sample.put("surfaceBounds", List.of(bounds[5], bounds[6], bounds[7], bounds[8]));
        sample.put("clipBounds", bounds[0] == 1 ? List.of(bounds[5], bounds[6], bounds[7], bounds[8]) : null);
        sample.put("drawnPageId", System.identityHashCode(page));
        sample.put("topPageId", System.identityHashCode(top));
        sample.put("callId", frame.callId());
        sample.put("dialSession", frame.session());
        sample.put("nanos", frame.nanos());
        sample.put("frame", frame.order());
        sample.put("phase", phase);
        CALL_SURFACE_PROBE.put(key, sample);
    }

    static void capturePendingShot() {
        if (shotPending && ("03-call-audio".equals(shotName) || "08-video-narrow".equals(shotName)
                || "video-control-hover-text".equals(shotName)) && StyleProbe.sampleCall(shotName)) return;
        if (!shotPending) return;
        shotPending = false;
        Minecraft mc = Minecraft.getInstance();
        Path out = outputDirectory().resolve(shotName + ".png");
        try {
            Files.createDirectories(out.getParent());
            NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            if (image == null) {
                put(shotScenario, "screenshotError", "Screenshot.takeScreenshot returned null");
            } else {
                try {
                    image.writeToFile(out.toFile());
                    if (Files.isRegularFile(out) && Files.size(out) > 0L) {
                        addEvidence(shotScenario, shotName + ".png");
                    }
                } finally {
                    image.close();
                }
            }
        } catch (Throwable throwable) {
            error("screenshot:" + shotName, throwable);
            put(shotScenario, "screenshotError", throwable.getClass().getName());
        }
        shotDone = true;
    }

    // ------------------------------------------------------------------
    // 主状态机
    // ------------------------------------------------------------------

    private static void tickClient(Minecraft mc) throws ReflectiveOperationException {
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (RESTART) {
            tickRestart(mc);
            return;
        }
        switch (phase) {
            case 0 -> initialize(mc);
            case 1 -> waitServerReady(mc);
            case 2 -> waitChatOpen(mc);
            case 3 -> afterChatShot(mc);
            case 4 -> openNormalPanel(mc);
            case 5 -> clickAudioNormal(mc);
            case 6 -> waitAudioAccepted(mc);
            case 7 -> hideForHud(mc);
            case 8 -> captureHud(mc);
            case 9 -> showPhoneAgain(mc);
            case 10 -> backToChat(mc);
            case 11 -> repeatAudioClick(mc);
            case 12 -> verifyRepeat(mc);
            case 13 -> enterCallPage(mc);
            case 14 -> hangupNormal(mc);
            case 15 -> afterNormalHangup(mc);
            case 16 -> narrowChatOpen(mc);
            case 17 -> openNarrowPanel(mc);
            case 18 -> clickVideoNarrow(mc);
            case 19 -> waitVideoAccepted(mc);
            case 20 -> backFromVideo(mc);
            case 21 -> verifyNarrowBack(mc);
            case 22 -> hangupVideo(mc);
            case 23 -> removePhoneForFault(mc);
            case 24 -> openFaultPanel(mc);
            case 25 -> clickAudioFault(mc);
            case 26 -> waitFault(mc);
            case 27 -> restorePhoneForRetry(mc);
            case 28 -> openRetryPanel(mc);
            case 29 -> clickAudioRetry(mc);
            case 30 -> waitRetryAccepted(mc);
            case 31 -> afterRetryShot(mc);
            case 32 -> openContactList(mc);
            case 33 -> captureContactList(mc);
            case 34 -> openLongNameChat(mc);
            case 35 -> captureLongName(mc);
            case 36 -> reopenCustomChat(mc);
            case 37 -> prepareDialingCancel(mc);
            case 38 -> openDialingCancelPanel(mc);
            case 39 -> clickAudioThenCancel(mc);
            case 40 -> waitDialingCancelCleanup(mc);
            case 41 -> redialAfterCancel(mc);
            case 42 -> waitRedialAccepted(mc);
            case 43 -> hangupRedial(mc);
            case 44 -> waitRedialHangup(mc);
            case 45 -> returnToChatAfterCancel(mc);
            case 46 -> {
                if (PhoneDropdownAcceptance.tick(mc, stableA, NAME_A)) {
                    phase = 47;
                    ticks = 0;
                }
            }
            case 47 -> finalizeScenarios(mc);
            case 48 -> waitCameraApplied(mc);
            case 71 -> hoverVideoControl();
            case 72 -> finishVideoHoverCapture();
            case 49 -> {
                if (groupSelfie != null && groupSelfie.tick(mc, uiSettled())) {
                    groupSelfie.finish(mc);
                    groupSelfie = null;
                }
                if (groupSelfie == null && animationEncoderDrained()) {
                    profileSlide = new ProfileSlideAcceptance(stableA, NAME_A);
                    profileStartedNanos = System.nanoTime();
                    phase = 50;
                }
            }
            case 50 -> {
                if (profileSlide != null && profileSlide.done()) {
                    profileSlide.finish(mc);
                    profileSlide = null;
                }
                if (profileSlide == null && animationEncoderDrained()) {
                    var fixtureServer = mc.getSingleplayerServer();
                    menuGroup = ImageDrawerAcceptance.prepareGroup(fixtureServer, mc.player.getUUID(), stableA);
                    imageDrawer = new ImageDrawerAcceptance(mc, stableA, NAME_A, menuGroup);
                    imageDrawerStartedNanos = System.nanoTime();
                    phase = 51;
                }
            }
            case 51 -> {
                if (imageDrawer != null && imageDrawer.done()) {
                    imageDrawer.finish();
                    imageDrawer = null;
                }
                if (imageDrawer == null && animationEncoderDrained()) {
                    bottomPanels = new ChatBottomPanelsAcceptance(mc, stableA, NAME_A);
                    phase = 52;
                }
            }
            case 52 -> {
                if (bottomPanels != null && bottomPanels.done()) {
                    bottomPanels.finish();
                    bottomPanels = null;
                }
                if (bottomPanels == null && animationEncoderDrained()) {
                    anchoredMenus = new AnchoredMenuAcceptance(mc, stableA, menuGroup);
                    phase = 53;
                }
            }
            case 53 -> {
                if (anchoredMenus != null && anchoredMenus.done()) {
                    anchoredMenus.finish();
                    anchoredMenus = null;
                }
                if (anchoredMenus == null && animationEncoderDrained()) {
                    groupVideoPager = new GroupVideoPagerAcceptance(mc);
                    phase = 54;
                }
            }
            case 54 -> {
                if (groupVideoPager != null) {
                    groupVideoPager.checkDeadline(mc);
                    if (groupVideoPager.done()) {
                        groupVideoPager = null;
                    }
                }
                if (groupVideoPager == null && animationEncoderDrained()) {
                    composePost = new ComposePostAcceptance(mc);
                    phase = 55;
                }
            }
            case 55 -> {
                if (composePost.tick(mc)) {
                    composePost.finish(mc);
                    demoHost = new DemoHostAcceptance();
                    phase = 56;
                }
            }
            case 56 -> {
                if (demoHost.tick(mc, renderedFrames)) {
                    demoOwnership = new DemoPhoneOwnershipAcceptance();
                    phase = 59;
                }
            }
            case 59 -> {
                if (demoOwnership.tick(mc, renderedFrames)) {
                    demoGroupCall = new DemoGroupCallAcceptance();
                    phase = 57;
                }
            }
            case 57 -> {
                if (demoGroupCall.tick(mc, renderedFrames)) {
                    if (DEMO_ADDON) {
                        demoAddon = new DemoAddonAcceptance();
                        phase = 58;
                    } else {
                        finish(mc);
                    }
                }
            }
            case 58 -> {
                if (demoAddon.tick(mc, renderedFrames)) finish(mc);
            }
            default -> {
                put("attachment-audio", "phaseError", "unknown phase " + phase);
                finish(mc);
            }
        }
    }

    // ------------------------------------------------------------------
    // 重启阶段：只读既有 ContactBook，不重建条目、不改写姓名
    // ------------------------------------------------------------------

    private static void tickRestart(Minecraft mc) {
        ticks++;
        if (!restartServerReady || server == null) {
            return;
        }
        // 给 SavedData 加载与首轮服务端 tick 留出稳定窗口；读取本身不写任何联系人数据。
        if (ticks < 10) {
            return;
        }
        if (!restartResultReady) {
            verifyRestartContacts();
        }
        finish(mc);
    }

    /**
     * 用第一阶段 {@code restart-ready.json} 中的 stableId 直接 {@link MaidContactBook#getEntry}
     * 读取存档里的联系人条目，核对 PID、长短全名与状态。该路径不调用任何 mark* / getOrCreate，
     * 不创建实体，也不安装/恢复假凭据。
     */
    private static void verifyRestartContacts() {
        Path output = outputDirectory();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_RESTART);
        result.put("check", RESTART_CHECK);
        result.put("newJvm", true);
        result.put("restartPid", PROCESS_PID);
        result.put("readPath", "MaidContactBook.get(server).getEntry(stableId)");
        result.put("contactBookRebuilt", false);
        result.put("namesWritten", false);
        result.put("initialEvidenceRetained", true);
        List<String> missing = new ArrayList<>();

        JsonObject handoff = readJsonObject(output.resolve(RESTART_READY));
        if (handoff == null) {
            missing.add(RESTART_READY);
            result.put("handoff", RESTART_READY);
            result.put("handoffReadable", false);
        } else {
            result.put("handoff", RESTART_READY);
            result.put("handoffReadable", true);
            initialPid = jsonLong(handoff, "pid", -1L);
            boolean pidChanged = initialPid > 0L && initialPid != PROCESS_PID;
            result.put("initialPid", initialPid);
            result.put("pidChanged", pidChanged);
            if (!pidChanged) {
                missing.add("pid_changed");
            }
            MaidContactBook book = MaidContactBook.get(server);
            result.put("contactBookEntryCount", book.getAllEntries().size());
            compareRestartContact(result, missing, handoff, book, "onlineContact",
                    "online/custom", "stableIdA", "nameA", "statusA");
            compareRestartContact(result, missing, handoff, book, "offlineContact",
                    "offline/long", "stableIdB", "nameB", "statusB");
            @SuppressWarnings("unchecked")
            Map<String, Object> online = (Map<String, Object>) result.get("onlineContact");
            boolean onlineStatus = Boolean.TRUE.equals(online.get("statusMatches"))
                    && "ONLINE".equals(online.get("actualStatus"));
            result.put("onlineContactStatus", onlineStatus);
            if (!onlineStatus) {
                missing.add("onlineContact.onlineStatus");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> offline = (Map<String, Object>) result.get("offlineContact");
            boolean offlineStatus = Boolean.TRUE.equals(offline.get("statusMatches"))
                    && "OFFLINE".equals(offline.get("actualStatus"));
            result.put("offlineLongNameStatus", offlineStatus);
            if (!offlineStatus) {
                missing.add("offlineContact.offlineStatus");
            }
        }

        // 只读取同一隔离目录里的 FPS 配置，不在此之前写任何 FPS；独立检查项由收尾落盘。
        PhoneDropdownAcceptance.recordRestartReadback(output, result);
        boolean passed = missing.isEmpty();
        result.put("missing", missing);
        result.put("status", passed ? "passed" : "failed");
        result.put("reason", passed ? "" : "restart_contact_readback_incomplete");
        try {
            writeJson(output.resolve(RESTART_RESULT), result);
        } catch (Throwable throwable) {
            restartFailure = "restart_result_write_failed:"
                    + throwable.getClass().getSimpleName();
        }
        restartResultReady = true;
        restartVerificationPassed = passed;
    }

    private static void compareRestartContact(Map<String, Object> result, List<String> missing,
                                              JsonObject handoff, MaidContactBook book,
                                              String role, String label, String stableKey,
                                              String nameKey, String statusKey) {
        String expectedStableId = jsonString(handoff, stableKey);
        String expectedName = jsonString(handoff, nameKey);
        String expectedStatus = jsonString(handoff, statusKey);
        MaidContactEntry entry = expectedStableId.isBlank()
                ? null : book.getEntry(expectedStableId);
        String actualStableId = entry == null ? null : entry.getStableId();
        String actualName = entry == null ? null : entry.getName();
        String actualStatus = entry == null ? null : statusName(entry);
        boolean stableIdMatches = entry != null && expectedStableId.equals(actualStableId);
        boolean nameMatches = entry != null && expectedName.equals(actualName);
        boolean statusMatches = entry != null && expectedStatus.equals(actualStatus);

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("stableId", expectedStableId);
        expected.put("name", expectedName);
        expected.put("nameLength", expectedName.length());
        expected.put("status", expectedStatus);
        Map<String, Object> actual = new LinkedHashMap<>();
        actual.put("present", entry != null);
        actual.put("stableId", actualStableId);
        actual.put("name", actualName);
        actual.put("nameLength", actualName == null ? -1 : actualName.length());
        actual.put("status", actualStatus);
        actual.put("dimension", entry == null ? null : entry.getDimension());
        actual.put("ownerUuid", entry == null ? null : entry.getOwnerUuid());

        Map<String, Object> contact = new LinkedHashMap<>();
        contact.put("role", role);
        contact.put("label", label);
        contact.put("expected", expected);
        contact.put("actual", actual);
        contact.put("stableIdMatches", stableIdMatches);
        contact.put("nameMatches", nameMatches);
        contact.put("statusMatches", statusMatches);
        contact.put("actualStatus", actualStatus);
        result.put(role, contact);
        if (entry == null) {
            missing.add(role + ".present");
        }
        if (!stableIdMatches) {
            missing.add(role + ".stableId");
        }
        if (!nameMatches) {
            missing.add(role + ".name");
        }
        if (!statusMatches) {
            missing.add(role + ".status");
        }
    }

    private static String statusName(MaidContactEntry entry) {
        return entry.getStatus() == null ? "" : entry.getStatus().name();
    }

    private static JsonObject readJsonObject(Path path) {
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

    private static String jsonString(JsonObject object, String key) {
        try {
            if (object != null && object.has(key) && !object.get(key).isJsonNull()) {
                return object.get(key).getAsString();
            }
        } catch (Throwable ignored) {
            // 缺字段或类型不符按空串处理，由 missing 列表显式报告。
        }
        return "";
    }

    private static long jsonLong(JsonObject object, String key, long fallback) {
        try {
            if (object != null && object.has(key) && !object.get(key).isJsonNull()) {
                return object.get(key).getAsLong();
            }
        } catch (Throwable ignored) {
            // 缺字段或类型不符按 fallback 处理。
        }
        return fallback;
    }

    private static void initialize(Minecraft mc) {
        try {
            setSurfaceObserver(true);
        } catch (ReflectiveOperationException exception) {
            error("installCallSurfaceObserver", exception);
        }
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        if (mc.player != null) {
            mc.player.setXRot(0.0F);
        }
        try {
            var resize = mc.getClass().getDeclaredMethod("resizeDisplay");
            resize.setAccessible(true);
            resize.invoke(mc);
        } catch (Throwable ignored) {
            // 真实分辨率由显示证据记录；这里不改变失败语义。
        }
        leaseOne = VoiceDeviceSlots.tryAcquire();
        leaseTwo = VoiceDeviceSlots.tryAcquire();
        // Both device slots are intentionally occupied. Avoid automatic capture on connection.
        originalMic = HuhuTalkClientSettings.callMicrophone();
        HuhuTalkClientSettings.setCallMicrophone(new HuhuTalkClientSettings.CallMicrophone(
                false, originalMic.thresholdDbfs(), originalMic.silenceMillis()));
        originalAspect = HuhuTalkClientSettings.getPhoneAspect();
        originalSize = HuhuTalkClientSettings.getPhoneSize();
        HuhuTalkClientSettings.setPhoneAspect("9:16");
        HuhuTalkClientSettings.setPhoneSize(0.75F);
        installDialObserver(mc);
        put("single-request", "observerInstalled", dialObserverInstalled);
        put("single-request", "observerError", dialObserverState());
        put("attachment-audio", "display", display(mc));
        put("attachment-audio", "deviceSlotsBlocked",
                leaseOne != null && leaseTwo != null && !leaseOne.isClosed() && !leaseTwo.isClosed());
        phase = 1;
        ticks = 0;
    }

    private static void waitServerReady(Minecraft mc) {
        if (!serverSetupDone) {
            return;
        }
        if (serverSetupError != null) {
            abortRemaining(mc, "server_setup_failed", serverSetupError);
            return;
        }
        if (!serverCredentialReady) {
            abortRemaining(mc, "credential_adapter_failed",
                    "voiceCallSmoke fake credential check is false");
            return;
        }
        if (!tickBaubleProbe(mc)) {
            return;
        }
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        if (!dialObserverInstalled) {
            installDialObserver(mc);
        }
        put("single-request", "observerInstalled", dialObserverInstalled);
        put("single-request", "observerError", dialObserverState());
        ticks++;
        if (ticks < 15 || !uiSettled()) {
            return;
        }
        if (!desktopIconsShotRequested) {
            desktopIconsShotRequested = true;
            requestShot("desktop-illustrated-icons", "desktop-illustrated-icons");
            return;
        }
        if (!shotDone) return;
        var textures = mc.getTextureManager();
        boolean filteredDesktopIcons = java.util.stream.Stream.of("huhutalk_app", "manual_app")
                .map(name -> net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                        "huhutalk", "desktop_filtered/textures/icon/" + name + ".png"))
                .allMatch(id -> textures.getTexture(id, null) instanceof
                        com.huhutalk.client.render.DesktopIconTexture);
        mark("desktop-illustrated-icons", filteredDesktopIcons
                        && hasScreenshot("desktop-illustrated-icons", "desktop-illustrated-icons.png"),
                "both desktop illustrations use the filtered textures on the rendered phone");
        chatA = new ChatPage(stableA, NAME_A);
        PhoneOverlay.pushPage(chatA);
        phase = 2;
        ticks = 0;
    }

    /** Server mutations use TLM's slot callbacks; the client only observes its tracked entity. */
    private static boolean tickBaubleProbe(Minecraft mc) {
        if (baubleStage == 5) {
            return true;
        }
        if (++baubleWait > 200 || baubleActionError != null) {
            put("bauble-sync", "observations", BAUBLE_OBSERVATIONS);
            put("bauble-sync", "server", baubleServerEvidence);
            mark("bauble-sync", false, baubleActionError != null ? baubleActionError
                    : "timeout at stage " + baubleStage);
            baubleStage = 5;
            return true;
        }
        if (!(mc.level.getEntity(baubleProbeId) instanceof EntityMaid maid)) {
            return false;
        }
        var handler = maid.getMaidBauble();
        boolean watch = handler.getStackInSlot(0).is(HuhuTalkItems.PHONE_WATCH.get());
        boolean smart = handler.getStackInSlot(1).is(HuhuTalkItems.PHONE_SMART.get());
        boolean expected = switch (baubleStage) {
            case 0 -> handler.getStackInSlot(0).isEmpty() && handler.getStackInSlot(1).isEmpty();
            case 1 -> watch && handler.getStackInSlot(1).isEmpty();
            case 2 -> watch && smart;
            case 3 -> handler.getStackInSlot(0).isEmpty() && smart;
            case 4 -> handler.getStackInSlot(0).isEmpty() && handler.getStackInSlot(1).isEmpty();
            default -> false;
        };
        if (baubleStage > 0 && baubleActionDone < baubleStage) {
            return false;
        }
        if (!expected) {
            return false;
        }
        BAUBLE_OBSERVATIONS.add("stage=" + baubleStage + ", entity=" + maid.getId()
                + ", watch=" + watch + ", smart=" + smart);
        if (baubleStage == 4) {
            put("bauble-sync", "observations", BAUBLE_OBSERVATIONS);
            put("bauble-sync", "server", baubleServerEvidence);
            mark("bauble-sync", true, "both slot changes observed on the tracked client maid");
            baubleStage = 5;
            return true;
        }
        if (!baubleActionPending) {
            int action = baubleStage + 1;
            baubleActionPending = true;
            server.execute(() -> runBaubleAction(action));
            baubleStage = action;
            baubleWait = 0;
            baubleActionPending = false;
        }
        return false;
    }

    private static void runBaubleAction(int action) {
        try {
            EntityMaid maid = baubleProbeMaid;
            var handler = maid.getMaidBauble();
            BaubleSlot watchSlot = new BaubleSlot(maid, 0, 0, 0);
            BaubleSlot smartSlot = new BaubleSlot(maid, 1, 0, 0);
            if (action == 1 || action == 2) {
                BaubleSlot slot = action == 1 ? watchSlot : smartSlot;
                ItemStack stack = new ItemStack(action == 1
                        ? HuhuTalkItems.PHONE_WATCH.get() : HuhuTalkItems.PHONE_SMART.get());
                if (!slot.getItem().isEmpty() || !slot.mayPlace(stack)) {
                    throw new IllegalStateException("invalid or occupied probe slot " + action);
                }
                slot.setByPlayer(stack);
                if (!slot.getItem().is(stack.getItem())) {
                    throw new IllegalStateException("equip failed " + action);
                }
                if (action == 2) {
                    var watchAdapter = handler.getBaubleInSlot(0);
                    var smartAdapter = handler.getBaubleInSlot(1);
                    int watchIndex = handler.getBaubleSlot(watchAdapter);
                    int smartIndex = handler.getBaubleSlot(smartAdapter);
                    MaidPhoneTier tier = PhoneHelper.getPhoneTier(maid);
                    baubleServerEvidence = "distinct=" + (watchAdapter != smartAdapter)
                            + ", watchSlot=" + watchIndex + ", smartSlot=" + smartIndex
                            + ", tier=" + tier;
                    if (watchAdapter == null || smartAdapter == null || watchAdapter == smartAdapter
                            || watchIndex != 0 || smartIndex != 1 || tier != MaidPhoneTier.SMART) {
                        throw new IllegalStateException(baubleServerEvidence);
                    }
                }
            } else {
                BaubleSlot slot = action == 3 ? watchSlot : smartSlot;
                ItemStack removed = slot.remove(1);
                if (removed.isEmpty() || !slot.getItem().isEmpty()) {
                    throw new IllegalStateException("takeoff failed " + action);
                }
                slot.onTake(server.getPlayerList().getPlayers().get(0), removed);
            }
            baubleActionDone = action;
        } catch (Throwable throwable) {
            baubleActionError = throwable.toString();
        }
    }

    private static void waitChatOpen(Minecraft mc) {
        ticks++;
        if (ticks < 25 || !uiSettled()) {
            return;
        }
        if (PhoneOverlay.getCurrentPage() != chatA) {
            abortRemaining(mc, "chat_not_open", "currentPage=" + PhoneOverlay.getCurrentPage());
            return;
        }
        if (StyleProbe.hold(chatA)) return;
        put("contact-names", "chatTitleCustom", chatName(chatA));
        put("contact-names", "chatStableIdCustom", chatA.getStableId());
        recordExtraToolTable();
        requestShot("01-chat-normal", "contact-names");
        phase = 3;
    }

    private static void afterChatShot(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        openAttachmentPanel("attachment-audio", "openPanelNormal");
        ticks = 0;
        phase = 4;
    }

    private static void openNormalPanel(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (!panelReady(chatA)) {
            if (ticks < PANEL_WAIT_TICKS) return;
            recordPanelLayout("attachment-audio", "unsettledPanel");
            abortRemaining(mc, "attachment_panel_not_open",
                    "'+' tools panel did not reach its drawn target");
            return;
        }
        recordPanelLayout("attachment-audio", "normalPanel");
        requestShot("02-attachment-normal", "attachment-audio");
        phase = 5;
    }

    private static void clickAudioNormal(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ToolLayout layout = readToolLayout(chatA, "attachment-audio", "audioTileNormal");
        if (layout == null) {
            abortRemaining(mc, "attachment_layout_unreadable",
                    "extraToolLayout reflection failed");
            return;
        }
        firstClickDialBefore = dialCount();
        put("single-request", "firstClickDialCountBefore", firstClickDialBefore);
        startDialObservation();
        clickTool("attachment-audio", layout, 2, "audioTileNormal");
        ticks = 0;
        phase = 6;
    }

    private static void waitAudioAccepted(Minecraft mc) {
        observeDialEntry();
        ticks++;
        if (ticks < 2) {
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        if (!VoiceCallClient.isActive() || info == null
                || info.phase() != VoiceCallState.Phase.LISTENING
                || !stableA.equals(info.maidStableId())) {
            if (ticks < 200) {
                return;
            }
            mark("attachment-audio", false, "audio call was not accepted before timeout");
            recordState("attachment-audio", "audioTimeout");
            phase = 16;
            ticks = 0;
            return;
        }
        long entry = System.nanoTime();
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage)
                && entry - dialStarted < DIAL_LIMIT_NANOS) return;
        boolean voicePage = PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && page.isVoiceCall() && page.hasActiveCall() && !page.hasActiveVideo()
                && stableA.equals(page.callMaidId()) && VoiceCallClient.elapsedMillis() > 0
                && checkMaidCallControls(page, true);
        put("attachment-audio", "connectedVoiceLayout", voicePage);
        if (!dialEntryValid("attachment-audio", info.callId()) || !voicePage) {
            mark("attachment-audio", false, "connected call did not show the expected maid voice layout");
            abortRemaining(mc, "audio_call_page_missing", "currentPage=" + PhoneOverlay.getCurrentPage());
            return;
        }
        audioAccepted = true;
        firstAudioCallId = info.callId();
        observedDialAcceptances++;
        firstClickDialAfter = dialCount();
        List<DialObservation> firstWindow =
                dialsBetween(firstClickDialBefore, firstClickDialAfter);
        List<String> firstTargets = dialTargets(firstWindow);
        boolean firstObserved = dialObserverInstalled && dialObserverState() == null
                && firstClickDialBefore >= 0 && firstWindow.size() == 1
                && stableA.equals(firstWindow.get(0).maidStableId());
        int firstServerCount = VoiceCallSmokeBackend.serverCallCount(server);
        mark("attachment-audio", true,
                "one real mouse click on the audio tile dialed the current contact exactly once; "
                        + "server LISTENING callId=" + firstAudioCallId);
        put("attachment-audio", "callId", firstAudioCallId);
        put("attachment-audio", "serverCallCountAfter", firstServerCount);
        put("attachment-audio", "clientStatus", VoiceCallClient.statusKey());
        put("attachment-audio", "clientSubstatus", String.valueOf(VoiceCallClient.substatus()));
        put("attachment-audio", "serverPhase", String.valueOf(info.phase()));
        put("attachment-audio", "serverMaidStableId", info.maidStableId());
        put("attachment-audio", "serverTurn", info.turn());
        recordState("attachment-audio", "audioAccepted");
        recordDial("single-request", "audio-first-click", firstAudioCallId, firstServerCount);
        put("single-request", "firstClickDialCountAfter", firstClickDialAfter);
        put("single-request", "firstClickDialDelta",
                firstClickDialBefore < 0 ? -1 : firstClickDialAfter - firstClickDialBefore);
        put("single-request", "firstClickDialTargets", firstTargets);
        put("single-request", "firstClickDialObserved", firstObserved);
        put("single-request", "firstClickServerCallCount", firstServerCount);
        put("single-request", "firstClickCallId", firstAudioCallId);
        put("single-request", "firstClickMaidStableId", info.maidStableId());
        requestShot("03-call-audio", "attachment-audio");
        phase = 7;
    }

    private static void hideForHud(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        if (PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        ticks = 0;
        phase = 8;
    }

    private static void captureHud(Minecraft mc) {
        ticks++;
        if (ticks < 6) {
            return;
        }
        put("contact-names", "hudDisplayName", VoiceCallClient.snapshot().displayName());
        put("contact-names", "hudMaidId", VoiceCallClient.snapshot().maidId());
        put("contact-names", "hudNameMatchesCustom",
                NAME_A.equals(VoiceCallClient.snapshot().displayName()));
        put("contact-names", "hudUsesStableIdOnlyAsIdentity",
                stableA.equals(VoiceCallClient.snapshot().maidId())
                        && !stableA.equals(VoiceCallClient.snapshot().displayName()));
        requestShot("04-hud-audio", "contact-names");
        phase = 9;
    }

    private static void showPhoneAgain(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        ticks = 0;
        phase = 10;
    }

    private static void backToChat(Minecraft mc) {
        ticks++;
        if (ticks < 15 || !uiSettled()) {
            return;
        }
        put("back-cancel", "callActiveBeforeBack", VoiceCallClient.isActive());
        boolean resumed = PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && page.isVoiceCall() && page.hasActiveCall() && stableA.equals(page.callMaidId())
                && serverCallInfo(mc) != null && firstAudioCallId.equals(serverCallInfo(mc).callId());
        put("back-cancel", "resumedSameVoiceCall", resumed);
        if (resumed) {
            double center = PhoneText.px(8) + Math.max(1, Math.min(PhoneText.px(26),
                    PhoneOverlay.getPhoneWidth() / 5)) / 2.0;
            recordClick("back-cancel", "minimizeConnectedVoice", center, center);
            clickPhoneLocal(center, center);
        }

        if (panelOpen(chatA)) openAttachmentPanel("back-cancel", "closeConversationTools");
        ticks = 0;
        phase = 11;
    }

    private static void repeatAudioClick(Minecraft mc) {
        ticks++;
        if (ticks < 6) {
            return;
        }
        boolean onChat = PhoneOverlay.getCurrentPage() instanceof ChatPage;
        put("back-cancel", "backToChatPage", onChat);
        put("back-cancel", "callStillActiveAfterBack", VoiceCallClient.isActive());
        recordState("back-cancel", "backToChat");
        if (!onChat) {
            mark("back-cancel", false, "back did not return to ChatPage");
            PhoneOverlay.popPage();
            ticks = 0;
            phase = 12;
            return;
        }
        if (!VoiceCallClient.isActive()) {
            mark("back-cancel", false, "back unexpectedly ended the call");
        }
        openAttachmentPanel("repeat-click", "openPanelRepeat");
        ticks = 0;
        phase = 12;
    }

    private static void verifyRepeat(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (!panelReady(chatA)) {
            if (ticks < PANEL_WAIT_TICKS) return;
            recordPanelLayout("repeat-click", "unsettledPanel");
            mark("repeat-click", false, "attachment panel did not open for repeat click");
            mark("single-request", false, "repeat-click step could not be executed");
            ticks = 0;
            phase = 13;
            return;
        }
        ToolLayout layout = readToolLayout(chatA, "repeat-click", "audioTileRepeat");
        if (layout != null) {
            repeatClickDialBefore = dialCount();
            put("single-request", "repeatClickDialCountBefore", repeatClickDialBefore);
            repeatClickPerformed = true;
            clickTool("repeat-click", layout, 4, "connectedMuteTile");
        }
        ticks = 0;
        phase = 13;
    }

    private static void enterCallPage(Minecraft mc) {
        ticks++;
        if (ticks < 6) {
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        String callId = info == null ? null : info.callId();
        boolean stayedOnChat = PhoneOverlay.getCurrentPage() instanceof ChatPage;
        boolean sameCall = callId != null && callId.equals(firstAudioCallId);
        boolean oneCall = count == 1;
        repeatCallId = callId;
        put("repeat-click", "stayedOnChatPage", stayedOnChat);
        put("repeat-click", "serverCallCount", count);
        put("repeat-click", "callIdAfterRepeat", callId);
        put("repeat-click", "callIdUnchanged", sameCall);
        put("repeat-click", "noSecondDial", stayedOnChat && oneCall && sameCall);
        recordState("repeat-click", "repeatClickHandled");
        mark("repeat-click", stayedOnChat && oneCall && sameCall,
                "clicking the audio tile while the same call is active closes the panel without "
                        + "dialing again; serverCallCount=" + count);

        repeatClickDialAfter = dialCount();
        List<DialObservation> repeatWindow = repeatClickPerformed
                ? dialsBetween(repeatClickDialBefore, repeatClickDialAfter)
                : List.of();
        List<String> repeatTargets = dialTargets(repeatWindow);
        int repeatDelta = repeatClickDialBefore < 0
                ? -1 : repeatClickDialAfter - repeatClickDialBefore;
        boolean observerHealthy = dialObserverInstalled && dialObserverState() == null;
        boolean firstObserved = Boolean.TRUE.equals(
                scenario("single-request").get("firstClickDialObserved"));
        boolean repeatObserved = observerHealthy && repeatClickPerformed && repeatDelta == 0;
        Set<String> dedupedCallIds = new LinkedHashSet<>();
        if (firstAudioCallId != null) {
            dedupedCallIds.add(firstAudioCallId);
        }
        if (callId != null) {
            dedupedCallIds.add(callId);
        }
        boolean dedupedSame = dedupedCallIds.size() == 1
                && dedupedCallIds.contains(firstAudioCallId);
        put("single-request", "observerInstalled", dialObserverInstalled);
        put("single-request", "observerError", dialObserverState());
        put("single-request", "repeatClickExecuted", repeatClickPerformed);
        put("single-request", "repeatClickDialCountAfter", repeatClickDialAfter);
        put("single-request", "repeatClickDialDelta", repeatDelta);
        put("single-request", "repeatClickDialTargets", repeatTargets);
        put("single-request", "repeatClickDialObserved", repeatObserved);
        put("single-request", "repeatCallId", repeatCallId);
        put("single-request", "dedupedCallIds", new ArrayList<>(dedupedCallIds));
        put("single-request", "serverCallCountAfterRepeat", count);
        if (!observerHealthy) {
            Map<String, Object> single = scenario("single-request");
            single.put("ok", false);
            single.put("blocked", true);
            single.put("note", "real DIAL observer unavailable: "
                    + (dialObserverState() == null ? "not installed" : dialObserverState()));
        } else {
            boolean singleOk = firstObserved && oneCall && sameCall
                    && repeatObserved && dedupedSame;
            mark("single-request", singleOk,
                    "first click wrote exactly one DIAL to targets="
                            + scenario("single-request").get("firstClickDialTargets")
                            + "; the repeat click added zero DIAL; the server still had one "
                            + "valid call with the same callId=" + callId
                            + "; dedupedCallIds=" + dedupedCallIds);
        }
        ticks = 0;
        phase = 14;
    }

    private static void hangupNormal(Minecraft mc) {
        ticks++;
        if (ticks < 6) {
            return;
        }
        if (!clickChatCallTool("back-cancel", "connectedHangupTile")) {
            abortRemaining(mc, "hangup_tool_missing", "connected hangup tool is unavailable");
            return;
        }
        endFrame = originFrame = 0L;
        put("back-cancel", "cancelIssued", true);
        ticks = 0;
        phase = 15;
    }

    private static void afterNormalHangup(Minecraft mc) {
        ticks++;
        boolean inactive = !VoiceCallClient.isActive();
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        if ((!inactive || count != 0 || originFrame == 0L) && ticks < 120) {
            return;
        }
        var end = VoiceCallClient.lastEnd();
        boolean endUi = end != null && firstAudioCallId.equals(end.callId())
                && hasScreenshot("back-cancel", "call-ended-audio.png")
                && endFrame >= end.endedAtNanos()
                && endFrame - end.endedAtNanos() < 500_000_000L
                && originFrame - end.endedAtNanos() >= 500_000_000L
                && originFrame - end.endedAtNanos() <= 1_500_000_000L
                && PhoneOverlay.getCurrentPage() == chatA;
        put("back-cancel", "endUiTimingAndOriginOk", endUi);
        put("back-cancel", "serverCallCountAfterHangup", count);
        put("back-cancel", "clientInactiveAfterHangup", inactive);
        recordState("back-cancel", "afterHangup");
        boolean backOk = Boolean.TRUE.equals(scenario("back-cancel").get("backToChatPage"));
        boolean keptCall = Boolean.TRUE.equals(scenario("back-cancel")
                .get("callStillActiveAfterBack"));
        mark("back-cancel", backOk && keptCall && inactive && count == 0 && endUi,
                "back returned to chat and kept the call; explicit hangup released client and "
                        + "server; serverCallCount=" + count);
        // 窄布局：先记录仍显示正常 9:16 时的真实宽度，再切到已支持的 20:9 与 50% 尺寸。
        normalPhoneWidth = PhoneOverlay.getPhoneWidth();
        normalPhoneHeight = PhoneOverlay.getPhoneHeight();
        put("narrow-layout", "normalPhoneWidth", normalPhoneWidth);
        put("narrow-layout", "normalPhoneHeight", normalPhoneHeight);
        put("narrow-layout", "normalAspect", HuhuTalkClientSettings.getPhoneAspect());
        put("narrow-layout", "normalPhoneSize", HuhuTalkClientSettings.getPhoneSize());
        HuhuTalkClientSettings.setPhoneAspect("20:9");
        HuhuTalkClientSettings.setPhoneSize(0.5F);
        // 新页面必须成为被读取/点击的当前 chatA，否则 panelOpen 与布局反射会检查旧实例。
        chatA = new ChatPage(stableA, NAME_A);
        PhoneOverlay.pushPage(chatA);
        ticks = 0;
        phase = 16;
    }

    private static void narrowChatOpen(Minecraft mc) {
        ticks++;
        if (ticks < 20 || !uiSettled()) {
            return;
        }
        if (!requireTrackedChat(mc, "narrow-layout", "narrow_chat_instance_mismatch",
                "narrowChatOpen")) {
            return;
        }
        narrowPhoneWidth = PhoneOverlay.getPhoneWidth();
        narrowPhoneHeight = PhoneOverlay.getPhoneHeight();
        put("narrow-layout", "phoneWidth", narrowPhoneWidth);
        put("narrow-layout", "phoneHeight", narrowPhoneHeight);
        put("narrow-layout", "narrowerThanNormal", narrowPhoneWidth < normalPhoneWidth);
        put("narrow-layout", "aspect", "20:9");
        put("narrow-layout", "phoneSize", HuhuTalkClientSettings.getPhoneSize());
        requestShot("06-chat-narrow", "narrow-layout");
        phase = 17;
    }

    private static void openNarrowPanel(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        if (!requireTrackedChat(mc, "narrow-layout", "narrow_panel_stale_page",
                "openNarrowPanel")) {
            return;
        }
        openAttachmentPanel("narrow-layout", "openPanelNarrow");
        ticks = 0;
        phase = 18;
    }

    private static void clickVideoNarrow(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (!requireTrackedChat(mc, "narrow-layout", "narrow_layout_stale_page",
                "clickVideoNarrow")) {
            return;
        }
        if (!panelReady(chatA)) {
            if (ticks < PANEL_WAIT_TICKS) return;
            recordPanelLayout("narrow-layout", "unsettledPanel");
            abortRemaining(mc, "narrow_panel_not_open",
                    "narrow '+' tools panel did not open");
            return;
        }
        put("narrow-layout", "toolbarOpened", true);
        ToolLayout layout = readToolLayout(chatA, "narrow-layout", "videoTileNarrow");
        if (layout == null) {
            abortRemaining(mc, "narrow_layout_unreadable",
                    "extraToolLayout reflection failed");
            return;
        }
        boolean tileOk = layout.tileInside(3);
        boolean narrower = narrowPhoneWidth < normalPhoneWidth;
        put("narrow-layout", "columns", layout.cols);
        put("narrow-layout", "rows", layout.rows);
        put("narrow-layout", "tileSize", layout.tileS);
        put("narrow-layout", "panelTop", layout.panelTop);
        put("narrow-layout", "panelBottom", layout.extBarTop);
        // 原卡不要求窄屏必须换行；只记录实际列数，是否通过由更窄/面板/磁贴可见决定。
        put("narrow-layout", "wrapped", layout.cols < 4);
        put("narrow-layout", "tileInsideVisiblePanel", tileOk);
        put("narrow-layout", "inputAbovePanel", layout.panelTop > 0);
        put("narrow-layout", "narrowerThanNormal", narrower);
        put("narrow-layout", "narrowLayoutOk", tileOk);
        requestShot("07-attachment-narrow", "narrow-layout");
        phase = 19;
    }

    private static void waitVideoAccepted(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        if (!requireTrackedChat(mc, "narrow-layout", "video_click_stale_page",
                "waitVideoAccepted")) {
            return;
        }
        ToolLayout layout = readToolLayout(chatA, "narrow-layout", "videoTileNarrowClick");
        startDialObservation();
        if (layout != null) {
            videoSurfaceArmed = dialStarted;
            CALL_SURFACE_PROBE.put("armedNanos", videoSurfaceArmed);
            CALL_SURFACE_PROBE.put("candidates", VIDEO_SURFACE_CANDIDATES);
            clickTool("narrow-layout", layout, 3, "videoTileNarrowClick");
        }
        ticks = 0;
        phase = 20;
    }

    private static void backFromVideo(Minecraft mc) {
        observeDialEntry();
        ticks++;
        if (ticks < 2) {
            return;
        }
        long entry = System.nanoTime();
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page)) {
            if (entry - dialStarted < DIAL_LIMIT_NANOS && ticks < 200) {
                return;
            }
            mark("attachment-video", false, "video tile did not push VideoCallPage");
            abortRemaining(mc, "video_call_page_missing",
                    "currentPage=" + PhoneOverlay.getCurrentPage());
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean accepted = VoiceCallClient.isActive() && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING
                && stableA.equals(info.maidStableId()) && page.hasActiveVideo();
        if (!accepted) {
            if (ticks < 200) {
                return;
            }
            mark("attachment-video", false, "video call was not accepted before timeout");
            recordState("attachment-video", "videoTimeout");
            phase = 21;
            ticks = 0;
            return;
        }
        if (!dialEntryValid("attachment-video", info.callId())) {
            abortRemaining(mc, "video_dial_gate_unverified", "dialing frame or timing assertion failed");
            return;
        }
        witnessedVideoPage = page;
        videoSurfaceConfirmed = System.nanoTime();
        CALL_SURFACE_PROBE.put("confirmedNanos", videoSurfaceConfirmed);
        CALL_SURFACE_PROBE.put("confirmedPageId", System.identityHashCode(page));
        videoAccepted = true;
        videoCallId = info.callId();
        observedDialAcceptances++;
        put("attachment-video", "videoDialAccepted", true);
        put("attachment-video", "callId", videoCallId);
        put("attachment-video", "serverCallCount",
                VoiceCallSmokeBackend.serverCallCount(server));
        put("attachment-video", "videoPageActiveVideo", page.hasActiveVideo());
        if (!checkMaidCallControls(page, false)) {
            mark("attachment-video", false, "maid video controls were not a centered four-button row");
            abortRemaining(mc, "maid_video_controls_layout", "expected interrupt, microphone, speaker and hangup");
            return;
        }
        put("attachment-video", "serverMaidStableId", info.maidStableId());
        put("attachment-video", "narrow", true);
        recordState("attachment-video", "videoAccepted");
        cameraPlayerId = mc.player.getUUID();
        ticks = 0;
        phase = 48;
    }

    private static boolean checkMaidCallControls(VideoCallPage page, boolean voice) {
        String scenario = voice ? "attachment-audio" : "attachment-video";
        try {
            var hasControl = java.util.Arrays.stream(VideoCallPage.class.getDeclaredMethods())
                    .filter(method -> method.getName().equals("hasControl")).findFirst().orElseThrow();
            Class<?> iconType = hasControl.getParameterTypes()[0];
            var controlButton = VideoCallPage.class.getDeclaredMethod("controlButton", iconType, int.class, int.class);
            var phoneHeight = PhoneOverlay.class.getDeclaredField("phoneTotalHeight");
            hasControl.setAccessible(true);
            controlButton.setAccessible(true);
            phoneHeight.setAccessible(true);
            int width = PhoneOverlay.getPhoneWidth();
            int height = phoneHeight.getInt(null);
            List<String> visible = new java.util.ArrayList<>();
            List<Integer> bottomX = new java.util.ArrayList<>();
            int bottomY = -1;
            int size = 0;
            for (Object icon : iconType.getEnumConstants()) {
                if (!(boolean) hasControl.invoke(page, icon)) continue;
                String name = ((Enum<?>) icon).name();
                visible.add(name);
                if (name.equals("MINIMIZE") || name.equals("FLIP")) continue;
                Object button = controlButton.invoke(page, icon, width, height);
                var x = button.getClass().getDeclaredField("x");
                var y = button.getClass().getDeclaredField("y");
                var buttonSize = button.getClass().getDeclaredField("size");
                x.setAccessible(true);
                y.setAccessible(true);
                buttonSize.setAccessible(true);
                int controlY = y.getInt(button);
                if (bottomY != -1 && controlY != bottomY) return false;
                bottomY = controlY;
                size = buttonSize.getInt(button);
                bottomX.add(x.getInt(button));
            }
            put(scenario, voice ? "voiceControls" : "videoControls", visible);
            put(scenario, voice ? "voiceBottomX" : "videoBottomX", bottomX);
            var expected = voice ? List.of("MINIMIZE", "INTERRUPT", "MIC", "SPEAKER", "HANGUP")
                    : List.of("MINIMIZE", "FLIP", "INTERRUPT", "MIC", "SPEAKER", "HANGUP");
            if (!visible.equals(expected)) return false;
            int gap = bottomX.get(1) - bottomX.get(0);
            return bottomY > height / 2 && gap >= size
                    && bottomX.get(2) - bottomX.get(1) == gap && bottomX.get(3) - bottomX.get(2) == gap
                    && Math.abs(bottomX.get(0) + bottomX.get(3) + size - width) <= 1;
        } catch (ReflectiveOperationException failure) {
            put(scenario, voice ? "voiceControlsError" : "videoControlsError", failure.toString());
            return false;
        }
    }

    private static C2SVideoCameraModePacket observedMode(boolean enabled) {
        synchronized (DIAL_LOCK) {
            for (C2SVideoCameraModePacket packet : CAMERA_MODES) {
                if (packet.enabled() == enabled && packet.callId().toString().equals(videoCallId)
                        && (enabled || (cameraEnabledPacket != null
                        && packet.revision() > cameraEnabledPacket.revision()))) return packet;
            }
        }
        return null;
    }

    private static boolean cameraMatches(VoiceCallSmokeBackend.CameraInfo info,
                                         C2SVideoCameraModePacket packet) {
        return info != null && packet != null && info.callId().equals(packet.callId().toString())
                && info.revision() == packet.revision() && info.enabled() == packet.enabled();
    }

    private static void waitCameraApplied(Minecraft mc) {
        ticks++;
        C2SVideoCameraModePacket enabled = observedMode(true);
        VoiceCallSmokeBackend.CameraInfo snapshot = cameraServerInfo;
        if (cameraEnabledPacket == null && cameraMatches(snapshot, enabled)) {
            cameraEnabledPacket = enabled;
            put("camera-payloads", "enabledPacket", enabled);
            put("camera-payloads", "enabledServerState", snapshot);
            UUID playerId = cameraPlayerId;
            VoiceCallSmokeBackend.requestServer(current -> {
                VoiceCallSmokeBackend.CameraInfo state = VoiceCallSmokeBackend.cameraInfo(current, playerId);
                ServerPlayer player = current.getPlayerList().getPlayer(playerId);
                if (player != null && cameraMatches(state, enabled)) {
                    PacketDistributor.sendToPlayer(player, new S2CVideoCameraAnglesPacket(
                            enabled.callId(), enabled.revision(), PROBE_ANGLES));
                } else {
                    cameraSendError = "player or matching enabled session missing at send";
                }
                cameraSendDone = true;
            });
        }
        boolean inbound;
        synchronized (DIAL_LOCK) {
            inbound = cameraEnabledPacket != null && CAMERA_ANGLES.stream().anyMatch(packet ->
                    packet.callId().equals(cameraEnabledPacket.callId())
                    && packet.revision() == cameraEnabledPacket.revision()
                    && packet.angles().equals(PROBE_ANGLES));
        }
        cameraApplied = inbound && PROBE_ANGLES.equals(VoiceCallClient.videoCameraAngles(stableA));
        boolean cameraReady = cameraSendDone && cameraApplied;
        long now = System.nanoTime();
        if (cameraReady && videoFirstCameraResult == 0L) {
            videoFirstCameraResult = now;
            CALL_SURFACE_PROBE.put("cameraResultNanos", now);
        }
        boolean steadyVisible = videoSteady != null && PhoneOverlay.getCurrentPage() == witnessedVideoPage
                && videoSteady.callId().equals(VoiceCallClient.connectedCallId())
                && videoSteady.session().equals(VoiceCallClient.endSession(stableA));
        boolean geometryOk = videoSurfaceMismatch() == null;
        if ((!geometryOk || !steadyVisible) && now - videoSurfaceConfirmed < VIDEO_SURFACE_WAIT_NANOS) return;
        if (!cameraReady && ticks < 200) return;
        put("camera-payloads", "observedEnabledPacket", enabled);
        put("camera-payloads", "serverStateWhileEnabling", snapshot);
        put("camera-payloads", "sendDone", cameraSendDone);
        put("camera-payloads", "sendError", cameraSendError);
        put("camera-payloads", "inboundMatched", inbound);
        put("camera-payloads", "clientAnglesAfterInbound", VoiceCallClient.videoCameraAngles(stableA));
        put("camera-payloads", "anglesApplied", cameraApplied);
        CALL_SURFACE_PROBE.put("closedNanos", now);
        CALL_SURFACE_PROBE.put("waitLimitNanos", VIDEO_SURFACE_WAIT_NANOS);
        CALL_SURFACE_PROBE.put("steadyVisibleAtClose", steadyVisible);
        if (!geometryOk || !steadyVisible) {
            mark("attachment-video", false, geometryOk ? "verified video page left before screenshot"
                    : videoSurfaceMismatch());
        }
        if (cameraReady && steadyVisible) {
            requestShot("08-video-narrow", "attachment-video");
            phase = 71;
        } else {
            phase = 21;
        }
    }

    private static void hoverVideoControl() throws ReflectiveOperationException {
        if (!shotDone) return;
        int[] bounds = videoSteady.bounds();
        int margin = PhoneText.px(8);
        int size = Math.max(1, Math.min(PhoneText.px(26), bounds[3] / 5));
        setPhoneCursor(1f - (margin + size * 0.5f) / bounds[3], (margin + size * 0.5f) / bounds[4]);
        requestShot("video-control-hover-text", "attachment-video");
        phase = 72;
    }

    private static void finishVideoHoverCapture() throws ReflectiveOperationException {
        if (!shotDone) return;
        setPhoneCursor(0.5f, 0.5f);
        phase = 21;
    }

    private static void setPhoneCursor(float x, float y) throws ReflectiveOperationException {
        var horizontal = PhoneOverlay.class.getDeclaredField("cursorNX");
        var vertical = PhoneOverlay.class.getDeclaredField("cursorNY");
        horizontal.setAccessible(true);
        vertical.setAccessible(true);
        horizontal.setFloat(null, x);
        vertical.setFloat(null, y);
    }

    private static void verifyNarrowBack(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        CALL_SURFACE_PROBE.put("backNanos", System.nanoTime());
        clickBack("narrow-layout", "backFromVideo");
        ticks = 0;
        phase = 22;
    }

    private static void hangupVideo(Minecraft mc) {
        ticks++;
        if (ticks < 6) {
            return;
        }
        boolean onChat = PhoneOverlay.getCurrentPage() == chatA;
        boolean active = VoiceCallClient.isActive();
        C2SVideoCameraModePacket disabled = observedMode(false);
        VoiceCallSmokeBackend.CameraInfo snapshot = cameraServerInfo;
        boolean cleared = VideoCameraAngles.ZERO.equals(VoiceCallClient.videoCameraAngles(stableA));
        boolean disabledMatches = cameraMatches(snapshot, disabled);
        if ((!disabledMatches || !cleared) && ticks < 200) return;
        synchronized (DIAL_LOCK) {
            put("camera-payloads", "outboundPackets", new ArrayList<>(CAMERA_MODES));
            put("camera-payloads", "inboundPackets", new ArrayList<>(CAMERA_ANGLES));
        }
        put("camera-payloads", "disabledPacket", disabled);
        put("camera-payloads", "disabledServerState", snapshot);
        put("camera-payloads", "clientAnglesAfterBack", VoiceCallClient.videoCameraAngles(stableA));
        put("camera-payloads", "callActiveAfterBack", active);
        String cameraFailure = "observerInstalled=" + dialObserverInstalled
                + ", observerError=" + dialObserverState()
                + ", enabledMatched=" + (cameraEnabledPacket != null)
                + ", sendDone=" + cameraSendDone + ", sendError=" + cameraSendError
                + ", anglesApplied=" + cameraApplied + ", disabledMatched=" + disabledMatches
                + ", anglesCleared=" + cleared + ", onChat=" + onChat + ", callActive=" + active;
        boolean cameraOk = dialObserverInstalled && dialObserverState() == null
                && cameraEnabledPacket != null && cameraSendDone && cameraSendError == null
                && cameraApplied && disabledMatches && cleared && onChat && active;
        mark("camera-payloads", cameraOk, cameraOk
                ? "camera mode and angle payloads observed with matching session and revision"
                : "camera probe failed: " + cameraFailure);
        cameraPlayerId = null;
        boolean layoutOk = Boolean.TRUE.equals(
                scenario("narrow-layout").get("narrowLayoutOk"));
        boolean narrower = Boolean.TRUE.equals(
                scenario("narrow-layout").get("narrowerThanNormal"));
        put("narrow-layout", "backToChatPage", onChat);
        put("narrow-layout", "callStillActiveAfterBack", active);
        recordState("narrow-layout", "narrowBack");
        mark("narrow-layout", layoutOk && narrower && onChat && active,
                "narrow width " + narrowPhoneWidth + " < normal " + normalPhoneWidth
                        + " (20:9, size " + HuhuTalkClientSettings.getPhoneSize()
                        + "); the toolbar opened and video tile index 3 was inside the visible "
                        + "panel; back returned to the same ChatPage instance and kept the call "
                        + "active");
        VoiceCallClient.hangup();
        put("narrow-layout", "hangupIssued", true);
        ticks = 0;
        phase = 23;
    }

    private static void removePhoneForFault(Minecraft mc) {
        ticks++;
        boolean inactive = !VoiceCallClient.isActive();
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        if ((!inactive || count != 0) && ticks < 120) {
            return;
        }
        put("narrow-layout", "serverCallCountAfterHangup", count);
        put("narrow-layout", "clientInactiveAfterHangup", inactive);
        recordState("narrow-layout", "narrowHangup");
        phoneRemovedByServer = false;
        UUID owner = mc.player.getUUID();
        VoiceCallSmokeBackend.requestServer(ignored -> {
            EntityMaid maid = MaidStableIdHelper.findMaid(ignored, stableA);
            ServerPlayer player = ignored.getPlayerList().getPlayer(owner);
            if (maid != null && player != null) verifyVideoCallHistory(ignored, player, maid);
            if (maid != null) {
                maid.getMaidBauble().setStackInSlot(0, ItemStack.EMPTY);
            }
            phoneRemovedByServer = maid != null && !PhoneHelper.hasPhone(maid);
        });
        ticks = 0;
        phase = 24;
    }

    private static void verifyVideoCallHistory(MinecraftServer server, ServerPlayer owner, EntityMaid maid) {
        String check = "maid-video-call-history";
        String summaryId = ConversationArchive.VIDEO_CALL_SUMMARY_PREFIX + videoCallId;
        var written = ArchiveService.store(server).findByMessageId(owner.getUUID(), stableA, summaryId);
        var user = ArchiveService.recordVideoCallTranscript(server, owner, maid, stableA, "fixture video user words");
        String replyId = UUID.randomUUID().toString();
        ArchiveService.recordMaidReply(server, maid, user, replyId, "fixture video maid words");
        var latest = MaidConversationArchive.timeline(owner, stableA, ConversationArchive.Direction.LATEST, 0, "");
        var raw = MaidConversationArchive.rows(owner, stableA);
        var summaries = latest.rows().stream().filter(row -> row.row().id().equals(summaryId)).toList();
        boolean oneSummary = summaries.size() == 1 && summaries.getFirst().own();
        boolean collapsed = latest.rows().stream().noneMatch(row -> row.row().id().equals(user.playerMessageId())
                || row.row().id().equals(replyId));
        boolean retained = raw.stream().filter(row -> row.id().equals(user.playerMessageId())
                || row.id().equals(replyId)).count() == 2;
        boolean duration = written.filter(record -> record.source() == ArchiveSource.VIDEO_CALL_SUMMARY
                && record.role() == ArchiveRole.PLAYER && record.text().matches("[0-9]+:[0-5][0-9]")).isPresent();
        Minecraft.getInstance().execute(() -> {
            put(check, "summary", written.map(record -> record.text()).orElse(""));
            put(check, "transcriptRetained", retained);
            put(check, "transcriptCollapsed", collapsed);
            mark(check, oneSummary && collapsed && retained && duration,
                    "duration row unique; verified that both recorded turns were available in the archive");
        });
    }

    private static void openFaultPanel(Minecraft mc) {
        ticks++;
        if (ticks < 8) {
            return;
        }
        if (!phoneRemovedByServer) {
            if (ticks < 120) {
                return;
            }
            mark("failure-retry", false, "server did not remove the phone");
            abortRemaining(mc, "phone_removal_failed", "phoneRemovedByServer=false");
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof ChatPage)) {
            PhoneOverlay.popPage();
        }
        put("failure-retry", "phoneRemovedBeforeFault", true);
        openAttachmentPanel("failure-retry", "openPanelFault");
        ticks = 0;
        phase = 25;
    }

    private static void clickAudioFault(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (!requireTrackedChat(mc, "failure-retry", "fault_layout_stale_page",
                "clickAudioFault")) {
            return;
        }
        if (!panelReady(chatA)) {
            if (ticks < PANEL_WAIT_TICKS) return;
            recordPanelLayout("failure-retry", "unsettledPanel");
            mark("failure-retry", false, "fault attachment panel did not open");
            abortRemaining(mc, "fault_panel_not_open",
                    "tools panel missing after phone removal");
            return;
        }
        ToolLayout layout = readToolLayout(chatA, "failure-retry", "audioTileFault");
        synchronized (DIAL_LOCK) {
            faultDialStart = DIAL_OBSERVATIONS.size();
            faultReplyStart = INBOUND_OBSERVATIONS.size();
        }
        if (layout != null) {
            clickTool("failure-retry", layout, 2, "audioTileFault");
        }
        ticks = 0;
        phase = 26;
    }

    private static void waitFault(Minecraft mc) {
        ticks++;
        if (ticks < 2) {
            return;
        }
        List<DialObservation> requests;
        List<InboundObservation> responses;
        synchronized (DIAL_LOCK) {
            requests = dialsBetween(faultDialStart, dialCount());
            responses = List.copyOf(INBOUND_OBSERVATIONS.subList(faultReplyStart, INBOUND_OBSERVATIONS.size()));
        }
        var dial = requests.size() == 1 ? requests.getFirst() : null;
        var replies = responses.stream().filter(reply -> dial != null
                && dial.dialNonce() != null && !dial.dialNonce().isBlank()
                && dial.dialNonce().equals(reply.dialNonce())
                && stableA.equals(reply.maidStableId())).toList();
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        faultObserved = dialObserverInstalled && dialObserverState() == null && dial != null
                && stableA.equals(dial.maidStableId()) && replies.size() == 1
                && VoiceCallProtocol.ErrorCode.NO_PHONE.name().equals(replies.getFirst().errorCode())
                && replies.getFirst().callId() == null && count == 0 && !VoiceCallClient.isActive();
        if (!faultObserved && ticks <= 140) return;

        if (faultObserved) rejectedDial = dial;
        failedErrorKey = VoiceCallClient.errorKey();
        put("failure-retry", "firstDialErrorKey", failedErrorKey);
        put("failure-retry", "firstDialServerCallCount", count);
        put("failure-retry", "firstDialRejected", faultObserved);
        put("failure-retry", "firstDialStage", phase);
        put("failure-retry", "firstDialRequests", requests);
        put("failure-retry", "firstDialResponses", responses);
        put("failure-retry", "firstDialObserverError", dialObserverState());
        recordState("failure-retry", "faultWindowEnd");
        if (!faultObserved) mark("failure-retry", false, "First DIAL and matching NO_PHONE rejection were not verified");
        if (!(PhoneOverlay.getCurrentPage() instanceof ChatPage)) {
            PhoneOverlay.popPage();
        }
        phoneRestoredByServer = false;
        VoiceCallSmokeBackend.requestServer(ignored -> {
            EntityMaid maid = MaidStableIdHelper.findMaid(ignored, stableA);
            if (maid != null && !PhoneHelper.hasPhone(maid)) {
                maid.getMaidBauble().setStackInSlot(0,
                        new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            }
            phoneRestoredByServer = maid != null && PhoneHelper.hasPhone(maid);
        });
        ticks = 0;
        phase = 27;
    }

    private static void restorePhoneForRetry(Minecraft mc) throws ReflectiveOperationException {
        ticks++;
        // waitFault 的 popPage 会开启页面转场，PhoneOverlay.handleMouseClicked 在转场期间
        // 吞掉普通左键点击；手机恢复、当前页回到 chatA 与 uiSettled() 都满足后才能点击。
        Object visibleEnd = staticField(PhoneOverlay.class, "visibleCallEnd");
        if (visibleEnd != null) {
            put("failure-retry", "retryObservedVisibleEnd", String.valueOf(visibleEnd));
            put("failure-retry", "retryObservedEndDrawn",
                    Boolean.TRUE.equals(staticField(PhoneOverlay.class, "callEndDrawn")));
        }
        if (!phoneRestoredByServer || !PhoneOverlay.isVisible() || currentChat() != chatA
                || !uiSettled() || visibleEnd != null) {
            if (ticks < 120) {
                return;
            }
            put("failure-retry", "retryOpenBeforePage",
                    String.valueOf(PhoneOverlay.getCurrentPage()));
            put("failure-retry", "retryOpenBeforeSettled", uiSettled());
            put("failure-retry", "retryOpenBeforePhoneRestored", phoneRestoredByServer);
            failRetryThenContactList(mc, "retry_chat_not_ready",
                    "phoneRestored=" + phoneRestoredByServer
                            + "; currentPage=" + PhoneOverlay.getCurrentPage()
                            + "; trackedChat=" + (currentChat() == chatA)
                            + "; settled=" + uiSettled() + "; visibleEnd=" + visibleEnd);
            return;
        }
        put("failure-retry", "retryEndClearedNanos", System.nanoTime());
        put("failure-retry", "phoneRestoredBeforeRetry", true);
        put("failure-retry", "retryOpenBeforePage",
                String.valueOf(PhoneOverlay.getCurrentPage()));
        put("failure-retry", "retryOpenBeforeActiveIsTrackedChat", true);
        put("failure-retry", "retryOpenBeforeSettled", true);
        put("failure-retry", "retryOpenBeforePhase", phase);
        boolean alreadyOpen = panelOpen(chatA);
        put("failure-retry", "retryPanelOpenBeforeClick", alreadyOpen);
        int clicksBefore = clickCount("failure-retry");
        boolean opened = openAttachmentPanel("failure-retry", "openPanelRetry");
        put("failure-retry", "retryOpenClickIssued",
                clickCount("failure-retry") > clicksBefore);
        put("failure-retry", "retryPanelOpenAfterClick", panelOpen(chatA));
        if (!opened) {
            failRetryThenContactList(mc, "retry_panel_open_failed",
                    "openAttachmentPanel could not reach the tracked ChatPage");
            return;
        }
        ticks = 0;
        phase = 28;
    }

    private static void openRetryPanel(Minecraft mc) throws ReflectiveOperationException {
        ticks++;
        if (ticks < 4) {
            return;
        }
        ChatPage active = currentChat();
        if (active == null || active != chatA) {
            failRetryThenContactList(mc, "retry_layout_stale_page",
                    "expected active page == tracked chatA instance; currentPage="
                            + PhoneOverlay.getCurrentPage());
            return;
        }
        Object visibleEnd = staticField(PhoneOverlay.class, "visibleCallEnd");
        if (!PhoneOverlay.isVisible() || !uiSettled() || visibleEnd != null) {
            if (ticks < PANEL_WAIT_TICKS) return;
            failRetryThenContactList(mc, "retry_input_not_ready",
                    "visible=" + PhoneOverlay.isVisible() + "; settled=" + uiSettled()
                            + "; visibleEnd=" + visibleEnd);
            return;
        }
        put("failure-retry", "retryAudioReadyNanos", System.nanoTime());
        put("failure-retry", "retryOpenCheckedPageIsTracked", true);
        put("failure-retry", "retryPanelOpenAfterWait", panelOpen(chatA));
        if (!panelReady(chatA)) {
            if (ticks < PANEL_WAIT_TICKS) return;
            recordPanelLayout("failure-retry", "unsettledPanel");
            failRetryThenContactList(mc, "retry_panel_not_open",
                    "tools panel missing after openAttachmentPanel; currentPage="
                            + PhoneOverlay.getCurrentPage());
            return;
        }
        ToolLayout layout = readToolLayout(chatA, "failure-retry", "audioTileRetry");
        if (layout == null) {
            failRetryThenContactList(mc, "retry_layout_unreadable",
                    "extraToolLayout reflection failed");
            return;
        }
        int clicksBefore = clickCount("failure-retry");
        retryDialStart = dialCount();
        clickTool("failure-retry", layout, 2, "audioTileRetry");
        put("failure-retry", "retryAudioClickIssued",
                clickCount("failure-retry") > clicksBefore);
        ticks = 0;
        phase = 29;
    }

    /**
     * 重试阶段失败时只关闭 failure-retry，不调用 abortRemaining：联系人列表阶段仍要独立
     * 核对姓名，不能因为重试失败被连带标成 blocked。清理通话后继续 phase 32。
     */
    private static void failRetryThenContactList(Minecraft mc, String reason, String detail) {
        Map<String, Object> retry = scenario("failure-retry");
        retry.put("ok", false);
        retry.put("blocked", true);
        retry.put("note", "failure-retry could not complete: " + reason + ": " + detail);
        put("failure-retry", "retryFailureReason", reason);
        put("failure-retry", "retryFailureDetail", detail);
        recordState("failure-retry", "retryFailure");
        try {
            VoiceCallClient.hangup();
        } catch (Throwable ignored) {
            // 清理动作不改变 failure-retry 的失败记录。
        }
        ticks = 0;
        phase = 32;
    }

    private static void clickAudioRetry(Minecraft mc) {
        ticks++;
        if (ticks < 2) {
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean accepted = VoiceCallClient.isActive() && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING
                && stableA.equals(info.maidStableId());
        if (!accepted) {
            if (ticks < 200) {
                return;
            }
            failRetryThenContactList(mc, "retry_dial_not_accepted",
                    "second attachment click did not reach LISTENING within timeout");
            return;
        }
        if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page) || !page.isVoiceCall()) {
            if (ticks < 200) return;
            failRetryThenContactList(mc, "retry_voice_page_missing", "accepted retry did not enter the voice page");
            return;
        }
        retryAccepted = true;
        retryCallId = info.callId();
        observedDialAcceptances++;
        put("failure-retry", "retryCallId", retryCallId);
        put("failure-retry", "retryServerCallCount",
                VoiceCallSmokeBackend.serverCallCount(server));
        put("failure-retry", "retryClientStatus", VoiceCallClient.statusKey());
        put("failure-retry", "retryServerPhase", String.valueOf(info.phase()));
        recordState("failure-retry", "retryAccepted");
        requestShot("09-retry-call", "failure-retry");
        phase = 30;
    }

    private static void waitRetryAccepted(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        // 等待截图阶段已在上一个方法请求；这里只推进。
        phase = 31;
    }

    private static void afterRetryShot(Minecraft mc) {
        VoiceCallClient.hangup();
        ticks = 0;
        phase = 32;
    }

    private static void openContactList(Minecraft mc) {
        ticks++;
        boolean inactive = !VoiceCallClient.isActive();
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        if ((!inactive || count != 0) && ticks < 120) {
            return;
        }
        put("failure-retry", "serverCallCountAfterRetryHangup", count);
        put("failure-retry", "clientInactiveAfterRetryHangup", inactive);
        recordState("failure-retry", "retryHangup");
        boolean retryHangupClean = inactive && count == 0;
        put("failure-retry", "retryHangupClean", retryHangupClean);
        if (retryAccepted && !Boolean.TRUE.equals(scenario("failure-retry").get("blocked"))) {
            var requests = dialsBetween(retryDialStart, dialCount());
            var retry = requests.size() == 1 ? requests.getFirst() : null;
            var replies = inboundObservations().stream().filter(reply -> retry != null
                    && retry.dialNonce() != null && retry.dialNonce().equals(reply.dialNonce())
                    && stableA.equals(reply.maidStableId())).toList();
            var callIds = replies.stream().filter(reply -> reply.phase() != null && reply.callId() != null)
                    .map(InboundObservation::callId).distinct().toList();
            boolean singleRetry = dialObserverInstalled && dialObserverState() == null
                    && rejectedDial != null && retryDialStart == faultDialStart + 1
                    && retry != null && stableA.equals(retry.maidStableId())
                    && !rejectedDial.dialNonce().equals(retry.dialNonce())
                    && callIds.equals(List.of(retryCallId))
                    && replies.stream().anyMatch(reply -> retryCallId.equals(reply.callId())
                            && VoiceCallState.Phase.LISTENING.name().equals(reply.phase()));
            put("failure-retry", "retryDialRequests", requests);
            put("failure-retry", "retryDialResponses", replies);
            put("failure-retry", "singleRetryVerified", singleRetry);
            mark("failure-retry", faultObserved && singleRetry && retryHangupClean,
                    !faultObserved ? "Retry reached LISTENING, first DIAL and matching NO_PHONE unverified"
                            : !singleRetry ? "NO_PHONE verified, single retry request and call correlation unverified"
                            : !retryHangupClean ? "NO_PHONE and single retry verified, hangup cleanup unverified"
                            : "Matching NO_PHONE with zero server calls, one retry reached LISTENING and hung up cleanly");
        }
        PhoneOverlay.pushPage(new ContactListPage());
        ticks = 0;
        phase = 33;
    }

    private static void captureContactList(Minecraft mc) {
        ticks++;
        switch (contactShotStage) {
            case 0 -> {
                // 当前仍是 20:9 / 0.5 的 144 宽窄屏（narrow-layout 阶段设置后未恢复）。
                if (ticks < 40) {
                    return;
                }
                contactShotStage = 1;
                recordContactList("narrow", "10-contact-list", true);
            }
            case 1 -> {
                if (!shotDone || ticks < 2) {
                    return;
                }
                // 补另一尺寸：切回 9:16 / 0.75 的 270 宽屏，真实重开联系人页。
                HuhuTalkClientSettings.setPhoneAspect("9:16");
                HuhuTalkClientSettings.setPhoneSize(0.75F);
                PhoneOverlay.pushPage(new ContactListPage());
                ticks = 0;
                contactShotStage = 2;
            }
            case 2 -> {
                if (ticks < 40 || !uiSettled()) {
                    return;
                }
                contactShotStage = 3;
                recordContactList("wide", "12-contact-list-wide", false);
            }
            case 3 -> {
                if (!shotDone) {
                    return;
                }
                // 恢复窄屏，保持后续聊天/通话场景与既有运行一致。
                HuhuTalkClientSettings.setPhoneAspect("20:9");
                HuhuTalkClientSettings.setPhoneSize(0.5F);
                PhoneOverlay.pushPage(new ContactListPage());
                ticks = 0;
                contactShotStage = 0;
                phase = 34;
            }
            default -> {
                put("contact-names", "phaseError", "unknown contact shot stage " + contactShotStage);
                finish(mc);
            }
        }
    }

    /**
     * 记录一个联系人列表宽度下的真实数据、GUI 宽度与行内几何。
     * 名称预算按 ContactListPage 当前常量与 PhoneText.truncate 复算，用于核对截断后不会越过心形左边界。
     */
    private static void recordContactList(String label, String shotName, boolean expectNarrow) {
        S2CMaidListPacket.MaidDisplayInfo custom = listEntry(stableA);
        S2CMaidListPacket.MaidDisplayInfo offline = listEntry(stableB);
        boolean customOk = custom != null && NAME_A.equals(custom.name())
                && stableA.equals(custom.stableId());
        boolean offlineOk = offline != null && NAME_B.equals(offline.name())
                && stableB.equals(offline.stableId())
                && offline.status() != null
                && "OFFLINE".equals(offline.status().name())
                && !NAME_B.equals(offline.stableId());
        put("contact-names", "contactListCustom", entryMap(custom));
        put("contact-names", "contactListOffline", entryMap(offline));
        put("contact-names", "contactListCustomMatches", customOk);
        put("contact-names", "contactListOfflineFallbackMatches", offlineOk);

        int width = PhoneOverlay.getPhoneWidth();
        int height = PhoneOverlay.getPhoneHeight();
        boolean widthOk = expectNarrow ? width == 144 : width == 270;
        Map<String, Object> geometry = contactListGeometry(custom, offline);
        boolean fit = contactRowsFit(geometry);
        put("contact-names", label + "Width", width);
        put("contact-names", label + "Height", height);
        put("contact-names", label + "Gui", display(Minecraft.getInstance()));
        put("contact-names", label + "RowLayout", geometry);
        put("contact-names", label + "WidthMatches", widthOk);
        put("contact-names", label + "NamesFit", fit);
        put("contact-names", label + "Shot", shotName + ".png");
        put("contact-names", "contactListWidthsMatch",
                widthOk && Boolean.TRUE.equals(scenario("contact-names")
                        .get(expectNarrow ? "wideWidthMatches" : "narrowWidthMatches")));
        put("contact-names", "contactListNamesFit",
                fit && Boolean.TRUE.equals(scenario("contact-names")
                        .get(expectNarrow ? "wideNamesFit" : "narrowNamesFit")));

        mark("contact-names", customOk && offlineOk && widthOk && fit,
                "contact list at phone width " + width + " keeps the custom name and keeps the "
                        + "truncated long name left of the favorability heart");
        requestShot(shotName, "contact-names");
    }

    /** 从实际联系人页复算两行几何；行 Y 走 PhoneList.itemY，名称走同一 PhoneText.truncate。 */
    private static Map<String, Object> contactListGeometry(S2CMaidListPacket.MaidDisplayInfo custom,
                                                           S2CMaidListPacket.MaidDisplayInfo offline) {
        Map<String, Object> geometry = new LinkedHashMap<>();
        try {
            ContactListPage page = PhoneOverlay.getCurrentPage() instanceof ContactListPage p ? p : null;
            if (page == null) {
                geometry.put("pageMissing", true);
                return geometry;
            }
            Font font = Minecraft.getInstance().font;
            int width = PhoneOverlay.getPhoneWidth();
            int height = PhoneOverlay.getPhoneHeight();
            float nameScale = PhoneText.scale(staticFloat(ContactListPage.class, "NAME_SCALE", 1.2F));
            float statusScale = PhoneText.scale(staticFloat(ContactListPage.class, "STATUS_SCALE", 0.7F));
            float favBoxScale = staticFloat(ContactListPage.class, "FAV_BOX_SCALE", 1.6F);
            int favSize = (int) (font.lineHeight * PhoneText.scale(favBoxScale));
            int avatar = invokeInt(page, "avatarSize");
            int rowHeight = invokeInt(page, "itemH");
            int nameX = PhoneText.px(10) + avatar + PhoneText.px(8);
            int favX = width - PhoneText.px(10) - favSize;
            int rightReserve = favSize + PhoneText.px(10) + PhoneText.px(6);
            int nameMaxW = Math.max(0, width - nameX - rightReserve);
            int nameH = PhoneText.height(font, nameScale);
            int statusH = PhoneText.height(font, statusScale);
            List<?> rows = (List<?>) invokeDeclared(page, "buildRows");
            Object list = fieldValue(page, "list");
            geometry.put("width", width);
            geometry.put("height", height);
            geometry.put("display", display(Minecraft.getInstance()));
            geometry.put("avatar", avatar);
            geometry.put("rowHeight", rowHeight);
            geometry.put("nameX", nameX);
            geometry.put("nameMaxWidth", nameMaxW);
            geometry.put("favX", favX);
            geometry.put("favSize", favSize);
            geometry.put("coordinateSpace", "content");
            geometry.put("custom", contactRowGeometry("custom", custom, rows, list, font,
                    nameX, nameScale, statusScale, nameMaxW, nameH, statusH,
                    favX, favSize, rowHeight));
            geometry.put("offline", contactRowGeometry("offline", offline, rows, list, font,
                    nameX, nameScale, statusScale, nameMaxW, nameH, statusH,
                    favX, favSize, rowHeight));
        } catch (Throwable throwable) {
            geometry.put("error", throwable.getClass().getName() + ": " + throwable.getMessage());
        }
        return geometry;
    }

    private static Map<String, Object> contactRowGeometry(
            String role, S2CMaidListPacket.MaidDisplayInfo info, List<?> rows, Object list, Font font,
            int nameX, float nameScale, float statusScale, int nameMaxW, int nameH, int statusH,
            int favX, int favSize, int rowHeight) throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("role", role);
        if (info == null) {
            row.put("present", false);
            return row;
        }
        int index = contactRowIndex(rows, info.stableId());
        int rowY = index < 0 ? -1 : invokeInt(list, "itemY", new Class<?>[]{int.class}, index);
        int centerY = rowY + rowHeight / 2;
        int nameY = centerY - (nameH + statusH) / 2;
        int statusY = nameY + nameH + 1;
        int favY = centerY - favSize / 2;
        String drawnName = PhoneText.truncate(font, info.name(), nameMaxW, nameScale);
        int drawnWidth = PhoneText.width(font, drawnName, nameScale);
        int nameRightEdge = nameX + drawnWidth;
        row.put("present", true);
        row.put("stableId", info.stableId());
        row.put("name", info.name());
        row.put("rowIndex", index);
        row.put("contentRowY", rowY);
        row.put("nameX", nameX);
        row.put("nameY", nameY);
        row.put("statusY", statusY);
        row.put("nameMaxWidth", nameMaxW);
        row.put("drawnName", drawnName);
        row.put("drawnWidth", drawnWidth);
        row.put("nameRightEdge", nameRightEdge);
        row.put("favX", favX);
        row.put("favY", favY);
        row.put("favSize", favSize);
        row.put("gapToFav", favX - nameRightEdge);
        row.put("gapNonNegative", index >= 0 && favX - nameRightEdge >= 0);
        row.put("truncated", !drawnName.equals(info.name()));
        row.put("unchanged", drawnName.equals(info.name()));
        return row;
    }

    private static int contactRowIndex(List<?> rows, String stableId) throws Exception {
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i);
            if (Boolean.TRUE.equals(invokeDeclared(row, "header"))) {
                continue;
            }
            Object maid = invokeDeclared(row, "maid");
            if (maid == null) {
                continue;
            }
            if (stableId.equals(invokeDeclared(maid, "stableId"))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean contactRowsFit(Map<String, Object> geometry) {
        return geometry.get("custom") instanceof Map<?, ?> custom
                && geometry.get("offline") instanceof Map<?, ?> offline
                && Boolean.TRUE.equals(custom.get("gapNonNegative"))
                && Boolean.TRUE.equals(offline.get("gapNonNegative"))
                && Boolean.TRUE.equals(custom.get("unchanged"))
                && Boolean.TRUE.equals(offline.get("truncated"));
    }

    private static float staticFloat(Class<?> type, String name, float fallback) {
        try {
            Object value = staticField(type, name);
            return value instanceof Number number ? number.floatValue() : fallback;
        } catch (Throwable throwable) {
            return fallback;
        }
    }


    private static void openLongNameChat(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        chatB = new ChatPage(stableB, NAME_B);
        PhoneOverlay.pushPage(chatB);
        ticks = 0;
        phase = 35;
    }

    private static void captureLongName(Minecraft mc) {
        ticks++;
        if (ticks < 20 || !uiSettled()) {
            return;
        }
        String shown = chatName(chatB);
        put("contact-names", "chatTitleLongName", shown);
        put("contact-names", "chatLongNameMatches", NAME_B.equals(shown));
        put("contact-names", "chatLongNameUsesStableIdOnlyAsIdentity",
                stableB.equals(chatB.getStableId()) && !stableB.equals(shown));
        mark("contact-names", NAME_B.equals(shown) && stableB.equals(chatB.getStableId()),
                "long contact name is preserved in the chat title; the stableId remains identity");
        requestShot("11-chat-long-name", "contact-names");
        phase = 36;
    }

    private static void reopenCustomChat(Minecraft mc) {
        if (!shotDone) {
            return;
        }
        ChatPage reopened = new ChatPage(stableA, NAME_A);
        chatA = reopened;
        PhoneOverlay.pushPage(reopened);
        ticks = 0;
        phase = 37;
    }

    // ------------------------------------------------------------------
    // DIALING 阶段取消（真实 DIAL + 同一 tick 的真实取消点击）
    // ------------------------------------------------------------------

    private static void prepareDialingCancel(Minecraft mc) {
        ticks++;
        if (ticks < 10 || !uiSettled()) {
            return;
        }
        if (!requireTrackedChat(mc, "dialing-cancel", "dialing_cancel_stale_chat",
                "prepareDialingCancel")) {
            return;
        }
        openAttachmentPanel("dialing-cancel", "openPanelDialingCancel");
        ticks = 0;
        phase = 38;
    }

    private static void openDialingCancelPanel(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (!requireTrackedChat(mc, "dialing-cancel", "dialing_cancel_layout_stale_page",
                "openDialingCancelPanel")) {
            return;
        }
        if (!panelReady(chatA)) {
            if (ticks < PANEL_WAIT_TICKS) return;
            recordPanelLayout("dialing-cancel", "unsettledPanel");
            failDialingCancel(mc, "dialing_cancel_panel_not_open",
                    "tools panel did not open for the DIALING cancel scenario");
            return;
        }
        put("dialing-cancel", "panelOpenBeforeAudioClick", true);
        ticks = 0;
        phase = 39;
    }

    /** Dial and cancel through the same chat tools in a single client tick. */
    private static void clickAudioThenCancel(Minecraft mc) {
        ToolLayout layout = readToolLayout(chatA, "dialing-cancel", "audioTileDialingCancel");
        if (layout == null) {
            failDialingCancel(mc, "dialing_cancel_layout_unreadable",
                    "extraToolLayout reflection failed");
            return;
        }
        dialingCancelDialBefore = dialCount();
        put("dialing-cancel", "dialBefore", dialingCancelDialBefore);
        clickTool("dialing-cancel", layout, 2, "audioTileDialingCancelClick");
        boolean dialing = VoiceCallClient.isActive()
                && VoiceCallClient.substatus() == VoiceCallClient.Substatus.DIALING;
        dialingCancelPhaseCaptured = dialing;
        put("dialing-cancel", "clientStatusBeforeCancel",
                String.valueOf(VoiceCallClient.status()));
        put("dialing-cancel", "clientSubstatusBeforeCancel",
                String.valueOf(VoiceCallClient.substatus()));
        put("dialing-cancel", "dialingPhaseObserved", dialing);
        recordState("dialing-cancel", "dialingBeforeCancel");
        recordDialingCancelServer(mc, "afterDialBeforeCancel");
        boolean clicked = dialing && currentChat() == chatA;
        if (clicked) {
            // The call status can change the target height before the next render.
            clickTool("dialing-cancel", layout, 2, "cancelButton");
        }
        dialingCancelCancelled = clicked && !VoiceCallClient.isActive()
                && VoiceCallClient.substatus() == VoiceCallClient.Substatus.ENDED;
        put("dialing-cancel", "cancelClicked", clicked);
        put("dialing-cancel", "clientInactiveAfterCancel", !VoiceCallClient.isActive());
        put("dialing-cancel", "clientSubstatusAfterCancel",
                String.valueOf(VoiceCallClient.substatus()));
        recordState("dialing-cancel", "afterCancelClick");
        recordDialingCancelServer(mc, "afterCancelClick");
        if (!dialing) {
            failDialingCancel(mc, "dialing_phase_not_captured",
                    "audio click did not leave the client in DIALING before the cancel click; "
                            + "status=" + VoiceCallClient.status());
            return;
        }
        if (!clicked || !dialingCancelCancelled) {
            failDialingCancel(mc, "dialing_cancel_click_failed",
                    "cancel button click did not end the DIALING client");
            return;
        }
        ticks = 0;
        phase = 40;
    }

    /**
     * 只从客户端真实通道读取服务端 S2C 回包，不靠 tick 轮询猜测瞬时服务端会话。
     * 取消 nonce 要等 DIAL 出站后才知道，因此观察器先记下全部 STATE/ERROR，
     * 这里再按取消 nonce 找出真实 ACCEPTED，并对应客户端补发的 HANGUP。
     */
    private static void collectDialingCancelWire() {
        if (dialingCancelNonce == null) {
            return;
        }
        if (!dialingCancelWireAccepted && dialingCancelWireErrorCode == null) {
            for (InboundObservation observation : inboundObservations()) {
                if (!dialingCancelNonce.equals(observation.dialNonce())) {
                    continue;
                }
                if (observation.errorCode() != null) {
                    dialingCancelWireErrorCode = observation.errorCode();
                    put("dialing-cancel", "wireRejectedErrorCode", dialingCancelWireErrorCode);
                    put("dialing-cancel", "wireRejectedCallId", observation.callId());
                    recordState("dialing-cancel", "wireRejected");
                    break;
                }
                if (observation.callId() != null) {
                    dialingCancelWireAccepted = true;
                    dialingCancelWireCallId = observation.callId();
                    dialingCancelWirePhase = observation.phase();
                    put("dialing-cancel", "wireAccepted", true);
                    put("dialing-cancel", "wireAcceptedCallId", dialingCancelWireCallId);
                    put("dialing-cancel", "wireAcceptedPhase", dialingCancelWirePhase);
                    put("dialing-cancel", "wireAcceptedDialNonce", observation.dialNonce());
                    recordState("dialing-cancel", "wireAccepted");
                    break;
                }
            }
        }
        if (dialingCancelWireCallId == null) {
            return;
        }
        int count = 0;
        String lastCallId = null;
        long lastAtMillis = -1L;
        for (HangupObservation observation : hangupObservations()) {
            if (!dialingCancelNonce.equals(observation.dialNonce())
                    || !dialingCancelWireCallId.equals(observation.callId())) {
                continue;
            }
            count++;
            lastCallId = observation.callId();
            lastAtMillis = observation.atMillis();
        }
        dialingCancelWireHangupCount = count;
        if (count > 0 && !dialingCancelWireHangupObserved) {
            dialingCancelWireHangupObserved = true;
            dialingCancelWireHangupCallId = lastCallId;
            dialingCancelWireCallIdMatches = dialingCancelWireCallId.equals(lastCallId);
            put("dialing-cancel", "wireHangupObserved", true);
            put("dialing-cancel", "wireHangupCallId", dialingCancelWireHangupCallId);
            put("dialing-cancel", "wireHangupMatchesAcceptedCallId",
                    dialingCancelWireCallIdMatches);
            put("dialing-cancel", "wireHangupObservedAtMillis", lastAtMillis);
            recordState("dialing-cancel", "wireHangupResent");
        }
    }

    private static void waitDialingCancelCleanup(Minecraft mc) {
        ticks++;
        if (VoiceCallClient.isActive()) {
            dialingCancelClientStayedInactive = false;
        }
        if (dialingCancelNonce == null && dialingCancelDialBefore >= 0) {
            List<DialObservation> window = dialsBetween(dialingCancelDialBefore, dialCount());
            if (!window.isEmpty()) {
                dialingCancelDialDelta = window.size();
                dialingCancelDialTargetMatches = window.size() == 1
                        && stableA.equals(window.get(0).maidStableId());
                dialingCancelNonce = window.get(0).dialNonce();
                put("dialing-cancel", "dialCountAfterAudioClick", dialCount());
                put("dialing-cancel", "dialDeltaAfterAudioClick", dialingCancelDialDelta);
                put("dialing-cancel", "dialNonce", dialingCancelNonce);
                put("dialing-cancel", "dialMaidStableId", window.get(0).maidStableId());
            }
        }
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        if (count > dialingCancelServerPeakCount) {
            dialingCancelServerPeakCount = count;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        if (info != null && dialingCancelServerCallId == null) {
            dialingCancelServerCallId = info.callId();
            dialingCancelServerPhase = String.valueOf(info.phase());
            put("dialing-cancel", "serverCallIdAfterAccept", dialingCancelServerCallId);
            put("dialing-cancel", "serverPhaseAfterAccept", dialingCancelServerPhase);
        }
        collectDialingCancelWire();
        boolean clean = count == 0 && !VoiceCallClient.isActive();
        boolean rejected = dialingCancelWireErrorCode != null;
        boolean accepted = dialingCancelWireAccepted;
        boolean hangupObserved = dialingCancelWireHangupObserved;
        // 迟到的 ACCEPTED 可能短于一次 tick 轮询；以通道回包和补发 HANGUP 为准，
        // 但仍要求轮询到的服务端计数归零，再运行原有真实重拨。
        boolean settled = rejected ? clean : (accepted && hangupObserved && clean);
        if (settled) {
            dialingCancelServerZeroTicks++;
        } else {
            dialingCancelServerZeroTicks = 0;
        }
        if (ticks < 200 && !(rejected && clean)
                && !(accepted && hangupObserved && dialingCancelServerZeroTicks >= 4)) {
            return;
        }
        dialingCancelServerFinalCount = count;
        put("dialing-cancel", "serverPeakCallCount", dialingCancelServerPeakCount);
        put("dialing-cancel", "polledServerPeakCallCount", dialingCancelServerPeakCount);
        put("dialing-cancel", "serverFinalCallCount", dialingCancelServerFinalCount);
        put("dialing-cancel", "clientActiveAfterCleanup", VoiceCallClient.isActive());
        put("dialing-cancel", "clientStayedInactiveAfterCancel",
                dialingCancelClientStayedInactive);
        put("dialing-cancel", "wireHangupCount", dialingCancelWireHangupCount);
        recordState("dialing-cancel", "afterServerCleanup");
        recordDialingCancelServer(mc, "afterServerCleanup");
        if (dialingCancelNonce == null) {
            failDialingCancel(mc, "dial_nonce_missing",
                    "outbound DIAL observer did not record the cancel-scenario DIAL");
            return;
        }
        if (dialingCancelWireErrorCode != null) {
            failDialingCancel(mc, "server_rejected_dial",
                    "server returned real ERROR " + dialingCancelWireErrorCode
                            + " for the canceled nonce; client stayed inactive="
                            + !VoiceCallClient.isActive() + "; serverCallCount=" + count);
            return;
        }
        if (!dialingCancelWireAccepted) {
            failDialingCancel(mc, "server_accepted_not_observed",
                    "client channel observed no real server STATE for the canceled nonce "
                            + "before timeout; polled peak call count="
                            + dialingCancelServerPeakCount);
            return;
        }
        if (!dialingCancelWireHangupObserved) {
            failDialingCancel(mc, "late_accepted_hangup_not_observed",
                    "server ACCEPTED callId=" + dialingCancelWireCallId
                            + " was observed but the client did not re-send a matching HANGUP");
            return;
        }
        if (!dialingCancelClientStayedInactive || VoiceCallClient.isActive()) {
            failDialingCancel(mc, "client_revived_canceled_call",
                    "client became active again after the DIALING cancel");
            return;
        }
        if (dialingCancelServerFinalCount != 0) {
            failDialingCancel(mc, "server_call_not_cleared",
                    "server still had " + dialingCancelServerFinalCount + " call(s) after cleanup");
            return;
        }
        ticks = 0;
        phase = 41;
    }

    private static void redialAfterCancel(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (VoiceCallClient.isActive()) {
            failDialingCancel(mc, "client_active_before_redial",
                    "canceled call did not stay inactive before the redial click");
            return;
        }
        dialingCancelRedialDialBefore = dialCount();
        put("dialing-cancel", "redialDialCountBefore", dialingCancelRedialDialBefore);
        boolean clicked = clickChatCallTool("dialing-cancel", "redialButton");
        put("dialing-cancel", "redialClicked", clicked);
        put("dialing-cancel", "redialClientSubstatus",
                String.valueOf(VoiceCallClient.substatus()));
        recordState("dialing-cancel", "afterRedialClick");
        if (!clicked || !VoiceCallClient.isActive()) {
            failDialingCancel(mc, "redial_click_failed",
                    "the real DIAL button click did not start a new dial");
            return;
        }
        ticks = 0;
        phase = 42;
    }

    private static void waitRedialAccepted(Minecraft mc) {
        ticks++;
        if (dialingCancelRedialNonce == null && dialingCancelRedialDialBefore >= 0) {
            List<DialObservation> window =
                    dialsBetween(dialingCancelRedialDialBefore, dialCount());
            if (!window.isEmpty()) {
                dialingCancelRedialDialDelta = window.size();
                dialingCancelRedialTargetMatches = window.size() == 1
                        && stableA.equals(window.get(0).maidStableId());
                dialingCancelRedialNonce = window.get(0).dialNonce();
                put("dialing-cancel", "redialDialDelta", dialingCancelRedialDialDelta);
                put("dialing-cancel", "redialDialNonce", dialingCancelRedialNonce);
                put("dialing-cancel", "redialDialMaidStableId",
                        window.get(0).maidStableId());
            }
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        boolean accepted = VoiceCallClient.isActive() && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING
                && stableA.equals(info.maidStableId());
        if (accepted && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && page.isVoiceCall() && stableA.equals(page.callMaidId())) {
            clickBack("dialing-cancel", "redialBackToChat");
            dialingCancelRedialAccepted = true;
            dialingCancelRedialCallId = info.callId();
            put("dialing-cancel", "redialCallId", dialingCancelRedialCallId);
            put("dialing-cancel", "redialServerCallCount",
                    VoiceCallSmokeBackend.serverCallCount(server));
            put("dialing-cancel", "redialServerPhase", String.valueOf(info.phase()));
            recordState("dialing-cancel", "redialAccepted");
            ticks = 0;
            phase = 43;
            return;
        }
        if (ticks > 200) {
            failDialingCancel(mc, "redial_not_accepted",
                    "the real DIAL button click did not reach LISTENING before timeout");
        }
    }

    private static void hangupRedial(Minecraft mc) {
        ticks++;
        if (ticks < 4) {
            return;
        }
        if (ticks == 4) put("dialing-cancel","originalClickSettled",uiSettled());
        if ((!uiSettled() || !panelReady(chatA)) && ticks < 80) return;
        put("dialing-cancel","hangupTick",ticks);
        boolean clicked = clickChatCallTool("dialing-cancel", "redialHangupButton");
        put("dialing-cancel", "redialHangupClicked", clicked);
        ticks = 0;
        phase = 44;
    }

    private static void waitRedialHangup(Minecraft mc) {
        ticks++;
        boolean inactive = !VoiceCallClient.isActive();
        int count = VoiceCallSmokeBackend.serverCallCount(server);
        if ((!inactive || count != 0) && ticks < 120) {
            return;
        }
        dialingCancelRedialClean = inactive && count == 0;
        put("dialing-cancel", "redialServerCallCountAfterHangup", count);
        put("dialing-cancel", "redialClientInactiveAfterHangup", inactive);
        recordState("dialing-cancel", "redialHangup");
        boolean nonceDiffers = dialingCancelNonce != null
                && dialingCancelRedialNonce != null
                && !dialingCancelNonce.equals(dialingCancelRedialNonce);
        boolean callIdsDiffer = dialingCancelWireCallId != null
                && dialingCancelRedialCallId != null
                && !dialingCancelWireCallId.equals(dialingCancelRedialCallId);
        boolean firstDialObserved = dialingCancelDialDelta == 1
                && dialingCancelDialTargetMatches;
        boolean redialDialObserved = dialingCancelRedialDialDelta == 1
                && dialingCancelRedialTargetMatches;
        boolean wireHangupExactlyOnce = dialingCancelWireHangupCount == 1;
        boolean ok = dialingCancelPhaseCaptured && firstDialObserved
                && dialingCancelWireAccepted && dialingCancelWireCallId != null
                && dialingCancelWireHangupObserved && dialingCancelWireCallIdMatches
                && wireHangupExactlyOnce
                && dialingCancelServerFinalCount == 0
                && dialingCancelClientStayedInactive
                && nonceDiffers && callIdsDiffer && redialDialObserved
                && dialingCancelRedialAccepted && dialingCancelRedialCallId != null
                && dialingCancelRedialClean;
        put("dialing-cancel", "canceledAndRedialNoncesDiffer", nonceDiffers);
        put("dialing-cancel", "canceledAndRedialCallIdsDiffer", callIdsDiffer);
        put("dialing-cancel", "wireHangupExactlyOnce", wireHangupExactlyOnce);
        put("dialing-cancel", "firstDialObserved", firstDialObserved);
        put("dialing-cancel", "redialDialObserved", redialDialObserved);
        mark("dialing-cancel", ok,
                "same-tick real audio-tile click sent DIAL nonce=" + dialingCancelNonce
                        + " and entered DIALING; the real cancel button ended it before the "
                        + "reply; the real client channel observed server ACCEPTED callId="
                        + dialingCancelWireCallId + " (phase=" + dialingCancelWirePhase
                        + ") and the client re-sent exactly one HANGUP for that callId="
                        + dialingCancelWireHangupCallId + " (count="
                        + dialingCancelWireHangupCount + "); server final calls="
                        + dialingCancelServerFinalCount
                        + "; client stayed inactive=" + dialingCancelClientStayedInactive
                        + "; a second real DIAL button click (nonce="
                        + dialingCancelRedialNonce + ") reached LISTENING with independent "
                        + "callId=" + dialingCancelRedialCallId + " and was hung up cleanly="
                        + dialingCancelRedialClean);
        if (!ok) {
            scenario("dialing-cancel").put("blocked", true);
        }
        clickBack("dialing-cancel", "backToChatAfterDialingCancel");
        ticks = 0;
        phase = 45;
    }

    private static void returnToChatAfterCancel(Minecraft mc) {
        ticks++;
        if (!(PhoneOverlay.getCurrentPage() instanceof ChatPage)) {
            if (ticks < 40) {
                return;
            }
            ChatPage fallback = new ChatPage(stableA, NAME_A);
            chatA = fallback;
            PhoneOverlay.pushPage(fallback);
        } else {
            chatA = currentChat();
        }
        put("dialing-cancel", "returnedToChat", PhoneOverlay.getCurrentPage() instanceof ChatPage);
        ticks = 0;
        phase = 46;
    }

    private static boolean clickChatCallTool(String scenarioId, String label) {
        ChatPage page = currentChat();
        if (!panelReady(page)) return false;
        ToolLayout layout = readToolLayout(page, scenarioId, label);
        if (layout == null) return false;
        clickTool(scenarioId, layout, 2, label);
        return true;
    }

    private static void failDialingCancel(Minecraft mc, String reason, String detail) {
        Map<String, Object> scenario = scenario("dialing-cancel");
        scenario.put("ok", false);
        scenario.put("blocked", true);
        scenario.put("note", "dialing-cancel could not complete: " + reason + ": " + detail);
        put("dialing-cancel", "failureReason", reason);
        put("dialing-cancel", "failureDetail", detail);
        recordState("dialing-cancel", "failure");
        try {
            VoiceCallClient.hangup();
        } catch (Throwable ignored) {
            // 清理动作不改变 dialing-cancel 的失败记录。
        }
        ChatPage active = currentChat();
        if (active == null) {
            ChatPage fallback = new ChatPage(stableA, NAME_A);
            chatA = fallback;
            PhoneOverlay.pushPage(fallback);
        } else {
            chatA = active;
        }
        ticks = 0;
        phase = 46;
    }

    private static void finalizeScenarios(Minecraft mc) {
        ticks++;
        if (ticks < 20 || !uiSettled()) {
            return;
        }
        ChatPage current = currentChat();
        String reopenedName = current == null ? "" : chatName(current);
        put("contact-names", "crossSessionCustomName", reopenedName);
        put("contact-names", "crossSessionMatches", NAME_A.equals(reopenedName));
        put("contact-names", "crossSessionStableId",
                current == null ? null : current.getStableId());
        boolean namesOk = Boolean.TRUE.equals(scenario("contact-names").get("contactListCustomMatches"))
                && Boolean.TRUE.equals(scenario("contact-names")
                .get("contactListOfflineFallbackMatches"))
                && Boolean.TRUE.equals(scenario("contact-names").get("contactListWidthsMatch"))
                && Boolean.TRUE.equals(scenario("contact-names").get("contactListNamesFit"))
                && Boolean.TRUE.equals(scenario("contact-names").get("chatLongNameMatches"))
                && Boolean.TRUE.equals(scenario("contact-names").get("hudNameMatchesCustom"))
                && NAME_A.equals(reopenedName);
        mark("contact-names", namesOk,
                "contact list at widths " + scenario("contact-names").get("narrowWidth")
                        + "/" + scenario("contact-names").get("wideWidth")
                        + " truncates the long name before the favorability heart; chat title "
                        + "and HUD agree on the display name; reopening the custom contact still shows "
                        + reopenedName);
        // 到期探针与 UI 并行，退出前等待真实服务端事件。
        if (!bubbleExpiryComplete) return;
        groupSelfie = new GroupSelfieAcceptance(server, current, stableA, outputDirectory());
        phase = 49;
    }

    // ------------------------------------------------------------------
    // 场景动作
    // ------------------------------------------------------------------

    /**
     * 打开当前聊天页的附件栏；返回 false 仅表示没有可点击的被跟踪 ChatPage。
     * 是否真的打开由调用方在等待后通过 {@link #panelOpen(ChatPage)} 核对。
     */
    private static boolean openAttachmentPanel(String scenarioId, String label) {
        ChatPage page = currentChat();
        if (page == null) {
            mark(scenarioId, false, "openAttachmentPanel called without a ChatPage");
            return false;
        }
        if (panelOpen(page)) {
            return true;
        }
        int width = PhoneOverlay.getPhoneWidth();
        int slot = Math.max(1, width / 5);
        double x = 4 * slot + slot / 2.0;
        double y = PhoneOverlay.getPhoneHeight() - 3.0;
        panelClickFrame = renderedFrames;
        recordClick(scenarioId, label, x, y);
        clickContent(x, y);
        return true;
    }

    private static void recordPanelLayout(String scenarioId, String label) {
        try {
            Object layout = invokeDeclared(chatA, "extraToolLayout");
            put(scenarioId, label, Map.of(
                    "targetIcon", fieldValue(chatA, "extPanelIcon"),
                    "drawnIcon", fieldValue(chatA, "drawnPanelIcon"),
                    "drawnHeight", fieldValue(chatA, "drawnPanelHeight"),
                    "targetHeight", invokeInt(chatA, "targetPanelHeight"),
                    "tweenActive", fieldValue(chatA, "panelTween") != null,
                    "cols", ((Number) fieldValue(layout, "cols")).intValue(),
                    "rows", ((Number) fieldValue(layout, "rows")).intValue(),
                    "tileS", ((Number) fieldValue(layout, "tileS")).intValue(),
                    "panelTop", invokeInt(chatA, "panelTop", new Class<?>[]{int.class}, 0),
                    "panelBottom", invokeInt(chatA, "extBarTop", new Class<?>[]{int.class}, 0)));
        } catch (Throwable throwable) {
            error("recordPanelLayout", throwable);
        }
    }

    private static void clickTool(String scenarioId, ToolLayout layout, int index, String label) {
        double x = layout.tileCenterX(index);
        double y = layout.tileCenterY(index);
        int hit = invokeInt(currentChat(), "hitExtraTool", new Class<?>[]{double.class, double.class}, x, y);
        if (hit != index) {
            put(scenarioId, label + "UnexpectedToolHit", hit);
            throw new IllegalStateException(label + " expected tool " + index + " at " + x + "," + y + ", hit " + hit);
        }
        recordClick(scenarioId, label, x, y);
        clickContent(x, y);
    }

    private static void clickBack(String scenarioId, String label) {
        double x = 30.0;
        double y = 40.0;
        recordClick(scenarioId, label, x, y);
        double localY = y + PhoneOverlay.getStatusBarHeight();
        PhoneOverlay.handlePhoneLocalMouse(x, localY, GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, localY, GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                GLFW.GLFW_RELEASE);
    }

    static void clickContent(double contentX, double contentY) {
        clickPhoneLocal(contentX, contentY + PhoneOverlay.getStatusBarHeight());
    }

    static void clickPhoneLocal(double contentX, double localY) {
        PhoneOverlay.handlePhoneLocalMouse(contentX, localY, GLFW.GLFW_MOUSE_BUTTON_LEFT,
                GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(contentX, localY, GLFW.GLFW_MOUSE_BUTTON_LEFT,
                GLFW.GLFW_RELEASE);
    }

    private static boolean panelReady(ChatPage page) {
        if (page != currentChat() || !panelOpen(page) || renderedFrames <= panelClickFrame) return false;
        int targetHeight = invokeInt(page, "targetPanelHeight");
        try {
            return targetHeight > 0 && fieldValue(page, "panelTween") == null
                    && Integer.valueOf(4).equals(fieldValue(page, "drawnPanelIcon"))
                    && Integer.valueOf(targetHeight).equals(fieldValue(page, "drawnPanelHeight"));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to read drawn tools panel", exception);
        }
    }

    private static boolean panelOpen(ChatPage page) {
        if (page == null) {
            return false;
        }
        try {
            return Integer.valueOf(4).equals(fieldValue(page, "extPanelIcon"));
        } catch (Throwable throwable) {
            error("panelOpen", throwable);
            return false;
        }
    }

    private static ChatPage currentChat() {
        return PhoneOverlay.getCurrentPage() instanceof ChatPage page ? page : null;
    }

    /**
     * 布局读取、点击和状态断言前核对当前活动页就是被跟踪的 {@link #chatA} 实例。
     * 仅检查 instanceof 会把已出栈或旧页面也算通过，首轮窄屏正是因此误读旧页面。
     */
    private static boolean requireTrackedChat(Minecraft mc, String scenarioId, String reason,
                                              String label) {
        ChatPage active = currentChat();
        boolean tracked = active != null && active == chatA;
        put(scenarioId, label + "ActivePageIsTracked", tracked);
        if (tracked) {
            return true;
        }
        abortRemaining(mc, reason, label + ": expected active page == tracked chatA instance; "
                + "currentPage=" + PhoneOverlay.getCurrentPage() + "; sameInstance=" + tracked);
        return false;
    }

    // ------------------------------------------------------------------
    // 布局读取（只定位鼠标，不调用私有命中）
    // ------------------------------------------------------------------

    private static final class ToolLayout {
        final int padX;
        final int padY;
        final int gap;
        final int tileS;
        final int cols;
        final int rows;
        final int rowStep;
        final int panelTop;
        final int extBarTop;
        final int phoneWidth;

        private ToolLayout(int padX, int padY, int gap, int tileS, int cols, int rows,
                           int rowStep, int panelTop, int extBarTop, int phoneWidth) {
            this.padX = padX;
            this.padY = padY;
            this.gap = gap;
            this.tileS = tileS;
            this.cols = cols;
            this.rows = rows;
            this.rowStep = rowStep;
            this.panelTop = panelTop;
            this.extBarTop = extBarTop;
            this.phoneWidth = phoneWidth;
        }

        double tileCenterX(int index) {
            return padX + (index % cols) * (tileS + gap) + tileS / 2.0;
        }

        double tileCenterY(int index) {
            return panelTop + padY + (index / cols) * rowStep + tileS / 2.0;
        }

        boolean tileInside(int index) {
            double cx = tileCenterX(index);
            double cy = tileCenterY(index);
            return cx - tileS / 2.0 >= 0
                    && cx + tileS / 2.0 <= phoneWidth
                    && cy - tileS / 2.0 >= panelTop
                    && cy + tileS / 2.0 <= extBarTop;
        }
    }

    private static ToolLayout readToolLayout(ChatPage page, String scenarioId, String label) {
        try {
            Object layout = invokeDeclared(page, "extraToolLayout");
            int padX = ((Number) fieldValue(layout, "padX")).intValue();
            int padY = ((Number) fieldValue(layout, "padY")).intValue();
            int gap = ((Number) fieldValue(layout, "gap")).intValue();
            int tileS = ((Number) fieldValue(layout, "tileS")).intValue();
            int cols = ((Number) fieldValue(layout, "cols")).intValue();
            int rows = ((Number) fieldValue(layout, "rows")).intValue();
            int rowStep = invokeInt(layout, "rowStep");
            int panelTop = invokeInt(page, "panelTop", new Class<?>[]{int.class}, 0);
            int extBarTop = invokeInt(page, "extBarTop", new Class<?>[]{int.class}, 0);
            int phoneWidth = PhoneOverlay.getPhoneWidth();
            ToolLayout result = new ToolLayout(padX, padY, gap, tileS, cols, rows, rowStep,
                    panelTop, extBarTop, phoneWidth);
            put(scenarioId, label + "Layout", Map.of(
                    "padX", padX, "padY", padY, "gap", gap, "tileS", tileS,
                    "cols", cols, "rows", rows, "rowStep", rowStep,
                    "panelTop", panelTop, "panelBottom", extBarTop, "phoneWidth", phoneWidth));
            return result;
        } catch (Throwable throwable) {
            error("readToolLayout", throwable);
            put(scenarioId, label + "LayoutError", throwable.getClass().getName());
            return null;
        }
    }

    private static void recordExtraToolTable() {
        try {
            Field field = ChatPage.class.getDeclaredField("EXTRA_TOOL_LABELS");
            field.setAccessible(true);
            Object value = field.get(null);
            if (value instanceof String[] tools) {
                List<Map<String, Object>> list = new ArrayList<>();
                for (int i = 0; i < tools.length; i++) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("index", i);
                    entry.put("nameKey", tools[i]);
                    list.add(entry);
                }
                boolean sameLevel = tools.length >= 4
                        && FILE_TRANSFER_KEY.equals(tools[0])
                        && AUDIO_CALL_KEY.equals(tools[2])
                        && VIDEO_CALL_KEY.equals(tools[3]);
                put("attachment-audio", "extraTools", list);
                put("attachment-audio", "audioUsesSameToolGrid", sameLevel);
                put("attachment-video", "extraTools", list);
                put("attachment-video", "videoUsesSameToolGrid", sameLevel);
            }
        } catch (Throwable throwable) {
            error("recordExtraToolTable", throwable);
        }
    }

    static void recordClick(String scenarioId, String label, double contentX,
                                    double contentY) {
        Map<String, Object> click = new LinkedHashMap<>();
        click.put("label", label);
        click.put("contentX", contentX);
        click.put("contentY", contentY);
        click.put("statusBarHeight", PhoneOverlay.getStatusBarHeight());
        click.put("localX", contentX);
        click.put("localY", contentY + PhoneOverlay.getStatusBarHeight());
        click.put("phoneX", PhoneOverlay.getPhoneX());
        click.put("phoneY", PhoneOverlay.getPhoneY());
        click.put("renderedPhoneY", staticInt(PhoneOverlay.class, "renderedPhoneY"));
        click.put("screenX", contentX + PhoneOverlay.getPhoneX());
        click.put("screenY", contentY + PhoneOverlay.getStatusBarHeight()
                + staticInt(PhoneOverlay.class, "renderedPhoneY"));
        click.put("button", "left");
        click.put("events", List.of("press", "release"));
        clicks(scenarioId).add(click);
    }

    private static int clickCount(String scenarioId) {
        Object value = scenario(scenarioId).get("clicks");
        return value instanceof List<?> list ? list.size() : 0;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> clicks(String scenarioId) {
        Map<String, Object> scenario = scenario(scenarioId);
        Object value = scenario.get("clicks");
        if (value instanceof List<?>) {
            return (List<Map<String, Object>>) value;
        }
        List<Map<String, Object>> list = new ArrayList<>();
        scenario.put("clicks", list);
        return list;
    }

    // ------------------------------------------------------------------
    // 服务端准备 / 回环探针
    // ------------------------------------------------------------------

    private static void setupServer(MinecraftServer current, ServerPlayer player) {
        VoiceCallSmokeBackend.installFakeCredentials();
        serverCredentialReady = VoiceCallSmokeBackend.trueCheck("fakeCredentialInjected");
        ServerLevel level = player.serverLevel();
        long gameTime = level.getGameTime();
        String dimension = level.dimension().location().toString();
        String owner = player.getUUID().toString();

        EntityMaid probe = new EntityMaid(level);
        probe.setPos(player.getX() + 1.0D, player.getY(), player.getZ() + 1.0D);
        probe.setTame(true, true);
        probe.setOwnerUUID(player.getUUID());
        probe.setNoAi(true);
        level.addFreshEntity(probe);
        baubleProbeMaid = probe;
        baubleProbeId = probe.getId();

        EntityMaid bubbleProbe = new EntityMaid(level);
        bubbleProbe.setPos(player.getX() + 1.0D, player.getY(), player.getZ() - 1.0D);
        bubbleProbe.setNoAi(true);
        if (!level.addFreshEntity(bubbleProbe)) {
            throw new IllegalStateException("bubble probe could not be loaded");
        }
        bubbleStart(current, bubbleProbe);

        EntityMaid maid = new EntityMaid(level);
        maid.setPos(player.getX() + 2.0D, player.getY(), player.getZ() + 1.0D);
        maid.setTame(true, true);
        maid.setOwnerUUID(player.getUUID());
        maid.setPersistenceRequired();
        maid.setCustomName(Component.literal(NAME_A));
        maid.setCustomNameVisible(false);
        level.addFreshEntity(maid);
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        maid.getAiChatManager().llmSite = "aliyun";
        stableA = MaidStableIdHelper.getOrCreateStableId(maid);
        if (stableA == null || stableA.isBlank()) {
            throw new IllegalStateException("isolated contact stableId is blank");
        }

        MaidContactBook book = MaidContactBook.get(current);
        book.markOnline(stableA, NAME_A, dimension, gameTime, owner);

        // 第二个联系人不生成实体：联系人簿中的离线条目即可覆盖离线回退与长名显示。
        stableB = MaidStableIdHelper.generate();
        book.getOrCreateEntry(stableB, NAME_B, owner);
        book.markOffline(stableB, gameTime);
        contactsCreated = true;

        put("attachment-audio", "isolatedContact", NAME_A);
        put("attachment-audio", "isolatedStableId", stableA);
        put("contact-names", "offlineContact", NAME_B);
        put("contact-names", "offlineStableId", stableB);
        put("contact-names", "credentialAdapterReady", serverCredentialReady);
    }

    private static VoiceCallSmokeBackend.CallInfo serverCallInfo(Minecraft mc) {
        if (server == null || mc.player == null) {
            return null;
        }
        return VoiceCallSmokeBackend.callInfo(server, mc.player.getUUID());
    }

    private static void recordDial(String scenarioId, String label, String callId, int count) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("label", label);
        entry.put("callId", callId);
        entry.put("serverCallCount", count);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) scenario(scenarioId)
                .computeIfAbsent("dialRecords", ignored -> new ArrayList<Map<String, Object>>());
        list.add(entry);
    }

    private static void recordState(String scenarioId, String label) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("label", label);
        state.put("clientActive", VoiceCallClient.isActive());
        state.put("clientStatusKey", VoiceCallClient.statusKey());
        state.put("clientSubstatus", String.valueOf(VoiceCallClient.substatus()));
        state.put("clientErrorKey", VoiceCallClient.errorKey());
        state.put("clientMaidId", VoiceCallClient.snapshot().maidId());
        state.put("clientDisplayName", VoiceCallClient.snapshot().displayName());
        state.put("serverCallCount", server == null ? -1
                : VoiceCallSmokeBackend.serverCallCount(server));
        state.put("elapsedMillis", elapsedMs());
        TRANSITIONS.add(state);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) scenario(scenarioId)
                .computeIfAbsent("transitions", ignored -> new ArrayList<Map<String, Object>>());
        list.add(state);
    }

    /** DIALING 取消前后各记录一次真实服务端会话，而不只记录调用数量。 */
    private static void recordDialingCancelServer(Minecraft mc, String label) {
        Map<String, Object> session = new LinkedHashMap<>();
        session.put("label", label);
        session.put("serverCallCount", server == null ? -1
                : VoiceCallSmokeBackend.serverCallCount(server));
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo(mc);
        session.put("serverCallId", info == null ? null : info.callId());
        session.put("serverMaidStableId", info == null ? null : info.maidStableId());
        session.put("serverPhase", info == null ? null : String.valueOf(info.phase()));
        session.put("elapsedMillis", elapsedMs());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) scenario("dialing-cancel")
                .computeIfAbsent("serverSessions",
                        ignored -> new ArrayList<Map<String, Object>>());
        list.add(session);
    }

    static Map<String, Object> display(Minecraft mc) {
        Map<String, Object> display = new LinkedHashMap<>();
        display.put("windowWidth", mc.getWindow().getWidth());
        display.put("windowHeight", mc.getWindow().getHeight());
        display.put("guiScaledWidth", mc.getWindow().getGuiScaledWidth());
        display.put("guiScaledHeight", mc.getWindow().getGuiScaledHeight());
        display.put("guiScale", mc.options.guiScale().get());
        display.put("fov", mc.options.fov().get());
        display.put("pitch", mc.player == null ? null : mc.player.getXRot());
        return display;
    }

    private static S2CMaidListPacket.MaidDisplayInfo listEntry(String stableId) {
        for (S2CMaidListPacket.MaidDisplayInfo info : MaidListCache.getList()) {
            if (info != null && stableId.equals(info.stableId())) {
                return info;
            }
        }
        return null;
    }

    private static Map<String, Object> entryMap(S2CMaidListPacket.MaidDisplayInfo info) {
        if (info == null) {
            return Map.of("present", false);
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("present", true);
        map.put("stableId", info.stableId());
        map.put("name", info.name());
        map.put("status", info.status() == null ? null : info.status().name());
        map.put("modelId", info.modelId());
        return map;
    }

    // ------------------------------------------------------------------
    // 截图
    // ------------------------------------------------------------------

    static void requestShot(String name, String scenarioId) {
        shotName = name;
        shotScenario = scenarioId;
        shotPending = true;
        shotDone = false;
    }

    static boolean captureAnimationShot(String name, String scenarioId, String additionalScenario,
                                        Runnable onWritten) {
        return captureAnimationShot(name, scenarioId, additionalScenario, onWritten, null);
    }

    static boolean captureAnimationShot(String name, String scenarioId, String additionalScenario,
                                        Runnable onWritten, Consumer<String> onFailure) {
        AnimationShot shot = new AnimationShot(outputDirectory().resolve(name + ".png"),
                scenarioId, additionalScenario, onWritten, onFailure);
        ANIMATION_SHOTS.add(shot);
        try {
            shot.image = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget());
            if (shot.image == null) {
                shot.result = "Screenshot.takeScreenshot returned null";
                return false;
            }
            ANIMATION_ENCODER.execute(shot);
            animationQueuePeak = Math.max(animationQueuePeak, ANIMATION_ENCODER.getQueue().size());
            return true;
        } catch (RejectedExecutionException exception) {
            animationRejected++;
            shot.discard("animation screenshot queue full or closed");
        } catch (Throwable throwable) {
            error("screenshot:" + name, throwable);
            shot.discard("animation screenshot readback failed: " + throwable);
        }
        return false;
    }

    private static final class AnimationShot implements Runnable {
        private final Path path;
        private final String scenarioId;
        private final String additionalScenario;
        private final Runnable onWritten;
        private final Consumer<String> onFailure;
        private NativeImage image;
        private boolean encoded;
        private volatile String result;

        private AnimationShot(Path path, String scenarioId, String additionalScenario, Runnable onWritten,
                              Consumer<String> onFailure) {
            this.path = path;
            this.scenarioId = scenarioId;
            this.additionalScenario = additionalScenario;
            this.onWritten = onWritten;
            this.onFailure = onFailure;
        }

        @Override
        public void run() {
            String failure = "";
            try (NativeImage frame = image) {
                Files.createDirectories(path.getParent());
                frame.writeToFile(path.toFile());
                if (!Files.isRegularFile(path) || Files.size(path) == 0L) {
                    failure = "animation screenshot missing or empty after write";
                }
            } catch (Throwable throwable) {
                failure = "animation screenshot write failed: " + throwable;
            } finally {
                image = null;
            }
            encoded = true;
            result = failure;
        }

        private void discard(String reason) {
            if (image != null) {
                image.close();
                image = null;
            }
            result = reason;
        }

        private void register(String id, String filename, String failure) {
            if (failure.isEmpty()) {
                addEvidence(id, filename);
            } else {
                markAnimationShotFailure(id, filename, failure);
            }
        }
    }

    static void markAnimationShotFailure(String id, String filename, String failure) {
        put(id, "screenshotError:" + filename, failure);
        put(id, "ok", false);
        scenario(id).remove("blocked");
    }

    private static boolean animationEncoderDrained() {
        // A published result follows the write and release of the native image.
        for (AnimationShot shot : ANIMATION_SHOTS) {
            if (shot.result == null) {
                animationDrainPending = true;
                return false;
            }
        }
        animationDrainPending = false;
        return true;
    }

    private static void finishAnimationShots() {
        ANIMATION_ENCODER.shutdown();
        String incomplete = "animation screenshot encoder timed out";
        if (animationDrainTimedOut) {
            incomplete = "animation screenshot encoder exceeded the driver deadline";
        } else {
            try {
                ANIMATION_ENCODER.awaitTermination(10, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                incomplete = "animation screenshot drain interrupted";
                Thread.currentThread().interrupt();
            }
        }
        if (!ANIMATION_ENCODER.isTerminated()) {
            for (Runnable pending : ANIMATION_ENCODER.shutdownNow()) {
                if (pending instanceof AnimationShot shot) {
                    shot.discard(incomplete);
                }
            }
        }
        for (AnimationShot shot : ANIMATION_SHOTS) {
            String filename = shot.path.getFileName().toString();
            String failure = shot.result;
            if (failure != null && shot.encoded) {
                animationCompleted++;
            }
            if (failure == null) {
                failure = incomplete;
            } else if (failure.isEmpty() && !nonEmptyFile(shot.path)) {
                failure = "animation screenshot missing or empty at receipt";
            }
            shot.register(shot.scenarioId, filename, failure);
            if (shot.additionalScenario != null) {
                shot.register(shot.additionalScenario, filename, failure);
            }
            if (failure.isEmpty() && shot.onWritten != null) {
                shot.onWritten.run();
            } else if (!failure.isEmpty() && shot.onFailure != null) {
                shot.onFailure.accept(failure);
            }
        }
        ANIMATION_SHOTS.clear();
    }

    static boolean isShotDone() {
        return shotDone;
    }

    // ------------------------------------------------------------------
    // 结果落盘
    // ------------------------------------------------------------------

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            if (RESTART) {
                ensureRestartResult();
                writeRestartAcceptance();
            } else {
                try {
                    if (groupSelfie != null) groupSelfie.finish(mc);
                    if (profileSlide != null) profileSlide.finish(mc);
                    if (imageDrawer != null) imageDrawer.finish();
                    if (bottomPanels != null) bottomPanels.finish();
                    if (anchoredMenus != null) anchoredMenus.finish();
                    if (groupVideoPager != null) groupVideoPager.finish(mc);
                    if (composePost != null) composePost.finish(mc);
                    if (demoHost != null) demoHost.finish(mc);
                    if (demoGroupCall != null) demoGroupCall.finish(mc);
                    if (demoAddon != null) demoAddon.finish(mc);
                    cleanup();
                } finally {
                    finishAnimationShots();
                }
                writeRestartReady();
                writeAcceptance();
            }
        } catch (Throwable throwable) {
            error("writeAcceptance", throwable);
            if (RESTART) {
                try {
                    restartFailure = "restart_receipt_failed:"
                            + throwable.getClass().getSimpleName();
                    ensureRestartResult();
                    writeRestartAcceptance();
                } catch (Throwable ignored) {
                    // 输出目录不可写时已无落盘位置，客户端仍会在 finally 中退出。
                }
            }
        } finally {
            if (mc != null) {
                mc.stop();
            }
        }
    }

    private static void cleanup() {
        if (cleanupsDone) {
            return;
        }
        cleanupsDone = true;
        try {
            setSurfaceObserver(false);
        } catch (ReflectiveOperationException exception) {
            error("removeCallSurfaceObserver", exception);
        }
        boolean observerRemoved = removeDialObserver();
        put("single-request", "observerEverInstalled", dialObserverEverInstalled);
        put("single-request", "observerRemoved", observerRemoved);
        put("single-request", "observerTotalDials", dialCount());
        put("single-request", "observerAllTargets",
                dialTargets(dialsBetween(0, dialCount())));
        put("dialing-cancel", "wireInboundObservationCount",
                inboundObservations().size());
        put("dialing-cancel", "wireHangupObservationCount",
                hangupObservations().size());
        try {
            VoiceCallClient.hangup();
        } catch (Throwable ignored) {
            // 收尾动作不改变场景结论。
        }
        try {
            VoiceCallSmokeBackend.restoreFakeCredentials();
        } catch (Throwable ignored) {
            // 收尾动作不改变场景结论。
        }
        try {
            if ("1".equals(System.getenv("HUHUTALK_MODERN_REGRESSION"))) HuhuTalkClientSettings.setModernChat(false);
            if (originalMic != null) HuhuTalkClientSettings.setCallMicrophone(originalMic);
            HuhuTalkClientSettings.setPhoneAspect(originalAspect);
            HuhuTalkClientSettings.setPhoneSize(originalSize);
        } catch (Throwable ignored) {
            // 收尾动作不改变场景结论。
        }
        if (leaseOne != null) {
            leaseOne.close();
        }
        if (leaseTwo != null) {
            leaseTwo.close();
        }
    }

    /**
     * 第一阶段收尾写盘：记录真实 ContactBook 中的两个 stableId、全名、状态和本 JVM PID。
     * 只有联系人确实创建成功时才写；宿主据此用同一存档启动第二个 JVM。
     */
    private static void writeRestartReady() {
        if (!contactsCreated || server == null || stableA == null || stableB == null) {
            return;
        }
        try {
            MaidContactBook book = MaidContactBook.get(server);
            MaidContactEntry online = book.getEntry(stableA);
            MaidContactEntry offline = book.getEntry(stableB);
            if (online == null || offline == null) {
                return;
            }
            Map<String, Object> handoff = new LinkedHashMap<>();
            handoff.put("schema", 1);
            handoff.put("profile", PROFILE);
            handoff.put("phase", PHASE_INITIAL);
            handoff.put("pid", PROCESS_PID);
            handoff.put("ownerUuid", server.getPlayerList().getPlayers().isEmpty()
                    ? "" : server.getPlayerList().getPlayers().get(0).getUUID().toString());
            handoff.put("stableIdA", stableA);
            handoff.put("nameA", online.getName());
            handoff.put("statusA", statusName(online));
            handoff.put("stableIdB", stableB);
            handoff.put("nameB", offline.getName());
            handoff.put("statusB", statusName(offline));
            handoff.put("contactBookEntryCount", book.getAllEntries().size());
            handoff.put("originalVideoCallFps", PhoneDropdownAcceptance.originalFps());
            handoff.put("videoCallFps", HuhuTalkClientSettings.getVideoCallFps());
            handoff.put("videoCallFpsSequence", PhoneDropdownAcceptance.fpsSequence());
            handoff.put("note", "contacts persisted in the isolated save; restart must only read "
                    + "the existing ContactBook entries and huhutalk/settings.json FPS value");
            writeJson(outputDirectory().resolve(RESTART_READY), handoff);
        } catch (Throwable throwable) {
            error("writeRestartReady", throwable);
        }
    }

    private static void writeAcceptance() throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);
        finalizeVideoProbe();
        writeJson(output.resolve("call-surface-probe.json"), CALL_SURFACE_PROBE);

        for (String id : REQUIRED) {
            Map<String, Object> scenario = SCENARIOS.get(id);
            if (scenario == null) {
                scenario = scenario(id);
                scenario.put("blocked", true);
                scenario.put("note", "not reached");
            }
            writeJson(output.resolve(id + ".json"), scenario);
        }

        Map<String, Object> checks = new LinkedHashMap<>();
        for (String id : REQUIRED) {
            Map<String, Object> scenario = scenario(id);
            List<String> evidence = new ArrayList<>();
            evidence.add(id + ".json");
            if (scenario.get("evidence") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String name && !evidence.contains(name)
                            && nonEmptyFile(output.resolve(name))) {
                        evidence.add(name);
                    }
                }
            }
            boolean ok = Boolean.TRUE.equals(scenario.get("ok"));
            String status = ok ? "passed"
                    : (Boolean.TRUE.equals(scenario.get("blocked")) ? "blocked" : "failed");
            checks.put(id, check(status, evidence));
        }

        Map<String, Object> acceptance = new LinkedHashMap<>();
        acceptance.put("schema", 1);
        acceptance.put("profile", PROFILE);
        acceptance.put("completed", true);
        acceptance.put("checks", checks);
        acceptance.put("transitions", TRANSITIONS);
        acceptance.put("animationEncoder", Map.of(
                "queueCapacity", ANIMATION_QUEUE_CAPACITY,
                "peakObservedQueueDepth", animationQueuePeak,
                "rejected", animationRejected,
                "completed", animationCompleted,
                "drainTimedOut", animationDrainTimedOut));
        acceptance.put("observedDialAcceptances", observedDialAcceptances);
        Map<String, Object> dialEvidence = new LinkedHashMap<>();
        dialEvidence.put("observerEverInstalled", dialObserverEverInstalled);
        dialEvidence.put("observerRemoved", dialObserverRemoved);
        dialEvidence.put("observerError", dialObserverState());
        dialEvidence.put("totalDials", dialCount());
        dialEvidence.put("targets", dialTargets(dialsBetween(0, dialCount())));
        dialEvidence.put("dedupedCallIds",
                scenario("single-request").get("dedupedCallIds"));
        acceptance.put("dialEvidence", dialEvidence);
        Map<String, Object> cancelWireEvidence = new LinkedHashMap<>();
        cancelWireEvidence.put("accepted", dialingCancelWireAccepted);
        cancelWireEvidence.put("acceptedCallId", dialingCancelWireCallId);
        cancelWireEvidence.put("acceptedPhase", dialingCancelWirePhase);
        cancelWireEvidence.put("rejectedErrorCode", dialingCancelWireErrorCode);
        cancelWireEvidence.put("hangupObserved", dialingCancelWireHangupObserved);
        cancelWireEvidence.put("hangupCallId", dialingCancelWireHangupCallId);
        cancelWireEvidence.put("hangupCallIdMatches", dialingCancelWireCallIdMatches);
        cancelWireEvidence.put("hangupCount", dialingCancelWireHangupCount);
        cancelWireEvidence.put("redialCallId", dialingCancelRedialCallId);
        cancelWireEvidence.put("inboundObservationCount",
                inboundObservations().size());
        cancelWireEvidence.put("hangupObservationCount",
                hangupObservations().size());
        acceptance.put("dialingCancelWireEvidence", cancelWireEvidence);
        acceptance.put("firstAudioCallId", firstAudioCallId);
        acceptance.put("repeatCallId", repeatCallId);
        acceptance.put("videoCallId", videoCallId);
        acceptance.put("retryCallId", retryCallId);
        acceptance.put("failedErrorKey", failedErrorKey);
        acceptance.put("audioAccepted", audioAccepted);
        acceptance.put("videoAccepted", videoAccepted);
        acceptance.put("retryAccepted", retryAccepted);
        acceptance.put("elapsedMs", elapsedMs());
        writeJson(output.resolve("acceptance.json"), acceptance);
    }

    private static void finalizeVideoProbe() {
        Map<String, Object> camera = scenario("camera-payloads");
        Map<String, Object> video = scenario("attachment-video");
        addEvidence("attachment-video", "camera-payloads.json");
        String observerError = dialObserverState();
        put("camera-payloads", "observerEverInstalled", dialObserverEverInstalled);
        put("camera-payloads", "observerErrorAtFinish", observerError);
        if (Boolean.TRUE.equals(camera.get("ok"))
                && (!dialObserverEverInstalled || observerError != null)) {
            mark("camera-payloads", false, "camera observer failed: " + observerError);
        }
        if (!camera.containsKey("note")) {
            mark("camera-payloads", false, "camera probe did not complete");
        }
        String mismatch = videoSurfaceMismatch();
        boolean geometryOk = mismatch == null;
        put("attachment-video", "fullSurfaceGeometryPassed", geometryOk);
        put("attachment-video", "fullSurfaceGeometryNote", geometryOk
                ? "same call, dial session and page have ordered clipped and steady FLOATING draws"
                : mismatch);
        CALL_SURFACE_PROBE.put("coverage", "FLOATING video checked; separate MODEL and physical held/offhand modes are not established by this probe");
        addEvidence("attachment-video", "call-surface-probe.json");
        boolean cameraOk = Boolean.TRUE.equals(camera.get("ok"));
        put("attachment-video", "cameraProbePassed", cameraOk);
        if (videoAccepted && cameraOk && geometryOk
                && hasScreenshot("attachment-video", "08-video-narrow.png")) {
            mark("attachment-video", true,
                    "video attachment dial accepted and camera payload probe passed; callId="
                            + videoCallId);
        } else {
            String videoReason = video.containsKey("note") ? String.valueOf(video.get("note"))
                    : (videoAccepted ? "video dial accepted" : "video dial not accepted");
            String screenshotReason = hasScreenshot("attachment-video", "08-video-narrow.png")
                    ? "" : "; missing narrow video screenshot";
            mark("attachment-video", false, videoReason + "; camera: " + camera.get("note")
                    + "; geometry: " + video.get("fullSurfaceGeometryNote") + screenshotReason);
            video.remove("blocked");
        }
    }

    private static String videoSurfaceMismatch() {
        if (videoEntrance == null) return "missing partially clipped entrance draw";
        if (videoEntrance.page() != witnessedVideoPage) return "entrance page differs from confirmed page";
        if (videoSteady == null) return "missing steady draw of confirmed video page";
        if (videoSteady.page() != witnessedVideoPage || !videoEntrance.callId().equals(videoCallId)
                || !videoSteady.callId().equals(videoCallId)
                || !videoEntrance.session().equals(videoSteady.session())) {
            return "entrance and steady draw differ in page, verified call ID or dial session";
        }
        if (videoEntrance.order() >= videoSteady.order() || videoEntrance.nanos() >= videoSteady.nanos()) {
            return "steady draw did not follow the clipped entrance";
        }
        int[] transition = videoEntrance.bounds();
        int[] steady = videoSteady.bounds();
        if (transition[3] != steady[3] || transition[4] != steady[4]
                || transition[3] != transition[7] || transition[4] != transition[8]) {
            return "entrance draw size differs from steady draw or its phone clip";
        }
        if (steady[1] != steady[5] || steady[2] != steady[6]
                || steady[3] != steady[7] || steady[4] != steady[8]) {
            return "steady draw does not fill the phone surface";
        }
        if (transition[2] != transition[6] || transition[1] == transition[5]
                || transition[1] >= transition[5] + transition[7]
                || transition[1] + transition[3] <= transition[5]) {
            return "entrance draw lacks a vertically aligned partial horizontal intersection";
        }
        return null;
    }

    /**
     * 重启阶段若没有完成正常回读，也必须留下带实测缺项/原因的 restart-result.json。
     */
    private static void ensureRestartResult() {
        if (restartResultReady) {
            return;
        }
        Path output = outputDirectory();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("profile", PROFILE);
        result.put("phase", PHASE_RESTART);
        result.put("check", RESTART_CHECK);
        result.put("newJvm", true);
        result.put("restartPid", PROCESS_PID);
        result.put("initialPid", initialPid);
        result.put("pidChanged", initialPid > 0L && initialPid != PROCESS_PID);
        result.put("contactBookRebuilt", false);
        result.put("namesWritten", false);
        result.put("status", "failed");
        String reason = restartFailure.isBlank()
                ? "restart_verification_not_completed" : restartFailure;
        result.put("reason", reason);
        result.put("missing", List.of("restart_contact_readback"));
        try {
            JsonObject handoff = readJsonObject(output.resolve(RESTART_READY));
            if (handoff != null) {
                initialPid = jsonLong(handoff, "pid", initialPid);
                result.put("initialPid", initialPid);
                result.put("pidChanged", initialPid > 0L && initialPid != PROCESS_PID);
                result.put("expectedStableIdA", jsonString(handoff, "stableIdA"));
                result.put("expectedStableIdB", jsonString(handoff, "stableIdB"));
            }
            writeJson(output.resolve(RESTART_RESULT), result);
        } catch (Throwable throwable) {
            restartFailure = reason + ":" + throwable.getClass().getSimpleName();
        }
        restartResultReady = true;
        restartVerificationPassed = false;
    }

    /**
     * 第二阶段独立回执：保留第一阶段 acceptance.json 的 checks、截图证据与通过项，
     * 只把 restart-result.json 追加为证据，并新增 contact-names-restart 判定。
     * 若重启回读失败，contact-names 改为 failed 但证据和 initialStatus 原样保留。
     */
    private static void writeRestartAcceptance() throws Exception {
        Path output = outputDirectory();
        Files.createDirectories(output);
        JsonObject acceptance = readJsonObject(output.resolve("acceptance.json"));
        if (acceptance == null) {
            acceptance = new JsonObject();
            acceptance.addProperty("schema", 1);
            acceptance.addProperty("profile", PROFILE);
            acceptance.addProperty("completed", true);
            JsonObject checks = new JsonObject();
            for (String id : REQUIRED) {
                JsonObject check = new JsonObject();
                check.addProperty("status", "blocked");
                JsonArray evidence = new JsonArray();
                evidence.add(RESTART_RESULT);
                check.add("evidence", evidence);
                checks.add(id, check);
            }
            acceptance.add("checks", checks);
        }
        JsonObject checks = acceptance.has("checks") && acceptance.get("checks").isJsonObject()
                ? acceptance.getAsJsonObject("checks") : new JsonObject();
        acceptance.add("checks", checks);
        JsonObject contact = checks.has("contact-names")
                && checks.get("contact-names").isJsonObject()
                ? checks.getAsJsonObject("contact-names") : new JsonObject();
        String initialStatus = contact.has("status")
                ? contact.get("status").getAsString() : "blocked";
        contact.addProperty("initialStatus", initialStatus);
        contact.addProperty("restartStatus",
                restartVerificationPassed ? "passed" : "failed");
        if (!restartVerificationPassed) {
            contact.addProperty("status", "failed");
        }
        appendEvidence(contact, RESTART_RESULT);
        if (nonEmptyFile(output.resolve(RESTART_READY))) {
            appendEvidence(contact, RESTART_READY);
        }
        checks.add("contact-names", contact);

        JsonObject restartCheck = new JsonObject();
        restartCheck.addProperty("status", restartVerificationPassed ? "passed" : "failed");
        JsonArray restartEvidence = new JsonArray();
        restartEvidence.add(RESTART_RESULT);
        if (nonEmptyFile(output.resolve(RESTART_READY))) {
            restartEvidence.add(RESTART_READY);
        }
        restartCheck.add("evidence", restartEvidence);
        checks.add(RESTART_CHECK, restartCheck);

        JsonObject restartResult = readJsonObject(output.resolve(RESTART_RESULT));
        boolean fpsRestartPassed = restartResult != null
                && restartResult.has("fpsReadbackPassed")
                && restartResult.get("fpsReadbackPassed").isJsonPrimitive()
                && restartResult.get("fpsReadbackPassed").getAsBoolean();
        JsonObject fpsRestartCheck = new JsonObject();
        fpsRestartCheck.addProperty("status", fpsRestartPassed ? "passed" : "failed");
        JsonArray fpsEvidence = new JsonArray();
        fpsEvidence.add(RESTART_RESULT);
        if (nonEmptyFile(output.resolve(RESTART_READY))) {
            fpsEvidence.add(RESTART_READY);
        }
        fpsRestartCheck.add("evidence", fpsEvidence);
        checks.add("settings-fps-restart", fpsRestartCheck);
        JsonObject settingsCheck = checks.has(PhoneDropdownAcceptance.SETTINGS_CHECK)
                && checks.get(PhoneDropdownAcceptance.SETTINGS_CHECK).isJsonObject()
                ? checks.getAsJsonObject(PhoneDropdownAcceptance.SETTINGS_CHECK)
                : new JsonObject();
        settingsCheck.addProperty("restartStatus", fpsRestartPassed ? "passed" : "failed");
        appendEvidence(settingsCheck, RESTART_RESULT);
        checks.add(PhoneDropdownAcceptance.SETTINGS_CHECK, settingsCheck);
        acceptance.addProperty("restartVerification",
                restartVerificationPassed ? "passed" : "failed");
        writeJson(output.resolve("acceptance.json"), acceptance);
    }

    private static void appendEvidence(JsonObject check, String file) {
        JsonArray evidence = check.has("evidence") && check.get("evidence").isJsonArray()
                ? check.getAsJsonArray("evidence") : new JsonArray();
        for (int i = 0; i < evidence.size(); i++) {
            if (file.equals(evidence.get(i).getAsString())) {
                check.add("evidence", evidence);
                return;
            }
        }
        evidence.add(file);
        check.add("evidence", evidence);
    }

    private static Map<String, Object> check(String status, List<String> evidence) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("status", status);
        check.put("evidence", evidence);
        return check;
    }

    static boolean nonEmptyFile(Path path) {
        try {
            return Files.isRegularFile(path) && Files.size(path) > 0L;
        } catch (Throwable throwable) {
            return false;
        }
    }

    private static void writeJson(Path path, Object value) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, GSON.toJson(value), StandardCharsets.UTF_8);
    }

    private static void abortRemaining(Minecraft mc, String reason, String detail) {
        for (String id : REQUIRED) {
            Map<String, Object> scenario = scenario(id);
            if (!Boolean.TRUE.equals(scenario.get("ok"))) {
                scenario.put("blocked", true);
                if (!scenario.containsKey("note")) {
                    scenario.put("note", reason + ": " + detail);
                }
            }
        }
        finish(mc);
    }

    private static void markAllPending(String reason) {
        for (String id : REQUIRED) {
            Map<String, Object> scenario = scenario(id);
            if (!scenario.containsKey("note")) {
                scenario.put("blocked", true);
                scenario.put("note", reason);
            }
        }
    }

    // ------------------------------------------------------------------
    // 场景数据
    // ------------------------------------------------------------------

    private static Map<String, Object> scenario(String id) {
        return SCENARIOS.computeIfAbsent(id, key -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("check", key);
            value.put("ok", false);
            value.put("evidence", new ArrayList<String>());
            return value;
        });
    }

    static void mark(String id, boolean ok, String note) {
        Map<String, Object> scenario = scenario(id);
        scenario.put("ok", ok);
        scenario.put("note", note);
        if (ok) {
            scenario.remove("blocked");
        }
    }

    static void put(String id, String key, Object value) {
        scenario(id).put(key, value);
    }

    static Object scenarioValue(String id, String key) {
        return scenario(id).get(key);
    }

    static boolean hasScenarioEvidence(String id, String file) {
        return scenario(id).get("evidence") instanceof List<?> files && files.contains(file);
    }

    @SuppressWarnings("unchecked")
    static void addEvidence(String id, String file) {
        Map<String, Object> scenario = scenario(id);
        Object value = scenario.get("evidence");
        List<String> list;
        if (value instanceof List<?>) {
            list = (List<String>) value;
        } else {
            list = new ArrayList<>();
            scenario.put("evidence", list);
        }
        if (!list.contains(file)) {
            list.add(file);
        }
    }

    private static void error(String where, Throwable throwable) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("where", where);
        entry.put("error", throwable.getClass().getName());
        entry.put("message", String.valueOf(throwable.getMessage()));
        put("attachment-audio", "error:" + where, entry);
    }

    // ------------------------------------------------------------------
    // 反射与通用工具
    // ------------------------------------------------------------------

    static boolean uiSettled() {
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

    private static Object invokeDeclared(Object target, String name, Class<?>... types)
            throws Exception {
        Method method = findMethod(target.getClass(), name, types);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static int invokeInt(Object target, String name, Class<?>... types) {
        try {
            Object value = invokeDeclared(target, name, types);
            return value instanceof Number number ? number.intValue() : 0;
        } catch (Throwable throwable) {
            error("invokeInt:" + name, throwable);
            return 0;
        }
    }

    /** 带实参的 int 方法调用；仅补齐无参版本无法转发参数的编译缺口。 */
    private static int invokeInt(Object target, String name, Class<?>[] types, Object... args) {
        try {
            Method method = findMethod(target.getClass(), name, types);
            method.setAccessible(true);
            Object value = method.invoke(target, args);
            return value instanceof Number number ? number.intValue() : 0;
        } catch (Throwable throwable) {
            error("invokeInt:" + name, throwable);
            return 0;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... types)
            throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredMethod(name, types);
            } catch (NoSuchMethodException ignored) {
                // 继续向父类查找。
            }
        }
        throw new NoSuchMethodException(type.getName() + "#" + name);
    }

    static Object fieldValue(Object target, String name) throws Exception {
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // 继续向父类查找。
            }
        }
        throw new NoSuchFieldException(target.getClass().getName() + "#" + name);
    }

    private static Object staticField(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    static int staticInt(Class<?> type, String name) {
        try {
            Object value = staticField(type, name);
            return value instanceof Number number ? number.intValue() : 0;
        } catch (Throwable throwable) {
            return 0;
        }
    }

    private static String chatName(ChatPage page) {
        try {
            Object value = fieldValue(page, "maidName");
            return value == null ? "" : value.toString();
        } catch (Throwable throwable) {
            error("chatName", throwable);
            return "";
        }
    }

    private static boolean enabled() {
        String profile = System.getProperty(PROP_PROFILE, "");
        String output = System.getProperty(PROP_OUTPUT, "");
        return PROFILE.equals(profile) && output != null && !output.isBlank();
    }

    static Path outputDirectory() {
        return Path.of(System.getProperty(PROP_OUTPUT));
    }

    private static long elapsedMs() {
        return startedNanos < 0L ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
