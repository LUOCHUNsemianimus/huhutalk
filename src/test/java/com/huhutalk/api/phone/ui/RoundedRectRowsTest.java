package com.huhutalk.api.phone.ui;

import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class RoundedRectRowsTest {
    @Test public void batchesMatchOriginalPixelsAndDoNotOverlap() {
        Random random = new Random(124112);
        for (int i = 0; i < 1500; i++) {
            int w = 8 + random.nextInt(50), h = 1 + random.nextInt(60);
            float top = random.nextInt(Math.min(w / 2, 12) + 1) + (i % 2 == 0 ? 0f : .5f);
            float bottom = random.nextInt(Math.min(w / 2, 12) + 1);
            boolean frame = (i % 3 == 0);
            int hx = random.nextInt(w + 10) - 5, hy = random.nextInt(h + 10) - 5;
            int hw = random.nextInt(w + 1), hh = random.nextInt(h + 1);
            int[][] expected = new int[h][w], actual = new int[h][w];
            for (int y = 0; y < h; y++) {
                int cut = 0;
                if (top > 0 && y < top) {
                    float dy = y;
                    cut = Math.max(cut, (int)Math.ceil(top - (float)Math.sqrt(Math.max(0f, top * top - (top - dy) * (top - dy)))));
                }
                if (bottom > 0 && y >= h - bottom) {
                    float dy = h - y;
                    cut = Math.max(cut, (int)Math.ceil(bottom - (float)Math.sqrt(Math.max(0f, bottom * bottom - (bottom - dy) * (bottom - dy)))));
                }
                for (int x = cut; x < w - cut; x++)
                    if (!frame || y < hy || y >= hy + hh || x < hx || x >= hx + hw) expected[y][x]++;
            }
            RoundedRectRows.draw(0, 0, w, h, top, bottom, frame, hx, hy, hw, hh, (x1,y1,x2,y2) -> {
                for (int y = y1; y < y2; y++) for (int x = x1; x < x2; x++) actual[y][x]++;
            });
            for (int y = 0; y < h; y++) assertArrayEquals("case " + i + " row " + y, expected[y], actual[y]);
        }
    }

    @Test public void longRunsReduceFillCallsIncludingFrame() {
        int[] calls = {0};
        RoundedRectRows.draw(0, 0, 100, 100, 8, 8, false, 0, 0, 0, 0, (a,b,c,d) -> calls[0]++);
        assertTrue(calls[0] < 100);
        calls[0] = 0;
        RoundedRectRows.draw(0, 0, 100, 100, 8, 8, true, 20, 20, 60, 60, (a,b,c,d) -> calls[0]++);
        assertTrue(calls[0] < 100);
    }
}
