package com.huhutalk.client.render;

/** Client-side field of view shared by the local and outgoing front video feeds. */
public final class PlayerVideoFov {
    static final PlayerVideoFov FRONT = new PlayerVideoFov();

    private double degrees = 82.0;

    PlayerVideoFov() {}

    double degrees() {
        return degrees;
    }

    public static boolean scrollFrontPreview(boolean preview, boolean buttonHeld, double vertical) {
        return FRONT.scroll(preview, buttonHeld, vertical);
    }

    boolean scroll(boolean preview, boolean buttonHeld, double vertical) {
        if (!preview || !buttonHeld || !Double.isFinite(vertical) || vertical == 0.0) {
            return false;
        }
        degrees = Math.clamp(degrees + vertical * 5.0, 60.0, 105.0);
        return true;
    }
}
