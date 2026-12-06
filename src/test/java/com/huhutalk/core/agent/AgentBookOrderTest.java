package com.huhutalk.core.agent;

import net.minecraft.nbt.CompoundTag;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class AgentBookOrderTest {
    @Test
    public void plainBookKeepsItemAndCountContract() {
        assertEquals(List.of(new AgentGoalProgress.Requirement(AgentBookOrder.ITEM, 1)),
                AgentGoalProgress.freeze("请准备一本附魔书").requirements());
        assertEquals(Map.of(), AgentBookOrder.loadLevels(new CompoundTag()));
    }

    @Test
    public void storedEnchantmentsRoundTripAsImmutableRegistryIds() {
        var levels = Map.of("minecraft:unbreaking", 3, "minecraft:sharpness", 5);
        var requirement = new AgentGoalProgress.Requirement(AgentBookOrder.ITEM, 1, levels);
        var tag = new CompoundTag();
        AgentBookOrder.saveLevels(tag, requirement.storedEnchantments());
        var restored = new AgentGoalProgress.Requirement(AgentBookOrder.ITEM, 1, AgentBookOrder.loadLevels(tag));
        assertEquals(requirement, restored);
        assertEquals(List.of("minecraft:sharpness", "minecraft:unbreaking"),
                List.copyOf(restored.storedEnchantments().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> restored.storedEnchantments().clear());
    }

    @Test
    public void malformedConstraintsCannotLoadAsPlainBooks() {
        var tag = new CompoundTag();
        tag.putString("stored_enchantments", "invalid");
        assertThrows(IllegalArgumentException.class, () -> AgentBookOrder.loadLevels(tag));
        assertThrows(IllegalArgumentException.class,
                () -> new AgentGoalProgress.Requirement("minecraft:book", 1, Map.of("minecraft:sharpness", 5)));
    }
}
