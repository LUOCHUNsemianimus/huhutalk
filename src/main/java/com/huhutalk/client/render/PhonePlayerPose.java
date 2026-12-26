package com.huhutalk.client.render;

import com.huhutalk.api.phone.camera.CameraGrip;
import com.huhutalk.api.phone.camera.PhotoOrientation;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.client.player.AbstractClientPlayer;

/** Camera pose state for the local player and tracked peers. */
public final class PhonePlayerPose {
    // Render-thread state. The dispatcher consumes the pending world call before invoking a renderer.
    private static WorldGrip pending;
    private static WorldGrip active;

    public record WorldGrip(AbstractClientPlayer player, HumanoidArm arm, int code, float progress,
                            boolean twoHands) {
        public boolean front() {
            return (code & 1) == 0;
        }

        public boolean poses(HumanoidArm side) {
            return side == arm || twoHands;
        }
    }

    public static WorldGrip worldGrip(Entity entity) {
        return active != null && active.player() == entity ? active : null;
    }

    public static void dispatchWorld(WorldGrip grip, Runnable render) {
        WorldGrip previous = pending;
        pending = grip;
        try {
            render.run();
        } finally {
            pending = previous;
        }
    }

    public static void renderDispatched(Entity entity, Runnable render) {
        WorldGrip previousPending = pending;
        WorldGrip previousActive = active;
        pending = null;
        active = previousPending != null && previousPending.player() == entity ? previousPending : null;
        try {
            render.run();
        } finally {
            active = previousActive;
            pending = previousPending;
        }
    }

    public static WorldGrip capture(AbstractClientPlayer player) {
        int code = code(player);
        InteractionHand hand = ProPhoneHandRenderer.heldPhoneHand(player);
        if (code == 0 || hand == null) return null;
        HumanoidArm arm = physicalArm(player.getMainArm(), hand);
        boolean otherBusy = player.isUsingItem() && player.getUsedItemHand() != hand;
        return new WorldGrip(player, arm, code, gripProgress(player, code), twoHands(code, otherBusy));
    }

    static HumanoidArm physicalArm(HumanoidArm mainArm, InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND ? mainArm : mainArm.getOpposite();
    }

    static boolean twoHands(int code, boolean otherBusy) {
        return (code & 1) != 0 && !otherBusy;
    }

    private PhonePlayerPose() {}

    public static int localCode() {
        var player = Minecraft.getInstance().player;
        if (player == null || !player.isAlive() || ProPhoneHandRenderer.heldPhoneHand(player) == null
                || !PhoneOverlay.isCameraMode()
                || !(PhoneOverlay.getCurrentPage() instanceof CameraGrip page && page.gripActive())) return 0;
        return (page.cameraOrientation() == PhotoOrientation.LANDSCAPE ? 3 : 1)
                + (page.isSelfieMode() ? 1 : 0);
    }

    public static int remoteCode(AbstractClientPlayer player) {
        return PhonePoseClient.code(player);
    }

    public static int code(AbstractClientPlayer player) {
        return player == Minecraft.getInstance().player ? localCode() : remoteCode(player);
    }

    public static float gripProgress(AbstractClientPlayer player, int code) {
        if (code == 0) return 0;
        if (player == Minecraft.getInstance().player && PhoneOverlay.getCurrentPage() instanceof CameraGrip page && page.gripActive()) {
            return page.gripProgress();
        }
        return PhonePoseClient.gripProgress(player);
    }
}
