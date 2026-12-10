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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AgentGoalPerceptionTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final String REQUEST = "帮我获取1个铁锭";

    @Test
    public void newPhoneGoalsUseUnlimitedWithOrWithoutLegacyMarkers() {
        assertEquals(new AgentDelegation(UNLIMITED, REQUEST), AgentDelegation.fromPhoneText(REQUEST));
        assertEquals(new AgentDelegation(UNLIMITED, REQUEST),
                AgentDelegation.fromPhoneText("【有限感知】 " + REQUEST));
        assertEquals(new AgentDelegation(UNLIMITED, REQUEST),
                AgentDelegation.fromPhoneText("  【不限感知】 " + REQUEST));
        String mention = "请解释【不限感知】";
        assertEquals(new AgentDelegation(UNLIMITED, mention), AgentDelegation.fromPhoneText(mention));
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

    @Test
    public void multipleMaterialsStayTogetherAfterReload() {
        var contract = AgentGoalProgress.Contract.verified(List.of(
                new AgentGoalProgress.Requirement("minecraft:oak_log", 3),
                new AgentGoalProgress.Requirement("minecraft:wheat", 2)));
        var goal = AgentGoal.begin("multi-material", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                "拿3个橡木原木和2个小麦", 100L, contract, AgentGoalProgress.Baseline.of(Map.of()),
                new AgentGoal.Origin(Level.OVERWORLD, BlockPos.ZERO), UNLIMITED);
        var restored = restore(save(goal));
        assertEquals(contract, restored.contract());
        assertFalse(AgentMaterialRun.isLocationOrder(restored));
    }

    @Test
    public void teamSurveyReloadsOnlyForItsActiveAssignment() {
        var origin = new AgentGoal.Origin(Level.OVERWORLD, BlockPos.ZERO);
        var goal = AgentGoal.begin("team/order/assignment", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                REQUEST, 100L, AgentGoalProgress.freeze(REQUEST), AgentGoalProgress.Baseline.of(Map.of()),
                origin, UNLIMITED);
        var replacement = AgentGoal.begin("team/order/replacement", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                REQUEST, 110L, AgentGoalProgress.freeze(REQUEST), AgentGoalProgress.Baseline.of(Map.of()),
                origin, UNLIMITED);
        var stands = List.of(new BlockPos(12, 67, 1), new BlockPos(20, 68, 4));
        var data = new AgentGoalSavedData();
        data.put(goal);
        data.putTeamSurvey(goal, stands);
        var loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null);
        assertEquals(stands, loaded.teamSurvey(goal));
        assertTrue(loaded.teamSurvey(replacement).isEmpty());

        loaded.put(goal.withStatus(AgentGoal.Status.CANCELLED, "cancelled", 120L));
        assertTrue(loaded.teamSurvey(goal).isEmpty());
        data.put(replacement);
        assertTrue(data.teamSurvey(replacement).isEmpty());
    }

    @Test
    public void teamReturnTrailSurvivesReplacementAndClearsOnOrderEnd() {
        var origin = new AgentGoal.Origin(Level.OVERWORLD, BlockPos.ZERO);
        var contract = AgentGoalProgress.freeze(REQUEST);
        var baseline = AgentGoalProgress.Baseline.of(Map.of());
        var goal = AgentGoal.begin("team/order/assignment", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                REQUEST, 100L, contract, baseline, origin, UNLIMITED);
        var replacement = AgentGoal.begin("team/order/replacement", OWNER, "maid-stable", MAID, Level.OVERWORLD,
                REQUEST, 110L, contract, baseline, origin, UNLIMITED);
        var differentDimension = AgentGoal.begin("team/order/nether", OWNER, "maid-stable", MAID, Level.NETHER,
                REQUEST, 111L, contract, baseline, origin, UNLIMITED);
        var differentMaid = AgentGoal.begin("team/order/other-maid", OWNER, "other-stable", UUID.randomUUID(),
                Level.OVERWORLD, REQUEST, 111L, contract, baseline, origin, UNLIMITED);
        var stands = List.of(new BlockPos(12, 67, 1), new BlockPos(20, 68, 4));
        var data = new AgentGoalSavedData();
        data.put(goal);
        data.putTeamSurvey(goal, stands);
        stands.forEach(stand -> data.recordTeamReturnStand(goal, stand));
        data.put(goal.withStatus(AgentGoal.Status.CANCELLED, "released", 109L));
        var loaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null);
        loaded.put(differentDimension);
        loaded.put(differentMaid);
        assertTrue(loaded.teamReturnTrail(differentDimension).isEmpty());
        assertTrue(loaded.teamReturnTrail(differentMaid).isEmpty());
        loaded.put(replacement);
        assertTrue(loaded.teamSurvey(replacement).isEmpty());
        assertEquals(stands, loaded.teamReturnTrail(replacement));
        loaded.clearTeamReturnTrails(replacement.teamOrderPrefix());
        assertTrue(loaded.teamReturnTrail(replacement).isEmpty());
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
