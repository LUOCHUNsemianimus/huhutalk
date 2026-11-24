package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.voice.VoiceCallService;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 服务端每目标唯一的有界自主续跑状态机。
 *
 * <p>它只在已有目标上工作：真实手机文本回合成功登记目标后，等普通手机回合结束再请求
 * 一次后台规划；导航真实产生终态回执后再唤醒一次。每个目标有总请求上限、单请求游戏刻
 * 超时、同签名失败重试和一次重规划预算。取消、过期、权限/在线状态变化、停服或预算用尽
 * 都停止后续请求；晚到结果再回到主线程时会按目标标识与请求代次丢弃。</p>
 *
 * <p>本类不解析自然语言，也不把任何“完成/安慰”文本当作成功证据；只有导航终态回执与
 * 服务端导航执行结果会改变状态。纯状态机 {@link GoalRun} 不依赖世界对象，便于注入
 * 假动作执行器做边界测试。</p>
 */
public final class AgentDecisionLoop {

    /** 普通目标单目标总规划请求上限；首铁目标由 {@link AgentFirstIngotBudget} 动态计算。 */
    public static final int MAX_PLANNING_REQUESTS = AgentFirstIngotBudget.BASE_LIMIT;
    /** 单次后台规划的服务端游戏刻超时（30 秒）。 */
    public static final long REQUEST_TIMEOUT_TICKS = 20L * 30L;
    /** 同签名失败达到该次数后允许一次重规划。 */
    public static final int SAME_FAILURE_LIMIT = 3;
    /** 普通失败后的固定重试间隔。 */
    public static final long RETRY_DELAY_TICKS = 20L;
    /** 模型只给出 wait 时的有界等待；到期后进入 blocked，不再反复请求。 */
    public static final long WAIT_TICKS = 20L * 10L;
    /** 外部/原生导航占用路径时的有界等待；持续占用到期后以独立原因 blocked。 */
    public static final long NAVIGATION_CONTENTION_LIMIT_TICKS = 20L * 60L;

    private static final Map<MinecraftServer, PerServer> SERVERS = new WeakHashMap<>();

    private AgentDecisionLoop() {
    }

    /** 目标登记成功时调用；首轮会等普通手机回合结束后再派发。 */
    static void onGoalBegun(MinecraftServer server, AgentGoal goal, EntityMaid maid) {
        if (server == null || goal == null || maid == null || !server.isSameThread()
                || !goal.maidUuid().equals(maid.getUUID())) {
            return;
        }
        PerServer state = state(server);
        synchronized (state) {
            state.runs.put(goal.maidUuid(), new GoalRun(goal));
        }
    }

    static void resumeAfterCave(MinecraftServer server, AgentGoal goal, EntityMaid maid) {
        PerServer state = state(server);
        synchronized (state) {
            state.runs.computeIfAbsent(goal.maidUuid(), ignored -> new GoalRun(goal));
        }
    }

    static void requestLandingReplan(MinecraftServer server, AgentGoal goal, EntityMaid maid, long now) {
        resumeAfterCave(server, goal, maid);
        GoalRun run = findRun(server, maid.getUUID(), goal.id());
        if (run != null) run.resetProgressBudget(now, "cave_landing_offset");
    }

    /** ServerTickEvent.Post 入口：消费导航终态、推进超时/等待并至多派发一次规划。 */
    static void tick(MinecraftServer server) {
        if (server == null || !server.isSameThread()) {
            return;
        }
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state == null) {
            return;
        }
        List<GoalRun> runs;
        synchronized (state) {
            if (state.runs.isEmpty()) {
                return;
            }
            runs = new ArrayList<>(state.runs.values());
        }
        for (GoalRun run : runs) {
            tickRun(server, state, run, AgentBackgroundPlanner.DEFAULT_TRANSPORT);
        }
    }

    static void tickGoal(MinecraftServer server, UUID maidId, String goalId, AgentBackgroundPlanner.Transport transport) {
        if (server == null || !server.isSameThread() || transport == null) return;
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) tickRun(server, state(server), run, transport);
    }

    private static void tickRun(MinecraftServer server, PerServer state, GoalRun run,
                                AgentBackgroundPlanner.Transport transport) {
        java.util.Optional<AgentGoalService.BackgroundContext> maybe =
                AgentGoalService.backgroundContext(server, run.maidId, run.goalId);
        if (maybe.isEmpty()) {
            run.cancel("goal_invalidated");
            synchronized (state) {
                state.runs.remove(run.maidId, run);
            }
            return;
        }
        AgentGoalService.BackgroundContext context = maybe.get();
        long now = context.now();

        run.onTick(now);
        if (context.goal().caveRoute() != null
                && context.goal().caveRoute().phase() != AgentCaveRoute.Phase.REPLANNING
                && AgentGoalService.isSingleIronIngotGoal(context.goal())) {
            return;
        }
        boolean navigationRunning = AgentGoalService.hasRunningNavigation(server, run.maidId, run.goalId);
        if (!run.isInFlight()) {
            AgentGoalService.pollResourceOutcome(server, run.maidId, run.goalId)
                    .ifPresent(outcome -> run.onResourceOutcome(outcome, now));
            AgentGoalService.pollNavigationOutcome(server, run.maidId, run.goalId)
                    .ifPresent(outcome -> run.onNavigationOutcome(outcome, now, navigationRunning));
        }
        // 原生/外部导航临时占用路径时只观察并等待空闲，不停止/抢占该路径，也不在
        // 占用期间反复请求模型；解除后基于最新观察继续原目标。等待有界，过期进入
        // 独立的 navigation_contended_timeout 原因。
        boolean externalNavigationBusy = !navigationRunning
                && AgentGoalService.externalNavigationBusy(server, run.maidId, run.goalId);
        if (externalNavigationBusy) {
            run.onNavigationContended(now);
        } else {
            run.onNavigationIdle(now);
        }
        if (!run.canRequestPlan(now, navigationRunning || isBusy(context) || needsLanding(run, context.maid())
                || AgentGoalService.hasRunningReachInteraction(server, run.maidId, run.goalId))) {
            return;
        }
        if (!run.interactionHandoff && AgentGoalService.maybeStartFirstIngotCave(server, run.maidId, run.goalId)) {
            return;
        }
        java.util.Optional<AgentGoalService.PlanningSnapshot> snapshot =
                AgentGoalService.captureForPlanning(server, run.maidId, run.goalId);
        if (snapshot.isEmpty()) {
            run.cancel("goal_invalidated");
            return;
        }
        String prior = run.statusReason();
        long requestId = run.beginPlan(now);
        if (requestId < 0L) {
            return;
        }
        run.captureScoutOptions(requestId, snapshot.get().observationJson());
        // 请求计数在真正发网络请求前先落入目标存档；正常回读不会重置同一目标用量。
        AgentGoalService.persistPlanningBudget(server, run.maidId, run.goalId,
                run.planningBudget());
        AgentBackgroundPlanner.request(server, snapshot.get(), requestId, prior, transport);
    }

    private static boolean needsLanding(GoalRun run, EntityMaid maid) {
        return run.firstIron && !maid.onGround() && !maid.isInWater();
    }

    /** 普通手机聊天/语音通话优先：后台规划在它们结束前不派发。 */
    private static boolean isBusy(AgentGoalService.BackgroundContext context) {
        if (HuhuTalkChatCallback.isPhoneChatActive(context.maid())) {
            return true;
        }
        return VoiceCallService.hasActiveCallForMaid(context.goal().stableId());
    }

    /** 后台模型回调（已在服务端主线程）交付一个结构化决策。 */
    static void onPlanResponse(MinecraftServer server, UUID maidId, String goalId, long requestId,
                               GoalRun.Decision decision) {
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> onPlanResponse(server, maidId, goalId, requestId, decision));
            return;
        }
        GoalRun run = findRun(server, maidId, goalId);
        if (run == null || run.isStale(requestId)) {
            return;
        }
        java.util.Optional<AgentGoalService.BackgroundContext> maybe =
                AgentGoalService.backgroundContext(server, maidId, goalId);
        if (maybe.isEmpty()) {
            run.cancel("goal_invalidated");
            return;
        }
        AgentGoalService.BackgroundContext context = maybe.get();
        long now = context.now();
        if (context.goal().caveRoute() != null
                && context.goal().caveRoute().phase() != AgentCaveRoute.Phase.REPLANNING
                && AgentGoalService.isSingleIronIngotGoal(context.goal())) {
            run.onDeferred(requestId, now);
            return;
        }
        boolean navigationRunning = AgentGoalService.hasRunningNavigation(server, maidId, goalId);
        AgentGoalService.ResourceOutcome resourceOutcome =
                AgentGoalService.pollResourceOutcome(server, maidId, goalId).orElse(null);
        if (resourceOutcome != null) {
            // 快照之后真实熔炉完成：先消费完成事实，再基于新观察重问。
            run.onDeferred(requestId, now);
            run.onResourceOutcome(resourceOutcome, now);
            return;
        }
        AgentActionOutcome outcome = AgentGoalService.pollNavigationOutcome(server, maidId, goalId).orElse(null);
        if (outcome != null) {
            // The result used a snapshot taken before an authorised foreground navigation ended.
            run.onDeferred(requestId, now);
            run.onNavigationOutcome(outcome, now, navigationRunning);
            return;
        }
        boolean busy = navigationRunning || isBusy(context) || needsLanding(run, context.maid())
                || AgentGoalService.hasRunningReachInteraction(server, maidId, goalId);
        // 只有外部/原生导航在占用：本次决策不执行、不记真实动作失败，进入有界的
        // 等待；空闲后按同一目标与代次重新规划。晚到的旧决策由代次校验丢弃。
        if (!busy && AgentGoalService.externalNavigationBusy(server, maidId, goalId)) {
            run.onDeferredForNavigation(requestId, now);
            return;
        }
        String repeatedRejection = !busy
                ? AgentGoalService.repeatedActionRejection(server, maidId, goalId, decision)
                : null;
        if (repeatedRejection != null) {
            // 只拒绝已确认的两类无进展失败；仍消耗原有失败预算，让下一轮基于更新后的
            // 前置重新选择。其它失败、其它目标和事实变化都继续走既有服务端校验。
            run.onLocallyRejected(requestId, repeatedRejection, now);
            return;
        }
        GoalRun.Decision checkedDecision = decision;
        if (!busy && decision != null && decision.action() == GoalRun.Action.GATHER
                && AgentGoalService.isSingleIronIngotGoal(context.goal())) {
            checkedDecision = run.resolveOfferedGather(decision);
            if (checkedDecision == null) {
                run.onLocallyRejected(requestId, run.gatherOptionMiss(decision.resource()), now);
                return;
            }
        }
        GoalRun.ActionExecutor executor = (id, requested) -> {
            switch (requested.action()) {
                case SCAFFOLD_ASCENT -> {
                    JsonObject result = JsonParser.parseString(AgentGoalService.startScaffoldAscent(server, maidId, id)).getAsJsonObject();
                    boolean accepted = result.has("ok") && result.get("ok").getAsBoolean();
                    return new GoalRun.ExecResult(accepted, accepted ? "scaffold_accepted" :
                            (result.has("reason") ? result.get("reason").getAsString() : "scaffold_rejected"));
                }
                case RETURN_TO_OWNER -> {
                    AgentGoalService.NavigationAttempt attempt = AgentGoalService.returnToOwnerForGoal(server, maidId, id);
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason(), attempt.actionId());
                }
                case NAVIGATE -> {
                    AgentGoalService.NavigationAttempt attempt = AgentGoalService.navigateForGoal(
                            server, maidId, id, requested.x(), requested.y(), requested.z());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason(), attempt.actionId());
                }
                case RECOVER_NAVIGATION -> {
                    AgentGoalService.ResourceAttempt attempt = AgentGoalService.recoverNavigationForGoal(
                            server, maidId, id, requested.x(), requested.y(), requested.z());
                    AgentGoalService.NavigationAttempt navigation = attempt.navigation();
                    return new GoalRun.ExecResult(attempt.ok(), navigation == null ? attempt.reason()
                            : navigation.ok() ? "recovery_navigation_accepted" : "recovery_navigation_failed:" + navigation.reason(),
                            navigation != null && navigation.ok() ? navigation.actionId() : "");
                }
                case GATHER -> {
                    AgentGoalService.ResourceAttempt attempt = requested.resource() == null
                            ? AgentGoalService.gatherForGoal(server, maidId, id,
                                    requested.x(), requested.y(), requested.z())
                            : AgentGoalService.gatherForGoal(server, maidId, id, requested.resource());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                case PROSPECT -> {
                    AgentGoalService.ResourceAttempt attempt = AgentGoalService.prospectForGoal(
                            server, maidId, id, requested.x(), requested.y(), requested.z());
                    AgentGoalService.NavigationAttempt navigation = attempt.navigation();
                    return new GoalRun.ExecResult(attempt.ok(), navigation == null ? attempt.reason()
                            : navigation.ok() ? "prospect_navigation_accepted"
                            : "prospect_navigation_failed:" + navigation.reason(),
                            navigation != null && navigation.ok() ? navigation.actionId() : "");
                }
                case EQUIP -> {
                    AgentGoalService.ResourceAttempt attempt = AgentGoalService.equipForGoal(
                            server, maidId, id, requested.item());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                case CRAFT -> {
                    AgentGoalService.ResourceAttempt attempt = AgentGoalService.craftForGoal(
                            server, maidId, id, requested.recipe());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                case PLACE -> {
                    AgentGoalService.ResourceAttempt attempt = AgentGoalService.placeForGoal(
                            server, maidId, id, requested.item(),
                            requested.x(), requested.y(), requested.z());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                case SMELT -> {
                    AgentGoalService.ResourceAttempt attempt = AgentGoalService.smeltForGoal(
                            server, maidId, id, requested.x(), requested.y(), requested.z(),
                            requested.item(), requested.fuel());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                case REACH_INTERACT -> {
                    AgentGoalService.ResourceAttempt attempt =
                            AgentGoalService.reachInteractForGoal(server, maidId, id,
                                    requested.interaction(), requested.x(), requested.y(),
                                    requested.z(), requested.recipe(), requested.item(), requested.fuel(), requested.entityId());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                default -> {
                    return new GoalRun.ExecResult(false, "unsupported_action");
                }
            }
        };
        run.onDecision(requestId, checkedDecision, now, executor, busy);
    }

    /** 后台模型传输失败/无效响应（已在服务端主线程）。 */
    static void onPlanFailure(MinecraftServer server, UUID maidId, String goalId, long requestId,
                              String reason) {
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> onPlanFailure(server, maidId, goalId, requestId, reason));
            return;
        }
        GoalRun run = findRun(server, maidId, goalId);
        if (run == null || run.isStale(requestId)) {
            return;
        }
        java.util.Optional<AgentGoalService.BackgroundContext> maybe =
                AgentGoalService.backgroundContext(server, maidId, goalId);
        if (maybe.isEmpty()) {
            run.cancel("goal_invalidated");
            return;
        }
        run.onModelFailure(requestId, reason, maybe.get().now());
    }

    /** 导航工具/后台执行段受理了一个真实动作；当前目标切换到“等待终态”。 */
    static void onNavigationAccepted(MinecraftServer server, UUID maidId, String goalId,
                                     String actionId, long now) {
        if (server == null || !server.isSameThread() || maidId == null || goalId == null) {
            return;
        }
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) {
            run.onNavigationAccepted(actionId, now);
        }
    }

    /** 同一活动导航动作已接回新路径，只延长现有等待。 */
    static void onNavigationRetryStarted(MinecraftServer server, UUID maidId, String goalId, long now) {
        if (server == null || !server.isSameThread() || maidId == null || goalId == null) {
            return;
        }
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) {
            run.onNavigationRetryStarted(now);
        }
    }

    /** 服务端真实生产里程碑已持久化：同步到同目标运行态，下一次预算判断立即生效。 */
    static void onPlanningBudgetChanged(MinecraftServer server, UUID maidId, String goalId,
                                        AgentFirstIngotBudget.Progress budget) {
        if (server == null || budget == null || !server.isSameThread()) {
            return;
        }
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) {
            run.applyPlanningBudget(budget);
        }
    }

    /** 观察/工具输出使用的当前决策状态；没有运行中的目标时返回空。 */
    static Status statusFor(MinecraftServer server, UUID maidId, String goalId) {
        GoalRun run = findRun(server, maidId, goalId);
        return run == null ? null : run.status();
    }

    /**
     * 该目标是否仍允许首铁继续工作。阻塞、取消、完成或没有续跑状态都不再让普通跟随/
     * 闲逛让路；它只读状态机，不发起请求、不写世界。
     */
    static boolean isContinuable(MinecraftServer server, UUID maidId, String goalId) {
        GoalRun run = findRun(server, maidId, goalId);
        return run != null && run.continuable();
    }

    static List<BlockPos> recentArrivals(MinecraftServer server, UUID maidId, String goalId) {
        GoalRun run = findRun(server, maidId, goalId);
        return run == null ? List.of() : List.copyOf(run.recentArrivals);
    }

    static void onFurnaceHandoff(MinecraftServer server, UUID maidId, String goalId, long now) {
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) {
            run.onFurnaceHandoff(now);
        }
    }

    static void scoutArrived(MinecraftServer server, UUID maidId, String goalId, String actionId,
                             String dimension, BlockPos position) {
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) run.scoutArrived(actionId, dimension, position);
    }

    static void confirmScoutObservation(MinecraftServer server, UUID maidId, String goalId,
                                        String dimension, BlockPos position) {
        GoalRun run = findRun(server, maidId, goalId);
        if (run != null) run.confirmScoutObservation(dimension, position);
    }

    static boolean prospectQualified(MinecraftServer server, UUID maidId, String goalId, String dimension) {
        GoalRun run = findRun(server, maidId, goalId);
        return run != null && run.prospectQualified(dimension);
    }

    static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        synchronized (SERVERS) {
            SERVERS.remove(server);
        }
    }

    private static GoalRun findRun(MinecraftServer server, UUID maidId, String goalId) {
        if (server == null || maidId == null || goalId == null || !server.isSameThread()) {
            return null;
        }
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state == null) {
            return null;
        }
        synchronized (state) {
            GoalRun run = state.runs.get(maidId);
            return run != null && run.goalId.equals(goalId) ? run : null;
        }
    }

    private static PerServer state(MinecraftServer server) {
        synchronized (SERVERS) {
            return SERVERS.computeIfAbsent(server, ignored -> new PerServer());
        }
    }

    /** 后台决策对外的稳定状态摘要；同时给出本目标已用/当前上限/已认领里程碑。 */
    record Status(String phase, String reason, AgentFirstIngotBudget.Progress planningBudget,
                  boolean inFlight, String lastNavigationStatus, String lastNavigationReason) {

        int planningRequests() {
            return planningBudget.used();
        }

        int maxPlanningRequests() {
            return planningBudget.limit();
        }

        String toJson() {
            return "{\"status\":\"" + AgentGoalJson.escape(phase)
                    + "\",\"reason\":\"" + AgentGoalJson.escape(reason)
                    + "\",\"planning_requests\":" + planningBudget.used()
                    + ",\"max_planning_requests\":" + planningBudget.limit()
                    + ",\"planning_budget\":" + planningBudget.toJson()
                    + ",\"in_flight\":" + inFlight
                    + ",\"last_navigation_status\":\"" + AgentGoalJson.escape(lastNavigationStatus)
                    + "\",\"last_navigation_reason\":\"" + AgentGoalJson.escape(lastNavigationReason)
                    + "\"}";
        }
    }

    /**
     * 纯状态机：所有方法都在服务端主线程（或测试线程）同步调用，不访问世界。
     * 决策只接受 navigate/gather/equip/wait/blocked 结构；任何自然语言文本都不会被当作成功。
     * 采集与装备每次只执行一个同步动作，结果写入观察后才允许下一次规划。
     */
    static final class GoalRun {

        enum Phase {
            AWAITING_FIRST,
            PLANNING,
            WAITING,
            BLOCKED,
            CANCELLED,
            COMPLETED
        }

        enum Action {
            NAVIGATE,
            RETURN_TO_OWNER,
            SCAFFOLD_ASCENT,
            RECOVER_NAVIGATION,
            GATHER,
            PROSPECT,
            EQUIP,
            CRAFT,
            PLACE,
            SMELT,
            REACH_INTERACT,
            WAIT,
            BLOCKED
        }

        /** 模型一次结构化决策；各动作只携带自己需要的字段，缺失由解析层拒绝。 */
        record Decision(Action action, Integer x, Integer y, Integer z, String item,
                        String fuel, String recipe, AgentResourceAction.Kind resource, String reason,
                        String interaction, UUID entityId) {
            Decision(Action action, Integer x, Integer y, Integer z, String item, String fuel,
                     String recipe, AgentResourceAction.Kind resource, String reason, String interaction) {
                this(action, x, y, z, item, fuel, recipe, resource, reason, interaction, null);
            }
            static Decision navigate(int x, int y, int z) {
                return new Decision(Action.NAVIGATE, x, y, z, null, null, null, null, "", null);
            }

            static Decision recoverNavigation(int x, int y, int z) {
                return new Decision(Action.RECOVER_NAVIGATION, x, y, z, null, null, null, null, "", null);
            }

            static Decision gather(int x, int y, int z) {
                return new Decision(Action.GATHER, x, y, z, null, null, null, null, "", null);
            }

            static Decision gather(AgentResourceAction.Kind resource) {
                return new Decision(Action.GATHER, null, null, null, null, null, null, resource,
                        "", null);
            }

            static Decision prospect(int x, int y, int z) {
                return new Decision(Action.PROSPECT, x, y, z, null, null, null, null, "", null);
            }

            static Decision equip(String item) {
                return new Decision(Action.EQUIP, null, null, null, item, null, null, null, "",
                        null);
            }

            static Decision craft(String recipe) {
                return new Decision(Action.CRAFT, null, null, null, null, null, recipe, null,
                        "", null);
            }

            static Decision place(String item, int x, int y, int z) {
                return new Decision(Action.PLACE, x, y, z, item, null, null, null, "", null);
            }

            static Decision smelt(int x, int y, int z, String item, String fuel) {
                return new Decision(Action.SMELT, x, y, z, item, fuel, null, null, "", null);
            }

            static Decision reachInteract(String interaction, int x, int y, int z, String recipe) {
                return reachInteract(interaction, x, y, z, recipe, null, null);
            }

            static Decision reachInteract(String interaction, int x, int y, int z, String recipe,
                                          String item, String fuel) {
                return new Decision(Action.REACH_INTERACT, x, y, z, item, fuel, recipe, null,
                        "", interaction);
            }

            static Decision milk(BlockPos position, UUID entityId) {
                return new Decision(Action.REACH_INTERACT, position.getX(), position.getY(), position.getZ(),
                        null, null, null, null, "", "milk", entityId);
            }

            static Decision wait(String reason) {
                return new Decision(Action.WAIT, null, null, null, null, null, null, null, reason,
                        null);
            }

            static Decision blocked(String reason) {
                return new Decision(Action.BLOCKED, null, null, null, null, null, null, null,
                        reason, null);
            }
        }

        record ExecResult(boolean accepted, String reason, String actionId) {
            ExecResult(boolean accepted, String reason) {
                this(accepted, reason, "");
            }
        }

        /** 可注入的动作执行器；生产实现复用既有导航执行段，测试用脚本实现。 */
        interface ActionExecutor {
            ExecResult execute(String goalId, Decision decision);
        }

        final UUID maidId;
        final String goalId;
        private final long deadlineTick;
        /** 只有已核验唯一 1 铁锭目标才允许把真实生产里程碑转成奖励额度。 */
        private final boolean firstIron;
        private boolean scaffoldDelegation;
        private boolean scaffoldOffered;

        private Phase phase = Phase.AWAITING_FIRST;
        private AgentFirstIngotBudget.Progress planningBudget;
        private long nextRequestId;
        private long activeRequestId = -1L;
        private long scoutRequestId = -1L;
        private Set<BlockPos> scoutOptions = Set.of();
        private Set<BlockPos> recoveryOptions = Set.of();
        private String lastScoutActionId = "";
        private String pendingScoutDimension = "";
        private BlockPos pendingScoutPosition;
        private String confirmedScoutDimension = "";
        private final List<BlockPos> confirmedScoutPositions = new ArrayList<>();
        private final Set<String> recordedScoutActions = new HashSet<>();
        private long requestStartTick = -1L;
        private long retryAtTick;
        private long waitUntilTick;
        private boolean interactionHandoff;
        private boolean navigationContended;
        private String statusReason = "registered";
        private int sameFailureCount;
        private String failureSignature = "";
        private BlockPos failureTarget;
        private boolean replanUsed;
        private String lastTerminalActionId = "";
        // 请求目标仅在导航报告 ARRIVED 时入列，用于有界去重；不代表实体实际站位。
        private final ArrayDeque<BlockPos> recentArrivals = new ArrayDeque<>();
        private String lastTerminalStatus = "";
        private String lastTerminalReason = "";

        GoalRun(AgentGoal goal) {
            this(goal.maidUuid(), goal.id(), goal.createdGameTime(), goal.planningBudget(),
                    AgentFirstIngotPrerequisites.appliesTo(goal));
            scaffoldDelegation = AgentScaffoldOrder.parse(goal.requestText()) != null;
        }

        GoalRun(UUID maidId, String goalId, long createdGameTime) {
            this(maidId, goalId, createdGameTime, AgentFirstIngotBudget.Progress.fresh(), false);
        }

        GoalRun(UUID maidId, String goalId, long createdGameTime,
                AgentFirstIngotBudget.Progress planningBudget, boolean firstIron) {
            this.maidId = maidId;
            this.goalId = goalId;
            this.deadlineTick = createdGameTime + AgentGoalService.GOAL_TTL_TICKS;
            this.retryAtTick = createdGameTime;
            this.firstIron = firstIron;
            this.planningBudget = normalizeBudget(planningBudget);
        }

        /** 非首铁目标不得携带里程碑奖励额度；首铁目标的持久化快照原样使用。 */
        private AgentFirstIngotBudget.Progress normalizeBudget(
                AgentFirstIngotBudget.Progress budget) {
            AgentFirstIngotBudget.Progress value = budget == null
                    ? AgentFirstIngotBudget.Progress.fresh() : budget;
            return firstIron ? value
                    : new AgentFirstIngotBudget.Progress(value.used(), java.util.Set.of());
        }

        /** 是否可以在本 tick 发起一次新规划；手机/通话忙或已到期时不发起。 */
        boolean canRequestPlan(long now, boolean phoneChatActive) {
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return false;
            }
            if (phoneChatActive || phase != Phase.AWAITING_FIRST || now < retryAtTick) {
                return false;
            }
            if (planningBudget.used() >= planningBudget.limit()) {
                phase = Phase.BLOCKED;
                statusReason = "budget_exhausted";
                return false;
            }
            return true;
        }

        /** 生成一次请求代次；非等待首轮状态返回 -1，确保同一目标只有一个在途决策。 */
        long beginPlan(long now) {
            if (phase != Phase.AWAITING_FIRST) {
                return -1L;
            }
            if (!planningBudget.canReserve()) {
                phase = Phase.BLOCKED;
                statusReason = "budget_exhausted";
                return -1L;
            }
            phase = Phase.PLANNING;
            interactionHandoff = false;
            planningBudget = planningBudget.reserve();
            activeRequestId = ++nextRequestId;
            scoutRequestId = activeRequestId;
            offeredGatherKinds = Set.of();
            offeredBoundGathers = Map.of();
            offeredWoodStep = null;
            scoutOptions = Set.of();
            recoveryOptions = Set.of();
            scaffoldOffered = false;
            requestStartTick = now;
            navigationContended = false;
            statusReason = "planning";
            return activeRequestId;
        }

        private Set<AgentResourceAction.Kind> offeredGatherKinds = Set.of();
        private Map<AgentResourceAction.Kind, Decision> offeredBoundGathers = Map.of();
        private AgentFirstIngotOptions.WoodStep offeredWoodStep;

        Decision resolveOfferedGather(Decision request) {
            AgentResourceAction.Kind kind = request.resource();
            if (kind == null) return null;
            return offeredGatherKinds.contains(kind) ? request : offeredBoundGathers.get(kind);
        }

        String gatherOptionMiss(AgentResourceAction.Kind kind) {
            if (kind != AgentResourceAction.Kind.LOG) return "gather_not_offered";
            return offeredWoodStep == null ? "gather_log_requires_confirmed_target_or_route"
                    : "gather_log_needs_" + offeredWoodStep.id();
        }

        /** Capture only explicitly marked options present in the observation sent for this request. */
        void captureScoutOptions(long requestId, String observationJson) {
            if (isStale(requestId)) {
                return;
            }
            Set<AgentResourceAction.Kind> gathers = EnumSet.noneOf(AgentResourceAction.Kind.class);
            var boundGathers = new EnumMap<AgentResourceAction.Kind, Decision>(AgentResourceAction.Kind.class);
            var ambiguousGathers = EnumSet.noneOf(AgentResourceAction.Kind.class);
            offeredWoodStep = null;
            Set<BlockPos> positions = new HashSet<>();
            Set<BlockPos> recoveries = new HashSet<>();
            try {
                JsonObject root = JsonParser.parseString(observationJson).getAsJsonObject();
                JsonObject actionOptions = root.getAsJsonObject("action_options");
                JsonArray options = actionOptions.getAsJsonArray("options");
                for (int i = 0; i < Math.min(options.size(), AgentFirstIngotOptions.MAX_OPTIONS); i++) {
                    JsonObject option = options.get(i).getAsJsonObject();
                    if (option.size() == 1 && option.has("action") && "scaffold_ascent".equals(option.get("action").getAsString())) {
                        scaffoldOffered = true;
                        continue;
                    }
                    if (option.has("action") && "recover_navigation".equals(option.get("action").getAsString())) {
                        recoveries.add(new BlockPos(strictCoordinate(option, "x"), strictCoordinate(option, "y"), strictCoordinate(option, "z")));
                        continue;
                    }
                    if (option.has("action") && "gather".equals(option.get("action").getAsString())
                            && option.has("resource")) {
                        var kind = AgentResourceAction.Kind.fromId(option.get("resource").getAsString());
                        if (kind != null) gathers.add(kind);
                        continue;
                    }
                    if ("reach_interact".equals(option.get("action").getAsString()) && option.has("interaction")) {
                        String interaction = option.get("interaction").getAsString();
                        AgentReachInteract.Interaction kind = AgentReachInteract.Interaction.fromId(interaction);
                        if (kind != null && kind.gatherKind() != null) {
                            var resource = kind.gatherKind();
                            var bound = Decision.reachInteract(interaction, strictCoordinate(option, "x"),
                                    strictCoordinate(option, "y"), strictCoordinate(option, "z"), null);
                            if (!ambiguousGathers.contains(resource) && boundGathers.putIfAbsent(resource, bound) != null) {
                                boundGathers.remove(resource);
                                ambiguousGathers.add(resource);
                            }
                        }
                        continue;
                    }
                    if (offeredWoodStep == null && "navigate".equals(option.get("action").getAsString())) {
                        offeredWoodStep = AgentFirstIngotOptions.WoodStep.from(option);
                    }
                    JsonElement purpose = option.get("scout_purpose");
                    if (purpose == null || !purpose.isJsonPrimitive()
                            || !purpose.getAsJsonPrimitive().isBoolean() || !purpose.getAsBoolean()
                            || !option.has("action") || !"navigate".equals(option.get("action").getAsString())) {
                        continue;
                    }
                    positions.add(new BlockPos(strictCoordinate(option, "x"),
                            strictCoordinate(option, "y"), strictCoordinate(option, "z")));
                }
            } catch (RuntimeException ignored) {
                gathers.clear();
                boundGathers.clear();
                offeredWoodStep = null;
                positions.clear();
                recoveries.clear();
                scaffoldOffered = false;
            }
            offeredGatherKinds = Set.copyOf(gathers);
            offeredBoundGathers = Map.copyOf(boundGathers);
            recoveryOptions = Set.copyOf(recoveries);
            scoutRequestId = requestId;
            scoutOptions = Set.copyOf(positions);
        }

        private static int strictCoordinate(JsonObject option, String key) {
            JsonElement value = option.get(key);
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                    || !value.getAsString().matches("-?(0|[1-9][0-9]*)")) {
                throw new IllegalArgumentException("invalid coordinate");
            }
            return Integer.parseInt(value.getAsString());
        }

        boolean matchesScoutAction(String actionId) {
            return actionId != null && !actionId.isBlank() && actionId.equals(lastScoutActionId);
        }

        void scoutArrived(String actionId, String dimension, BlockPos position) {
            if (!matchesScoutAction(actionId) || dimension == null || position == null
                    || !recordedScoutActions.add(actionId)) return;
            pendingScoutDimension = dimension;
            pendingScoutPosition = position.immutable();
        }

        void confirmScoutObservation(String dimension, BlockPos position) {
            if (pendingScoutPosition == null || position == null || !pendingScoutDimension.equals(dimension)
                    || Math.abs(position.getX() - pendingScoutPosition.getX()) > 1
                    || Math.abs(position.getY() - pendingScoutPosition.getY()) > 1
                    || Math.abs(position.getZ() - pendingScoutPosition.getZ()) > 1) return;
            if (!confirmedScoutDimension.equals(dimension)) {
                confirmedScoutPositions.clear();
                confirmedScoutDimension = dimension;
            }
            if (confirmedScoutPositions.isEmpty() || confirmedScoutPositions.stream().allMatch(p -> {
                long dx = (long) p.getX() - position.getX();
                long dz = (long) p.getZ() - position.getZ();
                return dx * dx + dz * dz >= 36;
            })) {
                if (confirmedScoutPositions.size() < 2) confirmedScoutPositions.add(position.immutable());
            }
            pendingScoutPosition = null;
        }

        boolean prospectQualified(String dimension) {
            return confirmedScoutDimension.equals(dimension) && confirmedScoutPositions.size() >= 2;
        }

        boolean isInFlight() {
            return phase == Phase.PLANNING && activeRequestId >= 0L;
        }

        boolean isStale(long requestId) {
            return !isInFlight() || requestId != activeRequestId;
        }

        long activeRequestId() {
            return activeRequestId;
        }

        long requestStartTick() {
            return requestStartTick;
        }

        int planningRequests() {
            return planningBudget.used();
        }

        AgentFirstIngotBudget.Progress planningBudget() {
            return planningBudget;
        }

        /** 服务端真实里程碑持久化后同步本运行态；非首铁目标继续忽略奖励集合。 */
        void applyPlanningBudget(AgentFirstIngotBudget.Progress budget) {
            if (budget != null) {
                planningBudget = normalizeBudget(budget);
            }
        }

        /** 测试与服务端共用的首次认领入口；重复或非首铁目标返回 false。 */
        boolean claimFirstIngotMilestone(AgentFirstIngotBudget.Milestone milestone) {
            if (!firstIron) {
                return false;
            }
            AgentFirstIngotBudget.Progress next = planningBudget.claim(milestone);
            if (next == planningBudget) {
                return false;
            }
            planningBudget = next;
            return true;
        }

        Phase phase() {
            return phase;
        }

        String statusReason() {
            return statusReason;
        }

        long waitUntilTick() {
            return waitUntilTick;
        }

        /** 服务端 tick：单请求超时、目标期限和等待到期都在此收口。 */
        void onTick(long now) {
            if (phase == Phase.CANCELLED || phase == Phase.COMPLETED) {
                return;
            }
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return;
            }
            if (phase == Phase.PLANNING && now - requestStartTick > REQUEST_TIMEOUT_TICKS) {
                onModelTimeout(activeRequestId, now);
                return;
            }
            if (phase == Phase.WAITING && now > waitUntilTick) {
                // 有界等待到期只进入 blocked，不重复发起请求；真实新事实（导航终态）才唤醒。
                phase = Phase.BLOCKED;
                activeRequestId = -1L;
                if (navigationContended) {
                    navigationContended = false;
                    statusReason = "navigation_contended_timeout";
                } else {
                    statusReason = "wait_expired";
                }
            }
        }

        void onModelTimeout(long requestId, long now) {
            if (isStale(requestId)) {
                return;
            }
            fail("model_timeout", now);
        }

        void onFurnaceHandoff(long now) {
            if (phase == Phase.WAITING && "reach_interact_started".equals(statusReason)) {
                waitUntilTick = now + AgentFurnaceAction.MAX_WAIT_TICKS;
                statusReason = "smelting_started";
            }
        }

        void onModelFailure(long requestId, String reason, long now) {
            if (isStale(requestId)) {
                return;
            }
            fail("model:" + normalize(reason), now);
        }

        /** 普通手机聊天在结果返回时已开始：让出优先级并稍后重问，不产生世界写入。 */
        void onDeferred(long requestId, long now) {
            if (isStale(requestId)) {
                return;
            }
            activeRequestId = -1L;
            navigationContended = false;
            phase = Phase.AWAITING_FIRST;
            retryAtTick = now;
            statusReason = "deferred_busy";
        }

        /**
         * 模型结果到达时只有外部/原生导航临时占用路径：本次决策不执行、不计真实动作
         * 失败，进入有界等待；空闲后由 {@link #onNavigationIdle} 重新核验并规划。
         * 旧代次或取消后的结果仍由 {@link #isStale(long)} 丢弃，绝不重放。
         */
        void onDeferredForNavigation(long requestId, long now) {
            if (isStale(requestId)) {
                return;
            }
            activeRequestId = -1L;
            navigationContended = true;
            phase = Phase.WAITING;
            waitUntilTick = now + NAVIGATION_CONTENTION_LIMIT_TICKS;
            statusReason = "navigation_contended";
        }

        /** 外部导航仍占用时进入有界等待；已在规划/等待中不重复改写期限。 */
        void onNavigationContended(long now) {
            if (phase != Phase.AWAITING_FIRST) {
                return;
            }
            activeRequestId = -1L;
            navigationContended = true;
            phase = Phase.WAITING;
            waitUntilTick = now + NAVIGATION_CONTENTION_LIMIT_TICKS;
            statusReason = "navigation_contended";
        }

        /** 外部导航已释放：解除等待，下一 tick 基于最新观察重新规划一次。 */
        void onNavigationIdle(long now) {
            if (!navigationContended) {
                return;
            }
            navigationContended = false;
            if (phase != Phase.WAITING) {
                return;
            }
            phase = Phase.AWAITING_FIRST;
            retryAtTick = now;
            statusReason = "navigation_idle";
        }

        void onDecision(long requestId, Decision decision, long now,
                        ActionExecutor executor, boolean phoneChatActive) {
            if (isStale(requestId)) {
                return;
            }
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return;
            }
            if (phoneChatActive) {
                onDeferred(requestId, now);
                return;
            }
            if (decision != null && decision.action() != null
                    && ((decision.action() == Action.SCAFFOLD_ASCENT && (!scaffoldDelegation || !scaffoldOffered || requestId != scoutRequestId))
                    || (scaffoldDelegation && decision.action() != Action.SCAFFOLD_ASCENT
                        && decision.action() != Action.WAIT && decision.action() != Action.BLOCKED))) {
                onLocallyRejected(requestId, "scaffold_choice_not_authorized", now);
                return;
            }
            activeRequestId = -1L;
            navigationContended = false;
            if (decision == null || decision.action() == null) {
                fail("invalid_response", now);
                return;
            }
            if (executor == null) {
                fail("no_action_executor", now);
                return;
            }
            switch (decision.action()) {
                case SCAFFOLD_ASCENT -> {
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        phase = Phase.WAITING;
                        waitUntilTick = deadlineTick;
                        statusReason = "scaffold_accepted";
                    } else {
                        fail("scaffold:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case RETURN_TO_OWNER -> {
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted() && result.actionId() != null && !result.actionId().isBlank()) {
                        phase = Phase.WAITING;
                        waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
                        statusReason = "navigation_accepted";
                    } else fail("return_to_owner:" + normalize(result == null ? "no_result" : result.reason()), now);
                }
                case NAVIGATE -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        if (requestId == scoutRequestId && scoutOptions.contains(
                                new BlockPos(decision.x(), decision.y(), decision.z()))
                                && result.actionId() != null && !result.actionId().isBlank()) {
                            lastScoutActionId = result.actionId();
                        }
                        phase = Phase.WAITING;
                        waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
                        statusReason = "navigation_accepted";
                    } else {
                        fail("navigate:" + normalize(result == null ? "no_result" : result.reason()),
                                new BlockPos(decision.x(), decision.y(), decision.z()), now);
                    }
                }
                case RECOVER_NAVIGATION -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null
                            || requestId != scoutRequestId || !recoveryOptions.contains(new BlockPos(decision.x(), decision.y(), decision.z()))) {
                        fail("recovery_not_offered", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        if (result.actionId() != null && !result.actionId().isBlank()) {
                            phase = Phase.WAITING;
                            waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
                            statusReason = "recovery_navigation_accepted";
                        } else {
                            phase = Phase.AWAITING_FIRST;
                            retryAtTick = now;
                            statusReason = result.reason() == null || result.reason().isBlank() ? "recovery_navigation_not_started" : result.reason();
                        }
                    } else fail("recover_navigation:" + normalize(result == null ? "no_result" : result.reason()), now);
                }
                case GATHER -> {
                    if (decision.resource() == null
                            && (decision.x() == null || decision.y() == null || decision.z() == null)) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        // 采集同步完成；结果已写入观察，下一轮只在这份新事实之后重新规划。
                        failureSignature = "";
                        sameFailureCount = 0;
                        replanUsed = false;
                        phase = Phase.AWAITING_FIRST;
                        retryAtTick = now;
                        statusReason = "gathered";
                    } else {
                        fail("gather:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case PROSPECT -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        // 真实破坏已完成；若落脚导航启动，等待其终态再观察。
                        failureSignature = "";
                        sameFailureCount = 0;
                        replanUsed = false;
                        if (result.actionId() != null && !result.actionId().isBlank()) {
                            phase = Phase.WAITING;
                            waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
                            statusReason = "prospect_navigation_accepted";
                        } else {
                            phase = Phase.AWAITING_FIRST;
                            retryAtTick = now;
                            statusReason = result.reason() != null
                                    && result.reason().startsWith("prospect_navigation_failed:")
                                    ? result.reason() : "prospected";
                        }
                    } else {
                        fail("prospect:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case EQUIP -> {
                    if (decision.item() == null || decision.item().isBlank()) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        // 装备同步完成；下一轮观察会携带新主手与旧主手的真实去向。
                        failureSignature = "";
                        sameFailureCount = 0;
                        replanUsed = false;
                        phase = Phase.AWAITING_FIRST;
                        retryAtTick = now;
                        statusReason = "equipped";
                    } else {
                        fail("equip:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case CRAFT -> {
                    if (decision.recipe() == null || decision.recipe().isBlank()) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        // 合成同步完成；结果与余料已写入观察，下一轮再基于真实背包规划。
                        resetProgressBudget(now, "crafted");
                    } else {
                        fail("craft:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case PLACE -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null
                            || decision.item() == null || decision.item().isBlank()) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        resetProgressBudget(now, "placed");
                    } else {
                        fail("place:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case SMELT -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null
                            || decision.item() == null || decision.item().isBlank()
                            || decision.fuel() == null || decision.fuel().isBlank()) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        // 熔炼只登记任务；必须等真实炉内输出槽的完成回执再唤醒规划。
                        phase = Phase.WAITING;
                        waitUntilTick = now + AgentFurnaceAction.MAX_WAIT_TICKS;
                        statusReason = "smelting_started";
                    } else {
                        fail("smelt:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
                }
                case REACH_INTERACT -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null
                            || decision.interaction() == null || decision.interaction().isBlank()
                            || (AgentReachInteract.Interaction.fromId(decision.interaction())
                            == AgentReachInteract.Interaction.CRAFT
                            && (decision.recipe() == null || decision.recipe().isBlank()))) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        // 动作已受理但仍在分段移动/等待交互；整个动作结束才回执并唤醒规划。
                        phase = Phase.WAITING;
                        waitUntilTick = now + AgentReachInteract.TIMEOUT_TICKS + 40L;
                        statusReason = "reach_interact_started";
                    } else {
                        fail("reach_interact:" + normalize(result == null ? "no_result"
                                : result.reason()), now);
                    }
                }
                case WAIT -> {
                    phase = Phase.WAITING;
                    waitUntilTick = now + WAIT_TICKS;
                    statusReason = "waiting:" + normalize(decision.reason());
                }
                case BLOCKED -> {
                    phase = Phase.BLOCKED;
                    statusReason = "blocked:" + normalize(decision.reason());
                }
            }
        }

        /**
         * 规划层在提交前拒绝同一无进展动作。它不写世界，仍按既有失败签名/重规划预算收口，
         * 因此下一次观察会携带更新后的首铁前置，而不会无限重复同一请求。
         */
        void onLocallyRejected(long requestId, String reason, long now) {
            if (isStale(requestId)) {
                return;
            }
            activeRequestId = -1L;
            fail("duplicate_action:" + normalize(reason), now);
        }

        /**
         * 真实导航动作已被服务端受理：无论前台工具还是后台执行段，都必须先等该动作的
         * 终态，不能再派发第二个决策。后台在途决策由 {@link #onDecision} 自己收口。
         */
        void onNavigationAccepted(String actionId, long now) {
            if (phase == Phase.CANCELLED || phase == Phase.COMPLETED || phase == Phase.PLANNING) {
                return;
            }
            phase = Phase.WAITING;
            activeRequestId = -1L;
            navigationContended = false;
            waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
            statusReason = "navigation_accepted:" + normalize(actionId);
        }

        void onNavigationRetryStarted(long now) {
            if (phase == Phase.WAITING && !navigationContended) {
                waitUntilTick = Math.max(waitUntilTick, now + AgentNavigation.TIMEOUT_TICKS + 40L);
            }
        }

        /** 导航真实终态到达：同一 action_id 重复回执不再唤醒。 */
        void onNavigationOutcome(AgentActionOutcome outcome, long now) {
            onNavigationOutcome(outcome, now, false);
        }

        /**
         * 导航真实终态到达：同一 action_id 重复回执不再唤醒；它作为真实新事实恢复有界
         * 失败预算，并为当前目标安排且仅安排一次后续规划。若旧动作终态到达时仍有更新
         * 的动作在跑，只记录事实并继续等待，不能叠加第二个决策。
         */
        void onNavigationOutcome(AgentActionOutcome outcome, long now,
                                 boolean anotherActionRunning) {
            if (outcome == null || !goalId.equals(outcome.goalId())) {
                return;
            }
            if (phase == Phase.CANCELLED || phase == Phase.COMPLETED) {
                return;
            }
            if (outcome.actionId().equals(lastTerminalActionId)) {
                return;
            }
            if (isInFlight()) {
                return;
            }
            lastTerminalActionId = outcome.actionId();
            lastTerminalStatus = outcome.status();
            lastTerminalReason = outcome.reason();
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return;
            }
            if (anotherActionRunning) {
                phase = Phase.WAITING;
                activeRequestId = -1L;
                waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
                statusReason = "terminal:" + normalize(outcome.status()) + ":"
                        + normalize(outcome.reason());
                return;
            }
            if ("blocked".equals(outcome.status())) {
                fail("navigation_terminal:" + normalize(outcome.reason()),
                        new BlockPos(outcome.targetX(), outcome.targetY(), outcome.targetZ()), now);
                return;
            }
            if ("arrived".equals(outcome.status())) {
                BlockPos target = new BlockPos(outcome.targetX(), outcome.targetY(), outcome.targetZ());
                recentArrivals.remove(target);
                recentArrivals.addLast(target);
                if (recentArrivals.size() > AgentScoutObservation.MAX_CANDIDATES) {
                    recentArrivals.removeFirst();
                }
                failureSignature = "";
                sameFailureCount = 0;
                replanUsed = false;
            }
            phase = Phase.AWAITING_FIRST;
            activeRequestId = -1L;
            retryAtTick = now;
            statusReason = "terminal:" + normalize(outcome.status()) + ":"
                    + normalize(outcome.reason());
        }

        /**
         * 真实生产动作完成（当前为熔炉输出回收）：作为一次真实新事实恢复失败预算，
         * 只安排一次后续规划；重复 action_id 或仍在途时不叠加决策。
         */
        void onResourceOutcome(AgentGoalService.ResourceOutcome outcome, long now) {
            if (outcome == null || !goalId.equals(outcome.goalId())) {
                return;
            }
            if (phase == Phase.CANCELLED || phase == Phase.COMPLETED || isInFlight()) {
                return;
            }
            if (outcome.actionId().equals(lastTerminalActionId)) {
                return;
            }
            lastTerminalActionId = outcome.actionId();
            lastTerminalStatus = outcome.status();
            lastTerminalReason = outcome.reason();
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return;
            }
            interactionHandoff = outcome.target() != null;
            if ("blocked".equals(outcome.status())) {
                fail("resource_terminal:" + normalize(outcome.reason()), outcome.target(), now);
                return;
            }
            resetProgressBudget(now, "resource_terminal:" + normalize(outcome.status())
                    + ":" + normalize(outcome.reason()));
        }

        /** 同步动作成功后的统一收口：有界失败预算清零，下一 tick 基于新观察重规划。 */
        private void resetProgressBudget(long now, String reason) {
            failureSignature = "";
            sameFailureCount = 0;
            replanUsed = false;
            phase = Phase.AWAITING_FIRST;
            activeRequestId = -1L;
            retryAtTick = now;
            statusReason = reason;
        }

        void cancel(String reason) {
            phase = Phase.CANCELLED;
            activeRequestId = -1L;
            navigationContended = false;
            statusReason = normalize(reason);
        }

        Status status() {
            return new Status(phase.name().toLowerCase(Locale.ROOT), statusReason,
                    planningBudget, isInFlight(), lastTerminalStatus, lastTerminalReason);
        }

        /** 只有仍可能继续工作的阶段才授权让路；终态/阻塞阶段立即恢复普通跟随。 */
        boolean continuable() {
            return phase != Phase.BLOCKED && phase != Phase.CANCELLED
                    && phase != Phase.COMPLETED;
        }

        private void fail(String signature, long now) {
            fail(signature, null, now);
        }

        private void fail(String signature, BlockPos target, long now) {
            activeRequestId = -1L;
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return;
            }
            if (!planningBudget.canReserve()) {
                phase = Phase.BLOCKED;
                statusReason = "budget_exhausted";
                return;
            }
            if (!signature.equals(failureSignature) || !java.util.Objects.equals(target, failureTarget)) {
                failureSignature = signature;
                failureTarget = target;
                sameFailureCount = 1;
                replanUsed = false;
            } else {
                sameFailureCount++;
            }
            if (sameFailureCount < SAME_FAILURE_LIMIT) {
                phase = Phase.AWAITING_FIRST;
                retryAtTick = now + RETRY_DELAY_TICKS;
                statusReason = "retry:" + signature;
            } else if (!replanUsed) {
                replanUsed = true;
                phase = Phase.AWAITING_FIRST;
                retryAtTick = now;
                statusReason = "replan:" + signature;
            } else {
                phase = Phase.BLOCKED;
                statusReason = "repeated_failure:" + signature;
            }
        }

        private static String normalize(String value) {
            if (value == null || value.isBlank()) {
                return "unspecified";
            }
            return value.length() > 120 ? value.substring(0, 120) : value;
        }
    }

    private static final class PerServer {
        private final Map<UUID, GoalRun> runs = new HashMap<>();
    }
}
