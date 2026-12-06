package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;

public class AgentProductionFailureTest {
    @Test
    public void keepsFailedSearchAndFacilityEvidenceOnReload() {
        var table = new BlockPos(-13, 64, 23);
        var furnace = table.east();
        var failure = new AgentProductionFailure("production_diamond_unavailable", "gathering_diamond_ore",
                "diamond", new ChunkPos(-1, 1), new ChunkPos(-6, 3), 4, 39, 42, "no_supported_route",
                table, furnace, 7, 2, Map.of(table, 12, furnace, 13));

        assertEquals(failure, AgentProductionFailure.load(failure.save()));
    }
}
