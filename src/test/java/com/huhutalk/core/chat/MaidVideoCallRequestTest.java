package com.huhutalk.core.chat;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MaidVideoCallRequestTest {
    @Test public void acceptsDirectVideoRequests() {
        assertTrue(MaidVideoCallRequest.matches("  给我打个视频电话！ "));
        assertTrue(MaidVideoCallRequest.matches("能给我打个视频吗？"));
        assertTrue(MaidVideoCallRequest.matches("Can you video call me?"));
    }

    @Test public void ordinaryConversationDoesNotRequestAnInvitation() {
        assertFalse(MaidVideoCallRequest.matches("别给我打视频"));
        assertFalse(MaidVideoCallRequest.matches("我想知道怎么给我打视频"));
        assertFalse(MaidVideoCallRequest.matches("“给我打视频”"));
        assertFalse(MaidVideoCallRequest.matches("我给你打视频"));
    }
}
