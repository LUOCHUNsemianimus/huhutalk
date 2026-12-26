package com.huhutalk.phone.pages;

import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupChatMediaLayoutTest {
    @Test public void narrowImageFitsOnItsSenderSide() {
        for (boolean own : new boolean[]{false, true}) {
            for (boolean sticker : new boolean[]{false, true}) {
                int width = 48;
                var box = ChatImageLayout.fit(0, 20, width, own, sticker, new int[]{200, 100}, 20, 3);
                assertEquals(own ? width - 20 : 20, own ? box.left() + box.width() : box.left());
                assertTrue(box.left() >= 3);
                assertTrue(box.left() + box.width() <= width - 3);
                assertTrue(box.contains(box.left(), box.top()));
                assertFalse(box.contains(box.left() + box.width(), box.top()));
                assertFalse(box.contains(box.left(), box.top() + box.height()));
            }
        }
    }

    @Test public void attachmentTargetsExcludeCaptionsAndSpacing() {
        var control = new ChatPage.TextBubbleMetrics(List.of(), 24, 20, 0, 20, 2, 14, 3);
        var item = new GroupChatMediaLayout(control, 21, 30, 0, 3);
        assertEquals(23, item.captionOffset());
        assertEquals(53, item.height());
        assertTrue(GroupChatMediaLayout.contains(20, 10, 24, 20, 43, 29));
        assertFalse(GroupChatMediaLayout.contains(20, 10, 24, 20, 43, 30));
        assertFalse(GroupChatMediaLayout.contains(20, 10, 24, 20, 43, 33));

        var captionedImage = new GroupChatMediaLayout(null, 24, 30, 26, 3);
        assertEquals(33, captionedImage.imageOffset());
        assertEquals(59, captionedImage.height());
        var bareImage = new GroupChatMediaLayout(null, 0, 0, 26, 3);
        assertEquals(0, bareImage.imageOffset());
        assertEquals(26, bareImage.height());
    }
}
