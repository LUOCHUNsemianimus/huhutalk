package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Component-specific opening stock and physical book receipts, saved with the maid's inventory. */
public final class AgentExactBookCargo {
    private static final String DATA = "huhutalk_exact_book_cargo";

    private AgentExactBookCargo() {}

    private static String key(String goal) {
        return goal.split("/", 3)[1];
    }

    private static CompoundTag order(EntityMaid maid, String goal) {
        return maid.getPersistentData().getCompound(DATA).getCompound(key(goal));
    }

    static void capture(EntityMaid maid, String goal) {
        var orders = maid.getPersistentData().getCompound(DATA);
        if (orders.contains(key(goal))) return;
        var bag = maid.getAvailableBackpackInv();
        var baseline = new ListTag();
        for (int slot = 0; slot < bag.getSlots(); slot++) saveBook(maid, baseline, bag.getStackInSlot(slot));
        for (var slot : EquipmentSlot.values()) saveBook(maid, baseline, maid.getItemBySlot(slot));
        var record = new CompoundTag();
        record.put("baseline", baseline);
        orders.put(key(goal), record);
        maid.getPersistentData().put(DATA, orders);
    }

    private static void saveBook(EntityMaid maid, ListTag list, ItemStack stack) {
        if (stack.is(Items.ENCHANTED_BOOK)) list.add(stack.save(maid.registryAccess()));
    }

    private static List<ItemStack> load(EntityMaid maid, CompoundTag order, String name) {
        var saved = order.getList(name, Tag.TAG_COMPOUND);
        var stacks = new ArrayList<ItemStack>();
        for (int index = 0; index < saved.size(); index++) {
            stacks.add(ItemStack.parseOptional(maid.registryAccess(), saved.getCompound(index)));
        }
        return stacks;
    }

    static List<ItemStack> materials(EntityMaid maid, String goal) {
        var bag = maid.getAvailableBackpackInv();
        return materialSlots(maid, goal).entrySet().stream()
                .map(entry -> bag.getStackInSlot(entry.getKey()).copyWithCount(entry.getValue())).toList();
    }

    static List<ItemStack> committed(EntityMaid maid, String goal) {
        return load(maid, order(maid, goal), "received");
    }

    static Map<Integer, Integer> materialSlots(EntityMaid maid, String goal) {
        var bag = maid.getAvailableBackpackInv();
        var record = order(maid, goal);
        if (bag == null || !record.contains("baseline")) return Map.of();
        var baseline = load(maid, record, "baseline");
        var receipts = load(maid, record, "received");
        var materials = new LinkedHashMap<Integer, Integer>();
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            var held = bag.getStackInSlot(slot);
            if (!held.is(Items.ENCHANTED_BOOK)) continue;
            int protectedCount = remove(baseline, held, held.getCount());
            int available = remove(receipts, held, held.getCount() - protectedCount);
            if (available > 0) materials.put(slot, available);
        }
        return materials;
    }

    public static void received(EntityMaid maid, String goal, ItemStack stack) {
        var record = order(maid, goal);
        if (!record.contains("baseline") || !stack.is(Items.ENCHANTED_BOOK)) return;
        var receipts = record.getList("received", Tag.TAG_COMPOUND);
        saveBook(maid, receipts, stack);
        record.put("received", receipts);
    }

    public static void debited(EntityMaid maid, String goal, ItemStack stack) {
        var record = order(maid, goal);
        var receipts = load(maid, record, "received");
        remove(receipts, stack, stack.getCount());
        var updated = new ListTag();
        receipts.forEach(receipt -> saveBook(maid, updated, receipt));
        record.put("received", updated);
    }

    public static Map<Integer, Integer> slots(EntityMaid maid, String goal,
                                              AgentGoalProgress.Requirement requirement) {
        var record = order(maid, goal);
        var bag = maid.getAvailableBackpackInv();
        var slots = new LinkedHashMap<Integer, Integer>();
        if (bag == null || !record.contains("baseline")) return slots;
        var baseline = load(maid, record, "baseline");
        var receipts = load(maid, record, "received");
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            var held = bag.getStackInSlot(slot);
            if (!requirement.matches(held)) continue;
            int protectedCount = remove(baseline, held, held.getCount());
            int available = remove(receipts, held, held.getCount() - protectedCount);
            if (available > 0) slots.put(slot, available);
        }
        return slots;
    }

    static int available(EntityMaid maid, String goal, AgentGoalProgress.Requirement requirement) {
        return slots(maid, goal, requirement).values().stream().mapToInt(Integer::intValue).sum();
    }

    public static int available(net.minecraft.world.entity.Entity entity, String goal,
                                String item, Map<String, Integer> enchantments) {
        return entity instanceof EntityMaid maid
                ? available(maid, goal, new AgentGoalProgress.Requirement(item, 1, enchantments)) : 0;
    }

    private static int remove(List<ItemStack> stacks, ItemStack sample, int count) {
        int remaining = count;
        for (var stack : stacks) {
            if (remaining == 0) break;
            if (!ItemStack.isSameItemSameComponents(stack, sample)) continue;
            int removed = Math.min(remaining, stack.getCount());
            stack.shrink(removed);
            remaining -= removed;
        }
        return count - remaining;
    }
}
