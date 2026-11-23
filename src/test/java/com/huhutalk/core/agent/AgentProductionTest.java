package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 首个铁锭生产协议的状态边界：新动作解析、熔炉任务必须等真实完成回执、合成/放置
 * 同步完成后只基于新观察重规划，以及重复/晚到回执不叠加决策。
 */
public class AgentProductionTest {

    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-0000000000c2");

    private static final AgentDecisionLoop.GoalRun.ActionExecutor ACCEPT =
            (goalId, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "");

    private static AgentDecisionLoop.GoalRun run() {
        return new AgentDecisionLoop.GoalRun(MAID, "goal-c2", 100L);
    }

    @Test
    public void productionDecisionsRequireTheirExactFields() {
        AgentDecisionLoop.GoalRun.Decision craft = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"craft\",\"recipe\":\"minecraft:oak_planks\"}");
        assertNotNull(craft);
        assertEquals(AgentDecisionLoop.GoalRun.Action.CRAFT, craft.action());
        assertEquals("minecraft:oak_planks", craft.recipe());

        AgentDecisionLoop.GoalRun.Decision place = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"place\",\"item\":\"minecraft:crafting_table\",\"x\":1,\"y\":64,\"z\":-2}");
        assertNotNull(place);
        assertEquals(AgentDecisionLoop.GoalRun.Action.PLACE, place.action());
        assertEquals("minecraft:crafting_table", place.item());
        assertEquals(1, place.x().intValue());

        AgentDecisionLoop.GoalRun.Decision smelt = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"smelt\",\"x\":1,\"y\":64,\"z\":-2,"
                        + "\"item\":\"minecraft:raw_iron\",\"fuel\":\"minecraft:oak_planks\"}");
        assertNotNull(smelt);
        assertEquals(AgentDecisionLoop.GoalRun.Action.SMELT, smelt.action());
        assertEquals("minecraft:raw_iron", smelt.item());
        assertEquals("minecraft:oak_planks", smelt.fuel());

        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"craft\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"place\",\"item\":\"minecraft:crafting_table\",\"x\":1}"));
        assertNull(AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"smelt\",\"x\":1,\"y\":64,\"z\":0,"
                        + "\"item\":\"minecraft:raw_iron\"}"));
    }

    @Test
    public void smeltWaitsForRealFurnaceOutcomeAndIgnoresDuplicates() {
        AgentDecisionLoop.GoalRun run = run();
        assertTrue(run.canRequestPlan(100L, false));
        long token = run.beginPlan(100L);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.smelt(
                1, 64, 1, "minecraft:raw_iron", "minecraft:oak_planks"),
                100L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals("smelting_started", run.statusReason());
        assertFalse("熔炼未完成前不得发起下一轮",
                run.canRequestPlan(150L, false));

        AgentGoalService.ResourceOutcome done = new AgentGoalService.ResourceOutcome(
                "goal-c2", "action-smelt", "smelted", "collected");
        run.onResourceOutcome(done, 320L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals("smelted", run.status().lastNavigationStatus());
        assertTrue("真实熔炉产物必须唤醒下一轮", run.canRequestPlan(320L, false));

        long second = run.beginPlan(320L);
        run.onDecision(second, AgentDecisionLoop.GoalRun.Decision.wait("look"), 320L, ACCEPT, false);
        run.onResourceOutcome(done, 321L);
        assertEquals("重复回执不能解锁第二次后续规划",
                AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertFalse(run.canRequestPlan(322L, false));
    }

    @Test
    public void repeatedSmeltIsRejectedOnlyForSameLoadedNonFurnaceTarget() {
        AgentDecisionLoop.GoalRun.Decision smelt = AgentDecisionLoop.GoalRun.Decision.smelt(
                1, 64, -2, "minecraft:raw_iron", "minecraft:coal");
        BlockPos target = new BlockPos(1, 64, -2);

        assertEquals("smelt_not_a_furnace", AgentGoalService.repeatedActionRejection(
                smelt, "smelt", "not_a_furnace", target, true, false, false, false));
        assertNull("未加载坐标必须恢复正常校验", AgentGoalService.repeatedActionRejection(
                smelt, "smelt", "not_a_furnace", target, false, false, false, false));
        assertNull("方块变化为炉后必须恢复真实校验", AgentGoalService.repeatedActionRejection(
                smelt, "smelt", "not_a_furnace", target, true, true, false, false));
        assertNull("不同坐标不能套用旧失败", AgentGoalService.repeatedActionRejection(
                smelt, "smelt", "not_a_furnace", new BlockPos(2, 64, -2),
                true, false, false, false));
        assertNull("其它失败原因不参与拦截", AgentGoalService.repeatedActionRejection(
                smelt, "smelt", "furnace_not_empty", target, true, false, false, false));
        assertNull("其它动作不能套用熔炼失败", AgentGoalService.repeatedActionRejection(
                AgentDecisionLoop.GoalRun.Decision.place(
                        "minecraft:furnace", 1, 64, -2),
                "smelt", "not_a_furnace", target, true, false, false, false));
    }

    @Test
    public void repeatedLogGatherIsRejectedOnlyWithoutReachableLogAndWithReadySticks() {
        AgentDecisionLoop.GoalRun.Decision gather =
                AgentDecisionLoop.GoalRun.Decision.gather(AgentResourceAction.Kind.LOG);

        assertEquals("recommend:minecraft:stick", AgentGoalService.repeatedActionRejection(
                gather, "gather", "no_visible_log_in_reach", null, false, false, false, true));
        assertNull("出现真实可达原木后必须恢复校验", AgentGoalService.repeatedActionRejection(
                gather, "gather", "no_visible_log_in_reach", null, false, false, true, true));
        assertNull("没有可执行木棍前置时不能拦截", AgentGoalService.repeatedActionRejection(
                gather, "gather", "no_visible_log_in_reach", null, false, false, false, false));
        assertNull("坐标采集失败不能冒充按类型采集",
                AgentGoalService.repeatedActionRejection(gather, "gather",
                        "no_visible_log_in_reach", new BlockPos(5, 64, 5),
                        false, false, false, true));
        assertNull("external_navigation 等其它失败不被卷入",
                AgentGoalService.repeatedActionRejection(gather, "gather",
                        "external_navigation", null, false, false, false, true));
        assertNull("别的资源类型不被卷入", AgentGoalService.repeatedActionRejection(
                AgentDecisionLoop.GoalRun.Decision.gather(AgentResourceAction.Kind.STONE),
                "gather", "no_visible_log_in_reach", null, false, false, false, true));
        assertNull("别的动作不被卷入", AgentGoalService.repeatedActionRejection(
                AgentDecisionLoop.GoalRun.Decision.craft("minecraft:stick"),
                "gather", "no_visible_log_in_reach", null, false, false, false, true));
    }

    @Test
    public void locallyRejectedRepeatUsesTheExistingFailureBudget() {
        AgentDecisionLoop.GoalRun run = run();
        long token = run.beginPlan(100L);
        run.onLocallyRejected(token, "recommend:minecraft:stick", 100L);
        assertTrue(run.statusReason().startsWith("retry:duplicate_action:recommend:minecraft:stick"));
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
    }

    @Test
    public void placeCandidatesPreferSupportedCellsAndStayBounded() {
        Vec3 eye = new Vec3(0.5D, 64.5D, 0.5D);
        List<AgentCraftAction.PlaceCandidate> valid = List.of(
                new AgentCraftAction.PlaceCandidate(new BlockPos(1, 64, 0), false),
                new AgentCraftAction.PlaceCandidate(new BlockPos(3, 64, 0), true),
                new AgentCraftAction.PlaceCandidate(new BlockPos(2, 64, 0), true),
                new AgentCraftAction.PlaceCandidate(new BlockPos(0, 64, 1), true),
                new AgentCraftAction.PlaceCandidate(new BlockPos(1, 64, 1), true));

        List<BlockPos> chosen = AgentCraftAction.choosePlaceCandidates(eye, valid, 3);

        assertEquals("候选最多三个且必须优先有支撑的坐标", 3, chosen.size());
        assertEquals(new BlockPos(0, 64, 1), chosen.get(0));
        assertEquals(new BlockPos(1, 64, 1), chosen.get(1));
        assertEquals(new BlockPos(2, 64, 0), chosen.get(2));
        assertFalse("更近但没有支撑的坐标不能抢在有效支撑位之前",
                chosen.contains(new BlockPos(1, 64, 0)));
        assertTrue("没有通过校验的坐标时诚实返回空候选",
                AgentCraftAction.choosePlaceCandidates(eye, List.of(), 3).isEmpty());
    }

    @Test
    public void craftAndPlaceFeedTheNextObservationWithoutWaiting() {
        AgentDecisionLoop.GoalRun run = run();
        long craftToken = run.beginPlan(100L);
        run.onDecision(craftToken, AgentDecisionLoop.GoalRun.Decision.craft("minecraft:oak_planks"),
                100L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals("crafted", run.statusReason());
        assertTrue(run.canRequestPlan(101L, false));

        long placeToken = run.beginPlan(101L);
        run.onDecision(placeToken, AgentDecisionLoop.GoalRun.Decision.place(
                        "minecraft:crafting_table", 1, 64, 1), 101L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals("placed", run.statusReason());
        assertTrue(run.canRequestPlan(102L, false));
    }
}
