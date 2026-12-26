package com.huhutalk.core.load;

import com.huhutalk.init.MaidPhoneTier;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TicketManagerTest {
    @Test
    public void choosesDistanceForEligibleMaids() {
        assertEquals(0, TicketManager.ticketDistance(MaidPhoneTier.SMART, false, () -> false));
        assertEquals(0, TicketManager.ticketDistance(MaidPhoneTier.WATCH, true, () -> false));
        assertEquals(2, TicketManager.ticketDistance(MaidPhoneTier.WATCH, false, () -> true));
        assertEquals(2, TicketManager.ticketDistance(MaidPhoneTier.SMART, false, () -> true));
    }

    @Test
    public void activeSmartAgentDoesNotSampleWalkingDemand() {
        assertEquals(3, TicketManager.ticketDistance(MaidPhoneTier.SMART, true, () -> {
            throw new AssertionError("Walking demand sampled while Agent is active");
        }));
    }
}
