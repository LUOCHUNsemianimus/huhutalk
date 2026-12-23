package com.huhutalk.phone.pages;

/** Visible portion of a square thumbnail, in phone coordinates. Right and bottom are exclusive. */
record PanelThumbnail(int x, int y, int width, int height, int u, int v) {
    static PanelThumbnail clip(int x, int y, int size, int left, int top, int right, int bottom) {
        int startX = Math.max(left, x);
        int startY = Math.max(top, y);
        int width = Math.min(right, x + size) - startX;
        int height = Math.min(bottom, y + size) - startY;
        if (width <= 0 || height <= 0) return null;
        return new PanelThumbnail(startX, startY, width, height, startX - x, startY - y);
    }
}
