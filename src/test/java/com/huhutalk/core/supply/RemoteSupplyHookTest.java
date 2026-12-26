package com.huhutalk.core.supply;

import org.junit.After;
import org.junit.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class RemoteSupplyHookTest {
    @After
    public void clearSessions() {
        RemoteSupplySessions.clearAll();
    }

    @Test
    public void pausedWorkRetainsItsConsumptionWhenResumed() {
        UUID owner = UUID.randomUUID();
        RemoteSupplySessions.open("maid", owner, 10);
        var session = RemoteSupplySessions.get("maid");
        session.countConsume("bread");
        session.pause();

        assertTrue(session.isPaused());
        RemoteSupplySessions.open("maid", owner, 20);
        assertSame(session, RemoteSupplySessions.get("maid"));
        session.resume();

        assertFalse(session.isPaused());
        assertEquals(Map.of("bread", 1), session.consumption());
    }

    @Test
    public void manualMarkerRequiresObservedTargetAndExpires() {
        RemoteSupplySessions.open("maid", UUID.randomUUID(), 10);
        var session = RemoteSupplySessions.get("maid");

        session.markManualSwitch("follow", 10);
        assertNull(session.consumeManualSwitch("farm", 20, 40));
        assertNull(session.consumeManualSwitch("follow", 20, 40));
        session.markManualSwitch("follow", 30);
        assertEquals("follow", session.consumeManualSwitch("follow", 40, 40));
        session.markManualSwitch("follow", 50);
        assertNull(session.consumeManualSwitch("follow", 100, 40));
    }

    @Test
    public void closeAndLogoutRemoveSessionsFromBothIndexes() {
        UUID owner = UUID.randomUUID();
        RemoteSupplySessions.open("first", owner, 10);
        RemoteSupplySessions.open("second", owner, 10);

        assertNotNull(RemoteSupplySessions.close("first"));
        assertNull(RemoteSupplySessions.get("first"));
        assertEquals(1, RemoteSupplySessions.ofPlayer(owner).size());

        RemoteSupplySessions.onPlayerGone(owner);
        assertNull(RemoteSupplySessions.get("second"));
        assertFalse(RemoteSupplySessions.hasAny(owner));
        assertTrue(RemoteSupplySessions.isEmpty());
    }
}
