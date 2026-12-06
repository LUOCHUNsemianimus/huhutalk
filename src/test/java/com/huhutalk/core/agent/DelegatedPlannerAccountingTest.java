package com.huhutalk.core.agent;

import java.util.UUID;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import org.junit.Test;

import static org.junit.Assert.*;

public class DelegatedPlannerAccountingTest {
    @Test
    public void onlyRealTeamDefaultTransportRequiresObservedProvider() {
        var fallback = AgentBackgroundPlanner.DEFAULT_TRANSPORT;
        AgentBackgroundPlanner.Transport custom = (manager, requestId, complete, fail, callback) -> {};
        assertTrue(AgentBackgroundPlanner.realTeamDefault(true, MinecraftServer.class, fallback));
        assertFalse(AgentBackgroundPlanner.realTeamDefault(false, MinecraftServer.class, fallback));
        assertFalse(AgentBackgroundPlanner.realTeamDefault(true, GameTestServer.class, fallback));
        assertFalse(AgentBackgroundPlanner.realTeamDefault(true, MinecraftServer.class, custom));
    }

    @Test
    public void knownUnsentDeferralRestoresOnlyTheCurrentAttempt() {
        var prior = new AgentFirstIngotBudget.Progress(3, java.util.Set.of());
        var run = new AgentDecisionLoop.GoalRun(UUID.randomUUID(), "team/goal", 100, prior, false);
        long request = run.beginPlan(100);
        assertFalse(run.deferUnsentPlan(request + 1, 4, 100));
        assertFalse(run.deferUnsentPlan(request, 3, 100));
        assertEquals(4, run.planningRequests());
        assertTrue(run.deferUnsentPlan(request, 4, 100));
        assertEquals(prior, run.planningBudget());
        assertTrue(run.isStale(request));
        assertFalse(run.deferUnsentPlan(request, 4, 100));
        assertTrue(run.beginPlan(120) > request);
    }
}
