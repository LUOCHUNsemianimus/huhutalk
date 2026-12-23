package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.*;

public class PanelThumbnailTest {
    @Test public void aPartialTileKeepsTheUnclippedSourceCoordinates() {
        assertEquals(new PanelThumbnail(12, 80, 31, 17, 21, 35),
                PanelThumbnail.clip(-9, 45, 52, 12, 80, 156, 180));
        assertEquals(new PanelThumbnail(138, 163, 18, 17, 0, 0),
                PanelThumbnail.clip(138, 163, 52, 12, 80, 156, 180));
    }

    @Test public void emptyAndTouchingEdgesAreNotDrawn() {
        assertNull(PanelThumbnail.clip(0, 0, 10, 10, 0, 80, 80));
        assertNull(PanelThumbnail.clip(0, 0, 10, 0, 10, 80, 80));
        assertNull(PanelThumbnail.clip(12, 80, 52, 0, 80, 156, 80));
        assertNull(PanelThumbnail.clip(12, 80, 0, 0, 0, 156, 180));
    }

    @Test public void animatedAndScrolledTilesStayInsideThePanel() {
        for (int size : new int[]{8, 26, 52, 104}) {
            for (int height = 0; height <= size + 12; height++) {
                int top = 288 - height;
                for (int x = 12 - size; x <= 156; x += 2) {
                    for (int y : new int[]{top - size / 2, top + 6, 286, 288}) {
                        var rect = PanelThumbnail.clip(x, y, size, 12, top, 156, 288);
                        if (rect == null) {
                            assertTrue(height == 0 || x + size <= 12 || x >= 156 || y + size <= top || y >= 288);
                            continue;
                        }
                        assertTrue(rect.x() >= 12 && rect.y() >= top);
                        assertTrue(rect.x() + rect.width() <= 156 && rect.y() + rect.height() <= 288);
                        assertEquals(x, rect.x() - rect.u());
                        assertEquals(y, rect.y() - rect.v());
                        assertTrue(rect.u() + rect.width() <= size && rect.v() + rect.height() <= size);
                    }
                }
            }
        }
    }
}
