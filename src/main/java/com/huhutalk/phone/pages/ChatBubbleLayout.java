package com.huhutalk.phone.pages;

/** Horizontal text geometry, shared by measuring, rendering and hit testing. */
final class ChatBubbleLayout {
    record Geometry(int avatar, int edge, int inset, int pad, int maxWidth) {}

    static float lineScale(float scale, int lineWidth, int availableWidth) {
        return lineWidth <= 0 ? scale : Math.min(scale, (float) Math.max(0, availableWidth) / lineWidth);
    }

    static Geometry modern(int width, int avatar, int edge, int gap, int pad, int glyphWidth, boolean quote) {
        if (width < 140) {
            edge = Math.min(edge, 3);
            gap = Math.min(gap, 3);
            avatar = Math.min(avatar, 14);
            pad = Math.min(pad, 4);
            int inset = avatar + edge + gap;
            int max = Math.max(1, Math.min(width - inset - edge, Math.round(width * .72f)));
            return new Geometry(avatar, edge, inset, Math.min(pad, Math.max(0, (max - glyphWidth) / 2)), max);
        }
        int target = Math.min(width, Math.max(1, glyphWidth));
        int available = Math.max(0, width - target);
        int perSide = quote ? available : available / 2;
        edge = Math.min(edge, perSide / 4);
        gap = Math.min(gap, perSide / 4);
        avatar = Math.min(avatar, Math.max(0, perSide - edge - gap));
        int inset = avatar + edge + gap;
        int max = Math.max(1, quote ? width - inset - edge : Math.min(width - 2 * inset, Math.round(width * .72f)));
        pad = Math.min(pad, Math.max(0, (max - target) / 2));
        return new Geometry(avatar, edge, inset, pad, max);
    }
}
