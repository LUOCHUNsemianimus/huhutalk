package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatViewportTest {
    @Test public void narrowLargeFontsReserveIndependentRegions() {
        for (int[] c : new int[][]{{144, 43, 13, 11}, {132, 58, 18, 14}}) {
            ChatViewport v = new ChatViewport(c[0], c[1], c[2], c[3], 0, 3);
            int input = v.lines * (c[2] + 1) + 2 * v.padding;
            int available = c[0] - v.nav - v.row - input - 2 - v.messageReserve;
            ChatToolsLayout tools = new ChatToolsLayout(101, available, c[2] * 2, c[2], 6);
            assertTrue(v.nav > 0 && v.row >= c[2] + 1 && v.messageReserve > 0);
            assertTrue(tools.height > 0);
            for (int i = 0; i < 3; i++) {
                assertTrue(tools.tile > 0);
                assertEquals(i, tools.hit(tools.x(i) + tools.cellWidth(i) / 2.0, tools.y(i) + tools.tile / 2.0));
            }
        }
    }
    @Test public void classicPreservesSpacingUnlessHeightIsTight() {
        ChatViewport roomy = new ChatViewport(300, 17, 9, 4, 0, 3, true);
        assertEquals(17, roomy.nav);
        assertEquals(4, roomy.padding);
        assertEquals(17, roomy.row);
        ChatViewport tight = new ChatViewport(132, 34, 18, 8, 0, 3, true);
        int input = tight.lines * 19 + 2 * tight.padding;
        assertTrue(132 - tight.nav - tight.row - input - 2 - tight.messageReserve > 0);
        assertTrue(tight.padding < 8 || tight.nav < 34);
    }
    @Test public void compactBubbleUsesOppositeSideSpace() {
        ChatBubbleLayout.Geometry g = ChatBubbleLayout.modern(101, 24, 12, 8, 12, 12, false);
        assertTrue(g.maxWidth() - 2 * g.pad() >= 48);
        assertTrue(g.inset() + g.maxWidth() <= 101);
    }
}
