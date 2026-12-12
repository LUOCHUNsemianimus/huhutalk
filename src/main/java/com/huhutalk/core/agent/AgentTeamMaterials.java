package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.api.event.MaidWirelessIOEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.huhutalk.core.agent.AgentGoalService.TeamMaterialSlot;
import com.huhutalk.integration.maid.MaidGapAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.items.IItemHandlerModifiable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class AgentTeamMaterials {
    // Backpack slots are nonnegative. Keep the held stack distinct when reserving a source.
    private static final int MAIN_HAND = -1;

    private AgentTeamMaterials() {}

    static boolean farmSupply(String item) {
        return "minecraft:wheat_seeds".equals(item) || AgentFarmPreparation.BUCKET.equals(item)
                || AgentFarmPreparation.WATER_BUCKET.equals(item) || AgentFarmPreparation.WOODEN_HOE.equals(item);
    }

    static int heldFarmSupply(EntityMaid maid, String item) {
        var hand = maid.getMainHandItem();
        return farmSupply(item) && matches(item, hand) ? hand.getCount() : 0;
    }

    static Map<TeamMaterialSlot, Integer> slots(EntityMaid maid, String item, AgentBookOrder.Material material,
                                                int retain, boolean includeBag, String orderGoal) {
        var slots = new LinkedHashMap<TeamMaterialSlot, Integer>();
        if (includeBag && maid.getAvailableBackpackInv() != null) {
            int held = extractable(maid.getHandsInvWrapper(), 0, item, material, heldFarmSupply(maid, item));
            int kept = Math.min(retain, held);
            if (held > kept) slots.put(new TeamMaterialSlot(maid.getUUID(), null, MAIN_HAND), held - kept);
            retain -= kept;
            var bookSlots = material == null ? null : orderGoal == null ? Map.<Integer, Integer>of()
                    : AgentExactBookCargo.materialSlots(maid, orderGoal);
            addSlots(slots, maid.getAvailableBackpackInv(), maid.getUUID(), null, item, material, retain, bookSlots);
        }
        for (var binding : MaidGapAccess.bindings(maid)) {
            if (binding.inventory() instanceof IItemHandlerModifiable inventory) {
                addSlots(slots, inventory, null, binding.chest(), item, material, 0, null);
            }
        }
        return slots;
    }

    private static void addSlots(Map<TeamMaterialSlot, Integer> slots, IItemHandlerModifiable inventory,
                                 UUID backpack, MaidGapAccess.Chest chest, String item,
                                 AgentBookOrder.Material material, int retain, Map<Integer, Integer> bookSlots) {
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (!matches(item, stack) || material != null && !material.matches(stack)) continue;
            int allowed = bookSlots == null ? stack.getCount() : bookSlots.getOrDefault(slot, 0);
            int kept = Math.min(retain, allowed);
            retain -= kept;
            int count = extractable(inventory, slot, item, material, allowed - kept);
            if (count > 0) slots.put(new TeamMaterialSlot(backpack, chest, slot), count);
        }
    }

    static int take(EntityMaid source, EntityMaid target, TeamMaterialSlot key, String item,
                    AgentBookOrder.Material material, int count, int retain, String orderGoal) {
        var destination = target.getAvailableBackpackInv();
        if (destination == null) return 0;
        if (key.backpack() != null) {
            var inventory = source.getAvailableBackpackInv();
            if (source == target || !source.getUUID().equals(key.backpack())
                    || inventory == null) return 0;
            int available = slots(source, item, material, retain, true, orderGoal).getOrDefault(key, 0);
            if (available < count) return 0;
            if (key.slot() == MAIN_HAND) {
                return AgentGoalDelivery.moveReservedSlot(source.getHandsInvWrapper(), destination, 0, item, count);
            }
            if (key.slot() < 0 || key.slot() >= inventory.getSlots()) return 0;
            return move(inventory, destination, key.slot(), item, count, material, source, target, orderGoal);
        }
        if (key.slot() < 0) return 0;
        var binding = binding(source, key);
        var sourceBag = source.getAvailableBackpackInv();
        if (binding == null || sourceBag == null) return 0;
        var bauble = binding.bauble();
        var event = new MaidWirelessIOEvent.ChestToMaid(source, sourceBag, binding.inventory(),
                ItemWirelessIO.getFilterList(bauble),
                ItemWirelessIO.isBlacklist(bauble), com.github.tartaricacid.touhoulittlemaid.util.BytesBooleansConvert
                        .bytes2Booleans(ItemWirelessIO.getSlotConfig(bauble), 38));
        if (MinecraftForge.EVENT_BUS.post(event)) return 0;
        binding = binding(source, key);
        if (binding == null || !(binding.inventory() instanceof IItemHandlerModifiable inventory)
                || key.slot() >= inventory.getSlots()
                || extractable(inventory, key.slot(), item, material, count) < count) return 0;
        return move(inventory, destination, key.slot(), item, count, material, null, target, orderGoal);
    }

    private static int move(IItemHandlerModifiable inventory, IItemHandlerModifiable destination, int slot,
                            String item, int count, AgentBookOrder.Material material,
                            EntityMaid source, EntityMaid target, String orderGoal) {
        if (material == null) return AgentGoalDelivery.moveReservedSlot(inventory, destination, slot, item, count);
        var stack = inventory.getStackInSlot(slot).copy();
        AgentExactBookCargo.capture(target, orderGoal);
        int moved = AgentGoalDelivery.moveReservedSlot(inventory, destination, slot, item, count);
        if (moved > 0 && material.matches(stack)) {
            var transferred = stack.copyWithCount(moved);
            if (source != null) AgentExactBookCargo.debited(source, orderGoal, transferred);
            AgentExactBookCargo.received(target, orderGoal, transferred);
        }
        return moved;
    }

    private static MaidGapAccess.Binding binding(EntityMaid maid, TeamMaterialSlot key) {
        return MaidGapAccess.bindings(maid).stream().filter(value -> value.chest().equals(key.chest()))
                .findFirst().orElse(null);
    }

    private static int extractable(IItemHandlerModifiable inventory, int slot, String item,
                                   AgentBookOrder.Material material, int count) {
        var stack = inventory.getStackInSlot(slot);
        if (count <= 0 || !matches(item, stack) || material != null && !material.matches(stack)) return 0;
        var simulated = inventory.extractItem(slot, count, true);
        return matches(item, simulated) && (material == null || material.matches(simulated)) ? simulated.getCount() : 0;
    }

    private static boolean matches(String item, ItemStack stack) {
        return !stack.isEmpty() && item.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }
}
