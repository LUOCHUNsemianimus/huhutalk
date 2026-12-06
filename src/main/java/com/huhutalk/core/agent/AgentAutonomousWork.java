package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.api.event.MaidTickEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;

/** Persistent data is only a restoration token, never authority to start a goal. */
public final class AgentAutonomousWork {
    private static final String KEY = "huhutalk_autonomous_work";
    private AgentAutonomousWork() { }

    static void enter(EntityMaid maid, AgentGoal goal) {
        reconcile(maid);
        CompoundTag data = new CompoundTag();
        data.putString("goal", goal.id());
        CompoundTag persistent = maid.getPersistentData();
        String previous = maid.getTask() == TaskAutonomousWork.INSTANCE && persistent.contains(KEY)
                ? persistent.getCompound(KEY).getString("previous") : maid.getTask().getUid().toString();
        data.putString("previous", previous);
        maid.getPersistentData().put(KEY, data);
        maid.setTask(TaskAutonomousWork.INSTANCE);
    }

    public static void onMaidTick(MaidTickEvent event) {
        EntityMaid maid = event.getMaid();
        if (maid.level() instanceof ServerLevel) {
            AgentNativeFishing.tick(maid);
            AgentNativeHunt.beforeMaidTick(maid);
            reconcile(maid);
            com.huhutalk.core.social.GroupTeamDelegation.reconcileGuard(maid);
        }
    }

    static ResourceLocation previousMode(EntityMaid maid) {
        return ResourceLocation.tryParse(maid.getPersistentData().getCompound(KEY).getString("previous"));
    }

    static boolean hasActivePath(EntityMaid maid) {
        return maid.getBrain().getMemory(MemoryModuleType.PATH).filter(path -> !path.isDone()).isPresent()
                || maid.getNavigation().getPath() != null && !maid.getNavigation().isDone();
    }

    static boolean ownsTask(EntityMaid maid, AgentGoal goal) {
        return goal.id().equals(maid.getPersistentData().getCompound(KEY).getString("goal"))
                && (maid.getTask() == TaskAutonomousWork.INSTANCE || AgentNativeFishing.ownsTask(maid, goal.id()) || AgentNativeHunt.ownsTask(maid, goal.id()));
    }

    static void reconcile(EntityMaid maid) {
        if (!(maid.level() instanceof ServerLevel level)) return;
        CompoundTag persistent = maid.getPersistentData();
        if (!persistent.contains(KEY)) {
            if (maid.getTask() == TaskAutonomousWork.INSTANCE) maid.setTask(TaskManager.getIdleTask());
            return;
        }
        CompoundTag token = persistent.getCompound(KEY);
        if (AgentNativeFishing.ownsTask(maid, token.getString("goal"))
                || AgentNativeHunt.ownsTask(maid, token.getString("goal"))) return;
        if (maid.getTask() != TaskAutonomousWork.INSTANCE) {
            persistent.remove(KEY);
            return;
        }
        AgentGoal goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
        if (goal != null && ownsTask(maid, goal)
                && AgentGoalService.keepsIronReturnTask(level.getServer(), goal, maid)) return;
        if (AgentGoalService.isTeamGoal(goal) && ownsTask(maid, goal) && !goal.status().terminal()
                && com.huhutalk.core.social.GroupTeamDelegation.hasAssignment(level.getServer(), goal.id(), maid.getUUID())) return;
        if (goal != null && token.getString("goal").equals(goal.id()) && !goal.status().terminal()
                && AgentGoalService.invalidReasonForTick(goal, maid, level.getServer(), level.getServer().overworld().getGameTime()) == null) return;
        if (hasActivePath(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                && !AgentNavigation.isFollowingOwner(maid)) return;
        String previous = token.getString("previous");
        persistent.remove(KEY);
        ResourceLocation uid = ResourceLocation.tryParse(previous);
        if (uid == null || uid.equals(TaskAutonomousWork.UID)) {
            maid.setTask(TaskManager.getIdleTask());
        } else {
            TaskManager.findTask(uid).ifPresentOrElse(maid::setTask, () -> maid.setTask(TaskManager.getIdleTask()));
        }
    }
}
