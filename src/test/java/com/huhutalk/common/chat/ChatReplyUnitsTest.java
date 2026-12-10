package com.huhutalk.common.chat;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.ChatReplyUnits.Unit;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class ChatReplyUnitsTest {
    @Test public void punctuationStaysInsideModelUnitsAndOnlyAuthorizedStickersSurvive() {
        var json = JsonParser.parseString("""
                [{"type":"text","text":"Really? Yes! --- Go."}, {"type":"sticker","id":"offered"},
                 {"type":"sticker","id":"unavailable"}, {"type":"text","text":"Let's go."}]
                """);
        var units = ChatReplyUnits.decode(json, 500, id -> id.equals("offered") ? id : null);
        assertEquals(List.of(Unit.text("Really? Yes! --- Go."), Unit.sticker("offered"), Unit.text("Let's go.")), units);
        assertEquals("Really? Yes! --- Go.\nLet's go.", ChatReplyUnits.transcript(units));
        assertEquals(List.of(Unit.text("Really? Yes!")), ChatReplyUnits.legacy("Really? Yes!", null));
        assertTrue(ChatReplyUnits.decode(JsonParser.parseString("[{\"type\":\"unknown\"}]"), 500, id -> id).isEmpty());
    }

    @Test public void groupAndPrivateWirePreserveLegacyAndNewMessages() {
        var member = GroupChat.Actor.maid(UUID.randomUUID());
        var turn = UUID.randomUUID();
        var quote = new ConversationArchive.Quote("q", 1, "Owner", "Hello");
        var parts = List.of(Unit.text("Hello! Again."), Unit.sticker("fixture:sticker"));
        var legacy = new GroupChat.Message(1, member, "Foo. Bar.", 10);
        var text = new GroupChat.Message(2, member, "Hello! Again.", 12, GroupChat.MessageType.TEXT, null, quote, turn);
        var sticker = new GroupChat.Message(3, member, "", 12, GroupChat.MessageType.STICKER, UUID.randomUUID(), null, turn);
        roundTrip(GroupChatPayloads.Response.CODEC, new GroupChatPayloads.Response(null, GroupChatPayloads.Status.OK,
                List.of(), List.of(), List.of(legacy, text, sticker), false));
        roundTrip(S2CMaidChatResponsePacket.STREAM_CODEC,
                new S2CMaidChatResponsePacket("maid", "Foo. Bar.", "", null));
        roundTrip(S2CMaidChatResponsePacket.STREAM_CODEC,
                new S2CMaidChatResponsePacket("maid", "Hello! Again.", "", null, null, parts));
        roundTrip(S2CMaidChatResponsePacket.STREAM_CODEC,
                new S2CMaidChatResponsePacket("maid", "Hello! Again.", "", null, quote, parts));
    }

    private static <T> void roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T original) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            codec.encode(buffer, original);
            assertEquals(original, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
