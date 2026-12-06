package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.CameraAppRegistration;
import com.huhutalk.api.phone.camera.PhoneCameraPage;
import com.huhutalk.api.phone.camera.PhotoOrientation;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.phone.pages.MessageListPage;
import com.huhutalk.phone.pages.ContactListPage;
import com.huhutalk.phone.pages.FeedPage;
import net.minecraft.client.Screenshot;
import com.huhutalk.phone.pages.SettingsPage;
import org.lwjgl.glfw.GLFW;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MainPage;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * Isolated client fixture. Launch with -PnoMaidSmoke, an isolated game directory
 * (-PnoMaidSmokeGameDir), and an output directory (-PnoMaidSmokeOutput). The host
 * must arrange a real world or server connection; no world is created here.
 * The run sets -Dhuhutalk.noMaidSmoke=true and -Dhuhutalk.noMaidSmokeOutput.
 * Normal runs and the distribution jar do not contain this source set.
 */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidClientAcceptanceDriver {
    private static final String[] IDS = {"maid-absent", "player-ready", "floating-phone", "held-phone",
            "settings-drawer-floating", "settings-drawer-held", "desktop-sticker", "feed-floating", "feed-held"};
    private static final boolean CAMERA_SMOKE = Boolean.getBoolean("huhutalk.noMaidCameraSmoke");
    private static final Map<String, Map<String, Object>> RESULTS = new LinkedHashMap<>();
    private static final long TIMEOUT = 120_000_000_000L;
    private static long started;
    private static long baselineRedraw;
    private static int phase;
    private static boolean finished;
    private static ItemStack mainHand;
    private static ItemStack offHand;
    private static CameraType camera;
    private static float originalPitch;
    private static long heldPoseAt;
    private static int screenshotStep = -1;
    private static long screenshotStableAt;
    private static int drawerStep;
    private static long frames;
    private static long frameBaseline;
    private static Object originalPage;
    private static Object selfProfile;
    private static Object idleFramePage;
    private static long idleFrameRedraw;
    private static Object settledPage;
    private static long settledFrame;
    private static boolean originalDnd;
    private static boolean changedDnd;
    private static boolean leftTransition;
    private static Map<String, Object> drawerEvidence;
    private static SettingsPage messageDrawer;
    private static List<Map<String, Object>> dndFrames;
    private static int dndScrollDirection;
    private static int dndScrollStart;
    private static int dndScrollAttempts;
    private static boolean dndFlipped;
    private static Map<String, Object> feedEvidence;
    private static int cameraStep;
    private static String cameraWait = "desktop return";
    private static Set<String> galleryBefore;
    private static final List<Map<String, Object>> cameraSamples = new ArrayList<>();

    private NoMaidClientAcceptanceDriver() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("huhutalk.noMaidSmoke") || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            if (System.nanoTime() - started > TIMEOUT) {
                failPending("timed out waiting for phase " + phase + (phase == 8 ? ", camera step " + cameraStep + ": " + cameraWait
                        : phase == 5 || phase == 6 ? ", drawer step " + drawerStep : ""));
                finish(mc);
                return;
            }
            if (phase == 0) {
                boolean huhu = ModList.get().isLoaded("huhutalk");
                boolean maid = ModList.get().isLoaded("touhou_little_maid");
                record("maid-absent", huhu && !maid, "HuhuTalk must be loaded and touhou_little_maid absent",
                        Map.of("huhutalkLoaded", huhu, "maidLoaded", maid));
                if (!huhu || maid) { failPending("mod list precondition failed"); finish(mc); return; }
                phase = 1;
            }
            if (phase == 1 && mc.player != null && mc.level != null && mc.screen == null) {
                record("player-ready", true, "player and world available", Map.of("player", true, "world", true));
                mainHand = mc.player.getMainHandItem().copy();
                offHand = mc.player.getOffhandItem().copy();
                camera = mc.options.getCameraType();
                originalPitch = mc.player.getXRot();
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                mc.options.setCameraType(CameraType.FIRST_PERSON);
                PhoneOverlay.resetForNewWorld();
                KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                phase = 2;
            } else if (phase == 2 && PhoneOverlay.isFloatingScreen()) {
                boolean desktop = PhoneOverlay.getCurrentPage() instanceof MainPage;
                record("floating-phone", desktop && PhoneOverlay.isVisible(), "floating desktop must be visible",
                        observations());
                if (!desktop || !PhoneOverlay.isVisible()) { failPending("floating desktop unavailable"); finish(mc); return; }
                phase = 5;
            } else if (phase == 3 && !PhoneOverlay.isVisible()) {
                baselineRedraw = redrawTime();
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                mc.player.setXRot(60.0f);
                mc.player.xRotO = 60.0f;
                heldPoseAt = System.nanoTime();
                phase = 4;
            } else if (phase == 5 || phase == 6) {
                exerciseDrawer(mc, phase == 6);
            } else if (phase == 8) {
                exerciseCamera(mc);
            } else if (phase == 7 && idle() && frames > frameBaseline) {
                if (!(PhoneOverlay.getCurrentPage() instanceof MainPage) || !PhoneOverlay.isFloatingScreen())
                    throw new IllegalStateException("floating desktop missing after Talk return");
                drawerEvidence.put("desktopAfterTalkReturn", observations());
                record("settings-drawer-floating", true, "", drawerEvidence);
                KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                phase = 3;
            }
        } catch (Throwable error) {
            failPending("client tick error: " + error);
            finish(mc);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void beforeFrame(RenderFrameEvent.Pre event) {
        if (!Boolean.getBoolean("huhutalk.noMaidSmoke") || finished || (phase != 5 && phase != 6)) return;
        try {
            idleFramePage = idle() && PhoneOverlay.isVisible() ? PhoneOverlay.getCurrentPage() : null;
            idleFrameRedraw = PhoneOverlay.isModelScreen() ? redrawTime() : 0;
        } catch (ReflectiveOperationException error) {
            failPending("render preparation error at drawer step " + drawerStep + ": " + error);
            finish(Minecraft.getInstance());
        }
    }

    @SubscribeEvent
    public static void frame(RenderFrameEvent.Post event) {
        if (!Boolean.getBoolean("huhutalk.noMaidSmoke") || finished) return;
        try {
            frames++;
            if ((phase == 5 || phase == 6) && idleFramePage != null
                    && idleFramePage == PhoneOverlay.getCurrentPage() && idle()
                    && (phase == 5 ? PhoneOverlay.isFloatingScreen()
                            : PhoneOverlay.hasModelScreen() && redrawTime() > idleFrameRedraw)) {
                settledPage = idleFramePage;
                settledFrame = frames;
            }
            if (phase == 5 && !RESULTS.containsKey("desktop-sticker")
                    && PhoneOverlay.getCurrentPage() instanceof MainPage page
                    && (Boolean) field(MainPage.class, "stickerChosen", page)) {
                ResourceLocation texture = (ResourceLocation) field(MainPage.class, "stickerTex", page);
                int width = (Integer) field(MainPage.class, "stickerW", page);
                int height = (Integer) field(MainPage.class, "stickerH", page);
                ResourceLocation fox = ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/huhutalk_symbol_legacy.png");
                int imageWidth;
                int imageHeight;
                try (var stream = Minecraft.getInstance().getResourceManager().open(texture);
                     var image = NativeImage.read(stream)) {
                    imageWidth = image.getWidth();
                    imageHeight = image.getHeight();
                }
                boolean ok = fox.equals(texture) && width == 32 && height == 32
                        && imageWidth == 32 && imageHeight == 32;
                record("desktop-sticker", ok, "rendered desktop must select the readable 32px HuhuTalk fox",
                        Map.of("texture", texture.toString(), "width", width, "height", height,
                                "imageWidth", imageWidth, "imageHeight", imageHeight, "frameCompleted", true));
            }
            if ((phase == 5 || phase == 6) && (drawerStep == 11 || drawerStep == 13 || drawerStep == 20 || drawerStep == 22 || drawerStep == 24) && idle()) {
                if (!settled()) return;
                if (drawerStep == 13) {
                    if (!PhoneOverlay.isSettingsDrawer(PhoneOverlay.getCurrentPage()) || !leftTransition)
                        throw new IllegalStateException("feed settings drawer left push was not rendered");
                    feedEvidence.put("leftTransitionRendered", true);
                }
                if (drawerStep == 11) {
                    Object page = PhoneOverlay.getCurrentPage();
                    if (!(page instanceof FeedPage)) throw new IllegalStateException("feed missing before screenshot");
                    String status = (String) inheritedField(page, "status");
                    if (!status.isEmpty()) throw new IllegalStateException("feed load failed: " + status);
                    if (!SpaceClient.available() || !(Boolean) inheritedCall(page, "current")
                            || (Boolean) inheritedField(page, "refresh") || (Boolean) inheritedField(page, "refreshing")
                            || (Boolean) inheritedField(page, "loading") || (Integer) inheritedField(page, "loadedPages") == 0) {
                        screenshotStep = -1;
                        return;
                    }
                    if (!((List<?>) inheritedField(page, "posts")).isEmpty()
                            || (Long) inheritedField(page, "nextCursor") != 0L)
                        throw new IllegalStateException("feed is not empty");
                }
                if (screenshotStep != drawerStep) {
                    screenshotStep = drawerStep;
                    screenshotStableAt = System.nanoTime();
                    return;
                }
                if (System.nanoTime() - screenshotStableAt < 750_000_000L) return;
                String state = switch (drawerStep) { case 11 -> "empty"; case 13 -> "drawer"; case 20 -> "returned"; case 22 -> "editor"; default -> "cancelled"; };
                String name = "feed-" + (phase == 6 ? "held" : "floating") + "-" + state + ".png";
                Path dir = Path.of(System.getProperty("huhutalk.noMaidSmokeOutput"));
                Files.createDirectories(dir);
                try (var image = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget())) {
                    if (image == null) throw new IllegalStateException("screenshot unavailable");
                    image.writeToFile(dir.resolve(name));
                    feedEvidence.put("framebuffer", List.of(image.getWidth(), image.getHeight()));
                }
                feedEvidence.put(state + "Screenshot", name);
                feedEvidence.put(state + "Page", observations());
                screenshotStep = -1;
                drawerStep++;
            }
            if ((phase == 5 || phase == 6) && (drawerStep == 2 || drawerStep == 13)
                    && PhoneOverlay.isSettingsDrawer(PhoneOverlay.getCurrentPage())
                    && (phase == 5 ? PhoneOverlay.isFloatingScreen()
                            : PhoneOverlay.hasModelScreen() && redrawTime() > idleFrameRedraw)
                    && field(PhoneOverlay.class, "transTween", null) != null
                    && (Boolean) field(PhoneOverlay.class, "transFromLeft", null)
                    && (Boolean) field(PhoneOverlay.class, "transIsPush", null)) {
                leftTransition = true;
            }
            long redraw = redrawTime();
            if (phase == 4 && redraw > baselineRedraw && PhoneOverlay.hasModelScreen()
                    && System.nanoTime() - heldPoseAt > 2_000_000_000L) {
                Map<String, Object> seen = observations();
                seen.put("redrawBefore", baselineRedraw);
                seen.put("redrawAfter", redraw);
                seen.put("frameCompleted", true);
                boolean ok = PhoneOverlay.isVisible() && PhoneOverlay.isModelScreen()
                        && PhoneOverlay.getCurrentPage() instanceof MainPage && PhoneOverlay.hasModelScreen();
                record("held-phone", ok, "held Pro model desktop must be visible after a redraw frame", seen);
                if (!ok) { failPending("held desktop unavailable"); finish(Minecraft.getInstance()); return; }
                phase = 6;
                drawerStep = 0;
            }
        } catch (Throwable error) {
            failPending("render observation error: " + error);
            finish(Minecraft.getInstance());
        }
    }

    private static Object field(Class<?> owner, String name, Object instance) throws ReflectiveOperationException {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(instance);
    }

    private static Object inheritedField(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var member : type.getDeclaredFields()) {
                if (member.getName().equals(name)) {
                    member.setAccessible(true);
                    return member.get(target);
                }
            }
        }
        throw new NoSuchFieldException(target.getClass().getSimpleName() + "." + name);
    }

    private static Object inheritedCall(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (var member : type.getDeclaredMethods()) {
                if (member.getName().equals(name) && member.getParameterCount() == 0) {
                    member.setAccessible(true);
                    return member.invoke(target);
                }
            }
        }
        throw new NoSuchMethodException(target.getClass().getSimpleName() + "." + name);
    }
    private static int topBar(Object page) throws ReflectiveOperationException {
        var method = PhonePage.class.getDeclaredMethod("topBarHeight");
        method.setAccessible(true);
        return (Integer) method.invoke(page);
    }

    private static boolean idle() throws ReflectiveOperationException {
        return field(PhoneOverlay.class, "transTween", null) == null
                && !(Boolean) field(PhoneOverlay.class, "launchActive", null)
                && field(PhoneOverlay.class, "containerAnim", null).toString().equals("IDLE");
    }

    private static double feedHeaderY(double logicalY) throws ReflectiveOperationException {
        return PhoneOverlay.getStatusBarHeight() + (Integer) inheritedCall(originalPage, "contentTop")
                + logicalY - (Integer) inheritedCall(originalPage, "scrollOffset");
    }

    private static void click(double x, double y, int button) {
        PhoneOverlay.handlePhoneLocalMouse(x, y, button, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, button, GLFW.GLFW_RELEASE);
    }

    private static boolean settled() {
        return settledFrame > frameBaseline && settledPage == PhoneOverlay.getCurrentPage();
    }

    private static void observeProfileEntry(Minecraft mc, Map<String, Object> evidence, String route)
            throws ReflectiveOperationException {
        selfProfile = PhoneOverlay.getCurrentPage();
        var subject = com.huhutalk.common.space.SpaceSubject.player(mc.player.getUUID());
        if (selfProfile == null || !selfProfile.getClass().getSimpleName().equals("SelfProfilePage")
                || !subject.equals(inheritedField(selfProfile, "subject"))) {
            throw new IllegalStateException(route + " avatar did not open the local player's self profile");
        }
        evidence.put("profilePlayer", mc.player.getUUID().toString());
        frameBaseline = frames;
    }

    private static void clickProfileSettings(Map<String, Object> evidence, String route)
            throws ReflectiveOperationException {
        if (PhoneOverlay.getCurrentPage() != selfProfile)
            throw new IllegalStateException(route + " self profile changed before settings input");
        int pad = (Integer) inheritedCall(selfProfile, "pad");
        int half = (Integer) inheritedCall(selfProfile, "half");
        int height = (Integer) inheritedCall(selfProfile, "controlHeight");
        int settingsY = (Integer) inheritedCall(selfProfile, "settingsY");
        int contentY = PhoneOverlay.getStatusBarHeight() + (Integer) inheritedCall(selfProfile, "contentTop");
        double x = pad + half / 2.0;
        double y = contentY + settingsY + height / 2.0;
        evidence.put("profilePage", observations());
        evidence.put("profileFrame", settledFrame);
        evidence.put("settingsTileInput", List.of(x, y));
        click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        if (!(PhoneOverlay.getCurrentPage() instanceof SettingsPage)
                || !PhoneOverlay.isSettingsDrawer(PhoneOverlay.getCurrentPage()))
            throw new IllegalStateException(route + " profile settings tile did not open drawer");
        if (!(Boolean) field(PhoneOverlay.class, "transFromLeft", null)
                || !(Boolean) field(PhoneOverlay.class, "transIsPush", null)
                || field(PhoneOverlay.class, "transTween", null) == null)
            throw new IllegalStateException(route + " drawer left push transition did not start");
        leftTransition = false;
        frameBaseline = frames;
    }

    private static void backToProfile(Map<String, Object> evidence, String route) throws ReflectiveOperationException {
        double y = PhoneOverlay.getStatusBarHeight() + topBar(PhoneOverlay.getCurrentPage()) / 2.0;
        evidence.put("drawerBackInput", List.of(1, y));
        click(1, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        if (PhoneOverlay.getCurrentPage() != selfProfile)
            throw new IllegalStateException(route + " drawer Back did not restore original self profile");
        frameBaseline = frames;
    }

    private static void backFromProfile(Map<String, Object> evidence, String route) throws ReflectiveOperationException {
        if (PhoneOverlay.getCurrentPage() != selfProfile)
            throw new IllegalStateException(route + " original self profile missing after return render");
        evidence.put("returnedProfile", observations());
        evidence.put("returnedProfileFrame", settledFrame);
        double y = PhoneOverlay.getStatusBarHeight() + topBar(selfProfile) / 2.0;
        int button = (Boolean) inheritedCall(selfProfile, "showBackButton")
                ? GLFW.GLFW_MOUSE_BUTTON_LEFT : GLFW.GLFW_MOUSE_BUTTON_RIGHT;
        evidence.put("profileBackInput", List.of(1, y, button));
        click(1, y, button);
        if (PhoneOverlay.getCurrentPage() != originalPage)
            throw new IllegalStateException(route + " profile Back did not restore original root page");
        frameBaseline = frames;
    }

    private static boolean exerciseDnd(boolean held) throws ReflectiveOperationException {
        if (PhoneOverlay.getCurrentPage() != messageDrawer || !PhoneOverlay.isSettingsDrawer(messageDrawer))
            throw new IllegalStateException("DND input lost the original settings drawer");
        if (!settled()) return false;

        int status = PhoneOverlay.getStatusBarHeight();
        int top = status + (Integer) inheritedCall(messageDrawer, "contentTop");
        int width = (Integer) inheritedCall(messageDrawer, "width");
        int scissorBottom = status + (Integer) inheritedCall(messageDrawer, "height");
        int bottom = scissorBottom - (Integer) inheritedCall(messageDrawer, "bottomInset");
        int offset = (Integer) inheritedCall(messageDrawer, "scrollOffset");
        PhoneSwitch control = (PhoneSwitch) field(SettingsPage.class, "dndSwitch", messageDrawer);
        int left = control.x();
        int switchTop = top + control.y();
        int right = left + control.width();
        int switchBottom = switchTop + control.height();
        double x = left + control.width() / 2.0;
        double y = switchTop + control.height() / 2.0;
        boolean visible = width > 0 && bottom > top && control.width() > 0 && control.height() > 0
                && left >= 0 && right <= width && switchTop >= top && switchBottom <= bottom
                && control.enabled() && control.hit(x, y - top);
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("frame", settledFrame);
        sample.put("offset", offset);
        sample.put("scissor", List.of(0, top, width, scissorBottom));
        sample.put("viewport", List.of(0, top, width, bottom));
        sample.put("switchRect", List.of(left, switchTop, right, switchBottom));
        sample.put("visibleHit", visible);
        dndFrames.add(sample);
        if (dndScrollDirection != 0 && Integer.compare(offset, dndScrollStart) != dndScrollDirection)
            throw new IllegalStateException("DND wheel did not move the rendered drawer in the intended direction");

        if (!visible) {
            if (dndFlipped || width <= 0 || bottom - top < control.height()
                    || left < 0 || right > width || !control.enabled()
                    || control.width() <= 0 || control.height() <= 0
                    || (switchTop >= top && switchBottom <= bottom) || dndScrollAttempts >= 32)
                throw new IllegalStateException("DND switch has no fully visible hit in the settings drawer");

            dndScrollDirection = switchTop < top ? -1 : 1;
            dndScrollStart = offset;
            double wheelX = width / 2.0;
            double wheelY = top + (bottom - top) / 2.0;
            double delta = -dndScrollDirection;
            sample.put("wheelAttempt", ++dndScrollAttempts);
            sample.put("wheelInput", List.of(wheelX, wheelY, delta));
            boolean handled;
            if (held) {
                var wheel = PhoneOverlay.class.getDeclaredMethod("handlePhoneLocalScroll",
                        double.class, double.class, double.class);
                wheel.setAccessible(true);
                handled = Boolean.TRUE.equals(wheel.invoke(null, wheelX, wheelY, delta));
            } else {
                int renderedY = (Integer) field(PhoneOverlay.class, "renderedPhoneY", null);
                handled = PhoneOverlay.handleMouseScroll(PhoneOverlay.getPhoneX() + wheelX, renderedY + wheelY, delta);
            }
            sample.put("wheelHandled", handled);
            if (!handled || PhoneOverlay.getCurrentPage() != messageDrawer)
                throw new IllegalStateException("DND wheel was not handled by the original settings drawer");
            frameBaseline = frames;
            return false;
        }

        dndScrollDirection = 0;
        if (!dndFlipped) {
            originalDnd = HuhuTalkClientSettings.isDndEnabled();
            drawerEvidence.put("dndBefore", originalDnd);
            drawerEvidence.put("switchInput", List.of(x, y));
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            changedDnd = HuhuTalkClientSettings.isDndEnabled();
            drawerEvidence.put("dndChanged", changedDnd);
            if (changedDnd == originalDnd) throw new IllegalStateException("DND switch did not change");
            dndFlipped = true;
            frameBaseline = frames;
            return false;
        }
        drawerEvidence.put("restoreSwitchInput", List.of(x, y));
        click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        boolean restored = HuhuTalkClientSettings.isDndEnabled();
        drawerEvidence.put("dndRestored", restored);
        if (restored != originalDnd) throw new IllegalStateException("DND switch did not restore");
        return true;
    }

    private static void exerciseDrawer(Minecraft mc, boolean held) throws ReflectiveOperationException {
        if (!idle() && drawerStep != 2) return;
        if (drawerStep == 0) {
            if (!(PhoneOverlay.getCurrentPage() instanceof MainPage)) throw new IllegalStateException("desktop missing");
            int[] icon = MainPage.appIconCenterScreen(MainPage.SLOT_TALK);
            if (icon == null) throw new IllegalStateException("talk icon missing");
            drawerEvidence = new LinkedHashMap<>();
            drawerEvidence.put("mode", held ? "held" : "floating");
            drawerEvidence.put("appInput", List.of(icon[0] - PhoneOverlay.getPhoneX(),
                    icon[1] - PhoneOverlay.getPhoneY()));
            click(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY(), GLFW.GLFW_MOUSE_BUTTON_LEFT);
            drawerStep = 1;
        } else if (drawerStep == 1) {
            if (!(PhoneOverlay.getCurrentPage() instanceof MessageListPage)) throw new IllegalStateException("talk app did not open message page");
            originalPage = PhoneOverlay.getCurrentPage();
            drawerEvidence.put("originalPage", observations());
            int bar = topBar(originalPage);
            int size = Math.max(1, bar - PhoneText.px(4));
            double x = PhoneText.px(6) + size / 2.0;
            double y = PhoneOverlay.getStatusBarHeight() + bar / 2.0;
            drawerEvidence.put("avatarInput", List.of(x, y));
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            observeProfileEntry(mc, drawerEvidence, "messages");
            drawerStep = 5;
        } else if (drawerStep == 5) {
            if (!settled()) return;
            clickProfileSettings(drawerEvidence, "messages");
            if (!(PhoneOverlay.getCurrentPage() instanceof SettingsPage page))
                throw new IllegalStateException("message settings drawer missing at entry");
            messageDrawer = page;
            drawerStep = 2;
        } else if (drawerStep == 2) {
            if (!settled()) return;
            if (!leftTransition) throw new IllegalStateException("messages drawer left push was not rendered");
            if (PhoneOverlay.getCurrentPage() != messageDrawer || !PhoneOverlay.isSettingsDrawer(messageDrawer))
                throw new IllegalStateException("original message drawer missing after render");
            dndFrames = new ArrayList<>();
            drawerEvidence.put("dndFrames", dndFrames);
            drawerEvidence.put("drawer", observations());
            drawerEvidence.put("leftTransitionRendered", leftTransition);
            dndScrollDirection = 0;
            dndScrollAttempts = 0;
            dndFlipped = false;
            drawerStep = 3;
        } else if (drawerStep == 3) {
            if (!exerciseDnd(held)) return;
            backToProfile(drawerEvidence, "messages");
            drawerStep = 6;
        } else if (drawerStep == 6) {
            if (!settled()) return;
            backFromProfile(drawerEvidence, "messages");
            drawerStep = 4;
        } else if (drawerStep == 4) {
            if (!settled()) return;
            if (PhoneOverlay.getCurrentPage() != originalPage) throw new IllegalStateException("original page missing after return render");
            drawerEvidence.put("returnedPageFrame", settledFrame);
            drawerEvidence.put("returnedPage", observations());
            drawerEvidence.put("returnInput", "drawer top-bar back, then profile Back");
            drawerStep = 10;
        } else if (drawerStep == 10) {
            if (held) record("settings-drawer-held", true, "", drawerEvidence);
            feedEvidence = new LinkedHashMap<>();
            feedEvidence.put("mode", held ? "held" : "floating");
            var window = mc.getWindow();
            feedEvidence.put("resolution", List.of(window.getScreenWidth(), window.getScreenHeight()));
            feedEvidence.put("guiScale", window.getGuiScale());
            feedEvidence.put("framebuffer", List.of(window.getWidth(), window.getHeight()));
            feedEvidence.put("fov", mc.options.fov().get());
            feedEvidence.put("pitch", mc.player.getXRot());
            feedEvidence.put("phoneSize", List.of(PhoneOverlay.getPhoneWidth(), PhoneOverlay.getPhoneHeight()));
            feedEvidence.put("clickCoordinates", "phone-local pixels");
            navClick(2, "feedInput");
            frameBaseline = frames;
            drawerStep = 11;
        } else if (drawerStep == 12) {
            if (!(PhoneOverlay.getCurrentPage() instanceof FeedPage)
                    || field(PhoneOverlay.class, "activeTab", null) != PhoneOverlay.Tab.FEED)
                throw new IllegalStateException("feed tab not selected");
            originalPage = PhoneOverlay.getCurrentPage();
            feedEvidence.put("feed", observations());
            int pad = (Integer) inheritedCall(originalPage, "pad");
            int size = (Integer) inheritedCall(originalPage, "identityHeight");
            double x = pad + size / 2.0;
            double y = feedHeaderY(pad + size / 2.0);
            feedEvidence.put("avatarInput", List.of(x, y));
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            observeProfileEntry(mc, feedEvidence, "feed");
            drawerStep = 27;
        } else if (drawerStep == 27) {
            if (!settled()) return;
            clickProfileSettings(feedEvidence, "feed");
            drawerStep = 13;
        } else if (drawerStep == 14) {
            Object drawer = PhoneOverlay.getCurrentPage();
            navClick(0, "blockedNavInput");
            if (PhoneOverlay.getCurrentPage() != drawer || field(PhoneOverlay.class, "activeTab", null) != PhoneOverlay.Tab.FEED)
                throw new IllegalStateException("drawer did not intercept navigation");
            feedEvidence.put("drawerInterceptedNavigation", true);
            backToProfile(feedEvidence, "feed");
            drawerStep = 28;
        } else if (drawerStep == 28) {
            if (!settled()) return;
            backFromProfile(feedEvidence, "feed");
            drawerStep = 20;
        } else if (drawerStep == 21) {
            if (PhoneOverlay.getCurrentPage() != originalPage || PhoneOverlay.isInSubPage()
                    || PhoneOverlay.getActiveTab() != PhoneOverlay.Tab.FEED)
                throw new IllegalStateException("original feed root navigation not restored after render");
            feedEvidence.put("returnedRootTab", PhoneOverlay.getActiveTab().name());
            feedEvidence.put("returnedPage", observations());
            int pad = (Integer) inheritedCall(originalPage, "pad");
            int half = (Integer) inheritedCall(originalPage, "headerButtonWidth");
            double x = 2 * pad + 1.5 * half;
            double y = feedHeaderY((Integer) inheritedCall(originalPage, "composeTop")
                    + (Integer) inheritedCall(originalPage, "controlHeight") / 2.0);
            feedEvidence.put("composeInput", List.of(x, y));
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            if (!PhoneOverlay.getCurrentPage().getClass().getSimpleName().equals("ComposePostPage"))
                throw new IllegalStateException("compose button did not open editor");
            feedEvidence.put("editor", observations());
            frameBaseline = frames;
            drawerStep = 22;
        } else if (drawerStep == 23) {
            Object editor = PhoneOverlay.getCurrentPage();
            double y = PhoneOverlay.getStatusBarHeight() + topBar(editor) / 2.0;
            feedEvidence.put("cancelInput", List.of(1, y));
            click(1, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            if (PhoneOverlay.getCurrentPage() != originalPage) throw new IllegalStateException("cancel did not restore feed");
            feedEvidence.put("cancelledPage", observations());
            frameBaseline = frames;
            drawerStep = 24;
        } else if (drawerStep == 25) {
            int pad = (Integer) inheritedCall(originalPage, "pad");
            int half = (Integer) inheritedCall(originalPage, "headerButtonWidth");
            double x = pad + half / 2.0;
            double y = feedHeaderY((Integer) inheritedCall(originalPage, "composeTop")
                    + (Integer) inheritedCall(originalPage, "controlHeight") / 2.0);
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            var space = PhoneOverlay.getCurrentPage();
            if (!space.getClass().getSimpleName().equals("AuthorSpacePage")
                    || !com.huhutalk.common.space.SpaceSubject.player(mc.player.getUUID())
                            .equals(field(space.getClass(), "author", space))) {
                throw new IllegalStateException("my space did not open the local player's timeline");
            }
            feedEvidence.put("mySpaceInput", List.of(x, y));
            drawerStep = 26;
        } else if (drawerStep == 26) {
            click(1, PhoneOverlay.getStatusBarHeight() + topBar(PhoneOverlay.getCurrentPage()) / 2.0,
                    GLFW.GLFW_MOUSE_BUTTON_LEFT);
            if (PhoneOverlay.getCurrentPage() != originalPage) throw new IllegalStateException("my space lost the feed");
            drawerStep = 15;
        } else if (drawerStep == 15) {
            navClick(1, "contactsInput");
            drawerStep = 16;
        } else if (drawerStep == 16) {
            if (!(PhoneOverlay.getCurrentPage() instanceof ContactListPage)) throw new IllegalStateException("contacts tab unavailable");
            navClick(0, "messagesInput");
            drawerStep = 17;
        } else if (drawerStep == 17) {
            if (!(PhoneOverlay.getCurrentPage() instanceof MessageListPage)) throw new IllegalStateException("messages tab unavailable");
            navClick(2, "feedReturnInput");
            drawerStep = 18;
        } else if (drawerStep == 18) {
            if (!(PhoneOverlay.getCurrentPage() instanceof FeedPage)) throw new IllegalStateException("feed return failed");
            click(1, PhoneOverlay.getStatusBarHeight() + topBar(PhoneOverlay.getCurrentPage()) / 2.0, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
            frameBaseline = frames;
            drawerStep = 19;
        } else if (drawerStep == 19) {
            if (frames <= frameBaseline) return;
            if (!(PhoneOverlay.getCurrentPage() instanceof MainPage)) throw new IllegalStateException("desktop return from feed failed");
            feedEvidence.put("desktopAfterFeed", observations());
            feedEvidence.put("occlusion", "Screenshots record actual rendered visibility; visual review required");
            record(held ? "feed-held" : "feed-floating", true, "", feedEvidence);
            List<?> framebuffer = (List<?>) feedEvidence.get("framebuffer");
            int width = (Integer) framebuffer.get(0);
            int height = (Integer) framebuffer.get(1);
            boolean sizeOk = width == 1920 && (height == 1080 || height == 1200);
            boolean layoutOk = sizeOk && mc.getWindow().getGuiScale() == 2.0
                    && Boolean.TRUE.equals(feedEvidence.get("drawerInterceptedNavigation"))
                    && (!held || PhoneOverlay.isModelScreen() && PhoneOverlay.hasModelScreen()
                        && PhoneOverlay.isScreenControl());
            record(held ? "feed-held-layout" : "feed-floating-layout", layoutOk,
                    "layout requires a supported framebuffer, GUI scale 2 and a rendered interactive phone", feedEvidence);
            if (sizeOk) record(height == 1080 ? "feed-layout-16x9" : "feed-layout-16x10",
                    layoutOk, "layout preconditions failed", feedEvidence);
            drawerStep = 0;
            if (held) {
                if (CAMERA_SMOKE) { frameBaseline = frames; phase = 8; }
                else finish(mc);
            } else {
                drawerEvidence.put("desktopAfterTalkReturn", observations());
                record("settings-drawer-floating", true, "", drawerEvidence);
                KeyMapping.click(ClientModEvents.TOGGLE_PHONE.getKey());
                phase = 3;
            }
        }
    }

    private static void navClick(int index, String evidenceKey) throws ReflectiveOperationException {
        var navHeight = PhoneOverlay.class.getDeclaredMethod("bottomNavH");
        var raise = PhoneOverlay.class.getDeclaredMethod("navRaise");
        navHeight.setAccessible(true);
        raise.setAccessible(true);
        int width = PhoneOverlay.getPhoneWidth();
        int slot = (width - 16) / 3;
        double x = 8 + index * slot + slot / 2.0;
        double y = PhoneOverlay.getPhoneHeight() + PhoneOverlay.getStatusBarHeight()
                - (Integer) raise.invoke(null) - (Integer) navHeight.invoke(null) / 2.0;
        feedEvidence.put(evidenceKey, List.of(x, y));
        click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
    }

    private static void sideButton(boolean primary) {
        PhoneOverlay.onPhoneSideButton(primary, GLFW.GLFW_PRESS);
        PhoneOverlay.onPhoneSideButton(primary, GLFW.GLFW_RELEASE);
    }

    private static void exerciseCamera(Minecraft mc) throws Exception {
        if (cameraStep == 0) {
            cameraWait = "held desktop after return";
            if (!idle() || frames <= frameBaseline) return;
            if (!(PhoneOverlay.getCurrentPage() instanceof MainPage) || !PhoneOverlay.isModelScreen())
                throw new IllegalStateException(cameraWait);
            int[] icon = MainPage.appIconCenterScreen(CameraAppRegistration.CAMERA_SLOT);
            if (icon == null) throw new IllegalStateException("camera icon missing");
            click(icon[0] - PhoneOverlay.getPhoneX(), icon[1] - PhoneOverlay.getPhoneY(), GLFW.GLFW_MOUSE_BUTTON_LEFT);
            cameraStep = 1;
        } else if (cameraStep == 1) {
            cameraWait = "camera app launch";
            if (!idle()) return;
            if (!(PhoneOverlay.getCurrentPage() instanceof PhoneCameraPage)) throw new IllegalStateException(cameraWait);
            KeyMapping.click(ClientModEvents.PHONE_CAMERA_FACING.getKey());
            frameBaseline = frames;
            cameraStep = 2;
        } else if (cameraStep == 2 || cameraStep == 5 || cameraStep == 8 || cameraStep == 11) {
            cameraWait = "rendered preview ready for sample " + cameraSamples.size();
            PhoneCameraPage page = (PhoneCameraPage) PhoneOverlay.getCurrentPage();
            boolean selfie = cameraStep != 11;
            PhotoOrientation expected = cameraStep == 2 || cameraStep == 5 ? PhotoOrientation.PORTRAIT : PhotoOrientation.LANDSCAPE;
            if (page.isSelfieMode() != selfie || page.cameraOrientation() != expected || frames <= frameBaseline) return;
            if (SelfieCameraTarget.isFailed()) throw new IllegalStateException("camera preview failed at step " + cameraStep);
            if (!SelfieCameraTarget.isReady() || !PhoneOverlay.isModelScreen() || !PhoneOverlay.hasModelScreen()) return;
            galleryBefore = new HashSet<>(PhotoLibrary.listGallery());
            sideButton(true);
            frameBaseline = frames;
            cameraStep++;
        } else if (cameraStep == 3 || cameraStep == 6 || cameraStep == 9 || cameraStep == 12) {
            cameraWait = "new gallery PNG for sample " + cameraSamples.size();
            if (frames <= frameBaseline) return;
            List<String> added = PhotoLibrary.listGallery().stream().filter(name -> !galleryBefore.contains(name)).toList();
            if (added.isEmpty()) return;
            if (added.size() != 1) throw new IllegalStateException("expected one new gallery PNG, got " + added.size());
            Path photo = PhotoLibrary.photoDir().resolve(added.get(0));
            byte[] bytes = Files.readAllBytes(photo);
            int width, height, first, different = 0, nonzero = 0;
            try (var image = NativeImage.read(new java.io.ByteArrayInputStream(bytes))) {
                width = image.getWidth(); height = image.getHeight(); first = image.getPixelRGBA(0, 0);
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                    int pixel = image.getPixelRGBA(x, y);
                    if (pixel != first) different++;
                    if ((pixel & 0x00ffffff) != 0) nonzero++;
                }
            }
            int expectedWidth = cameraStep <= 6 ? 400 : 600;
            int expectedHeight = cameraStep <= 6 ? 600 : 400;
            if (width != expectedWidth || height != expectedHeight || nonzero == 0 || different == 0)
                throw new IllegalStateException("invalid photo " + added.get(0) + " " + width + "x" + height + " nonzero=" + nonzero + " different=" + different);
            String hash = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            cameraSamples.add(Map.of("file", added.get(0), "width", width, "height", height, "sha256", hash,
                    "nonzeroPixels", nonzero, "differentPixels", different, "hand", cameraStep == 3 ? "main" : "off"));
            if (cameraStep == 3) {
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                // A real second camera composition distinguishes the other hand from a duplicate frame.
                float nextYaw = mc.player.getYRot() + 37.0F;
                mc.player.setYRot(nextYaw);
                mc.player.yRotO = nextYaw;
                mc.player.setYHeadRot(nextYaw);
                frameBaseline = frames; cameraStep = 5;
            } else if (cameraStep == 6) {
                KeyMapping.click(ClientModEvents.PHONE_CAMERA_ORIENTATION.getKey());
                frameBaseline = frames; cameraStep = 8;
            } else if (cameraStep == 9) {
                KeyMapping.click(ClientModEvents.PHONE_CAMERA_FACING.getKey());
                frameBaseline = frames; cameraStep = 11;
            } else {
                if (cameraSamples.stream().map(sample -> sample.get("sha256")).distinct().count() != cameraSamples.size())
                    throw new IllegalStateException("camera samples are identical");
                sideButton(false);
                frameBaseline = frames; cameraStep = 13;
            }
        } else if (cameraStep == 13) {
            cameraWait = "desktop usable after camera exit";
            if (!idle() || frames <= frameBaseline) return;
            if (!(PhoneOverlay.getCurrentPage() instanceof MainPage) || !PhoneOverlay.isVisible()
                    || !PhoneOverlay.isModelScreen() || !PhoneOverlay.hasModelScreen())
                throw new IllegalStateException(cameraWait);
            record("camera-framing", true, "", Map.of("samples", cameraSamples, "desktopAfterExit", observations()));
            finish(mc);
        }
    }

    private static long redrawTime() throws ReflectiveOperationException {
        Field field = PhoneScreenTarget.class.getDeclaredField("lastRedrawAt");
        field.setAccessible(true);
        return field.getLong(null);
    }

    private static Map<String, Object> observations() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("visible", PhoneOverlay.isVisible());
        values.put("floating", PhoneOverlay.isFloatingScreen());
        values.put("model", PhoneOverlay.isModelScreen());
        values.put("hasModelScreen", PhoneOverlay.hasModelScreen());
        values.put("page", PhoneOverlay.getCurrentPage() == null ? null
                : PhoneOverlay.getCurrentPage().getClass().getName());
        return values;
    }

    private static void record(String id, boolean ok, String reason, Map<String, Object> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", ok);
        result.put("reason", ok ? "" : reason);
        result.put("observations", values);
        RESULTS.put(id, result);
    }

    private static void failPending(String reason) {
        for (String id : checkIds()) {
            if (RESULTS.containsKey(id)) continue;
            String activeDrawerCheck = phase == 6 ? "settings-drawer-held" : "settings-drawer-floating";
            if ((phase == 5 || phase == 6 || phase == 7)
                    && id.equals(activeDrawerCheck) && drawerEvidence != null) {
                drawerEvidence.put("failurePhase", phase);
                drawerEvidence.put("failureDrawerStep", drawerStep);
                record(id, false, reason, drawerEvidence);
            } else {
                record(id, false, reason, Map.of("phase", phase));
            }
        }
    }

    private static List<String> checkIds() {
        List<String> ids = new ArrayList<>(List.of(IDS));
        ids.add("feed-floating-layout");
        ids.add("feed-held-layout");
        if (RESULTS.containsKey("feed-layout-16x9")) ids.add("feed-layout-16x9");
        if (RESULTS.containsKey("feed-layout-16x10")) ids.add("feed-layout-16x10");
        if (CAMERA_SMOKE) ids.add("camera-framing");
        return ids;
    }

    private static void finish(Minecraft mc) {
        if (finished) return;
        finished = true;
        try {
            if (mainHand != null && mc.player != null) {
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, mainHand);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, offHand);
                mc.options.setCameraType(camera);
                mc.player.setXRot(originalPitch);
                PhoneOverlay.resetForNewWorld();
            }
            failPending("not reached");
            String output = System.getProperty("huhutalk.noMaidSmokeOutput");
            if (output == null || output.isBlank()) throw new IllegalStateException("missing huhutalk.noMaidSmokeOutput");
            Path dir = Path.of(output);
            Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create();
            Map<String, Object> checks = new LinkedHashMap<>();
            for (String id : checkIds()) {
                String name = id + ".json";
                Files.writeString(dir.resolve(name), gson.toJson(RESULTS.get(id)));
                List<String> evidence = new ArrayList<>();
                evidence.add(name);
                Object observations = RESULTS.get(id).get("observations");
                if (id.startsWith("feed-") && observations instanceof Map<?, ?> values) {
                    for (String state : List.of("empty", "drawer", "returned", "editor", "cancelled")) {
                        Object screenshot = values.get(state + "Screenshot");
                        if (screenshot instanceof String path) evidence.add(path);
                    }
                }
                checks.put(id, Map.of("status", Boolean.TRUE.equals(RESULTS.get(id).get("ok")) ? "passed" : "failed",
                        "evidence", evidence));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1,
                    "profile", "no-maid-client", "completed", true, "checks", checks)));
        } catch (Throwable error) {
            System.err.println("No-maid acceptance cleanup or receipt failed: " + error);
        } finally {
            mc.stop();
        }
    }
}
