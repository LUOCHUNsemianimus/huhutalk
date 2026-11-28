package com.huhutalk.client.chat;

import com.huhutalk.network.S2CPlayerTextPacket;
import org.junit.After;
import org.junit.Test;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

public class PlayerConversationClientTest {
    @After public void reset() { PlayerConversationClient.reset(); }

    @SuppressWarnings("unchecked")
    private void pending(UUID peer, UUID id, String text) throws Exception {
        Field states = PlayerConversationClient.class.getDeclaredField("states"); states.setAccessible(true);
        Object state = ((Map<UUID, ?>) states.get(null)).get(peer);
        Field generation = state.getClass().getDeclaredField("generation"); generation.setAccessible(true);
        Class<?> send = Class.forName("com.huhutalk.client.chat.PlayerConversationClient$Send");
        var constructor = send.getDeclaredConstructor(String.class, long.class, long.class); constructor.setAccessible(true);
        Field sends = state.getClass().getDeclaredField("sends"); sends.setAccessible(true);
        ((Map<UUID, Object>) sends.get(state)).put(id, constructor.newInstance(text, generation.getLong(state), 0L));
        Field request = state.getClass().getDeclaredField("request"); request.setAccessible(true); request.set(state, id);
    }

    @Test public void acknowledgementsOnlyClearTheirUneditedDraft() throws Exception {
        UUID peer = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        PlayerConversationClient.draft(peer, "first"); pending(peer, first, "first");
        PlayerConversationClient.draft(peer, "second"); pending(peer, second, "second");
        PlayerConversationClient.handleSendEvent(peer, first, S2CPlayerTextPacket.Status.OK);
        assertEquals("second", PlayerConversationClient.draft(peer));
        PlayerConversationClient.handleSendEvent(peer, second, S2CPlayerTextPacket.Status.OK);
        assertEquals("", PlayerConversationClient.draft(peer));
    }

    @Test public void reenteredTextAndFailurePreserveDraft() throws Exception {
        UUID peer = UUID.randomUUID(), request = UUID.randomUUID();
        PlayerConversationClient.draft(peer, "same"); pending(peer, request, "same");
        PlayerConversationClient.draft(peer, "same");
        PlayerConversationClient.handleSendEvent(peer, request, S2CPlayerTextPacket.Status.OK);
        assertEquals("same", PlayerConversationClient.draft(peer));
        UUID failed = UUID.randomUUID(); pending(peer, failed, "same");
        PlayerConversationClient.handleSendEvent(peer, failed, S2CPlayerTextPacket.Status.ERROR);
        assertEquals("same", PlayerConversationClient.draft(peer));
        assertEquals(PlayerConversationClient.SendState.FAILED, PlayerConversationClient.sendState(peer));
    }
}
