package com.huhutalk.core.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentBackgroundPlannerTest {
    @Test public void returnOwnerStrictShape() {
        assertEquals(AgentDecisionLoop.GoalRun.Action.RETURN_TO_OWNER,
                AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\"}").action());
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\",\"x\":1}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\",\"owner\":\"x\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("prefix {\"action\":\"return_to_owner\"}"));
    }
}

