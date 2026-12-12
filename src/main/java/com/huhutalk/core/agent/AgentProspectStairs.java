package com.huhutalk.core.agent;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import java.util.UUID;

/** Runtime-only owner of a sequence of ordinary prospect and navigation actions. */
final class AgentProspectStairs {
    static final int MAX_STEPS = AgentProspectStair.MAX_LANDINGS;

    final String goalId;
    final String actionId = UUID.randomUUID().toString();
    final int requested;
    final BlockPos shaft;
    final int initialSpent;
    final long deadline;
    int confirmed;
    int blocks;
    BlockPos feet;
    BlockPos landing;
    String navigationId;
    String failure;
    String retreatReason;
    boolean recoveryTried;
    int reroutes;
    private String status = "running";
    private String reason = "";

    AgentProspectStairs(AgentGoal goal, BlockPos feet, int requested, long now, BlockPos shaft) {
        this.goalId = goal.id();
        this.feet = feet.immutable();
        this.requested = requested;
        this.shaft = shaft == null ? null : shaft.immutable();
        this.initialSpent = goal.prospectStair().used();
        this.deadline = now + 100L + requested * (AgentNavigation.TIMEOUT_TICKS + 40L);
    }

    static boolean validSteps(Integer steps) {
        return steps != null && steps > 0 && steps <= MAX_STEPS;
    }

    boolean running() { return "running".equals(status); }

    boolean owns(AgentNavigation action) {
        return action != null && goalId.equals(action.goalId()) && action.actionId().equals(navigationId);
    }

    void expect(BlockPos stand, AgentGoalService.NavigationAttempt attempt) {
        landing = stand.immutable();
        navigationId = attempt != null && attempt.ok() ? attempt.actionId() : null;
        failure = navigationId != null ? null : attempt == null ? "navigation_missing" : attempt.reason();
    }

    void arrived(BlockPos actual) {
        feet = actual.immutable();
        clearLeg();
        if (retreatReason == null) confirmed++;
    }

    void reroute() {
        clearLeg();
        reroutes++;
    }

    private void clearLeg() {
        landing = null;
        navigationId = null;
        failure = null;
        recoveryTried = false;
    }

    void finish(String status, String reason) {
        this.status = status;
        this.reason = reason;
    }

    String json() {
        var json = new JsonObject();
        json.addProperty("ok", !"blocked".equals(status) && !"cancelled".equals(status));
        json.addProperty("action", "prospect_stairs");
        json.addProperty("goal_id", goalId);
        json.addProperty("status", status);
        json.addProperty("reason", reason);
        json.addProperty("requested", requested);
        json.addProperty("confirmed", confirmed);
        json.addProperty("blocks_used", blocks);
        json.addProperty("reroutes", reroutes);
        json.add("position", pos(feet));
        if (running() && landing != null) json.add("pending_stand", pos(landing));
        if (retreatReason != null) json.addProperty("returning", true);
        return json.toString();
    }

    private static JsonObject pos(BlockPos pos) {
        var result = new JsonObject();
        result.addProperty("x", pos.getX());
        result.addProperty("y", pos.getY());
        result.addProperty("z", pos.getZ());
        return result;
    }
}
