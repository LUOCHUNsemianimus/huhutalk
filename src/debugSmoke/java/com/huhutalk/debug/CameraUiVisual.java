package com.huhutalk.debug;

import com.huhutalk.api.phone.camera.PhoneCameraPage;
import com.huhutalk.api.phone.camera.PhotoOrientation;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.render.ProPhoneHandRenderer;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GalleryPage;
import com.huhutalk.phone.pages.GalleryViewerPage;
import com.huhutalk.api.phone.ui.PhonePage;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.Screenshot;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Isolated, opt-in held camera comparison using the real camera and gallery. */
final class CameraUiVisual {
    private final Minecraft mc;
    private final IPhonePage origin;
    private final long started = System.nanoTime();
    private final PhoneCameraPage camera = new PhoneCameraPage();
    private String language;
    private boolean modern;
    private boolean pushed;
    private long at;
    private int step, readyFrames;
    private Set<String> before;
    private String completedPhoto;
    private final GalleryPage gallery = new GalleryPage();
    private final Map<String, String> photoHashes = new LinkedHashMap<>();
    private final Map<String, String> photoDimensions = new LinkedHashMap<>();
    private String widePhoto, tallPhoto;
    private boolean galleryPushed;
    private final Set<String> gripCaptured = new HashSet<>();
    private Boolean originalUiAnimation;
    private int poseStage = -1;
    private long poseAt;
    private int poseFrames;
    private CameraType savedCameraType;
    private HumanoidArm savedArm;
    private ItemStack savedMain, savedOff, poseMain, poseOff;
    private float savedPitch;
    private IPhonePage worldPage, quotaParent;
    private int worldStage = -1;
    private long worldOpened, worldStable, worldStyleAt;
    private Object worldSnapshot;
    private long worldQuotaOpened;
    private java.util.UUID worldGroupId;

    CameraUiVisual(Minecraft mc, IPhonePage origin) { this.mc = mc; this.origin = origin; }
    long elapsed() { return System.nanoTime() - started; }

    boolean frame(boolean settled) throws Exception {
        try {
            return frameImpl(settled);
        } catch (Exception | Error e) {
            if (rhythm39 != null) rhythm39.failure(e);
            close();
            throw e;
        }
    }

    private boolean frameImpl(boolean settled) throws Exception {
        require(elapsed() < 60_000_000_000L, "camera visual timeout at " + step);
        if ("1".equals(System.getenv("HUHUTALK_UNIFY40")) || "1".equals(System.getenv("HUHUTALK_RHYTHM39"))) {
            if (rhythm39 == null) rhythm39 = new Rhythm39();
            return rhythm39.run(settled);
        }
        if ("1".equals(System.getenv("HUHUTALK_UPDATES33"))) {
            if (updates33 == null) updates33 = new Updates33();
            return updates33.run(settled);
        }
        if ("1".equals(System.getenv("HUHUTALK_PALETTE24"))) {
            if (palette24 == null) palette24 = new Palette24();
            return palette24.run(settled);
        }
        if ("1".equals(System.getenv("HUHUTALK_ADMIN23"))) {
            if (admin == null) {
                require(mc.getSingleplayerServer()!=null && mc.player!=null,"no local player");
                admin = new AdminCheck();
            }
            return admin.run(settled);
        }

        if (poseStage >= 0) return poseFrame();
        if (worldStage >= 0) return worldFrame();
        if ("1".equals(System.getenv("HUHUTALK_GRIP")) && at != 0) gripFrame();
        if (!settled || (at != 0 && System.nanoTime() - at < 700_000_000L)) return false;
        if (step == 0) {
            require(mc.getSingleplayerServer() != null && mc.player != null, "isolated singleplayer required");
            require(PhoneOverlay.getCurrentPage() == origin && PhoneOverlay.hasModelScreen()
                    && mc.options.getCameraType().isFirstPerson(), "held model screen required");
            language = mc.getLanguageManager().getSelected();
            modern = HuhuTalkClientSettings.isModernChat();
            if ("1".equals(System.getenv("HUHUTALK_GRIP"))) {
                originalUiAnimation = HuhuTalkClientSettings.isUiAnimationEnabled();
                HuhuTalkClientSettings.setUiAnimation(true);
            }
            language("zh_cn"); style(true);
            PhoneOverlay.pushPage(camera); pushed = true;
            next(); return false;
        }
        if (step >= 12) return galleryFrame();
        require(PhoneOverlay.getCurrentPage() == camera && PhoneOverlay.hasModelScreen(), "camera page lost");
        if (!ProPhoneHandRenderer.isActive()) { readyFrames = 0; return false; }
        boolean wide = step >= 5 && step <= 10;
        boolean front = step == 3 || step == 4 || step == 8 || step == 9;
        require(camera.cameraOrientation() == (wide ? PhotoOrientation.LANDSCAPE : PhotoOrientation.PORTRAIT)
                && PhoneOverlay.isLandscapeCameraPreview() == wide && PhoneOverlay.isSelfieMode() == front,
                "unexpected camera state at " + step);
        if ((front || wide) && !SelfieCameraTarget.isReady()) { readyFrames = 0; return false; }
        if (++readyFrames < 12) return false;
        switch (step) {
            case 1, 3, 6, 8 -> {
                before = new HashSet<>(PhotoLibrary.listGallery());
                camera.cameraPrimaryAction();
            }
            case 2, 4, 7, 9 -> {
                var added = PhotoLibrary.listGallery().stream().filter(name -> !before.contains(name)).toList();
                if (added.isEmpty()) return false;
                require(added.size() == 1, "unexpected gallery additions");
                if (completedPhoto == null) {
                    completedPhoto = added.getFirst(); at = System.nanoTime(); readyFrames = 0;
                    PhoneOverlay.requestRedraw(); return false;
                }
                require(completedPhoto.equals(added.getFirst()), "photo changed while settling");
                var source = PhotoLibrary.photoDir().resolve(added.getFirst());
                var image = ImageIO.read(source.toFile());
                require(image != null && image.getWidth() > 0 && image.getHeight() > 0, "invalid photo");
                photoHashes.put(added.getFirst(), hash(source));
                photoDimensions.put(added.getFirst(), image.getWidth() + "x" + image.getHeight());
                if (image.getWidth() > image.getHeight()) widePhoto = added.getFirst();
                if (image.getHeight() > image.getWidth()) tallPhoto = added.getFirst();
                var last = PhoneCameraPage.class.getDeclaredField("lastShotKey");
                last.setAccessible(true);
                require(PhoneCameraPage.THUMB_KEY.equals(last.get(camera))
                        && PhotoLibrary.getOrLoadTexture(PhoneCameraPage.THUMB_KEY) != null, "thumbnail unavailable");
                String scene = switch (step) { case 2 -> "portrait-rear"; case 4 -> "portrait-front";
                    case 7 -> "landscape-rear"; default -> "landscape-front"; };
                Files.copy(source,
                        ChatCallUiAcceptanceDriver.outputDirectory().resolve("cam-photo-" + scene + ".png"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                diagnostics(scene);
                shot(scene);
                if (step == 2 || step == 7) PhoneOverlay.toggleCameraFacing();
                else if (step == 4) { PhoneOverlay.toggleCameraFacing(); PhoneOverlay.toggleCameraOrientation(); }
                else { PhoneOverlay.toggleCameraFacing(); style(false); }
            }
            case 5 -> { /* allow the landscape target to settle before capture */ }
            case 10 -> { shot("landscape-classic"); PhoneOverlay.toggleCameraOrientation(); }
            case 11 -> {
                shot("portrait-classic");
                if ("1".equals(System.getenv("HUHUTALK_POSE22"))) {
                    startPose();
                    next();
                    return false;
                }
                if (!beginGallery()) return true;
            }
            default -> throw new IllegalStateException("invalid camera step " + step);
        }
        next(); return false;
    }

    private boolean beginGallery() throws Exception {
        if (!"1".equals(System.getenv("HUHUTALK_GALLERY_UI"))) { close(); return false; }
        require(photoHashes.size() == 4 && widePhoto != null && tallPhoto != null, "four oriented photos required");
        style(true); PhoneOverlay.pushPage(gallery); galleryPushed = true;
        return true;
    }

    private void startPose() throws Exception {
        require(mc.player != null, "pose player missing");
        savedCameraType = mc.options.getCameraType();
        savedArm = mc.player.getMainArm();
        savedMain = mc.player.getMainHandItem().copy();
        savedOff = mc.player.getOffhandItem().copy();
        savedPitch = mc.player.getXRot();
        InteractionHand held = ProPhoneHandRenderer.heldPhoneHand(mc.player);
        require(held != null, "pose phone missing");
        poseMain = (held == InteractionHand.MAIN_HAND ? savedMain : savedOff).copy();
        poseOff = (held == InteractionHand.MAIN_HAND ? savedOff : savedMain).copy();
        if (poseOff.is(HuhuTalkItems.PHONE_SMART.get())) poseOff = ItemStack.EMPTY;
        style(true);
        poseStage = 0;
        mc.player.setItemInHand(InteractionHand.MAIN_HAND, poseMain.copy());
        mc.player.setItemInHand(InteractionHand.OFF_HAND, poseOff.copy());
        mc.player.setXRot(0);
        mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        poseWait();
    }

    private void poseWait() {
        poseAt = System.nanoTime();
        poseFrames = 0;
        PhoneOverlay.requestRedraw();
    }

    private boolean poseFrame() throws Exception {
        require(mc.player != null && PhoneOverlay.getCurrentPage() == camera, "pose camera or player lost");
        if (System.nanoTime() - poseAt < 600_000_000L || ++poseFrames < 12) return false;
        String[] names = {"third-portrait-rear", "third-landscape-rear", "third-landscape-selfie",
                "left-main-portrait-rear", "left-main-landscape-rear", "left-main-landscape-selfie",
                "left-off-landscape-rear", "left-off-landscape-selfie", "right-off-landscape-selfie"};
        boolean wide = poseStage != 0 && poseStage != 3;
        boolean selfie = poseStage == 2 || poseStage == 5 || poseStage == 7 || poseStage == 8;
        HumanoidArm arm = poseStage >= 6 && poseStage <= 7 ? HumanoidArm.RIGHT
                : poseStage >= 3 ? HumanoidArm.LEFT : savedArm;
        InteractionHand hand = ProPhoneHandRenderer.heldPhoneHand(mc.player);
        InteractionHand expectedHand = poseStage >= 6 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        require(mc.player.getMainArm() == arm && hand == expectedHand
                && camera.cameraOrientation() == (wide ? PhotoOrientation.LANDSCAPE : PhotoOrientation.PORTRAIT)
                && camera.isSelfieMode() == selfie
                && mc.options.getCameraType() == (poseStage < 3 ? CameraType.THIRD_PERSON_FRONT : CameraType.FIRST_PERSON),
                "unexpected pose state at " + poseStage);
        var out = ChatCallUiAcceptanceDriver.outputDirectory();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(out.resolve("cam-world-pose-" + names[poseStage] + ".png"));
        }
        String details = names[poseStage] + " mainArm=" + mc.player.getMainArm() + " phoneHand=" + hand
                + " phoneSide=" + (hand == InteractionHand.MAIN_HAND ? arm : arm.getOpposite())
                + " orientation=" + camera.cameraOrientation() + " selfie=" + camera.isSelfieMode()
                + " cameraType=" + mc.options.getCameraType() + " pitch=" + mc.player.getXRot() + "\n";
        Files.writeString(out.resolve("pose-evidence.txt"), details,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        switch (poseStage) {
            case 0, 3 -> camera.cameraToggleOrientation();
            case 1, 4, 6 -> camera.cameraToggleFacing();
            case 2 -> {
                camera.cameraToggleFacing(); camera.cameraToggleOrientation();
                mc.options.setCameraType(CameraType.FIRST_PERSON); mc.player.setMainArm(HumanoidArm.LEFT);
            }
            case 5 -> {
                PhoneOverlay.toggleCameraFacing();
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, poseOff.copy());
                mc.player.setItemInHand(InteractionHand.OFF_HAND, poseMain.copy());
                mc.player.setMainArm(HumanoidArm.RIGHT);
            }
            case 7 -> mc.player.setMainArm(HumanoidArm.LEFT);
            case 8 -> {
                restorePose();
                if (!beginGallery()) return true;
                at = System.nanoTime(); readyFrames = 0;
                return false;
            }
            default -> throw new IllegalStateException("invalid pose stage " + poseStage);
        }
        poseStage++;
        poseWait();
        return false;
    }

    private void restorePose() {
        if (poseStage < 0) return;
        try {
            if (mc.player != null) {
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, savedMain);
                mc.player.setItemInHand(InteractionHand.OFF_HAND, savedOff);
                mc.player.setMainArm(savedArm);
                mc.player.setXRot(savedPitch);
            }
            mc.options.setCameraType(savedCameraType);
            if (camera.isSelfieMode()) PhoneOverlay.toggleCameraFacing();
            if (camera.cameraOrientation() != PhotoOrientation.PORTRAIT) PhoneOverlay.toggleCameraOrientation();
        } finally { poseStage = -1; }
    }

    private boolean galleryFrame() throws Exception {
        require(PhoneOverlay.hasModelScreen() && ProPhoneHandRenderer.isActive(), "gallery held screen lost");
        if (++readyFrames < 12) return false;
        switch (step) {
            case 12 -> { requireGallery(); shot("gallery-grid"); double[] p = cell(widePhoto); require(gallery.onLongPress(p[0], p[1]), "gallery long press failed"); }
            case 13 -> { requireGallery(); require((boolean) field(gallery, "selecting"), "gallery selection missing"); shot("gallery-selected"); require(gallery.onBackPressed(), "selection exit failed"); require(!(boolean) field(gallery, "selecting"), "selection still active"); }
            case 14 -> { requireGallery(); clickPhoto(widePhoto); }
            case 15 -> { verifyViewer(widePhoto); shot("gallery-wide"); backViewer(); }
            case 16 -> { requireGallery(); clickPhoto(tallPhoto); }
            case 17 -> { verifyViewer(tallPhoto); shot("gallery-tall"); backViewer(); style(false); }
            case 18 -> { requireGallery(); shot("gallery-classic"); clickPhoto(widePhoto); }
            case 19 -> { verifyViewer(widePhoto); shot("gallery-classic-view"); backViewer(); }
            case 20 -> {
                requireGallery();
                StringBuilder report = new StringBuilder("gallery=success\n");
                for (var entry : photoHashes.entrySet()) {
                    String after = hash(PhotoLibrary.photoDir().resolve(entry.getKey()));
                    require(entry.getValue().equals(after), "photo changed: " + entry.getKey());
                    var image = ImageIO.read(PhotoLibrary.photoDir().resolve(entry.getKey()).toFile());
                    int[] library = PhotoLibrary.getTextureSize(entry.getKey());
                    require(image != null && library[0] == image.getWidth() && library[1] == image.getHeight()
                            && photoDimensions.get(entry.getKey()).equals(image.getWidth() + "x" + image.getHeight()), "photo dimensions changed: " + entry.getKey());
                    report.append(entry.getKey()).append(" dimensions=").append(photoDimensions.get(entry.getKey()))
                            .append(" sha256_before=").append(entry.getValue()).append(" sha256_after=").append(after).append('\n');
                }
                Files.writeString(ChatCallUiAcceptanceDriver.outputDirectory().resolve("gallery-evidence.txt"), report);
                if ("1".equals(System.getenv("HUHUTALK_POSE22"))) {
                    require(origin instanceof GroupChatPage, "world probe origin is not a group chat");
                    GroupChat.Group group = GroupChat.Group.class.cast(field(origin, "group"));
                    require(group != null && group.id() != null, "world probe group missing");
                    worldGroupId = group.id();
                    worldStage = 0;
                    openWorldPage("com.huhutalk.phone.pages.SocialSettingsPage");
                    return false;
                }
                close(); return true;
            }
            default -> throw new IllegalStateException("invalid gallery step " + step);
        }
        next(); return false;
    }

    private void openWorldPage(String name) throws Exception {
        var type = Class.forName(name).asSubclass(IPhonePage.class);
        var constructor = worldStage == 0 ? type.getDeclaredConstructor() : type.getDeclaredConstructor(java.util.UUID.class);
        constructor.setAccessible(true);
        worldPage = worldStage == 0 ? constructor.newInstance() : constructor.newInstance(worldGroupId);
        style(true);
        worldOpened = System.nanoTime();
        worldStable = 0;
        worldSnapshot = null;
        worldStyleAt = 0;
        PhoneOverlay.pushPage(worldPage);
    }

    private boolean worldFrame() throws Exception {
        require(PhoneOverlay.getCurrentPage() == worldPage, "world probe page lost");
        long now = System.nanoTime();
        Object snapshot = field(worldPage, "snapshot");
        Object pending = field(worldPage, "pending");
        if (snapshot != null && pending == null) {
            if (snapshot != worldSnapshot) { worldSnapshot = snapshot; worldStable = now; }
        } else { worldSnapshot = null; worldStable = 0; }
        if (worldStyleAt == 0 && worldQuotaOpened == 0) {
            if ((worldStable == 0 || now - worldStable < 500_000_000L)
                    && now - worldOpened < 2_000_000_000L) return false;
            String state = "page=" + (worldStage == 0 ? "social" : "budget")
                    + " snapshot=" + (snapshot != null) + " pending=" + (pending != null)
                    + " status=" + field(worldPage, worldStage == 0 ? "status" : "notice") + "\n";
            Files.writeString(ChatCallUiAcceptanceDriver.outputDirectory().resolve("world-pages-evidence.txt"), state,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            shot(worldStage == 0 ? "world-social-modern" : "world-budget-modern");
            if (worldStage == 0 && "1".equals(System.getenv("HUHUTALK_POSE22"))
                    && "1".equals(System.getenv("HUHUTALK_FRAME23"))) {
                require(snapshot instanceof com.huhutalk.network.SocialSettingsPayloads.Snapshot, "world snapshot missing");
                require(pending == null, "world pending before quota check");
                openQuotaDetails();
                worldQuotaOpened = now;
                worldSnapshot = null;
                worldStable = 0;
                return false;
            }
            style(false);
            worldStyleAt = now;
            return false;
        }
        if (worldQuotaOpened > 0) {
            if (snapshot == null || pending != null || worldStable == 0 || now - worldStable < 500_000_000L) return false;
            Object panel = field(worldPage, "inlineBudget");
            if (panel == null || field(panel, "pending") != null || field(panel, "snapshot") == null || field(worldPage, "pendingEvents") != null) return false;
            var quota = (com.huhutalk.network.GroupBudgetPayloads.Snapshot) field(panel, "snapshot");
            require((boolean) field(panel, "worldOnly") && quota.model() == null, "world quota model present");
            shot("world-social-open");
            leaveQuota();
            worldQuotaOpened = -1;
            worldSnapshot = null;
            worldStable = 0;
            return false;
        }
        if (worldQuotaOpened < 0) {
            if (snapshot == null || pending != null || field(worldPage, "pendingEvents") != null || worldStable == 0 || now - worldStable < 500_000_000L) return false;
            snapshot = field(worldPage, "snapshot");
            pending = field(worldPage, "pending");
            require(snapshot instanceof com.huhutalk.network.SocialSettingsPayloads.Snapshot, "world snapshot missing");
            var social = (com.huhutalk.network.SocialSettingsPayloads.Snapshot) snapshot;
            require(pending == null, "world pending before read-only check");
            if (!social.canEditWorld()) {
                var activity = social.world().activity();
                worldClick("activityTop", "activityLabelWidth", false);
                require(field(worldPage, "pending") == null, "read-only activity created pending");
                require(field(worldPage, "snapshot") instanceof com.huhutalk.network.SocialSettingsPayloads.Snapshot current
                        && current.world().activity() == activity, "read-only activity changed");
            }
            Files.writeString(ChatCallUiAcceptanceDriver.outputDirectory().resolve("world-pages-evidence.txt"),
                    "frame23=passed readOnlyChecked=" + !social.canEditWorld() + "\n",
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            worldQuotaOpened = 0;
            style(false);
            worldStyleAt = now;
            return false;
        }
        if (now - worldStyleAt < 500_000_000L
                || ((worldStable == 0 || now - worldStable < 500_000_000L)
                    && now - worldOpened < 2_000_000_000L)) return false;
        shot(worldStage == 0 ? "world-social-classic" : "world-budget-classic");
        PhoneOverlay.popPage();
        worldPage = null;
        if (worldStage++ == 0) {
            openWorldPage("com.huhutalk.phone.pages.GroupBudgetPage");
            return false;
        }
        worldStage = -1;
        close();
        return true;
    }

    private void leaveQuota() {
        require(quotaParent != null && PhoneOverlay.getCurrentPage() == worldPage && worldPage == quotaParent, "quota parent lost");
        require(worldPage.onBackPressed(), "quota back not handled");
        require(PhoneOverlay.getCurrentPage() == worldPage, "quota changed page");
        quotaParent = null;
    }

    private void openQuotaDetails() throws Exception {
        var layout = worldPage.getClass().getDeclaredMethod("layout"); layout.setAccessible(true);
        var rows = (java.util.List<?>) layout.invoke(worldPage);
        int quotaTop = (int) field(worldPage, "quotaTop");
        var scroll = PhonePage.class.getDeclaredMethod("scrollY", int.class); scroll.setAccessible(true);
        var width = PhonePage.class.getDeclaredMethod("width"); width.setAccessible(true);
        for (Object row : rows) {
            int top = (int) field(row, "top");
            if (top > quotaTop && field(row, "action") instanceof Runnable) {
                var click = worldPage.getClass().getDeclaredMethod("onContentClick", double.class, double.class, int.class, int.class);
                click.setAccessible(true);
                quotaParent = worldPage;
                require((boolean) click.invoke(worldPage, (int) width.invoke(worldPage) / 2.0,
                        (int) scroll.invoke(worldPage, top) + (int) field(row, "height") / 2.0, 0, 1), "quota details click missed");
                require(PhoneOverlay.getCurrentPage() == worldPage && field(worldPage, "inlineBudget") != null, "inline quota missing");
                return;
            }
        }
        throw new IllegalStateException("quota details button missing");
    }

    private void worldClick(String topField, String widthMethod, boolean rightButton) throws Exception {
        var layout = worldPage.getClass().getDeclaredMethod("layout"); layout.setAccessible(true); layout.invoke(worldPage);
        var controlWidth = worldPage.getClass().getDeclaredMethod(widthMethod); controlWidth.setAccessible(true);
        var padMethod = worldPage.getClass().getDeclaredMethod("pad"); padMethod.setAccessible(true);
        var width = PhonePage.class.getDeclaredMethod("width"); width.setAccessible(true);
        var scroll = PhonePage.class.getDeclaredMethod("scrollY", int.class); scroll.setAccessible(true);
        int w = (int) width.invoke(worldPage), pad = (int) padMethod.invoke(worldPage);
        int control = (int) controlWidth.invoke(worldPage);
        int top = (int) field(worldPage, topField);
        require(top >= 0, "world control missing: " + topField);
        double x;
        if (rightButton) x = w - pad - control / 2.0;
        else {
            var social = (com.huhutalk.network.SocialSettingsPayloads.Snapshot) field(worldPage, "snapshot");
            int choice = (social.world().activity().ordinal() + 1) % 4;
            x = pad + control + (w - 2 * pad - control) * (choice + 0.5) / 4.0;
        }
        double y = (int) scroll.invoke(worldPage, top) + com.huhutalk.api.phone.ui.PhoneText.px(26) / 2.0;
        var click = worldPage.getClass().getDeclaredMethod("onContentClick", double.class, double.class, int.class, int.class);
        click.setAccessible(true);
        require((boolean) click.invoke(worldPage, x, y, org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT,
                org.lwjgl.glfw.GLFW.GLFW_PRESS), "world control click missed: " + topField);
    }

    private void requireGallery() { require(PhoneOverlay.getCurrentPage() == gallery, "gallery page lost"); }
    private static Object field(Object object, String name) throws Exception {
        var f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private double[] cell(String photo) throws Exception {
        var items = (java.util.List<?>) field(gallery, "items");
        int index = items.indexOf(photo); require(index >= 0, "photo absent from gallery: " + photo);
        var x = GalleryPage.class.getDeclaredMethod("cellX", int.class); x.setAccessible(true);
        var y = GalleryPage.class.getDeclaredMethod("cellY", int.class); y.setAccessible(true);
        var size = GalleryPage.class.getDeclaredMethod("cellSize"); size.setAccessible(true);
        var top = PhonePage.class.getDeclaredMethod("contentTop"); top.setAccessible(true);
        var scroll = PhonePage.class.getDeclaredMethod("scrollY", int.class); scroll.setAccessible(true);
        int half = (int) size.invoke(gallery) / 2;
        double px = (int) x.invoke(gallery, index) + half;
        double py = (int) top.invoke(gallery) + (int) scroll.invoke(gallery, y.invoke(gallery, index)) + half;
        require(py >= (int) top.invoke(gallery) && py < PhoneOverlay.getPhoneHeight(), "photo cell outside viewport");
        return new double[]{px, py};
    }
    private void clickPhoto(String photo) throws Exception {
        double[] p = cell(photo);
        require(gallery.mouseClicked(p[0], p[1], 0, 1), "gallery click failed: " + photo);
    }
    private void verifyViewer(String photo) throws Exception {
        require(PhoneOverlay.getCurrentPage() instanceof GalleryViewerPage, "viewer page missing");
        Object viewer = PhoneOverlay.getCurrentPage();
        require(photo.equals(field(viewer, "fileName")), "wrong viewer photo");
        int[] rendered = (int[]) field(viewer, "renderedImageSize");
        var image = ImageIO.read(PhotoLibrary.photoDir().resolve(photo).toFile());
        int[] library = PhotoLibrary.getTextureSize(photo);
        require(image != null && rendered != null && rendered[0] == image.getWidth() && rendered[1] == image.getHeight()
                && library[0] == image.getWidth() && library[1] == image.getHeight(), "viewer dimensions mismatch: " + photo);
    }
    private void backViewer() {
        require(PhoneOverlay.getCurrentPage().mouseClicked(1, 1, 0, 1), "viewer back failed");
        requireGallery();
    }
    private static String hash(java.nio.file.Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private void next() { step++; at = System.nanoTime(); readyFrames = 0; completedPhoto = null; PhoneOverlay.requestRedraw(); }
    private void gripFrame() throws Exception {
        String scene = switch (step) {
            case 5 -> "to-landscape";
            case 7 -> "rear-shutter";
            case 9 -> "selfie-shutter";
            case 11 -> "to-portrait";
            default -> null;
        };
        long age = System.nanoTime() - at;
        if (scene == null || gripCaptured.contains(scene)) return;
        float progress = camera.gripProgress();
        float press = camera.gripShutterPress();
        boolean transition = step == 5 || step == 11;
        if (transition ? progress < 0.32F || progress > 0.68F : press <= 0.65F) return;
        var out = ChatCallUiAcceptanceDriver.outputDirectory();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(out.resolve("cam-world-grip-" + scene + ".png"));
        }
        var hand = ProPhoneHandRenderer.heldPhoneHand(mc.player);
        var side = hand == net.minecraft.world.InteractionHand.MAIN_HAND
                ? mc.player.getMainArm() : mc.player.getMainArm().getOpposite();
        String details = scene + " elapsed_ms=" + age / 1_000_000.0
                + " progress=" + progress + " press=" + press
                + " hand=" + hand + " side=" + side + "\n";
        Files.writeString(out.resolve("cam-world-grip.txt"), details,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        gripCaptured.add(scene);
    }
    private void shot(String scene) throws Exception {
        var field = PhoneScreenTarget.class.getDeclaredField("fbo"); field.setAccessible(true);
        RenderTarget target = (RenderTarget) field.get(null);
        require(target != null && target.width > 0 && target.height > 0, "model screen target unavailable");
        var out = ChatCallUiAcceptanceDriver.outputDirectory();
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try (var image = new NativeImage(target.width, target.height, false)) {
            RenderSystem.bindTexture(target.getColorTextureId());
            image.downloadTexture(0, false);
            image.flipY();
            image.writeToFile(out.resolve("style-cam-" + scene + ".png"));
        } finally { RenderSystem.bindTexture(previous); }
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) { image.writeToFile(out.resolve("cam-world-" + scene + ".png")); }
    }
    private void diagnostics(String scene) throws Exception {
        String iris;
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi", false, getClass().getClassLoader());
            Object instance = api.getMethod("getInstance").invoke(null);
            iris = instance == null ? "unavailable: null API" : String.valueOf(api.getMethod("isShaderPackInUse").invoke(instance));
        } catch (ClassNotFoundException e) {
            iris = "absent";
        } catch (ReflectiveOperationException | LinkageError e) {
            iris = "error: " + e;
        }
        var location = SelfieCameraTarget.texture();
        var registered = location == null ? null : mc.getTextureManager().getTexture(location, null);
        var field = SelfieCameraTarget.class.getDeclaredField("textureProxy");
        field.setAccessible(true);
        String report = "irisShaderPackInUse=" + iris + "\ntextureLocation=" + location
                + "\ntextureRegistered=" + (registered != null)
                + "\ntextureIsProxy=" + (registered != null && registered == field.get(null))
                + "\nselfieReady=" + SelfieCameraTarget.isReady()
                + "\nselfieFailed=" + SelfieCameraTarget.isFailed() + "\n";
        Files.writeString(ChatCallUiAcceptanceDriver.outputDirectory().resolve("cam-diagnostics-" + scene + ".txt"), report);
        if (!"portrait-rear".equals(scene)) {
            require(registered != null && registered == field.get(null), "camera texture proxy not registered: " + scene);
        }
    }
    private void style(boolean value) throws Exception {
        var field = HuhuTalkClientSettings.class.getDeclaredField("modernChat");
        field.setAccessible(true); field.setBoolean(null, value); PhoneOverlay.requestRedraw();
    }
    private void language(String code) {
        var manager = mc.getLanguageManager();
        if (!code.equals(manager.getSelected())) { manager.setSelected(code); manager.onResourceManagerReload(mc.getResourceManager()); }
    }
    private Rhythm39 rhythm39;
    private final class Rhythm39 {
        private final net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
        private final java.nio.file.Path log = ChatCallUiAcceptanceDriver.outputDirectory().resolve("unify40.txt");
        private IPhonePage page;
        private Object editor;
        private int units; private int px(int n){return com.huhutalk.api.phone.ui.PhoneText.px(n);}
        private int originY() throws Exception { return (int)field(page,"rhythmTop") - base("scrollOffset"); }
        private Object panel() throws Exception { return field(origin,"panel"); }
        private boolean loaded() throws Exception {
            var p=panel();
            return p!=null && field(p,"snapshot")!=null && field(p,"rhythm")!=null && field(p,"pending")==null;
        }
        private void groupClick(double fraction, int local) throws Exception {
            int top=(int)invoke(origin,"panelTop");
            scroll(Math.max(0,top-px(8)));
            click((int)invoke(origin,"settingsInset")+(int)invoke(origin,"settingsWidth")*fraction,
                    top-base("scrollOffset")+px(local));
        }
        private void verifyGroup(int minutes) throws Exception {
            var p=panel();
            var value=(com.huhutalk.network.GroupPlanPayloads.RhythmResult)field(p,"rhythm");
            var active=(com.huhutalk.network.GroupPlanPayloads.Values)field(p,"active");
            require(value.minutes()==minutes && active.units()==units,"group minutes or quota changed "+value);
            note("group="+minutes+" floor="+value.floor()+" units="+units);
        }
        private int phase, frames;
        private long due;
        private java.util.concurrent.CompletableFuture<Snapshot> future;
        private Snapshot baseline;
        private record Snapshot(com.huhutalk.core.social.SocialPolicyStore.WorldPolicy world,
                com.huhutalk.core.social.SocialPolicyStore.Controls controls, int calls, long gross,
                Object events, long eventGross) {}
        private void note(String s) throws Exception {
            Files.writeString(log, s + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }
        private void failure(Throwable e) {
            try { note("FAIL phase=" + phase + " " + e); } catch (java.io.IOException ignored) { }
            catch (Exception ignored) { }
        }
        private Object invoke(Object target, String name) throws Exception {
            var m = target.getClass().getDeclaredMethod(name); m.setAccessible(true); return m.invoke(target);
        }
        private Snapshot snapshot(boolean seed) throws Exception {
            var players = server.getPlayerList();
            var player = players.getPlayer(mc.player.getUUID());
            require(!server.isPublished() && players.getPlayerCount() == 1 && player != null
                    && server.isSingleplayerOwner(player.getGameProfile()), "isolated owner required");
            var store = com.huhutalk.core.space.SpaceService.socialPolicy(server);
            long now = System.currentTimeMillis();
            Object budget = invoke(store, "groupEvents");
            var balance = budget.getClass().getDeclaredMethod("balance", long.class); balance.setAccessible(true);
            var gross = budget.getClass().getDeclaredMethod("grossUsed", long.class); gross.setAccessible(true);
            Snapshot before = new Snapshot(store.world(), store.controls(), store.usedToday(now), store.grossToday(now),
                    balance.invoke(budget, now), ((Number) gross.invoke(budget, now)).longValue());
            if (seed) store.setIntervals(22, 50, 35);
            return before;
        }
        private void request(boolean seed) {
            future = server.submit(() -> { try { return snapshot(seed); } catch (Exception e) { throw new IllegalStateException(e); } });
        }
        private Snapshot result() { return future.join(); }
        private void check(Snapshot s, int g, int d, int sp, String tag) throws Exception {
            var c = s.controls(); var b = baseline.controls();
            require(s.world().equals(baseline.world()) && s.calls() == baseline.calls() && s.gross() == baseline.gross()
                    && s.events().equals(baseline.events()) && s.eventGross() == baseline.eventGross()
                    && c.unlimited() == b.unlimited() && c.resetDay() == b.resetDay()
                    && c.callBase() == b.callBase() && c.eventBase() == b.eventBase(), tag + " quota changed");
            require(c.groupMinutes() == g && c.privateMinutes() == d && c.spaceMinutes() == sp, tag + " intervals " + c);
            note(tag + " world=" + s.world() + " controls=" + c + " calls=" + s.calls() + " gross=" + s.gross()
                    + " events=" + s.events() + " eventGross=" + s.eventGross());
        }
        private int base(String name, int... args) throws Exception {
            Class<?>[] types = new Class<?>[args.length]; Object[] values = new Object[args.length];
            for (int i = 0; i < args.length; i++) { types[i] = int.class; values[i] = args[i]; }
            var m = PhonePage.class.getDeclaredMethod(name, types); m.setAccessible(true); return (int)m.invoke(page, values);
        }
        private void scroll(int offset) throws Exception {
            var m = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class); m.setAccessible(true); m.invoke(page, offset);
            PhoneOverlay.requestRedraw();
        }
        private void click(double x, double y) throws Exception {
            require(y >= 0 && y < base("contentViewHeight"), "control outside viewport at phase " + phase);
            var m = page.getClass().getDeclaredMethod("onContentClick", double.class, double.class, int.class, int.class);
            m.setAccessible(true); require((boolean)m.invoke(page, x, y, 0, 1), "control not hit at phase " + phase);
        }
        private void bar(int index) throws Exception {
            scroll(0); invoke(page, "layout"); Object row = field(editor, "rhythmBar");
            require(row != null, "rhythm bar missing");
            double x = ((Number)invoke(row,"x")).doubleValue(), w = ((Number)invoke(row,"width")).doubleValue();
            double y = ((Number)invoke(row,"y")).doubleValue(), h = ((Number)invoke(row,"height")).doubleValue();
            click(x + w * (index * 2 + 1) / 8, originY()+y + h / 2);
        }
        private Object row(String key) throws Exception {
            Object layout = invoke(editor, "layout");
            String label = com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.autonomy." + key);
            for (Object row : (java.util.List<?>)invoke(layout, "rows")) {
                if (label.equals(((java.util.function.Supplier<?>)field(row,"label")).get())) return row;
            }
            throw new IllegalStateException("missing button " + key + " phase=" + phase);
        }
        private void button(String key) throws Exception {
            Object r = row(key);
            int y = ((Number)invoke(r,"actionY")).intValue(), h = ((Number)invoke(r,"actionHeight")).intValue();
            scroll((int)field(page,"rhythmTop") + y + h / 2 - base("contentViewHeight") / 2);
            r = row(key);
            click(((Number)invoke(r,"actionX")).doubleValue() + ((Number)invoke(r,"actionWidth")).doubleValue()/2,
                    originY()+((Number)invoke(r,"actionY")).doubleValue() + ((Number)invoke(r,"actionHeight")).doubleValue()/2);
        }
        private void custom() throws Exception {
            require((boolean)field(editor,"customExpanded") && (int)field(editor,"groupMinutes")==22
                    && (int)field(editor,"privateMinutes")==50 && (int)field(editor,"spaceMinutes")==35, "saved custom values");
        }
        private boolean ready() throws Exception {
            var state = com.huhutalk.phone.pages.AutonomyClient.state();
            return state != null && state.status() == com.huhutalk.core.social.AutonomyService.Status.OK
                    && state.canManageWorld() && state.minutes() != null && !com.huhutalk.phone.pages.AutonomyClient.pending()
                    && (boolean)field(editor,"initialized") && !(boolean)field(editor,"waitingWrite");
        }
        private void preview() throws Exception { require(field(editor,"preview") != null && (boolean)field(editor,"previewDrawn"), "preview not rendered"); }
        private boolean run(boolean settled) throws Exception {
            if (phase == 0 && !settled) return false;
            if (phase > 0 && (System.nanoTime() < due || ++frames < 3)) return false;
            if (phase > 1) require(PhoneOverlay.hasModelScreen() && ProPhoneHandRenderer.isActive(), "held screen lost");
            switch (phase) {
                case 0 -> {
                    require(server != null && mc.player != null && !server.isPublished() && PhoneOverlay.getCurrentPage()==origin
                            && PhoneOverlay.hasModelScreen() && mc.options.getCameraType().isFirstPerson(), "isolated held client required");
                    language = mc.getLanguageManager().getSelected(); modern = HuhuTalkClientSettings.isModernChat();
                    language("zh_cn"); style(true); request(true);
                }
                case 1 -> { if (!future.isDone()) return false; baseline=result(); note("original " + baseline);
                    require(com.huhutalk.phone.pages.AutonomyClient.supportsRhythm(), "v3 unavailable");
                    com.huhutalk.phone.pages.AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD);
                    page=PhoneOverlay.getCurrentPage(); require(page.getClass().getSimpleName().equals("SocialSettingsPage"), "page did not open"); }
                case 2 -> { editor=field(page,"rhythm"); if (editor==null || !ready()) return false; note("loaded OK canManageWorld=true " + com.huhutalk.phone.pages.AutonomyClient.state()); request(false); }
                case 3 -> { if (!future.isDone()) return false; check(result(),22,50,35,"initial custom"); shot("unify40-modern-initial"); bar(1); }
                case 4 -> { preview(); shot("unify40-modern-daily-confirm"); button("cancel"); request(false); }
                case 5 -> { if (!future.isDone()) return false; check(result(),22,50,35,"cancel"); if (!ready()) return false; bar(1); }
                case 6 -> { preview(); button("confirm"); }
                case 7 -> { if (!ready()) return false; require(com.huhutalk.phone.pages.AutonomyClient.writeStatus(com.huhutalk.core.social.AutonomyService.WORLD)==com.huhutalk.core.social.AutonomyService.Status.OK,"daily write failed"); request(false); }
                case 8 -> { if (!future.isDone()) return false; check(result(),30,65,25,"daily"); shot("unify40-modern-daily"); bar(3); }
                case 9 -> { custom(); shot("unify40-modern-custom-expanded"); style(false); }
                case 10 -> { custom(); shot("unify40-classic-custom-expanded"); button("fold40"); }
                case 11 -> { shot("unify40-classic-daily"); bar(3); }
                case 12 -> { custom(); button("save"); }
                case 13 -> { preview(); shot("unify40-classic-custom-confirm"); button("confirm"); }
                case 14 -> { if (!ready()) return false; require(com.huhutalk.phone.pages.AutonomyClient.writeStatus(com.huhutalk.core.social.AutonomyService.WORLD)==com.huhutalk.core.social.AutonomyService.Status.OK,"custom write failed"); request(false); }
                case 15 -> { if (!future.isDone()) return false; check(result(),22,50,35,"custom saved"); restore(); style(true); page=origin; }
                case 16 -> {
                    if (!loaded()) return false;
                    units=((com.huhutalk.network.GroupPlanPayloads.Values)field(panel(),"active")).units();
                    note("before units="+units); groupClick(.625,32);
                    require((boolean)field(panel(),"confirming"),"active consent");
                }
                case 17 -> { shot("unify40-group-confirm"); groupClick(.25,169); require(field(panel(),"draft")==null,"cancel"); }
                case 18 -> { groupClick(.625,32); }
                case 19 -> { groupClick(.75,169); }
                case 20 -> { if(!loaded()) return false; verifyGroup(15); request(false); scroll(0); }
                case 21 -> {
                    if (!future.isDone()) return false;
                    Snapshot after=result();
                    require(after.world().activity()==com.huhutalk.core.social.SocialPolicyStore.Activity.ACTIVE,"global raise");
                    require(after.world().withActivity(baseline.world().activity()).equals(baseline.world()),"world permission or cap changed");
                    check(new Snapshot(baseline.world(),after.controls(),after.calls(),after.gross(),after.events(),after.eventGross()),15,50,35,"sync");
                    note("global activity="+after.world().activity()); shot("unify40-group-active"); groupClick(.50,86);
                }
                case 22 -> { shot("unify40-group-details"); style(false); }
                case 23 -> { shot("unify40-group-classic"); style(true); groupClick(.875,32); }
                case 24 -> {
                    int x0=(int)invoke(origin,"settingsInset"), w=(int)invoke(origin,"settingsWidth");
                    int effectiveWidth=Math.max(1,w-px(20));
                    double x=x0+px(10)+Math.round(effectiveWidth*40.0/235);
                    long mappedMinutes=5+Math.round((x-x0-px(10))*235.0/effectiveWidth);
                    double y=(int)invoke(origin,"panelTop")-base("scrollOffset")+px(148);
                    for (String fn: new String[]{"onDragReorderStart","onDragReorderEnd"}) {
                        var m=origin.getClass().getDeclaredMethod(fn,double.class,double.class);
                        m.setAccessible(true); var ok=m.invoke(origin,x,y);
                        if (fn.endsWith("Start")) require(Boolean.TRUE.equals(ok),"drag target");
                    }
                    note("slider w="+w+" x="+x+" effectiveWidth="+effectiveWidth+" mappedMinutes="+mappedMinutes+" draftMinutes="+field(panel(),"draftMinutes"));
                    require((int)field(panel(),"draftMinutes")==45,"45 minute draft");
                }
                case 25 -> { shot("unify40-group-manual"); groupClick(.75,169); }
                case 26 -> { if ((boolean)field(panel(),"confirming")) groupClick(.75,169); }
                case 27 -> { if(!loaded())return false; verifyGroup(45); groupClick(.375,32); }
                case 28 -> { if ((boolean)field(panel(),"confirming")) groupClick(.75,169); }
                case 29 -> { if(!loaded())return false; verifyGroup(30); groupClick(.875,32); }
                case 30 -> {
                    require((int)field(panel(),"draftMinutes")==45,"restored group minutes");
                    while (field(panel(),"draft")!=null || (boolean)field(panel(),"expanded"))
                        require(Boolean.TRUE.equals(invoke(panel(),"back")),"panel cleanup blocked");
                    scroll(0);
                }
                case 31 -> {
                    require(field(panel(),"draft")==null && !(boolean)field(panel(),"expanded")
                            && base("scrollOffset")==0,"panel cleanup or scroll reset failed");
                    note("PASS"); page=null; close(); return true;
                }
                default -> throw new IllegalStateException("rhythm39 phase " + phase);
            }
            phase++; frames=0; due=System.nanoTime()+600_000_000L; PhoneOverlay.requestRedraw(); return false;
        }
        private void restore() {
            if (page != null && page != origin && PhoneOverlay.getCurrentPage() == page) { PhoneOverlay.popPage(); page=null; }
        }
    }
    private Updates33 updates33;
    private final class Updates33 {
        private final Class<?> type = Class.forName("com.huhutalk.phone.pages.AskAiUpdates");
        private IPhonePage desktop, ask, notes, destination;
        private int phase, frames;
        private long due;
        private final StringBuilder report = new StringBuilder();

        private Updates33() throws Exception {}
        private boolean unread() throws Exception {
            var method = type.getDeclaredMethod("unread"); method.setAccessible(true);
            return (boolean) method.invoke(null);
        }
        private void openRow() throws Exception {
            var actions = (java.util.List<?>) field(ask, "actions");
            require(!actions.isEmpty(), "updates row not rendered");
            var action = actions.get(0);
            var perform = action.getClass().getDeclaredMethod("perform"); perform.setAccessible(true);
            ((Runnable) perform.invoke(action)).run();
            notes = PhoneOverlay.getCurrentPage();
            require(type.isInstance(notes), "updates row did not open notes");
            require(!unread(), "notes not marked read");
        }
        private int base(String name, int... args) throws Exception {
            Class<?>[] types = new Class<?>[args.length]; Object[] values = new Object[args.length];
            for (int i = 0; i < args.length; i++) { types[i] = int.class; values[i] = args[i]; }
            var method = PhonePage.class.getDeclaredMethod(name, types); method.setAccessible(true);
            return (int) method.invoke(notes, values);
        }
        private void scrollTo(Object button) throws Exception {
            int y = (int) field(button, "y"), height = (int) field(button, "height");
            var scroll = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class); scroll.setAccessible(true);
            scroll.invoke(notes, y + height / 2 - base("contentViewHeight") / 2);
        }
        private Object button(int index) throws Exception {
            var buttons = (java.util.List<?>) field(notes, "buttons");
            require(index >= 0 && index < buttons.size(), "updates button missing: " + index);
            return buttons.get(index);
        }
        private Object lastButton() throws Exception {
            var buttons = (java.util.List<?>) field(notes, "buttons");
            require(!buttons.isEmpty(), "updates buttons not rendered");
            return buttons.get(buttons.size() - 1);
        }
        private void clickButton(Object button) throws Exception {
            int x = (int) field(button, "x") + (int) field(button, "width") / 2;
            int y = base("scrollY", (int) field(button, "y")) + (int) field(button, "height") / 2;
            require(y >= 0 && y < base("contentViewHeight"), "updates button outside viewport");
            var click = type.getDeclaredMethod("onContentClick", double.class, double.class, int.class, int.class);
            click.setAccessible(true);
            require((boolean) click.invoke(notes, (double) x, (double) y, 0, 1), "updates button not hit");
        }
        private void toggle() throws Exception {
            clickButton(lastButton());
            require((boolean) field(notes, "social"), "interaction page did not switch");
        }
        private void route(int index, String expected) throws Exception {
            Object button = button(index); scrollTo(button); clickButton(button);
            destination = PhoneOverlay.getCurrentPage();
            require(destination.getClass().getSimpleName().equals(expected), "unexpected updates destination: " + expected);
            PhoneOverlay.popPage(); destination = null;
            require(PhoneOverlay.getCurrentPage() == notes, "notes page not restored after route");
        }
        private void popNotes() {
            require(PhoneOverlay.getCurrentPage() == notes, "notes page lost");
            PhoneOverlay.popPage(); notes = null;
            require(PhoneOverlay.getCurrentPage() == ask, "ask page not restored");
        }
        private boolean run(boolean settled) throws Exception {
            if (phase == 0 && !settled) return false;
            if (phase > 0 && (System.nanoTime() < due || ++frames < 3)) return false;
            if (phase > 0) require(PhoneOverlay.hasModelScreen() && ProPhoneHandRenderer.isActive(), "held model screen lost");
            switch (phase) {
                case 0 -> {
                    require(mc.getSingleplayerServer() != null && !mc.getSingleplayerServer().isPublished() && mc.player != null
                            && PhoneOverlay.getCurrentPage() == origin && PhoneOverlay.hasModelScreen()
                            && mc.options.getCameraType().isFirstPerson(), "isolated held model required");
                    require(unread(), "fresh player must initially have unread notes");
                    language = mc.getLanguageManager().getSelected(); modern = HuhuTalkClientSettings.isModernChat();
                    language("zh_cn"); style(true);
                    desktop = new com.huhutalk.phone.pages.MainPage(); PhoneOverlay.pushPage(desktop);
                    require(com.huhutalk.phone.pages.MainPage.desktopSlots().stream().anyMatch(slot -> "ask_ai".equals(slot.key)),
                            "Ask AI icon absent from desktop");
                }
                case 1 -> { require(unread(), "desktop lost unread marker"); shot("updates33-desktop-unread");
                    ask = new com.huhutalk.phone.pages.AskAiPage(); PhoneOverlay.pushPage(ask);
                    require(unread(), "opening Ask AI marked notes read");
                    report.append("initial unread; Ask AI remains unread\n"); }
                case 2 -> { shot("updates33-modern-ask"); openRow(); }
                case 3 -> { shot("updates33-modern-ui"); route(0, "SettingsPage"); }
                case 4 -> route(4, "GalleryPage");
                case 5 -> scrollTo(lastButton());
                case 6 -> { shot("updates33-modern-ui-bottom"); toggle(); }
                case 7 -> { shot("updates33-modern-social"); popNotes(); }
                case 8 -> openRow();
                case 9 -> { shot("updates33-modern-reopen"); popNotes(); PhoneOverlay.popPage(); ask = null;
                    require(PhoneOverlay.getCurrentPage() == desktop && !unread(), "read desktop not restored"); }
                case 10 -> { shot("updates33-desktop-read"); style(false);
                    ask = new com.huhutalk.phone.pages.AskAiPage(); PhoneOverlay.pushPage(ask); }
                case 11 -> { require(!unread(), "read marker lost"); shot("updates33-classic-ask"); openRow(); }
                case 12 -> { shot("updates33-classic-ui"); scrollTo(lastButton()); }
                case 13 -> { shot("updates33-classic-ui-bottom"); toggle(); }
                case 14 -> { shot("updates33-classic-social"); popNotes(); }
                case 15 -> openRow();
                case 16 -> { shot("updates33-classic-reopen"); popNotes();
                    report.append("desktop unread and read; modern style and gallery routes returned; modern and classic: opened, read, toggled interaction, reopened\nPASS\n");
                    close(); Files.writeString(ChatCallUiAcceptanceDriver.outputDirectory().resolve("updates33.txt"), report.toString()); return true; }
                default -> throw new IllegalStateException("updates33 phase");
            }
            phase++; frames = 0; due = System.nanoTime() + 600_000_000L; PhoneOverlay.requestRedraw();
            return false;
        }
        private void restore() {
            if (destination != null && PhoneOverlay.getCurrentPage() == destination) { PhoneOverlay.popPage(); destination = null; }
            if (notes != null && PhoneOverlay.getCurrentPage() == notes) { PhoneOverlay.popPage(); notes = null; }
            if (ask != null && PhoneOverlay.getCurrentPage() == ask) { PhoneOverlay.popPage(); ask = null; }
            if (desktop != null && PhoneOverlay.getCurrentPage() == desktop) { PhoneOverlay.popPage(); desktop = null; }
        }
    }
    private Palette24 palette24;
    private final class Palette24 {
        private IPhonePage page;
        private String savedId;
        private int savedRgb, phase, frames;
        private long due;

        private int measure(String name, int... args) throws Exception {
            Class<?>[] types = new Class<?>[args.length];
            Object[] values = new Object[args.length];
            for (int i = 0; i < args.length; i++) { types[i] = int.class; values[i] = args[i]; }
            var method = page.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            return (int) method.invoke(page, values);
        }
        private int base(String name, int... args) throws Exception {
            Class<?>[] types = new Class<?>[args.length];
            Object[] values = new Object[args.length];
            for (int i = 0; i < args.length; i++) { types[i] = int.class; values[i] = args[i]; }
            var method = PhonePage.class.getDeclaredMethod(name, types);
            method.setAccessible(true);
            return (int) method.invoke(page, values);
        }
        private void scroll(int y) throws Exception {
            var method = PhonePage.class.getDeclaredMethod("setScrollOffset", int.class);
            method.setAccessible(true); method.invoke(page, y);
        }
        private void click(double x, int logicalY) throws Exception {
            scroll(logicalY - base("contentViewHeight") / 2);
            int y = base("scrollY", logicalY);
            require(y >= 0 && y < base("contentViewHeight"), "palette control outside viewport");
            var method = page.getClass().getDeclaredMethod("onContentClick", double.class, double.class, int.class, int.class);
            method.setAccessible(true);
            require((boolean) method.invoke(page, x, (double)y, 0, 1), "palette control not hit");
        }
        private void tile(int index) throws Exception {
            int columns = measure("columns"), pad = measure("pad"), width = measure("tileWidth"), gap = measure("gap");
            click(pad + (index % columns) * (width + gap) + width / 2.0, measure("tileY", index) + measure("row") / 2);
            require(com.huhutalk.client.theme.ModernPalette.IDS[index].equals(field(page, "selected")), "palette selection");
            scroll(measure("previewY") - base("contentViewHeight") / 2);
        }
        private void button(int index) throws Exception {
            click(base("width") / 2.0, measure("buttonY", index) + measure("row") / 2);
            require(PhoneOverlay.getCurrentPage() == origin, "palette button did not return");
            page = null;
        }
        private void openPalette() {
            page = new com.huhutalk.phone.pages.ModernPalettePage();
            PhoneOverlay.pushPage(page);
        }
        private void openSpace() throws Exception {
            var type = Class.forName("com.huhutalk.phone.pages.SpaceParticipationSettingsPage");
            var ctor = type.getDeclaredConstructor(); ctor.setAccessible(true);
            page = (IPhonePage) ctor.newInstance();
            for (String name : new String[]{"likeAttempted", "timingAttempted"}) {
                var f = type.getDeclaredField(name); f.setAccessible(true); f.setBoolean(page, true);
            }
            var read = type.getDeclaredField("needsRead"); read.setAccessible(true); read.setBoolean(page, false);
            PhoneOverlay.pushPage(page);
        }
        private void pop() {
            require(PhoneOverlay.getCurrentPage() == page, "probe page lost");
            PhoneOverlay.popPage(); page = null;
            require(PhoneOverlay.getCurrentPage() == origin, "origin not restored");
        }
        private boolean run(boolean settled) throws Exception {
            if (phase == 0 && !settled) return false;
            if (phase > 0 && (System.nanoTime() < due || ++frames < 3)) return false;
            if (phase > 0) require(PhoneOverlay.hasModelScreen() && ProPhoneHandRenderer.isActive(), "held model screen lost");
            switch (phase) {
                case 0 -> {
                    require(mc.getSingleplayerServer() != null && !mc.getSingleplayerServer().isPublished() && mc.player != null
                            && PhoneOverlay.getCurrentPage() == origin && PhoneOverlay.hasModelScreen()
                            && mc.options.getCameraType().isFirstPerson(), "isolated held model required");
                    savedId = HuhuTalkClientSettings.getModernPaletteId(); savedRgb = HuhuTalkClientSettings.getModernCustomRgb();
                    language = mc.getLanguageManager().getSelected(); modern = HuhuTalkClientSettings.isModernChat();
                    language("zh_cn"); style(true); HuhuTalkClientSettings.setModernPalette("pearl_pink", savedRgb); openPalette();
                }
                case 1 -> { tile(0); }
                case 2 -> { shot("palette24-pearl"); tile(1); }
                case 3 -> { shot("palette24-blue-draft"); button(1); require("pearl_pink".equals(HuhuTalkClientSettings.getModernPaletteId()), "cancel changed palette"); openPalette(); }
                case 4 -> tile(1);
                case 5 -> { button(0); require("sea_blue".equals(HuhuTalkClientSettings.getModernPaletteId()), "apply failed"); openPalette(); }
                case 6 -> { require("sea_blue".equals(field(page, "selected")), "applied palette not retained"); tile(1); }
                case 7 -> { shot("palette24-blue-applied"); tile(5); }
                case 8 -> { shot("palette24-custom"); button(0); require("custom".equals(HuhuTalkClientSettings.getModernPaletteId()) && HuhuTalkClientSettings.getModernCustomRgb() == savedRgb, "custom apply failed"); openPalette(); }
                case 9 -> { tile(5); }
                case 10 -> { shot("palette24-custom-applied"); pop(); HuhuTalkClientSettings.setModernPalette("pine_green", savedRgb); openPalette(); }
                case 11 -> { tile(2); }
                case 12 -> { shot("palette24-green"); pop(); HuhuTalkClientSettings.setModernPalette("twilight_purple", savedRgb); openPalette(); }
                case 13 -> tile(3);
                case 14 -> { shot("palette24-purple"); pop(); HuhuTalkClientSettings.setModernPalette("amber_orange", savedRgb); openPalette(); }
                case 15 -> tile(4);
                case 16 -> { shot("palette24-amber"); pop(); HuhuTalkClientSettings.setModernPalette("pearl_pink", savedRgb); page = new com.huhutalk.phone.pages.DisplayRenderSettingsPage(); PhoneOverlay.pushPage(page); }
                case 17 -> { shot("palette24-settings-default"); HuhuTalkClientSettings.setModernPalette("sea_blue", savedRgb); }
                case 18 -> { shot("palette24-settings-blue"); pop(); openSpace(); }
                case 19 -> { shot("palette24-space-blue"); style(false); require(com.huhutalk.client.theme.ThemeManager.modern(0xFFDE7E7E) == 0xFFDE7E7E, "classic mapping"); }
                case 20 -> { shot("palette24-space-classic"); pop(); page = new com.huhutalk.phone.pages.DisplayRenderSettingsPage(); PhoneOverlay.pushPage(page); }
                case 21 -> { shot("palette24-settings-classic"); pop(); close(); Files.writeString(ChatCallUiAcceptanceDriver.outputDirectory().resolve("palette24.txt"), "PASS\n"); return true; }
                default -> throw new IllegalStateException("palette24 phase");
            }
            phase++; frames = 0; due = System.nanoTime() + 600_000_000L; PhoneOverlay.requestRedraw();
            return false;
        }
        private void restore() {
            if (page != null && PhoneOverlay.getCurrentPage() == page) { PhoneOverlay.popPage(); page = null; }
            if (savedId != null) { HuhuTalkClientSettings.setModernPalette(savedId, savedRgb); savedId = null; PhoneOverlay.requestRedraw(); }
        }
    }
    private AdminCheck admin;
    private final class AdminCheck {
        private final net.minecraft.client.server.IntegratedServer server = mc.getSingleplayerServer();
        private final java.util.UUID owner = mc.player.getUUID();
        private final java.nio.file.Path log = ChatCallUiAcceptanceDriver.outputDirectory().resolve("admin23.txt");
        private com.huhutalk.core.social.SocialPolicyStore store;
        private com.huhutalk.core.social.SocialPolicyStore.WorldPolicy original;
        private int events, initialUsed;
        private long initialEvents;
        private boolean allow, armed;
        private int phase;
        private long due;
        private java.util.concurrent.CompletableFuture<Void> wait, cleanup;
        private com.huhutalk.network.GroupBudgetPayloads.Model payment;
        private boolean captured;
        private synchronized void note(String text) {
            try { Files.writeString(log, text + System.lineSeparator(), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); }
            catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }
        private void rights(boolean value) {
            var players = server.getPlayerList();
            require(!server.isPublished() && players.getPlayerCount()==1 && players.getPlayer(owner)!=null && server.isSingleplayerOwner(players.getPlayer(owner).getGameProfile()), "not isolated host");
            players.setAllowCommandsForAllPlayers(value);
            require(players.getPlayer(owner).hasPermissions(2)==value, "permission mismatch");
            note("admin=" + value);
        }
        private record Counts(int limit,long used) {}
        private Counts balance(long now) throws Exception {
            Object budget=invoke(store,"groupEvents");
            var read=budget.getClass().getDeclaredMethod("balance",long.class);read.setAccessible(true);
            Object result=read.invoke(budget,now);
            return new Counts((int)invoke(result,"limit"),((Number)invoke(result,"used")).longValue());
        }
        private void check(String tag,int e,int c,String freq) {
            try {
                var w=store.world();
                long now=System.currentTimeMillis();
                var b=balance(now);
                int used=store.usedToday(now);
                note(tag+" frequency="+w.activity()+" events="+b.limit()+" calls="+w.dailyLimit()+" used="+b.used()+"/"+used);
                require(b.limit()==e && w.dailyLimit()==c && w.activity().name().equals(freq) && !w.unlimited() && w.budgetPaused()==original.budgetPaused(),tag+" values");
                require(b.used()==initialEvents && used==initialUsed,tag+" charged");
            } catch (Exception ex) { throw new IllegalStateException(ex); }
        }
        private void init() {
            try {
                var players=server.getPlayerList();
                allow=players.isAllowCommandsForAllPlayers();
                require(!allow && !players.getPlayer(owner).hasPermissions(2),"requires ordinary player");
                store=com.huhutalk.core.space.SpaceService.socialPolicy(server);
                original=store.world();
                long now=System.currentTimeMillis();
                var b=balance(now);
                events=b.limit(); initialEvents=b.used(); initialUsed=store.usedToday(now);
                check("initial",3,32,"DAILY");
                armed=true; rights(true);
            } catch(Exception ex) { throw new IllegalStateException(ex); }
        }
        private synchronized java.util.concurrent.CompletableFuture<Void> restore() {
            if(cleanup==null) cleanup=server.submit(()->{
                if(!armed) return;
                try { store.setWorld(original); Object budget=invoke(store,"groupEvents");
                    var set=budget.getClass().getDeclaredMethod("setLimit",int.class);set.setAccessible(true);set.invoke(budget,events); }
                catch(Exception ex) { throw new IllegalStateException(ex); }
                finally { server.getPlayerList().setAllowCommandsForAllPlayers(allow); }
                require(!server.getPlayerList().getPlayer(owner).hasPermissions(2) && store.world().equals(original),"restore");
                check("restored",events,original.dailyLimit(),original.activity().name());
                note("restored admin=false");
            }).whenComplete((ok,error)->{if(error!=null)note("restore failure "+error.getClass().getSimpleName());});
            return cleanup;
        }
        private Object get(String key) throws Exception {return field(worldPage,key);}
        private Object invoke(Object target,String name) throws Exception {
            var m=target.getClass().getDeclaredMethod(name);m.setAccessible(true);return m.invoke(target);
        }
        private void open(boolean social) throws Exception {
            if (worldPage!=null) {require(PhoneOverlay.getCurrentPage()==worldPage,"wrong page");PhoneOverlay.popPage();}
            worldStage=social?0:1;
            openWorldPage("com.huhutalk.phone.pages."+(social?"SocialSettingsPage":"GroupBudgetPage"));
        }
        private void click(double x,double y) throws Exception {
            var m=worldPage.getClass().getDeclaredMethod("onContentClick",double.class,double.class,int.class,int.class);
            m.setAccessible(true);require((boolean)m.invoke(worldPage,x,y,0,1),"control not hit");
        }
        private int width() throws Exception {
            var m=PhonePage.class.getDeclaredMethod("width");m.setAccessible(true);return (int)m.invoke(worldPage);
        }
        private int px(int v){return com.huhutalk.api.phone.ui.PhoneText.px(v);}
        private void frequency(int i) throws Exception {
            invoke(worldPage,"layout");
            int p=(int)invoke(worldPage,"pad"),l=(int)invoke(worldPage,"activityLabelWidth");
            var m=PhonePage.class.getDeclaredMethod("scrollY",int.class);m.setAccessible(true);
            click(p+l+(width()-2*p-l)*(i+.5)/4,(int)m.invoke(worldPage,(int)get("activityTop"))+px(13));
        }
        private void enterQuota(int i) throws Exception {
            invoke(worldPage,"layout");
            int left=px(12)+Math.min(px(64),width()/3);
            var scroll=PhonePage.class.getDeclaredMethod("scrollY",int.class);scroll.setAccessible(true);
            quotaParent=worldPage;
            click(left+(width()-px(12)-left)*(i+.5)/4,(int)scroll.invoke(worldPage,(int)get("quotaTop"))+px(13));
            require(PhoneOverlay.getCurrentPage()==worldPage && get("inlineBudget")!=null,"inline quota missing");
        }
        private Object panel() throws Exception {
            Object panel = worldStage == 0 ? get("inlineBudget") : worldPage;
            require(panel != null, "inline panel missing");
            return panel;
        }
        private Object panelGet(String key) throws Exception { return field(panel(), key); }
        private void worldCheck(String name,int e,int c) throws Exception {
            var s=(com.huhutalk.network.GroupBudgetPayloads.Snapshot)panelGet("snapshot");
            require(s!=null && s.model()==null && s.admin() && s.events()==e && s.calls()==c
                    && s.eventUsed()==initialEvents && s.callUsed()==initialUsed,name);
            wait=server.submit(()->check(name,e,c,"ACTIVE"));
        }
        private void select(int i) throws Exception {
            int left=px(12)+Math.min(px(64),width()/3);
            click(left+(width()-px(12)-left)*(i+.5)/4,px(32)+px(13));
            note("selected "+i);
        }
        private void selectGroup(int i) throws Exception {
            int left=px(12)+Math.min(px(64),width()/3);
            click(left+(width()-px(12)-left)*(i+.5)/4,px(13));
        }
        private String text(String key){return com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.budget_hub."+key);}
        private void button(String key) throws Exception {
            String label=key.equals("+10")?key:text(key);
            for(Object row:(java.util.List<?>)invoke(invoke(panel(),"layout"),"rows")){
                if(label.equals(((java.util.function.Supplier<?>)field(row,"label")).get()) && field(row,"action") instanceof Runnable a) {
                    require((boolean)invoke(row,"enabled"),"disabled "+key);
                    note("action "+key);
                    if (worldStage==0) {
                        invoke(worldPage,"layout");
                        var scroll=PhonePage.class.getDeclaredMethod("scrollY",int.class);scroll.setAccessible(true);
                        var height=PhonePage.class.getDeclaredMethod("contentViewHeight");height.setAccessible(true);
                        double y=(int)scroll.invoke(worldPage,(int)get("inlineTop")) + ((Number)invoke(row,"y")).doubleValue() + ((Number)invoke(row,"height")).doubleValue()/2;
                        if (y>=0 && y<(int)height.invoke(worldPage)) { click(((Number)invoke(row,"x")).doubleValue() + ((Number)invoke(row,"width")).doubleValue()/2,y); return; }
                    }
                    a.run();return;
                }
            }
            throw new IllegalStateException("button missing "+key);
        }
        private void social(String name,int e,int c,String activity) throws Exception {
            var s=(com.huhutalk.network.SocialSettingsPayloads.Snapshot)get("snapshot");
            var b=(com.huhutalk.network.SocialSettingsPayloads.EventBudgetReceipt)get("events");
            require(s.canEditWorld() && s.world().activity().name().equals(activity) && s.world().dailyLimit()==c && b.limit()==e,name);
            wait=server.submit(()->check(name,e,c,activity));
        }
        private void budget(String tag,int e,int c,boolean expectedAdmin) throws Exception {
            var s=(com.huhutalk.network.GroupBudgetPayloads.Snapshot)get("snapshot");
            require(s!=null && s.admin()==expectedAdmin && s.events()==e && s.calls()==c && s.eventUsed()==initialEvents && s.callUsed()==initialUsed,tag);
            if(!captured){payment=s.model();captured=true;}
            require(java.util.Objects.equals(payment,s.model()),"model changed");
            note(tag+" admin="+s.admin()+" model="+(s.model()==null?"unavailable":s.model().funding()+" used="+s.model().used()+" limit="+s.model().limit()));
            wait=server.submit(()->check(tag,e,c,"DAILY"));
        }
        private int outingStep;
        private Object outingSnapshot, outingScope;
        private int outingScroll;
        private boolean spaceOpen;
        private void setPageField(String name, Object value) throws Exception {
            var f=worldPage.getClass().getDeclaredField(name); f.setAccessible(true); f.set(worldPage,value);
        }
        private void scrollTo(int value) throws Exception {
            var m=PhonePage.class.getDeclaredMethod("setScrollOffset",int.class); m.setAccessible(true); m.invoke(worldPage,value);
            PhoneOverlay.requestRedraw();
        }
        private Object row(String key) throws Exception {
            String label=com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.social."+key);
            for(Object r:(java.util.List<?>)invoke(worldPage,"layout")) {
                StringBuilder text=new StringBuilder();
                for(Object line:(java.util.List<?>)field(r,"lines"))
                    ((net.minecraft.util.FormattedCharSequence)line).accept((index,style,codepoint)->{text.appendCodePoint(codepoint);return true;});
                if(text.toString().equals(label)) return r;
            }
            return null;
        }
        private void scrollRow(Object row) throws Exception { scrollTo((int)invoke(row,"top")); }
        private void disabledClick(Object row) throws Exception {
            require(row!=null && field(row,"checked")!=null && field(row,"action")==null,"outing switch not disabled");
            scrollRow(row);
            var scroll=PhonePage.class.getDeclaredMethod("scrollY",int.class); scroll.setAccessible(true);
            int y=(int)scroll.invoke(worldPage,(int)invoke(row,"top"))+(int)invoke(row,"height")/2;
            var toggle=field(worldPage,"toggle");
            var font=PhonePage.class.getDeclaredMethod("font");font.setAccessible(true);
            var preferred=toggle.getClass().getMethod("preferredWidth",net.minecraft.client.gui.Font.class);
            int w=(int)preferred.invoke(toggle,font.invoke(worldPage));
            var click=worldPage.getClass().getDeclaredMethod("onContentClick",double.class,double.class,int.class,int.class);
            click.setAccessible(true); click.invoke(worldPage,(double)(width()-2*(int)invoke(worldPage,"pad")-w/2),(double)y,0,1);
            require(get("pending")==null,"disabled switch created pending request");
        }
        private void outingRestore() throws Exception {
            if(outingSnapshot!=null && worldPage!=null) {
                setPageField("scope",outingScope); setPageField("snapshot",outingSnapshot); scrollTo(outingScroll);
                outingSnapshot=null; outingScope=null;
            }
        }
        private boolean outingProbe() throws Exception {
            var Activity=com.huhutalk.core.social.SocialPolicyStore.Activity.ACTIVE;
            switch(outingStep) {
                case 0 -> {
                    outingSnapshot=get("snapshot"); outingScope=get("scope");
                    var offset=PhonePage.class.getDeclaredMethod("scrollOffset"); offset.setAccessible(true); outingScroll=(int)offset.invoke(worldPage);
                    require(outingSnapshot!=null,"outing snapshot absent");
                }
                case 1, 4 -> {
                    style(outingStep==1);
                    var s=(com.huhutalk.network.SocialSettingsPayloads.Snapshot)outingSnapshot;
                    var w=s.world().withActivity(Activity).withFreeWorld(false);
                    setPageField("snapshot",new com.huhutalk.network.SocialSettingsPayloads.Snapshot(w,s.usedToday(),s.canEditWorld(),s.restrictions(),s.effective(),s.preferences(),s.activityPermissions()));
                    require(row("world_autonomous_outing")==null && row("world_pause_work")==null,"world outing rows visible while inactive");
                    Object free=row("free_world"); require(free!=null,"free world row absent"); scrollRow(free);
                }
                case 2, 5 -> {
                    shot("admin23-outing-world-off-"+(outingStep==2?"modern":"classic"));
                    var s=(com.huhutalk.network.SocialSettingsPayloads.Snapshot)outingSnapshot;
                    var w=s.world().withActivity(Activity).withFreeWorld(true).withActivityPermissions(new com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions(true,true));
                    setPageField("snapshot",new com.huhutalk.network.SocialSettingsPayloads.Snapshot(w,s.usedToday(),s.canEditWorld(),s.restrictions(),s.effective(),s.preferences(),s.activityPermissions()));
                    Object outing=row("world_autonomous_outing"); require(outing!=null && row("world_pause_work")!=null,"world outing rows missing"); scrollRow(outing);
                }
                case 3, 6 -> shot("admin23-outing-world-on-"+(outingStep==3?"modern":"classic"));
                case 7, 9 -> {
                    style(outingStep==7);
                    var scopeField=worldPage.getClass().getDeclaredField("scope");scopeField.setAccessible(true);
                    Object maid=java.util.Arrays.stream(scopeField.getType().getEnumConstants()).filter(v->v.toString().equals("MAID")).findFirst().orElseThrow();
                    scopeField.set(worldPage,maid);
                    var s=(com.huhutalk.network.SocialSettingsPayloads.Snapshot)outingSnapshot;
                    var rules=s.restrictions().withSocialBlocked(false);
                    var effective=new com.huhutalk.core.social.SocialPolicyStore.Effective(Activity,true,true,true,true,true);
                    var w=s.world().withActivity(Activity).withFreeWorld(false);
                    setPageField("snapshot",new com.huhutalk.network.SocialSettingsPayloads.Snapshot(w,s.usedToday(),s.canEditWorld(),rules,effective,s.preferences(),s.activityPermissions()));
                    Object outing=row("maid_autonomous_outing"), pause=row("maid_pause_work");
                    disabledClick(outing); disabledClick(pause); scrollRow(outing);
                }
                case 8, 10 -> {
                    shot("admin23-outing-maid-disabled-"+(outingStep==8?"modern":"classic"));
                    var s=(com.huhutalk.network.SocialSettingsPayloads.Snapshot)get("snapshot");
                    var w=s.world().withFreeWorld(true).withActivityPermissions(new com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions(true,true));
                    var rules=s.restrictions().withActivityPermissions(new com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions(false,false));
                    setPageField("snapshot",new com.huhutalk.network.SocialSettingsPayloads.Snapshot(w,s.usedToday(),s.canEditWorld(),rules,s.effective(),s.preferences(),s.activityPermissions()));
                    Object outing=row("maid_autonomous_outing");
                    require(outing!=null && Boolean.FALSE.equals(field(outing,"checked")) && field(outing,"action") instanceof Runnable,"maid outing cannot be enabled");
                    require(get("pending")==null,"unexpected pending request");
                    if(outingStep==8) { setPageField("scope",outingScope); setPageField("snapshot",outingSnapshot); }
                }
                case 11 -> {
                    outingRestore(); style(true); PhoneOverlay.popPage(); worldPage=null;
                    require(PhoneOverlay.getCurrentPage()==origin,"origin not restored before space");
                    var type=Class.forName("com.huhutalk.phone.pages.SpaceParticipationSettingsPage");
                    var open=type.getDeclaredMethod("open");open.setAccessible(true);open.invoke(null);spaceOpen=true;
                }
                case 12 -> { shot("admin23-outing-space-modern"); PhoneOverlay.popPage(); spaceOpen=false; require(PhoneOverlay.getCurrentPage()==origin,"space pop failed"); }
                default -> { return true; }
            }
            outingStep++; due=System.nanoTime()+120_000_000L; return false;
        }
        boolean run(boolean settled) throws Exception {
            if(System.nanoTime()<due || wait!=null && !wait.isDone())return false;
            if(wait!=null){wait.join();wait=null;}
            if(phase==103 && !outingProbe()) return false;
            if(worldPage!=null) {
                require(PhoneOverlay.getCurrentPage()==worldPage,"lost admin page");
                Object inline = worldStage==0 ? get("inlineBudget") : null;
                if(get("pending")!=null || worldStage==0 && get("pendingEvents")!=null || inline!=null && field(inline,"pending")!=null){
                    due=System.nanoTime()+200_000_000L;return false;
                }
            }
            if(phase==0 && !settled)return false;
            note("phase "+phase);
            switch(phase) {
                case 0 -> {
                    require(server!=null && !server.isPublished() && PhoneOverlay.getCurrentPage()==origin && origin instanceof GroupChatPage,"isolated world required");
                    worldGroupId=((GroupChat.Group)field(origin,"group")).id();
                    language=mc.getLanguageManager().getSelected();modern=HuhuTalkClientSettings.isModernChat();
                    language("zh_cn");style(true);
                    wait=server.submit(this::init);
                }
                case 1 -> open(true);
                case 2 -> {social("admin",3,32,"DAILY");shot("admin23-01-social");}
                case 3 -> frequency(3);
                case 4 -> {social("frequency-only",3,32,"ACTIVE");style(false);}
                case 5 -> {shot("admin23-03-classic");style(true);}
                case 6 -> enterQuota(2);
                case 7 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"active from social");worldCheck("social-preview",3,32);shot("admin23-02-detail");}
                case 8 -> button("cancel");
                case 9 -> {require(get("inlineBudget")==null,"cancel");social("social-cancel",3,32,"ACTIVE");shot("admin23-04-event");}
                case 10 -> frequency(2);
                case 11 -> {social("after-cancel-frequency",3,32,"DAILY");style(false);}
                case 12 -> enterQuota(2);
                case 13 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"classic preview");shot("admin23-28-classic-preview");frequency(3);}
                case 14 -> {social("preview-frequency",3,32,"ACTIVE");require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"classic preview changed");shot("admin23-29-classic-active");button("cancel");}
                case 15 -> {require(get("inlineBudget")==null,"classic cancel");social("classic-cancel",3,32,"ACTIVE");shot("admin23-30-classic-cancel");style(true);}
                case 16 -> enterQuota(2);
                case 17 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"system back preview");require(worldPage.onBackPressed() && PhoneOverlay.getCurrentPage()==worldPage,"system back not consumed");}
                case 18 -> {require(get("inlineBudget")==null,"system back panel");social("system-back",3,32,"ACTIVE");enterQuota(1);}
                case 19 -> {require("DAILY".equals(String.valueOf(panelGet("worldPreview"))),"top back preview");invoke(worldPage,"onBack");}
                case 20 -> {require(get("inlineBudget")==null && PhoneOverlay.getCurrentPage()==worldPage,"top back panel");shot("admin23-31-top-back");}
                case 21 -> social("back",3,32,"ACTIVE");
                case 22 -> enterQuota(0);
                case 23 -> {require("SAVE".equals(String.valueOf(panelGet("worldPreview"))),"save preview");worldCheck("save-preview",3,32);shot("admin23-05-draft");}
                case 24 -> button("pairSave");
                case 25 -> {require(get("inlineBudget")==null, "saved panel still open");social("save-confirm",4,32,"ACTIVE");}
                case 26 -> require(get("inlineBudget")==null, "saved panel reopened");
                case 27 -> {social("saved",4,32,"ACTIVE");shot("admin23-06-saved");}
                case 28 -> enterQuota(3);
                case 29 -> {require((boolean)panelGet("details"),"custom expanded");worldCheck("custom",4,32);shot("admin23-19-details");style(false);}
                case 30 -> {shot("admin23-25-classic");button("CALLS");}
                case 31 -> {require("CUSTOM".equals(String.valueOf(panelGet("preset"))) && !(boolean)panelGet("review") && "CALLS".equals(String.valueOf(panelGet("field"))),"inline manual");style(true);}
                case 32 -> button("+10");
                case 33 -> {require((int)panelGet("draft")==42 && "CALLS".equals(String.valueOf(panelGet("field"))),"manual draft");frequency(2);}
                case 34 -> {require((int)panelGet("draft")==42 && "CALLS".equals(String.valueOf(panelGet("field"))) && !(boolean)panelGet("review"),"manual lost");social("manual-keep",4,32,"DAILY");shot("admin23-32-manual");frequency(3);}
                case 35 -> {require((int)panelGet("draft")==42 && "CALLS".equals(String.valueOf(panelGet("field"))) && !(boolean)panelGet("review"),"manual draft changed");}
                case 36 -> button("unlimited");
                case 37 -> button("review");
                case 38 -> {require((boolean)panelGet("review") && (int)panelGet("draft")==-1,"unlimited review");worldCheck("unlimited-preview",4,32);shot("admin23-21-unlimited");style(false);}
                case 39 -> shot("admin23-26-classic");
                case 40 -> button("cancel");
                case 41 -> {worldCheck("unlimited-cancel",4,32);style(true);}
                case 42 -> {require(panelGet("field")==null && panelGet("worldPreview")==null && (boolean)panelGet("details") && PhoneOverlay.getCurrentPage()==worldPage,"expanded cancel");shot("admin23-33-expanded");frequency(2);}
                case 43 -> {social("expanded-frequency",4,32,"DAILY");frequency(3);}
                case 44 -> {social("expanded-frequency-reset",4,32,"ACTIVE");enterQuota(2);}
                case 45 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"expanded active preview");button("cancel");}
                case 46 -> {require(panelGet("field")==null && panelGet("worldPreview")==null && (boolean)panelGet("details"),"expanded cancel return");worldCheck("expanded-cancel",4,32);enterQuota(1);}
                case 47 -> {require("DAILY".equals(String.valueOf(panelGet("worldPreview"))),"expanded daily preview");require(worldPage.onBackPressed() && PhoneOverlay.getCurrentPage()==worldPage,"expanded back not consumed");}
                case 48 -> {require(panelGet("field")==null && panelGet("worldPreview")==null && (boolean)panelGet("details"),"expanded back return");worldCheck("expanded-back",4,32);shot("admin23-34-expanded-back");}
                case 49 -> enterQuota(2);
                case 50 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"world revoke preview");wait=server.submit(()->rights(false));}
                case 51 -> button("pairSave");
                case 52 -> {require(panelGet("snapshot")==null && text("FORBIDDEN").equals(panelGet("notice")),"world forbidden");shot("admin23-20-denied");wait=server.submit(()->{check("world-denied",4,32,"ACTIVE");rights(true);});}
                case 53 -> {leaveQuota();style(true);}
                case 54 -> frequency(2);
                case 55 -> social("direct-reset",4,32,"DAILY");
                case 56 -> open(false);
                case 57 -> {budget("initial-pair",4,32,true);shot("admin23-07-budget");style(false);}
                case 58 -> {shot("admin23-08-classic");style(true);}
                case 59 -> {var s=(com.huhutalk.network.GroupBudgetPayloads.Snapshot)get("snapshot"); require(s.model()!=null && s.model().configured() && s.model().editable() && s.model().funding().name().equals("SOLE") && s.model().limit()==50 && s.model().used()==0, "isolated editable SOLE group required");}
                case 60 -> selectGroup(2);
                case 61 -> {require("GROUP".equals(String.valueOf(panelGet("field"))) && (int)panelGet("draft")==100 && (boolean)panelGet("review"), "group active review"); budget("group-review",4,32,true); shot("admin23-22-group-review");}
                case 62 -> button("cancel");
                case 63 -> budget("group-cancel",4,32,true);
                case 64 -> selectGroup(0);
                case 65 -> require("GROUP".equals(String.valueOf(panelGet("field"))) && (int)panelGet("draft")==20 && (boolean)panelGet("review"), "group save review");
                case 66 -> button("save");
                case 67 -> {var s=(com.huhutalk.network.GroupBudgetPayloads.Snapshot)get("snapshot"); require(s.model()!=null && s.model().limit()==20 && s.model().funding().name().equals("SOLE") && s.model().used()==0 && s.events()==4 && s.calls()==32, "group saved"); wait=server.submit(()->check("group-saved",4,32,"DAILY")); shot("admin23-23-group-saved");}
                case 68 -> selectGroup(1);
                case 69 -> require("GROUP".equals(String.valueOf(panelGet("field"))) && (int)panelGet("draft")==50 && (boolean)panelGet("review"), "group restore review");
                case 70 -> button("save");
                case 71 -> {budget("group-restored",4,32,true);shot("admin23-24-restored");}
                case 72 -> select(2);
                case 73 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"active preview");budget("preview",4,32,true);shot("admin23-09-raise");}
                case 74 -> button("cancel");
                case 75 -> {require(panelGet("worldPreview")==null,"cancel");budget("cancelled",4,32,true);shot("admin23-10-cancel");}
                case 76 -> select(2);
                case 77 -> button("pairSave");
                case 78 -> {budget("ACTIVE",16,160,true);shot("admin23-11-active");}
                case 79 -> select(1);
                case 80 -> button("pairSave");
                case 81 -> {budget("DAILY",8,80,true);shot("admin23-12-daily");}
                case 82 -> select(0);
                case 83 -> button("pairSave");
                case 84 -> {budget("SAVE",4,32,true);shot("admin23-13-save");}
                case 85 -> select(3);
                case 86 -> {shot("admin23-14-details");button("EVENTS");}
                case 87 -> button("CUSTOM");
                case 88 -> button("+10");
                case 89 -> button("review");
                case 90 -> {budget("custom-preview",4,32,true);shot("admin23-15-custom");}
                case 91 -> button("save");
                case 92 -> {budget("custom-only",14,32,true);shot("admin23-16-result");}
                case 93 -> select(2);
                case 94 -> {require("ACTIVE".equals(String.valueOf(panelGet("worldPreview"))),"revoke preview");wait=server.submit(()->rights(false));}
                case 95 -> button("pairSave");
                case 96 -> {
                    require(get("snapshot")==null && text("FORBIDDEN").equals(get("notice")),"expected forbidden");
                    shot("admin23-17-denied");wait=server.submit(()->check("denied",14,32,"DAILY"));
                }
                case 97 -> open(false);
                case 98 -> {budget("ordinary",14,32,false);shot("admin23-18-ordinary");}
                case 99 -> open(true);
                case 100 -> openQuotaDetails();
                case 101 -> {var s=(com.huhutalk.network.GroupBudgetPayloads.Snapshot)panelGet("snapshot"); require(s!=null && !s.admin() && s.model()==null && s.events()==14 && s.calls()==32, "ordinary inline quota"); wait=server.submit(()->check("ordinary-inline",14,32,"DAILY")); shot("admin23-27-readonly");}
                case 102 -> leaveQuota();
                case 103 -> wait=restore();
                case 104 -> {note("PASS");close();return true;}
                default -> throw new IllegalStateException("phase");
            }
            phase++;due=System.nanoTime()+450_000_000L;
            return false;
        }
    }


    void close() {
        if (rhythm39 != null) rhythm39.restore();
        if (updates33 != null) updates33.restore();
        if (palette24 != null) palette24.restore();
        if (admin!=null) {
            try { admin.outingRestore(); if(admin.spaceOpen) { PhoneOverlay.popPage(); admin.spaceOpen=false; } }
            catch (Exception e) { throw new IllegalStateException("restore outing probe",e); }
            admin.restore();
        }
        try {
            restorePose();
            if (worldPage != null && PhoneOverlay.getCurrentPage() == worldPage) PhoneOverlay.popPage();
            worldPage = null;
            quotaParent = null;
            worldStage = -1;
            if (galleryPushed && PhoneOverlay.getCurrentPage() instanceof GalleryViewerPage) PhoneOverlay.popPage();
            if (galleryPushed && PhoneOverlay.getCurrentPage() == gallery) PhoneOverlay.popPage();
            galleryPushed = false;
            if (pushed && PhoneOverlay.getCurrentPage() == camera) {
                if (camera.isSelfieMode()) PhoneOverlay.toggleCameraFacing();
                if (camera.cameraOrientation() != PhotoOrientation.PORTRAIT) PhoneOverlay.toggleCameraOrientation();
                PhoneOverlay.popPage();
            }
            pushed = false;
            if (language != null) { try { style(modern); } finally { language(language); language = null; } }
        } catch (Exception e) { throw new IllegalStateException("restore camera visual", e); }
        finally {
            if (originalUiAnimation != null) {
                boolean original = originalUiAnimation;
                originalUiAnimation = null;
                HuhuTalkClientSettings.setUiAnimation(original);
            }
        }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
}
