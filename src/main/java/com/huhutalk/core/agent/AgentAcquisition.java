package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Retains the worker's target and explored positions across native actions and their receipts. */
final class AgentAcquisition {
    private static final int STEP_INTERVAL = 10;
    private static final int SUPPLY_RECHECK_TICKS = 4 * STEP_INTERVAL;
    private static final int CRAFT_TABLE_COOLDOWN = 20;
    private static final int MAX_SCOUT_STEPS = 64;
    private static final int MAX_ENCOUNTER_SCOUT_STEPS = 160;
    private static final int MAX_RECIPE_DEPTH = 6;
    private static final int WALK_TICKET_RADIUS = 3;
    private static final int FOOTING_TIMEOUT = 240;
    private static final int SEARCH_TIMEOUT = 6000;
    private static final int SEED_TRIP_TICKS = 1200;
    private static final int GROWTH_STALL_TICKS = 24000;
    private static final int CROP_AGE_TICKS_AT_DEFAULT_SPEED = 1800;
    private static final int FERTILIZER_HUNT_TICKS = 4800;
    private static final int SEED_BATCH = 4;
    private static final String BONE_MEAL = "minecraft:bone_meal";
    private static final String BONE = "minecraft:bone";
    private static final String WOODEN_AXE = "minecraft:wooden_axe";
    private static final String CRAFTING_TABLE = "minecraft:crafting_table";
    private static final TicketType<String> WALK_TICKET = TicketType.create("huhutalk_team_survey", String::compareTo, 80);
    private final List<BlockPos> surveyed = new ArrayList<>();
    private final Map<String, Long> tried = new HashMap<>();
    private final Map<BlockPos, Long> occupiedTables = new HashMap<>();
    private BlockPos lastCraftTable;
    private long craftTableReadyAt;
    private long nextStep;
    private final Set<String> wantedSources = new java.util.LinkedHashSet<>();
    private final List<AgentHuntDemand.Step> recipePath = new ArrayList<>();
    private List<AgentHuntDemand.Step> scoutHunt = List.of();
    private final Map<String, Integer> protectedStock = new HashMap<>();
    private long lastSearchProgress;
    private long nextFarmReport;
    private long seedTripSince = -1;
    private int previousSeedStock;
    private boolean plantingBatch;
    private long nextRecovery;
    private long footingSince = -1;
    private long handoffSince = -1;
    private BlockPos handoffOwner;
    private double handoffBest;
    private List<BlockPos> returnTrail;
    private String recoveryAction;
    private String handoffAction;
    private String farmProduct;
    private AgentFarmPreparation.Site farmPreparation;
    private AgentFarmPreparation.WaterSource farmWater;
    private long farmWaterSearchSince = -1;
    private String farmWalkAction;
    private String farmWalkKey;
    private long fieldApproachSince = -1;
    private BlockPos fieldNeedingHoe;
    private boolean needsBed;
    private int modelAttempts;
    private int fertilizerStage;
    private long fertilizerProgress;
    private BlockPos fertilizerRefreshCrop;
    private boolean fertilizerRefreshHarvested;
    private BlockPos fertilizerSeedlingSoil;
    private boolean fertilizerSeedlingPlanted;
    private long cropHuntUntil = -1;
    private boolean requestedCropBone;
    private String cropAccelerationChoice;
    private int returnIndex = -1;
    private int handoffTargetIndex = -1;
    private int bestStock;
    private boolean modelOwnsTurn;
    private int choicesLeft;
    private String scoutAction;
    private BlockPos scoutStart;
    private int encounterScoutSteps;
    private boolean encounterScout;
    private final AgentSpeciesSearch speciesSearch = new AgentSpeciesSearch();
    private final Set<EntityType<?>> searchingSpecies = new java.util.LinkedHashSet<>();
    private final AgentFriendlyEncounter encounter = new AgentFriendlyEncounter();
    private final AgentLocationSearch locations = new AgentLocationSearch();
    private final Map<String, Integer> locationStock = new HashMap<>();
    private AgentSurfaceObservation.Lead destination;
    private final Map<BlockPos, Long> rejectedLeads = new HashMap<>();
    private ChunkPos surveyChunk;
    private long surveyTicketRenewal;
    private Map<String, List<RecipeHolder<?>>> recipes;
    private List<RecipeHolder<?>> fenceRecipes;
    private List<RecipeHolder<?>> gateRecipes;
    private AgentSurfaceJourney route;
    private String journeyKind;
    private AgentSurfaceJourney.Progress journey;
    private BlockPos segmentStart;
    private BlockPos segmentEnd;
    private String segmentAction;
    private final Map<BlockPos, Long> unavailableStands = new HashMap<>();
    private int passageSupports;
    private final Map<UUID, Long> observedYoung = new HashMap<>();
    private String ranchFeedCrop;
    private int ranchFeedTarget;
    private long ranchFeedDeadline;
    private AgentRanchField ranchField;
    private String ranchFieldProduct;
    private long ranchFieldDeadline;
    private boolean ranchGatePlaced;
    private boolean ranchFieldAttempted;
    private boolean ranchWaiting;
    private final Map<String, Long> supplyRecheckUntil = new HashMap<>();

    AgentAcquisition(long now) {
        nextStep = now + STEP_INTERVAL;
        lastSearchProgress = now;
        fertilizerProgress = now;
    }

    boolean tick(AgentGoalService.BackgroundContext ctx) {
        if (AgentGoalService.isPaused(ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id())
                || ctx.now() < nextStep || ctx.maid().hurtTime > 0) return true;
        speciesSearch.clear();
        tried.values().removeIf(until -> until <= ctx.now());
        modelOwnsTurn = false;
        nextStep = ctx.now() + STEP_INTERVAL;
        choicesLeft = 48;
        locations.pause();
        var goal = ctx.goal();
        var maid = ctx.maid();
        AgentHuntDemand.clear(ctx.level(), maid.getUUID());
        scoutHunt = List.of();
        searchingSpecies.clear();
        loadSurvey(ctx);
        wantedSources.clear();
        needsBed = false;
        farmProduct = null;
        ranchWaiting = false;
        var requirement = goal.contract().requirements().getFirst();
        int stock = AgentGoalDelivery.countTeamCargo(maid, requirement);
        if (stock > bestStock) {
            bestStock = stock;
            lastSearchProgress = ctx.now();
        }
        if (recipes == null) {
            recipes = new HashMap<>();
            var holders = ctx.level().getRecipeManager().getRecipes().stream()
                    .filter(holder -> holder.value() instanceof CraftingRecipe || holder.value().getType() == RecipeType.SMELTING)
                    .sorted(Comparator.comparing(RecipeHolder::id)).toList();
            for (var holder : holders) {
                var result = holder.value().getResultItem(ctx.level().registryAccess());
                if (!result.isEmpty() && !holder.value().getIngredients().isEmpty()) {
                    recipes.computeIfAbsent(itemId(result), key -> new ArrayList<>()).add(holder);
                }
            }
            fenceRecipes = ranchRecipes(ctx, holders, false);
            gateRecipes = ranchRecipes(ctx, holders, true);
        }
        int baseline = goal.baseline().counts().getOrDefault(requirement.itemId(), 0);
        int delivered = goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
        int minimum = Math.max(requirement.count() - delivered,
                (int) Math.min(Integer.MAX_VALUE, (long) baseline + requirement.count() - delivered));
        var server = ctx.level().getServer();
        if (GroupTeamDelegation.isSupplyWorker(server, goal.id(), maid.getUUID())) {
            minimum = requirement.count();
            boolean provenSupply = AgentGoalService.requiresHuntedFertilizer(goal);
            if (stock >= minimum && (!provenSupply
                    || AgentGoalService.fertilizerStage(ctx.level(), goal) == AgentHuntDemand.BONE_PICKED_UP)
                    || GroupTeamDelegation.isRecruitedSupplier(server, goal.id(), maid.getUUID())) {
                var recipient = stock > 0 ? GroupTeamDelegation.supplyRecipient(server, goal.id(), maid.getUUID()) : null;
                if (recipient != null) {
                    if (ctx.now() - lastSearchProgress >= SEARCH_TIMEOUT) {
                        AgentGoalService.stopTeamWorker(server, maid.getUUID(), goal.id(), "team_supply_handoff_unreachable");
                    } else {
                        travel(ctx, "supply/" + maid.getUUID(), recipient.getUUID(), recipient.blockPosition());
                    }
                }
                return true;
            }
            if (provenSupply) return huntedFertilizer(ctx, requirement.itemId(), minimum);
            if (BONE.equals(requirement.itemId())) {
                if (!maid.getMainHandItem().is(ItemTags.AXES) && prepareAxe(ctx, new HashSet<>())) return true;
                if (!ctx.level().isNight() && hasAxe(ctx)) return true;
            }
        }
        boolean fertilizerReady = AgentGoalService.fertilizerReady(server, goal);
        if (!fertilizerReady && stock < minimum && "minecraft:wheat".equals(requirement.itemId())
                && harvestReadyWheat(ctx, requirement.itemId())) return true;
        if (!fertilizerReady || stock < minimum) {
            var supplier = GroupTeamDelegation.materialDonor(server, goal.id(), maid.getUUID());
            if (supplier != null && (approachPeer(ctx, supplier.blockPosition())
                    || travel(ctx, "supplier/" + maid.getUUID(), supplier.getUUID(), supplier.blockPosition()))) return true;
        }
        if (!fertilizerReady) return huntedFertilizer(ctx, requirement.itemId(), minimum);
        if (stock >= minimum) return true;
        boolean cropGoal = AgentCropAction.seedFor(requirement.itemId()) != null;
        var trip = AgentGoalSavedData.get(server).locationTrip(goal);
        if (trip != null && trip.block() != null && trip.dimension().equals(ctx.level().dimension().location())
                && AgentCropAction.visible(ctx.level(), maid, trip.block())) {
            var source = AgentLocationSource.forSearch(trip.item());
            if (source != null && source.matches(ctx.level().getBlockState(trip.block()))
                    && harvestLocation(ctx, source, trip.block())) return true;
        }
        if (requirement.storedEnchantments().isEmpty()
                && acquire(ctx, requirement.itemId(), minimum, new HashSet<>())) return true;
        if (ranchWaiting) return true;
        AgentHuntDemand.offer(ctx, scoutHunt);
        if (assistEncounter(ctx)) return true;
        var location = wantedLocation();
        if (seekWantedLocation(ctx, location)) return true;
        if (confirmedResourceTravel(ctx)) return true;
        if (location != null) {
            if (!scout(ctx)) nextStep = ctx.now() + 40;
            return true;
        }
        if (!cropGoal && modelAttempts == 0 && ctx.now() - lastSearchProgress >= 600 && hasModel(ctx)
                && (searchingSpecies.isEmpty() || !AgentFriendlyEncounter.enabled(ctx.level()))) return false;
        if (cropGoal && modelAttempts == 0 && ctx.now() - lastSearchProgress >= 600
                && AgentGoalSavedData.get(server).teamField(goal, requirement.itemId()) == null
                && hasModel(ctx)) return false;
        boolean searchInProgress = searchingSpecies.stream().anyMatch(type -> {
            var search = AgentEncounterSavedData.get(ctx.level()).search(AgentFriendlyEncounter.scope(goal, type), ctx.now());
            return AgentFriendlyEncounter.enabled(ctx.level()) && search != null
                    && search.ticks < AgentEncounterSavedData.SEARCH_TICKS
                    && ctx.now() - search.lastSearchTick <= AgentNavigation.TIMEOUT_TICKS;
        });
        if ((searchInProgress || ctx.now() - lastSearchProgress < SEARCH_TIMEOUT) && scout(ctx)) return true;
        if (!searchingSpecies.isEmpty() && (searchInProgress || ctx.now() - lastSearchProgress < SEARCH_TIMEOUT)) {
            searchIdle(ctx);
            return true;
        }
        if (surveyed.size() >= MAX_SCOUT_STEPS
                || ctx.now() - lastSearchProgress >= SEARCH_TIMEOUT) {
            var failure = AgentGoalSavedData.get(ctx.level().getServer()).productionFailure(goal, requirement.itemId());
            String reason = needsBed ? "farm_site_unavailable" : failure == null ? "acquisition_no_progress" : failure.detail();
            AgentGoalService.stopTeamWorker(ctx.level().getServer(), maid.getUUID(), goal.id(), reason);
            return true;
        }
        return modelAttempts != 0 || !hasModel(ctx);
    }

    private AgentLocationSource wantedLocation() {
        if (fieldNeedingHoe != null) return null;
        return wantedSources.stream().map(AgentLocationSource::forSearch)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private boolean seekWantedLocation(AgentGoalService.BackgroundContext ctx, AgentLocationSource location) {
        return location != null && locations.seek(ctx, location, AgentLocationSearch.TripAccess.team(ctx),
                stand -> walkToLocation(ctx, stand));
    }

    private boolean seekHoeWood(AgentGoalService.BackgroundContext ctx) {
        return seekToolWood(ctx, "farm_wood");
    }

    private boolean seekToolWood(AgentGoalService.BackgroundContext ctx, String intent) {
        if (ctx.goal().perceptionMode() != AgentGoal.PerceptionMode.UNLIMITED || !ctx.owner().mayBuild()) return false;
        var field = AgentSurfaceObservation.forTeam(ctx);
        field.refresh(ctx);
        var sources = wantedSources.stream().map(AgentLocationSource::forSearch)
                .filter(java.util.Objects::nonNull)
                .filter(source -> source.kind() == AgentLocationSource.Kind.WOOD && !source.strips()
                        && source.item().startsWith("minecraft:") && source.item().endsWith("_log")).toList();
        record Wood(AgentLocationSource source, BlockPos block) {}
        var feet = ctx.maid().blockPosition();
        boolean axe = hasAxe(ctx);
        var candidates = sources.stream().flatMap(source -> field.confirmedLocations(ctx, source).stream()
                        .map(block -> new Wood(source, block)))
                .filter(wood -> available(ctx, "gather_log/" + wood.block().asLong()))
                .sorted(Comparator.comparingDouble(wood -> feet.distSqr(wood.block()))).toList();
        for (var wood : candidates) {
            var block = wood.block();
            var state = ctx.level().getBlockState(block);
            if (!axe && !AgentResourceAction.canBootstrapLog(ctx.level(), ctx.maid(), ctx.goal(), block, state)) continue;
            var stand = AgentLocationSearch.woodStand(ctx, block);
            if (stand == null || stand.equals(feet)) continue;
            if (walkToLocation(ctx, stand)) {
                String key = intent + "/" + block.asLong() + "/" + stand.asLong();
                if (available(ctx, key)) {
                    tried.put(key, ctx.now() + 200);
                    audit(ctx, intent, "item=" + wood.source().item() + " block=" + block.toShortString()
                            + " stand=" + stand.toShortString());
                }
                return true;
            }
        }
        if (!sources.isEmpty()) field.requestProbe(ctx.now());
        return false;
    }

    private boolean huntedFertilizer(AgentGoalService.BackgroundContext ctx, String item, int minimum) {
        int stage = AgentGoalService.fertilizerStage(ctx.level(), ctx.goal());
        if (stage != fertilizerStage) {
            fertilizerStage = stage;
            fertilizerProgress = ctx.now();
        }
        if (fertilizerStep(ctx, item, minimum, stage)) return true;
        if (encounter.waitingForNight(ctx, EntityType.SKELETON)) fertilizerProgress = ctx.now();
        long idle = ctx.now() - Math.max(fertilizerProgress, lastSearchProgress);
        if (modelAttempts == 0 && idle >= 600 && hasModel(ctx)
                && !(stage == AgentHuntDemand.AXE_CRAFTED && AgentFriendlyEncounter.enabled(ctx.level()))) return false;
        if (idle >= SEARCH_TIMEOUT) {
            AgentGoalService.stopTeamWorker(ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(),
                    "hunted_fertilizer_no_progress");
            return true;
        }
        AgentHuntDemand.offer(ctx, scoutHunt);
        if (assistEncounter(ctx) || seekWantedLocation(ctx, wantedLocation())
                || confirmedResourceTravel(ctx) || scout(ctx)) return true;
        nextStep = ctx.now() + 40;
        searchIdle(ctx);
        return true;
    }

    private boolean fertilizerStep(AgentGoalService.BackgroundContext ctx, String item, int minimum, int stage) {
        var hand = ctx.maid().getMainHandItem();
        boolean supplier = BONE.equals(item);
        if (stage == AgentHuntDemand.MEAL_CRAFTED
                && (count(ctx, BONE_MEAL) > 0 || BONE_MEAL.equals(itemId(hand)))) {
            wantedSources.add(item);
            return farm(ctx, item, minimum, new HashSet<>(Set.of(item)), true)
                    || AgentGoalDelivery.countTeamCargo(ctx.maid(), item) < minimum
                    && source(ctx, item, minimum, new HashSet<>(Set.of(item)));
        }
        if (!supplier && stage >= AgentHuntDemand.BONE_PICKED_UP) {
            if (count(ctx, BONE) > 0) {
                var holder = ctx.level().getRecipeManager().byKey(ResourceLocation.parse(BONE_MEAL)).orElse(null);
                return holder != null && holder.value() instanceof CraftingRecipe recipe
                        && craftReady(ctx, holder, recipe, Set.of(BONE_MEAL));
            }
            AgentGoalSavedData.get(ctx.level().getServer()).setFertilizerStage(ctx.goal(), AgentHuntDemand.AXE_CRAFTED);
            return true;
        }
        if (!supplier) {
            var server = ctx.level().getServer();
            var goal = ctx.goal();
            var worker = ctx.maid().getUUID();
            var plot = AgentGoalSavedData.get(server).teamField(goal, item);
            boolean waiting = GroupTeamDelegation.awaitingMaterial(server, goal.id(), worker, BONE);
            if (!waiting && plot != null && (plantingHoe(ctx.maid()) != null
                    || plot.cells().stream().anyMatch(AgentFarmPlot.Cell::sown))) {
                waiting = GroupTeamDelegation.reserveMaterial(server, goal.id(), worker, BONE, 1);
            }
            if (("minecraft:wheat".equals(item) || waiting)
                    && farm(ctx, item, minimum, new HashSet<>(Set.of(item)), waiting)) return true;
            if (waiting) {
                nextStep = ctx.now() + 20;
                return true;
            }
        }
        int axes = count(ctx, WOODEN_AXE);
        if (stage == 0 || axes == 0 && !WOODEN_AXE.equals(itemId(hand))) {
            return acquire(ctx, WOODEN_AXE, axes + 1, new HashSet<>())
                    || supplier && !ctx.level().isNight() && !hasAxe(ctx) && seekToolWood(ctx, "hunt_wood");
        }
        if (!WOODEN_AXE.equals(itemId(hand))) {
            return dispatch(ctx, "equip/" + WOODEN_AXE, 20, () -> AgentGoalService.equipForGoal(
                    ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(), WOODEN_AXE));
        }
        return sourceFertilizerBone(ctx);
    }

    private static boolean hasModel(AgentGoalService.BackgroundContext ctx) {
        var site = ctx.maid().getAiChatManager().getLLMSite();
        return site != null && site.enabled();
    }

    boolean modelOwnsTurn() { return modelOwnsTurn; }

    void keepSurveyChunk(AgentGoalService.BackgroundContext ctx) {
        if (surveyChunk != null) updateSurveyChunk(ctx);
        if (ctx.now() % 4 != 0) return;
        var field = AgentSurfaceObservation.forTeam(ctx);
        field.refresh(ctx);
        if ((journey == null || journey.target() == null)
                && wantedSources.stream().anyMatch(item -> AgentAnimalAction.isAnimalProduct(ctx.level(), item))) {
            field.animals().probe(ctx);
        }
        var maid = ctx.maid();
        var feet = maid.blockPosition();
        if (returnTrail == null && maid.onGround() && !maid.isInLiquid()
                && AgentScoutObservation.isUsableStand(ctx.level(), feet)) {
            AgentGoalSavedData.get(ctx.level().getServer()).recordTeamReturnStand(ctx.goal(), feet);
        }
    }

    void trackScoutProgress(AgentGoalService.BackgroundContext ctx, boolean walking, boolean reaching) {
        speciesSearch.tick(ctx, walking, reaching, true);
    }

    void trackLocationSearch(AgentGoalService.BackgroundContext ctx, boolean walking, boolean reaching) {
        if (!reaching && (!walking || scoutAction != null)) locations.tick(ctx);
    }

    private void searchIdle(AgentGoalService.BackgroundContext ctx) {
        speciesSearch.begin(ctx, searchingSpecies, nextStep, null, null);
    }

    private void updateSurveyChunk(AgentGoalService.BackgroundContext ctx) {
        var chunks = ctx.level().getChunkSource();
        var current = ctx.maid().chunkPosition();
        if (current.equals(surveyChunk) && ctx.now() < surveyTicketRenewal) return;
        chunks.addRegionTicket(WALK_TICKET, current, WALK_TICKET_RADIUS, ctx.goal().id());
        if (surveyChunk != null && !current.equals(surveyChunk)) {
            chunks.removeRegionTicket(WALK_TICKET, surveyChunk, WALK_TICKET_RADIUS, ctx.goal().id());
        }
        surveyChunk = current;
        surveyTicketRenewal = ctx.now() + 20;
    }

    void navigationFinished(AgentGoalService.BackgroundContext ctx, AgentActionOutcome outcome) {
        if (outcome.actionId().equals(segmentAction)) finishSegment(ctx, outcome);
        if (outcome.actionId().equals(farmWalkAction)) {
            if (!"arrived".equals(outcome.status())) tried.put(farmWalkKey, ctx.now() + 160);
            else {
                lastSearchProgress = ctx.now();
                fieldApproachSince = ctx.now();
            }
            farmWalkAction = null;
            farmWalkKey = null;
        }
        if (outcome.actionId().equals(recoveryAction)) {
            recoveryAction = null;
            audit(ctx, "shore_result", outcome.status() + ":" + outcome.reason()
                    + " feet=" + ctx.maid().blockPosition().toShortString());
        }
        if (outcome.actionId().equals(handoffAction)) {
            handoffAction = null;
            var end = new BlockPos(outcome.targetX(), outcome.targetY(), outcome.targetZ());
            if (!"arrived".equals(outcome.status()) || !AgentGoalDelivery.handoffVisible(ctx.maid(), ctx.owner())) {
                tried.put("handoff/" + end.asLong(), ctx.now() + 200);
            }
            if ("arrived".equals(outcome.status())) {
                double distance = ctx.maid().blockPosition().distSqr(ctx.owner().blockPosition());
                if (distance < handoffBest || handoffTargetIndex >= 0 && handoffTargetIndex < returnIndex) {
                    handoffSince = ctx.now();
                    handoffBest = Math.min(handoffBest, distance);
                }
                if (handoffTargetIndex >= 0 && handoffTargetIndex < returnIndex) returnIndex = handoffTargetIndex;
            }
            handoffTargetIndex = -1;
            audit(ctx, "handoff_result", outcome.status() + ":" + outcome.reason()
                    + " feet=" + ctx.maid().blockPosition().toShortString());
        }
        if (!outcome.actionId().equals(scoutAction)) return;
        BlockPos feet = ctx.maid().blockPosition();
        scoutAction = null;
        if (AgentScoutObservation.horizontalDistanceSquared(feet, scoutStart) >= 16
                && surveyed.stream().noneMatch(pos -> AgentScoutObservation.horizontalDistanceSquared(pos, feet) < 16)
                && AgentScoutObservation.isUsableStand(ctx.level(), feet)) {
            if (encounterScout && surveyed.size() >= MAX_SCOUT_STEPS) surveyed.removeFirst();
            if (surveyed.size() < MAX_SCOUT_STEPS) surveyed.add(feet.immutable());
            AgentSurfaceObservation.forTeam(ctx).rememberVisit(feet);
            AgentGoalSavedData.get(ctx.level().getServer()).putTeamSurvey(ctx.goal(), surveyed);
        }
        if (destination != null && feet.distSqr(destination.pos()) < 36) {
            rejectedLeads.put(destination.pos(), ctx.now() + 120);
            destination = null;
        }
        audit(ctx, "scout_result", outcome.status() + ":" + outcome.reason() + " feet=" + feet.toShortString());
    }

    void clearPausedWalk() {
        farmWalkAction = null;
        farmWalkKey = null;
    }

    void requestedModel() {
        modelOwnsTurn = true;
        modelAttempts++;
        nextStep += 100L * modelAttempts;
    }

    private boolean acquire(AgentGoalService.BackgroundContext ctx, String item, int minimum, Set<String> chain) {
        if (choicesLeft-- <= 0 || chain.size() >= MAX_RECIPE_DEPTH || count(ctx, item) >= minimum || !chain.add(item)) return false;
        try {
            wantedSources.add(item);
            boolean crop = AgentCropAction.seedFor(item) != null;
            if (crop && AgentGoalSavedData.get(ctx.level().getServer()).teamField(ctx.goal(), item) != null) {
                return farm(ctx, item, minimum, chain);
            }
            var options = recipes.getOrDefault(item, List.of());
            var bag = AgentCraftAction.backpack(ctx.maid());
            if (bag != null) {
                boolean hasTable = AgentCraftAction.hasCraftingTable(ctx.level(), ctx.maid());
                for (var holder : options) {
                    if (holder.value() instanceof CraftingRecipe recipe && (!AgentCraftAction.needsTable(recipe) || hasTable)
                            && craftReady(ctx, holder, recipe, chain)) return true;
                }
                if (!hasTable) {
                    for (var holder : options) {
                        if (holder.value() instanceof CraftingRecipe recipe && AgentCraftAction.needsTable(recipe)
                                && craftReady(ctx, holder, recipe, chain)) return true;
                    }
                }
            }
            if (source(ctx, item, minimum, chain)) return true;
            if (farm(ctx, item, minimum, chain)) return true;
            for (var holder : options) {
                if (produce(ctx, holder, item, minimum, chain)) return true;
            }
            return false;
        } finally {
            chain.remove(item);
        }
    }

    private boolean source(AgentGoalService.BackgroundContext ctx, String item, int minimum, Set<String> chain) {
        var level = ctx.level();
        var maid = ctx.maid();
        String production = switch (item) {
            case "minecraft:diamond", "minecraft:iron_ingot", "minecraft:raw_iron",
                    "minecraft:cobblestone", "minecraft:cobbled_deepslate" -> item;
            default -> "";
        };
        if (!production.isEmpty() && available(ctx, "production/" + production)
                && AgentGoalService.beginTeamProduction(ctx, production, minimum)) {
            tried.put("production/" + production, ctx.now() + 600);
            return true;
        }
        if ("minecraft:milk_bucket".equals(item)) {
            if (!AgentAnimalAction.hasBucket(maid)) {
                wantedSources.remove(item);
                if (awaitStockBeforeProduction(ctx, "minecraft:bucket", 1)) return true;
                return acquire(ctx, "minecraft:bucket", 1, chain);
            }
            if (AgentAnimalSearch.enabled(ctx)) {
                if (recheckRanch(ctx, item)) return true;
                for (var animal : AgentSurfaceObservation.forTeam(ctx).animals().nearby(ctx, item)) {
                    if (interact(ctx, "milk", animal.blockPosition(), animal.getUUID())) return true;
                }
                if (searchForAnimal(ctx, item)) return true;
            } else {
                var cow = AgentAnimalAction.firstSeenCow(level, maid);
                if (cow != null && interact(ctx, "milk", cow.blockPosition(), cow.getUUID())) return true;
            }
            offerEncounterSpecies(ctx, item);
            return false;
        }
        boolean animalProduct = AgentAnimalAction.isAnimalProduct(level, item);
        if (animalProduct && ranchFeedCrop != null) {
            if (ctx.now() < ranchFeedDeadline && count(ctx, ranchFeedCrop) < ranchFeedTarget
                    && (GroupTeamDelegation.reserveStockedMaterial(level.getServer(), ctx.goal().id(), maid.getUUID(),
                        ranchFeedCrop, ranchFeedTarget) || farm(ctx, ranchFeedCrop, ranchFeedTarget, chain))) return true;
            ranchFeedCrop = null;
        }
        var authorizedPath = !recipePath.isEmpty() && recipePath.size() == chain.size() - 1
                && recipePath.getLast().input().equals(item);
        boolean hostileProduct = AgentLocationSource.zombieCrop(item) ? level.isNight()
                : AgentAnimalAction.isHostileProduct(level, item);
        if ((animalProduct || hostileProduct) && authorizedPath) {
            AgentHuntDemand.offer(ctx, recipePath);
            if (scoutHunt.isEmpty()) scoutHunt = List.copyOf(recipePath);
        }
        if (hostileProduct && AgentAnimalAction.remaining(maid, ctx.goal(), item) > 0) {
            var targets = AgentAnimalAction.hostileTargets(level, maid, ctx.goal(), item);
            if (!targets.isEmpty() && huntTargets(ctx, item, targets, chain)) return true;
        }
        if (animalProduct && AgentAnimalSearch.enabled(ctx)) {
            int stock = count(ctx, item);
            int missing = minimum - stock;
            if (ranchField != null && item.equals(ranchFieldProduct) && establishRanch(ctx, item, chain)) return true;
            if (recheckRanch(ctx, item, missing)) return true;
            if (ranchWaiting) return false;
            var hunters = AgentAnimalAction.huntTargets(level, maid, ctx.goal(), item);
            var timing = ranchTiming(ctx, item, missing, hunters, GROWTH_STALL_TICKS + SEARCH_TIMEOUT);
            String decision = timing.choose().name();
            if (!ranchFieldAttempted && timing.choose() == AgentRanch.Production.BREED) {
                var nearby = AgentSurfaceObservation.forTeam(ctx).animals().nearby(ctx, item);
                if (findLocalPen(ctx, item, nearby)) return true;
                decision = "construction_materials_unavailable";
                if ((!fenceRecipes.isEmpty() || AgentRanchField.partStock(ctx, false) >= AgentRanchField.FENCES)
                        && (!gateRecipes.isEmpty() || AgentRanchField.partStock(ctx, true) > 0)) {
                    var site = AgentRanchField.choose(ctx, nearby);
                    var work = AgentRanchWork.get(level);
                    int constructionTicks = SEARCH_TIMEOUT;
                    decision = site == null ? "no_permitted_site_or_parent_pair" : "site_or_parents_reserved";
                    if (site != null && work.claim(ctx.goal().id(), level.dimension().location(),
                            site.center(), site.parentIds(), ctx.now(), ctx.now() + constructionTicks)) {
                        ranchFieldAttempted = true;
                        ranchField = site;
                        ranchFieldProduct = item;
                        ranchFieldDeadline = ctx.now() + constructionTicks;
                        audit(ctx, "ranch_route", timing + " choice=build_and_breed site="
                                + site.center().toShortString() + " parents=" + site.parentIds());
                        if (establishRanch(ctx, item, chain)) return true;
                        decision = "construction_abandoned";
                    }
                }
            }
            String route = "ranch_route/" + item;
            if (available(ctx, route)) {
                tried.put(route, ctx.now() + 600);
                audit(ctx, "ranch_route", timing + " choice=" + decision);
            }
        }
        var animals = AgentAnimalSearch.enabled(ctx) && animalProduct
                ? AgentSurfaceObservation.forTeam(ctx).animals().nearby(ctx, item)
                : AgentAnimalAction.huntTargets(level, maid, ctx.goal(), item);
        if (!animals.isEmpty() && huntTargets(ctx, item, animals, chain)) return true;
        if (animalProduct && AgentAnimalSearch.enabled(ctx) && searchForAnimal(ctx, item)) return true;
        var location = AgentLocationSource.forItem(item);
        if (location != null) {
            int stock = count(ctx, item);
            var before = locationStock.put(item, stock);
            if (before != null && stock > before) locations.progress(ctx, item);
            var nearby = AgentCropAction.nearby(level, maid, location::matches);
            for (var pos : nearby) {
                if (fieldNeedingHoe != null && chain.contains(AgentFarmPreparation.WOODEN_HOE)
                        && location.kind() == AgentLocationSource.Kind.WOOD && !hasAxe(ctx)
                        && !AgentResourceAction.canBootstrapLog(level, maid, ctx.goal(), pos, level.getBlockState(pos))) continue;
                if (harvestLocation(ctx, location, pos)) return true;
            }
        }
        var natural = AgentLocationSource.forSearch(item);
        if (natural != null && natural.strips()) {
            if (!hasAxe(ctx) && prepareAxe(ctx, chain)) return true;
            for (var pos : AgentCropAction.nearby(level, maid, natural::matches)) {
                if (harvestLocation(ctx, natural, pos)) return true;
            }
        }
        if (animalProduct || hostileProduct) offerEncounterSpecies(ctx, item);
        return false;
    }

    private boolean harvestLocation(AgentGoalService.BackgroundContext ctx, AgentLocationSource source, BlockPos pos) {
        boolean wood = source.kind() == AgentLocationSource.Kind.WOOD;
        if (wood && !ctx.maid().getMainHandItem().is(ItemTags.AXES) && equipAxe(ctx)) return true;
        if (source.strips()) {
            var held = ctx.maid().getMainHandItem();
            if (!held.is(ItemTags.AXES) || !ctx.owner().mayBuild() || !ctx.level().mayInteract(ctx.owner(), pos)
                    || !ctx.maid().isWithinRestriction(pos)) return false;
            String axe = itemId(held);
            return dispatch(ctx, "strip/" + pos.asLong(), 100, () -> AgentGoalService.reachToolForGoal(
                    ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(), pos.getX(), pos.getY(), pos.getZ(),
                    new AgentReachInteract.ToolRequest(InteractionHand.MAIN_HAND, null, axe, source.item())));
        }
        return interact(ctx, wood ? "gather_log" : "harvest_crop", pos, null,
                source.harvestAction() ? source.item() : null);
    }

    private void offerEncounterSpecies(AgentGoalService.BackgroundContext ctx, String item) {
        if (AgentAnimalAction.remaining(ctx.maid(), ctx.goal(), item) <= 0) return;
        var server = ctx.level().getServer();
        boolean reserveCow = !"minecraft:milk_bucket".equals(item) && AgentGoalService.teamMilkPending(server, ctx.goal())
                && AgentGoalSavedData.get(server).teamMilkAnimal(ctx.goal()) == null;
        var feet = ctx.maid().blockPosition();
        var species = AgentAnimalAction.encounterSpecies(ctx.level(), item).stream()
                .filter(type -> (!reserveCow || type != EntityType.COW) && AgentFriendlyEncounter.eligible(ctx, type))
                .toList();
        if (species.isEmpty()) return;
        var matching = species.stream().filter(type -> AgentFriendlyEncounter.biomeEntry(ctx.level(), type, feet) != null)
                .findFirst().orElse(species.getFirst());
        searchingSpecies.add(matching);
    }

    private boolean assistEncounter(AgentGoalService.BackgroundContext ctx) {
        for (var type : searchingSpecies) {
            String purpose = "encounter/" + EntityType.getKey(type);
            if (encounter.assist(ctx, type, stand -> {
                if (AgentScoutObservation.horizontalDistanceSquared(ctx.maid().blockPosition(), stand)
                        > AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE) {
                    if (!travel(ctx, purpose, null, stand.atY(ctx.maid().getBlockY()))) return false;
                    speciesSearch.begin(ctx, Set.of(type), nextStep, segmentAction, null);
                    return true;
                }
                String key = "friendly_encounter/" + stand.asLong();
                if (!available(ctx, key)) return false;
                var attempt = navigate(ctx, stand);
                if (!attempt.ok()) tried.put(key, ctx.now() + 300);
                else speciesSearch.begin(ctx, Set.of(type), nextStep, attempt.actionId(), null);
                return attempt.ok();
            })) return true;
            if (encounter.waitingForNight(ctx, type)) return true;
        }
        return false;
    }

    private boolean huntTargets(AgentGoalService.BackgroundContext ctx, String item,
                                List<? extends net.minecraft.world.entity.Mob> targets, Set<String> chain) {
        var maid = ctx.maid();
        boolean axe = maid.getMainHandItem().is(ItemTags.AXES);
        boolean equipped = axe;
        for (var target : targets) {
            if (!axe && !AgentNativeHunt.canUse(maid, ctx.goal(), target, item)) continue;
            equipped = true;
            if (interact(ctx, "hunt", target.blockPosition(), target.getUUID(), item)) return true;
        }
        return !equipped && prepareAxe(ctx, chain);
    }

    private boolean hasAxe(AgentGoalService.BackgroundContext ctx) {
        if (ctx.maid().getMainHandItem().is(ItemTags.AXES)) return true;
        var bag = AgentCraftAction.backpack(ctx.maid());
        for (int slot = 0; bag != null && slot < bag.getSlots(); slot++) {
            if (bag.getStackInSlot(slot).is(ItemTags.AXES)) return true;
        }
        return false;
    }

    private boolean prepareAxe(AgentGoalService.BackgroundContext ctx, Set<String> chain) {
        return equipAxe(ctx) || !hasAxe(ctx) && acquire(ctx, WOODEN_AXE, 1, chain);
    }

    private boolean equipAxe(AgentGoalService.BackgroundContext ctx) {
        String id = AgentLocationSource.axeInBag(ctx.maid());
        return id != null && dispatch(ctx, "equip/" + id, 20, () -> AgentGoalService.equipForGoal(
                ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(), id));
    }

    private boolean craftReady(AgentGoalService.BackgroundContext ctx, RecipeHolder<?> holder,
                               CraftingRecipe craft, Set<String> chain) {
        String key = "recipe/" + holder.id();
        if (!available(ctx, key)) return false;
        var delta = AgentCraftAction.stockChange(ctx.level(), AgentCraftAction.backpack(ctx.maid()), craft);
        String output = itemId(craft.getResultItem(ctx.level().registryAccess()));
        if (delta.getOrDefault(output, 0) <= 0 || !keepsStock(ctx, chain, delta)) return false;
        if (AgentCraftAction.needsTable(craft)) {
            return craftAtTable(ctx, holder, key, chain, delta);
        }
        return dispatch(ctx, key, 0, () -> AgentGoalService.craftForGoal(ctx.level().getServer(),
                ctx.maid().getUUID(), ctx.goal().id(), holder.id().toString()));
    }

    void resourceFinished(AgentGoalService.ResourceOutcome outcome, long now) {
        if ("completed".equals(outcome.status())) lastSearchProgress = now;
        if (fertilizerRefreshCrop != null && !fertilizerRefreshHarvested
                && fertilizerRefreshCrop.equals(outcome.target())) {
            if ("harvested".equals(outcome.reason())) fertilizerRefreshHarvested = true;
            else fertilizerRefreshCrop = null;
        }
        if (fertilizerSeedlingSoil != null && fertilizerSeedlingSoil.equals(outcome.target())) {
            fertilizerSeedlingPlanted |= "used_item".equals(outcome.reason());
            fertilizerSeedlingSoil = null;
        }
        if (!CRAFTING_TABLE.equals(outcome.targetIdentity()) || outcome.target() == null) return;
        String approach = "table_approach/" + outcome.target().asLong();
        switch (outcome.reason()) {
            case "crafted" -> {
                lastCraftTable = outcome.target();
                craftTableReadyAt = now + CRAFT_TABLE_COOLDOWN;
                tried.remove(approach);
            }
            case "no_interaction_stand", "all_stands_failed", "no_reachable_stand", "relay_no_progress", "segment_limit" ->
                    tried.put(approach, now + 100);
        }
    }

    private boolean craftAtTable(AgentGoalService.BackgroundContext ctx, RecipeHolder<?> holder, String key,
                                 Set<String> chain, Map<String, Integer> delta) {
        var level = ctx.level();
        var maid = ctx.maid();
        var server = level.getServer();
        var worker = maid.getUUID();
        if (!ctx.owner().mayBuild()) return false;
        var tables = new java.util.LinkedHashSet<BlockPos>();
        if (lastCraftTable != null && (ctx.now() < craftTableReadyAt
                || AgentCraftAction.hasCraftingTableAt(level, maid, lastCraftTable))) {
            tables.add(lastCraftTable);
        }
        tables.addAll(AgentGoalService.teamProductionStations(maid, ctx.goal(), CRAFTING_TABLE));
        var reachable = AgentCraftAction.nearbyCraftingTable(level, maid,
                pos -> level.mayInteract(ctx.owner(), pos) && maid.isWithinRestriction(pos));
        if (reachable != null) tables.add(reachable);
        tables.addAll(AgentCropAction.nearby(level, maid, state -> state.is(Blocks.CRAFTING_TABLE)));
        boolean occupied = false;
        boolean waitForPeer = false;
        for (var table : tables) {
            if (!level.isInWorldBounds(table) || !level.getWorldBorder().isWithinBounds(table)
                    || !level.mayInteract(ctx.owner(), table) || !maid.isWithinRestriction(table)) continue;
            boolean inReach = AgentCraftAction.hasCraftingTableAt(level, maid, table);
            if (routeBlocked(ctx, null, table, inReach)
                    || !inReach && (!available(ctx, "table_approach/" + table.asLong())
                        || AgentGoalService.reviewTargetChanged(ctx, table, CRAFTING_TABLE))) continue;
            if (table.equals(lastCraftTable) && ctx.now() < craftTableReadyAt) return true;
            if (AgentGoalService.resourceClaimedByPeer(server, worker, level, table, null)) {
                occupied = true;
                // A continuous claim can defer this planner only once until it releases the table.
                long waitUntil = occupiedTables.computeIfAbsent(table, pos -> ctx.now() + CRAFT_TABLE_COOLDOWN);
                waitForPeer |= ctx.now() < waitUntil;
                continue;
            }
            occupiedTables.remove(table);
            var result = AgentGoalService.reachInteractForGoal(server, worker, ctx.goal().id(), "craft",
                    table.getX(), table.getY(), table.getZ(), holder.id().toString(), null, null, null);
            audit(ctx, key + "/" + table.asLong(), result.json().isEmpty() ? result.reason() : result.json());
            if (result.ok()) return true;
            switch (result.reason()) {
                case "target_not_known", "target_out_of_bounds", "station_not_permitted", "order_approach_exhausted" -> { }
                default -> { return false; }
            }
        }
        if (occupied) return waitForPeer;
        var previous = new HashMap<>(protectedStock);
        delta.forEach((item, change) -> {
            if (change < 0) protectedStock.merge(item, -change, Math::max);
        });
        try {
            return workstation(ctx, CRAFTING_TABLE, chain);
        } finally {
            protectedStock.clear();
            protectedStock.putAll(previous);
        }
    }

    private boolean keepsStock(AgentGoalService.BackgroundContext ctx, Set<String> chain, Map<String, Integer> delta) {
        return keepsStock(item -> count(ctx, item), chain, protectedStock, delta);
    }

    static boolean keepsStock(java.util.function.ToIntFunction<String> count, Set<String> chain,
                              Map<String, Integer> protectedStock, Map<String, Integer> delta) {
        return delta.entrySet().stream().noneMatch(change -> {
            if (change.getValue() >= 0) return false;
            String item = change.getKey();
            int held = count.applyAsInt(item);
            return held + change.getValue() < (chain.contains(item) ? held : protectedStock.getOrDefault(item, 0));
        });
    }

    private boolean produce(AgentGoalService.BackgroundContext ctx, RecipeHolder<?> holder,
                            String output, int outputMinimum, Set<String> chain) {
        var recipe = holder.value();
        String key = "recipe/" + holder.id();
        if (!available(ctx, key)) return false;
        var level = ctx.level();
        var maid = ctx.maid();
        var server = level.getServer();
        String goal = ctx.goal().id();
        var worker = maid.getUUID();
        var backpack = AgentCraftAction.backpack(maid);
        if (backpack == null) return false;
        if (recipe instanceof CraftingRecipe craft && AgentCraftAction.canCraft(level, backpack, craft, true)
                && keepsStock(ctx, chain, AgentCraftAction.stockChange(level, backpack, craft)))
            return craftReady(ctx, holder, craft, chain);
        var needed = new LinkedHashMap<List<String>, Integer>();
        for (var ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) needed.merge(Arrays.stream(ingredient.getItems()).map(AgentAcquisition::itemId)
                    .distinct().sorted().toList(), 1, Integer::sum);
        }
        var assigned = new HashMap<String, Integer>();
        var deficits = new LinkedHashMap<List<String>, Integer>();
        for (var entry : needed.entrySet().stream().sorted(Comparator.comparingInt(e -> e.getKey().size())).toList()) {
            int missing = entry.getValue();
            for (String input : entry.getKey()) {
                int used = Math.min(missing, Math.max(0, count(ctx, input) - assigned.getOrDefault(input, 0)
                        - protectedStock.getOrDefault(input, 0)));
                if (used > 0) assigned.merge(input, used, Integer::sum);
                missing -= used;
            }
            if (missing > 0) deficits.put(entry.getKey(), missing);
        }
        for (var entry : deficits.entrySet()) {
            var options = entry.getKey().stream().filter(item -> !chain.contains(item))
                    .sorted(Comparator.<String>comparingInt(item -> count(ctx, item)).reversed()).toList();
            for (String input : options) {
                int minimum = count(ctx, input) + entry.getValue();
                String supplyKey = "supply/" + input;
                if (available(ctx, supplyKey)
                        && GroupTeamDelegation.reserveStockedMaterial(server, goal, worker, input, minimum)) {
                    tried.put(supplyKey, ctx.now() + 600);
                    nextStep = ctx.now() + 20;
                    return true;
                }
                var previous = new HashMap<>(protectedStock);
                assigned.forEach((item, held) -> protectedStock.merge(item, held, Math::max));
                boolean huntStep = AgentCraftAction.acceptsHuntIngredient(level, holder, output, input);
                if (huntStep) recipePath.add(new AgentHuntDemand.Step(holder.id(), output, outputMinimum, input, minimum));
                try {
                    if (acquire(ctx, input, minimum, chain)) return true;
                } finally {
                    if (huntStep) recipePath.removeLast();
                    protectedStock.clear();
                    protectedStock.putAll(previous);
                }
            }
        }
        if (!deficits.isEmpty()) return false;
        if (!(recipe instanceof AbstractCookingRecipe smelting) || recipe.getType() != RecipeType.SMELTING) return false;
        var furnaces = AgentCropAction.nearby(level, maid, state -> state.is(Blocks.FURNACE));
        if (furnaces.isEmpty()) return workstation(ctx, "minecraft:furnace", chain);
        String input = assigned.keySet().stream().filter(id -> keepsStock(ctx, chain, Map.of(id, -1)))
                .sorted()
                .findFirst().orElse(null);
        if (input == null) return false;
        String fuel = null;
        for (int slot = 0; slot < backpack.getSlots(); slot++) {
            var stack = backpack.getStackInSlot(slot);
            if (stack.getBurnTime(RecipeType.SMELTING) >= smelting.getCookingTime()
                    && (input.equals(itemId(stack)) ? keepsStock(ctx, chain, Map.of(input, -2))
                    : keepsStock(ctx, chain, Map.of(input, -1, itemId(stack), -1)))) {
                fuel = itemId(stack);
                break;
            }
        }
        if (fuel == null) return acquire(ctx, "minecraft:charcoal", 1, chain)
                || acquire(ctx, "minecraft:coal", 1, chain);
        String selectedFuel = fuel;
        for (BlockPos pos : furnaces) {
            if (dispatch(ctx, key + "/" + pos.asLong(), 100, () -> AgentGoalService.reachInteractForGoal(
                    server, worker, goal, "smelt", pos.getX(), pos.getY(), pos.getZ(), null, input, selectedFuel))) return true;
        }
        return false;
    }

    private boolean workstation(AgentGoalService.BackgroundContext ctx, String item, Set<String> chain) {
        wantedSources.add(item);
        boolean table = item.equals(CRAFTING_TABLE);
        if (!table) {
            for (var pos : AgentGoalService.teamProductionStations(ctx.maid(), ctx.goal(), item)) {
                var state = AgentProductionRoute.loaded(ctx.level(), pos);
                if (state != null && item.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())
                        && approachPeer(ctx, pos)) return true;
            }
            if (AgentSurfaceObservation.forTeam(ctx).hasDistantFacility(ctx, item)) return false;
        }
        var server = ctx.level().getServer();
        if (count(ctx, item) == 0) {
            String supply = "workstation/" + item;
            var worker = ctx.maid().getUUID();
            String goal = ctx.goal().id();
            if (GroupTeamDelegation.awaitingMaterial(server, goal, worker, item)) return true;
            boolean canCraft = recipes.getOrDefault(item, List.of()).stream().anyMatch(holder ->
                    holder.value() instanceof CraftingRecipe craft
                            && AgentCraftAction.canCraft(ctx.level(), AgentCraftAction.backpack(ctx.maid()), craft, false)
                            && keepsStock(ctx, chain, AgentCraftAction.stockChange(ctx.level(),
                                AgentCraftAction.backpack(ctx.maid()), craft)));
            if (!canCraft && available(ctx, supply)) {
                tried.put(supply, ctx.now() + 200);
                if ((table ? GroupTeamDelegation.reserveStockedMaterial(server, goal, worker, item, 1)
                        : GroupTeamDelegation.reserveMaterial(server, goal, worker, item, 1))) return true;
            }
            return acquire(ctx, item, 1, chain);
        }
        for (var pos : AgentCraftAction.scanPlaceCandidates(ctx.level(), ctx.maid(), new java.util.TreeSet<>()).candidates()) {
            if (dispatch(ctx, "place/" + item + "/" + pos.asLong(), 100,
                    () -> AgentGoalService.placeForGoal(server, ctx.maid().getUUID(), ctx.goal().id(),
                            item, pos.getX(), pos.getY(), pos.getZ()))) return true;
        }
        return false;
    }

    private boolean approachPeer(AgentGoalService.BackgroundContext ctx, BlockPos target) {
        var feet = ctx.maid().blockPosition();
        if (target == null || target.distSqr(feet) > AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE) {
            return false;
        }
        var stands = new java.util.LinkedHashSet<BlockPos>();
        for (var pos : BlockPos.withinManhattan(target, 2, 1, 2)) {
            if (!pos.equals(target) && !pos.equals(feet)) stands.add(pos.immutable());
        }
        for (var stand : stands.stream().filter(pos -> available(ctx, "peer/" + pos.asLong()))
                .filter(pos -> AgentGroupMining.rendezvousStand(ctx.maid(), pos))
                .sorted(Comparator.comparingDouble(feet::distSqr)).limit(6).toList()) {
            String key = "peer/" + stand.asLong();
            if (AgentGroupMining.rendezvousPath(ctx.maid(), stand) == null) {
                tried.put(key, ctx.now() + 200);
                continue;
            }
            var result = navigate(ctx, stand);
            tried.put(key, ctx.now() + 200);
            if (result.ok()) return true;
        }
        return false;
    }

    private static AgentRanch.Timing ranchTiming(AgentGoalService.BackgroundContext ctx, String item, int missing,
                                                List<net.minecraft.world.entity.animal.Animal> hunters, long breedTicks) {
        // Loot varies by recipe, equipment and table. One unit per animal is only a planning estimate.
        long huntTicks = hunters.stream().limit(missing)
                .mapToLong(animal -> 100 + Math.round(10 * animal.distanceTo(ctx.maid()))).sum();
        long deliveryTicks = 200 + Math.round(10 * ctx.maid().distanceTo(ctx.owner()));
        long remaining = GroupTeamDelegation.workerTicksRemaining(ctx.level().getServer(), ctx.goal().id(), ctx.now());
        return new AgentRanch.Timing(count(ctx, item), missing, hunters.size(), huntTicks, breedTicks, deliveryTicks, remaining);
    }

    private boolean findLocalPen(AgentGoalService.BackgroundContext ctx, String product,
                                 List<net.minecraft.world.entity.animal.Animal> nearby) {
        String key = "ranch/" + product + "/local";
        if (nearby.isEmpty() || !available(ctx, key)) return false;
        tried.put(key, ctx.now() + 200);
        for (var animal : nearby.stream().limit(3).toList()) {
            var lead = new AgentRanch.Lead(animal.blockPosition(), BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()), ctx.now());
            var census = AgentRanchCensus.observe(ctx.level(), ctx.owner(), ctx.maid(), lead.position(),
                    lead.species(), ctx.maid()::isWithinRestriction);
            if (census.complete() && AgentRanch.reserve(ctx.level(), lead, census).size() == 2) {
                AgentRanch.established(ctx, lead, product, census);
                return true;
            }
        }
        return false;
    }

    private boolean establishRanch(AgentGoalService.BackgroundContext ctx, String product, Set<String> chain) {
        var site = ranchField;
        var adults = site.adults(ctx);
        if (ctx.now() >= ranchFieldDeadline) return finishField(ctx, "site_expired");
        if (adults.size() != 2) return finishField(ctx, "adult_unavailable count=" + adults.size());
        if (!GroupTeamDelegation.permits(ctx.level().getServer(), ctx.goal().id(), ctx.maid().getUUID())) {
            return finishField(ctx, "construction_permission_lost");
        }
        var gate = site.gate();
        var maid = ctx.maid();
        var lureStand = site.lureStand();
        boolean closed = site.matches(ctx, gate);
        ranchGatePlaced |= closed;
        if (ranchGatePlaced) {
            // A transiently open gate still occupies the entrance and has already consumed its part.
            if (!closed) return true;
            if (!site.inside(maid.blockPosition())) {
                approachPeer(ctx, site.center());
                return true;
            }
            if (!adults.stream().allMatch(site::clearOfEntrance)) {
                if (lureStand.equals(maid.blockPosition())) {
                    adults.stream().filter(adult -> !site.clearOfEntrance(adult))
                            .forEach(adult -> site.guide(ctx, adult));
                } else {
                    AgentGoalService.navigateTeamSurfaceSegment(ctx, lureStand, false);
                }
                return true;
            }
            var lead = site.lead(ctx.now());
            var census = AgentRanch.census(ctx, lead, product);
            if (census.complete()) {
                AgentRanch.established(ctx, lead, product, census);
                finishField(ctx, "closed_visible count=" + census.seen().size());
                return true;
            }
            if (!lureStand.equals(maid.blockPosition())) {
                AgentGoalService.navigateTeamSurfaceSegment(ctx, lureStand, false);
            } else {
                approachPeer(ctx, site.center());
            }
            return true;
        }

        var unbuilt = site.fences().stream().filter(pos -> !site.matches(ctx, pos)).toList();
        if (ranchBuildingParts(ctx, false, unbuilt.size(), chain)
                || ranchBuildingParts(ctx, true, 1, chain)) return true;
        if (AgentRanchField.partStock(ctx, false) < unbuilt.size() || AgentRanchField.partStock(ctx, true) < 1) {
            return finishField(ctx, "materials_unavailable fences=" + AgentRanchField.partStock(ctx, false)
                    + "/" + unbuilt.size() + " gates=" + AgentRanchField.partStock(ctx, true) + "/1");
        }
        if (!unbuilt.isEmpty()) {
            for (var pos : unbuilt.stream().filter(cell -> site.accepts(ctx, cell))
                    .sorted(Comparator.comparingDouble(cell -> maid.distanceToSqr(cell.getCenter()))).toList()) {
                if (site.place(ctx, pos)) {
                    lastSearchProgress = ctx.now();
                    audit(ctx, "ranch_place", pos.toShortString());
                    return true;
                }
                if (approachPeer(ctx, pos)) return true;
            }
            return true;
        }
        for (var adult : adults) {
            if (site.clearOfEntrance(adult)) site.releaseLead(ctx, adult);
        }
        var atEntrance = adults.stream().filter(animal -> !site.clearOfEntrance(animal)).toList();
        if (atEntrance.isEmpty()) {
            if (!site.inside(maid.blockPosition())) {
                AgentGoalService.navigateTeamSurfaceSegment(ctx, lureStand, false);
            } else if (site.place(ctx, gate)) {
                ranchGatePlaced = true;
                lastSearchProgress = ctx.now();
                audit(ctx, "ranch_gate", gate.toShortString());
            } else {
                for (var stand : List.of(gate.north(), gate.north().west(), gate.north().east())) {
                    if (!stand.equals(maid.blockPosition())
                            && AgentGoalService.navigateTeamSurfaceSegment(ctx, stand, false).ok()) break;
                }
            }
            return true;
        }
        boolean holdingLure = atEntrance.getFirst().isFood(maid.getMainHandItem());
        boolean hasLead = atEntrance.stream().anyMatch(animal -> site.leads(ctx, animal));
        if (holdingLure || hasLead) {
            if (!lureStand.equals(maid.blockPosition())) {
                AgentGoalService.navigateTeamSurfaceSegment(ctx, lureStand, false);
            } else if (holdingLure) {
                var guideOrder = new ArrayList<>(adults.stream().filter(site::parkingInLane).toList());
                atEntrance.stream().sorted(Comparator.comparingDouble(row ->
                        row.blockPosition().distSqr(site.center()))).forEach(guideOrder::add);
                for (var animal : guideOrder) {
                    if (site.leads(ctx, animal) || !site.guide(ctx, animal)) continue;
                    String guide = "ranch_guide/" + animal.getUUID();
                    if (available(ctx, guide)) {
                        tried.put(guide, ctx.now() + 100);
                        audit(ctx, guide, "from=" + animal.blockPosition().toShortString()
                                + " destination=" + site.guideDestination(animal).toShortString());
                    }
                    break;
                }
            }
            // A transient path failure should leave the worker inside with the lure.
            return true;
        }
        for (var animal : atEntrance) {
            int foodSlot = AgentRanch.foodSlot(ctx.maid(), animal);
            if (!animal.isFood(ctx.maid().getMainHandItem()) && foodSlot >= 0) {
                String food = itemId(ctx.maid().getAvailableBackpackInv().getStackInSlot(foodSlot));
                if (dispatch(ctx, "equip/" + food, 20, () -> AgentGoalService.equipForGoal(ctx.level().getServer(),
                        ctx.maid().getUUID(), ctx.goal().id(), food))) return true;
            }
            if (count(ctx, "minecraft:lead") > 0) {
                if (site.attachLead(ctx, animal, ranchFieldDeadline)) return true;
                if (approachPeer(ctx, animal.blockPosition())) return true;
            }
            if (foodSlot < 0 && !animal.isFood(ctx.maid().getMainHandItem())) {
                for (String food : AgentCropAction.CULTIVATED_PRODUCTS) {
                    if (animal.isFood(BuiltInRegistries.ITEM.get(ResourceLocation.parse(food)).getDefaultInstance())
                            && ranchParts(ctx, food, 1, chain)) return true;
                }
                return finishField(ctx, "compatible_lure_unavailable");
            }
            if (approachPeer(ctx, animal.blockPosition())) return true;
        }
        return true;
    }

    private static List<RecipeHolder<?>> ranchRecipes(AgentGoalService.BackgroundContext ctx,
                                                     List<RecipeHolder<?>> holders, boolean gate) {
        return holders.stream().filter(holder -> holder.value() instanceof CraftingRecipe
                && AgentRanchField.isPart(holder.value().getResultItem(ctx.level().registryAccess()), gate)).toList();
    }

    private boolean ranchBuildingParts(AgentGoalService.BackgroundContext ctx, boolean gate, int needed,
                                       Set<String> chain) {
        int missing = needed - AgentRanchField.partStock(ctx, gate);
        if (missing <= 0) return false;
        var options = gate ? gateRecipes : fenceRecipes;
        if (options.isEmpty()) return false;
        var level = ctx.level();
        Set<String> logs = new HashSet<>();
        for (var pos : AgentCropAction.nearby(level, ctx.maid(),
                state -> state.is(net.minecraft.tags.BlockTags.LOGS))) {
            logs.add(BuiltInRegistries.ITEM.getKey(level.getBlockState(pos).getBlock().asItem()).toString());
        }
        Map<String, Integer> priorities = new LinkedHashMap<>();
        for (var holder : options) {
            String part = itemId(holder.value().getResultItem(level.registryAccess()));
            int priority = holder.value().getIngredients().stream()
                    .flatMap(ingredient -> Arrays.stream(ingredient.getItems()))
                    .filter(stack -> stack.is(ItemTags.PLANKS))
                    .mapToInt(stack -> ranchWoodPriority(ctx, itemId(stack), logs)).max().orElse(0);
            priorities.merge(part, priority, Math::max);
        }
        for (String part : priorities.keySet().stream()
                .sorted(Comparator.comparingInt(priorities::get).reversed()).toList()) {
            if (ranchParts(ctx, part, count(ctx, part) + missing, chain)) return true;
        }
        return false;
    }

    private int ranchWoodPriority(AgentGoalService.BackgroundContext ctx, String plank, Set<String> logs) {
        if (count(ctx, plank) > 0) return 3;
        return recipes.getOrDefault(plank, List.of()).stream()
                .flatMap(holder -> holder.value().getIngredients().stream())
                .flatMap(ingredient -> Arrays.stream(ingredient.getItems()))
                .map(AgentAcquisition::itemId)
                .mapToInt(item -> count(ctx, item) > 0 ? 2 : logs.contains(item) ? 1 : 0)
                .max().orElse(0);
    }

    private boolean ranchParts(AgentGoalService.BackgroundContext ctx, String item, int needed, Set<String> chain) {
        if (count(ctx, item) >= needed) return false;
        var server = ctx.level().getServer();
        var goal = ctx.goal().id();
        var worker = ctx.maid().getUUID();
        return GroupTeamDelegation.awaitingMaterial(server, goal, worker, item)
                || GroupTeamDelegation.reserveStockedMaterial(server, goal, worker, item, needed)
                || acquire(ctx, item, needed, chain);
    }

    private boolean awaitStockBeforeProduction(AgentGoalService.BackgroundContext ctx, String item, int needed) {
        var server = ctx.level().getServer();
        var goal = ctx.goal().id();
        var worker = ctx.maid().getUUID();
        if (GroupTeamDelegation.awaitingMaterial(server, goal, worker, item)
                || GroupTeamDelegation.reserveStockedMaterial(server, goal, worker, item, needed)) return true;
        if (!GroupTeamDelegation.permits(server, goal, worker)
                || !AgentGoalService.teamMaterialAllowed(server, worker, goal, item)) return false;
        // Give the first assignment and inventory updates time to reach the normal supply poll.
        return ctx.now() < supplyRecheckUntil.computeIfAbsent(item, ignored -> ctx.now() + SUPPLY_RECHECK_TICKS);
    }

    private boolean finishField(AgentGoalService.BackgroundContext ctx, String detail) {
        ranchField.stopGuide(ctx);
        for (var adult : ranchField.adults(ctx)) ranchField.releaseLead(ctx, adult);
        AgentRanchWork.get(ctx.level()).release(ctx.goal().id());
        ranchField = null;
        ranchFieldProduct = null;
        ranchGatePlaced = false;
        audit(ctx, "ranch_field", detail);
        return false;
    }

    private boolean recheckRanch(AgentGoalService.BackgroundContext ctx, String item) {
        return recheckRanch(ctx, item, 1);
    }

    private boolean recheckRanch(AgentGoalService.BackgroundContext ctx, String item, int missing) {
        var level = ctx.level();
        var maid = ctx.maid();
        if (!GroupTeamDelegation.permits(level.getServer(), ctx.goal().id(), maid.getUUID())) return false;
        String purpose = "ranch/" + item;
        var lead = AgentRanch.nearest(ctx.owner(), maid, item, candidate ->
                available(ctx, purpose + "/" + candidate.position().asLong()));
        if (lead == null) return false;
        var pos = lead.position();
        String key = purpose + "/" + pos.asLong();
        if (maid.distanceToSqr(pos.getCenter()) > AgentRanchCensus.VIEW_RANGE * AgentRanchCensus.VIEW_RANGE
                || !level.areEntitiesLoaded(ChunkPos.asLong(pos))) {
            if (travel(ctx, purpose, null, pos)) return true;
            tried.put(key, ctx.now() + SEARCH_TIMEOUT);
            return false;
        }

        var result = AgentRanch.census(ctx, lead, item);
        audit(ctx, "ranch_census", "position=" + pos.toShortString() + " species=" + lead.species()
                + " result=" + result.reason() + " count=" + (result.complete() ? result.seen().size() : "unknown"));
        if ("obscured".equals(result.reason()) && available(ctx, key + "/view")) {
            tried.put(key + "/view", ctx.now() + 600);
            if (approachPeer(ctx, pos)) return true;
        }
        boolean milk = item.equals("minecraft:milk_bucket");
        if (!milk && result.complete()) {
            var hunters = AgentAnimalAction.huntTargets(level, maid, ctx.goal(), item);
            var pair = AgentRanch.reserve(level, lead, result);
            var ready = result.seen().stream().filter(animal -> pair.contains(animal.getUUID()))
                    .filter(animal -> animal.getAge() == 0).toList();
            long youngestWait = result.seen().stream().filter(net.minecraft.world.entity.animal.Animal::isBaby)
                    .filter(animal -> ctx.now() - observedYoung.computeIfAbsent(animal.getUUID(), id -> ctx.now())
                            < GROWTH_STALL_TICKS + 100)
                    .mapToLong(animal -> -(long) animal.getAge() + 100).min().orElse(Long.MAX_VALUE);
            long breedTicks = Math.min(youngestWait, ready.size() == 2 ? GROWTH_STALL_TICKS + 100L : Long.MAX_VALUE);
            var timing = ranchTiming(ctx, item, missing, hunters, breedTicks);
            if (available(ctx, key + "/estimate")) {
                tried.put(key + "/estimate", ctx.now() + 600);
                audit(ctx, "ranch_route", timing + " choice=" + timing.choose());
            }
            if (timing.choose() == AgentRanch.Production.BREED) {
                if (breed(ctx, lead, key, ready, youngestWait == breedTicks)) return true;
                if (ranchWaiting && hunters.isEmpty()) return false;
                ranchWaiting = false;
            }
        } else if (!milk && ("open_gate".equals(result.reason()) || "open_or_overflow".equals(result.reason()))) {
            audit(ctx, "ranch_pen_required", "close the gate or complete the fence at " + pos.toShortString());
        }
        tried.put(key, ctx.now() + 600);
        for (var animal : result.seen()) {
            if (AgentAnimalAction.targetRejection(level, maid, ctx.goal(), animal, item) != null) continue;
            if (!milk && !maid.getMainHandItem().is(ItemTags.AXES)
                    && !AgentNativeHunt.canUse(maid, ctx.goal(), animal, item)) {
                if (prepareAxe(ctx, new HashSet<>(Set.of(item)))) return true;
                continue;
            }
            if (interact(ctx, milk ? "milk" : "hunt", animal.blockPosition(), animal.getUUID(), milk ? null : item)) {
                return true;
            }
        }
        return false;
    }

    private boolean breed(AgentGoalService.BackgroundContext ctx, AgentRanch.Lead lead, String key,
                          List<net.minecraft.world.entity.animal.Animal> ready, boolean young) {
        var maid = ctx.maid();
        if (young
                || ready.stream().filter(net.minecraft.world.entity.animal.Animal::isInLove).count() >= 2) {
            ranchWaiting = true;
            if (young && !maid.getMainHandItem().is(ItemTags.AXES) && equipAxe(ctx)) return true;
            nextStep = ctx.now() + 80;
            return false;
        }
        var candidates = ready.stream().filter(animal -> !animal.isInLove() && animal.canFallInLove())
                .filter(animal -> animal.isFood(maid.getMainHandItem()) || AgentRanch.foodSlot(maid, animal) >= 0)
                .sorted(Comparator.comparingDouble(maid::distanceToSqr)).toList();
        int needed = ready.stream().anyMatch(net.minecraft.world.entity.animal.Animal::isInLove) ? 1 : 2;
        if (candidates.size() < needed || needed == 2 && !AgentRanch.hasPairFood(maid, candidates)) {
            return planRanchFeed(ctx, key, ready, needed);
        }
        for (var animal : candidates) {
            if (!AgentAnimalAction.inReach(maid, animal)) {
                if (approachPeer(ctx, animal.blockPosition())) return true;
                continue;
            }
            var outcome = AgentRanch.feed(ctx, lead, animal);
            audit(ctx, "ranch_feed", outcome.ok() ? outcome.json() : outcome.reason());
            if (outcome.ok()) {
                lastSearchProgress = ctx.now();
                tried.put(key, ctx.now() + 1);
                return true;
            }
        }
        return false;
    }

    private boolean planRanchFeed(AgentGoalService.BackgroundContext ctx, String key,
                                  List<net.minecraft.world.entity.animal.Animal> ready, int needed) {
        String retry = key + "/food";
        if (!available(ctx, retry)) return false;
        tried.put(retry, ctx.now() + SEARCH_TIMEOUT);
        var data = AgentGoalSavedData.get(ctx.level().getServer());
        for (String crop : AgentCropAction.CULTIVATED_PRODUCTS) {
            var food = BuiltInRegistries.ITEM.get(ResourceLocation.parse(crop)).getDefaultInstance();
            if (ready.stream().filter(animal -> !animal.isInLove() && animal.isFood(food)).limit(needed).count() < needed) continue;
            var plot = data.teamField(ctx.goal(), crop);
            if (plot == null) plot = selectPlot(ctx, crop);
            if (plot == null) continue;
            data.putTeamField(ctx.goal(), crop, plot, ctx.now());
            ranchFeedCrop = crop;
            ranchFeedTarget = needed;
            ranchFeedDeadline = ctx.now() + GROWTH_STALL_TICKS;
            audit(ctx, "ranch_feed_plan", crop + " x" + needed);
            return true;
        }
        audit(ctx, "ranch_feed_unavailable", "compatible food or an accessible field required");
        return false;
    }

    private boolean searchForAnimal(AgentGoalService.BackgroundContext ctx, String item) {
        offerEncounterSpecies(ctx, item);
        if (assistEncounter(ctx)) return true;
        if (AgentFriendlyEncounter.enabled(ctx.level()) && searchingSpecies.stream().anyMatch(type -> {
            var search = AgentEncounterSavedData.get(ctx.level()).search(AgentFriendlyEncounter.scope(ctx.goal(), type), ctx.now());
            return search != null && search.ticks >= AgentEncounterSavedData.SEARCH_TICKS;
        })) return false;
        return confirmedAnimal(ctx, item);
    }

    private boolean confirmedAnimal(AgentGoalService.BackgroundContext ctx, String item) {
        var level = ctx.level();
        var maid = ctx.maid();
        var data = AgentGoalSavedData.get(level.getServer());
        String purpose = "animal/" + item;
        var retained = data.teamJourney(ctx.goal(), purpose);
        var sightings = data.teamAnimals(ctx.goal()).stream().filter(row -> row.products().contains(item))
                .sorted(Comparator.<AgentAnimalSearch.Sighting>comparingInt(row ->
                                retained != null && retained.target().equals(row.uuid()) ? 0 : 1)
                        .thenComparingDouble(row -> maid.blockPosition().distSqr(row.pos()))).toList();
        for (var row : sightings) {
            if (!available(ctx, "journey/" + row.uuid())) continue;
            boolean pinned = retained != null && retained.target().equals(row.uuid());
            var entity = level.getEntity(row.uuid());
            var target = pinned ? retained.destination() : row.pos();
            if (entity instanceof net.minecraft.world.entity.animal.Animal animal) {
                if (AgentAnimalAction.targetRejection(level, maid, ctx.goal(), animal, item) != null) continue;
                target = entity.blockPosition();
                if (AgentAnimalSearch.inApproachRange(ctx, animal)) continue;
            } else if (level.areEntitiesLoaded(ChunkPos.asLong(target))
                    || !pinned && ctx.now() - row.confirmed() >= SEARCH_TIMEOUT) {
                continue;
            }
            if (!AgentAnimalSearch.inSurveyReach(ctx, target)
                    || !maid.isWithinRestriction(target) || !level.getWorldBorder().isWithinBounds(target)
                    || !level.mayInteract(ctx.owner(), target)) continue;
            if (routeBlocked(ctx, row.uuid(), target, false)) continue;
            if (travel(ctx, purpose, row.uuid(), target)) {
                speciesSearch.begin(ctx, searchingSpecies, nextStep, segmentAction, null);
                return true;
            }
        }
        if (retained != null) data.putTeamJourney(ctx.goal(), purpose, null);
        return false;
    }

    private boolean confirmedResourceTravel(AgentGoalService.BackgroundContext ctx) {
        if (fieldNeedingHoe != null) return false;
        var field = AgentSurfaceObservation.forTeam(ctx);
        var general = new HashSet<>(wantedSources);
        general.removeIf(item -> AgentLocationSource.forItem(item) != null);
        return field.leads(ctx, general, farmProduct, needsBed).stream()
                .filter(lead -> lead.entity() == null && lead.rank() <= 1)
                .filter(lead -> ctx.maid().blockPosition().distSqr(lead.pos()) > 25
                        && !routeBlocked(ctx, null, lead.pos(), false)
                        && available(ctx, "journey/resource/" + lead.pos().asLong()))
                .anyMatch(lead -> travel(ctx, "resource", null, lead.pos()));
    }

    private boolean walkToLocation(AgentGoalService.BackgroundContext ctx, BlockPos stand) {
        if (ctx.maid().blockPosition().distSqr(stand) <= 144) {
            String key = "location_stand/" + stand.asLong();
            if (!available(ctx, key)) return false;
            var result = AgentGoalService.navigateTeamSurfaceSegment(ctx, stand, false);
            tried.put(key, ctx.now() + 160);
            audit(ctx, key, result.ok() ? result.actionId() : result.reason());
            return result.ok();
        }
        return travel(ctx, "location", null, stand);
    }

    private void updateJourney(AgentGoalService.BackgroundContext ctx, String purpose, UUID target, BlockPos pos) {
        var data = AgentGoalSavedData.get(ctx.level().getServer());
        var worker = ctx.maid().getUUID();
        var feet = ctx.maid().blockPosition();
        if (!purpose.equals(journeyKind) || journey == null || !java.util.Objects.equals(journey.target(), target)
                || target == null && journey.destination().distSqr(pos) > 25) {
            var saved = target == null ? null : data.teamJourney(ctx.goal(), purpose);
            journey = saved != null && worker.equals(saved.worker()) && target.equals(saved.target()) ? saved
                    : AgentSurfaceJourney.Progress.begin(target, worker, feet, pos, ctx.now());
            journeyKind = purpose;
            route = null;
            audit(ctx, "journey_start", "purpose=" + purpose + " target=" + target + " from=" + feet.toShortString()
                    + " destination=" + pos.toShortString() + " start_distance=" + journey.start());
        }
        journey = journey.sample(feet, pos, ctx.now());
        if (target != null) data.putTeamJourney(ctx.goal(), purpose, journey);
    }

    private boolean travel(AgentGoalService.BackgroundContext ctx, String purpose, UUID target, BlockPos pos) {
        var feet = ctx.maid().blockPosition();
        String key = target == null ? "journey/" + purpose + "/" + pos.asLong() : "journey/" + target;
        if (!available(ctx, key)) return false;
        updateJourney(ctx, purpose, target, pos);
        if (ctx.now() - journey.advanced() >= AgentSurfaceJourney.STALL_TICKS) {
            tried.put(key, ctx.now() + SEARCH_TIMEOUT);
            audit(ctx, "journey_stalled", key + " no_progress_ticks=" + (ctx.now() - journey.advanced())
                    + " nearest_distance=" + journey.nearest() + " feet=" + feet.toShortString());
            if (target != null && purpose.startsWith("animal/")) {
                var failure = AgentOrderRouteFailure.capture(ctx.level(), target, pos, feet, null,
                        ctx.maid().getUUID(), ctx.now());
                AgentGoalSavedData.get(ctx.level().getServer()).rememberOrderRoute(ctx.goal(), failure);
                audit(ctx, "route_failure", failure.detail() + " reason=journey_stalled");
            }
            journey = null;
            route = null;
            return false;
        }
        if (segmentAction != null) return true;
        updateSurveyChunk(ctx);
        unavailableStands.values().removeIf(until -> until <= ctx.now());
        if (route == null || !route.matches(feet, pos)) {
            route = new AgentSurfaceJourney(feet, pos, ctx.maid().isInWater());
        }
        var level = ctx.level();
        if (!route.advance((x, z) -> AgentSurfaceJourney.surface(level, x, z), unavailableStands::containsKey)) return true;
        var candidates = new java.util.LinkedHashSet<>(route.waypoints());
        if (feet.distSqr(pos) <= 144) {
            BlockPos.withinManhattan(pos, 2, 1, 2).forEach(stand -> candidates.add(stand.immutable()));
        }
        route = null;
        int attempts = 0;
        for (var stand : candidates) {
            if (stand.equals(feet) || stand.equals(pos) || feet.distSqr(stand) > 144
                    || unavailableStands.containsKey(stand) || !ctx.maid().isWithinRestriction(stand)
                    || !AgentScoutObservation.isUsableStand(level, stand)
                    || !level.mayInteract(ctx.owner(), stand)) continue;
            var result = AgentGoalService.navigateTeamSurfaceSegment(ctx, stand, purpose.startsWith("owner/"));
            if ("external_navigation".equals(result.reason())) return true;
            if (result.ok()) {
                segmentAction = result.actionId();
                segmentStart = feet.immutable();
                segmentEnd = stand;
                return true;
            }
            rejectStand(ctx, stand, result.reason());
            if (++attempts >= 4) break;
        }
        if (attempts == 0 && !purpose.startsWith("ranch/") && tryPassageSupport(ctx, feet, pos)) return true;
        if (attempts == 0 && available(ctx, "surface_empty")) {
            tried.put("surface_empty", ctx.now() + 100);
            audit(ctx, "route_rejected", "no_surface_stand feet=" + feet.toShortString() + " purpose=" + purpose);
        }
        nextStep = ctx.now() + (attempts == 0 ? 40 : STEP_INTERVAL);
        return true;
    }

    private boolean tryPassageSupport(AgentGoalService.BackgroundContext ctx, BlockPos feet, BlockPos destination) {
        if (passageSupports >= 2 || !ctx.owner().mayBuild() || !ctx.maid().onGround()
                || !available(ctx, "passage_support")) return false;
        tried.put("passage_support", ctx.now() + 120);
        String item = AgentCraftAction.recoverySupportItem(ctx.maid());
        if (item == null || ctx.goal().contract().requirements().stream().anyMatch(row -> item.equals(row.itemId()))) {
            return false;
        }
        var level = ctx.level();
        for (var direction : Direction.Plane.HORIZONTAL) {
            var exit = feet.relative(direction, 2);
            var gap = feet.relative(direction);
            if (destination.getY() > feet.getY() && level.isEmptyBlock(feet.above(2))
                    && AgentScoutObservation.isUsableStand(level, exit.above(2))) {
                gap = gap.above();
                exit = exit.above(2);
            }
            var support = gap.below();
            if (exit.distSqr(destination) >= feet.distSqr(destination)
                    || !AgentScoutObservation.isUsableStand(level, exit)
                    || !ctx.maid().isWithinRestriction(support) || !level.mayInteract(ctx.owner(), support)
                    || !level.isEmptyBlock(gap) || !level.isEmptyBlock(gap.above())
                    || !AgentCraftAction.canPlaceRecoverySupport(level, ctx.maid(), support)) continue;
            var result = AgentGoalService.placeTeamSurfaceSupport(ctx, item, support);
            audit(ctx, "passage_support", result.ok() ? result.json() : result.reason());
            if (!result.ok()) continue;
            passageSupports++;
            unavailableStands.remove(exit);
            return true;
        }
        return false;
    }

    private void rejectStand(AgentGoalService.BackgroundContext ctx, BlockPos stand, String reason) {
        unavailableStands.put(stand, ctx.now() + 360);
        audit(ctx, "route_rejected", reason + " stand=" + stand.toShortString());
    }

    private void finishSegment(AgentGoalService.BackgroundContext ctx, AgentActionOutcome outcome) {
        segmentAction = null;
        if (journey == null) return;
        var feet = ctx.maid().blockPosition();
        var target = journey.destination();
        double advance = Math.sqrt(segmentStart.distSqr(target)) - Math.sqrt(feet.distSqr(target));
        updateJourney(ctx, journeyKind, journey.target(), target);
        if (journey.advanced() == ctx.now()) {
            if (journeyKind.startsWith("owner/")) {
                handoffSince = ctx.now();
                handoffBest = Math.min(handoffBest, feet.distSqr(target));
            } else {
                lastSearchProgress = ctx.now();
                if ("field".equals(journeyKind)) fieldApproachSince = ctx.now();
            }
        }
        if (!"arrived".equals(outcome.status()) && !"landed".equals(outcome.status())) {
            rejectStand(ctx, segmentEnd, outcome.reason());
        } else {
            unavailableStands.put(segmentStart, ctx.now() + 180);
            if (returnTrail == null && AgentScoutObservation.isUsableStand(ctx.level(), feet)) {
                AgentGoalSavedData.get(ctx.level().getServer()).recordTeamReturnStand(ctx.goal(), feet);
            }
        }
        audit(ctx, "journey_segment", "purpose=" + journeyKind + " target=" + journey.target()
                + " status=" + outcome.status() + " reason=" + outcome.reason()
                + " from=" + segmentStart.toShortString() + " feet=" + feet.toShortString()
                + " segment_advance=" + advance + " start_distance=" + journey.start()
                + " nearest_distance=" + journey.nearest());
    }

    private boolean farm(AgentGoalService.BackgroundContext ctx, String product, int minimum, Set<String> chain) {
        return farm(ctx, product, minimum, chain, true);
    }

    private boolean farm(AgentGoalService.BackgroundContext ctx, String product, int minimum, Set<String> chain,
                         boolean waitForField) {
        String seed = AgentCropAction.seedFor(product);
        if (seed == null) return false;
        var maid = ctx.maid();
        var level = ctx.level();
        farmProduct = product;
        var data = AgentGoalSavedData.get(level.getServer());
        int stock = count(ctx, product);
        boolean fertilizerReady = AgentGoalService.fertilizerReady(level.getServer(), ctx.goal());
        boolean quotaMet = !fertilizerReady && ctx.goal().contract().requirements().getFirst().itemId().equals(product)
                && AgentGoalDelivery.countTeamCargo(maid, product) >= minimum;
        int heldSeeds = count(ctx, seed) + (itemId(maid.getMainHandItem()).equals(seed)
                ? maid.getMainHandItem().getCount() : 0);
        if (heldSeeds > previousSeedStock) lastSearchProgress = ctx.now();
        previousSeedStock = heldSeeds;
        var plot = data.teamField(ctx.goal(), product);
        boolean wheat = "minecraft:wheat".equals(product)
                && ctx.goal().contract().requirements().stream().anyMatch(req -> product.equals(req.itemId()));
        farmPreparation = wheat ? data.farmPreparation(ctx.goal(), product) : null;
        boolean preserveField = false;
        AgentFarmPlot observed = null;
        if (wheat && plot != null) {
            observed = plot.observe(level, product, maid.getUUID());
            var soils = observed.cells();
            preserveField = soils.stream().anyMatch(cell -> !AgentNavigation.isChunkLoaded(level, cell.soil())
                    || cell.sown() && usableWheatCell(ctx, cell, product));
            boolean usable = preserveField || soils.stream().anyMatch(cell -> usableWheatCell(ctx, cell, product));
            if (!usable) {
                audit(ctx, "farm_field_abandoned", "field=" + plot.access().asLong() + " reason=no_usable_soil");
                tried.put(farmFieldRetry(plot.access()), ctx.now() + 800);
                data.removeTeamField(ctx.goal(), product);
                fieldApproachSince = -1;
                plot = null;
            } else if (preserveField && farmPreparation != null) {
                data.putFarmPreparation(ctx.goal(), product, null);
                farmPreparation = null;
                farmWater = null;
                farmWaterSearchSince = -1;
            } else if (!preserveField && (farmPreparation != null
                    || !available(ctx, farmFieldRetry(plot.access())))) {
                plot = null;
            }
        }
        if (plot == null && farmPreparation == null && available(ctx, "farm_site/" + product)) {
            tried.put("farm_site/" + product, ctx.now() + 100);
            observed = null;
            plot = selectPlot(ctx, product);
            if (plot != null) data.putTeamField(ctx.goal(), product, plot, ctx.now());
        }
        if (plot == null) {
            needsBed = true;
            int seedMinimum = quotaMet ? 1 : SEED_BATCH;
            if (wheat && heldSeeds == 0 && requestFarmSupply(ctx, seed, seedMinimum)) return true;
            if (wheat && !waitForField && heldSeeds == 0) return false;
            if (wheat && prepareWheatField(ctx, chain)) return true;
            return !seed.equals(product) && heldSeeds < seedMinimum && acquire(ctx, seed, seedMinimum, chain);
        }
        if (wheat) farmPreparation = null;
        needsBed = false;

        if (observed == null) observed = plot.observe(level, product, maid.getUUID());
        var workable = wheat ? observed.cells().stream().filter(cell -> usableWheatCell(ctx, cell, product)).toList()
                : observed.cells();
        boolean ripe = workable.stream().anyMatch(AgentFarmPlot.Cell::mature);
        boolean atField = wheat
                ? workable.stream().anyMatch(cell -> (!ripe || cell.mature()) && AgentToolUse.hit(level, maid,
                        cell.sown() ? cell.soil().above() : cell.soil(), null) != null)
                : maid.blockPosition().distSqr(plot.access()) <= 36;
        if (atField) {
            boolean advanced = false;
            for (int index = 0; index < plot.cells().size(); index++) {
                if (observed.cells().get(index).age() > plot.cells().get(index).age()) advanced = true;
            }
            data.putTeamField(ctx.goal(), product, observed, ctx.now());
            if (advanced) {
                lastSearchProgress = ctx.now();
            }
            plot = observed;
        }
        int sown = (int) observed.cells().stream().filter(AgentFarmPlot.Cell::sown).count();
        int targetPlants = Math.min(plot.cells().size(), Math.max(SEED_BATCH, minimum - stock + SEED_BATCH));
        int batch = Math.min(SEED_BATCH, Math.max(1, targetPlants - sown));
        long naturallyGrowing = observed.cells().stream().filter(cell -> cell.sown() && !cell.mature()
                && AgentCropAction.hasRandomTicks(level, cell.soil())
                && level.getRawBrightness(cell.soil().above(), 0) >= 9).count();
        boolean growing = naturallyGrowing > 0;

        if (ctx.now() >= nextFarmReport) {
            var sample = new com.google.gson.JsonObject();
            sample.addProperty("product", product);
            sample.addProperty("stock", stock);
            sample.addProperty("net", stock - ctx.goal().baseline().counts().getOrDefault(product, 0));
            sample.addProperty("target", minimum);
            sample.addProperty("seeds", heldSeeds);
            sample.addProperty("at_field", atField);
            sample.addProperty("field", plot.access().asLong());
            sample.addProperty("caretaker", plot.caretaker().toString());
            var cells = new com.google.gson.JsonArray();
            for (var cell : plot.cells()) {
                var row = new com.google.gson.JsonObject();
                row.addProperty("soil", cell.soil().asLong());
                row.addProperty("age", cell.age());
                row.addProperty("mature", cell.mature());
                cells.add(row);
            }
            sample.add("cells", cells);
            audit(ctx, "farm_progress", sample.toString());
            nextFarmReport = ctx.now() + 200;
        }
        boolean mealHeld = !fertilizerReady && AgentGoalService.fertilizerStage(level, ctx.goal()) == AgentHuntDemand.MEAL_CRAFTED
                && (count(ctx, BONE_MEAL) > 0 || BONE_MEAL.equals(itemId(maid.getMainHandItem())));
        if (quotaMet) {
            return farmForRequiredFertilizer(ctx, plot, workable, product, seed, heldSeeds, mealHeld, atField, chain);
        }
        boolean applyHuntedMeal = atField && mealHeld;
        if (!wheat && applyHuntedMeal && fertilize(ctx, observed)) return true;
        if (atField && ripe) {
            for (var cell : workable) {
                var crop = cell.soil().above();
                if (cell.mature() && (!wheat || AgentToolUse.hit(level, maid, crop, null) != null)
                        && interact(ctx, "harvest_crop", crop, null)) return true;
            }
        }
        var plantingSites = heldSeeds > 0 && sown < targetPlants ? workable.stream()
                .filter(cell -> !cell.sown()).map(AgentFarmPlot.Cell::soil)
                .filter(site -> AgentCropAction.fieldSite(level, site, product))
                .sorted(Comparator.<BlockPos>comparingInt(pos -> AgentCropAction.cropCrowding(level, pos.above()))
                        .thenComparingDouble(maid.blockPosition()::distSqr)).toList() : List.<BlockPos>of();
        boolean canPlant = !plantingSites.isEmpty();
        boolean preparingHoe = plot.access().equals(fieldNeedingHoe);
        String hoe = canPlant || preparingHoe ? plantingHoe(maid) : null;
        if (hoe != null || heldSeeds == 0
                || AgentNavigation.isChunkLoaded(level, plot.access()) && !canPlant) preparingHoe = false;
        if (canPlant && hoe == null && plantingSites.stream().noneMatch(site -> level.getBlockState(site).is(Blocks.FARMLAND))) {
            preparingHoe = true;
        }
        fieldNeedingHoe = preparingHoe ? plot.access() : null;
        // Resource travel can span several decisions. Do not send the worker back
        // to the field between segments while the soil still needs a tool.
        if (preparingHoe && (!wheat || !ripe)) {
            fieldApproachSince = -1;
            return requestFarmSupply(ctx, AgentFarmPreparation.WOODEN_HOE, 1)
                    || acquire(ctx, AgentFarmPreparation.WOODEN_HOE, 1, chain)
                    || seekHoeWood(ctx) || ctx.now() - lastSearchProgress < SEARCH_TIMEOUT && scout(ctx);
        }
        if (atField && canPlant) {
            plantingBatch = true;
            if (plantBatch(ctx, plantingSites, seed, hoe)) return true;
        }
        if (wheat && applyHuntedMeal && fertilize(ctx, observed)) return true;
        boolean hunting = cropHuntUntil > ctx.now() && "hunt_for_bone".equals(cropAccelerationChoice);
        boolean returningWithFertilizer = cropHuntUntil >= 0 && (fertilizerHeld(ctx, BONE_MEAL) > 0
                || fertilizerHeld(ctx, BONE) > 0);
        if ((atField || hunting) && fertilizerReady) {
            if (ctx.goal().contract().requirements().stream().anyMatch(req -> product.equals(req.itemId()))) {
                if (!canPlant && accelerateCrop(ctx, observed, minimum - stock, chain, atField)) return true;
            } else if (fertilize(ctx, observed)) return true;
        }
        if (!waitForField && !canPlant && !ripe) return false;
        if (atField && fertilizerReady && !ripe && (!wheat || sown >= targetPlants || heldSeeds == 0)
                && naturallyGrowing >= minimum - stock
                && ctx.now() - lastSearchProgress < GROWTH_STALL_TICKS) {
            recordFarmWait(ctx, observed);
            nextStep = ctx.now() + 80;
            return true;
        }
        if (heldSeeds == 0) plantingBatch = false;
        if (!ripe && sown < targetPlants && !seed.equals(product) && heldSeeds == 0 && !plantingBatch
                && (atField || !returningWithFertilizer) && (!requestedCropBone || sown == 0)
                && (fertilizerReady || sown == 0)) {
            if (seedTripSince < 0) seedTripSince = ctx.now();
            if (ctx.now() - seedTripSince < SEED_TRIP_TICKS && surveyed.size() < MAX_SCOUT_STEPS) {
                return collectSeeds(ctx, product, seed, batch, chain);
            }
            if (heldSeeds == 0 && !growing) return collectSeeds(ctx, product, seed, batch, chain);
        } else {
            seedTripSince = -1;
        }
        if (!atField || !AgentNavigation.isChunkLoaded(level, plot.access())) {
            if (wheat && approachWheatCells(ctx, plot, workable, ripe)) return true;
            if (wheat) {
                if (fieldApproachSince < 0) fieldApproachSince = ctx.now();
                if (ctx.now() - fieldApproachSince >= 400) {
                    if (preserveField) tried.put("farm_return/" + plot.access().asLong(), ctx.now() + 120);
                    else tried.put(farmFieldRetry(plot.access()), ctx.now() + 800);
                    audit(ctx, "farm_field_retry", "approach stalled at " + plot.access().toShortString());
                    fieldApproachSince = -1;
                    if (!preserveField) return true;
                }
            }
            if (approachField(ctx, plot.access())) return true;
            if (ctx.now() - lastSearchProgress < SEARCH_TIMEOUT) {
                nextStep = ctx.now() + 40;
                return true;
            }
            return false;
        }
        fieldApproachSince = -1;
        if (wheat && !preserveField && !growing && ctx.now() - lastSearchProgress >= 600
                && (heldSeeds > 0 || ripe)) {
            tried.put(farmFieldRetry(plot.access()), ctx.now() + 800);
            audit(ctx, "farm_field_retry", "planting stalled at " + plot.access().toShortString());
            return true;
        }
        if (growing && ctx.now() - lastSearchProgress < GROWTH_STALL_TICKS
                || ripe && ctx.now() - lastSearchProgress < SEARCH_TIMEOUT) {
            nextStep = ctx.now() + 80;
            return true;
        }
        return false;
    }

    private boolean farmForRequiredFertilizer(AgentGoalService.BackgroundContext ctx, AgentFarmPlot plot,
                                              List<AgentFarmPlot.Cell> cells, String product, String seed,
                                              int heldSeeds, boolean mealHeld, boolean atField, Set<String> chain) {
        var growing = cells.stream().filter(cell -> cell.sown() && !cell.mature()).toList();
        if (mealHeld && fertilize(ctx, growing, false)) return true;
        // Prepare at most one seedling while waiting. If it matures, leave it intact until the meal arrives.
        if (growing.isEmpty() && (mealHeld || !fertilizerSeedlingPlanted)) {
            var level = ctx.level();
            String hoe = plantingHoe(ctx.maid());
            var emptySoils = cells.stream().filter(cell -> !cell.sown()).map(AgentFarmPlot.Cell::soil)
                    .filter(soil -> fertilizerRefreshCrop == null || fertilizerRefreshCrop.equals(soil.above()))
                    .filter(soil -> hoe != null || level.getBlockState(soil).is(Blocks.FARMLAND))
                    .filter(soil -> AgentCropAction.fieldSite(level, soil, product)
                            || mealHeld && AgentNavigation.isChunkLoaded(level, soil)
                            && level.getBlockState(soil).is(Blocks.FARMLAND) && level.isEmptyBlock(soil.above())).toList();
            if (heldSeeds > 0 && (mealHeld || !seed.equals(product))) {
                for (var soil : emptySoils) {
                    boolean planting = level.getBlockState(soil).is(Blocks.FARMLAND) && level.isEmptyBlock(soil.above())
                            && seed.equals(itemId(ctx.maid().getMainHandItem()));
                    if (plantBatch(ctx, List.of(soil), seed, hoe)) {
                        if (planting) fertilizerSeedlingSoil = soil;
                        return true;
                    }
                }
            }
            if (mealHeld && fertilizerRefreshCrop == null && emptySoils.isEmpty()) {
                for (var cell : cells) {
                    if (cell.mature() && interact(ctx, "harvest_crop", cell.soil().above(), null)) {
                        fertilizerRefreshCrop = cell.soil().above();
                        return true;
                    }
                }
            }
            if (heldSeeds == 0 && !seed.equals(product) && !emptySoils.isEmpty()
                    && (mealHeld || cells.stream().noneMatch(AgentFarmPlot.Cell::sown))
                    && collectSeeds(ctx, product, seed, 1, chain)) return true;
        }
        if (mealHeld && !atField) {
            return approachWheatCells(ctx, plot, cells, false) || approachField(ctx, plot.access());
        }
        return false;
    }

    private boolean harvestReadyWheat(AgentGoalService.BackgroundContext ctx, String product) {
        var data = AgentGoalSavedData.get(ctx.level().getServer());
        var saved = data.teamField(ctx.goal(), product);
        if (saved == null) return false;
        var observed = saved.observe(ctx.level(), product, ctx.maid().getUUID());
        for (var cell : observed.cells()) {
            var crop = cell.soil().above();
            if (!cell.mature() || !available(ctx, "harvest_crop/" + crop.asLong())
                    || !usableWheatCell(ctx, cell, product)
                    || AgentToolUse.hit(ctx.level(), ctx.maid(), crop, null) == null) continue;
            data.putTeamField(ctx.goal(), product, observed, ctx.now());
            if (interact(ctx, "harvest_crop", crop, null)) return true;
        }
        return false;
    }

    private static boolean usableWheatCell(AgentGoalService.BackgroundContext ctx, AgentFarmPlot.Cell cell,
                                           String product) {
        var level = ctx.level();
        var soil = cell.soil();
        var crop = soil.above();
        if (!AgentNavigation.isChunkLoaded(level, soil) || !ctx.owner().mayBuild()
                || !ctx.maid().isWithinRestriction(soil) || !ctx.maid().isWithinRestriction(crop)
                || !level.getWorldBorder().isWithinBounds(soil)
                || !level.mayInteract(ctx.owner(), soil) || !level.mayInteract(ctx.owner(), crop)
                || AgentNavigationRecovery.routeSupportProtected(ctx.goal(), level.dimension(), crop)) return false;
        if (cell.sown()) return AgentCropAction.fieldSite(level, soil, product) && ctx.maid().canDestroyBlock(crop);
        var cover = level.getBlockState(crop);
        return AgentCropAction.cultivable(level.getBlockState(soil)) && (cover.isAir() || cover.is(Blocks.SNOW));
    }

    private boolean approachWheatCells(AgentGoalService.BackgroundContext ctx, AgentFarmPlot plot,
                                       List<AgentFarmPlot.Cell> cells, boolean ripe) {
        var maid = ctx.maid();
        var feet = maid.blockPosition();
        double range = AgentNavigation.MAX_TARGET_DISTANCE;
        double searchRange = range + 2 * AgentReachInteract.STAND_RADIUS;
        if (!available(ctx, "farm_work_stands") || cells.stream().noneMatch(cell ->
                feet.distSqr(cell.soil()) <= searchRange * searchRange)) return false;
        tried.put("farm_work_stands", ctx.now() + 40);
        var stands = new java.util.LinkedHashSet<BlockPos>();
        var soils = plot.cells().stream().map(AgentFarmPlot.Cell::soil).collect(java.util.stream.Collectors.toSet());
        for (var cell : cells) {
            if (ripe && !cell.mature()) continue;
            var target = cell.sown() ? cell.soil().above() : cell.soil();
            stands.addAll(AgentReachInteract.standCandidates(ctx.level(), target, false, maid.getEyeHeight(), maid, null));
        }
        for (var stand : stands.stream().filter(pos -> !pos.equals(feet) && !soils.contains(pos.below()))
                .filter(pos -> feet.distSqr(pos) <= range * range)
                .sorted(Comparator.comparingDouble(feet::distSqr)).toList()) {
            if (!available(ctx, "farm_work_walk/" + stand.asLong())
                    || AgentGroupMining.rendezvousPath(maid, stand) == null) continue;
            if (walkFarmStand(ctx, "farm_work", stand)) {
                audit(ctx, "farm_work_stand", "field=" + plot.access().asLong() + " stand=" + stand.toShortString());
                return true;
            }
        }
        return false;
    }

    private boolean prepareWheatField(AgentGoalService.BackgroundContext ctx, Set<String> chain) {
        var level = ctx.level();
        var data = AgentGoalSavedData.get(level.getServer());
        var reserved = data.reservedFieldSoil(ctx.goal(), ctx.now());
        if (farmPreparation == null) {
            if (!available(ctx, "farm_prepare")) return false;
            tried.put("farm_prepare", ctx.now() + 40);
            java.util.function.Predicate<BlockPos> availableSite =
                    pos -> available(ctx, farmFieldRetry(pos));
            farmPreparation = AgentFarmPreparation.select(ctx, true, reserved, availableSite);
            if (farmPreparation == null) farmPreparation = AgentFarmPreparation.select(ctx, false, reserved, availableSite);
            audit(ctx, "farm_prepare", "feet=" + ctx.maid().blockPosition().toShortString()
                    + " candidate=" + farmPreparation);
            if (farmPreparation == null) return false;
            data.putFarmPreparation(ctx.goal(), farmProduct, farmPreparation);
            lastSearchProgress = ctx.now();
        }
        var site = farmPreparation;
        var well = site.well();
        if (AgentNavigation.isChunkLoaded(level, site.stand())
                && site.soils().stream().allMatch(soil -> AgentNavigation.isChunkLoaded(level, soil))
                && (well == null || AgentNavigation.isChunkLoaded(level, well))
                && !AgentFarmPreparation.valid(ctx, site, reserved)) {
            abandonFarmPreparation(ctx, site);
            return false;
        }
        var hand = ctx.maid().getMainHandItem();
        boolean needsWater = well != null && !AgentFarmPreparation.source(ctx, well)
                && !site.soils().stream().allMatch(soil -> AgentCropAction.hasNearbyWater(level, soil));
        if (needsWater && !hand.is(net.minecraft.world.item.Items.WATER_BUCKET)) {
            if (count(ctx, AgentFarmPreparation.WATER_BUCKET) > 0) return equip(ctx, AgentFarmPreparation.WATER_BUCKET);
            if (!hand.is(net.minecraft.world.item.Items.BUCKET) || hand.getCount() != 1) {
                if (count(ctx, AgentFarmPreparation.BUCKET) > 0) return equip(ctx, AgentFarmPreparation.BUCKET);
                if (requestFarmSupply(ctx, AgentFarmPreparation.WATER_BUCKET, 1)
                        || requestFarmSupply(ctx, AgentFarmPreparation.BUCKET, 1)) return true;
                return acquire(ctx, AgentFarmPreparation.BUCKET, 1, chain);
            }
            return collectFarmWater(ctx, reserved);
        }
        if (!ctx.maid().blockPosition().equals(site.stand())) {
            if (walkFarmStand(ctx, "farm_prepare", site.stand())) return true;
            if (!available(ctx, "journey/farm_prepare/" + site.stand().asLong())) abandonFarmPreparation(ctx, site);
            return false;
        }
        BlockPos clear = site.obstruction(ctx);
        if (clear == null && needsWater && !level.isEmptyBlock(well)) clear = well;
        if (clear != null) {
            var outcome = AgentFarmPreparation.clear(ctx, site, reserved, clear);
            audit(ctx, "farm_clear/" + clear.asLong(), outcome.json());
            if (outcome.ok()) {
                lastSearchProgress = ctx.now();
                return true;
            }
            abandonFarmPreparation(ctx, site);
            return false;
        }
        if (needsWater) {
            var outcome = AgentFarmPreparation.bucket(ctx, well, site, reserved);
            audit(ctx, "farm_irrigate/" + well.asLong(), outcome.json());
            if (outcome.ok()) {
                lastSearchProgress = ctx.now();
                return true;
            }
            abandonFarmPreparation(ctx, site);
            return false;
        }
        if (site.soils().stream().anyMatch(soil -> !AgentCropAction.plantingSite(level, soil))) {
            abandonFarmPreparation(ctx, site);
            return false;
        }
        var cells = site.soils().stream().map(AgentFarmPlot.Cell::empty).toList();
        data.putTeamField(ctx.goal(), farmProduct, new AgentFarmPlot(site.stand(), ctx.maid().getUUID(),
                cells, ctx.goal().createdGameTime()), ctx.now());
        data.putFarmPreparation(ctx.goal(), farmProduct, null);
        farmPreparation = null;
        farmWater = null;
        lastSearchProgress = ctx.now();
        return true;
    }

    private void abandonFarmPreparation(AgentGoalService.BackgroundContext ctx, AgentFarmPreparation.Site site) {
        tried.put(farmFieldRetry(site.stand()), ctx.now() + 400);
        AgentGoalSavedData.get(ctx.level().getServer()).putFarmPreparation(ctx.goal(), farmProduct, null);
        farmPreparation = null;
        farmWater = null;
        farmWaterSearchSince = -1;
    }

    private static String farmFieldRetry(BlockPos stand) {
        return "farm_field_retry/" + stand.asLong();
    }

    private boolean collectFarmWater(AgentGoalService.BackgroundContext ctx, Set<BlockPos> reserved) {
        if (farmWater != null && followFarmWater(ctx, reserved)) return true;
        farmWater = null;
        String search = "farm_water_search";
        if (!available(ctx, search)) return false;
        for (var source : AgentFarmPreparation.sources(ctx, reserved)) {
            farmWater = source;
            if (followFarmWater(ctx, reserved)) {
                farmWaterSearchSince = -1;
                return true;
            }
        }
        farmWater = null;
        if (farmWaterSearchSince < 0) farmWaterSearchSince = ctx.now();
        if (ctx.now() - farmWaterSearchSince < FOOTING_TIMEOUT && scout(ctx)) return true;
        tried.put(search, ctx.now() + 200);
        farmWaterSearchSince = -1;
        return false;
    }

    private boolean followFarmWater(AgentGoalService.BackgroundContext ctx, Set<BlockPos> reserved) {
        var water = farmWater.water();
        var stand = farmWater.stand();
        String key = "farm_water/" + water.asLong() + "/" + stand.asLong();
        if (!available(ctx, key) || !AgentFarmPreparation.collectible(ctx, water, reserved)) return false;
        if (!stand.equals(ctx.maid().blockPosition())) return walkFarmStand(ctx, "farm_water", stand);
        var outcome = AgentFarmPreparation.bucket(ctx, water, null, reserved);
        audit(ctx, key, outcome.json());
        tried.put(key, ctx.now() + 240);
        if (!outcome.ok()) return false;
        farmWater = null;
        lastSearchProgress = ctx.now();
        return true;
    }

    private boolean walkFarmStand(AgentGoalService.BackgroundContext ctx, String purpose, BlockPos stand) {
        String key = purpose + "_walk/" + stand.asLong();
        if (!available(ctx, key)) return false;
        var feet = ctx.maid().blockPosition();
        if (feet.distSqr(stand) <= AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE) {
            var result = navigate(ctx, stand);
            audit(ctx, key, result.ok() ? result.actionId() : result.reason());
            if (result.ok()) {
                farmWalkAction = result.actionId();
                farmWalkKey = key;
                return true;
            }
            tried.put(key, ctx.now() + 160);
        }
        return travel(ctx, purpose, null, stand);
    }

    private boolean equip(AgentGoalService.BackgroundContext ctx, String item) {
        return dispatch(ctx, "equip/" + item, 20, () -> AgentGoalService.equipForGoal(
                ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(), item));
    }

    private boolean accelerateCrop(AgentGoalService.BackgroundContext ctx, AgentFarmPlot plot,
                                    int missing, Set<String> chain, boolean atField) {
        var growing = plot.cells().stream().filter(cell -> cell.sown() && !cell.mature())
                .sorted(Comparator.comparingInt(AgentFarmPlot.Cell::age).reversed()).toList();
        int ripe = (int) plot.cells().stream().filter(AgentFarmPlot.Cell::mature).count();
        if (growing.isEmpty() || missing <= ripe) return false;
        var level = ctx.level();
        var maid = ctx.maid();
        var server = level.getServer();
        String goal = ctx.goal().id();
        UUID worker = maid.getUUID();
        int needed = missing - ripe;
        var teamMaterials = GroupTeamDelegation.requestedMaterials(server, goal, worker);
        boolean keepMeal = teamMaterials.contains(BONE_MEAL);
        boolean keepBone = teamMaterials.contains(BONE);
        long remaining = GroupTeamDelegation.workerTicksRemaining(server, goal, ctx.now());
        long delivery = 200 + Math.round(10 * maid.distanceTo(ctx.owner())) + missing * 40L;
        int speed = level.getGameRules().getInt(net.minecraft.world.level.GameRules.RULE_RANDOMTICKING);
        long growth = growing.stream().filter(cell -> AgentCropAction.hasRandomTicks(level, cell.soil())
                        && (level.getRawBrightness(cell.soil().above(), 0) >= 9 || level.canSeeSky(cell.soil().above())))
                .skip(needed - 1L).findFirst().map(cell -> (AgentCropAction.maxAge(level.getBlockState(cell.soil().above())) - cell.age())
                        * (long) CROP_AGE_TICKS_AT_DEFAULT_SPEED * 3 / Math.max(1, speed)
                        + (level.getRawBrightness(cell.soil().above(), 0) < 9 ? 12000 : 0))
                .orElse(-1L);
        String choice;
        if (growth >= 0 && growth + delivery <= remaining
                && ctx.now() - lastSearchProgress < GROWTH_STALL_TICKS) {
            choice = "wait_natural_growth";
        } else if (remaining <= delivery) {
            choice = "delivery_window_too_short";
        } else if (!keepMeal && fertilizerHeld(ctx, BONE_MEAL) > 0) {
            choice = "use_bone_meal";
        } else if (!keepMeal && !keepBone && fertilizerHeld(ctx, BONE) > 0) {
            requestedCropBone = false;
            choice = "craft_bone_meal";
        } else if (!keepMeal && (GroupTeamDelegation.awaitingMaterial(server, goal, worker, BONE_MEAL)
                || atField && checkFertilizerStock(ctx, BONE_MEAL))
                || !keepMeal && !keepBone && (GroupTeamDelegation.awaitingMaterial(server, goal, worker, BONE)
                || atField && checkFertilizerStock(ctx, BONE))) {
            choice = "wait_team_stock";
        } else if (keepMeal || keepBone) {
            choice = "protect_team_stock";
        } else if (remaining <= delivery + 200 || !level.isNight()
                || level.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL) {
            choice = "hunt_window_unavailable";
        } else if (cropHuntUntil >= 0 && ctx.now() >= cropHuntUntil) {
            choice = "hunt_budget_exhausted";
        } else if (atField && !requestedCropBone
                && GroupTeamDelegation.reserveMaterial(server, goal, worker, BONE, 1)) {
            if (cropHuntUntil < 0) cropHuntUntil = ctx.now() + FERTILIZER_HUNT_TICKS;
            requestedCropBone = true;
            choice = "request_team_hunt";
        } else {
            choice = "hunt_for_bone";
        }
        if (!choice.equals(cropAccelerationChoice)) {
            cropAccelerationChoice = choice;
            audit(ctx, "farm_acceleration", "choice=" + choice + " missing=" + missing + " ripe=" + ripe
                    + " growing=" + growing.size() + " natural_ticks=" + growth + " delivery_ticks=" + delivery
                    + " remaining_ticks=" + remaining);
        }
        return switch (choice) {
            case "use_bone_meal" ->
                    atField && fertilize(ctx, growing.subList(0, Math.min(needed, growing.size())), true);
            case "craft_bone_meal" -> fertilize(ctx, growing.subList(0, Math.min(needed, growing.size())), true);
            case "hunt_for_bone" -> huntCropBone(ctx, chain);
            case "request_team_hunt", "wait_team_stock" -> {
                if (atField && !maid.blockPosition().equals(plot.access())
                        && maid.blockPosition().distSqr(plot.access()) > 1 && navigate(ctx, plot.access()).ok()) yield true;
                nextStep = ctx.now() + 20;
                yield true;
            }
            case "wait_natural_growth" -> {
                if (!atField) yield false;
                recordFarmWait(ctx, plot);
                nextStep = ctx.now() + 80;
                yield true;
            }
            default -> false;
        };
    }

    private void recordFarmWait(AgentGoalService.BackgroundContext ctx, AgentFarmPlot plot) {
        String wait = "farm_wait/" + farmProduct;
        if (!available(ctx, wait)) return;
        tried.put(wait, ctx.now() + 200);
        long sown = plot.cells().stream().filter(AgentFarmPlot.Cell::sown).count();
        audit(ctx, wait, "natural_growth field=" + plot.access().toShortString() + " sown=" + sown);
    }

    private boolean requestFarmSupply(AgentGoalService.BackgroundContext ctx, String item, int minimum) {
        var server = ctx.level().getServer();
        var worker = ctx.maid().getUUID();
        var goal = ctx.goal().id();
        return GroupTeamDelegation.awaitingMaterial(server, goal, worker, item)
                || GroupTeamDelegation.reserveStockedMaterial(server, goal, worker, item, minimum);
    }

    private boolean checkFertilizerStock(AgentGoalService.BackgroundContext ctx, String item) {
        String key = "fertilizer_stock/" + item;
        if (!available(ctx, key)) return false;
        tried.put(key, ctx.now() + 100);
        return GroupTeamDelegation.reserveStockedMaterial(ctx.level().getServer(), ctx.goal().id(),
                ctx.maid().getUUID(), item, count(ctx, item) + 1);
    }

    private int fertilizerHeld(AgentGoalService.BackgroundContext ctx, String item) {
        var hand = ctx.maid().getMainHandItem();
        int held = count(ctx, item) + (BONE_MEAL.equals(item) && item.equals(itemId(hand)) ? hand.getCount() : 0);
        return Math.max(0, held - protectedStock.getOrDefault(item, 0));
    }

    private boolean huntCropBone(AgentGoalService.BackgroundContext ctx, Set<String> chain) {
        if (cropHuntUntil < 0) cropHuntUntil = ctx.now() + FERTILIZER_HUNT_TICKS;
        if (!ctx.maid().getMainHandItem().is(ItemTags.AXES) && prepareAxe(ctx, chain)) return true;
        if (sourceFertilizerBone(ctx)) return true;
        if (!scoutHunt.isEmpty() && (assistEncounter(ctx) || confirmedResourceTravel(ctx) || scout(ctx))) return true;
        nextStep = ctx.now() + 40;
        searchIdle(ctx);
        return true;
    }

    private boolean sourceFertilizerBone(AgentGoalService.BackgroundContext ctx) {
        var holder = ctx.level().getRecipeManager().byKey(ResourceLocation.parse(BONE_MEAL)).orElse(null);
        if (holder == null || !AgentCraftAction.acceptsHuntIngredient(ctx.level(), holder, BONE_MEAL, BONE)) return false;
        recipePath.add(new AgentHuntDemand.Step(holder.id(), BONE_MEAL, count(ctx, BONE_MEAL) + 1,
                BONE, count(ctx, BONE) + 1));
        try {
            return source(ctx, BONE, count(ctx, BONE) + 1, new HashSet<>(Set.of(BONE_MEAL, BONE)));
        } finally {
            recipePath.removeLast();
        }
    }

    private boolean fertilize(AgentGoalService.BackgroundContext ctx, AgentFarmPlot plot) {
        return fertilize(ctx, plot.cells().stream().filter(cell -> cell.sown() && !cell.mature()).toList(), false);
    }

    private boolean fertilize(AgentGoalService.BackgroundContext ctx, List<AgentFarmPlot.Cell> growing,
                              boolean respectTeamStock) {
        if (growing.isEmpty()) return false;
        if (respectTeamStock ? fertilizerHeld(ctx, BONE_MEAL) > 0
                : count(ctx, BONE_MEAL) > 0 || BONE_MEAL.equals(itemId(ctx.maid().getMainHandItem()))) {
            for (var cell : growing) {
                if (use(ctx, cell.soil().above(), BONE_MEAL, null)) return true;
            }
        } else if (respectTeamStock ? fertilizerHeld(ctx, BONE) > 0
                : count(ctx, BONE) > protectedStock.getOrDefault(BONE, 0)) {
            for (var recipe : recipes.getOrDefault(BONE_MEAL, List.of())) {
                if (recipe.value() instanceof CraftingRecipe craft && !AgentCraftAction.needsTable(craft)
                        && AgentCraftAction.acceptsHuntIngredient(ctx.level(), recipe, BONE_MEAL, BONE)
                        && craftReady(ctx, recipe, craft, Set.of())) return true;
            }
        }
        return false;
    }

    private boolean collectSeeds(AgentGoalService.BackgroundContext ctx, String product, String seed,
                                 int batch, Set<String> chain) {
        if (GroupTeamDelegation.awaitingMaterial(ctx.level().getServer(), ctx.goal().id(),
                ctx.maid().getUUID(), seed)) return true;
        String supply = "supply/" + seed;
        if (available(ctx, supply)) {
            tried.put(supply, ctx.now() + SEED_TRIP_TICKS);
            if (GroupTeamDelegation.reserveStockedMaterial(ctx.level().getServer(), ctx.goal().id(),
                    ctx.maid().getUUID(), seed, batch)) return true;
        }
        if ("minecraft:wheat_seeds".equals(seed)) {
            wantedSources.remove(product);
            return acquire(ctx, seed, batch, chain);
        }
        // Mature village crops provide their native replanting drops.
        return source(ctx, product, batch, chain);
    }

    private AgentFarmPlot selectPlot(AgentGoalService.BackgroundContext ctx, String product) {
        var level = ctx.level();
        var maid = ctx.maid();
        if (!ctx.owner().mayBuild()) return null;
        var feet = maid.blockPosition();
        var candidates = AgentCropAction.nearby(level, maid, (pos, state) ->
                product.equals(AgentCropAction.product(state)) ? AgentCropAction.fieldSite(level, pos.below(), product)
                        : AgentCropAction.plantingSite(level, pos))
                .stream().map(pos -> product.equals(AgentCropAction.product(level.getBlockState(pos)))
                        ? pos.below() : pos).distinct().toList();
        var reserved = AgentGoalSavedData.get(level.getServer()).reservedFieldSoil(ctx.goal(), ctx.now());
        var origin = ctx.goal().origin().position();
        AgentFarmPlot best = null;
        long bestSown = 0;
        for (var first : candidates.stream().sorted(Comparator.<BlockPos, Boolean>comparing(
                        soil -> !product.equals(AgentCropAction.product(level.getBlockState(soil.above()))))
                .thenComparingDouble(origin::distSqr)).limit(24).toList()) {
            for (var side : Direction.Plane.HORIZONTAL) {
                var access = first.relative(side).above();
                if (!available(ctx, farmFieldRetry(access)) || reserved.contains(access.below())
                        || !AgentGroupMining.rendezvousStand(maid, access)) continue;
                var cells = AgentFarmPlot.connected(first, access, soil ->
                        !reserved.contains(soil) && maid.isWithinRestriction(soil) && level.getWorldBorder().isWithinBounds(soil)
                                && level.mayInteract(ctx.owner(), soil) && level.mayInteract(ctx.owner(), soil.above())
                                && AgentCropAction.fieldSite(level, soil, product));
                var observed = cells.stream().map(cell -> cell.observe(level, product)).toList();
                long sown = observed.stream().filter(AgentFarmPlot.Cell::sown).count();
                boolean establishedWheat = "minecraft:wheat".equals(product)
                        && observed.stream().anyMatch(cell -> level.getBlockState(cell.soil()).is(Blocks.FARMLAND));
                if ((sown == 0 && !establishedWheat && cells.size() < SEED_BATCH) || sown < bestSown
                        || best != null && sown == bestSown && cells.size() <= best.cells().size()) continue;
                if (!feet.equals(access) && AgentGroupMining.rendezvousPath(maid, access) == null) continue;
                best = new AgentFarmPlot(access, maid.getUUID(), observed, ctx.goal().createdGameTime());
                bestSown = sown;
                if (sown == AgentFarmPlot.CAPACITY) return best;
            }
        }
        return best;
    }

    private boolean approachField(AgentGoalService.BackgroundContext ctx, BlockPos access) {
        if (ctx.maid().blockPosition().distSqr(access) > 144) return travel(ctx, "field", null, access);
        var feet = ctx.maid().blockPosition();
        var stands = new java.util.LinkedHashSet<BlockPos>();
        stands.add(access);
        stands.addAll(surveyed.reversed());
        var scan = AgentScoutObservation.scan(ctx.level(), feet, ctx.maid().getEyePosition(), List.of(),
                List.of(), AgentScoutObservation.ResourceTarget.NONE);
        stands.addAll(AgentScoutObservation.explorationStands(scan));
        double range = AgentNavigation.MAX_TARGET_DISTANCE;
        for (var stand : stands.stream().filter(pos -> feet.distSqr(pos) <= range * range
                        && pos.distSqr(access) + 4 < feet.distSqr(access))
                .sorted(Comparator.comparingDouble(access::distSqr)).limit(12).toList()) {
            String key = "farm_return/" + stand.asLong();
            if (!available(ctx, key)) continue;
            tried.put(key, ctx.now() + 120);
            var result = navigate(ctx, stand);
            if (result.ok()) {
                farmWalkAction = result.actionId();
                farmWalkKey = key;
                return true;
            }
        }
        return false;
    }

    private boolean plantBatch(AgentGoalService.BackgroundContext ctx, List<BlockPos> sites, String seed, String hoe) {
        var level = ctx.level();
        for (var site : sites) {
            if (level.getBlockState(site).is(Blocks.FARMLAND) && level.isEmptyBlock(site.above())
                    && use(ctx, site, seed, null)) return true;
        }
        for (var site : sites) {
            if (!level.isEmptyBlock(site.above()) && interact(ctx, "harvest_crop", site.above(), null)) return true;
        }
        if (hoe == null) return false;
        for (var site : sites) {
            if (level.getBlockState(site.above()).isAir()
                    && !level.getBlockState(site).is(Blocks.FARMLAND) && use(ctx, site, hoe, "minecraft:farmland")) return true;
        }
        return false;
    }

    private static String plantingHoe(EntityMaid maid) {
        if (maid.getMainHandItem().getItem() instanceof HoeItem) return itemId(maid.getMainHandItem());
        var inventory = AgentCraftAction.backpack(maid);
        for (int slot = 0; inventory != null && slot < inventory.getSlots(); slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (stack.getItem() instanceof HoeItem) return itemId(stack);
        }
        return null;
    }

    private boolean use(AgentGoalService.BackgroundContext ctx, BlockPos pos, String item, String block) {
        var worker = ctx.maid().getUUID();
        var server = ctx.level().getServer();
        String goal = ctx.goal().id();
        String key = "use/" + item + "/" + pos.asLong();
        if (!available(ctx, key)) return false;
        if (!item.equals(itemId(ctx.maid().getMainHandItem()))) {
            return dispatch(ctx, "equip/" + item, 20, () -> AgentGoalService.equipForGoal(server, worker, goal, item));
        }
        var request = new AgentReachInteract.ToolRequest(InteractionHand.MAIN_HAND, Direction.UP, item, block);
        if (BONE_MEAL.equals(item) && AgentNavigation.isChunkLoaded(ctx.level(), pos)) {
            var state = ctx.level().getBlockState(pos);
            audit(ctx, "fertilizer_geometry", "target=" + pos.toShortString() + " face=" + request.face()
                    + " age=" + AgentCropAction.age(state) + " eye=" + ctx.maid().getEyePosition()
                    + " outline=" + state.getShape(ctx.level(), pos,
                            net.minecraft.world.phys.shapes.CollisionContext.of(ctx.maid())).toAabbs());
        }
        return dispatch(ctx, key, 200, () -> AgentGoalService.reachToolForGoal(server, worker, goal,
                pos.getX(), pos.getY(), pos.getZ(), request));
    }

    private void loadSurvey(AgentGoalService.BackgroundContext ctx) {
        if (!surveyed.isEmpty()) return;
        surveyed.addAll(AgentGoalSavedData.get(ctx.level().getServer()).teamSurvey(ctx.goal()));
        if (surveyed.isEmpty() && AgentScoutObservation.isUsableStand(ctx.level(), ctx.maid().blockPosition())) {
            surveyed.add(ctx.maid().blockPosition().immutable());
        }
        var field = AgentSurfaceObservation.forTeam(ctx);
        surveyed.forEach(field::rememberVisit);
    }

    boolean recoverFooting(AgentGoalService.BackgroundContext ctx) {
        var maid = ctx.maid();
        if (AgentScoutObservation.MaidFooting.isGroundedStand(ctx.level(), maid)) {
            footingSince = -1;
            return false;
        }
        if (footingSince < 0) footingSince = ctx.now();
        int timeout = journey == null ? FOOTING_TIMEOUT : AgentSurfaceJourney.STALL_TICKS;
        if (ctx.now() - footingSince >= timeout) {
            String reason = maid.isInLiquid() ? "team_no_safe_shore" : "team_no_stable_footing";
            audit(ctx, "footing_blocked", reason + " feet=" + maid.blockPosition().toShortString());
            AgentGoalService.stopTeamWorker(ctx.level().getServer(), maid.getUUID(), ctx.goal().id(), reason);
            return true;
        }
        if (!maid.onGround() && !maid.isInLiquid() || ctx.now() < nextRecovery
                || maid.isInLiquid() && maid.getAirSupply() <= 100 || maid.hurtTime > 0
                || !AgentWorkWalk.highPriorityAllowsYield(maid)
                || AgentGoalService.externalNavigationBusy(ctx.level().getServer(), maid.getUUID(), ctx.goal().id())) {
            return true;
        }

        var level = ctx.level();
        var feet = maid.blockPosition();
        loadSurvey(ctx);
        updateSurveyChunk(ctx);
        nextRecovery = ctx.now() + 20;
        var stands = new java.util.LinkedHashSet<BlockPos>();
        var field = AgentSurfaceObservation.forTeam(ctx);
        stands.addAll(field.nearbyStands(level, feet));
        for (var pos : BlockPos.betweenClosed(feet.offset(-8, -1, -8), feet.offset(8, 3, 8))) {
            if (!pos.equals(feet) && AgentScoutObservation.isUsableStand(level, pos)) stands.add(pos.immutable());
        }
        for (var previous : surveyed.reversed()) {
            if (feet.distSqr(previous) <= 144 && AgentScoutObservation.isUsableStand(level, previous)) stands.add(previous);
        }
        for (var previous : AgentGoalSavedData.get(level.getServer()).teamReturnTrail(ctx.goal()).reversed()) {
            if (feet.distSqr(previous) <= 144 && AgentScoutObservation.isUsableStand(level, previous)) stands.add(previous);
        }
        for (var shore : stands.stream().filter(pos -> !pos.equals(feet) && maid.isWithinRestriction(pos))
                .filter(pos -> available(ctx, "shore/" + pos.asLong()))
                .sorted(Comparator.comparingDouble(pos -> feet.distSqr(pos)
                        + (journey == null ? 0 : 0.15 * pos.distSqr(journey.destination())))).limit(6).toList()) {
            var result = AgentGoalService.navigateTeamSurfaceSegment(ctx, shore, false);
            if ("external_navigation".equals(result.reason())) break;
            tried.put("shore/" + shore.asLong(), ctx.now() + 100);
            audit(ctx, "shore/" + shore.asLong(), result.ok() ? result.actionId() : result.reason());
            if (result.ok()) {
                recoveryAction = result.actionId();
                break;
            }
        }
        return true;
    }

    private boolean scout(AgentGoalService.BackgroundContext ctx) {
        rejectedLeads.values().removeIf(until -> until <= ctx.now());
        boolean extended = !searchingSpecies.isEmpty() && encounterScoutSteps < MAX_ENCOUNTER_SCOUT_STEPS
                && AgentFriendlyEncounter.enabled(ctx.level());
        if (surveyed.size() >= MAX_SCOUT_STEPS && !extended || !ctx.owner().mayBuild()) return false;
        var maid = ctx.maid();
        var level = ctx.level();
        var feet = maid.blockPosition();
        updateSurveyChunk(ctx);
        var field = AgentSurfaceObservation.forTeam(ctx);
        field.refresh(ctx);
        var scan = AgentScoutObservation.scan(level, feet, maid.getEyePosition(), surveyed,
                List.of(), AgentScoutObservation.ResourceTarget.NONE);
        var stands = new java.util.LinkedHashSet<>(AgentScoutObservation.explorationStands(scan));
        stands.addAll(field.nearbyStands(level, feet));
        for (BlockPos column : AgentSearchObservation.sampleColumns(feet, 6, 9, 11)) {
            var chunk = level.getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4);
            if (chunk == null) continue;
            var stand = column.atY(chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    column.getX() & 15, column.getZ() & 15) + 1);
            if (AgentScoutObservation.isUsableStand(level, stand)) stands.add(stand);
        }
        boolean preparingWheat = needsBed && "minecraft:wheat".equals(farmProduct);
        var leads = fieldNeedingHoe != null ? new ArrayList<AgentSurfaceObservation.Lead>()
                : new ArrayList<>(field.leads(ctx, wantedSources, farmProduct, needsBed && !preparingWheat));
        leads.removeIf(lead -> lead.entity() != null || lead.rank() <= 1);
        if (needsBed && !preparingWheat && leads.stream().noneMatch(lead -> lead.rank() == 0)) {
            leads.add(new AgentSurfaceObservation.Lead(ctx.owner().blockPosition(), 2));
        }
        var relevant = leads.stream().filter(lead -> lead.pos().distSqr(feet) > 25
                        && rejectedLeads.getOrDefault(lead.pos(), 0L) <= ctx.now()).toList();
        var preferred = relevant.isEmpty() ? null : relevant.getFirst();
        if (destination != null && destination.entity() != null) {
            var tracked = destination;
            destination = relevant.stream().filter(tracked::sameTarget).findFirst().orElse(null);
        }
        if (preferred != null && (destination == null || preferred.rank() < destination.rank()
                || !field.available(ctx, destination.pos())
                || AgentScoutObservation.horizontalDistanceSquared(destination.pos(), preferred.pos()) > 9
                        && relevant.stream().noneMatch(lead -> lead.pos().equals(destination.pos())))) {
            destination = preferred;
            audit(ctx, "locate", "position=" + preferred.pos().toShortString() + " confidence=" + switch (preferred.rank()) {
                case 2 -> "structure_or_camp";
                default -> "habitat_or_chance";
            } + " items=" + wantedSources + (preferred.entity() == null ? "" : " uuid=" + preferred.entity()));
        } else if (relevant.isEmpty()) {
            destination = null;
        }
        if (destination != null) {
            field.reserve(ctx, destination.pos());
            var target = destination.pos();
            for (var column : BlockPos.betweenClosed(feet.offset(-11, 0, -11), feet.offset(11, 0, 11))) {
                if ((column.getX() & 1) != 0 || (column.getZ() & 1) != 0
                        || AgentScoutObservation.horizontalDistanceSquared(feet, column) > 121) continue;
                var chunk = level.getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4);
                if (chunk == null) continue;
                var stand = column.atY(chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        column.getX() & 15, column.getZ() & 15) + 1);
                if (stand.distSqr(target) < feet.distSqr(target) + 64
                        && AgentScoutObservation.isUsableStand(level, stand)) stands.add(stand);
            }
        }
        if ((destination == null || destination.rank() >= 2)
                && wantedSources.stream().anyMatch(item -> !AgentAnimalAction.isAnimalProduct(level, item))) {
            field.requestProbe(ctx.now());
        }
        var memory = AgentGoalService.resourceMemoryFor(maid, ctx.goal());
        record Choice(BlockPos stand, double leadCost, double unvisitedDistance) {}
        var candidates = stands.stream()
                .filter(pos -> maid.isWithinRestriction(pos) && available(ctx, "scout/" + pos.asLong())
                        && !memory.isFailed(pos, feet) && feet.distSqr(pos) >= 16
                        && feet.distSqr(pos) <= AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE
                        && surveyed.stream().noneMatch(visited -> AgentScoutObservation.horizontalDistanceSquared(visited, pos) < 16))
                .map(pos -> new Choice(pos, destination == null ? 0
                        : pos.distSqr(destination.pos()) + 0.2 * pos.distSqr(feet), Math.min(1024, field.distanceFromVisits(pos))))
                .sorted(Comparator.comparingDouble(Choice::leadCost)
                        .thenComparing(Comparator.comparingDouble(Choice::unvisitedDistance).reversed())
                        .thenComparingDouble(choice -> feet.distSqr(choice.stand())))
                .limit(6).map(Choice::stand).toList();
        for (BlockPos pos : candidates) {
            tried.put("scout/" + pos.asLong(), ctx.now() + 300);
            var result = navigate(ctx, pos);
            audit(ctx, "scout/" + pos.asLong(), result.ok() ? result.actionId() : result.reason());
            if (result.ok()) {
                scoutAction = result.actionId();
                scoutStart = feet.immutable();
                speciesSearch.begin(ctx, searchingSpecies, nextStep, scoutAction, null);
                encounterScout = extended;
                if (extended) encounterScoutSteps++;
                return true;
            }
        }
        if (destination != null && candidates.size() < 6) {
            rejectedLeads.put(destination.pos(), ctx.now() + 300);
            destination = null;
        }
        if (candidates.size() != 6) return false;
        searchIdle(ctx);
        return true;
    }

    boolean returnAlongSurvey(AgentGoalService.BackgroundContext ctx) {
        var maid = ctx.maid();
        if (AgentGoalService.hasRunningNavigation(ctx.level().getServer(), maid.getUUID(), ctx.goal().id())) return true;
        if (recoverFooting(ctx)) return true;
        if (!AgentGoalService.externalNavigationBusy(ctx.level().getServer(), maid.getUUID(), ctx.goal().id())
                && AgentLocationSearch.returnToDeparture(ctx, AgentLocationSearch.TripAccess.team(ctx))) return true;
        var ownerFeet = ctx.owner().blockPosition().immutable();
        if (handoffOwner == null || handoffOwner.distSqr(ownerFeet) > 16) {
            handoffOwner = ownerFeet;
            handoffSince = ctx.now();
            handoffBest = maid.blockPosition().distSqr(ownerFeet);
            returnIndex = -1;
            tried.keySet().removeIf(key -> key.startsWith("handoff/"));
        }
        if (ctx.now() - handoffSince >= AgentSurfaceJourney.STALL_TICKS) {
            audit(ctx, "handoff_blocked", "feet=" + maid.blockPosition().toShortString()
                    + " owner=" + ctx.owner().blockPosition().toShortString());
            AgentGoalService.stopTeamWorker(ctx.level().getServer(), maid.getUUID(), ctx.goal().id(),
                    "team_handoff_unreachable");
            return true;
        }
        if (ctx.now() < nextStep) return true;
        nextStep = ctx.now() + 40;
        if (returnTrail == null) {
            var data = AgentGoalSavedData.get(ctx.level().getServer());
            returnTrail = data.teamReturnTrail(ctx.goal());
            if (returnTrail.isEmpty()) returnTrail = data.teamSurvey(ctx.goal());
        }
        updateSurveyChunk(ctx);
        var level = ctx.level();
        var feet = maid.blockPosition();
        double range = AgentNavigation.MAX_TARGET_DISTANCE;
        double returnDistance = feet.distSqr(ownerFeet);
        String purpose = "owner/" + maid.getUUID();
        updateJourney(ctx, purpose, ctx.owner().getUUID(), ownerFeet);
        if (segmentAction != null || handoffAction != null) return true;
        if (returnDistance <= (range - 2) * (range - 2)) {
            var result = AgentGoalService.navigateTeamHandoff(ctx,
                    stand -> available(ctx, "handoff/" + stand.asLong()));
            audit(ctx, "handoff_path", result.ok() ? result.actionId() : result.reason());
            if (result.ok()) {
                handoffAction = result.actionId();
                return true;
            }
            if ("external_navigation".equals(result.reason())) return true;
        }

        if (returnIndex < 0) returnIndex = returnTrail.size();
        var relay = new java.util.LinkedHashSet<BlockPos>();
        for (int index = returnIndex - 1; index >= 0; index--) relay.add(returnTrail.get(index));
        var scan = AgentScoutObservation.scan(level, feet, maid.getEyePosition(), List.of(),
                AgentScoutObservation.ResourceTarget.NONE);
        var local = new java.util.LinkedHashSet<>(AgentScoutObservation.explorationStands(scan));
        local.addAll(AgentSurfaceObservation.forTeam(ctx).nearbyStands(level, feet));
        for (var column : AgentSearchObservation.sampleColumns(feet, 4, 7, 10)) {
            var chunk = level.getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4);
            if (chunk == null) continue;
            var stand = column.atY(chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    column.getX() & 15, column.getZ() & 15) + 1);
            if (AgentScoutObservation.isUsableStand(level, stand)) local.add(stand);
        }
        local.stream()
                .filter(pos -> pos.distSqr(ownerFeet) + 4 < returnDistance)
                .sorted(Comparator.comparingDouble(ownerFeet::distSqr)).forEach(relay::add);
        for (var pos : relay.stream().filter(pos -> feet.distSqr(pos) >= 4 && feet.distSqr(pos) <= range * range)
                .filter(pos -> !pos.equals(ownerFeet) && AgentScoutObservation.isUsableStand(level, pos))
                .filter(pos -> available(ctx, "return/" + feet.asLong() + "/" + pos.asLong())).limit(8).toList()) {
            String key = "return/" + feet.asLong() + "/" + pos.asLong();
            var result = AgentGoalService.navigateTeamReturnSegment(ctx, pos);
            if ("external_navigation".equals(result.reason())) return true;
            tried.put(key, ctx.now() + 400);
            audit(ctx, key, result.ok() ? result.actionId() : result.reason());
            if (result.ok()) {
                handoffAction = result.actionId();
                var reached = new BlockPos(result.x(), result.y(), result.z());
                handoffTargetIndex = returnTrail.subList(0, returnIndex).lastIndexOf(reached);
                return true;
            }
        }
        if (travel(ctx, purpose, ctx.owner().getUUID(), ownerFeet)) return true;
        var trip = AgentGoalSavedData.get(ctx.level().getServer()).locationTrip(ctx.goal());
        if (trip != null && trip.walkingBack() || !tryPassageSupport(ctx, feet, ownerFeet)) {
            nextStep = ctx.now() + 200;
            audit(ctx, "handoff_retry_wait", "feet=" + feet.toShortString() + " owner=" + ownerFeet.toShortString());
        }
        return true;
    }

    private AgentGoalService.NavigationAttempt navigate(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        return AgentGoalService.navigateForGoal(ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(),
                pos.getX(), pos.getY(), pos.getZ(), true);
    }

    private boolean interact(AgentGoalService.BackgroundContext ctx, String kind, BlockPos pos, java.util.UUID entity) {
        return interact(ctx, kind, pos, entity, null);
    }

    private boolean interact(AgentGoalService.BackgroundContext ctx, String kind, BlockPos pos, java.util.UUID entity,
                             String item) {
        if (("hunt".equals(kind) || "milk".equals(kind)) && entity != null
                && ctx.level().getEntity(entity) instanceof net.minecraft.world.entity.Mob animal
                && routeBlocked(ctx, entity, pos, ctx.maid().hasLineOfSight(animal)
                        && (AgentAnimalAction.inReach(ctx.maid(), animal)
                            || "hunt".equals(kind) && AgentNativeHunt.withinRange(ctx.maid(), ctx.goal(), animal, item)))) {
            return false;
        }
        String key = kind + "/" + (entity == null ? pos.asLong() : entity);
        return dispatch(ctx, key, "hunt".equals(kind) ? 20 : 300, () -> {
            var result = AgentGoalService.reachInteractForGoal(ctx.level().getServer(), ctx.maid().getUUID(),
                    ctx.goal().id(), kind, pos.getX(), pos.getY(), pos.getZ(), null, item, null, entity);
            if (result.ok() && entity != null && ("hunt".equals(kind) || "milk".equals(kind))
                    && ctx.level().getEntity(entity) instanceof net.minecraft.world.entity.LivingEntity target) {
                var accepted = JsonParser.parseString(result.json()).getAsJsonObject();
                speciesSearch.begin(ctx, Set.of(target.getType()), nextStep, null, accepted.get("action_id").getAsString());
            }
            return result;
        });
    }

    private boolean routeBlocked(AgentGoalService.BackgroundContext ctx, UUID animal, BlockPos target, boolean inReach) {
        var data = AgentGoalSavedData.get(ctx.level().getServer());
        var failure = data.failedOrderRoute(ctx.level(), ctx.goal(), animal, target, ctx.maid().blockPosition(), null, ctx.now());
        if (failure == null || inReach) return false;
        String key = "route_switch/" + animal + "/" + target.asLong();
        if (available(ctx, key)) {
            tried.put(key, failure.expires());
            audit(ctx, "route_switch", failure.detail() + " reason=order_approach_exhausted");
            if (!failure.worker().equals(ctx.maid().getUUID())) {
                audit(ctx, "route_handoff", failure.detail());
            }
        }
        return true;
    }

    private boolean available(AgentGoalService.BackgroundContext ctx, String key) {
        return tried.getOrDefault(key, 0L) <= ctx.now();
    }

    private boolean dispatch(AgentGoalService.BackgroundContext ctx, String key, long cooldown,
                             Supplier<AgentGoalService.ResourceAttempt> action) {
        if (!available(ctx, key)) return false;
        var result = action.get();
        if (result.ok() && key.startsWith("recipe/")) lastSearchProgress = ctx.now();
        tried.put(key, ctx.now() + (result.ok() ? cooldown : Math.max(cooldown, 100)));
        audit(ctx, key, result.json().isEmpty() ? result.reason() : result.json());
        return result.ok();
    }

    private static void audit(AgentGoalService.BackgroundContext ctx, String key, String detail) {
        GroupTeamDelegation.recordReceipt(ctx.level().getServer(), ctx.goal().id(), ctx.maid().getUUID(),
                "intent/" + key, detail);
    }

    private static int count(AgentGoalService.BackgroundContext ctx, String item) {
        return AgentGoalDelivery.count(ctx.maid(), item);
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }
}
