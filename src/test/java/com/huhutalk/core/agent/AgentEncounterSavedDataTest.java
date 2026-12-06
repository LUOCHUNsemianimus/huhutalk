package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class AgentEncounterSavedDataTest {
    @Test
    public void workersShareTicksWithoutCountingPausedTime() {
        var data = new AgentEncounterSavedData();
        String scope = "team/order/encounter/minecraft:cow";
        data.advance(scope, 100);
        var search = data.search(scope, 100);
        search.ticks = AgentEncounterSavedData.SEARCH_TICKS - 2;

        data.advance(scope, 100);
        data.advance(scope, 141);
        data.advance(scope, 141);
        assertEquals(AgentEncounterSavedData.SEARCH_TICKS - 1, search.ticks);
        data.advance(scope, 142);
        data.advance(scope, 143);
        assertEquals(AgentEncounterSavedData.SEARCH_TICKS, search.ticks);
    }

    @Test
    public void unsuccessfulBatchUsesRetryDelayWithoutLosingSearchTicks() {
        var data = new AgentEncounterSavedData();
        String scope = "team/order/encounter/minecraft:skeleton";
        data.advance(scope, 100);
        var search = data.search(scope, 100);
        data.startBatch(search, BlockPos.ZERO, 101);
        data.advance(scope, 102);
        assertEquals(0, search.ticks);

        data.finishBatch(search, List.of(), 103);
        data.advance(scope, 202);
        assertEquals(AgentEncounterSavedData.SEARCH_TICKS, search.ticks);
        assertEquals(100L, search.lastSearchTick);
        data.advance(scope, 203);
        assertEquals(203L, search.lastSearchTick);
    }
}
