package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ChatItemBubbleLayoutTest {
    @Test
    public void keepsOneIconInsideEvenAtOnePixel() {
        for (int width = 1; width < 80; width++) {
            int padding = ChatItemBubble.padding(width);
            int icon = ChatItemBubble.fittingIcon(width, 80);
            assertEquals(1, ChatItemBubble.shown(3, width, padding, icon, 6));
            assertEquals(width, 2 * padding + icon);
        }
    }

    @Test
    public void secondIconRequiresItsFullWidthAndGap() {
        assertEquals(1, ChatItemBubble.shown(3, 65, 6, 24, 6));
        assertEquals(2, ChatItemBubble.shown(3, 66, 6, 24, 6));
        assertEquals(3, ChatItemBubble.shown(8, 200, 6, 24, 6));
        assertEquals(0, ChatItemBubble.shown(0, 200, 6, 24, 6));
    }
}
