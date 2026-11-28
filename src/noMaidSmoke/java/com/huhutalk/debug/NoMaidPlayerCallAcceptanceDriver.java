package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallHud;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.lwjgl.glfw.GLFW;

/** Two real clients exercise the phone controls and authoritative call snapshots. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class NoMaidPlayerCallAcceptanceDriver {
    private static final String PROFILE = "no-maid-player-call";
    private static final List<String> trace = new ArrayList<>();
    private static String role, lastState = "";
    private static UUID peer, voiceId, videoId;
    private static long started, phaseAt;
    private static int phase;
    private static boolean finished, voiceOk, videoOk;
    private NoMaidPlayerCallAcceptanceDriver() {}

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!PROFILE.equals(System.getProperty("huhutalk.playerChatSmokeProfile")) || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (started == 0) started = System.nanoTime();
        try {
            require(System.nanoTime() - started < 245_000_000_000L, "overall timeout phase=" + phase);
            require(phaseAt == 0 || System.nanoTime() - phaseAt < 60_000_000_000L, "phase timeout=" + phase);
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
            PlayerCallState s = PlayerCallClient.snapshot();
            String now = String.valueOf(s) + " pending=" + PlayerCallClient.pending() + " screen=" + mc.screen + " page=" + PhoneOverlay.getCurrentPage();
            if (!now.equals(lastState)) { trace.add(now); lastState = now; }
            if (role.equals("Alice")) alice(mc, s); else bob(mc, s);
        } catch (Throwable e) { trace.add("failure " + e); finish(mc, e.toString()); }
    }
    private static void alice(Minecraft mc, PlayerCallState s) throws Exception {
        if (phase == 0 && mc.screen == null) {
            if (!PhoneOverlay.isVisible()) PhoneOverlay.toggle();
            PhoneOverlay.pushPage(new ChatPage(peer, "HuhuBob")); next("opened player chat");
        } else if (phase == 1 && ready()) {
            dialTool(2); if (hasDialRequest()) next("clicked voice in chat");
        } else if (phase == 2 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)) {
            require(!VoiceCallHud.hasIncomingCall() && PhoneOverlay.getCurrentPage() instanceof ChatPage, "outgoing voice left the chat or showed a banner");
            voiceId = s.callId(); next("voice ringing " + voiceId);
        } else if (phase == 3 && ended(s, voiceId, PlayerCallState.EndReason.HUNG_UP)) {
            voiceOk = true; next("voice ended on Alice");
        } else if (phase == 4 && PhoneOverlay.getCurrentPage() instanceof ChatPage && ready()
                && System.nanoTime() - phaseAt > 1_100_000_000L) {
            dialTool(3); if (hasDialRequest()) next("clicked video in chat");
        } else if (phase == 5 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)) {
            require(!VoiceCallHud.hasIncomingCall() && PhoneOverlay.getCurrentPage() instanceof ChatPage, "outgoing video left the chat before acceptance");
            videoId = s.callId(); next("video ringing " + videoId);
        } else if (phase == 6 && ended(s, videoId, PlayerCallState.EndReason.REJECTED)) {
            videoOk = true; trace.add("video rejected on Alice"); finish(mc, "completed");
        }
    }
    private static void bob(Minecraft mc, PlayerCallState s) throws Exception {
        if (phase == 0 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)
                && mc.screen == null) {
            Field field = PlayerIncomingCallUi.class.getDeclaredField("sound"); field.setAccessible(true);
            SimpleSoundInstance sound = (SimpleSoundInstance) field.get(null);
            if (sound == null || !mc.getSoundManager().isActive(sound)) return;
            if (!PhoneOverlay.isVisible()) { PhoneOverlay.toggle(); return; }
            if (!ready() || !bannerReady(s.callId())) return;
            Path output = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput"));
            Files.createDirectories(output);
            RenderTarget target = mc.getMainRenderTarget();
            if (PhoneOverlay.isModelScreen()) {
                Field fbo = PhoneScreenTarget.class.getDeclaredField("fbo");
                fbo.setAccessible(true);
                target = (RenderTarget) fbo.get(null);
                if (target == null) return;
            }
            try (var image = Screenshot.takeScreenshot(target)) {
                image.writeToFile(output.resolve("incoming-call-banner.png"));
            }
            voiceId = s.callId(); clickIncoming(true); next("ringtone playing; clicked accept " + voiceId);
        } else if (phase == 1 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.CONNECTED)
                && s.callId().equals(voiceId) && PhoneOverlay.getCurrentPage() instanceof ChatPage chat && ready()) {
            require(mc.screen == null && PhoneOverlay.isVisible() && chat.matchesPlayer(peer), "connected peer chat not visible");
            require(!VoiceCallHud.hasIncomingCall(), "connected voice retained the incoming banner");
            dialTool(2);
            next("chat tool hangup clicked");
        } else if (phase == 2 && ended(s, voiceId, PlayerCallState.EndReason.HUNG_UP)) {
            voiceOk = true; next("voice ended after page control");
        } else if (phase == 3 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)
                && mc.screen == null) {
            if (!PhoneOverlay.isVisible()) { PhoneOverlay.toggle(); return; }
            if (!ready() || !bannerReady(s.callId())) return;
            videoId = s.callId(); clickIncoming(false); next("banner rejected video " + videoId);
        } else if (phase == 4 && ended(s, videoId, PlayerCallState.EndReason.REJECTED)
                && mc.screen == null) {
            videoOk = true; finish(mc, "completed");
        }
    }
    private static boolean hasDialRequest() {
        var pending = PlayerCallClient.pending();
        return pending != null && pending.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL;
    }
    private static boolean matches(PlayerCallState s, PlayerCallState.Kind k, PlayerCallState.Phase p) {
        return s != null && s.kind() == k && s.phase() == p;
    }
    private static boolean ended(PlayerCallState s, UUID id, PlayerCallState.EndReason reason) {
        return s != null && s.callId().equals(id) && s.phase() == PlayerCallState.Phase.ENDED && s.endReason() == reason;
    }
    private static boolean bannerReady(UUID callId) throws Exception {
        Field identity = VoiceCallHud.class.getDeclaredField("identity");
        Field started = VoiceCallHud.class.getDeclaredField("started");
        identity.setAccessible(true);
        started.setAccessible(true);
        return callId.equals(identity.get(null)) && System.nanoTime() - started.getLong(null) >= 250_000_000L;
    }
    private static boolean ready() throws Exception {
        for (String name : List.of("transTween", "launchActive", "containerAnim")) {
            Field f = PhoneOverlay.class.getDeclaredField(name); f.setAccessible(true); Object v = f.get(null);
            if (name.equals("transTween") && v != null || name.equals("launchActive") && (boolean) v
                    || name.equals("containerAnim") && !v.toString().equals("IDLE")) return false;
        }
        return true;
    }
    private static void clickIncoming(boolean accept) throws Exception {
        double x = PhoneOverlay.getPhoneWidth() - 2 * PhoneStatusBanner.margin() - PhoneStatusBanner.button() / 2.0;
        if (accept) x -= PhoneStatusBanner.button() + PhoneStatusBanner.gap();
        Field visible = VoiceCallHud.class.getDeclaredField("visibleY");
        visible.setAccessible(true);
        click(x, visible.getInt(null) + PhoneStatusBanner.height() / 2.0);
    }
    private static void click(double x, double y) {
        trace.add("phone click " + x + "," + y);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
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
    private static void next(String event) { trace.add(event); phase++; phaseAt = System.nanoTime(); }
    private static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }
    private static void finish(Minecraft mc, String reason) {
        if (finished) return; finished = true;
        try {
            Path dir = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")); Files.createDirectories(dir);
            var gson = new GsonBuilder().setPrettyPrinting().create(); Map<String, Object> checks = new LinkedHashMap<>();
            Map<String, Boolean> results = "Alice".equals(role)
                    ? Map.of("alice-voice-ended", voiceOk, "alice-video-rejected", videoOk)
                    : Map.of("bob-voice-controls", voiceOk, "bob-video-reject", videoOk);
            for (var entry : results.entrySet()) {
                String file = entry.getKey() + ".json";
                Files.writeString(dir.resolve(file), gson.toJson(Map.of("ok", entry.getValue(), "reason", reason, "trace", trace)));
                var evidence = entry.getKey().equals("bob-voice-controls")
                        ? List.of(file, "incoming-call-banner.png") : List.of(file);
                checks.put(entry.getKey(), Map.of("status", entry.getValue() ? "passed" : "failed", "evidence", evidence));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("call acceptance receipt failed: " + e); } finally { mc.stop(); }
    }
}
