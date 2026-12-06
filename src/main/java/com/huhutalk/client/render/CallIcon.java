package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Shared pictograms for the call screens and chat tools. */
public enum CallIcon {
    ANSWER(191, 277), HANGUP(480, 268), INTERRUPT(773, 276), MIC(1070, 274),
    MIC_MUTED(180, 621), SPEAKER(492, 626), SPEAKER_MUTED(779, 631), MINIMIZE(1072, 627),
    FLIP(182, 992), VIDEO(472, 994), FILE(771, 991), MEMBERS(1072, 992);

    public static final int ANSWER_BACKGROUND = 0xFF50C673;
    public static final int HANGUP_BACKGROUND = 0xFFFF5861;

    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/icon/call_controls.png");
    private static final ResourceLocation DISC =
            ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/icon/call_button_disc.png");
    private static final int DISC_SIZE = 128;
    private static final int ATLAS_WIDTH = 1254;
    private static final int ATLAS_HEIGHT = 1254;
    private static final int REGION = 240;

    private final int centerX;
    private final int centerY;

    CallIcon(int centerX, int centerY) {
        this.centerX = centerX;
        this.centerY = centerY;
    }

    public void draw(GuiGraphics graphics, int x, int y, int size) {
        PhoneImages.drawRegion(graphics, TEXTURE, x, y, size, size,
                centerX - REGION / 2, centerY - REGION / 2,
                REGION, REGION, ATLAS_WIDTH, ATLAS_HEIGHT);
    }

    public void drawCentered(GuiGraphics graphics, int x, int y, int width, int height, int size) {
        draw(graphics, x + (width - size) / 2, y + (height - size) / 2, size);
    }

    public void drawButton(GuiGraphics graphics, int x, int y, int size, int background) {
        drawBackground(graphics, x, y, size, size, background);
        drawCentered(graphics, x, y, size, size, Math.max(1, size * 3 / 5));
    }

    public static void drawBackground(GuiGraphics graphics, int x, int y, int width, int height, int color) {
        if (width <= 0 || height <= 0) return;
        int diameter = Math.min(width, height);
        int top = y + (height - diameter) / 2;
        if (width != diameter) {
            int leftCap = diameter / 2;
            int rightCap = diameter - leftCap;
            graphics.fill(x + leftCap, top, x + width - rightCap, top + diameter, color);
            tint(graphics, color);
            try {
                PhoneImages.drawRegion(graphics, DISC, x, top, leftCap, diameter,
                        0, 0, DISC_SIZE / 2, DISC_SIZE, DISC_SIZE, DISC_SIZE);
                PhoneImages.drawRegion(graphics, DISC, x + width - rightCap, top, rightCap, diameter,
                        DISC_SIZE / 2, 0, DISC_SIZE / 2, DISC_SIZE, DISC_SIZE, DISC_SIZE);
            } finally {
                graphics.setColor(1f, 1f, 1f, 1f);
            }
        } else {
            tint(graphics, color);
            try {
                PhoneImages.draw(graphics, DISC, x, top, diameter, diameter, DISC_SIZE, DISC_SIZE);
            } finally {
                graphics.setColor(1f, 1f, 1f, 1f);
            }
        }
    }

    private static void tint(GuiGraphics graphics, int color) {
        graphics.setColor((color >>> 16 & 255) / 255f, (color >>> 8 & 255) / 255f,
                (color & 255) / 255f, (color >>> 24) / 255f);
    }

    public void drawWithLabel(GuiGraphics graphics, Font font, String label, int x, int y,
                              int width, int height, int color, float scale) {
        if (width <= 0 || height <= 0) return;
        int size = Math.max(1, Math.min(height * 3 / 5, PhoneText.px(12)));
        int gap = Math.max(1, PhoneText.px(2));
        int inset = Math.max(1, PhoneText.px(3));
        int labelWidth = PhoneText.width(font, label, scale);
        if (size + gap + labelWidth > width - 2 * inset) {
            if (labelWidth <= width - 2 * inset) {
                PhoneText.drawCenteredIn(graphics, font, label, x, y, width, height, color, scale);
            } else {
                drawCentered(graphics, x, y, width, height, Math.min(width, size));
            }
            return;
        }
        int start = x + (width - size - gap - labelWidth) / 2;
        draw(graphics, start, y + (height - size) / 2, size);
        PhoneText.drawCenteredIn(graphics, font, label, start + size + gap, y,
                labelWidth, height, color, scale);
    }
}
