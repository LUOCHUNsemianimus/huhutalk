package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.huhutalk.client.voice.CallAudioPlayer;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.common.voice.VoiceCallState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.BailianVoiceCredentials;
import com.huhutalk.core.voice.QwenTtsClient;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.network.C2SVideoCameraModePacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.VoiceCallPage;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import javax.sound.sampled.Clip;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 实时语音通话隔离验收驱动（仅 -PvoiceCallSmoke）。
 *
 * <p>真实客户端 {@link VoiceCallClient} 拨号、真实 C2S/S2C 包、真实
 * {@code VoiceCallService} 状态机、真实 TLM LLM 回调路径（mock client 只替换模型
 * 内容）、真实 QwenTtsClient HTTP 协议（指向 127.0.0.1 的本地服务，返回既有运行时
 * MP3）、真实音频分块/组装/JavaSound Clip/PLAYED。真实麦克风从不打开：驱动先借满
 * {@link VoiceDeviceSlots} 两个槽位。STT 明确跳过。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class VoiceCallSmokeDriver {
    private static final String PROP_ENABLED = VoiceCallSmokeBackend.PROP_ENABLED;
    private static final String PROP_WORLD = VoiceBubbleSmokeBackend.PROP_WORLD;
    private static final String PROP_OUTPUT = VoiceBubbleSmokeBackend.PROP_OUTPUT;
    private static final String PROP_CALL_OUTPUT = VoiceCallSmokeBackend.PROP_OUTPUT;
    private static final String MAID_NAME = VoiceBubbleSmokeBackend.MAID_NAME;

    private static final int TARGET_ROUNDS = 10;
    private static final int HIDDEN_ROUNDS = 5;
    private static final long INITIAL_TIMEOUT_NANOS = 300_000_000_000L;
    private static final long FINAL_TIMEOUT_NANOS = 330_000_000_000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final boolean PRIVATE_VIDEO_TEXT = Boolean.getBoolean("huhutalk.privateVideoTextReplay");
    private static final String VIDEO_TEXT_FIRST = "主人发来的第一条视频私聊文字";
    private static final String VIDEO_TEXT_SECOND = "主人发来的第二条视频私聊文字";
    private static ChatPage videoTextChat;

    private static final List<Map<String, Object>> ROUNDS = new ArrayList<>();
    private static final Map<String, Object> PATHS = new LinkedHashMap<>();
    private static final List<String> SCREENSHOTS = new ArrayList<>();

    private static volatile boolean finishing;
    private static volatile boolean finished;
    private static long startedNanos = -1L;
    private static long finishStartedNanos = -1L;
    private static int phase;
    private static int ticks;
    private static MinecraftServer server;
    private static VoiceCallPage page;
    private static VoiceDeviceSlots.Lease leaseA;
    private static VoiceDeviceSlots.Lease leaseB;
    private static LocalTtsServer localTtsServer;
    private static QwenTtsClient localTtsClient;
    private static byte[] probeMp3;
    private static String probeHash;
    private static String stableId;
    private static UUID ownerId;
    private static String initialCallId;
    private static String currentCallId;
    private static String currentNonce;
    private static int completedRounds;
    private static int roundIndex;
    private static int turnBefore;
    private static int llmBefore;
    private static long roundStartNanos;
    private static long roundFirstFrame = -1L;
    private static long roundLastFrame = -1L;
    private static long roundElapsedStart;
    private static String roundTranscript = "";
    private static String roundRefHash;
    private static String roundRefMessageId;
    private static int roundRefBytes;
    private static long roundRefDuration;
    private static boolean roundHidden;
    private static boolean roundSawThinking;
    private static boolean roundSawSynth;
    private static long hiddenFirstElapsed = -1L;
    private static long hiddenLastElapsed = -1L;
    private static String hiddenCallId;
    private static boolean hiddenShotRequested;
    private static boolean pageShotRequested;
    private static boolean shotPending;
    private static boolean shotDone;
    private static String shotName = "";
    private static int micNoiseCount;
    private static int lastRecognitionFailures;
    private static String redialOldCallId;
    private static String redialNewCallId;
    private static String disconnectCallId;
    private static String disconnectNonce;
    private static int interruptTurn;
    private static long interruptIssuedNanos;
    private static boolean cleanupRequested;
    private static boolean cleanupServerRequested;

    private VoiceCallSmokeDriver() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!enabled()) {
            return;
        }
        server = event.getServer();
        VoiceBubbleSmokeBackend.onServerTick(event.getServer());
        VoiceCallSmokeBackend.onServerTick(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!enabled()) {
            return;
        }
        try {
            VoiceConversationSmokeBackend.restoreMockLlm(event.getServer());
            VoiceCallSmokeBackend.restoreLocalTts(event.getServer());
            VoiceCallSmokeBackend.restoreFakeCredentials();
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("serverStoppingCleanup", throwable);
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
        long elapsed = System.nanoTime() - startedNanos;
        if (!finishing && elapsed > INITIAL_TIMEOUT_NANOS) {
            beginFinish("hardTimeout300s", false, "elapsed=" + elapsedMs() + "ms");
            return;
        }
        if (finishing && elapsed > FINAL_TIMEOUT_NANOS) {
            finishNow(mc);
            return;
        }
        try {
            tickClient(mc);
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("clientTick", throwable);
            beginFinish("clientTick", false, throwable.getClass().getName()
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
        Path out = outputDir().resolve(shotName + ".png");
        try {
            Files.createDirectories(out.getParent());
            var image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            if (image == null) {
                VoiceCallSmokeBackend.check("screenshot_" + shotName, false,
                        "Screenshot.takeScreenshot returned null");
            } else {
                try {
                    image.writeToFile(out.toFile());
                    SCREENSHOTS.add(out.toAbsolutePath().toString());
                    VoiceCallSmokeBackend.check("screenshot_" + shotName,
                            Files.isRegularFile(out), out.toAbsolutePath().toString());
                } finally {
                    image.close();
                }
            }
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("screenshot:" + shotName, throwable);
            VoiceCallSmokeBackend.check("screenshot_" + shotName, false,
                    throwable.getClass().getName());
        }
        shotDone = true;
    }

    // ------------------------------------------------------------------
    // 主状态机
    // ------------------------------------------------------------------

    private static void tickClient(Minecraft mc) {
        if (finishing) {
            tickCleanup(mc);
            return;
        }
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (VoiceBubbleSmokeBackend.isFatal()) {
            beginFinish("serverPreparation", false, VoiceBubbleSmokeBackend.getFatalDetail());
            return;
        }
        if (!VoiceBubbleSmokeBackend.isReady()) {
            return;
        }
        suppressDeviceNoise();
        switch (phase) {
            case 0 -> initialize(mc);
            case 1 -> waitAdapters(mc);
            case 2 -> waitDialAccepted(mc);
            case 10 -> startMuteTest();
            case 11 -> waitMuted(mc);
            case 12 -> waitUnmuted(mc);
            case 3 -> startRound(mc);
            case 4 -> waitRoundTurn(mc);
            case 5 -> waitRoundClip(mc);
            case 6 -> waitRoundPlayed(mc);
            case 20 -> startInterrupt(mc);
            case 21 -> interruptDuringPlayback(mc);
            case 22 -> verifyInterruptCleanup(mc);
            case 23 -> hangupFirstCall(mc);
            case 24 -> waitHangupThenRedial(mc);
            case 25 -> verifyRedial(mc);
            case 26 -> prepareDisconnect(mc);
            case 27 -> disconnectClient(mc);
            case 28 -> verifyDisconnectCleanup(mc);
            case 29 -> preparePhoneRemoval(mc);
            case 30 -> waitPhoneRemoval(mc);
            case 31 -> restorePhoneAndCleanup(mc);
            case 40 -> sendVideoText();
            case 41 -> waitVideoTextRounds();
            case 42 -> finishVideoText();
            case 90 -> tickCleanup(mc);
            default -> beginFinish("unknownPhase", false, "phase=" + phase);
        }
    }

    private static void initialize(Minecraft mc) {
        stableId = VoiceBubbleSmokeBackend.getStableId();
        ownerId = VoiceBubbleSmokeBackend.getOwnerId();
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
            // 以下 display checks 会暴露实际值。
        }
        leaseA = VoiceDeviceSlots.tryAcquire();
        leaseB = VoiceDeviceSlots.tryAcquire();
        VoiceCallSmokeBackend.check("debugDevicesBlocked",
                leaseA != null && leaseB != null && !leaseA.isClosed() && !leaseB.isClosed(),
                "two process-wide device slots leased before dial; real microphone cannot open");
        loadProbeMp3();
        startLocalTtsServer();
        copyPreparationChecks();
        if (localTtsServer == null || probeMp3 == null) {
            beginFinish("localTtsPreparation", false, "probe/server unavailable");
            return;
        }
        try {
            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            localTtsClient = new QwenTtsClient(http,
                    URI.create(localTtsServer.baseUrl + "/api/v1/services/audio/tts/SpeechSynthesizer"),
                    new QwenTtsClient.VoiceDownloadPolicy() {
                        @Override
                        public void check(URI uri) {
                            if (uri == null || !"127.0.0.1".equals(uri.getHost())) {
                                throw new IllegalArgumentException(
                                        "voice call smoke only allows 127.0.0.1 audio downloads");
                            }
                        }
                    }, BailianVoiceCredentials::load);
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("constructLocalTts", throwable);
            VoiceCallSmokeBackend.check("localTtsInjected", false,
                    throwable.getClass().getName());
            beginFinish("constructLocalTts", false, throwable.getClass().getName());
            return;
        }
        VoiceCallSmokeBackend.requestServer(ignored -> {
            VoiceCallSmokeBackend.installFakeCredentials();
            VoiceConversationSmokeBackend.installMockLlm(ignored);
            VoiceCallSmokeBackend.installLocalTts(ignored, localTtsClient);
            VoiceCallSmokeBackend.check("localLlmAndCredentialAdaptersReady",
                    VoiceCallSmokeBackend.fakeCredentialInjected()
                            && VoiceConversationSmokeBackend.llmInstalled()
                            && VoiceCallSmokeBackend.localTtsInjected(),
                    "fake key + mock LLM + local HTTP Qwen");
        });
        phase = 1;
        ticks = 0;
    }

    private static void waitAdapters(Minecraft mc) {
        if (++ticks < 5) {
            return;
        }
        if (VoiceCallSmokeBackend.trueCheck("voiceCallServerAction")
                && !VoiceCallSmokeBackend.trueCheck("voiceCallServerAction")) {
            beginFinish("adapterAction", false, "server adapter action failed");
            return;
        }
        Object injected = VoiceCallSmokeBackend.checks().get("fakeCredentialInjected");
        Object health = VoiceCallSmokeBackend.checks().get("localLlmAndCredentialAdaptersReady");
        if (!trueEntry(injected) || !trueEntry(health)) {
            if (ticks > 100) {
                beginFinish("adapterTimeout", false,
                        "fakeKey=" + injected + " adapters=" + health);
            }
            return;
        }
        verifyDisplay(mc);
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        page = new VoiceCallPage(stableId, MAID_NAME);
        PhoneOverlay.pushPage(page);
        VoiceCallSmokeBackend.check("phonePageOpen",
                PhoneOverlay.getCurrentPage() == page,
                "VoiceCallPage pushed; dial is a real VoiceCallClient call");
        boolean dialed = VoiceCallClient.dial(stableId, MAID_NAME);
        VoiceCallSmokeBackend.check("dialRequested", dialed,
                "VoiceCallClient.dial returned=" + dialed);
        if (!dialed) {
            beginFinish("dialRequested", false,
                    "errorKey=" + VoiceCallClient.errorKey());
            return;
        }
        phase = 2;
        ticks = 0;
    }

    private static void waitDialAccepted(Minecraft mc) {
        ticks++;
        String callId = clientCallId();
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (VoiceCallClient.isActive() && callId != null && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING) {
            initialCallId = callId;
            currentCallId = callId;
            currentNonce = clientNonce();
            VoiceCallSmokeBackend.check("dialAccepted", info.turn() == 0,
                    "server STATE LISTENING turn=0 callId=" + info.callId());
            VoiceCallSmokeBackend.check("clientServerCallIdMatch",
                    callId.equals(info.callId()), "client=" + callId + " server=" + info.callId());
            VoiceCallSmokeBackend.check("serverTurnInitialZero", info.turn() == 0,
                    "turn=" + info.turn());
            if (PRIVATE_VIDEO_TEXT) {
                PacketDistributor.sendToServer(new C2SVideoCameraModePacket(UUID.fromString(callId), 1, true));
                videoTextChat = new ChatPage(stableId, MAID_NAME);
                PhoneOverlay.pushPage(videoTextChat);
                phase = 40;
            } else {
                phase = 10;
            }
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("dialAccepted", false,
                    "active=" + VoiceCallClient.isActive()
                            + " clientCall=" + callId + " error=" + VoiceCallClient.errorKey());
        }
    }

    private static void sendVideoText() {
        if (++ticks < 20) return;
        try {
            var input = ChatPage.class.getDeclaredField("currentInput");
            var send = ChatPage.class.getDeclaredMethod("sendCurrentMessage");
            input.setAccessible(true);
            send.setAccessible(true);
            for (String text : List.of(VIDEO_TEXT_FIRST, VIDEO_TEXT_SECOND)) {
                input.set(videoTextChat, text);
                send.invoke(videoTextChat);
            }
        } catch (ReflectiveOperationException failure) {
            beginFinish("video-text-send", false, failure.toString());
            return;
        }
        phase = 41;
        ticks = 0;
    }

    private static void waitVideoTextRounds() {
        if (++ticks > 700) {
            beginFinish("video-text-played", false, "last state: " + serverCallInfo());
            return;
        }
        var info = serverCallInfo();
        if (info == null || !currentCallId.equals(info.callId())) return;
        if (info.turn() == 1 && info.phase() == VoiceCallState.Phase.SPEAKING) {
            if (!VoiceCallSmokeBackend.trueCheck("video-text-first-playing")) {
                VoiceCallSmokeBackend.check("video-text-first-playing", true, "first round in the same call");
                requestShot("video-phone-text");
            }
        }
        if (info.turn() != 2 || info.phase() != VoiceCallState.Phase.LISTENING) return;
        VoiceCallSmokeBackend.check("video-text-played", VoiceConversationSmokeBackend.llmChatCalls() == 2
                && VIDEO_TEXT_SECOND.equals(VoiceConversationSmokeBackend.llmLastUser()),
                "two real call turns completed and played in order");
        try {
            var waiting = ChatPage.class.getDeclaredField("waitingResponse");
            waiting.setAccessible(true);
            VoiceCallSmokeBackend.check("video-text-ack", !waiting.getBoolean(videoTextChat),
                    "private chat acknowledgement cleared waiting state");
        } catch (ReflectiveOperationException failure) {
            beginFinish("video-text-ack", false, failure.toString());
            return;
        }
        VoiceCallSmokeBackend.requestServer(current -> {
            var snapshot = ArchiveService.store(current).load(ownerId, stableId).orElseThrow();
            var input = snapshot.records().stream().filter(row -> row.role() == ArchiveRole.PLAYER
                    && row.messageId().startsWith(ConversationArchive.VIDEO_CALL_TEXT_PREFIX)).toList();
            boolean matched = input.stream().map(row -> row.text()).toList().equals(
                    List.of(VIDEO_TEXT_FIRST, VIDEO_TEXT_SECOND));
            boolean replies = input.stream().allMatch(row -> snapshot.records().stream()
                    .anyMatch(reply -> reply.role() == ArchiveRole.MAID && row.messageId().equals(reply.relatedMessageId())));
            VoiceCallSmokeBackend.check("video-text-archive", matched && replies,
                    "both original private messages appear once with a linked response");
        });
        phase = 42;
        ticks = 0;
    }

    private static void finishVideoText() {
        if (VoiceCallSmokeBackend.trueCheck("video-text-archive")) {
            VoiceCallClient.hangup();
            beginFinish(null, true, "phone text replay complete");
        } else if (++ticks > 100) {
            beginFinish("video-text-archive", false, "missing archive check");
        }
    }

    private static void startMuteTest() {
        VoiceCallClient.mute(true);
        phase = 11;
        ticks = 0;
    }

    private static void waitMuted(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info != null && info.muted() && VoiceCallClient.muted()) {
            VoiceCallSmokeBackend.check("muteState", true,
                    "real MUTE request reached server STATE muted=true");
            VoiceCallClient.mute(false);
            phase = 12;
            ticks = 0;
            return;
        }
        if (ticks > 200) {
            beginFinish("muteState", false,
                    "serverMuted=" + (info == null ? "no-call" : info.muted())
                            + " clientMuted=" + VoiceCallClient.muted());
        }
    }

    private static void waitUnmuted(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info != null && !info.muted() && !VoiceCallClient.muted()) {
            VoiceCallSmokeBackend.check("unmuteState", true,
                    "real MUTE false request reached server STATE muted=false");
            phase = 3;
            ticks = 0;
            return;
        }
        if (ticks > 200) {
            beginFinish("unmuteState", false,
                    "serverMuted=" + (info == null ? "no-call" : info.muted())
                            + " clientMuted=" + VoiceCallClient.muted());
        }
    }

    private static void startRound(Minecraft mc) {
        if (shotPending) {
            return;
        }
        ticks++;
        if (ticks > 400) {
            beginFinish("roundStart" + pad(roundIndex), false,
                    "phase=" + (serverCallInfo() == null ? "no-call" : serverCallInfo().phase()));
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info == null || info.phase() != VoiceCallState.Phase.LISTENING
                || info.turn() != roundIndex - 1) {
            return;
        }
        if (!VoiceCallClient.isActive() || clientCallId() == null
                || !clientCallId().equals(currentCallId)) {
            beginFinish("roundStart" + pad(roundIndex), false,
                    "client call lost before round");
            return;
        }
        roundHidden = roundIndex <= HIDDEN_ROUNDS;
        if (roundHidden) {
            if (PhoneOverlay.isVisible()) {
                PhoneOverlay.toggle();
            }
            if (roundIndex == 3 && !hiddenShotRequested) {
                hiddenShotRequested = true;
                requestShot("call-hidden");
                return;
            }
            if (hiddenFirstElapsed < 0L) {
                hiddenFirstElapsed = VoiceCallClient.elapsedMillis();
            }
            hiddenLastElapsed = VoiceCallClient.elapsedMillis();
            if (hiddenCallId == null) {
                hiddenCallId = currentCallId;
            }
            VoiceCallSmokeBackend.check("hiddenRound" + pad(roundIndex),
                    !PhoneOverlay.isVisible() && VoiceCallClient.isActive()
                            && currentCallId.equals(clientCallId()),
                    "round " + roundIndex + " completed with phone hidden; same callId");
            VoiceCallSmokeBackend.check("hiddenHudRound" + pad(roundIndex),
                    VoiceCallClient.snapshot().active()
                            && !"message.huhutalk.voice_call.idle".equals(
                                    VoiceCallClient.snapshot().statusKey()),
                    "HUD snapshot active key=" + VoiceCallClient.snapshot().statusKey()
                            + " elapsed=" + VoiceCallClient.elapsedMillis());
        } else {
            if (!PhoneOverlay.isVisible()) {
                PhoneOverlay.toggle();
            }
            if (roundIndex == HIDDEN_ROUNDS + 1 && !pageShotRequested) {
                pageShotRequested = true;
                requestShot("call-page");
                return;
            }
        }

        turnBefore = info.turn();
        llmBefore = VoiceConversationSmokeBackend.llmChatCalls();
        roundStartNanos = System.nanoTime();
        roundFirstFrame = -1L;
        roundLastFrame = -1L;
        roundElapsedStart = VoiceCallClient.elapsedMillis();
        roundSawThinking = false;
        roundSawSynth = false;
        roundTranscript = "第" + roundIndex + "轮唯一转写-" + UUID.randomUUID();
        String name = "round" + pad(roundIndex);
        try {
            VoiceCallProtocol.Request request = VoiceCallProtocol.Request.transcript(
                    currentNonce, currentCallId, stableId, turnBefore, roundTranscript);
            PacketDistributor.sendToServer(new C2SVoiceCallPacket(request.toJson()));
            VoiceCallSmokeBackend.check(name + "Transcript", true,
                    "C2S TRANSCRIPT turn=" + turnBefore + " text=" + roundTranscript);
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error(name + "Transcript", throwable);
            VoiceCallSmokeBackend.check(name + "Transcript", false,
                    throwable.getClass().getName());
            beginFinish(name, false, "packet send failed");
            return;
        }
        phase = 4;
        ticks = 0;
    }

    private static void waitRoundTurn(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info == null) {
            beginFinish("round" + pad(roundIndex), false, "server call disappeared");
            return;
        }
        if (info.turn() >= turnBefore + 2) {
            beginFinish("round" + pad(roundIndex), false,
                    "turn advanced past one round: before=" + turnBefore + " now=" + info.turn());
            return;
        }
        if (info.turn() == turnBefore + 1) {
            if (info.phase() == VoiceCallState.Phase.THINKING) {
                roundSawThinking = true;
            } else if (info.phase() == VoiceCallState.Phase.SYNTHESIZING) {
                roundSawSynth = true;
            } else if (info.phase() == VoiceCallState.Phase.SPEAKING) {
                VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "TurnNew",
                        info.turn() == roundIndex, "turnBefore=" + turnBefore
                                + " now=" + info.turn() + " expected=" + roundIndex);
                VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "LlmOnce",
                        VoiceConversationSmokeBackend.llmChatCalls() == llmBefore + 1,
                        "calls before=" + llmBefore + " now="
                                + VoiceConversationSmokeBackend.llmChatCalls());
                VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "LlmUser",
                        roundTranscript.equals(VoiceConversationSmokeBackend.llmLastUser()),
                        "real MaidChatHandler USER text equals injected transcript");
                roundRefMessageId = info.refMessageId();
                roundRefHash = info.refContentHash();
                roundRefBytes = info.refByteSize();
                roundRefDuration = info.refDurationMillis();
                VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "Ref",
                        info.refMessageId() != null
                                && info.refMessageId().startsWith("call-" + currentCallId + "-"
                                        + info.turn() + "-")
                                && probeHash.equals(info.refContentHash())
                                && info.refByteSize() == probeMp3.length
                                && info.refDurationMillis() > 0L,
                        "server ref from local HTTP download hash=" + info.refContentHash()
                                + " bytes=" + info.refByteSize());
                phase = 5;
                ticks = 0;
                return;
            }
        }
        if (info.turn() == turnBefore && info.phase() == VoiceCallState.Phase.LISTENING
                && ticks > 100) {
            beginFinish("round" + pad(roundIndex), false,
                    "server returned to LISTENING without a new turn");
            return;
        }
        if (ticks > 600) {
            beginFinish("round" + pad(roundIndex), false,
                    "turn=" + info.turn() + " phase=" + info.phase());
        }
    }

    private static void waitRoundClip(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info == null || info.phase() != VoiceCallState.Phase.SPEAKING) {
            if (info != null && info.phase() == VoiceCallState.Phase.LISTENING
                    && info.completedTurn() == roundIndex) {
                beginFinish("round" + pad(roundIndex) + "Clip", false,
                        "server completed before a real client Clip frame was observed");
            } else if (ticks > 600) {
                beginFinish("round" + pad(roundIndex) + "Clip", false,
                        "phase=" + (info == null ? "no-call" : info.phase()));
            }
            return;
        }
        Clip clip = readClip();
        long frame = clip == null ? -1L : clip.getLongFramePosition();
        boolean running = clip != null && clip.isRunning();
        if (frame > 0L && running) {
            if (roundFirstFrame < 0L) {
                roundFirstFrame = frame;
                ticks = 0;
            } else if (frame > roundFirstFrame || ticks > 10) {
                roundLastFrame = frame;
                VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "Clip", true,
                        "real JavaSound Clip running frame=" + frame
                                + " first=" + roundFirstFrame);
                phase = 6;
                ticks = 0;
            }
        }
        if (ticks > 600) {
            beginFinish("round" + pad(roundIndex) + "Clip", false,
                    "clip=" + (clip != null) + " frame=" + frame + " running=" + running);
        }
    }

    private static void waitRoundPlayed(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info == null) {
            beginFinish("round" + pad(roundIndex) + "Played", false,
                    "server call disappeared before PLAYED");
            return;
        }
        if (info.phase() == VoiceCallState.Phase.LISTENING
                && info.completedTurn() == roundIndex) {
            long durationMs = (System.nanoTime() - roundStartNanos) / 1_000_000L;
            VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "Played", true,
                    "server completedTurn=" + info.completedTurn()
                            + " completedPart=" + info.completedPart()
                            + " only reachable through real client PLAYED");
            VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "ClientPlayed",
                    playedTurn() == roundIndex && VoiceCallClient.isActive(),
                    "client playedTurn=" + playedTurn());
            VoiceCallSmokeBackend.check("round" + pad(roundIndex) + "Listening",
                    VoiceCallClient.phase() == VoiceCallState.Phase.LISTENING,
                    "client phase=" + VoiceCallClient.phase());
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("round", roundIndex);
            entry.put("turnBefore", turnBefore);
            entry.put("turnAfter", info.turn());
            entry.put("transcript", roundTranscript);
            entry.put("hidden", roundHidden);
            entry.put("llmCallsDelta", VoiceConversationSmokeBackend.llmChatCalls() - llmBefore);
            entry.put("llmUser", VoiceConversationSmokeBackend.llmLastUser());
            entry.put("phaseObservedThinking", roundSawThinking);
            entry.put("phaseObservedSynthesizing", roundSawSynth);
            entry.put("serverRefMessageId", roundRefMessageId);
            entry.put("serverRefHash", roundRefHash);
            entry.put("serverRefBytes", roundRefBytes);
            entry.put("serverRefDurationMillis", roundRefDuration);
            entry.put("clipFirstFrame", roundFirstFrame);
            entry.put("clipLastFrame", roundLastFrame);
            entry.put("elapsedStartMillis", roundElapsedStart);
            entry.put("elapsedEndMillis", VoiceCallClient.elapsedMillis());
            entry.put("durationMillis", durationMs);
            entry.put("callId", currentCallId);
            entry.put("hudStatus", VoiceCallClient.snapshot().statusKey());
            ROUNDS.add(entry);
            completedRounds = roundIndex;
            VoiceCallSmokeBackend.check("round" + pad(roundIndex), true,
                    "turn=" + info.turn() + " played; duration=" + durationMs + "ms");
            roundIndex++;
            if (roundIndex > TARGET_ROUNDS) {
                VoiceCallSmokeBackend.check("hiddenSameCallId",
                        hiddenCallId != null && hiddenCallId.equals(currentCallId),
                        "hidden rounds kept callId=" + currentCallId);
                VoiceCallSmokeBackend.check("hiddenTimerAdvanced",
                        hiddenFirstElapsed >= 0L && hiddenLastElapsed > hiddenFirstElapsed,
                        "hidden first=" + hiddenFirstElapsed + " last=" + hiddenLastElapsed);
                phase = 20;
            } else {
                phase = 3;
            }
            ticks = 0;
            return;
        }
        if (info.phase() == VoiceCallState.Phase.LISTENING
                && info.turn() > roundIndex) {
            beginFinish("round" + pad(roundIndex) + "Played", false,
                    "turn=" + info.turn() + " completedTurn=" + info.completedTurn());
            return;
        }
        if (ticks > 900) {
            beginFinish("round" + pad(roundIndex) + "Played", false,
                    "phase=" + info.phase() + " turn=" + info.turn()
                            + " completedTurn=" + info.completedTurn());
        }
    }

    // ------------------------------------------------------------------
    // 路径验收
    // ------------------------------------------------------------------

    private static void startInterrupt(Minecraft mc) {
        ticks++;
        if (ticks > 200) {
            beginFinish("interruptDuringPlayback", false, "server not listening");
            return;
        }
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info == null || info.phase() != VoiceCallState.Phase.LISTENING
                || info.turn() != TARGET_ROUNDS) {
            return;
        }
        turnBefore = info.turn();
        llmBefore = VoiceConversationSmokeBackend.llmChatCalls();
        roundSawThinking = false;
        roundSawSynth = false;
        roundTranscript = "打断路径唯一转写-" + UUID.randomUUID();
        try {
            PacketDistributor.sendToServer(new C2SVoiceCallPacket(
                    VoiceCallProtocol.Request.transcript(currentNonce, currentCallId, stableId,
                            turnBefore, roundTranscript).toJson()));
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("interruptTranscript", throwable);
            beginFinish("interruptDuringPlayback", false, throwable.getClass().getName());
            return;
        }
        phase = 21;
        ticks = 0;
    }

    private static void interruptDuringPlayback(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info == null || info.turn() != turnBefore + 1) {
            if (ticks > 600) {
                beginFinish("interruptDuringPlayback", false,
                        "turn=" + (info == null ? "no-call" : info.turn()));
            }
            return;
        }
        if (info.phase() == VoiceCallState.Phase.SPEAKING) {
            Clip clip = readClip();
            long frame = clip == null ? -1L : clip.getLongFramePosition();
            if (frame <= 0L) {
                if (ticks > 600) {
                    beginFinish("interruptDuringPlayback", false, "no clip frame");
                }
                return;
            }
            interruptTurn = info.turn();
            VoiceCallSmokeBackend.check("interruptDuringPlayback", true,
                    "interrupt sent while real Clip playing frame=" + frame);
            VoiceCallClient.interrupt();
            interruptIssuedNanos = System.nanoTime();
            phase = 22;
            ticks = 0;
            return;
        }
        if (info.phase() == VoiceCallState.Phase.LISTENING) {
            beginFinish("interruptDuringPlayback", false,
                    "server returned to listening before interrupt");
            return;
        }
        if (ticks > 600) {
            beginFinish("interruptDuringPlayback", false, "phase=" + info.phase());
        }
    }

    private static void verifyInterruptCleanup(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        long since = interruptIssuedNanos <= 0L ? 0L
                : (System.nanoTime() - interruptIssuedNanos) / 1_000_000L;
        if (info != null && info.phase() == VoiceCallState.Phase.LISTENING
                && info.turn() == interruptTurn + 1 && since >= 2_000L) {
            VoiceCallSmokeBackend.check("interruptServerListening", true,
                    "server phase LISTENING turn=" + info.turn()
                            + " completedTurn=" + info.completedTurn());
            VoiceCallSmokeBackend.check("interruptNoPlayed",
                    info.completedTurn() != interruptTurn,
                    "interrupted turn never completed through PLAYED");
            VoiceCallSmokeBackend.check("interruptNoLatePlayback",
                    playedTurn() != interruptTurn && !audioActivePiece() && !clipOpen(),
                    "client playedTurn=" + playedTurn() + " audioActivePiece="
                            + audioActivePiece() + " clipOpen=" + clipOpen());
            VoiceCallSmokeBackend.check("interruptClientStillActive",
                    VoiceCallClient.isActive(), "call remains active after interrupt");
            phase = 23;
            ticks = 0;
            return;
        }
        if (ticks > 600) {
            beginFinish("interruptNoLatePlayback", false,
                    "phase=" + (info == null ? "no-call" : info.phase())
                            + " turn=" + (info == null ? -1 : info.turn()));
        }
    }

    private static void hangupFirstCall(Minecraft mc) {
        VoiceCallClient.hangup();
        phase = 24;
        ticks = 0;
    }

    private static void waitHangupThenRedial(Minecraft mc) {
        ticks++;
        if (ticks < 10) {
            return;
        }
        boolean serverGone = VoiceCallSmokeBackend.serverCallCount(server) == 0;
        if (!VoiceCallClient.isActive() && serverGone) {
            VoiceCallSmokeBackend.check("hangupClientCleanup", true,
                    "client inactive; audio reset");
            VoiceCallSmokeBackend.check("hangupServerCleanup", serverGone,
                    "VoiceCallService call map empty after HANGUP");
            VoiceCallSmokeBackend.check("hangupNoLateAudio",
                    !audioActivePiece() && !clipOpen(), "no active piece/clip after hangup");
            redialOldCallId = currentCallId;
            boolean dialed = VoiceCallClient.dial(stableId, MAID_NAME);
            VoiceCallSmokeBackend.check("redialRequested", dialed,
                    "VoiceCallClient.dial after hangup");
            if (!dialed) {
                beginFinish("redialRequested", false,
                        "errorKey=" + VoiceCallClient.errorKey());
                return;
            }
            phase = 25;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("hangupServerCleanup", false,
                    "active=" + VoiceCallClient.isActive() + " serverCount="
                            + VoiceCallSmokeBackend.serverCallCount(server));
        }
    }

    private static void verifyRedial(Minecraft mc) {
        ticks++;
        String callId = clientCallId();
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (VoiceCallClient.isActive() && callId != null && info != null
                && info.phase() == VoiceCallState.Phase.LISTENING) {
            redialNewCallId = callId;
            currentCallId = callId;
            currentNonce = clientNonce();
            VoiceCallSmokeBackend.check("redialAccepted", info.turn() == 0,
                    "new call accepted turn=0");
            VoiceCallSmokeBackend.check("redialNewCallId",
                    redialOldCallId != null && !redialOldCallId.equals(callId),
                    "old=" + redialOldCallId + " new=" + callId);
            VoiceCallClient.hangup();
            phase = 26;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("redialAccepted", false,
                    "active=" + VoiceCallClient.isActive() + " callId=" + callId);
        }
    }

    private static void prepareDisconnect(Minecraft mc) {
        ticks++;
        if (ticks < 10) {
            return;
        }
        if (VoiceCallSmokeBackend.serverCallCount(server) != 0) {
            if (ticks > 400) {
                beginFinish("redialCleanup", false,
                        "serverCount=" + VoiceCallSmokeBackend.serverCallCount(server));
            }
            return;
        }
        VoiceCallSmokeBackend.check("redialCleanup", true, "second call released");
        boolean dialed = VoiceCallClient.dial(stableId, MAID_NAME);
        if (!dialed) {
            beginFinish("disconnectDial", false, "errorKey=" + VoiceCallClient.errorKey());
            return;
        }
        phase = 27;
        ticks = 0;
    }

    private static void disconnectClient(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        String callId = clientCallId();
        if (info != null && callId != null && info.phase() == VoiceCallState.Phase.LISTENING) {
            disconnectCallId = callId;
            disconnectNonce = clientNonce();
            VoiceCallClient.onConnectionReset();
            VoiceCallSmokeBackend.check("disconnectClientCleanup",
                    !VoiceCallClient.isActive(), "onConnectionReset clears client call state/audio");
            try {
                PacketDistributor.sendToServer(new C2SVoiceCallPacket(
                        VoiceCallProtocol.Request.hangup(disconnectNonce, disconnectCallId,
                                stableId).toJson()));
            } catch (Throwable throwable) {
                VoiceCallSmokeBackend.error("disconnectHangup", throwable);
            }
            phase = 28;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("disconnectClientCleanup", false,
                    "active=" + VoiceCallClient.isActive());
        }
    }

    private static void verifyDisconnectCleanup(Minecraft mc) {
        ticks++;
        if (ticks < 20) {
            return;
        }
        boolean serverGone = VoiceCallSmokeBackend.serverCallCount(server) == 0;
        if (serverGone) {
            VoiceCallSmokeBackend.check("disconnectServerCleanup", true,
                    "server released after connection-reset cleanup HANGUP");
            VoiceCallSmokeBackend.check("disconnectNoLateAudio",
                    !audioActivePiece() && !clipOpen(), "no active piece/clip after disconnect");
            boolean dialed = VoiceCallClient.dial(stableId, MAID_NAME);
            if (!dialed) {
                beginFinish("phoneRemovalDial", false,
                        "errorKey=" + VoiceCallClient.errorKey());
                return;
            }
            phase = 29;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("disconnectServerCleanup", false,
                    "serverCount=" + VoiceCallSmokeBackend.serverCallCount(server));
        }
    }

    private static void preparePhoneRemoval(Minecraft mc) {
        ticks++;
        VoiceCallSmokeBackend.CallInfo info = serverCallInfo();
        if (info != null && info.phase() == VoiceCallState.Phase.LISTENING) {
            currentCallId = info.callId();
            VoiceCallSmokeBackend.requestServer(ignored ->
                    VoiceCallSmokeBackend.removePhone(ignored, stableId));
            phase = 30;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("phoneRemovalDial", false,
                    "active=" + VoiceCallClient.isActive());
        }
    }

    private static void waitPhoneRemoval(Minecraft mc) {
        ticks++;
        if (ticks < 25) {
            return;
        }
        boolean serverGone = VoiceCallSmokeBackend.serverCallCount(server) == 0;
        boolean phoneRemoved = VoiceCallSmokeBackend.trueCheck("phoneRemoved");
        String error = VoiceCallClient.errorKey();
        if (!VoiceCallClient.isActive() && serverGone && phoneRemoved) {
            VoiceCallSmokeBackend.check("phoneRemovedClientEnded",
                    error != null && error.contains("no_phone"),
                    "client ended with errorKey=" + error);
            VoiceCallSmokeBackend.check("phoneRemovedServerCleanup", serverGone,
                    "NO_PHONE validation released server call");
            VoiceCallSmokeBackend.check("phoneRemovalNoLateAudio",
                    !audioActivePiece() && !clipOpen(), "no active piece/clip after phone removal");
            VoiceCallSmokeBackend.requestServer(ignored ->
                    VoiceCallSmokeBackend.restorePhone(ignored, stableId));
            phase = 31;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            beginFinish("phoneRemovedServerCleanup", false,
                    "active=" + VoiceCallClient.isActive() + " serverGone=" + serverGone
                            + " phoneRemoved=" + phoneRemoved + " error=" + error);
        }
    }

    private static void restorePhoneAndCleanup(Minecraft mc) {
        ticks++;
        if (!VoiceCallSmokeBackend.trueCheck("phoneRestored")) {
            if (ticks > 200) {
                beginFinish("phoneRestored", false, "phone restore action did not complete");
            }
            return;
        }
        VoiceCallSmokeBackend.check("finalClientIdle", !VoiceCallClient.isActive(),
                "client idle before cleanup");
        VoiceCallSmokeBackend.check("finalServerReleased",
                VoiceCallSmokeBackend.serverCallCount(server) == 0,
                "server call map empty before cleanup");
        beginFinish(null, true, "normal completion");
    }

    // ------------------------------------------------------------------
    // 收尾/结果
    // ------------------------------------------------------------------

    private static void beginFinish(String checkName, boolean ok, String detail) {
        if (finishing) {
            return;
        }
        if (checkName != null) {
            VoiceCallSmokeBackend.check(checkName, ok, detail);
        }
        finishing = true;
        finishStartedNanos = System.nanoTime();
        phase = 90;
        ticks = 0;
    }

    private static void tickCleanup(Minecraft mc) {
        if (!cleanupRequested) {
            cleanupRequested = true;
            closeLocalTtsServer();
            releaseDeviceLeases();
        }
        if (!cleanupServerRequested && server != null) {
            cleanupServerRequested = true;
            VoiceCallSmokeBackend.requestServer(ignored -> {
                try {
                    VoiceConversationSmokeBackend.restoreMockLlm(ignored);
                    VoiceCallSmokeBackend.restoreLocalTts(ignored);
                    VoiceCallSmokeBackend.restoreFakeCredentials();
                    VoiceCallSmokeBackend.check("cleanupDone", true,
                            "mock LLM/local client/fake key restored");
                } catch (Throwable throwable) {
                    VoiceCallSmokeBackend.error("cleanup", throwable);
                    VoiceCallSmokeBackend.check("cleanupDone", false,
                            throwable.getClass().getName());
                }
            });
        }
        ticks++;
        boolean done = VoiceCallSmokeBackend.trueCheck("cleanupDone");
        if (done || ticks > 80) {
            VoiceCallSmokeBackend.check("deviceSlotsReleased",
                    deviceSlotInUse() == 0,
                    "VoiceDeviceSlots.inUse=" + deviceSlotInUse());
            finishNow(mc);
        }
    }

    private static void finishNow(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        closeLocalTtsServer();
        releaseDeviceLeases();

        List<String> required = requiredChecks();
        List<String> missing = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String name : required) {
            Object value = VoiceCallSmokeBackend.checks().get(name);
            if (!(value instanceof Map<?, ?> map)) {
                missing.add(name);
            } else if (!Boolean.TRUE.equals(map.get("ok"))) {
                failed.add(name);
            }
        }
        for (Map.Entry<String, Object> entry : VoiceCallSmokeBackend.checks().entrySet()) {
            if (!required.contains(entry.getKey())
                    && entry.getValue() instanceof Map<?, ?> map
                    && !Boolean.TRUE.equals(map.get("ok"))) {
                failed.add(entry.getKey());
            }
        }
        List<String> missingRounds = new ArrayList<>();
        for (int i = completedRounds + 1; !PRIVATE_VIDEO_TEXT && i <= TARGET_ROUNDS; i++) {
            missingRounds.add("round" + pad(i));
        }
        boolean screenshotsOk = SCREENSHOTS.size() >= (PRIVATE_VIDEO_TEXT ? 1 : 2);
        for (String path : SCREENSHOTS) {
            screenshotsOk &= Files.isRegularFile(Path.of(path));
        }
        if (!screenshotsOk) {
            missing.add("screenshot_call-hidden/screenshot_call-page");
        }
        boolean completed = missing.isEmpty() && failed.isEmpty()
                && (PRIVATE_VIDEO_TEXT || completedRounds == TARGET_ROUNDS)
                && !VoiceBubbleSmokeBackend.isFatal();

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("task", "voice-call-native-smoke");
        root.put("completed", completed);
        root.put("callId", initialCallId);
        root.put("stableId", stableId);
        root.put("ownerUuid", ownerId == null ? null : ownerId.toString());
        root.put("requiredChecks", required);
        root.put("missing", missing);
        root.put("failed", failed);
        root.put("missingRounds", missingRounds);
        root.put("roundsCompleted", completedRounds);
        root.put("targetRounds", TARGET_ROUNDS);
        root.put("hiddenRoundsTarget", HIDDEN_ROUNDS);
        root.put("checks", VoiceCallSmokeBackend.checks());
        root.put("preparationChecks", VoiceBubbleSmokeBackend.CHECKS);
        root.put("rounds", ROUNDS);
        root.put("paths", PATHS);
        root.put("screenshots", SCREENSHOTS);
        root.put("elapsedMs", elapsedMs());
        root.put("finishElapsedMs", finishStartedNanos < 0L ? 0L
                : (System.nanoTime() - finishStartedNanos) / 1_000_000L);
        root.put("serverFatal", VoiceBubbleSmokeBackend.isFatal());
        root.put("serverFatalDetail", VoiceBubbleSmokeBackend.getFatalDetail());

        Map<String, Object> stt = new LinkedHashMap<>();
        stt.put("simulated", true);
        stt.put("realMicrophoneOpened", false);
        stt.put("sttSkipped", true);
        stt.put("deviceSlotsHeld", leaseA != null && leaseB != null);
        stt.put("micBusyNoiseCount", micNoiseCount);
        stt.put("note", "TRANSCRIPT is injected as a real C2S packet; device slots are held so "
                + "the production CallSpeechInput cannot open a real microphone. Its mic_busy "
                + "noise is counted, not treated as a round.");
        root.put("stt", stt);

        Map<String, Object> llm = new LinkedHashMap<>();
        llm.put("simulated", true);
        llm.put("chatCalls", VoiceConversationSmokeBackend.llmChatCalls());
        llm.put("note", "real MaidChatHandler/VoiceCallChatCallback path, mock LLM content");
        root.put("llm", llm);

        Map<String, Object> tts = new LinkedHashMap<>();
        tts.put("localHttp", true);
        tts.put("realCloudRequest", false);
        tts.put("fakeCredential", VoiceCallSmokeBackend.FAKE_KEY.equals("never-logged"));
        tts.put("synthesisRequests", localTtsServer == null ? -1 : localTtsServer.synthesisRequests);
        tts.put("audioDownloads", localTtsServer == null ? -1 : localTtsServer.audioDownloads);
        tts.put("audioSource", probePath() == null ? "missing" : probePath().toString());
        tts.put("audioSha256", probeHash);
        tts.put("note", "QwenTtsClient production HTTP protocol is used against 127.0.0.1; "
                + "the MP3 is the upstream-copied runtime probe, not a new cloud synthesis");
        root.put("tts", tts);

        root.put("display", display(mc));
        root.put("cleanup", Map.of(
                "localServerStopped", localTtsServer == null,
                "deviceSlotsInUse", deviceSlotInUse(),
                "fakeCredentialInjected", VoiceCallSmokeBackend.fakeCredentialInjected(),
                "localTtsInjected", VoiceCallSmokeBackend.localTtsInjected(),
                "mockLlmInstalled", VoiceConversationSmokeBackend.llmInstalled()));
        try {
            Files.createDirectories(outputDir());
            Path out = outputDir().resolve("result.json");
            Files.writeString(out, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("writeResult", throwable);
        }
        if (mc != null) {
            mc.stop();
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private static List<String> requiredChecks() {
        if (PRIVATE_VIDEO_TEXT) return List.of("video-text-first-playing", "video-text-source",
                "video-text-played", "video-text-ack", "video-text-archive");
        List<String> required = new ArrayList<>();
        for (String name : List.of("displayResolution", "displayGui2", "displayFov70",
                "displayPitch0", "phonePageOpen", "dialRequested", "dialAccepted",
                "clientServerCallIdMatch", "serverTurnInitialZero", "muteState", "unmuteState",
                "debugDevicesBlocked", "probeMp3Loaded", "localTtsServerStarted",
                "fakeCredentialInjected", "llmSiteMocked", "localTtsInjected",
                "hiddenSameCallId", "hiddenTimerAdvanced",
                "interruptDuringPlayback", "interruptNoLatePlayback",
                "interruptServerListening", "interruptNoPlayed",
                "hangupClientCleanup", "hangupServerCleanup", "hangupNoLateAudio",
                "redialNewCallId", "redialAccepted", "redialCleanup",
                "disconnectClientCleanup", "disconnectServerCleanup", "disconnectNoLateAudio",
                "phoneRemovedClientEnded", "phoneRemovedServerCleanup", "phoneRestored",
                "finalClientIdle", "finalServerReleased", "cleanupDone",
                "deviceSlotsReleased", "screenshot_call-hidden", "screenshot_call-page")) {
            required.add(name);
        }
        for (int i = 1; i <= TARGET_ROUNDS; i++) {
            required.add("round" + pad(i));
        }
        for (int i = 1; i <= HIDDEN_ROUNDS; i++) {
            required.add("hiddenRound" + pad(i));
            required.add("hiddenHudRound" + pad(i));
        }
        return required;
    }

    private static void verifyDisplay(Minecraft mc) {
        VoiceCallSmokeBackend.check("displayResolution",
                mc.getWindow().getWidth() == 2048 && mc.getWindow().getHeight() == 1280,
                mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
        VoiceCallSmokeBackend.check("displayGui2",
                mc.options.guiScale().get() == 2
                        && mc.getWindow().getGuiScaledWidth() == 1024
                        && mc.getWindow().getGuiScaledHeight() == 640,
                "gui=" + mc.options.guiScale().get() + " scaled="
                        + mc.getWindow().getGuiScaledWidth() + "x"
                        + mc.getWindow().getGuiScaledHeight());
        VoiceCallSmokeBackend.check("displayFov70", mc.options.fov().get() == 70,
                "fov=" + mc.options.fov().get());
        VoiceCallSmokeBackend.check("displayPitch0",
                Math.abs(mc.player.getXRot()) < 0.001F, "pitch=" + mc.player.getXRot());
    }

    private static void copyPreparationChecks() {
        for (String name : List.of("isolatedWorldPath", "playerAliveAtStart", "spawnWait80",
                "peacefulDifficulty", "maidPhoneEquipped", "pass2FixtureLoaded",
                "pass2NoKeyLoaded")) {
            Object value = VoiceBubbleSmokeBackend.CHECKS.get(name);
            if (value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("ok"))) {
                VoiceCallSmokeBackend.check("prep:" + name, true,
                        "backend check ok: " + map.get("detail"));
            } else {
                VoiceCallSmokeBackend.check("prep:" + name, false,
                        "backend check missing/failed: " + value);
            }
        }
        VoiceCallSmokeBackend.check("prepBackendReady", VoiceBubbleSmokeBackend.isReady(),
                "VoiceBubbleSmokeBackend pass2 fixture ready");
    }

    private static VoiceCallSmokeBackend.CallInfo serverCallInfo() {
        return server == null || ownerId == null ? null
                : VoiceCallSmokeBackend.callInfo(server, ownerId);
    }

    private static VoiceCallClientState clientState() {
        try {
            return (VoiceCallClientState) staticField(VoiceCallClient.class, "STATE");
        } catch (Throwable throwable) {
            throw new IllegalStateException("VoiceCallClient.STATE unavailable", throwable);
        }
    }

    private static String clientCallId() {
        try {
            return clientState().callId();
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("clientCallId", throwable);
            return null;
        }
    }

    private static String clientNonce() {
        try {
            return clientState().nonce();
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("clientNonce", throwable);
            return null;
        }
    }

    private static int playedTurn() {
        try {
            Object value = field(clientState(), "playedTurn");
            return value instanceof Number number ? number.intValue() : -1;
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("playedTurn", throwable);
            return -1;
        }
    }

    private static CallAudioPlayer audioPlayer() {
        try {
            Object value = staticField(VoiceCallClient.class, "AUDIO");
            return value instanceof CallAudioPlayer player ? player : null;
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("audioPlayer", throwable);
            return null;
        }
    }

    private static boolean audioActivePiece() {
        CallAudioPlayer player = audioPlayer();
        return player != null && player.hasActivePiece();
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

    private static boolean clipOpen() {
        Clip clip = readClip();
        return clip != null && clip.isOpen();
    }

    private static void suppressDeviceNoise() {
        if (!VoiceCallClient.isActive()) {
            lastRecognitionFailures = 0;
            return;
        }
        try {
            Field field = VoiceCallClient.class.getDeclaredField("recognitionFailures");
            field.setAccessible(true);
            int value = field.getInt(null);
            if (value > lastRecognitionFailures) {
                micNoiseCount += value - lastRecognitionFailures;
            } else if (value < lastRecognitionFailures) {
                micNoiseCount += value;
            }
            lastRecognitionFailures = 0;
            if (value != 0) {
                field.setInt(null, 0);
            }
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("suppressDeviceNoise", throwable);
        }
    }

    private static int deviceSlotInUse() {
        try {
            Object shared = staticField(VoiceDeviceSlots.class, "SHARED");
            if (shared instanceof VoiceDeviceSlots slots) {
                return slots.inUse();
            }
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("deviceSlotInUse", throwable);
        }
        return -1;
    }

    private static void loadProbeMp3() {
        try {
            Path path = probePath();
            if (path == null || !Files.isRegularFile(path)) {
                VoiceCallSmokeBackend.check("probeMp3Loaded", false,
                        "probe.mp3 missing at results/probe.mp3");
                return;
            }
            probeMp3 = Files.readAllBytes(path);
            probeHash = VoiceUploadProtocol.sha256Hex(probeMp3);
            VoiceCallSmokeBackend.check("probeMp3Loaded", probeMp3.length > 0,
                    path + " bytes=" + probeMp3.length + " sha256=" + probeHash);
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("loadProbeMp3", throwable);
            VoiceCallSmokeBackend.check("probeMp3Loaded", false,
                    throwable.getClass().getName());
        }
    }

    private static Path probePath() {
        Path direct = outputDir().resolve("probe.mp3");
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        Path fallback = outputDir().getParent() == null ? null
                : outputDir().getParent().resolve("voice-v1-cloud-probe").resolve("probe.mp3");
        return fallback != null && Files.isRegularFile(fallback) ? fallback : direct;
    }

    private static void startLocalTtsServer() {
        if (probeMp3 == null) {
            VoiceCallSmokeBackend.check("localTtsServerStarted", false, "no probe MP3");
            return;
        }
        try {
            localTtsServer = LocalTtsServer.start(probeMp3);
            VoiceCallSmokeBackend.check("localTtsServerStarted", true,
                    localTtsServer.baseUrl + " (127.0.0.1 only)");
        } catch (Throwable throwable) {
            VoiceCallSmokeBackend.error("startLocalTtsServer", throwable);
            VoiceCallSmokeBackend.check("localTtsServerStarted", false,
                    throwable.getClass().getName());
        }
    }

    private static void closeLocalTtsServer() {
        if (localTtsServer != null) {
            localTtsServer.close();
            localTtsServer = null;
        }
    }

    private static void releaseDeviceLeases() {
        if (leaseA != null) {
            leaseA.close();
            leaseA = null;
        }
        if (leaseB != null) {
            leaseB.close();
            leaseB = null;
        }
    }

    private static void requestShot(String name) {
        shotName = name;
        shotPending = true;
        shotDone = false;
    }

    private static boolean trueEntry(Object value) {
        return value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("ok"));
    }

    private static Map<String, Object> display(Minecraft mc) {
        Map<String, Object> display = new LinkedHashMap<>();
        if (mc != null) {
            display.put("windowWidth", mc.getWindow().getWidth());
            display.put("windowHeight", mc.getWindow().getHeight());
            display.put("guiScale", mc.options.guiScale().get());
            display.put("guiScaledWidth", mc.getWindow().getGuiScaledWidth());
            display.put("guiScaledHeight", mc.getWindow().getGuiScaledHeight());
            display.put("fov", mc.options.fov().get());
            display.put("pitch", mc.player == null ? null : mc.player.getXRot());
        }
        return display;
    }

    private static String pad(int value) {
        return String.format("%02d", value);
    }

    private static boolean enabled() {
        return Boolean.getBoolean(PROP_ENABLED)
                && !Boolean.getBoolean("huhutalk.voiceSettingsSmoke");
    }

    private static Path outputDir() {
        String callOutput = System.getProperty(PROP_CALL_OUTPUT, "");
        if (!callOutput.isBlank()) {
            return Path.of(callOutput);
        }
        return Path.of(System.getProperty(PROP_OUTPUT, "voice-call-smoke-results"));
    }

    private static long elapsedMs() {
        return startedNanos < 0L ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private static Object staticField(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // continue with superclass
            }
        }
        throw new NoSuchFieldException(target.getClass().getName() + "#" + name);
    }

    /** 本地 Qwen HTTP 服务：只监听回环；MP3 内容来自上游复制的运行时 probe。 */
    private static final class LocalTtsServer {
        private final HttpServer server;
        private final ExecutorService executor;
        private final byte[] mp3;
        private final String baseUrl;
        private volatile int synthesisRequests;
        private volatile int audioDownloads;

        private LocalTtsServer(HttpServer server, ExecutorService executor, byte[] mp3) {
            this.server = server;
            this.executor = executor;
            this.mp3 = mp3;
            this.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private static LocalTtsServer start(byte[] mp3) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "huhutalk-call-smoke-tts-http");
                thread.setDaemon(true);
                return thread;
            });
            server.setExecutor(executor);
            LocalTtsServer local = new LocalTtsServer(server, executor, mp3);
            server.createContext("/api/v1/services/audio/tts/SpeechSynthesizer",
                    local::handleSynthesis);
            server.createContext("/audio", local::handleAudio);
            server.start();
            return local;
        }

        private void handleSynthesis(HttpExchange exchange) throws IOException {
            synthesisRequests++;
            exchange.getRequestBody().readAllBytes();
            String json = "{\"output\":{\"audio\":{\"url\":\"" + baseUrl + "/audio\"}}}";
            respond(exchange, 200, json.getBytes(StandardCharsets.UTF_8), "application/json");
        }

        private void handleAudio(HttpExchange exchange) throws IOException {
            audioDownloads++;
            respond(exchange, 200, mp3, "audio/mpeg");
        }

        private static void respond(HttpExchange exchange, int status, byte[] body,
                                    String contentType) throws IOException {
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(body);
                }
            }
            exchange.close();
        }

        private void close() {
            try {
                server.stop(0);
            } catch (Throwable ignored) {
                // already stopped
            }
            executor.shutdownNow();
        }
    }
}
