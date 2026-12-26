package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.move.TaskMoveTo;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraftforge.items.IItemHandler;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidStorageTasks.Target;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.server.level.ServerLevel;
import com.huhutalk.core.social.MaidLifeProfile.Company;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidLifeProfile.Situation;
import com.huhutalk.core.social.MaidLifeProfile.Terrain;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.schedule.Activity;

/** Server-side evidence from a maid already authorized by the caller. */
public record MaidActivityObservation(String taskId, boolean workTask, Schedule schedule,
                                      boolean sitting, boolean followingOwner, boolean moveOrdered, boolean busy) {
    private static final int HOME_RADIUS = 32;
    private static final int COMPANY_RADIUS = 8;

    public enum Schedule { WORK, REST, OTHER }

    public static MaidActivityObservation observe(MinecraftServer server, Member speaker, Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected a maid entity");
        var task = maid.getTask();
        var taskId = task == null ? null : task.getUid();
        var owner = maid.getOwner();
        boolean following = owner != null && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                .map(target -> target.getTarget() instanceof EntityTracker tracker && tracker.getEntity() == owner)
                .orElse(false);
        boolean workTask = taskId != null && task != TaskMoveTo.INSTANCE
                && !taskId.equals(TaskManager.getIdleTask().getUid());
        return new MaidActivityObservation(taskId == null ? null : taskId.toString(), workTask,
                scheduleOf(maid.getScheduleDetail()), maid.isOrderedToSit(), following, MaidMoveData.hasTarget(maid),
                MaidGroupChatMembers.busy(server, speaker, maid));
    }

    private static Schedule scheduleOf(Activity activity) {
        if (activity == Activity.WORK) return Schedule.WORK;
        if (activity == Activity.REST) return Schedule.REST;
        return Schedule.OTHER;
    }

    public static boolean isEligible(Entity entity) {
        return entity instanceof EntityMaid maid && maid.isAlive() && !maid.isRemoved()
                && maid.getOwnerUUID() != null && maid.level() instanceof ServerLevel level
                && level.getEntity(maid.getUUID()) == maid;
    }

    public static GroupActivity.Original observeGroupActivity(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var task = maid.getTask();
        boolean following = AgentGoalService.isFollowingOwner(maid);
        var priority = GroupActivity.Priority.FREE;
        if (MaidPicnicMovement.playerMovement(maid)) {
            priority = GroupActivity.Priority.PLAYER;
        } else if (task != null && task != MaidPicnicMovement.TASK && !task.getUid().equals(TaskManager.getIdleTask().getUid())) {
            priority = GroupActivity.Priority.WORK;
        }
        var schedule = maid.getSchedulePos();
        var position = new GroupActivity.Place(maid.level().dimension().location().toString(), activityBlock(maid.blockPosition()));
        return new GroupActivity.Original(maid.getUUID(), position, task == null ? "" : task.getUid().toString(),
                maid.getScheduleDetail().toString(), maid.isHomeModeEnable(), maid.isOrderedToSit(), following,
                maid.hasRestriction() ? activityBlock(maid.getRestrictCenter()) : null, maid.getRestrictRadius(),
                activityBlock(schedule.getWorkPos()), activityBlock(schedule.getIdlePos()), activityBlock(schedule.getSleepPos()),
                priority, maid.getSchedule().name());
    }

    private static GroupActivity.Block activityBlock(BlockPos position) {
        return position == null ? null : new GroupActivity.Block(position.getX(), position.getY(), position.getZ());
    }


    /** The current TLM home and HuhuTalk move state establish a sampled stay near home. */
    public static String observedHome(Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !maid.isHomeModeEnable() || !maid.hasRestriction()
                || MaidMoveData.hasTarget(maid) || maid.isPassenger() || !maid.isWithinRestriction()
                || maid.getRestrictCenter().distSqr(maid.blockPosition()) > HOME_RADIUS * HOME_RADIUS) return null;
        return maid.level().dimension().location() + "/" + maid.getRestrictCenter().asLong();
    }

    public static boolean isOutsideObservedHome(Entity maid, String homeKey) {
        int separator = homeKey.lastIndexOf('/');
        if (separator < 0) return false;
        if (!maid.level().dimension().location().toString().equals(homeKey.substring(0, separator))) return true;
        BlockPos center = BlockPos.of(Long.parseLong(homeKey.substring(separator + 1)));
        return center.distSqr(maid.blockPosition()) > HOME_RADIUS * HOME_RADIUS;
    }

    public static Sample observeLife(Entity entity, ServerPlayer owner) {
        return observeLife(entity, owner, observeEnvironment(entity));
    }

    public static Situation observeEnvironment(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var biome = maid.level().getBiome(maid.blockPosition()).unwrapKey()
                .map(key -> key.location().toString()).orElse(null);
        return new Situation(Company.UNKNOWN, nearbyTerrain(maid), biome);
    }

    public static Sample observeLife(Entity entity, ServerPlayer owner, Situation environment) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        var task = maid.getTask();
        boolean availableOwner = owner != null && owner.isAlive() && !owner.isSpectator() && maid.isOwnedBy(owner);
        boolean nearby = availableOwner && owner.level() == maid.level()
                && owner.distanceToSqr(maid) <= HOME_RADIUS * HOME_RADIUS;
        boolean agentActive = AgentGoalService.hasActiveGoal(maid);
        boolean followingPath = AgentGoalService.isFollowingOwner(maid);
        // TLM clears its owner walk target within follow range. Non-home movable maids still intend to follow.
        boolean following = nearby && !maid.isHomeModeEnable() && maid.canBrainMoving()
                && !MaidMoveData.hasTarget(maid) && (followingPath || (!agentActive && maid.getTarget() == null
                        && task != MaidPicnicMovement.TASK));
        var company = following ? Company.FOLLOWING_OWNER : nearby ? Company.OWNER_NEARBY : localCompany(maid);
        return new Sample(maid.isHomeModeEnable(), observedHome(maid), following,
                task == null ? null : task.getUid().toString(), maid.getScheduleDetail() == Activity.WORK,
                agentActive, nearby, new Situation(company, environment.terrain(), environment.biome()));
    }

    public static boolean hasWorkTask(Sample sample) {
        return sample.taskId() != null && !TaskManager.getIdleTask().getUid().toString().equals(sample.taskId());
    }

    public static Inventory observeInventory(Entity entity, long now) {
        if (!(entity instanceof EntityMaid maid)) throw new IllegalArgumentException("Expected maid");
        IItemHandler inventory = maid.getAvailableInv(false);
        var counts = new TreeMap<String, Long>();
        int occupied = 0;
        int slots = inventory.getSlots();
        for (int slot = 0; slot < slots; slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (stack.isEmpty()) continue;
            occupied++;
            var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(itemId, (long) stack.getCount(), Long::sum);
        }
        return new Inventory(now, occupied, slots,
                counts.entrySet().stream().map(entry -> new ItemCount(entry.getKey(), entry.getValue())).toList());
    }

    public static void recordStorageTransfer(EntityMaid maid, ServerLevel level, UUID owner, BlockPos pos,
                                             Map<String, Transfer> transfers) {
        if (!(maid instanceof StableIdProvider identity)) return;
        var target = new Target(level.dimension().location().toString(), pos.getX(), pos.getY(), pos.getZ());
        SpaceService.recordStorageTransfer(level, maid, owner, identity.getStableId(), target, transfers);
    }

    public static void recordHarvest(EntityMaid maid, ServerLevel level, UUID owner, Inventory before) {
        if (!(maid instanceof StableIdProvider identity) || !isEligible(maid)) return;
        var previous = new TreeMap<String, Long>();
        before.items().forEach(item -> previous.put(item.itemId(), item.count()));
        var outputs = observeInventory(maid, level.getGameTime()).items().stream()
                .filter(item -> item.count() > previous.getOrDefault(item.itemId(), 0L))
                .map(item -> new ItemCount(item.itemId(), item.count() - previous.getOrDefault(item.itemId(), 0L)))
                .toList();
        if (!outputs.isEmpty()) {
            SpaceService.recordMaidWorkOutput(level, maid.getUUID(), owner, identity.getStableId(),
                    Kind.HARVEST_OUTPUT, UUID.randomUUID().toString(), outputs);
        }
    }

    private static Company localCompany(EntityMaid maid) {
        var level = maid.level();
        double radiusSquared = COMPANY_RADIUS * COMPANY_RADIUS;
        boolean otherPlayer = level.players().stream().anyMatch(player -> player.isAlive() && !player.isSpectator()
                && player.distanceToSqr(maid) <= radiusSquared);
        if (otherPlayer || !level.getEntitiesOfClass(EntityMaid.class, maid.getBoundingBox().inflate(COMPANY_RADIUS),
                other -> other != maid && other.isAlive() && other.distanceToSqr(maid) <= radiusSquared).isEmpty()) {
            return Company.OTHER_COMPANY;
        }
        BlockPos center = maid.blockPosition();
        return level.hasChunksAt(center.offset(-COMPANY_RADIUS, 0, -COMPANY_RADIUS),
                center.offset(COMPANY_RADIUS, 0, COMPANY_RADIUS)) ? Company.ALONE_LOCALLY : Company.UNKNOWN;
    }

    private static Terrain nearbyTerrain(EntityMaid maid) {
        BlockPos center = maid.blockPosition();
        var min = center.offset(-3, -2, -3);
        var max = center.offset(3, 0, 3);
        if (!maid.level().hasChunksAt(min, max)) return Terrain.UNKNOWN;
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            if (maid.level().getBlockState(pos).is(Blocks.FARMLAND)) return Terrain.FARMLAND_NEARBY;
        }
        return Terrain.NO_FARMLAND_OBSERVED;
    }

}
