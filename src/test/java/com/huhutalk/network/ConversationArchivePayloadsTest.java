package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive.Kind;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.network.ConversationArchivePayloads.Read;
import com.huhutalk.network.ConversationArchivePayloads.Result;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import java.util.stream.IntStream;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import static org.junit.Assert.*;

public class ConversationArchivePayloadsTest {
    @Test
    public void maidAndGroupSendPayloadsKeepOriginalId() {
        var id = UUID.randomUUID();
        var maid = new C2SMaidChatPacket("maid", "reply", false, false, id, "original");
        var group = new GroupChatPayloads.Request(id, GroupChatPayloads.Action.SEND_QUOTE,
                UUID.randomUUID(), 0, "reply", java.util.List.of(), null, null, java.util.List.of(), "original");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            C2SMaidChatPacket.STREAM_CODEC.encode(buffer, maid);
            assertEquals(maid, C2SMaidChatPacket.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
            GroupChatPayloads.Request.CODEC.encode(buffer, group);
            assertEquals(group, GroupChatPayloads.Request.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void searchesOnlyAuthorizedRowsAndPreservesExclusiveCursor() {
        var rows = IntStream.range(0, 20).mapToObj(i -> new Row("id-" + i, i, "Maid", "caption")).toList();
        var id = UUID.randomUUID();
        var scope = new Scope(Kind.MAID, "maid");
        var first = new Read(id, scope, "CAPTION", 0, null).page(rows);
        assertEquals(16, first.rows().size());
        assertEquals(4, first.nextCursor());
        var second = new Read(id, scope, "caption", first.nextCursor(), null).page(rows);
        assertEquals(4, second.rows().size());
        assertEquals(0, second.nextCursor());
        var locate = new Read(id, scope, "", 0, "id-0");
        assertEquals(rows.get(0), locate.page(rows).rows().get(0));
        assertThrows(IllegalArgumentException.class, () -> locate.page(rows.subList(1, rows.size())));

        var response = new Result(id, Status.OK, first);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            Result.CODEC.encode(buffer, response);
            assertEquals(response, Result.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
