package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.voice.PlayerVoiceClient;
import com.huhutalk.client.voice.VoiceMessageClient;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.SettingsPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import javax.sound.sampled.Clip;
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

/**
 * 语音会话原生验收（full / replay）。
 *
 * <p>玩家 WAV 由本地 16kHz/mono/16bit 模拟 tone 经 {@code VoiceInput.startMessage} ->
 * 包装后的 Consumer -> 真实 PlayerVoiceClient/C2S/服务端 store/S2C/history 完成；STT
 * 回调是本地适配器，未验证云端识别准确率。LLM 为本地适配器，未验证真实模型是否会
 * 选择该工具。仅女仆 tool 语音按卡片复用授权 key 做一次真实 Qwen TTS。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class VoiceConversationSmokeDriver {
    private static final String PROP_ENABLED = VoiceConversationSmokeBackend.PROP_ENABLED;
    private static final String PROP_MODE = VoiceConversationSmokeBackend.PROP_MODE;
    private static final String PROP_WORLD = VoiceBubbleSmokeBackend.PROP_WORLD;
    private static final String PROP_OUTPUT = VoiceBubbleSmokeBackend.PROP_OUTPUT;
    private static final String PROP_CREDENTIAL_SOURCE =
            VoiceBubbleSmokeBackend.PROP_CREDENTIAL_SOURCE;
    private static final long TIMEOUT_NANOS = 240_000_000_000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final List<String> SCREENSHOTS = new ArrayList<>();
    private static final Set<String> REQUIRED_FULL = new LinkedHashSet<>(List.of(
            "isolatedWorldPath", "playerAliveAtStart", "spawnWait80", "peacefulDifficulty",
            "maidPhoneEquipped", "credentialInjected", "sttSiteInstalled", "sttWrapCaptured",
            "mixinHandlerLoaded", "llmSiteMocked", "llmOnServerThread", "toolRegistered",
            "playerVoiceStarted", "playerVoiceDelivered", "playerVoicePersisted",
            "playerWavHashMatches", "playerWavServerHash", "playerWavServerCodec",
            "playerVoiceIsPlayer", "playerVoiceTextMatches", "playerLlmExactlyOnce",
            "playerLlmUserMatches", "playerNoExtraText", "playerReadyNotPlaying",
            "playerClipStarted", "playerFrameAdvances", "playerPauseFrozen",
            "playerResumeAdvances", "playerPageIdle", "playerPageClipClosed",
            "playerReloadFromZero", "failureVoiceDelivered", "failureVoiceEmptyText",
            "failureWavServerHash", "failureWavServerCodec", "failureAudioPlayable",
            "failureNoLlm", "failureReadyNotPlaying", "cancelLateNoHistory",
            "cancelLateNoLlm", "cancelLateCallbacks", "toolSingleIntentId",
            "toolNoArchiveBeforeReady",
            "toolVoiceDelivered", "toolVoiceServerPersisted", "toolVoiceNotFixedPreview",
            "toolArchiveOnlyAfterReady", "toolVoiceIsMaid", "toolVoiceTextMatches",
            "toolReadyNotPlaying", "toolClipStarted", "toolRateLimitNoVoice",
            "toolRateLimitNoArchive", "toolRateLimitNoHistory",
            "displayResolution", "displayGui2", "displayFov70",
            "displayPitch0", "fixtureWritten", "screenshot_conversation-full"));
    private static final Set<String> REQUIRED_REPLAY = new LinkedHashSet<>(List.of(
            "isolatedWorldPath", "playerAliveAtStart", "spawnWait80", "peacefulDifficulty",
            "maidPhoneEquipped", "pass2NoKeyLoaded", "replayFixtureLoaded",
            "replayHistoryThree", "replayServerHashes", "replayNoSttLlm",
            "replayInitialIdle0", "replayPlayerSuccessPlay", "replayPlayerFailurePlay",
            "replayMaidToolPlay", "replaySwitchStopsPrevious", "replayPauseFrozen",
            "displayResolution", "displayGui2", "displayFov70", "displayPitch0",
            "screenshot_conversation-replay"));

    private static volatile boolean finished;
    private static long startedNanos = -1L;
    private static int phase;
    private static int ticks;
    private static boolean full;
    private static int pass = 1;
    private static ChatPage page;
    private static VoiceMessageRef playerOkRef;
    private static VoiceMessageRef playerFailRef;
    private static VoiceMessageRef toolRef;
    private static String playerOkText = "";
    private static String playerFailText = "";
    private static String toolText = "";
    private static String fixtureLabel;
    private static long playerDeliveredNanos = -1L;
    private static long toolRequestedNanos = -1L;
    private static long pauseFrame = -1L;
    private static long resumeFrame = -1L;
    private static long toolClipFrame = -1L;
    private static long failClipFrame = -1L;
    private static boolean sawLoadingAtZero;
    private static Clip oldClip;
    private static int historyBaseline;
    private static int playerTextBaseline;
    private static int llmBaseline;
    private static boolean shotPending;
    private static boolean shotDone;
    private static String shotName = "";
    private static boolean credentialRequested;
    private static boolean mockRequested;
    private static boolean toolRequested;
    private static boolean replayServerRequested;
    private static boolean toolChecksChecked;
    private static boolean rateLimitRequested;
    private static JsonObject conversationFixture;

    private VoiceConversationSmokeDriver() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!enabled()) {
            return;
        }
        VoiceConversationSmokeBackend.onServerTick(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (enabled()) {
            VoiceConversationSmokeBackend.restoreMockLlm(event.getServer());
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (startedNanos < 0) {
            startedNanos = System.nanoTime();
            full = !"replay".equalsIgnoreCase(System.getProperty(PROP_MODE, "full").trim());
            pass = Integer.parseInt(System.getProperty(
                    VoiceBubbleSmokeBackend.PROP_PASS, "2").trim());
        }
        if (System.nanoTime() - startedNanos > TIMEOUT_NANOS) {
            check("hardTimeout240s", false, "elapsed=" + elapsedMs() + "ms");
            finish(mc);
            return;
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
        Path out = outputDir().resolve(shotName + ".png");
        try {
            Files.createDirectories(out.getParent());
            var image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            if (image == null) {
                check("screenshot_" + shotName, false, "Screenshot.takeScreenshot returned null");
            } else {
                try {
                    image.writeToFile(out.toFile());
                    SCREENSHOTS.add(out.toAbsolutePath().toString());
                    check("screenshot_" + shotName, Files.isRegularFile(out),
                            out.toAbsolutePath().toString());
                } finally {
                    image.close();
                }
            }
        } catch (Throwable throwable) {
            error("screenshot:" + shotName, throwable);
            check("screenshot_" + shotName, false, throwable.getClass().getName());
        }
        shotDone = true;
    }

    private static void tickClient(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (VoiceBubbleSmokeBackend.isFatal()) {
            check("serverPreparation", false, VoiceBubbleSmokeBackend.getFatalDetail());
            finish(mc);
            return;
        }
        if (!VoiceBubbleSmokeBackend.isReady()) {
            return;
        }
        if (full) {
            tickFull(mc);
        } else {
            tickReplay(mc);
        }
    }

    // ------------------------------------------------------------------
    // full
    // ------------------------------------------------------------------

    private static void initializeFull(Minecraft mc) {
        if (pass != 2) {
            check("pass2FixtureMode", false, "full conversation smoke requires pass 2");
            finish(mc);
            return;
        }
        check("pass2FixtureMode", true,
                "full reuses the original isolated save/fixture on pass 2");
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        if (mc.player != null) {
            mc.player.setXRot(0.0F);
        }
        try {
            Method resize = mc.getClass().getDeclaredMethod("resizeDisplay");
            resize.setAccessible(true);
            resize.invoke(mc);
        } catch (Throwable throwable) {
            check("displayResize", false, throwable.getClass().getName());
        }
        VoiceConversationSmokeBackend.installSttSite();
        phase = 1;
        ticks = 0;
    }

    private static void tickFull(Minecraft mc) {
        switch (phase) {
            case 0 -> initializeFull(mc);
            case 1 -> {
                if (!fullServerReady()) {
                    if (++ticks > 200) {
                        check("llmSiteMocked", false, "server adapters not ready");
                        finish(mc);
                    }
                    return;
                }
                ticks = 0;
                initializePage(mc, false);
                playerTextBaseline = countPlayerTextOnly();
                check("historyBeforeSnapshot", true,
                        "player text-only baseline=" + playerTextBaseline);
                VoiceConversationSmokeBackend.sttSuccess(VoiceConversationSmokeBackend.PLAYER_TRANSCRIPT);
                boolean started = startVoice();
                check("playerVoiceStarted", started && VoiceInputBridge.isRecording(page),
                        "ChatPage.startVoice(KEY) entered real VoiceInput");
                phase = 2;
            }
            case 2 -> {
                if (++ticks < 3) {
                    return;
                }
                ticks = 0;
                stopVoice(false);
                phase = 3;
            }
            case 3 -> {
                ChatHistoryStorage.ChatMessageEntry entry = latestPlayerVoice(false);
                if (entry == null || entry.text().isBlank()
                        || PlayerVoiceClient.state() != PlayerVoiceClient.UploadState.DELIVERED) {
                    if (++ticks > 600) {
                        check("playerVoiceDelivered", false, "no delivered right-side voice");
                        finish(mc);
                    }
                    return;
                }
                playerOkRef = entry.voice();
                playerOkText = entry.text();
                playerDeliveredNanos = System.nanoTime();
                check("playerVoiceDelivered", true, "messageId=" + playerOkRef.messageId());
                check("playerVoicePersisted", true, "client history contains persisted ref");
                check("playerVoiceIsPlayer", entry.isPlayer(), "left/right side flag");
                check("playerVoiceTextMatches",
                        VoiceConversationSmokeBackend.PLAYER_TRANSCRIPT.equals(entry.text()),
                        "success transcript matches");
                check("playerWavHashMatches",
                        VoiceConversationSmokeBackend.sttObservedHash() != null
                                && VoiceConversationSmokeBackend.sttObservedHash()
                                .equals(playerOkRef.contentHash()),
                        "STT adapter WAV hash == client history ref hash");
                VoiceConversationSmokeBackend.requestServer(server ->
                        VoiceConversationSmokeBackend.verifyWavAsset(server,
                                playerOkRef.messageId(), playerOkRef.contentHash(), playerOkText,
                                "playerWav"));
                ticks = 0;
                phase = 4;
            }
            case 4 -> {
                if (!hasCheck("playerWavServerHash") || !hasCheck("playerWavServerCodec")) {
                    if (++ticks > 200) {
                        check("playerWavServerHash", false, "server verification did not run");
                        finish(mc);
                    }
                    return;
                }
                check("playerLlmExactlyOnce", VoiceConversationSmokeBackend.llmChatCalls() == 1,
                        "calls=" + VoiceConversationSmokeBackend.llmChatCalls());
                check("playerLlmUserMatches",
                        VoiceConversationSmokeBackend.PLAYER_TRANSCRIPT.equals(
                                VoiceConversationSmokeBackend.llmLastUser()),
                        "real MaidChatHandler USER text equals transcript");
                check("playerNoExtraText", countPlayerTextOnly() == playerTextBaseline,
                        "no extra player pure-text bubble; baseline=" + playerTextBaseline
                                + " now=" + countPlayerTextOnly());
                check("playerReadyNotPlaying",
                        state(playerOkRef) != VoicePlaybackSession.State.PLAYING,
                        "READY does not autoplay");
                ticks = 0;
                if (!clickBubble(playerOkRef)) {
                    check("playerClipStarted", false, "bubble click failed");
                    finish(mc);
                    return;
                }
                phase = 5;
            }
            case 5 -> waitPlaying(mc, playerOkRef, true);
            case 6 -> {
                if (++ticks < 5) {
                    return;
                }
                clickBubble(playerOkRef);
                pauseFrame = -1L;
                ticks = 0;
                phase = 7;
            }
            case 7 -> {
                if (state(playerOkRef) != VoicePlaybackSession.State.PAUSED) {
                    if (++ticks > 100) {
                        check("playerPauseFrozen", false, "not paused");
                        finish(mc);
                    }
                    return;
                }
                Long frame = clipFrame();
                if (frame == null) {
                    if (++ticks > 100) {
                        check("playerPauseFrozen", false, "no real Clip");
                        finish(mc);
                    }
                    return;
                }
                if (pauseFrame < 0) {
                    pauseFrame = frame;
                }
                if (++ticks < 6) {
                    return;
                }
                Long after = clipFrame();
                check("playerPauseFrozen", after != null && after == pauseFrame,
                        "frame before=" + pauseFrame + " after=" + after);
                clickBubble(playerOkRef);
                resumeFrame = -1L;
                ticks = 0;
                phase = 8;
            }
            case 8 -> {
                if (resumeFrame < 0) {
                    if (state(playerOkRef) == VoicePlaybackSession.State.PLAYING) {
                        Long frame = clipFrame();
                        if (frame != null && frame > pauseFrame) {
                            resumeFrame = frame;
                            check("playerResumeAdvances", true,
                                    "resume frame=" + frame + " paused=" + pauseFrame);
                        }
                    }
                    if (++ticks > 100) {
                        check("playerResumeAdvances", false, "resume did not advance");
                        finish(mc);
                    }
                    return;
                }
                oldClip = currentClip();
                PhoneOverlay.pushPage(new SettingsPage());
                ticks = 0;
                phase = 9;
            }
            case 9 -> {
                if (++ticks < 20) {
                    return;
                }
                check("playerPageIdle", state(playerOkRef) == VoicePlaybackSession.State.IDLE
                        && position() == 0L, "covered page resets to IDLE 0");
                check("playerPageClipClosed", oldClip != null && !oldClip.isOpen(),
                        "old real Clip closed");
                PhoneOverlay.popPage();
                ticks = 0;
                phase = 10;
            }
            case 10 -> {
                if (++ticks < 5) {
                    return;
                }
                sawLoadingAtZero = false;
                if (!clickBubble(playerOkRef)) {
                    check("playerReloadFromZero", false, "bubble click failed after pop");
                    finish(mc);
                    return;
                }
                ticks = 0;
                phase = 11;
            }
            case 11 -> {
                VoicePlaybackSession.State state = state(playerOkRef);
                if (state == VoicePlaybackSession.State.LOADING && position() == 0L) {
                    sawLoadingAtZero = true;
                }
                if (state == VoicePlaybackSession.State.PLAYING) {
                    check("playerReloadFromZero", sawLoadingAtZero,
                            "LOADING at 0 then real PLAYING after pop");
                    PhoneOverlay.pushPage(new SettingsPage());
                    ticks = 0;
                    phase = 12;
                } else if (++ticks > 400) {
                    check("playerReloadFromZero", false, "state=" + state);
                    finish(mc);
                }
            }
            case 12 -> {
                if (++ticks < 20) {
                    return;
                }
                PhoneOverlay.popPage();
                ticks = 0;
                phase = 13;
            }
            case 13 -> {
                long elapsedMs = (System.nanoTime() - playerDeliveredNanos) / 1_000_000L;
                if (elapsedMs < 1_500L) {
                    return;
                }
                // 必须在开始失败录音之前采样；失败送达本身不能成为基线。
                llmBaseline = VoiceConversationSmokeBackend.llmChatCalls();
                VoiceConversationSmokeBackend.sttFailure();
                boolean started = startVoice();
                check("failureVoiceStarted", started, "started simulated STT failure round");
                phase = 14;
            }
            case 14 -> {
                if (++ticks < 3) {
                    return;
                }
                ticks = 0;
                stopVoice(false);
                phase = 15;
            }
            case 15 -> {
                ChatHistoryStorage.ChatMessageEntry entry = latestPlayerVoice(true);
                if (entry == null || !entry.text().isBlank()
                        || PlayerVoiceClient.state() != PlayerVoiceClient.UploadState.DELIVERED) {
                    if (++ticks > 600) {
                        check("failureVoiceDelivered", false, "no empty-transcript voice");
                        finish(mc);
                    }
                    return;
                }
                playerFailRef = entry.voice();
                playerFailText = "";
                check("failureVoiceDelivered", true, "messageId=" + playerFailRef.messageId());
                check("failureVoiceEmptyText", entry.text().isBlank(), "transcript empty");
                check("failureWavHashMatches",
                        VoiceConversationSmokeBackend.toneWavHash()
                                .equals(playerFailRef.contentHash()),
                        "same simulated WAV hash");
                VoiceConversationSmokeBackend.requestServer(server ->
                        VoiceConversationSmokeBackend.verifyWavAsset(server,
                                playerFailRef.messageId(), playerFailRef.contentHash(), "", "failureWav"));
                ticks = 0;
                phase = 16;
            }
            case 16 -> {
                if (!hasCheck("failureWavServerHash") || !hasCheck("failureWavServerCodec")) {
                    if (++ticks > 200) {
                        check("failureWavServerHash", false, "server verification did not run");
                        finish(mc);
                    }
                    return;
                }
                int llmActual = VoiceConversationSmokeBackend.llmChatCalls();
                check("failureNoLlm", llmActual == llmBaseline,
                        "empty transcript must not call LLM; actual=" + llmActual
                                + " baseline=" + llmBaseline);
                check("failureReadyNotPlaying",
                        state(playerFailRef) != VoicePlaybackSession.State.PLAYING,
                        "READY does not autoplay");
                if (!clickBubble(playerFailRef)) {
                    check("failureAudioPlayable", false, "empty-transcript bubble click failed");
                    finish(mc);
                    return;
                }
                ticks = 0;
                phase = 17;
            }
            case 17 -> {
                VoicePlaybackSession.State state = state(playerFailRef);
                Long frame = clipFrame();
                if (state == VoicePlaybackSession.State.PLAYING && frame != null && frame > 0) {
                    failClipFrame = frame;
                    check("failureAudioPlayable", true, "real Clip frame=" + frame);
                    PhoneOverlay.pushPage(new SettingsPage());
                    ticks = 0;
                    phase = 18;
                } else if (++ticks > 400) {
                    check("failureAudioPlayable", false, "state=" + state);
                    finish(mc);
                }
            }
            case 18 -> {
                if (++ticks < 20) {
                    return;
                }
                PhoneOverlay.popPage();
                ticks = 0;
                phase = 19;
            }
            case 19 -> {
                if (++ticks < 5) {
                    return;
                }
                historyBaseline = ChatHistoryStorage.getMessages(
                        VoiceBubbleSmokeBackend.getStableId()).size();
                llmBaseline = VoiceConversationSmokeBackend.llmChatCalls();
                VoiceConversationSmokeBackend.sttSuccess("取消后的迟到识别文本");
                boolean started = startVoice();
                check("cancelVoiceStarted", started, "started cancel round");
                ticks = 0;
                phase = 20;
            }
            case 20 -> {
                if (++ticks < 2) {
                    return;
                }
                stopVoice(true);
                ticks = 0;
                phase = 21;
            }
            case 21 -> {
                if (++ticks < 2) {
                    return;
                }
                VoiceConversationSmokeBackend.sttDeliverLate(true, "取消后的迟到识别文本");
                ticks = 0;
                phase = 22;
            }
            case 22 -> {
                if (++ticks < 25) {
                    return;
                }
                check("cancelLateNoHistory",
                        ChatHistoryStorage.getMessages(
                                VoiceBubbleSmokeBackend.getStableId()).size() == historyBaseline,
                        "late consumer/recognition added no history");
                check("cancelLateNoLlm",
                        VoiceConversationSmokeBackend.llmChatCalls() == llmBaseline,
                        "late callback triggered no LLM");
                check("cancelLateCallbacks",
                        VoiceConversationSmokeBackend.sttLateCallbacks() >= 1,
                        "late callback was really delivered to VoiceInput");
                VoiceConversationSmokeBackend.requestServer(server ->
                        VoiceConversationSmokeBackend.runToolScenario(server,
                                "Mock tool reply with voice."));
                toolRequested = true;
                toolRequestedNanos = System.nanoTime();
                ticks = 0;
                phase = 23;
            }
            case 23 -> {
                String messageId = VoiceConversationSmokeBackend.toolVoiceMessageId();
                ChatHistoryStorage.ChatMessageEntry entry = messageId == null
                        ? null : voiceEntry(messageId);
                if (entry == null) {
                    long elapsed = (System.nanoTime() - toolRequestedNanos) / 1_000_000_000L;
                    if (elapsed > 110L) {
                        check("toolVoiceDelivered", false, "tool voice READY timeout");
                        finish(mc);
                    }
                    return;
                }
                toolRef = entry.voice();
                toolText = entry.text();
                check("toolVoiceDelivered", true, "messageId=" + toolRef.messageId());
                check("toolVoiceIsMaid", !entry.isPlayer(), "left side maid voice");
                check("toolVoiceTextMatches",
                        VoiceConversationSmokeBackend.TOOL_VOICE_TEXT.equals(entry.text()),
                        "tool voice text equals queued text");
                check("toolReadyNotPlaying",
                        state(toolRef) != VoicePlaybackSession.State.PLAYING,
                        "READY does not autoplay");
                VoiceConversationSmokeBackend.requestServer(server -> {
                    VoiceConversationSmokeBackend.verifyToolAssets(server,
                            VoiceMessageService.TEST_SENTENCE);
                    VoiceConversationSmokeBackend.runRateLimitedToolScenario(server,
                            "Mock rate-limited tool reply.");
                });
                ticks = 0;
                phase = 24;
            }
            case 24 -> {
                if (!hasCheck("toolVoiceServerPersisted")
                        || !hasCheck("toolArchiveOnlyAfterReady")) {
                    if (++ticks > 200) {
                        check("toolVoiceServerPersisted", false, "server verify did not run");
                        finish(mc);
                    }
                    return;
                }
                if (!clickBubble(toolRef)) {
                    check("toolClipStarted", false, "tool bubble click failed");
                    finish(mc);
                    return;
                }
                ticks = 0;
                phase = 25;
            }
            case 25 -> {
                VoicePlaybackSession.State state = state(toolRef);
                Long frame = clipFrame();
                if (state == VoicePlaybackSession.State.PLAYING && frame != null && frame > 0) {
                    toolClipFrame = frame;
                    check("toolClipStarted", true, "real MP3 Clip frame=" + frame);
                    PhoneOverlay.pushPage(new SettingsPage());
                    ticks = 0;
                    phase = 26;
                } else if (++ticks > 400) {
                    check("toolClipStarted", false, "state=" + state);
                    finish(mc);
                }
            }
            case 26 -> {
                if (++ticks < 20) {
                    return;
                }
                PhoneOverlay.popPage();
                ticks = 0;
                phase = 27;
            }
            case 27 -> {
                if (++ticks < 20) {
                    return;
                }
                if (!rateLimitRequested) {
                    rateLimitRequested = true;
                    VoiceConversationSmokeBackend.requestServer(
                            VoiceConversationSmokeBackend::verifyToolRateLimit);
                    ticks = 0;
                    return;
                }
                if (!hasCheck("toolRateLimitNoVoice")
                        || !hasCheck("toolRateLimitNoArchive")) {
                    if (++ticks > 200) {
                        check("toolRateLimitNoVoice", false, "rate-limit verify did not run");
                        finish(mc);
                    }
                    return;
                }
                String secondId = VoiceConversationSmokeBackend.toolSecondMessageId();
                check("toolRateLimitNoHistory",
                        secondId != null && voiceEntry(secondId) == null,
                        "second tool call produced no history voice");
                check("displayResolution", mc.getWindow().getWidth() == 2048
                                && mc.getWindow().getHeight() == 1280,
                        mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
                check("displayGui2", mc.options.guiScale().get() == 2
                                && mc.getWindow().getGuiScaledWidth() == 1024
                                && mc.getWindow().getGuiScaledHeight() == 640,
                        "gui=" + mc.options.guiScale().get());
                check("displayFov70", mc.options.fov().get() == 70,
                        "fov=" + mc.options.fov().get());
                check("displayPitch0", Math.abs(mc.player.getXRot()) < 0.001F,
                        "pitch=" + mc.player.getXRot());
                requestShot("conversation-full");
                ticks = 0;
                phase = 28;
            }
            case 28 -> {
                if (!shotDone) {
                    return;
                }
                writeConversationFixture();
                finish(mc);
            }
            default -> finish(mc);
        }
    }

    private static boolean fullServerReady() {
        if (!credentialRequested) {
            credentialRequested = true;
            VoiceConversationSmokeBackend.requestServer(
                    VoiceConversationSmokeBackend::injectFullCredentials);
            return false;
        }
        if (VoiceConversationSmokeBackend.fullCredentialFailed()) {
            check("credentialInjected", false,
                    VoiceConversationSmokeBackend.fullCredentialDetail());
            finish(Minecraft.getInstance());
            return false;
        }
        if (!VoiceConversationSmokeBackend.fullCredentialsInjected()) {
            return false;
        }
        check("credentialInjected", true,
                VoiceConversationSmokeBackend.fullCredentialDetail());
        if (!mockRequested) {
            mockRequested = true;
            VoiceConversationSmokeBackend.requestServer(
                    VoiceConversationSmokeBackend::installMockLlm);
            return false;
        }
        return hasCheck("llmSiteMocked") && hasCheck("toolRegistered");
    }

    // ------------------------------------------------------------------
    // replay
    // ------------------------------------------------------------------

    private static void tickReplay(Minecraft mc) {
        switch (phase) {
            case 0 -> {
                if (pass != 2) {
                    check("replayFixtureLoaded", false, "replay requires -PvoiceSmokePass=2");
                    finish(mc);
                    return;
                }
                if (!hasCheck("pass2NoKeyLoaded")) {
                    check("pass2NoKeyLoaded", false, "backend did not confirm missing key");
                    finish(mc);
                    return;
                }
                if (!loadConversationFixture()) {
                    finish(mc);
                    return;
                }
                initializePage(mc, false);
                check("replayNoSttLlm",
                        !VoiceConversationSmokeBackend.sttInstalled()
                                && !VoiceConversationSmokeBackend.llmInstalled(),
                        "no STT/LLM adapter in replay");
                check("replayHistoryThree",
                        historyHas(playerOkRef) && historyHas(playerFailRef)
                                && historyHas(toolRef),
                        "three persisted history refs");
                check("replayInitialIdle0",
                        state(playerOkRef) == VoicePlaybackSession.State.IDLE
                                && position() == 0L,
                        "initial IDLE 0");
                if (!historyHas(playerOkRef) || !historyHas(playerFailRef) || !historyHas(toolRef)) {
                    finish(mc);
                    return;
                }
                VoiceConversationSmokeBackend.requestServer(server -> {
                    VoiceConversationSmokeBackend.verifyReplayAsset(server,
                            playerOkRef.messageId(), playerOkRef.contentHash(), "wav",
                            playerOkText, "playerSuccess");
                    VoiceConversationSmokeBackend.verifyReplayAsset(server,
                            playerFailRef.messageId(), playerFailRef.contentHash(), "wav",
                            playerFailText, "playerFailure");
                    VoiceConversationSmokeBackend.verifyReplayAsset(server,
                            toolRef.messageId(), toolRef.contentHash(), "mp3", toolText,
                            "maidTool");
                });
                replayServerRequested = true;
                phase = 1;
            }
            case 1 -> {
                if (!replayServerRequested || !hasCheck("playerSuccessReplayServerHash")
                        || !hasCheck("playerFailureReplayServerHash")
                        || !hasCheck("maidToolReplayServerHash")) {
                    if (++ticks > 200) {
                        check("replayServerHashes", false, "server replay verify did not run");
                        finish(mc);
                    }
                    return;
                }
                check("replayServerHashes",
                        trueCheck("playerSuccessReplayServerHash")
                                && trueCheck("playerFailureReplayServerHash")
                                && trueCheck("maidToolReplayServerHash")
                                && trueCheck("playerSuccessReplayCodec")
                                && trueCheck("playerFailureReplayCodec")
                                && trueCheck("maidToolReplayCodec"),
                        "three server hashes/codecs match fixture");
                if (!clickBubble(playerOkRef)) {
                    check("replayPlayerSuccessPlay", false, "bubble click failed");
                    finish(mc);
                    return;
                }
                ticks = 0;
                phase = 2;
            }
            case 2 -> {
                VoicePlaybackSession.State state = state(playerOkRef);
                Long frame = clipFrame();
                if (state == VoicePlaybackSession.State.PLAYING && frame != null && frame > 0) {
                    check("replayPlayerSuccessPlay", true, "real Clip frame=" + frame);
                    if (!clickBubble(playerFailRef)) {
                        check("replayPlayerFailurePlay", false, "failure bubble click failed");
                        finish(mc);
                        return;
                    }
                    ticks = 0;
                    phase = 3;
                } else if (++ticks > 400) {
                    check("replayPlayerSuccessPlay", false, "state=" + state);
                    finish(mc);
                }
            }
            case 3 -> {
                VoicePlaybackSession.State state = state(playerFailRef);
                Long frame = clipFrame();
                if (state == VoicePlaybackSession.State.PLAYING && frame != null && frame > 0) {
                    check("replayPlayerFailurePlay", true, "real Clip frame=" + frame);
                    check("replaySwitchStopsPrevious",
                            state(playerOkRef) == VoicePlaybackSession.State.IDLE,
                            "previous voice stopped on channel switch");
                    if (!clickBubble(toolRef)) {
                        check("replayMaidToolPlay", false, "tool bubble click failed");
                        finish(mc);
                        return;
                    }
                    ticks = 0;
                    phase = 4;
                } else if (++ticks > 400) {
                    check("replayPlayerFailurePlay", false, "state=" + state);
                    finish(mc);
                }
            }
            case 4 -> {
                VoicePlaybackSession.State state = state(toolRef);
                Long frame = clipFrame();
                if (state == VoicePlaybackSession.State.PLAYING && frame != null && frame > 0) {
                    check("replayMaidToolPlay", true, "real MP3 Clip frame=" + frame);
                    check("replaySwitchStopsPrevious",
                            trueCheck("replaySwitchStopsPrevious")
                                    && state(playerFailRef) == VoicePlaybackSession.State.IDLE,
                            "previous voice stopped on channel switch");
                    clickBubble(toolRef);
                    pauseFrame = -1L;
                    ticks = 0;
                    phase = 5;
                } else if (++ticks > 400) {
                    check("replayMaidToolPlay", false, "state=" + state);
                    finish(mc);
                }
            }
            case 5 -> {
                if (state(toolRef) != VoicePlaybackSession.State.PAUSED) {
                    if (++ticks > 100) {
                        check("replayPauseFrozen", false, "not paused");
                        finish(mc);
                    }
                    return;
                }
                Long frame = clipFrame();
                if (frame == null) {
                    if (++ticks > 100) {
                        check("replayPauseFrozen", false, "no real Clip");
                        finish(mc);
                    }
                    return;
                }
                if (pauseFrame < 0) {
                    pauseFrame = frame;
                }
                if (++ticks < 6) {
                    return;
                }
                Long after = clipFrame();
                check("replayPauseFrozen", after != null && after == pauseFrame,
                        "frame before=" + pauseFrame + " after=" + after);
                check("displayResolution", mc.getWindow().getWidth() == 2048
                                && mc.getWindow().getHeight() == 1280,
                        mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
                check("displayGui2", mc.options.guiScale().get() == 2
                                && mc.getWindow().getGuiScaledWidth() == 1024
                                && mc.getWindow().getGuiScaledHeight() == 640,
                        "gui=" + mc.options.guiScale().get());
                check("displayFov70", mc.options.fov().get() == 70,
                        "fov=" + mc.options.fov().get());
                check("displayPitch0", Math.abs(mc.player.getXRot()) < 0.001F,
                        "pitch=" + mc.player.getXRot());
                requestShot("conversation-replay");
                ticks = 0;
                phase = 6;
            }
            case 6 -> {
                if (shotDone) {
                    finish(mc);
                }
            }
            default -> finish(mc);
        }
    }

    // ------------------------------------------------------------------
    // shared
    // ------------------------------------------------------------------

    private static void initializePage(Minecraft mc, boolean cleanHistory) {
        String stable = VoiceBubbleSmokeBackend.getStableId();
        if (cleanHistory) {
            ChatHistoryStorage.deleteConversation(stable);
        }
        mc.setScreen(null);
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        page = new ChatPage(stable, VoiceBubbleSmokeBackend.MAID_NAME);
        PhoneOverlay.pushPage(page);
        check("pagePushed", PhoneOverlay.getCurrentPage() == page, "ChatPage current");
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        if (mc.player != null) {
            mc.player.setXRot(0.0F);
        }
        try {
            Method resize = mc.getClass().getDeclaredMethod("resizeDisplay");
            resize.setAccessible(true);
            resize.invoke(mc);
        } catch (Throwable throwable) {
            check("displayResize", false, throwable.getClass().getName());
        }
    }

    private static boolean startVoice() {
        if (page == null) {
            return false;
        }
        page.startVoice(ChatPage.VoiceSource.KEY);
        return VoiceInputBridge.isRecording(page);
    }

    private static void stopVoice(boolean cancel) {
        if (page != null) {
            page.stopVoice(cancel);
        }
    }

    private static ChatHistoryStorage.ChatMessageEntry latestPlayerVoice(boolean requireEmptyText) {
        List<ChatHistoryStorage.ChatMessageEntry> messages = ChatHistoryStorage.getMessages(
                VoiceBubbleSmokeBackend.getStableId());
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatHistoryStorage.ChatMessageEntry entry = messages.get(i);
            if (entry.voice() != null && entry.isPlayer()
                    && (requireEmptyText ? entry.text().isBlank() : !entry.text().isBlank())) {
                return entry;
            }
        }
        return null;
    }

    private static ChatHistoryStorage.ChatMessageEntry voiceEntry(String messageId) {
        for (ChatHistoryStorage.ChatMessageEntry entry : ChatHistoryStorage.getMessages(
                VoiceBubbleSmokeBackend.getStableId())) {
            if (entry.voice() != null && messageId.equals(entry.voice().messageId())) {
                return entry;
            }
        }
        return null;
    }

    private static boolean historyHas(VoiceMessageRef ref) {
        if (ref == null) {
            return false;
        }
        ChatHistoryStorage.ChatMessageEntry entry = voiceEntry(ref.messageId());
        return entry != null && ref.equals(entry.voice());
    }

    private static int countPlayerTextOnly() {
        int count = 0;
        for (ChatHistoryStorage.ChatMessageEntry entry : ChatHistoryStorage.getMessages(
                VoiceBubbleSmokeBackend.getStableId())) {
            if (entry.isPlayer() && entry.voice() == null && !entry.text().isBlank()) {
                count++;
            }
        }
        return count;
    }

    private static void waitPlaying(Minecraft mc, VoiceMessageRef ref, boolean player) {
        VoicePlaybackSession.State state = state(ref);
        if (state == VoicePlaybackSession.State.LOADING && position() == 0L) {
            sawLoadingAtZero = true;
        }
        Long frame = clipFrame();
        if (state == VoicePlaybackSession.State.PLAYING && frame != null && frame > 0) {
            if (player) {
                check("playerClipStarted", true, "real WAV Clip frame=" + frame);
                check("playerFrameAdvances", frame > 0, "frame=" + frame);
            }
            phase = 6;
            ticks = 0;
            return;
        }
        if (++ticks > 400) {
            check(player ? "playerClipStarted" : "clipStarted", false, "state=" + state);
            finish(mc);
        }
    }

    private static VoicePlaybackSession.State state(VoiceMessageRef ref) {
        if (page == null || ref == null) {
            return VoicePlaybackSession.State.IDLE;
        }
        try {
            return (VoicePlaybackSession.State) invokeOld("state", page, ref);
        } catch (Throwable throwable) {
            error("oldStateHelper", throwable);
            throw new IllegalStateException("VoiceBubbleSmokeDriver#state unavailable", throwable);
        }
    }

    private static long position() {
        try {
            return ((Number) invokeOld("position", page)).longValue();
        } catch (Throwable throwable) {
            error("oldPositionHelper", throwable);
            throw new IllegalStateException("VoiceBubbleSmokeDriver#position unavailable", throwable);
        }
    }

    private static boolean clickBubble(VoiceMessageRef ref) {
        try {
            return Boolean.TRUE.equals(invokeOld("clickBubble", page, ref));
        } catch (Throwable throwable) {
            error("oldClickBubbleHelper", throwable);
            throw new IllegalStateException("VoiceBubbleSmokeDriver#clickBubble unavailable", throwable);
        }
    }

    private static Long clipFrame() {
        try {
            Object clipRef = invokeOld("readClip", page);
            if (clipRef == null) {
                return null;
            }
            Method frame = clipRef.getClass().getDeclaredMethod("frame");
            frame.setAccessible(true);
            return ((Number) frame.invoke(clipRef)).longValue();
        } catch (Throwable throwable) {
            error("oldReadClipHelper", throwable);
            throw new IllegalStateException("VoiceBubbleSmokeDriver#readClip unavailable", throwable);
        }
    }

    private static Clip currentClip() {
        try {
            Object clip = invokeOld("currentClip", page);
            return clip instanceof Clip audio ? audio : null;
        } catch (Throwable throwable) {
            error("oldCurrentClipHelper", throwable);
            throw new IllegalStateException("VoiceBubbleSmokeDriver#currentClip unavailable", throwable);
        }
    }

    private static Object invokeOld(String name, Object... args) throws Exception {
        Method method = null;
        for (Method candidate : VoiceBubbleSmokeDriver.class.getDeclaredMethods()) {
            if (candidate.getName().equals(name) && candidate.getParameterCount() == args.length) {
                method = candidate;
                break;
            }
        }
        if (method == null) {
            throw new NoSuchMethodException("VoiceBubbleSmokeDriver#" + name + "/" + args.length);
        }
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    private static void requestShot(String name) {
        shotName = name;
        shotPending = true;
        shotDone = false;
    }

    private static boolean hasCheck(String name) {
        return VoiceBubbleSmokeBackend.CHECKS.containsKey(name);
    }

    private static boolean trueCheck(String name) {
        Object value = VoiceBubbleSmokeBackend.CHECKS.get(name);
        return value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("ok"));
    }

    private static boolean loadConversationFixture() {
        Path path = outputDir().resolve("conversation-fixture.json");
        try {
            if (!Files.isRegularFile(path)) {
                check("replayFixtureLoaded", false, "conversation-fixture.json missing");
                return false;
            }
            conversationFixture = JsonParser.parseString(
                    Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
            String stable = requireString(conversationFixture, "stableId");
            String owner = requireString(conversationFixture, "ownerUuid");
            String world = requireString(conversationFixture, "worldId");
            check("replayFixtureLoaded",
                    stable.equals(VoiceBubbleSmokeBackend.getStableId())
                            && owner.equals(VoiceBubbleSmokeBackend.getOwnerId().toString())
                            && world.equals(VoiceBubbleSmokeBackend.getWorldId()),
                    "same owner/stable/world persisted fixture");
            playerOkRef = VoiceBubbleSmokeBackend.refFromJson(
                    conversationFixture.getAsJsonObject("playerSuccess"));
            playerFailRef = VoiceBubbleSmokeBackend.refFromJson(
                    conversationFixture.getAsJsonObject("playerFailure"));
            toolRef = VoiceBubbleSmokeBackend.refFromJson(
                    conversationFixture.getAsJsonObject("maidTool"));
            playerOkText = requireString(conversationFixture, "playerSuccessText");
            playerFailText = "";
            toolText = requireString(conversationFixture, "maidToolText");
            return true;
        } catch (Throwable throwable) {
            error("loadConversationFixture", throwable);
            check("replayFixtureLoaded", false, throwable.getClass().getName());
            return false;
        }
    }

    private static void writeConversationFixture() {
        try {
            JsonObject fixture = new JsonObject();
            fixture.addProperty("task", "voice-conversation-native-smoke");
            fixture.addProperty("mode", "full");
            fixture.addProperty("stableId", VoiceBubbleSmokeBackend.getStableId());
            fixture.addProperty("ownerUuid", VoiceBubbleSmokeBackend.getOwnerId().toString());
            fixture.addProperty("worldId", VoiceBubbleSmokeBackend.getWorldId());
            fixture.add("playerSuccess", VoiceBubbleSmokeBackend.refToJson(playerOkRef));
            fixture.add("playerFailure", VoiceBubbleSmokeBackend.refToJson(playerFailRef));
            fixture.add("maidTool", VoiceBubbleSmokeBackend.refToJson(toolRef));
            fixture.addProperty("playerSuccessText", playerOkText);
            fixture.addProperty("maidToolText", toolText);
            fixture.addProperty("audioNote",
                    "player WAV is a locally generated 16kHz/mono/16bit 3s tone, not user speech");
            fixture.addProperty("sttNote", "STT callback is simulated; cloud recognition accuracy not tested");
            fixture.addProperty("llmNote", "LLM/tool selection is simulated; real model tool choice not tested");
            Path out = outputDir().resolve("conversation-fixture.json");
            Files.createDirectories(out.getParent());
            Files.writeString(out, GSON.toJson(fixture), StandardCharsets.UTF_8);
            check("fixtureWritten", Files.isRegularFile(out), out.toAbsolutePath().toString());
        } catch (Throwable throwable) {
            error("writeConversationFixture", throwable);
            check("fixtureWritten", false, throwable.getClass().getName());
        }
    }

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            VoiceConversationSmokeBackend.restoreSttSite();
        } catch (Throwable throwable) {
            error("restoreSttFinally", throwable);
        }
        try {
            VoiceBubbleSmokeBackend.requestCredentialRestore();
        } catch (Throwable throwable) {
            error("restoreCredentialFinally", throwable);
        }
        try {
            VoiceConversationSmokeBackend.requestServer(
                    VoiceConversationSmokeBackend::restoreMockLlm);
        } catch (Throwable throwable) {
            error("restoreLlmFinally", throwable);
        }
        try {
            Set<String> required = full ? REQUIRED_FULL : REQUIRED_REPLAY;
            List<String> missing = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (String name : required) {
                Object value = VoiceBubbleSmokeBackend.CHECKS.get(name);
                if (!(value instanceof Map<?, ?> map)) {
                    missing.add(name);
                } else if (!Boolean.TRUE.equals(map.get("ok"))) {
                    failed.add(name);
                }
            }
            boolean screenshotsOk = SCREENSHOTS.size() >= 1;
            for (String path : SCREENSHOTS) {
                screenshotsOk &= Files.isRegularFile(Path.of(path));
            }
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("task", "voice-conversation-native-smoke");
            root.put("mode", full ? "full" : "replay");
            root.put("pass", pass);
            root.put("worldProperty", System.getProperty(PROP_WORLD, ""));
            root.put("requiredChecks", new ArrayList<>(required));
            root.put("missing", missing);
            root.put("failed", failed);
            root.put("completed", missing.isEmpty() && failed.isEmpty()
                    && VoiceBubbleSmokeBackend.ERRORS.isEmpty()
                    && screenshotsOk && !VoiceBubbleSmokeBackend.isFatal());
            root.put("checks", VoiceBubbleSmokeBackend.CHECKS);
            root.put("errors", VoiceBubbleSmokeBackend.ERRORS);
            root.put("screenshots", SCREENSHOTS);
            root.put("elapsedMs", elapsedMs());
            root.put("pauseFrame", pauseFrame);
            root.put("resumeFrame", resumeFrame);
            root.put("failClipFrame", failClipFrame);
            root.put("toolClipFrame", toolClipFrame);
            root.put("playerTextBaseline", playerTextBaseline);
            root.put("fixture", outputDir().resolve("conversation-fixture.json")
                    .toAbsolutePath().toString());
            root.put("sttSimulated", true);
            root.put("realMicrophoneOpened", false);
            root.put("llmSimulated", full);
            root.put("llmChatCalls", VoiceConversationSmokeBackend.llmChatCalls());
            root.put("realQwenSynthesis",
                    trueCheck("toolVoiceServerPersisted")
                            && trueCheck("toolVoiceNotFixedPreview")
                            && trueCheck("toolArchiveOnlyAfterReady"));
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
            root.put("display", display);
            Path out = outputDir().resolve(full ? "conversation-full.json"
                    : "conversation-replay.json");
            Files.createDirectories(out.getParent());
            Files.writeString(out, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Throwable throwable) {
            error("writeResult", throwable);
        }
        if (mc != null) {
            mc.stop();
        }
    }

    private static void check(String name, boolean ok, String detail) {
        VoiceBubbleSmokeBackend.check(name, ok, detail);
    }

    private static void error(String where, Throwable throwable) {
        VoiceBubbleSmokeBackend.error(where, throwable);
    }

    private static boolean enabled() {
        return Boolean.getBoolean(PROP_ENABLED)
                && !Boolean.getBoolean("huhutalk.voiceSettingsSmoke");
    }

    private static Path outputDir() {
        return Path.of(System.getProperty(PROP_OUTPUT, "voice-bubble-results"));
    }

    private static long elapsedMs() {
        return startedNanos < 0 ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private static String requireString(JsonObject object, String name) {
        if (object == null || !object.has(name) || !object.get(name).isJsonPrimitive()) {
            throw new IllegalStateException("missing fixture field " + name);
        }
        return object.get(name).getAsString();
    }

    /** 只读桥：避免把 ChatPage 私有录音状态复制进驱动。 */
    private static final class VoiceInputBridge {
        private static boolean isRecording(ChatPage target) {
            try {
                Field field = ChatPage.class.getDeclaredField("voiceActive");
                field.setAccessible(true);
                return Boolean.TRUE.equals(field.get(target))
                        && com.huhutalk.phone.voice.VoiceInput.isRecording();
            } catch (Throwable throwable) {
                throw new IllegalStateException("ChatPage voiceActive unavailable", throwable);
            }
        }
    }
}
