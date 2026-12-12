package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 单铁锭委托期间“工作行走目标”的实现隔离。
 *
 * <p>普通 JUnit 不能在没有 access transformer 的情况下链接 TLM 的 {@link EntityMaid}；
 * 因此依赖该游戏实体的字节码只放在本类，不进入 {@link AgentGoalService} 的类验证路径。
 * 纯静态工具方法仍由 {@code AgentGoalService} 提供；只有实际服务端游戏路径才会加载
 * 本类。公开入口 {@link AgentGoalService#shouldYieldFollowOwner(EntityMaid)} 与 Mixin
 * 注入点保持不变。</p>
 *
 * <p>这里只读写女仆原生 {@code WALK_TARGET}，不迁移家点、不传送、不加载区块。保存的
 * 上一个跟随目标只在仍追踪当前主人时才恢复；危险/召回/目标收尾时立即释放本目标并让
 * 原生行为重新评估。</p>
 */
final class AgentWorkWalk {

    /** 每服务器、每女仆一次首铁让路期间保存的工作目标；停服清空。 */
    private static final Map<MinecraftServer, Map<UUID, Entry>> SERVERS = new WeakHashMap<>();

    private AgentWorkWalk() {
    }

    /** Mixin 的唯一查询入口实现：当前是否允许普通跟随为单铁锭委托让路。 */
    static boolean shouldYieldFollowOwner(EntityMaid maid) {
        if (maid == null || !(maid.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return false;
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return false;
        }
        AgentGoal goal = AgentGoalService.goalFor(server, maid.getUUID());
        if (AgentGoalService.scaffoldActive(server, maid.getUUID(), goal)) {
            return highPriorityAllowsYield(maid);
        }
        return workYieldActive(server, goal, maid);
    }

    /**
     * 当前委托是否属于允许普通跟随/闲逛暂时让路的范围。只认服务端已冻结、仍有效、
     * 尚未被取消/阻塞/完成/过期/卸载的“单个铁锭”契约，并保留呼吸救援、游泳、坐下、
     * 骑乘、守家召回和主动攻击等高优先级行为。这里不写世界，只读现有状态。
     */
    static boolean workYieldActive(MinecraftServer server, AgentGoal goal, EntityMaid maid) {
        if (server == null || goal == null || maid == null
                || !server.isSameThread() || maid.getTask() != TaskAutonomousWork.INSTANCE
                || goal.status().terminal()
                || !goal.maidUuid().equals(maid.getUUID())
                || !maid.isAlive() || maid.isRemoved()) {
            return false;
        }
        if (AgentGoalService.invalidReasonForTick(goal, maid, server,
                server.overworld().getGameTime()) != null) {
            return false;
        }
        return highPriorityAllowsYield(maid);
    }

    static boolean highPriorityAllowsYield(EntityMaid maid) {
        // 召回/守家/坐下/骑乘/睡眠以及呼吸救援、游泳、正在攻击都保持原有优先级。
        if (maid.isHomeModeEnable() || maid.isOrderedToSit() || maid.isPassenger()
                || maid.isSleeping() || maid.isUnderWater()
                || maid.getSwimManager().isGoingToBreath()) {
            return false;
        }
        return maid.getTarget() == null || !maid.getTarget().isAlive();
    }

    /**
     * 第一次为该目标写入工作行走目标时，记住此前是否正由普通跟随追踪主人。只保存追踪
     * 当前主人的目标；其他原生目标不在收尾时重放，避免恢复过期路径。
     */
    static void setTarget(MinecraftServer server, EntityMaid maid, AgentGoal goal,
                          BlockPos target, boolean exactStand) {
        if (server == null || maid == null || goal == null || target == null) {
            return;
        }
        Map<UUID, Entry> walks = walks(server);
        synchronized (walks) {
            Entry walk = walks.get(maid.getUUID());
            if (walk == null || !walk.goalId.equals(goal.id())) {
                if (walk != null) {
                    releaseLocked(walks, maid.getUUID(), maid);
                }
                Brain<EntityMaid> brain = maid.getBrain();
                WalkTarget prior = brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
                Entity tracked = AgentNavigation.trackedEntity(prior);
                WalkTarget follow = tracked != null && tracked == maid.getOwner() ? prior : null;
                walk = new Entry(goal.id(), follow);
                walks.put(maid.getUUID(), walk);
            }
            WalkTarget workTarget = new WalkTarget(target, (float) AgentGoalService.NAVIGATION_SPEED, exactStand ? 0 : 1);
            walk.lastTarget = workTarget;
            Brain<EntityMaid> brain = maid.getBrain();
            brain.setMemory(MemoryModuleType.WALK_TARGET, workTarget);
        }
    }

    /**
     * 释放本目标的工作行走目标：仅当当前记忆仍是本动作写入的目标或为空，且没有活动路径时，才恢复
     * 自己保存的“跟随当前主人”目标；若已有危险/其他行为写入别的目标，原样保留。
     */
    static void release(MinecraftServer server, UUID maidId, EntityMaid maid) {
        if (server == null || maidId == null) {
            return;
        }
        Map<UUID, Entry> walks = existingWalks(server);
        if (walks == null) {
            return;
        }
        synchronized (walks) {
            releaseLocked(walks, maidId, maid);
        }
        discardIfEmpty(server, walks);
    }

    /**
     * 每 tick 只遍历真正写入过工作目标的少量女仆，不扫描全部目标或世界。目标结束、
     * 阻塞、取消、过期、卸载、召回或危险状态一旦使让路条件失效，立即释放自己的目标。
     */
    static void releaseInactive(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Map<UUID, Entry> walks = existingWalks(server);
        if (walks == null) {
            return;
        }
        for (UUID maidId : new ArrayList<>(walks.keySet())) {
            AgentGoal goal = AgentGoalService.goalFor(server, maidId);
            EntityMaid maid = goal != null ? AgentGoalService.findMaidForGoal(server, goal) : null;
            if (!workYieldActive(server, goal, maid)) {
                release(server, maidId, maid);
            }
        }
    }

    /** 停服清空；工作目标与跟随记忆都不跨服务器、不跨存档残留。 */
    static void clear(MinecraftServer server) {
        if (server == null) {
            return;
        }
        synchronized (SERVERS) {
            SERVERS.remove(server);
        }
    }

    private static void releaseLocked(Map<UUID, Entry> walks, UUID maidId, EntityMaid maid) {
        Entry walk = walks.remove(maidId);
        if (walk == null || maid == null) {
            return;
        }
        Brain<EntityMaid> brain = maid.getBrain();
        boolean stillOurs = brain.getMemory(MemoryModuleType.WALK_TARGET)
                .map(current -> current == walk.lastTarget)
                .orElse(true);
        if (!stillOurs) {
            return;
        }
        if (AgentAutonomousWork.hasActivePath(maid)) {
            if (brain.getMemory(MemoryModuleType.WALK_TARGET).isPresent()) {
                brain.eraseMemory(MemoryModuleType.WALK_TARGET);
            }
            return;
        }
        WalkTarget follow = walk.followTarget;
        Entity tracked = AgentNavigation.trackedEntity(follow);
        Entity owner = maid.getOwner();
        if (follow != null && tracked != null && tracked == owner && owner != null
                && owner.isAlive() && owner.level() == maid.level()) {
            brain.setMemory(MemoryModuleType.WALK_TARGET, follow);
            return;
        }
        brain.eraseMemory(MemoryModuleType.WALK_TARGET);
        // 起始时没有可恢复的跟随目标时，普通跟随行为可能已经被启动并停在同一 tick；
        // 只在本目标自己的记忆/路径已清空且没有危险/呼吸救援时让原生行为重新评估一次，
        // 使“结束或中断立即恢复普通跟随”不依赖于具体行为是否仍处于 RUNNING。
        if (maid.level() instanceof net.minecraft.server.level.ServerLevel level
                && maid.getTarget() == null && !maid.isUnderWater()
                && !maid.getSwimManager().isGoingToBreath()) {
            brain.stopAll(level, maid);
        }
    }

    private static Map<UUID, Entry> walks(MinecraftServer server) {
        synchronized (SERVERS) {
            return SERVERS.computeIfAbsent(server, ignored -> new HashMap<>());
        }
    }

    private static Map<UUID, Entry> existingWalks(MinecraftServer server) {
        synchronized (SERVERS) {
            return SERVERS.get(server);
        }
    }

    private static void discardIfEmpty(MinecraftServer server, Map<UUID, Entry> walks) {
        synchronized (SERVERS) {
            if (walks.isEmpty() && SERVERS.get(server) == walks) {
                SERVERS.remove(server);
            }
        }
    }

    /** 每女仆一次首铁让路期间保存的先前跟随目标；只在首次写入时捕获。 */
    private static final class Entry {
        private final String goalId;
        private final WalkTarget followTarget;
        private WalkTarget lastTarget;

        private Entry(String goalId, WalkTarget followTarget) {
            this.goalId = goalId == null ? "" : goalId;
            this.followTarget = followTarget;
        }
    }
}
