package com.huhutalk.debug;

import com.huhutalk.api.phone.demo.DemoPhoneHost.CallDisplay;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.voice.DemoCallOverlay;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.IncomingVideoCallScreen;
import com.huhutalk.phone.pages.VideoCallPage;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.ClientCommandHandler;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

/** Drives the two standalone calls in the installed add-on's fixed rehearsal draft. */
final class DemoAddonCallAcceptance {
    static final String CHECK = "ui-demo-addon-entry-calls";
    private static final String FLOATING = "demo-addon-incoming-floating";
    private static final String FULLSCREEN = "demo-addon-incoming-fullscreen";
    private static final String VIDEO = "demo-addon-incoming-local-video";
    private static final String STORE = "com.huhutalkdemo.demo.DemoScriptStore";
    private static final String PLAYBACK = "com.huhutalkdemo.demo.DemoPlayback";

    private enum Step {
        START, LOAD, PLAY, FLOATING_INCOMING, FLOATING_SHOT, REJECTED,
        FULLSCREEN_INCOMING, FULLSCREEN_SHOT, CONNECTED, VIDEO_SHOT, HUNG_UP
    }

    private Step step = Step.START;
    private long afterFrame;
    private long enteredAt = System.nanoTime();
    private long bannerAt;
    private boolean ownsPlayback;
    private boolean done;

    boolean tick(Minecraft mc, long renderedFrame) {
        if (done) return true;
        try {
            require(mc.level != null && mc.player != null, "client is outside the fixture world");
            require(elapsed(enteredAt) < 18000, "timed out at " + step);
            if (step != Step.START && renderedFrame <= afterFrame) return false;
            switch (step) {
                case START -> {
                    require(ModList.get().isLoaded("huhutalk_demo"), "missing installed DEMO add-on");
                    require(mc.screen == null && !PhoneOverlay.isVisible() && pending() == null,
                            "expected a closed phone, no screen and no demo notice");
                    openEditor();
                    next(Step.LOAD, renderedFrame);
                }
                case LOAD -> {
                    loadFromEditor(mc, "排练室");
                    selectScene(mc, "来电");
                    next(Step.PLAY, renderedFrame);
                }
                case PLAY -> {
                    require(!PhoneOverlay.isVisible(), "phone opened before playback");
                    if (!Boolean.TRUE.equals(addon(STORE, "isAutoOpenPhone"))) click(mc.screen, "等待开手机");
                    require(Boolean.TRUE.equals(addon(STORE, "isAutoOpenPhone")), "automatic opening was not selected");
                    click(mc.screen, "播放");
                    ownsPlayback = true;
                    require(staged() && mc.screen == null, "editor did not arm standalone calls");
                    next(Step.FLOATING_INCOMING, renderedFrame);
                }
                case FLOATING_INCOMING -> {
                    var notice = pending();
                    if (notice == null || !VoiceCallHud.hasRenderedDemoBanner()) return false;
                    require(notice.display() == CallDisplay.OVERLAY && "晴子".equals(notice.name()),
                            "wrong floating caller or display");
                    require(PhoneOverlay.isFloatingScreen(), "fixture did not open a floating phone");
                    Object animation = staticValue(VoiceCallHud.class, "demoBanner");
                    int drawnTop = (int) fieldValue(animation, "y");
                    if (drawnTop != PhoneStatusBanner.margin()) return false;
                    put(CHECK, "floatingBannerTop", drawnTop);
                    bannerAt = System.nanoTime();
                    put(CHECK, "phone", Map.of("framebufferWidth", mc.getWindow().getWidth(),
                            "framebufferHeight", mc.getWindow().getHeight(),
                            "guiScale", mc.getWindow().getGuiScale(), "fov", mc.options.fov().get(),
                            "pitch", mc.player.getXRot(), "floating", PhoneOverlay.isFloatingScreen()));
                    requestShot(FLOATING, CHECK);
                    next(Step.FLOATING_SHOT, renderedFrame);
                }
                case FLOATING_SHOT -> {
                    if (!shot(FLOATING)) return false;
                    require(VoiceCallHud.hasRenderedDemoBanner(), "no rendered floating notice to reject");
                    Object animation = staticValue(VoiceCallHud.class, "demoBanner");
                    int size = PhoneStatusBanner.button();
                    double x = PhoneOverlay.getPhoneWidth() - PhoneStatusBanner.margin() * 2 - size / 2.0;
                    double y = (int) fieldValue(animation, "y") + PhoneStatusBanner.height() / 2.0;
                    put(CHECK, "rejectHit", Map.of("x", x, "y", y));
                    clickPhoneLocal(x, y);
                    next(Step.REJECTED, renderedFrame);
                }
                case REJECTED -> {
                    require(pending() == null && !VoiceCallHud.hasRenderedDemoBanner(),
                            "floating reject left an incoming call");
                    require(!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage),
                            "reject unexpectedly entered video");
                    next(Step.FULLSCREEN_INCOMING, renderedFrame);
                }
                case FULLSCREEN_INCOMING -> {
                    var notice = pending();
                    if (notice == null || staticValue(PhoneOverlay.class, "renderedDemoFullscreen") != notice) {
                        return false;
                    }
                    require(notice.display() == CallDisplay.PHONE_FULLSCREEN && "晴子".equals(notice.name()),
                            "wrong fullscreen caller or display");
                    long interval = elapsed(bannerAt);
                    require(interval >= 7400, "second call appeared before its interval");
                    put(CHECK, "observedBetweenCallsMs", interval);
                    requestShot(FULLSCREEN, CHECK);
                    next(Step.FULLSCREEN_SHOT, renderedFrame);
                }
                case FULLSCREEN_SHOT -> {
                    if (!shot(FULLSCREEN)) return false;
                    var notice = pending();
                    require(notice != null && staticValue(PhoneOverlay.class, "renderedDemoFullscreen") == notice,
                            "no rendered fullscreen notice to accept");
                    var geometry = IncomingVideoCallScreen.class.getDeclaredMethod("button", int.class, int.class,
                            boolean.class);
                    geometry.setAccessible(true);
                    clickGeometry(geometry.invoke(null, PhoneOverlay.getPhoneWidth(), phoneHeight(), true));
                    next(Step.CONNECTED, renderedFrame);
                }
                case CONNECTED -> {
                    if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page) || !uiSettled()) return false;
                    require(page.isDemoCall() && List.of("晴子").equals(fieldValue(page, "demoMembers")),
                            "fullscreen accept did not open a one-member local video page");
                    require(pending() == null, "incoming notice remained while connected");
                    requestShot(VIDEO, CHECK);
                    next(Step.VIDEO_SHOT, renderedFrame);
                }
                case VIDEO_SHOT -> {
                    if (!shot(VIDEO)) return false;
                    require(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page && page.isDemoCall(),
                            "local video page disappeared before hangup");
                    var geometry = VideoCallPage.class.getDeclaredMethod("demoHangup", int.class, int.class);
                    geometry.setAccessible(true);
                    clickGeometry(geometry.invoke(PhoneOverlay.getCurrentPage(), PhoneOverlay.getPhoneWidth(),
                            phoneHeight()));
                    next(Step.HUNG_UP, renderedFrame);
                }
                case HUNG_UP -> {
                    require(!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage) && pending() == null,
                            "hangup left a page or incoming notice");
                    mark(CHECK, true, "named draft drove floating reject, fullscreen accept and local video hangup");
                    finish(mc);
                }
            }
        } catch (Exception failure) {
            put(CHECK, "failureStage", step.name());
            mark(CHECK, false, failure.toString());
            finish(mc);
        }
        return done;
    }

    void finish(Minecraft mc) {
        if (done) return;
        done = true;
        if (!ownsPlayback) return;
        try {
            addon(PLAYBACK, "cancel");
            if (PhoneOverlay.isVisible() && PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
        } catch (ReflectiveOperationException failure) {
            mark(CHECK, false, "cleanup failed: " + failure);
        }
    }

    private static void clickGeometry(Object button) throws Exception {
        int size = (int) fieldValue(button, "size");
        clickPhoneLocal((int) fieldValue(button, "x") + size / 2.0,
                (int) fieldValue(button, "y") + size / 2.0);
    }

    private static int phoneHeight() throws Exception {
        return (int) staticValue(PhoneOverlay.class, "phoneTotalHeight");
    }

    private static DemoCallOverlay pending() throws Exception {
        return (DemoCallOverlay) staticValue(PhoneOverlay.class, "demoIncoming");
    }

    private static boolean staged() throws ReflectiveOperationException {
        return Boolean.TRUE.equals(addon(PLAYBACK, "isStaged"));
    }

    private void next(Step next, long frame) {
        step = next;
        enteredAt = System.nanoTime();
        afterFrame = frame;
    }

    static void openEditor() {
        require(ClientCommandHandler.runCommand("huhutalkdemo"), "client command was not recognized");
    }

    static void loadFromEditor(Minecraft mc, String draft) throws Exception {
        Screen editor = mc.screen;
        require(editor != null && editor.getClass().getName().startsWith("com.huhutalkdemo.ui."),
                "add-on editor did not open");
        boolean privateEditor = editor.getClass().getSimpleName().equals("DemoScriptScreen");
        click(editor, privateEditor ? "载入" : "载入草稿");
        if (privateEditor) {
            int index = ((List<?>) fieldValue(editor, "drafts")).indexOf(draft);
            require(index >= 0, "missing draft " + draft);
            int top = (int) fieldValue(editor, "listTop") + 18 - (int) fieldValue(editor, "pickerScroll");
            require(editor.mouseClicked(10, top + index * 18 + 7, 0), "draft row was not consumed");
        } else {
            click(mc.screen, draft);
        }
        require(draft.equals(addon(STORE, "draftName")), "named draft was not loaded: " + draft);
    }

    static void selectScene(Minecraft mc, String label) {
        boolean combined = mc.screen.getClass().getSimpleName().equals("DemoCallEditor");
        click(mc.screen, combined ? "场景与角色" : "角色与场景");
        for (String scene : List.of("私聊", "空间", "来电", "群聊", "私聊", "空间", "来电")) {
            if (hasButton(mc.screen, "场景：" + label)) break;
            if (hasButton(mc.screen, "场景：" + scene)) click(mc.screen, "场景：" + scene);
        }
        require(hasButton(mc.screen, "场景：" + label), "cannot select scene: " + label);
        click(mc.screen, "返回");
    }

    private static boolean hasButton(Screen screen, String label) {
        return findButton(screen, label) != null;
    }

    private static Button findButton(Screen screen, String label) {
        if (screen == null) return null;
        for (var child : screen.children()) {
            if (child instanceof Button button && button.active && button.visible
                    && button.getMessage().getString().equals(label)) return button;
        }
        return null;
    }

    static void click(Screen screen, String label) {
        Button button = findButton(screen, label);
        require(button != null, "missing button: " + label);
        require(screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                button.getY() + button.getHeight() / 2.0, 0), "button click was not consumed: " + label);
    }

    static Object addon(String className, String method) throws ReflectiveOperationException {
        return Class.forName(className).getMethod(method).invoke(null);
    }

    private static Object staticValue(Class<?> owner, String name) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static boolean shot(String name) {
        if (!isShotDone()) return false;
        require(hasScenarioEvidence(CHECK, name + ".png"), "missing screenshot " + name);
        return true;
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
