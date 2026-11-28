package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.client.voice.PlayerCallPcmDevice;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import net.neoforged.neoforge.network.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.pages.ChatPage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.lwjgl.glfw.GLFW;

/** Real two-client fixture; all media travels through the normal client and server paths. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerLiveMediaAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-live-media";
    private static final List<String> trace = new ArrayList<>();
    private static String role;
    private static UUID peer, call;
    private static long phaseAt, generation, videoSequence;
    private static int phase;
    private static boolean finished, live, facing, pcm, released;
    private static long renderFloor = -1;
    private static Object floorPixels;
    private static int floorInstalls;
    private static boolean renderedFloor;
    private static VideoCallPage suspendedPage;
    private static boolean resumed;
    private static final int[] CADENCE_STEPS = {15, 30, 60, 0};
    private static int cadenceStep;
    private static long cadenceReadyAt, outboundAtStart;
    private static boolean cadenceMeasured;
    private static long measureFrom;
    private static Object measuredPixels;
    private static int installedFrames;
    private NoMaidPlayerLiveMediaAcceptanceDriver() {}

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require("Alice".equals(role) || "Bob".equals(role), "invalid role");
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition");
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) return;
            require(mc.player.getGameProfile().getName().equals("Huhu" + role), "identity mismatch");
            if (peer == null) {
                String name = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                var info = mc.getConnection().getOnlinePlayers().stream().filter(p -> p.getProfile().getName().equals(name)).findFirst();
                if (info.isEmpty()) return;
                peer = info.get().getProfile().getId();
                mc.options.fov().set(100);
                HuhuTalkClientSettings.setRealisticVideoCall(true);
                HuhuTalkClientSettings.setVideoCallFps(0);
                signal(role + "-ready", "ready");
                phaseAt = System.nanoTime();
                trace.add("ready peer=" + peer + " fov=" + mc.options.fov().get());
            }
            require(System.nanoTime() - phaseAt < 60_000_000_000L, "phase timeout=" + phase);
            PlayerCallState s = PlayerCallClient.snapshot();
            if (phase == 0 && role.equals("Alice") && exists("Bob-ready") && mc.screen == null) {
                if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                PhoneOverlay.pushPage(new ChatPage(peer, "HuhuBob")); next("chat opened");
            } else if (phase == 1 && role.equals("Alice") && ready()) {
                dialTool(3);
                var request = PlayerCallClient.pending();
                if (request != null && request.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL) {
                    require(PhoneOverlay.getCurrentPage() instanceof ChatPage, "dial opened a page before acceptance");
                    next("video dial clicked in chat");
                }
            } else if (role.equals("Bob") && phase == 0 && s != null && s.kind() == PlayerCallState.Kind.VIDEO
                    && s.phase() == PlayerCallState.Phase.RINGING && mc.screen == null) {
                if (!PhoneOverlay.isVisible()) { PhoneOverlay.toggle(); return; }
                if (!ready() || !s.callId().equals(field(VoiceCallHud.class, "identity"))
                        || System.nanoTime() - number(VoiceCallHud.class, "started") < 250_000_000L) return;
                call = s.callId();
                clickIncoming(true); phase = 2; phaseAt = System.nanoTime(); trace.add("accepted " + call);
            }
            if (phase == 2 && role.equals("Alice") && suspendedPage != null && !resumed
                    && PhoneOverlay.getCurrentPage() instanceof ChatPage && ready()) {
                require(s != null && call.equals(s.callId()) && s.phase() == PlayerCallState.Phase.CONNECTED
                        && generation == PlayerCallMediaClient.generation(), "back ended or replaced the call");
                if (!(boolean) field(VoiceCallHud.class, "suspendedRendered")) return;
                click(PhoneOverlay.getPhoneWidth() / 2.0, PhoneStatusBanner.margin() + PhoneStatusBanner.height() / 2.0);
                require(PhoneOverlay.getCurrentPage() == suspendedPage, "banner did not restore the same video page");
                resumed = true;
                trace.add("back and banner restored the same connected call, generation and video page");
                return;
            }
            if (phase == 2 && s != null && s.kind() == PlayerCallState.Kind.VIDEO && s.phase() == PlayerCallState.Phase.CONNECTED
                    && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page && ready() && mc.screen == null) {
                if (call == null) call = s.callId();
                require(call.equals(s.callId()), "call mismatch");
                generation = PlayerCallMediaClient.generation();
                if (!live) return;
                if (role.equals("Alice") && suspendedPage == null) {
                    suspendedPage = page;
                    click(com.huhutalk.api.phone.ui.PhoneText.px(5),
                            PhoneOverlay.getStatusBarHeight() + com.huhutalk.api.phone.ui.PhoneText.px(5));
                    require(PhoneOverlay.getCurrentPage() instanceof ChatPage, "back did not return to chat");
                    return;
                }
                if (!sampleCadences()) return;
                HuhuTalkClientSettings.setVideoCallFps(30);
                videoSequence = number(PlayerCallMediaClient.class, "videoIn");
                signal(role + "-live", call.toString()); next("live page call=" + call + " generation=" + generation + " videoIn=" + videoSequence);
            }
            if (phase == 3 && exists(other() + "-live")) {
                require(Files.readString(path(other() + "-live")).equals(call.toString()), "different call IDs");
                if (role.equals("Alice")) { cameraClick(); long floor = number(PlayerCallMediaClient.class, "videoOut"); require(PlayerCallVideoCapture.isRear(), "camera did not switch"); signal("alice-rear", Long.toString(floor)); trace.add("Alice rear videoOut floor=" + floor); }
                next("both live; Alice switching");
            }
            if (phase == 4 && role.equals("Bob") && exists("alice-rear")) {
                require(!PlayerCallVideoCapture.isRear(), "Alice changed Bob facing");
                if (!renderedAfterFloor("alice-rear")) return;
                resetRenderFloor(); signal("bob-saw-alice-rear", "ok"); next("Alice rear received, Bob still front");
            } else if (phase == 4 && role.equals("Alice") && exists("bob-saw-alice-rear")) {
                cameraClick(); long floor = number(PlayerCallMediaClient.class, "videoOut"); require(!PlayerCallVideoCapture.isRear(), "camera did not return front");
                signal("alice-front", Long.toString(floor)); trace.add("Alice front videoOut floor=" + floor); next("Alice back to front");
            }
            if (phase == 5 && role.equals("Bob") && exists("alice-front")) {
                if (!renderedAfterFloor("alice-front")) return;
                resetRenderFloor();
                cameraClick(); long floor = number(PlayerCallMediaClient.class, "videoOut"); require(PlayerCallVideoCapture.isRear(), "camera did not switch"); signal("bob-rear", Long.toString(floor)); trace.add("Bob rear videoOut floor=" + floor); next("Bob rear");
            } else if (phase == 5 && role.equals("Alice") && exists("bob-rear")) {
                require(!PlayerCallVideoCapture.isRear(), "Bob changed Alice facing");
                if (!renderedAfterFloor("bob-rear")) return;
                resetRenderFloor(); signal("alice-saw-bob-rear", "ok"); next("Bob rear received, Alice still front");
            }
            if (phase == 6 && role.equals("Bob") && exists("alice-saw-bob-rear")) {
                cameraClick(); long floor = number(PlayerCallMediaClient.class, "videoOut"); require(!PlayerCallVideoCapture.isRear(), "camera did not return front");
                facing = true; signal("bob-front", Long.toString(floor)); trace.add("Bob front videoOut floor=" + floor); next("Bob back to front");
            } else if (phase == 6 && role.equals("Alice") && exists("bob-front")) {
                if (!renderedAfterFloor("bob-front")) return;
                resetRenderFloor(); facing = true;
                boolean before = PlayerCallMediaClient.isMuted(); muteClick(); require(PlayerCallMediaClient.isMuted() != before, "mute click failed");
                muteClick(); require(PlayerCallMediaClient.isMuted() == before, "unmute click failed");
                signal("alice-facing-done", "ok"); next("camera and mute controls verified");
            }
            if (phase == 7 && role.equals("Bob") && exists("alice-facing-done")) {
                videoSequence = number(PlayerCallMediaClient.class, "videoIn"); signal("bob-pcm-ready", Long.toString(number(PlayerCallMediaClient.class, "audioIn"))); next("PCM ready");
            } else if (phase == 7 && role.equals("Alice") && exists("bob-pcm-ready")) {
                injectPcm(); signal("alice-pcm-sent", "sent"); next("fixed PCM sent through client transport");
            }
            if (phase == 8 && role.equals("Bob") && exists("alice-pcm-sent")) {
                long baseline = Long.parseLong(Files.readString(path("bob-pcm-ready")));
                long received = number(PlayerCallMediaClient.class, "audioIn");
                if (received != Long.MAX_VALUE) return;
                pcm = true; trace.add("audio callback sequence=" + received + " baseline=" + baseline + " output failure=" + PlayerCallMediaClient.failure(PlayerCallPcmDevice.Direction.OUTPUT) + "; forwarding observed, playback not verified");
                signal("bob-pcm-received", "ok"); next("audio received");
            } else if (phase == 8 && role.equals("Alice")) {
                if (exists("bob-pcm-received")) {
                    require(PlayerCallClient.hangup(), "hangup failed"); next("hangup requested");
                } else injectPcm();
            }
            if (phase == 9 && s != null && call.equals(s.callId()) && s.phase() == PlayerCallState.Phase.ENDED
                    && PlayerCallMediaClient.generation() != generation && PlayerCallRemoteVideoTexture.location(call) == null
                    && field(PlayerCallVideoCapture.class, "target") == null && field(PlayerCallVideoCapture.class, "selfieTarget") == null) {
                released = true; signal(role + "-released", "ok"); next("ended and media resources released");
            }
            if (phase == 10 && exists(other() + "-released")) finish(mc, "completed");
        } catch (Throwable e) { trace.add("failure phase=" + phase + " " + e); finish(mc, e.toString()); }
    }
    private static boolean sampleCadences() throws Exception {
        if (cadenceStep == CADENCE_STEPS.length) return true;
        int step = CADENCE_STEPS[cadenceStep];
        boolean changing = role.equals("Alice");
        int fps = changing ? step : 0;
        String stage = "-cadence-" + step;
        long now = System.nanoTime();
        if (cadenceReadyAt == 0) {
            HuhuTalkClientSettings.setVideoCallFps(fps);
            signal(role + stage + "-ready", "ready");
            cadenceReadyAt = now;
        }
        if (!exists(other() + stage + "-ready") || now - cadenceReadyAt < 800_000_000L) return false;
        if (!cadenceMeasured) {
            if (measureFrom == 0) {
                measureFrom = now;
                outboundAtStart = number(PlayerCallMediaClient.class, "videoOut");
                return false;
            }
            if (now - measureFrom < 4_000_000_000L) return false;
            long outbound = number(PlayerCallMediaClient.class, "videoOut") - outboundAtStart;
            double seconds = (now - measureFrom) / 1e9;
            require(outbound > 0 && installedFrames > 0, "missing video during FPS sample " + fps);
            require(fps == 0 || installedFrames <= fps * seconds + 2, "display exceeded local cadence setting " + fps);
            if (step == 15) require(changing ? outbound > 18 * seconds : installedFrames > 18 * seconds,
                    "Alice's 15 FPS setting unexpectedly limited Alice's outgoing video");
            trace.add(String.format(Locale.ROOT,
                    "Alice setting %s / local %s: sent %.2f fps, displayed %.2f fps (%d received frames in %.2f s)",
                    step == 0 ? "unlimited" : Integer.toString(step),
                    fps == 0 ? "unlimited" : Integer.toString(fps), outbound / seconds, installedFrames / seconds,
                    installedFrames, seconds));
            cadenceMeasured = true;
            signal(role + stage + "-measured", "measured");
        }
        if (!exists(other() + stage + "-measured")) return false;
        cadenceStep++;
        cadenceReadyAt = measureFrom = 0;
        measuredPixels = null;
        installedFrames = 0;
        cadenceMeasured = false;
        return cadenceStep == CADENCE_STEPS.length;
    }
    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished || call == null) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (mc.screen != null || !PhoneOverlay.isVisible() || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage) || !ready()) return;
            if ((!live || renderFloor >= 0) && !validTexture(mc)) return;
            if (phase == 2 && measureFrom != 0 && !cadenceMeasured) {
                var location = PlayerCallRemoteVideoTexture.location(call);
                if (location != null && mc.getTextureManager().getTexture(location) instanceof DynamicTexture texture) {
                    Object pixels = texture.getPixels();
                    if (pixels != null && pixels != measuredPixels) {
                        measuredPixels = pixels;
                        installedFrames++;
                    }
                }
            }
            if (phase == 2 && !live) {
                Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput"));
                Files.createDirectories(dir);
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    require(image != null, "main render target screenshot unavailable");
                    image.writeToFile(dir.resolve(role.toLowerCase(Locale.ROOT) + "-live-video.png"));
                }
                live = true;
                trace.add("visible call page and main target captured in RenderFrameEvent.Post");
            }
            if (renderFloor >= 0 && number(PlayerCallMediaClient.class, "videoIn") >= renderFloor) {
                var location = PlayerCallRemoteVideoTexture.location(call);
                var texture = (DynamicTexture) mc.getTextureManager().getTexture(location);
                Object pixels = texture.getPixels();
                if (pixels != floorPixels) {
                    floorPixels = pixels;
                    // The transport, decode and upload stages each retain at most one older frame.
                    if (++floorInstalls >= 4) {
                        renderedFloor = true;
                        trace.add("rendered new texture frames past switch floor=" + renderFloor);
                    }
                }
            }
        } catch (Throwable e) { trace.add("render failure phase=" + phase + " " + e); finish(mc, e.toString()); }
    }
    private static boolean renderedAfterFloor(String signalName) throws Exception {
        if (renderFloor < 0) {
            renderFloor = Long.parseLong(Files.readString(path(signalName)));
            trace.add("waiting for remote videoOut floor=" + renderFloor);
        }
        return renderedFloor;
    }
    private static void resetRenderFloor() { renderFloor = -1; floorPixels = null; floorInstalls = 0; renderedFloor = false; }
    private static boolean validTexture(Minecraft mc) throws Exception {
        var location = PlayerCallRemoteVideoTexture.location(call);
        if (location == null) return false;
        var texture = mc.getTextureManager().getTexture(location);
        if (!(texture instanceof DynamicTexture dynamic) || dynamic.getPixels() == null) return false;
        var image = dynamic.getPixels(); int w = image.getWidth(), h = image.getHeight();
        int first = image.getPixelRGBA(0, 0), different = 0, nonblack = 0;
        for (int y = 0; y < h; y += 4) for (int x = 0; x < w; x += 4) {
            int pixel = image.getPixelRGBA(x, y); if (pixel != first) different++; if ((pixel & 0xffffff) != 0) nonblack++;
        }
        if (w >= h || different == 0 || nonblack == 0) return false;
        if (!live) trace.add("texture=" + location + " actual=" + w + "x" + h + " distinctSamples=" + different + " nonblackSamples=" + nonblack + " fov=" + mc.options.fov().get());
        return true;
    }
    private static void injectPcm() {
        byte[] frame = new byte[PlayerCallPcmDevice.FRAME_BYTES];
        for (int i = 0; i < frame.length; i += 2) { short sample = (short) (Math.sin(i * Math.PI * 440 / 16000) * 10000); frame[i] = (byte) sample; frame[i + 1] = (byte) (sample >> 8); }
        PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(new PlayerCallMediaFrame(call, peer,
                PlayerCallMediaFrame.Kind.AUDIO, Long.MAX_VALUE, 0, 1, frame)));
    }
    private static Object field(Class<?> type, String name) throws Exception { return field(type, null, name); }
    private static Object field(Class<?> type, Object target, String name) throws Exception { Field f = type.getDeclaredField(name); f.setAccessible(true); return f.get(target); }
    private static long number(Class<?> type, String name) throws Exception { return (long) field(type, name); }
    private static String other() { return role.equals("Alice") ? "Bob" : "Alice"; }
    private static Path path(String name) { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")).getParent().resolve("live-" + name + ".signal"); }
    private static boolean exists(String name) { return Files.exists(path(name)); }
    private static void signal(String name, String value) throws Exception { Files.createDirectories(path(name).getParent()); Files.writeString(path(name), value); }
    private static boolean ready() throws Exception {
        for (String name : List.of("transTween", "launchActive", "containerAnim")) {
            Object v = field(PhoneOverlay.class, name);
            if (name.equals("transTween") && v != null || name.equals("launchActive") && (boolean) v || name.equals("containerAnim") && !v.toString().equals("IDLE")) return false;
        }
        return true;
    }
    private static int contentTop() throws Exception { var m = PhonePage.class.getDeclaredMethod("contentTop"); m.setAccessible(true); return PhoneOverlay.getStatusBarHeight() + (int) m.invoke(PhoneOverlay.getCurrentPage()); }
    private static int contentHeight() throws Exception { var m = PhonePage.class.getDeclaredMethod("contentViewHeight"); m.setAccessible(true); return (int) m.invoke(PhoneOverlay.getCurrentPage()); }
    private static int videoInt(String name, Class<?>[] types, Object... args) throws Exception {
        return (int) invoke(PhoneOverlay.getCurrentPage(), name, types, args);
    }
    private static void videoButton(int column) throws Exception {
        int margin = videoInt("px", new Class<?>[]{int.class}, 8);
        int columns = videoInt("controlCount", new Class<?>[0]);
        int width = Math.max(1, (PhoneOverlay.getPhoneWidth() - 2 * margin) / columns);
        int height = videoInt("buttonHeight", new Class<?>[0]);
        int top = videoInt("buttonTop", new Class<?>[]{int.class}, contentHeight());
        click(margin + column * width + Math.max(1, width - videoInt("px", new Class<?>[]{int.class}, 4)) / 2.0, contentTop() + top + height / 2.0);
    }
    private static Object field(Object object, String name) throws Exception {
        Field f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private static Object invoke(Object object, String name, Class<?>[] types, Object... args) throws Exception {
        var m = object.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(object, args);
    }
    private static void dialTool(int tool) throws Exception {
        ChatPage page = (ChatPage) PhoneOverlay.getCurrentPage();
        if (!(boolean) field(page, "bottomPanelOpen") || (int) field(page, "extPanelIcon") != 4) {
            int slot = Math.max(1, PhoneOverlay.getPhoneWidth() / 5);
            click(4 * slot + slot / 2.0, PhoneOverlay.getPhoneHeight() - 3.0 + PhoneOverlay.getStatusBarHeight());
            return;
        }
        int[] tools = (int[]) invoke(page, "visibleExtraTools", new Class<?>[0]);
        int index = java.util.stream.IntStream.range(0, tools.length).filter(i -> tools[i] == tool).findFirst().orElseThrow();
        Object layout = invoke(page, "extraToolLayout", new Class<?>[0]);
        int tile = (int) field(layout, "tileS"), cols = (int) field(layout, "cols");
        int x = (int) field(layout, "padX") + (index % cols) * (tile + (int) field(layout, "gap"));
        int y = (int) invoke(page, "panelTop", new Class<?>[]{int.class}, 0) + (int) field(layout, "padY")
                + (index / cols) * (int) invoke(layout, "rowStep", new Class<?>[0]);
        click(x + tile / 2.0, y + tile / 2.0 + PhoneOverlay.getStatusBarHeight());
    }
    private static void cameraClick() throws Exception {
        VideoCallPage page = (VideoCallPage) PhoneOverlay.getCurrentPage();
        if (!page.showsPlayerVideo()) { videoButton(2); return; }
        int margin = videoInt("px", new Class<?>[]{int.class}, 8);
        int viewW = Math.max(1, PhoneOverlay.getPhoneWidth() - 2 * margin);
        int viewH = Math.max(1, contentHeight() - videoInt("controlsHeight", new Class<?>[0]) - margin);
        int pipW = Math.max(1, Math.min(viewW / 4, viewH / 3)), pipH = Math.max(1, pipW * 3 / 2);
        int switchH = Math.min(pipH, videoInt("px", new Class<?>[]{int.class}, 18));
        click(viewW - pipW + pipW / 2.0, contentTop() + 2 * margin + pipH - switchH / 2.0);
    }
    private static void muteClick() throws Exception { videoButton(1); }
    private static void clickIncoming(boolean accept) throws Exception {
        double x = PhoneOverlay.getPhoneWidth() - 2 * PhoneStatusBanner.margin() - PhoneStatusBanner.button() / 2.0;
        if (accept) x -= PhoneStatusBanner.button() + PhoneStatusBanner.gap();
        click(x, (int) field(VoiceCallHud.class, "visibleY") + PhoneStatusBanner.height() / 2.0);
    }
    private static void click(double x, double y) { PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS); PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE); }
    private static void next(String text) { trace.add(text); phase++; phaseAt = System.nanoTime(); }
    private static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create(); Map<String, Boolean> results = new LinkedHashMap<>();
            String prefix = role.equals("Alice") ? "alice" : "bob";
            results.put(prefix + "-live-video", live); results.put(prefix + "-facing", facing);
            if (role.equals("Bob")) results.put("bob-pcm", pcm);
            results.put(prefix + "-released", released);
            Map<String, Object> checks = new LinkedHashMap<>();
            for (var entry : results.entrySet()) {
                String file = entry.getKey() + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", entry.getValue(), "reason", reason, "trace", trace)));
                checks.put(entry.getKey(), Map.of("status", entry.getValue() ? "passed" : "failed", "evidence",
                        entry.getKey().endsWith("-live-video") && entry.getValue()
                                ? List.of(file, prefix + "-live-video.png") : List.of(file)));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("live media receipt failed: " + e); } finally { mc.stop(); }
    }
}
