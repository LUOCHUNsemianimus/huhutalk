package com.huhutalk.core.voice;

import com.huhutalk.common.voice.VoiceCallState.Phase;
import com.huhutalk.network.C2SMaidChatPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class VoiceCallPhoneTextTest {
    @Test
    public void drainsInOrderOnlyWhenListening() {
        var inbox = new VoiceCallService.PhoneTextInbox();
        for (int i = 0; i < 8; i++) {
            inbox.add(new VoiceCallService.PhoneText("text " + i, null));
        }
        assertTrue(inbox.isFull());
        assertThrows(IllegalStateException.class,
                () -> inbox.add(new VoiceCallService.PhoneText("overflow", null)));
        assertNull(inbox.poll(Phase.THINKING));
        assertNull(inbox.poll(Phase.SYNTHESIZING));
        assertNull(inbox.poll(Phase.SPEAKING));
        for (int i = 0; i < 8; i++) {
            assertEquals("text " + i, inbox.poll(Phase.LISTENING).text());
        }
        assertFalse(inbox.isFull());
        assertNull(inbox.poll(Phase.LISTENING));
    }

    @Test
    public void newCallStartsWithAnEmptyInbox() {
        var previous = new VoiceCallService.PhoneTextInbox();
        previous.add(new VoiceCallService.PhoneText("previous call", null));
        assertNull(new VoiceCallService.PhoneTextInbox().poll(Phase.LISTENING));
        assertEquals("previous call", previous.poll(Phase.LISTENING).text());
    }

    @Test
    public void readsLegacyPacketWithoutARequestId() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeUtf("maid");
            buffer.writeUtf("original");
            buffer.writeBoolean(true);
            buffer.writeBoolean(false);
            var decoded = C2SMaidChatPacket.STREAM_CODEC.decode(buffer);
            assertEquals(new C2SMaidChatPacket("maid", "original", true, false), decoded);
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void roundTripsRequestIdInTheSamePacket() {
        var packet = new C2SMaidChatPacket("maid", "original", false, true, UUID.randomUUID());
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            C2SMaidChatPacket.STREAM_CODEC.encode(buffer, packet);
            assertEquals(packet, C2SMaidChatPacket.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
