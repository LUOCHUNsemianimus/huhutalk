package com.huhutalk.debug;

import com.google.gson.GsonBuilder;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.PlayerIncomingCallScreen;
import com.huhutalk.phone.pages.PlayerCallPage;
import com.huhutalk.phone.pages.PlayerChatPage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.client.Minecraft;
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
            require(System.nanoTime() - started < 180_000_000_000L, "overall timeout phase=" + phase);
            require(phaseAt == 0 || System.nanoTime() - phaseAt < 60_000_000_000L, "phase timeout=" + phase);
            if (role == null) {
                role = System.getProperty("huhutalk.playerChatSmokeRole");
                require("Alice".equals(role) || "Bob".equals(role), "invalid role=" + role);
                require(ModList.get().isLoaded("huhutalk") && !ModList.get().isLoaded("touhou_little_maid"), "mod precondition");
                phaseAt = System.nanoTime();
            }
            if (mc.player == null || mc.level == null || mc.getConnection() == null) return;
            require(mc.player.getGameProfile().getName().equals("Huhu" + role), "identity mismatch");
            if (peer == null) {
                String name = role.equals("Alice") ? "HuhuBob" : "HuhuAlice";
                var info = mc.getConnection().getOnlinePlayers().stream().filter(p -> p.getProfile().getName().equals(name)).findFirst();
                if (info.isEmpty()) return;
                peer = info.get().getProfile().getId(); trace.add("peer=" + name + " " + peer);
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
            PhoneOverlay.pushPage(new PlayerChatPage(peer, "HuhuBob")); next("opened player chat");
        } else if (phase == 1 && ready()) {
            click(PhoneOverlay.getPhoneWidth() / 4.0, contentTop() + 10); next("clicked voice in chat");
        } else if (phase == 2 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)) {
            voiceId = s.callId(); next("voice ringing " + voiceId);
        } else if (phase == 3 && ended(s, voiceId, PlayerCallState.EndReason.HUNG_UP)) {
            voiceOk = true; PhoneOverlay.popPage(); next("voice ended on Alice");
        } else if (phase == 4 && PhoneOverlay.getCurrentPage() instanceof PlayerChatPage && ready()) {
            click(PhoneOverlay.getPhoneWidth() * 3.0 / 4, contentTop() + 10); next("clicked video in chat");
        } else if (phase == 5 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)) {
            videoId = s.callId(); next("video ringing " + videoId);
        } else if (phase == 6 && ended(s, videoId, PlayerCallState.EndReason.REJECTED)) {
            videoOk = true; trace.add("video rejected on Alice"); finish(mc, "completed");
        }
    }
    private static void bob(Minecraft mc, PlayerCallState s) throws Exception {
        if (phase == 0 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.RINGING)
                && mc.screen instanceof PlayerIncomingCallScreen screen) {
            Field field = PlayerIncomingCallUi.class.getDeclaredField("sound"); field.setAccessible(true);
            SimpleSoundInstance sound = (SimpleSoundInstance) field.get(null);
            require(sound != null && mc.getSoundManager().isActive(sound), "ringtone not playing");
            voiceId = s.callId(); int w = Math.min(260, screen.width - 16), x = (screen.width - w) / 2, y = (screen.height - 136) / 2;
            screen.mouseClicked(x + w * .75, y + 83, 0); next("ringtone playing; clicked accept " + voiceId);
        } else if (phase == 1 && matches(s, PlayerCallState.Kind.VOICE, PlayerCallState.Phase.CONNECTED)
                && s.callId().equals(voiceId) && PhoneOverlay.getCurrentPage() instanceof PlayerCallPage && ready()) {
            require(mc.screen == null && PhoneOverlay.isVisible(), "connected call page not visible");
            Field peerField = PlayerCallPage.class.getDeclaredField("peer"); peerField.setAccessible(true);
            require(peer.equals(peerField.get(PhoneOverlay.getCurrentPage())), "call page peer mismatch");
            var method = PhonePage.class.getDeclaredMethod("contentViewHeight"); method.setAccessible(true);
            int h = (int) method.invoke(PhoneOverlay.getCurrentPage());
            click(PhoneOverlay.getPhoneWidth() / 2.0, contentTop() + h - 28); next("connected page hangup clicked");
        } else if (phase == 2 && ended(s, voiceId, PlayerCallState.EndReason.HUNG_UP)) {
            voiceOk = true; next("voice ended after page control");
        } else if (phase == 3 && matches(s, PlayerCallState.Kind.VIDEO, PlayerCallState.Phase.RINGING)
                && mc.screen instanceof PlayerIncomingCallScreen screen) {
            videoId = s.callId(); screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0); next("Esc rejected video " + videoId);
        } else if (phase == 4 && ended(s, videoId, PlayerCallState.EndReason.REJECTED)) {
            require(!(mc.screen instanceof PlayerIncomingCallScreen), "rejected prompt remains");
            videoOk = true; finish(mc, "completed");
        }
    }
    private static boolean matches(PlayerCallState s, PlayerCallState.Kind k, PlayerCallState.Phase p) {
        return s != null && s.kind() == k && s.phase() == p;
    }
    private static boolean ended(PlayerCallState s, UUID id, PlayerCallState.EndReason reason) {
        return s != null && s.callId().equals(id) && s.phase() == PlayerCallState.Phase.ENDED && s.endReason() == reason;
    }
    private static boolean ready() throws Exception {
        for (String name : List.of("transTween", "launchActive", "containerAnim")) {
            Field f = PhoneOverlay.class.getDeclaredField(name); f.setAccessible(true); Object v = f.get(null);
            if (name.equals("transTween") && v != null || name.equals("launchActive") && (boolean) v
                    || name.equals("containerAnim") && !v.toString().equals("IDLE")) return false;
        }
        return true;
    }
    private static int contentTop() throws Exception {
        var method = PhonePage.class.getDeclaredMethod("contentTop"); method.setAccessible(true);
        return PhoneOverlay.getStatusBarHeight() + (int) method.invoke(PhoneOverlay.getCurrentPage());
    }
    private static void click(double x, double y) {
        trace.add("phone click " + x + "," + y);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS);
        PhoneOverlay.handlePhoneLocalMouse(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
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
                checks.put(entry.getKey(), Map.of("status", entry.getValue() ? "passed" : "failed", "evidence", List.of(file)));
            }
            Files.writeString(dir.resolve("acceptance.json"), gson.toJson(Map.of("schema", 1, "profile", PROFILE, "completed", true, "checks", checks)));
        } catch (Throwable e) { System.err.println("call acceptance receipt failed: " + e); } finally { mc.stop(); }
    }
}
