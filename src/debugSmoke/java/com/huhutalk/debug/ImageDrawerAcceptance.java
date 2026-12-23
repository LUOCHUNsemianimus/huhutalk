package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

final class ImageDrawerAcceptance {
    static final String FLOATING = "image-drawer-floating";
    static final String HELD = "image-drawer-held";
    static final String ENTRYPOINTS = "image-drawer-entrypoints";
    private static final String GROUP_NAME = "Image Drawer Fixture";

    record GroupSeed(UUID id, String source) {}

    private enum Stage { MODE, TALK, PAGE, ENTER, REVERSE, OPEN, EXIT, CLEAR, INSTANT, VIEW, END }

    private final Minecraft mc;
    private final String contact;
    private final String name;
    private final PhoneOverlay.RenderMode mode;
    private final boolean animation;
    private final int slot;
    private final ItemStack stack;
    private final float pitch;
    private final CompletableFuture<GroupSeed> groupPreparation;
    private GroupSeed groupSeed;
    private Object loadedAvatar;
    private boolean hasAvatar() throws ReflectiveOperationException {
        return loadedAvatar != null && member(loadedAvatar,"png",true)!=null;
    }
    private int run;
    private Stage stage;
    private long deadline;
    private IPhonePage page;
    private Object drawer;
    private int h, row, contentTop;
    private double x, y;
    private float previous;
    private boolean exitMiddle;
    private boolean allPassed = true;
    private Map<String, Object> entrypointResult = new LinkedHashMap<>();

    ImageDrawerAcceptance(Minecraft mc, String contact, String name,
                          CompletableFuture<GroupSeed> groupPreparation) {
        this.mc = mc;
        this.contact = contact;
        this.name = name;
        this.groupPreparation = groupPreparation;
        mode = PhoneOverlay.getRenderMode();
        animation = HuhuTalkClientSettings.isUiAnimationEnabled();
        slot = mc.player.getInventory().selected;
        stack = mc.player.getInventory().getItem(slot).copy();
        pitch = mc.player.getXRot();
    }

    static CompletableFuture<GroupSeed> prepareGroup(MinecraftServer server, UUID playerId, String maidId) {
        if (server == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("isolated server unavailable"));
        }
        return server.submit(() -> {
            var player = server.getPlayerList().getPlayer(playerId);
            require(player != null, "fixture player unavailable");
            var maid = Actor.maid(UUID.fromString(maidId));
            try {
                var handle = GroupChatService.class.getDeclaredMethod("handleRequest", ServerPlayer.class, Request.class);
                handle.setAccessible(true);
                UUID cursor = null;
                while (true) {
                    var listed = Response.class.cast(handle.invoke(null, player,
                            new Request(UUID.randomUUID(), Action.LIST, cursor, 0, "", List.of())));
                    require(listed.status() == Status.OK, "group list returned " + listed.status());
                    for (var group : listed.groups()) {
                        if (GROUP_NAME.equals(group.name()) && group.member(maid) != null) {
                            return new GroupSeed(group.id(), "reused");
                        }
                    }
                    if (!listed.more()) break;
                    UUID next = listed.groups().getLast().id();
                    require(!next.equals(cursor), "group list cursor did not advance");
                    cursor = next;
                }
                var created = Response.class.cast(handle.invoke(null, player,
                        new Request(UUID.randomUUID(), Action.CREATE, null, 0, GROUP_NAME, List.of(maid))));
                require(created.status() == Status.OK && created.groups().size() == 1,
                        "group creation returned " + created.status());
                return new GroupSeed(created.groups().getFirst().id(), "created");
            } catch (ReflectiveOperationException failure) {
                throw new CompletionException(failure);
            }
        });
    }

    boolean done() { return run == 4; }
    private boolean self() { return run < 2; }
    private boolean group() { return run == 3; }
    private String id() { return run == 0 ? FLOATING : run == 1 ? HELD : ENTRYPOINTS; }
    private String label() { return List.of("floating-self", "held-self", "contact", "group").get(run); }

    void frame() {
        if (done()) return;
        try {
            if (stage == null) prepare();
            require(System.nanoTime() < deadline, "timeout at " + stage);
            step();
        } catch (Exception failure) {
            if (group()) record("failure", failure.toString());
            complete(false, stage + " / " + failure);
        }
    }

    private void prepare() {
        deadline = System.nanoTime() + 8_000_000_000L;
        if (group()) {
            record("seed", "pending");
            record("inbox-match", "waiting for seed");
            record("options", "not reached");
            record("avatar-load", "not reached");
        }
        HuhuTalkClientSettings.setUiAnimation(false);
        if (run == 1) {
            if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
            mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            mc.player.setXRot(65);
            PhoneOverlay.armHolderAutoOpen();
        } else if (!PhoneOverlay.isFloatingScreen()) {
            PhoneOverlay.toggle();
        }
        HuhuTalkClientSettings.setUiAnimation(true);
        exitMiddle = false;
        stage = Stage.MODE;
    }

    private boolean correctMode() {
        return run == 1 ? PhoneOverlay.hasModelScreen() : PhoneOverlay.isFloatingScreen();
    }

    private void step() throws ReflectiveOperationException {
        switch (stage) {
            case MODE -> {
                if (group()) {
                    if (!groupPreparation.isDone()) return;
                    try {
                        groupSeed = groupPreparation.join();
                    } catch (CompletionException failure) {
                        record("seed", "failed: " + failure.getCause());
                        throw failure;
                    }
                    record("seed", Map.of("source", groupSeed.source(), "id", groupSeed.id().toString()));
                }
                if (!uiSettled() || !correctMode() || !PhoneOverlay.isOperatingPhone()) return;
                var display = display(mc);
                display.put("actualGuiScale", mc.getWindow().getGuiScale());
                display.put("cameraPitch", mc.gameRenderer.getMainCamera().getXRot());
                display.put("renderMode", PhoneOverlay.getRenderMode().name());
                record("display", display);
                PhoneOverlay.openChatApp();
                if (group()) {
                    GroupInboxClient.refresh();
                    record("inbox-match", "waiting for " + groupSeed.id());
                }
                stage = Stage.TALK;
            }
            case TALK -> {
                if (!uiSettled() || !(PhoneOverlay.getCurrentPage() instanceof MessageListPage)) return;
                if (!openPage()) return;
                page = PhoneOverlay.getCurrentPage();
                require(!(page instanceof MessageListPage), "page entry missed");
                stage = Stage.PAGE;
            }
            case PAGE -> {
                if (!uiSettled()) return;
                require(PhoneOverlay.getCurrentPage() == page, "page changed during loading");
                if (group()) {
                    boolean optionsLoaded = flag(page, "optionsLoaded");
                    var type = Class.forName("com.huhutalk.phone.pages.GroupAvatar");
                    var cache = type.getDeclaredField("CUSTOM");
                    cache.setAccessible(true);
                    var reading = type.getDeclaredField("reading");
                    reading.setAccessible(true);
                    loadedAvatar = ((Map<?,?>)cache.get(null)).get(groupSeed.id());
                    long revision = com.huhutalk.client.chat.GroupMediaClient.avatarRevision(groupSeed.id());
                    boolean avatarLoaded = loadedAvatar != null && !groupSeed.id().equals(reading.get(null)) && (long)member(loadedAvatar,"revision",true)==revision;
                    record("options", optionsLoaded ? "loaded" : "pending");
                    record("avatar-load", avatarLoaded ? Map.of("revision", revision,
                            "customImage", hasAvatar()) : "pending");
                    if (!optionsLoaded || !avatarLoaded) return;
                } else if (member(page, "profile", false) == null) return;
                configure();
                shot("baseline", progress());
                left(y);
                require(open() && progress() == 0f && tween() != null, "open did not start at bottom");
                previous = 0;
                stage = Stage.ENTER;
            }
            case ENTER -> {
                float p = sample("enter");
                if (p == 0) return;
                require(p < 1, "opening intermediate frame missing");
                shot("enter-middle", p);
                previous = p;
                if (self()) {
                    int hidden = top(p) - 1;
                    require(hidden >= top(1), "no exposed mask over a future row");
                    left(hidden);
                    continuity(false, p);
                    record("hidden-row", Map.of("clickY", hidden, "drawnTop", top(p),
                            "openTop", top(1), "pagePreserved", true, "closeStart", p));
                    stage = Stage.REVERSE;
                } else stage = Stage.OPEN;
            }
            case REVERSE -> {
                float p = sample("reverse-close");
                if (p == previous) return;
                require(p > 0 && p < previous, "rapid reversal intermediate frame missing");
                shot("reverse-close", p);
                left(y);
                continuity(true, p);
                record("reopen-start", p);
                previous = p;
                stage = Stage.OPEN;
            }
            case OPEN -> {
                float p = sample("open");
                require(p >= previous, "opening moved away from endpoint");
                previous = p;
                if (p != 1) return;
                shot("open", p);
                // Cover/avatar is clickable underneath this part of the mask.
                left(y);
                continuity(false, p);
                record("mask-input", Map.of("clickY", y, "dismissed", true, "pagePreserved", true));
                stage = Stage.EXIT;
            }
            case EXIT -> {
                float p = sample("exit");
                require(p <= previous, "closing moved away from bottom");
                previous = p;
                if (p > 0 && p < 1 && !exitMiddle) {
                    shot("exit-middle", p);
                    exitMiddle = true;
                }
                if (p == 0) {
                    require(exitMiddle && !open() && tween() == null, "exit evidence incomplete");
                    stage = Stage.CLEAR;
                }
            }
            case CLEAR -> {
                shot("cleared", sample("cleared"));
                HuhuTalkClientSettings.setUiAnimation(false);
                left(y);
                require(open() && progress() == 1 && tween() == null, "animation-off open was asynchronous");
                record("synchronous-open", true);
                stage = Stage.INSTANT;
            }
            case INSTANT -> {
                shot("instant-open", sample("instant-open"));
                boolean viewable = group() || member(page, "cover", true) != null;
                boolean downloadable = group() ? hasAvatar() : viewable;
                int downloadY = top(1) + 2 * row + row / 2;
                record("download", Map.of("rowY", downloadY, "panelTop", top(1), "rowHeight", row,
                        "available", downloadable, "input", downloadable ? "geometry only" : "disabled click"));
                if (!downloadable) {
                    left(downloadY);
                    require(open() && !viewing(), "disabled download changed drawer");
                }
                left(top(1) + row + row / 2);
                require(open() && viewing() == viewable, "view row did not match availability");
                record("view-row", viewable ? "viewer opened" : "disabled");
                stage = Stage.VIEW;
            }
            case VIEW -> {
                shot(viewing() ? "viewer" : "disabled-rows", sample("view-row"));
                if (viewing()) {
                    back();
                    require(open() && !viewing(), "Back did not return from viewer");
                }
                back();
                require(!open() && progress() == 0 && tween() == null, "animation-off close was asynchronous");
                record("synchronous-close", true);
                stage = Stage.END;
            }
            case END -> {
                require(sample("instant-clear") == 0 && !open(), "drawer remained visible");
                shot("instant-clear", 0);
                complete(true, "render frames and phone input recorded");
            }
        }
    }

    private boolean openPage() throws ReflectiveOperationException {
        if (self()) {
            click(PhoneText.px(8), PhoneText.px(5), GLFW.GLFW_MOUSE_BUTTON_LEFT);
            record("path", "Talk > player header > SelfProfilePage");
        } else if (!group()) {
            var type = Class.forName("com.huhutalk.phone.pages.ContactInfoPage").asSubclass(IPhonePage.class);
            var constructor = type.getDeclaredConstructor(SpaceSubject.class, String.class);
            constructor.setAccessible(true);
            PhoneOverlay.pushPage(constructor.newInstance(SpaceSubject.maid(contact), name));
            record("path", "Talk > isolated contact " + contact + " > ContactInfoPage");
        } else {
            record("path", "Talk inbox > seeded group > GroupChatPage MEMBERS");
            var row = GroupInboxClient.row(groupSeed.id());
            if (row == null) return false;
            var group = row.group();
            record("inbox-match", group.id().toString());
            // Use the settings page opened by the chat top bar without visiting
            // the timeline, which can acknowledge unread messages.
            var view = Class.forName(GroupChatPage.class.getName() + "$View");
            Object members = List.of(view.getEnumConstants()).stream()
                    .filter(value -> "MEMBERS".equals(value.toString())).findFirst().orElseThrow();
            var constructor = GroupChatPage.class.getDeclaredConstructor(view, group.getClass());
            constructor.setAccessible(true);
            PhoneOverlay.pushPage(constructor.newInstance(members, group));
            record("group", group.id().toString());
        }
        return true;
    }

    private void configure() throws ReflectiveOperationException {
        drawer = member(page, group() ? "groupAvatarDrawer" : "coverDrawer", false);
        h = dimension("contentViewHeight");
        row = dimension(group() ? "settingsRowHeight" : "controlHeight");
        contentTop = dimension("contentTop");
        x = group() ? dimension("avatarX") + dimension("avatarSize") / 2.0 : PhoneOverlay.getPhoneWidth() / 2.0;
        y = (group() ? dimension("avatarY") + dimension("avatarSize") / 2.0
                : dimension(self() ? "cardTop" : "coverHeight") / 2.0) - dimension("scrollOffset");
        require(row > 0 && h >= 3 * row && y >= 0 && y < top(1), "unexpected drawer geometry");
        record("coordinates", Map.of("triggerX", x, "triggerY", y, "contentTop", contentTop,
                "viewportHeight", h, "rowHeight", row));
    }

    private void continuity(boolean opening, float p) throws ReflectiveOperationException {
        require(PhoneOverlay.getCurrentPage() == page && open() == opening && progress() == p
                && Number.class.cast(member(drawer, "start", false)).floatValue() == p,
                "input did not continue from the last drawn position");
    }

    private void complete(boolean ok, String note) {
        reset();
        entrypointResult.put("ok", ok);
        entrypointResult.put("note", note);
        record("result", entrypointResult);
        if (self()) put(ENTRYPOINTS, label() + "-result", entrypointResult);
        entrypointResult = new LinkedHashMap<>();
        allPassed &= ok;
        if (self()) mark(id(), ok, note);
        if (group()) mark(ENTRYPOINTS, allPassed, "see four entrypoint results");
        run++;
        stage = null;
        page = null;
        drawer = null;
    }

    private void reset() {
        HuhuTalkClientSettings.setUiAnimation(false);
        for (int depth = 0; depth < 16 && PhoneOverlay.getCurrentPage() != null
                && !(PhoneOverlay.getCurrentPage() instanceof MainPage); depth++) PhoneOverlay.popPage();
        if (mc.player != null) {
            mc.player.getInventory().setItem(slot, stack.copy());
            mc.player.setXRot(pitch);
        }
        if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
    }

    void finish() {
        try {
            if (!done()) {
                mark(id(), false, "interrupted at " + stage);
                mark(ENTRYPOINTS, false, "entrypoint sequence interrupted at " + label());
                reset();
            }
            if (mode != PhoneOverlay.getRenderMode()) {
                if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
                if (mode == PhoneOverlay.RenderMode.FLOATING) PhoneOverlay.toggle();
                if (mode == PhoneOverlay.RenderMode.MODEL && mc.player != null) {
                    PhoneOverlay.armHolderAutoOpen();
                    PhoneOverlay.onHolderTick();
                }
            }
        } finally {
            HuhuTalkClientSettings.setUiAnimation(animation);
        }
    }

    private int top(float p) { return h - Math.round(3 * row * p); }

    private float sample(String step) throws ReflectiveOperationException {
        require(PhoneOverlay.getCurrentPage() == page && correctMode(), "page or render form changed");
        float p = progress();
        require(p >= 0 && p <= 1, "draw progress out of range");
        record(step + "-latest", geometry(p));
        return p;
    }

    private Map<String, Object> geometry(float p) {
        return Map.of("drawnProgress", p, "panelTop", top(p), "viewportBottom", h,
                "maskAlphaFromDrawnProgress", Math.round(0x82 * p));
    }

    private void shot(String step, float p) {
        String filename = id() + "-" + label() + "-" + step;
        record(step, geometry(p));
        String entrypointKey = label() + "-" + step + "-file";
        Map<String, Object> result = entrypointResult;
        boolean selfEntry = self();
        require(captureAnimationShot(filename, id(), null,
                        selfEntry ? () -> put(ENTRYPOINTS, entrypointKey, filename + ".png") : null,
                        failure -> {
                            result.put("ok", false);
                            result.put("screenshotError:" + filename + ".png", failure);
                            if (selfEntry) markAnimationShotFailure(ENTRYPOINTS, filename + ".png", failure);
                        }),
                "screenshot readback or enqueue failed: " + filename);
    }

    private void record(String key, Object value) {
        put(id(), label() + "-" + key, value);
    }

    private boolean open() throws ReflectiveOperationException { return flag(drawer, "open"); }
    private boolean viewing() throws ReflectiveOperationException { return flag(drawer, "viewing"); }
    private Object tween() throws ReflectiveOperationException { return member(drawer, "tween", false); }
    private float progress() throws ReflectiveOperationException {
        return Number.class.cast(member(drawer, "drawnProgress", false)).floatValue();
    }

    private int dimension(String key) throws ReflectiveOperationException {
        return Number.class.cast(member(page, key, true)).intValue();
    }

    private void left(double contentY) { click(x, contentTop + contentY, GLFW.GLFW_MOUSE_BUTTON_LEFT); }
    private void back() { click(x, PhoneText.px(5), GLFW.GLFW_MOUSE_BUTTON_RIGHT); }

    private static void click(double x, double y, int button) {
        double localY = y + PhoneOverlay.getStatusBarHeight();
        PhoneOverlay.handlePhoneLocalMouse(x, localY, button, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, localY, button, GLFW.GLFW_RELEASE);
    }

    private static boolean flag(Object object, String key) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(member(object, key, false));
    }

    private static Object member(Object object, String key, boolean method) throws ReflectiveOperationException {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            if (method) {
                for (var candidate : type.getDeclaredMethods()) {
                    if (!candidate.getName().equals(key) || candidate.getParameterCount() != 0) continue;
                    candidate.setAccessible(true);
                    return candidate.invoke(object);
                }
            } else {
                for (var candidate : type.getDeclaredFields()) {
                    if (!candidate.getName().equals(key)) continue;
                    candidate.setAccessible(true);
                    return candidate.get(object);
                }
            }
        }
        throw new NoSuchFieldException(key);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
