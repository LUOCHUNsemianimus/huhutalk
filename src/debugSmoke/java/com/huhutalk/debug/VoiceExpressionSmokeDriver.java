package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.VoiceAssetStore;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.core.voice.VoiceMp3Info;
import com.huhutalk.core.voice.VoiceSettingsStore;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MaidVoiceSettingsPage;
import com.huhutalk.phone.pages.VoicePlatformSettingsPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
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
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 独立表达验收：真实平台/女仆页面保存默认场景，真实用户音色三组合成，
 * 真实 VoiceMessageService 组合链路与页面试听缓存/播放器。
 *
 * <p>只在 debugSmoke 源集；不启动麦克风、不创建/克隆音色、不写 TLM key。
 * 结果写入 {@code huhutalk.voiceExpressionSmokeOutput}，不覆盖旧语音验收目录。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class VoiceExpressionSmokeDriver {

    private static final String PROP_ENABLED = "huhutalk.voiceExpressionSmoke";
    private static final String PROP_OUTPUT = "huhutalk.voiceExpressionSmokeOutput";
    private static final String USER_VOICE =
            "qwen-audio-3.1-tts-flash-bailian-e9f2f8fb4e814a658b72a64ed79ecdce";
    private static final String PLATFORM_SCENE = "语速稍慢，语气温柔，像在耳边轻声解释。";
    private static final String MAID_SCENE = "用中文轻声安慰主人，语速稍慢。";
    private static final String CHANGED_SCENE = "用更慢的语速轻声说，带一点担心。";
    private static final String NORMAL_TEXT = "主人，今天辛苦了。";
    private static final String TAGGED_TEXT = "[whispers]主人，今天辛苦了。[sighing]";
    private static final String SCENE_TEXT = "主人，今天辛苦了。";
    private static final String SCENE_INSTRUCTION = "用中文轻声安慰主人，语速稍慢。";
    private static final long TIMEOUT_NANOS = 600_000_000_000L;
    private static final int CLOUD_WAIT_TICKS = 7_200;
    private static final int UI_WAIT_TICKS = 2_000;
    private static final int SHOT_SETTLE_TICKS = 15;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final List<String> SCREENSHOTS = new ArrayList<>();
    private static final Map<String, Object> PREVIEW_RESULTS = new LinkedHashMap<>();
    private static final Set<String> REQUIRED = new LinkedHashSet<>(List.of(
            "backendReady", "credentialInjected",
            "displayResolution", "displayGui2", "displayFov70", "displayPitch0",
            "peacefulSurvival",
            "platformPage", "platformSnapshot", "platformInstructionSavedUi",
            "platformInstructionStore", "screenshot_01-platform-expression",
            "maidPage", "maidInstructionSavedUi", "maidInstructionStore",
            "maidResolvePersonal", "maidRestoreInherited", "maidPersonalSavedAgain",
            "screenshot_02-maid-expression",
            "previewNormalOk", "previewTaggedOk", "previewSceneOk",
            "messageChainReady", "messageChainTextPreserved",
            "messageChainInstructionNotInText",
            "previewUiClipAdvances", "previewUiPause", "previewUiResume",
            "previewUiCacheKeyStable", "previewUiInstructionKeyChanged",
            "previewUiClipClosed", "restoreStore"));

    private enum Phase {
        WAIT_BACKEND, INJECT_CREDENTIALS, WAIT_CREDENTIALS,
        OPEN_PLATFORM, WAIT_PLATFORM, CAPTURE_STORE, WAIT_CAPTURE,
        SAVE_PLATFORM, WAIT_PLATFORM_SAVE, PLATFORM_STORE_CHECK, WAIT_PLATFORM_STORE,
        SHOT_PLATFORM, WAIT_SHOT_PLATFORM,
        OPEN_MAID, WAIT_MAID, SAVE_MAID, WAIT_MAID_SAVE, MAID_STORE_CHECK,
        WAIT_MAID_STORE, RESTORE_MAID, WAIT_MAID_RESTORE, RESAVE_MAID,
        WAIT_MAID_RESAVE, SHOT_MAID, WAIT_SHOT_MAID,
        PREVIEW_NORMAL, WAIT_PREVIEW_NORMAL, PREVIEW_TAGGED, WAIT_PREVIEW_TAGGED,
        PREVIEW_SCENE, WAIT_PREVIEW_SCENE,
        MESSAGE_CHAIN, WAIT_MESSAGE_CHAIN,
        UI_PREVIEW, WAIT_UI_PLAYING, UI_PAUSE, WAIT_UI_PAUSED, UI_RESUME,
        WAIT_UI_RESUME, UI_CHANGED, WAIT_UI_CHANGED, UI_CLOSE, WAIT_UI_CLOSE,
        RESTORE, WAIT_RESTORE, FINISH
    }

    private static Phase phase = Phase.WAIT_BACKEND;
    private static boolean finished;
    private static long startedNanos = -1L;
    private static int ticks;
    private static Phase lastLogged;
    private static boolean shotPending;
    private static boolean shotDone;
    private static int shotTicks;
    private static String shotName = "";

    private static VoicePlatformSettingsPage platformPage;
    private static MaidVoiceSettingsPage maidPage;
    private static String stableId = "";
    private static String maidName = VoiceBubbleSmokeBackend.MAID_NAME;

    private static volatile boolean storeCaptured;
    private static volatile boolean storeRestoreDone;
    private static volatile String oldGlobalVoice = "";
    private static volatile String oldGlobalInstruction = "";
    private static volatile String oldMaidVoice = "";
    private static volatile String oldMaidInstruction = "";

    private static volatile boolean serverTaskDone;
    private static volatile boolean previewDone;
    private static volatile String previewError = "";
    private static volatile byte[] previewBytes = new byte[0];
    private static String previewResultName = "";
    private static volatile boolean messageDone;
    private static volatile String messageStatus = "";
    private static volatile String messageText = "";
    private static volatile String messageRef = "";

    private static String uiCacheKey = "";
    private static String uiChangedKey = "";
    private static long uiFirstFrame = -1L;
    private static long uiPauseFrame = -1L;
    private static Clip uiClip;

    private VoiceExpressionSmokeDriver() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (enabled()) {
            VoiceSettingsSmokeBackend.onServerTick(event.getServer());
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!enabled()) {
            return;
        }
        try {
            restoreStore(event.getServer());
        } catch (Throwable throwable) {
            error("restoreStoreOnStopping", throwable);
        }
        restoreCredentials();
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled() || finished) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (startedNanos < 0) {
            startedNanos = System.nanoTime();
        }
        if (shotPending) {
            shotTicks++;
        }
        if (phase != lastLogged) {
            lastLogged = phase;
        }
        if (System.nanoTime() - startedNanos > TIMEOUT_NANOS) {
            check("hardTimeout600s", false, "elapsed=" + elapsedMs() + "ms");
            finish(mc);
            return;
        }
        try {
            tick(mc);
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
        if (shotTicks < SHOT_SETTLE_TICKS || pageTransitionActive()) {
            return;
        }
        shotPending = false;
        Minecraft mc = Minecraft.getInstance();
        Path out = outputDir().resolve(shotName + ".png");
        try {
            Files.createDirectories(out.getParent());
            var image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            if (image == null) {
                check("screenshot_" + shotName, false, "takeScreenshot returned null");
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

    private static void tick(Minecraft mc) {
        switch (phase) {
            case WAIT_BACKEND -> waitBackend(mc);
            case INJECT_CREDENTIALS -> injectCredentials(mc);
            case WAIT_CREDENTIALS -> waitCredentials(mc);
            case OPEN_PLATFORM -> openPlatform(mc);
            case WAIT_PLATFORM -> waitPlatform(mc);
            case CAPTURE_STORE -> captureStore();
            case WAIT_CAPTURE -> waitServerTask(mc, "captureStore", Phase.SAVE_PLATFORM);
            case SAVE_PLATFORM -> savePlatform(mc);
            case WAIT_PLATFORM_SAVE -> waitPlatformSave(mc);
            case PLATFORM_STORE_CHECK -> checkPlatformStore();
            case WAIT_PLATFORM_STORE -> waitServerTask(mc, "platformStoreCheck",
                    Phase.SHOT_PLATFORM);
            case SHOT_PLATFORM -> shotPlatform();
            case WAIT_SHOT_PLATFORM -> waitShot(mc, "screenshot_01-platform-expression",
                    Phase.OPEN_MAID);
            case OPEN_MAID -> openMaid();
            case WAIT_MAID -> waitMaid(mc);
            case SAVE_MAID -> saveMaid(mc);
            case WAIT_MAID_SAVE -> waitMaidSave(mc);
            case MAID_STORE_CHECK -> checkMaidStore();
            case WAIT_MAID_STORE -> waitServerTask(mc, "maidStoreCheck", Phase.RESTORE_MAID);
            case RESTORE_MAID -> restoreMaid(mc);
            case WAIT_MAID_RESTORE -> waitMaidRestore(mc);
            case RESAVE_MAID -> resaveMaid(mc);
            case WAIT_MAID_RESAVE -> waitMaidResave(mc);
            case SHOT_MAID -> shotMaid();
            case WAIT_SHOT_MAID -> waitShot(mc, "screenshot_02-maid-expression",
                    Phase.PREVIEW_NORMAL);
            case PREVIEW_NORMAL -> startPreview(mc, "normal", NORMAL_TEXT, "", Phase.WAIT_PREVIEW_NORMAL);
            case WAIT_PREVIEW_NORMAL -> waitPreview(mc, "normal", Phase.PREVIEW_TAGGED);
            case PREVIEW_TAGGED -> startPreview(mc, "tagged", TAGGED_TEXT, "",
                    Phase.WAIT_PREVIEW_TAGGED);
            case WAIT_PREVIEW_TAGGED -> waitPreview(mc, "tagged", Phase.PREVIEW_SCENE);
            case PREVIEW_SCENE -> startPreview(mc, "scene", SCENE_TEXT, SCENE_INSTRUCTION,
                    Phase.WAIT_PREVIEW_SCENE);
            case WAIT_PREVIEW_SCENE -> waitPreview(mc, "scene", Phase.MESSAGE_CHAIN);
            case MESSAGE_CHAIN -> startMessageChain();
            case WAIT_MESSAGE_CHAIN -> waitMessageChain(mc);
            case UI_PREVIEW -> uiPreview(mc);
            case WAIT_UI_PLAYING -> waitUiPlaying(mc);
            case UI_PAUSE -> uiPause(mc);
            case WAIT_UI_PAUSED -> waitUiPaused(mc);
            case UI_RESUME -> uiResume(mc);
            case WAIT_UI_RESUME -> uiResume(mc);
            case UI_CHANGED -> uiChanged(mc);
            case WAIT_UI_CHANGED -> waitUiChanged(mc);
            case UI_CLOSE -> uiClose(mc);
            case WAIT_UI_CLOSE -> waitUiClose(mc);
            case RESTORE -> requestRestore();
            case WAIT_RESTORE -> waitRestore(mc);
            case FINISH -> finish(mc);
        }
    }

    private static void waitBackend(Minecraft mc) {
        if (VoiceBubbleSmokeBackend.isFatal()) {
            check("backendReady", false, VoiceBubbleSmokeBackend.getFatalDetail());
            finish(mc);
            return;
        }
        if (!VoiceBubbleSmokeBackend.isReady()) {
            if (++ticks > 400) {
                check("backendReady", false, "server prepare did not become ready");
                finish(mc);
            }
            return;
        }
        check("backendReady", true, "isolated server prepare ready");
        stableId = VoiceBubbleSmokeBackend.getStableId();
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
        check("displayResolution",
                mc.getWindow().getWidth() == 2048 && mc.getWindow().getHeight() == 1280,
                mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
        check("displayGui2", mc.options.guiScale().get() == 2,
                "guiScale=" + mc.options.guiScale().get());
        check("displayFov70", mc.options.fov().get() == 70, "fov=" + mc.options.fov().get());
        check("displayPitch0", mc.player != null && mc.player.getXRot() == 0.0F,
                "pitch=" + (mc.player == null ? "null" : mc.player.getXRot()));
        check("peacefulSurvival", mc.level != null && mc.player != null
                        && mc.level.getDifficulty() == Difficulty.PEACEFUL
                        && mc.gameMode != null
                        && mc.gameMode.getPlayerMode() == GameType.SURVIVAL,
                "difficulty=" + (mc.level == null ? "null" : mc.level.getDifficulty())
                        + " mode=" + (mc.gameMode == null ? "null" : mc.gameMode.getPlayerMode()));
        mc.setScreen(null);
        ticks = 0;
        phase = Phase.INJECT_CREDENTIALS;
    }

    private static void injectCredentials(Minecraft mc) {
        VoiceSettingsSmokeBackend.requestServer(
                VoiceConversationSmokeBackend::injectFullCredentials);
        ticks = 0;
        phase = Phase.WAIT_CREDENTIALS;
    }

    private static void waitCredentials(Minecraft mc) {
        if (!VoiceConversationSmokeBackend.fullCredentialsInjected()
                && !VoiceConversationSmokeBackend.fullCredentialFailed()) {
            if (++ticks > 300) {
                check("credentialInjected", false, "credential injection timed out");
                finish(mc);
            }
            return;
        }
        boolean injected = VoiceConversationSmokeBackend.fullCredentialsInjected();
        check("credentialInjected", injected,
                "detail=" + VoiceConversationSmokeBackend.fullCredentialDetail());
        if (!injected) {
            finish(mc);
            return;
        }
        ticks = 0;
        phase = Phase.OPEN_PLATFORM;
    }

    private static void openPlatform(Minecraft mc) {
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        platformPage = new VoicePlatformSettingsPage();
        PhoneOverlay.pushPage(platformPage);
        ticks = 0;
        phase = Phase.WAIT_PLATFORM;
    }

    private static void waitPlatform(Minecraft mc) {
        if (!snapshotLoaded(platformPage)) {
            if (++ticks > 500) {
                check("platformSnapshot", false, "platform snapshot did not load");
                finish(mc);
            }
            return;
        }
        check("platformPage", PhoneOverlay.getCurrentPage() == platformPage,
                "platform page current");
        check("platformSnapshot", snapshot(platformPage) != null
                        && snapshot(platformPage).canEditPlatform(),
                "snapshot loaded; permission=" + (snapshot(platformPage) != null
                        && snapshot(platformPage).canEditPlatform()));
        ticks = 0;
        phase = Phase.CAPTURE_STORE;
    }

    private static void captureStore() {
        requestServerTask(server -> {
            VoiceSettingsStore store = VoiceSettingsSmokeBackend.newStore(server);
            oldGlobalInstruction = store.snapshot().defaultInstruction();
            String fallbackVoice = store.snapshot().defaultVoiceId();
            oldGlobalVoice = rawGlobalVoice(fallbackVoice);
            oldMaidVoice = store.maidVoice(VoiceBubbleSmokeBackend.getOwnerId().toString(),
                    stableId);
            oldMaidInstruction = store.maidInstruction(
                    VoiceBubbleSmokeBackend.getOwnerId().toString(), stableId);
            storeCaptured = true;
            check("storeCaptured", true, "isolated store baseline captured");
        });
        ticks = 0;
        phase = Phase.WAIT_CAPTURE;
    }

    private static void savePlatform(Minecraft mc) {
        setAreaValue(field(platformPage, "defaultInstructionInput"), PLATFORM_SCENE);
        Object layout = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(layout, "saveY"));
        ticks = 0;
        phase = Phase.WAIT_PLATFORM_SAVE;
    }

    private static void waitPlatformSave(Minecraft mc) {
        if (boolField(platformPage, "busy")) {
            if (++ticks > UI_WAIT_TICKS) {
                check("platformInstructionSavedUi", false, "platform save busy timeout");
                finish(mc);
            }
            return;
        }
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        boolean ok = snap != null && PLATFORM_SCENE.equals(snap.defaultInstruction());
        check("platformInstructionSavedUi", ok,
                "snapshot=" + (snap == null ? "null" : snap.defaultInstruction()));
        if (!ok) {
            finish(mc);
            return;
        }
        ticks = 0;
        phase = Phase.PLATFORM_STORE_CHECK;
    }

    private static void checkPlatformStore() {
        requestServerTask(server -> {
            VoiceSettingsStore store = VoiceSettingsSmokeBackend.newStore(server);
            check("platformInstructionStore",
                    PLATFORM_SCENE.equals(store.snapshot().defaultInstruction()),
                    "fresh store defaultInstruction matches UI save");
        });
        ticks = 0;
        phase = Phase.WAIT_PLATFORM_STORE;
    }

    private static void shotPlatform() {
        Object layout = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(layout, "defaultInstructionLabelY"),
                intField(layout, "previewButtonY") + PhoneText.px(22));
        requestShot("01-platform-expression");
        ticks = 0;
        phase = Phase.WAIT_SHOT_PLATFORM;
    }

    private static void openMaid() {
        maidPage = new MaidVoiceSettingsPage(stableId, maidName);
        PhoneOverlay.pushPage(maidPage);
        ticks = 0;
        phase = Phase.WAIT_MAID;
    }

    private static void waitMaid(Minecraft mc) {
        if (!snapshotLoaded(maidPage)) {
            if (++ticks > 500) {
                check("maidPage", false, "maid snapshot did not load");
                finish(mc);
            }
            return;
        }
        check("maidPage", PhoneOverlay.getCurrentPage() == maidPage,
                "maid voice page current");
        ticks = 0;
        phase = Phase.SAVE_MAID;
    }

    private static void saveMaid(Minecraft mc) {
        setInputValue(field(maidPage, "voiceInput"), USER_VOICE);
        setAreaValue(field(maidPage, "instructionInput"), MAID_SCENE);
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "saveY"));
        ticks = 0;
        phase = Phase.WAIT_MAID_SAVE;
    }

    private static void waitMaidSave(Minecraft mc) {
        if (boolField(maidPage, "busy")) {
            if (++ticks > UI_WAIT_TICKS) {
                check("maidInstructionSavedUi", false, "maid save busy timeout");
                finish(mc);
            }
            return;
        }
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        boolean ok = snap != null && USER_VOICE.equals(snap.maidVoiceId())
                && MAID_SCENE.equals(snap.maidInstruction());
        check("maidInstructionSavedUi", ok,
                "voice=" + (snap == null ? "null" : snap.maidVoiceId())
                        + " instruction=" + (snap == null ? "null" : snap.maidInstruction()));
        if (!ok) {
            finish(mc);
            return;
        }
        ticks = 0;
        phase = Phase.MAID_STORE_CHECK;
    }

    private static void checkMaidStore() {
        requestServerTask(server -> {
            VoiceSettingsStore store = VoiceSettingsSmokeBackend.newStore(server);
            String owner = VoiceBubbleSmokeBackend.getOwnerId().toString();
            check("maidInstructionStore",
                    USER_VOICE.equals(store.maidVoice(owner, stableId))
                            && MAID_SCENE.equals(store.maidInstruction(owner, stableId)),
                    "fresh store maid voice+instruction match UI save");
            check("maidResolvePersonal",
                    MAID_SCENE.equals(store.resolveInstruction(owner, stableId)),
                    "personal instruction wins over global");
        });
        ticks = 0;
        phase = Phase.WAIT_MAID_STORE;
    }

    private static void restoreMaid(Minecraft mc) {
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "restoreY"));
        ticks = 0;
        phase = Phase.WAIT_MAID_RESTORE;
    }

    private static void waitMaidRestore(Minecraft mc) {
        if (boolField(maidPage, "busy")) {
            if (++ticks > UI_WAIT_TICKS) {
                check("maidRestoreInherited", false, "maid restore busy timeout");
                finish(mc);
            }
            return;
        }
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        boolean ok = snap != null && snap.maidVoiceId().isEmpty()
                && snap.maidInstruction().isEmpty()
                && snap.effectiveInstruction().equals(snap.defaultInstruction());
        check("maidRestoreInherited", ok,
                "restore cleared both and effective=global default");
        if (!ok) {
            finish(mc);
            return;
        }
        ticks = 0;
        phase = Phase.RESAVE_MAID;
    }

    private static void resaveMaid(Minecraft mc) {
        setInputValue(field(maidPage, "voiceInput"), USER_VOICE);
        setAreaValue(field(maidPage, "instructionInput"), MAID_SCENE);
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "saveY"));
        ticks = 0;
        phase = Phase.WAIT_MAID_RESAVE;
    }

    private static void waitMaidResave(Minecraft mc) {
        if (boolField(maidPage, "busy")) {
            if (++ticks > UI_WAIT_TICKS) {
                check("maidPersonalSavedAgain", false, "maid resave busy timeout");
                finish(mc);
            }
            return;
        }
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        boolean ok = snap != null && USER_VOICE.equals(snap.maidVoiceId())
                && MAID_SCENE.equals(snap.maidInstruction());
        check("maidPersonalSavedAgain", ok, "personal voice+scene saved after inherit");
        if (!ok) {
            finish(mc);
            return;
        }
        ticks = 0;
        phase = Phase.SHOT_MAID;
    }

    private static void shotMaid() {
        Object layout = layout(maidPage);
        scrollLogicalRangeIntoView(maidPage,
                intField(layout, "instructionLabelY"),
                intField(layout, "playY") + PhoneText.px(22));
        requestShot("02-maid-expression");
        ticks = 0;
        phase = Phase.WAIT_SHOT_MAID;
    }

    private static void startPreview(Minecraft mc, String name, String text,
                                     String instruction, Phase next) {
        previewResultName = name;
        previewDone = false;
        previewError = "";
        previewBytes = new byte[0];
        VoiceSettingsClient.preview(stableId, USER_VOICE, text, instruction)
                .whenComplete((reply, failure) -> {
                    if (failure != null) {
                        previewError = codeOf(failure);
                    } else if (reply == null) {
                        previewError = "IO";
                    } else if (reply.error() != null) {
                        previewError = reply.error().name();
                    } else {
                        previewBytes = reply.previewBytes();
                    }
                    previewDone = true;
                });
        ticks = 0;
        phase = next;
    }

    private static void waitPreview(Minecraft mc, String name, Phase next) {
        if (!previewDone) {
            if (++ticks > CLOUD_WAIT_TICKS) {
                previewError = "TIMEOUT";
                previewDone = true;
            }
            return;
        }
        byte[] bytes = previewBytes;
        boolean ok = previewError.isEmpty() && bytes.length > 0;
        String hash = "";
        long duration = 0L;
        if (ok) {
            try {
                VoiceMp3Info info = VoiceMp3Info.parse(bytes);
                duration = info.durationMillis();
                hash = VoiceUploadProtocol.sha256Hex(bytes);
                Path file = outputDir().resolve(name + ".mp3");
                Files.createDirectories(file.getParent());
                Files.write(file, bytes);
                ok = Files.isRegularFile(file) && bytes.length <= 2 * 1024 * 1024
                        && duration > 0L && hash.length() == 64;
            } catch (Throwable throwable) {
                error("preview:" + name, throwable);
                ok = false;
            }
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("file", name + ".mp3");
        entry.put("voiceId", USER_VOICE);
        entry.put("size", bytes.length);
        entry.put("hash", hash);
        entry.put("durationMillis", duration);
        entry.put("error", previewError);
        PREVIEW_RESULTS.put(name, entry);
        check("preview" + capitalize(name) + "Ok", ok,
                "size=" + bytes.length + " hash=" + hash + " duration=" + duration
                        + " error=" + previewError);
        ticks = 0;
        phase = next;
    }

    private static void startMessageChain() {
        messageDone = false;
        messageStatus = "";
        messageText = "";
        messageRef = "";
        VoiceSettingsSmokeBackend.requestServer(server -> {
            var player = VoiceSettingsSmokeBackend.owner(server);
            String messageId = "expr-" + UUID.randomUUID();
            VoiceMessageService.synthesizeMessage(player, stableId, messageId,
                    TAGGED_TEXT, SCENE_INSTRUCTION, response -> {
                        if (response.status() == VoiceProtocol.Status.ERROR) {
                            messageDone = true;
                            messageStatus = "ERROR:" + response.error();
                            check("messageChainReady", false, messageStatus);
                            return;
                        }
                        if (response.status() != VoiceProtocol.Status.READY) {
                            return;
                        }
                        messageDone = true;
                        messageStatus = "READY";
                        messageText = response.text();
                        VoiceMessageRef voiceRef = response.ref();
                        messageRef = voiceRef == null ? "" : voiceRef.messageId();
                        boolean stored = false;
                        try {
                            Path storePath = server.getWorldPath(LevelResource.ROOT)
                                    .resolve("data").resolve("huhutalk_voice");
                            var asset = new VoiceAssetStore(storePath).read(
                                    VoiceBubbleSmokeBackend.getOwnerId(), stableId,
                                    response.messageId());
                            stored = TAGGED_TEXT.equals(asset.message().text());
                        } catch (Throwable throwable) {
                            error("messageChainStoreRead", throwable);
                        }
                        check("messageChainReady", true, "READY " + messageRef);
                        check("messageChainTextPreserved",
                                TAGGED_TEXT.equals(response.text()) && stored,
                                "response/store text equals tagged text");
                        check("messageChainInstructionNotInText",
                                !response.text().contains(SCENE_INSTRUCTION)
                                        && !response.text().contains(MAID_SCENE),
                                "instruction is not part of stored text");
                    });
        });
        ticks = 0;
        phase = Phase.WAIT_MESSAGE_CHAIN;
    }

    private static void waitMessageChain(Minecraft mc) {
        if (!messageDone) {
            if (++ticks > CLOUD_WAIT_TICKS) {
                check("messageChainReady", false, "message chain timeout");
                finish(mc);
            }
            return;
        }
        if (!"READY".equals(messageStatus)) {
            check("messageChainReady", false, messageStatus);
            check("messageChainTextPreserved", false, messageStatus);
            check("messageChainInstructionNotInText", false, messageStatus);
        }
        ticks = 0;
        phase = Phase.UI_PREVIEW;
    }

    private static void uiPreview(Minecraft mc) {
        setInputValue(field(maidPage, "previewText"), TAGGED_TEXT);
        setAreaValue(field(maidPage, "instructionInput"), SCENE_INSTRUCTION);
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "playY"));
        uiFirstFrame = -1L;
        ticks = 0;
        phase = Phase.WAIT_UI_PLAYING;
    }

    private static void waitUiPlaying(Minecraft mc) {
        String state = playerState(maidPage);
        Long frame = clipFrameMillis(maidPage);
        if ("PLAYING".equals(state) && frame != null && frame >= 0) {
            if (uiFirstFrame < 0) {
                uiFirstFrame = frame;
                ticks = 0;
                return;
            }
            if (frame > uiFirstFrame) {
                check("previewUiClipAdvances", true,
                        "frame " + uiFirstFrame + " -> " + frame);
                uiCacheKey = stringField(maidPage, "previewCacheKey");
                ticks = 0;
                phase = Phase.UI_PAUSE;
                return;
            }
        }
        if (++ticks > UI_WAIT_TICKS) {
            check("previewUiClipAdvances", false, "state=" + state + " frame=" + frame);
            finish(mc);
        }
    }

    private static void uiPause(Minecraft mc) {
        if (++ticks < 5) {
            return;
        }
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "playY"));
        uiPauseFrame = -1L;
        check("previewUiCacheKeyStable",
                uiCacheKey.equals(stringField(maidPage, "previewCacheKey")),
                "same scenario cache key before/after pause click");
        ticks = 0;
        phase = Phase.WAIT_UI_PAUSED;
    }

    private static void waitUiPaused(Minecraft mc) {
        if (uiPauseFrame < 0L) {
            if (++ticks < 3) {
                return;
            }
            if (!"PAUSED".equals(playerState(maidPage))) {
                check("previewUiPause", false, "pause click did not enter PAUSED");
                finish(mc);
                return;
            }
            uiPauseFrame = frame(clip(maidPage));
            if (uiPauseFrame < 0L) {
                check("previewUiPause", false, "paused real Clip unavailable");
                finish(mc);
                return;
            }
            ticks = 0;
            return;
        }
        if (++ticks < 6) {
            return;
        }
        Long after = clipFrameMillis(maidPage);
        check("previewUiPause", "PAUSED".equals(playerState(maidPage))
                        && after != null && after == uiPauseFrame,
                "frame before=" + uiPauseFrame + " after=" + after);
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "playY"));
        ticks = 0;
        phase = Phase.WAIT_UI_RESUME;
    }

    private static void uiResume(Minecraft mc) {
        Long frame = clipFrameMillis(maidPage);
        if (frame != null && frame > uiPauseFrame) {
            check("previewUiResume", true, "resumed frame=" + frame);
            setAreaValue(field(maidPage, "instructionInput"), CHANGED_SCENE);
            ticks = 0;
            phase = Phase.UI_CHANGED;
            return;
        }
        if (++ticks > UI_WAIT_TICKS) {
            check("previewUiResume", false, "resume did not advance");
            finish(mc);
        }
    }

    private static void uiChanged(Minecraft mc) {
        Object layout = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(layout, "playY"));
        ticks = 0;
        phase = Phase.WAIT_UI_CHANGED;
    }

    private static void waitUiChanged(Minecraft mc) {
        if (boolField(maidPage, "busy")) {
            if (++ticks > CLOUD_WAIT_TICKS) {
                check("previewUiInstructionKeyChanged", false,
                        "changed-scene preview timeout");
                finish(mc);
            }
            return;
        }
        uiChangedKey = stringField(maidPage, "previewCacheKey");
        check("previewUiInstructionKeyChanged",
                !uiChangedKey.isEmpty() && !uiChangedKey.equals(uiCacheKey),
                "cache key changed after scene edit");
        ticks = 0;
        phase = Phase.UI_CLOSE;
    }

    private static void uiClose(Minecraft mc) {
        Clip readyClip = clip(maidPage);
        if (readyClip == null || !readyClip.isOpen()
                || !"PLAYING".equals(playerState(maidPage))) {
            if (++ticks > 200) {
                check("previewUiClipClosed", false, "new real Clip not ready before leaving");
                finish(mc);
            }
            return;
        }
        uiClip = readyClip;
        PhoneOverlay.popPage();
        ticks = 0;
        phase = Phase.WAIT_UI_CLOSE;
    }

    private static void waitUiClose(Minecraft mc) {
        if (++ticks < 20) {
            return;
        }
        check("previewUiClipClosed", uiClip != null && !uiClip.isOpen(),
                "old real Clip closed after leaving page");
        ticks = 0;
        phase = Phase.RESTORE;
    }

    private static void requestRestore() {
        requestServerTask(VoiceExpressionSmokeDriver::restoreStore);
        ticks = 0;
        phase = Phase.WAIT_RESTORE;
    }

    private static void waitRestore(Minecraft mc) {
        if (!serverTaskDone) {
            if (++ticks > UI_WAIT_TICKS) {
                check("restoreStore", false, "restore timeout");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        phase = Phase.FINISH;
    }

    private static void waitShot(Minecraft mc, String checkName, Phase next) {
        if (!shotDone) {
            if (++ticks > 400) {
                check(checkName, false, "screenshot wait timeout");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        phase = next;
    }

    private static void waitServerTask(Minecraft mc, String name, Phase next) {
        if (!serverTaskDone) {
            if (++ticks > UI_WAIT_TICKS) {
                check(name, false, "server task timeout");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        phase = next;
    }

    private static void restoreStore(net.minecraft.server.MinecraftServer server) {
        if (!storeCaptured || storeRestoreDone) {
            return;
        }
        try {
            VoiceSettingsStore store = VoiceSettingsSmokeBackend.newStore(server);
            String owner = VoiceBubbleSmokeBackend.getOwnerId().toString();
            store.editGlobal(null, null, null, oldGlobalVoice, oldGlobalInstruction);
            store.setMaidSettings(owner, stableId, oldMaidVoice, oldMaidInstruction);
            storeRestoreDone = true;
            check("restoreStore", true, "original global/maid fields restored");
        } catch (Throwable throwable) {
            error("restoreStore", throwable);
            check("restoreStore", false, throwable.getClass().getSimpleName());
        }
    }

    private static void requestServerTask(Consumer<net.minecraft.server.MinecraftServer> action) {
        serverTaskDone = false;
        VoiceSettingsSmokeBackend.requestServer(server -> {
            try {
                action.accept(server);
            } catch (Throwable throwable) {
                error("serverTask", throwable);
            } finally {
                serverTaskDone = true;
            }
        });
    }

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
        restoreCredentials();
        try {
            writeResult(mc);
        } catch (Throwable throwable) {
            error("writeResult", throwable);
        }
        if (mc != null) {
            mc.stop();
        }
    }

    private static void restoreCredentials() {
        try {
            VoiceConversationSmokeBackend.restoreFullCredentials();
        } catch (Throwable throwable) {
            error("restoreCredentialFinally", throwable);
        }
        try {
            VoiceBubbleSmokeBackend.restoreCredentialsNow();
        } catch (Throwable throwable) {
            error("restoreBubbleCredentialFinally", throwable);
        }
    }

    private static void writeResult(Minecraft mc) {
        List<String> missing = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String name : REQUIRED) {
            Object value = VoiceBubbleSmokeBackend.CHECKS.get(name);
            if (!(value instanceof Map<?, ?> map)) {
                missing.add(name);
            } else if (!Boolean.TRUE.equals(map.get("ok"))) {
                failed.add(name);
            }
        }
        boolean filesOk = SCREENSHOTS.size() >= 2;
        for (String path : SCREENSHOTS) {
            filesOk &= Files.isRegularFile(Path.of(path));
        }
        for (String name : List.of("normal", "tagged", "scene")) {
            filesOk &= Files.isRegularFile(outputDir().resolve(name + ".mp3"));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("task", "voice-expression-native-smoke");
        root.put("launch", "runVoiceSettingsSmoke -PvoiceSettingsSmoke=true "
                + "-PvoiceExpressionSmoke=true");
        root.put("sourceSet", "src/debugSmoke");
        root.put("outputDir", outputDir().toAbsolutePath().toString());
        root.put("debugSmokeSourceSetOnly", true);
        root.put("userVoiceId", USER_VOICE);
        root.put("requiredChecks", new ArrayList<>(REQUIRED));
        root.put("missing", missing);
        root.put("failed", failed);
        root.put("completed", missing.isEmpty() && failed.isEmpty()
                && VoiceBubbleSmokeBackend.ERRORS.isEmpty() && filesOk
                && !VoiceBubbleSmokeBackend.isFatal());
        root.put("checks", VoiceBubbleSmokeBackend.CHECKS);
        root.put("errors", VoiceBubbleSmokeBackend.ERRORS);
        root.put("screenshots", SCREENSHOTS);
        root.put("previews", PREVIEW_RESULTS);
        root.put("messageChain", Map.of(
                "status", messageStatus,
                "messageId", messageRef,
                "text", messageText));
        root.put("uiPreview", Map.of(
                "cacheKeyBefore", uiCacheKey,
                "cacheKeyAfter", uiChangedKey,
                "pauseFrame", uiPauseFrame));
        root.put("elapsedMs", elapsedMs());
        Map<String, Object> display = new LinkedHashMap<>();
        if (mc != null) {
            display.put("windowWidth", mc.getWindow().getWidth());
            display.put("windowHeight", mc.getWindow().getHeight());
            display.put("guiScale", mc.options.guiScale().get());
            display.put("fov", mc.options.fov().get());
            display.put("pitch", mc.player == null ? null : mc.player.getXRot());
            display.put("difficulty", mc.level == null ? null : mc.level.getDifficulty());
        }
        root.put("display", display);
        root.put("note", "files are for human listening; this driver does not assert emotional quality");
        try {
            Path out = outputDir().resolve("result.json");
            Files.createDirectories(out.getParent());
            Files.writeString(out, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Throwable throwable) {
            error("writeResultFile", throwable);
        }
    }

    // ---- UI / reflection helpers ----

    private static boolean snapshotLoaded(Object page) {
        return page != null && !boolField(page, "busy") && snapshot(page) != null;
    }

    private static VoiceSettingsProtocol.Snapshot snapshot(Object page) {
        Object value = field(page, "snapshot");
        return value instanceof VoiceSettingsProtocol.Snapshot snap ? snap : null;
    }

    private static void setInputValue(Object input, String value) {
        ((PhoneTextInput) input).value(value);
    }

    private static void setAreaValue(Object area, String value) {
        ((PhoneTextArea) area).value(value);
    }

    private static int innerX() {
        return PhoneText.px(8) + PhoneText.px(10);
    }

    private static int contentTop(PhonePage page) {
        try {
            Method method = PhonePage.class.getDeclaredMethod("topBarHeight");
            method.setAccessible(true);
            return (Integer) method.invoke(page);
        } catch (Throwable throwable) {
            throw new IllegalStateException("topBarHeight unavailable", throwable);
        }
    }

    private static int scrollOffset(PhonePage page) {
        return ((Number) field(page, "scrollOffset")).intValue();
    }

    private static int contentViewHeight(PhonePage page) {
        try {
            Method method = PhonePage.class.getDeclaredMethod("contentViewHeight");
            method.setAccessible(true);
            return (Integer) method.invoke(page);
        } catch (Throwable throwable) {
            throw new IllegalStateException("contentViewHeight unavailable", throwable);
        }
    }

    private static void setScroll(PhonePage page, int value) {
        try {
            Method method = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class);
            method.setAccessible(true);
            method.invoke(page, value);
        } catch (Throwable throwable) {
            throw new IllegalStateException("setScrollOffset unavailable", throwable);
        }
    }

    private static void refreshLayout(PhonePage page) {
        try {
            Method method = page.getClass().getDeclaredMethod("layout");
            method.setAccessible(true);
            method.invoke(page);
        } catch (Throwable throwable) {
            throw new IllegalStateException("layout refresh unavailable", throwable);
        }
    }

    private static void scrollLogicalRangeIntoView(PhonePage page, int topY, int bottomY) {
        int viewH = contentViewHeight(page);
        int current = scrollOffset(page);
        int top = Math.min(topY, bottomY);
        int bottom = Math.max(topY, bottomY);
        int target = current;
        if (bottom - top > viewH) {
            target = bottom - viewH;
        } else if (top < current) {
            target = top;
        } else if (bottom > current + viewH) {
            target = bottom - viewH;
        }
        setScroll(page, target);
        refreshLayout(page);
    }

    private static void clickLogical(PhonePage page, int x, int logicalY) {
        scrollLogicalRangeIntoView(page, logicalY, logicalY + PhoneText.px(4));
        int localY = logicalY - scrollOffset(page);
        page.mouseClicked(x, contentTop(page) + localY,
                GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
    }

    private static Object layout(Object page) {
        try {
            Method method = page.getClass().getDeclaredMethod("layout");
            method.setAccessible(true);
            return method.invoke(page);
        } catch (Throwable throwable) {
            throw new IllegalStateException("layout unavailable", throwable);
        }
    }

    private static void requestShot(String name) {
        shotName = name;
        shotPending = true;
        shotDone = false;
        shotTicks = 0;
    }

    private static boolean pageTransitionActive() {
        try {
            Field transTween = PhoneOverlay.class.getDeclaredField("transTween");
            transTween.setAccessible(true);
            if (transTween.get(null) != null) {
                return true;
            }
            Field launchActive = PhoneOverlay.class.getDeclaredField("launchActive");
            launchActive.setAccessible(true);
            if (launchActive.getBoolean(null)) {
                return true;
            }
            Field containerAnim = PhoneOverlay.class.getDeclaredField("containerAnim");
            containerAnim.setAccessible(true);
            Object value = containerAnim.get(null);
            return value != null && !"IDLE".equals(value.toString());
        } catch (Throwable throwable) {
            return PhoneOverlay.hasActiveAnimation();
        }
    }

    private static String playerState(PhonePage page) {
        try {
            Object player = field(page, "previewPlayer");
            if (player == null) {
                return "NONE";
            }
            Object session = field(player, "session");
            Object state = field(session, "state");
            return state instanceof Enum<?> value ? value.name() : String.valueOf(state);
        } catch (Throwable throwable) {
            return "UNKNOWN";
        }
    }

    private static Clip clip(PhonePage page) {
        try {
            Object player = field(page, "previewPlayer");
            if (player == null) {
                return null;
            }
            Object session = field(player, "session");
            Object handle = field(session, "handle");
            if (handle == null) {
                return null;
            }
            Object value = field(handle, "clip");
            return value instanceof Clip audio ? audio : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static Long clipFrameMillis(PhonePage page) {
        Clip clip = clip(page);
        if (clip == null) {
            return null;
        }
        try {
            return Math.max(0L, clip.getMicrosecondPosition() / 1000L);
        } catch (Throwable throwable) {
            return null;
        }
    }

    private static long frame(Clip clip) {
        if (clip == null) {
            return -1L;
        }
        try {
            return Math.max(0L, clip.getMicrosecondPosition() / 1000L);
        } catch (Throwable throwable) {
            return -1L;
        }
    }

    private static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> current = target.getClass(); current != null;
             current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // continue
            } catch (Throwable throwable) {
                throw new IllegalStateException(name + " unavailable on "
                        + target.getClass().getName(), throwable);
            }
        }
        throw new IllegalStateException(name + " not found on " + target.getClass().getName());
    }

    private static int intField(Object target, String name) {
        return ((Number) field(target, name)).intValue();
    }

    private static boolean boolField(Object target, String name) {
        Object value = field(target, name);
        return value instanceof Boolean flag && flag;
    }

    private static String stringField(Object target, String name) {
        Object value = field(target, name);
        return value == null ? "" : String.valueOf(value);
    }

    private static String rawGlobalVoice(String fallback) {
        try {
            JsonObject root = JsonParser.parseString(Files.readString(
                    VoiceSettingsSmokeBackend.globalFile(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            if (root.has("defaultVoiceId") && root.get("defaultVoiceId").isJsonPrimitive()) {
                return root.get("defaultVoiceId").getAsString();
            }
        } catch (Throwable throwable) {
            error("rawGlobalVoice", throwable);
        }
        return fallback;
    }

    private static String codeOf(Throwable failure) {
        Throwable cause = failure;
        while (cause != null && cause.getCause() != null
                && (cause instanceof java.util.concurrent.CompletionException
                || cause instanceof java.util.concurrent.ExecutionException)) {
            cause = cause.getCause();
        }
        if (cause instanceof com.huhutalk.core.voice.VoiceException voice) {
            return voice.code().name();
        }
        return "IO";
    }

    private static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static void check(String name, boolean ok, String detail) {
        VoiceSettingsSmokeBackend.check(name, ok, detail);
    }

    private static void error(String where, Throwable throwable) {
        VoiceSettingsSmokeBackend.error(where, throwable);
    }

    private static boolean enabled() {
        return Boolean.getBoolean(PROP_ENABLED);
    }

    private static Path outputDir() {
        return Path.of(System.getProperty(PROP_OUTPUT, "voice-expression-results"));
    }

    private static long elapsedMs() {
        return startedNanos < 0 ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
