package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.chat.PlayerImageMessageClient;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import java.awt.image.BufferedImage;
import com.mojang.blaze3d.pipeline.RenderTarget;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.CameraType;
import net.minecraft.client.Screenshot;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

/** Exercises the real player chat gallery and camera on two isolated clients. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidSharedImageAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-image";
    private static final List<String> trace = new ArrayList<>();
    private static long started, frames, frameAt;
    private static int phase;
    private static String role, galleryHash, cameraHash;
    private static UUID self, peer;
    private static Object connection;
    private static ChatPage page;
    private static boolean finished, galleryOk, cameraOk, bobOk;
    private static byte[] fixture, shot;
    private static final String FIXTURE = "acceptance-generated.png";
    private static final int GALLERY_RGB = 0xF42D97;
    private static final int GALLERY_ABGR = 0x972DF4;

    private NoMaidSharedImageAcceptanceDriver() {}
    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) && !finished) frames++;
    }
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < 180_000_000_000L, "timeout phase=" + phase);
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require("Alice".equals(role) || "Bob".equals(role), "invalid role");
                require(System.getProperty("huhutalk.playerChatSmokeOutput") != null, "missing output");
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition");
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) { require(connection == null, "disconnected"); return; }
            if (self == null) {
                require(mc.player.getGameProfile().getName().equals("Huhu" + role), "identity mismatch");
                self = mc.player.getUUID(); connection = mc.getConnection();
                mc.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                mc.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                mc.options.setCameraType(CameraType.FIRST_PERSON);
                trace.add("connected " + role + " " + self + "; maid absent; standard phone equipped");
            }
            require(connection == mc.getConnection() && self.equals(mc.player.getUUID()), "connection changed");
            if (peer == null) {
                String name = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                var info = mc.getConnection().getOnlinePlayers().stream().filter(p -> p.getProfile().getName().equals(name)).findFirst();
                if (info.isEmpty()) return;
                peer = info.get().getProfile().getId(); require(!peer.equals(self), "peer is self");
            }
            if (page == null) {
                if (mc.screen != null || !PhoneOverlay.isVisible() || !PhoneOverlay.isModelScreen() || !PhoneOverlay.hasModelScreen() || !ready()) return;
                page = new ChatPage(peer, role.equals("Alice") ? "HuhuBob" : "HuhuAlice");
                PhoneOverlay.pushPage(page); frameAt = frames; return;
            }
            if (PhoneOverlay.getCurrentPage() != page || !ready()) return;
            if (role.equals("Alice")) alice(); else bob();
        } catch (Throwable e) { trace.add("failure phase=" + phase + " " + e); finish(mc, e.toString()); }
    }
    private static Path output() { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); }
    private static Path signal(String name) { return output().getParent().resolve(name); }
    private static boolean galleryDrawn(int icon) throws Exception {
        return (int) field(page, "extPanelIcon") == icon && (int) field(page, "drawnPanelIcon") == icon
                && field(page, "panelTween") == null
                && field(page, "drawnPanelHeight").equals(call(page, "targetPanelHeight"));
    }

    private static void alice() throws Exception {
        List<PlayerImageMessage> messages = PlayerImageMessageClient.messages(peer);
        if (phase == 0) {
            if (!Files.exists(signal("image-bob-ready.signal"))) return;
            Files.createDirectories(PhotoLibrary.photoDir());
            BufferedImage image = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, GALLERY_RGB);
            Path path = PhotoLibrary.photoDir().resolve(FIXTURE); require(ImageIO.write(image, "png", path.toFile()), "PNG writer unavailable");
            fixture = Files.readAllBytes(path); galleryHash = VoiceUploadProtocol.sha256Hex(fixture);
            clickIcon(2); require((int) field(page, "extPanelIcon") == 2, "gallery did not open"); next();
        } else if (phase == 1) {
            if (!galleryDrawn(2)) return;
            List<?> items = (List<?>) call(page, "galleryDisplayItems"); int index = items.indexOf(FIXTURE);
            require(index == 0, "generated PNG is not first gallery item: " + items);
            int size = (int) call(page, "galleryItemSize");
            double x = PhoneText.px(12) - (int) field(page, "galleryScrollOffset") + size / 2.0;
            double y = layout("panelTop") + PhoneText.px(6) + size / 2.0;
            var hit = ChatPage.class.getDeclaredMethod("hitGalleryItem", double.class, double.class);
            hit.setAccessible(true);
            require(x >= 0 && x < PhoneOverlay.getPhoneWidth() && y < layout("extBarTop")
                    && FIXTURE.equals(hit.invoke(page, x, y)), "generated PNG center did not hit gallery item");
            click(x, y, "select generated PNG");
            require(FIXTURE.equals(field(page, "selectedImageKey")) && Arrays.equals(fixture, (byte[]) field(page, "selectedImageBytes")), "gallery selection mismatch");
            send(); next();
        } else if (phase == 2) {
            if (messages.size() < 1) return;
            require(messages.size() == 1 && messages.get(0).sender().equals(self) && messages.get(0).contentHash().equals(galleryHash), "gallery commit mismatch " + messages);
            if ((int) field(page, "extPanelIcon") == 2) {
                clickIcon(2);
                frameAt = frames;
                return;
            }
            if (!galleryDrawn(-1)) return;
            Path bobBounds = signal("image-bob-size.signal");
            if (!Files.exists(bobBounds)) return;
            String dimensions = imageBounds();
            if (dimensions == null) return;
            require(dimensions.equals(Files.readString(bobBounds)), "sender and receiver image bounds differ: " + dimensions + " vs " + Files.readString(bobBounds));
            trace.add("rendered rectangular attachment at matching bounds " + dimensions);
            galleryOk = true; trace.add("gallery committed " + messages.get(0));
            clickIcon(3); require(page.isCameraMode(), "camera button did not open camera"); next();
        } else if (phase == 3) {
            require(PhoneOverlay.isModelScreen() && PhoneOverlay.hasModelScreen(), "held screen missing");
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS); PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE); next();
        } else if (phase == 4) {
            shot = (byte[]) field(page, "cameraShot"); if (shot == null) return;
            cameraHash = VoiceUploadProtocol.sha256Hex(PhotoLibrary.downscalePng(shot, 512)); require(!cameraHash.equals(galleryHash), "camera equals gallery");
            PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_PRESS); PhoneOverlay.onPhoneSideButton(true, GLFW.GLFW_RELEASE);
            require(!page.isCameraMode() && Arrays.equals(shot, (byte[]) field(page, "selectedImageBytes")), "camera confirmation failed");
            send(); next();
        } else if (phase == 5) {
            if (messages.size() < 2) return;
            require(messages.size() == 2 && messages.get(1).sender().equals(self) && messages.get(1).contentHash().equals(cameraHash), "camera commit mismatch " + messages);
            cameraOk = true; trace.add("camera committed " + messages.get(1)); next();
        } else if (phase == 6 && Files.exists(signal("image-bob-done.signal"))) {
            finish(Minecraft.getInstance(), "both images committed through chat UI");
        }
    }
    private static void bob() throws Exception {
        if (phase == 0) { Files.createDirectories(signal("image-bob-ready.signal").getParent()); Files.writeString(signal("image-bob-ready.signal"), "chat ready\n"); next(); return; }
        List<PlayerImageMessage> messages = PlayerImageMessageClient.messages(peer);
        if (phase == 1 && !Files.exists(signal("image-bob-size.signal"))) {
            String dimensions = imageBounds();
            if (dimensions == null) return;
            trace.add("received image bounds " + dimensions);
            Files.writeString(signal("image-bob-size.signal"), dimensions);
        }
        if (messages.size() < 2) return;
        require(messages.size() == 2 && messages.stream().allMatch(m -> m.sender().equals(peer) && m.kind() == PlayerImageMessage.Kind.IMAGE)
            && !messages.get(0).messageId().equals(messages.get(1).messageId()) && !messages.get(0).contentHash().equals(messages.get(1).contentHash()), "metadata mismatch " + messages);
        List<?> bubbles = (List<?>) field(page, "messages");
        for (PlayerImageMessage m : messages) {
            String key = "player_" + m.messageId() + "_" + m.contentHash() + ".png";
            Path path = PhotoLibrary.chatImageDir().resolve(key); if (!Files.isRegularFile(path)) return;
            byte[] bytes = Files.readAllBytes(path);
            require(bytes.length == m.byteSize() && VoiceUploadProtocol.sha256Hex(bytes).equals(m.contentHash()), "received bytes mismatch");
            if (PhotoLibrary.getOrLoadTexture(key) == null) return;
            boolean found = false;
            for (Object bubble : bubbles) if (key.equals(call(bubble, "image")) && !(boolean) call(bubble, "isPlayer")) found = true;
            if (!found) return;
        }
        if (phase == 1) { next(); return; }
        trace.add("Bob original ChatPage rendered two incoming image bubbles; metadata=" + messages + "; downloaded bytes and textures verified; frame=" + frames);
        Files.writeString(signal("image-bob-done.signal"), "verified\n");
        bobOk = true; finish(Minecraft.getInstance(), "two incoming images verified");
    }
    private static String imageBounds() throws Exception {
        var target = (RenderTarget) staticField(PhoneScreenTarget.class, "fbo");
        if (target == null) return null;
        try (var screenshot = Screenshot.takeScreenshot(target)) {
            int minX = screenshot.getWidth(), minY = screenshot.getHeight(), maxX = -1, maxY = -1;
            for (int y = 0; y < screenshot.getHeight(); y++) for (int x = 0; x < screenshot.getWidth(); x++) {
                if ((screenshot.getPixelRGBA(x, y) & 0xFFFFFF) != GALLERY_ABGR) continue;
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
            }
            if (maxX < 0) return null;
            int width = maxX - minX + 1, height = maxY - minY + 1;
            require(width == height && width > 4, "expected sender's square image bounds, got " + width + "x" + height);
            return width + "x" + height;
        }
    }
    private static void clickIcon(int index) throws Exception {
        int count = ((Object[]) staticField(ChatPage.class, "BOTTOM_ICONS")).length;
        double x = (PhoneOverlay.getPhoneWidth() / count) * (index + .5);
        click(x, (layout("extBarTop") + PhoneOverlay.getPhoneHeight()) / 2.0, "icon " + index);
    }
    private static void send() throws Exception { click(layout("sendX") + 1, layout("sendY") + 1, "send"); }
    private static void click(double x, double y, String label) {
        trace.add(label + " x=" + x + " y=" + y);
        y += PhoneOverlay.getStatusBarHeight();
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }
    private static int layout(String name) throws Exception { var m = ChatPage.class.getDeclaredMethod(name, int.class); m.setAccessible(true); return (int) m.invoke(page, 0); }
    private static Object call(Object obj, String name) throws Exception { var m = obj.getClass().getDeclaredMethod(name); m.setAccessible(true); return m.invoke(obj); }
    private static Object field(Object obj, String name) throws Exception { var f = obj.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(obj); }
    private static Object staticField(Class<?> type, String name) throws Exception { var f = type.getDeclaredField(name); f.setAccessible(true); return f.get(null); }
    private static boolean ready() throws Exception { return frames > frameAt && staticField(PhoneOverlay.class, "transTween") == null && !(boolean) staticField(PhoneOverlay.class, "launchActive") && staticField(PhoneOverlay.class, "containerAnim").toString().equals("IDLE"); }
    private static void next() { phase++; frameAt = frames; }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Files.createDirectories(output()); var gson = new GsonBuilder().setPrettyPrinting().create();
            Map<String, Boolean> outcomes = "Alice".equals(role) ? Map.of("alice-gallery-image", galleryOk, "alice-camera-image", cameraOk) : Map.of("bob-shared-images", bobOk);
            Map<String, Object> checks = new LinkedHashMap<>();
            for (var entry : outcomes.entrySet()) {
                String file = entry.getKey() + ".json";
                Files.writeString(output().resolve(file), gson.toJson(Map.of("ok", entry.getValue(), "reason", reason, "trace", trace)));
                checks.put(entry.getKey(), Map.of("status", entry.getValue() ? "passed" : "failed", "evidence", List.of(file)));
            }
            Files.writeString(output().resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Exception e) { System.err.println("Image acceptance receipt failed: " + e); } finally { mc.stop(); }
    }
}
