package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Owns one material trip and its moving chunk lease. All methods run on the server thread. */
final class AgentMaterialRun {
    private static final int MAX_COUNT = 64;
    private static final int WALK_TICKET_RADIUS = 3;
    private static final int HOP_DISTANCE = 12;
    private static final int HOP_TIMEOUT = 160;
    private static final int MAX_APPROACH_RETRIES = 4;
    private static final int LOCAL_QUERY_RADIUS = 4;
    private static final int LOCAL_DISTANCE = 56;
    private static final int LOCAL_RECENTER_DISTANCE = 8;
    private static final int LOCAL_RESCAN_TICKS = 200;
    private static final double MAX_HANDOFF_DISTANCE_SQ = 9.0;
    private static final TicketType<String> WALK_TICKET = TicketType.create("huhutalk_material_walk", String::compareTo);

    record Order(String item, int count, Block block) {
        static Order resolve(String item, int count) {
            if (item == null || item.length() > 128 || count < 1 || count > MAX_COUNT) return null;
            var id = ResourceLocation.tryParse(item);
            if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) return null;
            var registered = BuiltInRegistries.ITEM.get(id);
            if (registered == Items.IRON_INGOT && count == 1) return new Order(id.toString(), count, null);
            var source = AgentLocationSource.forItem(id.toString());
            if (source != null || AgentLocationSource.vanillaCraftInput(id.toString()) != null) {
                return new Order(id.toString(), count, source == null ? null : source.block());
            }
            return null;
        }

        boolean usesProduction() {
            return block == null && AgentLocationSource.forItem(item) == null
                    && AgentLocationSource.vanillaCraftInput(item) == null;
        }

        AgentGoalProgress.Contract contract() {
            return AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement(item, count)));
        }
    }

    private final String goalId;
    private final Order order;
    private final ServerLevel level;
    private AgentMaterialQuery query;
    private final AgentIronProduction production;
    private final boolean groupOre;
    private final AgentLocationSearch locations;
    private final JsonObject locationEvidence = new JsonObject();
    private JsonObject lastCraft;
    private int locationStock;
    private BlockPos localCenter;
    private long nextLocalScan;
    private boolean localRescan;
    private final Set<BlockPos> examinedLocalTargets = new HashSet<>();
    private double closestToTarget;
    private final int startInventory;
    private final List<BlockPos> productionTrail = new ArrayList<>();
    private final java.util.Set<BlockPos> passageSupports = new java.util.HashSet<>();
    private final Set<BlockPos> passageSpace = new HashSet<>();
    private java.util.Set<BlockPos> sharedSupports = java.util.Set.of();
    private final AgentIronReturnEgress passageReturn = new AgentIronReturnEgress();
    private int passageReturnAttempts;
    private BlockPos target;
    private ChunkPos walkTicket;
    private AgentNativePathBinding route;
    private BlockPos waypoint;
    private long routeStarted;
    private long nextStep;
    private long lastSampleTime = -1;
    private long handoffTime = -1;
    private Vec3 lastPosition;
    private double walked;
    private double furthest;
    private int failedApproaches;
    private final Set<BlockPos> triedWoodStands = new HashSet<>();
    private int triedTargets;
    private int picked;
    private int delivered;
    private String phase = "query";
    private String reason = "";
    private JsonObject firstQuery;
    private JsonObject lastHarvest;
    private JsonObject lastStrip;
    private TeamBatch teamBatch;
    private int returnIndex = -1;
    private BlockPos returnStand;
    private final Set<BlockPos> failedReturnStands = new HashSet<>();
    private String returnRejection = "";

    record TeamBatch(String item, int minimum) {}

    AgentMaterialRun(AgentGoal goal, Order order, ServerLevel level, EntityMaid maid) {
        this(goal, order, level, maid, false);
    }

    AgentMaterialRun(AgentGoal goal, Order order, ServerLevel level, EntityMaid maid, boolean groupOre) {
        this(goal, order, level, maid, groupOre, false);
    }

    AgentMaterialRun(AgentGoal goal, Order order, ServerLevel level, EntityMaid maid, boolean groupOre, boolean expedition) {
        this(goal, order, level, maid, groupOre, expedition,
                expedition && order.item().equals("minecraft:iron_ingot") ? order.count() : 1);
    }

    private AgentMaterialRun(AgentGoal goal, Order order, ServerLevel level, EntityMaid maid, boolean groupOre,
                             boolean expedition, int ingots) {
        this.goalId = goal.id();
        this.order = order;
        this.level = level;
        this.groupOre = groupOre;
        this.production = groupOre || order.usesProduction() || AgentGoalService.isTeamGoal(goal) && order.block() == null
                ? new AgentIronProduction(level, maid, expedition, ingots) : null;
        this.locations = production == null && !AgentGoalService.isTeamGoal(goal) ? new AgentLocationSearch() : null;
        this.query = production == null && locations == null
                ? new AgentMaterialQuery(goalId, level, maid.blockPosition(), order.block()) : null;
        this.lastPosition = maid.position();
        this.startInventory = goal.baseline().counts().getOrDefault(order.item(), 0);
        this.delivered = goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
        this.locationStock = AgentGoalDelivery.count(maid, locationInput());
    }

    static AgentMaterialRun teamProduction(AgentGoalService.BackgroundContext ctx, String item, int minimum) {
        var inventory = AgentCraftAction.backpack(ctx.maid());
        if (inventory == null) return null;
        int held = AgentGoalDelivery.count(ctx.maid(), item);
        int ingots = item.equals("minecraft:diamond") ? 3 - AgentIronProduction.countVanillaIngots(inventory)
                : minimum - held;
        var run = new AgentMaterialRun(ctx.goal(), new Order(item, minimum, null), ctx.level(), ctx.maid(),
                false, true, Math.max(ingots, 1));
        run.teamBatch = new TeamBatch(item, minimum);
        return run;
    }

    boolean teamProduction() { return teamBatch != null; }

    String teamProductionItem() { return teamBatch.item(); }

    List<BlockPos> teamMineTrail() { return productionTrail; }

    boolean teamDiamondProduction() { return teamBatch != null && teamBatch.item().equals("minecraft:diamond"); }

    String tickTeamProduction(EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now) {
        if (!owner.mayBuild() || !level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_MOBGRIEFING)
                || !level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOBLOCKDROPS)) {
            return "production_world_rules_denied";
        }
        keepWalkingChunk(maid.chunkPosition());
        if (!production.expeditionNavigationReady(this, maid, goal, now,
                AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) || now < nextStep) return null;
        boolean batchReady = AgentGoalDelivery.count(maid, teamBatch.item()) >= teamBatch.minimum();
        boolean supplyReturn = !productionTrail.isEmpty() && production.awaitingSupply()
                && (returnIndex >= 0 || productionTrail.getFirst().getY() > maid.getBlockY() + 2);
        if (returnIndex >= 0 || batchReady || supplyReturn) {
            if (returnIndex < 0) {
                resetApproach(maid);
                returnIndex = productionTrail.size();
            }
            String outcome = batchReady ? "production_batch_acquired"
                    : supplyReturn ? "production_supply_meeting"
                    : "production_batch_missing_on_return/item=" + teamBatch.item();
            String result = returnAlongTrail(maid, owner, goal, now, outcome);
            if ("production_batch_acquired".equals(result)) {
                var evidence = production.receipt();
                evidence.addProperty("returned_to", maid.blockPosition().toShortString());
                evidence.addProperty("trail_stands", productionTrail.size());
                GroupTeamDelegation.recordReceipt(level.getServer(), goal.id(), maid.getUUID(),
                        goal.id() + "/production_return", evidence.toString());
            }
            if (!"production_supply_meeting".equals(result)) return result;
            GroupTeamDelegation.recordReceipt(level.getServer(), goal.id(), maid.getUUID(), "intent/production", result);
            returnIndex = -1;
            failedReturnStands.clear();
            productionTrail.clear();
        }
        if (AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) {
            AgentIronReturnState.recordStand(productionTrail, maid.blockPosition());
            AgentGoalSavedData.get(level.getServer()).recordTeamReturnStand(goal, maid.blockPosition());
        }
        rememberPassageStand(maid);
        return production.tickAcquisition(this, maid, owner, goal, teamBatch.item(), now);
    }

    private String returnAlongTrail(EntityMaid maid, ServerPlayer owner, AgentGoal goal, long now, String outcome) {
        BlockPos feet = maid.blockPosition();
        int reached = productionTrail.lastIndexOf(feet);
        if (reached >= 0 && reached < returnIndex) {
            returnIndex = reached;
            returnStand = null;
            failedReturnStands.clear();
            passageReturnAttempts = 0;
            returnRejection = "";
            passageReturn.resetRoute();
            resetApproach(maid);
        }
        if (returnIndex == 0) return outcome;
        if (returnStand != null && !feet.equals(returnStand) && walkStep(maid, returnStand, now)) return null;
        passageReturn.settleStep(maid, now);
        if (returnStand != null && !feet.equals(returnStand)) failedReturnStands.add(returnStand);
        returnStand = null;
        resetApproach(maid);
        int first = Math.max(0, returnIndex - 24);
        for (int i = returnIndex - 1; i >= first; i--) {
            BlockPos stand = productionTrail.get(i);
            if (failedReturnStands.contains(stand) || stand.distSqr(feet) > 24 * 24 || returnPath(maid, stand) == null) continue;
            returnStand = stand;
            passageReturn.resetRoute();
            return walkStep(maid, stand, now) ? null : returnBlocked(feet);
        }
        if (passageReturnAttempts++ >= 120) return returnBlocked(feet);
        var decision = passageReturn.next(productionTrail.subList(first, returnIndex).reversed(),
                production.table(), production.furnace(),
                maid, level, owner, goal, now, false, this::protectsPassage);
        returnRejection = decision.reason();
        if (decision.path() != null) {
            returnStand = decision.path().getTarget();
            if (!walkStep(maid, returnStand, now)) {
                passageReturn.settleStep(maid, now);
                returnStand = null;
            }
        }
        nextStep = now + 5;
        return null;
    }

    private String returnBlocked(BlockPos feet) {
        return "production_return_unreachable/stand=" + productionTrail.get(returnIndex - 1).toShortString()
                + "/from=" + feet.toShortString() + "/egress=" + returnRejection;
    }

    AgentIronProduction production() { return production; }

    String tickGroupOre(EntityMaid maid, ServerPlayer owner, AgentGoal goal, int remaining, long now) {
        if (now < nextStep) return null;
        keepWalkingChunk(maid.chunkPosition());
        return production.tickGroupOre(this, maid, owner, goal, now, remaining);
    }

    BlockPos confirmedOre() { return production.confirmedOre(); }

    String groupOreRejection() { return production.lastRejection(); }

    boolean matches(AgentGoal goal) { return goalId.equals(goal.id()); }

    boolean claims(ServerLevel world, BlockPos position) {
        return level == world && (position.equals(target) || production != null && position.equals(production.workTarget()));
    }

    static boolean priorityClear(EntityMaid maid) {
        return maid.getTask() == TaskAutonomousWork.INSTANCE && AgentWorkWalk.highPriorityAllowsYield(maid)
                && maid.hurtTime == 0 && !maid.isOnFire() && !maid.isInLiquid();
    }

    /** Returns a stable terminal reason, or null while work/return is still in progress. */
    String tick(EntityMaid maid, ServerPlayer owner, AgentGoal goal, AgentGoalProgress.Report progress, long now) {
        Vec3 current = maid.position();
        double moved = current.distanceTo(lastPosition);
        if (lastSampleTime == now - 1 && moved > 4.0) return "material_position_discontinuity";
        if (production != null && maid.onGround()) AgentIronReturnState.recordStand(productionTrail, maid.blockPosition());
        if (lastSampleTime == now - 1 && route != null) walked += moved;
        lastPosition = current;
        lastSampleTime = now;
        furthest = Math.max(furthest, current.distanceTo(goal.origin().position().getCenter()));
        keepWalkingChunk(maid.chunkPosition());
        if (now < nextStep) return null;
        if (!progress.verified()) return progress.reason();
        if (production != null) return production.tick(this, maid, owner, goal, now);
        if (locations != null) return tickLocation(maid, owner, goal, progress, now);

        boolean team = AgentGoalService.isTeamGoal(goal);
        if (team ? AgentGoalService.teamReturnReady(goal, maid) : picked >= order.count() && progress.complete()) {
            if (!phase.equals("return") && !phase.equals("handoff")) {
                releaseRoute(maid);
                failedApproaches = 0;
                target = null;
            }
            phase = "return";
            if (maid.distanceToSqr(owner.getX(), owner.getY(), owner.getZ()) <= MAX_HANDOFF_DISTANCE_SQ
                    && maid.hasLineOfSight(owner)) {
                releaseRoute(maid);
                phase = "handoff";
                handoffTime = now;
                nextStep = now + 20;
                return null;
            }
            return move(maid, owner.blockPosition(), false, now) ? null : "material_return_unreachable";
        }
        if (phase.equals("return") || phase.equals("handoff")) {
            releaseRoute(maid);
            failedApproaches = 0;
            phase = "query";
        }
        if (target == null) {
            target = query.next(maid.blockPosition(), now);
            if (target == null) return query.exhausted() ? "material_query_exhausted" : null;
            if (team && AgentGoalService.resourceClaimedByPeer(level.getServer(), maid.getUUID(), level, target, null)) {
                return rejectTarget(maid, "team_resource_claimed");
            }
            triedTargets++;
            phase = "approach";
            if (firstQuery == null) firstQuery = queryReceipt(maid, now);
        }
        if (!AgentNavigation.isChunkLoaded(level, target)) {
            return move(maid, target, true, now) ? null : rejectTarget(maid, "target_chunk_unreachable");
        }
        var state = level.getBlockState(target);
        if (!state.is(order.block())) return rejectTarget(maid, "target_changed");
        if (maid.onGround() && !target.equals(maid.blockPosition().below())
                && AgentToolUse.hit(level, maid, target, null) != null) {
            if (team && (!owner.mayBuild() || !level.mayInteract(owner, target)
                    || !maid.isWithinRestriction(target)
                    || !level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_MOBGRIEFING)
                    || !level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOBLOCKDROPS)
                    || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target))) {
                return rejectTarget(maid, "material_target_denied");
            }
            releaseRoute(maid);
            var outcome = AgentResourceAction.breakRegisteredBlock(level, maid, goal, target, state);
            if (!outcome.ok()) return rejectTarget(maid, outcome.reason());
            lastHarvest = JsonParser.parseString(outcome.json()).getAsJsonObject();
            for (var drop : lastHarvest.getAsJsonObject("pickup").getAsJsonArray("entities")) {
                var evidence = drop.getAsJsonObject();
                if (order.item().equals(evidence.get("item").getAsString())) {
                    picked += evidence.get("proven").getAsInt();
                }
            }
            nextStep = now + 8;
            return rejectTarget(maid, lastHarvest.getAsJsonObject("pickup").get("reason").getAsString());
        }
        return move(maid, target, true, now) ? null : rejectTarget(maid, "target_unreachable");
    }

    static boolean isLocationOrder(AgentGoal goal) {
        if (!goal.contract().isVerified() || AgentGoalService.isTeamGoal(goal)
                || goal.perceptionMode() != AgentGoal.PerceptionMode.UNLIMITED) return false;
        var item = goal.contract().requirements().getFirst().itemId();
        var order = Order.resolve(item, goal.contract().requirements().getFirst().count());
        return order != null && !order.usesProduction();
    }

    boolean locationOrder() { return locations != null; }

    private String locationInput() {
        String input = AgentLocationSource.vanillaCraftInput(order.item());
        return input == null || locations == null ? order.item() : input;
    }

    private boolean permitsLocationOuting(AgentGoalService.BackgroundContext ctx) {
        var owner = ctx.owner();
        var goal = ctx.goal();
        if (!owner.getUUID().equals(goal.ownerUuid()) || owner.level() != level || !owner.mayBuild()
                || !AgentToolUse.bound(level, ctx.maid(), goal)) return false;
        try {
            var policy = SpaceService.socialPolicy(level.getServer());
            return policy.activityPermissions(new SocialPolicyStore.Scope(owner.getUUID(), goal.stableId())).autonomousOuting();
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify private location order {}", goal.id(), failure);
            return false;
        }
    }

    private void locationReceipt(String type, String detail) {
        locationEvidence.addProperty(type, detail);
    }

    private String tickLocation(EntityMaid maid, ServerPlayer owner, AgentGoal goal,
                                AgentGoalProgress.Report progress, long now) {
        var ctx = new AgentGoalService.BackgroundContext(goal, owner, maid, level, now);
        var data = AgentGoalSavedData.get(level.getServer());
        var trip = data.locationTrip(goal);
        boolean permitted = permitsLocationOuting(ctx);
        var access = new AgentLocationSearch.TripAccess(() -> permitted, this::locationReceipt);
        if (trip != null && (trip.walkingBack() || !permitted
                || trip.teleported() && !AgentFriendlyEncounter.enabled(level))) {
            locations.pause();
            phase = "return";
            if (AgentLocationSearch.walkBack(ctx, trip, () -> resetApproach(maid),
                    () -> walkLocation(ctx, owner.blockPosition()))) return null;
            resetApproach(maid);
            if (!progress.complete()) return null;
        }
        if (progress.complete()) {
            locations.pause();
            phase = "return";
            if (AgentLocationSearch.returnToDeparture(ctx, access)) {
                resetApproach(maid);
                lastPosition = maid.position();
                keepWalkingChunk(maid.chunkPosition());
                return null;
            }
            if (owner.distanceToSqr(maid.getX(), maid.getY(), maid.getZ()) <= MAX_HANDOFF_DISTANCE_SQ && AgentGoalDelivery.handoffVisible(maid, owner)) {
                releaseRoute(maid);
                data.putLocationTrip(goal, null);
                phase = "handoff";
                handoffTime = now;
                nextStep = now + 20;
            } else {
                walkLocation(ctx, owner.blockPosition());
            }
            return null;
        }

        phase = "query";
        if (!owner.mayBuild() || !AgentToolUse.bound(level, maid, goal)
                || !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                || !level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)) {
            locations.pause();
            resetApproach(maid);
            return null;
        }
        String input = locationInput();
        int stock = AgentGoalDelivery.count(maid, input);
        if (stock > locationStock) {
            locations.progress(ctx, input);
            localCenter = null;
        }
        locationStock = stock;
        var exact = AgentLocationSource.forItem(order.item());
        if (!input.equals(order.item())) {
            var recipe = level.getRecipeManager().byKey(ResourceLocation.parse(order.item()));
            var bag = AgentCraftAction.backpack(maid);
            if (recipe.isPresent() && recipe.get().value() instanceof CraftingRecipe craft
                    && !AgentCraftAction.needsTable(craft) && bag != null
                    && AgentCraftAction.canCraft(level, bag, craft, true)) {
                var result = AgentCraftAction.craft(level, maid, goal, order.item());
                if (result.ok()) {
                    resetApproach(maid);
                    target = null;
                    lastCraft = JsonParser.parseString(result.json()).getAsJsonObject();
                    phase = "craft";
                    locations.pause();
                    nextStep = now + 8;
                    return null;
                }
                reason = result.reason();
            }
        }

        var natural = AgentLocationSource.forSearch(input);
        if (natural != null && trip != null && trip.block() != null && AgentNavigation.isChunkLoaded(level, trip.block())
                && natural.matches(level.getBlockState(trip.block())) && harvestLocation(ctx, natural, trip.block())) return null;
        if ((trip == null || trip.block() == null) && searchLocal(ctx, exact, natural, input)) return null;
        if (natural == null) return null;
        locations.searching(input);
        if (trip == null) locations.tick(ctx);
        if (permitted && (trip != null || data.locationSearch(goal, input).ready())) {
            AgentSurfaceObservation.forTeam(ctx).refresh(ctx);
            if (locations.seek(ctx, natural, access, stand -> walkLocation(ctx, stand))) {
                target = null;
                if (!lastPosition.equals(maid.position())) {
                    resetApproach(maid);
                    lastPosition = maid.position();
                    keepWalkingChunk(maid.chunkPosition());
                }
                phase = "approach";
            }
        }
        return null;
    }

    private boolean walkLocation(AgentGoalService.BackgroundContext ctx, BlockPos stand) {
        if (move(ctx.maid(), stand, false, true, true, true, ctx.now(), ctx.owner())) return true;
        resetApproach(ctx.maid());
        nextStep = ctx.now() + 20;
        return false;
    }

    private boolean searchLocal(AgentGoalService.BackgroundContext ctx, AgentLocationSource exact,
                                AgentLocationSource natural, String input) {
        var maid = ctx.maid();
        if (target == null) {
            var feet = maid.blockPosition();
            boolean recenter = localCenter == null
                    || feet.distSqr(localCenter) >= LOCAL_RECENTER_DISTANCE * LOCAL_RECENTER_DISTANCE;
            if (recenter) {
                localCenter = feet;
                localRescan = true;
            }
            // Give skipped chunks one chance to load at this center while the search clock continues.
            if (recenter || localRescan && query.exhausted() && query.skipped() > 0 && ctx.now() >= nextLocalScan) {
                var center = localCenter;
                query = new AgentMaterialQuery(goalId, level, center,
                        state -> exact != null && exact.matches(state) || natural != null && natural.matches(state),
                        true, pos -> pos.distSqr(center) <= LOCAL_DISTANCE * LOCAL_DISTANCE
                        && !examinedLocalTargets.contains(pos)
                        && maid.isWithinRestriction(pos) && level.mayInteract(ctx.owner(), pos),
                        new ChunkPos(center), LOCAL_QUERY_RADIUS, true);
                localRescan = recenter;
                nextLocalScan = ctx.now() + LOCAL_RESCAN_TICKS;
            }
            target = query.next(feet, ctx.now());
            if (target == null) return false;
            examinedLocalTargets.add(target);
            triedTargets++;
            closestToTarget = maid.position().distanceTo(target.getCenter());
            if (firstQuery == null) firstQuery = queryReceipt(maid, ctx.now());
        }

        if (AgentNavigation.isChunkLoaded(level, target)) {
            var state = level.getBlockState(target);
            var source = exact != null && exact.matches(state) ? exact
                    : natural != null && natural.matches(state) ? natural : null;
            if (source != null && harvestLocation(ctx, source, target)) {
                if ("approach".equals(phase)) {
                    double distance = maid.position().distanceTo(target.getCenter());
                    if (distance < closestToTarget - 0.25) {
                        closestToTarget = distance;
                        locations.progress(ctx, input);
                    } else {
                        locations.searching(input);
                        locations.tick(ctx);
                    }
                } else {
                    target = null;
                }
                return true;
            }
        }
        resetApproach(maid);
        target = null;
        return false;
    }

    private boolean harvestLocation(AgentGoalService.BackgroundContext ctx, AgentLocationSource source, BlockPos pos) {
        var maid = ctx.maid();
        if (!level.mayInteract(ctx.owner(), pos) || !maid.isWithinRestriction(pos)) return false;
        if (AgentToolUse.hit(level, maid, pos, null) == null || !maid.onGround()) {
            if (move(maid, pos, true, false, true, true, ctx.now(), ctx.owner())) {
                phase = "approach";
                return true;
            }
            resetApproach(maid);
            return false;
        }
        if (source.kind() == AgentLocationSource.Kind.WOOD && !maid.getMainHandItem().is(ItemTags.AXES)) {
            String axe = AgentLocationSource.axeInBag(maid);
            if (axe != null && !AgentResourceAction.equip(maid, ctx.goal(), axe).ok()) return false;
            if (source.strips() && !maid.getMainHandItem().is(ItemTags.AXES)) {
                var result = AgentCraftAction.craft(level, maid, ctx.goal(), "minecraft:wooden_axe");
                if (!result.ok()) {
                    reason = result.reason();
                    return false;
                }
                return true;
            }
        }
        resetApproach(maid);
        int before = AgentGoalDelivery.count(maid, source.item());
        var outcome = source.harvest(ctx, pos, level.getBlockState(pos));
        if (!outcome.ok()) {
            reason = outcome.reason();
            return false;
        }
        var evidence = JsonParser.parseString(outcome.json()).getAsJsonObject();
        evidence.add("target", position(pos));
        int gain = AgentGoalDelivery.count(maid, source.item()) - before;
        if (source.item().equals(order.item())) picked += Math.max(0, gain);
        if (!pos.equals(target)) triedTargets++;
        evidence.addProperty("backpack_gain", gain);
        evidence.addProperty("source_item", source.item());
        if (source.strips()) lastStrip = evidence;
        else lastHarvest = evidence;
        if (gain > 0) locations.progress(ctx, locationInput());
        locations.pause();
        nextStep = ctx.now() + 8;
        return true;
    }

    private String rejectTarget(EntityMaid maid, String why) {
        releaseRoute(maid);
        target = null;
        failedApproaches = 0;
        reason = why;
        phase = "query";
        return null;
    }

    private boolean move(EntityMaid maid, BlockPos destination, boolean harvest, long now) {
        return move(maid, destination, harvest, false, true, false, now);
    }

    boolean approachResource(EntityMaid maid, BlockPos destination, boolean allowHop, boolean reversible, long now) {
        return move(maid, destination, true, false, allowHop, reversible, now);
    }

    boolean approachWood(EntityMaid maid, ServerPlayer owner, BlockPos destination, boolean reversible, long now) {
        return move(maid, destination, true, false, true, reversible, now, owner);
    }

    int approachCost(EntityMaid maid, BlockPos target) {
        if (AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)
                && AgentToolUse.hit(level, maid, target, null) != null) return 0;
        var path = resourcePath(maid, target, true, null);
        return path == null ? Integer.MAX_VALUE : path.getNodeCount();
    }

    private Path resourcePath(EntityMaid maid, BlockPos target, boolean reversible, ServerPlayer woodOwner) {
        boolean wood = woodOwner != null;
        BlockPos from = maid.blockPosition();
        if (from.distSqr(target) > 16 * 16 || !AgentNavigation.isChunkLoaded(level, target)) return null;
        var stands = AgentReachInteract.standCandidates(level, target, wood, maid.getEyeHeight(), maid, null);
        return stands.stream().filter(stand -> !stand.equals(target.above()) && !stand.equals(from))
                .filter(stand -> !wood || !triedWoodStands.contains(stand))
                .filter(stand -> !groupOre || maid.isWithinRestriction(stand))
                .sorted(Comparator.comparingDouble(from::distSqr)).limit(wood ? stands.size() : groupOre ? 16 : 8)
                .map(stand -> pathTo(maid, stand))
                .filter(path -> path != null && (!reversible || reversible(level, path, maid)))
                .filter(path -> !wood || interactionPathAllowed(level, maid, woodOwner, path))
                .findFirst().orElse(null);
    }

    boolean walkStep(EntityMaid maid, BlockPos stand, long now) {
        return move(maid, stand, false, true, false, groupOre || production != null && production.expedition(), now);
    }

    boolean walkCutStep(EntityMaid maid, BlockPos stand, long now) {
        return move(maid, stand, false, true, false, true, now, null, true);
    }

    boolean walkWoodStep(EntityMaid maid, ServerPlayer owner, BlockPos stand, long now) {
        return move(maid, stand, false, true, false, true, now, owner);
    }

    private Path returnPath(EntityMaid maid, BlockPos stand) {
        var path = pathTo(maid, stand);
        return path != null && reversible(level, path, maid) ? path : null;
    }

    void resetApproach(EntityMaid maid) {
        releaseRoute(maid);
        failedApproaches = 0;
        triedWoodStands.clear();
    }

    boolean routeActive() { return route != null; }

    boolean routeContended(EntityMaid maid) { return route != null && !ownsRoute(maid); }

    record RouteInterruption(String source, BlockPos waypoint, boolean stuck) {}

    RouteInterruption expeditionRouteInterruption(EntityMaid maid) {
        if (route == null) return null;
        if (routeContended(maid)) {
            var nativeChange = route.nativeChange();
            if (nativeChange != null) {
                return new RouteInterruption(nativeChange.name(), waypoint,
                        nativeChange != NativePathObservation.Source.RECOMPUTE);
            }
            if (maid.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)) {
                return new RouteInterruption("brain_walk_target", waypoint, false);
            }
            return new RouteInterruption(maid.getNavigation().getPath() == null
                    ? "unattributed_stop" : "external_navigation_write", waypoint, false);
        }
        if (maid.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)) {
            return new RouteInterruption("brain_walk_target", waypoint, false);
        }
        return null;
    }

    private boolean move(EntityMaid maid, BlockPos destination, boolean harvest,
                         boolean exact, boolean allowHop, boolean reversible, long now) {
        return move(maid, destination, harvest, exact, allowHop, reversible, now, null);
    }

    private boolean move(EntityMaid maid, BlockPos destination, boolean harvest,
                         boolean exact, boolean allowHop, boolean reversible, long now, ServerPlayer woodOwner) {
        return move(maid, destination, harvest, exact, allowHop, reversible, now, woodOwner, false);
    }

    private boolean move(EntityMaid maid, BlockPos destination, boolean harvest,
                         boolean exact, boolean allowHop, boolean reversible, long now, ServerPlayer woodOwner,
                         boolean adjacentCut) {
        boolean wood = woodOwner != null;
        if (route != null) {
            if (!ownsRoute(maid)) {
                releaseRoute(maid);
                return false;
            }
            if (!route.navigation().isDone() && now - routeStarted < HOP_TIMEOUT) return true;
            boolean arrived = exact ? destination.equals(maid.blockPosition())
                    : waypoint.distSqr(maid.blockPosition()) <= 2.0;
            if (wood) triedWoodStands.add(waypoint);
            releaseRoute(maid);
            failedApproaches = arrived ? 0 : failedApproaches + 1;
        }
        if (failedApproaches >= MAX_APPROACH_RETRIES) return false;
        if (failedApproaches > 0 && now < nextStep) return true;
        // Let the core brain finish any pre-existing movement before installing a native path.
        if (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()) {
            nextStep = now + 5;
            return true;
        }
        if (!maid.onGround() && !AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) return true;
        BlockPos from = maid.blockPosition();
        Path path = harvest ? resourcePath(maid, destination, reversible, woodOwner) : null;
        if (path == null && exact) path = reversible ? returnPath(maid, destination) : pathTo(maid, destination);
        if (path != null && wood && !interactionPathAllowed(level, maid, woodOwner, path)) path = null;
        if (path != null && adjacentCut && !directCutPath(path, from, destination)) path = null;
        if (path == null && allowHop && (!wood || from.distSqr(destination) > 100)) {
            path = nextHop(maid, level, from, destination, groupOre,
                    candidate -> (!wood || !triedWoodStands.contains(candidate.getTarget()))
                            && (!wood || interactionPathAllowed(level, maid, woodOwner, candidate))
                            && (!reversible || reversible(level, candidate, maid)));
        }
        if (path == null) {
            failedApproaches++;
            nextStep = now + 10;
            return failedApproaches < MAX_APPROACH_RETRIES;
        }
        var navigation = maid.getNavigation();
        var before = AgentNativePathBinding.before(navigation);
        if (before == null) return false;
        route = AgentNativePathBinding.installed(maid, level, navigation, path, before,
                navigation.moveTo(path, AgentGoalService.NAVIGATION_SPEED));
        if (route == null) return false;
        if (reversible && production != null && production.expedition()) {
            rememberPassageStand(maid);
            BlockPos previous = from;
            for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
                BlockPos node = path.getNodePos(i);
                reserveStand(node);
                if (node.getY() != previous.getY()) {
                    passageSpace.add((node.getY() < previous.getY() ? node : previous).above(2));
                }
                previous = node;
            }
        }
        waypoint = path.getEndNode().asBlockPos();
        routeStarted = now;
        return true;
    }

    private static boolean directCutPath(Path path, BlockPos from, BlockPos destination) {
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            BlockPos cell = path.getNodePos(i);
            if (!cell.equals(from) && !cell.equals(destination)) return false;
        }
        return true;
    }

    void rememberPassageStand(EntityMaid maid) {
        if (AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)
                && AgentProductionRoute.solidSupport(level, maid.blockPosition().below())) {
            reserveStand(maid.blockPosition());
        }
    }

    void rememberPassageTrail(List<BlockPos> trail) {
        BlockPos previous = null;
        for (BlockPos stand : trail) {
            if (!AgentScoutObservation.isUsableStand(level, stand)) {
                previous = null;
                continue;
            }
            reserveStand(stand);
            if (previous != null && Math.abs(previous.getY() - stand.getY()) == 1
                    && AgentProductionRoute.horizontal(previous, stand) == 1) {
                passageSpace.add((stand.getY() < previous.getY() ? stand : previous).above(2));
            }
            previous = stand;
        }
    }

    private void reserveStand(BlockPos stand) {
        passageSupports.add(stand.below());
        passageSpace.add(stand);
        passageSpace.add(stand.above());
    }

    boolean placementBlocksPassage(BlockPos pos) {
        return passageSpace.contains(pos) || protectsPassage(pos);
    }

    void sharedPassageSupports(java.util.Set<BlockPos> supports) {
        sharedSupports = supports;
    }

    boolean protectsPassage(BlockPos pos) {
        return passageSupports.contains(pos) || sharedSupports.contains(pos);
    }

    static boolean reversible(ServerLevel level, Path path, EntityMaid maid) {
        BlockPos start = maid.blockPosition();
        if (!AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) return false;
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            BlockPos node = path.getNodePos(i);
            if (!AgentScoutObservation.isUsableStand(level, node)) return false;
            var support = AgentProductionRoute.loaded(level, node.below());
            if (support == null || support.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return false;
        }
        return reversible(path, start, headroom -> {
            var state = AgentProductionRoute.loaded(level, headroom);
            return state != null && state.getFluidState().isEmpty() && !AgentScoutObservation.isDangerous(state)
                    && state.getCollisionShape(level, headroom).isEmpty();
        });
    }

    static boolean reversible(Path path, BlockPos start, Predicate<BlockPos> clearHeadroom) {
        BlockPos previous = start;
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            BlockPos node = path.getNodePos(i);
            int rise = node.getY() - previous.getY();
            if (Math.abs(rise) > 1) return false;
            if (rise != 0) {
                if (AgentProductionRoute.horizontal(previous, node) == 0) return false;
                BlockPos headroom = (rise > 0 ? previous : node).above(2);
                if (!clearHeadroom.test(headroom)) return false;
            }
            previous = node;
        }
        return true;
    }

    static Path nextHop(EntityMaid maid, ServerLevel level, BlockPos from, BlockPos destination) {
        return nextHop(maid, level, from, destination, false, path -> true);
    }

    static Path nextRecallHop(EntityMaid maid, ServerLevel level, BlockPos destination) {
        BlockPos from = maid.blockPosition();
        double maximum = AgentNavigation.MAX_TARGET_DISTANCE;
        return nextHop(maid, level, from, destination, true,
                path -> from.distSqr(path.getTarget()) <= maximum * maximum);
    }

    private static Path nextHop(EntityMaid maid, ServerLevel level, BlockPos from, BlockPos destination,
                                boolean stayInRestriction, Predicate<Path> allowed) {
        Vec3 delta = destination.getCenter().subtract(from.getCenter());
        Vec3 horizontal = new Vec3(delta.x, 0, delta.z);
        if (horizontal.lengthSqr() < 1.0) return null;
        Vec3 forward = horizontal.normalize();
        Vec3 sideways = new Vec3(-forward.z, 0, forward.x);
        double distance = Math.min(HOP_DISTANCE, horizontal.length());
        int attempts = 0;
        for (double fraction : new double[] {1, .65, .35}) {
            for (int offset : new int[] {0, -3, 3, -6, 6}) {
                Vec3 sample = from.getCenter().add(forward.scale(distance * fraction)).add(sideways.scale(offset));
                BlockPos column = BlockPos.containing(sample);
                if (AgentScoutObservation.horizontalDistanceSquared(column, destination)
                        >= AgentScoutObservation.horizontalDistanceSquared(from, destination)) continue;
                for (int dy : new int[] {0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6}) {
                    BlockPos stand = column.offset(0, dy, 0);
                    if (!AgentScoutObservation.isUsableStand(level, stand)) continue;
                    Path path = pathTo(maid, level, stand, true, stayInRestriction);
                    if (path != null && allowed.test(path)) return path;
                    if (++attempts == 12) return null;
                }
            }
        }
        return null;
    }

    private Path pathTo(EntityMaid maid, BlockPos stand) {
        return pathTo(maid, level, stand, true, groupOre);
    }

    static Path pathTo(EntityMaid maid, ServerLevel level, BlockPos stand, boolean exact) {
        return pathTo(maid, level, stand, exact, false);
    }

    static Path pathTo(EntityMaid maid, ServerLevel level, BlockPos stand, boolean exact, boolean stayInRestriction) {
        if (stayInRestriction && !maid.isWithinRestriction(stand)) return null;
        if (!AgentNavigation.isChunkLoaded(level, stand)) return null;
        var path = AgentNavigation.createPath(maid, level, stand, exact).path();
        if (path == null || path.isDone()) return null;
        for (int i = 0; i < path.getNodeCount(); i++) {
            BlockPos node = path.getNodePos(i);
            if ((stayInRestriction && !maid.isWithinRestriction(node)) || !level.getWorldBorder().isWithinBounds(node)
                    || !level.getBlockState(node).getFluidState().isEmpty()
                    || AgentScoutObservation.isDangerous(level.getBlockState(node))
                    || AgentScoutObservation.isDangerous(level.getBlockState(node.below()))) return null;
        }
        return path;
    }

    static boolean interactionPathAllowed(ServerLevel level, EntityMaid maid, ServerPlayer owner, Path path) {
        if (!maid.isWithinRestriction(path.getTarget()) || !level.mayInteract(owner, path.getTarget())) return false;
        for (int i = 0; i < path.getNodeCount(); i++) {
            var node = path.getNodePos(i);
            if (!maid.isWithinRestriction(node) || !level.mayInteract(owner, node)) return false;
        }
        return true;
    }

    private boolean ownsRoute(EntityMaid maid) {
        if (!boundTo(maid)) return false;
        var current = AgentNativePathBinding.before(route.navigation());
        return current != null && AgentNativePathBinding.canClearInstallation(
                route.path(), current.path(), route.writes(), current.writes(), true);
    }

    private boolean boundTo(EntityMaid maid) {
        return route != null && route.maid() == maid && route.level() == maid.level()
                && route.navigation() == maid.getNavigation();
    }

    private void releaseRoute(EntityMaid maid) {
        if (boundTo(maid)) route.release();
        route = null;
    }

    private void keepWalkingChunk(ChunkPos pos) {
        if (pos.equals(walkTicket)) return;
        var chunks = level.getChunkSource();
        chunks.addRegionTicket(WALK_TICKET, pos, WALK_TICKET_RADIUS, goalId);
        if (walkTicket != null) chunks.removeRegionTicket(WALK_TICKET, walkTicket, WALK_TICKET_RADIUS, goalId);
        walkTicket = pos;
    }

    void close(EntityMaid maid, String why) {
        releaseRoute(maid == null && route != null ? route.maid() : maid);
        if (query != null) query.release();
        if (production != null) production.close();
        if (walkTicket != null) {
            level.getChunkSource().removeRegionTicket(WALK_TICKET, walkTicket, WALK_TICKET_RADIUS, goalId);
            walkTicket = null;
        }
        phase = "closed";
        reason = why;
    }

    boolean started() { return lastSampleTime >= 0; }
    boolean productionComplete() { return production != null && production.complete(); }
    int ingotsBeforeCollection() { return production.ingotsBeforeCollection(); }
    List<BlockPos> productionTrail() { return List.copyOf(productionTrail); }
    boolean handoffReady(long now) { return handoffTime == now && phase.equals("handoff"); }
    void recordDelivery(AgentGoalDelivery.Result result) {
        delivered += result.totalCount();
        reason = result.reason();
    }
    void recordLocationDelivery(EntityMaid maid, ServerPlayer owner, int ownerBefore, int ownerAfter,
                                int stockBefore, int stockAfter, int transferred) {
        var delivery = new JsonObject();
        delivery.addProperty("transferred", transferred);
        delivery.addProperty("owner_before", ownerBefore);
        delivery.addProperty("owner_after", ownerAfter);
        delivery.addProperty("stock_before", stockBefore);
        delivery.addProperty("stock_after", stockAfter);
        delivery.addProperty("distance_squared", owner.distanceToSqr(maid.getX(), maid.getY(), maid.getZ()));
        locationEvidence.add("delivery", delivery);
    }

    boolean delivered() { return delivered >= order.count(); }

    private JsonObject queryReceipt(EntityMaid maid, long now) {
        JsonObject sample = new JsonObject();
        sample.add("target", position(target));
        sample.add("maid_feet", position(maid.blockPosition()));
        sample.addProperty("distance", maid.position().distanceTo(target.getCenter()));
        sample.addProperty("limited_visible", AgentOreObservation.scanResources(level, maid.blockPosition(),
                maid.getEyePosition()).resources().stream().anyMatch(entry -> entry.position().equals(target)));
        sample.addProperty("clear_line", AgentOreObservation.isVisibleDistantResource(level, maid.getEyePosition(), target));
        sample.addProperty("start_inventory", startInventory);
        sample.addProperty("game_time", now);
        return sample;
    }

    String phase() { return phase; }

    String reason() { return reason; }

    JsonObject receipt() {
        JsonObject value = new JsonObject();
        value.addProperty("goal_id", goalId);
        value.addProperty("phase", phase);
        value.addProperty("reason", reason);
        value.addProperty("dimension", level.dimension().location().toString());
        value.addProperty("item", order.item());
        value.addProperty("requested", order.count());
        value.addProperty("picked", picked);
        value.addProperty("delivered", delivered);
        value.addProperty("walked", walked);
        value.addProperty("furthest_from_owner_origin", furthest);
        if (production != null || query != null) {
            value.addProperty("query_pages", production == null ? query.scanned() : production.scanned());
            value.addProperty("query_skipped_pages", production == null ? query.skipped() : production.skipped());
        }
        value.addProperty("targets_examined", triedTargets);
        value.addProperty("own_tickets", (production != null ? production.tickets() : query != null ? query.tickets() : 0)
                + (walkTicket == null ? 0 : 1));
        if (locations != null) value.add("location", locationEvidence.deepCopy());
        if (lastCraft != null) value.add("last_craft", lastCraft.deepCopy());
        if (production != null) value.add("production", production.receipt());
        if (target != null) value.add("target", position(target));
        if (firstQuery != null) value.add("first_query", firstQuery.deepCopy());
        if (lastHarvest != null) value.add("last_harvest", lastHarvest.deepCopy());
        if (lastStrip != null) value.add("last_strip", lastStrip.deepCopy());
        return value;
    }

    private static JsonObject position(BlockPos pos) {
        JsonObject value = new JsonObject();
        value.addProperty("x", pos.getX());
        value.addProperty("y", pos.getY());
        value.addProperty("z", pos.getZ());
        return value;
    }
}
