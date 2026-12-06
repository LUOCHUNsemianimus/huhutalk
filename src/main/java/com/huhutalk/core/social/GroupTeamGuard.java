package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.core.social.GroupTeamLedger.Order;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.monster.Enemy;

import java.util.Comparator;

final class GroupTeamGuard {
    private static final String KEY = "huhutalk_team_guard";
    private static final int LEASE_TICKS = 15;

    static boolean owns(EntityMaid maid, Order order) {
        var token = maid.getPersistentData().getCompound(KEY);
        return token.getString("order").equals(order.id.toString())
                && token.getString("mode").equals(maid.getTask().getUid().toString());
    }

    static boolean advance(Order order, ServerPlayer owner, GroupTeamRoles.Capability guard, EntityMaid protectedMaid) {
        var maid = guard.maid();
        var data = maid.getPersistentData();
        var token = data.getCompound(KEY);
        boolean renewing = owns(maid, order);
        if (!renewing && data.contains(KEY)) return false;

        var task = guard.guardTask();
        if (task == null || renewing && task != maid.getTask() || !guard.equip(task)) return false;
        if (!renewing) {
            token.putString("order", order.id.toString());
            token.putString("mode", task.getUid().toString());
            token.putString("previous", maid.getTask().getUid().toString());
            maid.setTask(task);
        }
        token.putLong("until", owner.getServer().overworld().getGameTime() + LEASE_TICKS);
        data.put(KEY, token);

        LivingEntity escort = protectedMaid == null ? owner : protectedMaid;
        var brain = maid.getBrain();
        var threat = nearbyThreat(owner, maid, escort);
        if (threat != null) {
            brain.setMemory(MemoryModuleType.ATTACK_TARGET, threat);
        } else if (maid.distanceToSqr(escort) > 25 && maid.getTarget() == null) {
            brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(new EntityTracker(escort, false), 0.65f, 3));
        }
        return true;
    }

    static Mob nearbyThreat(ServerPlayer owner, EntityMaid maid, LivingEntity escort) {
        return maid.level().getEntitiesOfClass(Mob.class, escort.getBoundingBox().inflate(8),
                        mob -> mob instanceof Enemy && mob.isAlive() && maid.canAttack(mob)
                                && maid.hasLineOfSight(mob) && maid.distanceToSqr(mob) <= 144
                                && maid.isWithinRestriction(mob.blockPosition())
                                && owner.serverLevel().mayInteract(owner, mob.blockPosition())).stream()
                .min(Comparator.<Mob>comparingInt(mob -> mob.getTarget() == escort ? 0 : 1)
                        .thenComparingDouble(escort::distanceToSqr)).orElse(null);
    }

    static void release(Order order, EntityMaid maid) {
        if (owns(maid, order)) restore(maid);
    }

    static void reconcile(EntityMaid maid) {
        if (!(maid.level() instanceof ServerLevel level) || !maid.getPersistentData().contains(KEY)) return;
        var token = maid.getPersistentData().getCompound(KEY);
        if (!token.getString("mode").equals(maid.getTask().getUid().toString())) {
            maid.getPersistentData().remove(KEY);
        } else if (token.getLong("until") <= level.getServer().overworld().getGameTime()
                || !new GroupTeamRoles.Capability(maid, null).protectedForCombat()) {
            restore(maid);
        }
    }

    private static void restore(EntityMaid maid) {
        var data = maid.getPersistentData();
        var previous = ResourceLocation.tryParse(data.getCompound(KEY).getString("previous"));
        data.remove(KEY);
        var task = previous == null ? TaskManager.getIdleTask()
                : TaskManager.findTask(previous).orElseGet(TaskManager::getIdleTask);
        var brain = maid.getBrain();
        brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
        brain.eraseMemory(MemoryModuleType.WALK_TARGET);
        brain.eraseMemory(MemoryModuleType.PATH);
        maid.getNavigation().stop();
        maid.setTask(task);
    }

    private GroupTeamGuard() {}
}
