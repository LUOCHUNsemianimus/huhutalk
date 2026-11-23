package com.huhutalk.core.agent;

import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.Test;

import static org.junit.Assert.*;

public class AgentCaveRouteActionTest {
    @Test
    public void restartingSurfaceAfterDisplacementCannotBacktrackAcrossTheGap() {
        var run = new AgentCaveRouteAction("goal");
        run.confirmSurfaceStand(BlockPos.ZERO);
        run.confirmSurfaceStand(BlockPos.ZERO.east(8));
        run.restartSurfaceTrail(BlockPos.ZERO.west(32));
        assertTrue(run.surfaceBacktracks().isEmpty());
        assertTrue(AgentCaveRouteAction.mayResettleSurface(AgentCaveRoute.Phase.SEARCHING, 1, false));
        assertFalse(AgentCaveRouteAction.mayResettleSurface(AgentCaveRoute.Phase.SEARCHING, 1, true));
        assertFalse(AgentCaveRouteAction.mayResettleSurface(AgentCaveRoute.Phase.RETURNING, 1, false));
    }

    @Test
    public void surfaceBacktrackFoldsTheConfirmedTrailAndKeepsTheBranchVisited() {
        var run = new AgentCaveRouteAction("goal");
        var junction = new BlockPos(4, 64, 0);
        var deadEnd = junction.east(4);
        run.confirmSurfaceStand(BlockPos.ZERO);
        run.confirmSurfaceStand(junction);
        run.confirmSurfaceStand(deadEnd);
        run.remember(run.visited, deadEnd);
        assertEquals(List.of(junction, BlockPos.ZERO), run.surfaceBacktracks());
        run.confirmSurfaceStand(junction);
        assertEquals(List.of(BlockPos.ZERO), run.surfaceBacktracks());
        assertTrue(run.excluded(deadEnd));
    }

    @Test
    public void surfaceHopAndCornerCheckTheFootingBesideDryPathNodes() {
        BlockPos from = new BlockPos(-1, 64, -2);
        BlockPos to = new BlockPos(0, 65, -2);
        BlockPos shoreGap = new BlockPos(0, 65, -3);
        assertFalse(AgentCaveRouteAction.safeSurfaceEdge(from, to, p -> !p.equals(shoreGap)));
        assertTrue(AgentCaveRouteAction.safeSurfaceEdge(from, to, p -> true));
        assertTrue(AgentCaveRouteAction.safeSurfaceEdge(from, from.east(), p -> false));
        assertFalse(AgentCaveRouteAction.safeSurfaceEdge(from, from.east().north(),
                p -> !p.equals(from.north())));
    }

    @Test
    public void surfaceTerminalWaitsBrieflyForActualFooting() {
        assertTrue(AgentCaveRouteAction.awaitingSurfaceFooting(110, 100, false));
        assertFalse(AgentCaveRouteAction.awaitingSurfaceFooting(110, 100, true));
        assertFalse(AgentCaveRouteAction.awaitingSurfaceFooting(120, 100, false));
    }

    @Test
    public void descentCorridorDoesNotDependOnNativePathCompletion() {
        BlockPos target = new BlockPos(3, 40, 4);
        assertTrue(AgentCaveRouteAction.descentEligible(false, -0.1, 3.5, 41.1, 4.5, target, true, true));
        assertFalse(AgentCaveRouteAction.descentEligible(false, -0.1, 4.36, 40.5, 4.5, target, true, true));
        assertFalse(AgentCaveRouteAction.descentEligible(false, -0.1, 3.5, 41.11, 4.5, target, true, true));
        assertFalse(AgentCaveRouteAction.descentEligible(false, -0.1, 3.5, 40.5, 4.5, target, false, true));
        assertFalse(AgentCaveRouteAction.descentEligible(false, -0.1, 3.5, 40.5, 4.5, target, true, false));
        assertFalse(AgentCaveRouteAction.descentEligible(false, 0.1, 3.5, 40.5, 4.5, target, true, true));
    }
    @Test
    public void landingStateIsBoundToActionAndCorrectionIsCardinalAndLevel() {
        AgentCaveRouteAction run = new AgentCaveRouteAction("goal");
        run.actionId = "current";
        run.landingStart = 10;
        assertTrue(run.waitingFor("current"));
        assertFalse(run.waitingFor("old"));
        BlockPos target = new BlockPos(3, 40, 4);
        assertTrue(AgentCaveRouteAction.adjacent(target.east(), target));
        assertFalse(AgentCaveRouteAction.adjacent(target, target));
        assertFalse(AgentCaveRouteAction.adjacent(target.east().south(), target));
        assertFalse(AgentCaveRouteAction.adjacent(target.east().above(), target));
    }
    @Test public void diagonalCorrectionUsesOnlyCardinalLegs() {
        BlockPos start = new BlockPos(0, 64, 0);
        BlockPos middle = start.east();
        BlockPos target = middle.south();
        assertTrue(AgentCaveRouteAction.diagonal(start, target));
        assertFalse(AgentCaveRouteAction.diagonal(start, target.above()));
        assertTrue(AgentCaveRouteAction.correctionEdge(start, middle, start, middle));
        assertTrue(AgentCaveRouteAction.correctionEdge(middle, target, middle, target));
        assertFalse(AgentCaveRouteAction.correctionEdge(start, target, start, target));
        assertFalse(AgentCaveRouteAction.correctionEdge(start, start.west(), start, middle));
        assertFalse(AgentCaveRouteAction.correctionEdge(start, middle.above(), start, middle));
    }
    @Test public void attemptedAndVisitedStandsAreIndependentlyExcluded() {
        AgentCaveRouteAction run = new AgentCaveRouteAction("goal");
        BlockPos visited = new BlockPos(1, 64, 1);
        BlockPos failed = new BlockPos(2, 64, 2);
        assertFalse(run.excluded(visited));
        run.remember(run.visited, visited);
        run.remember(run.failed, failed);
        assertTrue(run.excluded(visited));
        assertTrue(run.excluded(failed));
        assertFalse(run.visited.contains(failed));
    }
    @Test public void onlyActiveSurfaceSearchConsumesBudget() {
        var searching = AgentCaveRoute.Phase.SEARCHING;
        assertTrue(AgentCaveRouteAction.countsSearchTick(searching, false, true, false));
        assertFalse(AgentCaveRouteAction.countsSearchTick(searching, true, true, false));
        assertFalse(AgentCaveRouteAction.countsSearchTick(searching, false, false, false));
        assertFalse(AgentCaveRouteAction.countsSearchTick(searching, false, true, true));
        assertFalse(AgentCaveRouteAction.countsSearchTick(AgentCaveRoute.Phase.EXPLORING, false, true, false));
        assertFalse(AgentCaveRouteAction.countsSearchTick(AgentCaveRoute.Phase.RETURNING, false, true, false));
    }
    @Test public void refreshAnchorRequiresSafeIdleSingleStationSurfaceSearch() {
        BlockPos anchor = new BlockPos(0, 64, 0);
        BlockPos diagonal = anchor.east().south();
        var searching = AgentCaveRoute.Phase.SEARCHING;
        assertTrue(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, false, true, true, anchor, diagonal));
        assertTrue(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, false, true, true, anchor, anchor.east()));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, true, true, true, anchor, diagonal));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(searching, 2, false, true, true, anchor, diagonal));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(AgentCaveRoute.Phase.RETURNING, 1, false, true, true, anchor, diagonal));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, false, false, true, anchor, diagonal));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, false, true, false, anchor, diagonal));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, false, true, true, anchor, diagonal.above()));
        assertFalse(AgentCaveRouteAction.refreshSearchAnchor(searching, 1, false, true, true, anchor, anchor.east(2)));
    }
    @Test public void confirmedArrivalRequiresBoundActionExactGroundedSafeStand() {
        BlockPos target = new BlockPos(0, 64, 0);
        assertTrue(AgentCaveRouteAction.confirmedArrival(true, true, true, target, target));
        assertFalse(AgentCaveRouteAction.confirmedArrival(false, true, true, target, target));
        assertFalse(AgentCaveRouteAction.confirmedArrival(true, false, true, target, target));
        assertFalse(AgentCaveRouteAction.confirmedArrival(true, true, false, target, target));
        assertFalse(AgentCaveRouteAction.confirmedArrival(true, true, true, target, target.east()));
    }
}
