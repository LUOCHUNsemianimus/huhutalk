package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentNavigationRecoveryTest {
    @Test public void dropGeometryAndDepartureGraceAreBounded() {
        BlockPos upper = new BlockPos(10, 82, 43), lower = new BlockPos(12, 80, 43);
        assertEquals(new BlockPos(11, 81, 43), AgentGoalObservation.dropMiddle(upper, lower));
        assertNull(AgentGoalObservation.dropMiddle(lower, upper));
        assertTrue(AgentGoalObservation.nearDrop(new BlockPos(14, 80, 43), lower));
        assertFalse(AgentGoalObservation.nearDrop(new BlockPos(17, 80, 43), lower));
        assertFalse(AgentGoalObservation.nearDrop(new BlockPos(Integer.MIN_VALUE, 80, Integer.MIN_VALUE),
                new BlockPos(Integer.MAX_VALUE, 80, Integer.MAX_VALUE)));
        assertTrue(AgentNavigation.retainDropDeparture(upper, new BlockPos(11, 82, 43), 11.1, 43.5, 3));
        assertFalse(AgentNavigation.retainDropDeparture(upper, new BlockPos(11, 82, 43), 11.1, 43.5, 4));
        assertFalse(AgentNavigation.retainDropDeparture(upper, lower, 11.1, 43.5, 1));
    }
    private final BlockPos from = new BlockPos(0, 65, 0);
    private final BlockPos down = new BlockPos(1, 64, 0);
    @Test public void orphanedEvidenceRequiresPreviousTickAndSamePath() {
        Object path = new Object();
        assertTrue(AgentNavigation.previousEvidenceValid(183, 182, true, null, path));
        assertTrue(AgentNavigation.previousEvidenceValid(183, 182, true, path, path));
        assertFalse(AgentNavigation.previousEvidenceValid(183, 182, false, path, path));
        assertFalse(AgentNavigation.previousEvidenceValid(183, 182, true, new Object(), path));
        assertFalse(AgentNavigation.previousEvidenceValid(183, 181, true, path, path));
        assertFalse(AgentNavigation.previousEvidenceValid(183, 183, true, path, path));
    }
    @Test public void heightFactUsesCurrentFeetAndPreservesAttemptReceipt() {
        var action = new AgentNavigation("action", "goal", java.util.UUID.randomUUID(),
                net.minecraft.world.level.Level.OVERWORLD, from, 0, false);
        action.recordHeightFact(new BlockPos(20, 68, 50), new BlockPos(20, 72, 49), true);
        assertTrue(action.recoverySummary().contains("\"previous_sample\":true"));
        assertTrue(action.recoverySummary().contains("\"y\":68"));
        assertTrue(action.recoverySummary().contains("\"block\":null"));
        action.recordRecovery("{\"result\":\"guard_rejected\"}", null, true);
        action.recordHeightFact(from, from.above(3), false);
        assertTrue(action.recoverySummary().contains("guard_rejected"));
    }
    @Test public void heightDifferenceIsUpwardAndOverflowSafe() {
        assertFalse(AgentNavigation.higherThanStep(from, from.above()));
        assertTrue(AgentNavigation.higherThanStep(from, from.above(2)));
        assertFalse(AgentNavigation.higherThanStep(from, from.below(2)));
        assertTrue(AgentNavigation.higherThanStep(new BlockPos(0, Integer.MIN_VALUE, 0),
                new BlockPos(0, Integer.MAX_VALUE, 0)));
    }
    @Test public void observationsDoNotConsumeOrOverwriteAttempt() {
        var action = new AgentNavigation("action", "goal", java.util.UUID.randomUUID(),
                net.minecraft.world.level.Level.OVERWORLD, from, 0, false);
        action.recordRecovery("{\"result\":\"no_candidate\"}", null, false);
        action.recordRecovery("{\"result\":\"guard_rejected\"}", null, true);
        action.recordRecovery("{\"result\":\"no_candidate\"}", null, false);
        assertTrue(action.recoverySummary().contains("guard_rejected"));
        assertFalse(action.recoverySummary().contains("no_candidate"));
    }
    @Test public void recoveryRequiresRealProgressEvidenceAndOnlyOneAttempt() {
        assertFalse(AgentNavigation.recoveryEligible(false, 0, 15));
        assertFalse(AgentNavigation.recoveryEligible(false, 1, 14));
        assertTrue(AgentNavigation.recoveryEligible(false, 1, 15));
        assertFalse(AgentNavigation.recoveryEligible(true, 50, 50));
    }
    @Test public void supportEdgeRequiresContinuousActualHorizontalProgress() {
        assertFalse(AgentNavigation.supportEdgeProgress(0, 0, 0, 1, 0));
        assertFalse(AgentNavigation.supportEdgeProgress(1, 0, 0, 0, 0));
        assertFalse(AgentNavigation.supportEdgeProgress(1, 0, 0, 0.14, 0));
        assertTrue(AgentNavigation.supportEdgeProgress(1, 0, 0, 0.15, 0));
        assertTrue(AgentNavigation.supportEdgeProgress(2, 0, 0, 0.12, 0.10));
    }
    @Test public void ordinaryCandidatesAreUniqueAndAdjacent() {
        BlockPos next = from.east();
        var support = AgentNavigationRecovery.classifyOrdinary(from, next, true, true, true, true, true, false, false, false);
        assertEquals("missing_support", support.category());
        assertEquals(next.below(), support.obstacle());
        var head = AgentNavigationRecovery.classifyOrdinary(from, next, true, true, true, false, false, true, false, true);
        assertEquals("possible_clearance", head.category());
        assertEquals(next.above(), head.obstacle());
        assertEquals("unknown", AgentNavigationRecovery.classifyOrdinary(from, next, true, true, false, false, false, true, true, true).category());
        assertNull(AgentNavigationRecovery.classifyOrdinary(from, next.above(2), true, true, true, true, true, false, false, false));
    }
    @Test public void classifiesOnlySimpleVerifiedEvidence() {
        var clearance = AgentNavigationRecovery.classify(from, down, true, true, true, true, true, false, true, false, true);
        assertEquals("possible_transition_clearance", clearance.category());
        assertEquals(down.above(2), clearance.obstacle());
        var support = AgentNavigationRecovery.classify(from, down, true, true, true, true, true, true, false, true, false);
        assertEquals("missing_support", support.category());
        assertEquals(down.below(), support.obstacle());
        assertEquals("unknown", AgentNavigationRecovery.classify(from, down, true, false, false, false, false, false, false, false, false).category());
        assertEquals("unknown", AgentNavigationRecovery.classify(from, down, true, true, true, false, false, true, false, false, true).category());
        assertNull(AgentNavigationRecovery.classify(from, down, false, true, true, true, true, true, false, true, false));
    }
    @Test public void clearanceRequiresDownwardTraversal() {
        assertEquals("unknown", AgentNavigationRecovery.classify(down, from, true, true,
                true, true, true, false, true, false, true).category());
    }
    @Test public void landingMarginChecksThreeNeighborsAtDestinationHeight() {
        var checked = new java.util.HashSet<BlockPos>();
        assertTrue(AgentNavigationRecovery.landingMarginSafe(from, down, pos -> { checked.add(pos); return true; }));
        assertEquals(java.util.Set.of(down.east(), down.north(), down.south()), checked);
        for (BlockPos unsafe : checked) {
            assertFalse(AgentNavigationRecovery.landingMarginSafe(from, down, pos -> !pos.equals(unsafe)));
        }
        assertFalse(AgentNavigationRecovery.landingMarginSafe(from, down, pos -> false));
        assertFalse(AgentNavigationRecovery.landingMarginSafe(from, from.offset(1, 2, 0), pos -> true));
        assertFalse(AgentNavigationRecovery.landingMarginSafe(from, from.offset(1, 0, 1), pos -> true));
        assertTrue(AgentNavigationRecovery.landingMarginSafe(down, from, pos -> true));
    }
    @Test public void registeredStairEdgesWorkBothWaysButNotAcrossSteps() {
        var stair = AgentProspectStair.State.fresh("goal").start(from,
                net.minecraft.core.Direction.EAST, down, 1)
                .advance(new BlockPos(2, 63, 0), 1);
        var goal = AgentGoal.begin("goal", java.util.UUID.randomUUID(), "maid",
                java.util.UUID.randomUUID(), net.minecraft.world.level.Level.OVERWORLD,
                "iron", 0, null, null).withProspectStair(stair);
        assertTrue(AgentNavigationRecovery.registeredEdge(goal, from, down));
        assertTrue(AgentNavigationRecovery.registeredEdge(goal, down, from));
        assertFalse(AgentNavigationRecovery.registeredEdge(goal, from, new BlockPos(2, 63, 0)));
    }
}
