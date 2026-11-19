package com.huhutalk.core.agent;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一次已结束导航动作的不可变终态回执。
 *
 * <p>回执只在服务端主线程、且动作所属目标仍活动时写入；读取即消费，重复读取不会再次返回。
 * 它只包含目标/动作身份、稳定终态与最小事实，不携带世界对象，也不触发模型请求。既有的
 * {@code observe} 输出仍使用服务端保留的最近 terminal summary，本回执不改变该展示。</p>
 *
 * @param goalId        动作建立时所属的目标标识
 * @param actionId      本次导航动作标识
 * @param status        {@code arrived}/{@code blocked}/{@code cancelled} 的小写稳定值
 * @param reason        结束原因稳定值，例如 {@code arrived}/{@code timeout}/{@code superseded}
 * @param targetX       目标方块 X
 * @param targetY       目标方块 Y
 * @param targetZ       目标方块 Z
 * @param dimension     目标维度标识
 * @param startGameTime 动作开始游戏刻
 * @param endGameTime   动作结束游戏刻
 * @param elapsedTicks  动作实际持续游戏刻
 */
public record AgentActionOutcome(
        String goalId,
        String actionId,
        String status,
        String reason,
        int targetX,
        int targetY,
        int targetZ,
        String dimension,
        long startGameTime,
        long endGameTime,
        long elapsedTicks) {

    public AgentActionOutcome {
        goalId = Objects.requireNonNull(goalId, "goalId");
        actionId = Objects.requireNonNull(actionId, "actionId");
        status = Objects.requireNonNull(status, "status");
        reason = Objects.requireNonNull(reason, "reason");
        dimension = Objects.requireNonNull(dimension, "dimension");
        if (startGameTime < 0L || endGameTime < startGameTime || elapsedTicks < 0L) {
            throw new IllegalArgumentException("invalid navigation action timeline");
        }
    }

    /** 单个目标最多保留的未消费终态数；超出时淘汰最早的终态。 */
    static final int MAX_PENDING_PER_GOAL = 16;

    /**
     * 单服务器内按目标隔离的有界待消费队列。调用方保证只在服务端主线程和服务器状态锁内
     * 使用；队列只保存不可变回执，不持有目标、动作或世界对象。
     */
    static final class Pending {

        private final Map<String, ArrayDeque<AgentActionOutcome>> byGoal = new HashMap<>();

        void add(AgentActionOutcome outcome) {
            ArrayDeque<AgentActionOutcome> queue =
                    byGoal.computeIfAbsent(outcome.goalId(), ignored -> new ArrayDeque<>());
            // 同一动作即使被重复结束，也只保留一份待消费回执。
            for (AgentActionOutcome pending : queue) {
                if (pending.actionId().equals(outcome.actionId())) {
                    return;
                }
            }
            queue.addLast(outcome);
            while (queue.size() > MAX_PENDING_PER_GOAL) {
                queue.removeFirst();
            }
        }

        AgentActionOutcome poll(String goalId) {
            ArrayDeque<AgentActionOutcome> queue = byGoal.get(goalId);
            if (queue == null) {
                return null;
            }
            AgentActionOutcome outcome = queue.pollFirst();
            if (queue.isEmpty()) {
                byGoal.remove(goalId);
            }
            return outcome;
        }

        /** 目标被替换、取消、过期或实体丢失时清除其内部待消费回执。 */
        void discard(String goalId) {
            byGoal.remove(goalId);
        }
    }
}
