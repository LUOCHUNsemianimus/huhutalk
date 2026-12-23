package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import com.huhutalk.phone.pages.MessageListPage;
import com.huhutalk.phone.pages.SettingsAppPage;
import com.huhutalk.init.HuhuTalkItems;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static com.huhutalk.debug.ChatCallUiAcceptanceDriver.*;

final class ProfileSlideAcceptance {
    static final String FLOATING = "profile-slide-floating";
    static final String HELD = "profile-slide-held";
    static final String INPUT = "profile-slide-input";
    static final String SKIN_LAYERS = "self-profile-skin-layers";
    private static final String ALEX_SKIN = System.getenv("HUHUTALK_FIXTURE_PROFILE_SKIN");
    private static final ResourceLocation FIXTURE_SKIN = ResourceLocation.fromNamespaceAndPath("huhutalk", "fixture/profile_skin");

    private enum Stage {
        PREPARE, WAIT_MODE, WAIT_APP, ENTER, EXIT, INSTANT_OPEN, INSTANT_CLOSE, DESKTOP_ENTER, DESKTOP_EXIT, RELEASED
    }

    private record Sample(int dx, int width, boolean clipped) {
        boolean middle() { return dx < 0 && dx > -width; }
    }

    private final String contactId;
    private final String contactName;
    private int run;
    private Stage stage = Stage.PREPARE;
    private long deadline;
    private boolean originalAnimation;
    private PhoneOverlay.RenderMode originalMode;
    private int slot;
    private ItemStack originalStack;
    private float originalPitch;
    private IPhonePage parent;
    private IPhonePage moving;
    private Field probeField;
    private IPhonePage probe;
    private Sample sample;
    private boolean middle;
    private int previousDx;
    private int reversedDx;
    private boolean firstExitDraw;
    private boolean floatingFailed;
    private PlayerInfo skinOwner;
    private Field skinLookup;
    private Object oldSkinLookup;

    static boolean customSkinRequested() { return ALEX_SKIN != null && !ALEX_SKIN.isBlank(); }

    ProfileSlideAcceptance(String contactId, String contactName) {
        this.contactId = contactId;
        this.contactName = contactName;
    }

    boolean done() { return run == 4; }

    private String id() {
        return switch (run) {
            case 0, 1 -> FLOATING;
            case 2 -> HELD;
            default -> INPUT;
        };
    }

    private String label() { return run == 1 ? "contact" : "self"; }

    void frame(Minecraft mc) {
        if (done()) return;
        try {
            if (stage == Stage.PREPARE) {
                deadline = System.nanoTime() + 8_000_000_000L;
                prepare(mc);
            }
            require(System.nanoTime() < deadline, "timeout at " + stage);
            switch (stage) {
                case WAIT_MODE -> {
                    if (settled() && PhoneOverlay.isOperatingPhone()
                            && (run == 2 ? PhoneOverlay.hasModelScreen() : PhoneOverlay.isFloatingScreen())) {
                        var display = display(mc);
                        display.put("actualGuiScale", mc.getWindow().getGuiScale());
                        display.put("cameraPitch", mc.gameRenderer.getMainCamera().getXRot());
                        display.put("renderMode", PhoneOverlay.getRenderMode().name());
                        put(id(), label() + "-display", display);
                        PhoneOverlay.openChatApp();
                        stage = Stage.WAIT_APP;
                    }
                }
                case WAIT_APP -> {
                    if (settled() && PhoneOverlay.getCurrentPage() instanceof MessageListPage) {
                        parent = PhoneOverlay.getCurrentPage();
                        if (run == 0 && "1".equals(System.getenv("HUHUTALK_THEME_PROBE"))) {
                            if (!probeFloatingCursor()) return;
                        } else openProfile();
                        moving = PhoneOverlay.getCurrentPage();
                        require(moving != parent && transition(), "profile entry did not push a transition");
                        observe("transTo");
                        middle = false;
                        previousDx = Integer.MIN_VALUE;
                        stage = Stage.ENTER;
                    }
                }
                case ENTER -> enterFrame();
                case EXIT -> exitFrame();
                case INSTANT_OPEN -> {
                    shot("animation-off-open");
                    right();
                    boolean closed = PhoneOverlay.getCurrentPage() == parent && !transition();
                    put(id(), "animationOffCloseSameCall", closed);
                    require(closed, "animation-off close was not synchronous");
                    stage = Stage.INSTANT_CLOSE;
                }
                case INSTANT_CLOSE -> {
                    shot("animation-off-close");
                    complete(mc);
                }
                case DESKTOP_ENTER -> {
                    if (settled()) {
                        right();
                        require(PhoneOverlay.getCurrentPage() instanceof MainPage && transition(),
                                "first desktop Back did not start an exit");
                        observe("transFrom");
                        stage = Stage.DESKTOP_EXIT;
                    }
                }
                case DESKTOP_EXIT -> {
                    require(transition(), "desktop exit ended before the second Back");
                    Sample drawn = takeSample("desktop-exit");
                    require(drawn.dx >= 0 && drawn.dx < drawn.width, "invalid desktop exit draw");
                    shot("desktop-exit");
                    clearProbe();
                    right();
                    var released = !transition() && PhoneOverlay.isOperatingPhone()
                            && PhoneOverlay.getCurrentPage() instanceof MainPage;
                    put(id(), "desktopBackReleasedImmediately", released);
                    require(released, "second Back did not immediately release desktop input");
                    int[] icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
                    require(icon != null, "desktop Talk icon missing");
                    int y = icon[1] - PhoneOverlay.getPhoneY() + overlayField("renderedPhoneY").getInt(null);
                    PhoneOverlay.handleMouseClicked(icon[0], y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
                    PhoneOverlay.handleMouseClicked(icon[0], y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
                    boolean hit = PhoneOverlay.getCurrentPage() instanceof MessageListPage;
                    put(id(), "desktopClickHitInSameFrame", hit);
                    require(hit, "desktop Talk click did not hit immediately after second Back");
                    stage = Stage.RELEASED;
                }
                case RELEASED -> {
                    if (settled()) {
                        shot("desktop-click-hit");
                        complete(mc);
                    }
                }
                case PREPARE -> throw new IllegalStateException("prepare did not select a mode");
            }
        } catch (Exception failure) {
            if (run < 2) floatingFailed = true;
            mark(id(), false, label() + "/" + stage + ": " + failure);
            boolean skipContact = run == 0;
            advance(mc);
            if (skipContact) run++;
        }
    }

    private void prepare(Minecraft mc) throws Exception {
        if (originalMode == null) {
            originalMode = PhoneOverlay.getRenderMode();
            originalAnimation = HuhuTalkClientSettings.isUiAnimationEnabled();
            originalPitch = mc.player.getXRot();
            slot = mc.player.getInventory().selected;
            originalStack = mc.player.getInventory().getItem(slot).copy();
        }
        if (run == 0 && customSkinRequested()) {
            skinOwner = mc.player.connection.getPlayerInfo(mc.player.getUUID());
            require(skinOwner != null, "fixture player skin lookup unavailable");
            skinLookup = PlayerInfo.class.getDeclaredField("skinLookup");
            skinLookup.setAccessible(true);
            oldSkinLookup = skinLookup.get(skinOwner);
            try (var input = Files.newInputStream(Path.of(ALEX_SKIN))) {
                mc.getTextureManager().register(FIXTURE_SKIN, new DynamicTexture(NativeImage.read(input)));
            }
            Supplier<PlayerSkin> replacement = () -> new PlayerSkin(FIXTURE_SKIN, null, null, null, PlayerSkin.Model.SLIM, true);
            skinLookup.set(skinOwner, replacement);
        }
        HuhuTalkClientSettings.setUiAnimation(true);
        if (run == 2) {
            HuhuTalkClientSettings.setUiAnimation(false);
            if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
            mc.player.getInventory().setItem(slot, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            mc.player.setXRot(65);
            PhoneOverlay.armHolderAutoOpen();
            HuhuTalkClientSettings.setUiAnimation(true);
        } else if (!PhoneOverlay.isFloatingScreen()) {
            PhoneOverlay.toggle();
        }
        stage = Stage.WAIT_MODE;
    }

    private int cursorStep;
    private String oldCursor;
    private float oldX, oldY;

    private boolean probeFloatingCursor() throws Exception {
        Field x = overlayField("cursorNX"), y = overlayField("cursorNY");
        if (cursorStep == 0) {
            oldCursor = HuhuTalkClientSettings.getCursorTheme();
            oldX = x.getFloat(null);
            oldY = y.getFloat(null);
            HuhuTalkClientSettings.setFoxCursor(false);
            x.setFloat(null, .45f);
            y.setFloat(null, .32f);
        } else if (cursorStep == 2 || cursorStep == 4 || cursorStep == 6) {
            String id = HuhuTalkClientSettings.getCursorTheme();
            StyleProbe.shot("floating-" + cursorStep + "-" + id);
            System.out.println("FLOAT_CURSOR " + id + " " + com.huhutalk.phone.CursorThemes.label()
                    + " " + PhoneOverlay.getPhoneWidth() + "x" + overlayField("phoneTotalHeight").getInt(null));
            if (cursorStep == 6) {
                HuhuTalkClientSettings.setFoxCursor(true);
                x.setFloat(null, (float) PhoneText.px(8) / PhoneOverlay.getPhoneWidth());
                y.setFloat(null, (float) (PhoneText.px(5) + PhoneOverlay.getStatusBarHeight())
                        / overlayField("phoneTotalHeight").getInt(null));
            } else com.huhutalk.phone.CursorThemes.cycle();
        } else if (cursorStep == 8) {
            StyleProbe.shot("floating-target");
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS);
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
            put(id(), "foxSideClick", PhoneOverlay.getCurrentPage() != parent);
            restoreCursor();
            return true;
        }
        cursorStep++;
        PhoneOverlay.requestRedraw();
        return false;
    }

    private void restoreCursor() throws ReflectiveOperationException {
        if (oldCursor == null) return;
        overlayField("cursorNX").setFloat(null, oldX);
        overlayField("cursorNY").setFloat(null, oldY);
        HuhuTalkClientSettings.setCursorTheme(oldCursor);
        oldCursor = null;
    }

    private void openProfile() throws ReflectiveOperationException {
        if (run == 1) {
            // Use the same local page and known maid as the contact list row.
            var type = Class.forName("com.huhutalk.phone.pages.ContactInfoPage").asSubclass(IPhonePage.class);
            var constructor = type.getDeclaredConstructor(SpaceSubject.class, String.class);
            constructor.setAccessible(true);
            PhoneOverlay.pushPage(constructor.newInstance(SpaceSubject.maid(contactId), contactName));
        } else {
            left(PhoneText.px(8), PhoneText.px(5));
        }
    }

    private void enterFrame() throws Exception {
        Sample drawn = takeSample("enter");
        require(drawn.dx >= -drawn.width && drawn.dx <= 0 && drawn.dx >= previousDx,
                "entry draw moved outside the left-to-rest path");
        previousDx = drawn.dx;
        if (drawn.middle() && !middle) {
            shot("enter-middle");
            middle = true;
            if (run == 3) {
                left(PhoneOverlay.getPhoneWidth() - PhoneText.px(4), PhoneText.px(5));
                boolean blocked = PhoneOverlay.getCurrentPage() == moving && transition();
                put(id(), "closeClickBlockedDuringEntry", blocked);
                require(blocked, "ordinary close click changed the page during entry");
                reversedDx = drawn.dx;
                beginExit(false);
                float fraction = (float) overlayField("transExitStartOffset").get(null);
                int startDx = -Math.round(drawn.width * fraction);
                put(id(), "reversal", Map.of("lastDrawDx", reversedDx, "exitStartDx", startDx));
                require(startDx == reversedDx, "Back changed the reversal start position");
                return;
            }
        }
        if (!transition()) {
            require(middle && drawn.dx == 0 && PhoneOverlay.getCurrentPage() == moving,
                    "entry missing intermediate frame or settled endpoint");
            shot("enter-end");
            if (run == 0) verifySkinLayers(Minecraft.getInstance());
            beginExit(true);
        }
    }

    private void verifySkinLayers(Minecraft mc) throws Exception {
        var preview = (RemotePlayer) fieldValue(moving, "model");
        require(preview != null && preview.getSkin().equals(mc.player.getSkin()), "preview used a different player skin");
        var outerParts = List.of(PlayerModelPart.HAT, PlayerModelPart.JACKET, PlayerModelPart.LEFT_SLEEVE,
                PlayerModelPart.RIGHT_SLEEVE, PlayerModelPart.LEFT_PANTS_LEG, PlayerModelPart.RIGHT_PANTS_LEG);
        int visibleParts = 0;
        for (var part : outerParts) {
            boolean enabled = mc.player.isModelPartShown(part);
            require(preview.isModelPartShown(part) == enabled, "preview ignored skin setting for " + part);
            if (enabled) visibleParts++;
        }
        require(visibleParts > 0, "fixture did not enable any outer skin part");
        put(FLOATING, "visibleOuterSkinParts", visibleParts);
        if (customSkinRequested()) {
            require(preview.getSkin().texture().equals(FIXTURE_SKIN)
                    && preview.getSkin().model() == PlayerSkin.Model.SLIM, "supplied Alex skin was not selected");
            require(captureAnimationShot(SKIN_LAYERS, SKIN_LAYERS, null, null), "Alex screenshot failed");
            put(SKIN_LAYERS, "visibleOuterSkinParts", visibleParts);
            mark(SKIN_LAYERS, true, "Alex preview used the supplied texture and matched all six skin settings");
        }
    }

    private void restoreSkin(Minecraft mc) throws ReflectiveOperationException {
        if (skinLookup == null || oldSkinLookup == null) return;
        skinLookup.set(skinOwner, oldSkinLookup);
        mc.getTextureManager().release(FIXTURE_SKIN);
        oldSkinLookup = null;
    }

    private void beginExit(boolean settledEntry) throws Exception {
        clearProbe();
        right();
        require(PhoneOverlay.getCurrentPage() == parent && transition(), "Back did not start profile exit");
        observe("transFrom");
        previousDx = settledEntry ? 0 : reversedDx;
        middle = false;
        firstExitDraw = true;
        stage = Stage.EXIT;
    }

    private void exitFrame() throws Exception {
        Sample drawn = takeSample("exit");
        if (firstExitDraw) {
            put(id(), label() + "-first-exit-draw",
                    Map.of("dx", drawn.dx, "width", drawn.width, "contentScissor", drawn.clipped));
            firstExitDraw = false;
        }
        require(drawn.dx <= previousDx && drawn.dx >= -drawn.width, "exit draw left its expected path");
        previousDx = drawn.dx;
        if (drawn.middle() && !middle) {
            shot("exit-middle");
            middle = true;
        }
        if (transition()) return;
        require(middle && drawn.dx == -drawn.width && PhoneOverlay.getCurrentPage() == parent,
                "exit missing intermediate frame or fully clipped endpoint");
        shot("exit-end");
        clearProbe();
        if (run == 3) {
            openProfile();
            boolean hit = PhoneOverlay.getCurrentPage() != parent && transition();
            put(id(), "avatarClickHitAfterExit", hit);
            require(hit, "avatar click failed after transition");
            HuhuTalkClientSettings.setUiAnimation(false);
            PhoneOverlay.popPage();
            PhoneOverlay.popPage();
            HuhuTalkClientSettings.setUiAnimation(true);
            moving = new SettingsAppPage();
            PhoneOverlay.pushPage(moving);
            stage = Stage.DESKTOP_ENTER;
        } else if (run == 1) {
            complete(Minecraft.getInstance());
        } else {
            HuhuTalkClientSettings.setUiAnimation(false);
            openProfile();
            boolean opened = PhoneOverlay.getCurrentPage() != parent && !transition();
            put(id(), "animationOffOpenSameCall", opened);
            require(opened, "animation-off entry was not synchronous");
            stage = Stage.INSTANT_OPEN;
        }
    }

    private void observe(String fieldName) throws ReflectiveOperationException {
        Field field = overlayField(fieldName);
        require(field.get(null) == moving, "unexpected transition render page");
        // The stack keeps the real page. Replace only the transition render reference.
        probe = (graphics, x, y, partialTick) -> {
            int left = PhoneOverlay.getPhoneX();
            int width = PhoneOverlay.getPhoneWidth();
            int height = PhoneOverlay.getPhoneHeight();
            boolean clip = contains(graphics, left, y) && contains(graphics, left + width - 1, y + height - 1)
                    && !contains(graphics, left - 1, y) && !contains(graphics, left + width, y)
                    && !contains(graphics, left, y - 1) && !contains(graphics, left, y + height);
            moving.render(graphics, x, y, partialTick);
            sample = new Sample(x - left, width, clip);
        };
        probeField = field;
        field.set(null, probe);
    }

    private static boolean contains(GuiGraphics graphics, int x, int y) {
        return graphics.containsPointInScissor(x, y);
    }

    private Sample takeSample(String direction) {
        Sample drawn = sample;
        sample = null;
        require(drawn != null, "no actual page draw in " + direction + " frame");
        put(id(), label() + "-" + direction + "-latest",
                Map.of("dx", drawn.dx, "width", drawn.width, "contentScissor", drawn.clipped));
        require(drawn.clipped, "moving page draw lacks content-area scissor");
        return drawn;
    }

    private void clearProbe() throws IllegalAccessException {
        if (probeField != null && probeField.get(null) == probe) probeField.set(null, moving);
        probeField = null;
        probe = null;
        sample = null;
    }

    private void shot(String name) {
        String filename = id() + "-" + label() + "-" + name;
        if (name.endsWith("middle")) {
            String direction = name.startsWith("enter") ? "enter" : "exit";
            put(id(), label() + "-" + name, scenarioValue(id(), label() + "-" + direction + "-latest"));
        }
        require(captureAnimationShot(filename, id(), null, null),
                "screenshot readback or enqueue failed: " + filename);
    }

    private void complete(Minecraft mc) {
        if (run != 0 && (run != 1 || !floatingFailed)) mark(id(), true, "observed page render arguments, clipping and screenshot evidence");
        advance(mc);
    }

    private void advance(Minecraft mc) {
        try {
            restoreCursor();
            restoreSkin(mc);
            clearProbe();
            HuhuTalkClientSettings.setUiAnimation(false);
            if (run == 2) {
                mc.player.getInventory().setItem(slot, originalStack);
                mc.player.setXRot(originalPitch);
                if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
            }
            // Closing the current transition is required before preparing another case.
            for (int depth = 0; depth < 16 && PhoneOverlay.isVisible()
                    && !(PhoneOverlay.getCurrentPage() instanceof MainPage)
                    && PhoneOverlay.getCurrentPage() != null; depth++) PhoneOverlay.popPage();
        } catch (Exception failure) {
            if (run < 2) floatingFailed = true;
            mark(id(), false, "restore after " + stage + ": " + failure);
        }
        run++;
        stage = Stage.PREPARE;
    }

    void finish(Minecraft mc) {
        if (originalMode == null) return;
        if (!done()) put(id(), "interruptedAt", stage.name());
        try {
            restoreCursor();
            restoreSkin(mc);
            clearProbe();
            HuhuTalkClientSettings.setUiAnimation(false);
            if (mc.player != null) {
                mc.player.getInventory().setItem(slot, originalStack);
                mc.player.setXRot(originalPitch);
            }
            if (PhoneOverlay.getRenderMode() != originalMode) {
                if (PhoneOverlay.isModelScreen()) PhoneOverlay.toggle();
                if (PhoneOverlay.isFloatingScreen() && originalMode != PhoneOverlay.RenderMode.FLOATING) {
                    PhoneOverlay.toggle();
                }
                if (originalMode == PhoneOverlay.RenderMode.FLOATING && !PhoneOverlay.isVisible()) {
                    PhoneOverlay.toggle();
                } else if (originalMode == PhoneOverlay.RenderMode.MODEL) {
                    PhoneOverlay.armHolderAutoOpen();
                    PhoneOverlay.onHolderTick();
                }
            }
        } catch (Exception failure) {
            for (String check : List.of(FLOATING, HELD, INPUT)) mark(check, false, "fixture restore: " + failure);
        } finally {
            HuhuTalkClientSettings.setUiAnimation(originalAnimation);
        }
    }

    private static void left(double x, double y) { click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT); }
    private static void right() { click(PhoneOverlay.getPhoneWidth() / 2.0, PhoneText.px(5), GLFW.GLFW_MOUSE_BUTTON_RIGHT); }

    private static void click(double x, double y, int button) {
        double localY = y + PhoneOverlay.getStatusBarHeight();
        PhoneOverlay.handlePhoneLocalMouse(x, localY, button, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, localY, button, GLFW.GLFW_RELEASE);
    }

    private static boolean settled() throws ReflectiveOperationException {
        return !transition() && !overlayField("launchActive").getBoolean(null)
                && "IDLE".equals(overlayField("containerAnim").get(null).toString());
    }

    private static boolean transition() throws ReflectiveOperationException {
        return overlayField("transTween").get(null) != null;
    }

    private static Field overlayField(String name) throws NoSuchFieldException {
        Field field = PhoneOverlay.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
