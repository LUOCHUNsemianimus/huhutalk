package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;

/** Physical pickaxe eligibility shared by gathering, stairs and observation. */
final class AgentPickaxeReserve {
    private AgentPickaxeReserve() {}

    static int remaining(ItemStack stack) {
        return stack.isDamageableItem() ? Math.max(0, stack.getMaxDamage() - stack.getDamageValue()) : Integer.MAX_VALUE;
    }

    static boolean ready(ItemStack stack, int breaks, BlockState... states) {
        if (stack.isEmpty() || !stack.is(ItemTags.PICKAXES) || remaining(stack) <= breaks) return false;
        for (BlockState state : states) {
            if (state == null || !state.is(BlockTags.MINEABLE_WITH_PICKAXE) || (state.requiresCorrectToolForDrops() && !stack.isCorrectToolForDrops(state))) return false;
        }
        return true;
    }

    // Stair targets have already passed the natural-material guard; dirt and grass
    // need not carry the pickaxe-mineable tag.
    static boolean stairReady(ItemStack stack, int breaks, BlockState... states) {
        if (stack.isEmpty() || !stack.is(ItemTags.PICKAXES) || remaining(stack) <= breaks) return false;
        for (BlockState state : states) {
            if (state == null || (state.requiresCorrectToolForDrops() && !stack.isCorrectToolForDrops(state))) return false;
        }
        return true;
    }

    static int findStair(IItemHandler inventory, int breaks, BlockState... states) {
        if (inventory == null) return -1;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            if (stairReady(inventory.extractItem(slot, 1, true), breaks, states)) return slot;
        }
        return -1;
    }

    static boolean suitable(ItemStack stack, BlockState state) {
        return !stack.isEmpty() && stack.is(ItemTags.PICKAXES)
                && state.is(BlockTags.MINEABLE_WITH_PICKAXE)
                && (!state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state));
    }

    static boolean hasSuitable(ItemStack main, IItemHandler inventory, BlockState state) {
        if (suitable(main, state)) return true;
        if (inventory != null) for (int slot = 0; slot < inventory.getSlots(); slot++)
            if (suitable(inventory.extractItem(slot, 1, true), state)) return true;
        return false;
    }

    static int find(IItemHandler inventory, int breaks, BlockState... states) {
        if (inventory == null) return -1;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            if (ready(inventory.extractItem(slot, 1, true), breaks, states)) return slot;
        }
        return -1;
    }

    // -1 keeps the current tool, -2 means no pick can make the cut within the reserve.
    static int clearanceSlot(ItemStack held, IItemHandler inventory, BlockState cut, BlockState reservedOre) {
        int best = clearanceRank(held, cut, reservedOre);
        int slot = best == Integer.MAX_VALUE ? -2 : -1;
        for (int i = 0; inventory != null && i < inventory.getSlots(); i++) {
            int rank = clearanceRank(inventory.extractItem(i, 1, true), cut, reservedOre);
            if (rank < best) {
                best = rank;
                slot = i;
            }
        }
        return slot;
    }

    private static int clearanceRank(ItemStack stack, BlockState cut, BlockState reservedOre) {
        int reserve = reservedOre != null && suitable(stack, reservedOre) ? 1 : 0;
        if (!ready(stack, reserve, cut)) return Integer.MAX_VALUE;
        if (suitable(stack, Blocks.OBSIDIAN.defaultBlockState())) return 3;
        if (suitable(stack, Blocks.DIAMOND_ORE.defaultBlockState())) return 2;
        return suitable(stack, Blocks.IRON_ORE.defaultBlockState()) ? 1 : 0;
    }

    static String observation(ServerLevel level, EntityMaid maid, AgentFirstIngotOptions.Result options, int remainingBreaks) {
        StringBuilder out = new StringBuilder("{\"main_hand\":");
        if (maid.getMainHandItem().is(ItemTags.PICKAXES)) append(out, maid.getMainHandItem(), -1);
        else out.append("null");
        out.append(",\"backpack\":[");
        IItemHandler inventory = maid.getAvailableBackpackInv();
        boolean first = true;
        if (inventory != null) for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.extractItem(slot, 1, true);
            if (stack.isEmpty() || !stack.is(ItemTags.PICKAXES)) continue;
            if (!first) out.append(',');
            append(out, stack, slot);
            first = false;
        }
        out.append("],\"backpack_available\":").append(inventory != null)
                .append(",\"table_available\":").append(AgentCraftAction.hasCraftingTable(level, maid))
                .append(",\"recipe_materials\":{");
        String[] recipes = {"wooden_pickaxe", "stone_pickaxe"};
        for (int i = 0; i < recipes.length; i++) {
            if (i > 0) out.append(',');
            var holder = level.getRecipeManager().byKey(ResourceLocation.withDefaultNamespace(recipes[i])).orElse(null);
            out.append('\"').append(recipes[i]).append("\":");
            if (inventory == null || holder == null || !(holder.value() instanceof CraftingRecipe recipe)) out.append("null");
            else out.append(AgentCraftAction.canCraft(level, inventory, recipe, true));
        }
        out.append("},\"stair_estimate\":");
        var stair = options.options().stream().filter(option -> "prospect_stairs".equals(option.action())).findFirst();
        if (stair.isEmpty()) out.append("null");
        else {
            int steps = com.google.gson.JsonParser.parseString(stair.get().json()).getAsJsonObject().get("steps").getAsInt();
            out.append("{\"recommended_steps\":").append(steps)
                    .append(",\"remaining_break_budget\":").append(remainingBreaks)
                    .append(",\"max_planned_breaks\":").append(Math.min(remainingBreaks, 2 * steps)).append('}');
        }
        return out.append(",\"estimate_semantics\":\"remaining is durability, null means non-damageable; planned stair breaks are at most two per recommended step capped by remaining break budget; estimates only, actual blocks are checked\"}").toString();
    }

    private static void append(StringBuilder out, ItemStack stack, int slot) {
        out.append("{\"slot\":").append(slot).append(",\"id\":\"")
                .append(AgentGoalJson.escape(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()))
                .append("\",\"remaining\":").append(stack.isDamageableItem() ? Integer.toString(remaining(stack)) : "null")
                .append(",\"stone\":").append(ready(stack, 1, Blocks.STONE.defaultBlockState()))
                .append(",\"iron_ore\":").append(ready(stack, 1, Blocks.IRON_ORE.defaultBlockState())).append('}');
    }
}
