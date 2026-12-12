package com.huhutalk.core.agent;

import com.huhutalk.core.agent.AgentGoalService.BackgroundContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Fox;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/** Server-thread navigation for a ledger-owned animal claim. Movement state is rebuilt after reload. */
public final class AgentLiveDelivery {
    static final String CONTRACT = "team_live_delivery";
    private static final double HANDOFF_DISTANCE_SQR = 16;
    private static final double GUIDE_DISTANCE_SQR = 64;
    private static final int TARGET_IDLE_TICKS = 240;
    private static final Map<MinecraftServer, Map<String, AgentLiveDelivery>> RUNS = new WeakHashMap<>();

    public record Step(UUID target, boolean arrived) {}

    private final AgentFriendlyEncounter encounter = new AgentFriendlyEncounter();
    private final Map<BlockPos, Long> surveyed = new HashMap<>();
    private Animal guided;
    private Path guidePath;
    private UUID watched;
    private BlockPos lastAnimalFeet;
    private BlockPos lastMaidFeet;
    private long lastProgress;
    private BackgroundContext searchContext;
    private long searchHeartbeat;
    private final AgentSpeciesSearch speciesSearch = new AgentSpeciesSearch();

    private AgentLiveDelivery() {}

    static boolean isLiveGoal(AgentGoal goal) {
        return AgentGoalService.isTeamGoal(goal) && CONTRACT.equals(goal.contract().reason());
    }

    public static boolean start(ServerPlayer owner, Entity maid, UUID stableId, String goal,
                                long started, String species, int count) {
        return AgentGoalService.beginLiveTeamWorker(owner, maid, stableId, goal, started, species, count);
    }

    public static Step advance(MinecraftServer server, UUID maid, String goal, String species, UUID target,
                               Predicate<UUID> available) {
        var ctx = AgentGoalService.backgroundContext(server, maid, goal).orElse(null);
        if (ctx == null || !isLiveGoal(ctx.goal()) || !AgentWorkWalk.highPriorityAllowsYield(ctx.maid())) {
            release(server, goal);
            return new Step(null, false);
        }
        var id = ResourceLocation.tryParse(species);
        if (id == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(id)
                || BuiltInRegistries.ENTITY_TYPE.get(id).getCategory() != MobCategory.CREATURE) {
            return new Step(null, false);
        }
        var run = RUNS.computeIfAbsent(server, ignored -> new HashMap<>())
                .computeIfAbsent(goal, ignored -> new AgentLiveDelivery());
        run.searchContext = ctx;
        // GroupTeamDelegation polls active orders every ten game ticks.
        run.searchHeartbeat = ctx.now() + 10;
        if (AgentDecisionLoop.isBusy(ctx)) {
            run.speciesSearch.clear();
            return new Step(target, false);
        }
        var type = BuiltInRegistries.ENTITY_TYPE.get(id);
        var search = AgentSurfaceObservation.forTeam(ctx).animals();
        if (target != null) {
            if (ctx.level().getEntity(target) instanceof Animal animal && animal.getType() == type
                    && available.test(target) && usable(ctx, animal)) {
                return run.deliver(ctx, animal, search);
            }
            run.stopGuide();
        }
        if (walking(ctx)) return new Step(null, false);
        run.speciesSearch.clear();
        if (externallyOccupied(ctx)) return new Step(null, false);
        for (var animal : search.liveSpecies(ctx, type, candidate -> usable(ctx, candidate)
                && available.test(candidate.getUUID()))) {
            if (safeOwner(ctx) && nearOwner(ctx, ctx.maid()) && nearOwner(ctx, animal)) {
                return new Step(animal.getUUID(), false);
            }
            if (canGuide(ctx, animal) || run.approach(ctx, animal)) return new Step(animal.getUUID(), false);
            search.recordFailure(ctx.level(), ctx.maid(), animal.getUUID(), ctx.now());
        }
        if (run.encounter.assist(ctx, type, stand -> run.seekSite(ctx, type, stand))) return new Step(null, false);
        if (!run.scout(ctx, type)) run.speciesSearch.begin(ctx, Set.of(type), run.searchHeartbeat, null, null);
        return new Step(null, false);
    }

    public static void release(MinecraftServer server, String goal) {
        var runs = RUNS.get(server);
        if (runs == null) return;
        var run = runs.remove(goal);
        if (run != null) run.stopGuide();
        if (runs.isEmpty()) RUNS.remove(server);
    }

    static void stop(MinecraftServer server) {
        var runs = RUNS.remove(server);
        if (runs != null) runs.values().forEach(AgentLiveDelivery::stopGuide);
    }

    static void trackSearch(MinecraftServer server) {
        var runs = RUNS.get(server);
        if (runs == null) return;
        long now = server.overworld().getGameTime();
        for (var run : runs.values()) {
            var previous = run.searchContext;
            if (previous == null || now >= run.searchHeartbeat || !previous.maid().isAlive()
                    || previous.maid().level() != previous.level() || previous.maid().isOrderedToSit()
                    || !AgentWorkWalk.highPriorityAllowsYield(previous.maid())
                    || AgentDecisionLoop.isBusy(previous)) continue;
            var ctx = new BackgroundContext(previous.goal(), previous.owner(), previous.maid(), previous.level(), now);
            boolean walking = walking(ctx);
            run.speciesSearch.tick(ctx, walking, false, !walking && !externallyOccupied(ctx));
        }
    }

    private Step deliver(BackgroundContext ctx, Animal animal, AgentAnimalSearch search) {
        UUID id = animal.getUUID();
        if (!safeOwner(ctx)) {
            speciesSearch.clear();
            stopGuide();
            AgentGoalService.pauseLiveWalk(ctx);
            lastProgress = ctx.now();
            return new Step(id, false);
        }
        if (nearOwner(ctx, ctx.maid()) && nearOwner(ctx, animal)) {
            speciesSearch.clear();
            stopGuide();
            AgentGoalService.pauseLiveWalk(ctx);
            return new Step(id, true);
        }
        if (!id.equals(watched) || !animal.blockPosition().equals(lastAnimalFeet)
                || !ctx.maid().blockPosition().equals(lastMaidFeet)) {
            watched = id;
            lastAnimalFeet = animal.blockPosition();
            lastMaidFeet = ctx.maid().blockPosition();
            lastProgress = ctx.now();
        } else if (ctx.now() - lastProgress >= TARGET_IDLE_TICKS) {
            speciesSearch.clear();
            stopGuide();
            AgentGoalService.pauseLiveWalk(ctx);
            search.recordFailure(ctx.level(), ctx.maid(), id, ctx.now());
            return new Step(null, false);
        }
        if (walking(ctx)) return new Step(id, false);
        speciesSearch.clear();
        if (externallyOccupied(ctx)) return new Step(id, false);
        if (guided == animal && animal.getNavigation().getPath() == guidePath && !animal.getNavigation().isDone()) {
            if (ctx.maid().distanceToSqr(animal) <= GUIDE_DISTANCE_SQR && permittedPath(ctx, guidePath)) {
                return new Step(id, false);
            }
            stopGuide();
        }
        if (nearOwner(ctx, animal)) {
            stopGuide();
            moveTowardOwner(ctx, animal);
        } else if (ctx.maid().distanceToSqr(animal) > GUIDE_DISTANCE_SQR || !ctx.maid().hasLineOfSight(animal)) {
            if (!approach(ctx, animal)) {
                search.recordFailure(ctx.level(), ctx.maid(), id, ctx.now());
                return new Step(null, false);
            }
        } else if (nearOwner(ctx, ctx.maid()) || !canGuide(ctx, animal)) {
            guideTowards(ctx, animal);
        } else {
            moveTowardOwner(ctx, animal);
        }
        return new Step(id, false);
    }

    private static boolean usable(BackgroundContext ctx, Animal animal) {
        return animal.level() == ctx.level() && animal.isAlive() && !animal.isBaby()
                && animal.getType().getCategory() == MobCategory.CREATURE
                && animal.canBeLeashed(ctx.owner())
                && ((com.huhutalk.mixin.MobAgentLeashAccess) animal).huhutalk$pendingLeash() == null
                && (!(animal instanceof TamableAnimal pet) || !pet.isOrderedToSit()
                        || safeOwner(ctx) && nearOwner(ctx, animal))
                && !(animal.getTarget() instanceof net.minecraft.world.entity.player.Player)
                && mayGuidePet(ctx.owner().getUUID(), animal)
                && !animal.isPassenger() && !animal.isVehicle() && !AgentNativeGeometry.inLiquid(animal)
                && AgentRanch.permitted(ctx.level(), ctx.owner(), ctx.maid(), animal.blockPosition())
                && !AgentRanchWork.get(ctx.level()).protectedParent(animal.getUUID())
                && !AgentRanchWork.get(ctx.level()).constructionParent(animal.getUUID(), ctx.level().getGameTime());
    }

    private static boolean mayGuidePet(UUID requester, Animal animal) {
        UUID owner = animal instanceof OwnableEntity owned ? owned.getOwnerUUID() : null;
        if (owner != null) return owner.equals(requester);
        if (animal instanceof Fox fox) {
            // Fox trust uses vanilla entity data, independently of the OwnableEntity contract.
            var data = new CompoundTag();
            fox.addAdditionalSaveData(data);
            var trusted = data.getList("Trusted", Tag.TAG_INT_ARRAY);
            if (!trusted.isEmpty()) return trusted.stream().map(NbtUtils::loadUUID).allMatch(requester::equals);
        }
        return !animal.hasCustomName();
    }

    private static boolean canGuide(BackgroundContext ctx, Animal animal) {
        return AgentAnimalAction.inReach(ctx.maid(), animal) && ctx.maid().hasLineOfSight(animal);
    }

    private static boolean safeOwner(BackgroundContext ctx) {
        var owner = ctx.owner();
        var stand = owner.blockPosition();
        double height = AgentScoutObservation.standHeight(ctx.level(), stand);
        return owner.mayBuild() && !AgentNativeGeometry.inLiquid(owner) && !owner.isPassenger()
                && ctx.level().mayInteract(owner, stand) && Math.abs(owner.getY() - height) < .3;
    }

    private static boolean nearOwner(BackgroundContext ctx, Entity entity) {
        return entity.onGround() && !AgentNativeGeometry.inLiquid(entity) && safeStand(ctx, entity.blockPosition())
                && entity.distanceToSqr(ctx.owner()) <= HANDOFF_DISTANCE_SQR
                && ctx.owner().hasLineOfSight(entity);
    }

    private boolean approach(BackgroundContext ctx, Animal animal) {
        return stands(ctx, animal.blockPosition(), 2, ctx.maid().blockPosition()).stream()
                .filter(stand -> AgentAnimalAction.standInReach(stand, animal.position()))
                .anyMatch(stand -> searchWalk(ctx, animal.getType(), stand));
    }

    private static void moveTowardOwner(BackgroundContext ctx, Animal animal) {
        var feet = ctx.maid().blockPosition();
        var owner = ctx.owner().blockPosition();
        if (feet.distSqr(owner) <= 36 && stands(ctx, owner, 2, feet).stream()
                .filter(stand -> stand.distSqr(animal.blockPosition()) <= 36)
                .anyMatch(stand -> walk(ctx, stand))) return;
        for (var stand : localStands(ctx, 3, 5).stream()
                .filter(pos -> pos.distSqr(animal.blockPosition()) <= 36)
                .filter(pos -> AgentScoutObservation.makesProgress(feet, owner, pos))
                .sorted(Comparator.comparingDouble(owner::distSqr)).limit(12).toList()) {
            if (walk(ctx, stand)) return;
        }
    }

    private void guideTowards(BackgroundContext ctx, Animal animal) {
        boolean atHandoff = nearOwner(ctx, ctx.maid());
        var center = atHandoff ? ctx.owner().blockPosition() : ctx.maid().blockPosition();
        var nav = animal.getNavigation();
        for (var stand : stands(ctx, center, 2, animal.blockPosition())) {
            if (stand.equals(ctx.maid().blockPosition()) || stand.equals(ctx.owner().blockPosition())
                    || stand.equals(animal.blockPosition())
                    || !atHandoff && !AgentAnimalAction.standInReach(stand, ctx.maid().position())) continue;
            var path = nav.createPath(stand, 0);
            if (!AgentScoutObservation.endsAt(path, stand) || !permittedPath(ctx, path)) continue;
            stopGuide();
            if (nav.moveTo(path, 1.0)) {
                guided = animal;
                guidePath = nav.getPath();
                return;
            }
        }
    }

    private void stopGuide() {
        if (guided != null && guidePath != null && guided.getNavigation().getPath() == guidePath) {
            guided.getNavigation().stop();
        }
        guided = null;
        guidePath = null;
    }

    private boolean scout(BackgroundContext ctx, EntityType<?> type) {
        surveyed.entrySet().removeIf(entry -> entry.getValue() <= ctx.now());
        var feet = ctx.maid().blockPosition();
        for (var stand : localStands(ctx, 8, 12).stream().filter(pos -> !surveyed.containsKey(pos))
                .filter(pos -> pos.distSqr(ctx.goal().origin().position()) <= 96 * 96).limit(12).toList()) {
            surveyed.put(stand, ctx.now() + 1200);
            if (searchWalk(ctx, type, stand)) return true;
            if (externallyOccupied(ctx)) return true;
        }
        return false;
    }

    private boolean seekSite(BackgroundContext ctx, EntityType<?> type, BlockPos target) {
        var feet = ctx.maid().blockPosition();
        if (feet.distSqr(target) <= AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE
                && searchWalk(ctx, type, target)) return true;
        return localStands(ctx, 4, 8, 12).stream()
                .filter(stand -> AgentScoutObservation.horizontalDistanceSquared(stand, target)
                        < AgentScoutObservation.horizontalDistanceSquared(feet, target))
                .sorted(Comparator.comparingDouble(stand -> AgentScoutObservation.horizontalDistanceSquared(stand, target)))
                .limit(12).anyMatch(stand -> searchWalk(ctx, type, stand));
    }

    private boolean searchWalk(BackgroundContext ctx, EntityType<?> type, BlockPos stand) {
        if (stand.equals(ctx.maid().blockPosition())) return false;
        var result = AgentGoalService.navigateTeamSurfaceSegment(ctx, stand, false);
        if (!result.ok()) return false;
        speciesSearch.begin(ctx, Set.of(type), searchHeartbeat, result.actionId(), null);
        return true;
    }

    private static boolean externallyOccupied(BackgroundContext ctx) {
        return AgentGoalService.externalNavigationBusy(ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id());
    }

    private static List<BlockPos> localStands(BackgroundContext ctx, int... rings) {
        var feet = ctx.maid().blockPosition();
        var candidates = new LinkedHashSet<BlockPos>();
        for (var column : AgentSearchObservation.sampleColumns(feet, rings)) {
            var chunk = ctx.level().getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4);
            if (chunk == null) continue;
            for (int dy : new int[]{0, -1, 1}) candidates.add(column.offset(0, dy, 0));
            candidates.add(column.atY(chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    column.getX() & 15, column.getZ() & 15) + 1));
        }
        return candidates.stream().filter(pos -> safeStand(ctx, pos)).toList();
    }

    private static List<BlockPos> stands(BackgroundContext ctx, BlockPos center, int radius, BlockPos from) {
        var candidates = new ArrayList<BlockPos>();
        for (var stand : BlockPos.withinManhattan(center, radius, 1, radius)) {
            if (!stand.equals(center) && center.distSqr(stand) <= radius * radius + 1 && safeStand(ctx, stand)) {
                candidates.add(stand.immutable());
            }
        }
        candidates.sort(Comparator.comparingDouble(from::distSqr));
        return candidates;
    }

    private static boolean walking(BackgroundContext ctx) {
        return AgentGoalService.hasRunningNavigation(ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id());
    }

    private static boolean walk(BackgroundContext ctx, BlockPos pos) {
        return !pos.equals(ctx.maid().blockPosition())
                && AgentGoalService.navigateTeamSurfaceSegment(ctx, pos, false).ok();
    }

    private static boolean safeStand(BackgroundContext ctx, BlockPos pos) {
        return AgentRanch.permitted(ctx.level(), ctx.owner(), ctx.maid(), pos)
                && AgentScoutObservation.isUsableStand(ctx.level(), pos);
    }

    private static boolean permittedPath(BackgroundContext ctx, Path path) {
        for (int index = path.getNextNodeIndex(); index < path.getNodeCount(); index++) {
            if (!safeStand(ctx, path.getNode(index).asBlockPos())) return false;
        }
        return true;
    }
}
