package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

final class ModernTopAction {
    static final int INK = 0xFFFFFFFF;
    static final int ACCENT = 0xFFA63058;
    static final int DISABLED = 0xFF666666;
    private static final String GEAR = "⚙";

    record Rect(int x, int y, int width, int height) {
        boolean visible() {
            return width > 0 && height > 0;
        }

        int reservedWidth(int barWidth) {
            return visible() ? barWidth - x : 0;
        }

        boolean contains(double px, double py) {
            return visible() && px >= x && px < x + width && py >= y && py < y + height;
        }
    }

    private ModernTopAction() {}

    static Rect layout(int w, int h, int backHitWidth, int margin,
                       int desiredWidth, int desiredHeight, int minimumWidth, int minimumHeight) {
        int right = w - margin;
        int width = Math.min(desiredWidth, Math.min(w / 2, right - backHitWidth - 1));
        int height = Math.min(desiredHeight, h - 2);
        if (width < minimumWidth || height < minimumHeight) return new Rect(0, 0, 0, 0);
        return new Rect(right - width, (h - height) / 2, width, height);
    }

    private static float scale() {
        return PhoneText.scale(.8f);
    }

    static Rect textRect(Font font, String label, int w, int h, int backHitWidth) {
        int padding = 2 * PhoneText.px(5);
        int textWidth = PhoneText.width(font, label, scale());
        int textHeight = PhoneText.height(font, scale());
        return layout(w, h, backHitWidth, PhoneText.px(4), textWidth + padding,
                textHeight + PhoneText.px(6),
                Math.min(textWidth, PhoneText.width(font, "…", scale())) + padding, textHeight);
    }

    static Rect gearRect(Font font, int w, int h, int backHitWidth) {
        int size = Math.max(PhoneText.px(18), PhoneText.width(font, GEAR, scale()) + 2);
        return layout(w, h, backHitWidth, PhoneText.px(4), size, size, size,
                PhoneText.height(font, scale()));
    }

    private static void background(GuiGraphics g, int x, int y, Rect r, int color) {
        PhoneShapes.fillRoundedRect(g, x + r.x(), y + r.y(), r.width(), r.height(), r.height() / 2, color);
    }

    static void drawText(GuiGraphics g, Font font, int x, int y, Rect r, String label, int color) {
        if (!r.visible()) return;
        background(g, x, y, r, color);
        String shown = PhoneText.truncate(font, label, r.width() - 2 * PhoneText.px(5), scale());
        PhoneText.drawCenteredIn(g, font, shown, x + r.x(), y + r.y(), r.width(), r.height(), INK, scale());
    }

    static void drawGear(GuiGraphics g, Font font, int x, int y, Rect r, int color) {
        if (!r.visible()) return;
        background(g, x, y, r, color);
        int size = Math.min(PhoneText.px(13), Math.min(r.width(), r.height()) - 2);
        if (!ModernInk.icon(g, 6, x + r.x() + r.width() / 2, y + r.y() + r.height() / 2, size, INK)) {
            PhoneText.drawCenteredIn(g, font, GEAR, x + r.x(), y + r.y(), r.width(), r.height(), INK, scale());
        }
    }
}
