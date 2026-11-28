package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;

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

    @Test
    public void blockedLogRepeatsWithRelayStillConsumeThePlanningBudget() {
        var run = run(MAID_A, "goal-a", 0);
        String offered = "{\"action_options\":{\"options\":[{\"action\":\"navigate\",\"x\":1,\"y\":64,\"z\":0,\"scout_purpose\":true,\"wood_step\":\"observe_blocked_log\"}]}}";
        for (int i = 0; i < 3; i++) {
            long now = i * 21L;
            long token = run.beginPlan(now);
            run.captureScoutOptions(token, offered);
            run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 4 + i, 64, 0, null),
                    now, (id, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(false, "known_log_approach_blocked"), false);
            assertTrue(run.statusReason().startsWith("retry:"));
        }
        assertEquals(3, run.status().planningRequests());
        var repeated = run(MAID_A, "goal-b", 0);
        for (int i = 0; i < repeated.status().maxPlanningRequests(); i++) {
            long now = i * 21L;
            long token = repeated.beginPlan(now);
            repeated.captureScoutOptions(token, offered);
            repeated.onDecision(token, AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 4, 64, 0, null),
                    now, (id, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(false, "known_log_approach_blocked"), false);
        }
        assertEquals("budget_exhausted", repeated.statusReason());
    }

    @Test
    public void blockedLogExactStandRequiresCurrentGoalRequestAndOfferedCoordinate() {
        String offered = "{\"action_options\":{\"options\":["
                + "{\"action\":\"navigate\",\"x\":1,\"y\":64,\"z\":2,\"scout_purpose\":true,\"wood_step\":\"observe_blocked_log\"},"
                + "{\"action\":\"navigate\",\"x\":3,\"y\":64,\"z\":2,\"scout_purpose\":true}]}}";
        var run = run(MAID_A, "goal-a", 0);
        long old = run.beginPlan(0);
        run.captureScoutOptions(old, offered);
        var relay = AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2);
        assertTrue(run.isBlockedLogRelay(old, "goal-a", relay));
        assertFalse(run.isBlockedLogRelay(old, "other-goal", relay));
        assertFalse(run.isBlockedLogRelay(old, "goal-a", AgentDecisionLoop.GoalRun.Decision.navigate(3, 64, 2)));
        assertFalse(run.isBlockedLogRelay(old, "goal-a", AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 3)));
        assertFalse(run.isBlockedLogRelay(old, "goal-a", AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 1, 64, 2, null)));
        run.onModelFailure(old, "failed", 0);
        long current = run.beginPlan(20);
        run.captureScoutOptions(old, offered);
        assertFalse(run.isBlockedLogRelay(old, "goal-a", relay));
        assertFalse(run.isBlockedLogRelay(current, "goal-a", relay));
        run.captureScoutOptions(current, SCOUT_OBSERVATION);
        assertFalse(run.isBlockedLogRelay(current, "goal-a", relay));
    }

    private static final String SCOUT_OBSERVATION = "{\"action_options\":{\"options\":["
            + "{\"action\":\"navigate\",\"x\":1,\"y\":64,\"z\":2,\"scout_purpose\":true}]}}";

    @Test
    public void scoutHandleRequiresCurrentMarkedCoordinateAndAcceptedActionId() {
        var run = run(MAID_A, "scout", 0L);
        long first = run.beginPlan(0L);
        run.captureScoutOptions(first, SCOUT_OBSERVATION);
        run.onModelFailure(first, "failed", 0L);
        long next = run.beginPlan(20L);
        run.captureScoutOptions(first, SCOUT_OBSERVATION);
        run.onDecision(next, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 20L,
                (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "", "stale"), false);
        assertFalse(run.matchesScoutAction("stale"));

        var mismatch = run(MAID_A, "mismatch", 0L);
        long token = mismatch.beginPlan(0L);
        mismatch.captureScoutOptions(token, SCOUT_OBSERVATION);
        mismatch.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 3), 0L,
                (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "", "wrong"), false);
        assertFalse(mismatch.matchesScoutAction("wrong"));

        var rejected = run(MAID_A, "rejected", 0L);
        token = rejected.beginPlan(0L);
        rejected.captureScoutOptions(token, SCOUT_OBSERVATION);
        rejected.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 0L,
                (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(false, "rejected", "bad"), false);
        assertFalse(rejected.matchesScoutAction("bad"));

        var accepted = run(MAID_A, "accepted", 0L);
        token = accepted.beginPlan(0L);
        accepted.captureScoutOptions(token, SCOUT_OBSERVATION);
        accepted.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 0L,
                (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "", "exact"), false);
        assertTrue(accepted.matchesScoutAction("exact"));
        assertFalse(accepted.matchesScoutAction("other"));
        assertFalse(accepted.matchesScoutAction(""));
    }

    @Test
    public void missingOrCompactedOptionsCannotQualify() {
        for (String observation : List.of("{}", "{\"action_options\":{}}", "{\"action_options\":{\"options\":[{\"action\":\"navigate\",\"x\":1,\"y\":64,\"z\":2}]}}")) {
            var run = run(MAID_A, "missing", 0L);
            long token = run.beginPlan(0L);
            run.captureScoutOptions(token, observation);
            run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 0L,
                    (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "", "id"), false);
            assertFalse(run.matchesScoutAction("id"));
        }
    }

    @Test
    public void recoveryRequiresCurrentOfferedCoordinateAndWaitsForRealHandle() {
        String observation = "{\"action_options\":{\"options\":[{\"action\":\"recover_navigation\",\"x\":1,\"y\":64,\"z\":2}]}}";
        var parsed = AgentBackgroundPlanner.parseDecision("{\"action\":\"recover_navigation\",\"x\":1,\"y\":64,\"z\":2}");
        assertNotNull(parsed);
        var rejected = run(MAID_A, "recovery-reject", 0);
        long token = rejected.beginPlan(0);
        rejected.captureScoutOptions(token, observation);
        AtomicBoolean called = new AtomicBoolean();
        rejected.onDecision(token, AgentDecisionLoop.GoalRun.Decision.recoverNavigation(1, 64, 3), 0,
                (id, decision) -> { called.set(true); return new AgentDecisionLoop.GoalRun.ExecResult(true, "", "id"); }, false);
        assertFalse(called.get());
        var accepted = run(MAID_A, "recovery-accept", 0);
        token = accepted.beginPlan(0);
        accepted.captureScoutOptions(token, observation);
        accepted.onDecision(token, parsed, 0,
                (id, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "recovery_navigation_accepted", "real-handle"), false);
        assertEquals("recovery_navigation_accepted", accepted.statusReason());
        assertFalse(accepted.canRequestPlan(1, false));
        accepted.onNavigationOutcome(outcome("recovery-accept", "real-handle", "arrived", "arrived"), 1);
        assertTrue(accepted.canRequestPlan(1, false));
        var stale = run(MAID_A, "recovery-stale", 0);
        long old = stale.beginPlan(0);
        stale.captureScoutOptions(old, observation);
        stale.onModelFailure(old, "failed", 0);
        long current = stale.beginPlan(20);
        stale.captureScoutOptions(old, observation);
        stale.onDecision(current, parsed, 20,
                (id, decision) -> { called.set(true); return new AgentDecisionLoop.GoalRun.ExecResult(true, "", "id"); }, false);
        assertFalse(called.get());
    }

    private static AgentDecisionLoop.GoalRun scaffoldRun() {
        String request = "搭高三格 minecraft:cobblestone 0 64 0 1 67 0";
        AgentGoal goal = AgentGoal.begin("scaffold", UUID.randomUUID(), "stable", MAID_A,
                net.minecraft.world.level.Level.OVERWORLD, request, 0,
                AgentGoalProgress.Contract.unverified("test"), AgentGoalProgress.Baseline.of(java.util.Map.of()));
        return new AgentDecisionLoop.GoalRun(goal);
    }

    @Test
    public void scaffoldRequiresDedicatedCurrentOfferedOption() {
        String offered = "{\"action_options\":{\"options\":[{\"action\":\"scaffold_ascent\"}]}}";
        var decision = AgentBackgroundPlanner.parseDecision("{\"action\":\"scaffold_ascent\"}");
        assertNotNull(decision);
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"scaffold_ascent\",\"x\":0}"));
        AtomicBoolean called = new AtomicBoolean();
        AgentDecisionLoop.GoalRun.ActionExecutor executor = (id, d) -> {
            called.set(true); return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted");
        };
        var ordinary = run(MAID_A, "ordinary", 0);
        long token = ordinary.beginPlan(0);
        ordinary.captureScoutOptions(token, offered);
        ordinary.onDecision(token, decision, 0, executor, false);
        assertFalse(called.get());
        var missing = scaffoldRun();
        token = missing.beginPlan(0);
        missing.captureScoutOptions(token, "{\"action_options\":{\"options\":[]}}");
        missing.onDecision(token, decision, 0, executor, false);
        assertFalse(called.get());
        var stale = scaffoldRun();
        long old = stale.beginPlan(0);
        stale.captureScoutOptions(old, offered);
        stale.onModelFailure(old, "failed", 0);
        token = stale.beginPlan(20);
        stale.onDecision(old, decision, 20, executor, false);
        stale.onDecision(token, decision, 20, executor, false);
        assertFalse(called.get());
        var wrong = scaffoldRun();
        token = wrong.beginPlan(0);
        wrong.captureScoutOptions(token, offered);
        wrong.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 0), 0, executor, false);
        assertFalse(called.get());
        var accepted = scaffoldRun();
        token = accepted.beginPlan(0);
        accepted.captureScoutOptions(token, offered);
        accepted.onDecision(token, decision, 0, executor, false);
        assertTrue(called.get());
        assertEquals("scaffold_accepted", accepted.statusReason());
        assertFalse(accepted.canRequestPlan(1, false));
    }

    private static final UUID MAID_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Test
    public void scoutQualificationRequiresTwoObservedActualArrivals() {
        var run = run(MAID_A, "scout", 0L);
        var first = new net.minecraft.core.BlockPos(1, 64, 2);
        long token = run.beginPlan(0L);
        run.captureScoutOptions(token, SCOUT_OBSERVATION);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 0L,
                (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "", "one"), false);
        run.scoutArrived("wrong", "overworld", first);
        run.confirmScoutObservation("overworld", first);
        assertFalse(run.prospectQualified("overworld"));
        run.scoutArrived("one", "overworld", first);
        run.confirmScoutObservation("other", first);
        run.confirmScoutObservation("overworld", first.offset(2, 0, 0));
        assertFalse(run.prospectQualified("overworld"));
        run.confirmScoutObservation("overworld", first);
        run.scoutArrived("one", "overworld", first.offset(10, 0, 0));
        run.confirmScoutObservation("overworld", first.offset(10, 0, 0));
        assertFalse(run.prospectQualified("overworld"));
        run.onNavigationOutcome(outcome("scout", "one", "arrived", "arrived"), 1L);
        token = run.beginPlan(1L);
        run.captureScoutOptions(token, SCOUT_OBSERVATION);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 1L,
                (id, d) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "", "two"), false);
        run.scoutArrived("two", "overworld", first.offset(6, 0, 0));
        assertFalse(run.prospectQualified("overworld"));
        run.confirmScoutObservation("overworld", first.offset(6, 0, 0));
        assertTrue(run.prospectQualified("overworld"));
        assertFalse(run.prospectQualified("other"));
        assertFalse(run(MAID_A, "new-goal", 0L).prospectQualified("overworld"));
    }
    private static final UUID MAID_B = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    @Test
    public void furnaceHandoffKeepsWaitingForActualOutput() {
        var run = run(MAID_A, "goal-a", 0);
        long request = run.beginPlan(0);
        run.onDecision(request, AgentDecisionLoop.GoalRun.Decision.reachInteract(
                        "smelt", 8, 64, 0, null, "minecraft:raw_iron", "minecraft:coal"),
                0, (id, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(true, ""), false);
        run.onFurnaceHandoff(100);
        run.onTick(AgentReachInteract.TIMEOUT_TICKS + 41);
        assertEquals("smelting_started", run.statusReason());
        assertFalse(run.canRequestPlan(AgentReachInteract.TIMEOUT_TICKS + 41, false));
        run.onResourceOutcome(new AgentGoalService.ResourceOutcome("goal-a", "furnace-job", "smelted", ""),
                AgentReachInteract.TIMEOUT_TICKS + 42);
        assertTrue(run.canRequestPlan(AgentReachInteract.TIMEOUT_TICKS + 42, false));
    }

    private static final AgentDecisionLoop.GoalRun.ActionExecutor ACCEPT =
            (goalId, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(true, "");

    @Test
    public void acceptedKnownTargetRejectsOldDecisionUntilTerminalOrCancellation() {
        var run = run(MAID_A, "goal-a", 0);
        long request = run.beginPlan(0);
        var decision = AgentDecisionLoop.GoalRun.Decision.reachInteract(
                "gather_log", 40, 64, 0, null, null, null);
        AtomicBoolean repeated = new AtomicBoolean(false);
        run.onDecision(request, decision, 0, ACCEPT, false);
        run.onDecision(request, decision, 1, (id, value) -> {
            repeated.set(true);
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
        }, false);
        assertFalse(repeated.get());
        assertFalse(run.canRequestPlan(1, true));
        run.onResourceOutcome(new AgentGoalService.ResourceOutcome("goal-a", "selected-action",
                "completed", "gathered", new BlockPos(40, 64, 0)), 2);
        assertTrue(run.canRequestPlan(2, false));
        long next = run.beginPlan(2);
        run.onDecision(request, decision, 3, (id, value) -> {
            repeated.set(true);
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
        }, false);
        assertFalse(repeated.get());
        run.cancel("goal_replaced");
        run.onDecision(next, decision, 4, (id, value) -> {
            repeated.set(true);
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
        }, false);
        assertFalse(repeated.get());
        assertFalse(run.canRequestPlan(4, false));
    }

    @Test
    public void oldGatherUsesOnlyOneBoundOptionFromTheCurrentRequest() {
        var stone = AgentDecisionLoop.GoalRun.Decision.gather(AgentResourceAction.Kind.STONE);
        var log = AgentDecisionLoop.GoalRun.Decision.gather(AgentResourceAction.Kind.LOG);
        var run = run(MAID_A, "first-iron-gather", 0);
        long token = run.beginPlan(0);
        run.captureScoutOptions(token, """
                {"action_options":{"options":[
                  {"action":"reach_interact","interaction":"gather_stone","x":-35,"y":71,"z":-53},
                  {"action":"navigate","x":-16,"y":64,"z":-12,"scout_purpose":true,"wood_step":"search_for_logs"}
                ]}}
                """);
        var coordinate = AgentDecisionLoop.GoalRun.Decision.gather(2, 64, 3);
        assertEquals(coordinate, run.resolveOfferedGather(coordinate));
        var exact = run.resolveOfferedGather(stone);
        assertEquals("gather_stone", exact.interaction());
        assertEquals(Integer.valueOf(-35), exact.x());
        assertEquals(Integer.valueOf(71), exact.y());
        assertEquals(Integer.valueOf(-53), exact.z());
        assertEquals(log, run.resolveOfferedGather(log));

        run.onModelFailure(token, "failed", 0);
        long next = run.beginPlan(20);
        assertTrue(next > token);
        run.captureScoutOptions(token, """
                {"action_options":{"options":[{"action":"gather","resource":"log"}]}}
                """);
        assertEquals(log, run.resolveOfferedGather(log));
        assertEquals(stone, run.resolveOfferedGather(stone));
        run.captureScoutOptions(next, """
                {"action_options":{"options":[
                  {"action":"reach_interact","interaction":"gather_stone","x":0,"y":64,"z":1},
                  {"action":"reach_interact","interaction":"gather_stone","x":0,"y":64,"z":2},
                  {"action":"navigate","x":1,"y":65,"z":0,"wood_step":"return_to_surface"}
                ]}}
                """);
        assertEquals(stone, run.resolveOfferedGather(stone));
        assertEquals(log, run.resolveOfferedGather(log));
    }

    @Test
    public void emptyRecommendationMenuStillAllowsAnExplicitKnownTargetIntent() {
        var run = new AgentDecisionLoop.GoalRun(MAID_A, "first-iron", 0,
                AgentFirstIngotBudget.Progress.fresh(), true);
        long token = run.beginPlan(0);
        run.captureScoutOptions(token, "{\"action_options\":{\"status\":\"empty\",\"options\":[]}}");
        var decision = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"reach_interact\",\"interaction\":\"gather_stone\",\"x\":2,\"y\":64,\"z\":0}");
        run.onDecision(token, decision, 0, (id, request) -> {
            assertEquals("gather_stone", request.interaction());
            assertEquals(Integer.valueOf(2), request.x());
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted");
        }, false);
        run.onResourceOutcome(new AgentGoalService.ResourceOutcome("first-iron", "intent-1",
                "blocked", "segment_limit", new BlockPos(2, 64, 0)), 20);
        assertTrue(run.canRequestPlan(20 + AgentDecisionLoop.RETRY_DELAY_TICKS, false));
    }

    @Test
    public void explicitKnownLogParsesAndDispatchesOutsideRecommendations() {
        var run = new AgentDecisionLoop.GoalRun(MAID_A, "ordinary", 0);
        long token = run.beginPlan(0);
        run.captureScoutOptions(token, "{\"action_options\":{\"status\":\"empty\",\"options\":[]}}");
        var decision = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"reach_interact\",\"interaction\":\"gather_log\",\"x\":8,\"y\":64,\"z\":2}");
        assertNotNull(decision);
        var called = new java.util.concurrent.atomic.AtomicBoolean();
        run.onDecision(token, decision, 0, (id, request) -> {
            called.set(true);
            assertEquals("gather_log", request.interaction());
            assertEquals(Integer.valueOf(8), request.x());
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted");
        }, false);
        assertTrue(called.get());
    }

    @Test
    public void knownIronAndCraftDecisionsParseAndDispatch() {
        for (String interaction : java.util.List.of("mine", "craft")) {
            String recipe = interaction.equals("craft") ? ",\"recipe\":\"minecraft:stone_pickaxe\"" : "";
            var decision = AgentBackgroundPlanner.parseDecision("{\"action\":\"reach_interact\",\"interaction\":\""
                    + interaction + "\",\"x\":4,\"y\":64,\"z\":2" + recipe + "}");
            assertNotNull(decision);
            var run = new AgentDecisionLoop.GoalRun(MAID_A, "ordinary", 0);
            long token = run.beginPlan(0);
            var called = new java.util.concurrent.atomic.AtomicBoolean();
            run.onDecision(token, decision, 0, (id, request) -> {
                called.set(true);
                assertEquals(interaction, request.interaction());
                if (interaction.equals("craft")) assertEquals("minecraft:stone_pickaxe", request.recipe());
                return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted");
            }, false);
            assertTrue(called.get());
        }
    }

    @Test
    public void surfaceSuggestionUsesNestedTargetWithoutAnotherPreflight() {
        var observation = com.google.gson.JsonParser.parseString("""
                {"prospect_candidates":{"status":"available","candidates":[{"target":{"x":-3,"y":64,"z":7}}]},
                 "action_options":{"options":[]}}
                """).getAsJsonObject();
        var suggestion = AgentGoalService.surfaceSearchSuggestion(observation, () -> {
            throw new AssertionError("Available prospect should not trigger another scan");
        });
        var action = suggestion.getAsJsonObject("action");
        assertEquals("prospect", action.get("action").getAsString());
        assertEquals(-3, action.get("x").getAsInt());
        assertEquals(64, action.get("y").getAsInt());
        assertEquals(7, action.get("z").getAsInt());
    }

    @Test
    public void emptySurfaceOptionsUseOnlyFreshValidatedSuggestion() {
        var observation = com.google.gson.JsonParser.parseString("""
                {"prospect_candidates":{"status":"unavailable","reason":"return_stand_recently_failed"},
                 "action_options":{"options":[]}}
                """).getAsJsonObject();
        var suggestion = AgentGoalService.surfaceSearchSuggestion(observation, () ->
                new AgentGoalService.SurfaceSearchRedirect(true,
                        AgentDecisionLoop.GoalRun.Decision.navigate(4, 65, -8)));
        var action = suggestion.getAsJsonObject("action");
        assertEquals("navigate", action.get("action").getAsString());
        assertEquals(4, action.get("x").getAsInt());
        assertEquals(65, action.get("y").getAsInt());
        assertEquals(-8, action.get("z").getAsInt());
        var unavailable = AgentGoalService.surfaceSearchSuggestion(observation, () ->
                new AgentGoalService.SurfaceSearchRedirect(true, null));
        assertEquals("unavailable", unavailable.get("status").getAsString());
        assertFalse(unavailable.has("action"));
        var exposed = AgentGoalService.surfaceSearchSuggestion(observation, () ->
                new AgentGoalService.SurfaceSearchRedirect(false, null));
        assertEquals("unavailable", exposed.get("status").getAsString());
        assertFalse(exposed.has("action"));
    }

    @Test
    public void heldReturnRequiresCurrentAuthorizedWait() {
        var old = run(MAID_A, "goal-a", 0);
        long oldId = old.beginPlan(0);
        old.captureReturnAuthorization(oldId, false);
        assertTrue(old.rejectReturnDecision(oldId, AgentDecisionLoop.GoalRun.Decision.wait("hold"), 1));

        var held = run(MAID_A, "goal-a", 0);
        long id = held.beginPlan(0);
        held.captureReturnAuthorization(id, true);
        assertTrue(held.rejectReturnDecision(id - 1, AgentDecisionLoop.GoalRun.Decision.wait("hold"), 1));
        assertFalse(held.rejectReturnDecision(id, AgentDecisionLoop.GoalRun.Decision.wait("hold"), 1));
        held.onDecision(id, AgentDecisionLoop.GoalRun.Decision.wait("hold"), 1,
                (goal, action) -> { throw new AssertionError("WAIT executed an action"); }, false);
        assertTrue(held.statusReason().startsWith("waiting:"));

        var navigate = run(MAID_A, "goal-a", 0);
        long navigateId = navigate.beginPlan(0);
        navigate.captureReturnAuthorization(navigateId, true);
        assertFalse(navigate.rejectReturnDecision(navigateId, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 2), 1));

        for (var decision : java.util.List.of(AgentDecisionLoop.GoalRun.Decision.blocked("stop"),
                AgentDecisionLoop.GoalRun.Decision.wait("unspecified"))) {
            var rejected = run(MAID_A, "goal-a", 0);
            long token = rejected.beginPlan(0);
            rejected.captureReturnAuthorization(token, true);
            assertTrue(rejected.rejectReturnDecision(token, decision, 1));
            assertTrue(rejected.isStale(token));
        }
    }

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
    public void externalNavigationContentionWaitsThenResumesWithoutFailureBudget() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        run.onNavigationContended(0L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals("navigation_contended", run.statusReason());
        assertEquals("占用期间不能发模型请求", 0, run.planningRequests());
        assertFalse(run.canRequestPlan(10L, false));

        // 短占用期间不重复请求；期限未到仍保持可延续的等待状态。
        run.onTick(AgentDecisionLoop.NAVIGATION_CONTENTION_LIMIT_TICKS - 1L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals(0, run.planningRequests());

        run.onNavigationIdle(30L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals("navigation_idle", run.statusReason());
        assertTrue("解除后必须重新核验并继续", run.canRequestPlan(30L, false));

        long first = run.beginPlan(30L);
        run.onDecision(first, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1), 30L,
                (goalId, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(
                        false, "external_navigation"), false);
        assertTrue("等待期不计失败，恢复后第一次失败仍是普通重试",
                run.statusReason().startsWith("retry:navigate:external_navigation"));

        long second = run.beginPlan(30L + AgentDecisionLoop.RETRY_DELAY_TICKS);
        AtomicBoolean executed = new AtomicBoolean(false);
        run.onDecision(second, AgentDecisionLoop.GoalRun.Decision.navigate(2, 64, 2),
                30L + AgentDecisionLoop.RETRY_DELAY_TICKS, (goalId, decision) -> {
                    executed.set(true);
                    return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
                }, false);
        assertTrue(executed.get());
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals(2, run.planningRequests());
    }

    @Test
    public void sustainedExternalNavigationIsBoundedWithDistinctReasonAndNeverResumes() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        run.onNavigationContended(0L);

        run.onTick(AgentDecisionLoop.NAVIGATION_CONTENTION_LIMIT_TICKS + 1L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.BLOCKED, run.phase());
        assertEquals("navigation_contended_timeout", run.statusReason());
        assertEquals("持续占用不能变成模型请求预算消耗", 0, run.planningRequests());

        run.onNavigationIdle(AgentDecisionLoop.NAVIGATION_CONTENTION_LIMIT_TICKS + 2L);
        assertEquals("超时后空闲也不能自动复活", AgentDecisionLoop.GoalRun.Phase.BLOCKED,
                run.phase());
        assertFalse(run.canRequestPlan(AgentDecisionLoop.NAVIGATION_CONTENTION_LIMIT_TICKS + 3L,
                false));
    }

    @Test
    public void decisionArrivingDuringContentionIsDeferredAndOldGenerationNeverReplays() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onDeferredForNavigation(token, 5L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertEquals("navigation_contended", run.statusReason());
        assertEquals(1, run.planningRequests());
        assertFalse("临时占用解除前不能立即再请求", run.canRequestPlan(6L, false));

        run.onNavigationIdle(20L);
        assertTrue(run.canRequestPlan(20L, false));
        long next = run.beginPlan(20L);
        assertTrue("旧代次结果已过期", run.isStale(token));

        AtomicBoolean executed = new AtomicBoolean(false);
        AgentDecisionLoop.GoalRun.ActionExecutor executor = (goalId, decision) -> {
            executed.set(true);
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
        };
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1),
                21L, executor, false);
        assertFalse("占用期间暂存的旧决策不能在新代次重放", executed.get());
        run.onDecision(next, AgentDecisionLoop.GoalRun.Decision.navigate(2, 64, 2),
                21L, executor, false);
        assertTrue("只执行一次重新规划后的决策", executed.get());
    }

    @Test
    public void cancellationDuringContentionDropsDeferredDecisionAndStopsRequests() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onDeferredForNavigation(token, 0L);
        run.cancel("goal_replaced");
        run.onNavigationIdle(10L);

        assertEquals(AgentDecisionLoop.GoalRun.Phase.CANCELLED, run.phase());
        assertFalse(run.canRequestPlan(10L, false));
        AtomicBoolean executed = new AtomicBoolean(false);
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(1, 64, 1),
                10L, (goalId, decision) -> {
                    executed.set(true);
                    return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
                }, false);
        assertFalse("目标取消/替换后旧决策绝不执行", executed.get());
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
    public void lateNavigationRetryExtendsOnlyTheExistingWaitAndHandlesTerminalOnce() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        run.onNavigationAccepted("action-1", 0L);
        long originalLimit = run.waitUntilTick();
        String reason = run.statusReason();
        run.onNavigationRetryStarted(200L);
        assertEquals(200L + AgentNavigation.TIMEOUT_TICKS + 40L, run.waitUntilTick());
        assertEquals(reason, run.statusReason());
        assertEquals(0, run.planningRequests());
        run.onTick(originalLimit + 1L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertFalse(run.canRequestPlan(originalLimit + 1L, false));
        AgentActionOutcome terminal = outcome("goal-a", "action-1", "arrived", "arrived");
        run.onNavigationOutcome(terminal, 400L);
        assertTrue(run.canRequestPlan(400L, false));
        long request = run.beginPlan(400L);
        run.onNavigationOutcome(terminal, 401L);
        assertFalse(run.isStale(request));
        assertEquals(1, run.planningRequests());
    }

    @Test
    public void retryDoesNotShortenWaitOrReviveOtherPhasesAndDeadlineStillApplies() {
        AgentDecisionLoop.GoalRun normal = run(MAID_A, "goal-a", 0L);
        normal.onNavigationAccepted("action-1", 0L);
        long originalLimit = normal.waitUntilTick();
        normal.onNavigationRetryStarted(-1L);
        assertEquals(originalLimit, normal.waitUntilTick());
        normal.onTick(originalLimit + 1L);
        normal.onNavigationRetryStarted(originalLimit + 2L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.BLOCKED, normal.phase());
        assertEquals(originalLimit, normal.waitUntilTick());

        AgentDecisionLoop.GoalRun contended = run(MAID_A, "goal-a", 0L);
        contended.onNavigationContended(0L);
        long contentionLimit = contended.waitUntilTick();
        contended.onNavigationRetryStarted(200L);
        assertEquals(contentionLimit, contended.waitUntilTick());
        contended.cancel("cancelled");
        contended.onNavigationRetryStarted(300L);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.CANCELLED, contended.phase());

        AgentDecisionLoop.GoalRun deadline = run(MAID_A, "goal-a", 0L);
        deadline.onNavigationAccepted("action-1", 0L);
        deadline.onNavigationRetryStarted(AgentGoalService.GOAL_TTL_TICKS - 1L);
        deadline.onTick(AgentGoalService.GOAL_TTL_TICKS);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.CANCELLED, deadline.phase());
        assertEquals("goal_expired", deadline.statusReason());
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
    public void rejectedNavigationFailuresAreScopedToTarget() {
        int[][] targets = {{26, 77, 70}, {29, 75, 63}, {30, 77, 61}, {27, 75, 68}};
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        for (int i = 0; i < targets.length; i++) {
            long now = i * 100L;
            assertTrue(run.canRequestPlan(now, false));
            long token = run.beginPlan(now);
            int[] target = targets[i];
            run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.navigate(target[0], target[1], target[2]),
                    now, (id, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(false, "path_unreachable"), false);
            assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
            assertEquals("retry:navigate:path_unreachable", run.statusReason());
        }
        assertTrue(run.canRequestPlan(400L, false));
    }

    @Test
    public void sameRejectedNavigationTargetStillHitsRepeatedFailureLimit() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        for (int i = 0; i < 4; i++) {
            long now = i * 100L;
            assertTrue(run.canRequestPlan(now, false));
            run.onDecision(run.beginPlan(now), AgentDecisionLoop.GoalRun.Decision.navigate(26, 77, 70),
                    now, (id, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(false, "path_unreachable"), false);
        }
        assertEquals(AgentDecisionLoop.GoalRun.Phase.BLOCKED, run.phase());
        assertEquals("repeated_failure:navigate:path_unreachable", run.statusReason());
    }

    @Test
    public void blockedNavigationOutcomesUseTheirOwnTarget() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        for (int i = 0; i < 4; i++) {
            long now = i * 100L;
            assertTrue(run.canRequestPlan(now, false));
            run.onDecision(run.beginPlan(now), AgentDecisionLoop.GoalRun.Decision.navigate(2, 64, 2),
                    now, ACCEPT, false);
            run.onNavigationOutcome(new AgentActionOutcome("goal-a", "action-" + i,
                    "blocked", "path_ended_before_target", i, 64, 0,
                    "minecraft:overworld", 100L, 140L, 40L), now + 5);
            assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
            assertEquals("retry:navigation_terminal:path_ended_before_target", run.statusReason());
        }
        assertTrue(run.canRequestPlan(500L, false));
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
    public void prospectDecisionIsParsedAndOnlyOneBoundedActionIsAccepted() {
        AgentDecisionLoop.GoalRun.Decision prospect = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"prospect\",\"x\":3,\"y\":63,\"z\":4}");
        assertNotNull(prospect);
        assertEquals(AgentDecisionLoop.GoalRun.Action.PROSPECT, prospect.action());
        assertEquals(3, prospect.x().intValue());
        assertEquals(63, prospect.y().intValue());
        assertEquals(4, prospect.z().intValue());
        assertNull("探挖必须带完整坐标",
                AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect\",\"x\":3}"));

        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onDecision(token, prospect, 0L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals("prospected", run.statusReason());
        assertEquals(1, run.planningRequests());

        long rejectedToken = run.beginPlan(1L);
        run.onDecision(rejectedToken, prospect, 1L,
                (goalId, decision) -> new AgentDecisionLoop.GoalRun.ExecResult(
                        false, "prospect_budget_exhausted"), false);
        assertTrue("拒绝回执必须进入有界失败重试，不能假装成功",
                run.statusReason().startsWith("retry:prospect:prospect_budget_exhausted"));
        assertFalse(run.isInFlight());
    }

    @Test
    public void prospectWaitsForLandingAndKeepsDigSuccessWhenNavigationFailsToStart() {
        var decision = AgentDecisionLoop.GoalRun.Decision.prospect(3, 63, 4);
        var run = run(MAID_A, "goal-a", 0L);
        long token = run.beginPlan(0L);
        run.onDecision(token, decision, 0L, (id, action) ->
                new AgentDecisionLoop.GoalRun.ExecResult(true, "prospect_navigation_accepted", "step"), false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertFalse(run.canRequestPlan(1L, false));
        run.onNavigationOutcome(outcome("goal-a", "step", "arrived", "arrived"), 2L);
        assertTrue(run.canRequestPlan(2L, false));

        var failed = run(MAID_A, "goal-b", 0L);
        long failedToken = failed.beginPlan(0L);
        failed.onDecision(failedToken, decision, 0L, (id, action) ->
                new AgentDecisionLoop.GoalRun.ExecResult(true, "prospect_navigation_failed:no_path"), false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, failed.phase());
        assertEquals("prospect_navigation_failed:no_path", failed.statusReason());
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

    @Test
    public void normalGoalKeepsTheExistingFortyRequestBudgetEvenIfMilestonesArePushed() {
        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        run.applyPlanningBudget(new AgentFirstIngotBudget.Progress(0,
                java.util.Set.of(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE,
                        AgentFirstIngotBudget.Milestone.RAW_IRON)));
        assertEquals("普通目标不得继承首铁里程碑奖励",
                AgentDecisionLoop.MAX_PLANNING_REQUESTS, run.planningBudget().limit());
        assertFalse(run.claimFirstIngotMilestone(AgentFirstIngotBudget.Milestone.FURNACE));
    }

    @Test
    public void firstIronMilestoneOnTheFortiethRequestExtendsBeforeTheNextBudgetCheck() {
        AgentDecisionLoop.GoalRun run = new AgentDecisionLoop.GoalRun(MAID_A, "goal-a", 0L,
                AgentFirstIngotBudget.Progress.fresh(), true);
        long now = 0L;
        // 39 次交替签名请求，专门把预算推到第 40 次之前而不触发同签名阻塞。
        for (int index = 0; index < 39; index++) {
            assertTrue(run.canRequestPlan(now, false));
            long token = run.beginPlan(now);
            run.onModelFailure(token, "sig-" + (index % 2), now);
            now += AgentDecisionLoop.RETRY_DELAY_TICKS;
        }
        assertTrue(run.canRequestPlan(now, false));
        long request = run.beginPlan(now);
        assertEquals(40, run.planningRequests());
        assertEquals(40, run.planningBudget().limit());

        // 第 40 次请求提交的真实木镐合成在动作执行内完成记账；下一次判断立即生效。
        AgentDecisionLoop.GoalRun.ActionExecutor claimDuringCommit = (goalId, decision) -> {
            run.claimFirstIngotMilestone(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "");
        };
        run.onDecision(request, AgentDecisionLoop.GoalRun.Decision.craft("minecraft:wooden_pickaxe"),
                now, claimDuringCommit, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.AWAITING_FIRST, run.phase());
        assertEquals(60, run.planningBudget().limit());
        assertTrue("第 40 次提交的有效里程碑必须允许下一轮", run.canRequestPlan(now, false));
        long next = run.beginPlan(now);
        assertTrue(next > request);
        assertEquals(41, run.planningRequests());
    }

    @Test
    public void duplicateMilestoneDoesNotExtendTwiceAndHardCapBlocksAtOneHundredTwenty() {
        AgentDecisionLoop.GoalRun run = new AgentDecisionLoop.GoalRun(MAID_A, "goal-a", 0L,
                AgentFirstIngotBudget.Progress.fresh(), true);
        assertTrue(run.claimFirstIngotMilestone(AgentFirstIngotBudget.Milestone.FURNACE));
        assertFalse(run.claimFirstIngotMilestone(AgentFirstIngotBudget.Milestone.FURNACE));
        assertEquals(60, run.planningBudget().limit());
        assertEquals(1, run.planningBudget().claimed().size());

        AgentDecisionLoop.GoalRun capped = new AgentDecisionLoop.GoalRun(MAID_B, "goal-b", 0L,
                new AgentFirstIngotBudget.Progress(119, java.util.Set.of(
                        AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE,
                        AgentFirstIngotBudget.Milestone.STONE_PICKAXE,
                        AgentFirstIngotBudget.Milestone.FURNACE,
                        AgentFirstIngotBudget.Milestone.RAW_IRON)), true);
        assertEquals(120, capped.planningBudget().limit());
        long token = capped.beginPlan(0L);
        assertEquals(120, capped.planningRequests());
        capped.onModelFailure(token, "network", 0L);
        assertEquals("120 硬上限后必须进入预算耗尽", AgentDecisionLoop.GoalRun.Phase.BLOCKED,
                capped.phase());
        assertEquals("budget_exhausted", capped.statusReason());
        assertEquals(-1L, capped.beginPlan(AgentDecisionLoop.RETRY_DELAY_TICKS));
    }

    @Test
    public void cancellationKeepsTheSameGoalUsageAndClaimedMilestones() {
        AgentDecisionLoop.GoalRun run = new AgentDecisionLoop.GoalRun(MAID_A, "goal-a", 0L,
                new AgentFirstIngotBudget.Progress(31, java.util.Set.of(
                        AgentFirstIngotBudget.Milestone.STONE_PICKAXE)), true);
        run.cancel("goal_cancelled");
        assertEquals(AgentDecisionLoop.GoalRun.Phase.CANCELLED, run.phase());
        assertEquals(31, run.planningRequests());
        assertEquals(60, run.planningBudget().limit());
        assertTrue(run.planningBudget().claimed()
                .contains(AgentFirstIngotBudget.Milestone.STONE_PICKAXE));
        assertFalse("取消后不能借重发回调继续请求", run.canRequestPlan(10_000L, false));
    }

    @Test
    public void statusExposesUsedCurrentLimitAndClaimedMilestones() {
        AgentDecisionLoop.GoalRun run = new AgentDecisionLoop.GoalRun(MAID_A, "goal-a", 0L,
                new AgentFirstIngotBudget.Progress(7, java.util.Set.of(
                        AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE,
                        AgentFirstIngotBudget.Milestone.RAW_IRON)), true);
        AgentDecisionLoop.Status status = run.status();
        assertEquals(7, status.planningRequests());
        assertEquals(80, status.maxPlanningRequests());
        String json = status.toJson();
        assertTrue(json.contains("\"planning_requests\":7"));
        assertTrue(json.contains("\"max_planning_requests\":80"));
        assertTrue(json.contains("\"planning_budget\":{\"used\":7,\"limit\":80"));
        assertTrue(json.contains("wooden_pickaxe"));
        assertTrue(json.contains("raw_iron"));
    }

    @Test
    public void onlyActiveOrWaitingRunKeepsFirstIronFollowYieldAuthorized() {        AgentDecisionLoop.GoalRun run = run(MAID_A, "goal-a", 0L);
        assertTrue("登记后仍可继续执行", run.continuable());
        long token = run.beginPlan(0L);
        assertTrue("规划中仍应让路", run.continuable());
        run.onDecision(token, AgentDecisionLoop.GoalRun.Decision.wait("waiting"),
                0L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.WAITING, run.phase());
        assertTrue("有界等待仍可继续", run.continuable());
        run.cancel("goal_cancelled");
        assertFalse("取消后必须立即恢复普通跟随", run.continuable());

        AgentDecisionLoop.GoalRun blocked = run(MAID_B, "goal-b", 0L);
        long blockedToken = blocked.beginPlan(0L);
        blocked.onDecision(blockedToken,
                AgentDecisionLoop.GoalRun.Decision.blocked("no_path"), 0L, ACCEPT, false);
        assertEquals(AgentDecisionLoop.GoalRun.Phase.BLOCKED, blocked.phase());
        assertFalse("阻塞后必须立即恢复普通跟随", blocked.continuable());
    }
    @Test public void confirmedObjectFailureCanBeAbandonedOnNextRequestWithoutEndingGoal() {
        var run = run(MAID_A, "object-failure", 0);
        var target = AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 70, 64, 4, null);
        var position = new BlockPos(70, 64, 4);
        long first = run.beginPlan(0);
        assertTrue(run.beginReview(first, target, "minecraft:oak_log", 0));
        long confirm = run.beginPlan(1);
        assertFalse(run.handlePendingReview(confirm, target, 1));
        run.onDecision(confirm, target, 1, (id, decision) -> {
            run.rememberAcceptedIntent(null, decision, "reach-1");
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted", "reach-1");
        }, false);
        run.onResourceOutcome(new AgentGoalService.ResourceOutcome("object-failure", "reach-1",
                "blocked", "segment_limit", position), 2);
        long now = 2 + AgentDecisionLoop.RETRY_DELAY_TICKS;
        assertTrue(run.canRequestPlan(now, false));
        long next = run.beginPlan(now);
        int used = run.planningBudget().used();
        assertFalse(run.handlePendingReview(confirm, AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach"), now));
        assertTrue(run.handlePendingReview(next, AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach"), now));
        assertTrue(run.continuable());
        assertEquals(used, run.planningBudget().used());
        long again = run.beginPlan(now + 1);
        assertFalse(run.beginReview(again, target, "minecraft:oak_log", now + 1));
        var abandon = AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach");
        assertTrue(run.handlePendingReview(again, abandon, now + 1));
        assertTrue(run.continuable());
    }

    @Test public void unrelatedReceiptAndOrdinaryBlockedDoNotAbandonConfirmedObject() {
        var target = AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_stone", 70, 64, 4, null);
        var position = new BlockPos(70, 64, 4);
        var run = run(MAID_A, "receipt-owner", 0);
        long first = run.beginPlan(0);
        assertTrue(run.beginReview(first, target, "minecraft:stone", 0));
        long confirm = run.beginPlan(1);
        assertFalse(run.handlePendingReview(confirm, target, 1));
        run.onDecision(confirm, target, 1, (id, decision) -> {
            run.rememberAcceptedIntent("collect stone", decision, "current");
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted", "current");
        }, false);
        run.onResourceOutcome(new AgentGoalService.ResourceOutcome("receipt-owner", "old",
                "blocked", "segment_limit", position), 2);
        long next = run.beginPlan(2 + AgentDecisionLoop.RETRY_DELAY_TICKS);
        var abandon = AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach");
        assertTrue(run.handlePendingReview(next, abandon, 30));
        assertTrue(run.continuable());

        var ordinary = run(MAID_A, "ordinary-blocked", 0);
        long request = ordinary.beginPlan(0);
        var blocked = AgentDecisionLoop.GoalRun.Decision.blocked("no_path");
        assertFalse(ordinary.handlePendingReview(request, blocked, 0));
        ordinary.onDecision(request, blocked, 0, ACCEPT, false);
        assertFalse(ordinary.continuable());
    }

    @Test public void replacedFailedObjectCannotBeAbandonedAsTheOldObject() {
        var run = run(MAID_A, "replaced-object", 0);
        var target = AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 70, 64, 4, null);
        long first = run.beginPlan(0);
        assertTrue(run.beginReview(first, target, "minecraft:oak_log", 0));
        long confirm = run.beginPlan(1);
        assertFalse(run.handlePendingReview(confirm, target, 1));
        run.onDecision(confirm, target, 1, (id, decision) -> {
            run.rememberAcceptedIntent("collect", decision, "reach-current");
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted", "reach-current");
        }, false);
        run.onResourceOutcome(new AgentGoalService.ResourceOutcome("replaced-object", "reach-current",
                "blocked", "segment_limit", new BlockPos(70, 64, 4)), 2);
        long next = run.beginPlan(2 + AgentDecisionLoop.RETRY_DELAY_TICKS);
        run.invalidateFailedTargetIf(true);
        var abandon = AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach");
        assertTrue(run.handlePendingReview(next, abandon, 22));
        long retry = run.beginPlan(22 + AgentDecisionLoop.RETRY_DELAY_TICKS);
        assertTrue(run.beginReview(retry, target, "minecraft:birch_log", 22 + AgentDecisionLoop.RETRY_DELAY_TICKS));
    }

    @Test public void executedApproachReceiptBindsOrdinaryLogAndKnownStoneToNextRequest() {
        for (String interaction : new String[]{"gather_log", "gather_stone"}) {
            var run = run(MAID_A, "ordinary-" + interaction, 0);
            var target = AgentDecisionLoop.GoalRun.Decision.reachInteract(interaction, -52, 60, 23, null);
            long request = run.beginPlan(0);
            run.onDecision(request, target, 0, (id, decision) -> {
                run.rememberAcceptedIntent("collect", decision, "reach-current");
                return new AgentDecisionLoop.GoalRun.ExecResult(true, "accepted", "reach-current");
            }, false);
            run.onResourceOutcome(new AgentGoalService.ResourceOutcome("ordinary-" + interaction,
                    "reach-current", "blocked", "no_interaction_stand", new BlockPos(-52, 60, 23),
                    interaction.equals("gather_log") ? "minecraft:oak_log" : "minecraft:stone"), 1);
            long now = 1 + AgentDecisionLoop.RETRY_DELAY_TICKS;
            long next = run.beginPlan(now);
            assertTrue(run.handlePendingReview(next,
                    AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach"), now));
            assertTrue(run.canRequestPlan(now, false));
            long choice = run.beginPlan(now);
            AtomicBoolean executed = new AtomicBoolean();
            run.onDecision(choice, AgentDecisionLoop.GoalRun.Decision.wait("choose next"), now,
                    (id, decision) -> { executed.set(true); return new AgentDecisionLoop.GoalRun.ExecResult(true, ""); }, false);
            assertTrue(run.continuable());
            assertEquals(3, run.planningBudget().used());
        }
    }

    @Test public void longReviewConfirmationBindsFullActionAndObject() {
        var original = AgentDecisionLoop.GoalRun.Decision.reachInteract("craft", 70, 64, 4, "minecraft:stone_pickaxe");
        assertTrue(AgentDecisionLoop.GoalRun.confirmsReview(original,
                AgentDecisionLoop.GoalRun.Decision.reachInteract("craft", 70, 64, 4, "minecraft:stone_pickaxe")));
        assertFalse(AgentDecisionLoop.GoalRun.confirmsReview(original,
                AgentDecisionLoop.GoalRun.Decision.reachInteract("craft", 71, 64, 4, "minecraft:stone_pickaxe")));
        assertFalse(AgentDecisionLoop.GoalRun.confirmsReview(original, AgentDecisionLoop.GoalRun.Decision.wait("later")));
        assertFalse(AgentDecisionLoop.GoalRun.confirmsReview(original, AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach")));
    }
    @Test public void pendingReviewConfirmsAbandonsAndRejectsChangedOrAmbiguous() {
        var target = AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 100, 64, 0, null);
        var other = AgentDecisionLoop.GoalRun.Decision.reachInteract("gather_log", 101, 64, 0, null);
        var confirmed = run(MAID_A, "review-confirm", 0);
        long first = confirmed.beginPlan(0);
        assertTrue(confirmed.beginReview(first, target, "minecraft:oak_log", 0));
        long second = confirmed.beginPlan(1);
        assertFalse(confirmed.handlePendingReview(first, target, 1));
        assertFalse(confirmed.handlePendingReview(second, target, 1));
        AtomicBoolean called = new AtomicBoolean();
        confirmed.onDecision(second, target, 1, (id, d) -> {
            called.set(true); assertEquals(target, d);
            return new AgentDecisionLoop.GoalRun.ExecResult(true, "", "receipt");
        }, false);
        assertTrue(called.get());
        var abandoned = run(MAID_A, "review-abandon", 0);
        first = abandoned.beginPlan(0);
        assertTrue(abandoned.beginReview(first, target, "minecraft:oak_log", 0));
        second = abandoned.beginPlan(1);
        assertTrue(abandoned.handlePendingReview(second, AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach"), 1));
        assertTrue(abandoned.continuable());
        assertTrue(abandoned.canRequestPlan(1, false));
        long next = abandoned.beginPlan(2);
        assertFalse(abandoned.beginReview(next, target, "minecraft:oak_log", 2));
        assertTrue(abandoned.beginReview(next, other, "minecraft:oak_log", 2));
        var changed = run(MAID_A, "review-changed", 0);
        first = changed.beginPlan(0);
        assertTrue(changed.beginReview(first, target, "minecraft:oak_log", 0));
        second = changed.beginPlan(1);
        changed.invalidatePendingReviewIf(true);
        assertTrue(changed.handlePendingReview(second, target, 1));
        called.set(false);
        changed.onDecision(second, target, 1, (id, d) -> { called.set(true); return null; }, false);
        assertFalse(called.get());
        long restored = changed.beginPlan(2);
        assertTrue(changed.beginReview(restored, target, "minecraft:oak_log", 2));
        long restoredReply = changed.beginPlan(3);
        assertFalse(changed.handlePendingReview(restoredReply, target, 3));
        changed.onDeferred(restoredReply, 3);
        long afterConfirmation = changed.beginPlan(4);
        assertFalse(changed.beginReview(afterConfirmation, target, "minecraft:oak_log", 4));
        var invalidAbandon = run(MAID_A, "review-invalid-abandon", 0);
        first = invalidAbandon.beginPlan(0);
        assertTrue(invalidAbandon.beginReview(first, target, "minecraft:oak_log", 0));
        second = invalidAbandon.beginPlan(1);
        invalidAbandon.invalidatePendingReviewIf(true);
        assertTrue(invalidAbandon.handlePendingReview(second,
                AgentDecisionLoop.GoalRun.Decision.blocked("abandon_long_approach"), 1));
        long retry = invalidAbandon.beginPlan(2);
        assertTrue(invalidAbandon.beginReview(retry, target, "minecraft:oak_log", 2));
        var ambiguous = run(MAID_A, "review-ambiguous", 0);
        first = ambiguous.beginPlan(0);
        assertTrue(ambiguous.beginReview(first, target, "minecraft:oak_log", 0));
        second = ambiguous.beginPlan(1);
        assertTrue(ambiguous.handlePendingReview(second, other, 1));
        ambiguous.onDecision(second, other, 1, (id, d) -> { called.set(true); return null; }, false);
        assertFalse(called.get());
    }
}
