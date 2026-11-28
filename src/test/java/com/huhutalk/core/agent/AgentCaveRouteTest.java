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
    @org.junit.Test public void dryArrivalRequiresActualGroundedDryFooting() {
        BlockPos tail = new BlockPos(1, 2, 3);
        assertTrue(AgentCaveRouteAction.confirmedDryArrival(true, true, true, true, tail, tail));
        assertFalse(AgentCaveRouteAction.confirmedDryArrival(false, true, true, true, tail, tail));
        assertFalse(AgentCaveRouteAction.confirmedDryArrival(true, false, true, true, tail, tail));
        assertFalse(AgentCaveRouteAction.confirmedDryArrival(true, true, false, true, tail, tail));
        assertFalse(AgentCaveRouteAction.confirmedDryArrival(true, true, true, false, tail, tail));
        assertFalse(AgentCaveRouteAction.confirmedDryArrival(true, true, true, true, tail, tail.east()));
    }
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
        assertEquals(A, loaded.searchOrigin());
        assertEquals(0, loaded.spendSearchTicks(1).remainingSearchTicks());
        assertThrows(IllegalArgumentException.class, () -> loaded.spendSearchTicks(2));
    }

    @Test public void shortSearchHandoffSurvivesSaveWithoutReplacingGoal() {
        AgentGoal original = goal().withCaveRoute(AgentCaveRoute.shortSearch(A));
        assertEquals(1200, original.caveRoute().remainingSearchTicks());
        AgentGoal handedOff = original.withCaveRoute(null)
                .withProspectStair(original.prospectStair().afterSurfaceSearch());
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(handedOff);
        AgentGoal loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null).get(MAID);
        assertEquals(original.id(), loaded.id());
        assertEquals(AgentGoal.Status.ACTIVE, loaded.status());
        assertNull(loaded.caveRoute());
        assertTrue(loaded.prospectStair().surfaceSearchFinished());
        assertEquals(original.prospectStair().remaining(), loaded.prospectStair().remaining());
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
    @Test public void matchedReturnFailurePreservesEvidenceAndReload() {
        AgentCaveRoute route = AgentCaveRoute.fresh(A).advance(B, B, true)
                .recordLanding(C, C).spendSearchTicks(17).beginArea(8).spendAreaTick();
        AgentGoal original = AgentGoal.begin("cave", OWNER, "stable", MAID, Level.OVERWORLD, "iron", 0,
                AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement("minecraft:iron_ingot", 1))),
                AgentGoalProgress.Baseline.of(Map.of())).withCaveRoute(route);
        AgentCaveRouteAction run = new AgentCaveRouteAction(original.id());
        assertEquals(AgentCaveRoute.Phase.AREA_SEARCH, route.phase());
        assertFalse(route.returning());
        assertFalse(run.areaRetreat);
        run.actionId = "action";
        run.target = B;
        AgentNavigation terminal = new AgentNavigation("action", original.id(), MAID, Level.OVERWORLD, B, 0, true);
        terminal.recordRecovery("{\"expected\":{\"x\":1,\"y\":64,\"z\":0},\"feet\":{\"x\":2,\"y\":63,\"z\":0}}", null, false);
        terminal.finish(AgentNavigation.Status.BLOCKED, "cave_return_unreachable", 1);
        AgentCaveRouteAction empty = new AgentCaveRouteAction(original.id());
        empty.actionId = "action";
        empty.target = B;
        AgentNavigation wrongTarget = new AgentNavigation("action", original.id(), MAID, Level.OVERWORLD, C, 0, true);
        wrongTarget.finish(AgentNavigation.Status.BLOCKED, "cave_return_unreachable", 1);
        empty.preserveFailedReturn(original, wrongTarget, 2);
        AgentNavigation wrongGeneration = new AgentNavigation("old", original.id(), MAID, Level.OVERWORLD, B, 0, true);
        wrongGeneration.finish(AgentNavigation.Status.BLOCKED, "cave_return_unreachable", 1);
        empty.preserveFailedReturn(original, wrongGeneration, 2);
        AgentNavigation running = new AgentNavigation("action", original.id(), MAID, Level.OVERWORLD, B, 0, true);
        empty.preserveFailedReturn(original, running, 2);
        assertNull(empty.failedReturnJson(original));
        AgentCaveRoute held = run.preserveFailedReturn(original, terminal, 2);
        String frozen = terminal.toJson(2);
        assertEquals(frozen, run.failedReturnJson(original));
        AgentGoal heldGoal = original.withCaveRoute(held);
        String observation = AgentGoalObservation.heldReturnObservation(heldGoal, C, run.failedReturnJson(heldGoal));
        assertTrue(observation.contains("\"failed_action\":" + frozen));
        assertTrue(observation.contains("\"feet\":{\"x\":2,\"y\":63,\"z\":0}"));
        AgentNavigation replacement = new AgentNavigation("ordinary", original.id(), MAID, Level.OVERWORLD, A, 3, true);
        replacement.finish(AgentNavigation.Status.BLOCKED, "timeout", 4);
        run.preserveFailedReturn(original, replacement, 4);
        assertEquals(observation, AgentGoalObservation.heldReturnObservation(heldGoal, C, run.failedReturnJson(heldGoal)));
        assertNull(run.failedReturnJson(AgentGoal.begin("other", OWNER, "stable", MAID, Level.OVERWORLD, "test", 0,
                AgentGoalProgress.Contract.unverified("test"), AgentGoalProgress.Baseline.of(Map.of()))));
        assertTrue(AgentGoalObservation.heldReturnObservation(heldGoal, C, empty.failedReturnJson(heldGoal))
                .contains("\"failed_action\":{\"status\":\"unknown\"}"));
        assertEquals(AgentCaveRoute.Phase.RETURN_UNVERIFIED, held.phase());
        assertEquals("cave_return_unreachable", held.returnReason());
        assertEquals(route.route(), held.route());
        assertEquals(route.landings(), held.landings());
        assertEquals(route.anchor(), held.anchor());
        assertEquals(route.searchOrigin(), held.searchOrigin());
        assertEquals(route.remainingSearchTicks(), held.remainingSearchTicks());
        assertEquals(route.remainingAreaTicks(), held.remainingAreaTicks());
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(original.withCaveRoute(held));
        AgentGoal loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null).get(MAID);
        assertEquals(original.id(), loaded.id());
        assertEquals(AgentGoal.Status.ACTIVE, loaded.status());
        assertEquals(held, loaded.caveRoute().afterReload());
        assertSame(route, run.preserveFailedReturn(original, null, 2));
        AgentNavigation wrong = new AgentNavigation("other", original.id(), MAID, Level.OVERWORLD, B, 0, true);
        wrong.finish(AgentNavigation.Status.BLOCKED, "cave_return_unreachable", 1);
        assertSame(route, run.preserveFailedReturn(original, wrong, 2));
        AgentNavigation otherFailure = new AgentNavigation("action", original.id(), MAID, Level.OVERWORLD, B, 0, true);
        otherFailure.finish(AgentNavigation.Status.BLOCKED, "timeout", 1);
        assertSame(route, run.preserveFailedReturn(original, otherFailure, 2));
        assertSame(route, run.preserveFailedReturn(goal().withCaveRoute(route), terminal, 2));
        AgentCaveRoute returning = route.beginReturn("cave_interrupted", false);
        assertSame(returning, run.preserveFailedReturn(original.withCaveRoute(returning), terminal, 2));
        run.areaRetreat = true;
        assertSame(route, run.preserveFailedReturn(original, terminal, 2));
        run.areaRetreat = false;
        AgentCaveRoute exploring = route.withPhase(AgentCaveRoute.Phase.EXPLORING);
        assertEquals(AgentCaveRoute.Phase.RETURN_UNVERIFIED,
                run.preserveFailedReturn(original.withCaveRoute(exploring), terminal, 2).phase());
        AgentCaveRoute searching = route.withPhase(AgentCaveRoute.Phase.SEARCHING);
        assertSame(searching, run.preserveFailedReturn(original.withCaveRoute(searching), terminal, 2));
    }
    @Test public void matchedRecoveryConsumesOnlyActualTailAndRetreatsOneNodeAtATime() {
        AgentCaveRoute route = AgentCaveRoute.fresh(A).withPhase(AgentCaveRoute.Phase.EXPLORING)
                .advance(B, B, true).recordLanding(C, C).spendSearchTicks(17).beginArea(8).spendAreaTick();
        assertEquals(AgentCaveRoute.Phase.AREA_SEARCH, route.phase());
        assertEquals(List.of(A, B, C), route.route());
        assertEquals(A, route.anchor());
        assertTrue(route.landings().contains(new AgentCaveRoute.Landing(B, C, C)));
        AgentGoal original = AgentGoal.begin("cave", OWNER, "stable", MAID, Level.OVERWORLD, "iron", 0,
                AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement("minecraft:iron_ingot", 1))),
                AgentGoalProgress.Baseline.of(Map.of())).withCaveRoute(route);
        AgentCaveRouteAction run = new AgentCaveRouteAction(original.id());
        run.actionId = "action";
        run.target = B;
        AgentNavigation terminal = new AgentNavigation("action", original.id(), MAID, Level.OVERWORLD, B, 0, true);
        terminal.recordRecovery("{\"expected\":{\"x\":1,\"y\":64,\"z\":0},\"feet\":{\"x\":2,\"y\":63,\"z\":0}}", null, false);
        terminal.finish(AgentNavigation.Status.BLOCKED, "cave_return_unreachable", 1);
        AgentCaveRoute held = run.preserveFailedReturn(original, terminal, 2);
        String frozen = terminal.toJson(2);
        assertEquals(frozen, run.failedReturnJson(original));
        AgentGoal heldGoal = original.withCaveRoute(held);
        AgentCaveRouteAction empty = new AgentCaveRouteAction(original.id());
        AgentCaveRouteAction recoveryRun = new AgentCaveRouteAction(original.id());
        recoveryRun.actionId = "action";
        recoveryRun.target = B;
        assertEquals(held, recoveryRun.preserveFailedReturn(original, terminal, 2));
        recoveryRun.heldRecoveryId = "recovery";
        AgentNavigation receipt = new AgentNavigation("recovery", original.id(), MAID, Level.OVERWORLD, C, 3, true);
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, receipt, true, true, true, C, 4));
        receipt.finish(AgentNavigation.Status.BLOCKED, "timeout", 4);
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, receipt, true, true, true, C, 4));
        AgentNavigation arrivedReceipt = new AgentNavigation("recovery", original.id(), MAID, Level.OVERWORLD, C, 3, true);
        arrivedReceipt.finish(AgentNavigation.Status.ARRIVED, "arrived", 4);
        AgentNavigation replacedReceipt = new AgentNavigation("replacement", original.id(), MAID, Level.OVERWORLD, C, 3, true);
        replacedReceipt.finish(AgentNavigation.Status.ARRIVED, "arrived", 4);
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, replacedReceipt, true, true, true, C, 4));
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, arrivedReceipt, false, true, true, C, 4));
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, arrivedReceipt, true, false, true, C, 4));
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, arrivedReceipt, true, true, false, C, 4));
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, arrivedReceipt, true, true, true, B, 4));
        assertSame(held, empty.consumeHeldRecovery(heldGoal, arrivedReceipt, true, true, true, C, 4));
        AgentCaveRoute resumed = recoveryRun.consumeHeldRecovery(heldGoal, arrivedReceipt, true, true, true, C, 4);
        assertEquals(AgentCaveRoute.Phase.RETURNING_INCOMPLETE, resumed.phase());
        assertEquals("cave_recovery_return", resumed.returnReason());
        assertEquals(List.of(A, B, C), resumed.route());
        assertEquals(held.landings(), resumed.landings());
        assertEquals(held.remainingSearchTicks(), resumed.remainingSearchTicks());
        assertEquals(held.remainingAreaTicks(), resumed.remainingAreaTicks());
        assertSame(resumed, resumed.retreat(A, A, true));
        AgentCaveRoute atB = resumed.retreat(B, B, true);
        assertEquals(List.of(A, B), atB.route());
        assertEquals(List.of(A), atB.retreat(A, A, true).route());
        assertSame(held, recoveryRun.consumeHeldRecovery(heldGoal, arrivedReceipt, true, true, true, C, 4));
        AgentCaveRoute blocked = resumed.recoveryReturnBlocked();
        assertEquals(AgentCaveRoute.Phase.RETURN_UNVERIFIED, blocked.phase());
        assertEquals("cave_recovery_return_blocked", blocked.returnReason());
        assertEquals(resumed.route(), blocked.route());
        assertSame(held, held.recoveryReturnBlocked());
        assertSame(blocked, recoveryRun.consumeHeldRecovery(original.withCaveRoute(blocked), arrivedReceipt, true, true, true, C, 5));
        AgentGoalSavedData blockedData = new AgentGoalSavedData();
        blockedData.put(original.withCaveRoute(blocked));
        assertEquals(blocked, AgentGoalSavedData.load(blockedData.save(new CompoundTag(), null), null).get(MAID).caveRoute().afterReload());
        assertFalse(AgentGoalObservation.heldReturnObservation(original.withCaveRoute(blocked), C, frozen).contains("\"action\":\"navigate\""));
    }

}
