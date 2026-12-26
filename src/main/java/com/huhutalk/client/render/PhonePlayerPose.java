package com.huhutalk.client.render;

import com.huhutalk.api.phone.camera.CameraGrip;
import com.huhutalk.api.phone.camera.PhotoOrientation;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;

/** Render-scoped world player and camera pose state. */
public final class PhonePlayerPose {
    public static AbstractClientPlayer current;

    private PhonePlayerPose() {}

    public static int localCode() {
        var player = Minecraft.getInstance().player;
        if (player == null || ProPhoneHandRenderer.heldPhoneHand(player) == null
                || !PhoneOverlay.isCameraMode()
                || !(PhoneOverlay.getCurrentPage() instanceof CameraGrip page && page.gripActive())) return 0;
        return (page.cameraOrientation() == PhotoOrientation.LANDSCAPE ? 3 : 1)
                + (page.isSelfieMode() ? 1 : 0);
    }

    public static int remoteCode(AbstractClientPlayer player) { return PhonePoseClient.code(player); }

    public static int code(AbstractClientPlayer player) {
        return player == Minecraft.getInstance().player ? localCode() : remoteCode(player);
    }

    public static float gripProgress(AbstractClientPlayer player, int code) {
        if (player == Minecraft.getInstance().player && PhoneOverlay.getCurrentPage() instanceof CameraGrip page && page.gripActive()) {
            return page.gripProgress();
        }
        return PhonePoseClient.gripProgress(player);
    }
}
