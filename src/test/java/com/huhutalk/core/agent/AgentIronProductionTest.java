package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AgentIronProductionTest {
    @Test
    public void nativePathRejectsAOneWayDropAndChecksHeadroomForBothDirections() {
        var upper = new BlockPos(0, 4, 0);
        var lower = new BlockPos(1, 3, 0);
        var drop = new BlockPos(1, 1, 0);
        assertFalse(AgentMaterialRun.reversible(nativeLeg(upper, drop), upper, pos -> true));
        assertFalse(AgentMaterialRun.reversible(nativeLeg(upper, upper.below()), upper, pos -> true));
        assertFalse(AgentMaterialRun.reversible(nativeLeg(upper, lower), upper, pos -> !lower.above(2).equals(pos)));
        assertFalse(AgentMaterialRun.reversible(nativeLeg(lower, upper), lower, pos -> !lower.above(2).equals(pos)));
        assertTrue(AgentMaterialRun.reversible(nativeLeg(upper, lower), upper, lower.above(2)::equals));
        assertTrue(AgentMaterialRun.reversible(nativeLeg(lower, upper), lower, lower.above(2)::equals));
    }

    private static Path nativeLeg(BlockPos from, BlockPos to) {
        return new Path(List.of(new Node(from.getX(), from.getY(), from.getZ()),
                new Node(to.getX(), to.getY(), to.getZ())), to, true);
    }

    @Test
    public void oreApproachCanUseSupportedDescentAndTurn() {
        BlockPos origin = new BlockPos(20, 70, -12);
        BlockPos first = origin.east().below();
        BlockPos second = first.south().below();
        BlockPos third = second.south().below();
        BlockPos ore = third.east();
        Set<BlockPos> stands = Set.of(origin, first, second, third);
        var route = AgentProductionRoute.plan(origin, ore, (from, to) -> stands.contains(to)
                ? new AgentProductionRoute.Step(to, List.of(to.above(), to)) : null);
        assertEquals(List.of(first, second, third), List.copyOf(route));
    }

    @Test
    public void approachCannotUseVerticalShaftOrInventUnsupportedSteps() {
        BlockPos origin = new BlockPos(-5, 60, 7);
        BlockPos ore = origin.below(4);
        var route = AgentProductionRoute.plan(origin, ore, (from, to) -> to.getX() == origin.getX()
                && to.getZ() == origin.getZ() ? new AgentProductionRoute.Step(to, List.of()) : null);
        assertTrue(route.isEmpty());
    }

    @Test
    public void uphillPlanningMustReachTheRecordedExitStand() {
        BlockPos bottom = new BlockPos(7, 57, 39);
        BlockPos first = bottom.east().above();
        BlockPos second = first.south().above();
        BlockPos exit = second.east().above();
        var route = AgentProductionRoute.planToStand(bottom, exit, (from, to) -> {
            if (from.equals(bottom) && to.equals(first)) {
                return new AgentProductionRoute.Step(to, List.of(), to.below());
            }
            if ((from.equals(first) && to.equals(second)) || (from.equals(second) && to.equals(exit))) {
                return new AgentProductionRoute.Step(to, List.of(to.above(), to));
            }
            return null;
        });
        assertEquals(List.of(first, second, exit), List.copyOf(route));
    }

    @Test
    public void uphillPlanningDoesNotUseCutHeadroomAsLaterSupport() {
        BlockPos bottom = new BlockPos(7, 57, 39);
        BlockPos first = bottom.east().above();
        BlockPos formerHeadroom = bottom.above(2);
        BlockPos second = first.north().above();
        BlockPos third = second.west();
        BlockPos exit = third.west().south().above();
        BlockPos lastTurn = third.west().above();
        Set<BlockPos> candidates = Set.of(bottom, first, formerHeadroom, second, third, lastTurn, exit);
        var route = AgentProductionRoute.planToStand(bottom, exit, (from, to) -> candidates.contains(to)
                && to.getY() >= from.getY() ? new AgentProductionRoute.Step(to, List.of()) : null);
        assertEquals(List.of(first, second, third, lastTurn, exit), List.copyOf(route));
    }

    @Test
    public void boundedSearchReachesOreBelowWideSolidTerrain() {
        BlockPos origin = new BlockPos(0, 70, 0);
        BlockPos ore = origin.offset(-1, -14, -1);
        var route = AgentProductionRoute.plan(origin, ore, (from, to) -> {
            if (to.getY() > origin.getY() || to.below().equals(ore)
                    || (to.getY() > from.getY() && from.above(2).getY() < origin.getY())) return null;
            var clearance = new ArrayList<BlockPos>();
            int top = to.getY() < from.getY() ? 2 : 1;
            for (int height = top; height >= 0; height--) {
                BlockPos cell = to.above(height);
                if (cell.equals(ore)) return null;
                if (cell.getY() < origin.getY()) clearance.add(cell);
            }
            return new AgentProductionRoute.Step(to, clearance);
        });
        assertFalse(route.isEmpty());
        assertEquals(1, AgentProductionRoute.horizontal(route.getLast(), ore));
        assertTrue(ore.getY() - route.getLast().getY() >= 0 && ore.getY() - route.getLast().getY() <= 1);
    }

    @Test
    public void expeditionCanDescendInSegmentsWhenOreIsBeyondSingleRouteDepth() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos ore = new BlockPos(0, -52, 0);
        var route = AgentProductionRoute.planToward(origin, ore, (from, to) ->
                from.getY() - to.getY() == 1 ? new AgentProductionRoute.Step(to, List.of(to.above(2), to.above(), to)) : null);
        assertFalse(route.isEmpty());
        assertTrue(route.getLast().getY() <= origin.getY() - 12);
        assertTrue(route.getLast().getY() > ore.getY());
        var columns = new java.util.HashSet<BlockPos>();
        columns.add(origin.atY(0));
        for (BlockPos step : route) assertTrue(columns.add(step.atY(0)));
    }

    @Test
    public void aSideWorksiteCanHaveALowCeilingAndLeaveTheOnlyStairOpen() {
        var stand = new BlockPos(10, 24, -8);
        var exit = stand.east().above();
        var sideCell = stand.south();
        var exits = List.of(nativeLeg(stand, exit));
        assertTrue(AgentProductionWorksite.leavesExit(exits, stand, sideCell, null, pos -> false));
        assertFalse(AgentProductionWorksite.leavesExit(exits, stand, exit, null, pos -> false));
        assertFalse(AgentProductionWorksite.leavesExit(exits, stand, stand.above(2), null, pos -> false));
        assertFalse(AgentProductionWorksite.leavesExit(exits, stand, sideCell, exit.above(), pos -> false));
        assertFalse(AgentProductionWorksite.leavesExit(exits, stand, sideCell, null, sideCell::equals));
    }

    @Test
    public void successiveBoundedSegmentsKeepTheSameDeepTargetAndReturnStairs() {
        BlockPos start = new BlockPos(0, 65, 0);
        BlockPos ore = start.offset(108, -108, 0).east();
        var outbound = new ArrayList<BlockPos>();
        outbound.add(start);
        BlockPos from = start;
        while (from.getY() > ore.getY()) {
            var segment = AgentProductionRoute.planToward(from, ore, (a, b) ->
                    b.equals(a.east().below()) && b.getY() >= ore.getY()
                            ? new AgentProductionRoute.Step(b, List.of(b.above(2), b.above(), b)) : null);
            assertFalse(segment.isEmpty());
            assertTrue(segment.getLast().getY() < from.getY());
            assertTrue(from.getY() - segment.getLast().getY() <= 32);
            outbound.addAll(segment);
            from = segment.getLast();
        }
        assertEquals(ore.west(), from);
        for (int i = outbound.size() - 1; i > 0; i--) {
            var low = outbound.get(i);
            var high = outbound.get(i - 1);
            assertTrue(AgentMaterialRun.reversible(nativeLeg(low, high), low, low.above(2)::equals));
        }
    }

    @Test
    public void mineSegmentsPassTheOldStairWithoutReusingItsEndpoints() {
        BlockPos lower = new BlockPos(0, 0, 0);
        BlockPos upper = lower.offset(2, 2, 0);
        BlockPos ore = lower.offset(30, -22, 0);
        var oldRoute = List.of(lower, lower.north().above(), lower.north(2).above(2),
                lower.north(2).east().above(2), upper.north(2), upper.north(), upper);
        var walked = new java.util.HashSet<>(oldRoute);
        var protectedTreads = oldRoute.stream().map(BlockPos::below).collect(java.util.stream.Collectors.toSet());
        assertEquals(AgentProductionRoute.horizontal(lower, ore) + Math.abs(lower.getY() - ore.getY()),
                AgentProductionRoute.horizontal(upper, ore) + Math.abs(upper.getY() - ore.getY()));

        BlockPos feet = lower;
        int cuts = 0;
        for (int segment = 0; segment < 8 && AgentProductionRoute.mineDistance(feet, ore) > 0; segment++) {
            var path = AgentProductionRoute.planToward(feet, ore, (from, to) -> {
                if (Math.abs(to.getZ()) > 4 || to.getY() < ore.getY() || to.getY() > from.getY()
                        || to.below().equals(ore)) return null;
                var cells = to.getY() < from.getY() ? List.of(to.above(2), to.above(), to) : List.of(to.above(), to);
                if (cells.stream().anyMatch(cell -> cell.equals(ore) || protectedTreads.contains(cell))) return null;
                return new AgentProductionRoute.Step(to, cells);
            }, walked);
            assertFalse(path.isEmpty());
            assertTrue(AgentProductionRoute.mineDistance(path.getLast(), ore) < AgentProductionRoute.mineDistance(feet, ore));
            for (BlockPos stand : path) {
                assertTrue(walked.add(stand));
                cuts += stand.getY() < feet.getY() ? 3 : 2;
                protectedTreads.add(stand.below());
                feet = stand;
            }
        }
        assertEquals(0, AgentProductionRoute.mineDistance(feet, ore));
        assertTrue(cuts > 60 && cuts < 110);
    }

    @Test
    public void onlyProvenFurnaceOutputWithBackpackGainCompletesProduction() {
        assertFalse(AgentGoalProgress.provesProducedIngot(0, 0, 0));
        assertFalse(AgentGoalProgress.provesProducedIngot(0, 0, 1));
        assertFalse(AgentGoalProgress.provesProducedIngot(1, 1, 1));
        assertTrue(AgentGoalProgress.provesProducedIngot(1, 0, 1));
    }
}
