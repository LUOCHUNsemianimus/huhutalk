package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SPlayerCallPacket.Operation;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.IncomingVideoCallScreen;
import com.huhutalk.phone.pages.VideoCallPage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

/** Two real clients exercise the phone controls and authoritative call snapshots. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerCallAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-call";
    private static long renderedFrames, panelClickFrame;
    private static final List<String> trace = new ArrayList<>();
    private static String role, lastState = "";
    private static UUID peer, voiceId, videoId, fullscreenId;
    private static VideoCallPage minimizedPage;
    private static long mediaGeneration;
    private static long started, phaseAt;
    private static int phase;
    private static boolean finished, voiceOk, videoOk, fullscreenCaptured, fullscreenOk, connectedCaptured, layoutOk;
    private static boolean voiceBannerCaptured, videoBannerCaptured, minimizedCaptured, restoredCaptured, minimizeOk;
    private static boolean captureReadyAtFrameStart;
    private static Object bubblePage;
    private static TwoPlayerGroupCallAcceptance group;
    private NoMaidPlayerCallAcceptanceDriver() {}

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < 245_000_000_000L, "overall timeout phase=" + phase + " group=" + group);
            require(group != null || phaseAt == 0 || System.nanoTime() - phaseAt < 60_000_000_000L, "phase timeout=" + phase);
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require("Alice".equals(role) || "Bob".equals(role), "invalid role=" + role);
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition");
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) return;
            require(mc.player.getGameProfile().getName().equals("Huhu" + role), "identity mismatch");
            if (peer == null) {
                String name = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                var info = mc.getConnection().getOnlinePlayers().stream().filter(p -> p.getProfile().getName().equals(name)).findFirst();
                if (info.isEmpty()) return;
                peer = info.get().getProfile().getId(); phaseAt = System.nanoTime(); trace.add("peer=" + name + " " + peer);
            }
            if (group != null) {
                if (group.tick(mc)) finish(mc, "completed");
                return;
            }
            PlayerCallState s = PlayerCallClient.snapshot();
            String now = String.valueOf(s) + " pending=" + PlayerCallClient.pending()
                    + " lastCode=" + PlayerCallClient.lastCode() + " timedOut=" + PlayerCallClient.timedOut()
                    + " screen=" + mc.screen
                    + " page=" + PhoneOverlay.getCurrentPage() + " mode=" + PhoneOverlay.getRenderMode()
                    + " holding=" + PhoneOverlay.isHoldingPhone() + " operating=" + PhoneOverlay.isOperatingPhone()
                    + " bubble=" + VoiceCallHud.hasIncomingCall() + " fullscreen=" + (PlayerIncomingCallUi.fullscreenVideo() != null);
            if (!now.equals(lastState)) { trace.add(now); lastState = now; }
            require(!PlayerCallClient.timedOut(), "call operation acknowledgement timed out");
            require(s == null || s.endReason() != PlayerCallState.EndReason.TIMEOUT, "server ringing timeout " + s);
            if (role.equals("Alice")) alice(mc, s); else bob(mc, s);
        } catch (Throwable e) { trace.add("failure " + e); finish(mc, e.toString()); }
    }
    private static void alice(Minecraft mc, PlayerCallState s) throws Exception {
        if (phase == 0 && prepareFloatingPhone(mc)) {
            PhoneOverlay.pushPage(new ChatPage(peer, "HuhuBob")); next("opened player chat");
        } else if (phase == 1 && Files.exists(signal("bob-voice-ready")) && phoneReady(mc) && clickChatTool(2)) {
            requireRequest(Operation.DIAL);
            next("clicked voice in chat");
        } else if (phase == 2 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)) {
            require(!VoiceCallHud.hasIncomingCall() && PhoneOverlay.getCurrentPage() instanceof ChatPage, "outgoing voice left the chat or showed a banner");
            voiceId = s.callId();
            writeSignal("alice-ringing-" + voiceId);
            next("voice ringing " + voiceId);
        } else if (phase == 3 && ended(s, voiceId, PlayerCallState.EndReason.HUNG_UP)) {
            voiceOk = true; next("voice ended on Alice");
        } else if (phase == 4 && System.nanoTime() - phaseAt >= 1_200_000_000L && Files.exists(signal("bob-bubble-ready-" + voiceId))
                && PhoneOverlay.getCurrentPage() instanceof ChatPage && phoneReady(mc) && clickChatTool(3)) {
            requireRequest(Operation.DIAL);
            next("clicked video in chat");
        } else if (phase == 5 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)) {
            require(!VoiceCallHud.hasIncomingCall() && PhoneOverlay.getCurrentPage() instanceof ChatPage, "outgoing video left the chat before acceptance");
            videoId = s.callId();
            writeSignal("alice-ringing-" + videoId);
            next("video ringing " + videoId);
        } else if (phase == 6 && ended(s, videoId, PlayerCallState.EndReason.REJECTED)) {
            videoOk = true; next("bubble video rejected on Alice");
        } else if (phase == 7 && System.nanoTime() - phaseAt >= 1_200_000_000L && Files.exists(signal("bob-locked-" + videoId)) && phoneReady(mc) && clickChatTool(3)) {
            requireRequest(Operation.DIAL);
            next("called Bob with his phone closed");
        } else if (phase == 8 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)) {
            fullscreenId = s.callId();
            writeSignal("alice-ringing-" + fullscreenId);
            next("lock-screen call ringing " + fullscreenId);
        } else if (phase == 9 && connectedCaptured && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page && phoneReady(mc)) {
            assertVideoLayout(page);
            layoutOk = true;
            minimizedPage = page;
            mediaGeneration = PlayerCallMediaClient.generation();
            clickControl(page, "MINIMIZE");
            require(PhoneOverlay.getCurrentPage() instanceof ChatPage, "minimize did not return to caller chat");
            next("clicked minimize");
        } else if (phase == 10 && phoneReady(mc) && minimizedCaptured && suspendedBannerRendered()) {
            require(connected(s), "minimize ended the call");
            require(mediaGeneration == PlayerCallMediaClient.generation(), "minimize replaced the media session");
            click(PhoneOverlay.getPhoneWidth() / 2.0, PhoneStatusBanner.margin() + PhoneStatusBanner.height() / 2.0);
            require(PhoneOverlay.getCurrentPage() == minimizedPage, "restore banner did not restore the same page");
            next("restored the same video page");
        } else if (phase == 11 && restoredCaptured && phoneReady(mc) && Files.exists(signal("bob-video-controls-" + fullscreenId))) {
            require(connected(s), "restored video call disconnected");
            require(mediaGeneration == PlayerCallMediaClient.generation(), "restore replaced the media session");
            minimizeOk = true;
            clickControl(minimizedPage, "HANGUP");
            requireRequest(Operation.HANGUP);
            next("clicked hangup on connected layout");
        } else if (phase == 12 && ended(s, fullscreenId, PlayerCallState.EndReason.HUNG_UP)) {
            group = new TwoPlayerGroupCallAcceptance(mc, role, peer);
        }
    }
    private static void bob(Minecraft mc, PlayerCallState s) throws Exception {
        if (phase == 0) {
            if (!prepareFloatingPhone(mc)) return;
            writeSignal("bob-voice-ready");
            next("voice recipient ready with floating phone");
        } else if (phase == 1 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.CONNECTED)
                && s.callId().equals(voiceId) && PhoneOverlay.getCurrentPage() instanceof ChatPage chat && phoneReady(mc)) {
            require(mc.screen == null && PhoneOverlay.isVisible() && chat.matchesPlayer(peer), "connected peer chat not visible");
            require(!VoiceCallHud.hasIncomingCall(), "connected voice retained the incoming banner");
            if (clickChatTool(2)) {
                requireRequest(Operation.HANGUP);
                next("chat tool hangup clicked");
            }
        } else if (phase == 1 && voiceBannerCaptured && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)
                && voiceId == null && phoneReady(mc) && bannerReady(s) && callerObservedRinging(s)) {
            voiceId = s.callId();
            clickIncoming(s, true);
            requireRequest(Operation.ACCEPT);
            trace.add("ringtone playing; clicked accept " + voiceId);
            phaseAt = System.nanoTime();
        } else if (phase == 2 && ended(s, voiceId, PlayerCallState.EndReason.HUNG_UP) && prepareFloatingPhone(mc)) {
            voiceOk = true;
            bubblePage = PhoneOverlay.getCurrentPage();
            writeSignal("bob-bubble-ready-" + voiceId);
            next("voice ended after page control; operating the same chat for video bubble");
        } else if (phase == 3 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)
                && mc.screen == null) {
            require(PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == bubblePage,
                    "video arrival interrupted the page Bob was operating");
            require(PlayerIncomingCallUi.fullscreenVideo() == null, "in-use phone showed fullscreen");
            require(PhoneOverlay.isOperatingPhone() && VoiceCallHud.hasIncomingCall(), "operating phone did not route the call to its bubble");
            if (!phoneReady(mc) || !videoBannerCaptured || !bannerReady(s) || !callerObservedRinging(s)) return;
            videoId = s.callId();
            clickIncoming(s, false);
            requireRequest(Operation.REJECT);
            next("banner rejected video " + videoId);
        } else if (phase == 4 && ended(s, videoId, PlayerCallState.EndReason.REJECTED)
                && mc.screen == null) {
            videoOk = true;
            putAwayHandset(mc);
            PhoneOverlay.toggle();
            next("closed phone following bubble reject");
        } else if (phase == 5 && !PhoneOverlay.isVisible() && !PhoneOverlay.isHoldingPhone() && mc.screen == null) {
            writeSignal("bob-locked-" + videoId);
            next("waiting with phone closed");
        } else if (phase == 6 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)) {
            require(!PhoneOverlay.isVisible() && !PhoneOverlay.isHoldingPhone() && !VoiceCallHud.hasIncomingCall()
                    && PlayerIncomingCallUi.fullscreenVideo() == null, "closed phone showed video call UI");
            if (!ringtonePlaying(mc) || !callerObservedRinging(s)) return;
            fullscreenId = s.callId();
            PhoneOverlay.toggle();
            next("opened phone through the normal toggle while ringing");
        } else if (phase == 7 && fullscreenCaptured && phoneReady(mc)) {
            require(sameRingingCall(s), "lock-screen call expired before accept");
            clickFullscreenAccept();
            requireRequest(Operation.ACCEPT);
            next("clicked fullscreen accept");
        } else if (phase == 8 && connectedCaptured && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page && phoneReady(mc)) {
            require(connected(s), "Bob's call ended before connected controls");
            assertVideoLayout(page);
            boolean mic = PlayerCallMediaClient.isMuted();
            require(!PlayerCallMediaClient.isPlaybackMuted(), "playback mute leaked into a new call");
            clickControl(page, "SPEAKER");
            require(PlayerCallMediaClient.isPlaybackMuted() && PlayerCallMediaClient.isMuted() == mic,
                    "playback control affected microphone or failed to mute");
            clickControl(page, "MIC");
            require(PlayerCallMediaClient.isMuted() != mic && PlayerCallMediaClient.isPlaybackMuted(),
                    "microphone control affected playback or failed to mute");
            clickControl(page, "MIC");
            clickControl(page, "SPEAKER");
            require(PlayerCallMediaClient.isMuted() == mic && !PlayerCallMediaClient.isPlaybackMuted(),
                    "mute controls did not restore their original states");
            boolean rear = PlayerCallVideoCapture.isRear();
            clickControl(page, "FLIP");
            require(PlayerCallVideoCapture.isRear() != rear, "top right control did not flip the camera");
            clickControl(page, "FLIP");
            require(PlayerCallVideoCapture.isRear() == rear, "flip did not return to the original camera");
            fullscreenOk = true;
            layoutOk = true;
            writeSignal("bob-video-controls-" + fullscreenId);
            next("confirmed distinct audio controls and camera flip");
        } else if (phase == 9 && ended(s, fullscreenId, PlayerCallState.EndReason.HUNG_UP)) {
            require(!VoiceCallHud.hasIncomingCall() && PlayerIncomingCallUi.fullscreenVideo() == null,
                    "hangup retained incoming UI");
            group = new TwoPlayerGroupCallAcceptance(mc, role, peer);
        }
    }
    @SubscribeEvent public static void beforeFrame(RenderFrameEvent.Pre event) {
        captureReadyAtFrameStart = false;
        if (!activeFixture()) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            // The render that finishes a transition can still have painted its outgoing page.
            captureReadyAtFrameStart = phoneReady(mc);
        } catch (Exception e) {
            finish(mc, e.toString());
        }
    }

    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        renderedFrames++;
        if (!captureReadyAtFrameStart || !activeFixture()) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (!phoneReady(mc)) return;
            if (group != null) {
                group.frame(mc);
                return;
            }
            var state = PlayerCallClient.snapshot();
            if (role.equals("Bob")) {
                if (phase == 1 && !voiceBannerCaptured && matches(state, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)
                        && ringtonePlaying(mc) && bannerReady(state)) {
                    capture(mc, "incoming-call-banner.png");
                    voiceBannerCaptured = true;
                } else if (phase == 3 && !videoBannerCaptured && matches(state, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)
                        && PhoneOverlay.getCurrentPage() == bubblePage && bannerReady(state)) {
                    capture(mc, "bob-incoming-video-bubble.png");
                    videoBannerCaptured = true;
                } else if (phase == 7 && !fullscreenCaptured) {
                    var incoming = PlayerIncomingCallUi.fullscreenVideo();
                    require(incoming != null && fullscreenId.equals(incoming.callId()), "expected fullscreen ringing");
                    require(!VoiceCallHud.hasIncomingCall(), "fullscreen and bubble routes are both visible");
                    capture(mc, "bob-incoming-fullscreen.png");
                    fullscreenCaptured = true;
                }
            }
            if (!connectedCaptured && videoVisible(state)) {
                capture(mc, role.toLowerCase(Locale.ROOT) + "-connected-video.png");
                connectedCaptured = true;
            } else if (role.equals("Alice") && phase == 10 && !minimizedCaptured && connected(state) && suspendedBannerRendered()) {
                capture(mc, "alice-video-minimized.png");
                minimizedCaptured = true;
            } else if (role.equals("Alice") && phase == 11 && !restoredCaptured
                    && PhoneOverlay.getCurrentPage() == minimizedPage && videoVisible(state)) {
                capture(mc, "alice-video-restored.png");
                restoredCaptured = true;
            }
        } catch (Exception e) {
            trace.add("capture failure " + e);
            finish(mc, e.toString());
        }
    }

    private static boolean activeFixture() {
        return !finished && role != null && PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile"));
    }

    private static boolean videoVisible(PlayerCallState state) {
        if (!connected(state) || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page)
                || !page.hasActiveVideo() || PlayerCallRemoteVideoTexture.location(fullscreenId) == null) return false;
        require(PlayerIncomingCallUi.fullscreenVideo() == null && !VoiceCallHud.hasIncomingCall(),
                "connected video retained incoming UI");
        return true;
    }

    static void capture(Minecraft mc, String file) throws Exception {
        Files.createDirectories(output());
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(output().resolve(file));
        }
        trace.add(file + " screen=" + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight()
                + " GUI scale=" + mc.getWindow().getGuiScale() + " FOV=" + mc.options.fov().get()
                + " pitch=" + mc.player.getXRot() + " mode=" + PhoneOverlay.getRenderMode());
    }

    private static boolean ringtonePlaying(Minecraft mc) throws Exception {
        SimpleSoundInstance sound = (SimpleSoundInstance) staticField(PlayerIncomingCallUi.class, "sound");
        return sound != null && mc.getSoundManager().isActive(sound);
    }

    private static boolean connected(PlayerCallState state) {
        return fullscreenId != null && matches(state, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.CONNECTED)
                && fullscreenId.equals(state.callId());
    }

    private static boolean sameRingingCall(PlayerCallState state) {
        return matches(state, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)
                && fullscreenId.equals(state.callId());
    }

    private static boolean prepareFloatingPhone(Minecraft mc) throws Exception {
        if (mc.screen != null || mc.getCameraEntity() != mc.player || mc.noRender
                || !PlayerCallClient.available() || !PlayerCallMediaClient.available()) return false;
        if (!PhoneOverlay.isFloatingScreen()) {
            PhoneOverlay.toggle();
            return false;
        }
        return phoneReady(mc);
    }

    static boolean phoneReady(Minecraft mc) throws Exception {
        return !mc.options.hideGui && PhoneOverlay.isFloatingScreen() && PhoneOverlay.isOperatingPhone()
                && fullHeight() > 0 && ready();
    }

    private static void putAwayHandset(Minecraft mc) {
        if (!PhoneOverlay.isHoldingPhone()) return;
        Inventory inventory = mc.player.getInventory();
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (inventory.getItem(slot).isEmpty()) {
                inventory.selected = slot;
                break;
            }
        }
        require(!PhoneOverlay.isHoldingPhone(), "could not put the starter phone away by selecting an empty hotbar slot");
    }

    private static Path output() { return Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); }
    static Path signal(String name) { return output().getParent().resolve("call-layout-" + name + ".signal"); }
    static void writeSignal(String name) throws Exception {
        Files.createDirectories(output().getParent());
        Files.writeString(signal(name), name);
    }

    private static boolean callerObservedRinging(PlayerCallState state) {
        return Files.exists(signal("alice-ringing-" + state.callId()));
    }

    private static int fullHeight() throws Exception { return (int) staticField(PhoneOverlay.class, "phoneTotalHeight"); }

    static void clickFullscreenAccept() throws Exception {
        var method = IncomingVideoCallScreen.class.getDeclaredMethod("button", int.class, int.class, boolean.class);
        method.setAccessible(true);
        clickButton(method.invoke(null, PhoneOverlay.getPhoneWidth(), fullHeight(), true));
    }

    static java.lang.reflect.Method controlMethod(VideoCallPage page, String method) {
        return Arrays.stream(page.getClass().getDeclaredMethods()).filter(m -> m.getName().equals(method))
                .findFirst().orElseThrow();
    }

    private static Object controlIcon(java.lang.reflect.Method method, String name) {
        return Arrays.stream(method.getParameterTypes()[0].getEnumConstants())
                .filter(c -> ((Enum<?>) c).name().equals(name)).findFirst().orElseThrow();
    }

    private static Object control(VideoCallPage page, String name) throws Exception {
        var method = controlMethod(page, "controlButton");
        method.setAccessible(true);
        return method.invoke(page, controlIcon(method, name), PhoneOverlay.getPhoneWidth(), fullHeight());
    }

    static void clickControl(VideoCallPage page, String name) throws Exception { clickButton(control(page, name)); }

    private static void clickButton(Object control) throws Exception {
        int size = (int) field(control, "size");
        double x = (int) field(control, "x") + size / 2.0;
        double y = (int) field(control, "y") + size / 2.0;
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }

    private static void assertVideoLayout(VideoCallPage page) throws Exception {
        require(page.isPlayerCall() && page.matchesPlayer(peer) && page.hasActiveVideo(), "wrong connected video page");
        var method = controlMethod(page, "hasControl");
        method.setAccessible(true);
        List<String> visible = new ArrayList<>();
        for (Object icon : method.getParameterTypes()[0].getEnumConstants()) {
            if ((boolean) method.invoke(page, icon)) visible.add(((Enum<?>) icon).name());
        }
        require(visible.equals(List.of("MINIMIZE", "FLIP", "MIC", "SPEAKER", "HANGUP")), "unexpected controls " + visible);
        Object mic = control(page, "MIC"), speaker = control(page, "SPEAKER"), end = control(page, "HANGUP");
        int mx = (int) field(mic, "x"), sx = (int) field(speaker, "x"), ex = (int) field(end, "x");
        int y = (int) field(speaker, "y");
        int size = (int) field(speaker, "size");
        require(mx < sx && sx < ex && sx - mx == ex - sx
                && (int) field(mic, "y") == y && (int) field(end, "y") == y
                && y > fullHeight() / 2 && Math.abs(2 * sx + size - PhoneOverlay.getPhoneWidth()) <= 1,
                "player bottom controls are not one centered row");
        Object min = control(page, "MINIMIZE"), flip = control(page, "FLIP");
        require((int) field(min, "y") == (int) field(flip, "y") && (int) field(min, "y") < y - size
                && (int) field(min, "x") <= mx && (int) field(flip, "x") > sx, "unexpected top control positions");
    }

    static Object staticField(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static void requireRequest(Operation operation) {
        var pending = PlayerCallClient.pending();
        require(pending != null && pending.operation() == operation, "phone click did not send " + operation);
    }
    private static boolean matches(PlayerCallState s, PlayerCallState.Kind k, PlayerCallState.Phase p) {
        return s != null && s.kind() == k && s.phase() == p;
    }
    private static boolean ended(PlayerCallState s, UUID id, PlayerCallState.EndReason reason) {
        return s != null && s.callId().equals(id) && s.phase() == PlayerCallState.Phase.ENDED && s.endReason() == reason;
    }
    private static boolean bannerReady(PlayerCallState state) throws Exception {
        Object banner = staticField(VoiceCallHud.class, "realBanner");
        return bannerReady(state, banner, instanceField(banner, "y").getInt(banner));
    }
    private static boolean bannerReady(PlayerCallState state, Object banner, int top) throws Exception {
        PlayerIncomingCallUi.IncomingCall bubble = PlayerIncomingCallUi.bubble();
        UUID callId = state.callId();
        return state.phase() == PlayerCallState.Phase.RINGING
                && bubble != null && bubble.maid() == null && peer.equals(bubble.playerId())
                && callId.equals(bubble.id()) && bubble.video() == (state.kind() == PlayerCallState.Kind.VIDEO)
                && callId.equals(staticField(VoiceCallHud.class, "renderedIncoming"))
                && callId.equals(field(banner, "identity")) && top == PhoneStatusBanner.margin();
    }
    static boolean suspendedBannerRendered() throws Exception {
        return Boolean.TRUE.equals(staticField(VoiceCallHud.class, "suspendedRendered"));
    }
    private static boolean ready() throws Exception {
        for (String name : List.of("transTween", "launchActive", "containerAnim")) {
            Field f = PhoneOverlay.class.getDeclaredField(name); f.setAccessible(true); Object v = f.get(null);
            if (name.equals("transTween") && v != null || name.equals("launchActive") && (boolean) v
                    || name.equals("containerAnim") && !v.toString().equals("IDLE")) return false;
        }
        return true;
    }
    private static void clickIncoming(PlayerCallState expected, boolean accept) throws Exception {
        PlayerCallState current = PlayerCallClient.snapshot();
        Object banner = staticField(VoiceCallHud.class, "realBanner");
        int top = instanceField(banner, "y").getInt(banner);
        require(matches(current, expected.kind(), PlayerCallState.Phase.RINGING)
                        && expected.callId().equals(current.callId()) && bannerReady(current, banner, top),
                "private ringing banner changed before click " + expected.callId() + " top=" + top);
        int size = PhoneStatusBanner.button();
        double x = PhoneOverlay.getPhoneWidth() - 2 * PhoneStatusBanner.margin() - size / 2.0;
        if (accept) x -= size + PhoneStatusBanner.gap();
        int buttonY = top + (PhoneStatusBanner.height() - size) / 2;
        click(x, buttonY + size / 2.0);
    }
    static void click(double x, double y) {
        trace.add("phone click " + x + "," + y);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
    }
    static Object field(Object object, String name) throws Exception {
        return instanceField(object, name).get(object);
    }
    private static Field instanceField(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
    static Object invoke(Object object, String name, Class<?>[] types, Object... args) throws Exception {
        var m = object.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(object, args);
    }
    private static boolean clickChatTool(int tool) throws Exception {
        return clickChatTool((ChatPage) PhoneOverlay.getCurrentPage(), tool, 0);
    }

    static boolean clickChatTool(ChatPage page, int tool, int offset) throws Exception {
        if ((int) field(page, "extPanelIcon") != 4) {
            panelClickFrame = renderedFrames;
            trace.add("Opening chat tools for tool " + tool + " in phase " + phase);
            int slot = Math.max(1, PhoneOverlay.getPhoneWidth() / 5);
            click(4 * slot + slot / 2.0, PhoneOverlay.getPhoneHeight() - 3.0 + PhoneOverlay.getStatusBarHeight() + offset);
            return false;
        }
        int targetHeight = (int) invoke(page, "targetPanelHeight", new Class<?>[0]);
        if (renderedFrames <= panelClickFrame || field(page, "panelTween") != null
                || (int) field(page, "drawnPanelIcon") != 4
                || targetHeight <= 0 || (int) field(page, "drawnPanelHeight") != targetHeight) {
            return false;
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
        click(centerX, centerY + PhoneOverlay.getStatusBarHeight() + offset);
        return true;
    }
    private static void next(String event) { trace.add(event); phase++; phaseAt = System.nanoTime(); }
    static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create(); Map<String, Object> checks = new LinkedHashMap<>();
            Map<String, Boolean> results = "Alice".equals(role)
                    ? Map.of("alice-voice-ended", voiceOk, "alice-video-rejected", videoOk,
                            "alice-video-layout", layoutOk, "alice-video-minimize", minimizeOk)
                    : Map.of("bob-voice-controls", voiceOk, "bob-video-reject", videoOk,
                            "bob-video-fullscreen", fullscreenOk, "bob-video-layout", layoutOk);
            for (var entry : results.entrySet()) {
                String file = entry.getKey() + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", entry.getValue(), "reason", reason, "trace", trace)));
                var evidence = switch (entry.getKey()) {
                    case "bob-voice-controls" -> List.of(file, "incoming-call-banner.png");
                    case "bob-video-reject" -> List.of(file, "bob-incoming-video-bubble.png");
                    case "bob-video-fullscreen" -> List.of(file, "bob-incoming-fullscreen.png");
                    case "bob-video-layout" -> List.of(file, "bob-connected-video.png");
                    case "alice-video-layout" -> List.of(file, "alice-connected-video.png");
                    case "alice-video-minimize" -> List.of(file, "alice-video-minimized.png", "alice-video-restored.png");
                    default -> List.of(file);
                };
                checks.put(entry.getKey(), Map.of("status", entry.getValue() ? "passed" : "failed", "evidence", evidence));
            }
            TwoPlayerGroupCallAcceptance.publish(group, role, dir, gson, checks, reason);
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of(
                    "schema", 1, "profile", PROFILE, "completed", "completed".equals(reason), "checks", checks)));
        } catch (Throwable e) { System.err.println("call acceptance receipt failed: " + e); } finally { mc.stop(); }
    }
}
