package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class GalleryHitTest {
    @Test
    public void rejectsOutsideViewportBeforeApplyingScroll() {
        for (int[] spacing : new int[][]{{8, 6}, {4, 3}}) {
            int margin = spacing[0];
            int gap = spacing[1];
            int scroll = margin + 5;
            assertEquals(-1, hit(margin, -0.25, scroll, margin, gap));
            assertEquals(-1, hit(margin, -2, scroll, margin, gap));
            assertEquals(0, hit(margin, 0, scroll, margin, gap));
            assertEquals(-1, hit(-0.25, 0, scroll, margin, gap));
            assertEquals(-1, hit(100, 0, scroll, margin, gap));
            assertEquals(-1, hit(margin, 45, scroll, margin, gap));
        }
    }

    @Test
    public void respectsCellEdgesAndIncompleteLastRow() {
        for (int[] spacing : new int[][]{{8, 6}, {4, 3}}) {
            int margin = spacing[0];
            int gap = spacing[1];
            int step = 20 + gap;
            int scroll = margin + 5;
            assertEquals(0, hit(margin + 19.99, 14.99, scroll, margin, gap));
            assertEquals(-1, hit(margin + 20, 0, scroll, margin, gap));
            assertEquals(-1, hit(margin, 15, scroll, margin, gap));
            assertEquals(1, hit(margin + step, 0, scroll, margin, gap));
            assertEquals(3, hit(margin, step - 5, scroll, margin, gap));
            assertEquals(-1, hit(margin + step, step - 5, scroll, margin, gap));
            assertEquals(-1, hit(margin + step * 3, 0, scroll, margin, gap));
        }
    }

    private int hit(double x, double y, int scroll, int margin, int gap) {
        return GalleryPage.indexAt(x, y, 100, 45, scroll, margin, gap, 20, 4);
    }
}
