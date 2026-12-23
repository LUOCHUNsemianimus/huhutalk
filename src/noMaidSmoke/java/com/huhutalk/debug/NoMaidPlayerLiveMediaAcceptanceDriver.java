package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.client.voice.PlayerCallPcmDevice;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.huhutalk.debug.DistantCallFixtureServer.Admission;
import com.huhutalk.debug.DistantCallFixtureServer.Limits;
import com.huhutalk.debug.DistantCallFixtureServer.Probe;
import com.huhutalk.debug.DistantCallFixtureServer.Scene;
import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import net.neoforged.neoforge.network.PacketDistributor;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.pages.ChatPage;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.CameraType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.Screenshot;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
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
    private static long renderedFrames, panelClickFrame;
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
    private static int pitchStage, pitchWait;
    private static boolean resetCaptured;
    private static final long TEST_PCM_SEQUENCE = 900_000;
    private static final String LIMIT_OBSERVER = "huhutalk_distant_call_receive";
    private static DistantRun distant;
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
                // The incoming route is chosen when the first ringing snapshot arrives.
                if (role.equals("Bob")) {
                    if (mc.screen != null || !PlayerCallClient.available() || !PlayerCallMediaClient.available()) return;
                    if (!PhoneOverlay.isFloatingScreen()) {
                        PhoneOverlay.toggle();
                        return;
                    }
                    if (!NoMaidPlayerCallAcceptanceDriver.phoneReady(mc)) return;
                }
                peer = info.get().getProfile().getId();
                mc.options.fov().set(100);
                if (role.equals("Alice")) {
                    mc.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                    mc.player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                    mc.options.setCameraType(CameraType.FIRST_PERSON);
                }
                HuhuTalkClientSettings.setRealisticVideoCall(true);
                HuhuTalkClientSettings.setVideoCallFps(0);
                Path sceneDir = output().getParent().resolve("distant-call");
                if (Files.exists(sceneDir.resolve("armed.json"))) distant = new DistantRun(sceneDir);
                signal(role + "-ready", "ready");
                phaseAt = System.nanoTime();
                trace.add("ready peer=" + peer + " fov=" + mc.options.fov().get());
            }
            require(System.nanoTime() - phaseAt < 60_000_000_000L, "phase timeout=" + phase);
            PlayerCallState s = PlayerCallClient.snapshot();
            if (distant != null) {
                distant.checkServer();
                if (phase < 9 && !distant.beforeDialAndLive(mc)) return;
                if (phase == 10) {
                    if (distant.afterHangup(mc, s)) finish(mc, "completed");
                    return;
                }
            }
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
                if (!acceptIncomingVideo(s.callId())) return;
                call = s.callId();
                phase = 2; phaseAt = System.nanoTime(); trace.add("accepted " + call);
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
                    NoMaidPlayerCallAcceptanceDriver.clickControl(page, "MINIMIZE");
                    require(PhoneOverlay.getCurrentPage() instanceof ChatPage, "back did not return to chat");
                    return;
                }
                if (!sampleCadences()) return;
                if (role.equals("Alice") && pitchStage < 2) {
                    float pitch = pitchStage == 0 ? -30.0F : 30.0F;
                    mc.player.setXRot(pitch); mc.player.xRotO = pitch;
                    pitchWait++;
                    return;
                }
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
                if (distant != null) injectPcm(TEST_PCM_SEQUENCE);
            } else if (phase == 7 && role.equals("Alice") && exists("bob-pcm-ready")) {
                injectPcm(distant == null ? Long.MAX_VALUE : TEST_PCM_SEQUENCE); signal("alice-pcm-sent", "sent"); next("fixed PCM sent through client transport");
            }
            if (phase == 8 && distant != null) {
                if (distant.mediaAndLimits(mc)) {
                    if (role.equals("Alice")) require(PlayerCallClient.hangup(), "hangup failed");
                    next("distant audio confirmed and limits observations completed");
                }
            } else if (phase == 8 && role.equals("Bob") && exists("alice-pcm-sent")) {
                long baseline = Long.parseLong(Files.readString(path("bob-pcm-ready")));
                long received = number(PlayerCallMediaClient.class, "audioIn");
                if (received != Long.MAX_VALUE) return;
                pcm = true; trace.add("audio callback sequence=" + received + " baseline=" + baseline + " output failure=" + PlayerCallMediaClient.failure(PlayerCallPcmDevice.Direction.OUTPUT) + "; forwarding observed, playback not verified");
                signal("bob-pcm-received", "ok"); next("audio received");
            } else if (phase == 8 && role.equals("Alice")) {
                if (exists("bob-pcm-received")) {
                    require(PlayerCallClient.hangup(), "hangup failed"); next("hangup requested");
                } else injectPcm(Long.MAX_VALUE);
            }
            if (phase == 9 && s != null && call.equals(s.callId()) && s.phase() == PlayerCallState.Phase.ENDED
                    && PlayerCallMediaClient.generation() != generation && PlayerCallRemoteVideoTexture.location(call) == null
                    && field(PlayerCallVideoCapture.class, "target") == null && field(PlayerCallVideoCapture.class, "selfieTarget") == null) {
                released = true; signal(role + "-released", "ok"); next("ended and media resources released");
            }
            if (phase == 10 && exists(other() + "-released") && (!role.equals("Alice") || resetCaptured)) {
                if ("1".equals(System.getenv("HUHUTALK_FIXTURE_IDLE_SCREEN")) && !idleScreen(mc)) return;
                finish(mc, "completed");
            }
        } catch (Throwable e) { trace.add("failure phase=" + phase + " " + e); finish(mc, e.toString()); }
    }
    // Opt-in only, after both sides have completed the existing call and release checks.
    private static int idleStep, screenId;
    private static long idleStart, redrawBefore;
    private static boolean idleScreen(Minecraft mc) throws Exception {
        if (!role.equals("Alice")) return exists("idle-screen-complete");
        Class<?> screen = com.huhutalk.client.render.PhoneScreenTarget.class;
        var target = (com.mojang.blaze3d.pipeline.TextureTarget) field(screen, "fbo");
        long now = System.nanoTime();
        if (idleStep == 0) {
            mc.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            if (PhoneOverlay.isFloatingScreen()) PhoneOverlay.toggle();
            idleStart = now;
            idleStep++;
        } else if ((idleStep & 1) == 1) {
            long wait = idleStep == 5 ? 32_000_000_000L : 1_500_000_000L;
            if (now - idleStart < wait || PhoneOverlay.isVisible()) return false;
            trace.add("idle step=" + idleStep + " ms=" + (now - idleStart) / 1_000_000
                    + " target=" + (target != null) + " oldTextureLive="
                    + (screenId != 0 && org.lwjgl.opengl.GL11.glIsTexture(screenId)));
            if (idleStep == 3) require(target != null && target.getColorTextureId() == screenId, "short idle lost screen");
            redrawBefore = number(screen, "lastRedrawAt");
            mc.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            mc.player.setXRot(60);
            mc.player.xRotO = 60;
            idleStart = now;
            idleStep++;
        } else if (PhoneOverlay.hasModelScreen() && target != null && number(screen, "lastRedrawAt") > redrawBefore
                && now - idleStart >= 1_000_000_000L) {
            screenId = target.getColorTextureId();
            require(org.lwjgl.opengl.GL11.glIsTexture(screenId), "missing reopened texture");
            trace.add("opened step=" + idleStep + " size=" + target.width + "x" + target.height + " id=" + screenId);
            try (var pixels = Screenshot.takeScreenshot(target)) {
                pixels.writeToFile(output().resolve("screen-" + idleStep + ".png"));
            }
            if (idleStep == 6) {
                signal("idle-screen-complete", "ok");
                return true;
            }
            mc.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            idleStart = now;
            idleStep++;
        }
        return false;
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
            int sendLimit = fps == 0 ? 60 : fps;
            require(outbound <= sendLimit * seconds + 2, "send exceeded local cadence setting " + fps);
            if (step == 15) {
                double aliceFrames = changing ? outbound : installedFrames;
                require(aliceFrames >= 10 * seconds && aliceFrames <= 15 * seconds + 2,
                        "Alice's outgoing video did not follow the 15 FPS setting: " + aliceFrames / seconds);
                if (!changing) require(outbound > 18 * seconds, "Alice's setting limited Bob's outgoing video");
            }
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
        renderedFrames++;
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished || call == null) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (role.equals("Alice") && phase == 10 && released && !resetCaptured && mc.screen == null && ready()) {
                capturePose(mc, "alice-hangup-reset");
                resetCaptured = true;
            }
            if (distant != null && phase == 10) distant.render(mc);
            if (mc.screen != null || !PhoneOverlay.isVisible() || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage) || !ready()) return;
            if (role.equals("Alice") && phase == 2 && cadenceStep == CADENCE_STEPS.length && pitchStage < 2 && pitchWait >= 10) {
                PlayerCallState state = PlayerCallClient.snapshot();
                require(state != null && call.equals(state.callId()) && state.phase() == PlayerCallState.Phase.CONNECTED && validTexture(mc), "pitch capture requires rendered connected video");
                capturePose(mc, pitchStage == 0 ? "alice-pitch-up" : "alice-pitch-down");
                pitchStage++; pitchWait = 0;
            }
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
    private static void capturePose(Minecraft mc, String name) throws Exception {
        require(mc.options.getCameraType() == CameraType.FIRST_PERSON
                && mc.player.getMainHandItem().is(HuhuTalkItems.PHONE_SMART.get()), "first-person main-hand Pro required");
        Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput"));
        Files.createDirectories(dir);
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "main render target screenshot unavailable");
            image.writeToFile(dir.resolve(name + ".png"));
        }
        PlayerCallState state = PlayerCallClient.snapshot();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("player", mc.player.getGameProfile().getName());
        data.put("pitch", mc.player.getXRot());
        data.put("fov", mc.options.fov().get());
        data.put("framebufferWidth", mc.getWindow().getWidth());
        data.put("framebufferHeight", mc.getWindow().getHeight());
        data.put("guiScaleSetting", mc.options.guiScale().get());
        data.put("guiScaleActual", mc.getWindow().getGuiScale());
        data.put("camera", mc.options.getCameraType().toString());
        data.put("mainHand", mc.player.getMainHandItem().getItem().toString());
        data.put("offHand", mc.player.getOffhandItem().getItem().toString());
        data.put("phoneVisible", PhoneOverlay.isVisible());
        data.put("page", PhoneOverlay.getCurrentPage() == null ? "none" : PhoneOverlay.getCurrentPage().getClass().getName());
        data.put("callId", call.toString());
        data.put("sessionCallId", state == null ? "none" : state.callId().toString());
        data.put("sessionPhase", state == null ? "none" : state.phase().toString());
        Files.writeString(dir.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data));
        trace.add("captured " + name + " pitch=" + mc.player.getXRot());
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
    private static byte[] pcmFrame() {
        byte[] frame = new byte[PlayerCallPcmDevice.FRAME_BYTES];
        for (int i = 0; i < frame.length; i += 2) { short sample = (short) (Math.sin(i * Math.PI * 440 / 16000) * 10000); frame[i] = (byte) sample; frame[i + 1] = (byte) (sample >> 8); }
        return frame;
    }
    private static void injectPcm(long sequence) { sendFrame(PlayerCallMediaFrame.Kind.AUDIO, sequence, pcmFrame()); }
    private static void sendFrame(PlayerCallMediaFrame.Kind kind, long sequence, byte[] bytes) {
        int size = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES;
        int fragments = Math.ceilDiv(bytes.length, size);
        for (int index = 0; index < fragments; index++) {
            byte[] part = Arrays.copyOfRange(bytes, index * size, Math.min(bytes.length, (index + 1) * size));
            PacketDistributor.sendToServer(new C2SPlayerCallMediaPacket(new PlayerCallMediaFrame(call, peer, kind,
                    sequence, index, fragments, part)));
        }
    }
    private static Object field(Class<?> type, String name) throws Exception { return field(type, null, name); }
    private static Object field(Class<?> type, Object target, String name) throws Exception { Field f = type.getDeclaredField(name); f.setAccessible(true); return f.get(target); }
    private static long number(Class<?> type, String name) throws Exception { return (long) field(type, name); }
    private static String other() { return role.equals("Alice") ? "Bob" : "Alice"; }
    private static Path path(String name) { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")).getParent().resolve("live-" + name + ".signal"); }
    private static boolean exists(String name) { return Files.exists(path(name)); }
    private static void signal(String name, String value) throws Exception { DistantCallFixtureServer.signal(path(name), value); }
    private static Path output() { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); }
    private static boolean ready() throws Exception {
        for (String name : List.of("transTween", "launchActive", "containerAnim")) {
            Object v = field(PhoneOverlay.class, name);
            if (name.equals("transTween") && v != null || name.equals("launchActive") && (boolean) v || name.equals("containerAnim") && !v.toString().equals("IDLE")) return false;
        }
        return true;
    }
    private static Object field(Object object, String name) throws Exception {
        Field f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private static Object invoke(Object object, String name, Class<?>[] types, Object... args) throws Exception {
        var m = object.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(object, args);
    }
    private static void dialTool(int tool) throws Exception {
        ChatPage page = (ChatPage) PhoneOverlay.getCurrentPage();
        if ((int) field(page, "extPanelIcon") != 4) {
            panelClickFrame = renderedFrames;
            trace.add("Opening chat tools for tool " + tool + " in phase " + phase);
            int slot = Math.max(1, PhoneOverlay.getPhoneWidth() / 5);
            click(4 * slot + slot / 2.0, PhoneOverlay.getPhoneHeight() - 3.0 + PhoneOverlay.getStatusBarHeight());
            return;
        }
        int targetHeight = (int) invoke(page, "targetPanelHeight", new Class<?>[0]);
        if (renderedFrames <= panelClickFrame || field(page, "panelTween") != null
                || (int) field(page, "drawnPanelIcon") != 4
                || targetHeight <= 0 || (int) field(page, "drawnPanelHeight") != targetHeight) {
            return;
        }
        int[] tools = (int[]) invoke(page, "visibleExtraTools", new Class<?>[0]);
        int index = java.util.stream.IntStream.range(0, tools.length).filter(i -> tools[i] == tool).findFirst().orElseThrow();
        Object layout = invoke(page, "extraToolLayout", new Class<?>[0]);
        int tile = (int) field(layout, "tileS"), cols = (int) field(layout, "cols");
        int x = (int) field(layout, "padX") + (index % cols) * (tile + (int) field(layout, "gap"));
        int y = (int) invoke(page, "panelTop", new Class<?>[]{int.class}, 0) + (int) field(layout, "padY")
                + (index / cols) * (int) invoke(layout, "rowStep", new Class<?>[0]);
        double centerX = x + tile / 2.0, centerY = y + tile / 2.0;
        require((int) invoke(page, "hitExtraTool", new Class<?>[]{double.class, double.class}, centerX, centerY) == tool,
                "Tools panel center did not hit tool " + tool + " at " + centerX + "," + centerY);
        click(centerX, centerY + PhoneOverlay.getStatusBarHeight());
    }
    private static void cameraClick() throws Exception {
        NoMaidPlayerCallAcceptanceDriver.clickControl((VideoCallPage) PhoneOverlay.getCurrentPage(), "FLIP");
    }
    private static void muteClick() throws Exception {
        NoMaidPlayerCallAcceptanceDriver.clickControl((VideoCallPage) PhoneOverlay.getCurrentPage(), "MIC");
    }
    private static boolean acceptIncomingVideo(UUID id) throws Exception {
        if (!PhoneOverlay.isVisible()) { PhoneOverlay.toggle(); return false; }
        if (!ready()) return false;
        var fullscreen = PlayerIncomingCallUi.fullscreenVideo();
        if (fullscreen != null && id.equals(fullscreen.callId())) {
            NoMaidPlayerCallAcceptanceDriver.clickFullscreenAccept();
            return true;
        }
        Object banner = field(VoiceCallHud.class, "realBanner");
        if (!id.equals(field(VoiceCallHud.class, "renderedIncoming"))
                || !id.equals(NoMaidPlayerCallAcceptanceDriver.field(banner, "identity"))
                || System.nanoTime() - (long) NoMaidPlayerCallAcceptanceDriver.field(banner, "started") < 250_000_000L) return false;
        int top = (int) NoMaidPlayerCallAcceptanceDriver.field(banner, "y");
        if (top != PhoneStatusBanner.margin()) return false;
        double x = PhoneOverlay.getPhoneWidth() - 2 * PhoneStatusBanner.margin()
                - PhoneStatusBanner.button() * 1.5 - PhoneStatusBanner.gap();
        click(x, top + PhoneStatusBanner.height() / 2.0);
        return true;
    }
    private static void click(double x, double y) { PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS); PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE); }
    private static void next(String text) { trace.add(text); phase++; phaseAt = System.nanoTime(); }
    private static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }

    private static final class DistantRun {
        private final Path directory;
        private final Map<String, Object> crossEvidence = new LinkedHashMap<>();
        private final Map<String, Object> limitEvidence = new LinkedHashMap<>();
        private final Map<String, Object> distantEvidence = new LinkedHashMap<>();
        private final List<String> stableFiles = new ArrayList<>();
        private Scene placement, crossPlacement;
        private LimitRun limits;
        private boolean distantMedia, limitsPassed, crossPassed, redial;
        private boolean stableCaptured, stableSent, crossRendered, crossPcm;
        private int crossStage, crossInstalls;
        private long pcmRetryAt, stableSince;
        private Object stablePage, crossPixels;

        DistantRun(Path directory) { this.directory = directory; }

        void checkServer() throws Exception {
            Path failure = directory.resolve("scene-failure.json");
            if (Files.exists(failure)) throw new IllegalStateException("Dedicated fixture: " + Files.readString(failure));
        }

        boolean beforeDialAndLive(Minecraft mc) throws Exception {
            if (placement == null) {
                var file = directory.resolve("distant.json");
                if (!Files.exists(file)) return false;
                placement = DistantCallFixtureServer.read(file, Scene.class);
            }
            String local = role + "-distant-before-dial.json";
            if (!Files.exists(directory.resolve(local))) {
                var observation = outsideTracking(mc, placement);
                if (observation == null) return false;
                distantEvidence.put("placement", placement);
                DistantCallFixtureServer.write(directory.resolve(local), observation);
            }
            if (!Files.exists(directory.resolve(other() + "-distant-before-dial.json"))) return false;
            require(outsideTracking(mc, placement) != null, "Peer or placement changed during distant call");
            return true;
        }

        boolean mediaAndLimits(Minecraft mc) throws Exception {
            if (!distantMedia) {
                Path confirmed = directory.resolve("distant-connected.json");
                if (!exists("alice-pcm-sent") || !Files.exists(confirmed)) return false;
                if (!pcmArrived(TEST_PCM_SEQUENCE)) {
                    retryPcm(TEST_PCM_SEQUENCE);
                    return false;
                }
                Scene scene = DistantCallFixtureServer.read(confirmed, Scene.class);
                require(call.equals(scene.callId()) && live && facing, "Missing distant video or server session");
                var observation = outsideTracking(mc, scene);
                require(observation != null, "Peer entity loaded during distant media");
                distantEvidence.put("connectedServer", scene);
                distantEvidence.put("connectedClient", observation);
                distantEvidence.put("videoReceiveSequence", number(PlayerCallMediaClient.class, "videoIn"));
                distantEvidence.put("audioReceiveSequence", TEST_PCM_SEQUENCE);
                distantEvidence.put("otherBeforeDial", DistantCallFixtureServer.read(
                        directory.resolve(other() + "-distant-before-dial.json"), Map.class));
                pcm = true;
                distantMedia = true;
                writeCall("distant-pcm");
            }
            if (!sameCallSignal("distant-pcm")) {
                retryPcm(TEST_PCM_SEQUENCE);
                return false;
            }

            Path done = directory.resolve(role + "-limits-done.json");
            if (!Files.exists(done)) {
                try {
                    Path serverFailure = directory.resolve("limits-failure.json");
                    if (Files.exists(serverFailure)) throw new IllegalStateException(Files.readString(serverFailure));
                    Path config = directory.resolve("limits.json");
                    if (!Files.exists(config)) return false;
                    if (limits == null) limits = new LimitRun(mc, directory, DistantCallFixtureServer.read(config, Limits.class));
                    if (!limits.tick()) return false;
                    limitsPassed = true;
                } catch (Exception failure) {
                    limitEvidence.put("gap", failure.toString());
                }
                if (limits != null) {
                    limits.close();
                    limitEvidence.put("probes", limits.evidence);
                }
                limitEvidence.put("callId", call);
                limitEvidence.put("passed", limitsPassed);
                DistantCallFixtureServer.write(done, limitEvidence);
            }
            return Files.exists(directory.resolve(other() + "-limits-done.json"));
        }

        boolean afterHangup(Minecraft mc, PlayerCallState state) throws Exception {
            if (!stableCaptured || role.equals("Alice") && !resetCaptured || !exists(other() + "-released")) return false;
            if (!stableSent) {
                writeCall("distant-ended");
                stableSent = true;
            }
            if (crossStage == 0) {
                Path file = directory.resolve("cross.json");
                if (!Files.exists(file)) return false;
                if (crossPlacement == null) crossPlacement = DistantCallFixtureServer.read(file, Scene.class);
                var observation = outsideTracking(mc, crossPlacement);
                if (observation == null || mc.screen != null || !ready()) return false;
                crossEvidence.put("placement", crossPlacement);
                crossEvidence.put("beforeDial", observation);
                DistantCallFixtureServer.write(directory.resolve(role + "-cross-ready.json"), observation);
                if (!Files.exists(directory.resolve(other() + "-cross-ready.json"))) return false;
                call = null;
                if (role.equals("Alice")) {
                    if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
                    PhoneOverlay.pushPage(new ChatPage(peer, "HuhuBob"));
                }
                crossNext(1);
            }
            if (crossStage == 1 && role.equals("Alice") && ready()) {
                dialTool(3);
                var request = PlayerCallClient.pending();
                if (request != null && request.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL) crossNext(2);
            } else if (crossStage == 1 && role.equals("Bob") && state != null
                    && state.kind() == PlayerCallState.Kind.VIDEO && state.phase() == PlayerCallState.Phase.RINGING) {
                if (!acceptIncomingVideo(state.callId())) return false;
                call = state.callId();
                crossNext(2);
            }
            if (crossStage == 2) {
                crossEvidence.put("lastSignal", state == null ? "none" : state.phase());
                if (PlayerCallClient.lastCode() != null) crossEvidence.put("lastCode", PlayerCallClient.lastCode());
                require(!PlayerCallClient.timedOut(), "Cross-dimension call signaling timed out");
                if (state == null || state.phase() != PlayerCallState.Phase.CONNECTED
                        || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage)) return false;
                if (call == null) call = state.callId();
                require(call.equals(state.callId()), "Different cross-dimension call ID");
                generation = PlayerCallMediaClient.generation();
                writeCall("cross-connected");
                crossNext(3);
                pcmRetryAt = 0;
            }
            if (crossStage == 3) {
                require(state != null && state.phase() == PlayerCallState.Phase.CONNECTED && call.equals(state.callId()),
                        "Cross-dimension call ended before media evidence");
                var serverReceipt = directory.resolve("cross-connected.json");
                if (!Files.exists(serverReceipt)) return false;
                require(outsideTracking(mc, crossPlacement) != null, "Cross-dimension placement changed");
                retryPcm(TEST_PCM_SEQUENCE);
                if (!crossPcm) crossPcm = pcmArrived(TEST_PCM_SEQUENCE);
                if (!crossPcm || !crossRendered) return false;
                Scene scene = DistantCallFixtureServer.read(serverReceipt, Scene.class);
                require(call.equals(scene.callId()), "Cross-dimension server call ID mismatch");
                crossEvidence.put("connectedServer", scene);
                crossEvidence.put("audioReceiveSequence", TEST_PCM_SEQUENCE);
                crossEvidence.put("videoReceiveSequence", number(PlayerCallMediaClient.class, "videoIn"));
                writeCall("cross-media");
                crossNext(4);
            }
            if (crossStage == 4 && sameCallSignal("cross-media")) {
                if (role.equals("Alice")) require(PlayerCallClient.hangup(), "Cross-dimension hangup failed");
                crossNext(5);
            } else if (crossStage == 4) {
                retryPcm(TEST_PCM_SEQUENCE);
            }
            if (crossStage == 5 && state != null && call.equals(state.callId())
                    && state.phase() == PlayerCallState.Phase.ENDED && PlayerCallMediaClient.generation() != generation
                    && PlayerCallRemoteVideoTexture.location(call) == null
                    && field(PlayerCallVideoCapture.class, "target") == null && field(PlayerCallVideoCapture.class, "selfieTarget") == null) {
                crossEvidence.put("ended", state.endReason());
                crossPassed = state.endReason() == PlayerCallState.EndReason.HUNG_UP;
                writeCall("cross-ended");
                crossNext(6);
            }
            return crossStage == 6 && sameCallSignal("cross-ended");
        }

        void render(Minecraft mc) throws Exception {
            if (mc.screen != null || !ready()) return;
            if (!stableCaptured) {
                captureStable(mc);
            } else if (crossStage == 3 && !crossRendered && PhoneOverlay.isVisible()
                    && PhoneOverlay.getCurrentPage() instanceof VideoCallPage && validTexture(mc)) {
                var texture = mc.getTextureManager().getTexture(PlayerCallRemoteVideoTexture.location(call));
                if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != crossPixels) {
                    crossPixels = dynamic.getPixels();
                    if (++crossInstalls >= 3) {
                        screenshot(mc, "cross-video.png");
                        crossRendered = true;
                        crossEvidence.put("newTextureInstalls", crossInstalls);
                    }
                }
            }
        }

        private void captureStable(Minecraft mc) throws Exception {
            var page = PhoneOverlay.getCurrentPage();
            long now = System.nanoTime();
            if (page != stablePage || stableSince == 0) {
                stablePage = page;
                stableSince = now;
                return;
            }
            if (now - stableSince < 1_000_000_000L) return;
            boolean visible = PhoneOverlay.isVisible();
            PlayerCallState state = PlayerCallClient.snapshot();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("page", page == null ? "none" : page.getClass().getName());
            details.put("callId", call);
            details.put("phoneVisible", visible);
            details.put("phase", state == null ? "none" : state.phase());
            details.put("endReason", state == null ? "none" : state.endReason());
            details.put("elapsedMillis", PlayerCallClient.elapsedMillis());
            details.put("pending", PlayerCallClient.pending() != null);
            if (page instanceof VideoCallPage video) {
                Object status = invoke(video, "playerStatus", new Class<?>[0]);
                boolean owns = Boolean.TRUE.equals(invoke(video, "ownsActiveCall", new Class<?>[0]));
                boolean activeVideo = video.hasActiveVideo();
                Object control = invoke(video, "controlText", new Class<?>[]{boolean.class, int.class}, owns, 0);
                details.put("status", status);
                details.put("primaryControl", control);
                details.put("ownsActiveCall", owns);
                details.put("activeVideo", activeVideo);
                redial = !owns && !activeVideo && video.matchesPlayer(peer)
                        && Objects.equals(control, com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.call.dial"))
                        && Objects.equals(status, com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.player_call.hung_up"));
            } else if (page instanceof ChatPage chat) {
                Object toolPhase = invoke(chat, "callToolPhase", new Class<?>[0]);
                details.put("callToolPhase", toolPhase);
                redial = toolPhase.toString().equals("IDLE");
            }
            redial &= visible && state != null && call.equals(state.callId()) && state.phase() == PlayerCallState.Phase.ENDED
                    && state.endReason() == PlayerCallState.EndReason.HUNG_UP && PlayerCallClient.pending() == null;
            details.put("redial", redial);
            details.put("stableMillis", (now - stableSince) / 1_000_000L);
            screenshot(mc, "distant-hangup.png");
            DistantCallFixtureServer.write(output().resolve("distant-hangup.json"), details);
            stableFiles.addAll(List.of("distant-hangup.json", "distant-hangup.png"));
            stableCaptured = true;
        }

        private void retryPcm(long sequence) {
            long now = System.nanoTime();
            if (now - pcmRetryAt < 250_000_000L) return;
            injectPcm(sequence);
            pcmRetryAt = now;
        }

        private void writeCall(String label) throws Exception {
            DistantCallFixtureServer.signal(directory.resolve(role + "-" + label + ".json"), call.toString());
        }

        private boolean sameCallSignal(String label) throws Exception {
            Path file = directory.resolve(other() + "-" + label + ".json");
            if (!Files.exists(file)) return false;
            require(call.toString().equals(Files.readString(file)), "Different call in " + label);
            return true;
        }

        private void crossNext(int stage) {
            crossStage = stage;
            phaseAt = System.nanoTime();
        }

        void finish(Map<String, Object> checks, String prefix, String reason) throws Exception {
            if (limits != null) limits.close();
            limitEvidence.putIfAbsent("passed", false);
            if (limits != null) limitEvidence.put("probes", limits.evidence);
            distantEvidence.put("reason", reason);
            distantEvidence.put("passed", distantMedia);
            crossEvidence.put("reason", reason);
            crossEvidence.put("passed", crossPassed);
            addCheck(checks, prefix + "-distant-media", distantMedia, distantEvidence,
                    live ? List.of(prefix + "-live-video.png") : List.of());
            addCheck(checks, prefix + "-distant-hangup", stableCaptured && redial, Map.of("reason", reason), stableFiles);
            addCheck(checks, prefix + "-distant-limits", limitsPassed, limitEvidence, List.of());
            addCheck(checks, prefix + "-cross-dimension", crossPassed, crossEvidence,
                    crossRendered ? List.of("cross-video.png") : List.of());
        }
    }

    private static Map<String, Object> outsideTracking(Minecraft mc, Scene scene) {
        var own = role.equals("Alice") ? scene.alice() : scene.bob();
        var other = role.equals("Alice") ? scene.bob() : scene.alice();
        require(mc.player.getUUID().equals(own.uuid()) && peer.equals(other.uuid()), "Server scene identity mismatch");
        String world = mc.level.dimension().location().toString();
        if (!world.equals(own.world()) || mc.player.distanceToSqr(own.x(), own.y(), own.z()) > 64
                || mc.level.getPlayerByUUID(peer) != null) return null;
        return Map.of("world", world, "self", own.uuid(), "peer", peer, "peerEntityLoaded", false,
                "x", mc.player.getX(), "y", mc.player.getY(), "z", mc.player.getZ(), "serverTick", scene.serverTick());
    }

    private static boolean pcmArrived(long sequence) throws Exception {
        if (number(PlayerCallMediaClient.class, "audioIn") != sequence) return false;
        trace.add("PCM receive callback sequence=" + sequence + " output failure="
                + PlayerCallMediaClient.failure(PlayerCallPcmDevice.Direction.OUTPUT));
        return true;
    }

    private static void screenshot(Minecraft mc, String name) throws Exception {
        Files.createDirectories(output());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image != null, "main render target screenshot unavailable");
            image.writeToFile(output().resolve(name));
        }
    }

    private static void addCheck(Map<String, Object> checks, String id, boolean passed,
                                 Map<String, Object> data, List<String> artifacts) throws Exception {
        String file = id + ".json";
        DistantCallFixtureServer.write(output().resolve(file), data);
        List<String> evidence = new ArrayList<>(List.of(file));
        evidence.addAll(artifacts);
        checks.put(id, Map.of("status", passed ? "passed" : "failed", "evidence", evidence));
    }

    private record Received(long sequence, int index, int fragments, int bytes, long clientNanos) {}

    private static final class LimitRun {
        private final Path directory;
        private final Limits caps;
        private final Channel channel;
        private final UUID observedCall = call, observedPeer = peer;
        private final ConcurrentLinkedQueue<Received> received = new ConcurrentLinkedQueue<>();
        private final Map<Long, List<Received>> packets = new HashMap<>();
        private final Map<String, Object> evidence = new LinkedHashMap<>();
        private int step;
        private Probe probe = Probe.AUDIO;
        private long started, burstAt;
        private byte[] marker, burst, recovery;
        private boolean closed;

        LimitRun(Minecraft mc, Path directory, Limits caps) {
            this.directory = directory;
            this.caps = caps;
            require(caps.windowNanos() == 1_000_000_000L && caps.audioBytes() == 60 * PlayerCallMediaFrame.AUDIO_FRAME_BYTES
                            && caps.videoFrames() == 120 && caps.videoBytes() == 6 * 1024 * 1024,
                    "Relay limits differ from the reviewed fixture bounds");
            evidence.put("limits", caps);
            channel = mc.getConnection().getConnection().channel();
            channel.pipeline().addBefore("packet_handler", LIMIT_OBSERVER, new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext context, Object message) {
                    if (message instanceof ClientboundCustomPayloadPacket packet
                            && packet.payload() instanceof S2CPlayerCallMediaPacket media) {
                        var frame = media.frame();
                        if (observedCall.equals(frame.callId()) && observedPeer.equals(frame.peer())
                                && frame.sequence() >= Probe.AUDIO.first() && frame.sequence() <= Probe.VIDEO_BYTES.first() + 122) {
                            received.add(new Received(frame.sequence(), frame.fragmentIndex(), frame.fragmentCount(),
                                    frame.data().length, System.nanoTime()));
                        }
                    }
                    context.fireChannelRead(message);
                }
            });
        }

        boolean tick() throws Exception {
            if (started == 0) started = System.nanoTime();
            require(System.nanoTime() - started < 12_000_000_000L, "Evidence incomplete in " + probe + " stage=" + step);
            for (Received item; (item = received.poll()) != null;) {
                packets.computeIfAbsent(item.sequence(), key -> new ArrayList<>()).add(item);
            }
            long base = probe.first();
            int count = probe.count(caps);
            long edge = base + count, rejected = edge + 1, recovered = edge + 2;
            if (step == 0) {
                prepare();
                mark("ready", Map.of("callId", call, "kind", probe.kind, "frames", count,
                        "fullFrameBytes", burst.length, "finalFrameBytes", burstSize(count),
                        "overflowBytes", marker.length, "recoveryBytes", recovery.length));
                step++;
            }
            if (step == 1 && marked("ready")) {
                sendFrame(probe.kind, base, marker);
                step++;
            }
            if (step == 2 && complete(base, marker.length)) {
                mark("primer-received", packets.get(base));
                step++;
            }
            if (step == 3 && marked("primer-received")) {
                if (burstAt == 0) burstAt = System.nanoTime() + caps.windowNanos() + 250_000_000L;
                if (System.nanoTime() < burstAt) return false;
                for (int index = 1; index <= count; index++) {
                    int size = burstSize(index);
                    byte[] data = size == burst.length ? burst : paddedJpeg(marker, size);
                    sendFrame(probe.kind, base + index, data);
                }
                sendFrame(probe.kind, rejected, marker);
                burstAt = System.nanoTime();
                step++;
            }
            if (step == 4 && System.nanoTime() - burstAt >= caps.windowNanos() + 250_000_000L
                    && Files.exists(directory.resolve(probe.receipt(role, rejected)))) {
                sendFrame(probe.kind, recovered, recovery);
                step++;
            }
            if (step == 5) {
                var ownEdge = admission(role, edge);
                var ownReject = admission(role, rejected);
                var ownRecovery = admission(role, recovered);
                var peerEdge = admission(other(), edge);
                var peerReject = admission(other(), rejected);
                var peerRecovery = admission(other(), recovered);
                if (ownEdge == null || ownReject == null || ownRecovery == null
                        || peerEdge == null || peerReject == null || peerRecovery == null) return false;
                Map<String, Object> observations = new LinkedHashMap<>();
                observations.put("localAdmission", List.of(ownEdge, ownReject, ownRecovery));
                observations.put("peerAdmission", List.of(peerEdge, peerReject, peerRecovery));
                evidence.put(probe.name(), observations);
                require(boundary(ownEdge, ownReject, ownRecovery, peer) && boundary(peerEdge, peerReject, peerRecovery,
                        Minecraft.getInstance().player.getUUID()), "Server window did not prove saturation and recovery for " + probe);
                int complete = 0;
                for (int index = 1; index <= count; index++) {
                    if (complete(base + index, burstSize(index))) complete++;
                }
                observations.put("receivedBurstFrames", complete);
                observations.put("expectedBurstFrames", count);
                observations.put("remoteLastAdmitted", packets.getOrDefault(edge, List.of()));
                observations.put("remoteOverflow", packets.getOrDefault(rejected, List.of()));
                observations.put("remoteRecovery", packets.getOrDefault(recovered, List.of()));
                require(!packets.containsKey(rejected), "Overflow arrived at the remote connection for " + probe);
                if (complete != count || !complete(recovered, recovery.length) || !recoveredByClient(recovered)) return false;
                observations.put("clientAppliedRecovery", true);
                observations.put("scope", "remote packet fragments plus production receive and recovery state");
                mark("checked", observations);
                step++;
            }
            if (step != 6 || !marked("checked")) return false;
            if (probe == Probe.VIDEO_BYTES) return true;
            probe = Probe.values()[probe.ordinal() + 1];
            started = burstAt = 0;
            step = 0;
            return false;
        }

        private void prepare() throws Exception {
            marker = probe == Probe.AUDIO ? pcmFrame() : jpeg(24);
            recovery = probe == Probe.AUDIO ? marker : jpeg(32 + probe.ordinal());
            burst = probe == Probe.VIDEO_BYTES ? paddedJpeg(marker, PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES) : marker;
            if (probe.kind == PlayerCallMediaFrame.Kind.VIDEO) {
                PlayerCallVideoCodec.decode(burst).flush();
                PlayerCallVideoCodec.decode(recovery).flush();
            }
            require(probe != Probe.VIDEO_FRAMES || (long) burst.length * probe.count(caps) + marker.length < caps.videoBytes(),
                    "Frame-count probe also reaches the byte limit");
            require(probe != Probe.VIDEO_BYTES || probe.count(caps) + 1 < caps.videoFrames(),
                    "Video-byte probe also reaches the frame-count limit");
        }

        private int burstSize(int index) {
            if (probe != Probe.VIDEO_BYTES) return burst.length;
            return Math.min(burst.length, caps.videoBytes() - (index - 1) * burst.length);
        }

        private boolean complete(long sequence, int bytes) {
            List<Received> fragments = packets.get(sequence);
            int count = Math.ceilDiv(bytes, PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES);
            if (fragments == null || fragments.size() != count) return false;
            int total = 0;
            for (int index = 0; index < count; index++) {
                Received item = fragments.get(index);
                if (item.index() != index || item.fragments() != count) return false;
                total += item.bytes();
            }
            return total == bytes;
        }

        private boolean recoveredByClient(long sequence) throws Exception {
            if (probe == Probe.AUDIO) return pcmArrived(sequence);
            return number(PlayerCallMediaClient.class, "videoIn") == sequence
                    && PlayerCallRemoteVideoTexture.width() == 32 + probe.ordinal()
                    && PlayerCallRemoteVideoTexture.height() == 64 && validTexture(Minecraft.getInstance());
        }

        private boolean boundary(Admission edge, Admission rejected, Admission recovery, UUID recipient) {
            for (Admission receipt : List.of(edge, rejected, recovery)) {
                var window = receipt.window();
                if (receipt.kind() != probe.kind || !call.equals(window.callId()) || !recipient.equals(window.peer())
                        || !window.permitted() || receipt.ingressNanos() > receipt.observedNanos()) return false;
            }
            var full = edge.window();
            var denied = rejected.window();
            var resumed = recovery.window();
            boolean ordered = edge.sequence() + 1 == rejected.sequence() && rejected.sequence() + 1 == recovery.sequence();
            boolean complete = probe == Probe.AUDIO || full.nextFragment() == edge.fragments()
                    && resumed.nextFragment() == recovery.fragments();
            boolean independent = probe != Probe.VIDEO_FRAMES || denied.videoBytes() + rejected.finalFragmentBytes() < caps.videoBytes();
            independent &= probe != Probe.VIDEO_BYTES || denied.videoFrames() < caps.videoFrames();
            return ordered && complete && independent && full.sequence() == edge.sequence() && denied.sequence() == edge.sequence()
                    && resumed.sequence() == recovery.sequence() && probe.usage(full) == probe.limit(caps)
                    && probe.usage(denied) == probe.limit(caps) && denied.latestUsageNanos() == full.latestUsageNanos()
                    && denied.oldestUsageNanos() == full.oldestUsageNanos()
                    && rejected.observedNanos() - full.oldestUsageNanos() < caps.windowNanos()
                    && resumed.oldestUsageNanos() - full.latestUsageNanos() >= caps.windowNanos()
                    && probe.usage(resumed) == (probe == Probe.VIDEO_FRAMES ? 1 : recovery.finalFragmentBytes());
        }

        private Admission admission(String sender, long sequence) throws Exception {
            Path file = directory.resolve(probe.receipt(sender, sequence));
            return Files.exists(file) ? DistantCallFixtureServer.read(file, Admission.class) : null;
        }

        private Path probeSignal(String sender, String label) { return directory.resolve(sender + "-" + probe.name() + "-" + label + ".json"); }
        private boolean marked(String label) { return Files.exists(probeSignal(other(), label)); }
        private void mark(String label, Object data) throws Exception { DistantCallFixtureServer.write(probeSignal(role, label), data); }

        void close() {
            if (closed) return;
            if (channel.pipeline().get(LIMIT_OBSERVER) != null) channel.pipeline().remove(LIMIT_OBSERVER);
            closed = true;
        }
    }

    private static byte[] jpeg(int width) throws Exception {
        BufferedImage image = new BufferedImage(width, 64, BufferedImage.TYPE_INT_RGB);
        try {
            var graphics = image.createGraphics();
            try {
                graphics.setColor(java.awt.Color.BLUE);
                graphics.fillRect(0, 0, width, 64);
                graphics.setColor(java.awt.Color.ORANGE);
                graphics.fillRect(0, 0, width / 2, 32);
            } finally {
                graphics.dispose();
            }
            return PlayerCallVideoCodec.encode(image);
        } finally {
            image.flush();
        }
    }

    private static byte[] paddedJpeg(byte[] jpeg, int size) {
        int remaining = size - jpeg.length;
        require(remaining >= 4, "Video-byte target cannot fit a JPEG comment");
        int afterJfif = 4 + (Byte.toUnsignedInt(jpeg[4]) << 8) + Byte.toUnsignedInt(jpeg[5]);
        require(Byte.toUnsignedInt(jpeg[3]) == 0xe0, "JPEG encoder did not produce the expected JFIF header");
        var result = new ByteArrayOutputStream(size);
        result.write(jpeg, 0, afterJfif);
        while (remaining > 0) {
            int segment = remaining > 65_537 ? Math.min(65_537, remaining - 4) : remaining;
            result.write(0xff);
            result.write(0xfe);
            result.write((segment - 2) >>> 8);
            result.write((segment - 2) & 255);
            result.writeBytes(new byte[segment - 4]);
            remaining -= segment;
        }
        result.write(jpeg, afterJfif, jpeg.length - afterJfif);
        return result.toByteArray();
    }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Path dir = output(); Files.createDirectories(dir);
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
            if (distant != null) distant.finish(checks, prefix, reason);
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("live media receipt failed: " + e); } finally { mc.stop(); }
    }
}
