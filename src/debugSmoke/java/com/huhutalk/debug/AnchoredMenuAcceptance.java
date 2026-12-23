package com.huhutalk.debug;

import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimTween;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

final class AnchoredMenuAcceptance {
    static final String PLUS = "anchored-menu-plus";
    static final String MEMBER = "anchored-menu-member";
    static final String MODEL = "anchored-menu-model";

    private enum Stage {
        MODE, LIST, ENTER, REVERSE, OPEN, EXIT, CLEAR, NAVIGATE,
        ANIMATION_OFF, ANIMATION_OFF_OPEN, ANIMATION_OFF_CLOSED,
        GROUP, CONTROLS, TARGET, HOLD, MEMBER_ENTER, MEMBER_OPEN, MEMBER_EXIT, MEMBER_CLEAR,
        REPEAT_HOLD, CONFIRM, CANCEL, PROFILE
    }

    private record Rect(double left, double top, double scale, int width, int height) {}

    private final Minecraft mc;
    private CompletableFuture<Void> smartFixture;
    private final String maid;
    private final CompletableFuture<ImageDrawerAcceptance.GroupSeed> seed;
    private final PhoneOverlay.RenderMode originalMode = PhoneOverlay.getRenderMode();
    private final boolean animation = HuhuTalkClientSettings.isUiAnimationEnabled();
    private final int slot;
    private final ItemStack stack;
    private final float pitch;
    private final List<String> failures = new ArrayList<>();
    private final boolean[] plus = new boolean[2];
    private final boolean[] member = new boolean[2];
    private int run;
    private Stage stage;
    private MessageListPage list;
    private GroupChatPage settings;
    private Object motion;
    private int width, height, top, row;
    private double x, y, anchorX, anchorY;
    private boolean pressed, restored;
    private long start, deadline, closing;
    private boolean scrolled, edgeClamped;
    private GroupChat.Actor actor;

    AnchoredMenuAcceptance(Minecraft mc, String maid, CompletableFuture<ImageDrawerAcceptance.GroupSeed> seed) {
        this.mc = mc;
        this.maid = maid;
        this.seed = seed;
        slot = mc.player.getInventory().selected;
        stack = mc.player.getInventory().getItem(slot).copy();
        pitch = mc.player.getXRot();
    }

    boolean done() { return run == 4; }
    private boolean model() { return run >= 2; }
    private boolean members() { return run % 2 == 1; }
    private int modeIndex() { return run / 2; }
    private String id() { return members() ? MEMBER : PLUS; }
    private String label() { return model() ? "model" : "floating"; }

    void frame() {
        if (done()) return;
        try {
            if (stage == null) prepare();
            check(System.nanoTime() < deadline, "timeout");
            step();
        } catch (Exception failure) {
            failures.add(label() + "/" + id() + "/" + stage + ": " + failure);
            advance();
        }
    }

    private GroupChatPage controlsPage;
    private boolean originalStyle;
    private long controlsAt;
    private int controlsStep;

    private void sampleControls() throws Exception {
        String prefix = "controls-" + label() + "-";
        var field = GroupChatPage.class.getDeclaredField("mentionStart");
        field.setAccessible(true);
        var input = (com.huhutalk.api.phone.ui.PhoneTextArea) fieldValue(controlsPage, "input");
        var draft = fieldValue(controlsPage, "mentions");
        int h = integer(controlsPage, "contentViewHeight");
        int composer = integer(controlsPage, "composerY", new Class<?>[]{int.class}, h);
        int content = integer(controlsPage, "contentTop");
        int center = PhoneOverlay.getPhoneWidth() / 2;
        switch (controlsStep++) {
            case 0 -> {
                StyleProbe.shot(prefix + "modern");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 1 -> {
                StyleProbe.shot(prefix + "classic");
                input.value("@");
                invoke(draft, "endEdit", new Class<?>[]{String.class, boolean.class}, "@", false);
                invoke(draft, "cursor", new Class<?>[]{int.class}, 1);
                field.setInt(controlsPage, 0);
            }
            case 2 -> {
                StyleProbe.shot(prefix + "classic-picker");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 3 -> {
                StyleProbe.shot(prefix + "picker");
                clickContent(center, content + composer - integer(controlsPage, "rowHeight") / 2);
                check(field.getInt(controlsPage) == -1 && input.value().equals("@"), "mention cancel");
                record("mentionCancel", true);
                field.setInt(controlsPage, 0);
            }
            case 4 -> {
                var choices = (List<?>) invoke(controlsPage, "mentionChoices", new Class<?>[0]);
                int first = integer(controlsPage, "mentionPickerTop", new Class<?>[]{int.class, int.class},
                        composer, choices.size());
                clickContent(center, content + first + integer(controlsPage, "rowHeight") / 2);
                check(field.getInt(controlsPage) == -1 && input.value().strip().equals(
                        GroupChat.mentionText((GroupChat.Member) choices.getFirst())), "mention selection");
                record("mentionSelection", input.value());
            }
            case 5 -> {
                StyleProbe.shot(prefix + "selected");
                int slot = integer(controlsPage, "mentionButtonWidth");
                record("mentionButtonWidth", slot);
                if (slot > 0) {
                    String before = input.value();
                    int buttonX = integer(controlsPage, "composerLeft") - slot / 2;
                    clickContent(buttonX, content + composer + integer(controlsPage, "composerHeight") / 2);
                    check(field.getInt(controlsPage) >= 0, "mention shortcut did not open");
                    clickContent(center, content + composer - integer(controlsPage, "rowHeight") / 2);
                    check(field.getInt(controlsPage) == -1 && input.value().equals(before), "shortcut changed draft on cancel");
                    record("shortcutCancel", true);
                }
                invoke(draft, "clear", new Class<?>[0]);
                input.value("");
                HuhuTalkClientSettings.setModernChat(originalStyle);
                HuhuTalkClientSettings.setUiAnimation(false);
                PhoneOverlay.popPage();
                controlsPage = null;
                HuhuTalkClientSettings.setUiAnimation(true);
                PhoneOverlay.pushPage(settings);
                stage = Stage.TARGET;
            }
        }
    }

    private void prepare() {
        deadline = System.nanoTime() + 8_000_000_000L;
        HuhuTalkClientSettings.setUiAnimation(false);
        if (model()) {
            if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
            mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            mc.player.setXRot(65);
            if (!PhoneOverlay.isModelScreen()) PhoneOverlay.armHolderAutoOpen();
        } else if (!PhoneOverlay.isFloatingScreen()) {
            PhoneOverlay.toggle();
        }
        HuhuTalkClientSettings.setUiAnimation(true);
        stage = Stage.MODE;
    }

    private void step() throws Exception {
        switch (stage) {
            case MODE -> {
                if (!uiSettled() || !PhoneOverlay.isOperatingPhone()
                        || !(model() ? PhoneOverlay.hasModelScreen() : PhoneOverlay.isFloatingScreen())) return;
                record("display", display(mc));
                PhoneOverlay.openChatApp();
                if (PhoneOverlay.getCurrentPage() instanceof MessageListPage page) list = page;
                if (members()) GroupInboxClient.refresh();
                stage = Stage.LIST;
            }
            case LIST -> {
                if (!uiSettled() || !(PhoneOverlay.getCurrentPage() instanceof MessageListPage page)) return;
                list = page;
                if (members()) {
                    stage = Stage.GROUP;
                    return;
                }
                dimensions(list);
                row = integer(list, "menuRowHeight");
                motion = fieldValue(list, "createMenu");
                anchorX = width - integer(list, "topBarHeight") / 2.0;
                anchorY = -integer(list, "topBarHeight") / 2.0;
                click("plus-open", anchorX, anchorY);
                check(open(), "plus did not open");
                stage = Stage.ENTER;
            }
            case ENTER -> {
                double p = progress();
                if (p <= 0) return;
                check(p < 1, "missing plus intermediate frame");
                sample("enter", p);
                click("plus-reverse-close", anchorX, anchorY);
                check(!open() && active() && near(p, number(motion, "start")), "close continuity");
                stage = Stage.REVERSE;
            }
            case REVERSE -> {
                double p = progress();
                check(p > 0 && p < 1, "plus reverse window missed");
                click("plus-reverse-open", anchorX, anchorY);
                check(open() && near(p, number(motion, "start")), "reopen continuity");
                stage = Stage.OPEN;
            }
            case OPEN -> {
                if (progress() < 1) return;
                sample("open", 1);
                click("plus-close", anchorX, anchorY);
                check(!open() && active(), "animated close did not start");
                stage = Stage.EXIT;
            }
            case EXIT -> {
                double p = progress();
                if (p >= 1) return;
                check(p > 0, "missing plus close frame");
                sample("exit", p);
                Rect rect = rect();
                double bottom = Math.min(height, rect.top + rect.height * rect.scale);
                double secondRow = Math.max(0, rect.top + row * rect.scale);
                check(bottom > secondRow, "no visible old nearby row");
                click("closing-nearby-row", rect.left + rect.width * rect.scale / 2, (bottom + secondRow) / 2);
                check(current(list) && !open(), "closing row navigated");
                record("oldRowPagePreserved", true);
                stage = Stage.CLEAR;
            }
            case CLEAR -> {
                if (active()) return;
                check(progress() == 0, "plus not fully closed");
                shot("closed");
                click("plus-reopen", anchorX, anchorY);
                stage = Stage.NAVIGATE;
            }
            case NAVIGATE -> {
                if (progress() < 1) return;
                rowClick("visible-nearby-row", 1);
                check(PhoneOverlay.getCurrentPage() instanceof GroupChatPage page
                        && "NEARBY".equals(fieldValue(page, "view").toString()), "nearby navigation missed");
                record("visibleRowDestination", "NEARBY");
                PhoneOverlay.popPage();
                stage = Stage.ANIMATION_OFF;
            }
            case ANIMATION_OFF -> {
                if (!uiSettled() || !current(list)) return;
                check(!active() && progress() == 0 && fieldValue(motion, "visible") == null,
                        "plus not clear before animation-off click");
                HuhuTalkClientSettings.setUiAnimation(false);
                record("animationOffUiAnimationEnabled", HuhuTalkClientSettings.isUiAnimationEnabled());
                check(!HuhuTalkClientSettings.isUiAnimationEnabled(), "UI animation still enabled");
                click("animation-off-open", anchorX, anchorY);
                check(open() && fieldValue(motion, "tween") == null, "animation-off open did not snap");
                record("animationOffOpenTween", false);
                stage = Stage.ANIMATION_OFF_OPEN;
            }
            case ANIMATION_OFF_OPEN -> {
                check(current(list) && !HuhuTalkClientSettings.isUiAnimationEnabled()
                        && progress() == 1 && fieldValue(motion, "tween") == null,
                        "first frame did not reach animation-off open endpoint");
                Rect drawn = rect();
                check(drawn.width == integer(list, "menuWidth") && drawn.height == 2 * row,
                        "animation-off rectangle has unexpected dimensions");
                sample("animation-off-open", 1);
                click("animation-off-close", anchorX, anchorY);
                check(current(list) && !active() && progress() == 0 && fieldValue(motion, "visible") == null,
                        "animation-off close did not clear synchronously");
                record("animationOffCloseSameCall", Map.of("progress", 0, "visible", false, "tween", false));
                stage = Stage.ANIMATION_OFF_CLOSED;
            }
            case ANIMATION_OFF_CLOSED -> {
                check(current(list) && !HuhuTalkClientSettings.isUiAnimationEnabled()
                        && !active() && progress() == 0 && fieldValue(motion, "visible") == null,
                        "first frame did not retain animation-off closed endpoint");
                record("animationOffClosedGeometry", Map.of("progress", 0, "drawn", List.of()));
                shot("animation-off-closed");
                plus[modeIndex()] = true;
                advance();
            }
            case GROUP -> {
                if (!seed.isDone()) return;
                var groupSeed = seed.join();
                var entry = GroupInboxClient.row(groupSeed.id());
                if (entry == null) return;
                var group = entry.group();
                if ("1".equals(System.getenv("HUHUTALK_INLINE_ZH"))) {
                    var server=java.util.Objects.requireNonNull(mc.getSingleplayerServer());
                    if (smartFixture==null) {
                        var user=mc.player.getUUID();
                        smartFixture=CompletableFuture.runAsync(()->{
                            var player=server.getPlayerList().getPlayer(user);
                            try {
                                var state=com.huhutalk.core.social.GroupChatService.readOrdinaryParticipation(player,group.id());
                                var mode=com.huhutalk.core.social.GroupChatService.OrdinaryMode.SMART;
                                if (state.version()==0 || state.mode()!=mode)
                                    com.huhutalk.core.social.GroupChatService.updateOrdinaryParticipation(
                                            player,group.id(),state.version(),mode,List.of());
                            } catch(java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                        },server);
                    }
                    if (!smartFixture.isDone()) return;
                    smartFixture.join();
                    record("smartFixture",true);
                }
                actor = GroupChat.Actor.maid(java.util.UUID.fromString(maid));
                check(group.member(actor) != null, "fixture maid missing from inbox group");
                var view = Class.forName(GroupChatPage.class.getName() + "$View");
                Object members = List.of(view.getEnumConstants()).stream()
                        .filter(value -> "MEMBERS".equals(value.toString())).findFirst().orElseThrow();
                var constructor = GroupChatPage.class.getDeclaredConstructor(view, group.getClass());
                constructor.setAccessible(true);
                settings = constructor.newInstance(members, group);
                record("inboxGroup", Map.of("id", group.id().toString(), "seed", groupSeed.source()));
                if ("1".equals(System.getenv("HUHUTALK_GROUP_CONTROLS"))) {
                    Object chat = List.of(view.getEnumConstants()).stream()
                            .filter(value -> "CHAT".equals(value.toString())).findFirst().orElseThrow();
                    controlsPage = constructor.newInstance(chat, group);
                    controlsStep = 0;
                    originalStyle = HuhuTalkClientSettings.isModernChat();
                    PhoneOverlay.pushPage(controlsPage);
                    stage = Stage.CONTROLS;
                    controlsAt = System.nanoTime();
                    deadline += 6_000_000_000L;
                } else {
                    PhoneOverlay.pushPage(settings);
                    stage = Stage.TARGET;
                }
            }
            case CONTROLS -> {
                if (!uiSettled() || !current(controlsPage) || System.nanoTime() - controlsAt < 320_000_000L) return;
                sampleControls();
                controlsAt = System.nanoTime();
                PhoneOverlay.requestRedraw();
            }
            case TARGET -> {
                if (model() && "1".equals(System.getenv("HUHUTALK_CAMERA_DARK")) && cameraVisualStep == 0) {
                    if (cameraVisual == null) {
                        if (!uiSettled() || !current(settings)) return;
                        cameraVisual = new CameraUiVisual(mc, settings);
                        deadline += 60_000_000_000L;
                    }
                    if (cameraVisual.frame(uiSettled())) {
                        deadline -= 60_000_000_000L - cameraVisual.elapsed();
                        cameraVisual = null;
                        cameraVisualStep = 1;
                    }
                    return;
                }
                if ("1".equals(System.getenv("HUHUTALK_BLACK_GROUPS")) && groupPickerStep == 0) {
                    if (groupPickerVisual == null) {
                        if (!uiSettled() || !current(settings)
                                || !Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return;
                        groupPickerVisual = new GroupPickerVisual(mc, settings, label(), seed.join().id());
                        deadline += 35_000_000_000L;
                    }
                    if (groupPickerVisual.frame(uiSettled())) {
                        deadline -= 35_000_000_000L - groupPickerVisual.elapsed();
                        groupPickerVisual = null;
                        groupPickerStep = 1;
                    }
                    return;
                }
                if ("1".equals(System.getenv("HUHUTALK_REST_SETTINGS")) && restStep < 1) {
                    if (restVisual == null) {
                        if (!uiSettled() || !current(settings)
                                || !Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return;
                        restVisual = new RestSettingsVisual(mc, settings, label());
                        deadline += 35_000_000_000L;
                    }
                    if (restVisual.frame(uiSettled())) {
                        deadline -= 35_000_000_000L - restVisual.elapsed();
                        restVisual = null;
                        restStep = 1;
                    }
                    return;
                }
                if ("1".equals(System.getenv("HUHUTALK_QUOTE_HD")) && quoteHdStep < 5) {
                    sampleQuoteHd();
                    return;
                }
                if (FORMS_PROBE && sampleForms()) return;
                if (!uiSettled() || !current(settings)) return;
                if (!Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return;
                if (sampleSettings()) return;
                dimensions(settings);
                row = integer(settings, "rowHeight");
                motion = fieldValue(settings, "memberMenuMotion");
                var group = GroupChat.Group.class.cast(fieldValue(settings, "group"));
                int index = group.members().indexOf(group.member(actor));
                int columns = integer(settings, "gridColumns");
                int cell = integer(settings, "settingsWidth") / columns;
                int cellHeight = integer(settings, "gridCellHeight");
                check(index >= 0 && index < integer(settings, "previewCount"), "maid outside rendered grid");
                x = integer(settings, "settingsInset") + (index % columns + .5) * cell;
                y = integer(settings, "memberGridY") + index / columns * cellHeight + 2;
                // Move the rendered grid toward the top edge using the regular scroll input.
                if (y > 4 && !scrolled) {
                    double speed = Number.class.cast(invoke(settings, "scrollSpeed", new Class<?>[0])).doubleValue();
                    PhoneOverlay.handleMouseScroll(x + PhoneOverlay.getPhoneX(),
                            Math.min(height - 1, y) + top + PhoneOverlay.getStatusBarHeight()
                                    + staticInt(PhoneOverlay.class, "renderedPhoneY"), -(y - 3.25) / speed);
                    scrolled = true;
                    return;
                }
                y -= integer(settings, "scrollOffset");
                check(y >= 0 && y < height, "maid coordinate outside viewport");
                if (HOLD_PROBE && controlStep == 0) {
                    record("initialGrab", mc.mouseHandler.isMouseGrabbed());
                    record("initialFocus", mc.isWindowActive());
                    mc.mouseHandler.releaseMouse();
                    startHold("uncaptured");
                    controlStep++;
                    return;
                }
                if (HOLD_PROBE && controlStep == 1) {
                    if (elapsed(start) < PhoneOverlay.LONG_PRESS_MS + 10) return;
                    recordHoldState("uncaptured/beforeRelease");
                    release();
                    record("uncaptured/open", open());
                    check(!open(), "uncaptured input leaked into member menu");
                    long window = mc.getWindow().getWindow();
                    if (!mc.isWindowActive() || GLFW.glfwGetWindowAttrib(window,GLFW.GLFW_FOCUSED)!=GLFW.GLFW_TRUE)
                        GLFW.glfwFocusWindow(window);
                    controlStep++;
                    return;
                }
                if (HOLD_PROBE && !captured()) {
                    if (mc.isWindowActive() && mc.screen == null && !mc.mouseHandler.isMouseGrabbed())
                        mc.mouseHandler.grabMouse();
                    return;
                }
                startHold("member-long-press");
                stage = Stage.HOLD;
            }
            case HOLD -> {
                if (!releaseLong("firstHoldMs")) return;
                anchorX = number(settings, "memberAnchorX");
                anchorY = number(settings, "memberAnchorY");
                check(near(x, anchorX) && near(y, anchorY), "member anchor differs from input");
                stage = Stage.MEMBER_ENTER;
            }
            case MEMBER_ENTER -> {
                double p = progress();
                if (p <= 0) return;
                check(p < 1, "missing member intermediate frame");
                sample("enter", p);
                stage = Stage.MEMBER_OPEN;
            }
            case MEMBER_OPEN -> {
                if (progress() < 1) return;
                sample("open", 1);
                if (SETTINGS_PROBE) StyleProbe.shot("settings-" + label() + "-menu");
                click("member-menu-cancel", -1 + width, height - 1);
                check(!open() && active() && current(settings), "outside click did not start exit");
                closing = System.nanoTime();
                stage = Stage.MEMBER_EXIT;
            }
            case MEMBER_EXIT -> {
                double p = progress();
                if (p >= 1) return;
                check(p > 0, "missing member exit intermediate frame");
                sample("exit", p);
                startHold("short-press-during-exit");
                check(Boolean.TRUE.equals(fieldValue(settings, "heldMemberDuringMenuExit")), "exit press not captured");
                stage = Stage.MEMBER_CLEAR;
            }
            case MEMBER_CLEAR -> {
                if (active()) return;
                long elapsed = elapsed(start);
                release();
                check(elapsed < PhoneOverlay.LONG_PRESS_MS && current(settings), "exit short press opened a profile or exceeded threshold");
                record("exitShortPressMs", elapsed);
                record("exitObservedMs", elapsed(closing));
                record("timing", Map.of("longPressThresholdMs", PhoneOverlay.LONG_PRESS_MS,
                        "animationMs", Math.round(1000 * AnimTween.DURATION),
                        "realRapidReversal", "not reachable within nominal exit duration"));
                shot("closed");
                startHold("second-member-long-press");
                stage = Stage.REPEAT_HOLD;
            }
            case REPEAT_HOLD -> {
                if (!releaseLong("secondHoldMs")) return;
                stage = Stage.CONFIRM;
            }
            case CONFIRM -> {
                if (progress() < 1) return;
                check(integer(settings, "menuRows") == 4, "fixture member cannot show kick confirmation");
                rowClick("kick-confirmation-only", 2);
                check("KICK".equals(String.valueOf(fieldValue(settings, "confirmation")))
                        && actor.equals(fieldValue(settings, "confirmTarget")), "wrong kick confirmation target");
                stage = Stage.CANCEL;
            }
            case CANCEL -> {
                shot("kick-confirmation");
                if (SETTINGS_PROBE) StyleProbe.shot("settings-" + label() + "-confirm");
                int confirmTop = integer(settings, "menuTop", new Class<?>[]{int.class}, height);
                click("cancel-confirmation", width / 2.0, confirmTop + row * 2.5);
                check(current(settings) && fieldValue(settings, "confirmation") == null, "confirmation did not cancel");
                record("kickConfirmationCancelled", true);
                stage = Stage.PROFILE;
            }
            case PROFILE -> {
                startHold("steady-member-short-press");
                release();
                check(PhoneOverlay.getCurrentPage() != null
                        && "ContactInfoPage".equals(PhoneOverlay.getCurrentPage().getClass().getSimpleName()),
                        "steady short press missed profile");
                record("steadyShortPressDestination", "ContactInfoPage");
                PhoneOverlay.popPage();
                check(model() || edgeClamped, "floating fixture did not exercise vertical edge clamp");
                member[modeIndex()] = true;
                advance();
            }
        }
    }

    private void dimensions(IPhonePage page) throws Exception {
        width = integer(page, "width");
        height = integer(page, "contentViewHeight");
        top = integer(page, "contentTop");
    }

    private Rect sample(String phase, double p) throws Exception {
        Rect rect = rect();
        int left = members() ? integer(settings, "pad") : width - rect.width;
        int rawTop = (int) Math.round(anchorY - row / 2.0);
        int limit = Math.max(0, height - rect.height);
        int targetTop = members() ? Math.clamp(rawTop, 0, limit) : 0;
        check(open() || phase.equals("exit"), "unexpected menu state");
        check(near(rect.left, anchorX + (left - anchorX) * p)
                && near(rect.top, anchorY + (targetTop - anchorY) * p)
                && near(rect.scale, Math.min(1.0, (double) height / rect.height) * p),
                "drawn rectangle does not follow anchor");
        record(phase + "Geometry", Map.of(
                "anchor", List.of(anchorX, anchorY), "progress", p,
                "drawn", List.of(rect.left, rect.top, rect.width * rect.scale, rect.height * rect.scale),
                "content", List.of(width, height), "unclampedTop", members() ? rawTop : 0, "targetTop", targetTop));
        if (phase.equals("open")) {
            check(rect.left >= 0 && rect.top >= 0
                    && rect.left + rect.width * rect.scale <= width + .02
                    && rect.top + rect.height * rect.scale <= height + .02,
                    "open rectangle outside viewport");
            if (members()) {
                edgeClamped = rawTop != targetTop;
                if (!edgeClamped) check(rawTop >= 0 && rawTop <= limit && near(rect.top, rawTop),
                        "unclamped member rectangle differs from in-bounds original");
                record("edgeSample", edgeClamped ? "clamped" : "in-bounds unchanged");
            }
        }
        shot(phase);
        return rect;
    }

    private Rect rect() throws Exception {
        var layout = fieldValue(motion, "visible");
        check(layout != null, "missing drawn layout");
        return new Rect(number(layout, "left"), number(layout, "top"), number(layout, "scale"),
                (int) number(layout, "width"), (int) number(layout, "height"));
    }

    private void rowClick(String label, int index) throws Exception {
        Rect r = rect();
        click(label, r.left + r.width * r.scale / 2, r.top + (index + .5) * row * r.scale);
    }

    private void click(String label, double cx, double cy) {
        recordClick(id(), label() + "/" + label, cx, cy + top);
        clickContent(cx, cy + top);
    }

    private static final boolean HOLD_PROBE = "1".equals(System.getenv("HUHUTALK_HOLD_PROBE"));
    private int controlStep;
    private static final boolean SETTINGS_PROBE = "1".equals(System.getenv("HUHUTALK_SETTINGS_PROBE"));
    private int settingsStep;
    private long settingsAt;
    private boolean savedStyle;

    private static final boolean FORMS_PROBE = "1".equals(System.getenv("HUHUTALK_FORMS_PROBE"));
    private static final String[] FORM_NAMES = {"ordinary", "opening", "continuation", "outing"};
    private int formStep;
    private long formAt;
    private boolean previousModern;
    private IPhonePage directory;

    private static List<?> formRows(IPhonePage page, String layout) throws Exception {
        return (List<?>) invoke(invoke(page, layout, new Class<?>[0]), "rows", new Class<?>[0]);
    }

    private static void scrollForm(IPhonePage page, int offset) throws Exception {
        invoke(page, "setScrollOffset", new Class<?>[]{int.class}, offset);
    }

    private void verifyOpeningCancel(IPhonePage page) throws Exception {
        Object initial = fieldValue(page, "draftScheduling");
        Object timing = fieldValue(page, "autonomyDraft");
        var rows = formRows(page, "schedulingFormLayout");
        Object toggle = invoke(rows.getFirst(), "widget", new Class<?>[0]);
        if (toggle instanceof com.huhutalk.api.phone.ui.PhoneDropdown)
            toggle = invoke(rows.get(1), "widget", new Class<?>[0]);
        pressFormRow(page, toggle);
        check(!initial.equals(fieldValue(page, "draftScheduling")), "opening toggle");
        rows = formRows(page, "schedulingFormLayout");
        var buttons = new java.util.ArrayList<Object>();
        for (var row : rows) {
            if ((boolean) fieldValue(row, "actionRow")) buttons.add(row);
        }
        Object save = buttons.get(0), cancel = buttons.get(1);
        check(integer(save, "actionY") == integer(cancel, "actionY")
                && integer(save, "actionX") + integer(save, "actionWidth") < integer(cancel, "actionX"),
                "separate opening actions");
        check((boolean) invoke(save, "enabled", new Class<?>[0]), "save enabled");
        pressFormRow(page, cancel);
        check(initial.equals(fieldValue(page, "draftScheduling")), "opening cancel");
        record("openingReset", true);

        rows = formRows(page, "schedulingFormLayout");
        for (var row : rows) {
            Object widget = invoke(row, "widget", new Class<?>[0]);
            if (widget == null || !widget.getClass().getSimpleName().equals("PhoneStepper")) continue;
            scrollForm(page, Math.max(0, integer(row, "y") - 8));
            int index = rows.indexOf(row);
            rows = formRows(page, "schedulingFormLayout");
            widget = invoke(rows.get(index), "widget", new Class<?>[0]);
            double x = integer(widget, "x") + integer(widget, "width") / 2.0;
            double y = integer(widget, "y") + integer(widget, "height") / 4.0;
            check((boolean) invoke(page, "onContentClick", new Class<?>[]{double.class, double.class, int.class, int.class},
                    x, y, 0, GLFW.GLFW_PRESS), "timing plus");
            check(!timing.equals(fieldValue(page, "autonomyDraft")), "timing changed");
            rows = formRows(page, "schedulingFormLayout");
            int actions = 0;
            for (int j = index; j < rows.size(); j++) {
                if (!(boolean) fieldValue(rows.get(j), "actionRow") || ++actions != 2) continue;
                pressFormRow(page, rows.get(j));
                check(timing.equals(fieldValue(page, "autonomyDraft")), "timing cancel");
                record("timingReset", true);
                return;
            }
        }
        throw new IllegalStateException("Missing timing controls");
    }

    private static void pressFormRow(IPhonePage page, Object row) throws Exception {
        int y = integer(row, "y") + integer(row, "height") / 2;
        check(y >= 0 && y < integer(page, "contentViewHeight"), "form row clipped");
        check(Boolean.TRUE.equals(invoke(page, "onContentClick",
                new Class<?>[]{double.class, double.class, int.class, int.class},
                integer(row, "x") + integer(row, "width") / 2.0, (double) y, 0, GLFW.GLFW_PRESS)), "form click");
    }

    private int sceneStep;

    private Object findSceneRow(IPhonePage page, String field) throws Exception {
        scrollForm(page, 0);
        var rows = formRows(page, "schedulingFormLayout");
        for (int i = 0; i < rows.size(); i++) {
            Object value = fieldValue(rows.get(i), field);
            if (value == null || Boolean.FALSE.equals(value)) continue;
            scrollForm(page, Math.max(0, integer(rows.get(i), "y") - 8));
            return formRows(page, "schedulingFormLayout").get(i);
        }
        throw new IllegalStateException("Missing scene row " + field);
    }

    private boolean sampleScene(IPhonePage page) throws Exception {
        String prefix = "presets-" + label() + "-";
        var menu = (com.huhutalk.api.phone.ui.PhoneDropdown) fieldValue(page, "sceneMenu");
        switch (sceneStep++) {
            case 0 -> {
                scrollForm(page, 0);
                verifyOpeningCancel(page);
                scrollForm(page, 0);
                formRows(page, "schedulingFormLayout");
                pressFormRow(page, menu);
                check(menu.expanded(), "presets expanded");
            }
            case 1 -> {
                StyleProbe.shot(prefix + "menu");
                int h = integer(menu, "rowHeight");
                check(menu.mousePressed(menu.x() + 3, menu.y() + menu.height() + 1.5 * h, 0), "select daily");
                check(integer(page, "sceneIndex") == 1 && integer(fieldValue(page, "autonomyDraft"),
                        "openingIdleSeconds") == 120, "daily preset");
                record("dailyDraft", true);
            }
            case 2 -> {
                StyleProbe.shot(prefix + "daily");
                Object row = findSceneRow(page, "editNumber");
                double x = ((Number) fieldValue(row, "valueX")).doubleValue() + 2;
                double y = ((Number) fieldValue(row, "valueY")).doubleValue() + 2;
                check((boolean) invoke(page, "onContentClick", new Class<?>[]{double.class, double.class, int.class, int.class},
                        x, y, 0, GLFW.GLFW_PRESS), "number click");
                var screen = net.minecraft.client.Minecraft.getInstance().screen;
                check(screen != null && screen.getClass().getSimpleName().equals("ScheduleNumberScreen"), "number editor");
                var box = (net.minecraft.client.gui.components.EditBox) fieldValue(screen, "input");
                box.setValue("0");
                check(!(boolean) invoke(screen, "valid", new Class<?>[0]), "reject zero");
                box.setValue("75");
                screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
                check(integer(fieldValue(page, "autonomyDraft"), "openingIdleSeconds") == 75, "manual interval");
                record("directInput", true);
                pressFormRow(page, findSceneRow(page, "navigation"));
                check((boolean) fieldValue(page, "scheduleAdvanced"), "expanded");
                findSceneRow(page, "editNumber");
            }
            case 3 -> {
                StyleProbe.shot(prefix + "advanced");
                pressFormRow(page, findSceneRow(page, "navigation"));
                check(!(boolean) fieldValue(page, "scheduleAdvanced"), "collapsed");
                scrollForm(page, 0);
                record("folded", true);
            }
            case 4 -> {
                StyleProbe.shot(prefix + "custom");
                check(page.onBackPressed(), "unsaved back");
            }
            case 5 -> {
                StyleProbe.shot(prefix + "leave");
                pressFormRow(page, formRows(page, "schedulingFormLayout").get(1));
                check((boolean) invoke(page, "hasDraftChanges", new Class<?>[0]), "keep draft");
                check(page.onBackPressed(), "confirm again");
                pressFormRow(page, formRows(page, "schedulingFormLayout").get(2));
                check(current(directory), "discard");
                record("leaveDraft", true);
                sceneStep = 0;
                return false;
            }
        }
        formAt = System.nanoTime();
        return true;
    }

    private int diagnosticStep;
    private int budgetStep;
    private long budgetStarted;
    private Object budgetSnapshot;

    private void pressBudget(IPhonePage page, int index) throws Exception {
        scrollForm(page, 0);
        var row = formRows(page, "layout").get(index);
        scrollForm(page, Math.max(0, integer(row, "y") - 12));
        pressFormRow(page, formRows(page, "layout").get(index));
    }

    private void sampleBudget(IPhonePage page) throws Exception {
        String prefix = "hub-" + label() + "-";
        switch (budgetStep) {
            case 0 -> pressFormRow(page, formRows(page, "layout").get(1));
            case 1 -> {
                check(page.getClass().getSimpleName().equals("GroupBudgetPage"), "budget page");
                if (fieldValue(page, "pending") != null) return;
                budgetSnapshot = fieldValue(page, "snapshot");
                check(budgetSnapshot != null, "budget snapshot");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 2 -> {
                StyleProbe.shot(prefix + "classic");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 3 -> {
                StyleProbe.shot(prefix + "modern");
                scrollForm(page, Integer.MAX_VALUE);
            }
            case 4 -> {
                StyleProbe.shot(prefix + "bottom");
                var rows = formRows(page, "layout");
                int i = 0;
                while (i < rows.size() && invoke(rows.get(i), "action", new Class<?>[0]) == null) i++;
                if (i == rows.size() || (i > 0 && !Boolean.TRUE.equals(invoke(
                        invoke(budgetSnapshot, "model", new Class<?>[0]), "editable", new Class<?>[0])))) {
                    record("budgetReadOnly", true);
                    PhoneOverlay.popPage();
                    budgetStep = 16;
                    return;
                }
                pressBudget(page, i);
            }
            case 5 -> {
                StyleProbe.shot(prefix + "plans");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 6 -> {
                StyleProbe.shot(prefix + "pixel");
                pressBudget(page, 1);
            }
            case 7 -> {
                check(((Number) fieldValue(page, "draft")).intValue() == 20, "saver limit");
                StyleProbe.shot(prefix + "saver");
                check(page.onBackPressed(), "back from saver");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 8 -> pressBudget(page, 2);
            case 9 -> {
                check(((Number) fieldValue(page, "draft")).intValue() == 50, "everyday limit");
                check(page.onBackPressed(), "back from everyday");
            }
            case 10 -> pressBudget(page, 3);
            case 11 -> {
                check(((Number) fieldValue(page, "draft")).intValue() == 100, "active limit");
                StyleProbe.shot(prefix + "active");
                check(page.onBackPressed(), "back from active");
            }
            case 12 -> pressBudget(page, 4);
            case 13 -> {
                check(((Number) fieldValue(page, "draft")).intValue() == 50, "custom retains original");
                pressBudget(page, 4);
            }
            case 14 -> {
                check(((Number) fieldValue(page, "draft")).intValue() == 60, "custom increase");
                record("fourLimits", true);
                pressBudget(page, formRows(page, "layout").size() - 2);
            }
            case 15 -> {
                check(Boolean.TRUE.equals(fieldValue(page, "review")), "budget review");
                StyleProbe.shot(prefix + "confirm");
                pressBudget(page, formRows(page, "layout").size() - 1);
                check(fieldValue(page, "snapshot") == budgetSnapshot && fieldValue(page, "pending") == null
                        && fieldValue(page, "field") == null, "cancel without submission");
                record("budgetCancel", true);
                PhoneOverlay.popPage();
            }
        }
        budgetStep++;
    }

    private boolean sampleDiagnosis(IPhonePage page, String prefix) throws Exception {
        if ("1".equals(System.getenv("HUHUTALK_BUDGET_HUB")) && budgetStep < 16) {
            if (budgetStep == 0) {
                budgetStarted = System.nanoTime();
                deadline += 18_000_000_000L;
            }
            check(System.nanoTime() - budgetStarted < 18_000_000_000L, "budget capture timeout");
            sampleBudget(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if (budgetStarted != 0) {
            long elapsed = System.nanoTime() - budgetStarted;
            check(elapsed < 18_000_000_000L, "budget capture timeout");
            deadline -= 18_000_000_000L - elapsed;
            record("budgetCaptureMs", elapsed / 1_000_000L);
            budgetStarted = 0;
        }
        if (diagnosticStep == 0 && integer(page, "scrollOffset") != 0) {
            scrollForm(page, 0);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        switch (diagnosticStep) {
            case 0 -> {
                Object read = fieldValue(page, "diagnostic");
                if (read == null || Boolean.TRUE.equals(invoke(read, "waiting", new Class<?>[0]))) return true;
                Object snapshot = invoke(read, "data", new Class<?>[0]);
                check(snapshot != null, "diagnosis unavailable");
                record("diagnosisPlayers", integer(snapshot, "players"));
                record("diagnosisPayer", String.valueOf(invoke(snapshot, "funding", new Class<?>[0])));
                StyleProbe.shot(prefix + "home");
                pressFormRow(page, formRows(page, "layout").getFirst());
                check((boolean) fieldValue(page, "details"), "diagnosis open");
            }
            case 1 -> {
                StyleProbe.shot("billing-" + label() + "-status");
                scrollForm(page, Integer.MAX_VALUE);
            }
            case 2 -> {
                StyleProbe.shot("billing-" + label() + "-actions");
                var rows = formRows(page, "layout");
                pressFormRow(page, rows.get(rows.size() - 2));
            }
            case 3 -> {
                check(page.getClass().getSimpleName().equals("AskAiPage"), "Ask AI route");
                check(!(boolean) invoke(page, "busy", new Class<?>[0]), "no automatic submission");
                Object composer = fieldValue(page, "composer");
                check(!String.valueOf(invoke(composer, "value", new Class<?>[0])).isBlank(), "diagnostic draft");
                check(String.valueOf(fieldValue(page, "groupId")).equals(
                        String.valueOf(invoke(fieldValue(directory, "group"), "id", new Class<?>[0]))), "AI group");
                record("diagnosticDraft", true);
                StyleProbe.shot("billing-" + label() + "-ask");
                PhoneOverlay.popPage();
            }
            case 4 -> {
                check(current(directory) && page.onBackPressed(), "diagnosis back");
                diagnosticStep = 0;
                budgetStep = 0;
                return false;
            }
        }
        diagnosticStep++;
        formAt = System.nanoTime();
        return true;
    }

    private int guideStep;
    private long guideStarted;
    private boolean originalDnd, guideOriginalStyle;

    private void sampleGuide(IPhonePage page) throws Exception {
        String prefix = "guide-" + label() + "-";
        if (guideStep != 0) check(System.nanoTime() - guideStarted < 35_000_000_000L,"settings guide capture timeout");
        switch (guideStep) {
            case 0 -> {
                if (page != settings || !Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return;
                guideStarted = System.nanoTime();
                deadline += 35_000_000_000L;
                originalDnd = HuhuTalkClientSettings.isDndEnabled();
                guideOriginalStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setDndEnabled(true);
                HuhuTalkClientSettings.setModernChat(false);
                PhoneOverlay.pushPage(new com.huhutalk.phone.pages.OriginalSettingsAppPage());
            }
            case 1 -> {
                StyleProbe.shot(prefix + "classic-before");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 2 -> {
                StyleProbe.shot(prefix + "modern-before");
                PhoneOverlay.popPage();
            }
            case 3 -> PhoneOverlay.pushPage(new com.huhutalk.phone.pages.SettingsAppPage());
            case 4 -> {
                StyleProbe.shot(prefix + "modern-after");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 5 -> {
                StyleProbe.shot(prefix + "classic-after");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 6 -> {
                var rows = formRows(page,"guideLayout");
                check(rows.size() >= 9, "missing dnd warning");
                pressFormRow(page,rows.get(2));
            }
            case 7 -> {
                check(page.getClass().getSimpleName().equals("SettingsPage"), "warning destination");
                record("warningDestination",true);
                StyleProbe.shot(prefix + "destination");
                PhoneOverlay.popPage();
            }
            case 8 -> {
                pressFormRow(page,formRows(page,"guideLayout").get(0));
                var screen = mc.screen;
                check(screen != null && screen.getClass().getSimpleName().equals("SettingsSearchScreen"), "search screen");
                ((net.minecraft.client.gui.components.EditBox)fieldValue(screen,"input")).setValue("FPS");
                invoke(screen,"accept",new Class<?>[0]);
            }
            case 9 -> {
                check(formRows(page,"layout").size() >= 3,"FPS search");
                StyleProbe.shot(prefix + "search");
                pressBudget(page,1);
            }
            case 10 -> {
                StyleProbe.shot(prefix + "explain");
                PhoneOverlay.popPage();
            }
            case 11,12 -> PhoneOverlay.popPage();
            case 13 -> {
                check(page == settings,"return from search");
                PhoneOverlay.pushPage(new com.huhutalk.phone.pages.AskAiPage());
            }
            case 14,16 -> {
                check(page.getClass().getSimpleName().equals("AskAiPage"),"ask app");
                var composer = fieldValue(page,"composer");
                invoke(composer,"value",new Class<?>[]{String.class},"帮我关闭免打扰");
                invoke(page,"ask",new Class<?>[0]);
                check(!(boolean)invoke(page,"busy",new Class<?>[0]),"assistant sent a request");
            }
            case 15,17 -> {
                check(page.getClass().getSimpleName().equals("SettingsGuidePage"), "review page");
                check(HuhuTalkClientSettings.isDndEnabled(),"no edit before authorization");
                if (guideStep == 15) StyleProbe.shot(prefix+"confirm");
                int index = formRows(page,"layout").size() - (guideStep == 15 ? 1 : 2);
                pressBudget(page,index);
                if (guideStep == 15) check(HuhuTalkClientSettings.isDndEnabled(),"cancel changed dnd");
                else {
                    check(!HuhuTalkClientSettings.isDndEnabled(),"authorization failed");
                    record("localAuthorization",true);
                }
            }
            case 18 -> {
                StyleProbe.shot(prefix+"done");
                PhoneOverlay.popPage();
            }
            case 19 -> PhoneOverlay.popPage();
            case 20 -> {
                check(page == settings,"return from guide");
                HuhuTalkClientSettings.setDndEnabled(originalDnd);
                HuhuTalkClientSettings.setModernChat(guideOriginalStyle);
                long took = System.nanoTime()-guideStarted;
                deadline -= 35_000_000_000L - took;
                record("settingsGuideMs",took/1_000_000L);
                guideStarted = 0;
            }
        }
        guideStep++;
    }

    private int groupPickerStep;
    private GroupPickerVisual groupPickerVisual;
    private int cameraVisualStep;
    private CameraUiVisual cameraVisual;
    private int restStep;
    private RestSettingsVisual restVisual;
    private int quoteHdStep;
    private long quoteHdStart, quoteHdAt, quoteHdSequence;
    private GroupChatPage quoteHdPage;
    private final SpaceVisualAcceptance quoteHdVisual = new SpaceVisualAcceptance();

    private void sampleQuoteHd() throws Exception {
        long now = System.nanoTime();
        if (quoteHdStep > 0) {
            check(now - quoteHdStart < 35_000_000_000L, "quote hd timeout");
            if (!uiSettled() || now - quoteHdAt < 700_000_000L) return;
        }
        switch (quoteHdStep) {
            case 0 -> {
                if (!uiSettled() || !current(settings)
                        || !Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return;
                quoteHdStart = now;
                deadline += 35_000_000_000L;
                quoteHdVisual.begin(mc);
                var group = (GroupChat.Group) fieldValue(settings, "group");
                var view = Class.forName(GroupChatPage.class.getName() + "$View");
                Object chat = List.of(view.getEnumConstants()).stream()
                        .filter(value -> "CHAT".equals(value.toString())).findFirst().orElseThrow();
                var constructor = GroupChatPage.class.getDeclaredConstructor(view, GroupChat.Group.class);
                constructor.setAccessible(true);
                quoteHdPage = constructor.newInstance(chat, group);
                PhoneOverlay.pushPage(quoteHdPage);
            }
            case 1 -> {
                check(current(quoteHdPage), "quote hd chat page");
                if (!(boolean) invoke(quoteHdPage, "idle", new Class<?>[0])
                        || !Boolean.TRUE.equals(fieldValue(quoteHdPage, "historyLoaded"))) return;
                var messages = (java.util.TreeMap<?, ?>) fieldValue(quoteHdPage, "messages");
                long last = messages.isEmpty() ? 0 : (long) messages.lastKey();
                quoteHdSequence = Math.max(last, (long) fieldValue(quoteHdPage, "clearedThrough")) + 1;
                var source = new GroupChat.Message(quoteHdSequence, actor, "大家一起去山里采矿吧，记得带上火把。", System.currentTimeMillis());
                invoke(quoteHdPage, "mergeMessages", new Class<?>[]{List.class, boolean.class, boolean.class, boolean.class},
                        List.of(source), true, false, false);
            }
            case 2 -> {
                check(current(quoteHdPage) && (boolean) invoke(quoteHdPage, "idle", new Class<?>[0]), "quote hd page idle");
                int top = integer(quoteHdPage, "contentTop");
                boolean found = false;
                for (int y = 2; y < integer(quoteHdPage, "contentViewHeight") && !found; y += 3) {
                    for (int x = integer(quoteHdPage, "width") - 4; x > 0; x -= 4) {
                        var xy = new Class<?>[]{double.class, double.class};
                        Object quote = invoke(quoteHdPage, "quoteAt", xy, (double) x, (double) y);
                        if (quote == null || (long) invoke(quote, "sequence", new Class<?>[0]) != quoteHdSequence) continue;
                        check((boolean) invoke(quoteHdPage, "beginPrimaryHold", xy, (double) x, (double) (y + top)), "quote hd hold start");
                        check((boolean) invoke(quoteHdPage, "updatePrimaryHold", new Class<?>[]{double.class, double.class, boolean.class},
                                (double) x, (double) (y + top), true), "quote hd hold update");
                        invoke(quoteHdPage, "endPrimaryHold", new Class<?>[]{boolean.class, boolean.class}, false, true);
                        check(quote.equals(fieldValue(quoteHdPage, "draftQuote")), "quote hd draft");
                        found = true;
                        break;
                    }
                }
                check(found, "quote hd source bubble not visible");
            }
            case 3 -> {
                check(current(quoteHdPage) && fieldValue(quoteHdPage, "draftQuote") != null
                        && integer(quoteHdPage, "quoteDockHeight") > 0, "quote hd preview not visible");
                StyleProbe.shot("quote-hd-" + label() + "-preview");
                var quote = (com.huhutalk.common.chat.ConversationArchive.Quote) fieldValue(quoteHdPage, "draftQuote");
                var reply = new GroupChat.Message(quoteHdSequence + 1, GroupChat.Actor.player(mc.player.getUUID()),
                        "好呀，我们准备好工具就出发！", System.currentTimeMillis(), GroupChat.MessageType.TEXT, null, quote);
                invoke(quoteHdPage, "setDraftQuote", new Class<?>[]{com.huhutalk.common.chat.ConversationArchive.Quote.class}, (Object) null);
                invoke(quoteHdPage, "mergeMessages", new Class<?>[]{List.class, boolean.class, boolean.class, boolean.class},
                        List.of(reply), true, false, false);
            }
            case 4 -> {
                check(current(quoteHdPage), "quote hd reply page");
                boolean visible = false;
                for (int y = 2; y < integer(quoteHdPage, "contentViewHeight") && !visible; y += 3) {
                    for (int x = integer(quoteHdPage, "width") - 4; x > 0; x -= 4) {
                        Object target = invoke(quoteHdPage, "quoteAt", new Class<?>[]{double.class, double.class}, (double) x, (double) y);
                        if (target != null && (long) invoke(target, "sequence", new Class<?>[0]) == quoteHdSequence + 1) {
                            visible = true;
                            break;
                        }
                    }
                }
                check(visible, "quote hd reply bubble not visible");
                StyleProbe.shot("quote-hd-" + label() + "-reply");
                record("quoteHdSyntheticEcho", true);
                PhoneOverlay.popPage();
                quoteHdPage = null;
                quoteHdVisual.restore(mc);
                deadline -= 35_000_000_000L - (now - quoteHdStart);
                quoteHdStart = 0;
            }
        }
        quoteHdStep++;
        quoteHdAt = now;
        PhoneOverlay.requestRedraw();
    }

    private int matchStep;
    private long matchSequence;

    private void sampleMatch(IPhonePage page) throws Exception {
        String prefix = "match-" + label() + "-";
        var group = (GroupChat.Group)fieldValue(settings,"group");
        if (matchStep > 0) check(System.nanoTime()-repairStart < 30_000_000_000L,"match timeout");
        switch (matchStep) {
            case 0 -> {
                check(page == settings,"match start");
                repairStart = System.nanoTime();
                deadline += 30_000_000_000L;
                repairStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                var client = net.minecraft.client.Minecraft.getInstance();
                var server = client.getSingleplayerServer();
                var player = client.player.getUUID();
                if (label().equals("floating")) traceSend = java.util.concurrent.CompletableFuture.runAsync(() ->
                        com.huhutalk.core.social.TraceFixture.seedMatches(server.getPlayerList().getPlayer(player),group.id()),server);
            }
            case 1 -> {
                if (!traceSend.isDone()) return;
                traceSend.join();
                PhoneOverlay.pushPage((IPhonePage)invoke(new com.huhutalk.phone.pages.AskAiPage(),"forGroup",
                        new Class<?>[]{String.class},group.id().toString()));
            }
            case 2 -> {
                invoke(fieldValue(page,"composer"),"value",new Class<?>[]{String.class},"我刚才让她们一起去挖矿，怎么没人回应？");
                invoke(page,"ask",new Class<?>[0]);
                check(!(boolean)invoke(page,"busy",new Class<?>[0]),"unexpected model request");
            }
            case 3 -> {
                check(page.getClass().getSimpleName().equals("GroupTracePage"),"match route");
                if (fieldValue(page,"pending") != null) return;
                var rows = (List<?>)fieldValue(page,"rows");
                check(rows.size()==2,"expected two matches: "+rows.size()+" "+fieldValue(page,"notice"));
                matchSequence = ((com.huhutalk.network.GroupTracePayloads.Row)rows.get(1)).sequence();
                StyleProbe.shot(prefix+"list");
            }
            case 4 -> HuhuTalkClientSettings.setModernChat(false);
            case 5 -> StyleProbe.shot(prefix+"classic-list");
            case 6 -> pressFormRow(page,formRows(page,"layout").get(1));
            case 7 -> {
                check(((com.huhutalk.network.GroupTracePayloads.Row)fieldValue(page,"detail")).sequence()==matchSequence,"selected");
                StyleProbe.shot(prefix+"classic-detail");
            }
            case 8 -> HuhuTalkClientSettings.setModernChat(true);
            case 9 -> StyleProbe.shot(prefix+"detail");
            case 10 -> {
                for (Object row : formRows(page,"layout")) if (invoke(row,"action",new Class<?>[0]) != null) {
                    pressFormRow(page,row);
                    break;
                }
            }
            case 11 -> {
                if (page.getClass().getSimpleName().equals("GroupTracePage")) return;
                check((long)fieldValue(page,"focusedSequence")==matchSequence,"jump target");
                StyleProbe.shot(prefix+"original");
            }
            case 12 -> {
                if (!(boolean)invoke(page,"idle",new Class<?>[0])) return;
                int top = integer(page,"contentTop");
                boolean found = false;
                for (int y=2;y<integer(page,"contentViewHeight") && !found;y+=4) {
                    for (int x=integer(page,"width")-4;x>0;x-=8) {
                        var xy = new Class<?>[]{double.class,double.class};
                        Object quote = invoke(page,"quoteAt",xy,(double)x,(double)y);
                        if (quote == null || (long)invoke(quote,"sequence",new Class<?>[0]) != matchSequence) continue;
                        check((boolean)invoke(page,"beginPrimaryHold",xy,(double)x,(double)(y+top)),"begin reply");
                        check((boolean)invoke(page,"updatePrimaryHold",new Class<?>[]{double.class,double.class,boolean.class},
                                (double)x,(double)(y+top),true),"hold reply");
                        invoke(page,"endPrimaryHold",new Class<?>[]{boolean.class,boolean.class},false,true);
                        check(quote.equals(fieldValue(page,"draftQuote")),"reply draft");
                        found = true;
                        break;
                    }
                }
                check(found,"no original bubble");
                record("matchReply",matchSequence);
            }
            case 13 -> StyleProbe.shot(prefix+"reply");
            case 14,15,16 -> PhoneOverlay.popPage();
            case 17 -> {
                check(page == settings,"match return");
                HuhuTalkClientSettings.setModernChat(repairStyle);
                deadline -= 30_000_000_000L - (System.nanoTime()-repairStart);
                repairStart = 0;
                record("matchReadOnly",true);
            }
        }
        matchStep++;
    }

    private int traceStep;
    private java.util.concurrent.CompletableFuture<Void> traceSend;

    private void sampleTrace(IPhonePage page) throws Exception {
        String prefix = "trace-" + label() + "-";
        var group = (GroupChat.Group)fieldValue(settings,"group");
        if (traceStep > 0) check(System.nanoTime()-repairStart < 25_000_000_000L,"trace timeout");
        switch (traceStep) {
            case 0 -> {
                check(page == settings,"trace start");
                repairStart = System.nanoTime();
                deadline += 25_000_000_000L;
                repairStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                var client = net.minecraft.client.Minecraft.getInstance();
                var server = client.getSingleplayerServer();
                var player = client.player.getUUID();
                traceSend = java.util.concurrent.CompletableFuture.runAsync(() ->
                        com.huhutalk.core.social.TraceFixture.send(server.getPlayerList().getPlayer(player),group.id()),server);
            }
            case 1 -> {
                if (!traceSend.isDone()) return;
                traceSend.join();
                var ask = (IPhonePage)invoke(new com.huhutalk.phone.pages.AskAiPage(),"forGroup",
                        new Class<?>[]{String.class},group.id().toString());
                PhoneOverlay.pushPage(ask);
            }
            case 2 -> {
                invoke(fieldValue(page,"composer"),"value",new Class<?>[]{String.class},"刚才发的那条消息为什么没有女仆回复");
                invoke(page,"ask",new Class<?>[0]);
                check(!(boolean)invoke(page,"busy",new Class<?>[0]),"unexpected model request");
            }
            case 3 -> {
                check(page.getClass().getSimpleName().equals("GroupTracePage"),"trace route");
                if (fieldValue(page,"pending") != null) return;
                var rows = (List<?>)fieldValue(page,"rows");
                check(!rows.isEmpty(),"no trace "+fieldValue(page,"notice"));
                record("traceResult",rows.toString());
                StyleProbe.shot(prefix+"list");
            }
            case 4 -> pressFormRow(page,formRows(page,"layout").get(0));
            case 5 -> {
                check(fieldValue(page,"detail") != null,"trace details");
                StyleProbe.shot(prefix+"detail");
            }
            case 6 -> HuhuTalkClientSettings.setModernChat(false);
            case 7 -> StyleProbe.shot(prefix+"classic-detail");
            case 8 -> check((boolean)invoke(page,"onBackPressed",new Class<?>[0]),"trace back");
            case 9 -> StyleProbe.shot(prefix+"classic-list");
            case 10,11 -> PhoneOverlay.popPage();
            case 12 -> {
                check(page == settings,"trace return");
                HuhuTalkClientSettings.setModernChat(repairStyle);
                deadline -= 25_000_000_000L - (System.nanoTime()-repairStart);
                repairStart = 0;
                record("traceReadOnly",true);
            }
        }
        traceStep++;
    }

    private int followStep;
    private com.huhutalk.network.GroupBudgetPayloads.Snapshot followBefore;

    private void sampleFollow(IPhonePage page) throws Exception {
        String prefix = "follow-"+label()+"-";
        if (followStep>0) check(System.nanoTime()-repairStart<35_000_000_000L,"follow timeout step "+followStep);
        var group = (GroupChat.Group)fieldValue(settings,"group");
        switch (followStep) {
            case 0 -> {
                check(page==settings && net.minecraft.client.Minecraft.getInstance().getSingleplayerServer()!=null,
                        "isolated follow-up");
                repairStart = System.nanoTime();
                deadline += 35_000_000_000L;
                repairStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                PhoneOverlay.pushPage(new com.huhutalk.phone.pages.AskAiPage());
            }
            case 1,4,8,11,15 -> {
                check(page.getClass().getSimpleName().equals("AskAiPage"),"follow page "+followStep);
                String q = switch(followStep) {
                    case 1 -> "那我现在每天还能用多少次？";
                    case 4 -> "事件预算是什么意思，还剩多少？";
                    case 8 -> "帮我把群额度调到节省档";
                    case 11 -> "帮我调到节省档";
                    default -> "帮我调到日常档";
                };
                invoke(fieldValue(page,"composer"),"value",new Class<?>[]{String.class},q);
                invoke(page,"ask",new Class<?>[0]);
                check(!(boolean)invoke(page,"busy",new Class<?>[0]),"model started");
            }
            case 2,5,9,12,13,16,17 -> {
                check(page.getClass().getSimpleName().equals("GroupBudgetPage"),"budget follow step "+followStep);
                if (fieldValue(page,"checking")!=null || fieldValue(page,"pending")!=null) return;
                var s = (com.huhutalk.network.GroupBudgetPayloads.Snapshot)fieldValue(page,"snapshot");
                check(s!=null && group.id().equals(fieldValue(page,"groupId")),"target "+fieldValue(page,"notice"));
                boolean reviewing = fieldValue(page,"field")!=null;
                if (followStep==2) {
                    check(!reviewing,"read only");
                    StyleProbe.shot(prefix+"group");
                } else if (followStep==5) {
                    check(!reviewing,"read should not submit");
                    record("followAdmin",s.admin());
                    check(s.model()!=null && s.model().editable() && s.model().limit()==50 &&
                            s.model().source().name().equals("MISSING_CREDENTIAL"),"isolated sole payer");
                    record("followWorldBefore",s.events());
                    followBefore = s;
                    StyleProbe.shot(prefix+"events");
                    HuhuTalkClientSettings.setModernChat(false);
                } else {
                    check(s.calls()==followBefore.calls() && s.paused()==followBefore.paused()
                            && s.events()==followBefore.events() && s.model().paused()==followBefore.model().paused()
                            && s.model().used()==followBefore.model().used()
                            && s.model().funding()==followBefore.model().funding()
                            && s.model().source()==followBefore.model().source(),"unrelated budget changed");
                    if (followStep==13 || followStep==17) {
                        check(!reviewing && s.model().limit()==(followStep==13 ? 20 : 50),"save result");
                        StyleProbe.shot(prefix+(followStep==13 ? "saved" : "restored"));
                        record("follow"+followStep,s.model().limit());
                        record("followWorldAfter",s.events());
                    } else {
                        check(reviewing && fieldValue(page,"field").toString().equals("GROUP")
                                && (boolean)fieldValue(page,"review") && (int)fieldValue(page,"draft")== (followStep==16?50:20)
                                && s.model().limit()==(followStep==16 ? 20 : 50),"review scope "+followStep);
                        StyleProbe.shot(prefix+(followStep==9?"cancel":followStep==12?"review":"daily"));
                        pressBudget(page,formRows(page,"layout").size()-(followStep==9?1:2));
                        if (followStep==9) {
                            check(fieldValue(page,"pending")==null && fieldValue(page,"field")==null,"cancel");
                            record("followCancel",true);
                        }
                    }
                }
            }
            case 6 -> {
                StyleProbe.shot(prefix+"classic");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 3,7,10,14,18,19 -> PhoneOverlay.popPage();
            case 20 -> {
                check(page==settings,"return from follow");
                HuhuTalkClientSettings.setModernChat(repairStyle);
                deadline -= 35_000_000_000L-(System.nanoTime()-repairStart);
                repairStart = 0;
                record("followDone",true);
            }
        }
        followStep++;
    }

    private int repairStep;
    private boolean repairStyle;
    private long repairStart;

    private void sampleRepair(IPhonePage page) throws Exception {
        String prefix = "repair-" + label() + "-";
        if (repairStep > 0) check(System.nanoTime()-repairStart < 25_000_000_000L,"repair timeout");
        switch (repairStep) {
            case 0 -> {
                if (page != settings || !Boolean.TRUE.equals(fieldValue(settings,"optionsLoaded"))) return;
                if (SESSION_ZH) {
                    String before = mc.getLanguageManager().getSelected();
                    originalLanguage = before;
                    language("zh_cn");
                }
                repairStart = System.nanoTime();
                deadline += 25_000_000_000L;
                repairStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                var group = (GroupChat.Group)fieldValue(settings,"group");
                var ask = (IPhonePage)invoke(new com.huhutalk.phone.pages.AskAiPage(),"forGroup",
                        new Class<?>[]{String.class},group.id().toString());
                PhoneOverlay.pushPage(ask);
            }
            case 1,6 -> {
                check(page.getClass().getSimpleName().equals("AskAiPage"),"ask group context");
                var composer = fieldValue(page,"composer");
                invoke(composer,"value",new Class<?>[]{String.class},repairStep == 1 ? "女仆为什么不回复" : "女仆为什么不主动发言");
                invoke(page,"ask",new Class<?>[0]);
                check(!(boolean)invoke(page,"busy",new Class<?>[0]),"unexpected model request");
            }
            case 2,7 -> {
                check(page.getClass().getSimpleName().equals("GroupRepairPage"),"repair page");
                if (fieldValue(page,"pending") != null) return;
                var data = (com.huhutalk.network.GroupRepairPayloads.Report)fieldValue(page,"report");
                check(data != null,"no repair report: " + fieldValue(page,"notice"));
                var group = (GroupChat.Group)fieldValue(settings,"group");
                check(group.id().equals(fieldValue(page,"id")) && group.name().equals(data.name()),"target mismatch");
                String topic = repairStep == 2 ? "REPLIES" : "OPENING";
                check(topic.equals(fieldValue(page,"topic").toString()), "wrong topic");
                if (data.source() != com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.READY)
                    check(data.token() == null && data.fix() == com.huhutalk.network.GroupRepairPayloads.Fix.NONE,"unsafe approval");
                record("repair"+topic,data.source().name()+" "+data.checks());
                StyleProbe.shot(prefix + (repairStep == 2 ? "replies" : "opening"));
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 3,8 -> {
                StyleProbe.shot(prefix + (repairStep == 3 ? "classic-replies" : "classic-opening"));
                HuhuTalkClientSettings.setModernChat(true);
                scrollForm(page,Integer.MAX_VALUE);
            }
            case 4,9 -> StyleProbe.shot(prefix + (repairStep == 4 ? "reply-actions" : "opening-actions"));
            case 5,10,11 -> PhoneOverlay.popPage();
            case 12 -> {
                check(page == settings, "return after diagnostic");
                HuhuTalkClientSettings.setModernChat(repairStyle);
                long elapsed = System.nanoTime()-repairStart;
                deadline -= 25_000_000_000L - elapsed;
                repairStart = 0;
                record("repairReadOnly",true);
            }
        }
        repairStep++;
    }

    private static final boolean SESSION_ZH = "1".equals(System.getenv("HUHUTALK_SESSION_ZH"));
    private String originalLanguage;
    private int sessionStep;

    // Use the game's own language loader, without saving a language preference.
    private void language(String code) {
        var languages = mc.getLanguageManager();
        if (code.equals(languages.getSelected())) return;
        languages.setSelected(code);
        languages.onResourceManagerReload(mc.getResourceManager());
    }

    private void sampleSession(IPhonePage page) throws Exception {
        String prefix = "session-"+label()+"-";
        if (sessionStep>0) check(System.nanoTime()-guideStarted<35_000_000_000L,"session step "+sessionStep);
        switch (sessionStep) {
            case 0 -> {
                check(page == settings,"session start");
                guideStarted = System.nanoTime();
                deadline += 35_000_000_000L;
                originalDnd = HuhuTalkClientSettings.isDndEnabled();
                guideOriginalStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setDndEnabled(true);
                HuhuTalkClientSettings.setModernChat(true);
                check("新建对话".equals(net.minecraft.client.resources.language.I18n.get("gui.huhutalk.ask_ai.session_new")),"Chinese resources");
                PhoneOverlay.pushPage(new com.huhutalk.phone.pages.SettingsAppPage());
            }
            case 1 -> StyleProbe.shot(prefix+"home");
            case 2 -> HuhuTalkClientSettings.setModernChat(false);
            case 3 -> StyleProbe.shot(prefix+"pixel");
            case 4 -> HuhuTalkClientSettings.setModernChat(true);
            case 5 -> pressFormRow(page,formRows(page,"guideLayout").get(2));
            case 6 -> {
                check(page.getClass().getSimpleName().equals("SettingsPage"),"warning destination");
                StyleProbe.shot(prefix+"settings");
            }
            case 7,8,12,13,17,22 -> PhoneOverlay.popPage();
            case 9,14 -> PhoneOverlay.pushPage(new com.huhutalk.phone.pages.AskAiPage());
            case 10,15 -> {
                invoke(fieldValue(page,"composer"),"value",new Class<?>[]{String.class},sessionStep==10 ?
                        "免打扰怎么设置" : "那帮我关闭它");
                invoke(page,"ask",new Class<?>[0]);
                check(!(boolean)invoke(page,"busy",new Class<?>[0]),"unexpected paid request");
            }
            case 11,16 -> {
                check(page.getClass().getSimpleName().equals("SettingsGuidePage"),"guide "+sessionStep);
                check(HuhuTalkClientSettings.isDndEnabled(),"unauthorized change");
                if (sessionStep==16) check(Integer.valueOf(0).equals(fieldValue(page,"proposal")),"missing draft");
                StyleProbe.shot(prefix+(sessionStep==11?"help":"preview"));
            }
            case 18 -> invoke(page,"toggleSession",new Class<?>[0]);
            case 19 -> StyleProbe.shot(prefix+"memory");
            case 20 -> {
                invoke(page,"resetContext",new Class<?>[]{boolean.class},false);
                check(fieldValue(fieldValue(page,"memory"),"setting")==null,"forgot topic");
                check(HuhuTalkClientSettings.isDndEnabled(),"preview changed DND");
            }
            case 21 -> {
                invoke(page,"resetContext",new Class<?>[]{boolean.class},true);
                check(((List<?>)fieldValue(page,"history")).isEmpty() && (boolean)fieldValue(fieldValue(page,"memory"),"fresh"),"new chat");
            }
            case 23 -> {
                check(page==settings,"return to settings");
                record("sessionChinese",true);
                HuhuTalkClientSettings.setDndEnabled(originalDnd);
                HuhuTalkClientSettings.setModernChat(guideOriginalStyle);
                language(originalLanguage);
                originalLanguage = null;
                deadline -= 35_000_000_000L - (System.nanoTime()-guideStarted);
                guideStarted = 0;
            }
        }
        sessionStep++;
    }

    private boolean sampleSimple(IPhonePage page) throws Exception {
        String prefix = "simple-" + label() + "-";
        if (formStep > 0) check(System.nanoTime() - guideStarted < 35_000_000_000L, "simple step " + formStep);
        if (page instanceof com.huhutalk.phone.pages.GroupBudgetPage && fieldValue(page,"pending") != null) return true;
        switch (formStep) {
            case 0 -> {
                if (page != settings || !Boolean.TRUE.equals(fieldValue(settings,"optionsLoaded"))) return true;
                guideStarted = System.nanoTime();
                deadline += 35_000_000_000L;
                originalLanguage = mc.getLanguageManager().getSelected();
                language("zh_cn");
                originalDnd = HuhuTalkClientSettings.isDndEnabled();
                guideOriginalStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                invoke(settings, "openAdvancedScheduling", new Class<?>[]{GroupChat.Group.class}, fieldValue(settings,"group"));
            }
            case 1 -> {
                StyleProbe.shot(prefix+"modern-before");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 2 -> {
                StyleProbe.shot(prefix+"classic-before");
                pressFormRow(page, formRows(page,"layout").get(1));
            }
            case 3 -> {
                check(fieldValue(page,"snapshot") != null,"advanced snapshot");
                StyleProbe.shot(prefix+"classic-budget-before");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 4 -> {
                StyleProbe.shot(prefix+"modern-budget-before");
                PhoneOverlay.popPage();
            }
            case 5 -> PhoneOverlay.popPage();
            case 6 -> {
                check(page == settings,"simple start");
                invoke(settings, "openLegacyOverview", new Class<?>[]{GroupChat.Group.class}, fieldValue(settings,"group"));
            }
            case 7 -> {
                budgetSnapshot = fieldValue(page,"snapshot");
                check(budgetSnapshot != null,"simple snapshot");
                String[] names = {"SAVE","ACTIVE","CUSTOM","DAILY"};
                int[] indices = {0,2,3,1};
                for (int i=0;i<indices.length;i++) {
                    pressBudget(page,indices[i]);
                    check(names[i].equals(String.valueOf(fieldValue(page,"plan"))),"plan "+names[i]);
                    check(fieldValue(page,"snapshot")==budgetSnapshot && fieldValue(page,"pending")==null
                            && fieldValue(page,"field")==null,"plan must not submit");
                }
                scrollForm(page,0);
            }
            case 8 -> {
                StyleProbe.shot(prefix+"modern-home");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 9 -> {
                StyleProbe.shot(prefix+"classic-home");
                scrollForm(page,integer(formRows(page,"layout").get(4),"y")-5);
            }
            case 10 -> {
                StyleProbe.shot(prefix+"classic-payment");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 11 -> {
                StyleProbe.shot(prefix+"modern-payment");
                scrollForm(page,Integer.MAX_VALUE);
            }
            case 12 -> {
                StyleProbe.shot(prefix+"advanced");
                pressBudget(page,4);
            }
            case 13 -> {
                if (fieldValue(page,"draftScheduling")==null || fieldValue(page,"autonomyDraft")==null
                        || fieldValue(page,"pending")!=null) return true;
                StyleProbe.shot(prefix+"opening");
                if (Boolean.TRUE.equals(invoke(page,"canEditAutonomy",new Class<?>[0]))) {
                    Object saved = fieldValue(page,"savedScheduling");
                    var rows = formRows(page,"schedulingFormLayout");
                    pressFormRow(page,rows.getFirst());
                    check(integer(page,"sceneIndex")==1 && saved.equals(fieldValue(page,"savedScheduling"))
                            && fieldValue(page,"pending")==null && fieldValue(page,"pendingAutonomy")==null,"draft only");
                    record("simpleDraft",true);
                }
            }
            case 14 -> {
                StyleProbe.shot(prefix+"draft");
                PhoneOverlay.popPage();
            }
            case 15 -> {
                check(page instanceof com.huhutalk.phone.pages.GroupBudgetPage,"simple back");
                scrollForm(page,0);
                pressBudget(page,formRows(page,"layout").size()-4);
            }
            case 16 -> {
                check(page.getClass().getSimpleName().equals("GroupSchedulingHomePage"),"advanced link");
                PhoneOverlay.popPage();
            }
            case 17 -> PhoneOverlay.popPage();
            case 18 -> {
                check(page==settings,"simple return");
                HuhuTalkClientSettings.setModernChat(guideOriginalStyle);
                language(originalLanguage);
                originalLanguage = null;
                record("simpleChinese",true);
                deadline -= 35_000_000_000L - (System.nanoTime()-guideStarted);
                guideStarted = 0;
                formStep = -1;
                return true;
            }
        }
        formStep++;
        return true;
    }

    private Object priorQuick;
    private GroupChat.Group originalGroup;
    private void setMemberValue(String name, Object value) throws Exception {
        var field = GroupChatPage.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(settings, value);
    }
    private List<?> firstSettingsRows() throws Exception {
        var sections = (List<?>)invoke(settings, "settingsSections", new Class<?>[0]);
        return (List<?>)invoke(sections.getFirst(), "rows", new Class<?>[0]);
    }
    private void sampleQuick(IPhonePage page) throws Exception {
        String prefix = "quick-" + label() + "-";
        if (formStep > 0) check(System.nanoTime() - guideStarted < 35_000_000_000L, "quick step " + formStep);
        if (page instanceof com.huhutalk.phone.pages.GroupPlanPage && fieldValue(page,"pending") != null) return;
        switch (formStep) {
            case 0 -> {
                if (page != settings || !Boolean.TRUE.equals(fieldValue(settings,"optionsLoaded"))) return;
                guideStarted = System.nanoTime();
                deadline += 35_000_000_000L;
                originalLanguage = mc.getLanguageManager().getSelected();
                language("zh_cn");
                originalDnd = HuhuTalkClientSettings.isDndEnabled();
                guideOriginalStyle = HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                priorQuick = fieldValue(settings,"quickPlan");
                originalGroup = (GroupChat.Group)fieldValue(settings,"group");
                check(priorQuick != null,"quick supported");
                setMemberValue("quickPlan",null);
                scrollForm(settings,0);
            }
            case 1 -> {
                StyleProbe.shot(prefix+"modern-before");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 2 -> {
                StyleProbe.shot(prefix+"classic-before");
                setMemberValue("quickPlan",priorQuick);
            }
            case 3 -> {
                StyleProbe.shot(prefix+"classic-after");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 4 -> {
                StyleProbe.shot(prefix+"modern-after");
                check(firstSettingsRows().size()==1,"single player hides sponsorship");
                var members = new java.util.ArrayList<>(originalGroup.members());
                members.add(new GroupChat.Member(GroupChat.Actor.player(java.util.UUID.randomUUID()),"Player B",null));
                setMemberValue("group",new GroupChat.Group(originalGroup.id(),originalGroup.name(),members));
                check(firstSettingsRows().size()==2,"multi player sponsor");
            }
            case 5 -> {
                StyleProbe.shot(prefix+"multi-layout");
                var mixed = (GroupChat.Group)fieldValue(settings,"group");
                setMemberValue("group",new GroupChat.Group(mixed.id(),mixed.name(),
                        mixed.members().stream().filter(m->m.actor().kind()==GroupChat.Kind.PLAYER).toList()));
                check(firstSettingsRows().stream().noneMatch(row -> {
                    try { return "群赞助".equals(invoke(row,"label",new Class<?>[0])); }
                    catch (Exception ex) { throw new IllegalStateException(ex); }
                }),"no maid hides sponsorship");
                setMemberValue("group",originalGroup);
                record("quickVisibility",true);
                var sections = (List<?>)invoke(settings,"settingsSections",new Class<?>[0]);
                var section = sections.getFirst();
                int y = integer(settings,"sectionsY") + (int)invoke(settings,"sectionTitleHeight",
                        new Class<?>[]{section.getClass()},section) + integer(settings,"settingsRowHeight")/2;
                scrollForm(settings,Math.max(0,y-80));
                check((boolean)invoke(settings,"clickSettings",new Class<?>[]{double.class,double.class,int.class},
                        integer(settings,"settingsWidth")/2.0,(double)(y-integer(settings,"scrollOffset")),0),"open plan");
            }
            case 6 -> {
                check(page instanceof com.huhutalk.phone.pages.GroupPlanPage,"quick page");
                check(fieldValue(page,"snapshot")!=null,"quick read");
                StyleProbe.shot(prefix+"modern-plans");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 7 -> {
                StyleProbe.shot(prefix+"classic-plans");
                HuhuTalkClientSettings.setModernChat(true);
                pressBudget(page,formRows(page,"layout").size()-1);
                formStep = 70;
                return;
            }
            case 70 -> {
                check(page.getClass().getSimpleName().equals("GroupDialoguePaymentPage")
                        && fieldValue(page,"group")==null,"single player opens personal settings");
                record("quickPersonal",true);
                PhoneOverlay.popPage();
            }
            case 71 -> {
                pressBudget(page,1);
                formStep = 8;
                return;
            }
            case 8 -> {
                StyleProbe.shot(prefix+"daily");
                check(fieldValue(page,"pending")==null && "DAILY".equals(String.valueOf(fieldValue(page,"selected"))),"daily preview");
                pressBudget(page,0);
            }
            case 9 -> pressBudget(page,2);
            case 10 -> {
                check(fieldValue(page,"pending")==null && "ACTIVE".equals(String.valueOf(fieldValue(page,"selected"))),"active preview");
                pressBudget(page,0);
            }
            case 11 -> pressBudget(page,3);
            case 12 -> {
                check(page.getClass().getSimpleName().equals("GroupSchedulingHomePage"),"advanced");
                StyleProbe.shot(prefix+"advanced");
                PhoneOverlay.popPage();
            }
            case 13 -> pressBudget(page,0);
            case 14 -> {
                StyleProbe.shot(prefix+"save");
                var rows = formRows(page,"layout");
                int i = 0;
                while (i < rows.size() && !(boolean)fieldValue(rows.get(i),"formButton")) i++;
                check(i < rows.size(),"apply button");
                pressBudget(page,i);
                check(fieldValue(page,"pending")!=null,"submitted");
            }
            case 15 -> {
                check((boolean)fieldValue(page,"saved"),"server accepted plan");
                StyleProbe.shot(prefix+"saved");
                PhoneOverlay.popPage();
            }
            case 16 -> {
                check(page==settings,"back from plan");
                var quick = fieldValue(settings,"quickPlan");
                if (fieldValue(quick,"pending") != null) return;
                var snapshot = fieldValue(quick,"snapshot");
                check(snapshot!=null && integer(snapshot,"cap")==20 &&
                        "SAVE".equals(String.valueOf(invoke(snapshot,"current",new Class<?>[0]))),"read back SAVE");
                scrollForm(settings,0);
                record("quickReadBack",true);
            }
            case 17 -> {
                StyleProbe.shot(prefix+"readback");
                HuhuTalkClientSettings.setModernChat(guideOriginalStyle);
                language(originalLanguage);
                originalLanguage = null;
                deadline -= 35_000_000_000L - (System.nanoTime()-guideStarted);
                guideStarted = 0;
                formStep = -1;
                return;
            }
        }
        formStep++;
    }

    private int inlineY(int designY) throws Exception {
        return integer(settings,"panelTop") + com.huhutalk.api.phone.ui.PhoneText.px(designY)
                - integer(settings,"scrollOffset");
    }

    private void inlineClick(double frac,int designY) throws Exception {
        int inset = integer(settings,"settingsInset"), w = integer(settings,"settingsWidth");
        int y = inlineY(designY);
        if (y < 0 || y >= integer(settings,"contentViewHeight")) {
            scrollForm(settings,Math.max(0,integer(settings,"panelTop")-6));
            y = inlineY(designY);
        }
        check((boolean)invoke(settings,"clickSettings",new Class<?>[]{double.class,double.class,int.class},
                inset+w*frac,(double)y,0),"inline click "+designY);
    }

    // Render-only role previews in an isolated client. Never send a write from a simulated role.
    private static void previewField(Object object,String name,Object value) throws Exception {
        var field=object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object,value);
        PhoneOverlay.requestRedraw();
    }

    private static void openPayment(java.util.UUID id) throws Exception {
        var method=Class.forName("com.huhutalk.phone.pages.GroupDialoguePaymentPage").getDeclaredMethod("open",java.util.UUID.class);
        method.setAccessible(true);
        method.invoke(null,id);
    }

    private Quote originalQuote;
    private void sampleInline(IPhonePage page) throws Exception {
        if (formStep > 0) check(System.nanoTime()-guideStarted < 35_000_000_000L,"panel step "+formStep);
        if (formStep>=63 && formStep<=65) {
            if (formStep!=64) {
                if (fieldValue(page,"pendingAction")!=null || (long)fieldValue(page,"readRetryAt")!=0) return;
                StyleProbe.shot("pay-"+label()+(formStep==63?"-group":"-personal"));
                PhoneOverlay.popPage();
                formStep=formStep==63?64:18;
            } else {
                openPayment(null);
                formStep=65;
            }
            return;
        }
        if (formStep==60 || formStep==61 || formStep==62) {
            StyleProbe.shot("rates-"+label()+(formStep==60?"-admin-modern":formStep==61?"-admin-classic":"-admin-review"));
            if (formStep==60) HuhuTalkClientSettings.setModernChat(false);
            if (formStep==61) {
                HuhuTalkClientSettings.setModernChat(true);
                previewField(page,"worldPreview",Enum.valueOf((Class)fieldValue(page,"plan").getClass(),model()?"DAILY":"ACTIVE"));
            }
            if (formStep==62) {
                check(fieldValue(page,"pending")==null,"admin preview did not send");
                previewField(page,"worldPreview",null);
                previewField(page,"snapshot",budgetSnapshot);
                PhoneOverlay.popPage();
                openPayment(((GroupChat.Group)fieldValue(settings,"group")).id());
                formStep=63;
            } else formStep++;
            return;
        }
        if (formStep >= 14 && formStep <= 18) {
            if (formStep == 14) {
                pressFormRow(page, formRows(page,"layout").get(1));
            } else if (formStep == 18) {
                PhoneOverlay.popPage();
                HuhuTalkClientSettings.setModernChat(guideOriginalStyle);
                language(originalLanguage);
                originalLanguage=null;
                deadline-=35_000_000_000L-(System.nanoTime()-guideStarted);
                guideStarted=0;
                formStep=-1;
                return;
            } else {
                if (fieldValue(page,"pending") != null) return;
                var limits=(com.huhutalk.network.GroupBudgetPayloads.Snapshot)fieldValue(page,"snapshot");
                check(limits!=null && !limits.admin(),"non-admin world budget");
                var rows=formRows(page,"layout");
                check(integer(page,"header")==0,"no world controls for guest");
                // Locate the world card by title. Modern mode puts the editable personal card first.
                var boxes = (java.util.List<?>)fieldValue(invoke(page,"layout",new Class<?>[0]),"boxes");
                boolean foundWorld = false;
                for (var box : boxes) {
                    var section = fieldValue(box,"group");
                    if (!net.minecraft.network.chat.Component.translatable("gui.huhutalk.budget_hub.world")
                            .getString().equals(fieldValue(section,"title"))) continue;
                    var worldRows = (java.util.List<?>)fieldValue(section,"rows");
                    check(worldRows.size()>=5,"world detail");
                    for (var row : worldRows)
                        check(invoke(row,"action",new Class<?>[0])==null,"read only world");
                    foundWorld = true;
                }
                check(foundWorld,"world section");
                check(limits.events()==(model()?16:4) && limits.calls()==(model()?160:32),"world pair readback");
                if (formStep==15) {
                    record("worldEvents",limits.events());
                    record("worldCalls",limits.calls());
                    StyleProbe.shot("rates-"+label()+"-modern");
                    HuhuTalkClientSettings.setModernChat(false);
                } else if (formStep==16) {
                    StyleProbe.shot("rates-"+label()+"-classic");
                    HuhuTalkClientSettings.setModernChat(true);
                    scrollForm(page,Integer.MAX_VALUE);
                } else {
                    StyleProbe.shot("rates-"+label()+"-payer");
                    record("worldReadOnly",true);
                    budgetSnapshot=limits;
                    previewField(page,"snapshot",new com.huhutalk.network.GroupBudgetPayloads.Snapshot(
                            java.util.UUID.randomUUID(),true,limits.events(),limits.eventUsed(),limits.remaining(),
                            limits.calls(),limits.callUsed(),limits.paused(),limits.model()));
                    scrollForm(page,0);
                    formStep=60;
                    return;
                }
            }
            formStep++;
            return;
        }
        if (page != settings || !Boolean.TRUE.equals(fieldValue(settings,"optionsLoaded"))) return;
        Object panel = fieldValue(settings,"panel");
        check(panel!=null,"panel channel");
        if (fieldValue(panel,"pending")!=null || (long)fieldValue(panel,"retry")!=0) return;
        String prefix = "inline-"+label()+"-";
        var active = (com.huhutalk.network.GroupPlanPayloads.Values)fieldValue(panel,"active");
        var snap = (com.huhutalk.network.GroupPlanPayloads.Snapshot)fieldValue(panel,"snapshot");
        if (formStep==95) {
            check(snap!=null && snap.owner() && snap.payer() && active.opening() && active.units()==100
                    && snap.source()==com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.MISSING_CREDENTIAL
                    && new Quote(16,160,false,Access.LOCAL).equals(fieldValue(panel,"world")),"local linked save");
            record("raisedTogether",true);
            inlineClick(.125,32);
            formStep=96;
            return;
        }
        check((boolean)fieldValue(panel,"paced"),"smart panel required");
        check(snap!=null && snap.owner() && snap.payer() && (formStep<4 ? (!active.opening() || model() && snap.current().name().equals("SAVE")) : active.opening())
                && snap.source()==com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.MISSING_CREDENTIAL,
                "isolated unconfigured model required at "+formStep);
        switch (formStep) {
            case 0 -> {
                guideStarted=System.nanoTime();
                deadline+=35_000_000_000L;
                originalLanguage=mc.getLanguageManager().getSelected();
                language("zh_cn");
                originalDnd=HuhuTalkClientSettings.isDndEnabled();
                guideOriginalStyle=HuhuTalkClientSettings.isModernChat();
                HuhuTalkClientSettings.setModernChat(true);
                scrollForm(settings,0);
                originalGroup=(GroupChat.Group)fieldValue(settings,"group");
            }
            case 1 -> {
                StyleProbe.shot(prefix+"modern");
                check(firstSettingsRows().isEmpty(),"single player no sponsor");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 2 -> {
                StyleProbe.shot(prefix+"classic");
                HuhuTalkClientSettings.setModernChat(true);
                var members = new java.util.ArrayList<>(originalGroup.members());
                members.add(new GroupChat.Member(GroupChat.Actor.player(java.util.UUID.randomUUID()),"Player B",null));
                setMemberValue("group",new GroupChat.Group(originalGroup.id(),originalGroup.name(),members));
                check(firstSettingsRows().size()==1,"sponsor before segments");
            }
            case 3 -> {
                StyleProbe.shot(prefix+"multi");
                setMemberValue("group",originalGroup);
                if (active.opening()) break;
                inlineClick(.125,32);
                check((boolean)fieldValue(panel,"confirming") && fieldValue(panel,"pending")==null,"SAVE needs explicit opt-in");
                boolean raise=(boolean)invoke(panel,"offerSync",new Class<?>[0]);
                check(raise || model(),"new event limit preview");
                scrollForm(settings,Math.max(0,integer(settings,"panelTop")-8));
                inlineClick(.75,raise?169:137);
            }
            case 4 -> {
                check(active.seconds()==300 && active.units()==20 && snap.current().name().equals("SAVE"),"save readback");
                record("inlineSave",true);
                StyleProbe.shot(prefix+"save");
                inlineClick(.375,32);
                check((boolean)fieldValue(panel,"confirming") && fieldValue(panel,"pending")==null,"daily needs consent");
                scrollForm(settings,Math.max(0,integer(settings,"panelTop")-8));
            }
            case 5 -> {
                StyleProbe.shot(prefix+"confirm");
                inlineClick(.25,169);
                check(fieldValue(panel,"draft")==null && fieldValue(panel,"pending")==null,"cancel untouched");
                inlineClick(.625,32);
                check((boolean)fieldValue(panel,"confirming"),"active needs consent");
                check((boolean)invoke(panel,"offerSync",new Class<?>[0]),"active includes world change");
                inlineClick(.25,169);
                check(fieldValue(panel,"draft")==null && fieldValue(panel,"pending")==null,"cancel linked preview");
                record("inlineConsent",true);
                inlineClick(.5,86);
                scrollForm(settings,Math.max(0,integer(settings,"panelTop")-8));
            }
            case 6 -> {
                StyleProbe.shot(prefix+"details");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 7 -> {
                StyleProbe.shot(prefix+"classic-details");
                HuhuTalkClientSettings.setModernChat(true);
                int inset=integer(settings,"settingsInset"),w=integer(settings,"settingsWidth");
                double y=inlineY(149);
                check((boolean)invoke(settings,"onDragReorderStart",new Class<?>[]{double.class,double.class},
                        inset+w*.32,y),"start delay drag");
                invoke(settings,"onDragReorderEnd",new Class<?>[]{double.class,double.class},inset+w*.25,y);
                // Pick a quarter of the usable track. Both phone widths have fixed end insets.
                int endInset = com.huhutalk.api.phone.ui.PhoneText.px(10);
                int track = w-2*endInset;
                inlineClick((endInset + Math.round(track*.25))/(double)w,182);
                var draft=(com.huhutalk.network.GroupPlanPayloads.Values)fieldValue(panel,"draft");
                check(draft!=null && draft.seconds()>0 && draft.units()>20,"numeric draft");
            }
            case 8 -> {
                StyleProbe.shot(prefix+"draft");
                var before = fieldValue(panel,"draft");
                inlineClick(.5,86);
                check(!(boolean)fieldValue(panel,"expanded") && before.equals(fieldValue(panel,"draft")),"fold retains draft");
                formStep=80;
                return;
            }
            case 80 -> {
                StyleProbe.shot(prefix+"folded-draft");
                var before = fieldValue(panel,"draft");
                inlineClick(.5,86);
                check((boolean)fieldValue(panel,"expanded") && before.equals(fieldValue(panel,"draft")),"expand retains draft");
                record("inlineFold",true);
                inlineClick(.75,201);
                check((boolean)fieldValue(panel,"confirming"),"custom increase confirmation");
                formStep=9;
                return;
            }
            case 9 -> {
                StyleProbe.shot(prefix+"custom-confirm");
                inlineClick(.75,137);
            }
            case 10 -> {
                check(snap.current().name().equals("CUSTOM") && active.units()>20
                        && active.equals(fieldValue(panel,"remembered")),"custom persisted");
                record("inlineCustom",active.units());
                priorQuick=active;
                inlineClick(.125,32);
                check((boolean)fieldValue(panel,"confirming"),"custom to paced needs consent");
                inlineClick(.75,137);
            }
            case 11 -> {
                check(active.units()==20,"direct switch");
                inlineClick(.875,32);
                check(priorQuick.equals(fieldValue(panel,"draft")) && fieldValue(panel,"pending")==null,
                        "restore preview only");
                record("inlineRestore",true);
            }
            case 12 -> {
                StyleProbe.shot(prefix+"restore");
                inlineClick(.25,201);
                inlineClick(.5,86);
                scrollForm(settings,0);
            }
            case 13 -> {
                check(active.units()==20 && !(boolean)fieldValue(panel,"expanded"),"active plan after cancel");
                StyleProbe.shot(prefix+"after");
                originalQuote=(Quote)fieldValue(panel,"world");
                check(new Quote(4,32,false,Access.LOCAL).equals(originalQuote),"private local world");
                inlineClick(.625,32);
                check((boolean)fieldValue(panel,"confirming") && fieldValue(panel,"pending")==null,"linked review");
                scrollForm(settings,Math.max(0,integer(settings,"panelTop")-8));
                formStep=90;
                return;
            }
            case 90 -> {
                StyleProbe.shot(prefix+"local");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 91 -> {
                StyleProbe.shot(prefix+"local-classic");
                HuhuTalkClientSettings.setModernChat(true);
                previewField(panel,"world",new Quote(4,32,false,Access.ADMIN));
            }
            case 92 -> {
                StyleProbe.shot(prefix+"server-preview");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 93 -> {
                StyleProbe.shot(prefix+"server-classic");
                HuhuTalkClientSettings.setModernChat(true);
                previewField(panel,"world",originalQuote);
            }
            case 94 -> {
                check(fieldValue(panel,"pending")==null,"no preview write");
                inlineClick(model()?.75:.25,169);
                if (!model()) {
                    check(fieldValue(panel,"draft")==null && fieldValue(panel,"pending")==null,"cancel local sync");
                    formStep=96;
                    return;
                }
            }
            case 96 -> {
                check(active.units()==20 && active.opening() && active.seconds()==300,"downgrade group only");
                scrollForm(settings,0);
                formStep=13;
                invoke(settings, "openAdvancedScheduling", new Class<?>[]{GroupChat.Group.class}, fieldValue(settings,"group"));
            }
        }
        formStep++;
    }

    private boolean sampleForms() throws Exception {
        if (formStep < 0) return false;
        if (!uiSettled() || System.nanoTime() - formAt < 420_000_000L) return true;
        String prefix = "forms-" + label() + "-";
        IPhonePage page = PhoneOverlay.getCurrentPage();
        if ("1".equals(System.getenv("HUHUTALK_INLINE_ZH"))) {
            sampleInline(page);
            formAt=System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if ("1".equals(System.getenv("HUHUTALK_QUICK_ZH"))) {
            sampleQuick(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if ("1".equals(System.getenv("HUHUTALK_SIMPLE_ZH"))) {
            boolean sampling = sampleSimple(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return sampling;
        }
        if ("1".equals(System.getenv("HUHUTALK_SETTINGS_GUIDE")) && guideStep <= 20) {
            sampleGuide(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if ("1".equals(System.getenv("HUHUTALK_REPAIR")) && repairStep <= 12) {
            sampleRepair(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if ("1".equals(System.getenv("HUHUTALK_FOLLOW")) && followStep <= 20) {
            sampleFollow(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if (SESSION_ZH && sessionStep <= 23) {
            sampleSession(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if ("1".equals(System.getenv("HUHUTALK_TRACE")) && traceStep <= 12) {
            sampleTrace(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if ("1".equals(System.getenv("HUHUTALK_MATCH")) && matchStep <= 17) {
            sampleMatch(page);
            formAt = System.nanoTime();
            PhoneOverlay.requestRedraw();
            return true;
        }
        if (formStep == 0) {
            if (page != settings || !Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return true;
            deadline += 45_000_000_000L;
            previousModern = HuhuTalkClientSettings.isModernChat();
            HuhuTalkClientSettings.setModernChat(false);
            invoke(settings, "openAdvancedScheduling", new Class<?>[]{GroupChat.Group.class}, fieldValue(settings, "group"));
        } else if (formStep == 1) {
            directory = page;
            budgetStep = diagnosticStep = 0;
            budgetStarted = 0;
            check(page.getClass().getSimpleName().equals("GroupSchedulingHomePage"), "directory");
            StyleProbe.shot(prefix + "classic-home");
            HuhuTalkClientSettings.setModernChat(true);
        } else if (formStep == 2) {
            if ("1".equals(System.getenv("HUHUTALK_DIAGNOSIS"))) {
                if (sampleDiagnosis(page, prefix)) return true;
            } else StyleProbe.shot(prefix + "home");
        } else if (formStep == 3 + FORM_NAMES.length * 5) {
            check(page == directory, "directory back");
            PhoneOverlay.popPage();
            HuhuTalkClientSettings.setModernChat(previousModern);
            formStep = -1;
            return true;
        } else {
            int index = (formStep - 3) / 5;
            String key = FORM_NAMES[index];
            switch ((formStep - 3) % 5) {
                case 0 -> {
                    check(page == directory, "back to directory");
                    int slot = index == 3 ? 6 : index;
                    slot += formRows(page, "layout").size() - 9;
                    scrollForm(page, 0);
                    var row = formRows(page, "layout").get(slot);
                    scrollForm(page, Math.max(0, integer(row, "y") - 16));
                    pressFormRow(page, formRows(page, "layout").get(slot));
                }
                case 1 -> {
                    check(page != directory, "form not opened " + key);
                    if (index == 3) {
                        if (!Boolean.TRUE.equals(fieldValue(page, "loaded"))) return true;
                    } else check(key.equalsIgnoreCase(fieldValue(page, "schedulingForm").toString()), "wrong page");
                    scrollForm(page, 0);
                    HuhuTalkClientSettings.setModernChat(false);
                }
                case 2 -> {
                    StyleProbe.shot(prefix + "classic-" + key);
                    HuhuTalkClientSettings.setModernChat(true);
                }
                case 3 -> {
                    StyleProbe.shot(prefix + key);
                    record("layout/" + key, integer(page, "contentHeight"));
                    if (index == 1 && "1".equals(System.getenv("HUHUTALK_SCHEDULE_CANCEL"))) {
                        verifyOpeningCancel(page);
                    }
                    if (index == 3 && fieldValue(page, "saved") != null) {
                        boolean initial = (boolean) fieldValue(page, "enabled");
                        for (var row : formRows(page, "settingsLayout")) {
                            if (invoke(row, "widget", new Class<?>[0]) == null) continue;
                            scrollForm(page, Math.max(0, integer(row, "y") - 8));
                            var rows = formRows(page, "settingsLayout");
                            for (var target : rows) {
                                if (invoke(target, "widget", new Class<?>[0]) == null) continue;
                                pressFormRow(page, target);
                                break;
                            }
                            break;
                        }
                        check(initial != (boolean) fieldValue(page, "enabled"), "outing toggle");
                        scrollForm(page, Integer.MAX_VALUE);
                        var rows = formRows(page, "settingsLayout");
                        pressFormRow(page, rows.getLast());
                        check(initial == (boolean) fieldValue(page, "enabled"), "outing reset");
                        record("outingReset", true);
                    }
                    scrollForm(page, Integer.MAX_VALUE);
                }
                case 4 -> {
                    if (sceneStep == 0) StyleProbe.shot(prefix + key + "-bottom");
                    if (index == 1 && "1".equals(System.getenv("HUHUTALK_PRESETS"))) {
                        if (sampleScene(page)) return true;
                    } else PhoneOverlay.popPage();
                }
            }
        }
        formStep++;
        formAt = System.nanoTime();
        PhoneOverlay.requestRedraw();
        return true;
    }

    private boolean sampleSettings() throws Exception {
        if (!SETTINGS_PROBE || settingsStep >= 9) return false;
        if (settingsStep > 0 && System.nanoTime() - settingsAt < 350_000_000L) return true;
        String prefix = "settings-" + label() + "-";
        switch (settingsStep++) {
            case 0 -> {
                savedStyle = HuhuTalkClientSettings.isModernChat();
                deadline += 9_000_000_000L;
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 1 -> {
                StyleProbe.shot(prefix + "classic");
                invoke(settings, "showAllMembers", new Class<?>[0]);
            }
            case 2 -> {
                StyleProbe.shot(prefix + "classic-list");
                HuhuTalkClientSettings.setModernChat(true);
            }
            case 3 -> {
                StyleProbe.shot(prefix + "list");
                var back = fieldValue(settings, "memberListBack");
                invoke(settings, "showSettings", new Class<?>[]{back.getClass()}, back);
            }
            case 4 -> {
                StyleProbe.shot(prefix + "overview");
                invoke(settings, "setScrollOffset", new Class<?>[]{int.class}, Integer.MAX_VALUE);
            }
            case 5 -> {
                StyleProbe.shot(prefix + "manage");
                HuhuTalkClientSettings.setModernChat(false);
            }
            case 6 -> {
                StyleProbe.shot(prefix + "classic-manage");
                HuhuTalkClientSettings.setModernChat(true);
                invoke(settings, "setScrollOffset", new Class<?>[]{int.class}, 0);
            }
            default -> { }
        }
        settingsAt = System.nanoTime();
        PhoneOverlay.requestRedraw();
        return true;
    }

    private boolean captured() {
        long window = mc.getWindow().getWindow();
        return mc.isWindowActive() && mc.screen == null && mc.mouseHandler.isMouseGrabbed()
                && GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE
                && GLFW.glfwGetInputMode(window, GLFW.GLFW_CURSOR) == GLFW.GLFW_CURSOR_DISABLED;
    }

    private void startHold(String name) throws Exception {
        moveToMember();
        recordClick(id(), label() + "/" + name, x, y + top);
        start = System.nanoTime();
        pressed = true;
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
        check(fieldValue(settings, "heldMember") != null, "member input did not capture target");
        if (HOLD_PROBE) recordHoldState(name + "/pressed");
    }

    private void recordHoldState(String key) throws Exception {
        Map<String, Object> state = new java.util.LinkedHashMap<>();
        state.put("captured", captured());
        state.put("focused", GLFW.glfwGetWindowAttrib(mc.getWindow().getWindow(),GLFW.GLFW_FOCUSED));
        state.put("mode", GLFW.glfwGetInputMode(mc.getWindow().getWindow(),GLFW.GLFW_CURSOR));
        state.put("active", mc.isWindowActive());
        state.put("grabbed", mc.mouseHandler.isMouseGrabbed());
        state.put("screen", mc.screen == null ? "none" : mc.screen.getClass().getSimpleName());
        state.put("current", current(settings));
        state.put("held", fieldValue(settings, "heldMember") != null);
        for (String name : List.of("cursorPressing", "primaryHoldCancelled", "dragTotalX", "dragTotalY", "pressStartAt")) {
            var field = PhoneOverlay.class.getDeclaredField(name);
            field.setAccessible(true);
            state.put(name, field.get(null));
        }
        state.put("wallMs", System.currentTimeMillis() - (long) state.get("pressStartAt"));
        state.put("elapsedMs", elapsed(start));
        record(key, state);
    }

    private boolean releaseLong(String key) throws Exception {
        long elapsed = elapsed(start);
        if (elapsed < PhoneOverlay.LONG_PRESS_MS + 10) return false;
        if (HOLD_PROBE) recordHoldState(key + "/beforeRelease");
        release();
        check(open() && current(settings), "real long press did not open menu");
        var selected = GroupChat.Member.class.cast(fieldValue(settings, "memberMenu"));
        check(actor.equals(selected.actor()), "menu opened for wrong member");
        record(key, elapsed);
        return true;
    }

    private void release() {
        if (!pressed) return;
        pressed = false;
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
    }

    private void moveToMember() throws Exception {
        double localY = y + top + PhoneOverlay.getStatusBarHeight();
        double cursorX = staticNumber("cursorNX") * PhoneOverlay.getPhoneWidth();
        int totalHeight = staticInt(PhoneOverlay.class, "phoneTotalHeight");
        double cursorY = staticNumber("cursorNY") * totalHeight;
        double scale = Math.max(1.0, mc.getWindow().getGuiScale())
                / HuhuTalkClientSettings.getPhoneCursorSensitivity();
        PhoneOverlay.onMouseDelta((x - cursorX) * scale, (localY - cursorY) * scale);
        check(near(x, staticNumber("cursorNX") * PhoneOverlay.getPhoneWidth())
                && near(localY, staticNumber("cursorNY") * totalHeight), "overlay cursor missed member");
    }

    private static double staticNumber(String name) throws Exception {
        var field = PhoneOverlay.class.getDeclaredField(name);
        field.setAccessible(true);
        return Number.class.cast(field.get(null)).doubleValue();
    }

    private boolean current(IPhonePage page) { return PhoneOverlay.getCurrentPage() == page; }
    private double progress() throws Exception { return number(motion, "drawn"); }
    private boolean open() throws Exception { return Boolean.TRUE.equals(fieldValue(motion, "open")); }
    private boolean active() throws Exception { return open() || fieldValue(motion, "tween") != null; }
    private static boolean near(double a, double b) { return Math.abs(a - b) < .02; }
    private static long elapsed(long since) { return (System.nanoTime() - since) / 1_000_000; }

    private static double number(Object target, String field) throws Exception {
        return Number.class.cast(fieldValue(target, field)).doubleValue();
    }

    private static int integer(Object target, String name) throws Exception {
        return integer(target, name, new Class<?>[0]);
    }

    private static int integer(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        return Number.class.cast(invoke(target, name, types, args)).intValue();
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && java.util.Arrays.equals(method.getParameterTypes(), types)) {
                    method.setAccessible(true);
                    return method.invoke(target, args);
                }
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private void record(String key, Object value) {
        put(id(), label() + "/" + key, value);
        if (model()) put(MODEL, id() + "/" + key, value);
    }

    private void shot(String phase) {
        String file = id() + "-" + label() + "-" + phase;
        check(captureAnimationShot(file, id(), model() ? MODEL : null, null),
                "screenshot readback or enqueue failed: " + file);
    }

    private void advance() {
        closePages();
        settings = null;
        controlStep = 0;
        scrolled = false;
        edgeClamped = false;
        stage = null;
        run++;
    }

    private void closePages() {
        if (cameraVisual != null) cameraVisual.close();
        cameraVisual = null;
        cameraVisualStep = 0;
        if (groupPickerVisual != null) groupPickerVisual.close();
        groupPickerVisual = null;
        groupPickerStep = 0;
        if (restVisual != null) restVisual.close();
        restVisual = null;
        restStep = 0;
        if (quoteHdPage != null && current(quoteHdPage)) PhoneOverlay.popPage();
        quoteHdPage = null;
        quoteHdVisual.restore(mc);
        quoteHdStart = 0;
        quoteHdStep = 0;
        if (formStep > 0) {
            HuhuTalkClientSettings.setModernChat(previousModern);
            if (!current(settings) && !current(directory)) PhoneOverlay.popPage();
            if (directory != null && current(directory)) PhoneOverlay.popPage();
        }
        directory = null;
        if (guideStarted != 0) {
            HuhuTalkClientSettings.setDndEnabled(originalDnd);
            HuhuTalkClientSettings.setModernChat(guideOriginalStyle);
            guideStarted = 0;
        }
        if (repairStart != 0) HuhuTalkClientSettings.setModernChat(repairStyle);
        repairStart = 0;
        if (originalLanguage != null) language(originalLanguage);
        originalLanguage = null;
        sessionStep = 0;
        followStep = 0;
        followBefore = null;
        repairStep = 0;
        matchStep = 0;
        traceStep = 0;
        traceSend = null;
        guideStep = 0;
        formStep = 0;
        if (settingsStep > 0) {
            HuhuTalkClientSettings.setModernChat(savedStyle);
            settingsStep = 0;
        }
        if (controlsPage != null) {
            HuhuTalkClientSettings.setModernChat(originalStyle);
            controlsPage = null;
        }
        if (list != null && !current(list) && !current(settings)) PhoneOverlay.popPage();
        if (settings != null && current(settings)) PhoneOverlay.popPage();
        release();
        if (list != null && current(list)) PhoneOverlay.popPage();
        list = null;
    }

    void finish() {
        if (restored) return;
        restored = true;
        if (!done()) failures.add("interrupted at " + label() + "/" + id() + "/" + stage);
        put(PLUS, "failures", failures);
        put(MEMBER, "failures", failures);
        put(MODEL, "failures", failures);
        mark(PLUS, plus[0] && plus[1], "plus hit, animation on/off and navigation in both forms");
        mark(MEMBER, member[0] && member[1], "member hold, modal input and profile in both forms");
        mark(MODEL, plus[1] && member[1], "model render and input for both menus");
        try {
            HuhuTalkClientSettings.setUiAnimation(false);
            closePages();
            if (mc.player != null) {
                mc.player.getInventory().setItem(slot, stack.copy());
                mc.player.setXRot(pitch);
            }
            if (PhoneOverlay.getRenderMode() != originalMode) {
                if (PhoneOverlay.isModelScreen() || PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                if (originalMode == PhoneOverlay.RenderMode.FLOATING) PhoneOverlay.toggle();
                if (originalMode == PhoneOverlay.RenderMode.MODEL && mc.player != null) {
                    PhoneOverlay.armHolderAutoOpen();
                    PhoneOverlay.onHolderTick();
                }
            }
        } finally {
            HuhuTalkClientSettings.setUiAnimation(animation);
        }
    }
}
