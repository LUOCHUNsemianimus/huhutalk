package com.huhutalk.network;

import com.huhutalk.common.chat.ChatReplyUnits;
import com.huhutalk.common.chat.ChatReplyUnits.Unit;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.chat.PhoneMessageQuote;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class MaidChatResponseWireTest {
    private static final com.huhutalk.network.transport.StreamCodec<FriendlyByteBuf, S2CMaidChatResponsePacket> CODEC = S2CMaidChatResponsePacket.STREAM_CODEC;

    @Test
    public void privateTextRequestAndReceiptRoundTrip() {
        var requestId = java.util.UUID.randomUUID();
        var receipt = new S2CMaidChatSentPacket("maid", requestId, "archive-player-id", "原话\n第二行");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var request : List.of(new C2SMaidChatPacket("maid", "text", false, true),
                    new C2SMaidChatPacket("maid", "text", false, true, requestId),
                    new C2SMaidChatPacket("maid", "text", false, true, requestId, "quote-id"))) {
                C2SMaidChatPacket.STREAM_CODEC.encode(buffer, request);
                assertEquals(request, C2SMaidChatPacket.STREAM_CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
            S2CMaidChatSentPacket.STREAM_CODEC.encode(buffer, receipt);
            assertEquals(receipt.stableId(), buffer.readUtf());
            assertEquals(receipt.requestId(), buffer.readUUID());
            assertEquals(receipt.messageId(), buffer.readUtf());
            assertEquals(receipt.originalText(), buffer.readUtf());
            assertFalse(buffer.isReadable());
            buffer.readerIndex(0);
            assertEquals(receipt, S2CMaidChatSentPacket.STREAM_CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    public void orderedUnitsAndQuoteRoundTrip() {
        var quote = new PhoneMessageQuote("original", ArchiveRole.PLAYER,
                PhoneMessageQuote.Kind.TEXT, "上一条", 1000L);
        var reply = new S2CMaidChatResponsePacket("maid", "嗯？我在。", "", quote,
                List.of(Unit.sticker("maid:first"), Unit.text("嗯？我在。"),
                        Unit.sticker("maid:second"), Unit.text("再聊一会。")));
        assertEquals(reply, roundTrip(reply));
    }

    @Test
    public void legacyThreeAndFourFieldRepliesAndEmptyUnitsDecode() {
        var old = new S2CMaidChatResponsePacket("maid", "", "maid:sticker");
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeUtf(old.stableId());
            buffer.writeUtf(old.responseText());
            buffer.writeUtf(old.emote());
            assertEquals(old, CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
        assertEquals(old, roundTrip(old));
        var empty = new S2CMaidChatResponsePacket("maid", "", "");
        assertEquals(empty, roundTrip(empty));
    }

    @Test
    public void unitBoundsApplyInBothDirections() {
        int maximum = ChatReplyUnits.MAX_UNITS;
        var atLimit = new S2CMaidChatResponsePacket("maid", "reply", "", null,
                Collections.nCopies(maximum, Unit.text("text")));
        assertEquals(atLimit, roundTrip(atLimit));
        var overLimit = new S2CMaidChatResponsePacket("maid", "reply", "", null,
                Collections.nCopies(maximum + 1, Unit.text("text")));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            assertThrows(EncoderException.class, () -> CODEC.encode(buffer, overLimit));
            buffer.clear();
            CODEC.encode(buffer, new S2CMaidChatResponsePacket("maid", "reply", ""));
            buffer.writeVarInt(maximum + 1);
            assertThrows(DecoderException.class, () -> CODEC.decode(buffer));
            buffer.clear();
            CODEC.encode(buffer, new S2CMaidChatResponsePacket("maid", "reply", ""));
            buffer.writeVarInt(0);
            assertThrows(DecoderException.class, () -> CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private static S2CMaidChatResponsePacket roundTrip(S2CMaidChatResponsePacket packet) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            CODEC.encode(buffer, packet);
            var decoded = CODEC.decode(buffer);
            assertFalse(buffer.isReadable());
            return decoded;
        } finally {
            buffer.release();
        }
    }
}
