package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.event.ClientModEvents;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Drawing shared by the standalone camera's two modern layouts. */
public final class ModernCameraControls {
    private static final int BG = 0xFF151515, WHITE = 0xFFF8F8F8, ACCENT = 0xFFFFD56A;
    private ModernCameraControls() {}

    public static void watermark(GuiGraphics g, Font font, String text, int x, int y, int w, int h, int color) {
        float scale = Math.min(PhoneText.scale(.75f), (w - 8f) / Math.max(1, font.width(text)));
        ModernInk.draw(g, font, text, x + (w - font.width(text) * scale) / 2f, y + (h - font.lineHeight * scale) / 2f, color, scale);
    }
    private static String key(net.minecraft.client.KeyMapping mapping) {
        return mapping.getTranslatedKeyMessage().getString();
    }
    private static void text(GuiGraphics g, Font font, String value, int x, int y, int width, int color, float limit) {
        if (width <= 0) return;
        float scale = Math.min(PhoneText.scale(limit), width / (float)Math.max(1, font.width(value)));
        ModernInk.draw(g, font, value, x + (width - font.width(value) * scale) / 2f, y, color, scale);
    }
    private static void shutter(GuiGraphics g, int cx, int cy, int diameter, boolean pressed) {
        int d = Math.max(5, diameter - (pressed ? Math.max(2, diameter / 10) : 0));
        int x = cx - d / 2, y = cy - d / 2;
        PhoneShapes.fillRoundedRect(g, x, y, d, d, d / 2, WHITE);
        int gap = Math.max(1, d / 16);
        PhoneShapes.fillRoundedRect(g, x + gap, y + gap, d - 2 * gap, d - 2 * gap, d / 2, BG);
        int inset = Math.max(gap + 1, d / 8);
        PhoneShapes.fillRoundedRect(g, x + inset, y + inset, d - 2 * inset, d - 2 * inset, d / 2, WHITE);
    }
    private static void thumbnail(GuiGraphics g, String key, int x, int y, int size) {
        if (key == null || size < 4) return;
        var texture = PhotoLibrary.getOrLoadTexture(key);
        if (texture == null) return;
        int[] dimensions = PhotoLibrary.getTextureSize(key);
        PhoneShapes.fillRoundedRect(g, x, y, size, size, Math.max(1, size / 7), 0xFFBBBBBB);
        int inner = size - 2, radius = Math.max(1, inner / 7);
        g.flush();
        PhoneImages.drawCover(g, texture, x + 1, y + 1, inner, inner, dimensions[0], dimensions[1]);
        // Dark corner mask leaves a rounded silhouette without per-row texture blits.
        for (int row = 0; row < radius; row++) {
            int cut = (int)Math.ceil(radius - Math.sqrt(Math.max(0, radius * radius - (radius - row - 0.5) * (radius - row - 0.5))));
            g.fill(x + 1, y + 1 + row, x + 1 + cut, y + 2 + row, BG);
            g.fill(x + size - 1 - cut, y + 1 + row, x + size - 1, y + 2 + row, BG);
            g.fill(x + 1, y + size - 2 - row, x + 1 + cut, y + size - 1 - row, BG);
            g.fill(x + size - 1 - cut, y + size - 2 - row, x + size - 1, y + size - 1 - row, BG);
        }
    }
    private static void focus(GuiGraphics g, int left, int top, int width, int height) {
        int cx = left + width / 2, cy = top + height / 2;
        int length = Math.max(2, Math.min(6, Math.min(width, height) / 12));
        int color = 0x99FFFFFF;
        g.fill(left, top, left + length, top + 1, color);
        g.fill(left, top, left + 1, top + length, color);
        g.fill(left + width - length, top, left + width, top + 1, color);
        g.fill(left + width - 1, top, left + width, top + length, color);
        g.fill(left, top + height - 1, left + length, top + height, color);
        g.fill(left, top + height - length, left + 1, top + height, color);
        g.fill(left + width - length, top + height - 1, left + width, top + height, color);
        g.fill(left + width - 1, top + height - length, left + width, top + height, color);
        g.fill(cx - 2, cy, cx + 3, cy + 1, 0x99FFFFFF);
        g.fill(cx, cy - 2, cx + 1, cy + 3, 0x99FFFFFF);
    }
    private static void flip(GuiGraphics g, int cx, int cy, int size) {
        ModernInk.icon(g, 128, cx, cy, size, WHITE);
    }
    public static void portrait(GuiGraphics g, Font font, int x, int y, int w, int h, int nav,
                                int bottom, int left, int top, int right, boolean front, String photo, boolean pressed) {
        g.fill(x, y, x + w, y + nav, BG);
        String back = PhoneText.tr("gui.huhutalk.camera.back_hint", key(ClientModEvents.PHONE_BACK));
        String title = PhoneText.tr(front ? "gui.huhutalk.camera.selfie" : "gui.huhutalk.camera.photo");
        int third = w / 3;
        text(g, font, back, x + 2, y + 3, third - 4, WHITE, .85f);
        text(g, font, title, x + third, y + 3, third, ACCENT, .85f);
        String orient = PhoneText.tr("gui.huhutalk.camera.portrait", key(ClientModEvents.PHONE_CAMERA_ORIENTATION));
        text(g, font, orient, x + 2 * third, y + 3, w - 2 * third - 2, WHITE, .7f);
        focus(g, left, top, right - left, bottom - top);
        g.fill(x, bottom, x + w, y + h, BG);
        int bar = y + h - bottom, side = Math.max(1, w / 3), centerY = bottom + bar / 2;
        int size = Math.max(4, Math.min(bar - 12, side - 8));
        thumbnail(g, photo, x + (side - size) / 2, centerY - size / 2, size);
        int diameter = Math.max(5, Math.min(bar - 14, w / 5));
        shutter(g, x + w / 2, centerY - 2, diameter, pressed);
        text(g, font, key(ClientModEvents.PHONE_CLICK), x + side, bottom + bar - 9, side, WHITE, .65f);
        int rightX = x + 2 * side;
        int flipSize = Math.max(4, Math.min(16, side - 4));
        PhoneShapes.fillRoundedRect(g, rightX + side / 2 - flipSize / 2 - 2, centerY - 8 - flipSize / 2,
                flipSize + 4, flipSize + 4, (flipSize + 4) / 2, 0xFF393939);
        flip(g, rightX + side / 2, centerY - 6, flipSize);
        String facing = PhoneText.tr(front ? "gui.huhutalk.camera.front" : "gui.huhutalk.camera.back", key(ClientModEvents.PHONE_CAMERA_FACING));
        text(g, font, facing, rightX, bottom + bar - 9, side, WHITE, .6f);
    }
    public static void landscape(GuiGraphics g, Font font, int x, int y, int w, int h, int left, int top,
                                 int viewW, int viewH, boolean front, String photo, boolean pressed) {
        focus(g, left, top, viewW, viewH);
        int side = left - x, right = left + viewW, rightSide = x + w - right;
        String back = PhoneText.tr("gui.huhutalk.camera.back_hint", key(ClientModEvents.PHONE_BACK));
        text(g, font, back, x + 1, y + 3, side - 2, WHITE, .85f);
        String mode = PhoneText.tr(front ? "gui.huhutalk.camera.selfie" : "gui.huhutalk.camera.photo");
        text(g, font, mode, x + 1, y + h / 3, side - 2, ACCENT, .9f);
        int size = Math.max(0, Math.min(side - 10, h / 5));
        thumbnail(g, photo, x + (side - size) / 2, y + h - size - 4, size);
        int cx = right + rightSide / 2;
        int flipSize = Math.max(4, Math.min(rightSide - 12, h / 10));
        PhoneShapes.fillRoundedRect(g, cx - flipSize / 2 - 2, y + h / 6 - flipSize / 2 - 2,
                flipSize + 4, flipSize + 4, (flipSize + 4) / 2, 0xFF393939);
        flip(g, cx, y + h / 6, flipSize);
        String facing = PhoneText.tr(front ? "gui.huhutalk.camera.front" : "gui.huhutalk.camera.back", key(ClientModEvents.PHONE_CAMERA_FACING));
        text(g, font, facing, right, y + h / 4, rightSide, WHITE, .8f);
        shutter(g, cx, y + h / 2, Math.max(5, Math.min(Math.round(rightSide * .74f), h / 3)), pressed);
        text(g, font, key(ClientModEvents.PHONE_CLICK), right, y + h * 2 / 3, rightSide, WHITE, .8f);
        String orient = PhoneText.tr("gui.huhutalk.camera.landscape", key(ClientModEvents.PHONE_CAMERA_ORIENTATION));
        text(g, font, orient, right, y + h * 5 / 6, rightSide, WHITE, .8f);
    }
}
