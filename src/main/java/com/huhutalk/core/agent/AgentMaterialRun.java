package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;

/** Owns one material trip and its moving chunk lease. All methods run on the server thread. */
final class AgentMaterialRun {
    private static final int MAX_COUNT = 64;
    private static final int WALK_TICKET_RADIUS = 3;
    private static final int HOP_DISTANCE = 12;
    private static final int HOP_TIMEOUT = 160;
    private static final int MAX_APPROACH_RETRIES = 4;
    private static final double MAX_HANDOFF_DISTANCE_SQ = 9.0;
    private static final TicketType<String> WALK_TICKET = TicketType.create("huhutalk_material_walk", String::compareTo);

    record Order(String item, int count, Block block) {
        static Order resolve(String item, int count) {
            if (item == null || item.length() > 128 || count < 1 || count > MAX_COUNT) return null;
            var id = ResourceLocation.tryParse(item);
            if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) return null;
            var registered = BuiltInRegistries.ITEM.get(id);
            if (registered == Items.IRON_INGOT && count == 1) return new Order(id.toString(), count, null);
            if (!(registered instanceof BlockItem blockItem)) return null;
            Block block = blockItem.getBlock();
            return block.defaultBlockState().is(BlockTags.LOGS) ? new Order(id.toString(), count, block) : null;
        }

        boolean producesIngot() { return block == null; }

        AgentGoalProgress.Contract contract() {
            return AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement(item, count)));
        }
    }

    private final String goalId;
    private final Order order;
    private final ServerLevel level;
    private final AgentMaterialQuery query;
    private final AgentIronProduction production;
    private final int startInventory;
    private final List<BlockPos> productionTrail = new ArrayList<>();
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
    private int triedTargets;
    private int picked;
    private int delivered;
    private String phase = "query";
    private String reason = "";
    private JsonObject firstQuery;
    private JsonObject lastHarvest;

    AgentMaterialRun(AgentGoal goal, Order order, ServerLevel level, EntityMaid maid) {
        this.goalId = goal.id();
        this.order = order;
        this.level = level;
        this.production = order.producesIngot() ? new AgentIronProduction(level, maid) : null;
        this.query = production == null ? new AgentMaterialQuery(goalId, level, maid.blockPosition(), order.block()) : null;
        this.lastPosition = maid.position();
        this.startInventory = goal.baseline().counts().getOrDefault(order.item(), 0);
    }

    boolean matches(AgentGoal goal) { return goalId.equals(goal.id()); }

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

        if (picked >= order.count() && progress.complete()) {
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

    private String rejectTarget(EntityMaid maid, String why) {
        releaseRoute(maid);
        target = null;
        failedApproaches = 0;
        reason = why;
        phase = "query";
        return null;
    }

    private boolean move(EntityMaid maid, BlockPos destination, boolean harvest, long now) {
        return move(maid, destination, harvest, false, true, now);
    }

    boolean approachResource(EntityMaid maid, BlockPos destination, boolean allowHop, long now) {
        return move(maid, destination, true, false, allowHop, now);
    }

    boolean walkStep(EntityMaid maid, BlockPos stand, long now) {
        return move(maid, stand, false, true, false, now);
    }

    void resetApproach(EntityMaid maid) {
        releaseRoute(maid);
        failedApproaches = 0;
    }

    boolean routeActive() { return route != null; }

    boolean routeContended(EntityMaid maid) { return route != null && !ownsRoute(maid); }

    private boolean move(EntityMaid maid, BlockPos destination, boolean harvest,
                         boolean exact, boolean allowHop, long now) {
        if (route != null) {
            if (!ownsRoute(maid)) {
                releaseRoute(maid);
                return false;
            }
            if (!route.navigation().isDone() && now - routeStarted < HOP_TIMEOUT) return true;
            boolean arrived = waypoint.distSqr(maid.blockPosition()) <= 2.0;
            releaseRoute(maid);
            failedApproaches = arrived ? 0 : failedApproaches + 1;
        }
        if (failedApproaches >= MAX_APPROACH_RETRIES) return false;
        // Let the core brain finish any pre-existing movement before installing a native path.
        if (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()) {
            nextStep = now + 5;
            return true;
        }
        if (!maid.onGround()) return true;
        BlockPos from = maid.blockPosition();
        Path path = null;
        if (harvest && from.distSqr(destination) <= 16 * 16 && AgentNavigation.isChunkLoaded(level, destination)) {
            var stands = AgentReachInteract.standCandidates(level, destination, false, maid.getEyeHeight(), maid, null);
            path = stands.stream().filter(stand -> !stand.equals(destination.above()) && !stand.equals(from))
                    .sorted(Comparator.comparingDouble(from::distSqr)).limit(8)
                    .map(stand -> pathTo(maid, stand)).filter(candidate -> candidate != null).findFirst().orElse(null);
        }
        if (path == null && exact) path = pathTo(maid, destination);
        if (path == null && allowHop) path = nextHop(maid, from, destination);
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
        waypoint = path.getEndNode().asBlockPos();
        routeStarted = now;
        return true;
    }

    private Path nextHop(EntityMaid maid, BlockPos from, BlockPos destination) {
        return nextHop(maid, level, from, destination);
    }

    static Path nextHop(EntityMaid maid, ServerLevel level, BlockPos from, BlockPos destination) {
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
                if (column.getCenter().distanceToSqr(destination.getCenter()) >= from.distSqr(destination)) continue;
                for (int dy : new int[] {0, 1, -1, 2, -2, 3, -3, 4, -4}) {
                    BlockPos stand = column.offset(0, dy, 0);
                    if (!AgentScoutObservation.isUsableStand(level, stand)) continue;
                    Path path = pathTo(maid, level, stand, true);
                    if (path != null) return path;
                    if (++attempts == 12) return null;
                }
            }
        }
        return null;
    }

    private Path pathTo(EntityMaid maid, BlockPos stand) {
        return pathTo(maid, level, stand, true);
    }

    static Path pathTo(EntityMaid maid, ServerLevel level, BlockPos stand, boolean exact) {
        if (!AgentNavigation.isChunkLoaded(level, stand)) return null;
        var path = AgentNavigation.createPath(maid, level, stand, exact).path();
        if (path == null || path.isDone()) return null;
        for (int i = 0; i < path.getNodeCount(); i++) {
            BlockPos node = path.getNodePos(i);
            if (!level.getWorldBorder().isWithinBounds(node)
                    || !level.getBlockState(node).getFluidState().isEmpty()
                    || AgentScoutObservation.isDangerous(level.getBlockState(node))
                    || AgentScoutObservation.isDangerous(level.getBlockState(node.below()))) return null;
        }
        return path;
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
        if (production == null) query.release();
        else production.close();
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
        value.addProperty("query_pages", production == null ? query.scanned() : production.scanned());
        value.addProperty("query_skipped_pages", production == null ? query.skipped() : production.skipped());
        value.addProperty("targets_examined", triedTargets);
        value.addProperty("own_tickets", (production == null ? query.tickets() : production.tickets())
                + (walkTicket == null ? 0 : 1));
        if (production != null) value.add("production", production.receipt());
        if (target != null) value.add("target", position(target));
        if (firstQuery != null) value.add("first_query", firstQuery.deepCopy());
        if (lastHarvest != null) value.add("last_harvest", lastHarvest.deepCopy());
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
