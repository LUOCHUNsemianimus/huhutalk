package com.huhutalk.integration.maid;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MaidPicnicMovementTest {
    @Test
    public void routeExpiresAfterTwentyTicksWithoutRenewal() {
        assertFalse(MaidPicnicMovement.routeCurrent(99, 100));
        assertTrue(MaidPicnicMovement.routeCurrent(100, 100));
        assertTrue(MaidPicnicMovement.routeCurrent(120, 100));
        assertFalse(MaidPicnicMovement.routeCurrent(121, 100));
        assertTrue(MaidPicnicMovement.routeCurrent(121, 120));
    }

    @Test
    public void routeAgeSurvivesServerTickCounterWrap() {
        assertTrue(MaidPicnicMovement.routeCurrent(Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertFalse(MaidPicnicMovement.routeCurrent(Integer.MIN_VALUE + 20, Integer.MAX_VALUE));
    }
}
