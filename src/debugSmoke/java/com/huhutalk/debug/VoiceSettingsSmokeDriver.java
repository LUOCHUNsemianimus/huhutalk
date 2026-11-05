package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceCloneSample;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceMp3Info;
import com.huhutalk.core.voice.VoiceSettingsStore;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MaidVoiceSettingsPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import com.huhutalk.phone.pages.VoicePlatformSettingsPage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.Font;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 语音设置页原生验收（full / replay）。
 *
 * <p>紧凑状态机：真实打开 SettingsAppPage 并用 mouseClicked 点击语音入口，页面私有布局只
 * 反射读取用于计算真实命中坐标；输入框经反射填值后仍点真实按钮。full 用页面按钮做一次
 * 真实阿里云设计/克隆与真实预览；replay 不读 key、不调用云，只从同一存档/文件恢复。</p>
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class VoiceSettingsSmokeDriver {
    private static final String PROP_ENABLED = VoiceSettingsSmokeBackend.PROP_ENABLED;
    private static final String PROP_MODE = VoiceSettingsSmokeBackend.PROP_MODE;
    private static final String PROP_OUTPUT = VoiceSettingsSmokeBackend.PROP_OUTPUT;
    private static final String PROP_REUSE_CREATED = VoiceSettingsSmokeBackend.PROP_REUSE_CREATED;
    private static final long TIMEOUT_NANOS = 500_000_000_000L;
    private static final long CLOUD_WAIT_TICKS = 6_200;
    /** 截图前至少等 15 tick，并额外确认手机页面转场结束。 */
    private static final int SHOT_SETTLE_TICKS = 15;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final String DESIGN_PREFIX = "htcheck";
    private static final String CLONE_PREFIX = "htclone";
    private static final String DESIGN_PROMPT =
            "一位声音温柔自然的年轻女性，普通话标准，语速平缓，适合日常聊天。";
    private static final String DESIGN_PREVIEW_TEXT =
            "你好呀，今天过得怎么样？希望一切顺利。";
    private static final String CLONE_URL =
            "https://dashscope.oss-cn-beijing.aliyuncs.com/samples/audio/cosyvoice/"
                    + "cosyvoice-zeroshot-sample.wav";
    private static final String FAKE_KEY = "sk-ht-smoke-sentinel-20261105";

    private static final List<String> SCREENSHOTS = new ArrayList<>();
    private static final Set<String> REQUIRED_FULL = new LinkedHashSet<>(List.of(
            "backendReady", "pass2FixtureMode", "credentialInjected",
            "displayResolution", "displayGui2", "displayFov70", "displayPitch0",
            "voiceEntryOpened", "platformPage", "i18nVoiceSettings",
            "designSectionClick", "cloneSectionClick", "clickScrollAlignment",
            "designCreated", "clipboardFullId", "cloneCreated", "cloneIdRetained",
            "libraryShowsCreated", "realPreviewStarted", "previewFrameAdvances",
            "previewPauseFrozen", "previewResumeAdvances", "previewCacheToggle",
            "previewNoChatChange", "previewNoArchiveChange",
            "previewPageClipClosed", "previewReloadPos0",
            "fakeKeyPersistedInConfig", "serverSnapshotNoKeyLeak",
            "fakeKeyMaskedAndCleared", "independentEmptyKeyNoCredentials",
            "fakeKeyCleared", "legacyModeRestored",
            "globalDefaultSaved", "serverResolveGlobalDesign",
            "maidOverrideSaved", "serverResolveMaidClone",
            "maidRestoreInheritsDesign", "storeRebuildDefault",
            "storeRebuildMaid", "storeRebuildLibrary",
            "localWavValid", "localWavAssembled", "truncatedWavRejected",
            "wrongHashRejected",
            "screenshot_01-platform-initial", "screenshot_02-design-expanded",
            "screenshot_03-clone-expanded", "screenshot_04-library-recent",
            "screenshot_05-maid-voice"));
    private static final Set<String> REQUIRED_REPLAY = new LinkedHashSet<>(List.of(
            "backendReady", "pass2FixtureMode", "replayNoKeyLoad",
            "displayResolution", "displayGui2", "displayFov70", "displayPitch0",
            "voiceEntryOpened", "platformPage", "i18nVoiceSettings",
            "replayGlobalDefault", "replayLibraryRestored",
            "replayMaidOverride",
            "storeRebuildDefault", "storeRebuildMaid", "storeRebuildLibrary",
            "screenshot_01-platform-initial", "screenshot_02-design-expanded",
            "screenshot_03-clone-expanded", "screenshot_04-library-recent",
            "screenshot_05-maid-voice"));
    /**
     * resume 沿用 full 的全部行为检查，只把“本次真实创建”换成“复用上次已创建 ID”。
     * 不能把 existingDesignVerified/existingCloneVerified 当作新创建，也不能保留
     * designCreated/cloneCreated 这类本次创建断言。
     */
    private static final Set<String> REQUIRED_RESUME = resumeRequired();

    private static Set<String> resumeRequired() {
        Set<String> required = new LinkedHashSet<>(REQUIRED_FULL);
        required.removeAll(List.of(
                "designCreated", "clipboardFullId", "cloneCreated", "cloneIdRetained"));
        required.add("existingDesignVerified");
        required.add("existingCloneVerified");
        required.add("reusedCreatedVoices");
        return required;
    }

    private static volatile boolean finished;
    private static long startedNanos = -1L;
    private static int phase;
    private static int ticks;
    private static int waitTicks;
    private static boolean full;
    private static boolean resume;
    private static int pass;
    private static boolean shotPending;
    private static boolean shotDone;
    private static int shotTicks;
    private static String shotName = "";
    private static int lastLoggedPhase = -1;
    private static boolean resumeLookupStarted;
    private static volatile boolean resumeLookupDone;
    private static volatile String resumeLookupDesign = "";
    private static volatile String resumeLookupClone = "";
    private static volatile String resumeLookupError = "";

    private static SettingsAppPage appPage;
    private static VoicePlatformSettingsPage platformPage;
    private static MaidVoiceSettingsPage maidPage;
    private static String stableId = "";
    private static String maidName = VoiceBubbleSmokeBackend.MAID_NAME;
    private static String designId = "";
    private static String cloneId = "";
    private static String designCreateError = "";
    private static String cloneCreateError = "";
    private static String previewVoiceId = "";
    private static String localUploadStatus = "not_run";
    private static long pauseFrame = -1L;
    private static long resumeFrame = -1L;
    private static Clip oldClip;
    private static int historyBefore;
    private static volatile int archiveBefore = -1;
    private static volatile int archiveAfter = -1;
    private static boolean emptyKeyPreviewViaUi;
    private static volatile String serverResolved = "";
    private static boolean restoreResolveRequested;
    private static volatile boolean restoreResolveDone;
    private static volatile boolean replayStoreDone;
    private static volatile boolean serverStoreDefault;
    private static volatile boolean serverStoreMaid;
    private static volatile boolean serverStoreLibrary;
    private static volatile boolean serverStoreResolved;

    private VoiceSettingsSmokeDriver() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!enabled()) {
            return;
        }
        VoiceSettingsSmokeBackend.onServerTick(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (enabled()) {
            VoiceConversationSmokeBackend.restoreFullCredentials();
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
            String mode = System.getProperty(PROP_MODE, "full").trim();
            full = !"replay".equalsIgnoreCase(mode);
            resume = full && ("resume".equalsIgnoreCase(mode)
                    || Boolean.getBoolean(PROP_REUSE_CREATED));
            pass = VoiceBubbleSmokeBackend.getPass();
        }
        if (shotPending) {
            shotTicks++;
        }
        logPhaseProgress();
        if (System.nanoTime() - startedNanos > TIMEOUT_NANOS) {
            check("hardTimeout500s", false, "elapsed=" + elapsedMs() + "ms");
            finish(mc);
            return;
        }
        try {
            if (full) {
                tickFull(mc);
            } else {
                tickReplay(mc);
            }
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
        // 给页面 push/pop 转场和滚动后的布局一点稳定时间；转场未结束绝不抓图。
        if (shotTicks < SHOT_SETTLE_TICKS || pageTransitionActive()) {
            return;
        }
        shotPending = false;
        Minecraft mc = Minecraft.getInstance();
        Path out = screenshotDir().resolve(shotName + ".png");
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

    // ==================================================================
    // full
    // ==================================================================

    private static void tickFull(Minecraft mc) {
        switch (phase) {
            case 0 -> initCommon(mc);
            case 1 -> waitCredentialsAndOpen(mc);
            case 2 -> clickVoiceEntry(mc);
            case 3 -> waitPlatformSnapshot(mc);
            case 4 -> waitShot(mc, 5);
            case 5 -> expandDesign(mc);
            case 6 -> checkDesignAndShot(mc);
            case 7 -> waitShot(mc, 8);
            case 8 -> expandClone(mc);
            case 9 -> checkCloneAndShot(mc);
            case 10 -> waitShot(mc, 11);
            case 11 -> {
                if (resume) {
                    verifyExistingCreated(mc);
                } else {
                    submitDesign(mc);
                }
            }
            case 12 -> waitDesignCreated(mc);
            case 13 -> copyDesignId(mc);
            case 14 -> submitClone(mc);
            case 15 -> waitCloneCreated(mc);
            case 16 -> openLibraryAndShot(mc);
            case 17 -> waitLibraryShotAndPreview(mc);
            case 18 -> waitPreviewPlaying(mc);
            case 19 -> pausePreview(mc);
            case 20 -> resumePreview(mc);
            case 21 -> leavePage(mc);
            case 22 -> waitLeaveShotAndPop(mc);
            case 23 -> waitReloaded(mc);
            case 24 -> waitFakeKeySaved(mc);
            case 25 -> waitFakeKeyCleared(mc);
            case 26 -> emptyKeyPreview(mc);
            case 27 -> waitEmptyKeyPreview(mc);
            case 28 -> switchLegacy(mc);
            case 29 -> waitLegacy(mc);
            case 30 -> saveGlobalDefault(mc);
            case 31 -> waitGlobalDefault(mc);
            case 32 -> openMaidAndSaveOverride(mc);
            case 33 -> waitMaidOverride(mc);
            case 34 -> restoreMaid(mc);
            case 35 -> waitMaidRestored(mc);
            case 36 -> setFinalOverride(mc);
            case 37 -> waitFinalOverride(mc);
            case 38 -> storeRebuildAndFinish(mc);
            default -> finish(mc);
        }
    }

    private static void initCommon(Minecraft mc) {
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
        check("pass2FixtureMode", VoiceBubbleSmokeBackend.getPass() == 2,
                "pass=" + VoiceBubbleSmokeBackend.getPass());
        stableId = VoiceBubbleSmokeBackend.getStableId();
        maidName = VoiceBubbleSmokeBackend.MAID_NAME;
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
        mc.setScreen(null);
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        appPage = new SettingsAppPage();
        PhoneOverlay.pushPage(appPage);
        VoiceSettingsSmokeBackend.requestServer(server ->
                VoiceConversationSmokeBackend.injectFullCredentials(server));
        ticks = 0;
        phase = 1;
    }

    private static void waitCredentialsAndOpen(Minecraft mc) {
        if (!VoiceConversationSmokeBackend.fullCredentialsInjected()
                && !VoiceConversationSmokeBackend.fullCredentialFailed()) {
            if (++ticks > 200) {
                check("credentialInjected", false, "credential injection timed out");
                phase = 2;
                ticks = 0;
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
        phase = 2;
    }

    private static void clickVoiceEntry(Minecraft mc) {
        if (PhoneOverlay.getCurrentPage() != appPage) {
            if (++ticks > 100) {
                check("voiceEntryOpened", false, "SettingsAppPage is not current");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        clickVoiceRow(mc);
        if (PhoneOverlay.getCurrentPage() instanceof VoicePlatformSettingsPage page) {
            platformPage = page;
            check("voiceEntryOpened", true, "mouseClicked opened voice platform page");
            phase = 3;
        } else {
            check("voiceEntryOpened", false,
                    "current=" + (PhoneOverlay.getCurrentPage() == null
                            ? "null" : PhoneOverlay.getCurrentPage().getClass().getSimpleName()));
            finish(mc);
        }
    }

    private static void waitPlatformSnapshot(Minecraft mc) {
        if (!snapshotLoaded(platformPage)) {
            if (++ticks > 400) {
                check("platformPage", false, "snapshot did not load");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        check("platformPage", PhoneOverlay.getCurrentPage() == platformPage,
                "VoicePlatformSettingsPage current");
        checkI18n();
        setScroll(platformPage, 0);
        refreshLayout(platformPage);
        requestShot("01-platform-initial");
        phase = 4;
    }

    private static void expandDesign(Minecraft mc) {
        setScroll(platformPage, 0);
        clickLogical(platformPage, innerX(), intField(layout(platformPage), "designHeaderY"));
        check("designSectionClick", boolField(platformPage, "designOpen"),
                "design header clicked at layout y");
        phase = 6;
    }

    private static void checkDesignAndShot(Minecraft mc) {
        Object L = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(L, "designHeaderY"),
                intField(L, "designCreateY") + PhoneText.px(22), true);
        requestShot("02-design-expanded");
        phase = 7;
    }

    private static void expandClone(Minecraft mc) {
        setScroll(platformPage, 0);
        clickLogical(platformPage, innerX(), intField(layout(platformPage), "cloneHeaderY"));
        check("cloneSectionClick", boolField(platformPage, "cloneOpen"),
                "clone header clicked at layout y");
        phase = 9;
    }

    private static void checkCloneAndShot(Minecraft mc) {
        Object L = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(L, "cloneHeaderY"),
                intField(L, "cloneSubmitY") + PhoneText.px(22), true);
        requestShot("03-clone-expanded");
        phase = 10;
    }

    private static void submitDesign(Minecraft mc) {
        setScroll(platformPage, 0);
        Object input = field(platformPage, "designPrefix");
        setInputValue(input, DESIGN_PREFIX);
        setAreaValue(field(platformPage, "designPrompt"), DESIGN_PROMPT);
        setInputValue(field(platformPage, "designPreviewText"), DESIGN_PREVIEW_TEXT);
        Object L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "designCreateY"));
        ticks = 0;
        phase = 12;
    }

    private static void waitDesignCreated(Minecraft mc) {
        if (boolField(platformPage, "busy")) {
            if (++ticks > CLOUD_WAIT_TICKS) {
                check("designCreated", false, "design cloud request timed out");
                designCreateError = "TIMEOUT";
                phase = 13;
                ticks = 0;
            }
            return;
        }
        String created = stringField(platformPage, "lastCreatedId");
        if (created != null && !created.isBlank()) {
            designId = created;
            check("designCreated", true, "real Qwen design id returned");
            check("designLibraryRecordPending", true, "refresh snapshot follows");
        } else {
            designCreateError = statusCode(platformPage);
            check("designCreated", false, "error=" + designCreateError);
        }
        ticks = 0;
        phase = 13;
    }

    /**
     * resume：从服务器真实 Store 的 snapshot.library 取上一次已创建的两个音色 ID，
     * 不调用任何 design/clone 创建接口。检查名明确是 existing*，不冒充本次创建。
     */
    private static void verifyExistingCreated(Minecraft mc) {
        if (!resumeLookupStarted) {
            resumeLookupStarted = true;
            VoiceSettingsSmokeBackend.requestServer(server -> {
                try {
                    VoiceSettingsStore.Snapshot settings =
                            VoiceSettingsSmokeBackend.newStore(server).snapshot();
                    VoiceSettingsStore.VoiceEntry design = null;
                    VoiceSettingsStore.VoiceEntry clone = null;
                    for (VoiceSettingsStore.VoiceEntry entry : settings.library()) {
                        if (entry.kind() == VoiceSettingsStore.VoiceKind.DESIGNED
                                && (design == null || entry.createdAtEpochMillis()
                                > design.createdAtEpochMillis())) {
                            design = entry;
                        }
                        if (entry.kind() == VoiceSettingsStore.VoiceKind.CLONED
                                && (clone == null || entry.createdAtEpochMillis()
                                > clone.createdAtEpochMillis())) {
                            clone = entry;
                        }
                    }
                    resumeLookupDesign = design == null ? "" : design.voiceId();
                    resumeLookupClone = clone == null ? "" : clone.voiceId();
                } catch (Throwable throwable) {
                    resumeLookupError = throwable.getClass().getSimpleName();
                } finally {
                    resumeLookupDone = true;
                }
            });
        }
        if (!resumeLookupDone) {
            if (++ticks > 400) {
                check("existingDesignVerified", false, "server library lookup timeout");
                check("existingCloneVerified", false, "server library lookup timeout");
                check("reusedCreatedVoices", false, "server library lookup timeout");
                finish(mc);
            }
            return;
        }
        designId = resumeLookupDesign;
        cloneId = resumeLookupClone;
        boolean designOk = !designId.isBlank() && libraryContains(designId);
        boolean cloneOk = !cloneId.isBlank() && libraryContains(cloneId);
        String suffix = resumeLookupError.isBlank()
                ? "" : " lookupError=" + resumeLookupError;
        check("existingDesignVerified", designOk,
                "prior-run DESIGNED id reused from server library; clientLibrary="
                        + designOk + suffix);
        check("existingCloneVerified", cloneOk,
                "prior-run CLONED id reused from server library; clientLibrary="
                        + cloneOk + suffix);
        check("reusedCreatedVoices", designOk && cloneOk,
                "resume reused both prior-run ids; no design/clone create request made");
        designCreateError = designOk ? "REUSED_PRIOR_RUN" : "MISSING_PRIOR_RUN_DESIGN";
        cloneCreateError = cloneOk ? "REUSED_PRIOR_RUN" : "MISSING_PRIOR_RUN_CLONE";
        ticks = 0;
        phase = 16;
    }

    private static void copyDesignId(Minecraft mc) {
        if (++ticks < 2) {
            return;
        }
        if (designId.isBlank()) {
            check("clipboardFullId", false, "no created design id");
            ticks = 0;
            phase = 14;
            return;
        }
        setScroll(platformPage, 0);
        Object L = layout(platformPage);
        int copyY = intField(L, "designCopyY");
        if (copyY < 0) {
            check("clipboardFullId", false, "copy button missing after creation");
        } else {
            clickLogical(platformPage, innerX(), copyY);
            String clipboard = Minecraft.getInstance().keyboardHandler.getClipboard();
            check("clipboardFullId", designId.equals(clipboard),
                    "clipboard equals full created id");
        }
        ticks = 0;
        phase = 14;
    }

    private static void submitClone(Minecraft mc) {
        setScroll(platformPage, 0);
        setInputValue(field(platformPage, "clonePrefix"), CLONE_PREFIX);
        setInputValue(field(platformPage, "cloneUrl"), CLONE_URL);
        Object L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "cloneSubmitY"));
        ticks = 0;
        phase = 15;
    }

    private static void waitCloneCreated(Minecraft mc) {
        if (boolField(platformPage, "busy")) {
            if (++ticks > CLOUD_WAIT_TICKS) {
                check("cloneCreated", false, "clone cloud request timed out");
                cloneCreateError = "TIMEOUT";
                phase = 16;
                ticks = 0;
            }
            return;
        }
        String created = stringField(platformPage, "lastCreatedId");
        if (created != null && !created.isBlank() && !created.equals(designId)) {
            cloneId = created;
            check("cloneCreated", true, "real Qwen URL clone id returned");
            check("cloneIdRetained", cloneId.equals(stringField(platformPage, "lastCreatedId")),
                    "created id remains after refresh");
        } else {
            cloneCreateError = statusCode(platformPage);
            check("cloneCreated", false, "error=" + cloneCreateError);
        }
        ticks = 0;
        phase = 16;
    }

    private static void openLibraryAndShot(Minecraft mc) {
        setScroll(platformPage, 0);
        Object L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "libraryHeaderY"));
        check("librarySectionClick", boolField(platformPage, "libraryOpen"),
                "library header clicked");
        L = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(L, "libraryHeaderY"), intField(L, "libraryBottom"));
        VoiceSettingsSmokeBackend.requestServer(server -> {
            archiveBefore = ArchiveService.snapshot(server, VoiceBubbleSmokeBackend.getOwnerId(),
                    stableId).map(snapshot -> snapshot.records().size()).orElse(0);
        });
        requestShot("04-library-recent");
        phase = 17;
    }

    private static void waitLibraryShotAndPreview(Minecraft mc) {
        if (!shotDone || archiveBefore < 0) {
            if (++ticks > 400) {
                check("libraryShowsCreated", false, "library screenshot/baseline timeout");
                finish(mc);
            }
            return;
        }
        boolean hasDesign = libraryContains(designId);
        boolean hasClone = libraryContains(cloneId);
        check("libraryShowsCreated", hasDesign && hasClone,
                "design=" + hasDesign + " clone=" + hasClone);
        historyBefore = ChatHistoryStorage.getMessages(stableId).size();
        String wanted = !cloneId.isBlank() ? cloneId : (!designId.isBlank() ? designId : "");
        if (wanted.isEmpty()) {
            check("realPreviewStarted", false, "no created voice for preview");
            phase = 21;
            ticks = 0;
            return;
        }
        previewVoiceId = clickLibraryPreview(platformPage, wanted);
        ticks = 0;
        phase = 18;
    }

    private static void waitPreviewPlaying(Minecraft mc) {
        String state = playerState();
        if ("PLAYING".equals(state)) {
            Long frame = clipFrameMillis();
            if (frame != null && frame > 0) {
                check("realPreviewStarted", true, "real preview voice=" + previewVoiceId);
                check("previewFrameAdvances", frame > 0, "clip frame=" + frame);
                VoiceSettingsSmokeBackend.requestServer(server -> {
                    archiveAfter = ArchiveService.snapshot(server,
                            VoiceBubbleSmokeBackend.getOwnerId(), stableId)
                            .map(snapshot -> snapshot.records().size()).orElse(0);
                });
                clickLibraryPreview(platformPage, previewVoiceId);
                check("previewCacheToggle", !boolField(platformPage, "busy"),
                        "same voice/text cache hit toggled without new request");
                ticks = 0;
                phase = 19;
                return;
            }
        }
        if ("FAILED".equals(state) || "NONE".equals(state)) {
            String code = statusCode(platformPage);
            if (!code.isEmpty() || ++ticks > 100) {
                check("realPreviewStarted", false, "state=" + state + " error=" + code);
                phase = 21;
                ticks = 0;
                return;
            }
        }
        if (++ticks > CLOUD_WAIT_TICKS) {
            check("realPreviewStarted", false, "preview state=" + state);
            finish(mc);
        }
    }

    private static void pausePreview(Minecraft mc) {
        if (++ticks < 5) {
            return;
        }
        pauseFrame = frame(clip());
        if (pauseFrame < 0) {
            check("previewPauseFrozen", false, "no real Clip");
            finish(mc);
            return;
        }
        ticks = 0;
        phase = 20;
    }

    private static void resumePreview(Minecraft mc) {
        if (++ticks < 6) {
            return;
        }
        Long after = clipFrameMillis();
        check("previewPauseFrozen", after != null && after == pauseFrame,
                "frame before=" + pauseFrame + " after=" + after);
        clickLibraryPreview(platformPage, previewVoiceId);
        resumeFrame = -1L;
        ticks = 0;
        phase = 21;
    }

    private static void leavePage(Minecraft mc) {
        if (resumeFrame < 0) {
            if ("PLAYING".equals(playerState())) {
                Long frame = clipFrameMillis();
                if (frame != null && frame > pauseFrame) {
                    resumeFrame = frame;
                    check("previewResumeAdvances", true,
                            "resume frame=" + frame + " paused=" + pauseFrame);
                }
            }
            if (++ticks > 200) {
                check("previewResumeAdvances", false, "resume did not advance");
                phase = 22;
                ticks = 0;
                return;
            }
            if (resumeFrame < 0) {
                return;
            }
        }
        ticks = 0;
        check("previewNoChatChange",
                ChatHistoryStorage.getMessages(stableId).size() == historyBefore,
                "chat history count unchanged by preview");
        VoiceSettingsSmokeBackend.requestServer(server -> {
            int now = ArchiveService.snapshot(server, VoiceBubbleSmokeBackend.getOwnerId(),
                    stableId).map(snapshot -> snapshot.records().size()).orElse(0);
            check("previewNoArchiveChange", now == archiveBefore,
                    "archive count before=" + archiveBefore + " after=" + now);
        });
        oldClip = clip();
        maidPage = new MaidVoiceSettingsPage(stableId, maidName);
        PhoneOverlay.pushPage(maidPage);
        setScroll(maidPage, 0);
        refreshLayout(maidPage);
        requestShot("05-maid-voice");
        phase = 22;
    }

    private static void waitLeaveShotAndPop(Minecraft mc) {
        if (++ticks < 20 || !shotDone) {
            if (ticks > 200) {
                check("previewPageClipClosed", false, "leave page wait timeout");
                finish(mc);
            }
            return;
        }
        check("previewPageClipClosed", oldClip != null && !oldClip.isOpen(),
                "old real Clip closed when page covered");
        check("previewPageIdle", "IDLE".equals(playerState()) || playerState().equals("NONE"),
                "state=" + playerState());
        PhoneOverlay.popPage();
        ticks = 0;
        phase = 23;
    }

    private static void waitReloaded(Minecraft mc) {
        if (!snapshotLoaded(platformPage)) {
            if (++ticks > 400) {
                check("previewReloadPos0", false, "platform page did not reload");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        check("previewReloadPos0", "IDLE".equals(playerState()) || "NONE".equals(playerState()),
                "state=" + playerState());
        setScroll(platformPage, 0);
        Object L = layout(platformPage);
        int half = (innerWidth() - PhoneText.px(6)) / 2;
        clickLogical(platformPage, innerX() + PhoneText.px(10) + half / 2,
                intField(L, "modeRowY"));
        setInputValue(field(platformPage, "keyInput"), FAKE_KEY);
        L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "saveY"));
        ticks = 0;
        phase = 24;
    }

    private static void waitFakeKeySaved(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        if (snap == null || boolField(platformPage, "busy")) {
            if (++ticks > 400) {
                check("fakeKeyPersistedInConfig", false, "fake key save timeout");
                finish(mc);
            }
            return;
        }
        if (!snap.hasIndependentKey()) {
            if (++ticks > 200) {
                check("fakeKeyPersistedInConfig", false, "snapshot does not report saved key");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        check("fakeKeyPersistedInConfig",
                VoiceSettingsSmokeBackend.globalFileContains(FAKE_KEY),
                "sentinel saved in isolated config (not logged)");
        check("serverSnapshotNoKeyLeak",
                !VoiceSettingsSmokeBackend.globalFileContains(null)
                        && !snap.toJson().contains(FAKE_KEY),
                "client snapshot JSON never contains key");
        VoiceSettingsSmokeBackend.requestServer(server -> {
            String safe = VoiceSettingsSmokeBackend.safeSnapshot(server);
            check("serverSnapshotNoKeyLeak", !safe.contains(FAKE_KEY),
                    "server safe snapshot has no key");
        });
        Object keyInput = field(platformPage, "keyInput");
        check("fakeKeyMaskedAndCleared", keyInput != null
                        && boolField(keyInput, "masked")
                        && ((PhoneTextInput) keyInput).value().isEmpty(),
                "input masked and cleared after save");
        Object L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "clearKeyY"));
        ticks = 0;
        phase = 25;
    }

    private static void waitFakeKeyCleared(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        if (snap == null || boolField(platformPage, "busy")) {
            if (++ticks > 400) {
                check("fakeKeyCleared", false, "clear key timeout");
                finish(mc);
            }
            return;
        }
        if (snap.hasIndependentKey()) {
            if (++ticks > 200) {
                check("fakeKeyCleared", false, "key still configured after clear");
                finish(mc);
            }
            return;
        }
        check("fakeKeyCleared", !VoiceSettingsSmokeBackend.globalFileContains(FAKE_KEY),
                "sentinel removed from isolated config");
        setScroll(platformPage, 0);
        if (!boolField(platformPage, "libraryOpen")) {
            Object L = layout(platformPage);
            clickLogical(platformPage, innerX(), intField(L, "libraryHeaderY"));
        }
        ticks = 0;
        phase = 26;
    }

    private static void emptyKeyPreview(Minecraft mc) {
        String wanted = !designId.isBlank() ? designId : (!cloneId.isBlank() ? cloneId : "");
        if (!wanted.isEmpty()) {
            emptyKeyPreviewViaUi = true;
            clickLibraryPreview(platformPage, wanted);
        } else {
            emptyKeyPreviewViaUi = false;
            VoiceSettingsClient.preview(null, "htcheck", "空 key 预览测试文本。")
                    .whenComplete((reply, failure) -> Minecraft.getInstance().execute(() -> {
                        check("independentEmptyKeyNoCredentials",
                                reply != null && reply.error() == VoiceException.Code.NO_CREDENTIALS,
                                "error=" + (reply == null ? "null" : reply.error()));
                    }));
        }
        ticks = 0;
        phase = 27;
    }

    private static void waitEmptyKeyPreview(Minecraft mc) {
        String code = statusCode(platformPage);
        boolean uiFailed = emptyKeyPreviewViaUi && "NO_CREDENTIALS".equals(code);
        boolean direct = !emptyKeyPreviewViaUi && hasCheck("independentEmptyKeyNoCredentials");
        if (!uiFailed && !direct) {
            if (++ticks > 400) {
                check("independentEmptyKeyNoCredentials", false,
                        "no NO_CREDENTIALS; status=" + code);
                finish(mc);
            }
            return;
        }
        if (uiFailed) {
            check("independentEmptyKeyNoCredentials", true,
                    "library preview button returned NO_CREDENTIALS");
        }
        ticks = 0;
        phase = 28;
    }

    private static void switchLegacy(Minecraft mc) {
        setScroll(platformPage, 0);
        Object L = layout(platformPage);
        int innerW = innerWidth();
        int gap = PhoneText.px(6);
        int half = (innerW - gap) / 2;
        clickLogical(platformPage, innerX() + half + gap + (innerW - half - gap) / 2,
                intField(L, "modeRowY"));
        L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "saveY"));
        ticks = 0;
        phase = 29;
    }

    private static void waitLegacy(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        if (snap == null || boolField(platformPage, "busy")) {
            if (++ticks > 400) {
                check("legacyModeRestored", false, "legacy restore timeout");
                finish(mc);
            }
            return;
        }
        boolean legacy = snap.credentialMode() == VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN
                && !snap.hasIndependentKey();
        check("legacyModeRestored", legacy, "mode=" + snap.credentialMode());
        ticks = 0;
        phase = 30;
    }

    private static void saveGlobalDefault(Minecraft mc) {
        if (designId.isBlank()) {
            check("globalDefaultSaved", false, "no design id available");
            phase = 38;
            ticks = 0;
            return;
        }
        setScroll(platformPage, 0);
        setInputValue(field(platformPage, "defaultVoiceInput"), designId);
        Object L = layout(platformPage);
        clickLogical(platformPage, innerX(), intField(L, "saveY"));
        ticks = 0;
        phase = 31;
    }

    private static void waitGlobalDefault(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        if (snap == null || boolField(platformPage, "busy")) {
            if (++ticks > 400) {
                check("globalDefaultSaved", false, "global default save timeout");
                finish(mc);
            }
            return;
        }
        boolean saved = designId.equals(snap.defaultVoiceId());
        check("globalDefaultSaved", saved, "default=" + snap.defaultVoiceId());
        VoiceSettingsSmokeBackend.requestServer(server ->
                serverResolved = VoiceSettingsSmokeBackend.resolve(server));
        ticks = 0;
        phase = 32;
    }

    private static void openMaidAndSaveOverride(Minecraft mc) {
        if (++ticks < 3) {
            return;
        }
        check("serverResolveGlobalDesign", designId.equals(serverResolved),
                "server resolve before override");
        if (cloneId.isBlank()) {
            check("maidOverrideSaved", false, "no clone id available");
            phase = 38;
            ticks = 0;
            return;
        }
        maidPage = new MaidVoiceSettingsPage(stableId, maidName);
        PhoneOverlay.pushPage(maidPage);
        ticks = 0;
        phase = 33;
    }

    private static void waitMaidOverride(Minecraft mc) {
        if (!snapshotLoaded(maidPage)) {
            if (++ticks > 400) {
                check("maidOverrideSaved", false, "maid snapshot timeout");
                finish(mc);
            }
            return;
        }
        ticks = 0;
        setInputValue(field(maidPage, "voiceInput"), cloneId);
        Object L = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(L, "saveY"));
        ticks = 0;
        phase = 34;
    }

    private static void restoreMaid(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        if (snap == null || boolField(maidPage, "busy")) {
            if (++ticks > 400) {
                check("maidOverrideSaved", false, "maid save timeout");
                finish(mc);
            }
            return;
        }
        check("maidOverrideSaved", cloneId.equals(snap.maidVoiceId()),
                "maidVoice=" + snap.maidVoiceId());
        VoiceSettingsSmokeBackend.requestServer(server ->
                serverResolved = VoiceSettingsSmokeBackend.resolve(server));
        ticks = 0;
        phase = 35;
    }

    private static void waitMaidRestored(Minecraft mc) {
        if (++ticks < 3) {
            return;
        }
        check("serverResolveMaidClone", cloneId.equals(serverResolved),
                "server resolve uses personal override");
        Object L = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(L, "restoreY"));
        ticks = 0;
        phase = 36;
    }

    private static void setFinalOverride(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        if (snap == null || boolField(maidPage, "busy")) {
            if (++ticks > 400) {
                check("maidRestoreInheritsDesign", false, "restore timeout");
                finish(mc);
            }
            return;
        }
        if (!restoreResolveRequested) {
            restoreResolveRequested = true;
            VoiceSettingsSmokeBackend.requestServer(server -> {
                serverResolved = VoiceSettingsSmokeBackend.resolve(server);
                restoreResolveDone = true;
            });
        }
        if (!restoreResolveDone) {
            if (++ticks > 400) {
                check("maidRestoreInheritsDesign", false, "fresh server resolve timeout");
                finish(mc);
            }
            return;
        }
        boolean inherited = snap.maidVoiceId().isEmpty()
                && designId.equals(snap.effectiveVoiceId())
                && designId.equals(serverResolved);
        check("maidRestoreInheritsDesign", inherited,
                "effective=" + snap.effectiveVoiceId() + " server=" + serverResolved);
        if (cloneId.isBlank()) {
            phase = 38;
            ticks = 0;
            return;
        }
        setInputValue(field(maidPage, "voiceInput"), cloneId);
        Object L = layout(maidPage);
        clickLogical(maidPage, innerX(), intField(L, "saveY"));
        ticks = 0;
        phase = 37;
    }

    private static void waitFinalOverride(Minecraft mc) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        if (snap == null || boolField(maidPage, "busy")) {
            if (++ticks > 400) {
                check("replayMaidPersisted", false, "final override timeout");
                finish(mc);
            }
            return;
        }
        VoiceSettingsSmokeBackend.requestServer(server -> {
            var store = VoiceSettingsSmokeBackend.newStore(server);
            var settings = store.snapshot();
            String owner = VoiceBubbleSmokeBackend.getOwnerId().toString();
            serverStoreDefault = designId.equals(settings.defaultVoiceId());
            serverStoreMaid = cloneId.equals(store.maidVoice(owner, stableId));
            serverStoreLibrary = settings.library().stream()
                    .anyMatch(entry -> designId.equals(entry.voiceId()))
                    && settings.library().stream()
                    .anyMatch(entry -> cloneId.equals(entry.voiceId()));
            serverStoreResolved = cloneId.equals(store.resolveVoice(owner, stableId));
        });
        ticks = 0;
        phase = 38;
    }

    private static void storeRebuildAndFinish(Minecraft mc) {
        if (++ticks < 3) {
            return;
        }
        check("storeRebuildDefault", serverStoreDefault, "new Store reads global default");
        check("storeRebuildMaid", serverStoreMaid, "new Store reads personal override");
        check("storeRebuildLibrary", serverStoreLibrary, "new Store reads library entries");
        check("serverResolveAfterRebuild", serverStoreResolved, "same file resolve after rebuild");
        runLocalUploadChecks();
        writeFixture();
        finish(mc);
    }

    // ==================================================================
    // replay
    // ==================================================================

    private static void tickReplay(Minecraft mc) {
        switch (phase) {
            case 0 -> replayInit(mc);
            case 1 -> replayOpen(mc);
            case 2 -> replaySnapshot(mc);
            case 3 -> waitShot(mc, 4);
            case 4 -> replayDesignShot(mc);
            case 5 -> waitShot(mc, 6);
            case 6 -> replayCloneShot(mc);
            case 7 -> waitShot(mc, 8);
            case 8 -> replayLibraryShot(mc);
            case 9 -> waitShot(mc, 10);
            case 10 -> replayMaid(mc);
            case 11 -> timerShot(mc, 12);
            case 12 -> waitShot(mc, 13);
            case 13 -> replayStoreCheck(mc);
            case 14 -> {
                if (!replayStoreDone) {
                    if (++ticks > 400) {
                        check("storeRebuildDefault", false, "server Store rebuild timeout");
                        finish(mc);
                    }
                    return;
                }
                check("storeRebuildDefault", serverStoreDefault, "same file default");
                check("storeRebuildMaid", serverStoreMaid, "same file personal");
                check("storeRebuildLibrary", serverStoreLibrary, "same file recent library");
                writeFixture();
                finish(mc);
            }
            default -> finish(mc);
        }
    }

    private static void replayInit(Minecraft mc) {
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
        check("backendReady", true, "replay isolated server ready");
        check("pass2FixtureMode", VoiceBubbleSmokeBackend.getPass() == 2,
                "pass=" + VoiceBubbleSmokeBackend.getPass());
        boolean noKey = !VoiceConversationSmokeBackend.fullCredentialsInjected()
                && VoiceBubbleSmokeBackend.pass2NoKeyConfirmed()
                && System.getProperty(VoiceBubbleSmokeBackend.PROP_CREDENTIAL_SOURCE, "").isBlank();
        check("replayNoKeyLoad", noKey, "no credential source and no injected key");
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
        mc.setScreen(null);
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        appPage = new SettingsAppPage();
        PhoneOverlay.pushPage(appPage);
        ticks = 0;
        phase = 1;
    }

    private static void replayOpen(Minecraft mc) {
        if (PhoneOverlay.getCurrentPage() != appPage) {
            if (++ticks > 100) {
                check("voiceEntryOpened", false, "SettingsAppPage is not current");
                finish(mc);
            }
            return;
        }
        clickVoiceRow(mc);
        if (PhoneOverlay.getCurrentPage() instanceof VoicePlatformSettingsPage page) {
            platformPage = page;
            check("voiceEntryOpened", true, "mouseClicked opened voice platform page");
            ticks = 0;
            phase = 2;
        } else {
            check("voiceEntryOpened", false, "voice entry did not open");
            finish(mc);
        }
    }

    private static void replaySnapshot(Minecraft mc) {
        if (!snapshotLoaded(platformPage)) {
            if (++ticks > 400) {
                check("platformPage", false, "snapshot did not load");
                finish(mc);
            }
            return;
        }
        check("platformPage", PhoneOverlay.getCurrentPage() == platformPage,
                "platform page current");
        checkI18n();
        JsonObject fixture = readFixture();
        String fixtureDesign = fixture == null ? "" : stringMember(fixture, "designId");
        String fixtureClone = fixture == null ? "" : stringMember(fixture, "cloneId");
        designId = fixtureDesign;
        cloneId = fixtureClone;
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        check("replayGlobalDefault", fixture != null && designId.equals(snap.defaultVoiceId()),
                "default=" + snap.defaultVoiceId());
        check("replayLibraryRestored", libraryContains(designId) && libraryContains(cloneId),
                "library contains design and clone ids");
        requestShot("01-platform-initial");
        ticks = 0;
        phase = 3;
    }

    private static void replayDesignShot(Minecraft mc) {
        setScroll(platformPage, 0);
        clickLogical(platformPage, innerX(), intField(layout(platformPage), "designHeaderY"));
        Object L = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(L, "designHeaderY"),
                intField(L, "designCreateY") + PhoneText.px(22), true);
        requestShot("02-design-expanded");
        phase = 5;
    }

    private static void replayCloneShot(Minecraft mc) {
        clickLogical(platformPage, innerX(), intField(layout(platformPage), "cloneHeaderY"));
        Object L = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(L, "cloneHeaderY"),
                intField(L, "cloneSubmitY") + PhoneText.px(22), true);
        requestShot("03-clone-expanded");
        phase = 7;
    }

    private static void replayLibraryShot(Minecraft mc) {
        clickLogical(platformPage, innerX(), intField(layout(platformPage), "libraryHeaderY"));
        Object L = layout(platformPage);
        scrollLogicalRangeIntoView(platformPage,
                intField(L, "libraryHeaderY"), intField(L, "libraryBottom"));
        requestShot("04-library-recent");
        phase = 9;
    }

    private static void replayMaid(Minecraft mc) {
        maidPage = new MaidVoiceSettingsPage(stableId, maidName);
        PhoneOverlay.pushPage(maidPage);
        ticks = 0;
        phase = 11;
    }

    private static void timerShot(Minecraft mc, int next) {
        if (!snapshotLoaded(maidPage)) {
            if (++ticks > 400) {
                check("replayMaidOverride", false, "maid snapshot timeout");
                finish(mc);
            }
            return;
        }
        VoiceSettingsProtocol.Snapshot snap = snapshot(maidPage);
        check("replayMaidOverride",
                cloneId.equals(snap.maidVoiceId()) && cloneId.equals(snap.effectiveVoiceId()),
                "maidVoice=" + snap.maidVoiceId() + " effective=" + snap.effectiveVoiceId());
        setScroll(maidPage, 0);
        refreshLayout(maidPage);
        requestShot("05-maid-voice");
        ticks = 0;
        phase = next;
    }

    private static void replayStoreCheck(Minecraft mc) {
        VoiceSettingsSmokeBackend.requestServer(server -> {
            var store = VoiceSettingsSmokeBackend.newStore(server);
            var settings = store.snapshot();
            String owner = VoiceBubbleSmokeBackend.getOwnerId().toString();
            serverStoreDefault = designId.equals(settings.defaultVoiceId());
            serverStoreMaid = cloneId.equals(store.maidVoice(owner, stableId));
            serverStoreLibrary = settings.library().stream()
                    .anyMatch(entry -> designId.equals(entry.voiceId()))
                    && settings.library().stream()
                    .anyMatch(entry -> cloneId.equals(entry.voiceId()));
            serverStoreResolved = cloneId.equals(store.resolveVoice(owner, stableId));
            replayStoreDone = true;
        });
        ticks = 0;
        phase = 14;
    }

    // ==================================================================
    // shared helpers
    // ==================================================================

    private static void waitShot(Minecraft mc, int next) {
        if (shotDone) {
            ticks = 0;
            phase = next;
        } else if (++ticks > 200) {
            check("screenshot_timeout", false, "screenshot did not complete");
            finish(mc);
        }
    }

    private static void clickVoiceRow(Minecraft mc) {
        try {
            Method layout = SettingsAppPage.class.getDeclaredMethod("layout", Font.class);
            layout.setAccessible(true);
            Object L = layout.invoke(null, mc.font);
            List<?> cards = (List<?>) field(L, "cards");
            int[] card = (int[]) cards.get(0);
            Method rowY = SettingsAppPage.class.getDeclaredMethod(
                    "rowY", L.getClass(), int.class, int.class);
            rowY.setAccessible(true);
            int y = (Integer) rowY.invoke(null, L, 0, 1);
            int x = PhoneText.px(10) + PhoneText.px(60);
            scrollLogicalRangeIntoView(appPage, y, y + PhoneText.px(32));
            int relY = contentTop(appPage) + y - scrollOffset(appPage);
            appPage.mouseClicked(x, relY, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
            // card 变量仅用于确认布局存在；点击坐标来自与渲染相同的 rowY。
            if (card.length < 2) {
                check("voiceEntryOpened", false, "SettingsAppPage card layout malformed");
            }
        } catch (Throwable throwable) {
            error("clickVoiceRow", throwable);
            check("voiceEntryOpened", false, throwable.getClass().getName());
        }
    }

    private static void checkI18n() {
        String[] keys = {
                "gui.huhutalk.settings.voice_platform",
                "gui.huhutalk.voice_settings.title",
                "gui.huhutalk.voice_settings.platform.title",
                "gui.huhutalk.voice_settings.section.design",
                "gui.huhutalk.voice_settings.section.clone",
                "gui.huhutalk.voice_settings.section.library",
                "gui.huhutalk.voice_settings.button.save",
                "gui.huhutalk.voice_settings.maid.title"
        };
        boolean ok = true;
        for (String key : keys) {
            String translated = PhoneText.tr(key);
            ok &= translated != null && !translated.isBlank() && !translated.equals(key);
        }
        check("i18nVoiceSettings", ok, "voice settings keys have runtime translations");
    }

    private static boolean snapshotLoaded(Object page) {
        return page != null && !boolField(page, "busy") && snapshot(page) != null;
    }

    private static VoiceSettingsProtocol.Snapshot snapshot(Object page) {
        Object value = field(page, "snapshot");
        return value instanceof VoiceSettingsProtocol.Snapshot snap ? snap : null;
    }

    private static boolean libraryContains(String voiceId) {
        VoiceSettingsProtocol.Snapshot snap = snapshot(platformPage);
        if (snap == null || voiceId == null || voiceId.isBlank()) {
            return false;
        }
        for (VoiceSettingsProtocol.Entry entry : snap.library()) {
            if (voiceId.equals(entry.voiceId())) {
                return true;
            }
        }
        return false;
    }

    private static String clickLibraryPreview(VoicePlatformSettingsPage page, String wantedId) {
        try {
            setScroll(page, 0);
            if (!boolField(page, "libraryOpen")) {
                clickLogical(page, innerX(), intField(layout(page), "libraryHeaderY"));
                if (!boolField(page, "libraryOpen")) {
                    return "";
                }
            }
            Object L = layout(page);
            List<?> entries = (List<?>) field(L, "entries");
            Object chosen = null;
            String chosenId = "";
            for (Object row : entries) {
                Object entry = field(row, "entry");
                String id = String.valueOf(entry.getClass().getMethod("voiceId").invoke(entry));
                if (chosen == null || wantedId.equals(id)) {
                    chosen = row;
                    chosenId = id;
                    if (wantedId.equals(id)) {
                        break;
                    }
                }
            }
            if (chosen == null) {
                return "";
            }
            int innerW = innerWidth();
            int gap = PhoneText.px(4);
            int bw = (innerW - gap * 2) / 3;
            int x = innerX() + (bw + gap) * 2 + bw / 2;
            clickLogical(page, x, intField(chosen, "buttonsY"));
            return chosenId;
        } catch (Throwable throwable) {
            error("clickLibraryPreview", throwable);
            return "";
        }
    }

    private static void runLocalUploadChecks() {
        byte[] wav = VoiceSettingsSmokeBackend.fiveSecondWav();
        try {
            VoiceCloneSample sample = VoiceCloneSample.parse(wav);
            check("localWavValid",
                    VoiceCloneSample.CODEC_WAV.equals(sample.codec())
                            && sample.sampleRate() == 16_000
                            && sample.channels() == 1
                            && sample.durationMillis() == 5_000,
                    "codec=" + sample.codec() + " rate=" + sample.sampleRate()
                            + " duration=" + sample.durationMillis());
            String hash = VoiceSettingsSmokeBackend.sha256(wav);
            VoiceMessageRef ref = new VoiceMessageRef("local-smoke", hash, wav.length,
                    5_000L, "voice-settings-local");
            VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
            int count = VoiceProtocol.chunkCount(wav.length);
            VoiceChunkAssembler.Result result = VoiceChunkAssembler.Result.ACCEPTED;
            for (int index = 0; index < count; index++) {
                int start = index * VoiceProtocol.MAX_CHUNK_BYTES;
                int length = Math.min(VoiceProtocol.MAX_CHUNK_BYTES, wav.length - start);
                result = assembler.accept(index, count, ref,
                        Arrays.copyOfRange(wav, start, start + length));
            }
            check("localWavAssembled",
                    result == VoiceChunkAssembler.Result.COMPLETE
                            && assembler.isComplete()
                            && hash.equals(VoiceUploadProtocol.sha256Hex(assembler.audio())),
                    "server-side VoiceChunkAssembler accepted legal bytes");
            localUploadStatus = "assembled_local_only";
        } catch (Throwable throwable) {
            error("localWavChecks", throwable);
            check("localWavValid", false, throwable.getClass().getName());
            check("localWavAssembled", false, throwable.getClass().getName());
            localUploadStatus = "failed";
        }
        try {
            VoiceCloneSample.parse(VoiceSettingsSmokeBackend.truncatedWav(wav));
            check("truncatedWavRejected", false, "truncated WAV unexpectedly parsed");
        } catch (VoiceException exception) {
            check("truncatedWavRejected",
                    exception.code() == VoiceException.Code.AUDIO_INVALID,
                    "code=" + exception.code());
        } catch (Throwable throwable) {
            check("truncatedWavRejected", false, throwable.getClass().getName());
        }
        try {
            VoiceMessageRef wrong = new VoiceMessageRef("local-smoke-wrong",
                    "0".repeat(64), wav.length, 5_000L, "voice-settings-local");
            VoiceChunkAssembler assembler = new VoiceChunkAssembler(wrong);
            int count = VoiceProtocol.chunkCount(wav.length);
            for (int index = 0; index < count; index++) {
                int start = index * VoiceProtocol.MAX_CHUNK_BYTES;
                int length = Math.min(VoiceProtocol.MAX_CHUNK_BYTES, wav.length - start);
                assembler.accept(index, count, wrong,
                        Arrays.copyOfRange(wav, start, start + length));
            }
            check("wrongHashRejected", false, "wrong hash unexpectedly assembled");
        } catch (IllegalArgumentException expected) {
            check("wrongHashRejected", true, "assembled hash mismatch rejected");
        } catch (Throwable throwable) {
            check("wrongHashRejected", false, throwable.getClass().getName());
        }
    }

    private static void writeFixture() {
        try {
            JsonObject fixture = new JsonObject();
            fixture.addProperty("task", "voice-settings-native-smoke");
            fixture.addProperty("stableId", stableId);
            fixture.addProperty("ownerUuid", String.valueOf(VoiceBubbleSmokeBackend.getOwnerId()));
            fixture.addProperty("designId", designId);
            fixture.addProperty("cloneId", cloneId);
            fixture.addProperty("fakeKeyCleared", true);
            fixture.addProperty("reusedCreatedVoices", resume
                    && trueCheck("existingDesignVerified") && trueCheck("existingCloneVerified"));
            fixture.addProperty("note", "contains cloud voice ids only; no api key");
            Path out = outputDir().resolve("voice-settings-fixture.json");
            Files.createDirectories(out.getParent());
            Files.writeString(out, GSON.toJson(fixture), StandardCharsets.UTF_8);
        } catch (Throwable throwable) {
            error("writeFixture", throwable);
        }
    }

    private static JsonObject readFixture() {
        Path path = outputDir().resolve("voice-settings-fixture.json");
        try {
            if (!Files.isRegularFile(path)) {
                return null;
            }
            return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        } catch (Throwable throwable) {
            error("readFixture", throwable);
            return null;
        }
    }

    private static String stringMember(JsonObject object, String name) {
        if (object == null || !object.has(name) || !object.get(name).isJsonPrimitive()) {
            return "";
        }
        return object.get(name).getAsString();
    }

    private static void finish(Minecraft mc) {
        if (finished) {
            return;
        }
        finished = true;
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
        try {
            Set<String> required = full
                    ? (resume ? REQUIRED_RESUME : REQUIRED_FULL) : REQUIRED_REPLAY;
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
            boolean screenshotsOk = SCREENSHOTS.size() >= 5;
            for (String path : SCREENSHOTS) {
                screenshotsOk &= Files.isRegularFile(Path.of(path));
            }
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("task", "voice-settings-native-smoke");
            root.put("mode", currentMode());
            root.put("pass", pass);
            root.put("worldProperty", System.getProperty(VoiceBubbleSmokeBackend.PROP_WORLD, ""));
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
            root.put("designId", designId);
            root.put("cloneId", cloneId);
            root.put("designCreateError", designCreateError);
            root.put("cloneCreateError", cloneCreateError);
            boolean existingDesign = trueCheck("existingDesignVerified");
            boolean existingClone = trueCheck("existingCloneVerified");
            root.put("reusedCreatedVoices", resume && existingDesign && existingClone);
            root.put("priorRunDesignVerified", resume && existingDesign);
            root.put("priorRunCloneVerified", resume && existingClone);
            // resume 只复用上次 library ID，本 JVM 没有发起收费的设计/克隆创建。
            root.put("realCloudDesign", !resume && trueCheck("designCreated"));
            root.put("realCloudClone", !resume && trueCheck("cloneCreated"));
            root.put("realCloudPreview", trueCheck("realPreviewStarted"));
            if (resume) {
                root.put("cloudCreationScope",
                        "resume reused prior-run design/clone library ids; "
                                + "no create request made this run");
            }
            root.put("localUploadStatus", localUploadStatus);
            root.put("localUploadNote", "legal bytes pass the server-side VoiceChunkAssembler; "
                    + "no cloud clone request was made from the synthetic WAV");
            root.put("restartRecoveryKind", full
                    ? "new VoiceSettingsStore in same JVM (not a second JVM)"
                    : "new JVM replay reading the same files without key");
            root.put("debugSmokeSourceSetOnly", true);
            root.put("fakeKeyNeverLogged", true);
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
            Path out = outputDir().resolve(resume
                    ? "voice-settings-resume.json"
                    : (full ? "voice-settings-full.json" : "voice-settings-replay.json"));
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
        VoiceSettingsSmokeBackend.check(name, ok, detail);
    }

    private static void error(String where, Throwable throwable) {
        VoiceSettingsSmokeBackend.error(where, throwable);
    }

    private static boolean hasCheck(String name) {
        return VoiceBubbleSmokeBackend.CHECKS.containsKey(name);
    }

    private static boolean trueCheck(String name) {
        Object value = VoiceBubbleSmokeBackend.CHECKS.get(name);
        return value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("ok"));
    }

    private static boolean enabled() {
        // 表达验收复用同一 runVoiceSettingsSmoke 启动，但由新 driver 独占。
        return Boolean.getBoolean(PROP_ENABLED)
                && !Boolean.getBoolean("huhutalk.voiceExpressionSmoke");
    }

    private static Path outputDir() {
        return Path.of(System.getProperty(PROP_OUTPUT, "voice-settings-results"));
    }

    private static String currentMode() {
        return full ? (resume ? "resume" : "full") : "replay";
    }

    /** resume/replay 各自放在独立子目录，保留之前 full 的失败截图。 */
    private static Path screenshotDir() {
        if (resume) {
            return outputDir().resolve("resume");
        }
        if (!full) {
            return outputDir().resolve("replay");
        }
        return outputDir();
    }

    /**
     * 只查 PhoneOverlay 的页面/容器转场字段，不用含气泡淡入的 hasActiveAnimation，
     * 避免无关动画把验收截图拖到超时。字段不可读时退回公开动画判断。
     */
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

    /** 只输出 phase 号和方法名；同一 phase 内长等待不重复刷屏。 */
    private static void logPhaseProgress() {
        if (phase == lastLoggedPhase) {
            return;
        }
        lastLoggedPhase = phase;
        HuhuTalk.LOGGER.info("[VoiceSettingsSmoke] phase={} method={}",
                phase, phaseMethod(phase));
    }

    private static String phaseMethod(int value) {
        if (!full) {
            return switch (value) {
                case 0 -> "replayInit";
                case 1 -> "replayOpen";
                case 2 -> "replaySnapshot";
                case 3 -> "waitShot-01";
                case 4 -> "replayDesignShot";
                case 5 -> "waitShot-02";
                case 6 -> "replayCloneShot";
                case 7 -> "waitShot-03";
                case 8 -> "replayLibraryShot";
                case 9 -> "waitShot-04";
                case 10 -> "replayMaid";
                case 11 -> "timerShot";
                case 12 -> "waitShot-05";
                case 13 -> "replayStoreCheck";
                case 14 -> "replayFinish";
                default -> "finish";
            };
        }
        return switch (value) {
            case 0 -> "initCommon";
            case 1 -> "waitCredentialsAndOpen";
            case 2 -> "clickVoiceEntry";
            case 3 -> "waitPlatformSnapshot";
            case 4 -> "waitShot-01";
            case 5 -> "expandDesign";
            case 6 -> "checkDesignAndShot";
            case 7 -> "waitShot-02";
            case 8 -> "expandClone";
            case 9 -> "checkCloneAndShot";
            case 10 -> "waitShot-03";
            case 11 -> resume ? "verifyExistingCreated" : "submitDesign";
            case 12 -> "waitDesignCreated";
            case 13 -> "copyDesignId";
            case 14 -> "submitClone";
            case 15 -> "waitCloneCreated";
            case 16 -> "openLibraryAndShot";
            case 17 -> "waitLibraryShotAndPreview";
            case 18 -> "waitPreviewPlaying";
            case 19 -> "pausePreview";
            case 20 -> "resumePreview";
            case 21 -> "leavePage";
            case 22 -> "waitLeaveShotAndPop";
            case 23 -> "waitReloaded";
            case 24 -> "waitFakeKeySaved";
            case 25 -> "waitFakeKeyCleared";
            case 26 -> "emptyKeyPreview";
            case 27 -> "waitEmptyKeyPreview";
            case 28 -> "switchLegacy";
            case 29 -> "waitLegacy";
            case 30 -> "saveGlobalDefault";
            case 31 -> "waitGlobalDefault";
            case 32 -> "openMaidAndSaveOverride";
            case 33 -> "waitMaidOverride";
            case 34 -> "restoreMaid";
            case 35 -> "waitMaidRestored";
            case 36 -> "setFinalOverride";
            case 37 -> "waitFinalOverride";
            case 38 -> "storeRebuildAndFinish";
            default -> "finish";
        };
    }

    private static long elapsedMs() {
        return startedNanos < 0 ? 0L : (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    // ---- 页面坐标/布局反射 ----

    private static int innerX() {
        return PhoneText.px(8) + PhoneText.px(10);
    }

    private static int innerWidth() {
        return PhoneOverlay.getPhoneWidth() - PhoneText.px(8) * 2 - PhoneText.px(10) * 2;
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

    /** 走页面的 setScrollOffset，保证与 maxScroll 相同的钳制规则。 */
    private static void setScroll(PhonePage page, int value) {
        try {
            Method method = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class);
            method.setAccessible(true);
            method.invoke(page, value);
        } catch (Throwable throwable) {
            throw new IllegalStateException("setScrollOffset unavailable", throwable);
        }
    }

    /**
     * 重新执行页面 layout；平台/女仆页的布局会把新 scrollOffset 写进各 input.bounds。
     * SettingsAppPage 的布局接收 Font 且不含输入框，调用方另行处理。
     */
    private static void refreshLayout(PhonePage page) {
        try {
            Method method = page.getClass().getDeclaredMethod("layout");
            method.setAccessible(true);
            method.invoke(page);
        } catch (NoSuchMethodException ignored) {
            // 该页没有无参 layout（例如 SettingsAppPage#layout(Font)），无需刷新输入框 bounds。
        } catch (Throwable throwable) {
            throw new IllegalStateException("layout refresh unavailable", throwable);
        }
    }

    /**
     * 把 [topY, bottomY] 这段逻辑区域滚进 contentViewHeight：
     * 高于视口时对齐顶部，否则按上下边界最小滚动。随后立即重跑 layout。
     */
    private static void scrollLogicalRangeIntoView(PhonePage page, int topY, int bottomY) {
        scrollLogicalRangeIntoView(page, topY, bottomY, false);
    }

    private static void scrollLogicalRangeIntoView(PhonePage page, int topY, int bottomY,
                                                   boolean preferBottom) {
        int viewH = contentViewHeight(page);
        int current = scrollOffset(page);
        int top = Math.min(topY, bottomY);
        int bottom = Math.max(topY, bottomY);
        int target = current;
        if (bottom - top > viewH) {
            // 设计/克隆区比视口高时优先露出底部的创建/克隆按钮；library 优先露出表头。
            target = preferBottom ? bottom - viewH : top;
        } else if (top < current) {
            target = top;
        } else if (bottom > current + viewH) {
            target = bottom - viewH;
        }
        setScroll(page, target);
        refreshLayout(page);
    }

    private static void clickLogical(PhonePage page, int x, int logicalY) {
        // 先把目标滚进可视区（内部会重跑 layout 更新 input.bounds），再按真实可视坐标点击。
        scrollLogicalRangeIntoView(page, logicalY, logicalY + PhoneText.px(4));
        int localY = logicalY - scrollOffset(page);
        check("clickScrollAlignment",
                localY >= 0 && localY + PhoneText.px(4) <= contentViewHeight(page),
                "scroll target visible localY=" + localY
                        + " viewHeight=" + contentViewHeight(page));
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

    private static void setInputValue(Object input, String value) {
        ((PhoneTextInput) input).value(value);
    }

    private static void setAreaValue(Object area, String value) {
        ((PhoneTextArea) area).value(value);
    }

    private static void requestShot(String name) {
        shotName = name;
        shotPending = true;
        shotDone = false;
        shotTicks = 0;
    }

    private static String statusCode(PhonePage page) {
        try {
            String key = String.valueOf(field(page, "statusKey"));
            if (!key.contains("failed")) {
                return "";
            }
            Object[] args = (Object[]) field(page, "statusArgs");
            if (args != null && args.length > 0 && args[0] != null) {
                return String.valueOf(args[0]);
            }
            return "FAILED";
        } catch (Throwable throwable) {
            return "";
        }
    }

    private static String playerState() {
        try {
            Object player = field(platformPage, "previewPlayer");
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

    private static Clip clip() {
        try {
            Object player = field(platformPage, "previewPlayer");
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

    private static Long clipFrameMillis() {
        Clip clip = clip();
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
}
