package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ChatItemBubbleTest {
    @Test public void iconsFitWithoutSpillingIntoTheAvatarGutter() {
        assertEquals(0, ChatItemBubble.shown(7, 23, 4, 16, 3));
        assertEquals(1, ChatItemBubble.shown(7, 24, 4, 16, 3));
        assertEquals(2, ChatItemBubble.shown(7, 43, 4, 16, 3));
        assertEquals(3, ChatItemBubble.shown(7, 100, 4, 16, 3));
    }
}
