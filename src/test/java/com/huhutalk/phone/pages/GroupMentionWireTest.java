package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.OptionsRequest;
import com.huhutalk.network.GroupChatPayloads.Request;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GroupMentionWireTest {
    @Test
    public void mentionSurvivesPageRequest() {
        checkOptions(Action.SEND_MENTIONS, "@Alex hello",
                List.of(new Mention(Actor.maid(UUID.randomUUID()), 0)), null);
    }

    @Test
    public void identicalNamesCarryDistinctActors() {
        checkOptions(Action.SEND_MENTIONS, "@Alex @Alex",
                List.of(new Mention(Actor.maid(UUID.randomUUID()), 0),
                        new Mention(Actor.maid(UUID.randomUUID()), 6)), null);
    }

    @Test
    public void quoteCarriesMentionAndQuoteIdentity() {
        checkOptions(Action.SEND_QUOTE, "Hi @Alex",
                List.of(new Mention(Actor.player(UUID.randomUUID()), 3)), "quoted-message");
        checkOptions(Action.SEND_QUOTE, "Hi", List.of(), "quoted-message");
    }

    @Test
    public void plainTextUsesLegacyRequest() {
        UUID id = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        Request request = GroupChatSend.request(id, group, "Hello", List.of(), null);
        if (!(request.payload() instanceof Request packet)) {
            throw new AssertionError("Expected Request payload");
        }
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            Request.CODEC.encode(buffer, packet);
            assertEquals(new Request(id, Action.SEND, group, 0, "Hello", List.of()),
                    Request.CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private static void checkOptions(Action action, String text, List<Mention> targets, String quoteId) {
        UUID id = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        Request request = GroupChatSend.request(id, group, text, targets, quoteId);
        if (!(request.payload() instanceof OptionsRequest packet)) {
            throw new AssertionError("Expected OptionsRequest payload");
        }
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            OptionsRequest.CODEC.encode(buffer, packet);
            Request decoded = OptionsRequest.CODEC.decode(buffer).request();
            assertEquals(new Request(id, action, group, 0, text, List.of(), null, null, targets, quoteId), decoded);
            assertTrue(GroupChatSend.isSend(decoded.action()));
        } finally {
            buffer.release();
        }
    }
}
