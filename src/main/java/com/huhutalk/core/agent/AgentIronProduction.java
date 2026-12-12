package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One bounded production order. Inventory and recipe checks drive each transition. */
final class AgentIronProduction {
    private static final int MAX_TARGETS = 192;
    private static final int MAX_BREAKS = 108;
    private static final int MAX_ROUTE_STEPS = 128;
    private static final int MAX_ROUTE_PLANS = 24;
    private static final int MAX_WOOD_SEARCH_LEGS = 8;
    private static final List<BlockPos> WOOD_SEARCH_OFFSETS = List.of(new BlockPos(80, 0, 0),
            new BlockPos(0, 0, 80), new BlockPos(-80, 0, 0), new BlockPos(0, 0, -80));
    private static final String RAW_IRON = "minecraft:raw_iron";

    private enum Resource {
        LOG(state -> state.is(BlockTags.LOGS)),
        STONE(state -> state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE)),
        COBBLESTONE(state -> state.is(Blocks.STONE)),
        COBBLED_DEEPSLATE(state -> state.is(Blocks.DEEPSLATE)),
        ORE(state -> state.is(BlockTags.IRON_ORES)),
        DIAMOND(state -> state.is(BlockTags.DIAMOND_ORES));

        final Predicate<BlockState> matches;

        Resource(Predicate<BlockState> matches) { this.matches = matches; }
    }

    private final ServerLevel level;
    private final int startingIngots;
    private final boolean expedition;
    private final int requestedIngots;
    private final ArrayDeque<BlockPos> steps = new ArrayDeque<>();
    private final Set<BlockPos> deniedClearance = new HashSet<>();
    private final Set<BlockPos> failedRouteStands = new HashSet<>();
    private final Set<BlockPos> walkedMineStands = new HashSet<>();
    private final Set<BlockPos> unavailableLogs = new HashSet<>();
    private final EnumMap<Resource, JsonObject> harvests = new EnumMap<>(Resource.class);
    private AgentMaterialQuery query;
    private Resource resource;
    private BlockPos target;
    private BlockPos table;
    private BlockPos tableApproach;
    private final Set<BlockPos> unavailableTables = new HashSet<>();
    private BlockPos placedTable;
    private BlockPos nextTrunkLog;
    private AgentNaturalTrunk woodTarget;
    private AgentNaturalTrunk localTrunk;
    private UUID trunkExpedition;
    private final Set<BlockPos> triedWoodWaypoints = new HashSet<>();
    private BlockPos woodSearchOrigin;
    private BlockPos woodWaypoint;
    private AgentSurfaceJourney woodJourney;
    private int woodSearchLegs;
    private String waitingSupply;
    private long supplyDeadline;
    private final Set<String> unavailableSupplies = new HashSet<>();
    private BlockPos furnace;
    private BlockPos furnaceStand;
    private BlockPos furnaceApproach;
    private final Set<BlockPos> triedFurnaceStands = new HashSet<>();
    private final Set<BlockPos> unavailableFurnaces = new HashSet<>();
    private AgentGoalSavedData.MineFace mineFace;
    private Resource relayResource;
    private int relayIndex;
    private BlockPos relayStand;
    private int segmentStartBreaks;
    private BlockPos segmentStart;
    private int breakCheckpoint;
    private int bestTargetDistance;
    private BlockPos minedDiamond;
    private BlockPos approachedDiamond;
    private int produced;
    private AgentFurnaceAction.Job smelting;
    private long nextAction;
    private int scanned;
    private int skipped;
    private int targets;
    private int woodTargets;
    private int rejectedTargets;
    private BlockPos lastRejectedTarget;
    private int breaks;
    private int routeSteps;
    private int routePlans;
    private int crafts;
    private int routePlansForTarget;
    private int deepestY;
    private String craftedPick;
    private boolean complete;
    private String phase = "preparing";
    private String lastRejection = "";
    private JsonObject furnaceReceipt;
    private int ingotsBeforeCollection;
    private BlockPos confirmedOre;
    private BlockPos workSideStand;
    private int blockerId = -1;
    private BlockPos blockerFeet;
    private long retryWorkSideAt;
    private LogWork logWork;

    private record LogWork(BlockPos target, BlockPos stand, BlockState state, ItemStack tool,
                           long lastTick, double progress, float speed) {}
    private final NavigationBackoff navigationBackoff = new NavigationBackoff();

    static final class NavigationBackoff {
        private static final int QUIET_TICKS = 10;
        private static final int MAX_INTERRUPTED_APPROACHES = 3;
        private long resumeAt = -1;
        private int interruptedApproaches;

        boolean waiting() { return resumeAt >= 0; }

        boolean abandonTarget(long now, boolean stuck) {
            defer(now);
            return ++interruptedApproaches >= MAX_INTERRUPTED_APPROACHES || stuck;
        }

        private void defer(long now) { resumeAt = now + QUIET_TICKS; }

        boolean ready(long now, boolean busy, boolean safe) {
            if (busy || (!safe && waiting())) defer(now);
            return !busy && safe && now >= resumeAt;
        }

        void resumed() { resumeAt = -1; }
        void targetCleared() { interruptedApproaches = 0; }
    }

    AgentIronProduction(ServerLevel level, EntityMaid maid, boolean expedition, int requestedIngots) {
        this.level = level;
        this.deepestY = maid.getBlockY();
        this.expedition = expedition;
        this.requestedIngots = requestedIngots;
        var inventory = AgentCraftAction.backpack(maid);
        this.startingIngots = inventory == null ? 0 : countVanillaIngots(inventory);
    }

    void shareTrunksInExpedition(UUID activity) {
        trunkExpedition = activity;
    }

    boolean expeditionNavigationReady(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal, long now, boolean safe) {
        var interruption = trip.expeditionRouteInterruption(maid);
        if (interruption != null) {
            traceNavigation(trip, maid, goal, "navigation_contention", interruption.source(), interruption.waypoint());
            trip.resetApproach(maid);
            steps.clear();
            boolean changingWorkStand = workSideStand != null;
            workSideStand = null;
            logWork = null;
            if (!changingWorkStand && navigationBackoff.abandonTarget(now, interruption.stuck()) && target != null) {
                reject(trip, maid, interruption.stuck() ? "production_native_path_stuck"
                        : "production_target_repeatedly_interrupted");
            }
        }
        boolean busy = !trip.routeActive() && (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET));
        if (busy && !navigationBackoff.waiting()) {
            traceNavigation(trip, maid, goal, "navigation_contention", "waiting_for_existing_movement", null);
        }
        if (!navigationBackoff.ready(now, busy, safe)) return false;
        if (navigationBackoff.waiting()) {
            traceNavigation(trip, maid, goal, "navigation_recovered", "safe_to_replan", null);
            navigationBackoff.resumed();
        }
        return true;
    }

    boolean expedition() { return expedition; }

    private void traceNavigation(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal, String event,
                                 String source, BlockPos waypoint) {
        if (!traceExpeditionEnabled()) return;
        var detail = new JsonObject();
        detail.addProperty("source", source);
        detail.addProperty("phase", phase);
        detail.addProperty("position", maid.blockPosition().toShortString());
        detail.addProperty("prior_interrupted_approaches", navigationBackoff.interruptedApproaches);
        if (target != null) detail.addProperty("target", target.toShortString());
        if (waypoint != null) detail.addProperty("waypoint", waypoint.toShortString());
        var path = maid.getNavigation().getPath();
        if (path != null) detail.addProperty("native_destination", path.getTarget().toShortString());
        maid.getBrain().getMemory(MemoryModuleType.PATH).ifPresent(brainPath ->
                detail.addProperty("brain_path_destination", brainPath.getTarget().toShortString()));
        maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).ifPresent(walk ->
                detail.addProperty("brain_destination", walk.getTarget().currentBlockPosition().toShortString()));
        detail.addProperty("agent_route_bound", trip.routeActive());
        detail.addProperty("held_item", BuiltInRegistries.ITEM.getKey(maid.getMainHandItem().getItem()).toString());
        var inventory = AgentCraftAction.backpack(maid);
        detail.addProperty("stone_pick_available", hasPick(maid, inventory, Blocks.STONE.defaultBlockState()));
        detail.addProperty("iron_ore_pick_available", hasPick(maid, inventory, Blocks.IRON_ORE.defaultBlockState()));
        detail.addProperty("diamond_pick_available", hasPick(maid, inventory, Blocks.DIAMOND_ORE.defaultBlockState()));
        traceExpedition(goal, maid, event, detail.toString());
    }

    String tick(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        if (trip.routeContended(maid)) return "production_navigation_contended";
        if (complete || now < nextAction) return null;
        IItemHandler inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        if (smelting != null) {
            var station = smelting.pos();
            if (waitForStationAccess(trip, maid, owner, goal, station, now)) return null;
            var state = AgentProductionRoute.loaded(level, station);
            if (trip.teamProduction() && state == null) {
                phase = "returning_to_furnace";
                approachFurnace(trip, maid, owner, goal, station, now);
                return null;
            }
            if (expedition && state != null && state.is(Blocks.FURNACE) && level.mayInteract(owner, station)
                    && !furnaceAccessible(maid, owner, station)) {
                phase = "returning_to_furnace";
                if (trip.teamProduction()) {
                    approachFurnace(trip, maid, owner, goal, station, now);
                    return null;
                }
                if (trip.approachResource(maid, station, true, true, now)) return null;
            }
            if (trip.teamProduction() && furnaceApproach != null) {
                trip.resetApproach(maid);
                furnaceApproach = null;
                triedFurnaceStands.clear();
            }
            return collect(maid, owner, goal, inventory);
        }
        if (!AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) return null;
        if (!trip.routeActive() && (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent())) return null;
        String invalidRecipe = missingBudgetRecipe("stick", "crafting_table", "wooden_pickaxe", "stone_pickaxe", "furnace");
        if (invalidRecipe != null) return invalidRecipe;
        if (trip.teamDiamondProduction() && (invalidRecipe = missingBudgetRecipe("iron_pickaxe")) != null) return invalidRecipe;

        boolean hasRaw = count(inventory, Items.RAW_IRON) >= requestedIngots;
        int oreBreaks = Math.max(1, requestedIngots - count(inventory, Items.RAW_IRON));
        boolean needPick = !hasRaw && !hasPick(maid, inventory, expedition ? oreBreaks : 1,
                Blocks.IRON_ORE.defaultBlockState());
        if (trip.teamProduction()) {
            if (!knownFurnace(owner, furnace)) {
                furnace = AgentGoalService.teamProductionStations(maid, goal, "minecraft:furnace").stream()
                        .filter(pos -> !unavailableFurnaces.contains(pos) && knownFurnace(owner, pos) && furnaceIdle(pos))
                        .filter(pos -> maid.blockPosition().distSqr(pos) <= 64 * 64)
                        .min(Comparator.comparingDouble(maid.blockPosition()::distSqr)).orElse(null);
            }
            if (hasRaw && furnace != null && !furnaceAccessible(maid, owner, furnace)) {
                phase = "returning_to_furnace";
                if (approachFurnace(trip, maid, owner, goal, furnace, now)) return null;
                unavailableFurnaces.add(furnace);
                triedFurnaceStands.clear();
                furnace = null;
            } else if (furnaceApproach != null) {
                trip.resetApproach(maid);
                furnaceApproach = null;
                triedFurnaceStands.clear();
            }
        }
        boolean needFurnace = count(inventory, Items.FURNACE) == 0
                && !(expedition && furnace != null && (trip.teamProduction()
                        || (!trip.teamDiamondProduction() || hasRaw) && furnaceAccessible(maid, owner, furnace)));
        int stone = count(inventory, stack -> stack.is(Items.COBBLESTONE)
                || stack.is(Items.COBBLED_DEEPSLATE) || stack.is(Items.BLACKSTONE));
        var cobble = Items.COBBLESTONE.getDefaultInstance();
        int stoneNeeded = (needPick ? recipeUnits("stone_pickaxe", cobble) : 0)
                + (needFurnace ? recipeUnits("furnace", cobble) : 0);
        boolean needWoodPick = (expedition ? stone < stoneNeeded : needPick)
                && !hasPick(maid, inventory, expedition ? Math.max(1, stoneNeeded - stone) : 1,
                        Blocks.STONE.defaultBlockState());
        boolean needTable = (needPick || needFurnace) && !findLocalTable(maid, owner, goal, now);
        if (needTable && count(inventory, Items.CRAFTING_TABLE) == 0
                && approachKnownTable(trip, maid, owner, goal, now)) return null;
        boolean makeTable = needTable && count(inventory, Items.CRAFTING_TABLE) == 0;
        int sticksNeeded = (needPick ? recipeUnits("stone_pickaxe", Items.STICK.getDefaultInstance()) : 0)
                + (needWoodPick ? recipeUnits("wooden_pickaxe", Items.STICK.getDefaultInstance()) : 0)
                + (trip.teamDiamondProduction() ? recipeUnits("iron_pickaxe", Items.STICK.getDefaultInstance()) : 0);
        boolean needSticks = count(inventory, Items.STICK) < sticksNeeded;
        var raw = new SimpleContainer(new ItemStack(Items.RAW_IRON));
        var recipe = level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, raw, level);
        if (expedition && recipe.isEmpty()) return "production_iron_recipe_missing";
        int cookingTime = recipe.map(holder -> holder.getCookingTime()).orElse(0);
        long cookingTicks = (long) requestedIngots * cookingTime;
        boolean reserveTable = trip.teamDiamondProduction() && count(inventory, Items.CRAFTING_TABLE) == 0
                && placedTable == null && !makeTable && !needTable;
        int recipePlanks = plankBudget(inventory, sticksNeeded, makeTable || reserveTable, needWoodPick);
        FuelSupply batch = expedition ? batchFuel(inventory, cookingTicks, recipePlanks) : null;
        int planksForFuel = expedition ? (batch == null
                    ? Math.toIntExact(ceilDiv(cookingTicks,
                            Items.OAK_PLANKS.getDefaultInstance().getBurnTime(RecipeType.SMELTING)))
                    : batch.stack().is(ItemTags.PLANKS) ? batch.count() : 0)
                : (fuel(inventory, stack -> !stack.is(ItemTags.PLANKS)) == null ? 1 : 0);
        int planksNeeded = recipePlanks + planksForFuel;

        if (count(inventory, stack -> stack.is(ItemTags.PLANKS)) < planksNeeded) {
            ResourceLocation planks = plankRecipe(inventory);
            if (planks == null) {
                if ((makeTable || reserveTable) && reserveSupply(trip, maid, goal, "crafting_table", 1, now)
                        || needSticks && reserveSupply(trip, maid, goal, "stick", sticksNeeded, now)) return null;
                return gatherWood(trip, maid, owner, goal, now, planksNeeded, "iron_production");
            }
            return craft(trip, maid, goal, planks, null, now);
        }
        if (needSticks) return craft(trip, maid, goal, id("stick"), null, now);

        if (!needWoodPick && stone < stoneNeeded) {
            if (expedition && count(inventory, Items.CRAFTING_TABLE) == 0
                    && recoverPlacedTable(trip, maid, owner, goal, inventory, now)) return null;
            if (expedition && (makeTable || reserveTable)) {
                return craft(trip, maid, goal, id("crafting_table"), null, now);
            }
            return gather(trip, maid, owner, goal, Resource.STONE, now);
        }

        if (makeTable) return craft(trip, maid, goal, id("crafting_table"), null, now);
        if (needTable) {
            resetGathering(trip, maid);
            phase = "placing_crafting_table";
            return prepareStation(trip, maid, owner, goal, "crafting_table", now);
        }
        if (needWoodPick) return craft(trip, maid, goal, id("wooden_pickaxe"), table, now);
        if (needPick) return craft(trip, maid, goal, id("stone_pickaxe"), table, now);
        if (needFurnace) return craft(trip, maid, goal, id("furnace"), table, now);
        if (expedition && batch == null) {
            var planks = plankRecipe(inventory);
            return planks == null ? gatherWood(trip, maid, owner, goal, now, planksForFuel, "furnace_fuel")
                    : craft(trip, maid, goal, planks, null, now);
        }
        if (!hasRaw) {
            int pickSticks = recipeUnits("iron_pickaxe", Items.STICK.getDefaultInstance());
            if (trip.teamDiamondProduction() && !pickSuppliesReady(inventory, pickSticks)) {
                return preparePickSupplies(trip, maid, owner, goal, now, inventory, pickSticks);
            }
            return gather(trip, maid, owner, goal, Resource.ORE, now);
        }
        resetGathering(trip, maid);
        return startSmelting(trip, maid, owner, goal, inventory, batch, now);
    }

    String tickGroupOre(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                        long now, int remaining) {
        if (trip.routeContended(maid)) return "production_navigation_contended";
        if (now < nextAction || !maid.onGround()) return null;
        if (!trip.routeActive() && (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent())) return null;
        return gather(trip, maid, owner, goal, Resource.ORE, now, remaining);
    }

    BlockPos confirmedOre() { return confirmedOre; }

    BlockPos workTarget() { return target; }

    String lastRejection() { return lastRejection; }

    int rejectedTargets() { return rejectedTargets; }
    int workCompleted() { return breaks + crafts + routeSteps + produced; }

    int produced() { return produced; }
    String phase() { return phase; }
    BlockPos minedDiamond() { return minedDiamond; }

    boolean expeditionSuppliesReady(EntityMaid maid) {
        var inventory = AgentCraftAction.backpack(maid);
        return inventory != null && count(inventory, Items.CRAFTING_TABLE) > 0 && count(inventory, Items.STICK) >= 4;
    }

    String prepareExpeditionSupplies(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        return prepareExpeditionSupplies(trip, maid, owner, goal, now, missing -> false);
    }

    String prepareExpeditionSupplies(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                     long now, IntPredicate obtainPeerWood) {
        if (trip.routeContended(maid)) return "production_navigation_contended";
        if (now < nextAction || !maid.onGround()) return null;
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        return preparePickSupplies(trip, maid, owner, goal, now, inventory, 4, obtainPeerWood);
    }

    private static boolean pickSuppliesReady(IItemHandler inventory, int sticks) {
        return count(inventory, Items.CRAFTING_TABLE) > 0 && count(inventory, Items.STICK) >= sticks;
    }

    private String preparePickSupplies(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                       long now, IItemHandler inventory, int sticks) {
        return preparePickSupplies(trip, maid, owner, goal, now, inventory, sticks, missing -> false);
    }

    private String preparePickSupplies(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                       long now, IItemHandler inventory, int sticks, IntPredicate obtainPeerWood) {
        String invalidRecipe = missingBudgetRecipe("stick", "crafting_table");
        if (invalidRecipe != null) return invalidRecipe;
        boolean needsTable = count(inventory, Items.CRAFTING_TABLE) == 0;
        boolean needsSticks = count(inventory, Items.STICK) < sticks;
        if (needsTable && recoverPlacedTable(trip, maid, owner, goal, inventory, now)) return null;
        int planks = plankBudget(inventory, sticks, needsTable, false);
        if (count(inventory, stack -> stack.is(ItemTags.PLANKS)) < planks) {
            var recipe = plankRecipe(inventory);
            if (recipe == null && (needsTable && reserveSupply(trip, maid, goal, "crafting_table", 1, now)
                    || needsSticks && reserveSupply(trip, maid, goal, "stick", sticks, now))) return null;
            return recipe == null ? gatherWood(trip, maid, owner, goal, now, planks, "portable_pick_supplies", obtainPeerWood)
                    : craft(trip, maid, goal, recipe, null, now);
        }
        if (needsSticks) return craft(trip, maid, goal, id("stick"), null, now);
        if (needsTable) return craft(trip, maid, goal, id("crafting_table"), null, now);
        return null;
    }

    private int recipeUnits(String recipe, ItemStack ingredient) {
        var holder = level.getRecipeManager().byKey(id(recipe)).orElseThrow();
        return (int) holder.getIngredients().stream().filter(input -> input.test(ingredient)).count();
    }

    private String missingBudgetRecipe(String... paths) {
        for (String path : paths) {
            var holder = level.getRecipeManager().byKey(id(path)).orElse(null);
            if (holder == null || !(holder instanceof CraftingRecipe recipe)
                    || !recipe.getResultItem(level.registryAccess()).is(BuiltInRegistries.ITEM.get(id(path)))) {
                return "production_budget_recipe_unavailable/recipe=" + path;
            }
        }
        return null;
    }

    private int plankBudget(IItemHandler inventory, int sticks, boolean tableNeeded, boolean woodenPickNeeded) {
        var plank = Items.OAK_PLANKS.getDefaultInstance();
        int missingSticks = Math.max(0, sticks - count(inventory, Items.STICK));
        int sticksPerCraft = level.getRecipeManager().byKey(id("stick")).orElseThrow()
                .getResultItem(level.registryAccess()).getCount();
        return (tableNeeded ? recipeUnits("crafting_table", plank) : 0)
                + (woodenPickNeeded ? recipeUnits("wooden_pickaxe", plank) : 0)
                + Math.toIntExact(ceilDiv(missingSticks, sticksPerCraft)) * recipeUnits("stick", plank);
    }

    private boolean recoverPlacedTable(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                       IItemHandler inventory, long now) {
        var pos = placedTable;
        if (!AgentCraftAction.hasCraftingTableAt(level, maid, pos) || !level.mayInteract(owner, pos)
                || !maid.canDestroyBlock(pos) || !AgentProspectGuard.productionSiteClear(level, maid, pos, pos, furnace)
                || !net.minecraftforge.items.ItemHandlerHelper.insertItemStacked(
                        inventory, Items.CRAFTING_TABLE.getDefaultInstance(), true).isEmpty()) return false;
        resetGathering(trip, maid);
        phase = "recovering_crafting_table";
        var result = AgentResourceAction.breakAndCollect(level, maid, goal, pos, Blocks.CRAFTING_TABLE.defaultBlockState(),
                ItemStack.EMPTY, "station_recovered", "minecraft:crafting_table", "recovered the table placed by this worker");
        placedTable = null;
        if (result.outcome().ok()) {
            breaks++;
            table = null;
            if (AgentGoalService.isTeamGoal(goal)) {
                GroupTeamDelegation.removeStation(level.getServer(), goal.id(), maid.getUUID(),
                        level.dimension().location().toString(), pos);
            }
            teamReceipt(goal, maid, "production_station_recovery", result.outcome().json());
        }
        nextAction = now + 4;
        return true;
    }

    String craftExpeditionPick(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        if (trip.routeContended(maid)) return "production_navigation_contended";
        if (now < nextAction || !maid.onGround()) return null;
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        if (countVanillaIngots(inventory) != 3) return "handed_over_iron_changed";
        return craftDiamondPick(trip, maid, owner, goal, now, inventory);
    }

    private String craftDiamondPick(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                    long now, IItemHandler inventory) {
        String invalidRecipe = missingBudgetRecipe("stick", "crafting_table", "iron_pickaxe");
        if (invalidRecipe != null) return invalidRecipe;
        boolean tableReady = findLocalTable(maid, owner, goal, now);
        boolean tableItem = count(inventory, Items.CRAFTING_TABLE) > 0;
        int sticks = recipeUnits("iron_pickaxe", Items.STICK.getDefaultInstance());
        boolean needsSticks = count(inventory, Items.STICK) < sticks;
        if (!tableReady && !tableItem && approachKnownTable(trip, maid, owner, goal, now)) return null;
        int planks = plankBudget(inventory, sticks, !tableReady && !tableItem, false);
        if (count(inventory, stack -> stack.is(ItemTags.PLANKS)) < planks) {
            var recipe = plankRecipe(inventory);
            if (recipe == null && (!tableReady && !tableItem && reserveSupply(trip, maid, goal, "crafting_table", 1, now)
                    || needsSticks && reserveSupply(trip, maid, goal, "stick", sticks, now))) return null;
            return recipe == null ? gatherWood(trip, maid, owner, goal, now, planks,
                    tableReady || tableItem ? "iron_pick_sticks" : "iron_pick_crafting_table")
                    : craft(trip, maid, goal, recipe, null, now);
        }
        if (needsSticks) return craft(trip, maid, goal, id("stick"), null, now);
        if (!tableReady && !tableItem) return craft(trip, maid, goal, id("crafting_table"), null, now);
        if (!tableReady) {
            resetGathering(trip, maid);
            phase = "placing_crafting_table";
            return prepareStation(trip, maid, owner, goal, "crafting_table", now);
        }
        var pick = level.getRecipeManager().byKey(id("iron_pickaxe")).orElse(null);
        if (pick == null || !(pick instanceof CraftingRecipe recipe)) return "production_iron_pick_recipe_missing";
        var iron = Items.IRON_INGOT.getDefaultInstance();
        var stick = Items.STICK.getDefaultInstance();
        var fixed = AgentCraftAction.craftingInput(3, 3, List.of(iron, iron, iron,
                ItemStack.EMPTY, stick, ItemStack.EMPTY, ItemStack.EMPTY, stick, ItemStack.EMPTY));
        if (!recipe.matches(fixed, level)) return "production_iron_pick_recipe_mismatch";
        var result = recipe.assemble(fixed, level.registryAccess());
        if (!result.is(Items.IRON_PICKAXE) || result.getCount() != 1) return "production_iron_pick_recipe_output";
        if (!AgentCraftAction.canCraft(level, inventory, recipe, true)) {
            return "production_iron_pick_recipe_inputs/iron_ingots_required=3/sticks_required=2";
        }
        return craft(trip, maid, goal, pick.getId(), table, now);
    }

    private boolean findLocalTable(EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        var nearby = AgentCraftAction.hasCraftingTableAt(level, maid, table) && level.mayInteract(owner, table)
                ? table : AgentCraftAction.nearbyCraftingTable(level, maid, pos -> level.mayInteract(owner, pos));
        if (nearby == null) return false;
        table = nearby;
        tableApproach = null;
        AgentGoalService.rememberTeamProductionStation(maid, goal, table, now);
        return true;
    }

    private boolean approachKnownTable(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        if (!trip.teamProduction()) return false;
        if (tableApproach == null) {
            BlockPos feet = maid.blockPosition();
            tableApproach = AgentGoalService.teamProductionStations(maid, goal, "minecraft:crafting_table").stream()
                    .filter(pos -> pos.distSqr(feet) <= 24 * 24 && !unavailableTables.contains(pos))
                    .filter(pos -> level.mayInteract(owner, pos))
                    .filter(pos -> {
                        var state = AgentProductionRoute.loaded(level, pos);
                        return state != null && state.is(Blocks.CRAFTING_TABLE);
                    })
                    .min(Comparator.comparingDouble(feet::distSqr)).orElse(null);
            if (tableApproach == null) return false;
            resetGathering(trip, maid);
        }
        phase = "returning_to_crafting_table";
        var state = AgentProductionRoute.loaded(level, tableApproach);
        if (state != null && state.is(Blocks.CRAFTING_TABLE) && level.mayInteract(owner, tableApproach)
                && trip.approachResource(maid, tableApproach, true, true, now)) return true;
        lastRejection = "production_table_unreachable/target=" + tableApproach.toShortString();
        unavailableTables.add(tableApproach);
        tableApproach = null;
        trip.resetApproach(maid);
        return false;
    }

    private boolean reserveSupply(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal, String item, int minimum, long now) {
        return reserveSupply(trip, maid, goal, item, minimum, now, false);
    }

    private boolean reserveSupply(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal,
                                  String item, int minimum, long now, boolean stockedOnly) {
        if (!AgentGoalService.isTeamGoal(goal) || unavailableSupplies.contains(item)) return false;
        if (item.equals(waitingSupply) && now >= supplyDeadline) {
            unavailableSupplies.add(item);
            return false;
        }
        String key = id(item).toString();
        boolean reserved = stockedOnly
                ? GroupTeamDelegation.reserveStockedMaterial(level.getServer(), goal.id(), maid.getUUID(), key, minimum)
                : GroupTeamDelegation.reserveMaterial(level.getServer(), goal.id(), maid.getUUID(), key, minimum);
        if (!reserved) return false;
        if (!item.equals(waitingSupply)) {
            resetGathering(trip, maid);
            waitingSupply = item;
            supplyDeadline = now + 1200;
        }
        phase = "waiting_for_" + item;
        nextAction = now + 10;
        return true;
    }

    boolean awaitingSupply() { return phase.startsWith("waiting_for_"); }

    private String gatherWood(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                              long now, int planks, String purpose) {
        return gatherWood(trip, maid, owner, goal, now, planks, purpose, missing -> false);
    }

    private String gatherWood(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                              long now, int planks, String purpose, IntPredicate obtainPeerWood) {
        String blocked = gather(trip, maid, owner, goal, Resource.LOG, now);
        if (blocked != null) {
            var inventory = AgentCraftAction.backpack(maid);
            int missing = planks - count(inventory, stack -> stack.is(ItemTags.PLANKS));
            if (blocked.startsWith("production_log_unavailable")) {
                if (woodWaypoint == null && missing > 0 && obtainPeerWood.test(missing)) {
                    phase = "waiting_for_peer_wood";
                    return null;
                }
                if (missing > 0 && reserveWoodSupply(trip, maid, goal, inventory, missing, now)) return null;
                if (expedition && exploreForWood(trip, maid, owner, goal, now)) return null;
            }
        }
        return blocked == null ? null : blocked + "/for=" + purpose + "/planks_required=" + planks;
    }

    private boolean reserveWoodSupply(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal,
                                      IItemHandler inventory, int missing, long now) {
        if (!AgentGoalService.isTeamGoal(goal)) return false;
        for (var plank : BuiltInRegistries.ITEM.getTag(ItemTags.PLANKS).stream().flatMap(tag -> tag.stream()).toList()) {
            var item = plank.value();
            var key = BuiltInRegistries.ITEM.getKey(item);
            if (key.getNamespace().equals("minecraft") && reserveSupply(trip, maid, goal, key.getPath(),
                    count(inventory, item) + missing, now, true)) return true;
        }
        return reserveSupply(trip, maid, goal, "oak_planks", count(inventory, Items.OAK_PLANKS) + missing, now);
    }

    String tickDiamond(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        if (trip.routeContended(maid)) return "production_navigation_contended";
        if (now < nextAction || !AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) return null;
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        if (!hasPick(maid, inventory, Blocks.DIAMOND_ORE.defaultBlockState())) {
            return countVanillaIngots(inventory) >= 3 ? craftDiamondPick(trip, maid, owner, goal, now, inventory)
                    : "production_diamond_pick_worn_out";
        }
        return gather(trip, maid, owner, goal, Resource.DIAMOND, now);
    }

    String tickAcquisition(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                           String item, long now) {
        if (AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) deepestY = Math.min(deepestY, maid.getBlockY());
        if (now < nextAction) return null;
        return switch (item) {
            case "minecraft:iron_ingot" -> tick(trip, maid, owner, goal, now);
            case "minecraft:diamond" -> {
                var inventory = AgentCraftAction.backpack(maid);
                if (inventory == null) yield "backpack_unavailable";
                var ore = Blocks.DIAMOND_ORE.defaultBlockState();
                if (smelting != null) yield tick(trip, maid, owner, goal, now);
                if (hasPick(maid, inventory, ore) || countVanillaIngots(inventory) >= 3) {
                    yield tickDiamond(trip, maid, owner, goal, now);
                }
                yield complete ? "production_diamond_pick_missing/iron_ingots_required=3"
                        : tick(trip, maid, owner, goal, now);
            }
            case "minecraft:raw_iron" -> {
                var inventory = AgentCraftAction.backpack(maid);
                if (inventory == null) yield "backpack_unavailable";
                yield hasPick(maid, inventory, Blocks.IRON_ORE.defaultBlockState())
                        ? gather(trip, maid, owner, goal, Resource.ORE, now)
                        : tick(trip, maid, owner, goal, now);
            }
            case "minecraft:cobblestone", "minecraft:cobbled_deepslate" -> {
                var inventory = AgentCraftAction.backpack(maid);
                if (inventory == null) yield "backpack_unavailable";
                Resource stone = item.equals("minecraft:cobblestone") ? Resource.COBBLESTONE : Resource.COBBLED_DEEPSLATE;
                yield hasPick(maid, inventory, Blocks.STONE.defaultBlockState())
                        ? gather(trip, maid, owner, goal, stone, now)
                        : tick(trip, maid, owner, goal, now);
            }
            default -> throw new IllegalArgumentException(item);
        };
    }

    private String gather(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                          Resource wanted, long now) {
        return gather(trip, maid, owner, goal, wanted, now, -1);
    }

    private String gather(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                          Resource wanted, long now, int groupRemaining) {
        boolean group = groupRemaining >= 0;
        boolean mineral = wanted == Resource.ORE || wanted == Resource.DIAMOND;
        if (trip.teamProduction() && (wanted == Resource.ORE || wanted == Resource.DIAMOND)
                && approachMineFace(trip, maid, owner, goal, wanted, now)) return null;
        if (resource != wanted) {
            resetGathering(trip, maid);
            resource = wanted;
            BlockPos origin = maid.blockPosition();
            if (expedition) {
                query = wanted == Resource.LOG ? woodQuery(goal, origin)
                        : new AgentMaterialQuery(goal.id(), level, origin, wanted.matches, true,
                                pos -> true, new ChunkPos(origin), 4, true);
            } else if (group && maid.hasRestriction()) {
                int radius = Math.min(AgentMaterialQuery.MAX_CHUNK_RADIUS,
                        (int) Math.ceil(maid.getRestrictRadius() / 16.0));
                query = new AgentMaterialQuery(goal.id(), level, origin, wanted.matches, maid::isWithinRestriction,
                        new ChunkPos(maid.getRestrictCenter()), radius);
            } else {
                query = new AgentMaterialQuery(goal.id(), level, origin, wanted.matches);
            }
        }
        phase = switch (wanted) {
            case LOG -> "gathering_wood";
            case STONE, COBBLESTONE, COBBLED_DEEPSLATE -> "gathering_stone";
            case ORE -> "gathering_iron_ore";
            case DIAMOND -> "gathering_diamond_ore";
        };
        BlockPos from = maid.blockPosition();
        if (expedition) trip.rememberPassageStand(maid);
        if (target == null) {
            if (wanted == Resource.LOG && (expedition || localTrunk != null)) {
                var saved = AgentGoalSavedData.get(level.getServer());
                var known = sharesTrunks(goal) ? saved.confirmedTrunks(goal, trunkExpedition)
                        : localTrunk == null ? List.<AgentNaturalTrunk>of() : List.of(localTrunk);
                woodTarget = known.stream()
                        .filter(trunk -> AgentProductionRoute.loaded(level, trunk.next()) == null || trunk.canContinue(level))
                        .filter(trunk -> !unavailableLogs.contains(trunk.next()))
                        .min(Comparator.comparingDouble(trunk -> from.distSqr(trunk.next()))).orElse(null);
                if (woodTarget != null) {
                    target = woodTarget.next();
                    traceNavigation(trip, maid, goal, "wood_target_selected", "confirmed_trunk_continuation", target);
                }
            } else if (wanted == Resource.LOG && nextTrunkLog != null) {
                if (!unavailableLogs.contains(nextTrunkLog)
                        && AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), nextTrunkLog)
                        && AgentToolUse.hit(level, maid, nextTrunkLog, null) != null) {
                    target = nextTrunkLog;
                }
                nextTrunkLog = null;
            }
            if (target == null && expedition && (wanted == Resource.ORE || wanted == Resource.DIAMOND)) {
                target = query.next(from, now, candidate -> trip.approachCost(maid, candidate));
            } else if (target == null) {
                target = trip.teamProduction() && (wanted == Resource.ORE || wanted == Resource.DIAMOND)
                        ? query.next(from, now, pos -> oreApproachCost(trip, maid, pos))
                        : query.next(from, now);
            }
            if (target == null) {
                if (!query.exhausted()) return null;
                if (group && maid.hasRestriction()) return "mining_home_ore_exhausted";
                return "production_" + wanted.name().toLowerCase(java.util.Locale.ROOT)
                        + "_unavailable/from=" + from.toShortString()
                        + (lastRejection.isEmpty() ? "" : "/last_rejection=" + lastRejection);
            }
            if (wanted == Resource.LOG) {
                if (++woodTargets > MAX_TARGETS) return "production_surface_log_budget_exhausted";
                if (expedition && woodTarget == null) {
                    var trunk = rootedTrunk(target);
                    if (trunk.isEmpty()) return reject(trip, maid, "log_no_natural_crown");
                    var root = AgentProductionRoute.loaded(level, target);
                    woodTarget = new AgentNaturalTrunk(BuiltInRegistries.BLOCK.getKey(root.getBlock()), trunk, 0);
                    traceNavigation(trip, maid, goal, "wood_target_selected", "natural_trunk", target);
                }
            } else if (++targets > MAX_TARGETS) {
                return "production_target_budget_exhausted";
            }
            bestTargetDistance = AgentProductionRoute.mineDistance(from, target);
            if (trip.teamProduction() && (wanted == Resource.ORE || wanted == Resource.DIAMOND)) {
                mineProgress(maid, goal, "production_mine_target", 0, 0, 0);
            }
            if (wanted == Resource.DIAMOND) traceNavigation(trip, maid, goal, "diamond_route_target", "target_selected", null);
        }
        if (AgentGoalService.isTeamGoal(goal)
                && AgentGoalService.resourceClaimedByPeer(level.getServer(), maid.getUUID(), level, target, null)) {
            return reject(trip, maid, "team_resource_claimed");
        }
        if (group && !maid.isWithinRestriction(target)) return reject(trip, maid, "mining_ore_outside_home");
        var state = AgentProductionRoute.loaded(level, target);
        if (state != null && !wanted.matches.test(state)) return reject(trip, maid, "resource_changed");
        if (woodTarget != null && state != null && !woodTarget.canContinue(level)) {
            return reject(trip, maid, "confirmed_trunk_changed");
        }
        if (wanted == Resource.LOG && (!maid.isWithinRestriction(target) || !level.mayInteract(owner, target))) {
            traceNavigation(trip, maid, goal, "wood_target_rejected", "wood_interaction_denied", target);
            return reject(trip, maid, "wood_interaction_denied");
        }
        if ((group || expedition) && state != null && (wanted == Resource.ORE || wanted == Resource.DIAMOND)) confirmedOre = target;
        if (workSideStand != null && waitForWorkSide(trip, maid, owner, now)) return null;
        var workHit = state == null ? null : AgentToolUse.hit(level, maid, target, null);
        if (workHit != null && !target.equals(from.below()) && !target.equals(from.above(2))
                && AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)) {
            trip.resetApproach(maid);
            if ((expedition && trip.protectsPassage(target)) || !owner.mayBuild()
                    || !level.mayInteract(owner, target) || !maid.canDestroyBlock(target)) {
                return reject(trip, maid, "resource_protected_or_unsafe");
            }
            if (waitForWorkAccess(trip, maid, owner, goal, target, workHit, true, true, now)) {
                logWork = null;
                return null;
            }
            if (!mayBreak(maid, owner, target)) return reject(trip, maid, "resource_protected_or_unsafe");
            if (woodTarget != null && woodTarget.cut() > 0 && supportTrunkDrop(trip, maid, owner, goal)) {
                logWork = null;
                nextAction = now + 4;
                return null;
            }
            if (breakBudgetExhausted(trip)) return "production_break_budget_exhausted";
            if (trip.teamDiamondProduction() && wanted == Resource.DIAMOND
                    && !target.equals(approachedDiamond)) {
                mineProgress(maid, goal, "production_diamond_reached", 0, 0, 0);
                approachedDiamond = target;
                nextAction = now + 10;
                return null;
            }
            int diamondsBefore = wanted == Resource.DIAMOND ? count(AgentCraftAction.backpack(maid), Items.DIAMOND) : 0;
            var result = wanted == Resource.LOG ? harvestWood(maid, goal, state, now)
                    : wanted == Resource.DIAMOND ? AgentResourceAction.mineDiamond(level, maid, goal, target)
                    : groupRemaining > 0
                    ? AgentResourceAction.mineIron(level, maid, goal, target, groupRemaining)
                    : AgentResourceAction.gather(level, maid, goal, target);
            if (result == null) return null; // The log is still being worked.
            if (!result.ok()) return reject(trip, maid, result.reason());
            breaks++;
            var harvest = JsonParser.parseString(result.json()).getAsJsonObject();
            if (expedition && wanted == Resource.LOG) traceExpedition(goal, maid, "wood_harvest", result.json());
            if (woodTarget != null) {
                var remaining = woodTarget.afterHarvest();
                if (sharesTrunks(goal)) {
                    AgentGoalSavedData.get(level.getServer()).rememberTrunk(goal, trunkExpedition, remaining);
                } else {
                    localTrunk = remaining.next() == null ? null : remaining;
                }
            } else if (wanted == Resource.LOG) {
                var above = AgentProductionRoute.loaded(level, target.above());
                if (above != null && Resource.LOG.matches.test(above)) nextTrunkLog = target.above();
            }
            if (wanted == Resource.DIAMOND) {
                traceExpedition(goal, maid, "diamond_break", result.json());
                if (count(AgentCraftAction.backpack(maid), Items.DIAMOND) != diamondsBefore + 1
                        || harvest.getAsJsonObject("pickup").get("proven_items").getAsInt() != 1) {
                    return reject(trip, maid, "diamond_drop_not_collected");
                }
                minedDiamond = target;
            }
            if (trip.teamProduction() && (wanted == Resource.ORE || wanted == Resource.DIAMOND)) {
                breakCheckpoint = breaks;
                rememberMineFace(trip, goal);
            }
            harvests.put(wanted, harvest);
            teamReceipt(goal, maid, "production_break", result.json());
            nextAction = now + 8;
            clearTarget(trip, maid);
            return null;
        }
        if (wanted == Resource.LOG) {
            logWork = null;
            phase = "approaching_wood";
            if (!steps.isEmpty()) {
                if (!from.equals(steps.getFirst()) && trip.walkWoodStep(maid, owner, steps.getFirst(), now)) return null;
                steps.clear();
                trip.resetApproach(maid);
            }
            if (trip.approachWood(maid, owner, target, expedition || group, now)) return null;
            if (woodTarget != null && woodTarget.cut() > 0 && stepUpToTrunk(trip, maid, owner, goal)) return null;
            traceNavigation(trip, maid, goal, "wood_target_rejected", "surface_route_unreachable", target);
            return reject(trip, maid, "surface_route_unreachable");
        }
        if (!steps.isEmpty()) return followSteps(trip, maid, owner, goal, now, group);

        boolean distant = AgentProductionRoute.horizontal(from, target) > 12;
        boolean miningPassage = expedition && mineral;
        // Once the cut starts, plan from the actual tread. A fresh walking hop can
        // climb the old route for a horizontal gain that loses all of the depth gained.
        if ((!miningPassage || walkedMineStands.isEmpty())
                && trip.approachResource(maid, target, distant && (!miningPassage || level.canSeeSky(from)),
                        expedition || group, now)) return null;
        trip.resetApproach(maid);
        if (!expedition && distant) return reject(trip, maid, "surface_route_unreachable");
        if (expedition && ++routePlansForTarget > 32) return reject(trip, maid, "target_route_budget_exhausted");
        if (routePlans >= (expedition ? 96 : MAX_ROUTE_PLANS)) return "production_route_budget_exhausted";
        if (!expedition) routePlans++;
        String supportItem = miningPassage ? worksiteSupportItem(maid) : null;
        AgentProductionRoute.Terrain terrain = (start, stand) -> {
            if (failedRouteStands.contains(stand)
                    || expedition && (!maid.isWithinRestriction(stand) || !level.mayInteract(owner, stand))) return null;
            var step = AgentProductionRoute.step(level, start, stand, target, supportItem != null);
            return step != null && step.clearance().stream().noneMatch(cell -> deniedClearance.contains(cell)
                    || expedition && (trip.protectsPassage(cell) || !maid.isWithinRestriction(cell)
                            || !level.mayInteract(owner, cell)))
                    && (step.supportToPlace() == null || passageSupportAllowed(trip, maid, owner, step.supportToPlace()))
                    && (!group || (maid.isWithinRestriction(stand)
                    && step.clearance().stream().noneMatch(this::isIronOre))) ? step : null;
        };
        if (miningPassage) {
            walkedMineStands.add(from.immutable());
            steps.addAll(AgentProductionRoute.planToward(from, target, terrain, walkedMineStands));
        } else if (expedition && (Math.abs(from.getY() - target.getY()) > 24 || distant)) {
            steps.addAll(AgentProductionRoute.planToward(from, target, terrain));
        } else {
            steps.addAll(expedition ? AgentProductionRoute.planPassage(from, target, terrain)
                    : AgentProductionRoute.plan(from, target, terrain));
        }
        if (steps.isEmpty()) return reject(trip, maid, "no_supported_route");
        if (expedition) routePlans++;
        segmentStart = from.immutable();
        segmentStartBreaks = breaks;
        if (wanted == Resource.DIAMOND) {
            traceNavigation(trip, maid, goal, "diamond_route_planned", "supported_steps", steps.getFirst());
        }
        return followSteps(trip, maid, owner, goal, now, group);
    }

    private AgentResourceAction.Outcome harvestWood(EntityMaid maid, AgentGoal goal,
                                                     BlockState state, long now) {
        ItemStack tool = maid.getMainHandItem();
        boolean axeInHand = AgentResourceAction.toolAllowed(AgentResourceAction.Kind.LOG, tool, state);
        if (!axeInHand) {
            String axe = AgentResourceAction.compatibleBackpackTool(maid, AgentResourceAction.Kind.LOG, state);
            if (axe != null) {
                var equipped = AgentResourceAction.equip(maid, goal, axe);
                if (equipped.ok()) {
                    tool = maid.getMainHandItem();
                    axeInHand = true;
                }
            }
        }
        if (woodTarget == null && (logWork == null || !logWork.target().equals(target))) {
            var trunk = rootedTrunk(target);
            if (!trunk.isEmpty()) {
                woodTarget = new AgentNaturalTrunk(BuiltInRegistries.BLOCK.getKey(state.getBlock()), trunk, 0);
            }
        }
        if (woodTarget == null && !axeInHand) {
            return AgentResourceAction.Outcome.fail("log_no_natural_crown", goal.id());
        }
        // Keep an unrelated tool equipped for the next job and do this work by hand.
        if (!axeInHand) tool = ItemStack.EMPTY;
        if (state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) {
            return AgentResourceAction.Outcome.fail("correct_tool_required", goal.id());
        }
        if (!AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) {
            logWork = null;
            return null;
        }
        BlockPos stand = maid.blockPosition();
        if (logWork == null || !logWork.target().equals(target) || !logWork.stand().equals(stand)
                || logWork.state() != state || logWork.tool() != tool || now > logWork.lastTick() + 20) {
            var player = AgentToolUse.proxy(level, maid);
            player.setOnGround(true);
            player.setItemInHand(InteractionHand.MAIN_HAND, tool.copy());
            float speed = state.getDestroyProgress(player, level, target);
            if (!(speed > 0)) return AgentResourceAction.Outcome.fail("target_not_breakable", goal.id());
            logWork = new LogWork(target, stand, state, tool, now, speed, speed);
            maid.swing(InteractionHand.MAIN_HAND);
        } else {
            double progress = logWork.progress() + (now - logWork.lastTick()) * logWork.speed();
            logWork = new LogWork(target, stand, state, tool, now, progress, logWork.speed());
        }
        if (logWork.progress() < 1) return null;
        return woodTarget == null ? AgentResourceAction.gather(level, maid, goal, target)
                : AgentResourceAction.harvestTrunkLog(level, maid, goal, woodTarget, state, tool);
    }

    private boolean waitForWorkSide(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, long now) {
        if (!maid.blockPosition().equals(workSideStand) && trip.walkWoodStep(maid, owner, workSideStand, now)) {
            return true;
        }
        trip.resetApproach(maid);
        workSideStand = null;
        return false;
    }

    private boolean waitForWorkAccess(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                      BlockPos block, BlockHitResult hit, boolean breaksBlock, boolean canSidestep,
                                      long now) {
        var occupant = breaksBlock ? AgentProspectGuard.productionSupportOccupant(level, maid, block) : null;
        var blocker = occupant != null ? occupant : AgentToolUse.blockingEntity(level, maid, maid.getEyePosition(),
                hit.getLocation());
        if (blocker == null) {
            if (blockerId != -1) traceWorkBlocker(goal, maid, block, null, "work_access_clear", null);
            blockerId = -1;
            blockerFeet = null;
            retryWorkSideAt = 0;
            return false;
        }
        if (blocker.getId() != blockerId || !blocker.blockPosition().equals(blockerFeet)) {
            traceWorkBlocker(goal, maid, block, blocker, "work_access_blocked", null);
            blockerId = blocker.getId();
            blockerFeet = blocker.blockPosition();
        }
        if (occupant != null || !canSidestep || now < retryWorkSideAt) return true;
        retryWorkSideAt = now + 20;
        var from = maid.blockPosition();
        for (var stand : AgentReachInteract.standCandidates(level, block, breaksBlock, maid.getEyeHeight(), maid, null)
                .stream().sorted(Comparator.comparingDouble(from::distSqr)).toList()) {
            if (stand.equals(from) || breaksBlock && stand.equals(block.above())
                    || !maid.isWithinRestriction(stand) || !level.mayInteract(owner, stand)) continue;
            double height = AgentScoutObservation.standHeight(level, stand);
            Vec3 bottom = new Vec3(stand.getX() + 0.5D, height, stand.getZ() + 0.5D);
            var body = maid.getBoundingBox().move(bottom.subtract(maid.position()));
            if (!level.getEntities(maid, body, entity -> entity.isAlive() && entity.isPickable()
                    && !entity.isSpectator()).isEmpty()) continue;
            Vec3 eye = bottom.add(0, maid.getEyeHeight(), 0);
            var sideHit = AgentToolUse.hit(level, maid, eye, block, null, AgentResourceAction.MAX_REACH);
            if (sideHit == null || AgentToolUse.blockingEntity(level, maid, eye, sideHit.getLocation()) != null) continue;
            if (trip.walkWoodStep(maid, owner, stand, now)) {
                workSideStand = stand;
                traceWorkBlocker(goal, maid, block, blocker, "work_access_sidestepping", stand);
                break;
            }
        }
        return true;
    }

    private void traceWorkBlocker(AgentGoal goal, EntityMaid maid, BlockPos block, Entity blocker,
                                  String event, BlockPos stand) {
        var detail = new JsonObject();
        detail.addProperty("target", block.toShortString());
        detail.addProperty("from", maid.blockPosition().toShortString());
        detail.addProperty("blocker_id", blocker == null ? blockerId : blocker.getId());
        if (blockerFeet != null) detail.addProperty("previous_blocker_feet", blockerFeet.toShortString());
        if (blocker != null) {
            detail.addProperty("blocker_uuid", blocker.getUUID().toString());
            detail.addProperty("blocker_feet", blocker.blockPosition().toShortString());
            detail.addProperty("blocker_bounds", blocker.getBoundingBox().toString());
        }
        if (stand != null) detail.addProperty("side_stand", stand.toShortString());
        if (AgentGoalService.isTeamGoal(goal)) {
            GroupTeamDelegation.recordReceipt(level.getServer(), goal.id(), maid.getUUID(),
                    goal.id() + "/" + event + "/" + level.getGameTime(), detail.toString());
        }
        if (expedition) traceExpedition(goal, maid, event, detail.toString());
    }

    private boolean waitForStationAccess(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                         BlockPos station, long now) {
        if (!level.mayInteract(owner, station)) return false;
        if (workSideStand != null && waitForWorkSide(trip, maid, owner, now)) return true;
        var hit = AgentToolUse.hit(level, maid, station, null);
        return hit != null && waitForWorkAccess(trip, maid, owner, goal, station, hit, false, true, now);
    }

    private static int mineDistance(BlockPos stand, BlockPos ore) {
        return AgentProductionRoute.horizontal(stand, ore) + Math.abs(stand.getY() - ore.getY());
    }

    private int oreApproachCost(AgentMaterialRun trip, EntityMaid maid, BlockPos ore) {
        int walking = trip.approachCost(maid, ore);
        return walking == Integer.MAX_VALUE ? 100 + mineDistance(maid.blockPosition(), ore) : walking;
    }

    private void mineProgress(EntityMaid maid, AgentGoal goal, String event, int descent, int progress, int cuts) {
        var detail = new JsonObject();
        var block = AgentProductionRoute.loaded(level, target);
        var feet = maid.blockPosition();
        detail.addProperty("target", target.toShortString());
        if (block != null) detail.addProperty("block", BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString());
        detail.addProperty("reached", feet.toShortString());
        if ("production_route_segment".equals(event)) {
            detail.addProperty("segment_entry", segmentStart.toShortString());
            detail.addProperty("segment_displacement", mineDistance(feet, segmentStart));
            detail.addProperty("segment_cut_progress", AgentProductionRoute.mineDistance(segmentStart, target)
                    - AgentProductionRoute.mineDistance(feet, target));
        }
        detail.addProperty("net_descent", descent);
        detail.addProperty("remaining_distance", mineDistance(feet, target));
        detail.addProperty("segment_progress", progress);
        detail.addProperty("segment_breaks", cuts);
        detail.addProperty("blocks_broken", breaks);
        detail.addProperty("deepest_y", deepestY);
        detail.addProperty("route_steps", routeSteps);
        var hand = maid.getMainHandItem();
        detail.addProperty("held_item", BuiltInRegistries.ITEM.getKey(hand.getItem()).toString());
        detail.addProperty("held_damage", hand.getDamageValue());
        detail.addProperty("held_tool_matches_ore", block != null && hand.isCorrectToolForDrops(block));
        teamReceipt(goal, maid, event, detail.toString());
    }

    private void rememberMineFace(AgentMaterialRun trip, AgentGoal goal) {
        AgentGoalSavedData.get(level.getServer()).rememberTeamMineFace(goal, resource.name(), target, trip.teamMineTrail());
    }

    private boolean approachMineFace(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner,
                                     AgentGoal goal, Resource wanted, long now) {
        if (relayResource != wanted) {
            relayResource = wanted;
            relayStand = null;
            var data = AgentGoalSavedData.get(level.getServer());
            mineFace = data.teamMineFace(goal, wanted.name());
            if (mineFace == null && wanted == Resource.DIAMOND) mineFace = data.teamMineFace(goal, Resource.ORE.name());
            if (mineFace != null) trip.rememberPassageTrail(mineFace.trail());
            relayIndex = -1;
        }
        if (mineFace == null) return false;
        var feet = maid.blockPosition();
        var trail = mineFace.trail();
        if (relayStand != null) {
            if (!feet.equals(relayStand) && trip.walkStep(maid, relayStand, now)) return true;
            trip.resetApproach(maid);
            relayStand = null;
        }
        if (!feet.equals(trail.get(trail.size() - 1))) {
            int checked = 0;
            for (int i = trail.size() - 1; i > relayIndex && checked < 12; i--) {
                var stand = trail.get(i);
                if (stand.equals(feet) || stand.distSqr(feet) > 24 * 24 || !maid.isWithinRestriction(stand)
                        || !level.mayInteract(owner, stand) || !AgentScoutObservation.isUsableStand(level, stand)) continue;
                checked++;
                if (trip.walkStep(maid, stand, now)) {
                    relayStand = stand;
                    relayIndex = i;
                    return true;
                }
                trip.resetApproach(maid);
            }
        }
        var remembered = mineFace.ore();
        var block = AgentProductionRoute.loaded(level, remembered);
        mineFace = null;
        if ((relayIndex >= 0 || trail.get(trail.size() - 1).equals(feet)) && block != null && wanted.matches.test(block)) {
            resetGathering(trip, maid);
            resource = wanted;
            query = new AgentMaterialQuery(goal.id(), level, feet, wanted.matches, true,
                    pos -> !pos.equals(remembered), new ChunkPos(feet), 4, true);
            target = remembered;
            bestTargetDistance = AgentProductionRoute.mineDistance(feet, remembered);
            walkedMineStands.add(feet.immutable());
            mineProgress(maid, goal, "production_mine_resumed", 0, 0, 0);
        }
        return false;
    }

    private AgentMaterialQuery woodQuery(AgentGoal goal, BlockPos origin) {
        if (woodSearchOrigin == null) woodSearchOrigin = origin;
        return new AgentMaterialQuery(goal.id(), level, origin, Resource.LOG.matches, true, pos -> {
            return !unavailableLogs.contains(pos) && naturalRootSoil(pos);
        }, new ChunkPos(origin), 4, true);
    }


    private boolean naturalRootSoil(BlockPos root) {
        return AgentNaturalTrunk.hasNaturalSoil(level, root);
    }

    private boolean sharesTrunks(AgentGoal goal) {
        return trunkExpedition != null || AgentGoalService.isTeamGoal(goal);
    }

    private List<BlockPos> rootedTrunk(BlockPos root) {
        var base = AgentProductionRoute.loaded(level, root);
        if (base == null || !Resource.LOG.matches.test(base) || !naturalRootSoil(root)
                || plankRecipe(base.getBlock().asItem().getDefaultInstance()) == null) return List.of();
        return AgentNaturalTrunk.findRooted(level, root);
    }

    private boolean stepUpToTrunk(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal) {
        BlockPos feet = maid.blockPosition();
        if (target.getY() <= feet.getY() + 2 || AgentProductionRoute.horizontal(feet, target) > 4
                || routeSteps >= MAX_ROUTE_STEPS) return false;
        String supportItem = worksiteSupportItem(maid);
        if (supportItem == null) return false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos stand = feet.relative(side).above();
            if (stand.distSqr(target) >= feet.distSqr(target) || !maid.isWithinRestriction(stand)
                    || !level.mayInteract(owner, stand)) continue;
            var step = AgentProductionRoute.step(level, feet, stand, target, true);
            if (step == null || !step.clearance().isEmpty() || step.supportToPlace() == null
                    || woodTarget.logs().contains(step.supportToPlace())
                    || !passageSupportAllowed(trip, maid, owner, step.supportToPlace())) continue;
            var placed = AgentCraftAction.placeBasic(level, maid, goal, supportItem, step.supportToPlace());
            if (!placed.ok()) continue;
            teamReceipt(goal, maid, "production_wood_support", placed.json());
            routeSteps++;
            trip.resetApproach(maid);
            steps.add(stand);
            return true;
        }
        return false;
    }

    private boolean supportTrunkDrop(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal) {
        // Restore a solid catch surface inside the harvested column if the original
        // drop guard would now see an open shaft. Every placement spends a carried block.
        for (int depth = 1; depth <= AgentProspectGuard.MAX_SAFE_DROP; depth++) {
            if (AgentProductionRoute.solidSupport(level, target.below(depth))) return false;
        }
        String supportItem = worksiteSupportItem(maid);
        if (supportItem == null) return false;
        for (int i = 0; i < woodTarget.cut(); i++) {
            BlockPos support = woodTarget.logs().get(i);
            var state = AgentProductionRoute.loaded(level, support);
            if (support.getX() != target.getX() || support.getZ() != target.getZ() || support.getY() >= target.getY()
                    || state == null || !state.isAir()
                    || !AgentProductionRoute.solidSupport(level, support.below())
                    || !passageSupportAllowed(trip, maid, owner, support)) continue;
            var placed = AgentCraftAction.placeBasic(level, maid, goal, supportItem, support);
            if (!placed.ok()) continue;
            teamReceipt(goal, maid, "production_wood_support", placed.json());
            return true;
        }
        return false;
    }

    private boolean exploreForWood(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        phase = "searching_next_woodland";
        BlockPos feet = maid.blockPosition();
        if (woodWaypoint != null) {
            if (maid.onGround() && feet.equals(woodWaypoint)) {
                traceNavigation(trip, maid, goal, "wood_search_arrived", "scanning_from_reached_stand", feet);
                trip.resetApproach(maid);
                woodWaypoint = null;
                woodJourney = null;
                close();
                query = woodQuery(goal, feet);
                return true;
            }
            if (trip.walkWoodStep(maid, owner, woodWaypoint, now)) return true;
            traceNavigation(trip, maid, goal, "wood_search_rejected", "waypoint_unreachable", woodWaypoint);
            woodWaypoint = null;
            woodJourney = null;
            trip.resetApproach(maid);
        }
        if (woodSearchLegs >= MAX_WOOD_SEARCH_LEGS) return false;
        BlockPos direction = WOOD_SEARCH_OFFSETS.get((woodSearchLegs / 2) % WOOD_SEARCH_OFFSETS.size());
        BlockPos destination = woodSearchOrigin.offset(direction);
        if (woodJourney == null || !woodJourney.matches(feet, destination)) {
            woodJourney = new AgentSurfaceJourney(feet, destination, false);
        }
        if (!woodJourney.advance((x, z) -> AgentSurfaceJourney.surface(level, x, z), triedWoodWaypoints::contains)) return true;
        woodSearchLegs++;
        for (var stand : woodJourney.waypoints().stream().filter(pos -> pos.distSqr(feet) >= 36)
                .filter(pos -> !triedWoodWaypoints.contains(pos)).limit(12).toList()) {
            triedWoodWaypoints.add(stand);
            if (!maid.isWithinRestriction(stand) || !level.mayInteract(owner, stand)) continue;
            var path = AgentMaterialRun.pathTo(maid, level, stand, true, true);
            if (path == null || !AgentMaterialRun.reversible(level, path, maid)
                    || !AgentMaterialRun.interactionPathAllowed(level, maid, owner, path)) continue;
            woodWaypoint = stand;
            traceNavigation(trip, maid, goal, "wood_search_departed", "next_loaded_surface_stand", stand);
            return true;
        }
        woodJourney = null;
        return true;
    }

    private boolean isIronOre(BlockPos pos) {
        var state = AgentProductionRoute.loaded(level, pos);
        return state != null && Resource.ORE.matches.test(state);
    }

    private String followSteps(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now,
                               boolean group) {
        BlockPos from = maid.blockPosition();
        BlockPos stand = steps.getFirst();
        if (from.equals(stand)) {
            trip.resetApproach(maid);
            steps.removeFirst();
            routeSteps++;
            if (miningPassage()) walkedMineStands.add(from.immutable());
            if (miningPassage() && steps.isEmpty()) {
                int remaining = mineDistance(from, target);
                mineProgress(maid, goal, "production_route_segment", segmentStart.getY() - from.getY(),
                        mineDistance(segmentStart, target) - remaining, breaks - segmentStartBreaks);
                int cutDistance = AgentProductionRoute.mineDistance(from, target);
                if (trip.teamProduction() && cutDistance < bestTargetDistance) {
                    bestTargetDistance = cutDistance;
                    breakCheckpoint = breaks;
                    rememberMineFace(trip, goal);
                }
            }
            if (steps.isEmpty() && !expedition) return reject(trip, maid, "route_ended_without_access");
            return null;
        }
        if (routeSteps >= (expedition ? 384 : MAX_ROUTE_STEPS)) return "production_step_budget_exhausted";
        if (trip.routeActive()) return walkProductionStep(trip, maid, stand, now);
        String supportItem = miningPassage() ? worksiteSupportItem(maid) : null;
        var step = AgentProductionRoute.step(level, from, stand, target, supportItem != null);
        if (step == null) return retryExpeditionStand(trip, maid, stand, "route_terrain_changed");
        if (step.clearance().isEmpty()) {
            BlockPos support = step.supportToPlace();
            if (support == null) return walkProductionStep(trip, maid, stand, now);
            if (!passageSupportAllowed(trip, maid, owner, support)) {
                return retryExpeditionStand(trip, maid, stand, "route_support_denied");
            }
            var placed = AgentCraftAction.placeBasic(level, maid, goal, supportItem, support);
            if (!placed.ok()) return retryExpeditionStand(trip, maid, stand, placed.reason());
            teamReceipt(goal, maid, "production_route_support", placed.json());
            nextAction = now + 4;
            return null;
        }
        if (breakBudgetExhausted(trip)) return "production_break_budget_exhausted";
        BlockPos obstruction = step.clearance().get(0);
        var hit = AgentToolUse.hit(level, maid, obstruction, null);
        if ((expedition && trip.protectsPassage(obstruction))
                || hit == null || !owner.mayBuild() || !level.mayInteract(owner, obstruction)
                || !maid.canDestroyBlock(obstruction)
                || (group && (isIronOre(obstruction) || !maid.isWithinRestriction(obstruction)))) {
            deniedClearance.add(obstruction);
            steps.clear();
            lastRejection = "route_clearance_denied";
            return null;
        }
        if (waitForWorkAccess(trip, maid, owner, goal, obstruction, hit, true, true, now)) {
            if (workSideStand != null) steps.clear(); // The next cut must be planned from the new tread.
            return null;
        }
        if (!mayBreak(maid, owner, obstruction)) {
            deniedClearance.add(obstruction);
            steps.clear();
            lastRejection = "route_clearance_denied";
            return null;
        }
        var state = AgentProductionRoute.loaded(level, obstruction);
        if (expedition && state.is(BlockTags.MINEABLE_WITH_PICKAXE)) {
            var inventory = AgentCraftAction.backpack(maid);
            var reservedOre = switch (resource) {
                case DIAMOND -> Blocks.DIAMOND_ORE.defaultBlockState();
                case ORE -> Blocks.IRON_ORE.defaultBlockState();
                default -> null;
            };
            int slot = AgentPickaxeReserve.clearanceSlot(maid.getMainHandItem(), inventory, state, reservedOre);
            if (slot == -2) return retryExpeditionStand(trip, maid, stand,
                    "production_clearance_pick_required/target=" + obstruction.toShortString());
            if (slot >= 0) {
                var equipped = AgentResourceAction.equipSlot(maid, goal, slot);
                if (!equipped.ok()) return equipped.reason();
            }
        }
        var result = miningPassage() && !state.is(BlockTags.MINEABLE_WITH_PICKAXE)
                && maid.getMainHandItem().is(ItemTags.PICKAXES)
                ? AgentResourceAction.breakAndCollect(level, maid, goal, obstruction, state, ItemStack.EMPTY,
                        "broken", null, "natural soil cleared by hand").outcome()
                : AgentResourceAction.breakRegisteredBlock(level, maid, goal, obstruction, state);
        if (!result.ok()) return reject(trip, maid, result.reason());
        breaks++;
        if (trip.teamProduction() && (resource == Resource.ORE || resource == Resource.DIAMOND)
                && breaks - segmentStartBreaks == 1) {
            teamReceipt(goal, maid, "production_route_clearance", result.json());
        }
        nextAction = now + 8;
        return null;
    }

    private String walkProductionStep(AgentMaterialRun trip, EntityMaid maid, BlockPos stand, long now) {
        boolean moving = miningPassage() ? trip.walkCutStep(maid, stand, now) : trip.walkStep(maid, stand, now);
        return moving ? null : retryExpeditionStand(trip, maid, stand, "route_step_unreachable");
    }

    private boolean miningPassage() {
        return expedition && (resource == Resource.ORE || resource == Resource.DIAMOND);
    }

    private boolean passageSupportAllowed(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, BlockPos support) {
        return !trip.placementBlocksPassage(support) && maid.isWithinRestriction(support)
                && level.mayInteract(owner, support);
    }

    private String retryExpeditionStand(AgentMaterialRun trip, EntityMaid maid, BlockPos stand, String reason) {
        if (!expedition || !failedRouteStands.add(stand)) return reject(trip, maid, reason);
        lastRejection = reason;
        trip.resetApproach(maid);
        steps.clear();
        return null;
    }

    private boolean mayBreak(EntityMaid maid, ServerPlayer owner, BlockPos pos) {
        return owner.mayBuild() && level.mayInteract(owner, pos) && maid.canDestroyBlock(pos)
                && AgentProspectGuard.productionWorksiteClear(level, maid, pos, table, expedition ? furnace : null);
    }

    private int breakBudget() { return expedition ? 360 : MAX_BREAKS; }

    private boolean breakBudgetExhausted(AgentMaterialRun trip) {
        // Renew clearance only after progress toward the same physical target.
        // Route-plan, target and walking limits still apply to the whole run.
        return breaks - (trip.teamProduction() ? breakCheckpoint : 0) >= breakBudget();
    }

    static boolean mayBreak(ServerLevel level, EntityMaid maid, ServerPlayer owner, BlockPos pos, BlockPos table) {
        return level.mayInteract(owner, pos) && maid.canDestroyBlock(pos)
                && AgentProspectGuard.productionSiteClear(level, maid, pos, table);
    }

    private String craft(AgentMaterialRun trip, EntityMaid maid, AgentGoal goal, ResourceLocation recipe,
                         BlockPos workstation, long now) {
        if (workstation != null) {
            var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
            if (owner != null && waitForStationAccess(trip, maid, owner, goal, workstation, now)) return null;
        }
        resetGathering(trip, maid);
        phase = "crafting_" + recipe.getPath();
        var outcome = AgentCraftAction.craftAt(level, maid, goal, recipe.toString(), workstation);
        if (!outcome.ok()) return outcome.reason();
        if (expedition && recipe.equals(id("iron_pickaxe"))) {
            craftedPick = "minecraft:iron_pickaxe";
            traceExpedition(goal, maid, "iron_pick_craft", outcome.json());
        }
        crafts++;
        teamReceipt(goal, maid, "production_craft", outcome.json());
        nextAction = now + 4;
        return null;
    }

    private String prepareStation(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                  String item, long now) {
        BlockPos feet = maid.blockPosition();
        List<Path> exits = expedition ? AgentProductionWorksite.exits(level, maid, owner) : List.of();
        var sites = AgentCraftAction.scanPlaceCandidates(level, maid, new TreeSet<>(),
                pos -> !expedition || AgentProductionWorksite.leavesExit(exits, feet, pos, null, trip::placementBlocksPassage));
        for (BlockPos pos : sites.candidates()) {
            if (!AgentProductionRoute.solidSupport(level, pos.below()) || !level.mayInteract(owner, pos)
                    || !maid.isWithinRestriction(pos)
                    || !expedition && !AgentScoutObservation.isUsableStand(level, pos)) continue;
            var result = AgentCraftAction.place(level, maid, goal, id(item).toString(), pos.getX(), pos.getY(), pos.getZ());
            if (result.ok()) {
                if (item.equals("crafting_table")) {
                    table = pos;
                    placedTable = pos;
                } else {
                    furnace = pos;
                }
                AgentGoalService.rememberTeamProductionStation(maid, goal, pos, now);
                var detail = JsonParser.parseString(result.json()).getAsJsonObject();
                detail.addProperty("work_stand", feet.toShortString());
                exits.stream().filter(path -> AgentProductionWorksite.leavesExit(List.of(path), feet, pos, null,
                                trip::placementBlocksPassage)).findFirst()
                        .ifPresent(path -> detail.addProperty("exit_stand", path.getTarget().toShortString()));
                teamReceipt(goal, maid, "production_station", detail.toString());
                nextAction = now + 4;
                return null;
            }
            lastRejection = result.reason();
        }
        if (expedition && !exits.isEmpty()) {
            String supportItem = worksiteSupportItem(maid);
            for (BlockPos site : sites.candidates()) {
                BlockPos support = site.below();
                var state = AgentProductionRoute.loaded(level, support);
                if (supportItem == null || state == null || !state.isAir()
                        || !AgentProductionRoute.solidSupport(level, support.below())
                        || !level.mayInteract(owner, site) || !level.mayInteract(owner, support)
                        || !maid.isWithinRestriction(site) || !maid.isWithinRestriction(support)
                        || !AgentProductionWorksite.leavesExit(exits, feet, site, support, trip::placementBlocksPassage)) continue;
                var result = AgentCraftAction.placeBasic(level, maid, goal, supportItem, support);
                if (!result.ok()) {
                    lastRejection = result.reason();
                    continue;
                }
                teamReceipt(goal, maid, "production_platform", result.json());
                nextAction = now + 4;
                return null;
            }
            // In a narrow stair tunnel a single side cell can hold the facility.
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos site = feet.relative(side);
                var hit = AgentToolUse.hit(level, maid, site, null);
                if (breaks >= breakBudget() || !AgentProductionRoute.solidSupport(level, site.below())
                        || !AgentProductionRoute.clearable(level, site) || !mayBreak(maid, owner, site)
                        || hit == null
                        || !AgentProductionWorksite.leavesExit(exits, feet, site, null, trip::placementBlocksPassage)) continue;
                if (waitForWorkAccess(trip, maid, owner, goal, site, hit, true, false, now)) return null;
                var result = AgentResourceAction.breakRegisteredBlock(level, maid, goal, site,
                        AgentProductionRoute.loaded(level, site));
                if (!result.ok()) {
                    lastRejection = result.reason();
                    continue;
                }
                breaks++;
                teamReceipt(goal, maid, "production_station_clearance", result.json());
                nextAction = now + 8;
                return null;
            }
            lastRejection = "no_permitted_station_cell/or_platform_support=" + supportItem;
        } else if (expedition) {
            lastRejection = "no_reversible_worksite_exit/stand=" + feet.toShortString();
        }
        return item.equals("crafting_table") ? "production_table_site_unavailable"
                : "production_furnace_site_unavailable";
    }

    private static String worksiteSupportItem(EntityMaid maid) {
        var inventory = AgentCraftAction.backpack(maid);
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (stack.is(Items.COBBLESTONE) || stack.is(Items.COBBLED_DEEPSLATE) || stack.is(ItemTags.PLANKS)) {
                return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            }
        }
        return null;
    }

    BlockPos table() { return table; }

    BlockPos furnace() { return furnace; }

    private String startSmelting(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                 IItemHandler inventory, FuelSupply batch, long now) {
        phase = "placing_furnace";
        if (expedition && traceExpeditionEnabled()) {
            var detail = new JsonObject();
            detail.addProperty("position", maid.blockPosition().toShortString());
            detail.addProperty("raw_iron", count(inventory, Items.RAW_IRON));
            traceExpedition(goal, maid, "furnace_preparation", detail.toString());
        }
        var raw = new SimpleContainer(new ItemStack(Items.RAW_IRON));
        var recipe = level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, raw, level);
        if (recipe.isEmpty()) return "production_iron_recipe_missing";
        var output = recipe.get().assemble(raw, level.registryAccess());
        if (!vanillaIngot(output) || output.getCount() != 1) return "production_unexpected_iron_recipe";
        int cookingTime = recipe.get().getCookingTime();
        String singleFuel = batch == null
                ? fuel(inventory, stack -> stack.getBurnTime(RecipeType.SMELTING) >= cookingTime) : null;
        if (batch == null && singleFuel == null) return "production_smelting_fuel_missing";
        if (!expedition || furnace == null || !furnaceAccessible(maid, owner, furnace)) {
            furnace = null;
            String blocked = prepareStation(trip, maid, owner, goal, "furnace", now);
            if (blocked != null || furnace == null) return blocked;
        }
        if (!furnaceAccessible(maid, owner, furnace)) return "production_furnace_access_denied";
        if (waitForStationAccess(trip, maid, owner, goal, furnace, now)) return null;
        if (trip.teamProduction() && !furnaceIdle(furnace)) {
            unavailableFurnaces.add(furnace);
            furnace = null;
            return null;
        }
        var start = batch == null ? AgentFurnaceAction.start(level, maid, goal, furnace, RAW_IRON, singleFuel)
                : AgentFurnaceAction.startBatch(level, maid, goal, furnace, RAW_IRON, requestedIngots,
                        batch.stack(), batch.count());
        if (!start.ok()) return start.reason();
        smelting = start.job();
        furnaceStand = maid.blockPosition().immutable();
        phase = "smelting";
        furnaceReceipt = JsonParser.parseString(start.json()).getAsJsonObject();
        if (expedition) traceExpedition(goal, maid, "iron_batch_started", start.json());
        return null;
    }

    private String collect(EntityMaid maid, ServerPlayer owner, AgentGoal goal, IItemHandler inventory) {
        if (!furnaceAccessible(maid, owner, smelting.pos())) return "production_furnace_access_denied";
        int before = countVanillaIngots(inventory);
        var result = AgentFurnaceAction.tick(level, maid, smelting, level.getGameTime(), produced);
        if (!result.done()) return null;
        furnaceReceipt = JsonParser.parseString(result.json()).getAsJsonObject();
        if (!"collected".equals(result.reason())) return result.reason();
        int proven = furnaceReceipt.getAsJsonObject("pickup").get("proven_items").getAsInt();
        int after = countVanillaIngots(inventory);
        if (!AgentGoalProgress.provesProducedIngot(proven, startingIngots + produced, after) || after - before != 1) {
            return "production_ingot_not_proven";
        }
        ingotsBeforeCollection = before;
        produced++;
        teamReceipt(goal, maid, "production_smelting", result.json());
        complete = produced == requestedIngots;
        if (expedition) {
            if (complete) smelting = null;
            traceExpedition(goal, maid, "iron_collected", result.json());
        }
        phase = "ingot_in_backpack";
        return null;
    }

    private boolean knownFurnace(ServerPlayer owner, BlockPos station) {
        if (station == null || !level.mayInteract(owner, station)) return false;
        var state = AgentProductionRoute.loaded(level, station);
        return state != null && state.is(Blocks.FURNACE);
    }

    private boolean furnaceIdle(BlockPos station) {
        return level.getBlockEntity(station) instanceof AbstractFurnaceBlockEntity block
                && block.getItem(0).isEmpty() && block.getItem(2).isEmpty();
    }

    private boolean approachFurnace(AgentMaterialRun trip, EntityMaid maid, ServerPlayer owner,
                                    AgentGoal goal, BlockPos station, long now) {
        if (furnaceApproach != null) {
            if (!maid.blockPosition().equals(furnaceApproach) && trip.walkStep(maid, furnaceApproach, now)) return true;
            trip.resetApproach(maid);
            furnaceApproach = null;
        }
        var feet = maid.blockPosition();
        var stands = new java.util.LinkedHashSet<BlockPos>();
        if (furnaceStand != null) stands.add(furnaceStand);
        stands.addAll(AgentReachInteract.standCandidates(level, station, false, maid.getEyeHeight()));
        AgentListOrder.reverseCopy(trip.teamMineTrail()).stream().filter(pos -> pos.distSqr(station) + 4 < feet.distSqr(station))
                .filter(pos -> pos.distSqr(feet) <= 24 * 24).limit(12).forEach(stands::add);
        for (var stand : stands) {
            if (stand.equals(feet) || !maid.isWithinRestriction(stand) || !level.mayInteract(owner, stand)
                    || !triedFurnaceStands.add(stand)) continue;
            if (trip.walkStep(maid, stand, now)) {
                furnaceApproach = stand;
                return true;
            }
            trip.resetApproach(maid);
        }
        if (smelting == null) return false;
        triedFurnaceStands.clear();
        nextAction = now + 80;
        var detail = new JsonObject();
        detail.addProperty("station", station.toShortString());
        detail.addProperty("from", feet.toShortString());
        teamReceipt(goal, maid, "production_furnace_waiting", detail.toString());
        return true;
    }

    private boolean furnaceAccessible(EntityMaid maid, ServerPlayer owner, BlockPos furnace) {
        var state = expedition ? AgentProductionRoute.loaded(level, furnace) : null;
        return (!expedition || state != null && state.is(Blocks.FURNACE)
                && maid.getEyePosition().distanceToSqr(furnace.getCenter()) <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                && AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), furnace))
                && level.mayInteract(owner, furnace) && AgentToolUse.hit(level, maid, furnace, null) != null;
    }

    private ResourceLocation plankRecipe(IItemHandler inventory) {
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            var recipe = plankRecipe(inventory.getStackInSlot(slot));
            if (recipe != null) return recipe;
        }
        return null;
    }

    ResourceLocation plankRecipe(ItemStack stack) {
        if (!stack.is(ItemTags.LOGS)) return null;
        var input = AgentCraftAction.craftingInput(1, 1, List.of(stack.copyWithCount(1)));
        var recipe = level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, level);
        return recipe.isPresent() && recipe.get().assemble(input, level.registryAccess()).is(ItemTags.PLANKS)
                ? recipe.get().getId() : null;
    }

    private static String fuel(IItemHandler inventory, Predicate<ItemStack> filter) {
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (productionFuel(stack) && filter.test(stack) && AbstractFurnaceBlockEntity.isFuel(stack)) {
                return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            }
        }
        return null;
    }

    private record FuelSupply(ItemStack stack, int count) {}

    private static FuelSupply batchFuel(IItemHandler inventory, long totalCookingTicks, int recipePlanks) {
        FuelSupply logs = null;
        FuelSupply planks = null;
        int totalPlanks = count(inventory, stack -> stack.is(ItemTags.PLANKS));
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (!productionFuel(stack) || !AbstractFurnaceBlockEntity.isFuel(stack)) continue;
            int burnTime = stack.getBurnTime(RecipeType.SMELTING);
            if (burnTime <= 0) continue;
            long needed = ceilDiv(totalCookingTicks, burnTime);
            if (needed <= stack.getMaxStackSize()
                    && count(inventory, other -> ItemStack.isSameItemSameTags(stack, other)) >= needed) {
                var supply = new FuelSupply(stack.copyWithCount(1), Math.toIntExact(needed));
                if (stack.is(Items.COAL) || stack.is(Items.CHARCOAL)) return supply;
                if (stack.is(ItemTags.LOGS) && (logs == null || supply.count() < logs.count())) {
                    logs = supply;
                } else if (stack.is(ItemTags.PLANKS) && totalPlanks - needed >= recipePlanks
                        && (planks == null || supply.count() < planks.count())) {
                    planks = supply;
                }
            }
        }
        return logs == null ? planks : logs;
    }

    private static boolean productionFuel(ItemStack stack) {
        return stack.is(ItemTags.LOGS) || stack.is(ItemTags.PLANKS) || stack.is(Items.COAL) || stack.is(Items.CHARCOAL);
    }

    static boolean hasPick(EntityMaid maid, IItemHandler inventory, BlockState state) {
        return hasPick(maid, inventory, state.is(BlockTags.DIAMOND_ORES) ? 0 : 1, state);
    }

    private static boolean hasPick(EntityMaid maid, IItemHandler inventory, int breaks, BlockState state) {
        return AgentPickaxeReserve.ready(maid.getMainHandItem(), breaks, state)
                || AgentPickaxeReserve.find(inventory, breaks, state) >= 0;
    }

    private static long ceilDiv(long amount, long unit) {
        return amount / unit + (amount % unit == 0 ? 0 : 1);
    }

    private static ResourceLocation id(String name) { return new ResourceLocation("minecraft", name); }

    private static int count(IItemHandler inventory, Item item) {
        return count(inventory, stack -> stack.is(item));
    }

    private static boolean vanillaIngot(ItemStack stack) {
        return ItemStack.isSameItemSameTags(stack, Items.IRON_INGOT.getDefaultInstance());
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
        lastRejectedTarget = target;
        if (resource == Resource.LOG && target != null) unavailableLogs.add(target);
        rejectedTargets++;
        clearTarget(trip, maid);
        return null;
    }

    private void clearTarget(AgentMaterialRun trip, EntityMaid maid) {
        trip.resetApproach(maid);
        target = null;
        woodTarget = null;
        approachedDiamond = null;
        confirmedOre = null;
        workSideStand = null;
        blockerId = -1;
        blockerFeet = null;
        retryWorkSideAt = 0;
        logWork = null;
        steps.clear();
        failedRouteStands.clear();
        walkedMineStands.clear();
        routePlansForTarget = 0;
        navigationBackoff.targetCleared();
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

    private void teamReceipt(AgentGoal goal, EntityMaid maid, String action, String detail) {
        if (AgentGoalService.isTeamGoal(goal)) {
            com.huhutalk.core.social.GroupTeamDelegation.recordReceipt(level.getServer(), goal.id(),
                    maid.getUUID(), goal.id() + "/" + action + "/" + workCompleted(), detail);
        }
    }

    private static boolean traceExpeditionEnabled() {
        return "diamond-coop".equals(System.getProperty("huhutalk.acceptanceProfile"));
    }

    static void traceExpedition(AgentGoal goal, EntityMaid maid, String event, String receipt) {
        if (traceExpeditionEnabled()) {
            Logger.getLogger("huhutalk.fixture.miningModel").log(Level.FINEST, "Diamond expedition evidence",
                    new Object[]{goal.id(), maid.getUUID(), event, receipt});
        }
    }
    int ingotsBeforeCollection() { return ingotsBeforeCollection; }
    int scanned() { return scanned + (query == null ? 0 : query.scanned()); }
    int skipped() { return skipped + (query == null ? 0 : query.skipped()); }
    int tickets() { return query == null ? 0 : query.tickets(); }

    AgentProductionFailure failure(EntityMaid maid, AgentGoal goal, String reason) {
        var feet = maid.blockPosition();
        return AgentProductionFailure.capture(level, maid, goal, reason, phase,
                resource == null ? "" : resource.name().toLowerCase(java.util.Locale.ROOT),
                query == null ? new ChunkPos(feet) : query.center(), query == null ? 0 : query.radius(),
                query == null ? 0 : query.scanned(), query == null ? 0 : query.skipped(),
                lastRejection + "/deepest_y=" + deepestY + (craftedPick == null ? "" : "/crafted_pick=" + craftedPick),
                target == null ? lastRejectedTarget : target, table, furnace);
    }

    JsonObject receipt() {
        var result = new JsonObject();
        result.addProperty("phase", phase);
        result.addProperty("last_rejection", lastRejection);
        result.addProperty("targets_examined", targets);
        result.addProperty("wood_targets_examined", woodTargets);
        result.addProperty("targets_rejected", rejectedTargets);
        result.addProperty("blocks_broken", breaks);
        result.addProperty("route_steps", routeSteps);
        result.addProperty("route_plans", routePlans);
        result.addProperty("crafts", crafts);
        result.addProperty("deepest_y", deepestY);
        if (craftedPick != null) result.addProperty("crafted_pick", craftedPick);
        if (table != null) result.addProperty("crafting_table", table.toShortString());
        if (tableApproach != null) result.addProperty("table_approach", tableApproach.toShortString());
        if (!unavailableTables.isEmpty()) result.addProperty("tables_unreachable", unavailableTables.toString());
        if (target != null) result.addProperty("target", target.toShortString());
        if (blockerId != -1) {
            result.addProperty("work_blocker_id", blockerId);
            result.addProperty("work_blocker_feet", blockerFeet.toShortString());
        }
        if (workSideStand != null) result.addProperty("work_side_stand", workSideStand.toShortString());
        var byResource = new JsonObject();
        harvests.forEach((kind, harvest) -> byResource.add(kind.name().toLowerCase(java.util.Locale.ROOT), harvest.deepCopy()));
        result.add("last_harvests", byResource);
        if (furnaceReceipt != null) result.add("furnace", furnaceReceipt.deepCopy());
        return result;
    }
}
