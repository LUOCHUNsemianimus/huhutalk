package com.huhutalk.core.agent;

import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.core.agent.AgentGoal.PerceptionMode.LIMITED;
import static com.huhutalk.core.agent.AgentGoal.PerceptionMode.UNLIMITED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AgentGoalPerceptionTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final String REQUEST = "帮我获取1个铁锭";

    @Test
    public void onlyTheLeadingPlayerMarkerSelectsUnlimited() {
        assertEquals(new AgentDelegation(LIMITED, REQUEST), AgentDelegation.fromPhoneText(REQUEST));
        assertEquals(new AgentDelegation(LIMITED, REQUEST),
                AgentDelegation.fromPhoneText("【有限感知】 " + REQUEST));
        assertEquals(new AgentDelegation(UNLIMITED, REQUEST),
                AgentDelegation.fromPhoneText("  【不限感知】 " + REQUEST));
        String mention = "请解释【不限感知】";
        assertEquals(new AgentDelegation(LIMITED, mention), AgentDelegation.fromPhoneText(mention));
        assertTrue(AgentDelegation.fromPhoneText("【不限感知】 ").request().isBlank());
    }

    @Test
    public void legacyActiveGoalLoadsLimitedEvenIfItsOriginalRequestContainsTheMarker() {
        var legacy = AgentGoal.begin("legacy-goal", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                "【不限感知】 " + REQUEST, 100L, AgentGoalProgress.freeze(REQUEST),
                AgentGoalProgress.Baseline.of(Map.of()));
        assertEquals(LIMITED, legacy.perceptionMode());
        CompoundTag saved = save(legacy);
        CompoundTag entry = saved.getList("goals", Tag.TAG_COMPOUND).getCompound(0);
        entry.remove("perception_mode");

        assertEquals(legacy, restore(saved));

        entry.putString("perception_mode", "future-mode");
        assertEquals(legacy, restore(saved));
        entry.putInt("perception_mode", 1);
        assertEquals(legacy, restore(saved));
    }

    @Test
    public void selectedModeSurvivesGoalUpdatesAndReload() {
        var delegation = AgentDelegation.fromPhoneText("【不限感知】 " + REQUEST);
        var origin = new AgentGoal.Origin(Level.OVERWORLD, BlockPos.ZERO);
        var goal = AgentGoal.begin("new-goal", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                delegation.request(), 100L, AgentGoalProgress.freeze(delegation.request()),
                AgentGoalProgress.Baseline.of(Map.of()), origin, delegation.mode());
        var changed = goal.withPlanningBudget(goal.planningBudget())
                .withProspectStair(goal.prospectStair())
                .withCaveRoute(AgentCaveRoute.fresh(BlockPos.ZERO));
        assertEquals(UNLIMITED, changed.perceptionMode());
        CompoundTag saved = save(changed);
        assertEquals("unlimited", saved.getList("goals", Tag.TAG_COMPOUND)
                .getCompound(0).getString("perception_mode"));
        var restored = restore(saved);
        assertEquals(changed, restored);
        assertEquals(AgentGoal.Status.ACTIVE, restored.status());
        assertEquals(UNLIMITED, restored.withCompletion(List.of(), "done", 120L).perceptionMode());
        var cancelled = restored.withStatus(AgentGoal.Status.CANCELLED, "cancelled", 120L);
        assertEquals(UNLIMITED, cancelled.perceptionMode());
        assertEquals(cancelled, restore(save(cancelled)));
        var observation = JsonParser.parseString(
                AgentGoalObservation.heldReturnObservation(restored, BlockPos.ZERO, null)).getAsJsonObject();
        assertEquals("unlimited", observation.getAsJsonObject("goal").get("perception_mode").getAsString());
    }

    private static CompoundTag save(AgentGoal goal) {
        var data = new AgentGoalSavedData();
        data.put(goal);
        return data.save(new CompoundTag(), null);
    }

    private static AgentGoal restore(CompoundTag saved) {
        return AgentGoalSavedData.load(saved, null).get(MAID);
    }
}
