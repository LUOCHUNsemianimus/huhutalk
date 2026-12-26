package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class SpaceForwardBubbleTest {
    @Test
    public void postReferenceRejectsMissingAndUnavailableIds() {
        assertFalse(SpaceForwardBubble.availableId(null));
        assertFalse(SpaceForwardBubble.availableId(GroupChat.UNAVAILABLE_SPACE_POST_ID));
        assertTrue(SpaceForwardBubble.availableId(new UUID(1L, 2L)));
    }

    @Test
    public void excerptCollapsesUnicodeWhitespace() {
        assertEquals("one two three", SpaceForwardBubble.excerpt("  one\n\ttwo\u3000three  "));
        assertEquals("", SpaceForwardBubble.excerpt("\n\u3000\t"));
    }

    @Test
    public void cardTargetsExcludeAvatarQuoteAndAdjacentRows() {
        var card = new SpaceForwardBubble.Bounds(31, 44, 110, 37);
        assertTrue(card.contains(31, 44));
        assertTrue(card.contains(140.9, 80.9));
        assertFalse(card.contains(30.9, 44));
        assertFalse(card.contains(31, 43.9));
        assertFalse(card.contains(141, 44));
        assertFalse(card.contains(31, 81));
    }

    @Test
    public void widthReservesAvatarInsetsAndCapsWideCards() {
        assertEquals(110, SpaceForwardBubble.width(200, 32, 110));
        assertEquals(24, SpaceForwardBubble.width(88, 32, 110));
        assertEquals(1, SpaceForwardBubble.width(60, 32, 110));
    }
}
