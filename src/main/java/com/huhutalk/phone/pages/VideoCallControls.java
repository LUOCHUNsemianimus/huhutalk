package com.huhutalk.phone.pages;

import com.huhutalk.client.render.CallIcon;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

final class VideoCallControls {
    enum Icon {
        MINIMIZE(CallIcon.MINIMIZE), FLIP(CallIcon.FLIP), INTERRUPT(CallIcon.INTERRUPT),
        MIC(CallIcon.MIC), SPEAKER(CallIcon.SPEAKER), ANSWER(CallIcon.ANSWER), HANGUP(CallIcon.HANGUP);

        private final CallIcon glyph;

        Icon(CallIcon glyph) {
            this.glyph = glyph;
        }

        CallIcon glyph(boolean muted) {
            if (muted && this == MIC) return CallIcon.MIC_MUTED;
            if (muted && this == SPEAKER) return CallIcon.SPEAKER_MUTED;
            return glyph;
        }
    }

    record Button(int x, int y, int size) {
        boolean hit(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size;
        }

        void draw(GuiGraphics graphics, int originX, int originY, Icon icon, int color, boolean muted) {
            draw(graphics, originX, originY, icon, color, muted, false);
        }

        void draw(GuiGraphics graphics, int originX, int originY, Icon icon, int color, boolean muted, boolean hover) {
            int left = originX + x;
            int top = originY + y;
            if (!ChatPage.modern()) {
                icon.glyph(muted).drawButton(graphics, left, top, size, color);
                return;
            }
            int radius = size / 2;
            int background = modernColor(color);
            if (hover && color != DISABLED) {
                PhoneShapes.fillRoundedRect(graphics, left - 1, top - 1, size + 2, size + 2, radius + 1, 0xB8FFF2F9);
                if (color == NEUTRAL) background = 0xFF70596F;
            }
            PhoneShapes.fillRoundedRect(graphics, left, top, size, size, radius, background);
            int side = Math.max(1, Math.round(size * (icon == Icon.HANGUP || icon == Icon.ANSWER ? .57f : .51f)));
            drawGlyph(graphics, icon.glyph(muted), left + size / 2f, top + size / 2f, side, color);
        }
    }

    static final int NEUTRAL = 0xFFF9F5F6;
    static final int DISABLED = 0xFFAD9FA6;
    static final int MUTED = 0xFFFFC2CE;
    static final int ANSWER = CallIcon.ANSWER_BACKGROUND;
    static final int HANGUP = CallIcon.HANGUP_BACKGROUND;

    private VideoCallControls() {}

    static int modernColor(int color) {
        return switch (color) {
            case ANSWER -> 0xFF168466;
            case HANGUP -> 0xFFE63558;
            case MUTED -> 0xFFFFD6E4;
            case DISABLED -> 0xFF655D6B;
            default -> 0xF4504158;
        };
    }

    static int foreground(int color) {
        return color == MUTED ? 0xFF902448 : color == DISABLED ? 0xFFD7CBD6 : 0xFFFFFAFD;
    }

    static void drawGlyph(GuiGraphics g, CallIcon glyph, float cx, float cy, int size, int color) {
        if (ModernInk.callIcon(g, glyph, cx, cy, size, foreground(color))) return;
        // Contrast for the original black texture when the modern atlas is unavailable.
        int x = Math.round(cx - size / 2f), y = Math.round(cy - size / 2f);
        PhoneShapes.fillRoundedRect(g, x - 1, y - 1, size + 2, size + 2, size / 2, 0xFFFFF5FA);
        g.flush();
        glyph.draw(g, x, y, size);
    }

    static void backdrop(GuiGraphics g, int x, int y, int w, int h) {
        g.fillGradient(x, y, x + w, y + h, 0xFF51334F, 0xFF201D31);
    }

    static void portrait(GuiGraphics g, int x, int y, int size, Runnable avatar) {
        int rim = Math.max(2, size / 12);
        PhoneShapes.fillRoundedRect(g, x - rim, y - rim, size + 2 * rim, size + 2 * rim,
                size / 2 + rim, 0x24FFB9DB);
        PhoneShapes.fillRoundedRect(g, x - 1, y - 1, size + 2, size + 2, size / 2 + 1, 0xFFFADBE9);
        if (avatar != null) ModernInbox.round(g, x, y, size, avatar);
    }

    static void caption(GuiGraphics g, String label, int left, int cy, int width, float scale, int ink) {
        var font = Minecraft.getInstance().font;
        if (width <= 0 || label == null || label.isBlank()) return;
        String fit = PhoneText.truncate(font, label, width, scale);
        ModernInk.draw(g, font, fit, left + (width - PhoneText.width(font, fit, scale)) / 2f,
                cy - PhoneText.height(font, scale) / 2f, ink, scale);
    }

    static Button bottomButton(int width, int height, int size, int gap, int margin, int count, int index) {
        int groupWidth = count * size + (count - 1) * gap;
        return new Button((width - groupWidth) / 2 + index * (size + gap), height - margin - size, size);
    }
}
