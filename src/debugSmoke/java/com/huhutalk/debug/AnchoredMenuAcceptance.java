package com.huhutalk.debug;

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
        GROUP, TARGET, HOLD, MEMBER_ENTER, MEMBER_OPEN, MEMBER_EXIT, MEMBER_CLEAR,
        REPEAT_HOLD, CONFIRM, CANCEL, PROFILE
    }

    private record Rect(double left, double top, double scale, int width, int height) {}

    private final Minecraft mc;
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
                actor = GroupChat.Actor.maid(java.util.UUID.fromString(maid));
                check(group.member(actor) != null, "fixture maid missing from inbox group");
                var view = Class.forName(GroupChatPage.class.getName() + "$View");
                Object members = List.of(view.getEnumConstants()).stream()
                        .filter(value -> "MEMBERS".equals(value.toString())).findFirst().orElseThrow();
                var constructor = GroupChatPage.class.getDeclaredConstructor(view, group.getClass());
                constructor.setAccessible(true);
                settings = constructor.newInstance(members, group);
                PhoneOverlay.pushPage(settings);
                record("inboxGroup", Map.of("id", group.id().toString(), "seed", groupSeed.source()));
                stage = Stage.TARGET;
            }
            case TARGET -> {
                if (!uiSettled() || !current(settings)) return;
                if (!Boolean.TRUE.equals(fieldValue(settings, "optionsLoaded"))) return;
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

    private void startHold(String name) throws Exception {
        moveToMember();
        recordClick(id(), label() + "/" + name, x, y + top);
        start = System.nanoTime();
        pressed = true;
        PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
        check(fieldValue(settings, "heldMember") != null, "member input did not capture target");
    }

    private boolean releaseLong(String key) throws Exception {
        long elapsed = elapsed(start);
        if (elapsed < PhoneOverlay.LONG_PRESS_MS + 10) return false;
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
        scrolled = false;
        edgeClamped = false;
        stage = null;
        run++;
    }

    private void closePages() {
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
