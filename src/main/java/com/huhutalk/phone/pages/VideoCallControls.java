package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import net.minecraft.client.gui.GuiGraphics;

final class VideoCallControls {
    enum Icon { MINIMIZE, FLIP, INTERRUPT, MIC, SPEAKER, ANSWER, HANGUP }

    record Button(int x, int y, int size) {
        boolean hit(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size;
        }

        void draw(GuiGraphics g, int originX, int originY, Icon icon, int color, boolean crossed) {
            int left = originX + x;
            int top = originY + y;
            PhoneShapes.fillRoundedRect(g, left, top, size, size, size / 2, color);
            var pose = g.pose();
            pose.pushPose();
            pose.translate(left + size * 0.22f, top + size * 0.22f, 0);
            float scale = size * 0.56f / 16;
            pose.scale(scale, scale, 1);
            switch (icon) {
                case MINIMIZE -> fill(g, 3, 7, 13, 9);
                case FLIP -> {
                    fill(g, 3, 3, 12, 5);
                    fill(g, 10, 1, 12, 7);
                    fill(g, 12, 2, 13, 6);
                    fill(g, 13, 3, 14, 5);
                    fill(g, 4, 11, 13, 13);
                    fill(g, 4, 9, 6, 15);
                    fill(g, 3, 10, 4, 14);
                    fill(g, 2, 11, 3, 13);
                }
                case INTERRUPT -> PhoneShapes.fillRoundedRect(g, 3, 3, 10, 10, 2, 0xFFFFFFFF);
                case MIC -> {
                    PhoneShapes.fillRoundedRect(g, 5, 1, 6, 9, 3, 0xFFFFFFFF);
                    fill(g, 2, 7, 4, 11);
                    fill(g, 12, 7, 14, 11);
                    fill(g, 3, 10, 13, 12);
                    fill(g, 7, 12, 9, 15);
                    fill(g, 5, 14, 11, 16);
                }
                case SPEAKER -> {
                    fill(g, 1, 5, 5, 11);
                    fill(g, 5, 4, 7, 12);
                    fill(g, 7, 2, 9, 14);
                    if (!crossed) {
                        fill(g, 11, 5, 12, 11);
                        fill(g, 13, 3, 14, 5);
                        fill(g, 13, 11, 14, 13);
                        fill(g, 14, 5, 15, 11);
                    }
                }
                case ANSWER, HANGUP -> {
                    if (icon == Icon.ANSWER) {
                        pose.translate(8, 8, 0);
                        pose.mulPose(com.mojang.math.Axis.ZP.rotationDegrees(45));
                        pose.translate(-8, -8, 0);
                    }
                    PhoneShapes.fillRoundedRect(g, 0, 5, 16, 5, 2, 0xFFFFFFFF);
                    fill(g, 1, 8, 5, 12);
                    fill(g, 11, 8, 15, 12);
                }
            }
            if (crossed) {
                pose.translate(8, 8, 0);
                pose.mulPose(com.mojang.math.Axis.ZP.rotationDegrees(45));
                g.fill(-9, -1, 9, 2, 0xFF361D24);
                fill(g, -9, 0, 9, 2);
            }
            pose.popPose();
        }
    }

    static final int NEUTRAL = 0xE530303A;
    static final int DISABLED = 0xFF62626D;
    static final int MUTED = 0xFF883D4C;
    static final int HANGUP = 0xFFD94F59;

    private VideoCallControls() {}

    static Button bottomButton(int width, int height, int size, int gap, int margin, int count, int index) {
        int groupWidth = count * size + (count - 1) * gap;
        return new Button((width - groupWidth) / 2 + index * (size + gap), height - margin - size, size);
    }

    private static void fill(GuiGraphics g, int x1, int y1, int x2, int y2) {
        g.fill(x1, y1, x2, y2, 0xFFFFFFFF);
    }
}
