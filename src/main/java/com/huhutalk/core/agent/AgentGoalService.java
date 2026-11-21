package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * 服务端 Agent 目标入口与小工具共用的校验/生命周期。
 *
 * <p>所有身份都只从可信回调与真实服务器取得：普通手机文本能力标记、在线发送者 UUID、
 * 主人关系、stableId、实体 UUID、维度与当前手机资格。语音、图片、系统注入和其他
 * TLM 入口没有该能力标记，因此统一被拒绝。</p>
 *
 * <p>目标是纯服务端内存状态，按服务器隔离、每个女仆最多一个、停服清空。它不读写
 * 玩家私有信息，也不替代现有手机/通话生命周期。导航动作同样只存在于服务端内存，
 * 每女仆至多一个活动动作和一个最近 terminal summary。</p>
 */
public final class AgentGoalService {

    /** 玩家原话的硬上限；空文本与超长文本都在建立前拒绝。 */
    public static final int MAX_REQUEST_CHARS = 512;
    /** 目标存活上限（游戏刻）；超时后观察/取消返回 goal_invalidated。 */
    public static final long GOAL_TTL_TICKS = 20L * 60L * 20L;

    /** 生命周期核验的最小间隔（游戏刻）：每间隔最多核验一个目标，轮转保证公平。 */
    private static final long VERIFY_INTERVAL_TICKS = 10L;

    /** 导航速度倍率；走原版实体导航，不使用会迁家/传送的移动队列。 */
    private static final double NAVIGATION_SPEED = 0.65D;
    /** 判定实体实际到达的水平距离平方（1.5 格）与垂直容差（1.5 格）。 */
    private static final double ARRIVAL_HORIZONTAL_SQ = 1.5D * 1.5D;
    private static final double ARRIVAL_VERTICAL = 1.5D;

    private static final Map<MinecraftServer, PerServer> SERVERS = new WeakHashMap<>();

    private AgentGoalService() {
    }

    /** 共用校验结果；失败原因用稳定字符串返回给模型。 */
    public record Validation(boolean ok, String reason, MinecraftServer server,
                             ServerPlayer owner, EntityMaid maid, HuhuTalkChatCallback callback) {
        private static Validation fail(String reason) {
            return new Validation(false, reason, null, null, null, null);
        }
    }

    /** 玩家显式领取的稳定结果；{@code ok()} 只表示确有物品进入玩家背包。 */
    public record ClaimResult(boolean ok, String reason, int totalCount, int itemTypes) {
        public ClaimResult {
            reason = reason == null ? "" : reason;
        }

        private static ClaimResult fail(String reason) {
            return new ClaimResult(false, reason, 0, 0);
        }
    }

    /**
     * 后台续跑使用的可信上下文：目标、仍在线的主人、仍属于该主人的女仆、所在服务端维度
     * 与当前游戏刻。只在服务端主线程、目标仍有效时生成。
     */
    record BackgroundContext(AgentGoal goal, ServerPlayer owner, EntityMaid maid,
                             ServerLevel level, long now) {
    }

    /** 主线程采集的薄规划快照；网络请求只携带这些只读事实。 */
    record PlanningSnapshot(String goalId, UUID maidId, String requestText, String observationJson) {
    }

    /** 后台导航执行段的结果；与工具 JSON 共用同一套校验与本地执行代码。 */
    record NavigationAttempt(boolean ok, String reason, String actionId,
                             int x, int y, int z) {
        private static NavigationAttempt fail(String reason) {
            return new NavigationAttempt(false, reason, "", 0, 0, 0);
        }
    }

    /** 后台采集/装备执行段的结果；{@code json} 是已落盘为观察事实的稳定结果。 */
    record ResourceAttempt(boolean ok, String reason, String json) {
        private static ResourceAttempt fail(String reason) {
            return new ResourceAttempt(false, reason, "");
        }
    }

    /** 单目标最近一次采集/装备/生产结果；只在目标仍匹配时向下一轮观察展示。 */
    private record ResourceFact(String goalId, String json) {
    }

    /** 完成一次真实生产动作后的待消费回执，只用于唤醒下一轮规划。 */
    record ResourceOutcome(String goalId, String actionId, String status, String reason) {
    }

    /**
     * 三个工具共用的服务端校验。只在真实服务器主线程、且回调仍属于当前在线普通手机
     * 文本会话时通过。任何一项失败都不产生副作用。
     */
    public static Validation validate(HuhuTalkChatCallback callback) {
        if (callback == null) {
            return Validation.fail("invalid_callback");
        }
        if (callback.isVoiceCall()) {
            return Validation.fail("voice_call_rejected");
        }
        if (!callback.isAgentGoalEnabled()) {
            return Validation.fail("phone_text_capability_required");
        }
        ServerPlayer owner = callback.getSender();
        if (owner == null || owner.getServer() == null) {
            return Validation.fail("sender_offline");
        }
        MinecraftServer server = owner.getServer();
        if (!server.isSameThread()) {
            return Validation.fail("not_server_thread");
        }
        if (server.getPlayerList().getPlayer(owner.getUUID()) != owner || !owner.isAlive()) {
            return Validation.fail("sender_offline");
        }
        EntityMaid maid = callback.getMaid();
        if (maid == null || !maid.isAlive() || maid.isRemoved()) {
            return Validation.fail("maid_unavailable");
        }
        if (!(maid.level() instanceof ServerLevel level) || level.getServer() != server) {
            return Validation.fail("maid_unavailable");
        }
        if (!(maid instanceof StableIdProvider provider)) {
            return Validation.fail("stable_id_mismatch");
        }
        String stableId = callback.getStableId();
        if (stableId == null || stableId.isBlank() || !stableId.equals(provider.getStableId())) {
            return Validation.fail("stable_id_mismatch");
        }
        if (!maid.isOwnedBy(owner)) {
            return Validation.fail("owner_mismatch");
        }
        if (!PhoneHelper.hasPhone(maid)) {
            return Validation.fail("phone_unavailable");
        }
        return new Validation(true, "", server, owner, maid, callback);
    }

    /**
     * 建立目标：不接收模型生成的目标文本，直接使用回调替本轮真实玩家请求保存的有界原话。
     * 已有有效目标时返回 busy 与现有目标标识，不覆盖；失效目标会被清除后允许重建。
     */
    public static String begin(HuhuTalkChatCallback callback) {
        return runWithActiveSession(callback, () -> beginLocked(callback));
    }

    private static String beginLocked(HuhuTalkChatCallback callback) {
        Validation validation = validate(callback);
        if (!validation.ok()) {
            return AgentGoalJson.error(validation.reason());
        }
        String request = callback.getAgentGoalRequestText();
        if (request == null || request.isBlank()) {
            return AgentGoalJson.error("request_empty");
        }
        if (request.length() > MAX_REQUEST_CHARS) {
            return AgentGoalJson.error("request_too_long");
        }
        EntityMaid maid = validation.maid();
        PerServer state = state(validation.server());
        synchronized (state) {
            purgeExpired(validation.server(), state);
            long now = validation.server().overworld().getGameTime();
            AgentGoal existing = state.goals.get(maid.getUUID());
            if (existing != null) {
                if (!existing.status().terminal()) {
                    String invalid = goalInvalidReason(existing, validation);
                    if (invalid == null) {
                        return "{\"ok\":false,\"reason\":\"busy\",\"goal_id\":\""
                                + AgentGoalJson.escape(existing.id())
                                + "\",\"goal_status\":\"active\"}";
                    }
                }
                // 终态或失效目标不再占用单女仆槽位；释放其动作后允许建立新目标。
                state.goals.remove(maid.getUUID());
                dequeueVerification(state, maid.getUUID());
                cancelActiveAction(state, maid.getUUID(), "goal_replaced", maid, now);
                discardOutcomes(state, existing.id());
            }
            AgentGoalProgress.Contract contract = AgentGoalProgress.freeze(request);
            AgentGoalProgress.Baseline baseline = inventorySnapshot(maid);
            AgentGoal goal = AgentGoal.begin(UUID.randomUUID().toString(),
                    validation.owner().getUUID(), callback.getStableId(), maid.getUUID(),
                    maid.level().dimension(), request, now, contract, baseline);
            // 上一个目标的 terminal summary 不属于新目标，避免观察时冒充新目标动作。
            state.terminals.remove(maid.getUUID());
            state.resourceResults.remove(maid.getUUID());
            state.resourceOutcomes.remove(maid.getUUID());
            state.furnaceJobs.remove(maid.getUUID());
            state.goals.put(maid.getUUID(), goal);
            enqueueVerification(state, maid.getUUID());
            persist(validation.server(), goal);
            // 目标登记成功即交给后台续跑；首轮会等普通手机回合结束后才派发。
            AgentDecisionLoop.onGoalBegun(validation.server(), goal, maid);
            return "{\"ok\":true,\"status\":\"begun\",\"goal_id\":\""
                    + AgentGoalJson.escape(goal.id()) + "\",\"goal\":{\"status\":\"active\""
                    + ",\"id\":\"" + AgentGoalJson.escape(goal.id())
                    + "\",\"dimension\":\"" + AgentGoalJson.escape(goal.dimension().location().toString())
                    + "\",\"request\":\"" + AgentGoalJson.escape(goal.requestText())
                    + "\",\"contract_status\":\"" + AgentGoalJson.escape(contract.status())
                    + "\",\"contract_reason\":\"" + AgentGoalJson.escape(contract.reason())
                    + "\",\"requirements\":" + contract.requirements().size() + "}}";
        }
    }

    /** 读取当前目标与女仆附近有限、已加载的世界观察；没有目标时返回 no_active_goal。 */
    public static String observe(HuhuTalkChatCallback callback) {
        return runWithActiveSession(callback, () -> observeLocked(callback));
    }

    private static String observeLocked(HuhuTalkChatCallback callback) {
        Validation validation = validate(callback);
        if (!validation.ok()) {
            return AgentGoalJson.error(validation.reason());
        }
        EntityMaid maid = validation.maid();
        PerServer state = state(validation.server());
        synchronized (state) {
            long now = validation.server().overworld().getGameTime();
            AgentGoal goal = state.goals.get(maid.getUUID());
            if (goal == null) {
                return AgentGoalJson.error("no_active_goal");
            }
            // 目标 ID、原话和进度只向记录本身绑定的所有者/女仆/代次/维度披露；
            // 终态也走同一绑定校验，错误主人或旧代次不产生任何副作用。
            String binding = goalBindingReason(goal, validation);
            if (binding != null) {
                return AgentGoalJson.error(binding);
            }
            if (!goal.status().terminal()) {
                String invalid = goalInvalidReason(goal, validation);
                if (invalid != null) {
                    // 观察只读：过期/失效只构造临时展示快照，不写 SavedData、不改变目标、
                    // 不停止导航、不清回执；真实清理由 tick 生命周期入口负责。
                    goal = goal.withStatus(terminalStatusFor(invalid), invalid, now);
                }
            }
            if (!(maid.level() instanceof ServerLevel maidLevel)) {
                return AgentGoalJson.error("maid_unavailable");
            }
            // 观察只读：这里不把库存达到要求改写成完成终态，也不谎报完成；完成判定由
            // 服务端 tick/行动入口提交，本入口只展示“数量已到但待核验”。
            AgentGoalProgress.Report report = progressForObservation(goal, maid);
            return AgentGoalObservation.build(goal, maid,
                    state.actions.get(maid.getUUID()), state.terminals.get(maid.getUUID()),
                    resourceFactJson(state, goal, maid.getUUID()),
                    activeSmeltJson(state, goal, maid.getUUID(), maidLevel), report);
        }
    }

    /** 取消必须携带当前目标标识；旧回调携带的旧标识不能取消后续目标。 */
    public static String cancel(HuhuTalkChatCallback callback, String goalId) {
        return runWithActiveSession(callback, () -> cancelLocked(callback, goalId));
    }

    private static String cancelLocked(HuhuTalkChatCallback callback, String goalId) {
        Validation validation = validate(callback);
        if (!validation.ok()) {
            return AgentGoalJson.error(validation.reason());
        }
        if (goalId == null || goalId.isBlank()) {
            return AgentGoalJson.error("goal_id_required");
        }
        EntityMaid maid = validation.maid();
        PerServer state = state(validation.server());
        synchronized (state) {
            purgeExpired(validation.server(), state);
            long now = validation.server().overworld().getGameTime();
            AgentGoal goal = state.goals.get(maid.getUUID());
            if (goal == null) {
                return AgentGoalJson.error("no_active_goal");
            }
            String binding = goalBindingReason(goal, validation);
            if (binding != null) {
                return AgentGoalJson.error(binding);
            }
            // 旧代次/错误目标只返回稳定原因，不回显当前目标 ID，也不触发终结。
            if (!goal.id().equals(goalId)) {
                return AgentGoalJson.error("goal_id_mismatch");
            }
            if (goal.status().terminal()) {
                return AgentGoalJson.error("goal_not_active");
            }
            String invalid = goalInvalidReason(goal, validation);
            if (invalid != null) {
                markTerminal(validation.server(), state, goal,
                        terminalStatusFor(invalid), invalid, maid, now);
                return AgentGoalJson.error("goal_invalidated");
            }
            AgentGoal terminal = markTerminal(validation.server(), state, goal,
                    AgentGoal.Status.CANCELLED, "goal_cancelled", maid, now);
            return "{\"ok\":true,\"status\":\"cancelled\",\"goal_id\":\""
                    + AgentGoalJson.escape(terminal.id()) + "\"}";
        }
    }

    /**
     * 显式领取当前目标已取得的契约物资。目标 ID 直接绑定目标记录，避免从附近女仆中
     * 猜测；只有实时在线所有者、同维度且靠近该目标女仆、stableId/归属/存活/手机全部
     * 匹配，且目标仍为 ACTIVE 或 COMPLETED 时才允许进入真实库存转交。
     *
     * <p>取消、过期、失效或被换掉的旧目标 ID 在活动表中已无对应记录，因此不会命中。
     * 所有校验和库存/收据提交都在同一条服务端线程与同一状态锁内完成。</p>
     */
    public static ClaimResult claimGoalItems(ServerPlayer player, String goalId) {
        if (player == null || player.getServer() == null) {
            return ClaimResult.fail("sender_offline");
        }
        MinecraftServer server = player.getServer();
        if (!server.isSameThread()) {
            return ClaimResult.fail("not_server_thread");
        }
        if (server.getPlayerList().getPlayer(player.getUUID()) != player || !player.isAlive()) {
            return ClaimResult.fail("sender_offline");
        }
        if (goalId == null || goalId.isBlank()) {
            return ClaimResult.fail("goal_id_required");
        }
        PerServer state = state(server);
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = null;
            for (AgentGoal candidate : state.goals.values()) {
                if (candidate.id().equals(goalId)) {
                    goal = candidate;
                    break;
                }
            }
            if (goal == null) {
                return ClaimResult.fail("goal_id_mismatch");
            }
            // 完成终态仍保留领取资格；取消/过期/失效的目标已不是当前可领取目标。
            if (goal.status() != AgentGoal.Status.ACTIVE
                    && goal.status() != AgentGoal.Status.COMPLETED) {
                return ClaimResult.fail("goal_not_active");
            }
            if (goal.ownerUuid() == null || !goal.ownerUuid().equals(player.getUUID())) {
                return ClaimResult.fail("owner_changed");
            }
            EntityMaid maid = findMaidForGoal(server, goal);
            if (maid == null) {
                return ClaimResult.fail("maid_unavailable");
            }
            if (!(maid instanceof StableIdProvider provider)
                    || goal.stableId() == null || !goal.stableId().equals(provider.getStableId())) {
                return ClaimResult.fail("stable_id_mismatch");
            }
            if (goal.dimension() == null
                    || !goal.dimension().equals(player.level().dimension())
                    || !goal.dimension().equals(maid.level().dimension())) {
                return ClaimResult.fail("dimension_mismatch");
            }
            if (!maid.isOwnedBy(player)) {
                return ClaimResult.fail("owner_changed");
            }
            if (!PhoneHelper.hasPhone(maid)) {
                return ClaimResult.fail("phone_unavailable");
            }
            // 玩家必须实际靠近目标女仆；目标 ID 已唯一绑定女仆，不再猜最近的女仆。
            // 用纯坐标重载计算距离，避免把 EntityMaid→Entity 的跨层级实参转换带入
            // 离屏 JVM 的类验证；距离口径与 Entity#distanceToSqr(Entity) 一致。
            if (player.distanceToSqr(maid.getX(), maid.getY(), maid.getZ())
                    > AgentGoalDelivery.MAX_CLAIM_DISTANCE_SQ) {
                return ClaimResult.fail("player_too_far");
            }
            AgentGoalProgress.Baseline current = inventorySnapshot(maid);
            if (!current.valid()) {
                return ClaimResult.fail(current.reason());
            }
            AgentGoalProgress.Report report = AgentGoalProgress.evaluate(goal.contract(),
                    goal.baseline(), goal.ownerUuid(), goal.maidUuid(), goal.id(),
                    current.counts(), goal.deliveries());
            AgentGoalDelivery.Result claim = AgentGoalDelivery.claim(maid, player, goal, report);
            if (!claim.ok()) {
                return ClaimResult.fail(claim.reason());
            }
            // 收据与库存扣除一一对应后才写回目标并 setDirty；完成目标的冻结证据保持不变。
            AgentGoal updated = goal.withDeliveries(claim.receipts());
            state.goals.put(maid.getUUID(), updated);
            persist(server, updated);
            return new ClaimResult(true, claim.reason(), claim.totalCount(), claim.itemTypes());
        }
    }

    /**
     * 在匹配的当前目标下排队一个导航动作。先复核目标身份、边界、距离和已加载区块，
     * 再用女仆原版导航生成并接管一条自己的路径；外部路径存在时拒绝，旧动作只在
     * 自己仍拥有路径时停止。返回 accepted 与不可复用的 action_id。
     */
    public static String navigate(HuhuTalkChatCallback callback, String goalId, int x, int y, int z) {
        return runWithActiveSession(callback, () -> navigateLocked(callback, goalId, x, y, z));
    }

    private static String navigateLocked(HuhuTalkChatCallback callback, String goalId, int x, int y, int z) {
        Validation validation = validate(callback);
        if (!validation.ok()) {
            return AgentGoalJson.error(validation.reason());
        }
        if (goalId == null || goalId.isBlank()) {
            return AgentGoalJson.error("goal_id_required");
        }
        EntityMaid maid = validation.maid();
        if (!(maid.level() instanceof ServerLevel level)) {
            return AgentGoalJson.error("maid_unavailable");
        }
        PerServer state = state(validation.server());
        synchronized (state) {
            long now = validation.server().overworld().getGameTime();
            purgeExpired(validation.server(), state);
            AgentGoal goal = state.goals.get(maid.getUUID());
            if (goal == null) {
                return AgentGoalJson.error("no_active_goal");
            }
            String binding = goalBindingReason(goal, validation);
            if (binding != null) {
                return AgentGoalJson.error(binding);
            }
            if (!goal.id().equals(goalId)) {
                return AgentGoalJson.error("goal_id_mismatch");
            }
            if (goal.status().terminal()) {
                return AgentGoalJson.error("goal_not_active");
            }
            String invalid = goalInvalidReason(goal, validation);
            if (invalid != null) {
                markTerminal(validation.server(), state, goal,
                        terminalStatusFor(invalid), invalid, maid, now);
                return AgentGoalJson.error("goal_invalidated");
            }
            NavigationAttempt attempt = navigateValidated(state, level, maid, goal,
                    new BlockPos(x, y, z), now);
            if (!attempt.ok()) {
                return AgentGoalJson.error(attempt.reason(), goal.id());
            }
            return acceptedNavigationJson(goal, attempt);
        }
    }

    /**
     * 已通过目标身份/在线主人/女仆/手机校验后的唯一导航执行段。工具入口与后台续跑都走
     * 这里，避免出现第二套导航器或不同的边界判断。
     */
    private static NavigationAttempt navigateValidated(PerServer state, ServerLevel level,
                                                       EntityMaid maid, AgentGoal goal,
                                                       BlockPos target, long now) {
        if (!level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)) {
            return NavigationAttempt.fail("target_out_of_bounds");
        }
        if (maid.blockPosition().distSqr(target)
                > AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE) {
            return NavigationAttempt.fail("target_too_far");
        }
        if (!AgentNavigation.isChunkLoaded(level, maid.blockPosition())) {
            return NavigationAttempt.fail("maid_chunk_unloaded");
        }
        if (!AgentNavigation.isChunkLoaded(level, target)) {
            return NavigationAttempt.fail("target_chunk_unloaded");
        }

        PathNavigation navigation = maid.getNavigation();
        AgentNavigation existing = state.actions.get(maid.getUUID());
        Path currentPath = navigation.getPath();
        if (currentPath != null && !navigation.isDone()) {
            boolean own = existing != null && existing.running() && existing.owns(navigation);
            if (!own) {
                return NavigationAttempt.fail("external_navigation");
            }
        }
        // 每女仆只保留一个活动动作；旧动作被新动作取代时给实际终止原因，
        // 并且只停止本动作仍拥有的路径。
        cancelActiveAction(state, maid.getUUID(), "superseded", maid, now);

        AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, target);
        if (!route.ok()) {
            return NavigationAttempt.fail(route.failureReason());
        }
        AgentNavigation action = new AgentNavigation(UUID.randomUUID().toString(), goal.id(),
                maid.getUUID(), level.dimension(), target, now);
        navigation.moveTo(route.path(), NAVIGATION_SPEED);
        Path actualPath = navigation.getPath();
        if (actualPath == null) {
            navigation.stop();
            return NavigationAttempt.fail("navigation_failed");
        }
        action.attachPath(actualPath);
        state.actions.put(maid.getUUID(), action);
        // 工具入口的受理也要通知续跑状态机：前台已经有一个真实动作在跑时，
        // 首轮后台规划必须等它的终态，而不是再叠一个决策。
        AgentDecisionLoop.onNavigationAccepted(level.getServer(), maid.getUUID(),
                goal.id(), action.actionId(), now);
        return new NavigationAttempt(true, "", action.actionId(),
                target.getX(), target.getY(), target.getZ());
    }

    private static String acceptedNavigationJson(AgentGoal goal, NavigationAttempt attempt) {
        return "{\"ok\":true,\"status\":\"accepted\",\"goal_id\":\""
                + AgentGoalJson.escape(goal.id()) + "\",\"action_id\":\""
                + AgentGoalJson.escape(attempt.actionId()) + "\",\"target\":{\"x\":"
                + attempt.x() + ",\"y\":" + attempt.y() + ",\"z\":" + attempt.z() + "}}";
    }

    /**
     * 后台续跑入口：直接从当前目标、在线主人和在线女仆重建可信上下文，再复用
     * {@link #navigateValidated} 的同一执行段。返回稳定结果而不是模型可伪造的文本。
     */
    static NavigationAttempt navigateForGoal(MinecraftServer server, UUID maidId, String goalId,
                                             int x, int y, int z) {
        if (server == null || !server.isSameThread()) {
            return NavigationAttempt.fail("not_server_thread");
        }
        PerServer state = existingState(server);
        if (state == null) {
            return NavigationAttempt.fail("no_active_goal");
        }
        synchronized (state) {
            long now = server.overworld().getGameTime();
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) {
                return NavigationAttempt.fail("no_active_goal");
            }
            if (!goal.id().equals(goalId)) {
                return NavigationAttempt.fail("goal_id_mismatch");
            }
            java.util.Optional<BackgroundContext> context = backgroundContext(server, maidId, goalId);
            if (context.isEmpty()) {
                return NavigationAttempt.fail("goal_invalidated");
            }
            BackgroundContext ctx = context.get();
            return navigateValidated(state, ctx.level(), ctx.maid(), goal,
                    new BlockPos(x, y, z), Math.max(now, ctx.now()));
        }
    }

    /**
     * 按目标标识重建当前仍可信的后台上下文。任何身份、归属、手机、维度或期限变化都返回空，
     * 调用方据此停止后续请求/世界写入。
     */
    static java.util.Optional<BackgroundContext> backgroundContext(MinecraftServer server,
                                                                   UUID maidId, String goalId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return java.util.Optional.empty();
        }
        PerServer state = existingState(server);
        if (state == null) {
            return java.util.Optional.empty();
        }
        synchronized (state) {
            long now = server.overworld().getGameTime();
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId)) {
                return java.util.Optional.empty();
            }
            EntityMaid maid = findMaidForGoal(server, goal);
            if (maid == null) {
                return java.util.Optional.empty();
            }
            if (goalInvalidReasonForTick(goal, maid, server, now) != null) {
                return java.util.Optional.empty();
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(goal.ownerUuid());
            if (owner == null || !owner.isAlive() || owner.getServer() != server) {
                return java.util.Optional.empty();
            }
            ServerLevel level = server.getLevel(goal.dimension());
            if (level == null) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(new BackgroundContext(goal, owner, maid, level, now));
        }
    }

    /** 主线程捕获规划所需的薄快照：目标原话与既有有界观察，不持有世界对象。 */
    static java.util.Optional<PlanningSnapshot> captureForPlanning(MinecraftServer server,
                                                                   UUID maidId, String goalId) {
        java.util.Optional<BackgroundContext> maybe = backgroundContext(server, maidId, goalId);
        if (maybe.isEmpty()) {
            return java.util.Optional.empty();
        }
        BackgroundContext ctx = maybe.get();
        PerServer state = existingState(server);
        if (state == null) {
            return java.util.Optional.empty();
        }
        synchronized (state) {
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId) || goal.status().terminal()) {
                return java.util.Optional.empty();
            }
            AgentGoalProgress.Report report = evaluateProgress(goal, ctx.maid());
            if (report.complete()) {
                // 这是既有的服务端调度入口：先冻结完成证据并停止旧行动，然后不再
                // 产生下一轮规划快照，避免对已完成目标继续请求模型。
                markCompleted(server, state, goal, report, ctx.maid(), ctx.now());
                return java.util.Optional.empty();
            }
            String observation = AgentGoalObservation.build(goal, ctx.maid(),
                    state.actions.get(maidId), state.terminals.get(maidId),
                    resourceFactJson(state, goal, maidId),
                    activeSmeltJson(state, goal, maidId, ctx.level()), report);
            return java.util.Optional.of(new PlanningSnapshot(goal.id(), maidId,
                    goal.requestText(), observation));
        }
    }

    /** 按目标维度与 UUID 查找在线女仆；不遍历全服实体。 */
    private static EntityMaid findMaidForGoal(MinecraftServer server, AgentGoal goal) {
        ServerLevel level = server.getLevel(goal.dimension());
        if (level == null) {
            return null;
        }
        Entity entity = level.getEntity(goal.maidUuid());
        return entity instanceof EntityMaid maid && !maid.isRemoved() && maid.isAlive()
                ? maid : null;
    }

    /**
     * 在匹配的当前目标下执行一次有界的近距铁矿开采。先复用导航同一套目标身份、边界、
     * 距离与已加载区块判断，并拒绝任何仍在运行的导航；随后由 {@link AgentMineAction}
     * 复核铁矿石标签、可见通道、主手镐与破坏许可后，才产生一次真实的方块破坏、掉落
     * 和拾取。失败路径在破坏前返回，不写世界。
     */
    public static String mine(HuhuTalkChatCallback callback, String goalId, int x, int y, int z) {
        return runWithActiveSession(callback, () -> mineLocked(callback, goalId, x, y, z));
    }

    private static String mineLocked(HuhuTalkChatCallback callback, String goalId, int x, int y, int z) {
        Validation validation = validate(callback);
        if (!validation.ok()) {
            return AgentGoalJson.error(validation.reason());
        }
        if (goalId == null || goalId.isBlank()) {
            return AgentGoalJson.error("goal_id_required");
        }
        EntityMaid maid = validation.maid();
        if (!(maid.level() instanceof ServerLevel level)) {
            return AgentGoalJson.error("maid_unavailable");
        }
        PerServer state = state(validation.server());
        synchronized (state) {
            long now = validation.server().overworld().getGameTime();
            purgeExpired(validation.server(), state);
            AgentGoal goal = state.goals.get(maid.getUUID());
            if (goal == null) {
                return AgentGoalJson.error("no_active_goal");
            }
            String binding = goalBindingReason(goal, validation);
            if (binding != null) {
                return AgentGoalJson.error(binding);
            }
            if (!goal.id().equals(goalId)) {
                return AgentGoalJson.error("goal_id_mismatch");
            }
            if (goal.status().terminal()) {
                return AgentGoalJson.error("goal_not_active");
            }
            String invalid = goalInvalidReason(goal, validation);
            if (invalid != null) {
                markTerminal(validation.server(), state, goal,
                        terminalStatusFor(invalid), invalid, maid, now);
                return AgentGoalJson.error("goal_invalidated");
            }
            BlockPos target = new BlockPos(x, y, z);
            String targetError = targetActionError(state, level, maid, target);
            if (targetError != null) {
                return AgentGoalJson.error(targetError, goal.id());
            }
            return AgentMineAction.execute(level, maid, goal, target);
        }
    }

    /**
     * 采集共用的位置/区块/串行复核：与旧铁矿路径保持同一顺序和稳定原因。
     * 返回 null 表示位置可继续交给资源动作做类型、工具与可见性复核。
     */
    private static String targetActionError(PerServer state, ServerLevel level, EntityMaid maid,
                                            BlockPos target) {
        if (!level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)) {
            return "target_out_of_bounds";
        }
        if (maid.getEyePosition().distanceToSqr(
                target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D)
                > AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH) {
            return "target_too_far";
        }
        if (!AgentNavigation.isChunkLoaded(level, maid.blockPosition())) {
            return "maid_chunk_unloaded";
        }
        if (!AgentNavigation.isChunkLoaded(level, target)) {
            return "target_chunk_unloaded";
        }
        // 本目标自己的导航与任何外部导航都必须先结束；采集不会替换或停止别人的路径。
        return actionExclusiveError(state, maid);
    }

    /** 装备/采集都要求当前没有运行中的导航，保证后台每次只有一个动作。 */
    private static String actionExclusiveError(PerServer state, EntityMaid maid) {
        AgentNavigation existing = state.actions.get(maid.getUUID());
        PathNavigation navigation = maid.getNavigation();
        Path currentPath = navigation.getPath();
        if (currentPath != null && !navigation.isDone()) {
            boolean own = existing != null && existing.running();
            return own ? "navigation_in_progress" : "external_navigation";
        }
        if (existing != null && existing.running()) {
            return "navigation_in_progress";
        }
        return null;
    }

    /**
     * 后台采集入口：从当前目标、在线主人和在线女仆重建可信上下文，先复用导航/挖铁同一套
     * 权限、边界、距离、已加载区块与串行判断，再由 {@link AgentResourceAction} 复核资源类型、
     * 主手工具和可见通道。无论成功或失败，结果都记为当前目标的下一轮观察事实。
     */
    static ResourceAttempt gatherForGoal(MinecraftServer server, UUID maidId, String goalId,
                                         AgentResourceAction.Kind resource) {
        var context = backgroundContext(server, maidId, goalId).orElse(null);
        if (context == null) {
            return ResourceAttempt.fail("goal_invalidated");
        }
        var maid = context.maid();
        var eye = maid.getEyePosition();
        var visible = AgentOreObservation.scanResources(context.level(), maid.blockPosition(), eye);
        var positions = resource == AgentResourceAction.Kind.IRON_ORE
                ? visible.ironScan().samples().stream().map(AgentOreObservation.Sample::position)
                : visible.resources().stream()
                        .filter(sample -> resource.id().equals(sample.kind()))
                        .map(AgentOreObservation.ResourceSample::position);
        double reach = AgentResourceAction.MAX_REACH;
        BlockPos target = positions
                .filter(pos -> eye.distanceToSqr(pos.getCenter()) <= reach * reach)
                .min(java.util.Comparator.comparingDouble(pos -> eye.distanceToSqr(pos.getCenter())))
                .orElse(null);
        if (target == null) {
            return ResourceAttempt.fail("no_visible_" + resource.id() + "_in_reach");
        }
        ResourceAttempt attempt = gatherForGoal(server, maidId, goalId, target.getX(), target.getY(), target.getZ());
        if (attempt.ok() || !"wrong_tool".equals(attempt.reason())) {
            return attempt;
        }
        String tool = AgentResourceAction.compatibleBackpackTool(
                maid, resource, context.level().getBlockState(target));
        if (tool == null) {
            return ResourceAttempt.fail(switch (resource) {
                case LOG -> "requires_axe";
                case STONE -> "requires_pickaxe";
                case IRON_ORE -> "requires_stone_or_better_pickaxe";
            });
        }
        ResourceAttempt equipped = equipForGoal(server, maidId, goalId, tool);
        return equipped.ok()
                ? gatherForGoal(server, maidId, goalId, target.getX(), target.getY(), target.getZ())
                : equipped;
    }

    static ResourceAttempt gatherForGoal(MinecraftServer server, UUID maidId, String goalId,
                                         int x, int y, int z) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return ResourceAttempt.fail("not_server_thread");
        }
        PerServer state = existingState(server);
        if (state == null) {
            return ResourceAttempt.fail("no_active_goal");
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) {
                return ResourceAttempt.fail("no_active_goal");
            }
            if (!goal.id().equals(goalId)) {
                return ResourceAttempt.fail("goal_id_mismatch");
            }
            java.util.Optional<BackgroundContext> maybe =
                    backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) {
                return ResourceAttempt.fail("goal_invalidated");
            }
            BackgroundContext context = maybe.get();
            BlockPos target = new BlockPos(x, y, z);
            String targetError = targetActionError(state, context.level(), context.maid(), target);
            if (targetError != null) {
                return ResourceAttempt.fail(targetError);
            }
            AgentResourceAction.Outcome outcome =
                    AgentResourceAction.gather(context.level(), context.maid(), goal, target);
            state.resourceResults.put(maidId, new ResourceFact(goalId, outcome.json()));
            return new ResourceAttempt(outcome.ok(), outcome.reason(), outcome.json());
        }
    }

    /**
     * 后台装备入口：只从女仆普通背包取一份匹配的真实物品交换到主手。身份、目标、串行
     * 状态都复用同一套可信上下文；不读取玩家、隙间箱或创造物品栏，也不产生物品复制。
     */
    static ResourceAttempt equipForGoal(MinecraftServer server, UUID maidId, String goalId,
                                        String itemId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return ResourceAttempt.fail("not_server_thread");
        }
        PerServer state = existingState(server);
        if (state == null) {
            return ResourceAttempt.fail("no_active_goal");
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) {
                return ResourceAttempt.fail("no_active_goal");
            }
            if (!goal.id().equals(goalId)) {
                return ResourceAttempt.fail("goal_id_mismatch");
            }
            java.util.Optional<BackgroundContext> maybe =
                    backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) {
                return ResourceAttempt.fail("goal_invalidated");
            }
            BackgroundContext context = maybe.get();
            String exclusive = actionExclusiveError(state, context.maid());
            if (exclusive != null) {
                return ResourceAttempt.fail(exclusive);
            }
            AgentResourceAction.Outcome outcome =
                    AgentResourceAction.equip(context.maid(), goal, itemId);
            state.resourceResults.put(maidId, new ResourceFact(goalId, outcome.json()));
            return new ResourceAttempt(outcome.ok(), outcome.reason(), outcome.json());
        }
    }

    /**
     * 后台合成入口：真实配方、真实背包投入与结果/余料一次性提交。合成是同步动作，
     * 成功结果直接成为下一轮观察事实。
     */
    static ResourceAttempt craftForGoal(MinecraftServer server, UUID maidId, String goalId,
                                        String recipeId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return ResourceAttempt.fail("not_server_thread");
        }
        PerServer state = existingState(server);
        if (state == null) {
            return ResourceAttempt.fail("no_active_goal");
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) {
                return ResourceAttempt.fail("no_active_goal");
            }
            if (!goal.id().equals(goalId)) {
                return ResourceAttempt.fail("goal_id_mismatch");
            }
            java.util.Optional<BackgroundContext> maybe =
                    backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) {
                return ResourceAttempt.fail("goal_invalidated");
            }
            BackgroundContext context = maybe.get();
            String exclusive = actionExclusiveError(state, context.maid());
            if (exclusive != null) {
                return ResourceAttempt.fail(exclusive);
            }
            AgentCraftAction.Outcome outcome = AgentCraftAction.craft(
                    context.level(), context.maid(), goal, recipeId);
            state.resourceResults.put(maidId, new ResourceFact(goalId, outcome.json()));
            return new ResourceAttempt(outcome.ok(), outcome.reason(), outcome.json());
        }
    }

    /**
     * 后台放置入口：只允许工作台/熔炉，复用位置、区块、距离与串行校验后，由
     * {@link AgentCraftAction} 再做 TLM canPlaceBlock 保护与真实背包扣除。
     */
    static ResourceAttempt placeForGoal(MinecraftServer server, UUID maidId, String goalId,
                                        String itemId, int x, int y, int z) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return ResourceAttempt.fail("not_server_thread");
        }
        PerServer state = existingState(server);
        if (state == null) {
            return ResourceAttempt.fail("no_active_goal");
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) {
                return ResourceAttempt.fail("no_active_goal");
            }
            if (!goal.id().equals(goalId)) {
                return ResourceAttempt.fail("goal_id_mismatch");
            }
            java.util.Optional<BackgroundContext> maybe =
                    backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) {
                return ResourceAttempt.fail("goal_invalidated");
            }
            BackgroundContext context = maybe.get();
            BlockPos target = new BlockPos(x, y, z);
            String targetError = targetActionError(state, context.level(), context.maid(), target);
            if (targetError != null) {
                return ResourceAttempt.fail(targetError);
            }
            AgentCraftAction.Outcome outcome = AgentCraftAction.place(
                    context.level(), context.maid(), goal, itemId, x, y, z);
            state.resourceResults.put(maidId, new ResourceFact(goalId, outcome.json()));
            return new ResourceAttempt(outcome.ok(), outcome.reason(), outcome.json());
        }
    }

    /**
     * 后台烧炼入口：只接受完全空的普通熔炉，真实放入一份矿物与一份燃料后登记任务。
     * 实际完成由 {@link #tickFurnaces} 的服务端 tick 等待真实输出槽，再形成下一轮回执。
     */
    static ResourceAttempt smeltForGoal(MinecraftServer server, UUID maidId, String goalId,
                                        int x, int y, int z, String itemId, String fuelId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return ResourceAttempt.fail("not_server_thread");
        }
        PerServer state = existingState(server);
        if (state == null) {
            return ResourceAttempt.fail("no_active_goal");
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) {
                return ResourceAttempt.fail("no_active_goal");
            }
            if (!goal.id().equals(goalId)) {
                return ResourceAttempt.fail("goal_id_mismatch");
            }
            java.util.Optional<BackgroundContext> maybe =
                    backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) {
                return ResourceAttempt.fail("goal_invalidated");
            }
            BackgroundContext context = maybe.get();
            BlockPos target = new BlockPos(x, y, z);
            String targetError = targetActionError(state, context.level(), context.maid(), target);
            if (targetError != null) {
                return ResourceAttempt.fail(targetError);
            }
            if (state.furnaceJobs.containsKey(maidId)) {
                return ResourceAttempt.fail("smelt_in_progress");
            }
            for (AgentFurnaceAction.Job job : state.furnaceJobs.values()) {
                if (job.pos().equals(target)
                        && job.dimension().equals(context.level().dimension())) {
                    return ResourceAttempt.fail("furnace_in_use");
                }
            }
            AgentFurnaceAction.Start start = AgentFurnaceAction.start(
                    context.level(), context.maid(), goal, target, itemId, fuelId);
            if (!start.ok()) {
                return ResourceAttempt.fail(start.reason());
            }
            state.furnaceJobs.put(maidId, start.job());
            state.resourceResults.put(maidId, new ResourceFact(goalId, start.json()));
            return new ResourceAttempt(true, "", start.json());
        }
    }

    /**
     * 一次性读取并移除指定仍活动目标的下一份生产完成回执；读取后为空，重复读取不会
     * 再次唤醒规划。只有真实熔炉输出被回收/尝试回收后才写入。
     */
    static Optional<ResourceOutcome> pollResourceOutcome(MinecraftServer server,
                                                         UUID maidId, String goalId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return Optional.empty();
        }
        PerServer state = existingState(server);
        if (state == null) {
            return Optional.empty();
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId)) {
                return Optional.empty();
            }
            ResourceOutcome outcome = state.resourceOutcomes.get(maidId);
            if (outcome == null || !goalId.equals(outcome.goalId())) {
                return Optional.empty();
            }
            state.resourceOutcomes.remove(maidId);
            return Optional.of(outcome);
        }
    }

    /**
     * 一次性读取并移除指定仍活动目标的下一份导航终态回执。同一导航只在服务端真正结束后
     * 产生一份回执，读取成功后再读返回空；目标不存在、标识不匹配、已移除或非服务端主线程
     * 都明确返回空。只为后续续跑提供输入，不发起任何模型请求。
     */
    public static Optional<AgentActionOutcome> pollNavigationOutcome(MinecraftServer server,
                                                                    UUID maidId, String goalId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || !server.isSameThread()) {
            return Optional.empty();
        }
        PerServer state = existingState(server);
        if (state == null) {
            return Optional.empty();
        }
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId)) {
                return Optional.empty();
            }
            return Optional.ofNullable(state.outcomes.poll(goalId));
        }
    }

    /**
     * 当前服务器线程上该女仆是否仍持有有效 Agent 目标。只读既有目标表，供区块票据
     * 选择加载半径；不创建状态、不遍历世界、不加载区块。复核复用 tick 路径的
     * UUID/主人/stableId/维度/手机与游戏刻判断，失效目标不会继续扩大票据。
     */
    public static boolean hasActiveGoal(EntityMaid maid) {
        if (maid == null || !(maid.level() instanceof ServerLevel level)) {
            return false;
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return false;
        }
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state == null) {
            return false;
        }
        synchronized (state) {
            AgentGoal goal = state.goals.get(maid.getUUID());
            return goal != null && goalInvalidReasonForTick(
                    goal, maid, server, server.overworld().getGameTime()) == null;
        }
    }

    /**
     * 当前目标是否仍有一个真实导航动作在运行。后台续跑在旧动作终态到达、但新动作仍在跑时
     * 只记录事实并继续等待，不能叠加第二个决策。
     */
    static boolean hasRunningNavigation(MinecraftServer server, UUID maidId, String goalId) {
        if (server == null || maidId == null || goalId == null || !server.isSameThread()) {
            return false;
        }
        PerServer state = existingState(server);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            AgentNavigation action = state.actions.get(maidId);
            if (action == null || !action.running() || !goalId.equals(action.goalId())) {
                return false;
            }
            AgentGoal goal = state.goals.get(maidId);
            return goal != null && goal.id().equals(goalId);
        }
    }

    /**
     * 每 tick 只按活动动作的实体 UUID 与维度查找实体，不遍历实体、不创建新状态表。
     * 动作先绑定当前 goalId：旧代次仅结束自己的导航；到期与确认的永久身份/归属失效
     * 走持久终态；维度/实体暂时缺失或主人/手机暂时不可用时只停动作并保留目标与核验队列。
     */
    public static void tick(MinecraftServer server) {
        if (server == null || !server.isSameThread()) {
            return;
        }
        tickActions(server);
        tickFurnaces(server);
        // 完成/过期核验属于目标自身生命周期，独立于后台规划是否还能发下一次模型请求；
        // 每 tick 最多核验一个目标，按队列轮转，避免全目标/全库存扫描。
        tickGoalVerification(server);
        // 即使没有运行中的导航，也要推进“目标已登记、等待普通手机回合结束/终态唤醒”的
        // 后台续跑状态；没有目标时该调用只做一次只读查表。
        AgentDecisionLoop.tick(server);
    }

    /**
     * 服务端目标的公平轮询核验：每 {@link #VERIFY_INTERVAL_TICKS} 游戏刻至多核验一个
     * 活动目标，核验后重新排到队尾，因此 N 个活动目标各自在 O(N) 个间隔内被核验一次。
     * 它与模型请求、冷却、预算和 {@code GoalRun} 是否存在完全无关；只读取当前已加载
     * 女仆的既有背包/装备，不加载区块、不遍历世界。恢复目标仅登记后进入同一队列。
     */
    private static void tickGoalVerification(MinecraftServer server) {
        PerServer state = state(server);
        synchronized (state) {
            long now = server.overworld().getGameTime();
            if (now < state.nextVerifyTick || state.verifyQueue.isEmpty()) {
                return;
            }
            state.nextVerifyTick = now + VERIFY_INTERVAL_TICKS;
            UUID maidId = state.verifyQueue.pollFirst();
            if (maidId == null) {
                return;
            }
            state.verifyQueued.remove(maidId);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || goal.status().terminal()) {
                // 取消/替换/完成后的旧队列项直接丢弃；当前活动目标由 begin/恢复重新入队。
                return;
            }
            // 期限只按绝对游戏刻判断，先于所有者/手机等在线条件收口；否则所有者长期
            // 离线时过期目标会一直滞留。查找女仆不加载区块。
            long age = now - goal.createdGameTime();
            if (age < 0L || age > GOAL_TTL_TICKS) {
                markTerminal(server, state, goal, AgentGoal.Status.EXPIRED, "goal_expired",
                        findMaidForGoal(server, goal), now);
                return;
            }
            EntityMaid maid = findMaidForGoal(server, goal);
            if (maid == null) {
                // 女仆所在区块未加载时不核验、不加载区块；重新排队，稍后公平重试。
                enqueueVerification(state, maidId);
                return;
            }
            String invalid = goalInvalidReasonForTick(goal, maid, server, now);
            if (invalid != null) {
                if ("goal_expired".equals(invalid)) {
                    // 期限是生命周期事实，可以在这里收口。
                    markTerminal(server, state, goal, AgentGoal.Status.EXPIRED, invalid, maid, now);
                } else {
                    // 所有者离线、手机暂缺、维度/代次变化等可能只是暂时状态：后台轮询
                    // 不得因此持久终结目标，更不得完成；保留状态，稍后公平重试。
                    enqueueVerification(state, maidId);
                }
                return;
            }
            AgentGoalProgress.Report report = evaluateProgress(goal, maid);
            if (report.complete()) {
                markCompleted(server, state, goal, report, maid, now);
                return;
            }
            enqueueVerification(state, maidId);
        }
    }

    /** 队列去重：同一女仆在队列中最多一项，保持轮转公平。 */
    private static void enqueueVerification(PerServer state, UUID maidId) {
        if (maidId != null && state.verifyQueued.add(maidId)) {
            state.verifyQueue.addLast(maidId);
        }
    }

    /** 目标离开活动表时移除其核验排队项；残留队列项也会在出队时被跳过。 */
    private static void dequeueVerification(PerServer state, UUID maidId) {
        if (maidId != null && state.verifyQueued.remove(maidId)) {
            state.verifyQueue.remove(maidId);
        }
    }

    /**
     * 用服务端 tick 等待真实熔炉输出，不阻塞、不加速。任务只在输出槽出现预期产物后
     * 形成一次回执；取消/目标失效只移除跟踪，炉内物品原样保留。
     */
    private static void tickFurnaces(MinecraftServer server) {
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.furnaceJobs.isEmpty()) {
                return;
            }
            long now = server.overworld().getGameTime();
            for (Map.Entry<UUID, AgentFurnaceAction.Job> entry
                    : new ArrayList<>(state.furnaceJobs.entrySet())) {
                UUID maidId = entry.getKey();
                AgentFurnaceAction.Job job = entry.getValue();
                AgentGoal goal = state.goals.get(maidId);
                if (goal == null || !goal.id().equals(job.goalId())) {
                    state.furnaceJobs.remove(maidId);
                    continue;
                }
                ServerLevel level = server.getLevel(job.dimension());
                EntityMaid maid = findMaidForGoal(server, goal);
                if (level == null || maid == null
                        || goalInvalidReasonForTick(goal, maid, server, now) != null) {
                    state.furnaceJobs.remove(maidId);
                    continue;
                }
                AgentFurnaceAction.TickResult result = AgentFurnaceAction.tick(level, maid, job, now);
                if (!result.done()) {
                    continue;
                }
                state.furnaceJobs.remove(maidId);
                state.resourceResults.put(maidId, new ResourceFact(job.goalId(), result.json()));
                state.resourceOutcomes.put(maidId, new ResourceOutcome(
                        job.goalId(), job.actionId(), result.status(), result.reason()));
            }
        }
    }

    private static void tickActions(MinecraftServer server) {
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.actions.isEmpty()) {
                return;
            }
            long now = server.overworld().getGameTime();
            for (AgentNavigation action : new ArrayList<>(state.actions.values())) {
                tickAction(server, state, action, now);
            }
        }
    }

    /**
     * 导航动作在服务端 tick 的处理分类：先核验动作仍绑定当前 goalId，再区分确认的
     * 永久身份/归属失效与可能恢复的临时不可用。未知原因按临时保留，避免把可恢复
     * 状态误写成持久终态。
     */
    enum NavigationDisposition {
        CURRENT,
        STALE,
        TEMPORARY_UNAVAILABLE,
        PERMANENT_INVALIDATION,
        EXPIRED,
        TERMINAL_GOAL
    }

    static NavigationDisposition navigationDisposition(boolean sameGoal,
                                                       boolean dimensionAvailable,
                                                       boolean entityAvailable,
                                                       String invalidReason) {
        if (!sameGoal) {
            return NavigationDisposition.STALE;
        }
        if (!dimensionAvailable || !entityAvailable) {
            return NavigationDisposition.TEMPORARY_UNAVAILABLE;
        }
        if (invalidReason == null) {
            return NavigationDisposition.CURRENT;
        }
        return switch (invalidReason) {
            case "goal_expired" -> NavigationDisposition.EXPIRED;
            case "goal_not_active" -> NavigationDisposition.TERMINAL_GOAL;
            case "owner_changed", "stable_id_mismatch", "entity_mismatch" ->
                    NavigationDisposition.PERMANENT_INVALIDATION;
            default -> NavigationDisposition.TEMPORARY_UNAVAILABLE;
        };
    }

    private static void tickAction(MinecraftServer server, PerServer state, AgentNavigation action, long now) {
        // 先绑定动作与当前目标代次，再处理任何失效分支；迟到动作不得触碰新目标。
        AgentGoal goal = state.goals.get(action.maidUuid());
        boolean sameGoal = goal != null && goal.id().equals(action.goalId());
        ServerLevel level = server.getLevel(action.dimension());
        EntityMaid maid = null;
        if (level != null) {
            Entity entity = level.getEntity(action.maidUuid());
            if (entity instanceof EntityMaid candidate
                    && !candidate.isRemoved() && candidate.isAlive()) {
                maid = candidate;
            }
        }
        String invalid = sameGoal && maid != null
                ? goalInvalidReasonForTick(goal, maid, server, now) : null;
        NavigationDisposition disposition = navigationDisposition(
                sameGoal, level != null, maid != null, invalid);
        switch (disposition) {
            case STALE -> {
                // 旧代次动作只结束自己的导航，不删除、不作废、不出队当前目标。
                finishAction(state, action, AgentNavigation.Status.CANCELLED,
                        "goal_changed", now, maid, false);
                return;
            }
            case TEMPORARY_UNAVAILABLE -> {
                // 维度/实体暂时查不到、主人离线或暂时无手机：停止本动作并保留同一
                // 存档目标与核验登记；不发布恢复后可能被重放的旧回执。
                String reason = level == null ? "dimension_unavailable"
                        : maid == null ? "entity_lost" : invalid;
                finishAction(state, action, AgentNavigation.Status.CANCELLED,
                        reason, now, maid, false);
                enqueueVerification(state, action.maidUuid());
                return;
            }
            case EXPIRED -> {
                // 真正到期走同一持久终态路径，内存与存档同时收口。
                markTerminal(server, state, goal, AgentGoal.Status.EXPIRED,
                        invalid, maid, now);
                return;
            }
            case PERMANENT_INVALIDATION -> {
                // 已确认的所有者/身份失效同样持久终结，避免内存删除而存档仍为活动。
                markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED,
                        invalid, maid, now);
                return;
            }
            case TERMINAL_GOAL -> {
                finishAction(state, action, AgentNavigation.Status.CANCELLED,
                        invalid, now, maid, false);
                return;
            }
            case CURRENT -> {
            }
        }
        BlockPos target = action.target();
        double dx = maid.getX() - (target.getX() + 0.5D);
        double dz = maid.getZ() - (target.getZ() + 0.5D);
        double dy = maid.getY() - target.getY();
        if (dx * dx + dz * dz <= ARRIVAL_HORIZONTAL_SQ && Math.abs(dy) <= ARRIVAL_VERTICAL) {
            finishAction(state, action, AgentNavigation.Status.ARRIVED, "arrived", now, maid);
            return;
        }
        PathNavigation navigation = maid.getNavigation();
        if (!action.owns(navigation)) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED,
                    "navigation_replaced", now, maid);
            return;
        }
        if (navigation.isDone()) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED,
                    "path_ended_before_target", now, maid);
            return;
        }
        if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid);
        }
    }

    private static String goalInvalidReasonForTick(AgentGoal goal, EntityMaid maid,
                                                   MinecraftServer server, long now) {
        if (goal.status().terminal()) {
            return "goal_not_active";
        }
        ServerPlayer owner = server.getPlayerList().getPlayer(goal.ownerUuid());
        if (owner == null || !owner.isAlive()) {
            return "owner_unavailable";
        }
        if (!goal.maidUuid().equals(maid.getUUID())) {
            return "entity_mismatch";
        }
        if (!goal.dimension().equals(maid.level().dimension())) {
            return "dimension_mismatch";
        }
        if (!(maid instanceof StableIdProvider provider) || !goal.stableId().equals(provider.getStableId())) {
            return "stable_id_mismatch";
        }
        if (!maid.isOwnedBy(owner)) {
            return "owner_changed";
        }
        if (!PhoneHelper.hasPhone(maid)) {
            return "phone_unavailable";
        }
        long age = now - goal.createdGameTime();
        if (age < 0L || age > GOAL_TTL_TICKS) {
            return "goal_expired";
        }
        return null;
    }

    /** 结束一个仍处于活动表中的动作，写最近 terminal summary，并只停止自己拥有的路径。 */
    private static void finishAction(PerServer state, AgentNavigation action, AgentNavigation.Status status,
                                     String reason, long now, EntityMaid maid) {
        finishAction(state, action, status, reason, now, maid, true);
    }

    private static void finishAction(PerServer state, AgentNavigation action, AgentNavigation.Status status,
                                     String reason, long now, EntityMaid maid, boolean publishOutcome) {
        if (action == null || !state.actions.remove(action.maidUuid(), action)) {
            return;
        }
        action.finish(status, reason, now);
        AgentGoal active = state.goals.get(action.maidUuid());
        boolean currentGoal = active != null && active.id().equals(action.goalId());
        // 迟到动作仍结束自己的路径与动作记录，但不覆盖当前代次的最近终态展示。
        if (active == null || currentGoal) {
            state.terminals.put(action.maidUuid(), action);
        }
        // 只有动作仍属于当前活动目标时才产生可消费回执；临时不可用等路径明确不发布
        // 旧回执，恢复前不会被下一次续跑重放。
        if (publishOutcome && currentGoal) {
            state.outcomes.add(action.outcome());
        }
        if (maid != null && action.owns(maid.getNavigation())) {
            maid.getNavigation().stop();
        }
    }

    private static void cancelActiveAction(PerServer state, UUID maidUuid, String reason,
                                           EntityMaid maid, long now) {
        AgentNavigation action = state.actions.get(maidUuid);
        if (action != null) {
            finishAction(state, action, AgentNavigation.Status.CANCELLED, reason, now, maid);
        }
    }

    /**
     * 同一线性化入口：令牌检查与目标读写都在回调监视器内完成。撤销要么先完成并让本操作
     * 被拒绝，要么等待已进入临界区的有界操作结束；新回调替换令牌后旧回调无法再进入。
     * 锁顺序固定为 回调实例 → 全局令牌表 → 服务器状态表 → 单服务器目标表，且不反向。
     */
    private static String runWithActiveSession(HuhuTalkChatCallback callback,
                                               java.util.function.Supplier<String> operation) {
        if (callback == null) {
            return AgentGoalJson.error("invalid_callback");
        }
        java.util.Optional<String> result = callback.runWithActiveAgentSession(operation);
        if (result.isPresent()) {
            return result.get();
        }
        // 令牌已撤销/已被替换；复用校验只读状态、不产生目标副作用，以保留稳定错误原因。
        Validation validation = validate(callback);
        return AgentGoalJson.error(validation.ok() ? "phone_text_capability_required" : validation.reason());
    }

    /** 停服清空；目标与 Agent 会话令牌都不跨服务器、不跨存档残留。 */
    public static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        AgentDecisionLoop.onServerStopping(server);
        HuhuTalkChatCallback.onServerStopping(server);
        synchronized (SERVERS) {
            SERVERS.remove(server);
        }
    }

    /**
     * 把已过期的活动目标转成可读终态，并释放其动作与待消费回执。只用绝对游戏刻
     * 判断年龄，不遍历世界、不加载区块，也不会因观察/重载刷新期限。
     */
    private static void purgeExpired(MinecraftServer server, PerServer state) {
        long now = server.overworld().getGameTime();
        for (AgentGoal goal : new ArrayList<>(state.goals.values())) {
            if (goal.status().terminal()) {
                continue;
            }
            long age = now - goal.createdGameTime();
            if (age < 0L || age > GOAL_TTL_TICKS) {
                markTerminal(server, state, goal, AgentGoal.Status.EXPIRED, "goal_expired",
                        findMaidForGoal(server, goal), now);
            }
        }
    }

    /**
     * 首次访问时从当前存档恢复目标契约与有限验收状态。只恢复数据，不重放动作、
     * 不重启后台规划；后续动作仍经现有身份/实体/手机/维度/代次校验。
     */
    private static void ensureRestored(MinecraftServer server, PerServer state) {
        if (server == null) {
            return;
        }
        synchronized (state) {
            if (state.restored) {
                return;
            }
            state.restored = true;
            for (AgentGoal goal : AgentGoalSavedData.get(server).all()) {
                if (goal.maidUuid() != null) {
                    state.goals.putIfAbsent(goal.maidUuid(), goal);
                    // 恢复只登记状态并交给服务端生命周期核验；不重放动作、不启动后台规划。
                    if (!goal.status().terminal()) {
                        enqueueVerification(state, goal.maidUuid());
                    }
                }
            }
        }
    }

    /** 目标状态变化只写当前存档的目标数据；不存动作或模型请求。 */
    private static void persist(MinecraftServer server, AgentGoal goal) {
        if (server == null || goal == null || !server.isSameThread()) {
            return;
        }
        AgentGoalSavedData.get(server).put(goal);
    }

    /** 终态仍可读回，但不再允许旧动作或旧回执占用它。 */
    private static AgentGoal markTerminal(MinecraftServer server, PerServer state, AgentGoal goal,
                                          AgentGoal.Status status, String reason,
                                          EntityMaid maid, long now) {
        if (goal == null || goal.status().terminal()) {
            return goal;
        }
        state.goals.remove(goal.maidUuid(), goal);
        dequeueVerification(state, goal.maidUuid());
        cancelActiveAction(state, goal.maidUuid(), reason, maid, now);
        discardOutcomes(state, goal.id());
        AgentGoal terminal = goal.withStatus(status, reason, now);
        state.goals.put(terminal.maidUuid(), terminal);
        persist(server, terminal);
        return terminal;
    }

    /**
     * 完成终态由服务端行动/调度入口提交：保存每项已验证进度并停止旧行动，
     * 之后观察/回读只读该证据，不再随库存变化重算。
     */
    private static AgentGoal markCompleted(MinecraftServer server, PerServer state, AgentGoal goal,
                                           AgentGoalProgress.Report report, EntityMaid maid, long now) {
        if (goal == null || goal.status().terminal() || report == null || !report.complete()) {
            return goal;
        }
        state.goals.remove(goal.maidUuid(), goal);
        dequeueVerification(state, goal.maidUuid());
        cancelActiveAction(state, goal.maidUuid(), "requirements_met", maid, now);
        discardOutcomes(state, goal.id());
        AgentGoal terminal = goal.withCompletion(report.items(), "requirements_met", now);
        state.goals.put(terminal.maidUuid(), terminal);
        persist(server, terminal);
        return terminal;
    }

    private static AgentGoal.Status terminalStatusFor(String reason) {
        return "goal_expired".equals(reason)
                ? AgentGoal.Status.EXPIRED : AgentGoal.Status.INVALIDATED;
    }

    /**
     * 只在明确范围内读取真实物品：女仆可用背包与已装备的主手/副手/护甲。
     * 背包处理器与装备槽不混用，聚合只看物品注册 ID，避免槽位别名重复。
     */
    private static AgentGoalProgress.Baseline inventorySnapshot(EntityMaid maid) {
        if (maid == null) {
            return AgentGoalProgress.Baseline.unavailable("maid_unavailable");
        }
        Object maybeHandler = maid.getAvailableBackpackInv();
        if (!(maybeHandler instanceof IItemHandler handler)) {
            return AgentGoalProgress.Baseline.unavailable("backpack_unavailable");
        }
        Map<String, Integer> counts = new TreeMap<>();
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            addCount(counts, handler.getStackInSlot(slot));
        }
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            addCount(counts, maid.getItemBySlot(slot));
        }
        return AgentGoalProgress.Baseline.of(counts);
    }

    private static void addCount(Map<String, Integer> counts, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (itemId == null) {
            return;
        }
        counts.merge(itemId.toString(), stack.getCount(), AgentGoalService::addCapped);
    }

    private static int addCapped(int left, int right) {
        long sum = (long) left + (long) right;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private static AgentGoalProgress.Report evaluateProgress(AgentGoal goal, EntityMaid maid) {
        AgentGoalProgress.Baseline current = inventorySnapshot(maid);
        return AgentGoalProgress.evaluate(goal.contract(), goal.baseline(), goal.ownerUuid(),
                goal.maidUuid(), goal.id(), current.valid() ? current.counts() : null,
                goal.deliveries());
    }

    /**
     * 观察用的只读进度：完成终态只读持久证据；取消/过期/失效不读可变库存；
     * 活动目标按当前库存对账，但“数量已到”只显示为待服务端核验，不显示完成。
     */
    private static AgentGoalProgress.Report progressForObservation(AgentGoal goal, EntityMaid maid) {
        if (goal.status() == AgentGoal.Status.COMPLETED) {
            return AgentGoalProgress.completedReport(goal.contract(), goal.completionEvidence());
        }
        if (goal.status().terminal()) {
            return AgentGoalProgress.terminalReport(goal.contract());
        }
        return AgentGoalProgress.pendingVerification(evaluateProgress(goal, maid));
    }

    private static PerServer state(MinecraftServer server) {
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.computeIfAbsent(server, ignored -> new PerServer());
        }
        ensureRestored(server, state);
        return state;
    }

    /** 只读已有服务器状态；用于不会自行创建状态的查询/消费入口。 */
    private static PerServer existingState(MinecraftServer server) {
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state != null) {
            ensureRestored(server, state);
        }
        return state;
    }

    /** 目标离开活动表时清除其内部待消费回执；公开的最近终态展示不受影响。 */
    private static void discardOutcomes(PerServer state, String goalId) {
        if (goalId != null) {
            state.outcomes.discard(goalId);
            state.resourceResults.entrySet().removeIf(entry -> goalId.equals(entry.getValue().goalId()));
            state.resourceOutcomes.entrySet().removeIf(entry -> goalId.equals(entry.getValue().goalId()));
            // 只丢弃炉子任务，不触碰炉内物品；未领产出继续留在炉内，不会重复发放。
            state.furnaceJobs.entrySet().removeIf(entry -> goalId.equals(entry.getValue().goalId()));
        }
    }

    /** 只返回仍属于当前目标的最近一次采集/装备结果，避免旧目标结果冒充新目标进展。 */
    private static String resourceFactJson(PerServer state, AgentGoal goal, UUID maidId) {
        ResourceFact fact = state.resourceResults.get(maidId);
        return fact != null && goal.id().equals(fact.goalId()) ? fact.json() : null;
    }

    /** 只展示当前目标自己的熔炉任务事实，不读取未加载区块。 */
    private static String activeSmeltJson(PerServer state, AgentGoal goal, UUID maidId,
                                          ServerLevel level) {
        AgentFurnaceAction.Job job = state.furnaceJobs.get(maidId);
        if (job == null || !goal.id().equals(job.goalId())) {
            return null;
        }
        return AgentFurnaceAction.describe(level, job, level.getGameTime());
    }

    /**
     * 记录本身与本次可信回调是否同一代授权主体。只校验所有者、stableId、女仆 UUID
     * 与维度；不读取目标 ID 文本、原话或进度，也不产生副作用。终态披露同样使用它。
     */
    private static String goalBindingReason(AgentGoal goal, Validation validation) {
        if (goal == null || validation == null || !validation.ok()) {
            return "invalid_callback";
        }
        EntityMaid maid = validation.maid();
        if (goal.ownerUuid() == null
                || !goal.ownerUuid().equals(validation.owner().getUUID())) {
            return "owner_changed";
        }
        if (goal.maidUuid() == null || !goal.maidUuid().equals(maid.getUUID())) {
            return "entity_mismatch";
        }
        if (!(maid instanceof StableIdProvider provider)
                || goal.stableId() == null || !goal.stableId().equals(provider.getStableId())) {
            return "stable_id_mismatch";
        }
        if (goal.dimension() == null || !goal.dimension().equals(maid.level().dimension())) {
            return "dimension_mismatch";
        }
        return null;
    }

    /**
     * 目标是否仍对应当前已验证的实体/主人/维度/手机。期限与后台统一使用主世界绝对
     * 游戏刻，避免不同维度游戏刻差异改变同一目标的过期判断。返回 null 表示仍有效。
     */
    private static String goalInvalidReason(AgentGoal goal, Validation validation) {
        if (goal.status().terminal()) {
            return "goal_not_active";
        }
        String binding = goalBindingReason(goal, validation);
        if (binding != null) {
            return binding;
        }
        EntityMaid maid = validation.maid();
        if (!PhoneHelper.hasPhone(maid)) {
            return "phone_unavailable";
        }
        long age = validation.server().overworld().getGameTime() - goal.createdGameTime();
        if (age < 0L || age > GOAL_TTL_TICKS) {
            return "goal_expired";
        }
        return null;
    }

    private static final class PerServer {
        /** 首次访问时从当前存档恢复目标；恢复只读数据，不重放任何动作。 */
        private boolean restored;
        private final Map<UUID, AgentGoal> goals = new HashMap<>();
        /** 每女仆最多一个活动导航动作。 */
        private final Map<UUID, AgentNavigation> actions = new HashMap<>();
        /** 每女仆保留最近一个已结束动作，供下一次观察返回 arrived/blocked/cancelled。 */
        private final Map<UUID, AgentNavigation> terminals = new HashMap<>();
        /** 按活动目标隔离、待一次性消费的有界导航终态回执。 */
        private final AgentActionOutcome.Pending outcomes = new AgentActionOutcome.Pending();
        /** 每女仆最近一次采集/装备结果，仅在同一目标下作为下一轮观察事实。 */
        private final Map<UUID, ResourceFact> resourceResults = new HashMap<>();
        /** 每女仆至多一个真实熔炉任务；取消只移除跟踪，炉内物品保持原样。 */
        private final Map<UUID, AgentFurnaceAction.Job> furnaceJobs = new HashMap<>();
        /** 每女仆至多一个待消费的生产完成回执；目标失效时随目标清除。 */
        private final Map<UUID, ResourceOutcome> resourceOutcomes = new HashMap<>();
        /** 服务端生命周期核验的公平轮转队列；每女仆至多一项。 */
        private final ArrayDeque<UUID> verifyQueue = new ArrayDeque<>();
        private final Set<UUID> verifyQueued = new HashSet<>();
        /** 下一次允许核验的游戏刻；限制每 tick 的库存读取量。 */
        private long nextVerifyTick;
    }
}
