package com.huhutalk.debug;

import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.ClientCommandHandler;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

/** Drives the fixed rehearsal draft through the installed add-on and the actual phone. */
final class DemoAddonEntryAcceptance {
    static final String CHECK = "ui-demo-addon-entry-group";
    private static final String DRAFT = "排练室";
    private static final String FIRST = "画面准备好了。";
    private static final String SECOND = "花就在窗边。";
    private static final String STORE = "com.huhutalkdemo.demo.DemoScriptStore";
    private static final String PLAYBACK = "com.huhutalkdemo.demo.DemoPlayback";

    private enum Step {
        START, EDITOR, MANUAL, GROUP, FIRST_MESSAGE, INVITE, INVITE_SHOT, VIDEO,
        VIDEO_SHOT, LAST_MESSAGE, REOPEN_EDITOR, REPLAY, STOP_EDITOR, WAIT_CLOSED,
        AUTO_EDITOR, AUTOMATIC, VERIFY_STOP
    }

    private Step step = Step.START;
    private long afterFrame;
    private long enteredAt;
    private long firstAt;
    private long inviteAt;
    private GroupChatPage firstGroup;
    private boolean ownsPlayback;
    private boolean done;

    boolean tick(Minecraft mc, long renderedFrame) {
        if (done) return true;
        if (step == Step.START && (mc.level == null || mc.player == null)) return false;
        if (enteredAt == 0) enteredAt = System.nanoTime();
        try {
            require(mc.level != null && mc.player != null, "client left the fixture world");
            require(elapsed(enteredAt) < 16000, "timed out at " + step);
            if (step != Step.START && renderedFrame <= afterFrame) return false;
            switch (step) {
                case START -> {
                    require(ModList.get().isLoaded("huhutalk_demo"), "missing installed DEMO add-on");
                    require(mc.screen == null && !PhoneOverlay.isVisible(), "expected closed phone and no screen");
                    openEditor();
                    next(Step.EDITOR, renderedFrame);
                }
                case EDITOR -> {
                    Screen editor = mc.screen;
                    require(editor != null && editor.getClass().getSimpleName().equals("DemoScriptScreen"),
                            "client command did not open the private editor");
                    click(editor, "载入");
                    var drafts = (List<?>) fieldValue(editor, "drafts");
                    int index = drafts.indexOf(DRAFT);
                    require(index >= 0, "missing rehearsal draft in the actual picker");
                    int listTop = (int) fieldValue(editor, "listTop");
                    int scroll = (int) fieldValue(editor, "pickerScroll");
                    require(editor.mouseClicked(10, listTop + 18 + index * 18 - scroll + 7, 0),
                            "draft picker did not consume the row click");
                    require(DRAFT.equals(addon(STORE, "draftName")), "rehearsal draft was not loaded");
                    setAuto(editor(mc), false);
                    click(mc.screen, "播放");
                    ownsPlayback = true;
                    next(Step.MANUAL, renderedFrame);
                }
                case MANUAL -> {
                    require(mc.screen == null && Boolean.TRUE.equals(addon(PLAYBACK, "isStaged")),
                            "manual playback did not stage through the editor");
                    require(!PhoneOverlay.isVisible(), "manual playback opened the phone");
                    if (elapsed(enteredAt) < 550) return false;
                    PhoneOverlay.toggle();
                    next(Step.GROUP, renderedFrame);
                }
                case GROUP -> {
                    if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage group)) return false;
                    firstGroup = group;
                    require(texts(group).isEmpty(), "group had messages before its first delay");
                    put(CHECK, "phone", Map.of("framebufferWidth", mc.getWindow().getWidth(),
                            "framebufferHeight", mc.getWindow().getHeight(),
                            "guiScale", mc.getWindow().getGuiScale(), "fov", mc.options.fov().get(),
                            "pitch", mc.player.getXRot(), "floating", PhoneOverlay.isFloatingScreen()));
                    next(Step.FIRST_MESSAGE, renderedFrame);
                }
                case FIRST_MESSAGE -> {
                    if (texts(firstGroup).isEmpty()) return false;
                    require(texts(firstGroup).equals(List.of(FIRST)), "first group message differs");
                    require(PhoneOverlay.demoIncomingBanner() == null, "invite preceded first message");
                    firstAt = System.nanoTime();
                    next(Step.INVITE, renderedFrame);
                }
                case INVITE -> {
                    var banner = PhoneOverlay.demoIncomingBanner();
                    if (banner == null || !VoiceCallHud.hasRenderedDemoBanner()) return false;
                    Object animation = staticField(VoiceCallHud.class, "demoBanner");
                    if ((int) fieldValue(animation, "y") != PhoneStatusBanner.margin()) return false;
                    inviteAt = System.nanoTime();
                    require(elapsed(firstAt) >= 1500, "invite appeared before the first message interval");
                    require(DRAFT.equals(banner.detail()) && texts(firstGroup).equals(List.of(FIRST)),
                            "expected rehearsal invitation before trailing message");
                    requestShot("demo-addon-group-invitation", CHECK);
                    next(Step.INVITE_SHOT, renderedFrame);
                }
                case INVITE_SHOT -> {
                    if (!shot("demo-addon-group-invitation")) return false;
                    require(VoiceCallHud.hasRenderedDemoBanner(), "invite disappeared before click");
                    Object animation = staticField(VoiceCallHud.class, "demoBanner");
                    int size = PhoneStatusBanner.button();
                    double x = PhoneOverlay.getPhoneWidth() - PhoneStatusBanner.margin() * 2
                            - size * 1.5 - PhoneStatusBanner.gap();
                    double y = (int) fieldValue(animation, "y") + PhoneStatusBanner.height() / 2.0;
                    clickPhoneLocal(x, y);
                    next(Step.VIDEO, renderedFrame);
                }
                case VIDEO -> {
                    if (!(PhoneOverlay.getCurrentPage() instanceof VideoCallPage video) || !uiSettled()) return false;
                    require(video.isDemoCall() && ((List<?>) fieldValue(video, "demoMembers")).size() == 2,
                            "invitation did not open a two-member local video page");
                    require(PhoneOverlay.demoIncomingBanner() == null, "invite remains after accept");
                    requestShot("demo-addon-group-video", CHECK);
                    next(Step.VIDEO_SHOT, renderedFrame);
                }
                case VIDEO_SHOT -> {
                    if (!shot("demo-addon-group-video")) return false;
                    require(PhoneOverlay.getCurrentPage() instanceof VideoCallPage, "video page disappeared");
                    Object video = PhoneOverlay.getCurrentPage();
                    int height = (int) staticField(PhoneOverlay.class, "phoneTotalHeight");
                    var geometry = VideoCallPage.class.getDeclaredMethod("demoHangup", int.class, int.class);
                    geometry.setAccessible(true);
                    Object button = geometry.invoke(video, PhoneOverlay.getPhoneWidth(), height);
                    int size = (int) fieldValue(button, "size");
                    clickPhoneLocal((int) fieldValue(button, "x") + size / 2.0,
                            (int) fieldValue(button, "y") + size / 2.0);
                    next(Step.LAST_MESSAGE, renderedFrame);
                }
                case LAST_MESSAGE -> {
                    require(PhoneOverlay.getCurrentPage() == firstGroup, "hangup did not restore the same group");
                    if (texts(firstGroup).size() < 2) return false;
                    require(texts(firstGroup).equals(List.of(FIRST, SECOND)), "group message order or count differs");
                    long trailingMs = elapsed(inviteAt);
                    require(trailingMs >= 6300, "trailing message was dispatched early");
                    put(CHECK, "observedInviteToTrailingMs", trailingMs);
                    openEditor();
                    next(Step.REOPEN_EDITOR, renderedFrame);
                }
                case REOPEN_EDITOR -> {
                    setAuto(editor(mc), true);
                    click(mc.screen, "重播");
                    next(Step.REPLAY, renderedFrame);
                }
                case REPLAY -> {
                    if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage group) || group == firstGroup) {
                        return false;
                    }
                    require(texts(group).isEmpty(), "replay retained previous messages");
                    openEditor();
                    next(Step.STOP_EDITOR, renderedFrame);
                }
                case STOP_EDITOR -> {
                    click(editor(mc), "停止");
                    require(!Boolean.TRUE.equals(addon(PLAYBACK, "isStaged")), "stop left a staged run");
                    mc.screen.onClose();
                    if (PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                    next(Step.WAIT_CLOSED, renderedFrame);
                }
                case WAIT_CLOSED -> {
                    if (PhoneOverlay.isVisible() || !uiSettled()) return false;
                    openEditor();
                    next(Step.AUTO_EDITOR, renderedFrame);
                }
                case AUTO_EDITOR -> {
                    require(!PhoneOverlay.isVisible(), "phone opened before the automatic test");
                    setAuto(editor(mc), true);
                    click(mc.screen, "播放");
                    next(Step.AUTOMATIC, renderedFrame);
                }
                case AUTOMATIC -> {
                    if (!PhoneOverlay.isVisible()) {
                        require(Boolean.TRUE.equals(addon(PLAYBACK, "isStaged")), "automatic playback did not stage");
                        return false;
                    }
                    if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage group)) return false;
                    require(texts(group).isEmpty(), "automatic run was not fresh");
                    openEditor();
                    next(Step.VERIFY_STOP, renderedFrame);
                }
                case VERIFY_STOP -> {
                    click(editor(mc), "停止");
                    require(!Boolean.TRUE.equals(addon(PLAYBACK, "isStaged"))
                            && !(PhoneOverlay.getCurrentPage() instanceof GroupChatPage)
                            && PhoneOverlay.demoIncomingBanner() == null, "stop left demo state visible");
                    mark(CHECK, true, "client command, named draft, manual and automatic opening, group invite, local video, hangup, order, replay and stop");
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
            if (mc.screen != null && mc.screen.getClass().getName().startsWith("com.huhutalkdemo.")) {
                mc.screen.onClose();
            }
        } catch (Exception failure) {
            mark(CHECK, false, "cleanup failed: " + failure);
        }
    }

    private void next(Step next, long frame) {
        step = next;
        enteredAt = System.nanoTime();
        afterFrame = frame;
    }

    private static void openEditor() {
        require(ClientCommandHandler.runCommand("huhutalkdemo"), "client command was not recognized");
    }

    private static Screen editor(Minecraft mc) {
        require(mc.screen != null && mc.screen.getClass().getSimpleName().equals("DemoCallEditor"),
                "rehearsal editor is not visible");
        return mc.screen;
    }

    private static void setAuto(Screen screen, boolean enabled) throws ReflectiveOperationException {
        if (Boolean.TRUE.equals(addon(STORE, "isAutoOpenPhone")) != enabled) {
            click(screen, enabled ? "等待开手机" : "自动开手机");
        }
        require(Boolean.TRUE.equals(addon(STORE, "isAutoOpenPhone")) == enabled, "phone mode did not change");
    }

    private static void click(Screen screen, String label) {
        for (var widget : screen.children()) {
            if (widget instanceof Button button && button.active && button.visible
                    && button.getMessage().getString().equals(label)) {
                require(screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                        button.getY() + button.getHeight() / 2.0, 0), "button click was not consumed: " + label);
                return;
            }
        }
        throw new IllegalStateException("missing button: " + label);
    }

    private static List<String> texts(GroupChatPage group) throws Exception {
        Object view = fieldValue(group, "demo");
        require(view != null, "group page is not bound to a demo view");
        return ((List<?>) view.getClass().getMethod("messages").invoke(view)).stream()
                .map(GroupChat.Message.class::cast).map(GroupChat.Message::text).toList();
    }

    private static Object addon(String className, String method) throws ReflectiveOperationException {
        return Class.forName(className).getMethod(method).invoke(null);
    }

    private static Object staticField(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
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

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}
