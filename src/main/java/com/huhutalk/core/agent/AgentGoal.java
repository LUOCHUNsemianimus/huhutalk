package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.UUID;

/**
 * 服务端拥有的单女仆目标快照。
 *
 * <p>只保存建立目标时已经校验过的事实：玩家原话、所有者、stableId、实体 UUID、
 * 维度、不可复用的目标标识，以及由服务端从原话冻结的验收契约、开始库存和状态。
 * 它不替代手机或通话生命周期，也不存储进行中的导航/熔炉/LLM 请求。</p>
 *
 * <p>提示：{@code deliveries} 只接收已从库存扣除、绑定当前目标与所有者的证据。
 * 当前 Agent 没有目标物资交付链路，因此生产路径始终为空；这不是转移入口。</p>
 */
public record AgentGoal(
        String id,
        UUID ownerUuid,
        String stableId,
        UUID maidUuid,
        ResourceKey<Level> dimension,
        String requestText,
        long createdGameTime,
        AgentGoalProgress.Contract contract,
        AgentGoalProgress.Baseline baseline,
        List<AgentGoalProgress.Delivery> deliveries,
        List<AgentGoalProgress.ItemProgress> completionEvidence,
        Status status,
        String statusReason,
        long endedGameTime,
        AgentFirstIngotBudget.Progress planningBudget,
        AgentProspectStair.State prospectStair,
        Origin origin,
        AgentCaveRoute caveRoute,
        PerceptionMode perceptionMode
) {
    static final long TTL_TICKS = 20L * 60L * 20L;
    public static final long TEAM_TTL_TICKS = 20L * 60L * 45L;
    public static final long MAX_TEAM_TTL_TICKS = 20L * 60L * 120L;

    boolean isTeamOrder() {
        return id != null && id.startsWith("team/");
    }

    String teamOrderPrefix() {
        return id.substring(0, id.lastIndexOf('/') + 1);
    }

    public AgentGoal(String id, UUID ownerUuid, String stableId, UUID maidUuid,
                     ResourceKey<Level> dimension, String requestText, long createdGameTime,
                     AgentGoalProgress.Contract contract, AgentGoalProgress.Baseline baseline,
                     List<AgentGoalProgress.Delivery> deliveries,
                     List<AgentGoalProgress.ItemProgress> completionEvidence, Status status,
                     String statusReason, long endedGameTime, AgentFirstIngotBudget.Progress planningBudget,
                     AgentProspectStair.State prospectStair, Origin origin) {
        this(id, ownerUuid, stableId, maidUuid, dimension, requestText, createdGameTime,
                contract, baseline, deliveries, completionEvidence, status, statusReason,
                endedGameTime, planningBudget, prospectStair, origin, null);
    }

    public AgentGoal(String id, UUID ownerUuid, String stableId, UUID maidUuid,
                     ResourceKey<Level> dimension, String requestText, long createdGameTime,
                     AgentGoalProgress.Contract contract, AgentGoalProgress.Baseline baseline,
                     List<AgentGoalProgress.Delivery> deliveries,
                     List<AgentGoalProgress.ItemProgress> completionEvidence, Status status,
                     String statusReason, long endedGameTime, AgentFirstIngotBudget.Progress planningBudget,
                     AgentProspectStair.State prospectStair, Origin origin, AgentCaveRoute caveRoute) {
        this(id, ownerUuid, stableId, maidUuid, dimension, requestText, createdGameTime,
                contract, baseline, deliveries, completionEvidence, status, statusReason,
                endedGameTime, planningBudget, prospectStair, origin, caveRoute, PerceptionMode.LIMITED);
    }

    public enum PerceptionMode {
        LIMITED("limited"),
        UNLIMITED("unlimited");

        private final String id;

        PerceptionMode(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        static PerceptionMode fromSavedId(String id) {
            return UNLIMITED.id.equals(id) ? UNLIMITED : LIMITED;
        }
    }

    public record Origin(ResourceKey<Level> dimension, BlockPos position) {
        public Origin {
            position = position == null ? null : position.immutable();
        }
    }

    /** 目标生命周期；终态仍可读回，但不能被旧回调抢占新目标。 */
    public enum Status {
        ACTIVE,
        COMPLETED,
        CANCELLED,
        EXPIRED,
        INVALIDATED;

        public boolean terminal() {
            return this != ACTIVE;
        }

        public String jsonName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        public static Status byJsonName(String value) {
            if (value != null) {
                for (Status status : values()) {
                    if (status.jsonName().equals(value)) {
                        return status;
                    }
                }
            }
            return ACTIVE;
        }
    }

    public AgentGoal {
        java.util.Objects.requireNonNull(perceptionMode, "perceptionMode");
        contract = contract == null
                ? AgentGoalProgress.Contract.unverified("missing_contract") : contract;
        baseline = baseline == null
                ? AgentGoalProgress.Baseline.unavailable("missing_baseline") : baseline;
        deliveries = deliveries == null ? List.of() : List.copyOf(deliveries);
        completionEvidence = completionEvidence == null
                ? List.of() : List.copyOf(completionEvidence);
        status = status == null ? Status.ACTIVE : status;
        statusReason = statusReason == null ? "" : statusReason;
        planningBudget = planningBudget == null
                ? AgentFirstIngotBudget.Progress.fresh() : planningBudget;
        prospectStair = prospectStair == null || !java.util.Objects.equals(id, prospectStair.goalId())
                ? AgentProspectStair.State.fresh(id) : prospectStair;
        if (status != Status.COMPLETED) {
            completionEvidence = List.of();
        }
    }

    /** 由“建立目标”使用的构造器：契约与开始库存必须由服务端提供。 */
    public static AgentGoal begin(String id, UUID ownerUuid, String stableId, UUID maidUuid,
                                  ResourceKey<Level> dimension, String requestText,
                                  long createdGameTime, AgentGoalProgress.Contract contract,
                                  AgentGoalProgress.Baseline baseline) {
        return begin(id, ownerUuid, stableId, maidUuid, dimension, requestText, createdGameTime,
                contract, baseline, null);
    }

    static AgentGoal begin(String id, UUID ownerUuid, String stableId, UUID maidUuid,
                           ResourceKey<Level> dimension, String requestText, long createdGameTime,
                           AgentGoalProgress.Contract contract, AgentGoalProgress.Baseline baseline,
                           Origin origin) {
        return begin(id, ownerUuid, stableId, maidUuid, dimension, requestText, createdGameTime,
                contract, baseline, origin, PerceptionMode.LIMITED);
    }

    static AgentGoal begin(String id, UUID ownerUuid, String stableId, UUID maidUuid,
                           ResourceKey<Level> dimension, String requestText, long createdGameTime,
                           AgentGoalProgress.Contract contract, AgentGoalProgress.Baseline baseline,
                           Origin origin, PerceptionMode perceptionMode) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, List.of(), List.of(),
                Status.ACTIVE, "", 0L, AgentFirstIngotBudget.Progress.fresh(),
                AgentProspectStair.State.fresh(id), origin, null, perceptionMode);
    }

    /**
     * 追加已真实扣除并绑定当前目标的交付收据。完成目标的冻结完成证据原样保留；
     * 调用方只能追加服务端领取链路实际生成的证据。
     */
    public AgentGoal withDeliveries(List<AgentGoalProgress.Delivery> appended) {
        if (appended == null || appended.isEmpty()) {
            return this;
        }
        List<AgentGoalProgress.Delivery> combined =
                new java.util.ArrayList<>(deliveries.size() + appended.size());
        combined.addAll(deliveries);
        combined.addAll(appended);
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, combined, completionEvidence,
                status, statusReason, endedGameTime, planningBudget, prospectStair, origin, caveRoute, perceptionMode);
    }

    /** 同一目标追加/替换已持久化的规划预算；不改变目标生命周期或冻结契约。 */
    AgentGoal withPlanningBudget(AgentFirstIngotBudget.Progress budget) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, deliveries, completionEvidence,
                status, statusReason, endedGameTime, budget, prospectStair, origin, caveRoute, perceptionMode);
    }

    /** 同一目标追加/替换唯一探挖阶梯状态；不改变目标生命周期或冻结契约。 */
    AgentGoal withProspectStair(AgentProspectStair.State stair) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, deliveries, completionEvidence,
                status, statusReason, endedGameTime, planningBudget, stair, origin, caveRoute, perceptionMode);
    }

    AgentGoal withCaveRoute(AgentCaveRoute route) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, deliveries, completionEvidence,
                status, statusReason, endedGameTime, planningBudget, prospectStair, origin, route, perceptionMode);
    }

    /** 同一目标进入非完成终态；不刷新开始时间，也不改写冻结契约。 */
    AgentGoal afterPause(long pausedTicks) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime + pausedTicks, contract, baseline, deliveries, completionEvidence,
                status, statusReason, endedGameTime, planningBudget, prospectStair, origin, caveRoute, perceptionMode);
    }

    public AgentGoal withStatus(Status terminalStatus, String reason, long gameTime) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, deliveries, List.of(),
                terminalStatus, reason, gameTime, planningBudget, prospectStair, origin, caveRoute, perceptionMode);
    }

    /** 完成时冻结每项已验证进度，之后库存变化或存档回读都不再重算。 */
    public AgentGoal withCompletion(List<AgentGoalProgress.ItemProgress> evidence,
                                    String reason, long gameTime) {
        return new AgentGoal(id, ownerUuid, stableId, maidUuid, dimension, requestText,
                createdGameTime, contract, baseline, deliveries, evidence,
                Status.COMPLETED, reason, gameTime, planningBudget, prospectStair, origin, caveRoute, perceptionMode);
    }
}
