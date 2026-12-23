package com.huhutalk.debug;

import com.huhutalk.api.phone.camera.PhoneCameraPage;
import com.huhutalk.client.render.PhonePlayerPose;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.phone.PhoneOverlay;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

/** Coordinates actual local camera changes with screenshots of the remote player. */
@EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class PhonePosePairProbe {
    private static final int[] CODES = {1, 3, 4, 0};
    private static final String[] NAMES = {"portrait-rear", "landscape-rear", "landscape-selfie", "closed"};
    private static Path results;
    private static String role;
    private static int stage, frames;
    private static boolean started, opened, pushed, requested, captured, complete;
    private static boolean hudSaved, originalHideGui;
    private static long validSince, positionSince;
    private static Vec3 bobPosition, peerPosition;
    private static float bobYaw, bobPitch, peerYaw, peerPitch;
    private static PhoneCameraPage camera;
    private static Exception captureError;

    private PhonePosePairProbe() {}

    static boolean enabled() { return "1".equals(System.getenv("HUHUTALK_POSE_PAIR22")); }

    static boolean tick(Minecraft mc, String currentRole) throws Exception {
        if (captureError != null) throw captureError;
        if (!started) {
            role = currentRole;
            results = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput")).toAbsolutePath().normalize().getParent();
            Files.createDirectories(results);
            Files.writeString(file(role + "-ready"), "ready");
            started = true;
        }
        if (complete) return true;
        if (!Files.exists(file("placed"))) return false;
        if (role.equals("Bob") && !hudSaved) {
            originalHideGui = mc.options.hideGui;
            hudSaved = true;
            mc.options.hideGui = true;
        }
        if (role.equals("Alice")) alice(mc); else bob(mc);
        return complete;
    }

    private static void alice(Minecraft mc) throws Exception {
        if (stage < 4 && !requested) {
            if (stage == 0) {
                if (!mc.player.getMainHandItem().is(HuhuTalkItems.PHONE_SMART.get())) return;
                PhoneOverlay.toggle(); opened = true;
                camera = new PhoneCameraPage();
                PhoneOverlay.pushPage(camera); pushed = true;
            } else if (stage == 1) PhoneOverlay.toggleCameraOrientation();
            else if (stage == 2) PhoneOverlay.toggleCameraFacing();
            else { PhoneOverlay.popPage(); pushed = false; PhoneOverlay.toggle(); opened = false; }
            requested = true;
        }
        if (stage < 4 && requested && PhonePlayerPose.localCode() == CODES[stage]) {
            Path signal = file("stage-" + stage);
            if (!Files.exists(signal)) Files.writeString(signal, Integer.toString(CODES[stage]));
            if (Files.exists(file("ack-" + stage))) { stage++; requested = false; }
        }
        if (stage == 4) {
            if (!Files.exists(file("restore"))) Files.writeString(file("restore"), "restore");
            if (Files.exists(file("restored"))) {
                if (!Files.exists(file("Alice-done"))) Files.writeString(file("Alice-done"), "done");
                if (Files.exists(file("Bob-done"))) complete = true;
            }
        }
    }

    private static void bob(Minecraft mc) throws Exception {
        if (stage < 4 && Files.exists(file("stage-" + stage))) {
            if (captured) {
                Files.writeString(file("ack-" + stage), Integer.toString(CODES[stage]));
                stage++; frames = 0; validSince = 0; captured = false;
            }
            return;
        }
        if (stage == 4 && Files.exists(file("restored")) && Files.exists(file("Alice-done"))) {
            Files.writeString(file("Bob-done"), "done");
            restoreHud();
            complete = true;
        }
    }

    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!started || !"Bob".equals(role) || !hudSaved || stage >= 4 || captured || !Files.exists(file("stage-" + stage))) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (mc.level == null || mc.player == null) { resetStability(); return; }
            AbstractClientPlayer peer = mc.level.players().stream()
                    .filter(p -> p.getGameProfile().getName().equals("HuhuAlice")).findFirst().orElse(null);
            if (peer == null || !peer.getMainHandItem().is(HuhuTalkItems.PHONE_SMART.get())
                    || PhonePlayerPose.remoteCode(peer) != CODES[stage]
                    || Math.abs(PhonePlayerPose.gripProgress(peer, CODES[stage])
                            - (CODES[stage] >= 3 ? 1.0F : 0.0F)) > 0.001F) {
                resetStability(); return;
            }
            long now = System.nanoTime();
            if (validSince == 0) validSince = now;
            if (stage == 0 && !positionStable(mc, peer, now)) { frames = 0; return; }
            if (++frames < 12 || now - validSince < 1_300_000_000L) return;
            String name = "pose-peer-" + NAMES[stage] + ".png";
            Path output = Path.of(System.getProperty("huhutalk.playerChatSmokeOutput"));
            Files.createDirectories(output);
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                if (image == null) throw new IllegalStateException("pose screenshot unavailable");
                image.writeToFile(output.resolve(name));
            }
            Files.writeString(output.resolve("pose-peer.txt"), NAMES[stage] + " code=" + CODES[stage]
                    + " phone=true frames=" + frames + " screenshot=" + name + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            captured = true;
        } catch (Exception failure) { captureError = new IllegalStateException("pose capture failed", failure); }
    }

    private static void resetStability() {
        frames = 0;
        validSince = 0;
        positionSince = 0;
        bobPosition = null;
    }

    private static boolean positionStable(Minecraft mc, AbstractClientPlayer peer, long now) {
        Vec3 separation = mc.player.position().subtract(peer.position());
        if (Math.abs(separation.x) > 0.05 || Math.abs(separation.y) > 0.05
                || Math.abs(separation.z - 3.0) > 0.05
                || Mth.degreesDifferenceAbs(mc.player.getYRot(), 180.0F) > 0.1F
                || Math.abs(mc.player.getXRot()) > 0.1F
                || Mth.degreesDifferenceAbs(peer.getYRot(), 0.0F) > 0.1F
                || Math.abs(peer.getXRot()) > 0.1F) {
            positionSince = 0;
            bobPosition = null;
            return false;
        }
        if (bobPosition == null || bobPosition.distanceToSqr(mc.player.position()) > 0.0001
                || peerPosition.distanceToSqr(peer.position()) > 0.0001
                || Math.abs(bobYaw - mc.player.getYRot()) > 0.1F
                || Math.abs(bobPitch - mc.player.getXRot()) > 0.1F
                || Math.abs(peerYaw - peer.getYRot()) > 0.1F
                || Math.abs(peerPitch - peer.getXRot()) > 0.1F) {
            bobPosition = mc.player.position(); peerPosition = peer.position();
            bobYaw = mc.player.getYRot(); bobPitch = mc.player.getXRot();
            peerYaw = peer.getYRot(); peerPitch = peer.getXRot();
            positionSince = now;
        }
        return now - positionSince >= 3_000_000_000L;
    }

    static void close() {
        restoreHud();
        if (pushed) { PhoneOverlay.popPage(); pushed = false; }
        if (opened) { PhoneOverlay.toggle(); opened = false; }
        if (results != null) {
            try { Files.writeString(file("restore"), "restore"); }
            catch (java.io.IOException failure) { throw new IllegalStateException("pose restore signal failed", failure); }
        }
    }

    private static void restoreHud() {
        if (hudSaved) { Minecraft.getInstance().options.hideGui = originalHideGui; hudSaved = false; }
    }

    private static Path file(String suffix) { return results.resolve("pose-peer-" + suffix + ".signal"); }
}
