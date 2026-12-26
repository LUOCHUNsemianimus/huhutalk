package com.huhutalk.core.agent;

import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ForgeTeamGuardTest {
    @Test public void noAttemptOrRetryWhenUnmetered() {
        var run = new AgentDecisionLoop.GoalRun(UUID.randomUUID(), "team", 0);
        assertTrue(run.canRequestPlan(1, false));
        assertTrue(run.blockUnmeteredPlan(true, false));
        assertEquals("team_plan_provider_unobservable", run.statusReason());
        assertEquals(-1L, run.beginPlan(1));
        assertFalse(run.canRequestPlan(200, false));
    }

    @Test public void localAndNonTeamWorkStayAvailable() {
        var run = new AgentDecisionLoop.GoalRun(UUID.randomUUID(), "local", 0);
        assertFalse(run.blockUnmeteredPlan(true, true));
        assertFalse(run.blockUnmeteredPlan(false, false));
        assertTrue(run.canRequestPlan(1, false));
    }
}
