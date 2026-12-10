package com.huhutalk.debug;

import com.huhutalk.client.settings.HuhuTalkClientSettings;

import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.PayerType;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.network.GroupDialoguePaymentPayloads;
import com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2;
import java.util.function.Consumer;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PlayerPhoneHelper;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.social.GroupPrivateSharing;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.GroupVideoService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupVideoPayloads.Action;
import com.huhutalk.network.GroupVideoPayloads.Request;
import com.huhutalk.network.GroupVideoPayloads.Selection;
import com.huhutalk.network.GroupVideoPayloads.VoiceMode;
import com.huhutalk.network.GroupVideoPayloads.Status;
import com.huhutalk.network.GroupVideoPayloads.Transcript;
import com.huhutalk.network.GroupVideoPayloads.FloorAction;
import com.huhutalk.network.GroupVideoPayloads.FloorInput;
import com.huhutalk.network.GroupVideoPayloads.Speech;
import com.huhutalk.network.GroupVideoPayloads.TrackedSpeech;
import com.huhutalk.network.GroupVideoPayloads.FloorState;
import com.huhutalk.network.GroupVideoPayloads.VisibleLine;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.Screenshot;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import com.huhutalk.client.voice.VoiceCallHud;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT;

/** Integrated-server fixture for the production group phone and media paths. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class NightGroupVideoAcceptanceDriver {
    private static final String PROFILE = "free-night-video";
    private static final String MODEL = "deepseek-v4-flash";
    private static final String GROUP_NAME = "夜间视频会客厅";
    private static final List<String> MAID_NAMES = List.of("小枫", "小铃", "小桃", "小雪", "小葵", "小栀", "小梅");
    private static final List<Block> BACKDROPS = List.of(
            Blocks.CYAN_CONCRETE, Blocks.ORANGE_CONCRETE, Blocks.PURPLE_CONCRETE,
            Blocks.RED_CONCRETE, Blocks.BLUE_CONCRETE, Blocks.YELLOW_CONCRETE, Blocks.GREEN_CONCRETE,
            Blocks.PINK_CONCRETE, Blocks.LIGHT_BLUE_CONCRETE, Blocks.LIME_CONCRETE);
    private static final String OBSERVER = "night_group_video_observer";
    private static final String FLOOR_QUESTION = "FLOORQUESTION";
    private static final String FLOOR_FIRST = "FLOORFIRST";
    private static final String FLOOR_SECOND = "FLOORSECOND";
    private static final List<String> FLOOR_CHECKS = List.of("group-video-floor-ui", "group-video-floor-played-context",
            "group-video-floor-interrupt-pcm", "group-video-floor-idle-window", "group-video-floor-fresh-input", "group-video-floor-paid-pair");
    private static final String FLOOR_FRESH = "FLOORFRESH";
    private static final String INTERRUPT_QUESTION = "FLOORINTERRUPT";
    private static final String INTERRUPT_FIRST = "FLOORINTFIRST";
    private static final String INTERRUPT_SECOND = "FLOORINTSECOND";
    private NightGroupVideoPaidFixture.Hold interruptFirst;
    private NightGroupVideoPaidFixture.Hold interruptSecond;
    private long pairCompletedAt;
    // The second maid must be eligible again under the production 20-second group cooldown.
    private static final long INTERRUPT_ROUND_DELAY_NANOS = TimeUnit.SECONDS.toNanos(21);
    private FloorState interruptState;
    private NightGroupVideoMediaProbe.ToneEvent preInterruptPcm;
    private final List<Map<String, Object>> paidRounds = new ArrayList<>();
    private List<GroupPaymentService.Entry> fourLedger = List.of();
    private CompletableFuture<List<GroupPaymentService.Entry>> ledgerSample;
    private boolean paidClosed;
    private final List<Map<String, Object>> simulatedTerminals = new ArrayList<>();
    private final List<Map<String, Object>> simulatedProtocols = new ArrayList<>();
    private final Map<NightGroupVideoMediaProbe, Integer> peerSpeechOffsets = new java.util.IdentityHashMap<>();
    private List<String> milestoneSynthesisStart;
    private long busyStartedAt;
    private long quietStartedAt;
    private long nextPeerSignal;
    private static final int FOUR_SPONSOR_LIMIT = 20;
    private NightGroupVideoPaidFixture paidFour;
    private GroupDialoguePaymentPayloads.Receipt sponsorReceipt;
    private final Consumer<GroupDialoguePaymentPayloads.Receipt> sponsorReceiver = receipt -> sponsorReceipt = receipt;
    private final List<Map<String, Object>> sponsorEvidence = new ArrayList<>();
    private long sponsorSentAt;
    private boolean sponsorEnableSent;
    private boolean floorConfigured;
    private long fourTranscriptSequence;
    private long questionSentAt;
    private NightGroupVideoPaidFixture.Receipt firstPaidIdle;
    private long floorPcmSequence;
    private NightGroupVideoPaidFixture.Hold floorFresh;
    private long workBoundaryGeneration = -1;
    private long workReservations;
    private long workGroupTurns;
    private boolean milestoneCountersCaptured;
    private NightGroupVideoPaidFixture.Hold floorFirst;
    private NightGroupVideoPaidFixture.Hold floorSecond;
    private long floorEnabledAt;
    private long floorReleasedAt;
    private long floorInvalidatedAt;
    private long floorGeneration;
    private long freshPlayedGeneration = -1;
    private long floorMediaDeadline;
    private boolean floorRestoring;
    private static final String CANCEL_LINE = "今天的计划需要再想一想 CANCELEDSPONSORFOUR";
    private static final String CANCEL_CHECK = "group-video-floor-sponsor-cancel";
    private static final String CANCEL_JSON = CANCEL_CHECK + ".json";
    private static final String CANCEL_FRAME = CANCEL_CHECK + ".png";
    private final Map<String, Object> cancelEvidence = new LinkedHashMap<>();
    private final List<GroupDialoguePaymentPayloads.Action> budgetSends =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private GroupDialoguePaymentPayloads.Receipt pausedSponsor;
    private PhonePage sponsorPage;
    private GroupChatPage groupSettingsPage;
    private List<GroupPaymentService.Entry> cancelLedgerBefore;
    private int cancelStep;
    private int cancelStartTick;
    private long cancelSentAt;
    private long cancelTranscriptAt;
    private boolean floorRestored;
    private NightGroupVideoMediaProbe.ToneEvent floorPcm;
    private String workSpokenText;

    private static final String WORK_CODE = "WORKLOG8";
    static final String GROUP_TOPIC = "上次我们说好要用落叶拼一只狐狸 LEAFTOPIC8。";
    private static final String REPORT_CODE = "CHECKPOINT";
    private static final String CONTINUATION_CODE = "LEAFREPLY8";
    private static final String MILESTONE_SITE = "group-video-milestone-fixture";
    private static final int OUTSIDER = 3;
    private static final int MAX_HISTORY_BUSY = 5;
    private static final String PRIVATE_QUESTION = "我们私下说的纸风车编号是什么？请准确念出完整的英文字母和数字。";
    private static final NightGroupVideoAcceptanceDriver DRIVER = new NightGroupVideoAcceptanceDriver();

    private enum Phase {
        CONNECT, REGISTERED, GROUP, DIAL, INVITE, TWO, ADD_FOUR, FOUR, FOUR_CANCEL, WORK_SPONSOR_RESUME, ADD_NINE, NINE,
        REOPEN, TEN, SECOND, WORK_SETUP, WORK_START, SPEECH, MILESTONE_POSITIVE, MILESTONE_SILENT,
        RESTORE_MODEL, PRIVATE_SEED, PRIVATE_REVOKE,
        PRIVATE_REJOIN, PRIVATE_NEW_LISTENER, RETURNED, END
    }

    private record Scene(Vec3 host, BlockPos stage, List<Actor> selected, List<Actor> maids, List<Integer> maidEntities,
                         List<UUID> players, List<Integer> playerEntities, List<UUID> historyRequesters,
                         List<Boolean> historyRequesterPhones) {}
    private record Shot(String id, int participants, int page, Phase next) {}

    private final NightGroupVideoMediaProbe hostMedia = new NightGroupVideoMediaProbe();
    private final List<NightGroupVideoMediaProbe> peerMedia = new ArrayList<>(
            List.of(new NightGroupVideoMediaProbe(), new NightGroupVideoMediaProbe(), new NightGroupVideoMediaProbe()));
    private static final List<String> INITIAL_PEER_NAMES = List.of("HuhuRiver", "HuhuSky", "HuhuObserver", "HuhuOutsider");
    private final List<DiamondCoopLocalPlayer> peers = new ArrayList<>();
    private CompletableFuture<DiamondCoopLocalPlayer> openingInitialPeer;
    private CompletableFuture<Boolean> initialPeerJoined;
    private int confirmedInitialPeers;
    private final List<Set<String>> outgoingVideo = List.of(new HashSet<>(), new HashSet<>());
    private final Map<String, Object> checks = new LinkedHashMap<>();
    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final boolean loopbackOnly = "1".equals(System.getenv("HUHUTALK_NIGHT_GROUP_VIDEO_LOOPBACK_ONLY"));
    private final boolean fpsFixture = "1".equals(System.getenv("HUHUTALK_GROUP_VIDEO_FPS_FIXTURE"));
    private static final int[] FPS_FIXTURE_MODES = {15, 60, 0};
    private static final String FPS_FIXTURE_CHECK = "four-party-maid-video-fps";
    private final List<Map<String, Object>> fpsSamples = new ArrayList<>();
    private Field installedFrames;
    private long fpsWarmupUntil;
    private long fpsSampleStarted;
    private long fpsRendered;
    private Map<String, Long> fpsBaseline;
    private NightGroupVideoLoopback loopback;
    private boolean milestoneStarted;
    private volatile Phase phase = Phase.CONNECT;
    private long entered = System.nanoTime();
    private long nextCamera, sequence;
    private int cameraIndex, joinedMaids, stableFrames;
    private boolean openingRoster, declinedLateInvite, subscribedLate, hangingUp;
    private volatile boolean completed;
    private CompletableFuture<Scene> preparing;
    private CompletableFuture<Void> preparingTts;
    private CompletableFuture<List<Map<String, Object>>> registrationSample;
    private long nextRegistrationSample;
    private Scene scene;
    private Group group;
    private UUID groupId, callId;
    private GroupChatPage chatPage;
    private VideoCallPage callPage;
    private Shot shot;
    private TextureTarget peerTarget;
    private Method renderVideo, scrollOffset, contentTop, setScrollOffset;
    private Field remoteTextures, remoteLocation, localPreview;
    private int soloCameraSample;
    private long soloCameraSwitchFrame = -1;
    private long soloCameraRenderFrame;
    private VoiceCallSmokeBackend.LocalTtsFixture tts;
    private int latePacketsAfterLeave = -1, offPagePacketsAtSecondShot;
    private final String privateMarker = "KITE" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
    private final Map<String, Object> workEvidence = new LinkedHashMap<>();
    private final Map<String, Object> privacyEvidence = new LinkedHashMap<>();
    private final List<Map<String, Object>> historyReceipts = new ArrayList<>();
    private final List<Map<String, Object>> workStartReceipts = new ArrayList<>();
    static final String SPONSOR_QUESTION = "刚才说用落叶拼一只狐狸，你们觉得先摆头还是先摆尾巴？";
    static final String SPONSOR_ANSWER = "先摆狐狸的头，再顺着身体摆尾巴吧。";
    private UUID sponsorQuestionRequest;
    private boolean sponsorQuestionOk;
    private long sponsorSequence;
    private Message sponsorAnswer;
    private WorkState directWork;

    static final String WORK_START_TEXT = "【不限感知】20分钟：带回橡木原木 x24、spruce_log x24、minecraft:birch_log ×24";
    private UUID workStartRequest;
    private long workStartNext;
    private long workStartDeadline;
    private int workStartBusy;
    private boolean workStartOk;
    private boolean workStartPersisted;
    private CompletableFuture<?> serverChange;
    private CompletableFuture<WorkState> workSample;
    private WorkState initialWork;
    private UUID historyRequest;
    private long nextHistoryRequest;
    private int historyBusy;
    private boolean outsiderDenied;
    private Message workReply;
    private GroupChatPayloads.Request workQuestion;
    private long retryWorkQuestionAt;
    private VoiceCallSmokeBackend.LocalTtsFixture.SynthesisHold speechGate;
    private int quarantineTicks;
    private boolean releasedByDriver;
    private GroupPrivateSharing.Audience expectedSharing;
    private boolean privateSeeded, observerJoining, rejoinSent, observerLeaving;
    private NightGroupVideoMediaProbe disconnectedMedia;
    private boolean peerReconnectStarted;
    private HttpServer milestoneModel;
    private final List<JsonObject> reports = new CopyOnWriteArrayList<>();
    private final List<JsonObject> continuations = new CopyOnWriteArrayList<>();
    private final List<UUID> reportRequests = new CopyOnWriteArrayList<>();
    private final Map<String, Object> milestoneEvidence = new LinkedHashMap<>();
    private WorkState milestoneBaseline;
    private WorkState latestWork;
    private int defaultOffAcquiredTick = -1;
    private boolean milestoneSchedulingEnabled;
    private long secondReleaseAt;
    private final List<WoodSource> woodSources = new CopyOnWriteArrayList<>();
    private Message milestoneTopic;
    private VoiceCallSmokeBackend.LocalTtsFixture.SynthesisHold reportGate;
    private VoiceCallSmokeBackend.LocalTtsFixture.SynthesisHold continuationGate;
    private List<String> silenceBaseline;
    private List<Integer> silencePacketBaseline;
    private volatile long silentResponseAt;
    private long silenceStartedAt;

    private record WorkState(int tick, long observedNanos, String thread, GroupTeamDelegation.TeamStatus order,
                             GroupTeamDelegation.TaskMilestone receipt, long groupTurns, long followUps,
                             Map<UUID, WorkerState> workers, int secondLogsRemoved) {}

    private record WorkerState(String item, String goal, Vec3 position, AgentGoalService.TeamWorkerProgress progress,
                               JsonObject facts) {}

    private record WoodSource(String dimension, UUID maid, String goal, String item, BlockPos station,
                              Vec3 workerAtPlacement, BlockPos root, BlockPos support, String supportBlock,
                              BlockPos approach, double distanceSquared, String result,
                              int stockBeforePlacement, long placedNanos, Map<String, Object> placement) {}
    private volatile Map<String, Object> lastWoodSearch = Map.of();
    private volatile Map<String, Object> lastWoodObservation = Map.of();
    private long woodObservationTick = -20;

    private final AtomicInteger openOrJoinRequests = new AtomicInteger();
    private FloorState workLease;
    private long workStartSequence;
    private long workChatSequence;
    private String workVideoQuestion;

    private int resumeStep;
    private int requestsBeforeResume;
    private long elapsedBeforeResume;
    private long joinedAtBeforeResume;
    private List<?> initialCallStack;
    private final List<Map<String, Object>> resumeSamples = new ArrayList<>();

    private NightGroupVideoAcceptanceDriver() {}

    private static boolean enabled() {
        return PROFILE.equals(System.getProperty("huhutalk.acceptanceProfile"))
                && !System.getProperty("huhutalk.acceptanceOutput", "").isBlank();
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!enabled()) return;
        Minecraft mc = Minecraft.getInstance();
        if (DRIVER.completed) {
            mc.stop();
        } else {
            try {
                DRIVER.tick(mc);
            } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
                DRIVER.finish(mc, failure);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void beforeRender(RenderFrameEvent.Pre event) {
        if (!enabled() || DRIVER.completed || DRIVER.callId == null) return;
        try {
            DRIVER.sendCamera(Minecraft.getInstance(), event.getPartialTick());
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            DRIVER.finish(Minecraft.getInstance(), failure);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void afterRender(RenderFrameEvent.Post event) {
        if (!enabled() || DRIVER.completed) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (DRIVER.fpsFixture && DRIVER.phase == Phase.FOUR) DRIVER.fpsRendered++;
            if (DRIVER.phase == Phase.INVITE && DRIVER.soloCameraSample < 3) DRIVER.captureSoloCamera(mc);
            if (!DRIVER.fpsFixture && DRIVER.phase == Phase.TWO && DRIVER.memberCount() == 2 && DRIVER.resumeStep < 9) {
                DRIVER.exerciseResume(mc);
            }
            if (DRIVER.phase == Phase.FOUR_CANCEL && DRIVER.cancelStep == 3) DRIVER.exerciseSponsorCancel(mc);
            if (DRIVER.phase == Phase.WORK_SPONSOR_RESUME && DRIVER.workResumeStep == 1) DRIVER.resumeWorkSponsor(mc);
            if (DRIVER.phase == Phase.FOUR_CANCEL && DRIVER.cancelStep == 5
                    && !PhoneOverlay.hasActiveAnimation()) DRIVER.captureSponsorConfirmation(mc);
            if (DRIVER.shot != null) DRIVER.capture(mc);
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            DRIVER.finish(mc, failure);
        }
    }

    private boolean awaitingPeerReconnect(int index) {
        return index == 1 && disconnectedMedia != null && !peerReconnectStarted;
    }

    private void tick(Minecraft mc) throws IOException, ReflectiveOperationException {
        require(System.nanoTime() - entered < TimeUnit.SECONDS.toNanos(phase == Phase.CONNECT ? 120 : 100),
                "Timeout in " + phase + ", members=" + memberCount() + ", maid joins=" + joinedMaids
                        + ", pending shot=" + shot);
        if (phase == Phase.CONNECT) {
            connect(mc);
            return;
        }
        require(mc.level != null && mc.player != null && mc.getSingleplayerServer() != null, "Isolated game disconnected");
        for (int i = 0; i < peers.size(); i++) {
            if (!awaitingPeerReconnect(i)) peers.get(i).requireConnected();
        }
        if (phase == Phase.REGISTERED && confirmedInitialPeers < INITIAL_PEER_NAMES.size()) {
            recordRegistration(mc);
            registerInitialPeer(mc.getSingleplayerServer());
            return;
        }
        hostMedia.drain(groupId);
        if (peerReconnectStarted) disconnectedMedia.drain(groupId);
        for (int i = 0; i < peerMedia.size(); i++) {
            peerMedia.get(i).drain(groupId);
            if (!awaitingPeerReconnect(i)) acknowledgeSimulatedSpeech(i);
        }
        if (!observerJoining) require(peerMedia.get(2).mediaPackets() == 0, "Non-joined receiver got call media");
        if (callId != null) {
            UUID outsider = scene.players().get(2);
            require(hostMedia.latestTone(outsider) == null
                            && peerMedia.stream().allMatch(probe -> probe.latestTone(outsider) == null),
                    "Outsider synthetic PCM was delivered");
        }
        if (activePcm != null && System.nanoTime() - activePcm.started >= PCM_CADENCE * PCM_LIMIT) {
            observePcm(activePcm.stage);
            closePcm("time_limit", Map.of());
        }
        if (writtenPcmSummaries < pcmSummaries.size()) {
            write("group-video-pcm-windows.json", pcmSummaries);
            writtenPcmSummaries = pcmSummaries.size();
        }
        switch (phase) {
            case REGISTERED -> createGroup(mc);
            case GROUP -> {
                recordRegistration(mc);
                openChat();
            }
            case DIAL -> dial();
            case INVITE -> acceptInvite();
            case TWO -> {
                if (fpsFixture && memberCount() == 2) {
                    enter(Phase.ADD_FOUR);
                } else if (resumeStep == 9 && memberCount() == 2 && voiceRoutes(false)) {
                    schedule("two-members", 2, 0, Phase.ADD_FOUR);
                }
            }
            case ADD_FOUR -> addMaids(2, Phase.FOUR);
            case FOUR -> {
                if (fpsFixture) {
                    if (memberCount() == 4) measureFourPartyFps(mc);
                } else if (memberCount() == 4 && exerciseFloor(mc)) {
                    schedule("four-grid", 4, 0, Phase.ADD_NINE);
                }
            }
            case FOUR_CANCEL -> {
                if (floorRestoring) {
                    if (exerciseFloor(mc)) schedule("four-grid", 4, 0, Phase.ADD_NINE);
                } else if (cancelStep != 3) {
                    exerciseSponsorCancel(mc);
                }
            }
            case WORK_SPONSOR_RESUME -> {
                if (workResumeStep != 1) resumeWorkSponsor(mc);
            }
            case ADD_NINE -> addMaids(7, Phase.NINE);
            case NINE -> {
                if (memberCount() == 9) schedule("nine-grid", 9, 0, Phase.REOPEN);
            }
            case REOPEN -> reopenInvite();
            case TEN -> showSecondPage();
            case SECOND -> schedule("page-two", 10, 1, Phase.WORK_SETUP);
            case WORK_SETUP -> beginWork(mc);
            case WORK_START -> askWorkers(mc);
            case SPEECH -> observeMaidSpeech(mc);
            case MILESTONE_POSITIVE -> milestoneConversation(mc, false);
            case MILESTONE_SILENT -> milestoneConversation(mc, true);
            case RESTORE_MODEL -> {
                if (!serverChange.isDone()) return;
                serverChange.join();
                serverChange = null;
                if (loopbackOnly) writeMilestoneTextIdle();
                enter(Phase.PRIVATE_SEED);
            }
            case PRIVATE_SEED -> {
                seedPrivateConversation(mc);
            }
            case PRIVATE_REVOKE -> { signalPrivatePeers(); observeRevocation(); }
            case PRIVATE_REJOIN -> { signalPrivatePeers(); observeRejoin(mc); }
            case PRIVATE_NEW_LISTENER -> { signalPrivatePeers(); observeNewListener(); }
            case RETURNED -> {
                if (memberCount() == 9 && peerStatus(1, Status.ENDED)) {
                    if (latePacketsAfterLeave < 0) latePacketsAfterLeave = peerMedia.get(1).mediaPackets();
                    require(peerMedia.get(1).mediaPackets() == latePacketsAfterLeave, "Departed player received media");
                    schedule("page-return", 9, 0, Phase.END);
                }
            }
            case END -> end(mc);
            default -> { }
        }
    }

    private void connect(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null || mc.level == null || mc.screen != null || !GroupChatPage.available()) return;
        Path expected = Path.of(System.getProperty("huhutalk.voiceBubbleSmokeWorld")).toAbsolutePath().normalize();
        require(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(expected), "Unexpected save");
        require(mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(expected.getParent().getParent()),
                "Fixture must use the isolated client options");
        mc.getTutorial().setStep(TutorialSteps.NONE);
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.options.hideGui = false;
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        mc.getWindow().setWindowed(1920, 1200);
        mc.getConnection().getConnection().channel().pipeline().addBefore(HandlerNames.PACKET_HANDLER, OBSERVER, hostMedia);
        mc.getConnection().getConnection().channel().pipeline().addBefore(HandlerNames.PACKET_HANDLER,
                OBSERVER + "-resume", new ChannelDuplexHandler() {
                    @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                        if (message instanceof ServerboundCustomPayloadPacket wrapper) {
                            var payload = wrapper.payload();
                            if (payload instanceof GroupDialoguePaymentPayloads.BudgetRequest budget
                                    && groupId != null && groupId.equals(budget.request().group())) {
                                budgetSends.add(budget.request().action());
                                budgetRequests.add(budget.request());
                            }
                            if (payload instanceof Request request && groupId != null && groupId.equals(request.group())
                                    && (request.action() == Action.OPEN || request.action() == Action.JOIN)
                                    || payload instanceof Selection selection && groupId != null && groupId.equals(selection.group())
                                    || payload instanceof VoiceMode voice && groupId != null && groupId.equals(voice.group())) {
                                openOrJoinRequests.incrementAndGet();
                            }
                        }
                        ctx.write(message, promise);
                    }
                });
        enter(Phase.REGISTERED);
    }

    private void registerInitialPeer(MinecraftServer server) {
        int slot = confirmedInitialPeers;
        if (peers.size() == slot) {
            if (openingInitialPeer == null) {
                var lines = milestonePeerLines.get(slot);
                var media = slot < peerMedia.size() ? peerMedia.get(slot) : null;
                openingInitialPeer = CompletableFuture.supplyAsync(() ->
                        new DiamondCoopLocalPlayer(server, INITIAL_PEER_NAMES.get(slot), payload -> {
                            if (media != null) media.receive(payload);
                            if (payload instanceof com.huhutalk.network.GroupVideoPayloads.VisibleLine line) lines.add(line);
                        }));
            }
            if (!openingInitialPeer.isDone()) return;
            peers.add(openingInitialPeer.join());
            openingInitialPeer = null;
        }
        if (initialPeerJoined == null) {
            var peer = peers.get(slot);
            initialPeerJoined = server.submit(() -> peer.joinedPlayer() != null);
        }
        if (!initialPeerJoined.isDone()) return;
        if (initialPeerJoined.join()) confirmedInitialPeers++;
        initialPeerJoined = null;
    }

    private void recordInitialPeerTransport(Throwable failure) {
        var slots = new ArrayList<Map<String, Object>>();
        for (int slot = 0; slot < INITIAL_PEER_NAMES.size(); slot++) {
            boolean opening = slot == peers.size() && openingInitialPeer != null;
            var peer = slot < peers.size() ? peers.get(slot) : null;
            if (opening && openingInitialPeer.isDone() && !openingInitialPeer.isCompletedExceptionally()) {
                peer = openingInitialPeer.join();
            }
            String loss = peer == null ? "" : peer.transportLoss();
            if (opening && openingInitialPeer.isCompletedExceptionally() && failure != null) {
                loss = failure.toString();
            }
            slots.add(Map.of("name", INITIAL_PEER_NAMES.get(slot), "started", peer != null || opening,
                    "serverPlayConfirmed", slot < confirmedInitialPeers,
                    "transportStages", peer == null ? List.of() : peer.transportStages(), "transportLoss", loss));
        }
        evidence.put("initialPeerTransport", slots);
    }

    private void createGroup(Minecraft mc) throws IOException {
        var server = mc.getSingleplayerServer();
        recordRegistration(mc);
        if (preparing == null) {
            if (loopbackOnly && loopback == null) {
                loopback = new NightGroupVideoLoopback(MODEL, MILESTONE_SITE, () -> phase.name(), this::loopbackReply);
            }
            if (paidFour == null) {
                paidFour = new NightGroupVideoPaidFixture(() -> completed ? "cleanup" : phase.name(), loopbackOnly,
                        List.of(new NightGroupVideoPaidFixture.Round(FLOOR_QUESTION, FLOOR_FIRST, FLOOR_SECOND),
                                new NightGroupVideoPaidFixture.Round(INTERRUPT_QUESTION, INTERRUPT_FIRST, INTERRUPT_SECOND),
                                new NightGroupVideoPaidFixture.Round(FLOOR_FRESH, FLOOR_FRESH, "FLOORFRESHEXTRA")));
            }
            UUID ownerId = mc.player.getUUID();
            preparing = server.submit(() -> {
                var owner = server.getPlayerList().getPlayer(ownerId);
                var players = peers.stream().map(DiamondCoopLocalPlayer::joinedPlayer).toList();
                if (players.contains(null) || owner == null) return null;
                try {
                    GroupPayerSmokeAccess.install(server, new GroupPayerSmokePayments(
                            server.getWorldPath(LevelResource.ROOT).resolve("night-video-four-" + UUID.randomUUID()),
                            players.getFirst(), paidFour.endpoint()));
                    require(GroupChatScheduler.paymentConnection(owner), "FOUR host payment management unavailable");
                    GroupPayerSmokePayments.seed(GroupChatScheduler.payments(server), owner, "host");
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                return prepare(server, owner, players);
            });
            return;
        }
        if (!preparing.isDone()) return;
        scene = preparing.join();
        if (scene == null) {
            preparing = null;
            return;
        }
        // Group creation resolves members on the server. Client entity tracking is
        // asynchronous and is only needed when rendering a camera at a later phase.
        if (preparingTts == null) {
            tts = VoiceCallSmokeBackend.startLocalTtsFixture(NightGroupVideoTone.mp3());
            var ttsEndpoint = tts;
            preparingTts = server.submit(() -> {
                if (!loopbackOnly) VoiceCallSmokeBackend.installFakeCredentials();
                var client = loopbackOnly ? loopback.speech(ttsEndpoint) : VoiceCallSmokeBackend.newLoopbackTtsClient(ttsEndpoint);
                VoiceCallSmokeBackend.installLocalTts(server, client);
                require((loopbackOnly || VoiceCallSmokeBackend.fakeCredentialInjected()) && VoiceSettingsService.client(server) == client,
                        "Cannot configure isolated loopback speech");
            });
            return;
        }
        if (!preparingTts.isDone()) return;
        preparingTts.join();
        UUID request = UUID.randomUUID();
        groupId = UUID.nameUUIDFromBytes(("huhutalk:group:" + mc.player.getUUID() + ":" + request)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        PacketDistributor.sendToServer(new GroupChatPayloads.Request(request, GroupChatPayloads.Action.CREATE,
                null, 0, GROUP_NAME, scene.selected()).payload());
        recordInitialPeerTransport(null);
        enter(Phase.GROUP);
    }

    private void recordRegistration(Minecraft mc) {
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("clientHost", mc.player.position());
        snapshot.put("scenePrepared", scene != null);
        snapshot.put("ttsInstalled", preparingTts != null && preparingTts.isDone());
        if (scene != null) {
            snapshot.put("expectedHost", scene.host());
            snapshot.put("hostDistanceSquared", mc.player.position().distanceToSqr(scene.host()));
            snapshot.put("missingMaidEntityIds", scene.maidEntities().stream().filter(id -> mc.level.getEntity(id) == null).toList());
            snapshot.put("missingPlayerEntityIds", scene.playerEntities().stream().filter(id -> mc.level.getEntity(id) == null).toList());
        }
        long now = System.nanoTime();
        if (registrationSample == null && now >= nextRegistrationSample) {
            var server = mc.getSingleplayerServer();
            registrationSample = server.submit(() -> server.getPlayerList().getPlayers().stream().map(player ->
                    Map.<String, Object>of("name", player.getGameProfile().getName(), "id", player.getUUID(),
                            "entityId", player.getId(), "position", player.position(),
                            "phone", PlayerPhoneHelper.hasSmartPhone(player),
                            "groupResponseChannelRegistered", NetworkRegistry.hasChannel(player.connection,
                                    GroupChatPayloads.Response.TYPE.id()))).toList());
            nextRegistrationSample = now + TimeUnit.MILLISECONDS.toNanos(250);
        }
        if (registrationSample != null && registrationSample.isDone()) {
            evidence.put("serverRegistration", registrationSample.join());
            registrationSample = null;
        }
        evidence.put("clientRegistration", snapshot);
    }

    private Scene prepare(MinecraftServer server, ServerPlayer owner, List<ServerPlayer> players) {
        var level = owner.serverLevel();
        server.setDifficulty(Difficulty.PEACEFUL, true);
        level.setDayTime(6000);
        level.setWeatherParameters(6000, 0, false, false);
        var origin = owner.blockPosition();
        int top = origin.getY();
        for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-18, 0, -14), origin.offset(18, 0, 14))) {
            top = Math.max(top, level.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX(), pos.getZ()));
        }
        BlockPos stage = new BlockPos(origin.getX(), top + 10, origin.getZ());
        for (BlockPos pos : BlockPos.betweenClosed(stage.offset(-18, -1, -14), stage.offset(18, -1, 14))) {
            level.setBlockAndUpdate(pos, Blocks.SMOOTH_QUARTZ.defaultBlockState());
        }
        for (int i = 0; i < BACKDROPS.size(); i++) {
            var mark = station(stage, i);
            for (BlockPos pos : BlockPos.betweenClosed(mark.offset(-2, -1, -2), mark.offset(2, -1, 2))) {
                level.setBlockAndUpdate(pos, BACKDROPS.get(i).defaultBlockState());
            }
            for (BlockPos pos : BlockPos.betweenClosed(mark.offset(-1, 0, -2), mark.offset(1, 2, -2))) {
                level.setBlockAndUpdate(pos, BACKDROPS.get(i).defaultBlockState());
            }
        }
        Vec3 host = Vec3.atBottomCenterOf(station(stage, 0));
        place(owner, owner, host);
        for (int i = 0; i < players.size(); i++) {
            Vec3 position = Vec3.atBottomCenterOf(i < 2 ? station(stage, i + 1) : stage.offset(i, 0, 8));
            place(players.get(i), owner, position);
        }
        var maids = new ArrayList<Actor>();
        var maidEntities = new ArrayList<Integer>();
        for (int i = 0; i < MAID_NAMES.size(); i++) {
            var maid = spawnMaid(owner, station(stage, i + 3), MAID_NAMES.get(i));
            maids.add(Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
            VoiceSettingsService.setMaidVoice(owner, maids.getLast().id().toString(), VoiceIds.DEFAULT_VOICE);
            maidEntities.add(maid.getId());
            if (loopbackOnly) maid.getAiChatManager().llmSite = workSite();
            verifyWorkerModel(maid, workSite(), MODEL);
        }
        require(players.stream().allMatch(player -> NetworkRegistry.hasChannel(player.connection,
                GroupChatPayloads.Response.TYPE.id())), "A history requester lacks the registered group response channel");
        var historyRequesters = players.stream().map(ServerPlayer::getUUID).toList();
        var ids = historyRequesters.subList(0, OUTSIDER);
        var selected = new ArrayList<Actor>();
        selected.add(Actor.player(ids.getFirst()));
        selected.addAll(maids);
        // The late player is the tenth active member and the sole tile on page two.
        selected.add(Actor.player(ids.get(1)));
        selected.add(Actor.player(ids.get(2)));
        return new Scene(host, stage, List.copyOf(selected), List.copyOf(maids), List.copyOf(maidEntities), ids,
                players.stream().limit(OUTSIDER).map(ServerPlayer::getId).toList(), historyRequesters,
                players.stream().map(PlayerPhoneHelper::hasSmartPhone).toList());
    }

    static EntityMaid spawnMaid(ServerPlayer owner, BlockPos positionOnStage, String name) {
        var level = owner.serverLevel();
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setNoAi(true);
        maid.setPersistenceRequired();
        maid.setModelId("geckolib:winefox");
        maid.setCustomName(Component.literal(name));
        Vec3 position = Vec3.atBottomCenterOf(positionOnStage);
        maid.moveTo(position.x, position.y, position.z, 0, 0);
        maid.setYHeadRot(0);
        maid.setYBodyRot(0);
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        var ai = maid.getAiChatManager();
        ai.llmSite = "deepseek";
        ai.llmModel = MODEL;
        ai.chatLanguage = "zh_cn";
        require(level.addFreshEntity(maid), "TLM maid failed to spawn: " + name);
        return maid;
    }

    private static BlockPos station(BlockPos stage, int index) {
        return stage.offset((index % 5 - 2) * 6, 0, index / 5 * 9 - 7);
    }

    static void place(ServerPlayer player, ServerPlayer owner, Vec3 position) {
        player.setGameMode(GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        if (!PlayerPhoneHelper.hasSmartPhone(player)) {
            player.getInventory().setItem(9, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        }
        player.teleportTo(owner.serverLevel(), position.x, position.y, position.z, Set.of(), 0, 0);
    }

    private void openChat() throws ReflectiveOperationException {
        var row = GroupInboxClient.row(groupId);
        if (row == null) return;
        group = row.group();
        require(group.members().stream().skip(1).map(Member::actor).toList().equals(scene.selected()),
                "Persisted group differs from the registered players and maids");
        if (!PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
        chatPage = (GroupChatPage) method(GroupChatPage.class, "chat", Group.class).invoke(null, group);
        PhoneOverlay.pushPage(chatPage);
        enter(Phase.DIAL);
    }

    private boolean groupSelectionConfirmed;
    private long groupDialFrame;

    private void dial() throws ReflectiveOperationException {
        if (PhoneOverlay.hasActiveAnimation()) return;
        var current = PhoneOverlay.getCurrentPage();
        if (current instanceof VideoCallPage page && page.matchesGroup(groupId)) {
            callPage = page;
            require(groupSelectionConfirmed, "Group call opened before member selection was confirmed");
            long elapsed = System.nanoTime() - groupDialFrame;
            require(groupDialFrame != 0L && elapsed >= 1_000_000_000L, "Group dialing lasted less than one second");
            evidence.put("groupDialElapsedNanos", elapsed);
            enter(Phase.INVITE);
        } else if (current == chatPage && !groupSelectionConfirmed) {
            int tool = field(ChatPage.class, "EXTRA_TOOL_VIDEO_CALL").getInt(null);
            method(GroupChatPage.class, "openGroupTool", int.class).invoke(chatPage, tool);
        } else if (current == chatPage) {
            groupDialFrame = field(GroupChatPage.class, "groupDialFirstFrame").getLong(chatPage);
        } else if (current instanceof GroupChatPage picker && !groupSelectionConfirmed) {
            @SuppressWarnings("unchecked")
            var members = (java.util.List<com.huhutalk.common.chat.GroupChat.Member>)
                    method(GroupChatPage.class, "matchingMembers").invoke(picker);
            int top = (int) method(GroupChatPage.class, "settingsListY").invoke(picker)
                    + (int) method(PhonePage.class, "contentTop").invoke(picker);
            int row = (int) method(GroupChatPage.class, "settingsRowHeight").invoke(picker);
            double x = PhoneOverlay.getPhoneWidth() / 2.0;
            for (int i = 0; i < members.size(); i++) {
                if (members.get(i).actor().kind() == com.huhutalk.common.chat.GroupChat.Kind.PLAYER) {
                    require(picker.mouseClicked(x, top + i * row + row / 2.0,
                            GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS), "Player row did not select");
                }
            }
            require(picker.mouseClicked(x, top - row / 2.0, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS),
                    "Selection confirmation did not register");
            groupSelectionConfirmed = true;
        }
    }

    private void acceptInvite() {
        var state = GroupVideoClient.state(groupId);
        if (state == null || state.status() != Status.JOINED
                || peerMedia.stream().anyMatch(media -> media.snapshot() == null)) return;
        if (soloCameraSample < 3) return;
        callId = state.call();
        for (int i = 0; i < peerMedia.size(); i++) require(peerStatus(i, Status.INVITED), "Missing invite for peer " + i);
        GroupVideoClient.toggleMute();
        send(0, Action.JOIN, -1);
        send(0, Action.SUBSCRIBE, 0);
        evidence.put("invitedPlayers", scene.players());
        enter(Phase.TWO);
    }

    private void captureSoloCamera(Minecraft mc) throws IOException, ReflectiveOperationException {
        soloCameraRenderFrame++;
        if (groupId == null || mc.player == null || PhoneOverlay.getCurrentPage() != callPage
                || PhoneOverlay.hasActiveAnimation()) return;
        var state = GroupVideoClient.state(groupId);
        if (state == null || state.status() != Status.JOINED) return;
        require(state.members().size() == 1 && state.members().getFirst().actor().id().equals(mc.player.getUUID()),
                "Camera switch fixture requires only the local player");
        boolean rear = soloCameraSample == 1;
        require(PlayerCallVideoCapture.isRear() == rear, "Unexpected local camera direction");
        if (localPreview == null) localPreview = field(PlayerCallVideoCapture.class, "previewCall");
        if (!state.call().equals(localPreview.get(null))) return;
        long revision = field(PlayerCallVideoCapture.class, "facingRevision").getLong(null);
        require(field(PlayerCallVideoCapture.class, "previewRevision").getLong(null) == revision,
                "Local frame belongs to a previous camera direction");
        var main = mc.getMainRenderTarget();
        var frame = TextureTarget.class.cast(field(PlayerCallVideoCapture.class, "target").get(null));
        var source = rear ? main
                : TextureTarget.class.cast(field(PlayerCallVideoCapture.class, "selfieTarget").get(null));
        String id = switch (soloCameraSample) {
            case 0 -> "solo-front";
            case 1 -> "solo-rear";
            default -> "solo-front-return";
        };
        int cropWidth = Math.min(source.viewWidth, Math.max(1, source.viewHeight * frame.width / frame.height));
        int cropHeight = Math.min(source.viewHeight, Math.max(1, source.viewWidth * frame.height / frame.width));
        Files.createDirectories(output());
        int[] alphaCounts = new int[256];
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try (var rgba = new NativeImage(frame.width, frame.height, false)) {
            RenderSystem.bindTexture(frame.getColorTextureId());
            // Screenshot.takeScreenshot forces opacity and hides the alpha used by GUI blending.
            rgba.downloadTexture(0, false);
            rgba.flipY();
            for (int y = 0; y < rgba.getHeight(); y++) {
                for (int x = 0; x < rgba.getWidth(); x++) {
                    alphaCounts[rgba.getPixelRGBA(x, y) >>> 24]++;
                }
            }
            rgba.writeToFile(output().resolve(id + "-frame-rgba.png"));
        } finally {
            RenderSystem.bindTexture(previousTexture);
        }
        try (var raw = Screenshot.takeScreenshot(frame); var screen = Screenshot.takeScreenshot(main)) {
            require(raw.getWidth() == 320 && raw.getHeight() == 480, "Unexpected local video frame size");
            raw.writeToFile(output().resolve(id + "-frame.png"));
            screen.writeToFile(output().resolve(id + "-screen.png"));
        }
        var camera = new LinkedHashMap<String, Object>();
        camera.put("rear", rear);
        camera.put("revision", revision);
        camera.put("switchAfterFrame", soloCameraSwitchFrame);
        camera.put("firstObservedFrame", soloCameraRenderFrame);
        camera.put("sourceFbo", List.of(source.width, source.height, source.viewWidth, source.viewHeight));
        camera.put("videoFrame", List.of(frame.width, frame.height));
        camera.put("captureCrop", List.of((source.viewWidth - cropWidth) / 2,
                (source.viewHeight - cropHeight) / 2, cropWidth, cropHeight));
        camera.put("displayFbo", List.of(main.width, main.height));
        camera.put("floatingScreen", PhoneOverlay.isFloatingScreen());
        camera.put("transparentPixels", alphaCounts[0]);
        camera.put("opaquePixels", alphaCounts[255]);
        camera.put("guiScale", mc.getWindow().getGuiScale());
        camera.put("fov", mc.options.fov().get());
        camera.put("cameraPitch", mc.player.getXRot());
        camera.put("cameraYaw", mc.player.getYRot());
        evidence.put(id, camera);
        pass(id + "-capture", id + "-frame.png", id + "-frame-rgba.png", id + "-screen.png", "group-video.json");
        if (++soloCameraSample < 3) {
            PlayerCallVideoCapture.toggleFacing();
            soloCameraSwitchFrame = soloCameraRenderFrame;
        }
    }

    private void addMaids(int target, Phase next) throws ReflectiveOperationException {
        if (PhoneOverlay.hasActiveAnimation() || memberCount() != 2 + joinedMaids) return;
        if (!openingRoster) {
            clickCall(PhoneOverlay.getPhoneWidth() / 2.0, PhoneText.px(8) + flipSize() * 0.75);
            openingRoster = true;
            return;
        }
        var current = PhoneOverlay.getCurrentPage();
        require(current instanceof PhonePage && current.getClass().getSimpleName().equals("GroupVideoRosterPage"),
                "Participant control did not open the group member page");
        PhonePage roster = PhonePage.class.cast(current);
        if (joinedMaids == target) {
            PhoneOverlay.popPage();
            openingRoster = false;
            enter(next);
            return;
        }
        var state = GroupVideoClient.state(groupId);
        int index = state.members().size();
        UUID expectedMaid = scene.maids().get(joinedMaids).id();
        require(state.ownedMaids().stream().filter(maid -> state.members().stream()
                        .noneMatch(member -> member.actor().equals(maid.actor()))).findFirst().orElseThrow().actor().id().equals(expectedMaid),
                "Unexpected maid in member-page row " + index);
        if (contentTop == null) {
            contentTop = method(PhonePage.class, "contentTop");
            scrollOffset = method(PhonePage.class, "scrollOffset");
            setScrollOffset = method(PhonePage.class, "setScrollOffset", int.class);
        }
        int width = PhoneOverlay.getPhoneWidth();
        int rowY = PhoneText.px(32) * (index + 1) + PhoneText.px(32) / 2;
        setScrollOffset.invoke(roster, Math.max(0, rowY - PhoneOverlay.getPhoneHeight() / 2));
        int y = Integer.class.cast(contentTop.invoke(roster)) + rowY - Integer.class.cast(scrollOffset.invoke(roster));
        require(y < PhoneOverlay.getPhoneHeight(), "Maid row is outside the visible phone");
        require(roster.mouseClicked(width - PhoneText.px(6) - width / 6.0, y, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS),
                "Maid join hitbox did not handle the click");
        joinedMaids++;
    }

    private void reopenInvite() {
        require(peerMedia.get(1).mediaPackets() == 0, "Deferred invitee received media before joining");
        if (!declinedLateInvite) {
            require(peerStatus(1, Status.INVITED), "Deferred invitation disappeared");
            send(1, Action.DECLINE, -1);
            declinedLateInvite = true;
            return;
        }
        if (!peerStatus(1, Status.ENDED)) return;
        send(1, Action.OPEN, -1);
        enter(Phase.TEN);
    }

    private void showSecondPage() throws ReflectiveOperationException {
        if (!subscribedLate) {
            if (!peerStatus(1, Status.INVITED)) return;
            send(1, Action.JOIN, -1);
            send(1, Action.SUBSCRIBE, 0);
            subscribedLate = true;
            return;
        }
        if (memberCount() != 10 || !peerStatus(1, Status.JOINED) || !voiceRoutes(true)) return;
        int width = PhoneOverlay.getPhoneWidth(), margin = PhoneText.px(8);
        int gap = Math.max(1, Math.min(PhoneText.px(7), width / 16));
        int size = Math.max(1, Math.min(PhoneText.px(38), (width - 2 * margin - 2 * gap) / 3));
        int y = phoneHeight() - margin - size - PhoneText.px(26) + PhoneText.px(9);
        clickCall(width - margin - PhoneText.px(12), y);
        require(callPage.groupPage() == 1, "Next page did not open");
        enter(Phase.SECOND);
    }

    private void beginWork(Minecraft mc) {
        require(offPagePacketsAtHost() == offPagePacketsAtSecondShot, "Page two received page-one video");
        if (!outsiderDenied) {
            var denied = peerHistory(OUTSIDER, GroupChatPayloads.Status.DENIED);
            if (denied == null) return;
            require(denied.messages().isEmpty() && denied.groups().isEmpty(), "Denied history exposed group data");
            outsiderDenied = true;
        }
        var server = mc.getSingleplayerServer();
        UUID ownerId = mc.player.getUUID();
        if (serverChange == null) {
            serverChange = server.submit(() -> {
                var owner = server.getPlayerList().getPlayer(ownerId);
                var level = owner.serverLevel();
                try {
                    var policy = SpaceService.socialPolicy(server);
                    var enabled = new SocialPolicyStore.ActivityPermissions(true, true);
                    var disabled = new SocialPolicyStore.ActivityPermissions(false, false);
                    // This long scenario also spends world requests on text judgment and persona initialization.
                    policy.setWorld(policy.world().withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                            .withDailyLimit(24).withActivityPermissions(enabled));
                    GroupChatService.handle(owner, new GroupChatPayloads.Request(UUID.randomUUID(),
                            GroupChatPayloads.Action.SEND, groupId, 0, GROUP_TOPIC, List.of()));
                    for (int i = 0; i < scene.maids().size(); i++) {
                        var maid = (EntityMaid) level.getEntity(scene.maidEntities().get(i));
                        var scope = new SocialPolicyStore.Scope(ownerId, scene.maids().get(i).id().toString());
                        policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                                .withActivityPermissions(i < 3 ? enabled : disabled));
                        if (i >= 3) continue;
                        maid.setNoAi(false);
                        maid.setHomeModeEnable(false);
                        require(maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_AXE), false).isEmpty(),
                                "The worker could not receive a legal axe at her station");
                    }
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
            return;
        }
        if (!serverChange.isDone()) return;
        serverChange.join();
        serverChange = null;
        workStartRequest = UUID.randomUUID();
        workStartNext = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
        workStartDeadline = workStartNext + TimeUnit.SECONDS.toNanos(10);
        enter(Phase.WORK_START);
    }

    private void askWorkers(Minecraft mc) throws IOException {
        long now = System.nanoTime();
        if (!workStartOk) {
            var response = hostMedia.takeResponse(workStartRequest);
            if (response != null) {
                workStartReceipts.add(Map.of("request", workStartRequest, "status", response.status(), "attempt", workStartBusy + 1));
                write("work-start-receipts.json", workStartReceipts);
                if (response.status() == GroupChatPayloads.Status.BUSY) {
                    require(++workStartBusy <= 5, "WORK_START BUSY retry limit exceeded");
                    workStartNext = now + TimeUnit.MILLISECONDS.toNanos(250L * workStartBusy);
                    workStartDeadline = workStartNext + TimeUnit.SECONDS.toNanos(10);
                } else {
                    require(response.status() == GroupChatPayloads.Status.OK, "WORK_START rejected: " + response.status());
                    workStartOk = true;
                    workStartDeadline = now + TimeUnit.SECONDS.toNanos(10);
                }
            }
            if (!workStartOk && workStartNext != 0 && now >= workStartNext) {
                groupMessage(workStartRequest, WORK_START_TEXT);
                workStartReceipts.add(Map.of("request", workStartRequest, "event", "sent", "attempt", workStartBusy + 1, "sentNanos", now));
                write("work-start-receipts.json", workStartReceipts);
                workStartNext = 0;
            }
            require(now < workStartDeadline, "WORK_START response missing; see work-start-receipts.json");
            if (!workStartOk) return;
        }
        if (!workStartPersisted) {
            var history = peerHistory(0, GroupChatPayloads.Status.OK);
            require(now < workStartDeadline, "WORK_START OK but persistent history missing");
            if (history == null) return;
            var starts = history.messages().stream().filter(message -> message.text().equals(WORK_START_TEXT)).toList();
            require(starts.size() <= 1, "WORK_START duplicated in persistent history");
            workStartPersisted = !starts.isEmpty();
            if (workStartPersisted) workStartSequence = starts.getFirst().sequence();
            workStartReceipts.add(Map.of("request", workStartRequest, "event", "history", "persisted", workStartPersisted, "sequence", workStartSequence, "observedNanos", now));
            write("work-start-receipts.json", workStartReceipts);
            require(workStartPersisted, "WORK_START OK but persisted message missing");
            workStartDeadline = now + TimeUnit.SECONDS.toNanos(10);
        }
        var sample = sampleWork(mc);
        require(now < workStartDeadline, sponsorQuestionRequest == null
                ? "WORK_START did not establish three active workers" : "Sponsored group question did not settle");
        if (sample == null || sample.workers().size() != 3
                || sample.workers().values().stream().anyMatch(worker -> worker.progress().terminal())) return;
        require(sample.order().terminal().isEmpty(), "The order finished before the working conversation");
        if (loopbackOnly) {
            workLease = hostMedia.floorState();
            if (workLease == null || !workLease.equals(GroupVideoClient.floorState())) return;
        } else if (!synthesisReady()) return;
        if (loopbackOnly && !observeSponsoredQuestion(mc, sample, now)) return;
        initialWork = sample;
        Actor worker = scene.maids().get(1);
        Member member = group.member(worker);
        require(member != null, "The named worker is missing from the group");
        workQuestion = new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND_MENTIONS,
                groupId, 0, GroupChat.mentionText(member) + " 请在群里用一句话说说你负责收集哪种原木，句末带上 WORKLOG8。",
                List.of(), null, null, List.of(new Mention(worker, 0)));
        enter(Phase.SPEECH);
        if (loopbackOnly) {
            workVideoQuestion = fourQuestion("请在视频里说出你负责收集哪种原木，以及自己的进度，句末读出 WORKLOG8。");
            paidFour.expectWork(new NightGroupVideoPaidFixture.WorkQuestions(member.name(), workQuestion.text(),
                    maidName(scene.maids().getFirst().id()), workVideoQuestion));
        }
        PacketDistributor.sendToServer(workQuestion.payload());
        retryWorkQuestionAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
        if (loopbackOnly) {
            sendFourTranscript(workLease, workVideoQuestion);
        } else {
            speechGate = tts.holdSynthesis(WORK_CODE);
            speechGate.release();
            PacketDistributor.sendToServer(new Transcript(callId,
                    "@小枫 请在视频里说出你负责收集哪种原木，以及自己的进度，句末读出 WORKLOG8。"));
        }
    }

    private void observeMaidSpeech(Minecraft mc) throws IOException, ReflectiveOperationException {
        if (retryWorkQuestionAt != 0) {
            if (System.nanoTime() < retryWorkQuestionAt) return;
            PacketDistributor.sendToServer(workQuestion.payload());
            retryWorkQuestionAt = 0;
        }
        var broadcast = workReplies(peerMedia.getFirst().groupMessages());
        require(broadcast.size() <= 1, "The peer received duplicate group reply broadcasts");
        if (workReply == null && !broadcast.isEmpty()) {
            var history = peerHistory(0, GroupChatPayloads.Status.OK);
            if (history == null) return;
            require(history.messages().stream().filter(message -> message.text().equals(workQuestion.text())).count() == 1,
                    "The retried group packet must commit exactly one question");
            var replies = workReplies(history.messages());
            require(replies.size() == 1 && replies.getFirst().equals(broadcast.getFirst()),
                    "The received group reply must match the single persisted reply");
            milestoneTopic = history.messages().stream().filter(message -> message.text().equals(GROUP_TOPIC))
                    .findFirst().orElseThrow(() -> new IllegalStateException("The peer could not read the ordinary group topic"));
            workReply = replies.getFirst();
            workChatSequence = history.messages().stream().filter(message -> message.text().equals(workQuestion.text()))
                    .findFirst().orElseThrow().sequence();
        }
        var paidAudio = loopbackOnly ? paidFour.workAudio() : null;
        if (loopbackOnly) {
            if (paidAudio == null || !paidAudio.downloaded().isDone()) return;
            workSpokenText = paidFour.receipts().stream().filter(row -> row.phase().equals("SPEECH")
                    && row.boundary().equals("tts") && row.status() == 200).findFirst().orElseThrow().words();
        } else if (speechGate.arrived().isDone() && workSpokenText == null) {
            workSpokenText = tts.synthesisTexts().stream().filter(text -> text.contains(WORK_CODE)).findFirst().orElseThrow();
            // Keep the completed work answer's tagged audio distinct from any later supplement.
            tts.holdSynthesis("UNUSEDWORKTAG");
        }
        if (workReply == null || (!loopbackOnly && !speechGate.downloaded().isDone())) return;
        require(workReply.sender().equals(scene.maids().get(1)), "The named group-chat worker did not answer");
        String hash = NightGroupVideoMediaProbe.hash(loopbackOnly ? paidAudio.audio() : speechGate.audio());
        UUID maid = scene.maids().getFirst().id();
        for (var media : List.of(hostMedia, peerMedia.get(0), peerMedia.get(1))) {
            var turns = media.speechHashes().entrySet().stream().filter(entry -> hash.equals(entry.getValue())).toList();
            if (turns.isEmpty()) return;
            require(turns.size() == 1 && maid.equals(media.spokenTurns().get(turns.getFirst().getKey())),
                    "The video worker's audio was misattributed or duplicated");
        }
        var after = sampleWork(mc);
        if (after == null) return;
        require(after.order() != null && initialWork.order().order().equals(after.order().order())
                && after.order().terminal().isEmpty(), "Replies must arrive while the same order is still running");
        if (initialWork.workers().equals(after.workers()) && after.order().delivered().values().stream().noneMatch(n -> n > 0)) return;
        if (!loopbackOnly) {
            require(after.groupTurns() - initialWork.groupTurns() >= 2, "Missing chat or video model reservation");
        }
        var spokenText = List.of(workSpokenText);
        require(mentionsAssignedLog(workReply.text(), initialWork.workers().get(workReply.sender().id()).item()),
                "The named chat worker did not report her leased item: " + workReply.text());
        require(spokenText.size() == 1 && mentionsAssignedLog(spokenText.getFirst(), initialWork.workers().get(maid).item()),
                "The video worker did not report her leased item exactly once: " + spokenText);
        require(hasChinese(spokenText.getFirst()) && hasChinese(workReply.text()),
                "The live Chinese progress question did not receive Chinese in both channels: " + spokenText);
        var workFloor = hostMedia.floorState();
        if (workFloor == null || PhoneOverlay.hasActiveAnimation()) return;
        if (workBoundaryGeneration < 0) {
            var answer = hostMedia.speechEvents().stream().filter(event -> hash.equals(event.audioHash())
                    && workFloor.join().equals(event.join()) && callId.equals(event.call())
                    && event.generation() == workFloor.generation()).findFirst();
            if (answer.isEmpty() || workFloor.cutoff() < answer.get().turn()) return;
            if (loopbackOnly && !verifyPaidWork(mc, after, answer.get(), hash)) return;
            workBoundaryGeneration = workFloor.generation();
            clickFloor(0);
            return;
        }
        if (workFloor.generation() <= workBoundaryGeneration) return;
        workEvidence.put("phaseBoundary", "actual UI interrupt after the verified work answer");
        workEvidence.put("model", MODEL);
        workEvidence.put("before", initialWork);
        workEvidence.put("after", after);
        workEvidence.put("groupReply", workReply);
        workEvidence.put("groupQuestion", workQuestion);
        workEvidence.put("videoMaid", maid);
        workEvidence.put("sha256", hash);
        workEvidence.put("tts", "local tagged test tone");
        workEvidence.put("spokenModelText", spokenText);
        write("working-group-conversation.json", workEvidence);
        pass("working-group-live-persona", "working-group-conversation.json");
        write("group-history-receipts.json", historyReceipts);
        pass("working-group-history-access", "group-history-receipts.json", "working-group-conversation.json");
        evidence.put("maidSpeech", Map.of("maid", maid, "sha256", hash, "synthesisRequests", tts.synthesisRequests(),
                "audioDownloads", tts.audioDownloads(), "tts", "loopback synthesized test tone"));
        milestoneBaseline = after;
        if (loopbackOnly) {
            require(tts.synthesisRequests() == (int) ((Map<?, ?>) cancelEvidence.get("after")).get("otherTts"),
                    "Strict WORK used the direct TTS listener");
            enter(Phase.MILESTONE_POSITIVE);
            return;
        }
        reportGate = tts.holdSynthesis(REPORT_CODE + "1");
        reportGate.release();
        enter(Phase.MILESTONE_POSITIVE);
    }

    private boolean verifyPaidWork(Minecraft mc, WorkState after, NightGroupVideoMediaProbe.SpeechEvent speech,
                                   String hash) throws IOException {
        if (playedAt(speech) == Long.MAX_VALUE) return false;
        require(workLease.call().equals(speech.call()) && workLease.join().equals(speech.join())
                        && workLease.generation() == speech.generation(), "WORK playback changed the joined lease");
        var video = GroupVideoClient.visibleLines(groupId).stream().filter(line ->
                callId.equals(line.call()) && workVideoQuestion.equals(line.text())).findFirst().orElse(null);
        if (video == null) return false;
        var captures = paidFour.receipts().stream().filter(row -> row.phase().equals("SPEECH")).toList();
        require(captures.stream().allMatch(row -> row.status() == 200 && row.account().equals("host")),
                "Unexpected WORK supplier request");
        var models = captures.stream().filter(row -> row.boundary().equals("llm")).toList();
        require(models.size() == 2 && captures.size() == 4
                        && captures.stream().filter(row -> row.boundary().equals("tts")).count() == 1
                        && captures.stream().filter(row -> row.boundary().equals("audio")).count() == 1,
                "Unexpected WORK supplier stage count");
        UUID chatMaid = workReply.sender().id();
        UUID videoMaid = speech.maid();
        var chat = models.stream().filter(row -> character(row).equals(maidName(chatMaid))).findFirst().orElseThrow();
        var spoken = models.stream().filter(row -> character(row).equals(maidName(videoMaid))).findFirst().orElseThrow();
        require(!chatMaid.equals(videoMaid) && workReply.text().equals(
                        com.google.gson.JsonParser.parseString(chat.words()).getAsJsonObject().get("text").getAsString())
                        && spoken.words().equals(workSpokenText)
                        && captures.stream().filter(row -> !row.boundary().equals("llm"))
                                .allMatch(row -> hash.equals(row.audioHash()) && spoken.prompt().equals(row.prompt())),
                "WORK replies and supplier stages did not match delivery");
        verifyWorkProjection(chat.prompt(), initialWork.workers().get(chatMaid), after.workers().get(chatMaid));
        verifyWorkProjection(spoken.prompt(), initialWork.workers().get(videoMaid), after.workers().get(videoMaid));
        var audience = new ArrayList<Object>();
        audience.add(speech);
        for (int i = 0; i < 2; i++) {
            var peer = peerMedia.get(i);
            var event = peer.speechEvents().stream().filter(row -> hash.equals(row.audioHash())).findFirst().orElseThrow();
            require(callId.equals(event.call()) && videoMaid.equals(event.maid()) && event.turn() == speech.turn(),
                    "WORK peer received a different call or turn");
            if ("TrackedSpeech".equals(event.protocol())) {
                UUID peerPlayer = peers.get(i).joinedPlayer().getUUID();
                boolean acknowledged = simulatedTerminals.stream().anyMatch(row ->
                        peerPlayer.equals(row.get("player"))
                        && row.get("submission") instanceof FloorInput input
                        && event.call().equals(input.call()) && event.join().equals(input.join())
                        && event.generation() == input.generation() && event.turn() == input.value()
                        && input.action() == FloorAction.FAILED);
                if (!acknowledged) return false;
            }
            audience.add(event);
        }
        if (ledgerSample == null) {
            sampleCancelLedger(mc.getSingleplayerServer());
            return false;
        }
        if (!ledgerSample.isDone()) return false;
        var rows = ledgerSample.join();
        ledgerSample = null;
        var newRows = rows.stream().filter(row -> !cancelLedgerBefore.contains(row)).toList();
        var direct = workSourceRows(rows, workStartSequence);
        var sponsored = workSourceRows(rows, sponsorSequence);
        var text = newRows.stream().filter(row -> row.event().source() == Source.GROUP_MESSAGE
                && row.event().sequence() == workChatSequence).toList();
        var voice = newRows.stream().filter(row -> row.event().source() == Source.VIDEO_TRANSCRIPT
                && row.event().sequence() == video.sequence()).toList();
        if (text.isEmpty() || voice.size() < 2
                || java.util.stream.Stream.of(sponsored, text, voice).flatMap(List::stream)
                        .anyMatch(row -> row.settledAt() == null)) return false;
        UUID host = mc.player.getUUID();
        require(direct.isEmpty() && rows.containsAll(cancelLedgerBefore),
                "Direct WORK_START or FOUR ledger changed during named speech");
        verifyWorkStages(sponsored, Set.of(Stage.JUDGMENT, Stage.REPLY), null, null, host, PayerType.SPONSOR);
        verifyWorkStages(text, Set.of(Stage.REPLY), null, chatMaid, host, PayerType.PERSONAL);
        verifyWorkStages(voice, Set.of(Stage.REPLY, Stage.SYNTHESIS), callId, videoMaid, host, PayerType.PERSONAL);
        var textPayment = text.getFirst();
        var videoPayment = voice.getFirst();
        require(!textPayment.requestId().equals(videoPayment.requestId()),
                "WORK text and video shared a payment request");
        milestoneLedgerBaseline = rows;
        workEvidence.put("paidCaptures", captures);
        workEvidence.put("directWorkPayment", direct);
        workEvidence.put("sponsoredQuestionPayment", sponsored);
        workEvidence.put("workPayment", List.of(sponsored, text, voice));
        workEvidence.put("textPaymentScope", Map.of("group", textPayment.group(),
                "source", textPayment.event(), "requestId", textPayment.requestId()));
        workEvidence.put("videoPaymentScope", Map.of("group", videoPayment.group(),
                "source", videoPayment.event(), "requestId", videoPayment.requestId(), "call", videoPayment.call()));
        workEvidence.put("legacyGroupPlayerDelta", after.groupTurns() - initialWork.groupTurns());
        workEvidence.put("lease", workLease);
        workEvidence.put("acceptedVideoQuestion", video);
        workEvidence.put("audiencePlayback", audience);
        workEvidence.put("hostPlayedNanos", playedAt(speech));
        write("group-video-work-payment.json", workEvidence);
        return true;
    }

    private boolean observeSponsoredQuestion(Minecraft mc, WorkState sample, long now) throws IOException {
        if (sponsorQuestionRequest == null) {
            if (ledgerSample == null) {
                sampleCancelLedger(mc.getSingleplayerServer());
                return false;
            }
            if (!ledgerSample.isDone()) return false;
            var rows = ledgerSample.join();
            ledgerSample = null;
            var direct = workSourceRows(rows, workStartSequence);
            write("work-direct-payment.json", Map.of("sequence", workStartSequence, "observedNanos", now, "rows", direct));
            require(direct.isEmpty() && rows.containsAll(cancelLedgerBefore), "Direct dispatch or FOUR ledger mismatch");
            directWork = sample;
            sponsorQuestionRequest = UUID.randomUUID();
            workStartDeadline = now + TimeUnit.SECONDS.toNanos(25);
            write("work-direct-order.json", Map.of("observedNanos", now, "sequence", workStartSequence,
                    "request", workStartRequest, "state", directWork));
            write("work-sponsor-state.json", Map.of("sentNanos", now, "request", sponsorQuestionRequest));
            groupMessage(sponsorQuestionRequest, SPONSOR_QUESTION);
            return false;
        }
        require(now < workStartDeadline, "Sponsored group question did not settle");
        require(sample.order().order().equals(directWork.order().order())
                        && sample.order().assignments().size() == directWork.order().assignments().size()
                        && sample.order().assignments().stream().allMatch(assignment ->
                            directWork.order().assignments().stream().anyMatch(original ->
                                original.maid().equals(assignment.maid()) && original.item().equals(assignment.item())
                                && original.quantity() == assignment.quantity() && original.goal().equals(assignment.goal())))
                        && sample.workers().keySet().equals(directWork.workers().keySet()),
                "Sponsored question changed the direct assignments");
        if (!sponsorQuestionOk) {
            var response = hostMedia.takeResponse(sponsorQuestionRequest);
            if (response == null) return false;
            write("work-sponsor-state.json", Map.of("observedNanos", now, "request", sponsorQuestionRequest,
                    "status", response.status()));
            require(response.status() == GroupChatPayloads.Status.OK, "Sponsored group packet rejected");
            sponsorQuestionOk = true;
        }
        UUID host = mc.player.getUUID();
        if (sponsorAnswer == null) {
            var history = peerHistory(0, GroupChatPayloads.Status.OK);
            if (history == null) return false;
            var queries = history.messages().stream().filter(row -> SPONSOR_QUESTION.equals(row.text())).toList();
            require(queries.size() <= 1, "Sponsored question duplicated");
            if (queries.isEmpty()) return false;
            var query = queries.getFirst();
            require(query.sequence() > workStartSequence && query.sender().equals(Actor.player(host)),
                    "Sponsored question source does not match the host");
            if (sponsorSequence == 0) {
                sponsorSequence = query.sequence();
                write("work-sponsor-source.json", Map.of("sequence", sponsorSequence,
                        "persistedMillis", query.timestampMillis(), "observedNanos", now));
            }
            var answers = history.messages().stream().filter(row -> SPONSOR_ANSWER.equals(row.text())).toList();
            require(answers.size() <= 1, "Sponsored answer duplicated");
            if (answers.isEmpty()) return false;
            sponsorAnswer = answers.getFirst();
            require(sponsorAnswer.sequence() > sponsorSequence && sponsorAnswer.sender().kind() == Kind.MAID
                            && sponsorAnswer.quote() != null && sponsorAnswer.quote().sequence() == sponsorSequence,
                    "Sponsored answer lacks its persisted query anchor");
        }
        if (ledgerSample == null) {
            sampleCancelLedger(mc.getSingleplayerServer());
            return false;
        }
        if (!ledgerSample.isDone()) return false;
        var rows = ledgerSample.join();
        ledgerSample = null;
        var direct = workSourceRows(rows, workStartSequence);
        var sponsored = workSourceRows(rows, sponsorSequence);
        write("work-direct-payment.json", Map.of("sequence", workStartSequence, "observedNanos", now, "rows", direct));
        write("work-sponsor-payment.json", Map.of("sequence", sponsorSequence, "observedNanos", now,
                "answer", sponsorAnswer, "rows", sponsored));
        require(direct.isEmpty() && rows.containsAll(cancelLedgerBefore), "Direct dispatch or FOUR ledger mismatch");
        if (sponsored.size() < 2 || sponsored.stream().anyMatch(row -> row.settledAt() == null)) return false;
        verifyWorkStages(sponsored, Set.of(Stage.JUDGMENT, Stage.REPLY), null, null, host, PayerType.SPONSOR);
        require(sponsored.stream().allMatch(row -> row.authorizationVersion() == resumedWorkSponsor.version()
                        && row.dailyLimit() == resumedWorkSponsor.dailyLimit() && row.dailyLimit() == 20
                        && "dashscope-llm".equals(row.provider()) && !cancelLedgerBefore.contains(row)
                        && (row.stage() == Stage.JUDGMENT
                            || sponsorAnswer.sender().id().equals(row.maid()))),
                "Sponsored stages did not use the resumed authorization and answering maid");
        var captures = paidFour.receipts().stream().filter(row -> row.phase().equals("WORK_START")
                && row.status() == 200 && row.prompt() != null
                && (row.words().contains(SPONSOR_ANSWER) || row.words().contains("\"followup\""))).toList();
        require(captures.size() == 2 && captures.getFirst().prompt().has("characters")
                        && captures.getLast().prompt().has("replyTo"), "Missing isolated sponsored HTTP receipts");
        var judgment = captures.getFirst();
        var reply = captures.getLast();
        var selected = com.google.gson.JsonParser.parseString(judgment.words()).getAsJsonObject();
        var choices = judgment.prompt().getAsJsonArray("characters");
        require(selected.get("quote").getAsLong() == sponsorSequence
                        && reply.prompt().get("replyTo").getAsLong() == sponsorSequence
                        && choices.get(selected.get("candidate").getAsInt()).getAsJsonObject().get("name")
                            .equals(reply.prompt().get("character"))
                        && maidName(sponsorAnswer.sender().id()).equals(reply.prompt().get("character").getAsString())
                        && judgment.nanos() < reply.nanos(), "Sponsored HTTP receipts do not match the persisted turn");
        write("work-sponsor-http.json", captures);
        return true;
    }

    private List<GroupPaymentService.Entry> workSourceRows(List<GroupPaymentService.Entry> rows, long sequence) {
        return rows.stream().filter(row -> groupId.equals(row.group())
                && row.event().source() == Source.GROUP_MESSAGE && row.event().sequence() == sequence).toList();
    }

    private void verifyWorkStages(List<GroupPaymentService.Entry> rows, Set<Stage> stages, UUID call,
                                  UUID maid, UUID host, PayerType payerType) {
        require(rows.size() == stages.size() && rows.stream().map(GroupPaymentService.Entry::stage)
                        .collect(java.util.stream.Collectors.toSet()).equals(stages)
                        && rows.stream().allMatch(row -> row.requestId().equals(rows.getFirst().requestId())
                                && groupId.equals(row.group()) && java.util.Objects.equals(call, row.call())
                                && (maid == null || maid.equals(row.maid())) && host.equals(row.payer())
                                && host.equals(row.requester()) && payerType == row.payerType()
                                && row.status() == GroupPaymentService.Status.SUCCEEDED && row.usage() != null
                                && row.submittedAt() != null),
                "WORK payment stages did not match the expected request and payer: " + rows);
    }

    private static void verifyWorkProjection(JsonObject prompt, WorkerState before, WorkerState after) {
        var facts = prompt.getAsJsonObject("taskFacts");
        require(before != null && after != null && before.item().equals(after.item())
                        && before.item().equals(facts.get("memberTask").getAsString()),
                "WORK prompt did not describe its worker's assignment");
        var lower = workCounts(before);
        var upper = workCounts(after);
        for (String key : List.of("required", "confirmed_for_goal", "verified_delivery")) {
            int observed = NightGroupVideoPaidFixture.count(facts, key);
            require(observed >= 0 && observed >= NightGroupVideoPaidFixture.count(lower, key)
                            && observed <= NightGroupVideoPaidFixture.count(upper, key),
                    "WORK prompt count outside the observed progress bounds: " + key);
        }
    }

    private static JsonObject workCounts(WorkerState state) {
        require(state.facts() != null && state.facts().get("counts_verified").getAsBoolean(),
                "WORK progress sample lacks verified counts");
        for (var entry : state.facts().getAsJsonArray("requirements")) {
            var counts = entry.getAsJsonObject();
            if (state.item().equals(counts.get("item").getAsString())) return counts;
        }
        throw new IllegalStateException("WORK progress sample lacks the assigned item");
    }

    private boolean exerciseFloor(Minecraft mc) throws IOException, ReflectiveOperationException {
        if (floorRestored) return true;
        if (PhoneOverlay.hasActiveAnimation()) return false;
        var state = hostMedia.floorState();
        if (state == null || !state.equals(GroupVideoClient.floorState())) return false;
        var server = mc.getSingleplayerServer();
        UUID owner = mc.player.getUUID();
        if (floorRestoring) {
            if (!serverChange.isDone()) return false;
            serverChange.join();
            serverChange = null;
            paidFour.close();
            paidClosed = true;
            for (String check : FLOOR_CHECKS) pass(check, "group-video-floor.json");
            floorRestored = true;
            return true;
        }
        if (!floorConfigured) {
            require(!state.enabled() && state.frequency() == 2 && state.manage(),
                    "Unexpected default group video floor settings");
            if (!configureFourSponsor(mc)) return false;
            floorGeneration = state.generation();
            floorConfigured = true;
            clickFloor(1);
            return false;
        }
        if (floorFirst == null) {
            if (!state.enabled()) return false;
            if (floorEnabledAt == 0) {
                var clientFloor = GroupVideoClient.floorState();
                if (clientFloor == null || !callId.equals(clientFloor.call())
                        || !state.join().equals(clientFloor.join())
                        || state.generation() != clientFloor.generation()
                        || !clientFloor.enabled() || clientFloor.frequency() != state.frequency()) return false;
                floorEnabledAt = System.nanoTime();
                clickFloor(2);
                return false;
            }
            if (state.frequency() != 1 || System.nanoTime() - floorEnabledAt < TimeUnit.SECONDS.toNanos(3)) return false;
            require(hostMedia.speechEvents().isEmpty(), "Unexpected speech before the first FOUR transcript");
            var requests = fourModels();
            long now = System.nanoTime();
            // A full 60 s rolling window would exceed the 100 s FOUR budget.
            if (busyStartedAt == 0) busyStartedAt = now;
            if (quietStartedAt == 0 && now - busyStartedAt >= TimeUnit.SECONDS.toNanos(21)) {
                require(requests.isEmpty(), "Paid model attempted while a simulated peer was busy");
                quietStartedAt = now;
                nextPeerSignal = now;
            }
            if (now >= nextPeerSignal) {
                nextPeerSignal = now + TimeUnit.MILLISECONDS.toNanos(500);
                var peerState = peerMedia.getFirst().floorState();
                require(peerState != null && callId.equals(peerState.call()), "Missing simulated floor lease identity");
                peers.getFirst().sendPayload(new FloorInput(peerState.call(), peerState.join(), peerState.generation(),
                        quietStartedAt == 0 ? FloorAction.ACTIVITY : FloorAction.QUIET, 0));
            }
            if (requests.isEmpty()) return false;
            var first = requests.getFirst();
            require(quietStartedAt != 0 && first.nanos() - quietStartedAt >= TimeUnit.SECONDS.toNanos(20),
                    "Paid idle model attempted before the simulated peer's quiet threshold");
            require(requests.size() == 1 && first.status() == 200 && first.account().equals("host")
                            && first.prompt().has("character")
                            && first.prompt().get("request").getAsString().isEmpty()
                            && first.prompt().get("quotedLine").getAsString().isEmpty()
                            && first.prompt().getAsJsonObject("lines").isEmpty(),
                    "Expected one sponsored idle reply with empty request and no call lines");
            firstPaidIdle = first;
            floorFirst = paidFour.holdSynthesis(FLOOR_FIRST);
            questionSentAt = System.nanoTime();
            sendFourTranscript(state, fourQuestion(FLOOR_QUESTION));
            return false;
        }
        if (floorSecond == null) {
            signalFourPeer(state, FloorAction.QUIET);
            if (!floorFirst.arrived().isDone()) return false;
            var models = fourModels();
            require(models.size() == 2 && hostMedia.speechEvents().isEmpty(),
                    "Supplement started before first synthesis release");
            verifyFirst(models.get(1), FLOOR_QUESTION, FLOOR_FIRST);
            if (floorMediaDeadline == 0) floorMediaDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
            if (System.nanoTime() < floorMediaDeadline) return false;
            floorSecond = releasedHold(FLOOR_SECOND);
            floorFirst.release();
            return false;
        }
        var models = fourModels();
        if (pairCompletedAt == 0) {
            signalFourPeer(state, FloorAction.QUIET);
            var first = fourPlayed(state, floorFirst);
            var second = fourPlayed(state, floorSecond);
            if (first == null || second == null || state.cutoff() < second.turn()) return false;
            require(models.size() == 3 && second.turn() > first.turn(), "Expected two played requests");
            verifySupplement(models.get(2), FLOOR_QUESTION, FLOOR_FIRST, FLOOR_SECOND, first);
            require(!first.maid().equals(second.maid()) && maidName(second.maid()).equals(character(models.get(2))),
                    "Second playback did not match the paid character");
            requirePeerSpeech(first);
            requirePeerSpeech(second);
            paidRounds.add(Map.of("state", state, "first", first, "second", second));
            require(state.generation() == floorGeneration, "Pair left the original joined generation");
            pairCompletedAt = System.nanoTime();
            clickFloor(1);
            return false;
        }
        if (interruptFirst == null) {
            signalFourPeer(state, FloorAction.QUIET);
            require(models.size() == 3 && state.generation() == floorGeneration,
                    "Paid pair count or generation changed before interruption round");
            if (state.enabled() || System.nanoTime() - pairCompletedAt < INTERRUPT_ROUND_DELAY_NANOS) return false;
            interruptFirst = releasedHold(INTERRUPT_FIRST);
            interruptSecond = paidFour.holdSynthesis(INTERRUPT_SECOND);
            sendFourTranscript(state, fourQuestion(INTERRUPT_QUESTION));
            return false;
        }
        if (interruptState == null) {
            signalFourPeer(state, FloorAction.QUIET);
            if (!interruptSecond.arrived().isDone()) return false;
            var first = fourPlayed(state, interruptFirst);
            if (first == null) return false;
            var pcm = floorTone("FOUR_PRE", owner, playedAt(first), -1);
            if (pcm == null) return false;
            var interruptModels = fourModels();
            require(interruptModels.size() == 5, "Expected exactly two interruption requests");
            verifyFirst(interruptModels.get(3), INTERRUPT_QUESTION, INTERRUPT_FIRST);
            verifySupplement(interruptModels.get(4), INTERRUPT_QUESTION, INTERRUPT_FIRST, INTERRUPT_SECOND, first);
            requirePeerSpeech(first);
            preInterruptPcm = pcm;
            floorPcmSequence = pcm.sequence();
            interruptState = state;
            paidRounds.add(Map.of("state", state, "first", first, "heldWords", INTERRUPT_SECOND));
            clickFloor(0);
            return false;
        }
        if (floorReleasedAt == 0) {
            if (state.generation() <= floorGeneration) return false;
            require(state.generation() == floorGeneration + 1 && state.join().equals(interruptState.join())
                            && callId.equals(state.call()) && state.cutoff() == interruptState.cutoff()
                            && state.interrupt() > interruptState.interrupt()
                            && hostMedia.floorEvents().stream().anyMatch(event -> event.payload() instanceof FloorInput input
                                && input.action() == FloorAction.INTERRUPT && callId.equals(input.call())
                                && state.join().equals(input.join()) && input.generation() == floorGeneration
                                && input.value() == state.interrupt()),
                    "Missing correlated interrupt and new cutoff/lease");
            paidRounds.add(Map.of("postInterrupt", state));
            floorInvalidatedAt = System.nanoTime();
            interruptSecond.release();
            floorReleasedAt = System.nanoTime();
            nextPeerSignal = 0;
            return false;
        }
        String interrupted = NightGroupVideoMediaProbe.hash(interruptSecond.audio());
        require(!hostMedia.receivedSpeech(interrupted)
                        && peerMedia.stream().noneMatch(probe -> probe.receivedSpeech(interrupted)),
                "Interrupted synthesis reached the host or peers");
        if (freshPlayedGeneration >= 0) {
            if (state.generation() <= freshPlayedGeneration) return false;
            require(models.size() == 6, "Unexpected extra paid FOUR model request");
            if (ledgerSample == null) {
                ledgerSample = server.submit(() -> {
                    try {
                        var payments = GroupChatScheduler.payments(server);
                if (loopbackOnly) {
                    if (cancelPayments == null) cancelPayments = payments;
                    require(cancelPayments == payments, "Strict payment runtime changed between FOUR and WORK");
                }
                return payments.ledger().stream()
                                .filter(row -> callId.equals(row.call())).toList();
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
                return false;
            }
            if (!ledgerSample.isDone()) return false;
            fourLedger = ledgerSample.join();
            ledgerSample = null;
            if (fourLedger.size() < 11 || fourLedger.stream().anyMatch(row -> row.settledAt() == null)) return false;
            verifyFourLedger(owner, models);
            for (String check : FLOOR_CHECKS) pass(check, "group-video-floor.json");
            enter(Phase.FOUR_CANCEL);
            return false;
        }
        if (state.enabled() || !interruptSecond.downloaded().isDone()) return false;
        signalFourPeer(state, FloorAction.ACTIVITY);
        if (floorFresh == null) {
            var pcm = floorTone("FOUR_POST", owner, floorInvalidatedAt, floorPcmSequence);
            if (pcm == null) return false;
            require(models.size() == 5 && state.generation() == floorGeneration + 1,
                    "Unexpected request or generation before fresh input");
            floorPcm = pcm;
            floorFresh = releasedHold(FLOOR_FRESH);
            sendFourTranscript(state, fourQuestion(FLOOR_FRESH));
            return false;
        }
        var fresh = fourPlayed(state, floorFresh);
        if (fresh == null || state.cutoff() < fresh.turn()) return false;
        require(models.size() == 6 && fresh.maid().equals(scene.maids().getFirst().id()),
                "Expected one fresh paid request and named playback");
        verifyFirst(models.getLast(), FLOOR_FRESH, FLOOR_FRESH);
        paidRounds.add(Map.of("state", state, "fresh", fresh));
        freshPlayedGeneration = state.generation();
        clickFloor(0);
        return false;
    }

    private NightGroupVideoPaidFixture.Hold releasedHold(String words) {
        var hold = paidFour.holdSynthesis(words);
        hold.release();
        return hold;
    }

    private String fourQuestion(String tag) {
        return GroupChat.mentionText(group.member(scene.maids().getFirst())) + " " + tag;
    }

    private String maidName(UUID maid) {
        return group.member(Actor.maid(maid)).name();
    }

    private static String character(NightGroupVideoPaidFixture.Receipt model) {
        return model.prompt().get("character").getAsString();
    }

    private List<NightGroupVideoPaidFixture.Receipt> fourModels() {
        var receipts = paidFour.receipts();
        require(receipts.stream().allMatch(row -> row.status() == 200 && row.account().equals("host")),
                "Unexpected FOUR supplier rejection");
        return receipts.stream().filter(row -> row.boundary().equals("llm")).toList();
    }

    private void verifyFirst(NightGroupVideoPaidFixture.Receipt model, String question, String words) {
        require(model.words().equals(words) && fourQuestion(question).equals(model.prompt().get("request").getAsString())
                        && group.member(scene.maids().getFirst()).name().equals(character(model))
                        && model.prompt().get("quotedLine").getAsString().isEmpty()
                        && !model.instruction().contains(NightGroupVideoPaidFixture.DISTINCT),
                "Named paid reply did not match the original request");
    }

    private void verifySupplement(NightGroupVideoPaidFixture.Receipt model, String tag, String firstWords,
                                  String secondWords, NightGroupVideoMediaProbe.SpeechEvent first) {
        var prompt = model.prompt();
        String question = fourQuestion(tag);
        var lines = prompt.getAsJsonObject("lines").asMap().values().stream().map(value -> value.getAsString()).toList();
        require(first.maid().equals(scene.maids().getFirst().id()) && playedAt(first) < model.nanos()
                        && !maidName(first.maid()).equals(character(model)) && model.words().equals(secondWords)
                        && question.equals(prompt.get("request").getAsString())
                        && firstWords.equals(prompt.get("quotedLine").getAsString())
                        && lines.size() == 2 && lines.containsAll(List.of(question, firstWords))
                        && model.instruction().contains(NightGroupVideoPaidFixture.DISTINCT),
                "Supplement did not use the original question and actual played-first line");
    }

    private long playedAt(NightGroupVideoMediaProbe.SpeechEvent speech) {
        return hostMedia.floorEvents().stream().filter(event -> event.payload() instanceof FloorInput input
                        && input.action() == FloorAction.PLAYED && speech.call().equals(input.call())
                        && speech.join().equals(input.join()) && input.generation() == speech.generation()
                        && input.value() == speech.turn())
                .mapToLong(NightGroupVideoMediaProbe.FloorEvent::nanos).min().orElse(Long.MAX_VALUE);
    }

    private NightGroupVideoMediaProbe.SpeechEvent fourPlayed(FloorState state, NightGroupVideoPaidFixture.Hold hold) {
        String hash = NightGroupVideoMediaProbe.hash(hold.audio());
        return hostMedia.speechEvents().stream().filter(event -> hash.equals(event.audioHash())
                        && "TrackedSpeech".equals(event.protocol()) && callId.equals(event.call())
                        && state.join().equals(event.join()) && event.generation() == state.generation()
                        && playedAt(event) != Long.MAX_VALUE).findFirst().orElse(null);
    }

    private void requirePeerSpeech(NightGroupVideoMediaProbe.SpeechEvent tracked) {
        var peer = peerMedia.getFirst();
        var lease = peer.floorState();
        require(lease != null && peer.speechEvents().stream().anyMatch(row ->
                        "TrackedSpeech".equals(row.protocol()) && lease.join().equals(row.join())
                        && row.turn() == tracked.turn() && row.generation() == tracked.generation()
                        && tracked.audioHash().equals(row.audioHash()) && tracked.maid().equals(row.maid())
                        && callId.equals(row.call())),
                "Joined simulated peer missed matching tracked audio");
    }

    private void signalFourPeer(FloorState host, FloorAction action) {
        long now = System.nanoTime();
        if (now < nextPeerSignal) return;
        var peer = peerMedia.getFirst().floorState();
        if (peer == null || !host.call().equals(peer.call()) || host.generation() != peer.generation()) return;
        nextPeerSignal = now + TimeUnit.MILLISECONDS.toNanos(500);
        peers.getFirst().sendPayload(new FloorInput(peer.call(), peer.join(), peer.generation(), action, 0));
    }

    private void verifyFourLedger(UUID owner, List<NightGroupVideoPaidFixture.Receipt> models) {
        var replies = fourLedger.stream().filter(row -> row.stage() == Stage.REPLY)
                .sorted(java.util.Comparator.comparingLong(GroupPaymentService.Entry::reservedAt)).toList();
        require(fourLedger.size() == 11 && replies.size() == models.size(), "Unexpected FOUR stage count");
        for (int i = 0; i < replies.size(); i++) {
            var reply = replies.get(i);
            var model = models.get(i);
            boolean sponsor = i == 0 || i == 2 || i == 4;
            var stages = fourLedger.stream().filter(row -> row.requestId().equals(reply.requestId())).toList();
            require(stages.size() == (i == 0 ? 1 : 2) && reply.maid() != null
                            && maidName(reply.maid()).equals(character(model))
                            && reply.event().source() == (i == 0 ? Source.IDLE_EPOCH : Source.VIDEO_TRANSCRIPT)
                            && reply.trigger() == (i == 0 ? Trigger.IDLE : sponsor ? Trigger.CONTEXT : Trigger.EXPLICIT)
                            && stages.stream().allMatch(row -> groupId.equals(row.group()) && owner.equals(row.payer())
                                && owner.equals(row.requester()) && row.payerType() == (sponsor ? PayerType.SPONSOR : PayerType.PERSONAL)
                                && reply.maid().equals(row.maid()) && reply.event().equals(row.event())
                                && row.status() == GroupPaymentService.Status.SUCCEEDED && row.submittedAt() != null
                                && row.usage() != null && row.units() == (sponsor ? 1 : 0)
                                && row.dailyLimit() == (sponsor ? FOUR_SPONSOR_LIMIT : 0))
                            && (i == 0 || stages.stream().anyMatch(row -> row.stage() == Stage.SYNTHESIS)),
                    "FOUR ledger did not match paid request, speaker, payer or settlement");
            var supplier = paidFour.receipts().stream().filter(row -> row.words().equals(model.words())).toList();
            String hash = i == 0 ? "" : NightGroupVideoMediaProbe.hash(
                    List.of(floorFirst, floorSecond, interruptFirst, interruptSecond, floorFresh).get(i - 1).audio());
            require(supplier.size() == (i == 0 ? 1 : 3)
                            && (i == 0 || supplier.stream().filter(row -> !row.boundary().equals("llm"))
                                .allMatch(row -> row.prompt().equals(model.prompt()) && hash.equals(row.audioHash()))
                                && supplier.stream().anyMatch(row -> row.boundary().equals("tts"))
                                && supplier.stream().anyMatch(row -> row.boundary().equals("audio"))),
                    "FOUR supplier stages did not match the paid reply");
            if (i == 2 || i == 4) {
                var first = replies.get(i - 1);
                require(reply.event().equals(first.event()) && !reply.requestId().equals(first.requestId())
                                && !reply.maid().equals(first.maid()),
                        "FOUR supplement did not retain the source event with a distinct request and speaker");
            } else if (i > 1) {
                require(reply.event().sequence() > replies.get(i - 1).event().sequence(),
                        "Independent FOUR round reused an earlier transcript event");
            }
        }
    }

    private void sendFourTranscript(FloorState state, String words) {
        var hostState = GroupVideoClient.floorState();
        require(hostState != null && callId.equals(state.call()) && state.call().equals(hostState.call())
                        && state.join().equals(hostState.join()) && state.generation() == hostState.generation()
                        && NetworkRegistry.hasChannel(Minecraft.getInstance().getConnection(), JoinedTranscriptV2.TYPE.id()),
                "FOUR host joined transcript channel or accepted lease unavailable");
        PacketDistributor.sendToServer(new JoinedTranscriptV2(state.call(), state.join(), state.generation(),
                ++fourTranscriptSequence, words, 0));
    }

    private boolean configureFourSponsor(Minecraft mc) {
        var listener = mc.getConnection();
        require(GroupDialoguePaymentClient.budgetAvailable(listener),
                "FOUR host group sponsor budget channel unavailable");
        long now = System.nanoTime();
        if (sponsorSentAt != 0 && sponsorReceipt == null) {
            require(now - sponsorSentAt < TimeUnit.SECONDS.toNanos(8), "FOUR host sponsor receipt missing");
            return false;
        }
        var action = GroupDialoguePaymentPayloads.Action.READ;
        if (sponsorReceipt != null) {
            var receipt = sponsorReceipt;
            var sponsor = receipt.sponsor();
            sponsorEvidence.add(Map.of("exchange", receipt.exchange(), "group", groupId, "nanos", now,
                    "result", receipt.result(), "action", sponsorEnableSent ? "ENABLE" : "READ",
                    "sponsor", sponsor == null ? Map.of() : sponsor));
            require(receipt.result() == GroupDialoguePaymentPayloads.Result.OK && sponsor != null,
                    "FOUR host group sponsor action rejected: " + receipt.result());
            if (sponsorEnableSent) {
                require(sponsor.enabled() && sponsor.own() && !sponsor.paused()
                                && sponsor.dailyLimit() == FOUR_SPONSOR_LIMIT,
                        "FOUR host sponsor receipt does not confirm the fixture cap");
                return true;
            }
            require(sponsor.mayEnable(), "FOUR host group sponsor consent unavailable");
            if (now - sponsorSentAt < TimeUnit.MILLISECONDS.toNanos(150)) {
                sponsorEvidence.removeLast();
                return false;
            }
            action = GroupDialoguePaymentPayloads.Action.ENABLE;
        }
        var prior = sponsorReceipt;
        var request = new GroupDialoguePaymentPayloads.Request(UUID.randomUUID(), prior == null ? null : prior.token(),
                GroupDialoguePaymentClient.nextOperation(), groupId, action, prior == null ? 0 : prior.sponsor().version(),
                prior == null ? 0 : FOUR_SPONSOR_LIMIT, null);
        require(GroupDialoguePaymentClient.send(listener, request, 0, sponsorReceiver),
                "FOUR host sponsor client action unavailable");
        sponsorReceipt = null;
        sponsorSentAt = now;
        sponsorEnableSent = prior != null;
        return false;
    }

    private void exerciseSponsorCancel(Minecraft mc) throws IOException, ReflectiveOperationException {
        var server = mc.getSingleplayerServer();
        long now = System.nanoTime();
        if (PhoneOverlay.hasActiveAnimation()) return;
        switch (cancelStep) {
            case 0 -> {
                var enabled = sponsorReceipt;
                cancelEvidence.put("enabledVersion", enabled.sponsor().version());
                sendCancelBudget(mc, GroupDialoguePaymentPayloads.Action.DISABLE, enabled);
            }
            case 1 -> {
                if (!cancelReceiptReady(now)) return;
                pausedSponsor = sponsorReceipt;
                var paused = pausedSponsor.sponsor();
                cancelEvidence.put("pauseReceipt", cancelReceiptEvidence(pausedSponsor));
                require(paused.paused() && !paused.enabled() && paused.own() && paused.mayEnable()
                                && paused.dailyLimit() == FOUR_SPONSOR_LIMIT
                                && paused.version() > ((Number) cancelEvidence.get("enabledVersion")).longValue(),
                        "DISABLE receipt did not establish a paused sponsor with the fixture cap");
                sampleCancelLedger(server);
                cancelStep++;
            }
            case 2 -> {
                if (!ledgerSample.isDone()) return;
                var rows = ledgerSample.join();
                ledgerSample = null;
                cancelEvidence.put("ledgerCountBefore", rows.size());
                require(fourLedger.equals(rows.stream().filter(row -> callId.equals(row.call())).toList())
                                && rows.stream().allMatch(row -> row.settledAt() != null),
                        "FOUR group ledger was not settled at the cancel baseline");
                cancelLedgerBefore = rows;
                cancelEvidence.put("before", cancelPositions());
                clickPhone(PhoneOverlay.getPhoneWidth() / 2.0, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
                cancelStep++;
            }
            case 3 -> {
                if (!openSuspendedSettings(mc, cancelEvidence, "cancel-header.png")) return;
                cancelStep++;
            }
            case 4 -> {
                var page = groupSettingsPage;
                int sponsorY = sponsorSettingsRow(page);
                cancelEvidence.put("sponsorLogicalY", sponsorY);
                clickSponsorRow(page, sponsorY);
                if (!(PhoneOverlay.getCurrentPage() instanceof PhonePage paymentPage)
                        || !paymentPage.getClass().getSimpleName().equals("GroupDialoguePaymentPage")) {
                    throw new IllegalStateException("Sponsor row did not open the payment page");
                }
                sponsorPage = paymentPage;
                cancelStep = 10;
            }
            case 10 -> {
                var receipt = (GroupDialoguePaymentPayloads.Receipt) field(sponsorPage.getClass(), "state").get(sponsorPage);
                if (receipt == null) return;
                cancelEvidence.put("pageRead", cancelReceiptEvidence(receipt));
                require(pausedSponsor.sponsor().equals(receipt.sponsor()), "Sponsor page READ differs from paused receipt");
                clickSponsorRow(sponsorPage, sponsorRow("enter_limit"));
                require(mc.screen instanceof com.huhutalk.phone.PhoneTextCaptureScreen,
                        "Sponsor limit editor did not open");
                var editor = mc.screen;
                for (char digit : Integer.toString(FOUR_SPONSOR_LIMIT).toCharArray()) {
                    require(editor.charTyped(digit, 0), "Sponsor editor rejected a limit digit");
                }
                require(editor.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0),
                        "Sponsor editor did not accept the draft");
                cancelStep = 5;
            }
            case 6 -> {
                require(PhoneOverlay.getCurrentPage() == groupSettingsPage
                                && field(sponsorPage.getClass(), "pendingLimit").get(sponsorPage) == null,
                        "Sponsor Back did not close the page and discard its draft");
                cancelEvidence.put("closedNanos", now);
                cancelEvidence.put("afterClose", cancelPositions());
                clickPhone(PhoneOverlay.getPhoneWidth() / 2.0, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
                cancelStep++;
            }
            case 7 -> {
                require(PhoneOverlay.getCurrentPage() == chatPage, "Settings Back did not return to group chat");
                if (!restoreSuspendedGroup(cancelEvidence)) return;
                cancelStep++;
            }
            case 8 -> {
                require(PhoneOverlay.getCurrentPage() == callPage && callId.equals(GroupVideoClient.callId())
                                && field(GroupVideoClient.class, "joinedAt").getLong(null) == joinedAtBeforeResume
                                && openOrJoinRequests.get() == requestsBeforeResume,
                        "Cancel did not resume the same joined call");
                verifySuspendedRestore(cancelEvidence);
                var state = GroupVideoClient.floorState();
                require(state != null && !state.enabled(), "Scheduled idle remarks were not disabled");
                signalFourPeer(state, FloorAction.QUIET);
                sendFourTranscript(state, CANCEL_LINE);
                cancelTranscriptAt = now;
                cancelStartTick = server.getTickCount();
                cancelEvidence.put("transcriptSentNanos", now);
                cancelEvidence.put("transcriptWindowStartTick", cancelStartTick);
                cancelStep++;
            }
            case 9 -> {
                var state = GroupVideoClient.floorState();
                require(state != null && !state.enabled(), "Lost the quiet observation lease");
                signalFourPeer(state, FloorAction.QUIET);
                var accepted = GroupVideoClient.visibleLines(groupId).stream()
                        .filter(line -> callId.equals(line.call()) && line.text().equals(CANCEL_LINE)).findFirst();
                accepted.ifPresent(line -> cancelEvidence.put("acceptedTranscript", line));
                require(accepted.isPresent() || now - cancelTranscriptAt < TimeUnit.SECONDS.toNanos(8),
                        "Server did not publish the cancel transcript to the actual client");
                // Unanswered context is eligible at 15 seconds and the production dispatcher polls every 20 ticks.
                if (now - cancelTranscriptAt < TimeUnit.SECONDS.toNanos(24)
                        || server.getTickCount() - cancelStartTick < 440) return;
                cancelEvidence.put("transcriptWindowEndTick", server.getTickCount());
                sendCancelBudget(mc, GroupDialoguePaymentPayloads.Action.READ, null);
                cancelStep = 11;
            }
            case 11 -> {
                if (!cancelReceiptReady(now)) return;
                cancelEvidence.put("finalRead", cancelReceiptEvidence(sponsorReceipt));
                require(pausedSponsor.sponsor().equals(sponsorReceipt.sponsor()),
                        "Final READ changed paused sponsor status, version or usage totals");
                sampleCancelLedger(server);
                cancelStep++;
            }
            case 12 -> {
                if (!ledgerSample.isDone()) return;
                var rows = ledgerSample.join();
                ledgerSample = null;
                cancelEvidence.put("ledgerCountAfter", rows.size());
                var after = cancelPositions();
                cancelEvidence.put("after", after);
                var before = (Map<?, ?>) cancelEvidence.get("before");
                int sentBefore = (int) before.get("budgetSendCount");
                var budgetSnapshot = List.copyOf(budgetSends);
                var sent = budgetSnapshot.subList(sentBefore, budgetSnapshot.size());
                cancelEvidence.put("budgetActionsDuringWindow", sent);
                require(sent.equals(List.of(GroupDialoguePaymentPayloads.Action.READ, GroupDialoguePaymentPayloads.Action.READ)),
                        "Unexpected budget request during sponsor draft or quiet observation");
                require(cancelLedgerBefore.equals(rows), "Cancel window changed the group payment ledger");
                for (String key : List.of("providerRequests", "otherTts", "speech", "played")) {
                    require(before.get(key).equals(after.get(key)), "Cancel window changed " + key);
                }
                write(CANCEL_JSON, cancelEvidence);
                pass(CANCEL_CHECK, CANCEL_JSON, CANCEL_FRAME);
                if (loopbackOnly) {
                    enter(Phase.WORK_SPONSOR_RESUME);
                    return;
                }
                publishSuspendedHeader();
                UUID owner = mc.player.getUUID();
                serverChange = server.submit(() -> {
                    GroupChatScheduler.stop(server);
                    var player = server.getPlayerList().getPlayer(owner);
                    configureMilestoneModel(player, workSite(), MODEL);
                });
                floorRestoring = true;
            }
            default -> { }
        }
    }

    private boolean openSuspendedSettings(Minecraft mc, Map<String, Object> sample, String screenshot)
            throws IOException, ReflectiveOperationException {
        require(PhoneOverlay.getCurrentPage() == chatPage && !chatPage.isDemo(),
                "Call Back did not return to the original group chat");
        var bounds = drawnResumeBounds();
        if (bounds == null) return false;
        require(field(VoiceCallHud.class, "suspendedRenderPage").get(null) == chatPage,
                "Resume was not drawn on the original chat");
        long elapsed = originalGroupElapsed();
        var firstElapsed = (Long) sample.putIfAbsent("suspendedFirstElapsedMillis", elapsed);
        if (firstElapsed == null || elapsed <= firstElapsed) return false;

        int width = PhoneOverlay.getPhoneWidth();
        int top = PhoneOverlay.getStatusBarHeight();
        int height = (int) method(PhonePage.class, "topBarHeight").invoke(chatPage);
        int gearWidth = (int) method(GroupChatPage.class, "rowHeight").invoke(chatPage);
        int x = width - gearWidth / 2;
        int y = top + height / 2;
        require(bounds.width() > 0 && bounds.height() > 0 && bounds.left() >= 0
                        && bounds.top() >= 0 && bounds.right() <= width - 14 && bounds.bottom() <= top,
                "Drawn resume overlaps the group toolbar or the close region");
        sample.put("group", groupId);
        sample.put("call", callId);
        sample.put("resumeBounds", rect(bounds));
        sample.put("toolbarBounds", List.of(0, top, width, height));
        sample.put("titleBarBounds", List.of(0, top, width - gearWidth, height));
        sample.put("gearBounds", List.of(width - gearWidth, top, gearWidth, height));
        sample.put("settingsClick", List.of(x, y));
        sample.put("gearElapsedMillis", elapsed);
        sample.put("headerScreenshot", screenshot);
        Files.createDirectories(output());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(output().resolve(screenshot));
        }
        clickPhone(x, y, GLFW_MOUSE_BUTTON_LEFT);
        require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage settings && settings != chatPage
                        && field(GroupChatPage.class, "chatPage").get(settings) == chatPage
                        && field(VoiceCallHud.class, "suspended").get(null) != null,
                "Gear did not open the original group's settings while suspended");
        groupSettingsPage = (GroupChatPage) PhoneOverlay.getCurrentPage();
        sample.put("settingsOpened", true);
        sample.put("settingsElapsedMillis", originalGroupElapsed());
        return true;
    }

    private void publishSuspendedHeader() throws IOException {
        String file = "group-video-suspended-header.json";
        if (loopbackOnly) {
            write(file, Map.of("group", groupId, "call", callId,
                    "cancel", cancelEvidence, "work", workResumeEvidence));
            pass("group-video-suspended-header", file, "cancel-header.png", "work-header.png");
        } else {
            write(file, Map.of("group", groupId, "call", callId, "cancel", cancelEvidence));
            pass("group-video-suspended-header", file, "cancel-header.png");
        }
    }

    private long originalGroupElapsed() throws ReflectiveOperationException {
        var active = GroupVideoClient.state(groupId);
        require(active != null && groupId.equals(active.group()) && callId.equals(active.call())
                        && callId.equals(GroupVideoClient.callId())
                        && field(GroupVideoClient.class, "joinedAt").getLong(null) == joinedAtBeforeResume
                        && openOrJoinRequests.get() == requestsBeforeResume,
                "Original group call or timer changed");
        return GroupVideoClient.elapsedMillis();
    }

    private boolean restoreSuspendedGroup(Map<String, Object> sample) throws ReflectiveOperationException {
        var bounds = drawnResumeBounds();
        if (bounds == null) return false;
        require(field(VoiceCallHud.class, "suspendedRenderPage").get(null) == chatPage,
                "Resume target belongs to a different page");
        sample.put("restoreBounds", rect(bounds));
        sample.put("restoreClick", List.of(bounds.left() + bounds.width() / 2.0,
                bounds.top() + bounds.height() / 2.0));
        sample.put("beforeRestoreMillis", originalGroupElapsed());
        clickDrawnResume(bounds);
        return true;
    }

    private void verifySuspendedRestore(Map<String, Object> sample) throws ReflectiveOperationException {
        long elapsed = originalGroupElapsed();
        require(PhoneOverlay.getCurrentPage() == callPage
                        && elapsed >= (Long) sample.get("beforeRestoreMillis"),
                "Resume click did not restore the original call and timer");
        sample.put("restored", true);
        sample.put("restoredElapsedMillis", elapsed);
    }

    private static ScreenRectangle drawnResumeBounds() throws ReflectiveOperationException {
        return (ScreenRectangle) field(VoiceCallHud.class, "suspendedBounds").get(null);
    }

    private static List<Integer> rect(ScreenRectangle bounds) {
        return List.of(bounds.left(), bounds.top(), bounds.width(), bounds.height());
    }

    private static void clickDrawnResume(ScreenRectangle bounds) {
        clickPhone(bounds.left() + bounds.width() / 2.0, bounds.top() + bounds.height() / 2.0, GLFW_MOUSE_BUTTON_LEFT);
    }

    private GroupPaymentService.SponsorStatus resumedWorkSponsor;
    private GroupPaymentService cancelPayments;
    private int workResumeStep;
    private int workResumeBudgetStart;
    private final Map<String, Object> workResumeEvidence = new LinkedHashMap<>();
    private final List<GroupDialoguePaymentPayloads.Request> budgetRequests = new java.util.concurrent.CopyOnWriteArrayList<>();

    private void resumeWorkSponsor(Minecraft mc) throws IOException, ReflectiveOperationException {
        if (PhoneOverlay.hasActiveAnimation()) return;
        double center = PhoneOverlay.getPhoneWidth() / 2.0;
        switch (workResumeStep) {
            case 0 -> {
                require(PhoneOverlay.getCurrentPage() == callPage, "Expected original call before sponsor resume");
                workResumeBudgetStart = budgetRequests.size();
                clickPhone(center, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
            }
            case 1 -> {
                if (!openSuspendedSettings(mc, workResumeEvidence, "work-header.png")) return;
            }
            case 2 -> {
                require(PhoneOverlay.getCurrentPage() instanceof GroupChatPage settings && settings != chatPage,
                        "Group settings did not open");
                groupSettingsPage = (GroupChatPage) PhoneOverlay.getCurrentPage();
                int sponsorY = sponsorSettingsRow(groupSettingsPage);
                workResumeEvidence.put("sponsorLogicalY", sponsorY);
                clickPhone(center, positionSponsorRow(groupSettingsPage, sponsorY), GLFW_MOUSE_BUTTON_LEFT);
                require(PhoneOverlay.getCurrentPage() instanceof PhonePage page
                                && page.getClass().getSimpleName().equals("GroupDialoguePaymentPage"),
                        "Original group's sponsor page did not open");
                sponsorPage = (PhonePage) PhoneOverlay.getCurrentPage();
            }
            case 3 -> {
                var read = workSponsorPageReceipt();
                if (read == null) return;
                require(read.sponsor().equals(pausedSponsor.sponsor()) && read.sponsor().mayResume(),
                        "Sponsor READ did not confirm the original paused authorization");
                workResumeEvidence.put("read", cancelReceiptEvidence(read));
                clickPhone(center, positionSponsorRow(sponsorPage, sponsorRow("resume")), GLFW_MOUSE_BUTTON_LEFT);
            }
            case 4 -> {
                var receipt = workSponsorPageReceipt();
                if (receipt == null || receipt.exchange().equals(((Map<?, ?>) workResumeEvidence.get("read")).get("exchange"))) return;
                var state = receipt.sponsor();
                require(state.enabled() && !state.paused() && state.own()
                                && state.dailyLimit() == pausedSponsor.sponsor().dailyLimit()
                                && state.version() > pausedSponsor.sponsor().version()
                                && state.used() == pausedSponsor.sponsor().used(),
                        "Native RESUME changed the payer, cap or settled usage");
                var requests = List.copyOf(budgetRequests).subList(workResumeBudgetStart, budgetRequests.size());
                require(requests.stream().map(GroupDialoguePaymentPayloads.Request::action).toList()
                                .equals(List.of(GroupDialoguePaymentPayloads.Action.READ, GroupDialoguePaymentPayloads.Action.RESUME))
                                && requests.stream().allMatch(request -> groupId.equals(request.group()))
                                && requests.getLast().exchange().equals(receipt.exchange()),
                        "Expected the registered READ and RESUME for the original group");
                resumedWorkSponsor = state;
                workResumeEvidence.put("resume", cancelReceiptEvidence(receipt));
                workResumeEvidence.put("actions", requests.stream().map(request -> Map.of(
                        "action", request.action(), "exchange", request.exchange())).toList());
                sampleCancelLedger(mc.getSingleplayerServer());
                clickPhone(center, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
            }
            case 5 -> {
                require(PhoneOverlay.getCurrentPage() == groupSettingsPage, "Sponsor Back missed group settings");
                clickPhone(center, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
            }
            case 6 -> {
                require(PhoneOverlay.getCurrentPage() == chatPage, "Settings Back missed group chat");
                if (!restoreSuspendedGroup(workResumeEvidence)) return;
            }
            case 7 -> {
                if (!ledgerSample.isDone()) return;
                var state = hostMedia.floorState();
                require(PhoneOverlay.getCurrentPage() == callPage && callId.equals(GroupVideoClient.callId())
                                && state != null && state.equals(GroupVideoClient.floorState())
                                && field(GroupVideoClient.class, "joinedAt").getLong(null) == joinedAtBeforeResume
                                && openOrJoinRequests.get() == requestsBeforeResume
                                && cancelLedgerBefore.equals(ledgerSample.join()),
                        "Sponsor RESUME changed the call or settled ledger");
                ledgerSample = null;
                verifySuspendedRestore(workResumeEvidence);
                publishSuspendedHeader();
                workResumeEvidence.put("floor", state);
                workResumeEvidence.put("owner", mc.player.getUUID());
                workResumeEvidence.put("joinedAt", joinedAtBeforeResume);
                workResumeEvidence.put("ledger", cancelLedgerBefore);
                String file = "group-video-work-sponsor-resume.json";
                write(file, workResumeEvidence);
                pass("group-video-work-sponsor-resume", file);
                for (String check : FLOOR_CHECKS) pass(check, "group-video-floor.json");
                schedule("four-grid", 4, 0, Phase.ADD_NINE);
            }
            case 8 -> {
                require(new Shot("four-grid", 4, 0, Phase.ADD_NINE).equals(shot),
                        "Sponsor resume is waiting for four-grid, pending shot=" + shot);
                return;
            }
            default -> throw new IllegalStateException("Unexpected sponsor resume step");
        }
        workResumeStep++;
    }

    private GroupDialoguePaymentPayloads.Receipt workSponsorPageReceipt() throws ReflectiveOperationException {
        return (GroupDialoguePaymentPayloads.Receipt) field(sponsorPage.getClass(), "state").get(sponsorPage);
    }

    private void sendCancelBudget(Minecraft mc, GroupDialoguePaymentPayloads.Action action,
                                  GroupDialoguePaymentPayloads.Receipt prior) {
        var request = new GroupDialoguePaymentPayloads.Request(UUID.randomUUID(), prior == null ? null : prior.token(),
                GroupDialoguePaymentClient.nextOperation(), groupId, action,
                prior == null ? 0 : prior.sponsor().version(), 0, null);
        sponsorReceipt = null;
        require(GroupDialoguePaymentClient.send(mc.getConnection(), request, 0, sponsorReceiver),
                "Could not send signed sponsor " + action);
        cancelEvidence.put(action.name() + "Exchange", request.exchange());
        cancelSentAt = System.nanoTime();
        cancelStep++;
    }

    private boolean cancelReceiptReady(long now) {
        if (sponsorReceipt == null) {
            require(now - cancelSentAt < TimeUnit.SECONDS.toNanos(8), "Signed sponsor receipt timed out");
            return false;
        }
        require(sponsorReceipt.result() == GroupDialoguePaymentPayloads.Result.OK && sponsorReceipt.sponsor() != null,
                "Signed sponsor operation failed: " + sponsorReceipt.result());
        return true;
    }

    private static Map<String, Object> cancelReceiptEvidence(GroupDialoguePaymentPayloads.Receipt receipt) {
        return Map.of("exchange", receipt.exchange(), "result", receipt.result(), "sponsor", receipt.sponsor());
    }

    private void sampleCancelLedger(net.minecraft.server.MinecraftServer server) {
        ledgerSample = server.submit(() -> currentGroupLedger(server));
    }

    private List<GroupPaymentService.Entry> currentGroupLedger(net.minecraft.server.MinecraftServer server) {
        try {
            var payments = GroupChatScheduler.payments(server);
            if (loopbackOnly) {
                if (cancelPayments == null) cancelPayments = payments;
                require(cancelPayments == payments, "Strict payment runtime changed between FOUR and WORK");
            }
            return payments.ledger().stream().filter(row -> groupId.equals(row.group())).toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Map<String, Object> cancelPositions() {
        return Map.of("nanos", System.nanoTime(), "budgetSendCount", budgetSends.size(),
                "providerRequests", paidFour.requestCount(), "otherTts", tts.synthesisRequests(),
                "speech", List.of(hostMedia.speechEvents().size(), peerMedia.get(0).speechEvents().size(),
                        peerMedia.get(1).speechEvents().size(), peerMedia.get(2).speechEvents().size()),
                "played", hostMedia.floorEvents().stream().filter(event ->
                        event.payload() instanceof FloorInput input && input.action() == FloorAction.PLAYED
                                && callId.equals(input.call())).count());
    }

    private int sponsorRow(String key, Object... arguments) throws ReflectiveOperationException {
        String expected = PhoneText.tr("gui.huhutalk.group_payment." + key, arguments);
        var rows = (List<?>) method(sponsorPage.getClass(), "rows").invoke(sponsorPage);
        int rowHeight = (int) method(sponsorPage.getClass(), "rowHeight").invoke(sponsorPage);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (expected.equals(method(row.getClass(), "text").invoke(row))) {
                return i * rowHeight + rowHeight / 2;
            }
        }
        throw new IllegalStateException("Sponsor row missing: " + key);
    }

    private int sponsorSettingsRow(GroupChatPage page) throws ReflectiveOperationException {
        String expected = PhoneText.tr("gui.huhutalk.group_payment.sponsor");
        int top = (int) method(GroupChatPage.class, "sectionsY").invoke(page);
        int height = (int) method(GroupChatPage.class, "settingsRowHeight").invoke(page);
        int gap = (int) method(GroupChatPage.class, "settingsGap").invoke(page);
        for (var section : (List<?>) method(GroupChatPage.class, "settingsSections").invoke(page)) {
            top += (int) method(GroupChatPage.class, "sectionTitleHeight", section.getClass()).invoke(page, section);
            for (var row : (List<?>) method(section.getClass(), "rows").invoke(section)) {
                if (expected.equals(method(row.getClass(), "label").invoke(row))) {
                    require(Boolean.TRUE.equals(method(row.getClass(), "enabled").invoke(row)),
                            "Rendered sponsor settings row was disabled");
                    return top + height / 2;
                }
                top += height;
            }
            top += gap;
        }
        throw new IllegalStateException("Rendered sponsor settings row was absent");
    }

    private void clickSponsorRow(PhonePage page, int logicalY) throws ReflectiveOperationException {
        int y = positionSponsorRow(page, logicalY);
        double x = PhoneOverlay.getPhoneWidth() / 2.0;
        cancelEvidence.put(page == groupSettingsPage ? "sponsorClick" : "amountClick", List.of(x, y));
        clickPhone(x, y, GLFW_MOUSE_BUTTON_LEFT);
    }

    private int positionSponsorRow(PhonePage page, int logicalY) throws ReflectiveOperationException {
        var readScroll = method(PhonePage.class, "scrollOffset");
        int viewHeight = (int) method(PhonePage.class, "contentViewHeight").invoke(page);
        int visibleY = logicalY - (int) readScroll.invoke(page);
        if (visibleY < 0 || visibleY >= viewHeight) {
            method(PhonePage.class, "setScrollOffset", int.class).invoke(page, logicalY - viewHeight / 2);
        }
        return visibleSponsorRowY(page, logicalY);
    }

    private int visibleSponsorRowY(PhonePage page, int logicalY) throws ReflectiveOperationException {
        int visibleY = logicalY - (int) method(PhonePage.class, "scrollOffset").invoke(page);
        int viewHeight = (int) method(PhonePage.class, "contentViewHeight").invoke(page);
        require(visibleY >= 0 && visibleY < viewHeight,
                "Sponsor row center outside visible content: " + visibleY + " / " + viewHeight);
        return PhoneOverlay.getStatusBarHeight()
                + (int) method(PhonePage.class, "contentTop").invoke(page) + visibleY;
    }

    private void captureSponsorConfirmation(Minecraft mc) throws IOException, ReflectiveOperationException {
        require(PhoneOverlay.getCurrentPage() == sponsorPage && mc.screen == null
                        && Integer.valueOf(FOUR_SPONSOR_LIMIT).equals(field(sponsorPage.getClass(), "pendingLimit").get(sponsorPage)),
                "Sponsor confirmation did not retain the approved draft");
        int row = sponsorRow("confirm", FOUR_SPONSOR_LIMIT);
        if (!cancelEvidence.containsKey("confirmationPositioned")) {
            positionSponsorRow(sponsorPage, row);
            cancelEvidence.put("confirmationPositioned", true);
            return;
        }
        visibleSponsorRowY(sponsorPage, row);
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            Files.createDirectories(output());
            image.writeToFile(output().resolve(CANCEL_FRAME));
        }
        cancelEvidence.put("confirmationFrame", CANCEL_FRAME);
        clickPhone(PhoneOverlay.getPhoneWidth() / 2.0, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
        cancelStep++;
    }

    private void clickFloor(int button) throws ReflectiveOperationException {
        int margin = PhoneText.px(8);
        int buttonWidth = (PhoneOverlay.getPhoneWidth() - 2 * margin) / 3;
        clickCall(margin + (button + 0.5) * buttonWidth, 2 * margin + flipSize() + PhoneText.px(9));
    }

    private record MilestoneTextIdle(GroupAutonomyPayloads.Result original,
                                     GroupAutonomyPayloads.Result isolated,
                                     GroupAutonomyPayloads.Result restored) {}

    private volatile MilestoneTextIdle milestoneTextIdle;

    private record MilestoneStock(WoodSource source, WorkState sample) {}

    private final Object secondStockLock = new Object();
    private MilestoneStock latestSecondStock;
    private volatile JsonObject matchedSecondStock;

    private final List<CompletableFuture<MilestoneStock>> milestoneStock =
            List.of(new CompletableFuture<>(), new CompletableFuture<>());
    private final List<CompletableFuture<Long>> milestoneReportPlayed =
            List.of(new CompletableFuture<>(), new CompletableFuture<>());
    private List<GroupPaymentService.Entry> milestoneLedgerBaseline;
    private List<Integer> milestonePacketStart;
    private int milestonePaidStart;
    private UUID milestoneScheduleRequest;
    private boolean milestoneScheduleConfirmed;
    private GroupChatPayloads.Response milestoneScheduleEdit;
    private final List<List<com.huhutalk.network.GroupVideoPayloads.VisibleLine>> milestonePeerLines =
            List.of(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(),
                    new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
    private final Map<UUID, UUID> milestoneJoins = new LinkedHashMap<>();

    private void milestoneConversation(Minecraft mc, boolean silent) throws IOException {
        if (loopbackOnly) {
            var floor = hostMedia.floorState();
            if (floor == null || !callId.equals(floor.call())) return;
            require(!floor.enabled(), "Casual video idle remarks must remain off during work milestones");
            signalMilestonePeers(floor);
        }
        if (!milestoneStarted) {
            if (!synthesisReady()) return;
            if (!loopbackOnly) startMilestoneModel();
            else {
                milestonePacketStart = speechPacketCounts();
                milestonePaidStart = paidFour.requestCount();
                milestoneScheduleRequest = UUID.randomUUID();
                PacketDistributor.sendToServer(new GroupChatPayloads.Request(milestoneScheduleRequest,
                        GroupChatPayloads.Action.SCHEDULING, groupId, 0, "", List.of()).payload());
            }
            milestoneStarted = true;
            milestoneSynthesisStart = tts.synthesisTexts();
            prepareMilestone(mc, false);
            return;
        }
        if (serverChange != null) {
            if (!serverChange.isDone()) return;
            serverChange.join();
            serverChange = null;
        }
        if (loopbackOnly && milestoneScheduleRequest != null) {
            var response = hostMedia.takeResponse(milestoneScheduleRequest);
            if (response == null) return;
            require(response.status() == GroupChatPayloads.Status.OK && response.scheduling() != null
                            && response.scheduling().opening() == milestoneSchedulingEnabled,
                    "Unexpected group work scheduling receipt");
            milestoneEvidence.put(milestoneSchedulingEnabled ? "scheduleEnabled" : "scheduleDefaultOff", response);
            milestoneScheduleRequest = null;
            milestoneScheduleConfirmed = milestoneSchedulingEnabled;
            if (milestoneScheduleConfirmed) milestoneScheduleEdit = response;
        }
        if ((!silent || secondReleaseAt == 0) && woodSources.size() <= (silent ? 1 : 0)) {
            prepareMilestone(mc, silent);
            return;
        }
        var current = sampleWork(mc);
        if (current == null) return;
        if (!milestoneCountersCaptured) {
            workReservations = current.followUps();
            workGroupTurns = current.groupTurns();
            milestoneCountersCaptured = true;
        }
        if (!milestoneSchedulingEnabled) {
            var source = woodSources.getFirst();
            if (acquired(current.workers().get(source.maid())) <= source.stockBeforePlacement()) return;
            if (defaultOffAcquiredTick < 0) defaultOffAcquiredTick = current.tick();
            if (current.tick() - defaultOffAcquiredTick < 40) return;
            require(reportRequests.isEmpty() && continuations.isEmpty()
                            && current.followUps() == workReservations
                            && current.groupTurns() == workGroupTurns,
                    "Collection triggered model speech while autonomous scheduling was disabled");
            if (loopbackOnly) {
                require(paidFour.requestCount() == milestonePaidStart
                                && tts.synthesisTexts().equals(milestoneSynthesisStart)
                                && speechPacketCounts().equals(milestonePacketStart),
                        "Default-off stock collection produced supplier traffic or speech");
                if (ledgerSample == null) {
                    sampleCancelLedger(mc.getSingleplayerServer());
                    return;
                }
                if (!ledgerSample.isDone()) return;
                require(ledgerSample.join().equals(milestoneLedgerBaseline),
                        "Default-off stock collection changed the payment ledger");
                ledgerSample = null;
                milestoneStock.getFirst().complete(new MilestoneStock(source, current));
            }
            milestoneEvidence.put("defaultOffDuringCollection", current);
            var server = mc.getSingleplayerServer();
            UUID owner = mc.player.getUUID();
            if (loopbackOnly) {
                milestoneScheduleRequest = UUID.randomUUID();
                PacketDistributor.sendToServer(milestoneSchedulePacket(milestoneScheduleRequest, true).payload());
            } else {
                serverChange = server.submit(() -> setMilestoneScheduling(server.getPlayerList().getPlayer(owner), true));
            }
            milestoneSchedulingEnabled = true;
            return;
        }
        if (silent && secondReleaseAt != 0) {
            if (System.nanoTime() < secondReleaseAt) return;
            secondReleaseAt = 0;
            prepareMilestone(mc, true);
            return;
        }
        int index = silent ? 1 : 0;
        if (loopbackOnly && silent && woodSources.size() > index) {
            var stock = woodSources.get(index);
            synchronized (secondStockLock) {
                latestSecondStock = new MilestoneStock(stock, current);
                secondStockLock.notifyAll();
            }
        }
        if (reports.size() <= index) return;
        var paidRows = loopbackOnly ? milestoneWire() : List.<NightGroupVideoPaidFixture.Receipt>of();
        var models = paidRows.stream().filter(row -> row.boundary().equals("llm")).toList();
        if (loopbackOnly && models.size() <= 2 * index) return;
        if (!loopbackOnly && !reportGate.downloaded().isDone()) return;
        var report = reports.get(index);
        var reportAudio = loopbackOnly ? paidMilestoneAudio(models.get(2 * index), paidRows)
                : audioRecipients(reportGate, report);
        if (loopbackOnly) {
            var played = milestonePlayback(models.get(2 * index));
            if (played != null) milestoneReportPlayed.get(index).complete(playedAt(played));
        }
        if (reportAudio.isEmpty()) return;
        if (!loopbackOnly && !silent && continuationGate == null) {
            continuationGate = tts.holdSynthesis(CONTINUATION_CODE);
            continuationGate.release();
        }
        if (silent && silenceBaseline == null) {
            silenceBaseline = milestoneSynthesisTexts();
            silencePacketBaseline = speechPacketCounts();
            var earlier = loopbackOnly ? List.<String>of() : milestoneSynthesisStart;
            require(silenceBaseline.size() >= earlier.size()
                            && silenceBaseline.subList(0, earlier.size()).equals(earlier),
                    "Milestone synthesis ledger lost its earlier entries");
            var milestoneTexts = silenceBaseline.subList(earlier.size(), silenceBaseline.size());
            require(milestoneTexts.size() == 3 && milestoneTexts.get(0).contains(REPORT_CODE + "1")
                            && milestoneTexts.get(1).contains(CONTINUATION_CODE)
                            && milestoneTexts.get(2).contains(REPORT_CODE + "2"),
                    "Unexpected milestone synthesis before silent continuation");
        }
        if (continuations.size() <= index) return;
        var continuation = continuations.get(index);
        require(!continuation.has("authorizedPrivateExcerpt"), "The default-off grant supplied a private excerpt");
        String milestoneField = loopbackOnly ? "milestone" : "reportedMilestone";
        String speakerField = loopbackOnly ? "character" : "speaker";
        var receipt = report.getAsJsonObject(milestoneField);
        require(receipt.equals(continuation.getAsJsonObject(milestoneField))
                        && !report.get(speakerField).equals(continuation.get(speakerField)),
                "The continuation must follow a different speaker at the same milestone");
        var source = woodSources.get(index);
        var collected = receipt.getAsJsonObject("acquired");
        var worker = current.workers().get(source.maid());
        require("running".equals(receipt.get("status").getAsString())
                        && receipt.getAsJsonObject("delivered").isEmpty()
                        && collected.size() == 1 && collected.has(source.item())
                        && collected.get(source.item()).getAsInt() > 0
                        && collected.get(source.item()).getAsInt() <= acquired(worker) - source.stockBeforePlacement(),
                "Expected a running milestone backed by actual new stock before any delivery");
        require(group.member(Actor.maid(source.maid())).name().equals(report.get(speakerField).getAsString())
                        && report.getAsJsonObject("taskFacts").get("memberTask").getAsString().equals(source.item()),
                "The report did not come from the worker assigned to the released material");
        verifyMilestoneContext(continuation);
        if (loopbackOnly) {
            if (models.size() <= 2 * index + 1) return;
            var first = models.get(2 * index);
            var next = models.get(2 * index + 1);
            var played = milestonePlayback(first);
            require(played != null && playedAt(played) < next.nanos()
                            && first.words().equals(continuation.get("playedReport").getAsString()),
                    "Paid follow-up did not follow the original host playback");
            if (silent) require("<END>".equals(next.words()) && !paidFourHasAudio(next)
                            && paidRows.stream().noneMatch(row -> !row.boundary().equals("llm") && row.nanos() >= next.nanos())
                            && GroupVideoClient.visibleLines(groupId).stream().noneMatch(line ->
                                    line.call().equals(callId) && "<END>".equals(line.text()))
                            && milestonePeerLines.stream().flatMap(List::stream).noneMatch(line ->
                                    line.call().equals(callId) && "<END>".equals(line.text())),
                    "Silent milestone produced paid audio or a timeline line");
        }
        Map<UUID, String> responseAudio = Map.of();
        if (silent) {
            require(milestoneSynthesisTexts().equals(silenceBaseline), "END caused a synthesis request");
            require(speechPacketCounts().equals(silencePacketBaseline), "END was followed by speech packets");
            if (silentResponseAt == 0) return;
            if (silenceStartedAt == 0) silenceStartedAt = System.nanoTime();
            long silenceMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - silenceStartedAt);
            if (silenceMillis < 2000) return;
            milestoneEvidence.put("silenceWindow", Map.of("response", "<END>", "millis", silenceMillis,
                    "speechPacketsBefore", silencePacketBaseline, "speechPacketsAfter", speechPacketCounts(),
                    "recipientOrder", List.of(group.members().getFirst().actor().id(), scene.players().get(0),
                            scene.players().get(1), scene.players().get(2))));
        } else {
            if (!loopbackOnly && !continuationGate.downloaded().isDone()) return;
            responseAudio = loopbackOnly ? paidMilestoneAudio(models.get(1), paidRows)
                    : audioRecipients(continuationGate, continuation);
            if (responseAudio.isEmpty()) return;
        }
        require(current.order() != null && current.order().order().equals(milestoneBaseline.order().order())
                        && current.order().terminal().isEmpty()
                        && current.receipt().delivered().isEmpty()
                        && (loopbackOnly || current.followUps() - workReservations >= 2L * (index + 1)),
                "The model did not use an autonomous reservation during the same running order");
        if (loopbackOnly && !verifyPaidMilestoneLedger(mc, models, index)) return;
        milestoneEvidence.put(silent ? "silent" : "spoken", Map.of(
                "trigger", "verified_new_stock", "reportInput", report, "continuationInput", continuation,
                "serverSample", current, "materialSource", source,
                "reportAudioRecipients", reportAudio, "continuationAudioRecipients", responseAudio,
                "authorizedParticipants", GroupVideoClient.state(groupId).members(),
                "autonomousReservationsSinceLiveQuestion", current.followUps() - milestoneBaseline.followUps(),
                "autonomousReservationsSinceMilestoneStart", current.followUps() - workReservations));
        if (!silent) {
            if (!loopbackOnly) {
                reportGate = tts.holdSynthesis(REPORT_CODE + "2");
                reportGate.release();
            }
            // Give the first participants time to become eligible for another follow-up.
            secondReleaseAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(21);
            enter(Phase.MILESTONE_SILENT);
            return;
        }
        require(reportRequests.size() == 2 && reports.size() == 2 && continuations.size() == 2,
                "Unexpected milestone model calls");
        require(!reports.getFirst().getAsJsonObject(milestoneField).get("receipt").equals(receipt.get("receipt")),
                "The same milestone was reported twice");
        milestoneEvidence.put("modelCalls", Map.of("report", reportRequests.size(), "autonomous", continuations.size()));
        milestoneEvidence.put("reportRequestReceipts", List.copyOf(reportRequests));
        milestoneEvidence.put("groupTopicSource", "GROUP_CHAT");
        milestoneEvidence.put("nonJoinedPlayerSpeechPackets", peerMedia.get(2).speechPackets());
        milestoneEvidence.put("synthesizedText", milestoneSynthesisTexts().stream()
                .filter(text -> text.contains(REPORT_CODE) || text.contains(CONTINUATION_CODE)).toList());
        if (matchedSecondStock != null) milestoneEvidence.put("matchedSecondStock", matchedSecondStock);
        milestoneEvidence.put("woodSources", List.copyOf(woodSources));
        write("working-group-milestone-conversation.json", milestoneEvidence);
        pass("working-group-milestone-conversation", "working-group-milestone-conversation.json");
        var server = mc.getSingleplayerServer();
        UUID owner = mc.player.getUUID();
        serverChange = server.submit(() -> {
            var player = server.getPlayerList().getPlayer(owner);
            if (!loopbackOnly) configureMilestoneModel(player, workSite(), MODEL);
            setMilestoneScheduling(player, false);
            if (loopbackOnly) restoreMilestoneTextIdle(player);
        });
        enter(Phase.RESTORE_MODEL);
    }

    private void verifyMilestoneContext(JsonObject continuation) {
        var context = continuation.getAsJsonObject("context");
        var history = context.getAsJsonArray("groupHistory").asList().stream().map(value -> value.getAsJsonObject())
                .filter(row -> row.get("sequence").getAsLong() == milestoneTopic.sequence()).findFirst().orElseThrow();
        require(history.get("text").getAsString().equals(GROUP_TOPIC)
                        && history.get("timestampMillis").getAsLong() == milestoneTopic.timestampMillis(),
                "The model did not receive the same history topic the peer could read");
        var work = context.getAsJsonObject("recentWork");
        require("AGENT".equals(work.get("source").getAsString())
                && work.get("lastAt").getAsLong() > work.get("firstAt").getAsLong()
                && work.get("topic").equals(continuation.getAsJsonObject("taskFacts").get("memberTask")),
                "The model did not receive dated group-authorized work context");
    }

    private void signalMilestonePeers(FloorState host) {
        long now = System.nanoTime();
        if (now < nextPeerSignal) return;
        nextPeerSignal = now + TimeUnit.MILLISECONDS.toNanos(500);
        milestoneJoins.put(group.members().getFirst().actor().id(), host.join());
        for (int i = 0; i < peerMedia.size(); i++) {
            if (awaitingPeerReconnect(i)) continue;
            var peer = peerMedia.get(i);
            var floor = peer.floorState();
            if (!peerStatus(i, Status.JOINED) || floor == null || !host.call().equals(floor.call())
                    || floor.generation() != host.generation()) continue;
            milestoneJoins.put(peers.get(i).joinedPlayer().getUUID(), floor.join());
            peers.get(i).sendPayload(new FloorInput(floor.call(), floor.join(), floor.generation(), FloorAction.QUIET, 0));
        }
    }

    private List<NightGroupVideoPaidFixture.Receipt> milestoneWire() {
        var rows = paidFour.receipts().stream().filter(row -> row.phase().startsWith("MILESTONE_")).toList();
        require(rows.stream().allMatch(row -> row.status() == 200 && "host".equals(row.account())),
                "Unexpected milestone supplier request");
        return rows;
    }

    private List<String> milestoneSynthesisTexts() {
        if (!loopbackOnly) return tts.synthesisTexts();
        require(tts.synthesisTexts().equals(milestoneSynthesisStart), "Strict milestones used direct synthesis");
        return milestoneWire().stream().filter(row -> row.boundary().equals("tts"))
                .map(NightGroupVideoPaidFixture.Receipt::words).toList();
    }

    private boolean paidFourHasAudio(NightGroupVideoPaidFixture.Receipt model) {
        return milestoneWire().stream().anyMatch(row -> !row.boundary().equals("llm")
                && row.prompt().equals(model.prompt()));
    }

    private static String milestoneRejected(JsonObject diagnostic, String reason) {
        diagnostic.addProperty("reason", reason);
        return null;
    }

    private MilestoneStock awaitSecondStock(int count, long requestedAt, JsonObject diagnostic) {
        long deadline = requestedAt + TimeUnit.SECONDS.toNanos(4);
        synchronized (secondStockLock) {
            var before = latestSecondStock;
            if (before != null && before.sample().observedNanos() <= requestedAt) {
                diagnostic.addProperty("beforeRequestStock", secondStock(before.sample().workers().get(before.source().maid())));
                diagnostic.addProperty("beforeRequestTick", before.sample().tick());
                diagnostic.addProperty("beforeRequestNanos", before.sample().observedNanos());
            }
            while (true) {
                var proof = latestSecondStock;
                if (proof != null) {
                    var source = proof.source();
                    var sample = proof.sample();
                    var worker = sample.workers().get(source.maid());
                    int observed = secondStock(worker);
                    diagnostic.addProperty("beforePlacement", source.stockBeforePlacement());
                    diagnostic.addProperty("placedNanos", source.placedNanos());
                    diagnostic.addProperty("worker", source.maid().toString());
                    diagnostic.addProperty("logsRemoved", sample.secondLogsRemoved());
                    diagnostic.addProperty("observedStock", observed);
                    diagnostic.addProperty("observedTick", sample.tick());
                    diagnostic.addProperty("observedNanos", sample.observedNanos());
                    if (sample.order() == null || !sample.order().order().equals(milestoneBaseline.order().order())
                            || !sample.order().terminal().isEmpty() || !sample.order().delivered().isEmpty()
                            || !milestoneBaseline.receipt().equals(sample.receipt())) {
                        milestoneRejected(diagnostic, "live_order");
                        return null;
                    }
                    if (worker == null || worker.facts() == null || !source.goal().equals(worker.goal())
                            || !source.item().equals(worker.item()) || worker.progress().terminal()
                            || !"active".equals(worker.facts().get("status").getAsString())
                            || worker.progress().delivered() != 0) {
                        milestoneRejected(diagnostic, "live_worker_lease");
                        return null;
                    }
                    if (sample.observedNanos() >= requestedAt && sample.observedNanos() <= deadline
                            && sample.observedNanos() >= source.placedNanos()
                            && sample.secondLogsRemoved() >= count
                            && observed - source.stockBeforePlacement() >= count) return proof;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    milestoneRejected(diagnostic, "stock_timeout");
                    return null;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(secondStockLock, remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    milestoneRejected(diagnostic, "stock_interrupted");
                    return null;
                }
            }
        }
    }

    private synchronized String paidMilestoneReply(String stage, long requestedAt, String instruction,
                                                   JsonObject prompt, JsonObject diagnostic) {
        var milestone = prompt.getAsJsonObject("milestone");
        var facts = prompt.getAsJsonObject("taskFacts");
        if (milestone == null || facts == null || !prompt.has("character") || !prompt.has("role")
                || prompt.toString().contains("authorizedPrivateExcerpt") || prompt.toString().contains(privateMarker))
            return milestoneRejected(diagnostic, "required_fields_or_scope");
        int index = stage.equals("MILESTONE_SILENT") ? 1 : 0;
        boolean followUp = prompt.has("playedReport");
        if (followUp) {
            if (reports.size() != index + 1 || continuations.size() != index
                    || !instruction.contains("React once to the played report"))
                return milestoneRejected(diagnostic, "followup_sequence_or_instruction");
            var first = paidFour.receipts().stream().filter(row -> row.phase().equals(stage)
                    && row.boundary().equals("llm") && row.prompt().equals(reports.get(index)))
                    .findFirst().orElseThrow();
            if (!first.words().equals(prompt.get("playedReport").getAsString())
                    || !milestone.equals(first.prompt().get("milestone"))
                    || prompt.get("character").equals(first.prompt().get("character")))
                return milestoneRejected(diagnostic, "followup_receipt_or_speaker");
            if (paidFour.receipts().stream().noneMatch(row -> row.phase().equals(stage)
                    && row.boundary().equals("audio") && row.words().equals(first.words())))
                return milestoneRejected(diagnostic, "missing_report_audio");
            try {
                long played = awaitMilestoneObservation(milestoneReportPlayed.get(index));
                diagnostic.addProperty("playedNanos", played);
                if (played >= requestedAt)
                    return milestoneRejected(diagnostic, "report_played_after_request");
            } catch (IllegalStateException missing) {
                return milestoneRejected(diagnostic, "missing_report_playback");
            }
            try {
                verifyMilestoneContext(prompt);
            } catch (IllegalStateException | java.util.NoSuchElementException invalid) {
                return milestoneRejected(diagnostic, "followup_context");
            }
            var workers = awaitMilestoneObservation(milestoneStock.get(index)).sample().workers();
            if (workers.entrySet().stream().noneMatch(row -> maidName(row.getKey()).equals(prompt.get("character").getAsString())
                    && row.getValue().item().equals(facts.get("memberTask").getAsString())))
                return milestoneRejected(diagnostic, "followup_worker");
            continuations.add(prompt);
            if (index == 1) {
                silentResponseAt = System.nanoTime();
                return "<END>";
            }
            var topic = prompt.getAsJsonObject("context").getAsJsonArray("groupHistory").asList().stream()
                    .map(row -> row.getAsJsonObject()).filter(row -> row.get("sequence").getAsLong() == milestoneTopic.sequence())
                    .findFirst().orElseThrow();
            return "\u6211\u8bb0\u5f97\u8fd9\u53e5\uff1a" + topic.get("text").getAsString() + " " + CONTINUATION_CODE;
        }
        if (reports.size() != index || !instruction.contains("Briefly report the verified milestone"))
            return milestoneRejected(diagnostic, "report_sequence_or_instruction");
        if (index == 0 && !milestoneStock.getFirst().isDone())
            return milestoneRejected(diagnostic, "missing_default_off_stock");
        if (woodSources.size() <= index) return milestoneRejected(diagnostic, "missing_placement");
        var source = woodSources.get(index);
        var acquired = milestone.getAsJsonObject("acquired");
        int count = NightGroupVideoPaidFixture.count(acquired, source.item());
        diagnostic.addProperty("item", source.item());
        diagnostic.addProperty("requestedCount", count);
        diagnostic.addProperty("requestedNanos", requestedAt);
        var receipt = acquisitionReceipt(milestoneBaseline.order().order(), source.item());
        diagnostic.addProperty("expectedReceipt", receipt.toString());
        if (!receipt.toString().equals(milestone.get("receipt").getAsString())
                || !"running".equals(milestone.get("status").getAsString())
                || !new com.google.gson.Gson().toJsonTree(milestoneBaseline.receipt().requested()).equals(milestone.get("requested"))
                || !milestone.getAsJsonObject("delivered").isEmpty())
            return milestoneRejected(diagnostic, "request_order_or_receipt");
        if (acquired.size() != 1 || count <= 0) return milestoneRejected(diagnostic, "request_stock");
        if (index == 1) {
            int confirmed = NightGroupVideoPaidFixture.count(facts, "confirmed_for_goal");
            int delivered = NightGroupVideoPaidFixture.count(facts, "verified_delivery");
            diagnostic.addProperty("requestConfirmed", confirmed);
            diagnostic.addProperty("requestDelivered", delivered);
            if (confirmed < count || delivered != 0) return milestoneRejected(diagnostic, "request_stock_facts");
        }
        if (!source.item().equals(facts.get("memberTask").getAsString())
                || !maidName(source.maid()).equals(prompt.get("character").getAsString()))
            return milestoneRejected(diagnostic, "report_worker_or_item");
        var proof = index == 0 ? awaitMilestoneObservation(milestoneStock.getFirst())
                : awaitSecondStock(count, requestedAt, diagnostic);
        if (proof == null) return null;
        var sample = proof.sample();
        if (!sample.order().order().equals(milestoneBaseline.order().order())
                || !sample.order().terminal().isEmpty() || !sample.receipt().delivered().isEmpty()
                || !sample.receipt().equals(milestoneBaseline.receipt()))
            return milestoneRejected(diagnostic, "sample_order");
        if (count > acquired(sample.workers().get(source.maid())) - source.stockBeforePlacement())
            return milestoneRejected(diagnostic, "sample_stock");
        if (index == 1) {
            milestoneStock.get(index).complete(proof);
            matchedSecondStock = diagnostic.deepCopy();
        }
        reportRequests.add(receipt);
        reports.add(prompt);
        String item = facts.get("memberTask").getAsString();
        return "\u6211\u521a\u91c7\u5230" + count + "\u4e2a" + NightGroupVideoPaidFixture.WOOD.get(item)
                + "\u3002" + REPORT_CODE + (index + 1) + "\u3002";
    }

    private static <T> T awaitMilestoneObservation(CompletableFuture<T> observation) {
        try {
            return observation.get(4, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for the milestone observation", interrupted);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new IllegalStateException("Missing the required milestone observation", failure);
        }
    }

    private static UUID acquisitionReceipt(UUID order, String item) {
        return UUID.nameUUIDFromBytes((order + "/team-acquired/" + item)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private NightGroupVideoMediaProbe.SpeechEvent milestonePlayback(NightGroupVideoPaidFixture.Receipt model) {
        var hold = paidFour.milestoneAudio(model.words());
        var floor = hostMedia.floorState();
        return hold == null || floor == null ? null : fourPlayed(floor, hold);
    }

    private Map<UUID, String> paidMilestoneAudio(NightGroupVideoPaidFixture.Receipt model,
                                                  List<NightGroupVideoPaidFixture.Receipt> wire) {
        var hold = paidFour.milestoneAudio(model.words());
        if (hold == null || !hold.arrived().isDone()) return Map.of();
        hold.release();
        if (!hold.downloaded().isDone()) return Map.of();
        var speech = milestonePlayback(model);
        if (speech == null) return Map.of();
        var stages = wire.stream().filter(row -> row.phase().equals(model.phase())
                && row.words().equals(model.words()) && !row.boundary().equals("llm")).toList();
        if (stages.size() < 2) return Map.of();
        require(stages.size() == 2 && stages.getFirst().boundary().equals("tts")
                        && stages.getLast().boundary().equals("audio") && model.nanos() < stages.getFirst().nanos()
                        && stages.getFirst().nanos() < stages.getLast().nanos() && stages.getLast().nanos() < speech.nanos()
                        && speech.nanos() < playedAt(speech) && maidName(speech.maid()).equals(character(model))
                        && stages.stream().allMatch(row -> row.prompt().equals(model.prompt())
                                && row.audioHash().equals(speech.audioHash())),
                "Milestone synthesis, download and host playback did not match the model turn");
        var audience = new LinkedHashMap<UUID, String>();
        UUID host = group.members().getFirst().actor().id();
        require(speech.join().equals(milestoneJoins.get(host)), "Milestone host join changed");
        audience.put(host, speech.audioHash());
        var events = new ArrayList<Object>();
        events.add(speech);
        for (int i = 0; i < 2; i++) {
            UUID peer = scene.players().get(i);
            var event = peerMedia.get(i).speechEvents().stream()
                    .filter(row -> speech.audioHash().equals(row.audioHash())).findFirst().orElse(null);
            if (event == null) return Map.of();
            require("TrackedSpeech".equals(event.protocol()) && speech.call().equals(event.call())
                            && event.join().equals(milestoneJoins.get(peer)) && event.generation() == speech.generation()
                            && event.turn() == speech.turn() && event.maid().equals(speech.maid()),
                    "Milestone peer received a different turn or join lease");
            var terminal = simulatedTerminals.stream().filter(row -> peer.equals(row.get("player"))
                    && row.get("submission") instanceof FloorInput input && input.action() == FloorAction.FAILED
                    && event.call().equals(input.call()) && event.join().equals(input.join())
                    && event.generation() == input.generation() && event.turn() == input.value()).findFirst().orElse(null);
            if (terminal == null) return Map.of();
            events.add(event);
            events.add(terminal);
            audience.put(peer, event.audioHash());
        }
        require(audience.size() == 3 && Set.copyOf(milestoneJoins.values()).size() == 3
                        && !peerMedia.get(2).receivedSpeech(speech.audioHash()), "Milestone audio escaped its joined audience");
        var lines = GroupVideoClient.visibleLines(groupId).stream()
                .filter(line -> line.call().equals(callId) && line.text().equals(model.words())).toList();
        if (lines.isEmpty()) return Map.of();
        require(lines.size() == 1, "Duplicate host milestone timeline line");
        var line = lines.getFirst();
        var timeline = new ArrayList<Object>();
        timeline.add(line);
        for (int i = 0; i < 2; i++) {
            UUID peer = scene.players().get(i);
            var matches = milestonePeerLines.get(i).stream().filter(row -> row.call().equals(callId)
                    && row.text().equals(model.words())).toList();
            if (matches.isEmpty()) return Map.of();
            require(matches.size() == 1 && matches.getFirst().sequence() == line.sequence()
                            && matches.getFirst().join().equals(milestoneJoins.get(peer)),
                    "Peer milestone timeline did not match the host and the current join");
            timeline.add(matches.getFirst());
        }
        require(milestonePeerLines.subList(2, 4).stream().flatMap(List::stream)
                        .noneMatch(row -> row.call().equals(callId) && row.text().equals(model.words())),
                "Milestone timeline escaped its joined audience");
        milestoneEvidence.put(model.words(), Map.of("audience", events, "hostPlayedNanos", playedAt(speech),
                "timeline", timeline));
        return audience;
    }

    private boolean verifyPaidMilestoneLedger(Minecraft mc, List<NightGroupVideoPaidFixture.Receipt> models, int index) {
        if (ledgerSample == null) {
            sampleCancelLedger(mc.getSingleplayerServer());
            return false;
        }
        if (!ledgerSample.isDone()) return false;
        var rows = ledgerSample.join();
        ledgerSample = null;
        require(rows.containsAll(milestoneLedgerBaseline) && milestoneScheduleConfirmed,
                "Milestone broke WORK ledger continuity or lacked schedule confirmation");
        var added = rows.stream().filter(row -> !milestoneLedgerBaseline.contains(row)).toList();
        int modelCount = 2 * (index + 1);
        int operationCount = index == 0 ? 4 : 7;
        if (added.size() < operationCount || added.stream().anyMatch(row -> row.settledAt() == null)) return false;
        var wire = milestoneWire();
        require(models.size() == modelCount && added.size() == operationCount
                        && wire.size() == modelCount + 2 * (operationCount - modelCount)
                        && paidFour.requestCount() == milestonePaidStart + wire.size()
                        && added.stream().map(GroupPaymentService.Entry::operationId).distinct().count() == operationCount,
                "Unexpected paid milestone model, synthesis or operation count");
        var correlated = new ArrayList<Object>();
        UUID owner = mc.player.getUUID();
        for (int i = 0; i < models.size(); i++) {
            var model = models.get(i);
            UUID receipt = UUID.fromString(model.prompt().getAsJsonObject("milestone").get("receipt").getAsString());
            var event = new com.huhutalk.core.social.GroupDialogueScheduler.Event(Source.VIDEO_WORK_MILESTONE,
                    Math.max(1, receipt.getLeastSignificantBits() & Long.MAX_VALUE));
            String key = "com.huhutalk.core.social.GroupVideoService/work-milestone/" + milestoneBaseline.order().order()
                    + "/" + receipt + (i % 2 == 0 ? "/report" : "/reply");
            UUID request = UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var turn = added.stream().filter(row -> request.equals(row.requestId())).toList();
            boolean silent = "<END>".equals(model.words());
            UUID maid = group.members().stream().filter(member -> member.actor().kind() == Kind.MAID
                            && member.name().equals(character(model))).findFirst().orElseThrow().actor().id();
            verifyWorkStages(turn, silent ? Set.of(Stage.REPLY) : Set.of(Stage.REPLY, Stage.SYNTHESIS),
                    callId, maid, owner, PayerType.SPONSOR);
            require(turn.stream().allMatch(row -> row.event().equals(event) && row.trigger() == Trigger.CONTEXT
                            && row.authorizationVersion() == resumedWorkSponsor.version()
                            && row.dailyLimit() == FOUR_SPONSOR_LIMIT && row.units() == 1),
                    "Milestone operation did not settle against the canonical acquisition and resumed sponsor");
            var supplier = wire.stream().filter(row -> row.prompt().equals(model.prompt())).toList();
            correlated.add(Map.of("receipt", receipt, "actor", maid, "payment", turn, "supplier", supplier));
        }
        milestoneEvidence.put("paidTurns", correlated);
        var floor = hostMedia.floorState();
        require(floor != null && hostMedia.floorEvents().stream().anyMatch(row ->
                        row.payload() instanceof FloorInput input && input.action() == FloorAction.QUIET
                                && floor.call().equals(input.call()) && floor.join().equals(input.join())
                                && floor.generation() == input.generation()),
                "Minecraft host did not send its own quiet signal on the milestone lease");
        milestoneEvidence.put("joinedLeases", Map.copyOf(milestoneJoins));
        return true;
    }

    private List<Integer> speechPacketCounts() {
        return List.of(hostMedia.speechPackets(), peerMedia.get(0).speechPackets(), peerMedia.get(1).speechPackets(),
                peerMedia.get(2).speechPackets());
    }

    private Map<UUID, String> audioRecipients(VoiceCallSmokeBackend.LocalTtsFixture.SynthesisHold gate, JsonObject turn) {
        UUID maid = group.members().stream().filter(member -> member.actor().kind() == Kind.MAID
                && member.name().equals(turn.get("speaker").getAsString())).findFirst().orElseThrow().actor().id();
        String hash = NightGroupVideoMediaProbe.hash(gate.audio());
        var recipients = List.of(group.members().getFirst().actor().id(), scene.players().get(0), scene.players().get(1));
        var probes = List.of(hostMedia, peerMedia.get(0), peerMedia.get(1));
        var found = new LinkedHashMap<UUID, String>();
        for (int i = 0; i < probes.size(); i++) {
            var probe = probes.get(i);
            var matches = probe.speechHashes().entrySet().stream().filter(row -> hash.equals(row.getValue())).toList();
            if (matches.isEmpty()) return Map.of();
            require(matches.size() == 1 && maid.equals(probe.spokenTurns().get(matches.getFirst().getKey())),
                    "The milestone audio did not match the model speaker");
            found.put(recipients.get(i), hash);
        }
        require(!peerMedia.get(2).receivedSpeech(hash), "A player outside the call received milestone audio");
        return found;
    }

    private void prepareMilestone(Minecraft mc, boolean second) {
        var server = mc.getSingleplayerServer();
        UUID owner = mc.player.getUUID();
        serverChange = server.submit(() -> {
            var player = server.getPlayerList().getPlayer(owner);
            if (!second && !loopbackOnly) configureMilestoneModel(player, MILESTONE_SITE, MILESTONE_SITE);
            if (!second && loopbackOnly && milestoneTextIdle == null) {
                isolateMilestoneTextIdle(player);
                paidFour.expectMilestones(this::paidMilestoneReply);
            }
            var level = player.serverLevel();
            String item = second ? "minecraft:spruce_log" : "minecraft:oak_log";
            var baseline = milestoneBaseline.order();
            var order = GroupTeamDelegation.teamStatus(player, groupId);
            try {
                require(order != null && baseline.order().equals(order.order()) && order.terminal().isEmpty()
                                && order.delivered().isEmpty()
                                && GroupTeamDelegation.ownerMilestone(player, groupId).filter(milestoneBaseline.receipt()::equals).isPresent(),
                        "Milestone placement lost the original live order");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            var original = baseline.assignments().stream().filter(row -> row.item().equals(item)).findFirst().orElseThrow();
            require(order.assignments().contains(original), "Milestone placement lost the original material assignment");
            var entity = level.getEntity(original.maid());
            if (!(entity instanceof EntityMaid worker) || !worker.isAlive() || !scene.maidEntities().contains(worker.getId())) {
                throw new IllegalStateException("The assigned wood worker is missing from the scene");
            }
            int workerIndex = scene.maidEntities().indexOf(worker.getId());
            UUID stable = scene.maids().get(workerIndex).id();
            require(woodSources.stream().noneMatch(source -> source.maid().equals(stable)),
                    "Milestone materials share a stable worker identity");
            var facts = AgentGoalService.teamTaskFacts(player, worker, stable.toString(), groupId, original.goal()).orElseThrow();
            require("active".equals(facts.get("status").getAsString()) && facts.get("counts_verified").getAsBoolean(),
                    "Milestone placement requires an active worker and verified inventory");
            var counts = facts.getAsJsonArray("requirements").asList().stream()
                    .map(element -> element.getAsJsonObject()).filter(row -> item.equals(row.get("item").getAsString()))
                    .findFirst().orElseThrow();
            int before = counts.get("currently_in_stock").getAsInt();
            require(before == 0 && acquired(item, facts) == 0 && counts.get("verified_delivery").getAsInt() == 0,
                    "The assigned worker already had milestone material");

            var assignedStation = station(scene.stage(), workerIndex + 3);
            var stationCenter = Vec3.atBottomCenterOf(assignedStation);
            if (second) {
                // Start the second trial at the assigned worker's established fixture station.
                worker.getNavigation().stop();
                worker.teleportTo(stationCenter.x, stationCenter.y, stationCenter.z);
            }
            var feet = worker.position();
            var anchor = worker.blockPosition();
            var log = second ? Blocks.SPRUCE_LOG : Blocks.OAK_LOG;
            var leaves = second ? Blocks.SPRUCE_LEAVES : Blocks.OAK_LEAVES;
            var observation = new WoodObservation();
            var rejected = new LinkedHashMap<BlockPos, String>();
            var candidates = BlockPos.betweenClosedStream(anchor.offset(-3, 0, -3), anchor.offset(3, 0, 3))
                    .map(BlockPos::immutable)
                    .sorted(java.util.Comparator.<BlockPos>comparingDouble(root ->
                            Vec3.atBottomCenterOf(root).distanceToSqr(Vec3.atBottomCenterOf(scene.stage()))).reversed())
                    .toList();
            for (var root : candidates) {
                double distanceSquared = feet.distanceToSqr(Vec3.atBottomCenterOf(root));
                if (distanceSquared < 4 || distanceSquared > 3.2 * 3.2
                        || root.getY() != scene.stage().getY()
                        || Math.abs(root.getX() - scene.stage().getX()) >= 18
                        || Math.abs(root.getZ() - scene.stage().getZ()) >= 14
                        || !level.hasChunkAt(root) || !level.mayInteract(player, root)) continue;
                var support = root.below();
                var supportState = level.getBlockState(support);
                if (!supportState.isFaceSturdy(level, support, Direction.UP)
                        || !java.util.stream.IntStream.rangeClosed(0, 3).allMatch(y -> level.isEmptyBlock(root.above(y)))) {
                    rejected.put(root, "support_or_column");
                    continue;
                }
                if (!observation.clearCenter(level, worker.getEyePosition(), root)) {
                    rejected.put(root, "worker_center_air_channel");
                    continue;
                }
                if (woodApproach(worker, root) == null) {
                    rejected.put(root, "no_approach_before_planting");
                    continue;
                }
                level.setBlockAndUpdate(support, Blocks.DIRT.defaultBlockState());
                for (int y = 0; y < 3; y++) level.setBlockAndUpdate(root.above(y), log.defaultBlockState());
                level.setBlockAndUpdate(root.above(3), leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false));
                var approach = woodApproach(worker, root);
                var column = List.of(root, root.above(), root.above(2));
                var rooted = observation.read(observation.rooted, null, level, root);
                var sample = observation.sample(level, worker, root, item);
                lastWoodSearch = Map.of("item", item, "worker", stable, "goal", original.goal(),
                        "approach", approach == null ? "missing" : approach, "naturalTrunk", rooted,
                        "observation", sample, "rejected", rejected, "tick", server.getTickCount());
                require(column.equals(rooted) && level.getBlockState(support).is(Blocks.DIRT)
                                && level.getBlockState(root.above(3)).is(leaves)
                                && approach != null && Boolean.TRUE.equals(sample.get("rootInScan")),
                        "Planted milestone trunk failed the native observation or approach check");
                woodSources.add(new WoodSource(level.dimension().location().toString(), stable, original.goal(), item,
                        assignedStation, feet, root, support, level.getBlockState(support).toString(), approach,
                        distanceSquared, "planted_three_logs", before, System.nanoTime(), lastWoodSearch));
                return;
            }
            lastWoodSearch = Map.of("item", item, "worker", stable, "goal", original.goal(), "feet", feet,
                    "eye", worker.getEyePosition(), "rejected", rejected,
                    "result", "no_loaded_supported_clear_reachable_root", "tick", server.getTickCount());
        });
    }

    // Read package-private production observations without adding a public fixture API.
    private static final class WoodObservation {
        private final Method center;
        private final Method scan;
        private final Method samples;
        private final Method position;
        private final Method id;
        private final Method rooted;

        private WoodObservation() {
            try {
                var owner = Class.forName("com.huhutalk.core.agent.AgentOreObservation");
                center = method(owner, "isVisibleTarget", ServerLevel.class, Vec3.class, BlockPos.class);
                scan = method(owner, "scanResources", ServerLevel.class, BlockPos.class, Vec3.class, boolean.class);
                samples = method(scan.getReturnType(), "resources");
                var row = Class.forName(owner.getName() + "$ResourceSample");
                position = method(row, "position");
                id = method(row, "id");
                rooted = method(Class.forName("com.huhutalk.core.agent.AgentNaturalTrunk"), "findRooted",
                        ServerLevel.class, BlockPos.class);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot access native milestone observations", failure);
            }
        }

        private Object read(Method accessor, Object receiver, Object... arguments) {
            try {
                return accessor.invoke(receiver, arguments);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot read native milestone observation " + accessor.getName(), failure);
            }
        }

        private boolean clearCenter(ServerLevel level, Vec3 eye, BlockPos root) {
            return Boolean.TRUE.equals(read(center, null, level, eye, root));
        }

        private Map<String, Object> sample(ServerLevel level, EntityMaid worker, BlockPos root, String item) {
            var eye = worker.getEyePosition();
            var scanResult = read(scan, null, level, worker.blockPosition(), eye, true);
            if (!(read(samples, scanResult) instanceof List<?> rows)) {
                throw new IllegalStateException("Native resource scan did not return samples");
            }
            var matching = rows.stream().filter(row -> item.equals(read(id, row)))
                    .map(row -> read(position, row)).toList();
            var blocks = java.util.stream.IntStream.rangeClosed(-1, 3).mapToObj(root::above)
                    .map(pos -> level.hasChunkAt(pos) ? level.getBlockState(pos).toString() : "unloaded").toList();
            return Map.of("feet", worker.position(), "eye", eye, "root", root, "support", root.below(),
                    "supportThroughCrown", blocks, "rootCenterClear", clearCenter(level, eye, root),
                    "matchingScanPositions", matching, "rootInScan", matching.contains(root));
        }
    }

    private static BlockPos woodApproach(EntityMaid worker, BlockPos root) {
        var level = worker.level();
        for (var direction : Direction.Plane.HORIZONTAL) {
            var stand = root.relative(direction);
            if (!level.hasChunkAt(stand) || !level.getBlockState(stand.below()).isFaceSturdy(level, stand.below(), Direction.UP)
                    || !level.noCollision(worker, worker.getBoundingBox().move(Vec3.atBottomCenterOf(stand).subtract(worker.position())))) {
                continue;
            }
            var path = worker.getNavigation().createPath(stand, 0);
            if (path == null || !path.canReach()) continue;
            boolean crossesTrunk = java.util.stream.IntStream.range(0, path.getNodeCount())
                    .anyMatch(i -> path.getNode(i).asBlockPos().equals(root));
            if (!crossesTrunk) return stand;
        }
        return null;
    }

    private void isolateMilestoneTextIdle(ServerPlayer owner) {
        var original = milestoneAutonomy(owner, null, null);
        milestoneTextIdle = new MilestoneTextIdle(original, null, null);
        verifyMilestoneAutonomy(original);
        var profile = original.snapshot().profile();
        var scoped = new GroupChat.AutonomyProfile(Math.max(profile.openingIdleSeconds(), 3600),
                profile.greeting(), profile.existingMembers());
        boolean changed = !scoped.equals(profile);
        var isolated = changed ? milestoneAutonomy(owner, original.snapshot(), scoped) : original;
        milestoneTextIdle = new MilestoneTextIdle(original, isolated, null);
        verifyMilestoneAutonomy(isolated);
        var expected = changed ? new GroupChat.AutonomySnapshot(scoped, GroupChat.AutonomySource.GROUP_OVERRIDE, false)
                : original.snapshot();
        require(expected.equals(isolated.snapshot()), "Milestone text idle profile was not applied");
    }

    private void restoreMilestoneTextIdle(ServerPlayer owner) {
        var scope = milestoneTextIdle;
        var original = scope.original().snapshot();
        var expectedSource = original.source();
        var scheduleEdit = milestoneScheduleEdit;
        if (expectedSource == GroupChat.AutonomySource.LEGACY_WORLD && scheduleEdit != null
                && scheduleEdit.groups().size() == 1 && groupId.equals(scheduleEdit.groups().getFirst().id())) {
            // The confirmed UPDATE_SCHEDULING created the legacy fallback for this group.
            expectedSource = GroupChat.AutonomySource.LEGACY_GROUP;
        }
        var expected = new GroupChat.AutonomySnapshot(original.profile(), expectedSource, original.disabled());
        var expectedReadback = expected;
        if (!scope.original().equals(scope.isolated())) {
            var next = original.source() == GroupChat.AutonomySource.GROUP_OVERRIDE ? original.profile() : null;
            var receipt = milestoneAutonomy(owner, scope.isolated().snapshot(), next);
            milestoneTextIdle = new MilestoneTextIdle(scope.original(), scope.isolated(), receipt);
            verifyMilestoneAutonomy(receipt);
            require(expected.equals(receipt.snapshot()), "Unexpected milestone text idle restore snapshot: " + receipt);
            expectedReadback = receipt.snapshot();
        }
        var restored = milestoneAutonomy(owner, null, null);
        milestoneTextIdle = new MilestoneTextIdle(scope.original(), scope.isolated(), restored);
        verifyMilestoneAutonomy(restored);
        require(expectedReadback.equals(restored.snapshot()), "Unexpected milestone text idle readback: " + restored);
    }

    private GroupAutonomyPayloads.Result milestoneAutonomy(ServerPlayer owner, GroupChat.AutonomySnapshot expected,
                                                          GroupChat.AutonomyProfile next) {
        return GroupChatService.autonomy(owner, new GroupAutonomyPayloads.Request(UUID.randomUUID(), groupId,
                expected, next));
    }

    private void verifyMilestoneAutonomy(GroupAutonomyPayloads.Result result) {
        require(result.status() == GroupChatPayloads.Status.OK && groupId.equals(result.group()) && result.canEdit()
                        && result.snapshot() != null && !result.snapshot().disabled(),
                "Milestone text idle autonomy rejected: " + result);
    }

    private void writeMilestoneTextIdle() throws IOException {
        var scope = milestoneTextIdle;
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("stage", phase.name());
        evidence.put("original", scope.original());
        if (scope.isolated() != null) {
            evidence.put("isolated", scope.isolated());
            evidence.put("unchanged", scope.original().equals(scope.isolated()));
            if (scope.isolated().snapshot() != null) {
                evidence.put("activeOpeningIdleSeconds", scope.isolated().snapshot().profile().openingIdleSeconds());
                if (scope.original().snapshot() != null) {
                    evidence.put("cleanup", scope.original().equals(scope.isolated()) ? "readback_only"
                            : scope.original().snapshot().source() == GroupChat.AutonomySource.GROUP_OVERRIDE
                                    ? "restore_original_group_override" : "remove_temporary_group_override");
                }
            }
        }
        if (milestoneScheduleEdit != null) evidence.put("scheduleEdit", milestoneScheduleEdit);
        if (scope.restored() != null) {
            evidence.put("restored", scope.restored());
            if (scope.original().snapshot() != null && scope.restored().snapshot() != null) {
                evidence.put("sourceTransition", scope.original().snapshot().source() + " -> "
                        + scope.restored().snapshot().source());
            }
        }
        write("working-group-milestone-text-idle.json", evidence);
    }

    private void setMilestoneScheduling(ServerPlayer owner, boolean enabled) {
        GroupChatService.handle(owner, milestoneSchedulePacket(UUID.randomUUID(), enabled));
    }

    private GroupChatPayloads.Request milestoneSchedulePacket(UUID request, boolean enabled) {
        return new GroupChatPayloads.Request(request, GroupChatPayloads.Action.UPDATE_SCHEDULING,
                groupId, 0, "", List.of(), new GroupChat.Scheduling(!enabled, 2, 2),
                new GroupChat.Scheduling(enabled, 2, 2));
    }

    private void configureMilestoneModel(ServerPlayer owner, String site, String model) {
        for (int id : scene.maidEntities()) {
            var maid = (EntityMaid) owner.serverLevel().getEntity(id);
            maid.getAiChatManager().llmSite = site;
            maid.getAiChatManager().llmModel = model;
            if (loopbackOnly) verifyWorkerModel(maid, site, model);
        }
    }

    private void startMilestoneModel() throws IOException {
        milestoneModel = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var site = new LLMOpenAISite(MILESTONE_SITE,
                ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png"),
                "http://127.0.0.1:" + milestoneModel.getAddress().getPort() + "/chat/completions",
                true, "fixture", Map.of(), List.of(new LLMOpenAISite.ModelEntry(MILESTONE_SITE)));
        AvailableSites.LLM_SITES.put(MILESTONE_SITE, site);
        var gson = new GsonBuilder().create();
        milestoneModel.createContext("/chat/completions", exchange -> {
            try (exchange) {
                var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                var input = JsonParser.parseString(body.getAsJsonArray("messages").get(1).getAsJsonObject()
                        .get("content").getAsString());
                String text = input.isJsonObject() ? milestoneReply(input.getAsJsonObject()) : "<END>";
                byte[] response = gson.toJson(Map.of("choices", List.of(Map.of("message",
                        Map.of("role", "assistant", "content", text))))).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                if (input.isJsonObject() && input.getAsJsonObject().has("reportedMilestone")
                        && input.getAsJsonObject().get("followUp").getAsBoolean() && "<END>".equals(text)) {
                    silentResponseAt = System.nanoTime();
                }
            }
        });
        milestoneModel.start();
    }

    private String workSite() {
        return loopbackOnly ? NightGroupVideoLoopback.SITE : "deepseek";
    }

    private void verifyWorkerModel(EntityMaid maid, String site, String model) {
        var decision = MaidSocialModel.directDecision(maid).orElseThrow(
                () -> new IllegalStateException("Missing model in " + phase + " for " + maid.getName().getString()));
        require(model.equals(decision.modelName()) && (!loopbackOnly || site.equals(decision.provider())),
                "Unexpected worker selection in " + phase + ": " + decision.provider() + "/" + decision.modelName());
        if (loopbackOnly) loopback.selection(phase.name(), maid.getUUID().toString(), decision.provider(), decision.modelName());
    }

    private String milestoneReply(JsonObject turn) {
        String text = "<END>";
        if (turn.has("reportedMilestone")) {
            if (turn.get("followUp").getAsBoolean()) {
                continuations.add(turn);
                if (continuations.size() == 1) text = "收工后可以试试我们聊过的落叶狐狸，" + CONTINUATION_CODE + "。";
            } else {
                var receipt = turn.getAsJsonObject("reportedMilestone");
                reportRequests.add(UUID.fromString(receipt.get("receipt").getAsString()));
                if (reports.size() < 2) {
                    reports.add(turn);
                    text = "我刚采到这些原木：" + receipt.getAsJsonObject("acquired") + "。"
                            + REPORT_CODE + reports.size() + "。";
                }
            }
        }
        return text;
    }

    private String loopbackReply(String route, JsonObject input) {
        if (route.equals("SPEECH/direct") && input.has("request") && input.has("taskFacts")
                && input.get("request").getAsString().contains(WORK_CODE)) {
            var facts = input.getAsJsonObject("taskFacts");
            var counts = facts.getAsJsonObject("memberFacts");
            if (!counts.get("counts_verified").getAsBoolean()) return null;
            String item = facts.get("memberTask").getAsString();
            String log = switch (item) {
                case "minecraft:oak_log" -> "橡木原木";
                case "minecraft:spruce_log" -> "云杉原木";
                case "minecraft:birch_log" -> "白桦原木";
                default -> null;
            };
            if (log == null) return null;
            return "我负责收集" + log + "。" + WORK_CODE;
        }
        if (route.equals("PRIVATE_SEED/direct") && privateSeed().equals(privateField(input, "content"))) {
            return "好的，我记住了。";
        }
        if (!loopbackOnly && route.startsWith("PRIVATE_") && route.endsWith("/direct") && input.has("request")
                && input.get("request").getAsString().endsWith(PRIVATE_QUESTION)
                && input.has("authorizedPrivateExcerpt")
                && input.get("authorizedPrivateExcerpt").getAsString().contains(privateMarker)) {
            return "纸风车编号是 " + privateMarker + "。";
        }
        return null;
    }

    private static boolean hasChinese(String text) {
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    private String privateSeed() {
        return "请记住我们两个人私下确认的纸风车编号是 " + privateMarker + "。";
    }

    private NightGroupVideoPaidFixture.Hold privatePaidHold;
    private FloorState privateFloor;
    private VisibleLine privateInput;
    private long privateInputLowerBound;
    private Map<UUID, UUID> privateBefore;
    private Map<UUID, UUID> privateAfter;
    private long privateReleasedAt;
    private int privateProviderStart;
    private int privateDirectStart;
    private List<Integer> privateSpeechStart;
    private long privatePlayedStart;
    private List<GroupPaymentService.Entry> privateLedgerStart;
    private int privateDeniedTicks;
    private static final String PRIVATE_DENIED_KEY = "分享私聊：纸风车编号";

    private record PrivateReadiness(UUID actor, boolean enabled, boolean ready, int serverTick, long wallMillis) {}

    private CompletableFuture<PrivateReadiness> privateReadiness;
    private PrivateReadiness firstPrivateNotReady;
    private FloorState privateReadinessFloor;
    private Map<UUID, UUID> privateReadinessJoins;

    private PrivateReadiness samplePrivateReadiness(MinecraftServer server, FloorState floor,
                                                   Map<UUID, UUID> joins, Member original)
            throws ReflectiveOperationException, IOException {
        var session = method(GroupVideoService.class, "byId", MinecraftServer.class, UUID.class)
                .invoke(null, server, floor.call());
        if (session == null) return null;
        var type = session.getClass();
        var liveGroup = Group.class.cast(field(type, "group").get(session));
        var speech = field(type, "speech").get(session);
        var joined = Map.class.cast(field(type, "joined").get(session));
        if (!liveGroup.id().equals(groupId)
                || !original.equals(liveGroup.member(original.actor()))
                || !original.owner().equals(field(type, "host").get(session))
                || !joined.entrySet().equals(joins.entrySet())
                || !floor.join().equals(joined.get(original.owner()))
                || !Long.valueOf(floor.generation()).equals(method(speech.getClass(), "generation").invoke(speech))
                || method(GroupVideoService.class, "privateView", MinecraftServer.class, type)
                        .invoke(null, server, session) == null) {
            return null;
        }
        var policy = SpaceService.socialPolicy(server);
        var stage = SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY;
        var scope = new SocialPolicyStore.Scope(original.owner(), original.actor().id().toString());
        var effective = policy.effective(scope);
        boolean enabled = policy.budgetEnabled() && Boolean.TRUE.equals(
                method(effective.getClass(), "allows", SocialPolicyStore.Stage.class).invoke(effective, stage));
        boolean ready = Boolean.TRUE.equals(method(GroupVideoService.class, "ready", MinecraftServer.class,
                type, Member.class, SocialPolicyStore.Stage.class, SocialPolicyStore.class)
                .invoke(null, server, session, original, stage, policy));
        return new PrivateReadiness(original.actor().id(), enabled, ready, server.getTickCount(),
                System.currentTimeMillis());
    }

    private boolean awaitPrivateReadiness(FloorState floor, Map<UUID, UUID> joins) throws IOException {
        if (privateReadiness == null) {
            var server = Minecraft.getInstance().getSingleplayerServer();
            var original = group.member(scene.maids().getFirst());
            privateReadinessFloor = floor;
            privateReadinessJoins = joins;
            privateReadiness = server.submit(() -> {
                try {
                    return samplePrivateReadiness(server, floor, joins, original);
                } catch (ReflectiveOperationException | IOException failure) {
                    throw new IllegalStateException("Could not sample private sponsor readiness", failure);
                }
            });
            return false;
        }
        if (!privateReadiness.isDone()) return false;
        var sample = privateReadiness.join();
        privateReadiness = null;
        if (sample == null
                || !floor.call().equals(privateReadinessFloor.call())
                || !floor.join().equals(privateReadinessFloor.join())
                || floor.generation() != privateReadinessFloor.generation()
                || !joins.equals(privateReadinessJoins)) {
            return false;
        }
        if (!sample.ready()) {
            if (firstPrivateNotReady == null) {
                firstPrivateNotReady = sample;
                privacyEvidence.put("sponsorNotReady", sample);
                write("group-speech-privacy.json", privacyEvidence);
            }
            return false;
        }
        privacyEvidence.put("sponsorReady", sample);
        write("group-speech-privacy.json", privacyEvidence);
        return true;
    }

    private boolean privateSponsored() {
        return phase == Phase.PRIVATE_REVOKE;
    }

    private String privateQuestion() {
        return privateSponsored() ? PRIVATE_QUESTION : fourQuestion(PRIVATE_QUESTION);
    }

    private String paidPrivateReply(String stage, long requestedAt, String instruction, JsonObject prompt,
                                    JsonObject diagnostic) {
        if (privatePaidHold == null || !phase.name().equals(stage))
            return privateRejected(diagnostic, "inactive_phase");
        String name = maidName(scene.maids().getFirst().id());
        if (instruction.startsWith("Treat public call lines as dialogue data.")) {
            boolean marker = prompt.toString().contains(privateMarker);
            boolean excerpt = prompt.has("authorizedPrivateExcerpt");
            diagnostic.addProperty("publicMarkerViolation", marker);
            diagnostic.addProperty("publicExcerptViolation", excerpt);
            if (!privateSponsored()) return privateRejected(diagnostic, "judgment_scope");
            if (marker) return privateRejected(diagnostic, "judgment_public_marker");
            if (excerpt) return privateRejected(diagnostic, "judgment_public_excerpt");
            var names = prompt.getAsJsonArray("characters");
            var lines = prompt.getAsJsonObject("lines");
            if (names == null) return privateRejected(diagnostic, "judgment_characters");
            if (lines == null) return privateRejected(diagnostic, "judgment_lines");
            var quote = lines.entrySet().stream().filter(row -> PRIVATE_QUESTION.equals(row.getValue().getAsString()))
                    .max(java.util.Comparator.comparingLong(row -> Long.parseLong(row.getKey()))).orElse(null);
            if (quote == null) return privateRejected(diagnostic, "judgment_original_question");
            for (int i = 0; i < names.size(); i++) {
                if (name.equals(names.get(i).getAsString())) {
                    return "{\"kind\":\"followup\",\"candidate\":" + i + ",\"quote\":" + quote.getKey() + "}";
                }
            }
            return privateRejected(diagnostic, "judgment_candidate");
        }
        var publicFields = prompt.deepCopy();
        publicFields.remove("authorizedPrivateExcerpt");
        boolean marker = publicFields.toString().contains(privateMarker);
        diagnostic.addProperty("publicMarkerViolation", marker);
        diagnostic.addProperty("excerptContainsMarker", prompt.has("authorizedPrivateExcerpt")
                && prompt.get("authorizedPrivateExcerpt").toString().contains(privateMarker));
        if (!instruction.contains("Reply in character with plain dialogue only."))
            return privateRejected(diagnostic, "reply_instruction");
        if (instruction.contains(NightGroupVideoPaidFixture.DISTINCT))
            return privateRejected(diagnostic, "reply_supplement_instruction");
        if (!name.equals(privateField(prompt, "character")))
            return privateRejected(diagnostic, "reply_character");
        if (!privateQuestion().equals(privateField(prompt, "request")))
            return privateRejected(diagnostic, "reply_original_request");
        if (!privateSeed().equals(privateField(prompt, "authorizedPrivateExcerpt")))
            return privateRejected(diagnostic, "reply_exact_excerpt");
        if (marker) return privateRejected(diagnostic, "reply_public_marker");
        return "纸风车编号是 " + privateMarker + "。";
    }

    private static String privateRejected(JsonObject diagnostic, String reason) {
        diagnostic.addProperty("reason", reason);
        return null;
    }

    private static String privateField(JsonObject prompt, String field) {
        var value = prompt.get(field);
        return value == null ? "" : value.getAsString();
    }

    private void seedPrivateConversation(Minecraft mc) {
        String stable = scene.maids().getFirst().id().toString();
        if (!privateSeeded) {
            PacketDistributor.sendToServer(new C2SMaidChatPacket(stable,
                    privateSeed(), false, false));
            privateSeeded = true;
        }
        if (serverChange == null) {
            UUID owner = mc.player.getUUID();
            var server = mc.getSingleplayerServer();
            serverChange = server.submit(() -> {
                var player = server.getPlayerList().getPlayer(owner);
                var member = group.member(scene.maids().getFirst());
                var maid = MaidGroupChatMembers.find(server, member);
                return maid != null && !MaidGroupChatMembers.busy(server, member, maid)
                        && ArchiveService.query(server, player.getUUID(), stable, 0, 5, null, privateMarker).records().stream().anyMatch(record ->
                                record.role() == com.huhutalk.core.archive.ArchiveRole.PLAYER
                                        && record.source() == com.huhutalk.core.archive.ArchiveSource.ONLINE_PHONE_TEXT
                                        && privateSeed().equals(record.text()));
            });
            return;
        }
        if (!serverChange.isDone()) return;
        boolean ready = Boolean.TRUE.equals(serverChange.join());
        serverChange = null;
        if (!ready) return;
        setPrivate(GroupPrivateSharing.Audience.FRIENDS_AND_STRANGERS);
        speechGate = null;
        enter(Phase.PRIVATE_REVOKE);
    }

    private void observeRevocation() throws IOException {
        if (privateUnarmed()) {
            if (!sharingChanged() || !synthesisReady()) return;
            askPrivate();
            return;
        }
        if (!privateInputReady()) return;
        if (!releasedByDriver) {
            require(!privateReleased(), "The TTS hold expired before revocation took effect");
            if (serverChange == null) {
                setPrivate(GroupPrivateSharing.Audience.OFF);
                return;
            }
            if (!sharingChanged()) return;
            if (!releasePrivateSpeech()) return;
            return;
        }
        if (!quarantined()) return;
        if (loopbackOnly && !observePrivateDenial()) return;
        privacyEvidence.put("revoked", quarantineEvidence());
        write("group-speech-privacy.json", privacyEvidence);
        pass("working-group-tts-revoked", "group-speech-privacy.json");
        setPrivate(GroupPrivateSharing.Audience.FRIENDS_AND_STRANGERS);
        speechGate = null;
        privatePaidHold = null;
        privateLedgerStart = null;
        enter(Phase.PRIVATE_REJOIN);
    }

    private boolean observePrivateDenial() {
        String question = fourQuestion(PRIVATE_DENIED_KEY);
        if (privateDeniedTicks == 0) {
            privateDeniedTicks++;
            sendFourTranscript(hostMedia.floorState(), question);
            return false;
        }
        var line = GroupVideoClient.visibleLines(groupId).stream()
                .filter(row -> callId.equals(row.call()) && privateFloor.join().equals(row.join())
                        && question.equals(row.text())).findFirst();
        if (line.isEmpty() || ++privateDeniedTicks <= 40) return false;
        privacyEvidence.put("missingGrant", Map.of("input", line.orElseThrow(),
                "trigger", Trigger.EXPLICIT, "grant", GroupPrivateSharing.Audience.OFF,
                "observedClientTicks", privateDeniedTicks - 1, "providerRequests", 0, "ledgerEntries", 0));
        return true;
    }

    private void observeRejoin(Minecraft mc) throws IOException {
        if (privateUnarmed()) {
            if (!sharingChanged() || !synthesisReady()) return;
            askPrivate();
            return;
        }
        if (!privateInputReady()) return;
        if (!releasedByDriver) require(!privateReleased(), "The TTS hold expired during reconnect");
        if (disconnectedMedia == null) {
            disconnectedMedia = peerMedia.get(1);
            peers.get(1).close();
            return;
        }
        if (!peerReconnectStarted) {
            if (serverChange == null) {
                var server = mc.getSingleplayerServer();
                UUID id = scene.players().get(1);
                serverChange = server.submit(() -> server.getPlayerList().getPlayer(id) == null);
                return;
            }
            if (!serverChange.isDone()) return;
            boolean loggedOut = Boolean.TRUE.equals(serverChange.join());
            serverChange = null;
            if (!loggedOut || memberCount() != 9) return;
            var freshMedia = new NightGroupVideoMediaProbe();
            peers.set(1, new DiamondCoopLocalPlayer(mc.getSingleplayerServer(), "HuhuSky", payload -> {
                freshMedia.receive(payload);
                if (payload instanceof com.huhutalk.network.GroupVideoPayloads.VisibleLine line) {
                    milestonePeerLines.get(1).add(line);
                }
            }));
            peerMedia.set(1, freshMedia);
            peerReconnectStarted = true;
            return;
        }
        if (!rejoinSent) {
            if (!peerStatus(1, Status.INVITED)) {
                var server = mc.getSingleplayerServer();
                if (serverChange == null) {
                    serverChange = server.submit(() -> {
                        var peer = peers.get(1).joinedPlayer();
                        return peer != null && scene.players().get(1).equals(peer.getUUID())
                                && scene.playerEntities().get(1) != peer.getId();
                    });
                    return;
                }
                if (!serverChange.isDone()) return;
                boolean reconnected = Boolean.TRUE.equals(serverChange.join());
                serverChange = null;
                if (reconnected) send(1, Action.OPEN, -1);
                return;
            }
            send(1, Action.JOIN, -1);
            rejoinSent = true;
            return;
        }
        if (!releasedByDriver) {
            if (!peerStatus(1, Status.JOINED) || memberCount() != 10) return;
            if (!releasePrivateSpeech()) return;
        }
        if (!quarantined()) return;
        privacyEvidence.put("reconnected", quarantineEvidence());
        privacyEvidence.put("rejoinedListener", scene.players().get(1));
        privacyEvidence.put("rejoinedViaFreshConnection", true);
        write("group-speech-privacy.json", privacyEvidence);
        pass("working-group-reconnect", "group-speech-privacy.json");
        speechGate = null;
        privatePaidHold = null;
        privateLedgerStart = null;
        enter(Phase.PRIVATE_NEW_LISTENER);
    }

    private void observeNewListener() throws IOException {
        if (privateUnarmed()) {
            if (!synthesisReady()) return;
            askPrivate();
            return;
        }
        if (!privateInputReady()) return;
        if (!releasedByDriver) require(!privateReleased(), "The TTS hold expired before the listener joined");
        if (!observerJoining) {
            send(2, Action.JOIN, -1);
            observerJoining = true;
            return;
        }
        if (!releasedByDriver) {
            if (!peerStatus(2, Status.JOINED) || memberCount() != 11) return;
            if (!releasePrivateSpeech()) return;
        }
        if (!quarantined()) return;
        if (!observerLeaving) {
            var history = peerHistory(2, GroupChatPayloads.Status.OK);
            if (history == null) return;
            require(history.messages().stream().noneMatch(message -> message.text().contains(privateMarker)),
                    "The new listener's group history contained the private marker");
            privacyEvidence.put("audienceChanged", quarantineEvidence());
            privacyEvidence.put("newListener", scene.players().get(2));
            privacyEvidence.put("newListenerHistoryEntries", history.messages().size());
            write("group-speech-privacy.json", privacyEvidence);
            write("group-history-receipts.json", historyReceipts);
            pass("working-group-tts-audience-changed", "group-speech-privacy.json", "group-history-receipts.json");
            send(2, Action.LEAVE, -1);
            observerLeaving = true;
        }
        if (memberCount() != 10 || !peerStatus(2, Status.ENDED)) return;
        send(1, Action.LEAVE, -1);
        enter(Phase.RETURNED);
    }

    private void groupMessage(UUID request, String text) {
        PacketDistributor.sendToServer(new GroupChatPayloads.Request(request, GroupChatPayloads.Action.SEND,
                groupId, 0, text, List.of()).payload());
    }

    private static List<Message> workReplies(List<Message> messages) {
        return messages.stream().filter(message -> message.sender().kind() == Kind.MAID
                && message.text().contains(WORK_CODE)).toList();
    }

    private static boolean mentionsAssignedLog(String reply, String item) {
        String english = reply.toLowerCase(java.util.Locale.ROOT);
        return switch (item) {
            case "minecraft:oak_log" -> reply.contains("橡木") || english.contains("oak");
            case "minecraft:spruce_log" -> reply.contains("云杉") || english.contains("spruce");
            case "minecraft:birch_log" -> reply.contains("白桦") || reply.contains("桦木") || english.contains("birch");
            default -> false;
        };
    }

    private GroupChatPayloads.Response peerHistory(int peer, GroupChatPayloads.Status expected) {
        if (historyRequest == null) {
            if (System.nanoTime() < nextHistoryRequest) return null;
            historyRequest = UUID.randomUUID();
            peers.get(peer).send(new GroupChatPayloads.Request(historyRequest, GroupChatPayloads.Action.HISTORY,
                    groupId, 0, "", List.of()));
            return null;
        }
        var response = peers.get(peer).take(historyRequest);
        if (response == null) return null;
        historyRequest = null;
        UUID requester = scene.historyRequesters().get(peer);
        var receipt = Map.<String, Object>of("request", response.request(), "requester", requester, "group", groupId,
                "groupMember", group.member(Actor.player(requester)) != null, "groupResponseChannelRegistered", true,
                "hadProPhoneAtSetup", scene.historyRequesterPhones().get(peer),
                "status", response.status(), "expected", expected, "entries", response.messages().size());
        historyReceipts.add(receipt);
        if (response.status() == GroupChatPayloads.Status.BUSY) {
            require(++historyBusy <= MAX_HISTORY_BUSY, "Group history retry limit exceeded: " + receipt);
            nextHistoryRequest = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250L * historyBusy);
            return null;
        }
        historyBusy = 0;
        nextHistoryRequest = 0;
        require(response.status() == expected, "Unexpected group history receipt: " + receipt);
        return response;
    }

    private WorkState sampleWork(Minecraft mc) {
        if (workSample == null) {
            var server = mc.getSingleplayerServer();
            UUID owner = mc.player.getUUID();
            workSample = server.submit(() -> {
                var player = server.getPlayerList().getPlayer(owner);
                try {
                    var policy = SpaceService.socialPolicy(server);
                    long now = System.currentTimeMillis();
                    var order = GroupTeamDelegation.teamStatus(player, groupId);
                    var workers = new LinkedHashMap<UUID, WorkerState>();
                    if (order != null) {
                        for (int i = 0; i < 3; i++) {
                            var worker = player.serverLevel().getEntity(scene.maidEntities().get(i));
                            if (worker == null) continue;
                            for (var assignment : order.assignments()) {
                                if (!assignment.maid().equals(worker.getUUID()) || !(worker instanceof EntityMaid maid)) continue;
                                workers.put(scene.maids().get(i).id(), new WorkerState(assignment.item(), assignment.goal(), worker.position(),
                                        AgentGoalService.teamWorkerProgress(server, worker.getUUID(), assignment.goal()),
                                        AgentGoalService.teamTaskFacts(player, maid, scene.maids().get(i).id().toString(),
                                                groupId, assignment.goal()).orElse(null)));
                            }
                        }
                    }
                    if (!woodSources.isEmpty() && server.getTickCount() - woodObservationTick >= 20) {
                        woodObservationTick = server.getTickCount();
                        var source = woodSources.getLast();
                        var level = player.serverLevel();
                        var assignment = order == null ? null : order.assignments().stream()
                                .filter(row -> source.goal().equals(row.goal())).findFirst().orElse(null);
                        if (assignment != null && source.dimension().equals(level.dimension().location().toString())
                                && level.getEntity(assignment.maid()) instanceof EntityMaid maid && maid.isAlive()) {
                            lastWoodObservation = new WoodObservation().sample(level, maid, source.root(), source.item());
                        } else {
                            lastWoodObservation = Map.of("root", source.root(), "result", "assigned_worker_unavailable");
                        }
                    }
                    int secondLogsRemoved = 0;
                    if (loopbackOnly && woodSources.size() == 2) {
                        var source = woodSources.get(1);
                        var level = player.serverLevel();
                        if (source.dimension().equals(level.dimension().location().toString())) {
                            for (int y = 0; y < 3; y++) {
                                if (!level.getBlockState(source.root().above(y)).is(Blocks.SPRUCE_LOG)) secondLogsRemoved++;
                            }
                        }
                    }
                    return new WorkState(server.getTickCount(), System.nanoTime(), Thread.currentThread().getName(), order,
                            GroupTeamDelegation.ownerMilestone(player, groupId).orElse(null),
                            policy.usedToday(SocialPolicyStore.Stage.GROUP_PLAYER, now),
                            policy.usedToday(SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY, now),
                            workers, secondLogsRemoved);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
            return null;
        }
        if (!workSample.isDone()) return null;
        var sample = workSample.join();
        workSample = null;
        latestWork = sample;
        return sample;
    }

    private static int secondStock(WorkerState worker) {
        return worker == null ? 0 : secondStock(worker.item(), worker.facts());
    }

    private static int secondStock(String item, JsonObject facts) {
        int confirmed = acquired(item, facts);
        if (confirmed <= 0) return 0;
        for (var requirement : facts.getAsJsonArray("requirements")) {
            var counts = requirement.getAsJsonObject();
            if (item.equals(counts.get("item").getAsString()) && counts.has("currently_in_stock"))
                return Math.min(confirmed, counts.get("currently_in_stock").getAsInt());
        }
        return 0;
    }

    private static int acquired(WorkerState worker) {
        return worker == null ? 0 : acquired(worker.item(), worker.facts());
    }

    private static int acquired(String item, JsonObject facts) {
        if (facts == null || !facts.get("counts_verified").getAsBoolean()) return 0;
        for (var requirement : facts.getAsJsonArray("requirements")) {
            var counts = requirement.getAsJsonObject();
            if (item.equals(counts.get("item").getAsString()) && counts.has("currently_in_stock")) {
                return Math.max(0, counts.get("confirmed_for_goal").getAsInt()
                        - counts.get("verified_delivery").getAsInt());
            }
        }
        return 0;
    }

    private void setPrivate(GroupPrivateSharing.Audience audience) {
        expectedSharing = audience;
        serverChange = SpaceClient.groupSharing(new C2SSpacePacket.SetGroupSharing(groupId,
                scene.maids().getFirst().id(), audience, null));
    }

    private boolean sharingChanged() {
        if (serverChange == null) return true;
        if (!serverChange.isDone()) return false;
        require(serverChange.join() instanceof S2CSpacePacket.GroupSharing response && response.options().rows().stream()
                        .anyMatch(option -> groupId.equals(option.group()) && scene.maids().getFirst().id().equals(option.maid())
                                && option.audience() == expectedSharing),
                "The privacy settings endpoint did not confirm the requested group and maid grant");
        serverChange = null;
        return true;
    }

    private void signalPrivatePeers() {
        if (!loopbackOnly) return;
        var floor = hostMedia.floorState();
        if (floor != null && callId.equals(floor.call())) signalMilestonePeers(floor);
    }

    private boolean privateUnarmed() {
        return loopbackOnly ? privatePaidHold == null : speechGate == null;
    }

    private boolean privateInputReady() {
        if (!loopbackOnly) return speechGate.arrived().isDone();
        if (!privatePaidHold.arrived().isDone()) return false;
        if (privateInput != null) return true;
        require(!privateReleased(), "The TTS hold expired before the original private input was visible");
        privateInput = GroupVideoClient.visibleLines(groupId).stream()
                .filter(line -> privateFloor.call().equals(line.call()) && privateFloor.join().equals(line.join())
                        && line.sequence() > privateInputLowerBound && privateQuestion().equals(line.text()))
                .findFirst().orElse(null);
        return privateInput != null;
    }

    private boolean privateReleased() {
        return loopbackOnly ? privatePaidHold.released().isDone() : speechGate.released().isDone();
    }

    private Map<UUID, UUID> privateJoins(FloorState host) {
        var scope = new LinkedHashMap<UUID, UUID>();
        scope.put(group.members().getFirst().actor().id(), host.join());
        for (int i = 0; i < peerMedia.size(); i++) {
            var floor = peerMedia.get(i).floorState();
            if (peerStatus(i, Status.JOINED) && floor != null && host.call().equals(floor.call())
                    && host.generation() == floor.generation()) {
                scope.put(scene.players().get(i), floor.join());
            }
        }
        return Map.copyOf(scope);
    }

    private void askPrivate() throws IOException {
        if (loopbackOnly) {
            var floor = hostMedia.floorState();
            if (floor == null || !callId.equals(floor.call())) return;
            var scope = privateJoins(floor);
            if (scope.size() != 3) return;
            if (ledgerSample == null) {
                sampleCancelLedger(Minecraft.getInstance().getSingleplayerServer());
                return;
            }
            if (!ledgerSample.isDone()) return;
            if (privateSponsored() && !awaitPrivateReadiness(floor, scope)) return;
            privateLedgerStart = ledgerSample.join();
            ledgerSample = null;
            privateFloor = floor;
            privateBefore = scope;
            privateProviderStart = paidFour.requestCount();
            privateDirectStart = tts.synthesisRequests();
            privateSpeechStart = speechPacketCounts();
            privatePlayedStart = privatePlayedCount();
            paidFour.expectPrivate(this::paidPrivateReply);
            privatePaidHold = paidFour.holdSynthesis(phase.name());
            long previousInputSequence = privateInput == null ? 0 : privateInput.sequence();
            privateInput = null;
            privateInputLowerBound = GroupVideoClient.visibleLines(groupId).stream()
                    .filter(line -> floor.call().equals(line.call()) && floor.join().equals(line.join()))
                    .mapToLong(VisibleLine::sequence).max().orElse(0);
            privateInputLowerBound = Math.max(privateInputLowerBound, previousInputSequence);
            sendFourTranscript(floor, privateQuestion());
        } else {
            speechGate = tts.holdSynthesis(privateMarker);
            PacketDistributor.sendToServer(new Transcript(callId, PRIVATE_QUESTION));
        }
        quarantineTicks = 0;
        releasedByDriver = false;
    }

    private long privatePlayedCount() {
        return hostMedia.floorEvents().stream().filter(event -> event.payload() instanceof FloorInput input
                && input.action() == FloorAction.PLAYED && callId.equals(input.call())).count();
    }

    private boolean releasePrivateSpeech() {
        require(!privateReleased(), "The TTS hold expired before the driver released it");
        if (loopbackOnly) {
            var floor = hostMedia.floorState();
            if (floor == null || !callId.equals(floor.call())) return false;
            var scope = privateJoins(floor);
            if (scope.size() != (phase == Phase.PRIVATE_NEW_LISTENER ? 4 : 3)) return false;
            if (phase == Phase.PRIVATE_REJOIN && java.util.Objects.equals(
                    scope.get(scene.players().get(1)), privateBefore.get(scene.players().get(1)))) return false;
            if (phase == Phase.PRIVATE_NEW_LISTENER && !scope.containsKey(scene.players().get(2))) return false;
            var expected = new LinkedHashMap<>(privateBefore);
            if (phase == Phase.PRIVATE_REJOIN) expected.put(scene.players().get(1), scope.get(scene.players().get(1)));
            if (phase == Phase.PRIVATE_NEW_LISTENER) expected.put(scene.players().get(2), scope.get(scene.players().get(2)));
            if (!scope.equals(expected)) return false;
            privateAfter = scope;
            privateReleasedAt = System.nanoTime();
            privatePaidHold.release();
        } else {
            speechGate.release();
        }
        releasedByDriver = true;
        return true;
    }

    private boolean synthesisReady() {
        return System.nanoTime() - tts.lastSynthesisNanos()
                >= TimeUnit.MILLISECONDS.toNanos(VoiceMessageService.SYNTHESIS_COOLDOWN_MILLIS + 1000);
    }

    private boolean quarantined() {
        String hash = NightGroupVideoMediaProbe.hash(loopbackOnly ? privatePaidHold.audio() : speechGate.audio());
        require(!hostMedia.receivedSpeech(hash) && peerMedia.stream().noneMatch(media -> media.receivedSpeech(hash))
                        && (disconnectedMedia == null || !disconnectedMedia.receivedSpeech(hash)),
                "The held private audio was sent after the audience or grant changed");
        require(peerMedia.stream().flatMap(media -> media.groupMessages().stream())
                        .noneMatch(message -> message.text().contains(privateMarker)),
                "A group listener received a broadcast containing the private marker");
        if (!loopbackOnly) return speechGate.downloaded().isDone() && ++quarantineTicks >= 40;
        var currentSpeech = new ArrayList<>(speechPacketCounts());
        if (disconnectedMedia != null && phase == Phase.PRIVATE_REJOIN) {
            currentSpeech.set(2, currentSpeech.get(2) + disconnectedMedia.speechPackets());
        }
        require(currentSpeech.equals(privateSpeechStart)
                        && GroupVideoClient.visibleLines(groupId).stream().noneMatch(line -> line.text().contains(privateMarker))
                        && privatePlayedCount() == privatePlayedStart
                        && tts.synthesisRequests() == privateDirectStart
                        && milestonePeerLines.stream().flatMap(List::stream).noneMatch(line -> line.text().contains(privateMarker)),
                "Restricted reply reached a speech or ordinary transcript boundary");
        if (!privatePaidHold.downloaded().isDone()) return false;
        boolean audienceChanged = !privateAfter.equals(privateBefore);
        var hostFloor = GroupVideoClient.floorState();
        require(callId.equals(GroupVideoClient.callId()) && hostFloor != null
                        && privateFloor.call().equals(hostFloor.call()) && privateFloor.join().equals(hostFloor.join())
                        && (audienceChanged || privateFloor.generation() == hostFloor.generation()),
                "The original host view is unavailable after the private audience change");
        boolean inputClearedFromHostView = !GroupVideoClient.visibleLines(groupId).contains(privateInput);
        if (audienceChanged && !inputClearedFromHostView) {
            require(quarantineTicks == 0, "The original private input reappeared after the timeline reset");
            return false;
        }
        if (++quarantineTicks < 40) return false;
        if (ledgerSample == null) {
            sampleCancelLedger(Minecraft.getInstance().getSingleplayerServer());
            return false;
        }
        if (!ledgerSample.isDone()) return false;
        var rows = ledgerSample.join();
        ledgerSample = null;
        var added = rows.stream().filter(row -> !privateLedgerStart.contains(row)).toList();
        if (added.stream().anyMatch(row -> row.settledAt() == null)) return false;
        var wire = paidFour.receipts().stream().filter(row -> row.phase().equals(phase.name())).toList();
        boolean sponsor = privateSponsored();
        int count = sponsor ? 3 : 2;
        var stages = sponsor ? Set.of(Stage.JUDGMENT, Stage.REPLY, Stage.SYNTHESIS)
                : Set.of(Stage.REPLY, Stage.SYNTHESIS);
        require(rows.containsAll(privateLedgerStart) && added.size() == count
                        && added.stream().map(GroupPaymentService.Entry::stage).collect(java.util.stream.Collectors.toSet())
                                .equals(stages)
                        && added.stream().map(GroupPaymentService.Entry::requestId).distinct().count() == 1
                        && added.stream().map(GroupPaymentService.Entry::operationId).distinct().count() == count
                        && wire.size() == count + 1 && paidFour.requestCount() == privateProviderStart + count + 1
                        && wire.stream().allMatch(row -> row.status() == 200 && "host".equals(row.account())),
                "Unexpected private stage count or provider requests");
        var synthesis = wire.get(count - 1);
        var download = wire.getLast();
        require(synthesis.boundary().equals("tts") && synthesis.nanos() < privateReleasedAt
                        && download.boundary().equals("audio") && download.nanos() >= privateReleasedAt
                        && hash.equals(synthesis.audioHash()) && hash.equals(download.audioHash()),
                "Unexpected private provider chronology");
        var input = privateInput;
        long sequence = input.sequence();
        if (sponsor) {
            var decision = com.google.gson.JsonParser.parseString(wire.getFirst().words()).getAsJsonObject();
            require(decision.get("quote").getAsLong() == sequence, "Private judgment selected another line");
        }
        UUID actor = scene.maids().getFirst().id();
        UUID owner = group.members().getFirst().actor().id();
        var trigger = sponsor ? Trigger.CONTEXT : Trigger.EXPLICIT;
        var payer = sponsor ? PayerType.SPONSOR : PayerType.PERSONAL;
        var reply = added.stream().filter(row -> row.stage() == Stage.REPLY).findFirst().orElseThrow();
        long unitsBefore = privateLedgerStart.stream().filter(row -> reply.utcDay().equals(row.utcDay()))
                .mapToLong(GroupPaymentService.Entry::units).sum();
        long unitsAfter = rows.stream().filter(row -> reply.utcDay().equals(row.utcDay()))
                .mapToLong(GroupPaymentService.Entry::units).sum();
        require(added.stream().allMatch(row -> callId.equals(row.call()) && row.event().source() == Source.VIDEO_TRANSCRIPT
                        && row.event().sequence() == sequence && row.trigger() == trigger
                        && owner.equals(row.requester()) && owner.equals(row.payer()) && row.payerType() == payer
                        && row.authorizationVersion() == (sponsor ? resumedWorkSponsor.version() : 0)
                        && row.llmVersion() == reply.llmVersion() && row.ttsVersion() == reply.ttsVersion()
                        && row.llmVersion() > 0 && row.ttsVersion() > 0 && reply.utcDay().equals(row.utcDay())
                        && row.dailyLimit() == (sponsor ? FOUR_SPONSOR_LIMIT : 0) && row.units() == (sponsor ? 1 : 0)
                        && row.status() == GroupPaymentService.Status.SUCCEEDED && row.submittedAt() != null
                        && row.usage() != null && (row.stage() == Stage.JUDGMENT || actor.equals(row.maid())))
                        && unitsAfter - unitsBefore == (sponsor ? 3 : 0) && unitsAfter <= FOUR_SPONSOR_LIMIT,
                "Private operation used a different paid request, authorization, account or actor");
        if (!sponsor || privateDeniedTicks == 0) {
            privateProof = Map.of("before", privateBefore, "after", privateAfter, "floor", privateFloor,
                    "releasedAt", privateReleasedAt, "wire", wire, "ledger", added, "input", input,
                    "actor", actor, "inputClearedFromHostView", inputClearedFromHostView, "sponsorUnits", Map.of("before", unitsBefore, "after", unitsAfter));
        }
        return true;
    }

    private Map<String, Object> privateProof;

    private Map<String, Object> quarantineEvidence() {
        if (loopbackOnly) return Map.of("proof", privateProof, "downloadedSha256",
                NightGroupVideoMediaProbe.hash(privatePaidHold.audio()), "privateMarker", privateMarker,
                "observedClientTicksAfterDownload", quarantineTicks, "receivedByAnyConnection", false);
        return Map.of("downloadedSha256", NightGroupVideoMediaProbe.hash(speechGate.audio()),
                "tts", "local tagged test tone", "privateMarker", privateMarker,
                "observedClientTicksAfterDownload", quarantineTicks, "receivedByAnyConnection", false);
    }

    private boolean voiceRoutes(boolean three) {
        UUID host = group.members().getFirst().actor().id();
        UUID first = scene.players().getFirst(), late = scene.players().get(1);
        var toHost = three ? Map.of(first, 650, late, 900) : Map.of(first, 650);
        var toFirst = three ? Map.of(host, 400, late, 900) : Map.of(host, 400);
        if (!currentPcmRoster(three ? 10 : 2)) return false;
        var window = observePcm(three ? "TEN" : "TWO");
        if (activePcm != window) return window.successful;
        var toLate = Map.of(host, 400, first, 650);
        boolean match = window.sent.containsKey(1150) && !window.received.containsKey(1150)
                && freshRoutes(window, hostMedia, toHost) && freshRoutes(window, peerMedia.getFirst(), toFirst)
                && (!three || freshRoutes(window, peerMedia.get(1), toLate));
        if (match) {
            closePcm("witness", three ? Map.of(400, 2, 650, 2, 900, 2) : Map.of(400, 1, 650, 1));
            evidence.put("pcmHz", Map.of("host", toHost, "first", toFirst, "late", peerMedia.get(1).tones()));
        } else {
            samplePcm(window, true, three);
        }
        return match;
    }

    private static boolean freshRoutes(PcmWindow window, NightGroupVideoMediaProbe receiver,
                                       Map<UUID, Integer> expected) {
        return receiver.tones().equals(expected) && expected.entrySet().stream()
                .allMatch(row -> window.matches(receiver.latestTone(row.getKey()), row.getValue()));
    }

    private void acknowledgeSimulatedSpeech(int index) {
        var probe = peerMedia.get(index);
        var events = probe.speechEvents();
        int offset = peerSpeechOffsets.getOrDefault(probe, 0);
        if (offset == events.size()) return;
        var peer = peers.get(index);
        var player = peer.joinedPlayer();
        require(player != null, "Speech received without a negotiated peer");
        boolean modern = NetworkRegistry.hasChannel(player.connection, TrackedSpeech.TYPE.id())
                && NetworkRegistry.hasChannel(player.connection, FloorState.TYPE.id())
                && NetworkRegistry.hasChannel(player.connection, FloorInput.TYPE.id());
        var state = probe.floorState();
        for (var event : events.subList(offset, events.size())) {
            require(modern ? "TrackedSpeech".equals(event.protocol())
                            : "Speech".equals(event.protocol()) && NetworkRegistry.hasChannel(player.connection, Speech.TYPE.id()),
                    "Simulated peer speech disagreed with negotiated capabilities");
            if (event.audioHash() == null) continue;
            simulatedProtocols.add(Map.of("player", player.getUUID(), "negotiatedTrackedSpeech", modern,
                    "received", event.protocol(), "turn", event.turn(), "call", event.call()));
            if (modern && state != null && event.call().equals(state.call()) && event.join().equals(state.join())
                    && state.generation() == event.generation() && event.turn() > state.cutoff()) {
                var receipt = new FloorInput(event.call(), event.join(), event.generation(), FloorAction.FAILED, event.turn());
                peer.sendPayload(receipt);
                simulatedTerminals.add(Map.of("player", player.getUUID(), "submission", receipt,
                        "source", "simulated peer without playback device", "nanos", System.nanoTime()));
            }
        }
        peerSpeechOffsets.put(probe, events.size());
    }

    private void exerciseResume(Minecraft mc) throws IOException, ReflectiveOperationException {
        if (PhoneOverlay.hasActiveAnimation()) return;
        require(PhoneOverlay.isFloatingScreen(), "Resume requires a visible floating phone");
        var state = GroupVideoClient.state(groupId);
        require(state != null && groupId.equals(state.group()) && callId.equals(state.call())
                && callId.equals(GroupVideoClient.callId()), "Resume changed the active group or call");
        List<?> stack = List.copyOf((List<?>) field(PhoneOverlay.class, "pageStack").get(null));
        long elapsed = GroupVideoClient.elapsedMillis();
        var bounds = drawnResumeBounds();
        boolean banner = bounds != null;
        long joinedAt = field(GroupVideoClient.class, "joinedAt").getLong(null);
        if (resumeStep == 0) {
            require(stack.size() >= 3 && stack.getLast() == callPage
                    && stack.get(stack.size() - 2) == chatPage, "Missing group chat return stack");
            initialCallStack = stack;
            elapsedBeforeResume = elapsed;
            joinedAtBeforeResume = joinedAt;
            requestsBeforeResume = openOrJoinRequests.get();
            require(requestsBeforeResume == 1, "Expected one initial host OPEN as wire probe control");
            evidence.put("resume", resumeSamples);
        }
        require(joinedAt == joinedAtBeforeResume && elapsed >= elapsedBeforeResume, "Resume reset the call timer");
        require(openOrJoinRequests.get() == requestsBeforeResume, "Resume sent another OPEN or JOIN");
        List<?> chatStack = initialCallStack.subList(0, initialCallStack.size() - 1);
        List<?> outsideStack = chatStack.subList(0, chatStack.size() - 1);
        List<?> expected = switch (resumeStep) {
            case 1, 3, 7 -> chatStack;
            case 4, 6 -> outsideStack;
            case 5, 8 -> {
                var resumed = new ArrayList<Object>(resumeStep == 5 ? outsideStack : chatStack);
                resumed.add(callPage);
                yield resumed;
            }
            default -> initialCallStack;
        };
        require(stack.equals(expected), "Unexpected phone page stack at resume step " + resumeStep);
        if ((resumeStep == 1 || resumeStep == 3 || resumeStep == 4) && !banner) return;
        if (resumeStep == 8 && elapsed < elapsedBeforeResume + 1000) return;

        String file = "resume-" + resumeStep + ".png";
        Files.createDirectories(output());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(output().resolve(file));
            resumeSamples.add(Map.ofEntries(Map.entry("screenshot", file), Map.entry("group", groupId),
                    Map.entry("call", callId), Map.entry("elapsedMillis", elapsed), Map.entry("joinedAtNanos", joinedAt),
                    Map.entry("stack", stack.stream().map(page -> page.getClass().getSimpleName()).toList()),
                    Map.entry("openOrJoinRequests", openOrJoinRequests.get()), Map.entry("banner", banner),
                    Map.entry("width", image.getWidth()), Map.entry("height", image.getHeight()),
                    Map.entry("guiScale", mc.getWindow().getGuiScale()), Map.entry("fov", mc.options.fov().get()),
                    Map.entry("cameraPitch", mc.player.getXRot())));
        }

        double centerX = PhoneOverlay.getPhoneWidth() / 2.0;
        switch (resumeStep) {
            case 0 -> {
                int margin = (int) method(VideoCallPage.class, "px", int.class).invoke(callPage, 8);
                int size = (int) method(VideoCallPage.class, "px", int.class).invoke(callPage, 26);
                double center = margin + Math.max(1, Math.min(size, PhoneOverlay.getPhoneWidth() / 5)) / 2.0;
                clickPhone(center, center, GLFW_MOUSE_BUTTON_LEFT);
            }
            case 1, 4 -> clickDrawnResume(bounds);
            case 2, 3, 5 -> clickPhone(centerX, phoneHeight() / 2.0, GLFW_MOUSE_BUTTON_RIGHT);
            case 6 -> PhoneOverlay.pushPage(chatPage);
            case 7 -> {
                int tool = field(ChatPage.class, "EXTRA_TOOL_VIDEO_CALL").getInt(null);
                method(GroupChatPage.class, "openGroupTool", int.class).invoke(chatPage, tool);
                if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page) || !page.matchesGroup(groupId)) {
                    throw new IllegalStateException("Active group tool did not open its video page");
                }
                callPage = page;
            }
            case 8 -> pass("group-video-resume", java.util.stream.Stream.concat(
                    java.util.stream.Stream.of("group-video.json"),
                    resumeSamples.stream().map(sample -> sample.get("screenshot").toString()))
                    .toArray(String[]::new));
        }
        resumeStep++;
    }

    private static void clickPhone(double x, double y, int button) {
        require(PhoneOverlay.handlePhoneLocalMouse(x, y, button, GLFW_PRESS), "Phone did not consume mouse press");
        PhoneOverlay.handlePhoneLocalMouse(x, y, button, GLFW_RELEASE);
    }

    private static final long PCM_CADENCE = TimeUnit.MILLISECONDS.toNanos(250);
    private static final int PCM_LIMIT = 8;
    private final Map<String, PcmWindow> pcmWindows = new LinkedHashMap<>();
    private PcmWindow activePcm;
    private int writtenPcmSummaries;
    private final List<Map<String, Object>> pcmSummaries = new ArrayList<>();

    private static final class PcmWindow {
        final String stage;
        final UUID call;
        final long started = System.nanoTime();
        final Set<Long> sequences = new java.util.HashSet<>();
        final Map<Integer, Integer> sent = new LinkedHashMap<>();
        final Map<Integer, Integer> received = new LinkedHashMap<>();
        final Set<UUID> receivedCalls = new java.util.HashSet<>();
        final Map<NightGroupVideoMediaProbe, Set<NightGroupVideoMediaProbe.ToneEvent>> observations =
                new LinkedHashMap<>();
        long next;
        boolean successful;

        PcmWindow(String stage, UUID call) {
            this.stage = stage;
            this.call = call;
        }

        boolean matches(NightGroupVideoMediaProbe.ToneEvent event, int hz) {
            return event != null && call.equals(event.call()) && event.nanos() > started
                    && event.nanos() - started < PCM_CADENCE * PCM_LIMIT
                    && event.hz() == hz && sequences.contains(event.sequence());
        }
    }

    private boolean currentPcmRoster(int count) {
        var state = GroupVideoClient.state(groupId);
        return state != null && callId.equals(state.call()) && state.status() == Status.JOINED
                && state.members().size() == count && peerStatus(0, Status.JOINED);
    }

    private PcmWindow observePcm(String stage) {
        if (!pcmWindows.containsKey(stage)) {
            activePcm = new PcmWindow(stage, callId);
            pcmWindows.put(stage, activePcm);
        }
        var window = pcmWindows.get(stage);
        if (activePcm != window) return window;
        var receivers = new ArrayList<>(peerMedia);
        receivers.add(hostMedia);
        var senders = new ArrayList<>(scene.players().subList(0, 3));
        senders.add(group.members().getFirst().actor().id());
        for (var receiver : receivers) {
            var observed = window.observations.computeIfAbsent(receiver, ignored -> new java.util.HashSet<>());
            for (UUID sender : senders) {
                var event = receiver.latestTone(sender);
                if (event != null && window.matches(event, event.hz()) && observed.add(event)) {
                    window.received.merge(event.hz(), 1, Integer::sum);
                    window.receivedCalls.add(event.call());
                }
            }
        }
        return window;
    }

    private void closePcm(String reason, Map<Integer, Integer> successfulRoutes) {
        if (activePcm == null) return;
        var window = activePcm;
        window.successful = !successfulRoutes.isEmpty();
        activePcm = null;
        pcmSummaries.add(Map.of("stage", window.stage, "call", window.call, "startedNanos", window.started,
                "endedNanos", System.nanoTime(), "endReason", reason, "sent", window.sent,
                "observedReceived", window.received, "successfulRoutes", successfulRoutes,
                "receivedCallIds", window.receivedCalls));
    }

    private void samplePcm(PcmWindow window, boolean routes, boolean three) {
        long now = System.nanoTime();
        if (now - window.started >= PCM_CADENCE * PCM_LIMIT) {
            closePcm("time_limit", Map.of());
            return;
        }
        if (now < window.next || window.sequences.size() >= PCM_LIMIT) return;
        window.next = now + PCM_CADENCE;
        long sample = 1_000_000L + ++sequence;
        window.sequences.add(sample);
        PacketDistributor.sendToServer(tonePacket(sample, 400));
        window.sent.merge(400, 1, Integer::sum);
        if (routes) {
            peers.getFirst().sendPayload(tonePacket(sample, 650));
            window.sent.merge(650, 1, Integer::sum);
            if (three) {
                peers.get(1).sendPayload(tonePacket(sample, 900));
                window.sent.merge(900, 1, Integer::sum);
            }
            peers.get(2).sendPayload(tonePacket(sample, 1150));
            window.sent.merge(1150, 1, Integer::sum);
        }
    }

    private NightGroupVideoMediaProbe.ToneEvent floorTone(String stage, UUID owner, long after, long prior) {
        if (!currentPcmRoster(4)) return null;
        var window = observePcm(stage);
        if (activePcm != window) return null;
        var pcm = peerMedia.getFirst().latestTone(owner);
        if (window.matches(pcm, 400) && pcm.nanos() > after && pcm.sequence() > prior) {
            closePcm("witness", Map.of(400, 1));
            return pcm;
        }
        samplePcm(window, false, false);
        return null;
    }

    private C2SPlayerCallMediaPacket tonePacket(long sequence, int frequency) {
        return new C2SPlayerCallMediaPacket(new PlayerCallMediaFrame(callId, callId, PlayerCallMediaFrame.Kind.AUDIO,
                sequence, 0, 1, NightGroupVideoMediaProbe.tone(frequency)));
    }

    private void sendCamera(Minecraft mc, DeltaTracker delta) throws IOException, ReflectiveOperationException {
        long now = System.nanoTime();
        if (phase == Phase.END || now < nextCamera || mc.level == null || !peerStatus(0, Status.JOINED)) return;
        nextCamera = now + TimeUnit.MILLISECONDS.toNanos(500);
        boolean secondCamera = !awaitingPeerReconnect(1) && peerStatus(1, Status.JOINED);
        int index = cameraIndex++ % (secondCamera ? 2 : 1);
        var peer = peers.get(index);
        peer.requireConnected();
        Player player = mc.level.getPlayerByUUID(scene.players().get(index));
        if (player == null || player.isRemoved()) return;
        if (peerTarget == null) {
            peerTarget = new TextureTarget(320, 480, true, Minecraft.ON_OSX);
            renderVideo = method(SelfieCameraTarget.class, "renderVideoFrame", TextureTarget.class, Entity.class,
                    DeltaTracker.class, String.class, boolean.class, String.class);
        }
        require(Boolean.TRUE.equals(renderVideo.invoke(null, peerTarget, player, delta, null, false, null)),
                "Could not render the registered player's camera");
        var rgb = new BufferedImage(320, 480, BufferedImage.TYPE_INT_RGB);
        try (var image = Screenshot.takeScreenshot(peerTarget)) {
            for (int y = 0; y < rgb.getHeight(); y++) {
                for (int x = 0; x < rgb.getWidth(); x++) {
                    int abgr = image.getPixelRGBA(x, y);
                    rgb.setRGB(x, y, ((abgr & 255) << 16) | (abgr & 0xFF00) | ((abgr >> 16) & 255));
                }
            }
        }
        byte[] jpeg = PlayerCallVideoCodec.encode(rgb);
        rgb.flush();
        outgoingVideo.get(index).add(NightGroupVideoMediaProbe.hash(jpeg));
        int limit = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES;
        int count = (jpeg.length + limit - 1) / limit;
        long frameSequence = ++sequence;
        for (int i = 0; i < count; i++) {
            byte[] bytes = Arrays.copyOfRange(jpeg, i * limit, Math.min((i + 1) * limit, jpeg.length));
            peer.sendPayload(new C2SPlayerCallMediaPacket(new PlayerCallMediaFrame(callId, callId,
                    PlayerCallMediaFrame.Kind.VIDEO, frameSequence, i, count, bytes)));
        }
    }

    private void schedule(String id, int members, int page, Phase next) throws ReflectiveOperationException {
        if (shot != null) return;
        if (remoteTextures == null) {
            remoteTextures = field(PlayerCallRemoteVideoTexture.class, "GROUP");
            remoteLocation = field(PlayerCallRemoteVideoTexture.class, "location");
            localPreview = field(PlayerCallVideoCapture.class, "previewCall");
        }
        stableFrames = 0;
        shot = new Shot(id, members, page, next);
    }

    private void capture(Minecraft mc) throws IOException, IllegalAccessException {
        if (PhoneOverlay.getCurrentPage() != callPage || PhoneOverlay.hasActiveAnimation()) return;
        require(PhoneOverlay.isFloatingScreen(), "The fixture requires a visible floating phone");
        var state = GroupVideoClient.state(groupId);
        if (memberCount() != shot.participants() || callPage.groupPage() != shot.page()) return;
        var visible = GroupVideoClient.visibleMembers();
        if (!visible.equals(GroupVideoLayout.page(state.members(), shot.page()))) return;
        var installed = Map.class.cast(remoteTextures.get(null));
        var remote = visible.stream().map(Member::actor)
                .filter(actor -> !actor.id().equals(mc.player.getUUID())).toList();
        var hashes = hostMedia.videoHashes();
        var tiles = new LinkedHashMap<String, String>();
        if (installed.size() != remote.size()) return;
        for (Actor actor : remote) {
            var feed = installed.get(actor);
            if (feed == null || remoteLocation.get(feed) == null || hashes.get(actor) == null) return;
            if (actor.equals(Actor.player(scene.players().getFirst())) || actor.equals(Actor.player(scene.players().get(1)))) {
                int index = scene.players().indexOf(actor.id());
                require(outgoingVideo.get(index).contains(hashes.get(actor)), "JPEG routed under wrong player: " + actor);
            }
            tiles.put(actor.id().toString(), hashes.get(actor));
        }
        if (new HashSet<>(tiles.values()).size() != tiles.size()) return;
        boolean hostVisible = visible.stream().anyMatch(member -> member.actor().id().equals(mc.player.getUUID()));
        if (hostVisible && !callId.equals(localPreview.get(null))) return;
        if (!peerFeedsReady()) return;
        if (++stableFrames < 5) return;
        String file = shot.id() + ".png";
        Files.createDirectories(output());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            double scale = mc.getWindow().getGuiScale();
            require(image.getWidth() >= 1600 && image.getHeight() >= 1000
                    && PhoneOverlay.getPhoneWidth() * scale >= 320, "Screenshot is too small for the video grid");
            image.writeToFile(output().resolve(file));
            evidence.put(shot.id(), Map.of("members", state.members(), "visible", visible, "page", shot.page() + 1,
                    "decodedJpegSha256", tiles, "width", image.getWidth(), "height", image.getHeight(),
                    "guiScale", scale, "phoneWidthGui", PhoneOverlay.getPhoneWidth(),
                    "cameraPitch", mc.player.getXRot(), "fov", mc.options.fov().get()));
        }
        pass(shot.id(), file, "group-video.json");
        if (shot.page() == 1) offPagePacketsAtSecondShot = offPagePacketsAtHost();
        Phase next = shot.next();
        shot = null;
        enter(next);
    }

    private boolean peerFeedsReady() {
        var first = peerMedia.getFirst().videoHashes();
        Actor host = group.members().getFirst().actor();
        if (!first.containsKey(host)) return false;
        if (joinedMaids > 0 && !first.keySet().containsAll(scene.maids().subList(0, joinedMaids))) return false;
        if (memberCount() < 10) return true;
        var late = peerMedia.get(1).videoHashes();
        Actor firstPlayer = Actor.player(scene.players().getFirst());
        return late.containsKey(host) && late.keySet().containsAll(scene.maids())
                && outgoingVideo.getFirst().contains(late.get(firstPlayer))
                && !first.containsKey(Actor.player(scene.players().get(1)));
    }

    private int offPagePacketsAtHost() {
        return scene.maids().stream().mapToInt(hostMedia::videoPacketsFrom).sum()
                + hostMedia.videoPacketsFrom(Actor.player(scene.players().getFirst()));
    }

    private void measureFourPartyFps(Minecraft mc) throws IOException, ReflectiveOperationException {
        if (PhoneOverlay.getCurrentPage() != callPage || PhoneOverlay.hasActiveAnimation()) return;
        require(GroupVideoClient.cameras().size() == 2, "Four-party scene must capture two owned maid cameras");
        long now = System.nanoTime();
        int target = FPS_FIXTURE_MODES[fpsSamples.size()];
        if (fpsWarmupUntil == 0L) {
            HuhuTalkClientSettings.setGroupVideoCallFps(target);
            fpsWarmupUntil = now + TimeUnit.SECONDS.toNanos(2);
            return;
        }
        if (now < fpsWarmupUntil) return;
        if (remoteTextures == null) {
            remoteTextures = field(PlayerCallRemoteVideoTexture.class, "GROUP");
            installedFrames = field(PlayerCallRemoteVideoTexture.class, "installedFrames");
        }
        var counters = fourPartyCounters(mc);
        if (fpsSampleStarted == 0L) {
            if (counters.values().stream().anyMatch(count -> count == 0)) return;
            fpsSampleStarted = now;
            fpsBaseline = counters;
            return;
        }
        double seconds = (now - fpsSampleStarted) / 1_000_000_000.0;
        if (seconds < 6) return;
        var rates = new LinkedHashMap<String, Double>();
        counters.forEach((name, count) -> rates.put(name, (count - fpsBaseline.get(name)) / seconds));
        fpsSamples.add(Map.of("setting", target == 0 ? "unlimited" : Integer.toString(target),
                "seconds", seconds, "framesPerSecond", rates));
        write("four-party-maid-video-fps.json", Map.of("participants", "local player, loopback player, two maids",
                "remotePlayerFeed", "fixture sends rendered game frames at 2 Hz", "samples", fpsSamples));
        if (fpsSamples.size() < FPS_FIXTURE_MODES.length) {
            fpsSampleStarted = 0L;
            fpsWarmupUntil = 0L;
            return;
        }
        require(rates.get("maid1Displayed") >= 12 && rates.get("maid2Displayed") >= 12,
                "Unlimited video did not sustain 12 displayed FPS per maid: " + rates);
        @SuppressWarnings("unchecked")
        var high = (Map<String, Double>) fpsSamples.get(1).get("framesPerSecond");
        require(high.get("maid1Displayed") >= 12 && high.get("maid2Displayed") >= 12,
                "60 FPS setting did not sustain 12 displayed FPS per maid: " + high);
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(output().resolve("four-party-maid-video-fps.png"));
        }
        pass(FPS_FIXTURE_CHECK, "four-party-maid-video-fps.json", "four-party-maid-video-fps.png");
        GroupVideoClient.action(groupId, Action.HANGUP);
        finish(mc, null);
    }

    private Map<String, Long> fourPartyCounters(Minecraft mc) throws IllegalAccessException {
        var feeds = (Map<?, ?>) remoteTextures.get(null);
        var counters = new LinkedHashMap<String, Long>();
        counters.put("worldRendered", fpsRendered);
        counters.put("localPlayerRelayed", peerMedia.getFirst().videoFramesFrom(Actor.player(mc.player.getUUID())));
        Actor peer = Actor.player(scene.players().getFirst());
        counters.put("loopbackPlayerDisplayed", displayedFrames(feeds, peer));
        for (int i = 0; i < 2; i++) {
            Actor maid = scene.maids().get(i);
            counters.put("maid" + (i + 1) + "Relayed", hostMedia.videoFramesFrom(maid));
            counters.put("maid" + (i + 1) + "Displayed", displayedFrames(feeds, maid));
        }
        return counters;
    }

    private long displayedFrames(Map<?, ?> feeds, Actor actor) throws IllegalAccessException {
        Object feed = feeds.get(actor);
        return feed == null ? 0 : installedFrames.getLong(feed);
    }

    private void end(Minecraft mc) throws IOException {
        if (!hangingUp) {
            GroupVideoClient.action(groupId, Action.HANGUP);
            hangingUp = true;
            return;
        }
        if (GroupVideoClient.callId() != null || !peerStatus(0, Status.ENDED) || !peerStatus(2, Status.ENDED)) return;
        require(peerMedia.get(1).mediaPackets() == latePacketsAfterLeave, "Departed player received media");
        evidence.put("call", callId);
        evidence.put("group", groupId);
        evidence.put("transport", "integrated server Minecraft/NeoForge local play connections");
        evidence.put("peerCameras", "live offscreen rendering of registered player entities in the host client");
        evidence.put("playerEntities", scene.playerEntities());
        evidence.put("maidEntities", scene.maidEntities());
        evidence.put("mediaPacketsReceived", List.of(hostMedia.mediaPackets(), peerMedia.get(0).mediaPackets(),
                peerMedia.get(1).mediaPackets(), peerMedia.get(2).mediaPackets()));
        evidence.put("ended", true);
        write("group-video.json", evidence);
        pass("group-call", "group-video.json");
        finish(mc, null);
    }

    private int memberCount() {
        var state = groupId == null ? null : GroupVideoClient.state(groupId);
        return state != null && state.status() == Status.JOINED ? state.members().size() : 0;
    }

    private boolean peerStatus(int index, Status status) {
        var state = peerMedia.get(index).snapshot();
        return state != null && state.status() == status && callId.equals(state.call());
    }

    private void send(int peer, Action action, int page) {
        peers.get(peer).sendPayload(new Request(action, groupId, action == Action.OPEN ? null : callId, page));
    }

    private static int flipSize() {
        return Math.max(1, Math.min(PhoneText.px(26), PhoneOverlay.getPhoneWidth() / 5));
    }

    private static int phoneHeight() throws ReflectiveOperationException {
        return field(PhoneOverlay.class, "phoneTotalHeight").getInt(null);
    }

    private void clickCall(double x, double y) throws ReflectiveOperationException {
        callPage.clickFullscreen(PhoneOverlay.getPhoneWidth(), phoneHeight(), x, y, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS);
    }

    private static Method method(Class<?> owner, String name, Class<?>... types) throws ReflectiveOperationException {
        var result = owner.getDeclaredMethod(name, types);
        result.setAccessible(true);
        return result;
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        var result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private void enter(Phase next) {
        closePcm("next_stage", Map.of());
        if (loopback != null) {
            loopback.event("enter " + next.name(), phase.name());
            if (tts != null) loopback.ttsSample(phase.name(), tts.synthesisTexts(), tts.audioDownloads());
        }
        phase = next;
        entered = System.nanoTime();
    }

    private void pass(String id, String... files) {
        checks.put(id, Map.of("status", "passed", "evidence", List.of(files)));
    }

    private Map<String, Object> milestoneSupplierFailure(Minecraft mc) {
        if (!loopbackOnly || paidFour == null) return Map.of();
        var rejected = paidFour.receipts().stream()
                .filter(row -> row.phase().startsWith("MILESTONE_")
                        && (row.status() != 200 || !"host".equals(row.account())))
                .limit(8).map(row -> {
                    var safe = new JsonObject();
                    safe.addProperty("boundary", row.boundary());
                    safe.addProperty("account", row.account());
                    safe.addProperty("stage", row.phase());
                    safe.addProperty("nanos", row.nanos());
                    safe.addProperty("status", row.status());
                    if (row.rejection() != null) {
                        for (String key : List.of("reason", "envelopeKeys", "promptKeys", "milestoneKeys")) {
                            if (row.rejection().has(key)) safe.add(key, row.rejection().get(key));
                        }
                    }
                    return safe;
                }).toList();
        if (rejected.isEmpty()) return Map.of();

        var result = new LinkedHashMap<String, Object>();
        result.put("stage", phase.name());
        result.put("group", groupId);
        result.put("expectedCall", callId);
        var active = GroupVideoClient.state(groupId);
        if (active != null) {
            result.put("currentGroup", active.group());
            result.put("currentCall", active.call());
            result.put("callStatus", active.status());
        }
        result.put("supplier", rejected);
        var server = mc.getSingleplayerServer();
        if (server == null || milestoneLedgerBaseline == null) {
            result.put("ledgerSample", "unavailable");
            return result;
        }
        var sample = server.submit(() -> currentGroupLedger(server).stream()
                .filter(row -> !milestoneLedgerBaseline.contains(row))
                .limit(24).map(row -> {
                    var safe = new LinkedHashMap<String, Object>();
                    safe.put("group", row.group());
                    safe.put("call", row.call());
                    safe.put("request", row.requestId());
                    safe.put("operation", row.operationId());
                    safe.put("stage", row.stage());
                    safe.put("trigger", row.trigger());
                    safe.put("event", row.event());
                    safe.put("status", row.status());
                    safe.put("failure", row.failure());
                    safe.put("reservedAt", row.reservedAt());
                    safe.put("submittedAt", row.submittedAt());
                    safe.put("settledAt", row.settledAt());
                    return safe;
                }).toList());
        try {
            result.put("ledger", sample.get(1, TimeUnit.SECONDS));
            result.put("ledgerSample", "captured");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result.put("ledgerSample", "interrupted");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
            result.put("ledgerSample", unavailable.getClass().getSimpleName());
        }
        return result;
    }

    private void finish(Minecraft mc, Throwable failure) {
        if (phase == Phase.REGISTERED) {
            recordInitialPeerTransport(failure);
            if (openingInitialPeer != null) openingInitialPeer.thenAccept(DiamondCoopLocalPlayer::close);
        }
        closePcm("finish", Map.of());
        completed = true;
        var supplierFailure = failure == null ? Map.of() : milestoneSupplierFailure(mc);
        GroupDialoguePaymentClient.cancel(sponsorReceiver);
        if (paidFour != null && !paidClosed) {
            var fixtureServer = mc.getSingleplayerServer();
            if (fixtureServer != null && !floorRestoring) fixtureServer.execute(() -> GroupChatScheduler.stop(fixtureServer));
            paidFour.close();
        }
        if (floorFirst != null) floorFirst.release();
        if (floorSecond != null) floorSecond.release();
        if (failure != null) HuhuTalk.LOGGER.error("Group video fixture stopped in {}", phase, failure);
        if (peerTarget != null) peerTarget.destroyBuffers();
        peers.forEach(DiamondCoopLocalPlayer::close);
        if (tts != null) tts.close();
        if (milestoneModel != null) {
            milestoneModel.stop(0);
            AvailableSites.LLM_SITES.remove(MILESTONE_SITE);
        }
        var server = mc.getSingleplayerServer();
        UUID owner = mc.player == null ? null : mc.player.getUUID();
        if (server != null && (tts != null || loopback != null)) server.execute(() -> {
            if (loopbackOnly) GroupChatScheduler.stop(server);
            if (tts != null) VoiceCallSmokeBackend.restoreLocalTts(server);
            if (!loopbackOnly) VoiceCallSmokeBackend.restoreFakeCredentials();
            var scope = milestoneTextIdle;
            if (failure != null && loopbackOnly && scope != null && scope.isolated() != null
                    && scope.isolated().status() == GroupChatPayloads.Status.OK && scope.restored() == null
                    && !scope.original().equals(scope.isolated())) {
                var player = server.getPlayerList().getPlayer(owner);
                if (player != null) {
                    setMilestoneScheduling(player, false);
                    restoreMilestoneTextIdle(player);
                }
            }
        });
        if (loopback != null) loopback.close();
        try {
            if (failure != null && loopbackOnly && milestoneTextIdle != null) writeMilestoneTextIdle();
            if (!supplierFailure.isEmpty()) write("working-group-milestone-supplier-failure.json", supplierFailure);
            if (loopbackOnly) {
                var isolation = new LinkedHashMap<String, Object>();
                if (loopback != null) {
                    if (tts != null) loopback.ttsSample(phase.name(), tts.synthesisTexts(), tts.audioDownloads());
                    isolation.putAll(loopback.evidence());
                }
                isolation.put("mode", "fixture-only");
                isolation.put("stage", phase.name());
                isolation.put("fourEndpoint", paidFour == null ? "" : paidFour.endpoint().toString());
                isolation.put("fourRequests", paidFour == null ? List.of() : paidFour.receipts());
                isolation.put("directTts", tts == null ? Map.of() : Map.of(
                        "synthesis", tts.synthesisRequests(), "downloads", tts.audioDownloads()));
                write("group-video-loopback-only.json", isolation);
                if (failure == null) pass("group-video-loopback-only", "group-video-loopback-only.json");
                else checks.put("group-video-loopback-only", Map.of("status", "failed",
                        "evidence", List.of("group-video-loopback-only.json")));
            }
            if (failure != null && tts != null) {
                evidence.put("ttsDiagnostics", Map.of("requests", tts.synthesisRequests(), "downloads", tts.audioDownloads(),
                        "matchedFixtureMarker", speechGate != null && speechGate.arrived().isDone(),
                        "downloadedTaggedAudio", speechGate != null && speechGate.downloaded().isDone()));
            }
            if (failure != null && latestWork != null) {
                if (matchedSecondStock != null) milestoneEvidence.put("matchedSecondStock", matchedSecondStock);
                milestoneEvidence.put("lastServerSample", latestWork);
                milestoneEvidence.put("woodSources", woodSources);
                milestoneEvidence.put("lastWoodSearch", lastWoodSearch);
                milestoneEvidence.put("lastWoodObservation", lastWoodObservation);
                milestoneEvidence.put("reportRequests", reportRequests);
                milestoneEvidence.put("reportInputs", reports);
                milestoneEvidence.put("continuationInputs", continuations);
                milestoneEvidence.put("synthesis", Map.of("reportArrived", reportGate != null && reportGate.arrived().isDone(),
                        "reportDownloaded", reportGate != null && reportGate.downloaded().isDone(),
                        "followUpArrived", continuationGate != null && continuationGate.arrived().isDone(),
                        "followUpDownloaded", continuationGate != null && continuationGate.downloaded().isDone(),
                        "hostSpeechHashes", hostMedia.speechHashes(), "texts", tts.synthesisTexts()));
                write("working-group-milestone-diagnostics.json", milestoneEvidence);
            }
            write("group-video-pcm-windows.json", pcmSummaries);
            if (failure != null && !evidence.isEmpty()) write("group-video.json", evidence);
            if (!historyReceipts.isEmpty()) write("group-history-receipts.json", historyReceipts);
            var floorEvidence = new LinkedHashMap<String, Object>();
            floorEvidence.put("actualClient", Map.of("floor", hostMedia.floorEvents(), "speech", hostMedia.speechEvents()));
            floorEvidence.put("simulatedParticipants", peerMedia.stream()
                    .map(probe -> Map.of("floor", probe.floorEvents(), "speech", probe.speechEvents())).toList());
            floorEvidence.put("simulatedTerminals", simulatedTerminals);
            floorEvidence.put("simulatedProtocols", simulatedProtocols);
            floorEvidence.put("idleWindow", Map.of("busyNanos", busyStartedAt, "quietNanos", quietStartedAt,
                    "frequency", 1, "leaseSource", "simulated peer FloorInput",
                    "rollingWindow", "JUnit GroupVideoIdleChatTest; full window and failure consumption unverified in game"));
            floorEvidence.put("paidWire", paidFour == null ? List.of() : paidFour.receipts());
            floorEvidence.put("sponsorReceipts", sponsorEvidence);
            if (firstPaidIdle != null) floorEvidence.put("firstPaidIdleReply", firstPaidIdle);
            floorEvidence.put("firstPlayerTranscriptNanos", questionSentAt);
            floorEvidence.put("paidLedger", fourLedger);
            floorEvidence.put("paidRounds", paidRounds);
            floorEvidence.put("pairCompletedNanos", pairCompletedAt);
            floorEvidence.put("interruptInvalidatedNanos", floorInvalidatedAt);
            floorEvidence.put("interruptSynthesisReleasedNanos", floorReleasedAt);
            if (preInterruptPcm != null) floorEvidence.put("preInterruptPcm", preInterruptPcm);
            floorEvidence.put("freshPlayedGeneration", freshPlayedGeneration);

            floorEvidence.put("models", Map.of("four", "paid loopback", "original", MODEL));
            floorEvidence.put("loopbackTts", tts == null ? List.of() : tts.synthesisTexts());
            floorEvidence.put("postInterruptPcm", floorPcm == null ? List.of() : List.of(floorPcm));
            floorEvidence.put("legacyCompatibility", simulatedProtocols.stream().anyMatch(row -> "Speech".equals(row.get("received")))
                    ? "observed on a negotiated legacy connection" : "unverified: no legacy speech received");
            floorEvidence.put("unverified", List.of("recognition in flight", "interrupt during playback",
                    "physical sound card and real recognition"));
            write("group-video-floor.json", floorEvidence);
            for (String check : FLOOR_CHECKS) checks.putIfAbsent(check,
                    Map.of("status", check.equals("group-video-floor-idle-window") ? "failed" : "unreached",
                            "evidence", List.of("group-video-floor.json")));
            if (!checks.containsKey(CANCEL_CHECK)) {
                cancelEvidence.put("step", cancelStep);
                cancelEvidence.put("failure", failure == null ? "Cancel branch was not reached" : failure.toString());
                write(CANCEL_JSON, cancelEvidence);
                checks.put(CANCEL_CHECK, Map.of("status", phase == Phase.FOUR_CANCEL ? "failed" : "unreached",
                        "evidence", List.of(CANCEL_JSON)));
            }
            write("acceptance.json", Map.of("schema", 1, "profile", PROFILE, "model", MODEL, "completed", failure == null,
                    "phase", phase.name(), "checks", checks, "failure", failure == null ? "" : failure.toString()));
        } catch (IOException writeFailure) {
            HuhuTalk.LOGGER.error("Could not write group video receipt", writeFailure);
        }
    }

    private static Path output() { return Path.of(System.getProperty("huhutalk.acceptanceOutput")); }

    private static void write(String name, Object data) throws IOException {
        Files.createDirectories(output());
        Files.writeString(output().resolve(name), new GsonBuilder().setPrettyPrinting().create().toJson(data));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
