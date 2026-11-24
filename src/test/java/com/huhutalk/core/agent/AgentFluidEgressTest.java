package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AgentFluidEgressTest {
    private static final Object FLUID = new Object(), OTHER = new Object();
    private static final BlockPos START = new BlockPos(0, 0, 0), END = new BlockPos(1, 0, 0);
    private static final AgentFluidEgress.Cell AIR = new AgentFluidEgress.Cell(null, false, true);
    private static class Grid implements AgentFluidEgress.Grid {
        final Map<BlockPos, AgentFluidEgress.Cell> cells = new HashMap<>();
        public AgentFluidEgress.Cell cell(BlockPos p) { return cells.getOrDefault(p, AIR); }
        public boolean stand(BlockPos p) { return p.equals(END); }
    }
    private static Path path(BlockPos... positions) {
        return new Path(Arrays.stream(positions).map(p -> new Node(p.getX(), p.getY(), p.getZ())).toList(), END, true);
    }
    @Test public void requiresContactAndSafeShortExit() {
        Grid g = new Grid(); g.cells.put(START, new AgentFluidEgress.Cell(FLUID, false, true));
        assertTrue(AgentFluidEgress.eligible(START, END, FLUID, true));
        assertFalse(AgentFluidEgress.eligible(START, END, null, true));
        assertTrue(AgentFluidEgress.inspect(path(START, END), START, END, FLUID, g));
        assertFalse(AgentFluidEgress.inspect(path(START, END), START, END, null, g));
        g.cells.put(START.above(), new AgentFluidEgress.Cell(OTHER, false, true));
        assertFalse(AgentFluidEgress.inspect(path(START, END), START, END, FLUID, g));
    }
    @Test public void rejectsReentryAndLongPaths() {
        Grid g = new Grid(); g.cells.put(START, new AgentFluidEgress.Cell(FLUID, false, true));
        assertFalse(AgentFluidEgress.inspect(path(START, END, START, END), START, END, FLUID, g));
        assertFalse(AgentFluidEgress.inspect(path(START, START, START, START, END), START, END, FLUID, g));
    }
    @Test public void acceptsSurfaceNodeAboveContactAndRejectsReentry() {
        Grid g = new Grid();
        g.cells.put(START, new AgentFluidEgress.Cell(FLUID, false, true));
        BlockPos surface = START.above();
        assertTrue(AgentFluidEgress.inspect(path(surface, END), START, END, FLUID, g));
        assertFalse(AgentFluidEgress.inspect(path(END, surface, END), END, END, FLUID, g));
    }
    @Test public void waterDoesNotQualifyForEgress() {
        assertFalse(AgentFluidEgress.qualifiesFluid(true));
        assertTrue(AgentFluidEgress.qualifiesFluid(false));
    }
    @Test public void jumpRequiresOwnedAdjacentHigherBank() {
        BlockPos high = END.above();
        assertTrue(AgentFluidEgress.jumpEligible(START, high, true, true, true, true, 5));
        assertTrue(AgentFluidEgress.jumpEligible(START, high, true, true, true, true, 6));
        assertFalse(AgentFluidEgress.jumpEligible(START, high, true, false, true, true, 5));
        assertFalse(AgentFluidEgress.jumpEligible(START, high, true, true, false, true, 5));
        assertFalse(AgentFluidEgress.jumpEligible(START, END, true, true, true, true, 5));
        assertFalse(AgentFluidEgress.jumpEligible(START, high, true, true, true, true, 80));
    }
    @Test public void hazardousStartingFluidDoesNotExcuseTerrainOrCollision() {
        Grid g = new Grid();
        g.cells.put(START, new AgentFluidEgress.Cell(FLUID, false, true));
        assertTrue(AgentFluidEgress.inspect(path(START, END), START, END, FLUID, g));
        g.cells.put(START.below(), new AgentFluidEgress.Cell(null, true, true));
        assertFalse(AgentFluidEgress.inspect(path(START, END), START, END, FLUID, g));
        g.cells.put(START.below(), AIR);
        g.cells.put(START, new AgentFluidEgress.Cell(FLUID, false, false));
        assertFalse(AgentFluidEgress.inspect(path(START, END), START, END, FLUID, g));
        g.cells.put(START, new AgentFluidEgress.Cell(FLUID, false, true));
        g.cells.put(END, new AgentFluidEgress.Cell(OTHER, false, true));
        assertFalse(AgentFluidEgress.inspect(path(START, END), START, END, FLUID, g));
    }
}
