package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.api.task.IMaidTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.agent.AgentGroupMining;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.GroupActivity.Block;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupActivity.Place;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;

/** Applies committed picnic participation to the optional TLM integration. Server thread only. */
public final class MaidPicnicMovement {
    private static final String ACTIVITY = "HuhuTalkPicnic";
    private static final String MINING = "HuhuTalkGroupMining";
    private static final String EXPEDITION_RESTRICTION = "HuhuTalkGroupMiningRestriction";
    private static final int MIN_DISTANCE_SQUARED = 25;
    private static final int MAX_DISTANCE_SQUARED = 24 * 24;
    private static final int EXPEDITION_RADIUS = 512;
    private record Route(UUID activity, BlockPos target, int renewedAt) {}
    private static final Map<EntityMaid, Route> ROUTES = new WeakHashMap<>();
    private static final Map<EntityMaid, Walk> WALKS = new WeakHashMap<>();
    private static final Map<EntityMaid, MiningTicket> MINING_TICKETS = new WeakHashMap<>();
    private static final TicketType<UUID> MINING_WALK = TicketType.create("huhutalk_mining_walk", UUID::compareTo, 40);
    public static final IMaidTask TASK = new IMaidTask() {
        private final ResourceLocation uid = new ResourceLocation(HuhuTalk.MOD_ID, "picnic");

        @Override public ResourceLocation getUid() { return uid; }
        @Override public ItemStack getIcon() { return Items.BREAD.getDefaultInstance(); }
        @Override public SoundEvent getAmbientSound(EntityMaid maid) { return null; }
        @Override public List<Pair<Integer, BehaviorControl<? super EntityMaid>>> createBrainTasks(EntityMaid maid) {
            return List.of();
        }
        @Override public boolean isHidden(EntityMaid maid) { return true; }
        @Override public boolean enableEating(EntityMaid maid) { return false; }
        @Override public boolean enableLookAndRandomWalk(EntityMaid maid) { return false; }
    };

    private record Walk(WalkTarget target, Path path) {}
    private record MiningTicket(ServerLevel level, ChunkPos chunk, UUID maid) {
        void remove() { level.getChunkSource().removeRegionTicket(MINING_WALK, chunk, 2, maid); }
    }

    private MaidPicnicMovement() {}

    public static Entity find(MinecraftServer server, Scope scope, Original original) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.getEntity(original.entity()) instanceof EntityMaid maid
                    && maid instanceof StableIdProvider identity && scope.maidId().equals(identity.getStableId())
                    && MaidActivityObservation.isEligible(maid)) return maid;
        }
        return null;
    }

    public static boolean matchesOwner(Entity entity, Scope scope) {
        return entity instanceof EntityMaid maid && scope.owner().equals(maid.getOwnerUUID());
    }

    public static boolean canLeave(Entity entity) {
        return entity instanceof EntityMaid maid && maid.canBrainMoving() && maid.getTarget() == null
                && maid.getTask() != TASK && maid.isWithinRestriction();
    }

    public static boolean ownsMovement(EntityMaid maid) {
        return maid.getTask() == TASK && maid.getPersistentData().hasUUID(ACTIVITY)
                && !playerMovement(maid) && !nativeMovement(maid);
    }

    static boolean playerMovement(EntityMaid maid) {
        return maid.isOrderedToSit() || MaidMoveData.hasTarget(maid) || AgentGoalService.hasActiveGoal(maid)
                || AgentGoalService.isFollowingOwner(maid)
                || maid.getPersistentData().hasUUID(ACTIVITY) && maid.getTask() != TASK;
    }

    private static boolean nativeMovement(EntityMaid maid) {
        return !maid.canBrainMoving() || maid.isSleeping() || maid.isPassenger() || maid.isVehicle()
                || maid.isUnderWater() || maid.getSwimManager().isGoingToBreath()
                || maid.getTarget() != null && maid.getTarget().isAlive();
    }

    public static boolean pauseForNativeMovement(Entity entity, UUID id) {
        if (!(entity instanceof EntityMaid maid) || playerMovement(maid) || !nativeMovement(maid)) return false;
        if (marked(maid, id)) {
            clearWalk(maid);
            if (isMining(maid)) keepMiningChunk(maid);
        }
        return true;
    }

    /**
     * Prefer the organizer's known leisure point, then sample nearby loaded ground.
     * The caller checks the same candidates against each potential participant.
     */
    public static List<Place> candidates(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)) return List.of();
        var candidates = new ArrayList<BlockPos>();
        var schedule = maid.getSchedulePos();
        if (level.dimension().location().equals(schedule.getDimension()) && schedule.getIdlePos() != null) {
            candidates.add(schedule.getIdlePos());
        }
        BlockPos start = maid.blockPosition();
        for (int distance : new int[]{8, 12, 6, 16}) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos at = start.relative(direction, distance);
                for (int dy : new int[]{0, 1, -1, 2, -2}) {
                    BlockPos feet = at.offset(0, dy, 0);
                    if (suitable(level, feet)) {
                        candidates.add(feet);
                        break;
                    }
                }
            }
        }
        return candidates.stream().distinct().filter(pos -> suitable(level, pos))
                .map(pos -> new Place(level.dimension().location().toString(),
                        new Block(pos.getX(), pos.getY(), pos.getZ()))).toList();
    }

    private static boolean suitable(ServerLevel level, BlockPos feet) {
        if (!level.hasChunkAt(feet) || level.isOutsideBuildHeight(feet.above())
                || level.isOutsideBuildHeight(feet.below()) || !level.getWorldBorder().isWithinBounds(feet)) return false;
        var ground = level.getBlockState(feet.below());
        return (ground.is(Blocks.GRASS_BLOCK) || ground.is(Blocks.MOSS_BLOCK))
                && level.isEmptyBlock(feet) && level.isEmptyBlock(feet.above()) && level.canSeeSky(feet);
    }

    public static boolean canReach(Entity entity, Place place) {
        if (!(entity instanceof EntityMaid maid) || !local(maid, place)) return false;
        BlockPos target = pos(place.position());
        double distance = maid.blockPosition().distSqr(target);
        if (distance < MIN_DISTANCE_SQUARED || distance > MAX_DISTANCE_SQUARED
                || !maid.isWithinRestriction(target)) return false;
        Path path = maid.getNavigation().createPath(target, 1);
        return path != null && path.canReach();
    }

    public static boolean arrived(Entity entity, Place place) {
        return local(entity, place) && entity.blockPosition().distSqr(pos(place.position())) <= 2;
    }

    public static Place position(Entity entity) {
        return new Place(entity.level().dimension().location().toString(),
                new Block(entity.getBlockX(), entity.getBlockY(), entity.getBlockZ()));
    }

    public static boolean travel(Entity entity, UUID id, Original original, Place destination) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)
                || !level.dimension().location().toString().equals(destination.dimension())
                || !hold(maid, id, original)) return false;
        boolean loaded = local(maid, destination);
        if (loaded) walk(maid, destination);
        renewRoute(maid, id, destination);
        return loaded;
    }

    private static void renewRoute(EntityMaid maid, UUID id, Place destination) {
        BlockPos target = pos(destination.position());
        if (isMining(maid) || maid.blockPosition().distSqr(target) <= 2) {
            ROUTES.remove(maid);
            return;
        }
        ROUTES.put(maid, new Route(id, target, maid.getServer().getTickCount()));
    }

    public static BlockPos walkDestination(EntityMaid maid, int now) {
        Route route = ROUTES.get(maid);
        if (route == null || !routeCurrent(now, route.renewedAt()) || !marked(maid, route.activity())
                || !ownsMovement(maid) || isMining(maid) || maid.blockPosition().distSqr(route.target()) <= 2) return null;
        return route.target();
    }

    static boolean routeCurrent(int now, int renewedAt) {
        int age = now - renewedAt;
        return age >= 0 && age <= 20;
    }

    public static boolean hold(Entity entity, UUID id, Original original) {
        if (!(entity instanceof EntityMaid maid) || !sameMode(maid, original)) return false;
        if (!marked(maid, id)) {
            if (maid.getPersistentData().hasUUID(ACTIVITY) || !canLeave(maid)
                    || !maid.getTask().getUid().toString().equals(original.taskId())) return false;
            maid.getPersistentData().putUUID(ACTIVITY, id);
            maid.setTask(TASK);
            maid.getNavigation().stop();
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getBrain().eraseMemory(MemoryModuleType.PATH);
        }
        return ownsMovement(maid);
    }

    public static boolean holdMining(Entity entity, UUID id, Original original) {
        if (!(entity instanceof EntityMaid maid) || !hold(maid, id, original)) return false;
        ROUTES.remove(maid);
        maid.getPersistentData().putBoolean(MINING, true);
        keepMiningChunk(maid);
        return true;
    }

    public static boolean holdExpedition(Entity entity, UUID id, Original original) {
        if (!(entity instanceof EntityMaid maid) || !holdMining(maid, id, original)) return false;
        if (original.restriction() != null && original.restrictionRadius() < EXPEDITION_RADIUS
                && maid.getRestrictRadius() == original.restrictionRadius()) {
            maid.getPersistentData().putUUID(EXPEDITION_RESTRICTION, id);
            maid.restrictTo(pos(original.restriction()), EXPEDITION_RADIUS);
        }
        return true;
    }

    public static boolean isMining(Entity entity) {
        return pendingActivity(entity) != null && entity.getPersistentData().getBoolean(MINING);
    }

    public static boolean canWalkTo(Entity entity, Place place) {
        if (!(entity instanceof EntityMaid maid) || !local(maid, place)) return false;
        var target = pos(place.position());
        return maid.isWithinRestriction(target) && (arrived(maid, place)
                || AgentGroupMining.walkable(maid, target));
    }

    public static boolean atRendezvous(Entity entity, Place place) {
        return entity instanceof EntityMaid maid && local(maid, place) && maid.onGround()
                && arrived(maid, place) && AgentGroupMining.rendezvousStand(maid, maid.blockPosition());
    }

    public static String rendezvousRejection(Entity entity, Place place) {
        if (!(entity instanceof EntityMaid maid) || !local(maid, place)) return "different_dimension";
        var target = pos(place.position());
        if (!maid.isWithinRestriction(target)) return "outside_home";
        if (!AgentGroupMining.rendezvousStand(maid, target)) return "unsafe_or_protected_stand";
        if (!atRendezvous(maid, place) && AgentGroupMining.rendezvousPath(maid, target) == null) {
            return "no_safe_path";
        }
        return null;
    }

    public static void walkToRendezvous(Entity entity, UUID id, Place place) {
        walkToRendezvous(entity, id, place, false);
    }

    public static boolean walkToHandoff(Entity entity, UUID id, Place place) {
        return isMining(entity) && walkToRendezvous(entity, id, place, true);
    }

    private static boolean walkToRendezvous(Entity entity, UUID id, Place place, boolean exact) {
        if (!(entity instanceof EntityMaid maid) || !local(maid, place) || !marked(maid, id)
                || !ownsMovement(maid)) return false;
        var target = pos(place.position());
        if (exact ? maid.onGround() && maid.blockPosition().equals(target)
                && AgentGroupMining.rendezvousStand(maid, target) : atRendezvous(maid, place)) {
            clearWalk(maid);
            return true;
        }
        var previous = WALKS.get(maid);
        var navigation = maid.getNavigation();
        var current = navigation.getPath();
        boolean sameLeg = previous != null && previous.target() == null && current != null
                && current.getTarget().equals(target) && (!exact || current == previous.path());
        if (maid.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)
                || (current != null && !current.isDone() && !sameLeg)) return false;
        if (sameLeg && current != previous.path()) WALKS.put(maid, new Walk(null, current));
        if (exact && sameLeg && !current.isDone()) return true;
        var path = AgentGroupMining.rendezvousPath(maid, target);
        if (path == null) {
            clearWalk(maid);
        } else if (path != current && navigation.moveTo(path, 0.65)) {
            WALKS.put(maid, new Walk(null, navigation.getPath()));
            return true;
        }
        return false;
    }

    public static boolean followTrail(Entity entity, UUID id, Original original, Place destination) {
        if (!(entity instanceof EntityMaid maid) || !local(maid, destination) || !hold(maid, id, original)) return false;
        if (isMining(maid)) keepMiningChunk(maid);
        return walk(maid, destination);
    }

    public static boolean followingMiningLeg(Entity entity, UUID id) {
        if (!(entity instanceof EntityMaid maid) || !marked(maid, id) || !isMining(maid)) return false;
        var walk = WALKS.get(maid);
        var path = maid.getNavigation().getPath();
        if (walk == null || path == null || path.isDone() || !path.canReach()) return false;
        var target = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        if (walk.target() == null) return target == null && path == walk.path();
        return target == walk.target()
                && path.getTarget().equals(walk.target().getTarget().currentBlockPosition());
    }

    private static void keepMiningChunk(EntityMaid maid) {
        if (!(maid.level() instanceof ServerLevel level)) return;
        var ticket = new MiningTicket(level, maid.chunkPosition(), maid.getUUID());
        var previous = MINING_TICKETS.put(maid, ticket);
        if (previous != null && !previous.equals(ticket)) previous.remove();
        level.getChunkSource().addRegionTicket(MINING_WALK, ticket.chunk(), 2, ticket.maid());
    }

    public static void stopMining(MinecraftServer server) {
        MINING_TICKETS.values().removeIf(ticket -> {
            if (ticket.level().getServer() != server) return false;
            ticket.remove();
            return true;
        });
    }

    public static boolean hasNewPriority(Entity entity, UUID id, Original original) {
        return entity instanceof EntityMaid maid && (!sameMode(maid, original)
                || (marked(maid, id) ? playerMovement(maid)
                : !maid.getTask().getUid().toString().equals(original.taskId())));
    }

    private static boolean sameMode(EntityMaid maid, Original original) {
        var current = MaidActivityObservation.observeGroupActivity(maid);
        boolean suspended = restrictionSuspended(maid, original);
        return current.homeMode() == original.homeMode() && current.sitting() == original.sitting()
                && current.followingOwner() == original.followingOwner()
                && (original.scheduleMode() == null || original.scheduleMode().equals(current.scheduleMode()))
                && Objects.equals(current.restriction(), original.restriction())
                && (suspended || current.restrictionRadius() == original.restrictionRadius())
                && Objects.equals(current.work(), original.work()) && Objects.equals(current.idle(), original.idle())
                && Objects.equals(current.sleep(), original.sleep());
    }

    private static boolean restrictionSuspended(EntityMaid maid, Original original) {
        var data = maid.getPersistentData();
        return data.hasUUID(EXPEDITION_RESTRICTION) && marked(maid, data.getUUID(EXPEDITION_RESTRICTION))
                && original.restriction() != null && maid.hasRestriction()
                && maid.getRestrictCenter().equals(pos(original.restriction())) && maid.getRestrictRadius() == EXPEDITION_RADIUS;
    }

    public static UUID pendingActivity(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !maid.getPersistentData().hasUUID(ACTIVITY)) return null;
        return maid.getPersistentData().getUUID(ACTIVITY);
    }

    /** Keep the activity task until navigation actually reaches the start, or a newer instruction takes over. */
    public static GroupActivity.Participation release(Entity entity, UUID id, Original original, boolean mayReturn) {
        if (!(entity instanceof EntityMaid maid)) return GroupActivity.Participation.RELEASED;
        if (!marked(maid, id)) {
            Route route = ROUTES.get(maid);
            if (route != null && id.equals(route.activity())) ROUTES.remove(maid);
            return mayReturn && arrived(maid, original.position()) && sameMode(maid, original)
                    && maid.getTask().getUid().toString().equals(original.taskId())
                    ? GroupActivity.Participation.RESTORED : GroupActivity.Participation.RELEASED;
        }
        if (mayReturn && sameMode(maid, original) && pauseForNativeMovement(maid, id)) {
            return GroupActivity.Participation.RETURNING;
        }
        boolean returning = mayReturn && ownsMovement(maid) && sameMode(maid, original)
                && position(maid).dimension().equals(original.position().dimension());
        if (returning && (!arrived(maid, original.position()) || (isMining(maid) && !maid.onGround()))) {
            if (isMining(maid)) {
                keepMiningChunk(maid);
                if (maid.onGround() && !followingMiningLeg(maid, id) && canWalkTo(maid, original.position())) {
                    walk(maid, original.position());
                }
            } else {
                if (local(maid, original.position())) walk(maid, original.position());
                renewRoute(maid, id, original.position());
            }
            return GroupActivity.Participation.RETURNING;
        }
        clearWalk(maid);
        if (maid.getTask() == TASK) {
            var task = TaskManager.findTask(new ResourceLocation(original.taskId()));
            // A task provider can be unavailable during a later load. Retain the original for a retry.
            if (task.isEmpty()) return GroupActivity.Participation.RETURNING;
            var newerWalk = returning ? null : maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
            maid.setTask(task.get());
            if (newerWalk != null) maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, newerWalk);
        }
        if (restrictionSuspended(maid, original) && sameMode(maid, original) && !MaidMoveData.hasTarget(maid)) {
            maid.restrictTo(pos(original.restriction()), (int) original.restrictionRadius());
        }
        maid.getPersistentData().remove(EXPEDITION_RESTRICTION);
        maid.getPersistentData().remove(ACTIVITY);
        maid.getPersistentData().remove(MINING);
        var ticket = MINING_TICKETS.remove(maid);
        if (ticket != null) ticket.remove();
        return returning ? GroupActivity.Participation.RESTORED : GroupActivity.Participation.RELEASED;
    }

    private static boolean walk(EntityMaid maid, Place destination) {
        BlockPos target = pos(destination.position());
        if (!maid.isWithinRestriction(target)) return false;
        if (arrived(maid, destination)) {
            clearWalk(maid);
            return true;
        }
        Walk previous = WALKS.get(maid);
        WalkTarget current = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        Path path = maid.getNavigation().getPath();
        if (previous != null && current != null && current == previous.target()
                && target.equals(current.getTarget().currentBlockPosition())) {
            if (path != null && target.equals(path.getTarget())) WALKS.put(maid, new Walk(current, path));
            return true;
        }
        // Another behavior (e.g. breathing or panic) owns the current walk.
        if (current != null && (previous == null || previous.target() != current)) return false;
        if (isMining(maid) && path != null && !path.isDone() && current == null) return false;
        // Clear only the path owned by the completed/replaced leg before assigning another one.
        if (previous != null) clearWalk(maid);
        var walk = new WalkTarget(target, 0.65f, isMining(maid) ? 0 : 1);
        maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, walk);
        WALKS.put(maid, new Walk(walk, null));
        return true;
    }

    private static void clearWalk(EntityMaid maid) {
        ROUTES.remove(maid);
        Walk walk = WALKS.remove(maid);
        if (walk == null) return;
        if (walk.target() == null) {
            if (maid.getNavigation().getPath() == walk.path()) maid.getNavigation().stop();
            return;
        }
        if (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == walk.target()) {
            var brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
            var navigationPath = maid.getNavigation().getPath();
            var ownedPath = walk.path();
            if (isMining(maid) && brainPath != null && brainPath == navigationPath
                    && brainPath.getTarget().equals(walk.target().getTarget().currentBlockPosition())) {
                ownedPath = brainPath;
            }
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            if (brainPath != null && brainPath == ownedPath) {
                maid.getBrain().eraseMemory(MemoryModuleType.PATH);
            }
            if (ownedPath != null && navigationPath == ownedPath) maid.getNavigation().stop();
        }
    }

    private static boolean marked(EntityMaid maid, UUID id) {
        var data = maid.getPersistentData();
        return data.hasUUID(ACTIVITY) && id.equals(data.getUUID(ACTIVITY));
    }

    private static boolean local(Entity entity, Place place) {
        return entity.level() instanceof ServerLevel level && level.dimension().location().toString().equals(place.dimension())
                && level.hasChunkAt(pos(place.position()));
    }

    private static BlockPos pos(Block block) {
        return new BlockPos(block.x(), block.y(), block.z());
    }
}
