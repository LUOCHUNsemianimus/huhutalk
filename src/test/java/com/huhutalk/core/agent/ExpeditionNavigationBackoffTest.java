package com.huhutalk.core.agent;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExpeditionNavigationBackoffTest {
    @Test
    public void waitsForForeignMovementAndAnIdleSafeIntervalBeforeResuming() {
        var navigation = new AgentIronProduction.NavigationBackoff();
        assertTrue(navigation.ready(100, false, true));
        assertFalse(navigation.abandonTarget(101, false));
        assertFalse(navigation.ready(111, true, true));
        assertFalse(navigation.ready(121, false, false));
        assertFalse(navigation.ready(130, false, true));
        assertTrue(navigation.ready(131, false, true));
        assertTrue(navigation.waiting());
        navigation.resumed();
        assertFalse(navigation.waiting());
    }

    @Test
    public void repeatedInterruptionsAndNativeStallsDiscardOnlyTheCurrentTarget() {
        var navigation = new AgentIronProduction.NavigationBackoff();
        assertFalse(navigation.abandonTarget(100, false));
        assertFalse(navigation.abandonTarget(120, false));
        assertTrue(navigation.abandonTarget(140, false));
        navigation.targetCleared();
        assertFalse(navigation.ready(149, false, true));
        assertTrue(navigation.ready(150, false, true));
        assertFalse(navigation.abandonTarget(151, false));
        assertTrue(navigation.abandonTarget(170, true));
    }
}
