package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.VoiceMessageClient;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.SettingsPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.Entity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.lwjgl.glfw.GLFW;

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
 * 原生语音气泡验收驱动（仅 -PvoiceBubbleSmoke）。
 *
 * <p>pass1 通过真实 ChatPage 面板点击发起 SYNTHESIZE，走真实网络/服务端 store/S2C/
 * ChatHistoryStorage，并临时注入隔离 TLM aliyun key；pass2 不读取 key，只从同一存档
 * 和 fixture.json 回放。所有播放断言读取真实 JavaSound Clip 帧位置，不使用假 handle。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class VoiceBubbleSmokeDriver {
    private static final String PROP_ENABLED = VoiceBubbleSmokeBackend.PROP_ENABLED;
    private static final String PROP_WORLD = VoiceBubbleSmokeBackend.PROP_WORLD;
    private static final String PROP_OUTPUT = VoiceBubbleSmokeBackend.PROP_OUTPUT;
    private static final long TIMEOUT_NANOS = 240_000_000_000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final String[] SHOT_NAMES = {"01-ready", "02-paused", "03-playing"};
    private static final Set<String> PASS2_ONLY = new LinkedHashSet<>();
    static {
        PASS2_ONLY.add("pass2HistoryMatchesServer");
        PASS2_ONLY.add("pass2InitialPos0");
        PASS2_ONLY.add("pass2NoKeyLoaded");
        PASS2_ONLY.addAll(Set.of("pass2FixtureLoaded", "pass2StableReused", "pass2OwnerReused",
                "pass2WorldReused", "pass2GeneratedServerHash", "pass2ProbeServerHash", "pass2ProbeFixture"));
    }
    private static final Set<String> REQUIRED_CHECKS = new LinkedHashSet<>();
    static {
        REQUIRED_CHECKS.addAll(PASS2_ONLY);
        REQUIRED_CHECKS.add("isolatedWorldPath");
        REQUIRED_CHECKS.add("playerAliveAtStart");
        REQUIRED_CHECKS.add("spawnWait80");
        REQUIRED_CHECKS.add("peacefulDifficulty");
        REQUIRED_CHECKS.add("maidPhoneEquipped");
        REQUIRED_CHECKS.add("probeFixtureSaved");
        REQUIRED_CHECKS.add("probeHistorySecond");
        REQUIRED_CHECKS.add("displayResolution");
        REQUIRED_CHECKS.add("displayGui2");
        REQUIRED_CHECKS.add("displayFov70");
        REQUIRED_CHECKS.add("generationReady");
        REQUIRED_CHECKS.add("historyVoice");
        REQUIRED_CHECKS.add("readyNotPlaying");
        REQUIRED_CHECKS.add("outsideNoPlay");
        REQUIRED_CHECKS.add("avatarNoPlay");
        REQUIRED_CHECKS.add("timeNoPlay");
        REQUIRED_CHECKS.add("loadStateZero");
        REQUIRED_CHECKS.add("clipStarted");
        REQUIRED_CHECKS.add("frameAdvances");
        REQUIRED_CHECKS.add("pauseState");
        REQUIRED_CHECKS.add("pauseFrameFrozen");
        REQUIRED_CHECKS.add("resumeState");
        REQUIRED_CHECKS.add("resumeFrameAdvances");
        REQUIRED_CHECKS.add("naturalEndIdle");
        REQUIRED_CHECKS.add("switchChannel");
        REQUIRED_CHECKS.add("switchNoCrossTalk");
        REQUIRED_CHECKS.add("switchBackNoCrossTalk");
        REQUIRED_CHECKS.add("pageSwitchReset");
        REQUIRED_CHECKS.add("pageSwitchClipClosed");
        REQUIRED_CHECKS.add("reloadFromZero");
        REQUIRED_CHECKS.add("phoneHideReset");
        REQUIRED_CHECKS.add("cameraReset");
        REQUIRED_CHECKS.add("lateLoadNoPlay");
        REQUIRED_CHECKS.add("entityRemovalReadPlay");
        REQUIRED_CHECKS.add("ownerMismatchRejectedFast");
        REQUIRED_CHECKS.add("ownerMismatchNoHistory");
        REQUIRED_CHECKS.add("ownerRestored");
        REQUIRED_CHECKS.add("pass2HistoryMatchesServer");
        REQUIRED_CHECKS.add("pass2InitialPos0");
        REQUIRED_CHECKS.add("pass2NoKeyLoaded");
        for (String name : SHOT_NAMES) {
            REQUIRED_CHECKS.add("screenshot_" + name);
        }
    }

    private static final List<String> SCREENSHOTS = new ArrayList<>();
    private static volatile boolean finished = false;
    private static long clientStartedNanos = -1L;
    private static int phase = 0;
    private static int ticks = 0;
    /** case19 专用：确认手机不可见后已连续等待的完整 tick 数，避免隐藏与重开挤在同一 tick。 */
    private static int hiddenTicks = 0;
    private static int pass = 1;
    private static boolean shotPending = false;
    private static boolean shotDone = false;
    private static String shotName = "";
    private static ChatPage page;
    private static VoiceMessageRef generatedRef;
    private static VoiceMessageRef probeRef;
    private static double bubbleX;
    private static double bubbleY;
    private static boolean sawLoadingAtZero;
    private static long pauseFrame = -1L;
    private static long resumeFrame = -1L;
    private static Clip oldClip;
    private static int historyCountBeforeNegative;
    private static long ownerNegativeStartNanos;
    private static boolean pageSwitchStarted;
    private static boolean entityRemoved;

    private VoiceBubbleSmokeDriver() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        VoiceBubbleSmokeBackend.onServerTick(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (enabled()) {
            VoiceBubbleSmokeBackend.restoreCredentialsNow();
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        // conversation 模式只复用本驱动的 serverTick 准备与 serverStopping 凭据恢复；
        // 客户端状态机由 VoiceConversationSmokeDriver 独立执行。
        if (Boolean.getBoolean("huhutalk.voiceConversationSmoke")) {
            return;
        }
        if (!enabled() || finished) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (Boolean.getBoolean("huhutalk.voiceBubbleManual")) {
            if (VoiceBubbleSmokeBackend.isFatal()) {
                check("serverPreparation", false, VoiceBubbleSmokeBackend.getFatalDetail());
                pass = 2;
                finish(mc);
                return;
            }
            if (mc.player == null || mc.level == null || !VoiceBubbleSmokeBackend.isReady()) return;
            if (page == null) {
                pass = 2;
                initializeClient(mc);
                mc.player.setXRot(43.0F);
                VoiceBubbleManualProbe.install(mc, outputDir(), List.of(generatedRef, probeRef));
            }
            VoiceBubbleManualProbe.tick(mc);
            return;
        }
        if (clientStartedNanos < 0) {
            clientStartedNanos = System.nanoTime();
            pass = Integer.parseInt(System.getProperty(VoiceBubbleSmokeBackend.PROP_PASS, "1").trim());
        }
        if (System.nanoTime() - clientStartedNanos > TIMEOUT_NANOS) {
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
            check("screenshot_" + shotName, false, String.valueOf(throwable));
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
        switch (phase) {
            case 0 -> {
                initializeClient(mc);
                phase = 1;
            }
            case 1 -> {
                if (pass == 1) {
                    if (!credentialReady()) {
                        return;
                    }
                    if (VoiceBubbleSmokeBackend.credentialInjectionFailed()) {
                        check("credentialInjected", false,
                                VoiceBubbleSmokeBackend.credentialDetail());
                        finish(mc);
                        return;
                    }
                    check("credentialInjected", VoiceBubbleSmokeBackend.credentialsInjected(),
                            VoiceBubbleSmokeBackend.credentialDetail());
                } else {
                    check("pass2NoKeyLoaded", VoiceBubbleSmokeBackend.pass2NoKeyConfirmed()
                                    && !VoiceBubbleSmokeBackend.credentialEverInjected(),
                            "no credential request in pass2");
                    check("pass2HistoryMatchesServer", pass2HistoryMatches(),
                            "history refs match fixture/server hash");
                    PhoneVoicePlayer player = voicePlayer(page);
                    check("pass2InitialPos0", player != null && player.positionMillis() == 0L,
                            "initial player position");
                }
                if (++ticks < 5) {
                    return;
                }
                verifyDisplay(mc);
                ticks = 0;
                if (pass == 1) {
                    phase = 2;
                } else {
                    check("generationReady", true, "pass2 replay only; no synthesis");
                    check("historyVoice", pass2HistoryMatches(), "persisted history voice refs");
                    check("readyNotPlaying", state(page, generatedRef)
                                    != VoicePlaybackSession.State.PLAYING,
                            "pass2 initial state not PLAYING");
                    check("probeFixtureSaved", probeRef != null, "probe ref from pass1 fixture");
                    phase = 5;
                }
            }
            case 2 -> {
                boolean clicked = clickBottomPlus(page);
                check("openToolPanel", clicked, "clicked bottom attachment icon");
                phase = 3;
            }
            case 3 -> {
                boolean clicked = clickVoiceTool(page);
                check("clickVoiceTool", clicked, "clicked panel voice preview tile");
                phase = 4;
                ticks = 0;
            }
            case 4 -> waitGeneration(mc);
            case 5 -> {
                if (++ticks < 10) {
                    return;
                }
                if (pass == 1) {
                    clickBottomPlus(page); // 关闭工具面板，露出完整主场景
                }
                requestShot(SHOT_NAMES[0]);
                phase = 6;
            }
            case 6 -> {
                if (!shotDone) {
                    return;
                }
                verifyNonTriggers();
                if (!clickBubble(page, generatedRef)) {
                    check("bubbleClick", false, "generated bubble center not clickable");
                    finish(mc);
                    return;
                }
                check("bubbleClick", true, "clicked shared voice metrics center");
                phase = 7;
                ticks = 0;
            }
            case 7 -> waitPlaying(mc);
            case 8 -> {
                if (!shotDone) {
                    return;
                }
                clickBubble(page, generatedRef); // 播放 -> 暂停
                phase = 9;
                ticks = 0;
            }
            case 9 -> waitPaused(mc);
            case 10 -> {
                if (!shotDone) {
                    return;
                }
                clickBubble(page, generatedRef); // 暂停 -> 继续
                phase = 11;
                ticks = 0;
            }
            case 11 -> waitResumeAndNaturalEnd(mc);
            case 12 -> {
                check("naturalEndIdle", state(page, generatedRef)
                                == VoicePlaybackSession.State.IDLE
                                && position(page) == 0L,
                        "state/pos after natural end");
                if (!clickBubble(page, probeRef)) {
                    check("switchChannel", false, "probe bubble not clickable");
                    finish(mc);
                    return;
                }
                phase = 13;
                ticks = 0;
            }
            case 13 -> waitProbeThenSwitch();
            case 14 -> {
                // 先确认切回生成条后 probe 已停、生成条真实播放，再做切页覆盖测试。
                if (state(page, generatedRef) != VoicePlaybackSession.State.PLAYING) {
                    if (++ticks > 400) {
                        check("switchBackNoCrossTalk", false,
                                "generated state=" + state(page, generatedRef));
                        finish(mc);
                    }
                    return;
                }
                check("switchBackNoCrossTalk", state(page, probeRef)
                                == VoicePlaybackSession.State.IDLE,
                        "probe idle after switching back");
                oldClip = currentClip(page);
                PhoneOverlay.pushPage(new SettingsPage());
                pageSwitchStarted = true;
                phase = 15;
                ticks = 0;
            }
            case 15 -> {
                if (++ticks < 20) {
                    return;
                }
                check("pageSwitchReset", state(page, generatedRef) == VoicePlaybackSession.State.IDLE
                                && position(page) == 0L,
                        "state/pos after page covered");
                check("pageSwitchClipClosed", oldClip != null && !oldClip.isOpen(),
                        "old clip open=" + (oldClip != null && oldClip.isOpen()));
                PhoneOverlay.popPage();
                phase = 16;
                ticks = 0;
            }
            case 16 -> {
                if (++ticks < waitForPhoneInputTicks()) {
                    return;
                }
                sawLoadingAtZero = false;
                clickBubble(page, generatedRef);
                phase = 17;
                ticks = 0;
            }
            case 17 -> waitReloadFromZero(mc);
            case 18 -> {
                check("reloadFromZero", sawLoadingAtZero && state(page, generatedRef)
                                == VoicePlaybackSession.State.PLAYING,
                        "saw LOADING at pos0 then PLAYING");
                if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
                PhoneOverlay.toggle(); // 收起手机
                hiddenTicks = 0;
                phase = 19;
                ticks = 0;
            }
            case 19 -> {
                ticks++;
                if (PhoneOverlay.isVisible()) {
                    if (ticks < 60) {
                        return;
                    }
                    check("phoneHideReset", false, "still visible after " + ticks + " ticks");
                    PhoneOverlay.toggle();
                    phase = 20;
                    ticks = 0;
                    return;
                }
                if (++hiddenTicks < 2) {
                    return;
                }
                check("phoneHideReset", !PhoneOverlay.isVisible() && state(page, generatedRef)
                                == VoicePlaybackSession.State.IDLE
                                && position(page) == 0L,
                        "state/pos after " + hiddenTicks + " hidden ticks");
                PhoneOverlay.toggle();
                phase = 20;
                ticks = 0;
            }
            case 20 -> {
                if (++ticks < waitForPhoneInputTicks()) {
                    return;
                }
                clickBubble(page, generatedRef);
                phase = 21;
                ticks = 0;
            }
            case 21 -> waitPlayingForCamera(mc);
            case 22 -> {
                if (++ticks < 10) {
                    return;
                }
                check("cameraReset", state(page, generatedRef)
                                == VoicePlaybackSession.State.IDLE
                                && position(page) == 0L,
                        "state/pos after entering camera");
                try {
                    invokeDeclared(page, "exitCameraMode");
                } catch (Throwable throwable) {
                    error("exitCameraMode", throwable);
                }
                phase = 23;
                ticks = 0;
            }
            case 23 -> {
                if (++ticks < waitForPhoneInputTicks()) {
                    return;
                }
                // 加载期间立即切页，等待晚到网络/解码也不得 PLAYING。
                clickBubble(page, generatedRef);
                PhoneOverlay.pushPage(new SettingsPage());
                phase = 24;
                ticks = 0;
            }
            case 24 -> {
                if (++ticks < 40) {
                    return;
                }
                check("lateLoadNoPlay", state(page, generatedRef)
                                == VoicePlaybackSession.State.IDLE && position(page) == 0L,
                        "state after late load/page switch");
                PhoneOverlay.popPage();
                phase = 25;
                ticks = 0;
            }
            case 25 -> {
                if (++ticks < waitForPhoneInputTicks()) {
                    return;
                }
                if (voicePlayer(page) != null) {
                    voicePlayer(page).reset();
                }
                Entity entity = mc.level.getEntity(VoiceBubbleSmokeBackend.getMaidEntityId());
                if (entity != null) {
                    entity.discard();
                    entityRemoved = true;
                }
                check("clientMaidRemoved", entityRemoved, "client-side entity discarded");
                clickBubble(page, generatedRef);
                phase = 26;
                ticks = 0;
            }
            case 26 -> waitEntityRemovalRead(mc);
            case 27 -> {
                if (voicePlayer(page) != null) {
                    voicePlayer(page).reset();
                }
                VoiceBubbleSmokeBackend.requestOwnerMismatch();
                phase = 28;
                ticks = 0;
            }
            case 28 -> {
                if (!VoiceBubbleSmokeBackend.isOwnerMismatchActive()) {
                    return;
                }
                historyCountBeforeNegative = ChatHistoryStorage.getMessages(
                        VoiceBubbleSmokeBackend.getStableId()).size();
                clickBottomPlus(page);
                phase = 29;
            }
            case 29 -> {
                clickVoiceTool(page);
                ownerNegativeStartNanos = System.nanoTime();
                phase = 30;
                ticks = 0;
            }
            case 30 -> waitOwnerMismatchFailure(mc);
            case 31 -> {
                if (VoiceBubbleSmokeBackend.isOwnerMismatchActive()) {
                    return;
                }
                check("ownerRestored", VoiceBubbleSmokeBackend.CHECKS.containsKey("ownerRestoredBackend"),
                        "backend owner restored");
                finish(mc);
            }
            default -> finish(mc);
        }
    }

    private static void initializeClient(Minecraft mc) {
        mc.options.guiScale().set(2);
        mc.options.fov().set(70);
        try {
            Method resize = mc.getClass().getDeclaredMethod("resizeDisplay");
            resize.setAccessible(true);
            resize.invoke(mc);
        } catch (Throwable ignored) {
            // 选项已写入；若无此方法则以下 checks 直接暴露实际值。
        }
        String stable = VoiceBubbleSmokeBackend.getStableId();
        if (pass == 1) {
            ChatHistoryStorage.deleteConversation(stable);
            probeRef = VoiceBubbleSmokeBackend.refFromJson(VoiceBubbleSmokeBackend.probeRefJson());
            ChatHistoryStorage.appendVoice(stable, VoiceBubbleSmokeBackend.PROBE_TEXT, probeRef);
        } else {
            JsonObject fixture = VoiceBubbleSmokeBackend.getFixture();
            generatedRef = VoiceBubbleSmokeBackend.refFromJson(
                    fixture.getAsJsonObject("generated"));
            probeRef = VoiceBubbleSmokeBackend.refFromJson(fixture.getAsJsonObject("probe"));
            if (!pass2HistoryMatches()) {
                check("pass2HistoryMatchesServer", false, "persisted history missing or ref changed");
                throw new IllegalStateException("persisted voice history must not be reconstructed by the driver");
            }
        }
        check("probeHistorySecond", ChatHistoryStorage.hasVoiceMessage(
                ChatHistoryStorage.getMessages(stable), probeRef.messageId()),
                "probe message id=" + probeRef.messageId());
        mc.setScreen(null);
        if (Boolean.getBoolean("huhutalk.voiceBubblePhysicalClick")) {
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            mc.player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                    new net.minecraft.world.item.ItemStack(com.huhutalk.init.HuhuTalkItems.PHONE_SMART.get()));
            PhoneOverlay.onHolderTick();
            check("physicalPhone", PhoneOverlay.hasModelScreen(), "Pro phone model screen");
        }
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        page = new ChatPage(stable, VoiceBubbleSmokeBackend.MAID_NAME);
        PhoneOverlay.pushPage(page);
        check("pagePushed", PhoneOverlay.getCurrentPage() == page, "ChatPage current");
        if (pass == 1) {
            VoiceBubbleSmokeBackend.requestCredentialInjection();
        }
    }

    private static boolean credentialReady() {
        if (VoiceBubbleSmokeBackend.credentialInjectionFailed()) {
            check("credentialInjected", false, VoiceBubbleSmokeBackend.credentialDetail());
            return true;
        }
        return VoiceBubbleSmokeBackend.credentialsInjected();
    }

    private static void verifyDisplay(Minecraft mc) {
        int scaledW = mc.getWindow().getGuiScaledWidth();
        int scaledH = mc.getWindow().getGuiScaledHeight();
        check("displayResolution", mc.getWindow().getWidth() == 2048
                        && mc.getWindow().getHeight() == 1280,
                mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
        check("displayGui2", mc.options.guiScale().get() == 2
                        && scaledW == 1024 && scaledH == 640,
                "guiOption=" + mc.options.guiScale().get()
                        + " scaled=" + scaledW + "x" + scaledH);
        check("displayFov70", mc.options.fov().get() == 70,
                "fov=" + mc.options.fov().get());
    }

    private static void waitGeneration(Minecraft mc) {
        ticks++;
        VoiceMessageClient.GenerationState state = VoiceMessageClient.generationState();
        if (state == VoiceMessageClient.GenerationState.READY) {
            if (VoiceBubbleSmokeBackend.credentialsInjected()) {
                VoiceBubbleSmokeBackend.requestCredentialRestore();
                return;
            }
            generatedRef = findGeneratedRef();
            if (generatedRef == null) {
                check("generationReady", false, "READY without history voice entry");
                finish(mc);
                return;
            }
            check("generationReady", true, "messageId=" + generatedRef.messageId());
            check("historyVoice", ChatHistoryStorage.hasVoiceMessage(
                    ChatHistoryStorage.getMessages(VoiceBubbleSmokeBackend.getStableId()),
                    generatedRef.messageId()), "history entry present");
            check("readyNotPlaying", state(page, generatedRef)
                            != VoicePlaybackSession.State.PLAYING,
                    "state after READY");
            if (pass == 1) {
                writeFixture();
            }
            check("manifestReady", Files.isRegularFile(fixturePath()), fixturePath().toString());
            phase = 5;
            ticks = 0;
            return;
        }
        if (state == VoiceMessageClient.GenerationState.FAILED) {
            check("generationReady", false, "error=" + VoiceMessageClient.generationError());
            finish(mc);
            return;
        }
        if (ticks > 2400) {
            check("generationReady", false, "timed out after " + ticks + " ticks");
            finish(mc);
        }
    }

    private static void verifyNonTriggers() {
        int[] box = bubbleBox(page, generatedRef);
        if (box == null) {
            check("outsideNoPlay", false, "bubble metrics unavailable");
            return;
        }
        int w = phoneW(page);
        int avatar;
        try {
            avatar = (int) fieldValue(page, "AVATAR");
        } catch (Throwable throwable) {
            error("avatarField", throwable);
            throw new IllegalStateException("avatar coordinate field unavailable");
        }
        page.mouseClicked(w - 1, box[1] + box[3] / 2, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        check("outsideNoPlay", state(page, generatedRef) == VoicePlaybackSession.State.IDLE,
                "outside click state=" + state(page, generatedRef));
        page.mouseClicked(2 + avatar / 2.0, box[1] + box[3] / 2.0,
                GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        check("avatarNoPlay", state(page, generatedRef) == VoicePlaybackSession.State.IDLE,
                "avatar click state=" + state(page, generatedRef));
        page.mouseClicked(w / 2.0, box[1] - 2.0, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        check("timeNoPlay", state(page, generatedRef) == VoicePlaybackSession.State.IDLE,
                "time click state=" + state(page, generatedRef));
    }

    private static void waitPlaying(Minecraft mc) {
        ticks++;
        VoicePlaybackSession.State state = state(page, generatedRef);
        if (state == VoicePlaybackSession.State.LOADING && position(page) == 0L) {
            sawLoadingAtZero = true;
        }
        if (state == VoicePlaybackSession.State.PLAYING) {
            ClipRef clip = readClip(page);
            if (clip != null && clip.frame() > 0 && clip.running()) {
                check("loadStateZero", sawLoadingAtZero, "LOADING observed at position 0");
                check("clipStarted", true, "clip frame=" + clip.frame());
                check("frameAdvances", clip.frame() > 0, "real Clip frame advanced");
                requestShot(SHOT_NAMES[2]);
                phase = 8;
            }
        }
        if (ticks > 400) {
            check("loadStateZero", false, "no PLAYING/frame after " + ticks + " ticks");
            check("clipStarted", false, "state=" + state);
            finish(mc);
        }
    }

    private static void waitPaused(Minecraft mc) {
        ticks++;
        if (state(page, generatedRef) != VoicePlaybackSession.State.PAUSED) {
            if (ticks > 100) {
                check("pauseState", false, "state=" + state(page, generatedRef));
                finish(mc);
            }
            return;
        }
        ClipRef clip = readClip(page);
        if (clip == null) {
            if (ticks > 100) {
                check("pauseState", false, "no real Clip while paused");
                finish(mc);
            }
            return;
        }
        if (pauseFrame < 0) {
            pauseFrame = clip.frame();
        }
        if (ticks < 10) {
            return;
        }
        ClipRef after = readClip(page);
        boolean frozen = after != null && after.frame() == pauseFrame;
        check("pauseState", true, "state PAUSED");
        check("pauseFrameFrozen", frozen, "frame before=" + pauseFrame
                + " after=" + (after == null ? -1 : after.frame()));
        requestShot(SHOT_NAMES[1]);
        phase = 10;
    }

    private static void waitResumeAndNaturalEnd(Minecraft mc) {
        ticks++;
        VoicePlaybackSession.State state = state(page, generatedRef);
        if (resumeFrame < 0) {
            if (state == VoicePlaybackSession.State.PLAYING) {
                ClipRef clip = readClip(page);
                if (clip != null && clip.running() && clip.frame() > pauseFrame) {
                    resumeFrame = clip.frame();
                    check("resumeState", true, "state PLAYING after resume");
                    check("resumeFrameAdvances", resumeFrame > pauseFrame,
                            "resume frame=" + resumeFrame + " paused=" + pauseFrame);
                }
            }
            if (ticks > 100) {
                check("resumeState", false, "state=" + state);
                finish(mc);
            }
            return;
        }
        long maxTicks = Math.max(200L, generatedRef.durationMillis() / 50L + 600L);
        if (state == VoicePlaybackSession.State.IDLE && position(page) == 0L) {
            phase = 12;
            ticks = 0;
            return;
        }
        if (ticks > maxTicks) {
            check("naturalEndIdle", false, "state=" + state + " pos=" + position(page));
            finish(mc);
        }
    }

    private static void waitProbeThenSwitch() {
        ticks++;
        VoicePlaybackSession.State probeState = state(page, probeRef);
        if (probeState == VoicePlaybackSession.State.PLAYING) {
            ClipRef clip = readClip(page);
            if (clip != null && clip.frame() > 0) {
                check("switchChannel", true, "probe messageId=" + probeRef.messageId());
                check("switchNoCrossTalk", state(page, generatedRef)
                                == VoicePlaybackSession.State.IDLE,
                        "generated idle while probe plays");
                clickBubble(page, generatedRef);
                phase = 14;
                ticks = 0;
            }
        }
        if (ticks > 400) {
            check("switchChannel", false, "probe state=" + probeState);
            finish(Minecraft.getInstance());
        }
    }

    private static void waitReloadFromZero(Minecraft mc) {
        ticks++;
        VoicePlaybackSession.State state = state(page, generatedRef);
        if (state == VoicePlaybackSession.State.LOADING && position(page) == 0L) {
            sawLoadingAtZero = true;
        }
        if (state == VoicePlaybackSession.State.PLAYING) {
            phase = 18;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            check("reloadFromZero", false, "state=" + state);
            finish(mc);
        }
    }

    private static void waitPlayingForCamera(Minecraft mc) {
        ticks++;
        if (state(page, generatedRef) == VoicePlaybackSession.State.PLAYING) {
            try {
                invokeDeclared(page, "enterCameraMode");
            } catch (Throwable throwable) {
                error("enterCameraMode", throwable);
            }
            phase = 22;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            check("cameraReset", false, "never reached PLAYING before camera");
            finish(mc);
        }
    }

    private static void waitEntityRemovalRead(Minecraft mc) {
        ticks++;
        VoicePlaybackSession.State state = state(page, generatedRef);
        if (state == VoicePlaybackSession.State.PLAYING) {
            ClipRef clip = readClip(page);
            if (clip != null && clip.frame() > 0) {
                check("entityRemovalReadPlay", entityRemoved,
                        "client entity removed, server READ/PLAY succeeded");
                phase = 27;
                ticks = 0;
            }
        }
        if (ticks > 400) {
            check("entityRemovalReadPlay", false, "state=" + state);
            finish(mc);
        }
    }

    private static void waitOwnerMismatchFailure(Minecraft mc) {
        ticks++;
        VoiceMessageClient.GenerationState state = VoiceMessageClient.generationState();
        if (state == VoiceMessageClient.GenerationState.FAILED) {
            long elapsed = (System.nanoTime() - ownerNegativeStartNanos) / 1_000_000L;
            String error = String.valueOf(VoiceMessageClient.generationError());
            check("ownerMismatchRejectedFast", elapsed < 15_000L
                            && error.contains("NO_PERMISSION"),
                    "elapsed=" + elapsed + "ms error=" + error);
            int after = ChatHistoryStorage.getMessages(
                    VoiceBubbleSmokeBackend.getStableId()).size();
            check("ownerMismatchNoHistory", after == historyCountBeforeNegative,
                    "history before=" + historyCountBeforeNegative + " after=" + after);
            VoiceBubbleSmokeBackend.requestOwnerRestore();
            phase = 31;
            ticks = 0;
            return;
        }
        if (ticks > 400) {
            check("ownerMismatchRejectedFast", false,
                    "state=" + state + " error=" + VoiceMessageClient.generationError());
            VoiceBubbleSmokeBackend.requestOwnerRestore();
            finish(mc);
        }
    }

    private static VoiceMessageRef findGeneratedRef() {
        for (ChatHistoryStorage.ChatMessageEntry entry : ChatHistoryStorage.getMessages(
                VoiceBubbleSmokeBackend.getStableId())) {
            if (entry.voice() != null
                    && !entry.voice().messageId().equals(probeRef.messageId())) {
                return entry.voice();
            }
        }
        return null;
    }

    private static boolean pass2HistoryMatches() {
        JsonObject fixture = VoiceBubbleSmokeBackend.getFixture();
        if (fixture == null) {
            return false;
        }
        VoiceMessageRef generated = VoiceBubbleSmokeBackend.refFromJson(
                fixture.getAsJsonObject("generated"));
        VoiceMessageRef probe = VoiceBubbleSmokeBackend.refFromJson(
                fixture.getAsJsonObject("probe"));
        return historyRefMatches(generated) && historyRefMatches(probe);
    }

    private static boolean historyRefMatches(VoiceMessageRef ref) {
        for (ChatHistoryStorage.ChatMessageEntry entry : ChatHistoryStorage.getMessages(
                VoiceBubbleSmokeBackend.getStableId())) {
            if (entry.voice() != null && entry.voice().messageId().equals(ref.messageId())) {
                return entry.voice().equals(ref);
            }
        }
        return false;
    }

    private static void writeFixture() {
        JsonObject fixture = new JsonObject();
        fixture.addProperty("task", "voice-bubble-native-smoke");
        fixture.addProperty("stableId", VoiceBubbleSmokeBackend.getStableId());
        fixture.addProperty("ownerUuid", VoiceBubbleSmokeBackend.getOwnerId().toString());
        fixture.addProperty("worldId", VoiceBubbleSmokeBackend.getWorldId());
        fixture.add("generated", VoiceBubbleSmokeBackend.refToJson(generatedRef));
        fixture.add("probe", VoiceBubbleSmokeBackend.probeRefJson());
        fixture.addProperty("probeNote",
                "probe.mp3 is an existing runtime sample, not a new cloud synthesis");
        try {
            Files.createDirectories(outputDir());
            Files.writeString(fixturePath(), GSON.toJson(fixture), StandardCharsets.UTF_8);
        } catch (Throwable throwable) {
            error("writeFixture", throwable);
            check("manifestReady", false, String.valueOf(throwable));
        }
    }

    private static Path fixturePath() {
        return outputDir().resolve("fixture.json");
    }

    private static int[] bubbleBox(ChatPage target, VoiceMessageRef ref) {
        try {
            @SuppressWarnings("unchecked")
            List<Object> messages = (List<Object>) fieldValue(target, "messages");
            int index = -1;
            for (int i = 0; i < messages.size(); i++) {
                Object voice = invokeDeclared(messages.get(i), "voice");
                if (voice instanceof VoiceMessageRef value && value.messageId().equals(ref.messageId())) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                return null;
            }
            int w = phoneW(target);
            int msgBottom = (int) invokeDeclared(target, "inputTop", 0) - 2;
            int scroll = (int) fieldValue(target, "scrollOffset");
            int[] groups = (int[]) invokeDeclared(target, "computeGroupStart");
            int y = msgBottom - 4 + scroll;
            var font = Minecraft.getInstance().font;
            for (int i = messages.size() - 1; i >= index; i--) {
                Object message = messages.get(i);
                if (i == index) {
                    Object box = invokeDeclared(target, "voiceBubbleMetrics", font, 0, y, w, message);
                    return new int[]{
                            (int) invokeDeclared(box, "left"),
                            (int) invokeDeclared(box, "top"),
                            (int) invokeDeclared(box, "width"),
                            (int) invokeDeclared(box, "height")};
                }
                y -= (int) invokeDeclared(target, "bubbleHeight", font, message, w,
                        groups[i] == i) + 4;
            }
        } catch (Throwable throwable) {
            error("bubbleBox", throwable);
        }
        return null;
    }

    private static int waitForPhoneInputTicks() {
        // Overlay input consumes clicks during page and container animations.
        return Boolean.getBoolean("huhutalk.voiceBubbleCheckOverlayHit") ? 20 : 5;
    }

    private static boolean clickBubble(ChatPage target, VoiceMessageRef ref) {
        int[] box = bubbleBox(target, ref);
        if (box == null) {
            return false;
        }
        bubbleX = box[0] + box[2] / 2.0;
        bubbleY = box[1] + box[3] / 2.0;
        if (Boolean.getBoolean("huhutalk.voiceBubbleCheckOverlayHit")) {
            try {
                var statusBar = PhoneOverlay.class.getDeclaredField("STATUSBAR_H");
                statusBar.setAccessible(true);
                double y = bubbleY + PhoneText.px(statusBar.getInt(null));
                if (Boolean.getBoolean("huhutalk.voiceBubblePhysicalClick")) {
                    float width = PhoneOverlay.getPhoneWidth();
                    float height = (int) screenField("phoneTotalHeight").get(null);
                    if (width <= 0 || height <= 0) return false;
                    screenField("cursorNX").setFloat(null, (float) (bubbleX / width));
                    screenField("cursorNY").setFloat(null, (float) (y / height));
                    PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
                    PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
                    return true;
                }
                return PhoneOverlay.handlePhoneLocalMouse(bubbleX, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
            } catch (ReflectiveOperationException failure) {
                error("overlayVoiceClick", failure);
                return false;
            }
        }
        return target.mouseClicked(bubbleX, bubbleY, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
    }

    private static Field screenField(String name) throws ReflectiveOperationException {
        var field = PhoneOverlay.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static boolean clickBottomPlus(ChatPage target) {
        int w = phoneW(target);
        int h = phoneH(target);
        return target.mouseClicked(4.5 * w / 5.0, h - 1.0,
                GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
    }

    private static boolean clickVoiceTool(ChatPage target) {
        try {
            int pTop = (int) invokeDeclared(target, "panelTop", 0);
            int tile = (int) invokeDeclared(target, "toolTile");
            int gap = PhoneText.px(6);
            int x = PhoneText.px(8) + tile + gap + tile / 2;
            int y = pTop + PhoneText.px(6) + tile / 2;
            return target.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        } catch (Throwable throwable) {
            error("clickVoiceTool", throwable);
            return false;
        }
    }

    private static int phoneW(ChatPage target) {
        try {
            return (int) invokeDeclared(target, "phoneW");
        } catch (Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }

    private static int phoneH(ChatPage target) {
        try {
            return (int) invokeDeclared(target, "phoneH");
        } catch (Throwable throwable) {
            throw new IllegalStateException(throwable);
        }
    }

    private static PhoneVoicePlayer voicePlayer(ChatPage target) {
        try {
            return (PhoneVoicePlayer) fieldValue(target, "voicePlayer");
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static VoicePlaybackSession.State state(ChatPage target, VoiceMessageRef ref) {
        PhoneVoicePlayer player = voicePlayer(target);
        return player == null ? VoicePlaybackSession.State.IDLE : player.stateFor(ref);
    }

    private static long position(ChatPage target) {
        PhoneVoicePlayer player = voicePlayer(target);
        return player == null ? 0L : player.positionMillis();
    }

    private static Clip currentClip(ChatPage target) {
        ClipRef clip = readClip(target);
        return clip == null ? null : clip.clip();
    }

    private static ClipRef readClip(ChatPage target) {
        try {
            PhoneVoicePlayer player = voicePlayer(target);
            if (player == null) {
                return null;
            }
            Object session = fieldValue(player, "session");
            Object handle = fieldValue(session, "handle");
            if (handle == null) {
                return null;
            }
            Object clip = fieldValue(handle, "clip");
            if (!(clip instanceof Clip audio)) {
                return null;
            }
            return new ClipRef(audio, audio.getLongFramePosition(), audio.isRunning(),
                    audio.isOpen());
        } catch (Throwable throwable) {
            return null;
        }
    }

    private record ClipRef(Clip clip, long frame, boolean running, boolean open) {
    }

    private static void requestShot(String name) {
        shotName = name;
        shotPending = true;
        shotDone = false;
    }

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            VoiceBubbleSmokeBackend.requestCredentialRestore();
        } catch (Throwable throwable) {
            error("restoreCredentialsFinally", throwable);
        }
        try {
            List<String> missing = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (String name : REQUIRED_CHECKS) {
                if (pass == 1 && PASS2_ONLY.contains(name)) {
                    continue;
                }
                Object value = VoiceBubbleSmokeBackend.CHECKS.get(name);
                if (!(value instanceof Map<?, ?> map)) {
                    missing.add(name);
                } else if (!Boolean.TRUE.equals(map.get("ok"))) {
                    failed.add(name);
                }
            }
            boolean screenshotsOk = SCREENSHOTS.size() >= SHOT_NAMES.length;
            for (String path : SCREENSHOTS) {
                screenshotsOk &= Files.isRegularFile(Path.of(path));
            }
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("task", "voice-bubble-native-smoke");
            root.put("pass", pass);
            root.put("worldProperty", System.getProperty(PROP_WORLD, ""));
            root.put("requiredChecks", new ArrayList<>(REQUIRED_CHECKS));
            root.put("missing", missing);
            root.put("failed", failed);
            root.put("completed", missing.isEmpty() && failed.isEmpty()
                    && VoiceBubbleSmokeBackend.ERRORS.isEmpty()
                    && VoiceBubbleSmokeBackend.allChecksOk()
                    && screenshotsOk
                    && !VoiceBubbleSmokeBackend.isFatal());
            root.put("checks", VoiceBubbleSmokeBackend.CHECKS);
            root.put("errors", VoiceBubbleSmokeBackend.ERRORS);
            root.put("screenshots", SCREENSHOTS);
            root.put("manifest", fixturePath().toAbsolutePath().toString());
            root.put("manifestExists", Files.isRegularFile(fixturePath()));
            root.put("elapsedMs", elapsedMs());
            root.put("playerState", page == null ? "no-page"
                    : state(page, generatedRef).name());
            root.put("playerPositionMillis", page == null ? -1L : position(page));
            root.put("pauseFrame", pauseFrame);
            root.put("resumeFrame", resumeFrame);
            root.put("probeNote",
                    "probe.mp3 is an existing runtime sample, not a new cloud synthesis");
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
            Path out = outputDir().resolve("result-pass-" + pass + ".json");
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
        return clientStartedNanos < 0 ? 0L : (System.nanoTime() - clientStartedNanos) / 1_000_000L;
    }

    private static Object invokeDeclared(Object target, String name, Object... args) throws Exception {
        Method method = findMethod(target.getClass(), name, args.length);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private static Method findMethod(Class<?> type, String name, int parameters)
            throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name)
                        && method.getParameterCount() == parameters) {
                    return method;
                }
            }
        }
        throw new NoSuchMethodException(type.getName() + "#" + name + "/" + parameters);
    }

    private static Object fieldValue(Object target, String name) throws Exception {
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
}
