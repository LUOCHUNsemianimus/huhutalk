package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpaceForwardBubbleTest {
    @Test
    public void excerptPreservesWordsAcrossParagraphs() {
        assertEquals("第一段 second paragraph 最后一段",
                SpaceForwardBubble.excerpt("第一段\r\n\r\nsecond paragraph\t\n最后一段"));
        assertEquals("", SpaceForwardBubble.excerpt("\n\t　 "));
        assertEquals("", SpaceForwardBubble.excerpt(""));
    }

    @Test
    public void hitUsesDrawnRectangleWithoutAdjacentGap() {
        var card = new SpaceForwardBubble.Bounds(12, 24, 50, 30);
        assertTrue(card.contains(12, 24));
        assertTrue(card.contains(61.9, 53.9));
        assertFalse(card.contains(11.9, 24));
        assertFalse(card.contains(12, 23.9));
        assertFalse(card.contains(62, 24));
        assertFalse(card.contains(12, 54));
    }
}
