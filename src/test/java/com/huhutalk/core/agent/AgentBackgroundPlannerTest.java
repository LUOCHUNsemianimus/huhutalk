package com.huhutalk.core.agent;

import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class AgentBackgroundPlannerTest {
    @Test public void isolatesOnlyDefaultGameTestTransport() {
        var defaultTransport = AgentBackgroundPlanner.DEFAULT_TRANSPORT;
        AtomicReference<String> response = new AtomicReference<>();
        AgentBackgroundPlanner.Transport scripted = (manager, id, complete, fail, callback) ->
                complete.accept("{\"action\":\"wait\",\"reason\":\"scripted\"}");

        var isolated = AgentBackgroundPlanner.selectTransport(GameTestServer.class, defaultTransport, "goal");
        assertNotSame(defaultTransport, isolated);
        isolated.send(null, 7L, response::set, fail -> fail(fail), null);
        var decision = AgentBackgroundPlanner.parseDecision(response.get());
        assertEquals(AgentDecisionLoop.GoalRun.Action.WAIT, decision.action());
        assertEquals("gametest_offline_wait", decision.reason());

        assertSame(scripted, AgentBackgroundPlanner.selectTransport(GameTestServer.class, scripted, "goal"));
        AgentBackgroundPlanner.selectTransport(GameTestServer.class, scripted, "goal")
                .send(null, 8L, response::set, fail -> fail(fail), null);
        assertEquals("scripted", AgentBackgroundPlanner.parseDecision(response.get()).reason());
        assertSame(defaultTransport,
                AgentBackgroundPlanner.selectTransport(MinecraftServer.class, defaultTransport, "goal"));
    }
    @Test public void parsesOneBoundedStairDescentWithoutChangingPreciseProspect() {
        var batch = AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect_stairs\",\"steps\":20}");
        assertEquals(AgentDecisionLoop.GoalRun.Action.PROSPECT_STAIRS, batch.action());
        assertEquals(Integer.valueOf(20), batch.steps());
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect_stairs\",\"steps\":0}"));
        assertEquals(Integer.valueOf(100), AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect_stairs\",\"steps\":100}").steps());
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect_stairs\",\"steps\":101}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect_stairs\",\"steps\":1.5}"));
        assertEquals(AgentDecisionLoop.GoalRun.Action.PROSPECT,
                AgentBackgroundPlanner.parseDecision("{\"action\":\"prospect\",\"x\":1,\"y\":2,\"z\":3}").action());
    }
    @Test public void huntBindsTheObservedAnimalAndCoordinates() {
        var uuid = java.util.UUID.fromString("61b54896-a4d0-4a52-a30b-f0efd46d97ee");
        String action = "{\"action\":\"reach_interact\",\"interaction\":\"hunt\",\"x\":1,\"y\":2,\"z\":3";
        var decision = AgentBackgroundPlanner.parseDecision(action + ",\"entity_uuid\":\"" + uuid + "\"}");
        assertEquals("hunt", decision.interaction());
        assertEquals(uuid, decision.entityId());
        assertEquals(Integer.valueOf(1), decision.x());
        assertNull(AgentBackgroundPlanner.parseDecision(action + "}"));
        assertNull(AgentBackgroundPlanner.parseDecision(action + ",\"entity_uuid\":\"not-an-id\"}"));
    }

    @Test public void returnOwnerStrictShape() {
        assertEquals(AgentDecisionLoop.GoalRun.Action.RETURN_TO_OWNER,
                AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\"}").action());
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\",\"x\":1}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\",\"owner\":\"x\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("prefix {\"action\":\"return_to_owner\"}"));
    }
    @Test public void metadataAndLegacyShapesParseWithoutInventingParameters() {
        assertEquals(AgentDecisionLoop.GoalRun.Action.LOOK_AROUND, AgentBackgroundPlanner.parseDecision(
                "{\"goal_id\":\"g\",\"subgoal\":\"look\",\"action\":\"look_around\",\"resource\":\"log\"}").action());
        assertNotNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\"}"));
        assertNotNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"scaffold_ascent\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"goal_id\":5,\"action\":\"wait\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"subgoal\":\" \",\"action\":\"wait\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"scaffold_ascent\",\"x\":1}"));
    }
    @Test public void returnOwnerRejectsLenientAndDuplicateFieldsWithMetadata() {
        assertNotNull(AgentBackgroundPlanner.parseDecision("{\"goal_id\":\"g\",\"subgoal\":\"return\",\"action\":\"return_to_owner\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{action:'return_to_owner'}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"action\":\"return_to_owner\",\"action\":\"return_to_owner\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"goal_id\":\"g\",\"goal_id\":\"g\",\"action\":\"return_to_owner\"}"));
        assertNull(AgentBackgroundPlanner.parseDecision("{\"goal_id\":\"g\",\"action\":\"return_to_owner\",}"));
    }
}

