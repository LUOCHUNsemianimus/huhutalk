package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.api.task.IMaidTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.AgentGoalService;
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
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
    private static final int MIN_DISTANCE_SQUARED = 25;
    private static final int MAX_DISTANCE_SQUARED = 24 * 24;
    private static final Map<EntityMaid, Walk> WALKS = new WeakHashMap<>();
    public static final IMaidTask TASK = new IMaidTask() {
        private final ResourceLocation uid = ResourceLocation.fromNamespaceAndPath(HuhuTalk.MOD_ID, "picnic");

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

    private MaidPicnicMovement() {}

    public static Entity find(MinecraftServer server, Scope scope, Original original) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.getEntity(original.entity()) instanceof EntityMaid maid
                    && maid instanceof StableIdProvider identity && scope.maidId().equals(identity.getStableId())
                    && MaidSpacePublishing.isEligible(maid)) return maid;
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
                && maid.canBrainMoving() && maid.getTarget() == null && !MaidMoveData.hasTarget(maid)
                && !AgentGoalService.hasActiveGoal(maid) && !AgentGoalService.isFollowingOwner(maid);
    }

    static boolean interrupted(EntityMaid maid) {
        return maid.getPersistentData().hasUUID(ACTIVITY) && !ownsMovement(maid);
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
        if (!(entity instanceof EntityMaid maid) || !local(maid, destination) || !sameMode(maid, original)) return false;
        if (!marked(maid, id)) {
            if (maid.getPersistentData().hasUUID(ACTIVITY) || !canLeave(maid)
                    || !maid.getTask().getUid().toString().equals(original.taskId())) return false;
            maid.getPersistentData().putUUID(ACTIVITY, id);
            maid.setTask(TASK);
            maid.getNavigation().stop();
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getBrain().eraseMemory(MemoryModuleType.PATH);
        }
        if (!ownsMovement(maid)) return false;
        walk(maid, destination);
        return true;
    }

    public static boolean hasNewPriority(Entity entity, UUID id, Original original) {
        return entity instanceof EntityMaid maid && (!sameMode(maid, original)
                || (marked(maid, id) ? !ownsMovement(maid)
                : !maid.getTask().getUid().toString().equals(original.taskId())));
    }

    private static boolean sameMode(EntityMaid maid, Original original) {
        var current = MaidSpacePublishing.observeGroupActivity(maid);
        return current.homeMode() == original.homeMode() && current.sitting() == original.sitting()
                && current.followingOwner() == original.followingOwner()
                && (original.scheduleMode() == null || original.scheduleMode().equals(current.scheduleMode()))
                && Objects.equals(current.restriction(), original.restriction())
                && current.restrictionRadius() == original.restrictionRadius()
                && Objects.equals(current.work(), original.work()) && Objects.equals(current.idle(), original.idle())
                && Objects.equals(current.sleep(), original.sleep());
    }

    public static UUID pendingActivity(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !maid.getPersistentData().hasUUID(ACTIVITY)) return null;
        return maid.getPersistentData().getUUID(ACTIVITY);
    }

    /** Keep the activity task until navigation actually reaches the start, or a newer instruction takes over. */
    public static GroupActivity.Participation release(Entity entity, UUID id, Original original, boolean mayReturn) {
        if (!(entity instanceof EntityMaid maid)) return GroupActivity.Participation.RELEASED;
        if (!marked(maid, id)) {
            return mayReturn && arrived(maid, original.position()) && sameMode(maid, original)
                    && maid.getTask().getUid().toString().equals(original.taskId())
                    ? GroupActivity.Participation.RESTORED : GroupActivity.Participation.RELEASED;
        }
        boolean returning = mayReturn && ownsMovement(maid) && sameMode(maid, original)
                && position(maid).dimension().equals(original.position().dimension());
        if (returning && !arrived(maid, original.position())) {
            if (local(maid, original.position())) walk(maid, original.position());
            return GroupActivity.Participation.RETURNING;
        }
        clearWalk(maid);
        if (maid.getTask() == TASK) {
            var task = TaskManager.findTask(ResourceLocation.parse(original.taskId()));
            // A task provider can be unavailable during a later load. Retain the original for a retry.
            if (task.isEmpty()) return GroupActivity.Participation.RETURNING;
            var newerWalk = returning ? null : maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
            maid.setTask(task.get());
            if (newerWalk != null) maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, newerWalk);
        }
        maid.getPersistentData().remove(ACTIVITY);
        return returning ? GroupActivity.Participation.RESTORED : GroupActivity.Participation.RELEASED;
    }

    private static void walk(EntityMaid maid, Place destination) {
        BlockPos target = pos(destination.position());
        if (arrived(maid, destination) || !maid.isWithinRestriction(target)) {
            clearWalk(maid);
            return;
        }
        Walk previous = WALKS.get(maid);
        WalkTarget current = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        Path path = maid.getNavigation().getPath();
        if (previous != null && current == previous.target() && target.equals(current.getTarget().currentBlockPosition())) {
            if (path != null && target.equals(path.getTarget())) WALKS.put(maid, new Walk(current, path));
            return;
        }
        // Another behavior (e.g. breathing or panic) owns the current walk.
        if (current != null && (previous == null || previous.target() != current)) return;
        var walk = new WalkTarget(target, 0.65f, 1);
        maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, walk);
        WALKS.put(maid, new Walk(walk, null));
    }

    private static void clearWalk(EntityMaid maid) {
        Walk walk = WALKS.remove(maid);
        if (walk == null) return;
        if (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == walk.target()) {
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            if (maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == walk.path()) {
                maid.getBrain().eraseMemory(MemoryModuleType.PATH);
            }
            if (walk.path() != null && maid.getNavigation().getPath() == walk.path()) maid.getNavigation().stop();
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
