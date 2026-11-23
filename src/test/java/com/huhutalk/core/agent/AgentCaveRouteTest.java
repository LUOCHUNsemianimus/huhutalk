package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import org.junit.Test;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.Assert.*;

public class AgentCaveRouteTest {
    private static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID MAID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final BlockPos A = new BlockPos(0, 64, 0);
    private static final BlockPos B = new BlockPos(1, 64, 0);
    private static final BlockPos C = new BlockPos(2, 63, 0);

    private AgentGoal goal() {
        return AgentGoal.begin("cave", OWNER, "stable", MAID, Level.OVERWORLD, "test", 0,
                AgentGoalProgress.Contract.unverified("test"), AgentGoalProgress.Baseline.of(Map.of()));
    }

    @Test public void onlyExactSupportedStepsAndReversePopAreRecorded() {
        AgentCaveRoute state = AgentCaveRoute.fresh(A);
        assertSame(state, state.advance(B, A, true));
        assertSame(state, state.advance(B, B, false));
        assertSame(state, state.advance(C, C, true));
        state = state.advance(B, B, true).advance(C, C, true);
        assertEquals(List.of(A, B, C), state.route());
        state = state.withPhase(AgentCaveRoute.Phase.RETURNING);
        assertSame(state, state.retreat(A, A, true));
        assertSame(state, state.retreat(B, C, true));
        assertEquals(List.of(A, B), state.retreat(B, B, true).route());
    }

    @Test public void saveRoundTripAndLegacyAndCorruptRoute() {
        AgentCaveRoute state = AgentCaveRoute.fresh(A).advance(B, B, true)
                .spendSearchTicks(17).withPhase(AgentCaveRoute.Phase.EXPLORING);
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal().withCaveRoute(state));
        CompoundTag saved = data.save(new CompoundTag(), null);
        assertEquals(state, AgentGoalSavedData.load(saved, null).get(MAID).caveRoute());
        CompoundTag entry = saved.getList("goals", Tag.TAG_COMPOUND).getCompound(0);
        CompoundTag route = entry.getCompound("cave_route");
        route.getList("route", Tag.TAG_COMPOUND).getCompound(1).putInt("x", 100);
        assertNull(AgentGoalSavedData.load(saved, null).get(MAID).caveRoute());
        entry.remove("cave_route");
        assertNull(AgentGoalSavedData.load(saved, null).get(MAID).caveRoute());
        assertNull(goal().caveRoute());
    }

    @Test public void reloadPreservesSearchAndIncompleteReturnAcrossSaves() {
        AgentCaveRoute search = AgentCaveRoute.fresh(A);
        assertSame(search, search.afterReload());
        AgentCaveRoute incomplete = search.advance(B, B, true)
                .withPhase(AgentCaveRoute.Phase.EXPLORING).afterReload();
        assertEquals(AgentCaveRoute.Phase.RETURNING_INCOMPLETE, incomplete.phase());
        assertSame(incomplete, incomplete.advance(C, C, true));
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal().withCaveRoute(incomplete));
        AgentCaveRoute loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null)
                .get(MAID).caveRoute().afterReload();
        assertEquals(incomplete, loaded);
        assertEquals(List.of(A), loaded.retreat(A, A, true).route());
        AgentCaveRoute completeReturn = incomplete.withPhase(AgentCaveRoute.Phase.RETURNING);
        assertSame(completeReturn, completeReturn.afterReload());
    }
    @Test public void searchBudgetAndStationSurviveSave() {
        AgentCaveRoute search = AgentCaveRoute.fresh(A).spendSearchTicks(2399).atSearchStand(C);
        assertEquals(1, search.remainingSearchTicks());
        assertEquals(List.of(C), search.route());
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal().withCaveRoute(search));
        AgentCaveRoute loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null)
                .get(MAID).caveRoute();
        assertEquals(0, loaded.spendSearchTicks(1).remainingSearchTicks());
        assertThrows(IllegalArgumentException.class, () -> loaded.spendSearchTicks(2));
    }
    @Test public void areaBudgetAndReturnReasonSurviveSave() {
        AgentCaveRoute area = AgentCaveRoute.fresh(A).advance(B, B, true)
                .beginArea(2).spendAreaTick().beginReturn("cave_area_budget_exhausted", false);
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal().withCaveRoute(area));
        AgentCaveRoute loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null).get(MAID).caveRoute();
        assertEquals(1, loaded.remainingAreaTicks());
        assertEquals("cave_area_budget_exhausted", loaded.returnReason());
        assertEquals(List.of(A), loaded.retreat(A, A, true).route());
    }
}
