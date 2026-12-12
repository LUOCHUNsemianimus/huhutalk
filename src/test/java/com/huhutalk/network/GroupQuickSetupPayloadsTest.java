package com.huhutalk.network;

import com.huhutalk.core.social.GroupChatService.QuickSetup;
import com.huhutalk.network.GroupQuickSetupPayloads.Reply;
import com.huhutalk.network.GroupQuickSetupPayloads.Request;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;

public class GroupQuickSetupPayloadsTest {
    @Test
    public void requestAndAllReceiptsCarryBothIds() {
        var request = new Request(UUID.randomUUID(), UUID.randomUUID());
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            Request.CODEC.encode(buffer, request);
            assertEquals(request, Request.CODEC.decode(buffer));
            for (var status : QuickSetup.values()) {
                buffer.clear();
                var reply = new Reply(request.request(), request.group(), status);
                Reply.CODEC.encode(buffer, reply);
                assertEquals(reply, Reply.CODEC.decode(buffer));
                assertEquals(0, buffer.readableBytes());
            }
        } finally {
            buffer.release();
        }
    }
}
