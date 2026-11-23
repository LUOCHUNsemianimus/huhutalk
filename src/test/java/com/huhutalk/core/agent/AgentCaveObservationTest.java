package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.Test;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class AgentCaveObservationTest {
    @Test
    public void admitsAVisibleRoofedTurnAfterTheLip() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos lip = origin.east();
        BlockPos down = lip.east().below();
        BlockPos turn = down.north().below();
        Set<BlockPos> stands = Set.of(lip, down, turn);
        AgentCaveObservation.View view = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return stands.contains(p); }
            public boolean rockRoof(BlockPos p) { return p.equals(turn); }
        };
        assertTrue(AgentCaveObservation.scanPaths(origin, view, null)
                .contains(List.of(origin, lip, down, turn)));
        AgentCaveObservation.View gap = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return p.equals(lip) || p.equals(turn); }
            public boolean rockRoof(BlockPos p) { return p.equals(turn); }
        };
        assertTrue(AgentCaveObservation.scan(origin, gap).isEmpty());
    }

    @Test
    public void openedStairsAreFilteredBeforeLimitButConnectedSideCaveRemains() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos first = origin.east().below();
        BlockPos second = first.east().below();
        BlockPos third = second.east().below();
        BlockPos fourth = third.east().below();
        AgentProspectStair.State stair = AgentProspectStair.State.fresh("iron")
                .start(origin, Direction.EAST, first, 2)
                .advance(second, 2).advance(third, 2).advance(fourth, 2);
        BlockPos lip = second.north();
        BlockPos sideDown = lip.north().below();
        BlockPos sideCave = sideDown.north().below();
        Set<BlockPos> stairs = Set.of(first, second, third, fourth);
        Set<BlockPos> all = Set.of(first, second, third, fourth, lip, sideDown, sideCave);
        AgentCaveObservation.View stairView = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return stairs.contains(p); }
            public boolean rockRoof(BlockPos p) { return stairs.contains(p); }
        };
        AgentCaveObservation.View branchView = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return all.contains(p); }
            public boolean rockRoof(BlockPos p) { return stairs.contains(p) || p.equals(sideCave); }
        };
        assertTrue(AgentCaveObservation.scan(origin, stairView).contains(third));
        assertTrue(AgentCaveObservation.scan(origin, stairView, stair).isEmpty());
        assertTrue(AgentCaveObservation.scan(origin, branchView, stair).contains(sideCave));
        assertFalse(AgentCaveObservation.isNaturalCandidate(origin, stair));
        assertFalse(AgentCaveObservation.isNaturalCandidate(third, stair));
        assertTrue(AgentCaveObservation.isNaturalCandidate(sideCave, stair));
        assertEquals(AgentCaveObservation.scan(origin, branchView),
                AgentCaveObservation.scan(origin, branchView, AgentProspectStair.State.fresh("iron")));
    }

    @Test
    public void openSlopeIsNotCaveButRoofedSlopeIsAndPitIsNot() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos first = origin.east();
        BlockPos second = first.east().below();
        BlockPos third = second.east().below();
        Set<BlockPos> safe = Set.of(first, second, third);
        AgentCaveObservation.View view = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return safe.contains(p); }
            public boolean rockRoof(BlockPos p) { return false; }
        };
        assertTrue(AgentCaveObservation.scan(origin, view).isEmpty());
        AgentCaveObservation.View roofed = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return safe.contains(p); }
            public boolean rockRoof(BlockPos p) { return p.equals(third); }
        };
        assertTrue(AgentCaveObservation.scan(origin, roofed).contains(third));
        AgentCaveObservation.View pit = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return p.equals(first); }
            public boolean rockRoof(BlockPos p) { return false; }
        };
        assertTrue(AgentCaveObservation.scan(origin, pit).isEmpty());
    }

    @Test
    public void roofedEntranceOffersVisibleForwardStandAndRejectsUnroofedDrop() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos lip = origin.east();
        BlockPos entrance = lip.east().below();
        BlockPos forward = entrance.east();
        Set<BlockPos> safeAndVisible = Set.of(lip, entrance, forward);
        AgentCaveObservation.View cave = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return safeAndVisible.contains(p); }
            public boolean rockRoof(BlockPos p) { return p.equals(entrance) || p.equals(forward); }
        };
        assertTrue(AgentCaveObservation.scan(origin, cave).contains(forward));
        AgentCaveObservation.View cliff = new AgentCaveObservation.View() {
            public boolean stand(BlockPos p) { return safeAndVisible.contains(p); }
            public boolean rockRoof(BlockPos p) { return false; }
        };
        assertTrue(AgentCaveObservation.scan(origin, cliff).isEmpty());
    }
}
