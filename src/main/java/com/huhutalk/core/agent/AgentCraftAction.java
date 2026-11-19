package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * 首铁所需的生产动作：按真实配方合成，以及用 TLM 真实放置工作台/熔炉。
 *
 * <p>合成从 {@link ServerLevel#getRecipeManager()} 按 id 取真实配方，用女仆普通背包构建
 * {@link CraftingInput} 并再次 {@code matches} 验证；投入、结果和容器余料都先做空间模拟，
 * 空间不足时不消耗任何物品。三格配方要求附近真实、已加载的工作台；二格配方直接使用
 * 原版随身合成网格。放置只允许工作台/熔炉，先用 {@link EntityMaid#canPlaceBlock} 复核
 * 目标可替换，再从真实背包槽取出一份交给 TLM {@link EntityMaid#placeItemBlock}。</p>
 */
final class AgentCraftAction {

    /** 观察中最多展示的当前可合成配方数。 */
    static final int MAX_CRAFTABLE = 12;
    /** 稳定定位启动配方。输入、匹配条件和结果仍从服务端当前配方数据读取。 */
    private static final List<String> STARTER_RECIPES = List.of(
            "stick", "crafting_table", "wooden_pickaxe", "stone_pickaxe", "furnace",
            "oak_planks", "spruce_planks", "birch_planks", "jungle_planks", "acacia_planks",
            "dark_oak_planks", "mangrove_planks", "cherry_planks", "bamboo_planks",
            "crimson_planks", "warped_planks");
    /** 工作台搜索半径（格）。 */
    private static final int TABLE_RADIUS = 3;

    private AgentCraftAction() {
    }

    record Outcome(boolean ok, String reason, String json) {

        static Outcome fail(String reason, String goalId) {
            return new Outcome(false, reason, AgentGoalJson.error(reason, goalId));
        }

        static Outcome success(String json) {
            return new Outcome(true, "", json);
        }
    }

    /** 一次合成已经过模拟的背包变更计划。 */
    private record Plan(CraftingInput input, List<Integer> takeSlots) {
    }

    /** 向指定槽位放入固定数量；由空间模拟生成，实际提交使用相同顺序。 */
    private record Placement(int slot, ItemStack stack, int count) {
    }

    private record Crafted(int slot, ItemStack stack) {
    }

    /** 读取女仆普通背包；不读取玩家、隙间箱或创造物品栏。 */
    static IItemHandler backpack(EntityMaid maid) {
        Object maybe = maid.getAvailableBackpackInv();
        return maybe instanceof IItemHandler handler ? handler : null;
    }

    /** 当前附近是否有一个真实、已加载且在触及范围内的工作台。 */
    static boolean hasCraftingTable(ServerLevel level, EntityMaid maid) {
        BlockPos origin = maid.blockPosition();
        for (int dx = -TABLE_RADIUS; dx <= TABLE_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -TABLE_RADIUS; dz <= TABLE_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (maid.blockPosition().distSqr(pos) > AgentResourceAction.MAX_REACH
                            * AgentResourceAction.MAX_REACH) {
                        continue;
                    }
                    if (!level.hasChunkAt(pos)) {
                        continue;
                    }
                    if (level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)
                            && AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), pos)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 按命名原版配方合成一次。只接受真实合成配方；结果、余料与投入在同一个背包内一致
     * 变更，任何空间或匹配失败都在消耗前返回。
     */
    static Outcome craft(ServerLevel level, EntityMaid maid, AgentGoal goal, String recipeId) {
        if (recipeId == null || recipeId.isBlank()) {
            return Outcome.fail("recipe_id_required", goal.id());
        }
        ResourceLocation id = ResourceLocation.tryParse(recipeId.trim());
        if (id == null) {
            return Outcome.fail("invalid_recipe_id", goal.id());
        }
        java.util.Optional<RecipeHolder<?>> holder = level.getRecipeManager().byKey(id);
        if (holder.isEmpty()) {
            return Outcome.fail("recipe_not_found", goal.id());
        }
        if (!(holder.get().value() instanceof CraftingRecipe recipe)) {
            return Outcome.fail("not_a_crafting_recipe", goal.id());
        }
        boolean needsTable = needsTable(recipe);
        if (needsTable && !hasCraftingTable(level, maid)) {
            return Outcome.fail("crafting_table_required", goal.id());
        }
        IItemHandler handler = backpack(maid);
        if (handler == null) {
            return Outcome.fail("backpack_unavailable", goal.id());
        }

        Plan plan = plan(handler, recipe);
        if (plan == null) {
            return Outcome.fail("missing_ingredients", goal.id());
        }
        if (!recipe.matches(plan.input(), level)) {
            return Outcome.fail("recipe_mismatch", goal.id());
        }
        ItemStack result = recipe.assemble(plan.input(), level.registryAccess());
        if (result.isEmpty()) {
            return Outcome.fail("empty_recipe_result", goal.id());
        }
        List<ItemStack> leftovers = recipe.getRemainingItems(plan.input());

        List<ItemStack> toInsert = new ArrayList<>();
        toInsert.add(result.copy());
        for (ItemStack leftover : leftovers) {
            if (!leftover.isEmpty()) {
                toInsert.add(leftover.copy());
            }
        }
        List<Placement> placements = simulateInsert(handler, plan.takeSlots(), toInsert);
        if (placements == null) {
            return Outcome.fail("no_space_for_result", goal.id());
        }

        int resultBefore = countItem(handler, result.getItem());
        List<Crafted> taken = new ArrayList<>();
        for (int slot : plan.takeSlots()) {
            ItemStack stack = handler.extractItem(slot, 1, false);
            if (stack.isEmpty()) {
                restore(handler, taken);
                return Outcome.fail("inventory_changed", goal.id());
            }
            taken.add(new Crafted(slot, stack));
        }
        List<Placement> applied = new ArrayList<>();
        for (Placement placement : placements) {
            ItemStack piece = placement.stack().copyWithCount(placement.count());
            ItemStack remainder = handler.insertItem(placement.slot(), piece, false);
            if (!remainder.isEmpty()) {
                rollback(handler, applied, taken);
                return Outcome.fail("craft_commit_failed", goal.id());
            }
            applied.add(placement);
        }

        int resultAfter = countItem(handler, result.getItem());
        String resultId = BuiltInRegistries.ITEM.getKey(result.getItem()).toString();
        StringBuilder json = new StringBuilder(768);
        json.append("{\"ok\":true,\"status\":\"crafted\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goal.id()))
                .append("\",\"recipe\":\"").append(AgentGoalJson.escape(id.toString()))
                .append("\",\"needs_table\":").append(needsTable)
                .append(",\"crafting_table_used\":").append(needsTable)
                .append(",\"result\":{\"id\":\"").append(AgentGoalJson.escape(resultId))
                .append("\",\"count\":").append(result.getCount())
                .append("},\"inventory_before\":").append(resultBefore)
                .append(",\"inventory_after\":").append(resultAfter)
                .append(",\"net_gain\":").append(Math.max(0, resultAfter - resultBefore))
                .append(",\"consumed\":[");
        for (int i = 0; i < taken.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            Crafted craft = taken.get(i);
            json.append("{\"slot\":").append(craft.slot()).append(",\"item\":\"")
                    .append(AgentGoalJson.escape(BuiltInRegistries.ITEM.getKey(
                            craft.stack().getItem()).toString()))
                    .append("\",\"count\":").append(craft.stack().getCount()).append('}');
        }
        json.append("],\"remaining\":[");
        boolean firstRemaining = true;
        for (ItemStack leftover : leftovers) {
            if (leftover.isEmpty()) {
                continue;
            }
            if (!firstRemaining) {
                json.append(',');
            }
            firstRemaining = false;
            json.append("{\"id\":\"").append(AgentGoalJson.escape(
                            BuiltInRegistries.ITEM.getKey(leftover.getItem()).toString()))
                    .append("\",\"count\":").append(leftover.getCount()).append('}');
        }
        json.append("],\"semantics\":\"one real crafting recipe matched the maid backpack grid; ")
                .append("ingredients were removed and the assembled result plus any container ")
                .append("leftovers were inserted in the same call\"}");
        return Outcome.success(json.toString());
    }

    /**
     * 放置一个真实工作台或熔炉。只接受首铁所需两种方块；从真实背包槽扣除一份，失败时
     * 恢复该物品。TLM placeItemBlock 直接调用 BlockItem.place，因此先复核保护/可替换目标。
     */
    static Outcome place(ServerLevel level, EntityMaid maid, AgentGoal goal,
                         String itemId, int x, int y, int z) {
        if (itemId == null || itemId.isBlank()) {
            return Outcome.fail("item_id_required", goal.id());
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId.trim());
        if (id == null) {
            return Outcome.fail("invalid_item_id", goal.id());
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        if (item != Items.CRAFTING_TABLE && item != Items.FURNACE) {
            return Outcome.fail("item_not_placeable", goal.id());
        }
        BlockPos target = new BlockPos(x, y, z);
        if (!level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)) {
            return Outcome.fail("target_out_of_bounds", goal.id());
        }
        if (!level.hasChunkAt(target)) {
            return Outcome.fail("target_chunk_unloaded", goal.id());
        }
        if (maid.getEyePosition().distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D,
                target.getZ() + 0.5D) > AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH) {
            return Outcome.fail("target_too_far", goal.id());
        }
        if (!level.getBlockState(target).isAir()) {
            return Outcome.fail("target_not_empty", goal.id());
        }
        if (!AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target)) {
            return Outcome.fail("target_not_visible", goal.id());
        }
        if (!maid.canPlaceBlock(target)) {
            return Outcome.fail("place_not_permitted", goal.id());
        }
        IItemHandler handler = backpack(maid);
        if (handler == null) {
            return Outcome.fail("backpack_unavailable", goal.id());
        }
        int slot = AgentResourceAction.findItemSlot(handler, id);
        if (slot < 0) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }
        ItemStack taken = handler.extractItem(slot, 1, false);
        if (taken.isEmpty()) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }
        boolean placed = maid.placeItemBlock(target, taken);
        if (!placed || !level.getBlockState(target).is(((net.minecraft.world.item.BlockItem) item).getBlock())) {
            // 放置失败时把取出的那一份放回原槽，不消耗物品。
            handler.insertItem(slot, taken.copy(), false);
            return Outcome.fail("placement_failed", goal.id());
        }
        BlockState after = level.getBlockState(target);
        String blockId = BuiltInRegistries.BLOCK.getKey(after.getBlock()).toString();
        StringBuilder json = new StringBuilder(512);
        json.append("{\"ok\":true,\"status\":\"placed\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goal.id()))
                .append("\",\"item\":\"").append(AgentGoalJson.escape(id.toString()))
                .append("\",\"position\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ())
                .append("},\"block\":\"").append(AgentGoalJson.escape(blockId))
                .append("\",\"source\":{\"container\":\"maid_backpack\",\"slot\":").append(slot)
                .append("},\"semantics\":\"one real backpack item was consumed and TLM placed the ")
                .append("block after its canPlaceBlock protection check\"}");
        return Outcome.success(json.toString());
    }

    /** 当前背包能真实合成、且属于首铁白名单的配方；只读，不消耗物品。 */
    static void appendCraftable(StringBuilder json, ServerLevel level, EntityMaid maid,
                                java.util.TreeSet<String> unknown) {
        IItemHandler handler = backpack(maid);
        if (handler == null) {
            json.append(",\"craftable\":\"unknown\"");
            unknown.add("craftable");
            return;
        }
        boolean tableAvailable = hasCraftingTable(level, maid);
        List<Entry> entries = new ArrayList<>();
        for (String path : STARTER_RECIPES) {
            ResourceLocation id = ResourceLocation.withDefaultNamespace(path);
            RecipeHolder<?> holder = level.getRecipeManager().byKey(id).orElse(null);
            if (holder == null || !(holder.value() instanceof CraftingRecipe recipe)) {
                continue;
            }
            ItemStack result = recipe.getResultItem(level.registryAccess());
            if (result.isEmpty() || !relevantResult(result)) {
                continue;
            }
            Plan plan = plan(handler, recipe);
            if (plan == null || !recipe.matches(plan.input(), level)) {
                continue;
            }
            entries.add(new Entry(holder.id().toString(),
                    BuiltInRegistries.ITEM.getKey(result.getItem()).toString(),
                    result.getCount(), needsTable(recipe)));
        }
        boolean truncated = entries.size() > MAX_CRAFTABLE;
        if (truncated) {
            unknown.add("craftable.more_recipes");
        }
        json.append(",\"craftable\":{\"max_entries\":").append(MAX_CRAFTABLE)
                .append(",\"table_available\":").append(tableAvailable)
                .append(",\"truncated\":").append(truncated)
                .append(",\"recipes\":[");
        int limit = Math.min(entries.size(), MAX_CRAFTABLE);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                json.append(',');
            }
            Entry entry = entries.get(i);
            json.append("{\"recipe\":\"").append(AgentGoalJson.escape(entry.recipe()))
                    .append("\",\"result\":\"").append(AgentGoalJson.escape(entry.result()))
                    .append("\",\"count\":").append(entry.count())
                    .append(",\"needs_table\":").append(entry.needsTable()).append('}');
        }
        json.append("],\"semantics\":\"real recipe-manager crafting recipes currently matching the ")
                .append("maid backpack, restricted to first-ingot planks/sticks/table/pickaxes/")
                .append("furnace; ingredients are not yet consumed\"}");
    }

    private record Entry(String recipe, String result, int count, boolean needsTable) {
    }

    private static boolean relevantResult(ItemStack result) {
        return result.is(ItemTags.PLANKS)
                || result.is(Items.STICK)
                || result.is(Items.CRAFTING_TABLE)
                || result.is(Items.WOODEN_PICKAXE)
                || result.is(Items.STONE_PICKAXE)
                || result.is(Items.FURNACE);
    }

    /** 三格配方需要工作台；二格形状与四件以内无序配方可用随身网格。 */
    private static boolean needsTable(Recipe<?> recipe) {
        if (recipe instanceof ShapedRecipe shaped) {
            return shaped.getWidth() > 2 || shaped.getHeight() > 2;
        }
        if (recipe instanceof ShapelessRecipe shapeless) {
            return shapeless.getIngredients().size() > 4;
        }
        return true;
    }

    /**
     * 用背包真实物品按配方顺序构建输入网格。每个 Ingredient 只消耗一件；同一槽位可被
     * 多次使用，但总消耗不超过实际数量。失败返回 null，不修改背包。
     */
    private static Plan plan(IItemHandler handler, CraftingRecipe recipe) {
        int width;
        int height;
        if (recipe instanceof ShapedRecipe shaped) {
            width = shaped.getWidth();
            height = shaped.getHeight();
        } else {
            width = 3;
            height = 3;
        }
        List<Ingredient> ingredients = recipe.getIngredients();
        List<ItemStack> grid = new ArrayList<>();
        for (int i = 0; i < width * height; i++) {
            grid.add(ItemStack.EMPTY);
        }
        int[] used = new int[handler.getSlots()];
        List<Integer> takeSlots = new ArrayList<>();
        for (int i = 0; i < ingredients.size() && i < grid.size(); i++) {
            Ingredient ingredient = ingredients.get(i);
            if (ingredient.isEmpty()) {
                continue;
            }
            int matched = -1;
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty() || used[slot] >= stack.getCount()
                        || !ingredient.test(stack)) {
                    continue;
                }
                matched = slot;
                break;
            }
            if (matched < 0) {
                return null;
            }
            used[matched]++;
            takeSlots.add(matched);
            grid.set(i, handler.getStackInSlot(matched).copyWithCount(1));
        }
        if (takeSlots.isEmpty()) {
            return null;
        }
        return new Plan(CraftingInput.of(width, height, grid), takeSlots);
    }

    /**
     * 在背包快照上模拟扣除投入并放入结果/余料，返回可实际提交的槽位计划。
     * 任一条目放不下时返回 null，调用方不消耗任何物品。
     */
    private static List<Placement> simulateInsert(IItemHandler handler, List<Integer> takeSlots,
                                                  List<ItemStack> toInsert) {
        int slots = handler.getSlots();
        ItemStack[] stacks = new ItemStack[slots];
        int[] limits = new int[slots];
        for (int slot = 0; slot < slots; slot++) {
            stacks[slot] = handler.getStackInSlot(slot).copy();
            limits[slot] = handler.getSlotLimit(slot);
        }
        for (int slot : takeSlots) {
            if (stacks[slot].isEmpty()) {
                return null;
            }
            stacks[slot].shrink(1);
        }
        List<Placement> placements = new ArrayList<>();
        for (ItemStack stack : toInsert) {
            ItemStack remaining = stack.copy();
            for (int pass = 0; pass < 2 && !remaining.isEmpty(); pass++) {
                for (int slot = 0; slot < slots && !remaining.isEmpty(); slot++) {
                    if (pass == 0) {
                        if (stacks[slot].isEmpty()
                                || !ItemStack.isSameItemSameComponents(stacks[slot], remaining)) {
                            continue;
                        }
                    } else if (!stacks[slot].isEmpty()) {
                        continue;
                    }
                    int cap = Math.min(limits[slot], remaining.getMaxStackSize());
                    int room = cap - stacks[slot].getCount();
                    if (room <= 0) {
                        continue;
                    }
                    int move = Math.min(room, remaining.getCount());
                    if (stacks[slot].isEmpty()) {
                        stacks[slot] = remaining.copyWithCount(move);
                    } else {
                        stacks[slot].grow(move);
                    }
                    remaining.shrink(move);
                    placements.add(new Placement(slot, stack.copy(), move));
                }
            }
            if (!remaining.isEmpty()) {
                return null;
            }
        }
        return placements;
    }

    private static void rollback(IItemHandler handler, List<Placement> applied,
                                 List<Crafted> taken) {
        for (Placement placement : applied) {
            handler.extractItem(placement.slot(), placement.count(), false);
        }
        restore(handler, taken);
    }

    private static void restore(IItemHandler handler, List<Crafted> taken) {
        for (int i = taken.size() - 1; i >= 0; i--) {
            Crafted craft = taken.get(i);
            handler.insertItem(craft.slot(), craft.stack().copy(), false);
        }
    }

    private static int countItem(IItemHandler handler, Item item) {
        int total = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && stack.getItem() == item) {
                total += stack.getCount();
            }
        }
        return total;
    }
}
