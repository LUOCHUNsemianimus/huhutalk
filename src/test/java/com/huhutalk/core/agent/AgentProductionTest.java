package com.huhutalk.core.agent;

import org.junit.Test;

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
