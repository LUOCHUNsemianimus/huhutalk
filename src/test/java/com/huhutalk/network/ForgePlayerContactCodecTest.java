package com.huhutalk.network;

import com.huhutalk.common.contact.PlayerContactProtocol;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.PlayerTextMessage;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class ForgePlayerContactCodecTest {
    @Test
    public void contactRequestAndPageRoundTrip() {
        UUID requestId = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        var request = new C2SPlayerContactPacket(requestId, PlayerContactProtocol.Kind.ONLINE, 3, "Ali", target);
        var response = new S2CPlayerContactPacket(requestId, PlayerContactProtocol.Kind.ONLINE,
                PlayerContactProtocol.Status.OK, 3, true, target, List.of(new PlayerContactProtocol.Entry(target, "Alice")));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            C2SPlayerContactPacket.STREAM_CODEC.encode(buffer, request);
            assertEquals(request, C2SPlayerContactPacket.STREAM_CODEC.decode(buffer));
            S2CPlayerContactPacket.STREAM_CODEC.encode(buffer, response);
            assertEquals(response, S2CPlayerContactPacket.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void rejectsOversizedContactPageBeforeReadingEntries() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeEnum(PlayerContactProtocol.Kind.SAVED);
            buffer.writeEnum(PlayerContactProtocol.Status.OK);
            buffer.writeInt(0);
            buffer.writeBoolean(false);
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeVarInt(PlayerContactProtocol.PAGE_SIZE + 1);
            assertThrows(IllegalArgumentException.class, () -> S2CPlayerContactPacket.STREAM_CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test
    public void playerTextPacketsPreserveQuoteIdentityAndText() {
        UUID peer = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        var request = new C2SPlayerTextSendPacket(requestId, peer, "hello", target);
        var quote = new Quote(target.toString(), 1, "Alice", "quoted original");
        var message = new PlayerTextMessage(UUID.randomUUID(), 2, peer, "hello", 42).withQuote(quote);
        var response = new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.HISTORY,
                S2CPlayerTextPacket.Status.OK, requestId, peer, List.of(message));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            C2SPlayerTextSendPacket.STREAM_CODEC.encode(buffer, request);
            assertEquals(request, C2SPlayerTextSendPacket.STREAM_CODEC.decode(buffer));
            S2CPlayerTextPacket.STREAM_CODEC.encode(buffer, response);
            assertEquals(response, S2CPlayerTextPacket.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
