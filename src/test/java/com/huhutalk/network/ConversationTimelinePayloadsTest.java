package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.ConversationArchive.Kind;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.common.chat.ConversationArchive.Window;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.common.chat.PlayerTimelineEntry;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import com.huhutalk.network.ConversationTimelinePayloads.*;
import com.huhutalk.network.transport.StreamCodec;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import static org.junit.Assert.*;

public class ConversationTimelinePayloadsTest {
    @Test
    public void threeScopesPreserveRequestIdAndMediaMetadata() {
        UUID request = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID attachment = UUID.randomUUID();
        var actor = GroupChat.Actor.player(owner);
        var group = new GroupChat.Group(UUID.randomUUID(), "Group", List.of(new GroupChat.Member(actor, "Owner", null)));
        var sticker = new GroupChat.Message(4, actor, "caption", 0, GroupChat.MessageType.STICKER, attachment);
        var image = new PlayerImageMessage(attachment, 4, owner, 0, 16, "a".repeat(64), "caption",
                PlayerImageMessage.Kind.STICKER);
        var maid = new MaidRow(new Row("saved-id", 0, "Maid", "[image]"), false, 0,
                null, null, null, List.of("b".repeat(64)));
        var cases = List.of(new GroupWindow(group, new Window<>(List.of(sticker), true, false), List.of()),
                new PlayerWindow(new Window<>(List.of(new PlayerTimelineEntry(null, null, image, null)), false, true)),
                new MaidWindow(new Window<>(List.of(maid), false, false)));
        for (var data : cases) {
            var response = new Result(request, Status.OK, data);
            assertEquals(response, roundTrip(Result.CODEC, response));
        }
        var denied = new Result(request, Status.UNAVAILABLE, null);
        assertEquals(denied, roundTrip(Result.CODEC, denied));
    }

    @Test
    public void legacyMaidReceiptStillResolvesUsingItsPersistentId() {
        UUID request = UUID.randomUUID();
        var receipt = new S2CMaidChatSentPacket("maid", request, "saved-id", "original");
        assertEquals(receipt, roundTrip(S2CMaidChatSentPacket.STREAM_CODEC, receipt));
        var lookup = new Read(request, new Scope(Kind.MAID, receipt.stableId()), Direction.AROUND, 0, receipt.messageId());
        assertEquals(lookup, roundTrip(Read.CODEC, lookup));
        assertThrows(IllegalArgumentException.class, () ->
                new Read(request, new Scope(Kind.PLAYER, "peer"), Direction.AROUND, 0, receipt.messageId()));
    }

    private static <T> T roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T value) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, value);
            T decoded = codec.decode(buffer);
            assertFalse(buffer.isReadable());
            return decoded;
        } finally {
            buffer.release();
        }
    }
}
