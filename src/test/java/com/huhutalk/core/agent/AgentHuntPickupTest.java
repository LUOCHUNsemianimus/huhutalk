package com.huhutalk.core.agent;

import org.junit.Test;

import static com.huhutalk.core.agent.AgentHuntPickupEvidence.provesPickup;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AgentHuntPickupTest {
    @Test
    public void emptyPayloadRequiresTheWholeRegisteredDropAndMatchingStockGain() {
        assertTrue(provesPickup(3, 0, 3, true, true, 0, false));
        assertFalse(provesPickup(3, 3, 3, false, true, 0, false));
        assertFalse(provesPickup(3, 1, 2, false, true, 0, false));
        assertFalse(provesPickup(3, 0, 2, true, true, 0, false));
        assertFalse(provesPickup(3, 0, 3, false, true, 0, false));
    }

    @Test
    public void partialPayloadMustAgreeWithTheDropAndInventory() {
        assertTrue(provesPickup(3, 1, 2, false, false, 2, true));
        assertFalse(provesPickup(3, 1, 2, false, false, 1, true));
        assertFalse(provesPickup(3, 1, 2, false, false, 2, false));
        assertFalse(provesPickup(1, 1, 1, false, false, 1, true));
    }
}
