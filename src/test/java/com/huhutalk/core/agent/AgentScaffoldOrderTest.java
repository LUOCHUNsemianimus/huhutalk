package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentScaffoldOrderTest {
    @Test
    public void acceptsOnlyExactMaterialAndAdjacentPlatform() {
        var order = AgentScaffoldOrder.parse("搭高三格 minecraft:cobblestone 12 64 -8 13 67 -8");
        assertNotNull(order);
        assertEquals(new BlockPos(12, 64, -8), order.base());
        assertEquals(new BlockPos(13, 67, -8), order.platform());
        assertNotNull(AgentScaffoldOrder.parse("搭高三格 minecraft:white_wool 0 0 0 0 3 -1"));
        assertNull(AgentScaffoldOrder.parse("搭高三格 minecraft:stone 0 0 0 1 3 0"));
        assertNull(AgentScaffoldOrder.parse("搭高三格 minecraft:cobblestone 0 0 0 1 2 0"));
        assertNull(AgentScaffoldOrder.parse("搭高三格 minecraft:cobblestone 0 0 0 1 3 1"));
        assertNull(AgentScaffoldOrder.parse("搭高三格 minecraft:cobblestone 0 0 0 2 3 0"));
        assertNull(AgentScaffoldOrder.parse("搭高三格 minecraft:cobblestone 0 0 0 1 3 0 再搭一格"));
        assertNull(AgentScaffoldOrder.parse("搭高三格 minecraft:cobblestone 100000000 0 0 1 3 0"));
        assertTrue(AgentScaffoldOrder.startsWithCommand("搭高三格 石头 0 0 0"));
    }
}
