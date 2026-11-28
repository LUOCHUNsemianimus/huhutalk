package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 探挖动作的纯边界：64 块单目标上限不可重放、准入拒绝原因、只允许紧邻水平/下一层
 * 台阶、固定方向、候选/回执 JSON 诚实带阶梯状态且不泄露方块或隐藏矿物名称。
 */
public class AgentProspectActionTest {

    @Test
    public void shaftRankingPrefersSupportedNearWallTurnOverMovingAway() {
        BlockPos front = new BlockPos(0, 10, 0);
        BlockPos shaft = new BlockPos(1, 11, 1);
        var away = new AgentProspectAction.Candidate(front.north(), front.north().below(), Direction.NORTH);
        var around = new AgentProspectAction.Candidate(front.east(), front.east(), Direction.EAST);
        var downNear = new AgentProspectAction.Candidate(front.south(), front.south().below(), Direction.SOUTH);
        assertEquals(List.of(downNear, around, away), AgentProspectAction.rankShaftCandidates(
                List.of(away, around, downNear), front, shaft, Direction.NORTH));
    }

    @Test
    public void sharedCandidateSelectionAndYieldLifecycle() {
        var missing = new AgentProspectAction.UnitResult(null, AgentProspectAction.Rejection.UNLOADED);
        var sight = new AgentProspectAction.UnitResult(null, AgentProspectAction.Rejection.REACH_OR_SIGHT);
        var candidate = new AgentProspectAction.Candidate(BlockPos.ZERO, BlockPos.ZERO.east(), Direction.EAST);
        var allowed = new AgentProspectAction.UnitResult(candidate, AgentProspectAction.Rejection.NONE);
        assertNull(AgentProspectAction.firstAllowed(missing, sight).candidate());
        assertEquals(candidate, AgentProspectAction.firstAllowed(missing, allowed).candidate());
        var key = new AgentGoalService.YieldedStair("g", "dimension", BlockPos.ZERO);
        var remembered = AgentGoalService.updateYieldedStair(null, key, true, true, false);
        assertEquals(key, remembered);
        assertEquals(key, AgentGoalService.updateYieldedStair(remembered, key, false, false, false));
        assertNull(AgentGoalService.updateYieldedStair(remembered, key, true, false, true));
        assertNull(AgentGoalService.updateYieldedStair(remembered,
                new AgentGoalService.YieldedStair("g", "dimension", BlockPos.ZERO.east()), false, false, false));
        assertNull(AgentGoalService.updateYieldedStair(remembered,
                new AgentGoalService.YieldedStair("other", "dimension", BlockPos.ZERO), false, false, false));
        assertNull(AgentGoalService.updateYieldedStair(remembered,
                new AgentGoalService.YieldedStair("g", "other", BlockPos.ZERO), false, false, false));
    }

    @Test
    public void yieldedStairProjectsOnlyConfirmedReachablePredecessors() {
        BlockPos entrance = new BlockPos(10, 70, 10);
        BlockPos first = entrance.east().below();
        BlockPos previous = first.east();
        BlockPos front = previous.east();
        var stair = new AgentProspectStair.State("g", entrance, Direction.EAST,
                List.of(first, previous, front), 4, "", false, true, List.of(), List.of(), false);
        var blocked = AgentProspectAction.retreatOffer(stair, null, front, "stair_blocked", p -> true);
        assertEquals(previous, AgentProspectAction.yieldedOffer(blocked, stair, null, front, true, p -> true).returnStand());
        var forward = AgentProspectAction.returnOffer(stair, null, previous);
        assertEquals(front, forward.returnStand());
        var retreat = AgentProspectAction.yieldedOffer(forward, stair, null, previous, true, p -> true);
        assertEquals(first, retreat.returnStand());
        assertEquals(stair.used(), retreat.used());
        assertEquals(stair.remaining(), retreat.remaining());
        assertNull(AgentProspectAction.yieldedOffer(forward, stair, null, previous, true, p -> false).returnStand());
        assertNull(AgentProspectAction.yieldedOffer(forward, stair, null, previous, false, p -> true).returnStand());
        assertNull(AgentProspectAction.yieldedOffer(AgentProspectAction.returnOffer(stair, null, entrance),
                stair, null, entrance, true, p -> true).returnStand());
        BlockPos outside = entrance.north();
        assertNull(AgentProspectAction.yieldedOffer(AgentProspectAction.returnOffer(stair, null, outside),
                stair, null, outside, true, p -> true).returnStand());
        var pending = new AgentProspectStair.State("g", entrance, Direction.EAST,
                List.of(first, previous, front), 4, "", false, true, List.of(), List.of(), true);
        assertNull(AgentProspectAction.yieldedOffer(blocked, pending, null, front, true, p -> true).returnStand());
    }

    @Test
    public void stoppedStairDoesNotOfferReturnAfterLeavingButOpenStairDoes() {
        BlockPos entrance = new BlockPos(48, 68, 57);
        BlockPos latest = new BlockPos(49, 67, 57);
        AgentProspectStair.State open = AgentProspectStair.State.fresh("goal")
                .start(entrance, Direction.EAST, latest, 2).markRecoveryUsed();
        assertTrue(open.atNextStand(latest));
        assertEquals(latest, AgentProspectAction.returnOffer(open, null, entrance).returnStand());
        AgentProspectStair.State stopped = open.stop("stair_blocked");
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        AgentProspectStair.save(tag, stopped);
        AgentProspectStair.State restored = AgentProspectStair.load(tag, "goal");
        assertEquals(open, restored);
        assertEquals(latest, AgentProspectAction.returnOffer(restored, null, entrance).returnStand());
    }

    @Test
    public void recordedRouteSupportsAreProtectedAndSelectionSkipsThem() {
        BlockPos entrance = new BlockPos(41, 70, 62);
        BlockPos first = new BlockPos(41, 69, 61);
        BlockPos latest = new BlockPos(41, 66, 58);
        AgentProspectStair.State stair = AgentProspectStair.State.fresh("route")
                .begin(entrance, Direction.NORTH)
                .advance(first, 2)
                .advance(new BlockPos(41, 68, 60), 2)
                .advance(new BlockPos(41, 67, 59), 2)
                .advance(latest, 2);
        BlockPos cave = new BlockPos(43, 66, 58);
        BlockPos caveNext = new BlockPos(44, 66, 58);
        AgentCaveRoute route = AgentCaveRoute.fresh(cave).advance(caveNext, caveNext, true);
        AgentGoal goal = AgentGoal.begin("route", java.util.UUID.randomUUID(), "stable",
                java.util.UUID.randomUUID(), net.minecraft.world.level.Level.OVERWORLD, "test", 0,
                AgentGoalProgress.Contract.unverified("test"), AgentGoalProgress.Baseline.of(java.util.Map.of()))
                .withProspectStair(stair).withCaveRoute(route);
        assertTrue(AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, entrance.below()));
        assertTrue(AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, first.below()));
        assertTrue(AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, new BlockPos(41, 65, 58)));
        assertTrue(AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, caveNext.below()));
        assertFalse(AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.NETHER, latest.below()));
        assertFalse(AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, latest));
        BlockPos legal = new BlockPos(42, 65, 58);
        assertEquals(legal, AgentGoalService.nearestUnprotectedResource(goal, net.minecraft.world.level.Level.OVERWORLD,
                new net.minecraft.world.phys.Vec3(41.5, 66, 58.5), java.util.stream.Stream.of(latest.below(), legal)));
    }

    @Test
    public void perGoalBudgetIsBoundedAndCannotBeReplayed() {
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-a");
        assertEquals(AgentProspectAction.MAX_TOTAL_BLOCKS, state.remaining());
        state = state.consume(2);
        assertEquals(2, state.used());
        assertEquals(AgentProspectAction.MAX_TOTAL_BLOCKS - 2, state.remaining());
        state = state.consume(208);
        assertEquals(AgentProspectAction.MAX_TOTAL_BLOCKS, state.used());
        assertEquals(0, state.remaining());
        state = state.consume(1);
        assertEquals("超过上限的破坏不能继续放大", AgentProspectAction.MAX_TOTAL_BLOCKS,
                state.used());
        assertTrue(state.goalId().equals("goal-a"));
        assertFalse("旧目标的阶梯状态不能命中新目标",
                AgentProspectStair.State.fresh("goal-b").goalId().equals("goal-a"));
    }

    @Test
    public void eligibilityRejectsUnapprovedMissingToolAndBudget() {
        assertEquals("not_first_ingot_goal",
                AgentProspectAction.ineligibleReason(false, true, false, 1, true,
                        false, false, false, 0, false, 64));
        assertEquals("goal_complete",
                AgentProspectAction.ineligibleReason(true, true, true, 1, true,
                        false, false, false, 0, false, 64));
        assertEquals("pickaxe_required",
                AgentProspectAction.ineligibleReason(true, true, false, 1, false,
                        false, false, false, 0, false, 64));
        assertNull(AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        false, false, true, 0, false, 64));
        assertEquals("prospect_budget_exhausted",
                AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        false, false, false, 0, false, 0));
        assertEquals("direct_stone_available",
                AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        false, false, false, 0, true, 64));
        assertEquals("stone_available_for_pickaxe",
                AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        false, false, false, 3, false, 64));
        assertEquals("direct_iron_available",
                AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        true, false, false, 0, true, 64));
        assertEquals("raw_iron_available",
                AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        true, true, false, 0, false, 64));
        assertNull("有工具、有真实缺口且无直接可采目标时才应产生候选",
                AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                        false, false, false, 0, false, 64));
    }

    @Test
    public void airAndNonWhitelistBlocksAreFilteredBeforeGuardChecks() {
        assertFalse("空气不能成为候选或占用守卫检查名额",
                AgentProspectAction.isProspectableMaterialId("minecraft:air"));
        assertFalse(AgentProspectAction.isProspectableMaterialId("minecraft:cave_air"));
        assertFalse(AgentProspectAction.isProspectableMaterialId("minecraft:water"));
        assertFalse("玩家建筑石料不在自然白名单",
                AgentProspectAction.isProspectableMaterialId("minecraft:cobblestone"));
        assertFalse(AgentProspectAction.isProspectableMaterialId("minecraft:oak_planks"));
        assertFalse(AgentProspectAction.isProspectableMaterialId(null));
        assertTrue(AgentProspectAction.isProspectableMaterialId("minecraft:dirt"));
        assertTrue(AgentProspectAction.isProspectableMaterialId("minecraft:grass_block"));
        assertTrue(AgentProspectAction.isProspectableMaterialId("minecraft:stone"));
        assertTrue(AgentProspectAction.isProspectableMaterialId("minecraft:deepslate"));
    }

    @Test
    public void onlyLateralFeetOrStepDownOffsetsAreOpenings() {
        assertTrue(AgentProspectAction.isSafeOpeningOffset(1, 0, 0));
        assertTrue(AgentProspectAction.isSafeOpeningOffset(-2, -1, 1));
        assertFalse("正下方脚下禁止", AgentProspectAction.isSafeOpeningOffset(0, -1, 0));
        assertFalse("正上方头顶禁止", AgentProspectAction.isSafeOpeningOffset(0, 0, 0));
        assertFalse("向上开口禁止", AgentProspectAction.isSafeOpeningOffset(1, 1, 0));
        assertFalse("向下超过一步禁止", AgentProspectAction.isSafeOpeningOffset(1, -2, 0));
    }

    @Test
    public void diagonalCandidatesKeepOneHorizontalDirection() {
        assertEquals(Direction.EAST, AgentProspectAction.horizontalDirection(2, 1));
        assertEquals(Direction.WEST, AgentProspectAction.horizontalDirection(-2, 1));
        assertEquals(Direction.SOUTH, AgentProspectAction.horizontalDirection(0, 3));
        assertEquals(Direction.NORTH, AgentProspectAction.horizontalDirection(1, -3));
        assertNull(AgentProspectAction.horizontalDirection(0, 0));
    }

    @Test
    public void offerJsonCarriesBudgetStairAndOnlyAllowedCoordinates() {
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-a").consume(1);
        AgentProspectAction.Candidate candidate = new AgentProspectAction.Candidate(
                new BlockPos(5, 63, 5), new BlockPos(5, 63, 5), Direction.EAST);
        AgentProspectAction.Offer offer = new AgentProspectAction.Offer(
                true, "", List.of(candidate), state.used(), AgentProspectAction.MAX_TOTAL_BLOCKS,
                state.remaining(), null, state);
        String json = offer.toJson();

        assertTrue(json.contains("\"status\":\"available\""));
        assertTrue(json.contains("\"used\":1"));
        assertTrue(json.contains("\"max\":208"));
        assertTrue(json.contains("\"remaining\":207"));
        assertTrue(json.contains("\"max_blocks_per_action\":2"));
        assertTrue(json.contains("\"x\":5,\"y\":63,\"z\":5"));
        assertTrue(json.contains("\"stand\":{\"x\":5,\"y\":63,\"z\":5}"));
        assertTrue("阶梯状态必须可见", json.contains("\"stair\":{\"started\":false"));
        assertFalse("候选输出不能泄露具体矿石/方块 ID", json.contains("iron_ore"));
        assertFalse(json.contains("minecraft:iron"));
        assertFalse(json.contains("diamond"));
        assertFalse(json.contains("block_before"));
    }

    @Test
    public void failureReceiptIsHonestAndKeepsBudget() {
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-a").consume(2);
        AgentProspectAction.Result result = AgentProspectAction.Result.fail(
                "guard:target_not_visible", "goal-a", state);

        assertFalse(result.ok());
        assertEquals(0, result.blocksUsed());
        assertEquals("guard:target_not_visible", result.reason());
        assertTrue(result.json().contains("\"ok\":false"));
        assertTrue(result.json().contains("\"reason\":\"guard:target_not_visible\""));
        assertTrue(result.json().contains("\"used\":2"));
        assertTrue(result.json().contains("\"remaining\":206"));
        assertEquals(state, result.state());
    }

    @Test
    public void failedReturnIsHiddenButStairHistoryAndMovedRetryRemain() {
        BlockPos entrance = new BlockPos(10, 68, 54);
        BlockPos step = entrance.north().below();
        BlockPos origin = new BlockPos(16, 68, 54);
        AgentProspectStair.State stair = AgentProspectStair.State.fresh("goal-a")
                .start(entrance, Direction.NORTH, step, 2);
        AgentResourceMemory.State memory = AgentResourceMemory.State.empty("goal-a", "overworld");
        assertEquals(entrance, AgentProspectAction.returnOffer(stair, memory, origin).returnStand());
        memory = memory.withFailure(entrance, origin, "path_unreachable", 10L);
        AgentProspectAction.Offer failed = AgentProspectAction.returnOffer(stair, memory, origin);
        assertNull(failed.returnStand());
        assertEquals("return_stand_recently_failed", failed.reason());
        assertEquals(stair, failed.stair());
        assertTrue(failed.toJson().contains("\"return_stand\":null"));
        assertTrue(failed.toJson().contains("\"next_stand\":{"));
        assertTrue(failed.toJson().contains("\"step_path\":[{"));
        assertFalse(memory.isFailed(entrance.south(4), origin));
        assertEquals(entrance, AgentProspectAction.returnOffer(stair, memory, origin.east(3)).returnStand());
    }

    @Test
    public void failedIntermediateReturnDoesNotSkipTheBadStand() {
        BlockPos entrance = new BlockPos(0, 80, 0);
        BlockPos first = entrance.east().below();
        BlockPos second = entrance.east(2).below(2);
        var stair = AgentProspectStair.State.fresh("goal-a").start(entrance, Direction.EAST, first, 1)
                .advance(second, 1).advance(entrance.east(3).below(3), 1);
        var memory = AgentResourceMemory.State.empty("goal-a", "overworld")
                .withFailure(second, first, "path_unreachable", 10L);
        var offer = AgentProspectAction.returnOffer(stair, memory, first);
        assertNull(offer.returnStand());
        assertEquals("return_stand_recently_failed", offer.reason());
        assertEquals(stair, offer.stair());
    }

    @Test
    public void exhaustedRetreatFollowsRecordedRouteWithoutSkippingFailures() {
        BlockPos entrance = new BlockPos(0, 80, 0);
        BlockPos first = entrance.east().below();
        BlockPos second = first.east().below();
        BlockPos third = second.east().below();
        var stair = AgentProspectStair.State.fresh("goal-a")
                .start(entrance, Direction.EAST, first, 1)
                .advance(second, 1).advance(third, 1).consume(205);
        var memory = AgentResourceMemory.State.empty("goal-a", "overworld");
        assertEquals(0, stair.remaining());
        assertEquals(second, AgentProspectAction.retreatOffer(stair, memory, third, "prospect_budget_exhausted", p -> true).returnStand());
        assertEquals(first, AgentProspectAction.retreatOffer(stair, memory, second, "prospect_budget_exhausted", p -> true).returnStand());
        assertEquals(entrance, AgentProspectAction.retreatOffer(stair, memory, first, "prospect_budget_exhausted", p -> true).returnStand());
        assertNull(AgentProspectAction.retreatOffer(stair, memory, entrance, "prospect_budget_exhausted", p -> true).returnStand());
        assertNull(AgentProspectAction.retreatOffer(stair, memory, third.north(), "prospect_budget_exhausted", p -> true).returnStand());
        assertNull(AgentProspectAction.retreatOffer(stair, memory, third, "prospect_budget_exhausted", p -> false).returnStand());
        memory = memory.withFailure(second, third, "path_unreachable", 10L);
        assertNull(AgentProspectAction.retreatOffer(stair, memory, third, "prospect_budget_exhausted", p -> true).returnStand());
    }
}
