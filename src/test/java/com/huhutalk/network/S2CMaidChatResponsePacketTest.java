package com.huhutalk.network;

import com.huhutalk.common.chat.ChatReplyUnits.Unit;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.chat.PhoneMessageQuote;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import static org.junit.Assert.*;

public class S2CMaidChatResponsePacketTest {
    @Test
    public void oldBytesKeepTheExistingFieldOrder() {
        var reply = new S2CMaidChatResponsePacket("maid", "reply", "sticker");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            S2CMaidChatResponsePacket.STREAM_CODEC.encode(buffer, reply);
            assertEquals("maid", buffer.readUtf());
            assertEquals("reply", buffer.readUtf());
            assertEquals("sticker", buffer.readUtf());
            assertEquals("", buffer.readUtf());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void originalIdentityDoesNotBecomeAQuote() {
        var reply = new S2CMaidChatResponsePacket("maid", "reply", "");
        var original = new Quote("new-id", 0, "Maid", "reply");
        var decoded = roundTrip(new S2CMaidTimelineReplyPacket(reply, original));
        assertEquals(original, decoded.original());
        assertNull(decoded.reply().quote());
        assertEquals(reply, decoded.reply());
    }

    @Test
    public void olderQuoteAndAllUnitsSurviveWithOriginalIdentity() {
        var quote = new PhoneMessageQuote("old-id", ArchiveRole.PLAYER, PhoneMessageQuote.Kind.TEXT, "older", 5);
        var units = List.of(Unit.text("first"), Unit.text("second"));
        var reply = new S2CMaidChatResponsePacket("maid", "first second", "", quote, units);
        var original = new Quote("new-id", 2, "Maid", "first second");
        var decoded = roundTrip(new S2CMaidTimelineReplyPacket(reply, original));
        assertEquals("new-id", decoded.original().id());
        assertEquals(quote, decoded.reply().quote());
        assertEquals(units, decoded.reply().units());
    }

    private static S2CMaidTimelineReplyPacket roundTrip(S2CMaidTimelineReplyPacket packet) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            S2CMaidTimelineReplyPacket.CODEC.encode(buffer, packet);
            var decoded = S2CMaidTimelineReplyPacket.CODEC.decode(buffer);
            assertFalse(buffer.isReadable());
            return decoded;
        } finally {
            buffer.release();
        }
    }
}
