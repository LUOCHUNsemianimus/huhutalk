package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/** One bounded production order. Inventory and recipe checks drive each transition. */
final class AgentIronProduction {
    private static final int MAX_TARGETS = 192;
    private static final int MAX_BREAKS = 108;
    private static final int MAX_ROUTE_STEPS = 128;
    private static final int MAX_ROUTE_PLANS = 24;
    private static final String RAW_IRON = "minecraft:raw_iron";

    private enum Resource {
        LOG(state -> state.is(BlockTags.LOGS)),
        STONE(state -> state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE)),
        ORE(state -> state.is(BlockTags.IRON_ORES));

        final Predicate<BlockState> matches;

        Resource(Predicate<BlockState> matches) { this.matches = matches; }
    }

    private final ServerLevel level;
    private final int startingIngots;
    private final ArrayDeque<BlockPos> steps = new ArrayDeque<>();
    private final Set<BlockPos> deniedClearance = new HashSet<>();
    private final EnumMap<Resource, JsonObject> harvests = new EnumMap<>(Resource.class);
    private AgentMaterialQuery query;
    private Resource resource;
    private BlockPos target;
    private BlockPos table;
    private AgentFurnaceAction.Job smelting;
    private long nextAction;
    private int scanned;
    private int skipped;
    private int targets;
    private int breaks;
    private int routeSteps;
    private int routePlans;
    private int crafts;
    private boolean complete;
    private String phase = "preparing";
    private String lastRejection = "";
    private JsonObject furnaceReceipt;
    private int ingotsBeforeCollection;

    AgentIronProduction(ServerLevel level, EntityMaid maid) {
        this.level = level;
        var inventory = AgentCraftAction.backpack(maid);
        this.startingIngots = countVanillaIngots(inventory);
    }

    String tick(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        if (trip.routeContended(maid)) return "production_navigation_contended";
        if (now < nextAction) return null;
        IItemHandler inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        if (smelting != null) return collect(maid, owner, inventory);
        if (!maid.onGround()) return null;
        if (!trip.routeActive() && (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent())) return null;

        boolean hasRaw = count(inventory, Items.RAW_IRON) > 0;
        boolean needPick = !hasRaw && !hasPick(maid, inventory, Blocks.IRON_ORE.defaultBlockState());
        boolean needFurnace = count(inventory, Items.FURNACE) == 0;
        boolean needWoodPick = needPick && !hasPick(maid, inventory, Blocks.STONE.defaultBlockState());
        boolean tableInReach = table != null && level.mayInteract(owner, table)
                && AgentCraftAction.hasCraftingTableAt(level, maid, table);
        boolean needTable = (needPick || needFurnace) && !tableInReach;
        boolean makeTable = needTable && count(inventory, Items.CRAFTING_TABLE) == 0;
        boolean needSticks = needPick && count(inventory, Items.STICK) < (needWoodPick ? 4 : 2);
        int planksNeeded = (makeTable ? 4 : 0) + (needSticks ? 2 : 0) + (needWoodPick ? 3 : 0)
                + (fuel(inventory, stack -> !stack.is(ItemTags.PLANKS)) == null ? 1 : 0);

        if (count(inventory, stack -> stack.is(ItemTags.PLANKS)) < planksNeeded) {
            ResourceLocation planks = plankRecipe(inventory);
            if (planks == null) return gather(trip, maid, owner, goal, Resource.LOG, now);
            return craft(trip, maid, goal, planks, null, now);
        }
        if (needSticks) return craft(trip, maid, goal, id("stick"), null, now);

        int stoneNeeded = (needPick ? 3 : 0) + (needFurnace ? 8 : 0);
        int stone = count(inventory, stack -> stack.is(Items.COBBLESTONE)
                || stack.is(Items.COBBLED_DEEPSLATE) || stack.is(Items.BLACKSTONE));
        if (!needWoodPick && stone < stoneNeeded) return gather(trip, maid, owner, goal, Resource.STONE, now);

        if (makeTable) return craft(trip, maid, goal, id("crafting_table"), null, now);
        if (needTable) {
            resetGathering(trip, maid);
            phase = "placing_crafting_table";
            table = place(maid, owner, goal, "crafting_table");
            nextAction = now + 4;
            return table == null ? "production_table_site_unavailable" : null;
        }
        if (needWoodPick) return craft(trip, maid, goal, id("wooden_pickaxe"), table, now);
        if (needPick) return craft(trip, maid, goal, id("stone_pickaxe"), table, now);
        if (needFurnace) return craft(trip, maid, goal, id("furnace"), table, now);
        if (!hasRaw) return gather(trip, maid, owner, goal, Resource.ORE, now);
        resetGathering(trip, maid);
        return startSmelting(maid, owner, goal, inventory);
    }

    private String gather(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                          Resource wanted, long now) {
        if (resource != wanted) {
            resetGathering(trip, maid);
            resource = wanted;
            query = new AgentMaterialQuery(goal.id(), level, maid.blockPosition(), wanted.matches);
        }
        phase = switch (wanted) {
            case LOG -> "gathering_wood";
            case STONE -> "gathering_stone";
            case ORE -> "gathering_iron_ore";
        };
        BlockPos from = maid.blockPosition();
        if (target == null) {
            target = query.next(from, now);
            if (target == null) return query.exhausted() ? "production_resource_exhausted" : null;
            if (++targets > MAX_TARGETS) return "production_target_budget_exhausted";
        }
        var state = AgentProductionRoute.loaded(level, target);
        if (state != null && !wanted.matches.test(state)) return reject(trip, maid, "resource_changed");
        if (state != null && !target.equals(from.below()) && !target.equals(from.above(2))
                && AgentToolUse.hit(level, maid, target, null) != null
                && AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)) {
            trip.resetApproach(maid);
            if (!mayBreak(maid, owner, target)) return reject(trip, maid, "resource_protected_or_unsafe");
            if (breaks >= MAX_BREAKS) return "production_break_budget_exhausted";
            if (wanted == Resource.LOG && !AgentResourceAction.toolAllowed(AgentResourceAction.Kind.LOG, maid.getMainHandItem(), state)) {
                String axe = AgentResourceAction.compatibleBackpackTool(maid, AgentResourceAction.Kind.LOG, state);
                if (axe == null) return "production_axe_required";
                var equipped = AgentResourceAction.equip(maid, goal, axe);
                if (!equipped.ok()) return equipped.reason();
            }
            var result = AgentResourceAction.gather(level, maid, goal, target);
            if (!result.ok()) return reject(trip, maid, result.reason());
            breaks++;
            harvests.put(wanted, JsonParser.parseString(result.json()).getAsJsonObject());
            nextAction = now + 8;
            clearTarget(trip, maid);
            return null;
        }
        if (!steps.isEmpty()) return followSteps(trip, maid, owner, goal, now);

        boolean distant = AgentProductionRoute.horizontal(from, target) > 12;
        if (trip.approachResource(maid, target, wanted == Resource.LOG || distant, now)) return null;
        trip.resetApproach(maid);
        if (wanted == Resource.LOG || distant) return reject(trip, maid, "resource_unreachable");
        if (++routePlans > MAX_ROUTE_PLANS) return "production_route_budget_exhausted";
        steps.addAll(AgentProductionRoute.plan(from, target, (start, stand) -> {
            var step = AgentProductionRoute.step(level, start, stand, target);
            return step != null && step.clearance().stream().noneMatch(deniedClearance::contains) ? step : null;
        }));
        if (steps.isEmpty()) return reject(trip, maid, "no_supported_route");
        return followSteps(trip, maid, owner, goal, now);
    }

    private String followSteps(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        BlockPos from = maid.blockPosition();
        BlockPos stand = steps.getFirst();
        if (from.equals(stand)) {
            trip.resetApproach(maid);
            steps.removeFirst();
            routeSteps++;
            if (steps.isEmpty()) return reject(trip, maid, "route_ended_without_access");
            return null;
        }
        if (routeSteps >= MAX_ROUTE_STEPS) return "production_step_budget_exhausted";
        if (trip.routeActive()) {
            return trip.walkStep(maid, stand, now) ? null : reject(trip, maid, "route_step_unreachable");
        }
        var step = AgentProductionRoute.step(level, from, stand, target);
        if (step == null) return reject(trip, maid, "route_terrain_changed");
        if (step.clearance().isEmpty()) {
            return trip.walkStep(maid, stand, now) ? null : reject(trip, maid, "route_step_unreachable");
        }
        if (breaks >= MAX_BREAKS) return "production_break_budget_exhausted";
        BlockPos obstruction = step.clearance().getFirst();
        if (AgentToolUse.hit(level, maid, obstruction, null) == null || !mayBreak(maid, owner, obstruction)) {
            deniedClearance.add(obstruction);
            steps.clear();
            lastRejection = "route_clearance_denied";
            return null;
        }
        var state = AgentProductionRoute.loaded(level, obstruction);
        var result = AgentResourceAction.breakRegisteredBlock(level, maid, goal, obstruction, state);
        if (!result.ok()) return reject(trip, maid, result.reason());
        breaks++;
        nextAction = now + 8;
        return null;
    }

    private boolean mayBreak(EntityMaid maid, ServerPlayer owner, BlockPos pos) {
        return level.mayInteract(owner, pos) && maid.canDestroyBlock(pos)
                && AgentProspectGuard.productionSiteClear(level, maid, pos, table);
    }

    private String craft(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal, ResourceLocation recipe,
                         BlockPos workstation, long now) {
        resetGathering(trip, maid);
        phase = "crafting_" + recipe.getPath();
        var outcome = AgentCraftAction.craftAt(level, maid, goal, recipe.toString(), workstation);
        if (!outcome.ok()) return outcome.reason();
        crafts++;
        nextAction = now + 4;
        return null;
    }

    private BlockPos place(EntityMaid maid, ServerPlayer owner, AgentGoal goal, String item) {
        var sites = AgentCraftAction.scanPlaceCandidates(level, maid, new TreeSet<>());
        for (BlockPos pos : sites.candidates()) {
            if (!AgentScoutObservation.isUsableStand(level, pos) || !level.mayInteract(owner, pos)) continue;
            var result = AgentCraftAction.place(level, maid, goal, id(item).toString(), pos.getX(), pos.getY(), pos.getZ());
            if (result.ok()) return pos;
        }
        return null;
    }

    private String startSmelting(EntityMaid maid, ServerPlayer owner, AgentGoal goal, IItemHandler inventory) {
        phase = "placing_furnace";
        var raw = new SingleRecipeInput(new ItemStack(Items.RAW_IRON));
        var recipe = level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, raw, level);
        if (recipe.isEmpty()) return "production_iron_recipe_missing";
        var output = recipe.get().value().assemble(raw, level.registryAccess());
        if (!vanillaIngot(output) || output.getCount() != 1) return "production_unexpected_iron_recipe";
        String fuel = fuel(inventory, stack -> stack.getBurnTime(RecipeType.SMELTING) >= recipe.get().value().getCookingTime());
        if (fuel == null) return "production_smelting_fuel_missing";
        BlockPos furnace = place(maid, owner, goal, "furnace");
        if (furnace == null) return "production_furnace_site_unavailable";
        if (!furnaceAccessible(maid, owner, furnace)) return "production_furnace_access_denied";
        var start = AgentFurnaceAction.start(level, maid, goal, furnace, RAW_IRON, fuel);
        if (!start.ok()) return start.reason();
        smelting = start.job();
        phase = "smelting";
        furnaceReceipt = JsonParser.parseString(start.json()).getAsJsonObject();
        return null;
    }

    private String collect(EntityMaid maid, ServerPlayer owner, IItemHandler inventory) {
        if (!furnaceAccessible(maid, owner, smelting.pos())) return "production_furnace_access_denied";
        int before = countVanillaIngots(inventory);
        var result = AgentFurnaceAction.tick(level, maid, smelting, level.getGameTime());
        if (!result.done()) return null;
        furnaceReceipt = JsonParser.parseString(result.json()).getAsJsonObject();
        if (!"collected".equals(result.reason())) return result.reason();
        int proven = furnaceReceipt.getAsJsonObject("pickup").get("proven_items").getAsInt();
        int after = countVanillaIngots(inventory);
        if (!AgentGoalProgress.provesProducedIngot(proven, startingIngots, after) || after - before != 1) {
            return "production_ingot_not_proven";
        }
        ingotsBeforeCollection = before;
        complete = true;
        phase = "ingot_in_backpack";
        return null;
    }

    private boolean furnaceAccessible(EntityMaid maid, ServerPlayer owner, BlockPos furnace) {
        return level.mayInteract(owner, furnace) && AgentToolUse.hit(level, maid, furnace, null) != null;
    }

    private ResourceLocation plankRecipe(IItemHandler inventory) {
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (!stack.is(ItemTags.LOGS)) continue;
            var input = CraftingInput.of(1, 1, List.of(stack.copyWithCount(1)));
            var recipe = level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, level);
            if (recipe.isPresent() && recipe.get().value().assemble(input, level.registryAccess()).is(ItemTags.PLANKS)) {
                return recipe.get().id();
            }
        }
        return null;
    }

    private static String fuel(IItemHandler inventory, Predicate<ItemStack> filter) {
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if ((stack.is(ItemTags.LOGS) || stack.is(ItemTags.PLANKS) || stack.is(Items.COAL) || stack.is(Items.CHARCOAL))
                    && filter.test(stack) && AbstractFurnaceBlockEntity.isFuel(stack)) {
                return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            }
        }
        return null;
    }

    private static boolean hasPick(EntityMaid maid, IItemHandler inventory, BlockState state) {
        return AgentPickaxeReserve.ready(maid.getMainHandItem(), 1, state)
                || AgentPickaxeReserve.find(inventory, 1, state) >= 0;
    }

    private static ResourceLocation id(String name) { return ResourceLocation.withDefaultNamespace(name); }

    private static int count(IItemHandler inventory, Item item) {
        return count(inventory, stack -> stack.is(item));
    }

    private static boolean vanillaIngot(ItemStack stack) {
        return ItemStack.isSameItemSameComponents(stack, Items.IRON_INGOT.getDefaultInstance());
    }

    static int countVanillaIngots(IItemHandler inventory) {
        return count(inventory, AgentIronProduction::vanillaIngot);
    }

    private static int count(IItemHandler inventory, Predicate<ItemStack> matches) {
        int count = 0;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (matches.test(stack)) count += stack.getCount();
        }
        return count;
    }

    private String reject(AgentMaterialRun trip, EntityMaid maid, String reason) {
        lastRejection = reason;
        clearTarget(trip, maid);
        return null;
    }

    private void clearTarget(AgentMaterialRun trip, EntityMaid maid) {
        trip.resetApproach(maid);
        target = null;
        steps.clear();
    }

    private void resetGathering(AgentMaterialRun trip, EntityMaid maid) {
        clearTarget(trip, maid);
        close();
        resource = null;
    }

    void close() {
        if (query == null) return;
        scanned += query.scanned();
        skipped += query.skipped();
        query.release();
        query = null;
    }

    boolean complete() { return complete; }
    int ingotsBeforeCollection() { return ingotsBeforeCollection; }
    int scanned() { return scanned + (query == null ? 0 : query.scanned()); }
    int skipped() { return skipped + (query == null ? 0 : query.skipped()); }
    int tickets() { return query == null ? 0 : query.tickets(); }

    JsonObject receipt() {
        var result = new JsonObject();
        result.addProperty("phase", phase);
        result.addProperty("last_rejection", lastRejection);
        result.addProperty("targets_examined", targets);
        result.addProperty("blocks_broken", breaks);
        result.addProperty("route_steps", routeSteps);
        result.addProperty("crafts", crafts);
        if (target != null) result.addProperty("target", target.toShortString());
        var byResource = new JsonObject();
        harvests.forEach((kind, harvest) -> byResource.add(kind.name().toLowerCase(java.util.Locale.ROOT), harvest.deepCopy()));
        result.add("last_harvests", byResource);
        if (furnaceReceipt != null) result.add("furnace", furnaceReceipt.deepCopy());
        return result;
    }
}
