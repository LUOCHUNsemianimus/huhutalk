package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatBubbleLayoutTest {
    @Test public void wideLayoutKeepsOriginalDimensions() {
        var g = ChatBubbleLayout.modern(240, 24, 12, 8, 16, 18, false);
        assertEquals(44, g.inset());
        assertEquals(16, g.pad());
        assertEquals(24, g.avatar());
        assertEquals(152, g.maxWidth());
    }

    @Test public void narrowLayoutReservesGlyphWidthForBothSidesAndQuotes() {
        for (boolean quote : new boolean[] {false, true}) {
            var g = ChatBubbleLayout.modern(101, 24, 12, 8, 24, 28, quote);
            assertTrue(g.maxWidth() - 2 * g.pad() >= 28);
            assertTrue(g.inset() + g.maxWidth() <= 101);
            assertTrue(g.avatar() + g.edge() <= g.inset());
        }
    }

    @Test public void onlyOversizedLinesAreScaledToTheirAvailableWidth() {
        assertEquals(2f, ChatBubbleLayout.lineScale(2f, 10, 20), 0f);
        assertEquals(2f, ChatBubbleLayout.lineScale(2f, 8, 20), 0f);
        assertEquals(1.25f, ChatBubbleLayout.lineScale(2f, 16, 20), 0f);
        assertEquals(2f, ChatBubbleLayout.lineScale(2f, 0, 20), 0f);
    }
}
