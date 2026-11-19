package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.voice.VoiceCallService;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /** 单目标总规划请求上限。 */
    public static final int MAX_PLANNING_REQUESTS = 40;
    /** 单次后台规划的服务端游戏刻超时（30 秒）。 */
    public static final long REQUEST_TIMEOUT_TICKS = 20L * 30L;
    /** 同签名失败达到该次数后允许一次重规划。 */
    public static final int SAME_FAILURE_LIMIT = 3;
    /** 普通失败后的固定重试间隔。 */
    public static final long RETRY_DELAY_TICKS = 20L;
    /** 模型只给出 wait 时的有界等待；到期后进入 blocked，不再反复请求。 */
    public static final long WAIT_TICKS = 20L * 10L;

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
            tickRun(server, state, run);
        }
    }

    private static void tickRun(MinecraftServer server, PerServer state, GoalRun run) {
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
        boolean navigationRunning = AgentGoalService.hasRunningNavigation(server, run.maidId, run.goalId);
        if (!run.isInFlight()) {
            AgentGoalService.pollResourceOutcome(server, run.maidId, run.goalId)
                    .ifPresent(outcome -> run.onResourceOutcome(outcome, now));
            AgentGoalService.pollNavigationOutcome(server, run.maidId, run.goalId)
                    .ifPresent(outcome -> run.onNavigationOutcome(outcome, now, navigationRunning));
        }
        if (!run.canRequestPlan(now, navigationRunning || isBusy(context))) {
            return;
        }
        String prior = run.statusReason();
        java.util.Optional<AgentGoalService.PlanningSnapshot> snapshot =
                AgentGoalService.captureForPlanning(server, run.maidId, run.goalId);
        if (snapshot.isEmpty()) {
            run.cancel("goal_invalidated");
            return;
        }
        long requestId = run.beginPlan(now);
        if (requestId < 0L) {
            return;
        }
        AgentBackgroundPlanner.request(server, snapshot.get(), requestId, prior);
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
        boolean busy = navigationRunning || isBusy(context);
        run.onDecision(requestId, decision, now, (id, requested) -> {
            switch (requested.action()) {
                case NAVIGATE -> {
                    AgentGoalService.NavigationAttempt attempt = AgentGoalService.navigateForGoal(
                            server, maidId, id, requested.x(), requested.y(), requested.z());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
                }
                case GATHER -> {
                    AgentGoalService.ResourceAttempt attempt = requested.resource() == null
                            ? AgentGoalService.gatherForGoal(server, maidId, id,
                                    requested.x(), requested.y(), requested.z())
                            : AgentGoalService.gatherForGoal(server, maidId, id, requested.resource());
                    return new GoalRun.ExecResult(attempt.ok(), attempt.reason());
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
                default -> {
                    return new GoalRun.ExecResult(false, "unsupported_action");
                }
            }
        }, busy);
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

    /** 观察/工具输出使用的当前决策状态；没有运行中的目标时返回空。 */
    static Status statusFor(MinecraftServer server, UUID maidId, String goalId) {
        GoalRun run = findRun(server, maidId, goalId);
        return run == null ? null : run.status();
    }

    static List<BlockPos> recentArrivals(MinecraftServer server, UUID maidId, String goalId) {
        GoalRun run = findRun(server, maidId, goalId);
        return run == null ? List.of() : List.copyOf(run.recentArrivals);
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

    /** 后台决策对外的稳定状态摘要；不包含任何“完成/进度”结论。 */
    record Status(String phase, String reason, int planningRequests, boolean inFlight,
                  String lastNavigationStatus, String lastNavigationReason) {

        String toJson() {
            return "{\"status\":\"" + AgentGoalJson.escape(phase)
                    + "\",\"reason\":\"" + AgentGoalJson.escape(reason)
                    + "\",\"planning_requests\":" + planningRequests
                    + ",\"max_planning_requests\":" + MAX_PLANNING_REQUESTS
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
            GATHER,
            EQUIP,
            CRAFT,
            PLACE,
            SMELT,
            WAIT,
            BLOCKED
        }

        /** 模型一次结构化决策；各动作只携带自己需要的字段，缺失由解析层拒绝。 */
        record Decision(Action action, Integer x, Integer y, Integer z, String item,
                        String fuel, String recipe, AgentResourceAction.Kind resource, String reason) {
            static Decision navigate(int x, int y, int z) {
                return new Decision(Action.NAVIGATE, x, y, z, null, null, null, null, "");
            }

            static Decision gather(int x, int y, int z) {
                return new Decision(Action.GATHER, x, y, z, null, null, null, null, "");
            }

            static Decision gather(AgentResourceAction.Kind resource) {
                return new Decision(Action.GATHER, null, null, null, null, null, null, resource, "");
            }

            static Decision equip(String item) {
                return new Decision(Action.EQUIP, null, null, null, item, null, null, null, "");
            }

            static Decision craft(String recipe) {
                return new Decision(Action.CRAFT, null, null, null, null, null, recipe, null, "");
            }

            static Decision place(String item, int x, int y, int z) {
                return new Decision(Action.PLACE, x, y, z, item, null, null, null, "");
            }

            static Decision smelt(int x, int y, int z, String item, String fuel) {
                return new Decision(Action.SMELT, x, y, z, item, fuel, null, null, "");
            }

            static Decision wait(String reason) {
                return new Decision(Action.WAIT, null, null, null, null, null, null, null, reason);
            }

            static Decision blocked(String reason) {
                return new Decision(Action.BLOCKED, null, null, null, null, null, null, null, reason);
            }
        }

        record ExecResult(boolean accepted, String reason) {
        }

        /** 可注入的动作执行器；生产实现复用既有导航执行段，测试用脚本实现。 */
        interface ActionExecutor {
            ExecResult execute(String goalId, Decision decision);
        }

        final UUID maidId;
        final String goalId;
        private final long deadlineTick;

        private Phase phase = Phase.AWAITING_FIRST;
        private int planningRequests;
        private long nextRequestId;
        private long activeRequestId = -1L;
        private long requestStartTick = -1L;
        private long retryAtTick;
        private long waitUntilTick;
        private String statusReason = "registered";
        private int sameFailureCount;
        private String failureSignature = "";
        private boolean replanUsed;
        private String lastTerminalActionId = "";
        private final ArrayDeque<BlockPos> recentArrivals = new ArrayDeque<>();
        private String lastTerminalStatus = "";
        private String lastTerminalReason = "";

        GoalRun(AgentGoal goal) {
            this(goal.maidUuid(), goal.id(), goal.createdGameTime());
        }

        GoalRun(UUID maidId, String goalId, long createdGameTime) {
            this.maidId = maidId;
            this.goalId = goalId;
            this.deadlineTick = createdGameTime + AgentGoalService.GOAL_TTL_TICKS;
            this.retryAtTick = createdGameTime;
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
            if (planningRequests >= MAX_PLANNING_REQUESTS) {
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
            if (planningRequests >= MAX_PLANNING_REQUESTS) {
                phase = Phase.BLOCKED;
                statusReason = "budget_exhausted";
                return -1L;
            }
            phase = Phase.PLANNING;
            planningRequests++;
            activeRequestId = ++nextRequestId;
            requestStartTick = now;
            statusReason = "planning";
            return activeRequestId;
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
            return planningRequests;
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
                statusReason = "wait_expired";
            }
        }

        void onModelTimeout(long requestId, long now) {
            if (isStale(requestId)) {
                return;
            }
            fail("model_timeout", now);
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
            phase = Phase.AWAITING_FIRST;
            retryAtTick = now;
            statusReason = "deferred_busy";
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
            activeRequestId = -1L;
            if (decision == null || decision.action() == null) {
                fail("invalid_response", now);
                return;
            }
            if (executor == null) {
                fail("no_action_executor", now);
                return;
            }
            switch (decision.action()) {
                case NAVIGATE -> {
                    if (decision.x() == null || decision.y() == null || decision.z() == null) {
                        fail("invalid_response", now);
                        return;
                    }
                    ExecResult result = executor.execute(goalId, decision);
                    if (result != null && result.accepted()) {
                        phase = Phase.WAITING;
                        waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
                        statusReason = "navigation_accepted";
                    } else {
                        fail("navigate:" + normalize(result == null ? "no_result" : result.reason()), now);
                    }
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
         * 真实导航动作已被服务端受理：无论前台工具还是后台执行段，都必须先等该动作的
         * 终态，不能再派发第二个决策。后台在途决策由 {@link #onDecision} 自己收口。
         */
        void onNavigationAccepted(String actionId, long now) {
            if (phase == Phase.CANCELLED || phase == Phase.COMPLETED || phase == Phase.PLANNING) {
                return;
            }
            phase = Phase.WAITING;
            activeRequestId = -1L;
            waitUntilTick = now + AgentNavigation.TIMEOUT_TICKS + 40L;
            statusReason = "navigation_accepted:" + normalize(actionId);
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
                fail("navigation_terminal:" + normalize(outcome.reason()), now);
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
            if ("blocked".equals(outcome.status())) {
                fail("resource_terminal:" + normalize(outcome.reason()), now);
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
            statusReason = normalize(reason);
        }

        Status status() {
            return new Status(phase.name().toLowerCase(Locale.ROOT), statusReason,
                    planningRequests, isInFlight(), lastTerminalStatus, lastTerminalReason);
        }

        private void fail(String signature, long now) {
            activeRequestId = -1L;
            if (now >= deadlineTick) {
                cancel("goal_expired");
                return;
            }
            if (planningRequests >= MAX_PLANNING_REQUESTS) {
                phase = Phase.BLOCKED;
                statusReason = "budget_exhausted";
                return;
            }
            if (!signature.equals(failureSignature)) {
                failureSignature = signature;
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
