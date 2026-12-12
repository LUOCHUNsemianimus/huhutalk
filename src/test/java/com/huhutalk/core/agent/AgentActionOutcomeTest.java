package com.huhutalk.core.agent;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * 导航终态回执的消费边界：同一动作只交付一次、不同目标互不串读、重复结束不重复排队、
 * 有界历史淘汰最早项、目标移除后清理其待消费回执。
 */
public class AgentActionOutcomeTest {

    private static AgentActionOutcome outcome(String goalId, String actionId, String reason) {
        return new AgentActionOutcome(goalId, actionId, "blocked", reason,
                10, 64, -3, "minecraft:overworld", 100L, 140L, 40L);
    }

    @Test
    public void sameActionIsDeliveredAtMostOnce() {
        AgentActionOutcome.Pending pending = new AgentActionOutcome.Pending();
        AgentActionOutcome terminal = outcome("goal-a", "action-1", "arrived");
        pending.add(terminal);
        pending.add(outcome("goal-a", "action-1", "arrived"));

        AgentActionOutcome consumed = pending.poll("goal-a");
        assertNotNull(consumed);
        assertEquals("action-1", consumed.actionId());
        assertEquals("arrived", consumed.reason());
        assertNull("重复结束或重复读取不能再次交付", pending.poll("goal-a"));
    }

    @Test
    public void readingOneGoalDoesNotConsumeAnotherGoalsOutcome() {
        AgentActionOutcome.Pending pending = new AgentActionOutcome.Pending();
        pending.add(outcome("goal-a", "action-a", "arrived"));

        assertNull("新目标不能读到旧目标的终态", pending.poll("goal-b"));
        assertNotNull("误读其他目标后旧目标终态仍应保留", pending.poll("goal-a"));
    }

    @Test
    public void boundedHistoryEvictsOldestButKeepsNewestTerminals() {
        AgentActionOutcome.Pending pending = new AgentActionOutcome.Pending();
        for (int i = 0; i < AgentActionOutcome.MAX_PENDING_PER_GOAL + 2; i++) {
            pending.add(outcome("goal-a", "action-" + i, "arrived"));
        }

        for (int i = 2; i < AgentActionOutcome.MAX_PENDING_PER_GOAL + 2; i++) {
            AgentActionOutcome consumed = pending.poll("goal-a");
            assertNotNull("第 " + i + " 份终态应仍在队列中", consumed);
            assertEquals("action-" + i, consumed.actionId());
        }
        assertNull("有界队列不能无限累积", pending.poll("goal-a"));
    }

    @Test
    public void discardClearsOnlyTheRemovedGoalsPendingOutcomes() {
        AgentActionOutcome.Pending pending = new AgentActionOutcome.Pending();
        pending.add(outcome("goal-a", "action-a", "arrived"));
        pending.add(outcome("goal-b", "action-b", "timeout"));

        pending.discard("goal-a");

        assertNull("被移除目标的内部回执必须清理", pending.poll("goal-a"));
        AgentActionOutcome kept = pending.poll("goal-b");
        assertNotNull("仍活动目标的回执不能被连带清理", kept);
        assertEquals("action-b", kept.actionId());
    }

    @Test
    public void outcomeKeepsIdentityAndMinimalFacts() {
        AgentActionOutcome terminal = outcome("goal-a", "action-1", "superseded");

        assertEquals("goal-a", terminal.goalId());
        assertEquals("action-1", terminal.actionId());
        assertEquals("blocked", terminal.status());
        assertEquals("superseded", terminal.reason());
        assertEquals(10, terminal.targetX());
        assertEquals(64, terminal.targetY());
        assertEquals(-3, terminal.targetZ());
        assertEquals("minecraft:overworld", terminal.dimension());
        assertEquals(100L, terminal.startGameTime());
        assertEquals(140L, terminal.endGameTime());
        assertEquals(40L, terminal.elapsedTicks());
        assertEquals(terminal, outcome("goal-a", "action-1", "superseded"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsTimelineThatEndsBeforeItStarts() {
        new AgentActionOutcome("goal-a", "action-1", "arrived", "arrived",
                0, 0, 0, "minecraft:overworld", 100L, 99L, 0L);
    }
}
