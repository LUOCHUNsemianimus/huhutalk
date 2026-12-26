package com.huhutalk.api.phone.ui;

/** Batches consecutive equal scanlines without changing their horizontal spans. */
public final class RoundedRectRows {
    private RoundedRectRows() {}

    @FunctionalInterface
    public interface Fill { void fill(int x1, int y1, int x2, int y2); }

    public static void draw(int x, int y, int w, int h, float top, float bottom,
                            boolean frame, int holeX, int holeY, int holeW, int holeH, Fill fill) {
        int startY = y, a = 0, b = 0, c = 0, d = 0;
        boolean first = true, left = false, right = false;
        for (int py = y; py < y + h; py++) {
            int cut = 0;
            if (top > 0 && py < y + top) {
                float dy = py - y;
                cut = Math.max(cut, (int) Math.ceil(top - (float) Math.sqrt(Math.max(0f, top * top - (top - dy) * (top - dy)))));
            }
            if (bottom > 0 && py >= y + h - bottom) {
                float dy = y + h - py;
                cut = Math.max(cut, (int) Math.ceil(bottom - (float) Math.sqrt(Math.max(0f, bottom * bottom - (bottom - dy) * (bottom - dy)))));
            }
            int rowStart = x + cut, rowEnd = x + w - cut;
            boolean split = frame && py >= holeY && py < holeY + holeH;
            boolean l = !split || holeX > rowStart;
            boolean r = split && holeX + holeW < rowEnd;
            int na = rowStart, nb = split ? Math.min(holeX, rowEnd) : rowEnd;
            int nc = Math.max(holeX + holeW, rowStart), nd = rowEnd;
            if (!first && (left != l || right != r || (l && (a != na || b != nb)) || (r && (c != nc || d != nd)))) {
                if (left) fill.fill(a, startY, b, py);
                if (right) fill.fill(c, startY, d, py);
                startY = py;
            }
            first = false; left = l; right = r; a = na; b = nb; c = nc; d = nd;
        }
        if (!first) {
            if (left) fill.fill(a, startY, b, y + h);
            if (right) fill.fill(c, startY, d, y + h);
        }
    }
}
