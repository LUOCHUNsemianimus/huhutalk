package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 首铁所需的生产动作：按真实配方合成，以及用 TLM 真实放置工作台/熔炉。
 *
 * <p>合成从 {@link ServerLevel#getRecipeManager()} 按 id 取真实配方，用女仆普通背包构建
 * {@link CraftingContainer} 并再次 {@code matches} 验证；投入、结果和容器余料都先做空间模拟，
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
    /** 观测中最多给出的放置候选数；执行仍按动作当时逐项复核。 */
    static final int MAX_PLACE_CANDIDATES = 3;
    /** 候选只在本卡触及范围附近的有限盒内抽样，不扫描全服。 */
    private static final int PLACE_SCAN_RADIUS = 3;
    /** 同一列内优先脚部高度，再向相邻上下层搜索。 */
    private static final int[] PLACE_VERTICAL_OFFSETS = {0, 1, -1, 2, -2};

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
    private static final AbstractContainerMenu RECIPE_INPUT_MENU = new AbstractContainerMenu(null, -1) {
        @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }
        @Override public boolean stillValid(Player player) { return false; }
    };

    static CraftingContainer craftingInput(int width, int height, List<ItemStack> grid) {
        var inputs = NonNullList.withSize(width * height, ItemStack.EMPTY);
        for (int slot = 0; slot < grid.size(); slot++) inputs.set(slot, grid.get(slot));
        return new TransientCraftingContainer(RECIPE_INPUT_MENU, width, height, inputs);
    }

    private record Plan(CraftingContainer input, List<Integer> takeSlots) {
    }

    /** 向指定槽位放入固定数量；由空间模拟生成，实际提交使用相同顺序。 */
    private record Placement(int slot, ItemStack stack, int count) {
    }

    private record Crafted(int slot, ItemStack stack) {
    }

    /** 一个已通过真实放置校验的候选；supported 仅用于排序，不是放置前提。 */
    record PlaceCandidate(BlockPos pos, boolean supported) {
    }

    /** 读取女仆普通背包；不读取玩家、隙间箱或创造物品栏。 */
    static IItemHandler backpack(EntityMaid maid) {
        Object maybe = maid.getAvailableBackpackInv();
        return maybe instanceof IItemHandler handler ? handler : null;
    }

    /** 当前附近是否有一个真实、已加载且在触及范围内的工作台。 */
    static boolean hasCraftingTable(ServerLevel level, EntityMaid maid) {
        return nearbyCraftingTable(level, maid, pos -> true) != null;
    }

    static BlockPos nearbyCraftingTable(ServerLevel level, EntityMaid maid,
                                       java.util.function.Predicate<BlockPos> permitted) {
        BlockPos origin = maid.blockPosition();
        for (int dx = -TABLE_RADIUS; dx <= TABLE_RADIUS; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -TABLE_RADIUS; dz <= TABLE_RADIUS; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (maid.blockPosition().distSqr(pos) > AgentResourceAction.MAX_REACH
                            * AgentResourceAction.MAX_REACH) {
                        continue;
                    }
                    if (hasCraftingTableAt(level, maid, pos) && permitted.test(pos)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** 提交时绑定的那一张工作台是否仍是已加载、可见且在真实触及内的真实方块。 */
    static boolean hasCraftingTableAt(ServerLevel level, EntityMaid maid, BlockPos target) {
        if (level == null || maid == null || target == null
                || !level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)
                || !level.hasChunkAt(target)
                || !level.getBlockState(target).is(Blocks.CRAFTING_TABLE)) {
            return false;
        }
        return maid.getEyePosition().distanceToSqr(target.getCenter())
                <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                && AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target);
    }

    /**
     * 观察与首铁前置共用的可制作判断：工作台门槛、同一真实 {@link #plan} 和
     * {@link CraftingRecipe#matches} 语义。只读背包，不消耗物品。
     */
    static boolean canCraft(ServerLevel level, IItemHandler handler, CraftingRecipe recipe,
                            boolean tableAvailable) {
        if (level == null || handler == null || recipe == null) {
            return false;
        }
        if (needsTable(recipe) && !tableAvailable) {
            return false;
        }
        Plan plan = plan(handler, recipe);
        return plan != null && recipe.matches(plan.input(), level);
    }

    /** The same inputs, result and remainders used by the actual crafting transaction. */
    static Map<String, Integer> stockChange(ServerLevel level, IItemHandler handler, CraftingRecipe recipe) {
        Plan plan = plan(handler, recipe);
        if (plan == null || !recipe.matches(plan.input(), level)) return Map.of();
        ItemStack result = recipe.assemble(plan.input(), level.registryAccess());
        if (result.isEmpty()) return Map.of();
        var change = new java.util.HashMap<String, Integer>();
        for (int slot : plan.takeSlots()) change.merge(itemId(handler.getStackInSlot(slot)), -1, Integer::sum);
        for (ItemStack remainder : recipe.getRemainingItems(plan.input())) {
            if (!remainder.isEmpty()) change.merge(itemId(remainder), remainder.getCount(), Integer::sum);
        }
        change.merge(itemId(result), result.getCount(), Integer::sum);
        return change;
    }

    /**
     * 按命名原版配方合成一次。只接受真实合成配方；结果、余料与投入在同一个背包内一致
     * 变更，任何空间或匹配失败都在消耗前返回。
     */
    static Outcome craft(ServerLevel level, EntityMaid maid, AgentGoal goal, String recipeId) {
        return craft(level, maid, goal, recipeId, null);
    }

    /**
     * 到达交互入口使用：3x3 配方必须使用提交时绑定的那一张真实工作台，不能换成附近
     * 另一张台。配方、原料和提交语义仍与普通 craft 完全相同。
     */
    static Outcome craftAt(ServerLevel level, EntityMaid maid, AgentGoal goal, String recipeId,
                          BlockPos requiredTable) {
        return craft(level, maid, goal, recipeId, requiredTable);
    }

    private static Outcome craft(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                 String recipeId, BlockPos requiredTable) {
        if (recipeId == null || recipeId.isBlank()) {
            return Outcome.fail("recipe_id_required", goal.id());
        }
        ResourceLocation id = ResourceLocation.tryParse(recipeId.trim());
        if (id == null) {
            return Outcome.fail("invalid_recipe_id", goal.id());
        }
        var holder = level.getRecipeManager().byKey(id);
        if (holder.isEmpty()) {
            return Outcome.fail("recipe_not_found", goal.id());
        }
        if (!(holder.get() instanceof CraftingRecipe recipe)) {
            return Outcome.fail("not_a_crafting_recipe", goal.id());
        }
        boolean needsTable = needsTable(recipe);
        if (needsTable && (requiredTable != null
                ? !hasCraftingTableAt(level, maid, requiredTable)
                : !hasCraftingTable(level, maid))) {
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
        var inputStockBefore = new java.util.LinkedHashMap<String, Integer>();
        for (int slot : plan.takeSlots()) {
            var input = handler.getStackInSlot(slot);
            inputStockBefore.computeIfAbsent(itemId(input), ignored -> countItem(handler, input.getItem()));
        }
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
        json.append("],\"input_stock_before\":{");
        boolean firstInput = true;
        for (var entry : inputStockBefore.entrySet()) {
            if (!firstInput) json.append(',');
            firstInput = false;
            json.append('"').append(AgentGoalJson.escape(entry.getKey())).append("\":").append(entry.getValue());
        }
        json.append("},\"remaining\":[");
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
        return place(level, maid, goal, itemId, new BlockPos(x, y, z), false);
    }

    static Outcome placeBasic(ServerLevel level, EntityMaid maid, AgentGoal goal,
                              String itemId, BlockPos target) {
        return place(level, maid, goal, itemId, target, true);
    }

    private static Outcome place(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                 String itemId, BlockPos target, boolean basic) {
        if (itemId == null || itemId.isBlank()) {
            return Outcome.fail("item_id_required", goal.id());
        }
        ResourceLocation id = ResourceLocation.tryParse(itemId.trim());
        if (id == null) {
            return Outcome.fail("invalid_item_id", goal.id());
        }
        Item item = basic ? BuiltInRegistries.BLOCK.get(id).asItem() : BuiltInRegistries.ITEM.get(id);
        if (!(item instanceof BlockItem blockItem)
                || (basic ? blockItem.getBlock() != BuiltInRegistries.BLOCK.get(id)
                          : item != Items.CRAFTING_TABLE && item != Items.FURNACE)) {
            return Outcome.fail("item_not_placeable", goal.id());
        }
        ResourceLocation inventoryId = BuiltInRegistries.ITEM.getKey(item);
        BlockState placementState = blockItem.getBlock().defaultBlockState();
        String rejection = placementRejection(level, maid, target, placementState);
        if (rejection != null) {
            return Outcome.fail(rejection, goal.id());
        }
        if (basic && (!level.isInWorldBounds(target.below())
                || !level.getBlockState(target.below()).isFaceSturdy(level, target.below(), net.minecraft.core.Direction.UP))) {
            return Outcome.fail("target_needs_support", goal.id());
        }
        IItemHandler handler = backpack(maid);
        if (handler == null) {
            return Outcome.fail("backpack_unavailable", goal.id());
        }
        int slot = AgentResourceAction.findItemSlot(handler, inventoryId);
        if (slot < 0) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }
        ItemStack taken = handler.extractItem(slot, 1, false);
        if (taken.isEmpty()) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }
        ItemStack rollback = taken.copy();
        boolean placed = maid.placeItemBlock(target, taken);
        if (!placed || !level.getBlockState(target).is(blockItem.getBlock())) {
            // 放置失败时把取出的那一份放回原槽，不消耗物品。
            if (!placed) {
                handler.insertItem(slot, rollback, false);
            }
            return Outcome.fail("placement_failed", goal.id());
        }
        BlockState after = level.getBlockState(target);
        String blockId = BuiltInRegistries.BLOCK.getKey(after.getBlock()).toString();
        StringBuilder json = new StringBuilder(512);
        json.append("{\"ok\":true,\"status\":\"placed\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goal.id()))
                .append("\",\"item\":\"").append(AgentGoalJson.escape(inventoryId.toString()))
                .append("\",\"position\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ())
                .append("},\"block\":\"").append(AgentGoalJson.escape(blockId))
                .append("\",\"source\":{\"container\":\"maid_backpack\",\"slot\":").append(slot)
                .append("},\"semantics\":\"one real backpack item was consumed and TLM placed the ")
                .append("block after its canPlaceBlock protection check\"}");
        return Outcome.success(json.toString());
    }

    static boolean canPlaceRecoverySupport(ServerLevel level, EntityMaid maid, BlockPos target) {
        BlockPos support = target.below();
        if (!level.isInWorldBounds(support) || !level.getWorldBorder().isWithinBounds(support)
                || !AgentNavigation.isChunkLoaded(level, support)
                || !level.getBlockState(support).isFaceSturdy(level, support, net.minecraft.core.Direction.UP)) return false;
        String item = recoverySupportItem(maid);
        if (item == null) return false;
        return placementRejection(level, maid, target, BuiltInRegistries.BLOCK.get(new ResourceLocation(item)).defaultBlockState()) == null;
    }

    static String recoverySupportItem(EntityMaid maid) {
        IItemHandler handler = backpack(maid);
        if (handler == null) return null;
        for (Item item : new Item[]{Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.STONE, Items.WHITE_WOOL}) {
            int slot = AgentResourceAction.findItemSlot(handler, BuiltInRegistries.ITEM.getKey(item));
            if (slot >= 0 && !handler.extractItem(slot, 1, true).isEmpty())
                return BuiltInRegistries.ITEM.getKey(item).toString();
        }
        return null;
    }

    /**
     * 观测候选与执行共用的单格放置校验。按 TLM 实际走的 {@code BlockItem.place} 语义：
     * 已加载、触及、可替换空位、可见、通过女仆保护检查，且目标方块状态可存活、
     * 与实体碰撞不重叠。TLM 的 {@code BlockPlaceContext} 玩家为 null，因此实体碰撞使用
     * {@link CollisionContext#empty()}，与 {@code BlockItem.canPlace} 完全一致。
     *
     * @return 稳定失败原因；通过返回 null。调用方不得据此跳过动作当时的复核。
     */
    private static String placementRejection(ServerLevel level, EntityMaid maid, BlockPos target,
                                             BlockState placementState) {
        if (!level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)) {
            return "target_out_of_bounds";
        }
        if (!level.hasChunkAt(target)) {
            return "target_chunk_unloaded";
        }
        if (maid.getEyePosition().distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D,
                target.getZ() + 0.5D) > AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH) {
            return "target_too_far";
        }
        if (!level.getBlockState(target).isAir()) {
            return "target_not_empty";
        }
        if (!AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target)) {
            return "target_not_visible";
        }
        if (!maid.canPlaceBlock(target)) {
            return "place_not_permitted";
        }
        if (!placementState.canSurvive(level, target)) {
            return "target_cannot_survive";
        }
        if (!level.isUnobstructed(placementState, target, CollisionContext.empty())) {
            return "target_obstructed";
        }
        return null;
    }

    /** 一次有界放置选址结果；skippedNoItem 表示背包没有可放置的工作站物品，未扫描世界。 */
    record PlaceScan(List<BlockPos> candidates, int unloadedPositions, boolean skippedNoItem) {
        PlaceScan {
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }
    }

    /** 背包里是否真有一份可以放置的工作台或熔炉；没有时不值得再做选址扫描。 */
    static boolean hasPlaceableWorkstationItem(EntityMaid maid) {
        IItemHandler handler = backpack(maid);
        if (handler == null) {
            return false;
        }
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty()
                    && (stack.is(Items.CRAFTING_TABLE) || stack.is(Items.FURNACE))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 有界收集真实可放置的工作台/熔炉坐标。候选只来自女仆周围有限盒内的已加载区块，
     * 并复用 {@link #placementRejection} 的触及、可见、可替换、保护和实体碰撞校验；
     * 工作台与熔炉同为完整方块，两者都通过才输出。背包没有可放置物品时直接跳过整个
     * 选址扫描；候选不是保留或可达承诺，执行时仍复核。
     */
    static PlaceScan scanPlaceCandidates(ServerLevel level, EntityMaid maid,
                                         java.util.TreeSet<String> unknown) {
        return scanPlaceCandidates(level, maid, unknown, pos -> true);
    }

    static PlaceScan scanPlaceCandidates(ServerLevel level, EntityMaid maid,
                                         java.util.TreeSet<String> unknown, Predicate<BlockPos> available) {
        if (!hasPlaceableWorkstationItem(maid)) {
            return new PlaceScan(List.of(), 0, true);
        }
        BlockPos origin = maid.blockPosition();
        BlockState tableState = Blocks.CRAFTING_TABLE.defaultBlockState();
        BlockState furnaceState = Blocks.FURNACE.defaultBlockState();
        List<PlaceCandidate> valid = new ArrayList<>();
        int unloaded = 0;
        for (int dy : PLACE_VERTICAL_OFFSETS) {
            for (int dx = -PLACE_SCAN_RADIUS; dx <= PLACE_SCAN_RADIUS; dx++) {
                for (int dz = -PLACE_SCAN_RADIUS; dz <= PLACE_SCAN_RADIUS; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) {
                        unloaded++;
                        continue;
                    }
                    if (!level.getWorldBorder().isWithinBounds(pos)) {
                        continue;
                    }
                    if (!available.test(pos) || placementRejection(level, maid, pos, tableState) != null
                            || placementRejection(level, maid, pos, furnaceState) != null) {
                        continue;
                    }
                    boolean supported = isSupported(level, pos);
                    valid.add(new PlaceCandidate(pos, supported));
                }
            }
        }
        if (unloaded > 0) {
            unknown.add("place_candidates.chunks");
        }
        return new PlaceScan(choosePlaceCandidates(maid.getEyePosition(), valid,
                MAX_PLACE_CANDIDATES), unloaded, false);
    }

    /** 把同一轮已经算出的选址结果写入观察；不重扫世界。 */
    static void appendPlaceCandidates(StringBuilder json, PlaceScan scan) {
        List<BlockPos> candidates = scan.candidates();
        json.append(",\"place_candidates\":{\"max_candidates\":").append(MAX_PLACE_CANDIDATES)
                .append(",\"scan_radius\":").append(PLACE_SCAN_RADIUS)
                .append(",\"skipped_no_item\":").append(scan.skippedNoItem())
                .append(",\"unloaded_positions\":").append(scan.unloadedPositions())
                .append(",\"candidates\":[");
        boolean first = true;
        for (BlockPos pos : candidates) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"x\":").append(pos.getX())
                    .append(",\"y\":").append(pos.getY())
                    .append(",\"z\":").append(pos.getZ()).append('}');
        }
        json.append("],\"sample_semantics\":\"bounded loaded air cells within the maid's real place ")
                .append("reach and sight line that passed the same replaceability/protection check ")
                .append("and the vanilla BlockItem canSurvive plus entity-collision ")
                .append("(CollisionContext.empty, matching TLM's null-player BlockPlaceContext) ")
                .append("checks as execution; supported cells are listed first; not reserved, ")
                .append("reachable, or path-validated, and every place is revalidated when executed\"}");
    }

    /** 候选排序：有实心支撑者优先，其次按到眼睛的距离，最后按坐标稳定排序。 */
    static List<BlockPos> choosePlaceCandidates(Vec3 eye, List<PlaceCandidate> valid, int max) {
        if (valid == null || valid.isEmpty() || max <= 0) {
            return List.of();
        }
        List<PlaceCandidate> ordered = new ArrayList<>(valid);
        ordered.sort(Comparator
                .comparing((PlaceCandidate candidate) -> !candidate.supported())
                .thenComparingDouble(candidate -> eye.distanceToSqr(Vec3.atCenterOf(candidate.pos())))
                .thenComparingInt(candidate -> candidate.pos().getX())
                .thenComparingInt(candidate -> candidate.pos().getY())
                .thenComparingInt(candidate -> candidate.pos().getZ()));
        int limit = Math.min(ordered.size(), max);
        List<BlockPos> result = new ArrayList<>(limit);
        for (int index = 0; index < limit; index++) {
            result.add(ordered.get(index).pos());
        }
        return result;
    }

    /** 只读取已加载的相邻方块状态，不触发区块加载。 */
    private static boolean isSupported(ServerLevel level, BlockPos pos) {
        BlockPos below = pos.below();
        if (!level.hasChunkAt(below)) {
            return false;
        }
        BlockState support = level.getBlockState(below);
        return support.isSolid() && support.getFluidState().isEmpty();
    }

    static void appendCraftable(StringBuilder json, ServerLevel level, EntityMaid maid, AgentGoal goal,
                                java.util.TreeSet<String> unknown) {
        IItemHandler handler = backpack(maid);
        if (handler == null) {
            json.append(",\"craftable\":\"unknown\"");
            unknown.add("craftable");
            return;
        }
        boolean tableAvailable = hasCraftingTable(level, maid);
        List<Entry> entries = new ArrayList<>();
        var production = AgentGoalService.isTeamGoal(goal) ? productionRecipes(level, goal,
                GroupTeamDelegation.requestedMaterials(level.getServer(), goal.id(), maid.getUUID())) : null;
        var recipes = production != null
                ? production.recipes()
                : STARTER_RECIPES.stream().map(path -> new ResourceLocation("minecraft", path))
                        .map(level.getRecipeManager()::byKey).flatMap(java.util.Optional::stream).toList();
        for (Recipe<?> holder : recipes) {
            if (!(holder instanceof CraftingRecipe recipe)) continue;
            ItemStack result = recipe.getResultItem(level.registryAccess());
            if (result.isEmpty() || !AgentGoalService.isTeamGoal(goal) && !relevantResult(result)) {
                continue;
            }
            Plan plan = plan(handler, recipe);
            if (plan == null || !recipe.matches(plan.input(), level)) {
                continue;
            }
            entries.add(new Entry(holder.getId().toString(),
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
        json.append("],\"semantics\":\"server recipes matching the maid backpack; ingredients are not yet consumed\"}");
        if (production != null) appendProductionRecipes(json, level, maid, production.recipes());
    }

    private record ProductionRecipes(java.util.Set<String> items, List<Recipe<?>> recipes) {}

    static boolean acceptsHuntIngredient(ServerLevel level, Recipe<?> holder, String output, String input) {
        if (!holder.getId().getNamespace().equals("minecraft")
                || !(holder instanceof net.minecraft.world.item.crafting.ShapedRecipe
                || holder instanceof net.minecraft.world.item.crafting.ShapelessRecipe)
                || !output.equals(itemId(holder.getResultItem(level.registryAccess())))) return false;
        return holder.getIngredients().stream().flatMap(ingredient -> java.util.Arrays.stream(ingredient.getItems()))
                .anyMatch(stack -> input.equals(itemId(stack)));
    }

    static java.util.Set<String> productionItems(ServerLevel level, AgentGoal goal) {
        return productionRecipes(level, goal, List.of()).items();
    }

    static boolean authorizesMaterial(ServerLevel level, AgentGoal goal, String item) {
        if (AgentGoalService.requiresHuntedFertilizer(goal)
                && ("minecraft:bone_meal".equals(item)
                    || "minecraft:wooden_axe".equals(item))) return false;
        boolean milk = AgentAnimalAction.isMilkGoal(goal.contract()) || AgentGoalService.isTeamGoal(goal)
                && goal.contract().requirements().stream().anyMatch(req -> "minecraft:milk_bucket".equals(req.itemId()));
        if ("minecraft:bucket".equals(item) && milk) return true;
        if (AgentGoalService.isTeamGoal(goal) && AgentTeamMaterials.farmSupply(item)
                && goal.contract().requirements().stream().anyMatch(req -> "minecraft:wheat".equals(req.itemId()))) {
            return true;
        }
        if (("minecraft:bone".equals(item) || "minecraft:bone_meal".equals(item))
                && AgentGoalService.isTeamGoal(goal)
                && goal.contract().requirements().stream().anyMatch(req -> AgentCropAction.seedFor(req.itemId()) != null
                    && AgentGoalSavedData.get(level.getServer()).teamField(goal, req.itemId()) != null)) return true;
        if (AgentGoalService.isTeamGoal(goal)) {
            var production = productionRecipes(level, goal, List.of());
            if (production.items().contains(item)) return true;
            if ("minecraft:crafting_table".equals(item) && production.recipes().stream()
                    .anyMatch(holder -> holder instanceof CraftingRecipe craft
                            && needsTable(craft)
                            && production.items().contains(itemId(craft.getResultItem(level.registryAccess()))))) {
                return true;
            }
        }
        return productionRecipes(level, goal, List.of()).recipes().stream()
                .filter(holder -> goal.contract().requirements().stream().anyMatch(requirement ->
                        requirement.itemId().equals(itemId(holder.getResultItem(level.registryAccess()))))
                        || milk && "minecraft:bucket".equals(
                                itemId(holder.getResultItem(level.registryAccess()))))
                .anyMatch(holder -> holder.getIngredients().stream().anyMatch(ingredient ->
                        java.util.Arrays.stream(ingredient.getItems()).anyMatch(option -> item.equals(itemId(option)))));
    }

    private static ProductionRecipes productionRecipes(ServerLevel level, AgentGoal goal, List<String> teamMaterials) {
        var items = new java.util.LinkedHashSet<String>();
        goal.contract().requirements().forEach(requirement -> items.add(requirement.itemId()));
        if (items.contains("minecraft:milk_bucket") || AgentGoalService.isTeamGoal(goal) && items.contains("minecraft:wheat")) {
            items.add("minecraft:bucket");
        }
        if (AgentGoalService.requiresHuntedFertilizer(goal)) items.add("minecraft:wooden_axe");
        if (AgentGoalService.isTeamGoal(goal)) {
            var fields = AgentGoalSavedData.get(level.getServer());
            AgentCropAction.CULTIVATED_PRODUCTS.stream().filter(crop -> fields.teamField(goal, crop) != null)
                    .forEach(items::add);
        }
        // A diamond expedition can build the tool needed to mine it from its observed resources.
        if (AgentGoalService.isTeamGoal(goal) && items.contains("minecraft:diamond")) {
            items.add("minecraft:iron_pickaxe");
            items.add("minecraft:stone_pickaxe");
        }
        items.addAll(teamMaterials);
        var index = new java.util.HashMap<String, List<Recipe<?>>>();
        var recipes = level.getRecipeManager().getRecipes().stream()
                .sorted(Comparator.comparing(Recipe::getId)).toList();
        for (var holder : recipes) {
            var recipe = holder;
            if (!(recipe instanceof CraftingRecipe) && recipe.getType() != RecipeType.SMELTING) continue;
            var result = recipe.getResultItem(level.registryAccess());
            if (!result.isEmpty() && !recipe.getIngredients().isEmpty()) {
                index.computeIfAbsent(itemId(result), key -> new ArrayList<>()).add(holder);
            }
        }
        var selected = new java.util.LinkedHashMap<ResourceLocation, Recipe<?>>();
        var frontier = List.copyOf(items);
        for (int depth = 0; depth < 3 && !frontier.isEmpty(); depth++) {
            var next = new ArrayList<String>();
            for (String item : frontier) {
                for (var holder : index.getOrDefault(item, List.of()).stream().limit(12).toList()) {
                    if (selected.size() >= 64 || selected.putIfAbsent(holder.getId(), holder) != null) continue;
                    for (var ingredient : holder.getIngredients()) {
                        for (var option : ingredient.getItems()) {
                            if (items.size() >= 128) break;
                            String input = itemId(option);
                            if (items.add(input)) next.add(input);
                        }
                    }
                }
            }
            frontier = next;
        }
        for (var path : STARTER_RECIPES) {
            level.getRecipeManager().byKey(new ResourceLocation("minecraft", path))
                    .ifPresent(holder -> selected.putIfAbsent(holder.getId(), holder));
        }
        return new ProductionRecipes(items, List.copyOf(selected.values()));
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static void appendProductionRecipes(StringBuilder json, ServerLevel level, EntityMaid maid,
                                                List<Recipe<?>> recipes) {
        var rows = new com.google.gson.JsonArray();
        for (var holder : recipes.stream().limit(12).toList()) {
            var recipe = holder;
            var output = recipe.getResultItem(level.registryAccess());
            var row = new com.google.gson.JsonObject();
            row.addProperty("recipe", holder.getId().toString());
            row.addProperty("result", itemId(output));
            row.addProperty("count", output.getCount());
            row.addProperty("station", recipe instanceof CraftingRecipe
                    ? needsTable(recipe) ? "crafting_table" : "inventory" : "furnace");
            var inputs = new java.util.LinkedHashMap<List<String>, Integer>();
            for (var ingredient : recipe.getIngredients()) {
                if (ingredient.isEmpty()) continue;
                var choices = java.util.Arrays.stream(ingredient.getItems()).map(AgentCraftAction::itemId)
                        .distinct().sorted().toList();
                inputs.merge(choices, 1, Integer::sum);
            }
            var ingredients = new com.google.gson.JsonArray();
            inputs.forEach((choices, count) -> {
                var input = new com.google.gson.JsonObject();
                var alternatives = new com.google.gson.JsonArray();
                choices.stream().sorted(Comparator.comparing((String item) ->
                                !AgentAnimalAction.hasItem(maid, new ResourceLocation(item))).thenComparing(item -> item))
                        .limit(8).forEach(alternatives::add);
                input.add("any_of", alternatives);
                input.addProperty("per_craft", count);
                if (choices.size() > 8) input.addProperty("more_alternatives", true);
                ingredients.add(input);
            });
            row.add("ingredients", ingredients);
            rows.add(row);
        }
        json.append(",\"production_recipes\":").append(rows);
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
    static boolean needsTable(Recipe<?> recipe) {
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
        List<Integer> units = new ArrayList<>();
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            int count = Math.min(grid.size(), handler.getStackInSlot(slot).getCount());
            for (int unit = 0; unit < count; unit++) units.add(slot);
        }
        int[] assigned = new int[units.size()];
        java.util.Arrays.fill(assigned, -1);
        for (int i = 0; i < ingredients.size() && i < grid.size(); i++) {
            if (!ingredients.get(i).isEmpty()
                    && !assignIngredient(handler, ingredients, i, units, assigned, new boolean[units.size()])) return null;
        }
        int[] slotByIngredient = new int[grid.size()];
        java.util.Arrays.fill(slotByIngredient, -1);
        for (int unit = 0; unit < assigned.length; unit++) {
            if (assigned[unit] < 0) continue;
            int slot = units.get(unit);
            grid.set(assigned[unit], handler.getStackInSlot(slot).copyWithCount(1));
            slotByIngredient[assigned[unit]] = slot;
        }
        var takeSlots = java.util.Arrays.stream(slotByIngredient).filter(slot -> slot >= 0).boxed().toList();
        if (takeSlots.isEmpty()) {
            return null;
        }
        return new Plan(craftingInput(width, height, grid), takeSlots);
    }

    private static boolean assignIngredient(IItemHandler handler, List<Ingredient> ingredients, int index,
                                            List<Integer> units, int[] assigned, boolean[] searched) {
        Ingredient ingredient = ingredients.get(index);
        for (int unit = 0; unit < assigned.length; unit++) {
            if (!searched[unit] && assigned[unit] < 0 && ingredient.test(handler.getStackInSlot(units.get(unit)))) {
                assigned[unit] = index;
                return true;
            }
        }
        for (int unit = 0; unit < assigned.length; unit++) {
            if (searched[unit] || !ingredient.test(handler.getStackInSlot(units.get(unit)))) continue;
            searched[unit] = true;
            // Move a previously matched flexible ingredient when the current one has fewer choices.
            if (assignIngredient(handler, ingredients, assigned[unit], units, assigned, searched)) {
                assigned[unit] = index;
                return true;
            }
        }
        return false;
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
                                || !ItemStack.isSameItemSameTags(stacks[slot], remaining)) {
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
