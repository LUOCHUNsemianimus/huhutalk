package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AgentIronProductionTest {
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
    public void onlyProvenFurnaceOutputWithBackpackGainCompletesProduction() {
        assertFalse(AgentGoalProgress.provesProducedIngot(0, 0, 0));
        assertFalse(AgentGoalProgress.provesProducedIngot(0, 0, 1));
        assertFalse(AgentGoalProgress.provesProducedIngot(1, 1, 1));
        assertTrue(AgentGoalProgress.provesProducedIngot(1, 0, 1));
    }
}
