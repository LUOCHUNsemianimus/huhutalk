package com.huhutalk.core.agent;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 后台续跑状态机的边界：真实/脚本动作执行器终态、每目标单一在途决策、有限失败与一次
 * 重规划、取消/期限/等待到期阻止后续写入、请求代次丢弃晚到结果、重复终态不移动女仆、
 * 两个女仆互不影响，以及自然语言“完成”不被接受。
 */
public class AgentDecisionLoopTest {

    private static final UUID MAID_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID MAID_B = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private static final AgentDecisionLoop.GoalRun.ActionExecutor ACCEPT =
            (goalId, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "");

    private static AgentDecisionLoop.GoalRun run(UUID maidId, String goalId, long created) {
        return new AgentDecisionLoop.GoalRun(maidId, goalId, created);
    }

    private static AgentActionOutcome outcome(String goalId, String actionId,
                                              String status, String reason) {
        return new AgentActionOutcome(goalId, actionId, status, reason,
                0, 64, 0, "minecraft:overworld", 100L, 140L, 40L);
    }

    @Test
    public void realTerminalWakesExactlyOneFollowUpAndDuplicateTerminalIsIgnored() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 100L);
        assertTrue(run.canRequestPlan(100L, false));

        long first = run.beginPlan(100L);
        assertEquals(1, run.planningRequests());
        run.onDecision(first,
                AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1), 100L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals("navigation_accepted", run.statusReason());

        AgentActionOutcome arrived = outcome("goal-a", "action-1", "arrived", "arrived");
        run.onNavigationOutcome(arrived, 200L);
        assertEquals("arrived", run.status().lastNavigationStatus());
        assertEquals("arrived", run.status().lastNavigationReason());
        assertTrue("真实导航终态必须唤醒一次后续规划", run.canRequestPlan(200L, false));
        long second = run.beginPlan(200L);
        assertEquals(2, run.planningRequests());

        // 晚到/重复的同一终态不能在同一决策在途时再挤入一次请求。
        run.onNavigationOutcome(arrived, 201L);
        assertEquals("重复终态不能解锁第二次后续规划",
                AgentDecisionLoop.GoalRun.Phase.PLANNING, run.phase());
        run.onDecision(second, AgentDecisionLoop.GoalRun.Decision.wait("no new target"),
                201L, ACCEPT, false);
        run.onNavigationOutcome(arrived, 202L);
        assertFalse(run.canRequestPlan(202L, false));
        assertEquals(2, run.planningRequests());
    }

    @Test
    public void oneInFlightDecisionPerMaidAndTwoMaidsAdvanceIndependently() {
        AgentDecisionLoop.GoalRun a = run(MAID_A, "goal-a", 0L);
        AgentDecisionLoop.GoalRun b = run(MAID_B, "goal-b", 0L);

        long tokenA = a.beginPlan(0L);
        long tokenB = b.beginPlan(0L);
        assertTrue(tokenA >= 0L && tokenB >= 0L);
        assertFalse("同一女仆不允许第二个在途决策", a.canRequestPlan(0L, false));
        assertEquals(-1L, a.beginPlan(0L));

        // 女仆 A 的在途请求不影响女仆 B 的终态处理。
        a.onModelFailure(tokenA, "network", 0L);
        b.onDecision(tokenB, AgentDecisionLoop.GoalRun.Decision.navigate(2, 64, 2),
                0L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, b.phase());

        long tokenA2 = a.beginPlan(AgentDecisionLoop.RETRY_DELAY_TICKS);
        assertTrue(tokenA2 >= 0L);
        assertEquals(1, b.planningRequests());
    }

    @Test
    public void sameSignatureFailuresAllowOneReplanThenBlock() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long now = 0L;
        for (int i = 0; i < AgentDecisionLoop.SAME_FAILURE_LIMIT; i++) {
            assertTrue("第 " + (i + 1) + " 次同签名失败前应允许请求", run.canRequestPlan(now, false));
            long token = run.beginPlan(now);
            run.onModelFailure(token, "network", now);
            now += AgentDecisionLoop.RETRY_DELAY_TICKS;
        }
        assertEquals("第三次同签名失败后允许一次重规划",
                AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertTrue(run.statusReason().startsWith("replan:"));

        assertTrue(run.canRequestPlan(now, false));
        long last = run.beginPlan(now);
        run.onModelFailure(last, "network", now);
        assertEquals("重规划后仍同签名失败必须进入 blocked",
                AgentDecisionLoop.GoalRun.Phase.BLOCKED, run.phase());
        assertTrue(run.statusReason().startsWith("repeated_failure:"));
        assertFalse(run.canRequestPlan(now + 10_000L, false));
        assertEquals(4, run.planningRequests());
    }

    @Test
    public void differentFailureSignatureDoesNotInheritRepeatedFailureBlock() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onModelFailure(token, "network", 0L);
        long second = run.beginPlan(AgentDecisionLoop.RETRY_DELAY_TICKS);
        run.onModelFailure(second, "invalid_response", AgentDecisionLoop.RETRY_DELAY_TICKS);

        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertTrue(run.statusReason().startsWith("retry:model:invalid_response"));
        assertFalse("不同签名不能直接进入重规划/阻塞", run.statusReason().startsWith("replan:"));
    }

    @Test
    public void modelTimeoutIsDistinctAndLateResponseCannotExecute() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onTick(AgentDecisionLoop.REQUEST_TIMEOUT_TICKS + 1L);

        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertTrue("模型超时必须与工具失败/取消可区分",
                run.statusReason().startsWith("retry:model_timeout"));
        assertTrue(run.isStale(token));

        AtomicBoolean executed = new AtomicBoolean(false);
        run.onDecision(token,
                AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1), 700L,
                (goalId, decision) -> {
                    executed.set(true);
                    return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
                }, false);
        assertFalse("超时后的晚到模型结果不能移动女仆", executed.get());
    }

    @Test
    public void cancellationAndGoalExpiryPreventFurtherWorldWrites() {
        AgentDecisionLoop.GoalRun cancelled = run(MAID_A, "goal-a", 0L);
        long cancelledToken = cancelled.beginPlan(0L);
        cancelled.cancel("goal_cancelled");

        AtomicBoolean cancelledExecuted = new AtomicBoolean(false);
        cancelled.onDecision(cancelledToken,
                AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1), 1L,
                (goalId, decision) -> {
                    cancelledExecuted.set(true);
                    return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
                }, false);
        assertFalse(cancelledExecuted.get());
        assertFalse(cancelled.canRequestPlan(10_000L, false));

        AgentDecisionLoop.GoalRun expired = run(MAID_B, "goal-b", 0L);
        long expiredToken = expired.beginPlan(0L);
        expired.onTick(AgentGoalService.GOAL_TTL_TICKS + 1L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.CANCELLED, expired.phase());
        AtomicBoolean expiredExecuted = new AtomicBoolean(false);
        expired.onDecision(expiredToken,
                AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1),
                AgentGoalService.GOAL_TTL_TICKS + 2L,
                (goalId, decision) -> {
                    expiredExecuted.set(true);
                    return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
                }, false);
        assertFalse(expiredExecuted.get());
    }

    @Test
    public void waitExpiryBlocksWithoutIssuingRepeatedRequests() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.wait("nothing_to_do"),
                0L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertFalse(run.canRequestPlan(AgentDecisionLoop.WAIT_TICKS, false));

        run.onTick(AgentDecisionLoop.WAIT_TICKS + 1L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.BLOCKED, run.phase());
        assertEquals("wait_expired", run.statusReason());
        assertFalse("有界等待到期不能反复发起请求",
                run.canRequestPlan(AgentDecisionLoop.WAIT_TICKS + 2L, false));
        assertEquals(1, run.planningRequests());
    }

    @Test
    public void scriptedExecutorRetriesRejectedNavigationThenAcceptsFeasibleTarget() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        List<AgentDecisionLoop.GoalRun.ExecResult> results = new ArrayList<>();
        results.add(new AgentDecisionLoop.GoalRun.ExecResult(false, "target_too_far"));
        results.add(new AgentDecisionLoop.GoalRun.ExecResult(true, ""));
        AgentDecisionLoop.GoalRun.ActionExecutor scripted =
                (goalId, decision) -> results.remove(0);

        long first = run.beginPlan(0L);
        run.onDecision(first,
                AgentDecisionLoop.GoalRun.Decision.navigate(40, 64, 40), 0L, scripted, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertTrue(run.statusReason().startsWith("retry:navigate:target_too_far"));

        long second = run.beginPlan(AgentDecisionLoop.RETRY_DELAY_TICKS);
        run.onDecision(second,
                AgentDecisionLoop.GoalRun.Decision.navigate(2, 64, 2),
                AgentDecisionLoop.RETRY_DELAY_TICKS, scripted, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals("navigation_accepted", run.statusReason());
        assertEquals(2, run.planningRequests());
        assertTrue(results.isEmpty());
    }

    @Test
    public void navigationOutcomeForAnotherGoalDoesNotMoveThisMaid() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.wait("idle"),
                0L, ACCEPT, false);

        run.onNavigationOutcome(outcome("goal-other", "action-x", "arrived", "arrived"), 200L);
        assertFalse("其他目标的终态不能唤醒本目标", run.canRequestPlan(200L, false));
    }

    @Test
    public void phoneBusyAtResultDefersWithoutWorldWriteAndDoesNotCountAsFailure() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        AtomicBoolean executed = new AtomicBoolean(false);
        run.onDecision(token,
                AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1), 5L,
                (goalId, decision) -> {
                    executed.set(true);
                    return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
                }, true);

        assertFalse("新手机回合优先，后台结果不能直接移动女仆", executed.get());
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals("deferred_busy", run.statusReason());
        assertEquals(1, run.planningRequests());
        assertTrue(run.canRequestPlan(5L, false));
    }

    @Test
    public void foregroundNavigationAcceptanceDefersFirstBackgroundPlanUntilTerminal() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        assertTrue(run.canRequestPlan(0L, false));

        run.onNavigationAccepted("action-1", 0L);
        assertFalse("前台导航已受理时首轮后台规划必须等终态", run.canRequestPlan(0L, false));
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());

        run.onNavigationOutcome(outcome("goal-a", "action-1", "arrived", "arrived"), 150L);
        assertTrue(run.canRequestPlan(150L, false));
    }

    @Test
    public void supersededTerminalDoesNotPlanWhileNewerNavigationStillRuns() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        run.onNavigationAccepted("action-1", 0L);
        run.onNavigationAccepted("action-2", 10L);

        run.onNavigationOutcome(outcome("goal-a", "action-1", "cancelled", "superseded"),
                50L, true);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertFalse("旧动作被取代时新动作仍在跑，不能叠加决策", run.canRequestPlan(50L, false));

        run.onNavigationOutcome(outcome("goal-a", "action-2", "arrived", "arrived"),
                160L, false);
        assertTrue(run.canRequestPlan(160L, false));
    }

    @Test
    public void goalWithoutForegroundActionPlansOnceAfterPhoneTurnEnds() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        assertFalse("普通手机回合仍在进行时不能派发后台规划",
                run.canRequestPlan(0L, true));
        assertTrue("手机回合结束后必须能运行一次后台规划",
                run.canRequestPlan(1L, false));

        long token = run.beginPlan(1L);
        assertTrue(token >= 0L);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.wait("nothing_yet"),
                1L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals(1, run.planningRequests());
    }

    @Test
    public void budgetExhaustionStopsFurtherPlanningRequests() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long now = 0L;
        for (int i = 0; i < AgentDecisionLoop.MAX_PLANNING_REQUESTS; i++) {
            assertTrue("预算内第 " + (i + 1) + " 次请求应允许", run.canRequestPlan(now, false));
            long token = run.beginPlan(now);
            // 交替签名避免触发同签名阻塞，从而专门验证总预算上限。
            run.onModelFailure(token, "sig-" + (i % 2), now);
            now += AgentDecisionLoop.RETRY_DELAY_TICKS;
        }
        assertEquals(AgentDecisionLoop.MAX_PLANNING_REQUESTS, run.planningRequests());
        assertFalse("总预算用尽后不能再派发请求", run.canRequestPlan(now, false));
        assertEquals(-1L, run.beginPlan(now));
    }

    @Test
    public void acceptedPathsThatKeepEndingBlockedUseTheFailureBudget() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        for (int attempt = 0; attempt < 4; attempt++) {
            long now = attempt * 100L;
            assertTrue(run.canRequestPlan(now, false));
            long token = run.beginPlan(now);
            run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(2, 64, 2),
                    now, ACCEPT, false);
            run.onNavigationOutcome(outcome("goal-a", "action-" + attempt,
                    "blocked", "path_ended_before_target"), now + 5);
        }
        assertEquals(AgentDecisionLoop.GoalRun.Phase.BLOCKED, run.phase());
        assertEquals("repeated_failure:navigation_terminal:path_ended_before_target", run.statusReason());
        assertFalse(run.canRequestPlan(500L, false));
    }

    @Test
    public void naturalLanguageCompletionIsNeverAcceptedAsAStateChange() {
        assertNull(AgentBackgroundPlanner.parseDecision("I finished the task for you!"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"completed\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"navigate\",\"x\":1}"));
        assertNull(AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"navigate\",\"x\":1.5,\"y\":64,\"z\":0}"));
        assertNull(AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"navigate\",\"x\":4294967297,\"y\":64,\"z\":0}"));
        assertNull(AgentBackgroundPlanner.parseDecision(""));

        AgentDecisionLoop.GoalRun.Decision navigate =
                AgentBackgroundPlanner.parseDecision(
                        "Here you go: {\"action\":\"navigate\",\"x\":1,\"y\":64,\"z\":-2} done");
        assertNotNull(navigate);
        assertEquals(AgentDecisionLoop.GoalRun.Action.NAVIGATE, navigate.action());
        assertEquals(1, navigate.x().intValue());
        assertEquals(64, navigate.y().intValue());
        assertEquals(-2, navigate.z().intValue());

        AgentDecisionLoop.GoalRun.Decision blocked =
                AgentBackgroundPlanner.parseDecision(
                        "{\"action\":\"blocked\",\"reason\":\"no_path\"}");
        assertNotNull(blocked);
        assertEquals(AgentDecisionLoop.GoalRun.Action.BLOCKED, blocked.action());
    }
}
