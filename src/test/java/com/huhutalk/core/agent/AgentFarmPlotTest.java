package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class AgentFarmPlotTest {
    private static final String PRODUCT = "minecraft:carrot";
    private static final UUID OWNER = UUID.randomUUID();

    @Test
    public void connectedFieldExcludesTheAccessAndSeparatedSoil() {
        var first = new BlockPos(10, 64, 10);
        var access = first.west().above();
        var soil = Set.of(first, first.east(), first.east().north(), access.below(), first.east(3), first.above());
        var plot = AgentFarmPlot.connected(first, access, soil::contains);
        assertEquals(List.of(first, first.east(), first.east().north()),
                plot.stream().map(AgentFarmPlot.Cell::soil).toList());
    }

    @Test
    public void cropStatesSurviveWorkerRetirementAndWorldReadback() {
        var worker = UUID.randomUUID();
        var initial = goal("team/order/initial", worker);
        var replacement = goal("team/order/replacement", UUID.randomUUID());
        var soil = new BlockPos(10, 64, 10);
        var field = new AgentFarmPlot(soil.west().above(), worker, List.of(
                new AgentFarmPlot.Cell(soil, 2, false),
                new AgentFarmPlot.Cell(soil.east(), 7, true),
                AgentFarmPlot.Cell.empty(soil.south())), 50);
        var data = new AgentGoalSavedData();
        data.put(initial);
        data.putTeamField(initial, PRODUCT, field, 60);
        data.put(initial.withStatus(AgentGoal.Status.INVALIDATED, "fixture_reassignment", 70));
        var reloaded = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null);
        reloaded.put(replacement);
        assertEquals(field, reloaded.teamField(replacement, PRODUCT));
        assertNull(reloaded.teamField(replacement, "minecraft:potato"));
        assertNull(reloaded.teamField(goal("team/other/initial", worker), PRODUCT));
    }

    private static AgentGoal goal(String id, UUID worker) {
        return AgentGoal.begin(id, OWNER, worker.toString(), worker, Level.OVERWORLD, "Acquire carrots", 50,
                AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement(PRODUCT, 10))),
                AgentGoalProgress.Baseline.of(Map.of()), new AgentGoal.Origin(Level.OVERWORLD, BlockPos.ZERO),
                AgentGoal.PerceptionMode.UNLIMITED);
    }
}
