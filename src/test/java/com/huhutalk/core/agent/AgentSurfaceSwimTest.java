package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AgentSurfaceSwimTest {
    private static final AgentSurfaceSwim.Cell AIR = new AgentSurfaceSwim.Cell(false, false, false, true);
    private static final AgentSurfaceSwim.Cell WATER = new AgentSurfaceSwim.Cell(true, true, false, true);
    private static final AgentSurfaceSwim.Cell LAVA = new AgentSurfaceSwim.Cell(false, true, true, true);
    private static final AgentSurfaceSwim.Cell WALL = new AgentSurfaceSwim.Cell(false, false, false, false);
    private static BlockPos p(int x, int y, int z) { return new BlockPos(x, y, z); }
    private static final BlockPos TARGET = p(3, 0, 0);
    private static class Grid implements AgentSurfaceSwim.Grid {
        Map<BlockPos, AgentSurfaceSwim.Cell> cells = new HashMap<>();
        Set<BlockPos> stands = new HashSet<>(List.of(p(0,0,0), TARGET));
        Set<BlockPos> falling = new HashSet<>();
        public AgentSurfaceSwim.Cell cell(BlockPos p) { return cells.getOrDefault(p, AIR); }
        public boolean stand(BlockPos p) { return stands.contains(p); }
        public boolean falling(BlockPos p) { return falling.contains(p); }
    }
    private static Path path(boolean reach, BlockPos... positions) {
        return new Path(Arrays.stream(positions).map(p -> new Node(p.getX(), p.getY(), p.getZ())).toList(), TARGET, reach);
    }
    private static Grid water() {
        Grid g = new Grid(); g.cells.put(p(1,0,0), WATER); g.cells.put(p(2,0,0), WATER); return g;
    }
    private static Path full() { return path(true, p(0,0,0), p(1,0,0), p(2,0,0), TARGET); }
    @Test public void dryAndContinuousWater() {
        assertFalse(AgentSurfaceSwim.inspect(full(), TARGET, new Grid()).water());
        assertNull(AgentSurfaceSwim.inspect(full(), TARGET, water()).failure());
        Grid above = water(); above.cells.clear(); above.cells.put(p(1,-1,0), WATER); above.cells.put(p(2,-1,0), WATER);
        assertNull(AgentSurfaceSwim.inspect(full(), TARGET, above).failure());
    }
    @Test public void hazardsAndMissingShore() {
        Grid g = water(); g.cells.put(p(2,1,0), WATER);
        assertEquals("surface_path_obstructed_or_submerged", AgentSurfaceSwim.inspect(full(), TARGET, g).failure());
        g = water(); g.cells.put(p(2,0,0), LAVA);
        assertEquals("surface_path_dangerous_fluid", AgentSurfaceSwim.inspect(full(), TARGET, g).failure());
        g = water(); g.stands.remove(TARGET);
        assertEquals("surface_path_unsafe_target", AgentSurfaceSwim.inspect(full(), TARGET, g).failure());
        g = water(); g.falling.add(p(1,0,0));
        assertEquals("surface_path_falling_water", AgentSurfaceSwim.inspect(full(), TARGET, g).failure());
    }
    @Test public void brokenTransitionsAndCorners() {
        Grid g = water();
        assertEquals("surface_path_invalid_transition", AgentSurfaceSwim.inspect(path(true, p(0,0,0), p(2,0,0), TARGET), TARGET, g).failure());
        assertEquals("surface_path_invalid_transition", AgentSurfaceSwim.inspect(path(true, p(1,0,0), p(3,0,0)), TARGET, g).failure());
        g.cells.put(p(1,0,1), WATER); g.cells.put(p(0,0,1), WALL);
        assertEquals("surface_path_blocked_corner", AgentSurfaceSwim.inspect(path(true, p(0,0,0), p(1,0,1), TARGET), TARGET, g).failure());
    }
    @Test public void shallowRiseRequiresClearAdjacentDryShore() {
        BlockPos water = p(1,0,0), rise = p(1,1,0), shore = p(2,1,0), target = p(3,1,0);
        Path route = path(true, p(0,0,0), water, rise, shore, target);
        Grid g = new Grid();
        g.cells.put(water, WATER); g.stands.add(shore); g.stands.add(target);
        assertNull(AgentSurfaceSwim.inspect(route, target, g).failure());
        assertNull(AgentSurfaceSwim.inspect(route, target, g, 1).failure());
        g.cells.put(water.below(), WATER);
        assertNotNull(AgentSurfaceSwim.inspect(route, target, g, 1).failure());
        g.cells.remove(water.below()); g.cells.put(rise, WATER);
        assertNotNull(AgentSurfaceSwim.inspect(route, target, g, 1).failure());
        g.cells.remove(rise); g.cells.put(rise.above(), WALL);
        assertNotNull(AgentSurfaceSwim.inspect(route, target, g, 1).failure());
        g.cells.remove(rise.above()); g.stands.remove(shore);
        assertNotNull(AgentSurfaceSwim.inspect(route, target, g, 1).failure());
        g.stands.add(shore); g.cells.put(target, LAVA);
        assertNotNull(AgentSurfaceSwim.inspect(route, target, g, 1).failure());
        g.cells.remove(target);
        assertNotNull(AgentSurfaceSwim.inspect(path(true, water, rise, rise, shore), target, g).failure());
        assertNotNull(AgentSurfaceSwim.inspect(path(true, rise, water, shore), target, g).failure());
        assertNotNull(AgentSurfaceSwim.inspect(path(true, water, p(1,2,0), shore), target, g).failure());
        assertNotNull(AgentSurfaceSwim.inspect(path(true, water, rise, target), target, g).failure());
    }
    @Test public void truncatedWaterCanOnlyRequestExactRecheck() {
        Path partial = path(true, p(0,0,0), p(1,0,0), p(2,0,0));
        var result = AgentSurfaceSwim.inspect(partial, TARGET, water());
        assertEquals("surface_path_no_safe_exit", result.failure());
        assertTrue(AgentSurfaceSwim.retryExact(result, partial, TARGET, false));
        assertFalse(AgentSurfaceSwim.retryExact(result, partial, TARGET, true));
        assertFalse(AgentScoutObservation.endsAt(partial, TARGET));
    }
    @Test public void driftRequiresCurrentAndLateralDisplacementWithoutProgress() {
        assertTrue(AgentSurfaceSwim.drift(0, 1, 0, 0.6, 1, 0, 1.5, 0));
        assertTrue(AgentSurfaceSwim.drift(0, 1, 0.2, 0.6, 1, 0, 1.5, 0));
        assertFalse(AgentSurfaceSwim.drift(0, 0, 0, 0.6, 1, 0, 1.5, 0));
        assertFalse(AgentSurfaceSwim.drift(0, 1, 0.2, 0, 1, 0, 1.5, 0));
        assertFalse(AgentSurfaceSwim.drift(0, 1, 0.2, 0.6, 1, 0, 1.5, 1));
        assertFalse(AgentSurfaceSwim.drift(0, 1, 0.6, 0, 1, 0, 1.5, 1));
        assertFalse(AgentSurfaceSwim.drift(0, 1, 0, 0.6, 1, 0, 1.5, 1));
    }
    @Test public void retryBudgetAndSafetyGates() {
        assertTrue(AgentSurfaceSwim.retryAllowed(0, -1, 10));
        assertFalse(AgentSurfaceSwim.retryAllowed(1, 10, 29));
        assertTrue(AgentSurfaceSwim.retryAllowed(1, 10, 30));
        assertFalse(AgentSurfaceSwim.retryAllowed(2, 10, 40));
        assertTrue(AgentSurfaceSwim.safeToReplan(true, true, false, true, true));
        assertFalse(AgentSurfaceSwim.safeToReplan(false, true, false, true, true));
        assertFalse(AgentSurfaceSwim.safeToReplan(true, false, false, true, true));
        assertFalse(AgentSurfaceSwim.safeToReplan(true, true, true, true, true));
        assertFalse(AgentSurfaceSwim.safeToReplan(true, true, false, false, true));
        assertFalse(AgentSurfaceSwim.safeToReplan(true, true, false, true, false));
    }
    @Test public void endedCursorRetainsLastWaterExit() {
        Path path = full();
        path.setNextNodeIndex(path.getNodeCount());
        assertEquals(TARGET, AgentSurfaceSwim.waterExit(path, p(2,0,0), water()));
        Grid changed = water(); changed.cells.put(p(1,0,0), LAVA);
        assertNull(AgentSurfaceSwim.inspect(path, TARGET, changed, path.getNextNodeIndex()).failure());
    }
    @Test public void firstShoreRequiresAdjacentWater() {
        Grid g = water();
        Path near = path(true, TARGET);
        assertEquals(TARGET, AgentSurfaceSwim.waterExit(near, p(2,0,0), g));
        assertNull(AgentSurfaceSwim.waterExit(near, p(1,0,0), g));
        assertNull(AgentSurfaceSwim.waterExit(near, p(0,0,0), g));
    }
    @Test public void retryStatesDistinguishCooldownFromExhaustion() {
        assertEquals(AgentSurfaceSwim.Retry.READY, AgentSurfaceSwim.retryState(0, -1, 0));
        assertEquals(AgentSurfaceSwim.Retry.COOLDOWN, AgentSurfaceSwim.retryState(1, 10, 29));
        assertEquals(AgentSurfaceSwim.Retry.READY, AgentSurfaceSwim.retryState(1, 10, 30));
        assertEquals(AgentSurfaceSwim.Retry.EXHAUSTED, AgentSurfaceSwim.retryState(2, 10, 30));
    }
    @Test public void unavailableExitNeighbourIsRejected() {
        Grid g = new Grid() { @Override public AgentSurfaceSwim.Cell cell(BlockPos p) {
            return p.equals(TARGET.above()) ? null : super.cell(p);
        }};
        g.cells.put(p(2,0,0), WATER);
        assertNull(AgentSurfaceSwim.waterExit(path(true, p(2,0,0), TARGET), p(2,0,0), g));
    }
    @Test public void downstreamCandidatesStayOnTheExitShore() {
        assertEquals(List.of(p(3,0,2), p(3,0,3), p(3,0,1), p(3,0,4)),
                AgentSurfaceSwim.downstreamExits(p(2,0,0), p(1,0,0), TARGET, 0, 1));
        assertEquals(List.of(p(3,0,-2), p(3,0,-3), p(3,0,-1), p(3,0,-4)),
                AgentSurfaceSwim.downstreamExits(p(2,0,0), p(1,0,0), TARGET, 0, -1));
        assertTrue(AgentSurfaceSwim.downstreamExits(p(2,0,0), p(1,0,0), TARGET, 1, 0).isEmpty());
        assertEquals(List.of(p(3,0,5), p(3,0,6), p(3,0,4), p(3,0,3)),
                AgentSurfaceSwim.downstreamExits(p(2,0,0), p(1,0,3), TARGET, 0, 1));
        assertTrue(AgentSurfaceSwim.downstreamExits(p(2,0,0), p(1,0,3), TARGET, 0, 0).isEmpty());
        Grid g = water(); g.cells.put(p(1,0,2), WATER);
        assertFalse(AgentSurfaceSwim.downstreamPath(path(true, p(1,0,2), TARGET), p(1,0,3), 0, 1, g));
    }

    @Test public void shallowDipMarginAndActionBudget() {
        assertTrue(AgentSurfaceSwim.withinSurfaceMargin(-45.12537771425565, -45.11111110448837, 1.0 / 32));
        assertFalse(AgentSurfaceSwim.withinSurfaceMargin(-45.15, -45.11111110448837, 1.0 / 32));
        Object path = new Object(), shore = new Object();
        var w = new AgentSurfaceSwim.DipWindow();
        assertFalse(w.sample(path, 1, shore, 1, 300, 1, true, false, true));
        assertTrue(w.sample(path, 1, shore, 2, 300, 2, false, true, true));
        assertFalse(w.sample(path, 1, shore, 2, 300, 2, false, true, true));
        assertTrue(w.sample(path, 1, shore, 2, 300, 3, false, true, true));
        assertFalse(w.sample(path, 1, shore, 2, 300, 4, false, true, true));
        assertFalse(w.sample(path, 1, shore, 2, 300, 5, true, false, true));
        assertTrue(w.sample(path, 1, shore, 2, 300, 6, false, true, true));
        assertFalse(w.sample(path, 1, shore, 2, 299, 7, false, true, true));
        assertFalse(w.sample(path, 1, shore, 2, 300, 8, true, false, true));
        assertTrue(w.sample(path, 1, shore, 2, 300, 9, false, true, true));
        assertFalse(w.sample(path, 1, shore, 2, 300, 10, true, false, true));
        assertFalse(w.sample(path, 1, shore, 2, 300, 11, false, true, true));
    }
    @Test public void dipRequiresOwnedSameInstallationAndRecentProgress() {
        Object path = new Object(), shore = new Object();
        var w = new AgentSurfaceSwim.DipWindow();
        w.sample(path, 1, shore, 1, 300, 1, true, false, true);
        assertFalse(w.sample(path, 1, shore, 1, 300, 2, false, true, true));
        assertFalse(w.sample(path, 2, shore, 2, 300, 3, false, true, true));
        assertFalse(w.sample(path, 2, shore, 3, 300, 4, false, true, false));
        assertFalse(w.sample(new Object(), 2, shore, 4, 300, 5, false, true, true));
    }

}
