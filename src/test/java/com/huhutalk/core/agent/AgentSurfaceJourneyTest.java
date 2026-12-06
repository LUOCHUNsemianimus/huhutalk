package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AgentSurfaceJourneyTest {
    private static final BlockPos START = new BlockPos(0, 64, 0);
    private static final BlockPos FAR = new BlockPos(420, 64, 0);

    @Test
    public void plansInSlicesAndKeepsNativeWaypointsInRange() {
        var plan = new AgentSurfaceJourney(START, FAR, false);
        var flat = (AgentSurfaceJourney.Surface) (x, z) -> dry(x, 64, z);
        assertFalse(plan.advance(flat, pos -> false));
        var stands = finish(plan, flat);
        assertTrue(stands.getFirst().getX() >= 8);
        assertTrue(stands.stream().allMatch(pos -> pos.distSqr(START) <= 121));
    }

    @Test
    public void leavesTheDirectLineToGetAroundAnAbruptCliff() {
        var plan = new AgentSurfaceJourney(START, FAR, false);
        var stands = finish(plan, (x, z) -> dry(x, x >= 2 && x <= 6 && Math.abs(z) < 12 ? 78 : 64, z));
        assertTrue(Math.abs(stands.getFirst().getZ()) >= 6);
        assertTrue(stands.getFirst().getY() == START.getY());
    }

    @Test
    public void crossesNarrowWaterAndAvoidsWideWaterWithoutAReachableShore() {
        var narrow = finish(new AgentSurfaceJourney(START, FAR, false), (x, z) ->
                new AgentSurfaceJourney.Cell(new BlockPos(x, 64, z), x >= 2 && x <= 4));
        assertTrue(narrow.getFirst().getX() > 4);
        var wide = finish(new AgentSurfaceJourney(START, FAR, false), (x, z) ->
                new AgentSurfaceJourney.Cell(new BlockPos(x, 64, z), x >= 2 && x <= 17));
        assertTrue(wide.stream().allMatch(pos -> pos.getX() < 2));
    }

    @Test
    public void storesActualProgressAndDoesNotCountAMovingTargetAsWalking() {
        var target = UUID.randomUUID();
        var worker = UUID.randomUUID();
        var start = AgentSurfaceJourney.Progress.begin(target, worker, START, FAR, 50);
        var movedCow = FAR.west(4);
        var rebased = start.sample(START, movedCow, 60);
        assertEquals(50, rebased.advanced());
        var walked = rebased.sample(START.east(10), movedCow, 90);
        assertEquals(90, walked.advanced());
        assertEquals(420, walked.start(), 0.001);
        assertEquals(406, walked.nearest(), 0.001);
        assertEquals(walked, AgentSurfaceJourney.Progress.load(walked.save()));
        assertEquals(90, walked.sample(START.west(), movedCow, 100).advanced());
    }

    private static List<BlockPos> finish(AgentSurfaceJourney plan, AgentSurfaceJourney.Surface surface) {
        while (!plan.advance(surface, pos -> false)) {
            // Each call performs one planning slice.
        }
        return plan.waypoints();
    }

    private static AgentSurfaceJourney.Cell dry(int x, int y, int z) {
        return new AgentSurfaceJourney.Cell(new BlockPos(x, y, z), false);
    }
}
