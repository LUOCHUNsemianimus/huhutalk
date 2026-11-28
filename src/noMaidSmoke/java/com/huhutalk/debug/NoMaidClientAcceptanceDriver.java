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
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.phone.pages.MessageListPage;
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
            "settings-drawer-floating", "settings-drawer-held", "desktop-sticker"};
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
    private static int drawerStep;
    private static long frames;
    private static long frameBaseline;
    private static Object originalPage;
    private static boolean originalDnd;
    private static boolean changedDnd;
    private static boolean leftTransition;
    private static Map<String, Object> drawerEvidence;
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
                failPending("timed out waiting for phase " + phase + (phase == 8 ? ", camera step " + cameraStep + ": " + cameraWait : ""));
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

    @SubscribeEvent
    public static void frame(RenderFrameEvent.Post event) {
        if (!Boolean.getBoolean("huhutalk.noMaidSmoke") || finished) return;
        try {
            frames++;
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
            if ((phase == 5 || phase == 6) && drawerStep == 2
                    && field(PhoneOverlay.class, "transTween", null) != null
                    && (Boolean) field(PhoneOverlay.class, "transFromLeft", null)
                    && (Boolean) field(PhoneOverlay.class, "transIsPush", null)) {
                leftTransition = true;
            }
            long redraw = redrawTime();
            if (phase == 4 && redraw > baselineRedraw && PhoneOverlay.hasModelScreen()) {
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

    private static void click(double x, double y, int button) {
        PhoneOverlay.handlePhoneLocalMouse(x, y, button, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, button, GLFW.GLFW_RELEASE);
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
            if (!(PhoneOverlay.getCurrentPage() instanceof SettingsPage)
                    || !PhoneOverlay.isSettingsDrawer(PhoneOverlay.getCurrentPage()))
                throw new IllegalStateException("avatar did not open drawer");
            if (!(Boolean) field(PhoneOverlay.class, "transFromLeft", null)
                    || !(Boolean) field(PhoneOverlay.class, "transIsPush", null)
                    || field(PhoneOverlay.class, "transTween", null) == null)
                throw new IllegalStateException("left push transition did not start");
            leftTransition = false;
            frameBaseline = frames;
            drawerStep = 2;
        } else if (drawerStep == 2) {
            if (!idle() || frames <= frameBaseline) return;
            if (!leftTransition) throw new IllegalStateException("left transition was not observed in a rendered frame");
            frameBaseline = frames;
            drawerStep = 3;
        } else if (drawerStep == 3) {
            if (frames <= frameBaseline) return;
            Object page = PhoneOverlay.getCurrentPage();
            if (!(page instanceof SettingsPage) || !PhoneOverlay.isSettingsDrawer(PhoneOverlay.getCurrentPage()))
                throw new IllegalStateException("drawer missing after render");
            PhoneSwitch control = (PhoneSwitch) field(SettingsPage.class, "dndSwitch", page);
            if (control.width() <= 0 || control.height() <= 0) throw new IllegalStateException("drawer switch was not laid out by rendering");
            double x = control.x() + control.width() / 2.0;
            double y = PhoneOverlay.getStatusBarHeight() + topBar(page) + control.y() + control.height() / 2.0;
            originalDnd = HuhuTalkClientSettings.isDndEnabled();
            drawerEvidence.put("drawer", observations());
            drawerEvidence.put("leftTransitionRendered", leftTransition);
            drawerEvidence.put("switchInput", List.of(x, y));
            drawerEvidence.put("dndBefore", originalDnd);
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            changedDnd = HuhuTalkClientSettings.isDndEnabled();
            if (changedDnd == originalDnd) throw new IllegalStateException("DND switch did not change");
            drawerEvidence.put("dndChanged", changedDnd);
            click(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            boolean restored = HuhuTalkClientSettings.isDndEnabled();
            drawerEvidence.put("dndRestored", restored);
            if (restored != originalDnd) throw new IllegalStateException("DND switch did not restore");
            click(1, PhoneOverlay.getStatusBarHeight() + topBar(page) / 2.0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            if (PhoneOverlay.getCurrentPage() != originalPage) throw new IllegalStateException("back input did not restore original page");
            frameBaseline = frames;
            drawerStep = 4;
        } else if (drawerStep == 4) {
            if (frames <= frameBaseline) return;
            if (PhoneOverlay.getCurrentPage() != originalPage) throw new IllegalStateException("original page missing after return render");
            drawerEvidence.put("returnedPage", observations());
            drawerEvidence.put("returnInput", "drawer top-bar back");
            drawerStep = 0;
            if (held) {
                record("settings-drawer-held", true, "", drawerEvidence);
                if (CAMERA_SMOKE) {
                    click(1, PhoneOverlay.getStatusBarHeight() + topBar(originalPage) / 2.0, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
                    frameBaseline = frames;
                    phase = 8;
                } else finish(mc);
            }
            else {
                double x = 1;
                double y = PhoneOverlay.getStatusBarHeight() + topBar(originalPage) / 2.0;
                drawerEvidence.put("desktopReturnInput", List.of(x, y, "right click"));
                click(x, y, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
                frameBaseline = frames;
                phase = 7;
            }
        }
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
            if (!RESULTS.containsKey(id)) record(id, false, reason, Map.of("phase", phase));
        }
    }

    private static List<String> checkIds() {
        List<String> ids = new ArrayList<>(List.of(IDS));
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
                checks.put(id, Map.of("status", Boolean.TRUE.equals(RESULTS.get(id).get("ok")) ? "passed" : "failed",
                        "evidence", List.of(name)));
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
