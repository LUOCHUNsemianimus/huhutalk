package com.huhutalk.client.chat;

import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.network.S2CPlayerTextPacket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerTextMessageClientTest {
    @SuppressWarnings("unchecked")
    private void pending(UUID id, UUID peer, long cursor, int limit) throws Exception {
        Class<?> type = Class.forName("com.huhutalk.client.chat.PlayerTextMessageClient$Pending");
        var constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var field = PlayerTextMessageClient.class.getDeclaredField("pending");
        field.setAccessible(true);
        ((Map<UUID, Object>) field.get(null)).put(id, constructor.newInstance(S2CPlayerTextPacket.Kind.HISTORY, peer, cursor, limit));
    }

    @Test public void cachedHistoryStillAdvancesRawPageCursor() throws Exception {
        PlayerTextMessageClient.onConnectionReset();
        UUID player = UUID.randomUUID(), peer = UUID.randomUUID(), request = UUID.randomUUID();
        var message = new PlayerTextMessage(UUID.randomUUID(), 1, peer, "hello", 1);
        PlayerTextMessageClient.receiveForPlayer(new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.DELIVERY, S2CPlayerTextPacket.Status.OK, UUID.randomUUID(), peer, List.of(message)), player);
        PlayerTextMessageClient.drainEvents();
        pending(request, peer, 0, 1);
        PlayerTextMessageClient.receiveForPlayer(new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.HISTORY, S2CPlayerTextPacket.Status.OK, request, peer, List.of(message)), player);
        var page = PlayerTextMessageClient.drainEvents().get(0);
        assertTrue(page.messages().isEmpty());
        assertEquals(1, page.nextCursor());
        assertTrue(page.mayHaveMore());
        UUID next = UUID.randomUUID();
        pending(next, peer, page.nextCursor(), 1);
        PlayerTextMessageClient.receiveForPlayer(new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.HISTORY, S2CPlayerTextPacket.Status.OK, next, peer, List.of()), player);
        var end = PlayerTextMessageClient.drainEvents().get(0);
        assertEquals(1, end.nextCursor());
        assertFalse(end.mayHaveMore());
        PlayerTextMessageClient.onConnectionReset();
    }
}
