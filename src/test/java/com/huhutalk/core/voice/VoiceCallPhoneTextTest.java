package com.huhutalk.core.voice;

import com.huhutalk.common.voice.VoiceCallState.Phase;
import com.huhutalk.core.voice.VoiceCallService.PhoneText;
import com.huhutalk.core.voice.VoiceCallService.PhoneTextInbox;
import org.junit.Test;

import static org.junit.Assert.*;

public class VoiceCallPhoneTextTest {
    @Test
    public void waitsForCurrentTurnAndKeepsSendOrder() {
        var inbox = new PhoneTextInbox();
        var first = new PhoneText("first", "quoted context", null);
        var second = new PhoneText("second", null, null);
        inbox.add(first);
        inbox.add(second);

        assertNull(inbox.poll(Phase.THINKING));
        assertNull(inbox.poll(Phase.SYNTHESIZING));
        assertNull(inbox.poll(Phase.SPEAKING));
        assertSame(first, inbox.poll(Phase.LISTENING));
        assertSame(second, inbox.poll(Phase.LISTENING));
        assertNull(inbox.poll(Phase.LISTENING));
    }

    @Test
    public void waitingMessagesAreBoundedAndBelongToOneCall() {
        var oldCall = new PhoneTextInbox();
        for (int index = 0; index < 8; index++) {
            oldCall.add(new PhoneText("message " + index, null, null));
        }
        assertTrue(oldCall.isFull());
        assertThrows(IllegalStateException.class, () -> oldCall.add(new PhoneText("excess", null, null)));
        assertNull(new PhoneTextInbox().poll(Phase.LISTENING));
        assertEquals("message 0", oldCall.poll(Phase.LISTENING).text());
        assertFalse(oldCall.isFull());
    }
}
