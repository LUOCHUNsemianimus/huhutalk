package com.huhutalk.core.load;

import net.minecraft.core.BlockPos;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MaidTickDemandTest {
    @Test
    public void stopsAfterStallAndRetriesForOneHundredTicks() {
        var walk = new MaidTickDemand.WalkProgress();
        assertTrue(walk.update(BlockPos.ZERO, 1, 0, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, 399, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, 400, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, 1199, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, 1200, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, 1299, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, 1300, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, 2400, 100));
    }

    @Test
    public void stallAndRetryBoundariesSurviveServerTickWrap() {
        var walk = new MaidTickDemand.WalkProgress();
        int start = Integer.MAX_VALUE - 200;
        assertTrue(walk.update(BlockPos.ZERO, 1, start, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, start + 399, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, start + 400, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, start + 1199, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, start + 1200, 100));
        assertTrue(walk.update(BlockPos.ZERO, 1, start + 1299, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, start + 1300, 100));
    }

    @Test
    public void progressAndResendResetStallClock() {
        var walk = new MaidTickDemand.WalkProgress();
        assertTrue(walk.update(BlockPos.ZERO, 1, 0, 100));
        assertFalse(walk.update(BlockPos.ZERO, 1, 400, 99.75));
        assertTrue(walk.update(BlockPos.ZERO, 1, 401, 99.7));
        assertTrue(walk.update(BlockPos.ZERO, 1, 800, 99.7));
        assertFalse(walk.update(BlockPos.ZERO, 1, 801, 99.7));
        assertTrue(walk.update(BlockPos.ZERO, 2, 802, 99.7));
        assertFalse(walk.update(BlockPos.ZERO, 2, 1202, 99.7));
        assertTrue(walk.update(BlockPos.ZERO.above(), 2, 1203, 99.7));
    }
}
