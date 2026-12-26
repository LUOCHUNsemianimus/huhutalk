package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatToolsLayoutTest {
    @Test public void compactToolsKeepIconTargetsWhenLabelsDoNotFit() {
        ChatToolsLayout compact = new ChatToolsLayout(101, 6, 26, 11, 6, 3, true);
        assertEquals(0, compact.labelHeight);
        assertEquals(6, compact.tile);
        assertTrue(compact.visible(0));
        assertEquals(0, compact.hit(compact.x(0), compact.y(0)));
        ChatToolsLayout empty = new ChatToolsLayout(101, 0, 26, 11, 6, 3, true);
        assertFalse(empty.visible(0));
        assertEquals(-1, empty.hit(empty.x(0), empty.y(0)));
    }

    @Test public void compactLabelsUseAvailableHeightOnlyAtReadableSize() {
        assertEquals(0, new ChatToolsLayout(101, 11, 26, 11, 6, 3, true).labelHeight);
        assertEquals(5, new ChatToolsLayout(101, 12, 26, 11, 6, 3, true).labelHeight);
        assertEquals(11, new ChatToolsLayout(101, 60, 26, 11, 6, 3, true).labelHeight);
        assertEquals(3, new ChatToolsLayout(101, 8, 26, 3, 0, 3, true).labelHeight);
    }

    @Test public void width101AtSeveralFontScalesKeepsAllToolsInsideAndHittable() {
        for (int scale : new int[]{1, 2, 3, 4}) {
            for (int available : new int[]{20, 36, 70, 120}) {
                ChatToolsLayout layout = new ChatToolsLayout(101, available, 18 * scale, 8 * scale, 6);
                assertTrue(layout.height <= available);
                for (int i = 0; i < 3; i++) {
                    assertTrue(layout.x(i) >= 0 && layout.x(i) + layout.cellWidth(i) <= 101);
                    assertTrue(layout.y(i) >= 0 && layout.y(i) + layout.cellHeight <= layout.height);
                    assertTrue(layout.tile > 0);
                    assertEquals(i, layout.hit(layout.x(i) + layout.cellWidth(i) / 2.0, layout.y(i) + layout.tile / 2.0));
                }
                assertEquals(-1, layout.hit(-1, 0));
                assertEquals(-1, layout.hit(101, 0));
            }
        }
    }
}
