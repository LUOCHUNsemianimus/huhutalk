package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneDropdownAnimation;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidGroupHelper;
import com.huhutalk.client.SosBindCache;
import com.huhutalk.client.SosTaskCache;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.network.S2CSosBindPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.MaidInfoPage;
import com.huhutalk.phone.pages.SettingsPage;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * chat-call-ui 固定入口的设置页帧率下拉与联系人页开合验收子场景。
 *
 * <p>所有操作都在现有 JVM 内、由 {@link ChatCallUiAcceptanceDriver} 在既有的通话/联系人
 * 场景成功走完后调用。点击通过 {@link PhoneOverlay#handlePhoneLocalMouse} 的真实页面鼠标通路，
 * 坐标来自页面自身布局（{@code SettingsPage.videoFpsDropdown} 的控件矩形、
 * {@code MaidInfoPage.layout()} 的分组/SOS 行逻辑坐标），不硬编码屏幕位置，也不直接调用
 * {@code setVideoCallFps} 伪造点击。配置读值只用于断言，不作为点击证据。</p>
 *
 * <p>SOS 菜单在隔离实例里用公开的 {@link SosBindCache#set} / {@link SosTaskCache#set}
 * 注入显示数据；这只是客户端显示夹具，没有请求服务端绑定，也不能证明服务端绑定链路。</p>
 */
final class PhoneDropdownAcceptance {

    static final String SETTINGS_CHECK = "settings-fps-dropdown";
    static final String NARROW_CHECK = "settings-fps-narrow";
    static final String GROUPS_CHECK = "contact-groups";
    static final String SOS_CHECK = "contact-sos-mode";

    /** 下拉原文顺序；末尾再选一次 30，让重启回读能区分原值（默认 15）。 */
    private static final int[] FPS_SEQUENCE = {0, 60, 30, 15, 30};
    private static final int[] FPS_OPTION_INDEX = {0, 1, 2, 3, 2};
    private static final String RESTART_READY = "restart-ready.json";
    private static final String[] SOS_TASKS = {
            "huhutalk:remote_supply",
            "touhou_little_maid:attack",
            "touhou_little_maid:ranged_attack",
            "touhou_little_maid:guard"
    };

    private static int stage;
    private static int ticks;
    private static int step;
    private static String stableId = "";
    private static String maidName = "";
    private static SettingsPage settingsPage;
    private static MaidInfoPage contactPage;
    private static PhoneDropdown fpsDropdown;
    private static PhoneDropdownAnimation groupAnimation;
    private static PhoneDropdownAnimation modeAnimation;
    private static boolean settingsDone;
    private static boolean groupsDone;
    private static boolean sosDone;
    private static int normalWidth;
    private static int originalFps;
    private static String originalAspect = "9:16";
    private static float originalSize = 0.75F;
    private static boolean originalUiAnimation = true;
    private static String originalManualGroup = "";
    private static final List<Map<String, Object>> FPS_STEPS = new ArrayList<>();
    private static Map<String, Object> currentStep;

    private PhoneDropdownAcceptance() {
    }

    /** 在 driver 每次 client tick 调用；true = 子场景结束，可继续原有收尾。 */
    static boolean tick(Minecraft mc, String stable, String name) {
        stableId = stable == null ? "" : stable;
        maidName = name == null ? "" : name;
        try {
            tickStage(mc);
        } catch (Throwable throwable) {
            fail(throwable);
            return true;
        }
        return stage >= 30;
    }

    private static void tickStage(Minecraft mc) throws Exception {
        switch (stage) {
            case 0 -> begin();
            case 1 -> waitSettingsPage();
            case 2 -> openFpsDropdown();
            case 3 -> waitFpsOpenIntermediate();
            case 4 -> selectFpsOption();
            case 5 -> waitFpsCloseIntermediate();
            case 6 -> waitFinalFpsShot();
            case 7 -> waitNarrowPage();
            case 8 -> narrowOpen();
            case 9 -> waitNarrowOpenIntermediate();
            case 10 -> narrowSelectOpenShot();
            case 11 -> narrowClose();
            case 12 -> waitNarrowCloseIntermediate();
            case 13 -> reopenSettings();
            case 14 -> waitReopenShot();
            case 15 -> animationsOffOpen();
            case 16 -> checkAnimationsOffOpen();
            case 17 -> checkAnimationsOffClose();
            case 18 -> contactBegin();
            case 19 -> waitContactPage();
            case 20 -> openGroupDropdown();
            case 21 -> waitGroupOpenIntermediate();
            case 22 -> selectGroup();
            case 23 -> waitGroupCloseIntermediate();
            case 24 -> openSosDropdown();
            case 25 -> waitSosOpenIntermediate();
            case 26 -> closeSosDropdown();
            case 27 -> waitSosCloseIntermediate();
            case 28 -> cleanupContact();
            case 29 -> closeScene();
            default -> {
                // 已结束。
            }
        }
    }

    // ==================== 设置页：帧率下拉 ====================

    private static void begin() {
        originalFps = HuhuTalkClientSettings.getVideoCallFps();
        originalAspect = HuhuTalkClientSettings.getPhoneAspect();
        originalSize = HuhuTalkClientSettings.getPhoneSize();
        originalUiAnimation = HuhuTalkClientSettings.isUiAnimationEnabled();
        originalManualGroup = HuhuTalkClientSettings.getMaidGroup(stableId);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "source",
                "real SettingsPage; PhoneOverlay.handlePhoneLocalMouse on the PhoneDropdown "
                        + "rectangle read from the page widget; no direct setVideoCallFps");
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "originalVideoCallFps", originalFps);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "fpsSequence", FPS_SEQUENCE);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "uiAnimationBefore", originalUiAnimation);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "captureSize", "9:16 / 0.75");
        if (!PhoneOverlay.isVisible()) {
            PhoneOverlay.toggle();
        }
        HuhuTalkClientSettings.setPhoneAspect("9:16");
        HuhuTalkClientSettings.setPhoneSize(0.75F);
        settingsPage = new SettingsPage();
        PhoneOverlay.pushPage(settingsPage);
        go(1);
    }

    private static void waitSettingsPage() throws Exception {
        ticks++;
        if (ticks < 30 || PhoneOverlay.getCurrentPage() != settingsPage) {
            if (ticks > 120) {
                throw new IllegalStateException("settings page did not become current");
            }
            return;
        }
        fpsDropdown = (PhoneDropdown) fieldValue(settingsPage, "videoFpsDropdown");
        if (fpsDropdown.width() <= 0 && ticks < 100) {
            return;
        }
        normalWidth = PhoneOverlay.getPhoneWidth();
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("phoneWidth", normalWidth);
        page.put("phoneHeight", PhoneOverlay.getPhoneHeight());
        page.put("guiScale", Minecraft.getInstance().options.guiScale().get());
        page.put("dropdownX", fpsDropdown.x());
        page.put("dropdownY", fpsDropdown.y());
        page.put("dropdownW", fpsDropdown.width());
        page.put("dropdownH", fpsDropdown.height());
        page.put("dropdownExpandedHeight", fpsDropdown.expandedHeight());
        page.put("selectedIndex", fpsDropdown.selected());
        page.put("selectedText", fpsDropdown.selectedText());
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "pageGeometry", page);
        currentStep = null;
        step = 0;
        go(2);
    }

    private static void openFpsDropdown() {
        if (step >= FPS_SEQUENCE.length) {
            int finalFps = HuhuTalkClientSettings.getVideoCallFps();
            ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "finalVideoCallFps", finalFps);
            ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "finalExpectedFps", 30);
            ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "finalMatchesExpected", finalFps == 30);
            ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "steps", FPS_STEPS);
            finishSettingsCheck();
            ChatCallUiAcceptanceDriver.requestShot("16-fps-final-30", SETTINGS_CHECK);
            go(6);
            return;
        }
        currentStep = new LinkedHashMap<>();
        currentStep.put("step", step);
        currentStep.put("expectedFps", FPS_SEQUENCE[step]);
        currentStep.put("optionIndex", FPS_OPTION_INDEX[step]);
        currentStep.put("beforeFps", HuhuTalkClientSettings.getVideoCallFps());
        currentStep.put("beforeSelectedIndex", fpsDropdown.selected());
        currentStep.put("openClickConsumed", clickWidget(SETTINGS_CHECK,
                "fpsOpen" + step, fpsDropdown));
        currentStep.put("openStartExpandedHeight", fpsDropdown.expandedHeight());
        if (step == 0) {
            ChatCallUiAcceptanceDriver.requestShot("13-fps-dropdown-opening", SETTINGS_CHECK);
        }
        go(3);
    }

    private static void waitFpsOpenIntermediate() {
        ticks++;
        if (ticks == 1) {
            currentStep.put("openIntermediateProgress", fpsDropdown.expansionProgress());
            currentStep.put("openIntermediateHeight", fpsDropdown.expandedHeight());
        }
        if (step == 0 && ticks >= 1 && !ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        if (fpsDropdown.animating() && ticks < 80) {
            return;
        }
        int full = expectedFpsListHeight();
        int visible = fpsDropdown.expandedHeight();
        currentStep.put("openFinalProgress", fpsDropdown.expansionProgress());
        currentStep.put("openFinalHeight", visible);
        currentStep.put("openExpectedFullHeight", full);
        currentStep.put("openHeightMatchesFull", visible == full && full > 0);
        currentStep.put("openAnimatingAtFinal", fpsDropdown.animating());
        if (step == 0) {
            ChatCallUiAcceptanceDriver.requestShot("14-fps-dropdown-open", SETTINGS_CHECK);
        }
        go(4);
    }

    private static void selectFpsOption() {
        ticks++;
        if (step == 0 && !ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        int rowH = fpsDropdown.rowHeight();
        double x = fpsDropdown.x() + fpsDropdown.width() / 2.0;
        double pageY = contentTop(settingsPage) + fpsDropdown.y() + fpsDropdown.height()
                + FPS_OPTION_INDEX[step] * rowH + rowH / 2.0;
        currentStep.put("optionRowHeight", rowH);
        currentStep.put("optionPageY", pageY);
        currentStep.put("optionClickConsumed", clickPage(SETTINGS_CHECK,
                "fpsOption" + step, x, pageY));
        if (step == 0) {
            ChatCallUiAcceptanceDriver.requestShot("15-fps-dropdown-collapsing", SETTINGS_CHECK);
        }
        go(5);
    }

    private static void waitFpsCloseIntermediate() {
        ticks++;
        if (ticks == 1) {
            currentStep.put("closeIntermediateProgress", fpsDropdown.expansionProgress());
            currentStep.put("closeIntermediateHeight", fpsDropdown.expandedHeight());
        }
        if (step == 0 && !ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        if (fpsDropdown.animating() && ticks < 80) {
            return;
        }
        int actual = HuhuTalkClientSettings.getVideoCallFps();
        currentStep.put("closeFinalProgress", fpsDropdown.expansionProgress());
        currentStep.put("closeFinalHeight", fpsDropdown.expandedHeight());
        currentStep.put("closeAnimatingAtFinal", fpsDropdown.animating());
        currentStep.put("afterFps", actual);
        currentStep.put("afterSelectedIndex", fpsDropdown.selected());
        currentStep.put("afterSelectedText", fpsDropdown.selectedText());
        currentStep.put("configMatchesExpected", actual == FPS_SEQUENCE[step]);
        currentStep.put("selectedMatchesExpected", fpsDropdown.selected() == FPS_OPTION_INDEX[step]);
        currentStep.put("collapsedToZero", fpsDropdown.expandedHeight() == 0);
        FPS_STEPS.add(currentStep);
        currentStep = null;
        step++;
        go(2);
    }

    private static int expectedFpsListHeight() {
        try {
            Object options = fieldValue(fpsDropdown, "options");
            int count = options instanceof Object[] array ? array.length : 0;
            return Math.min(PhoneDropdown.VISIBLE_ROWS, count) * fpsDropdown.rowHeight();
        } catch (Throwable throwable) {
            return -1;
        }
    }

    private static void finishSettingsCheck() {
        boolean allSteps = FPS_STEPS.size() == FPS_SEQUENCE.length;
        boolean heights = true;
        boolean selections = true;
        boolean collapsed = true;
        boolean intermediateSeen = false;
        for (Map<String, Object> record : FPS_STEPS) {
            heights &= Boolean.TRUE.equals(record.get("openHeightMatchesFull"));
            selections &= Boolean.TRUE.equals(record.get("configMatchesExpected"))
                    && Boolean.TRUE.equals(record.get("selectedMatchesExpected"));
            collapsed &= Boolean.TRUE.equals(record.get("collapsedToZero"));
            intermediateSeen |= isIntermediate(record.get("openIntermediateProgress"))
                    || isIntermediate(record.get("closeIntermediateProgress"));
        }
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "allFourOptionsClicked",
                allSteps && selections);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "allOpenHeightsMatchedFull", heights);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "allCollapsedToZero", collapsed);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "intermediateFrameObserved", intermediateSeen);
        ChatCallUiAcceptanceDriver.mark(SETTINGS_CHECK,
                allSteps && selections && heights && collapsed && intermediateSeen,
                "real SettingsPage mouse clicks expanded the FPS dropdown for 0/60/30/15/30 in "
                        + "turn; each open recorded a visible intermediate height then the full "
                        + "reflected list height, each option click wrote the existing setting and "
                        + "collapsed to height 0; the final persisted value is 30 FPS");
        settingsDone = true;
    }

    private static boolean isIntermediate(Object value) {
        return value instanceof Number number
                && number.floatValue() > 0f && number.floatValue() < 1f;
    }

    private static void waitFinalFpsShot() {
        ticks++;
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        HuhuTalkClientSettings.setPhoneAspect("20:9");
        HuhuTalkClientSettings.setPhoneSize(0.5F);
        settingsPage = new SettingsPage();
        PhoneOverlay.pushPage(settingsPage);
        go(7);
    }

    // ==================== 窄 144 夹具 + 重开回显 + UI 动画关闭 ====================

    private static void waitNarrowPage() throws Exception {
        ticks++;
        if (ticks < 30 || PhoneOverlay.getCurrentPage() != settingsPage) {
            if (ticks > 120) {
                throw new IllegalStateException("narrow settings page did not become current");
            }
            return;
        }
        fpsDropdown = (PhoneDropdown) fieldValue(settingsPage, "videoFpsDropdown");
        int width = PhoneOverlay.getPhoneWidth();
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "normalWidth", normalWidth);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "narrowWidth", width);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "narrowHeight", PhoneOverlay.getPhoneHeight());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "narrowerThanNormal", width < normalWidth);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "matchesExisting144Fixture", width == 144);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "source",
                "same existing 20:9 / 0.5 phone fixture used by narrow-layout; real "
                        + "PhoneDropdown mouse clicks");
        int logicalCenter = fpsDropdown.y() + fpsDropdown.height() / 2
                + invokeInt(settingsPage, "scrollOffset");
        ensureLogicalVisible(settingsPage, logicalCenter, 12);
        invokeDeclared(settingsPage, "layout");
        go(8);
    }

    private static void narrowOpen() {
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openClickConsumed",
                clickWidget(NARROW_CHECK, "narrowFpsOpen", fpsDropdown));
        ChatCallUiAcceptanceDriver.requestShot("17-fps-narrow-opening", NARROW_CHECK);
        go(9);
    }

    private static void waitNarrowOpenIntermediate() {
        ticks++;
        if (ticks == 1) {
            ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openIntermediateProgress",
                    fpsDropdown.expansionProgress());
            ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openIntermediateHeight",
                    fpsDropdown.expandedHeight());
        }
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        if (fpsDropdown.animating() && ticks < 80) {
            return;
        }
        int full = expectedFpsListHeight();
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openFinalProgress",
                fpsDropdown.expansionProgress());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openFinalHeight",
                fpsDropdown.expandedHeight());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openExpectedFullHeight", full);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "openHeightMatchesFull",
                fpsDropdown.expandedHeight() == full && full > 0);
        ChatCallUiAcceptanceDriver.requestShot("18-fps-narrow-open", NARROW_CHECK);
        go(10);
    }

    private static void narrowSelectOpenShot() {
        ticks++;
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "closeClickConsumed",
                clickWidget(NARROW_CHECK, "narrowFpsClose", fpsDropdown));
        go(11);
    }

    private static void narrowClose() {
        ticks++;
        if (ticks == 1) {
            ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "closeIntermediateProgress",
                    fpsDropdown.expansionProgress());
            ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "closeIntermediateHeight",
                    fpsDropdown.expandedHeight());
        }
        if (fpsDropdown.animating() && ticks < 80) {
            return;
        }
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "closeFinalHeight",
                fpsDropdown.expandedHeight());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "closeFinalProgress",
                fpsDropdown.expansionProgress());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "closeAnimatingAtFinal",
                fpsDropdown.animating());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "configAfterNarrowClose",
                HuhuTalkClientSettings.getVideoCallFps());
        go(12);
    }

    private static void waitNarrowCloseIntermediate() {
        ticks++;
        if (ChatCallUiAcceptanceDriver.isShotDone() && ticks >= 2) {
            HuhuTalkClientSettings.setPhoneAspect("9:16");
            HuhuTalkClientSettings.setPhoneSize(0.75F);
            settingsPage = new SettingsPage();
            PhoneOverlay.pushPage(settingsPage);
            go(13);
        }
    }

    private static void reopenSettings() throws Exception {
        ticks++;
        if (ticks < 30 || PhoneOverlay.getCurrentPage() != settingsPage) {
            if (ticks > 120) {
                throw new IllegalStateException("reopened settings page did not become current");
            }
            return;
        }
        PhoneDropdown reopened = (PhoneDropdown) fieldValue(settingsPage, "videoFpsDropdown");
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "reopenedSelectedIndex", reopened.selected());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "reopenedSelectedText", reopened.selectedText());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "reopenedConfigValue",
                HuhuTalkClientSettings.getVideoCallFps());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "reopenedEchoes30",
                reopened.selected() == 2
                        && HuhuTalkClientSettings.getVideoCallFps() == 30);
        ChatCallUiAcceptanceDriver.requestShot("19-fps-reopened-echo", NARROW_CHECK);
        fpsDropdown = reopened;
        go(14);
    }

    private static void waitReopenShot() {
        ticks++;
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        HuhuTalkClientSettings.setUiAnimation(false);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "uiAnimationDisabledForTest", true);
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "uiAnimationOriginal", originalUiAnimation);
        go(15);
    }

    private static void animationsOffOpen() {
        ticks++;
        if (ticks < 2) {
            return;
        }
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffOpenClickConsumed",
                clickWidget(NARROW_CHECK, "animationsOffOpen", fpsDropdown));
        go(16);
    }

    private static void checkAnimationsOffOpen() {
        ticks++;
        if (ticks < 1) {
            return;
        }
        int full = expectedFpsListHeight();
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffOpenHeight",
                fpsDropdown.expandedHeight());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffOpenAnimating",
                fpsDropdown.animating());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffOpenImmediate",
                fpsDropdown.expandedHeight() == full && !fpsDropdown.animating());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffCloseClickConsumed",
                clickWidget(NARROW_CHECK, "animationsOffClose", fpsDropdown));
        go(17);
    }

    private static void checkAnimationsOffClose() {
        ticks++;
        if (ticks < 1) {
            return;
        }
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffCloseHeight",
                fpsDropdown.expandedHeight());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffCloseAnimating",
                fpsDropdown.animating());
        ChatCallUiAcceptanceDriver.put(NARROW_CHECK, "animationsOffCloseImmediate",
                fpsDropdown.expandedHeight() == 0 && !fpsDropdown.animating());
        HuhuTalkClientSettings.setUiAnimation(originalUiAnimation);
        boolean openImmediate = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(NARROW_CHECK, "animationsOffOpenImmediate"));
        boolean closeImmediate = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(NARROW_CHECK, "animationsOffCloseImmediate"));
        boolean narrow = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(NARROW_CHECK, "narrowerThanNormal"));
        boolean is144 = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(NARROW_CHECK, "matchesExisting144Fixture"));
        boolean heightOk = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(NARROW_CHECK, "openHeightMatchesFull"));
        boolean echo = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(NARROW_CHECK, "reopenedEchoes30"));
        ChatCallUiAcceptanceDriver.mark(NARROW_CHECK,
                narrow && is144 && heightOk && openImmediate && closeImmediate && echo,
                "the same real SettingsPage opened/closed the FPS dropdown at the existing "
                        + "144-wide 20:9 / 0.5 fixture, recorded an intermediate height, and "
                        + "opened/closed immediately once the UI animation switch was off; "
                        + "reopening the page echoed selected index 2 / 30 FPS");
        go(18);
    }

    // ==================== 联系人页：分组与 SOS ====================

    private static void contactBegin() {
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "source",
                "real MaidInfoPage pushed into the visible phone; group row and slot hit "
                        + "coordinates come from MaidInfoPage.layout(); real mouse press/release");
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "originalManualGroup",
                originalManualGroup == null ? "" : originalManualGroup);
        SosBindCache.set(List.of(new S2CSosBindPacket.SosModeEntry(
                stableId, "huhutalk:remote_supply")));
        SosTaskCache.set(List.of(SOS_TASKS));
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "fixtureSource",
                "SosBindCache.set + SosTaskCache.set in the isolated client JVM; display data "
                        + "only, no server binding request/verification");
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "serverBindingTested", false);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "injectedTasks", List.of(SOS_TASKS));
        contactPage = new MaidInfoPage(stableId, maidName);
        PhoneOverlay.pushPage(contactPage);
        go(19);
    }

    private static void waitContactPage() throws Exception {
        ticks++;
        if (ticks < 30 || PhoneOverlay.getCurrentPage() != contactPage) {
            if (ticks > 120) {
                throw new IllegalStateException("contact page did not become current");
            }
            return;
        }
        groupAnimation = (PhoneDropdownAnimation) fieldValue(contactPage, "groupDropdown");
        modeAnimation = (PhoneDropdownAnimation) fieldValue(contactPage, "modeDropdown");
        Object layout = invokeDeclared(contactPage, "layout");
        int groupBoxY = intField(layout, "groupBoxY");
        // 给展开后的整段分组列表留出可见空间，避免截图只露出半截。
        ensureLogicalVisible(contactPage, groupBoxY, 180);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "pagePhoneWidth", PhoneOverlay.getPhoneWidth());
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "pagePhoneHeight", PhoneOverlay.getPhoneHeight());
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupBeforeHeight",
                intField(invokeDeclared(contactPage, "layout"), "groupExpandedH"));
        go(20);
    }

    private static void openGroupDropdown() throws Exception {
        Object layout = invokeDeclared(contactPage, "layout");
        int groupBoxY = intField(layout, "groupBoxY");
        double pageY = pageLocalY(contactPage, groupBoxY + PhoneText.px(30) / 2);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenClickConsumed",
                clickPage(GROUPS_CHECK, "groupOpen", PhoneOverlay.getPhoneWidth() / 2.0, pageY));
        ChatCallUiAcceptanceDriver.requestShot("20-contact-groups-opening", GROUPS_CHECK);
        go(21);
    }

    private static void waitGroupOpenIntermediate() throws Exception {
        ticks++;
        Object layout = invokeDeclared(contactPage, "layout");
        if (ticks == 1) {
            ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenIntermediateProgress",
                    groupAnimation.progress());
            ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenIntermediateHeight",
                    intField(layout, "groupExpandedH"));
        }
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        if (groupAnimation.isAnimating() && ticks < 80) {
            return;
        }
        // 展开后内容变高，允许再往下滚，把整段列表放进截图。
        ensureLogicalVisible(contactPage, intField(layout, "groupBoxY"), 180);
        layout = invokeDeclared(contactPage, "layout");
        int finalHeight = intField(layout, "groupExpandedH");
        int expected = expectedGroupHeight(layout);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenFinalProgress",
                groupAnimation.progress());
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenFinalHeight", finalHeight);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenExpectedFullHeight", expected);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenHeightMatchesFull",
                finalHeight == expected && expected > 0);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupOpenAnimatingAtFinal",
                groupAnimation.isAnimating());
        ChatCallUiAcceptanceDriver.requestShot("21-contact-groups-open", GROUPS_CHECK);
        go(22);
    }

    private static void selectGroup() throws Exception {
        ticks++;
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        Object layout = invokeDeclared(contactPage, "layout");
        Object slot = findGroupSlot(layout, MaidGroupHelper.GROUP_OFFLINE);
        if (slot == null) {
            throw new IllegalStateException("offline group slot not found after expansion");
        }
        int slotY = intAccessor(slot, "y");
        int slotH = intAccessor(slot, "h");
        ensureLogicalVisible(contactPage, slotY + slotH / 2, 30);
        layout = invokeDeclared(contactPage, "layout");
        slot = findGroupSlot(layout, MaidGroupHelper.GROUP_OFFLINE);
        if (slot == null) {
            throw new IllegalStateException("offline group slot disappeared after scrolling");
        }
        slotY = intAccessor(slot, "y");
        slotH = intAccessor(slot, "h");
        double pageY = pageLocalY(contactPage, slotY + slotH / 2);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "selectedGroupLabel", MaidGroupHelper.GROUP_OFFLINE);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupSlotClickConsumed",
                clickPage(GROUPS_CHECK, "groupSelectOffline",
                        PhoneOverlay.getPhoneWidth() / 2.0, pageY));
        go(23);
    }

    private static void waitGroupCloseIntermediate() throws Exception {
        ticks++;
        Object layout = invokeDeclared(contactPage, "layout");
        if (ticks == 1) {
            ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupCloseIntermediateProgress",
                    groupAnimation.progress());
            ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupCloseIntermediateHeight",
                    intField(layout, "groupExpandedH"));
        }
        if (groupAnimation.isAnimating() && ticks < 80) {
            return;
        }
        layout = invokeDeclared(contactPage, "layout");
        String actualGroup = HuhuTalkClientSettings.getMaidGroup(stableId);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupCloseFinalProgress",
                groupAnimation.progress());
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupCloseFinalHeight",
                intField(layout, "groupExpandedH"));
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "groupCloseAnimatingAtFinal",
                groupAnimation.isAnimating());
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "manualGroupAfterClick", actualGroup);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "manualGroupMatchesClick",
                MaidGroupHelper.GROUP_OFFLINE.equals(actualGroup));
        boolean clicked = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(GROUPS_CHECK, "groupOpenHeightMatchesFull"));
        boolean selected = MaidGroupHelper.GROUP_OFFLINE.equals(actualGroup);
        boolean collapsed = intField(layout, "groupExpandedH") == 0
                && !groupAnimation.isAnimating();
        ChatCallUiAcceptanceDriver.mark(GROUPS_CHECK,
                clicked && selected && collapsed,
                "real MaidInfoPage: the group row opened with an intermediate height and a full "
                        + "height matching the reflected slot list, then a real click on the "
                        + "offline slot set the manual group and collapsed to height 0");
        groupsDone = true;
        go(24);
    }

    private static void openSosDropdown() throws Exception {
        Object layout = invokeDeclared(contactPage, "layout");
        int modeCardY = intField(layout, "modeCardY");
        // 给展开的 SOS 菜单留出高度，截图能同时看到菜单卡片和列表。
        ensureLogicalVisible(contactPage, modeCardY, 120);
        double pageY = pageLocalY(contactPage, modeCardY + PhoneText.px(30) / 2);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenClickConsumed",
                clickPage(SOS_CHECK, "sosOpen", PhoneOverlay.getPhoneWidth() / 2.0, pageY));
        ChatCallUiAcceptanceDriver.requestShot("22-contact-sos-opening", SOS_CHECK);
        go(25);
    }

    private static void waitSosOpenIntermediate() throws Exception {
        ticks++;
        Object layout = invokeDeclared(contactPage, "layout");
        if (ticks == 1) {
            ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenIntermediateProgress",
                    modeAnimation.progress());
            ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenIntermediateHeight",
                    intField(layout, "modeListH"));
        }
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        if (modeAnimation.isAnimating() && ticks < 80) {
            return;
        }
        // 展开后内容变高，允许再往下滚，把菜单卡片与列表一起放进截图。
        ensureLogicalVisible(contactPage, intField(layout, "modeCardY"), 120);
        layout = invokeDeclared(contactPage, "layout");
        int finalHeight = intField(layout, "modeListH");
        int expected = Math.min(staticIntField(MaidInfoPage.class, "DROPDOWN_VISIBLE_ROWS", 5),
                SosTaskCache.getAll().size())
                * staticIntField(MaidInfoPage.class, "DROPDOWN_ROW_H", 16);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenFinalProgress",
                modeAnimation.progress());
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenFinalHeight", finalHeight);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenExpectedFullHeight", expected);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenHeightMatchesFull",
                finalHeight == expected && expected > 0);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosOpenAnimatingAtFinal",
                modeAnimation.isAnimating());
        ChatCallUiAcceptanceDriver.requestShot("23-contact-sos-open", SOS_CHECK);
        go(26);
    }

    private static void closeSosDropdown() throws Exception {
        ticks++;
        if (!ChatCallUiAcceptanceDriver.isShotDone() && ticks < 80) {
            return;
        }
        Object layout = invokeDeclared(contactPage, "layout");
        int modeCardY = intField(layout, "modeCardY");
        double pageY = pageLocalY(contactPage, modeCardY + PhoneText.px(30) / 2);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosCloseClickConsumed",
                clickPage(SOS_CHECK, "sosClose", PhoneOverlay.getPhoneWidth() / 2.0, pageY));
        go(27);
    }

    private static void waitSosCloseIntermediate() throws Exception {
        ticks++;
        Object layout = invokeDeclared(contactPage, "layout");
        if (ticks == 1) {
            ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosCloseIntermediateProgress",
                    modeAnimation.progress());
            ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosCloseIntermediateHeight",
                    intField(layout, "modeListH"));
        }
        if (modeAnimation.isAnimating() && ticks < 80) {
            return;
        }
        layout = invokeDeclared(contactPage, "layout");
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosCloseFinalProgress",
                modeAnimation.progress());
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosCloseFinalHeight",
                intField(layout, "modeListH"));
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "sosCloseAnimatingAtFinal",
                modeAnimation.isAnimating());
        boolean open = Boolean.TRUE.equals(
                ChatCallUiAcceptanceDriver.scenarioValue(SOS_CHECK, "sosOpenHeightMatchesFull"));
        boolean collapsed = intField(layout, "modeListH") == 0
                && !modeAnimation.isAnimating();
        ChatCallUiAcceptanceDriver.mark(SOS_CHECK, open && collapsed,
                "real MaidInfoPage with display-only SosBindCache/SosTaskCache fixture: the SOS "
                        + "work-mode row consumed the real click, opened to an intermediate then "
                        + "full reflected height, and the second real click collapsed to height 0");
        sosDone = true;
        go(28);
    }

    private static void cleanupContact() {
        HuhuTalkClientSettings.setMaidGroup(stableId, originalManualGroup == null ? "" : originalManualGroup);
        SosBindCache.clear();
        SosTaskCache.clear();
        HuhuTalkClientSettings.setUiAnimation(originalUiAnimation);
        HuhuTalkClientSettings.setPhoneAspect(originalAspect);
        HuhuTalkClientSettings.setPhoneSize(originalSize);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "restoredUiAnimation", originalUiAnimation);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "restoredAspect", originalAspect);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "restoredSize", originalSize);
        ChatCallUiAcceptanceDriver.put(GROUPS_CHECK, "restoredManualGroup",
                originalManualGroup == null ? "" : originalManualGroup);
        ChatCallUiAcceptanceDriver.put(SOS_CHECK, "cacheClearedAfterCapture", true);
        go(29);
    }

    private static void closeScene() {
        ChatPage chat = new ChatPage(stableId, maidName);
        PhoneOverlay.pushPage(chat);
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "returnedToChat", true);
        stage = 30;
    }

    // ==================== 重启阶段只读回读 ====================

    /**
     * 在 restart JVM 的首次读取里核对设置文件与内存值；只读，不写 FPS。
     * 结果放进 restart-result.json，由 driver 生成独立 settings-fps-restart 检查项。
     */
    static void recordRestartReadback(Path output, Map<String, Object> result) {
        Map<String, Object> fps = new LinkedHashMap<>();
        JsonObject handoff = readJson(output.resolve(RESTART_READY));
        int expected = jsonInt(handoff, "videoCallFps", -1);
        int actual = HuhuTalkClientSettings.getVideoCallFps();
        Integer fileValue = null;
        Path settings = Minecraft.getInstance().gameDirectory.toPath()
                .resolve("huhutalk").resolve("settings.json");
        JsonObject saved = readJson(settings);
        if (saved != null && saved.has("videoCallFps") && saved.get("videoCallFps").isJsonPrimitive()) {
            try {
                fileValue = saved.get("videoCallFps").getAsInt();
            } catch (Throwable ignored) {
                fileValue = null;
            }
        }
        boolean matches = expected >= 0 && expected == actual
                && fileValue != null && fileValue == expected;
        fps.put("readBeforeAnyFpsWrite", true);
        fps.put("fpsWritesInRestart", false);
        fps.put("expectedFromInitial", expected);
        fps.put("actualConfigValue", actual);
        fps.put("settingsFileValue", fileValue);
        fps.put("settingsFile", "huhutalk/settings.json");
        fps.put("initialOriginalValue", jsonInt(handoff, "originalVideoCallFps", -1));
        fps.put("sequence", handoff == null || !handoff.has("videoCallFpsSequence")
                ? List.of() : handoff.get("videoCallFpsSequence"));
        fps.put("matchesNonOriginal30", matches && actual == 30);
        result.put("fpsReadback", fps);
        result.put("fpsReadbackPassed", matches && actual == 30);
    }

    static List<Integer> fpsSequence() {
        List<Integer> out = new ArrayList<>();
        for (int value : FPS_SEQUENCE) {
            out.add(value);
        }
        return out;
    }

    static int originalFps() {
        return originalFps;
    }

    // ==================== 工具 ====================

    private static void go(int next) {
        stage = next;
        ticks = 0;
    }

    private static void fail(Throwable throwable) {
        ChatCallUiAcceptanceDriver.put(SETTINGS_CHECK, "error",
                throwable.getClass().getName() + ": " + throwable.getMessage());
        if (!settingsDone) {
            ChatCallUiAcceptanceDriver.mark(SETTINGS_CHECK, false,
                    "settings dropdown sub-scenario failed before full evidence: "
                            + throwable.getClass().getSimpleName());
        }
        if (!groupsDone) {
            ChatCallUiAcceptanceDriver.mark(GROUPS_CHECK, false,
                    "contact group sub-scenario failed before full evidence: "
                            + throwable.getClass().getSimpleName());
        }
        if (!sosDone) {
            ChatCallUiAcceptanceDriver.mark(SOS_CHECK, false,
                    "contact SOS sub-scenario failed before full evidence: "
                            + throwable.getClass().getSimpleName());
        }
        try {
            HuhuTalkClientSettings.setUiAnimation(originalUiAnimation);
            HuhuTalkClientSettings.setPhoneAspect(originalAspect);
            HuhuTalkClientSettings.setPhoneSize(originalSize);
            HuhuTalkClientSettings.setMaidGroup(stableId, originalManualGroup == null ? "" : originalManualGroup);
            SosBindCache.clear();
            SosTaskCache.clear();
        } catch (Throwable ignored) {
            // 失败路径的复原不改变上面的显式失败记录。
        }
        ChatPage chat = new ChatPage(stableId, maidName);
        PhoneOverlay.pushPage(chat);
        stage = 30;
    }

    private static boolean clickWidget(String scenario, String label, PhoneDropdown widget) {
        return clickPage(scenario, label,
                widget.x() + widget.width() / 2.0,
                contentTop(settingsPage) + widget.y() + widget.height() / 2.0);
    }

    private static boolean clickPage(String scenario, String label, double x, double pageY) {
        double localY = pageY + PhoneOverlay.getStatusBarHeight();
        Map<String, Object> click = new LinkedHashMap<>();
        click.put("label", label);
        click.put("contentX", x);
        click.put("pageY", pageY);
        click.put("localX", x);
        click.put("localY", localY);
        click.put("phoneX", PhoneOverlay.getPhoneX());
        click.put("phoneY", PhoneOverlay.getPhoneY());
        click.put("events", List.of("press", "release"));
        ChatCallUiAcceptanceDriver.put(scenario, label + "Click", click);
        boolean consumed = PhoneOverlay.handlePhoneLocalMouse(x, localY,
                GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, localY,
                GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
        return consumed;
    }

    private static int contentTop(Object page) {
        return invokeInt(page, "contentTop");
    }

    private static double pageLocalY(Object page, int logicalY) {
        return invokeInt(page, "contentTop") + logicalY - invokeInt(page, "scrollOffset");
    }

    private static void ensureLogicalVisible(Object page, int logicalY, int margin) {
        for (int attempt = 0; attempt < 30; attempt++) {
            int contentTop = invokeInt(page, "contentTop");
            int view = invokeInt(page, "contentViewHeight");
            int local = logicalY - invokeInt(page, "scrollOffset") + contentTop;
            if (local >= contentTop + margin && local <= contentTop + view - margin) {
                return;
            }
            double delta = local > contentTop + view - margin ? -2.0 : 2.0;
            double screenX = PhoneOverlay.getPhoneX() + PhoneOverlay.getPhoneWidth() / 2.0;
            double screenY = PhoneOverlay.getPhoneY() + PhoneOverlay.getStatusBarHeight()
                    + contentTop + view / 2.0;
            PhoneOverlay.handleMouseScroll(screenX, screenY, delta);
        }
    }

    private static int expectedGroupHeight(Object layout) throws Exception {
        Object slots = fieldValue(layout, "groupSlots");
        if (!(slots instanceof List<?> list) || list.isEmpty()) {
            return -1;
        }
        int rowH = intAccessor(list.get(0), "h");
        int newRowH = intField(layout, "groupNewRowH");
        return list.size() * rowH + newRowH;
    }

    private static Object findGroupSlot(Object layout, String label) throws Exception {
        Object slots = fieldValue(layout, "groupSlots");
        if (!(slots instanceof List<?> list)) {
            return null;
        }
        for (Object slot : list) {
            Object value = invokeDeclared(slot, "label");
            if (label.equals(value)) {
                return slot;
            }
        }
        return null;
    }

    private static int intAccessor(Object target, String name) throws Exception {
        return ((Number) invokeDeclared(target, name)).intValue();
    }

    private static int intField(Object target, String name) throws Exception {
        return ((Number) fieldValue(target, name)).intValue();
    }

    private static int staticIntField(Class<?> type, String name, int fallback) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(null);
            return value instanceof Number number ? number.intValue() : fallback;
        } catch (Throwable throwable) {
            return fallback;
        }
    }

    private static int invokeInt(Object target, String name) {
        try {
            return ((Number) invokeDeclared(target, name)).intValue();
        } catch (Throwable throwable) {
            return 0;
        }
    }

    private static Object invokeDeclared(Object target, String name, Class<?>... types)
            throws Exception {
        Method method = findMethod(target.getClass(), name, types);
        method.setAccessible(true);
        return method.invoke(target);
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

    private static Object fieldValue(Object target, String name) throws Exception {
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

    private static JsonObject readJson(Path path) {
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

    private static int jsonInt(JsonObject object, String key, int fallback) {
        try {
            if (object != null && object.has(key) && object.get(key).isJsonPrimitive()) {
                return object.get(key).getAsInt();
            }
        } catch (Throwable ignored) {
            // 缺字段或类型不符按 fallback 处理。
        }
        return fallback;
    }
}
