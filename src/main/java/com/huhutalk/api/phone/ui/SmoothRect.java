package com.huhutalk.api.phone.ui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;

/** Rounded solid fill with a one-framebuffer-pixel alpha fringe. No offscreen target. */
final class SmoothRect {
    private static final int STEPS = 8;
    private static final float[] COS = new float[4 * STEPS];
    static {
        for (int i = 0; i < COS.length; i++) COS[i] = (float) Math.cos(i * Math.PI / (2 * STEPS));
    }

    static void draw(GuiGraphics g, int x, int y, int w, int h, int r, int color) {
        float half = 0.5f / (float) Math.max(1, Minecraft.getInstance().getWindow().getGuiScale());
        float inside = r - half, outside = r + half;
        float cx = x + w * .5f, cy = y + h * .5f;
        Matrix4f pose = g.pose().last().pose();
        VertexConsumer v = g.bufferSource().getBuffer(RenderType.gui());
        int clear = color & 0xffffff;
        float ix = 0, iy = 0, ox = 0, oy = 0;
        // Walk clockwise, duplicating the normal at the ends of the straight sides.
        for (int j = 0; j <= 4 * (STEPS + 1); j++) {
            int corner = j / (STEPS + 1) % 4;
            int a = (corner * STEPS + j % (STEPS + 1)) % COS.length;
            float nx = COS[a], ny = COS[(a + 3 * STEPS) % COS.length];
            float bx = corner == 0 || corner == 3 ? x + w - r : x + r;
            float by = corner < 2 ? y + h - r : y + r;
            float u = bx + nx * inside, t = by + ny * inside;
            float p = bx + nx * outside, q = by + ny * outside;
            if (j != 0) {
                v.addVertex(pose, cx, cy, 0).setColor(color);
                v.addVertex(pose, u, t, 0).setColor(color);
                v.addVertex(pose, ix, iy, 0).setColor(color);
                v.addVertex(pose, cx, cy, 0).setColor(color);
                v.addVertex(pose, ix, iy, 0).setColor(color);
                v.addVertex(pose, u, t, 0).setColor(color);
                v.addVertex(pose, p, q, 0).setColor(clear);
                v.addVertex(pose, ox, oy, 0).setColor(clear);
            }
            ix = u; iy = t; ox = p; oy = q;
        }
    }
}
