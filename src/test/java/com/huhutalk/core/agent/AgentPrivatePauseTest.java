package com.huhutalk.core.agent;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import org.junit.Test;

public class AgentPrivatePauseTest {
    @Test
    public void reloadAndResumeKeepIdentityBudgetAndReceipts() {
        UUID owner = UUID.randomUUID();
        UUID maid = UUID.randomUUID();
        var requirement = new AgentGoalProgress.Requirement("minecraft:wheat", 3);
        var goal = AgentGoal.begin("private", owner, "stable", maid, Level.OVERWORLD, "Grow wheat", 100,
                AgentGoalProgress.Contract.verified(List.of(requirement)), AgentGoalProgress.Baseline.of(Map.of()));
        var receipt = new AgentGoalProgress.Delivery("receipt", goal.id(), owner, maid, requirement.itemId(), 1, true);
        goal = goal.withDeliveries(List.of(receipt));
        var data = new AgentGoalSavedData();
        data.put(goal);
        data.pausePrivate(goal, 250);
        data.pausePrivate(goal, 300);
        var request = new AgentPrivateSupply.Request(2, 0, 200, AgentPrivateSupply.Phase.CHECKING);
        data.putPrivateSupply(goal, "minecraft:wheat_seeds", request);

        var restored = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null);
        var stored = restored.get(maid);
        assertTrue(restored.isPaused(maid, goal.id()));
        var resumed = restored.resumePrivate(stored, 50_250);
        assertFalse(restored.isPaused(maid, goal.id()));
        assertEquals(goal.afterPause(50_000), resumed);
        assertEquals(List.of(receipt), resumed.deliveries());
        assertEquals(request.afterPause(50_000), restored.privateSupplies(resumed).get("minecraft:wheat_seeds"));
    }

    @Test
    public void partialOrRepeatedStockCannotFulfillShortage() {
        var checking = new AgentPrivateSupply.Request(2, 0, 20, AgentPrivateSupply.Phase.CHECKING);
        var partial = checking.observe(1, 100);
        assertFalse(partial.stalled(220));
        assertSame(partial, partial.observe(1, 225));
        assertTrue(partial.stalled(300));
        var requested = new AgentPrivateSupply.Request(2, 1, 300, AgentPrivateSupply.Phase.REQUESTED);
        assertSame(requested, requested.observe(1, 301));
        assertSame(requested, requested.observe(1, 302));
        assertEquals(AgentPrivateSupply.Phase.RECEIVED, requested.observe(2, 303).phase());
    }
}
