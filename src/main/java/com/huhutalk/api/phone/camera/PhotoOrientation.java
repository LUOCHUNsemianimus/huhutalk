package com.huhutalk.api.phone.camera;

/** Output dimensions for a camera framing. */
public enum PhotoOrientation {
    PORTRAIT(400, 600), LANDSCAPE(600, 400);

    public final int width;
    public final int height;
    PhotoOrientation(int width, int height) { this.width = width; this.height = height; }
    public PhotoOrientation toggle() { return this == PORTRAIT ? LANDSCAPE : PORTRAIT; }
}
