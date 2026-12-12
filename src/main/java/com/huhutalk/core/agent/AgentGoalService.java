package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent;
import com.google.gson.JsonParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.transfer.MaidTransferService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.AgentTaskReports;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.voice.VoiceCallService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.items.IItemHandler;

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
    public static final long GOAL_TTL_TICKS = AgentGoal.TTL_TICKS;

    /** 生命周期核验的最小间隔（游戏刻）：每间隔最多核验一个目标，轮转保证公平。 */
    private static final long VERIFY_INTERVAL_TICKS = 10L;

    /** 导航速度倍率；走原版实体导航，不使用会迁家/传送的移动队列。 */
    static final double NAVIGATION_SPEED = 0.65D;
    /** 判定实体实际到达的水平距离平方（1.5 格）与垂直容差（1.5 格）。 */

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
    record ResourceAttempt(boolean ok, String reason, String json, NavigationAttempt navigation) {
        ResourceAttempt(boolean ok, String reason, String json) {
            this(ok, reason, json, null);
        }
        private static ResourceAttempt fail(String reason) {
            return new ResourceAttempt(false, reason, "");
        }
    }

    /**
     * 单目标最近一次采集/装备/生产结果；只在目标仍匹配时向下一轮观察展示。
     * 同时保留动作、原因、坐标、资源类型与成功标记，供窄范围重复失败判断复用，
     * 不把整份 JSON 当作可解析状态。
     */
    private record ResourceFact(String goalId, String action, String reason, BlockPos target,
                                AgentResourceAction.Kind resource, boolean ok, String json) {
    }

    /** 完成一次真实生产动作后的待消费回执，只用于唤醒下一轮规划。 */
    record ResourceOutcome(String goalId, String actionId, String status, String reason, BlockPos target, String targetIdentity) {
        ResourceOutcome(String goalId, String actionId, String status, String reason, BlockPos target) {
            this(goalId, actionId, status, reason, target, null);
        }
        ResourceOutcome(String goalId, String actionId, String status, String reason) {
            this(goalId, actionId, status, reason, null);
        }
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
        return begin(callback, AgentGoalBeginTool.Result.INSTANCE);
    }

    static String begin(HuhuTalkChatCallback callback, AgentGoalBeginTool.Result parameters) {
        return runWithActiveSession(callback, () -> beginLocked(callback, parameters));
    }

    private static String beginLocked(HuhuTalkChatCallback callback, AgentGoalBeginTool.Result parameters) {
        Validation validation = validate(callback);
        if (!validation.ok()) {
            return AgentGoalJson.error(validation.reason());
        }
        String phoneText = callback.getAgentGoalRequestText();
        if (phoneText == null || phoneText.isBlank()) {
            return AgentGoalJson.error("request_empty");
        }
        if (phoneText.length() > MAX_REQUEST_CHARS) {
            return AgentGoalJson.error("request_too_long");
        }
        String replacement = com.huhutalk.core.chat.GoalChatCommand.replacement(phoneText);
        AgentDelegation delegation = AgentDelegation.fromPhoneText(replacement == null ? phoneText : replacement);
        String request = delegation.request();
        if (request.isBlank()) {
            return AgentGoalJson.error("request_empty");
        }
        var book = AgentBookOrder.parse(request, validation.server().registryAccess());
        var contract = book == null ? AgentGoalProgress.freeze(request)
                : AgentGoalProgress.Contract.verified(List.of(book));
        if (book == null && AgentBookOrder.mentionsBook(request) && !contract.isVerified()) {
            return AgentGoalJson.error("invalid_enchanted_book_order");
        }
        boolean specialOrder = isBookContract(contract) || isCaveCommand(request)
                || AgentSingleBlockOrder.startsWithCommand(request) || AgentScaffoldOrder.startsWithCommand(request);
        var material = specialOrder ? null : materialOrder(contract);
        if (!specialOrder && material == null && !contract.isVerified()
                && (!parameters.item().isBlank() || parameters.count() != 0)) {
            material = AgentMaterialRun.Order.resolve(parameters.item(), parameters.count());
            if (material == null) return AgentGoalJson.error("material_item_and_count_required");
        }
        boolean automaticMaterial = material != null;
        if (AgentSingleBlockOrder.startsWithCommand(request) && AgentSingleBlockOrder.parse(request) == null) {
            return AgentGoalJson.error("single_block_order_required");
        }
        if (AgentScaffoldOrder.startsWithCommand(request) && AgentScaffoldOrder.parse(request) == null) {
            return AgentGoalJson.error("scaffold_order_required");
        }
        EntityMaid maid = validation.maid();
        if (AgentGroupMining.isMining(maid)) {
            return AgentGoalJson.error("group_activity_in_progress");
        }
        if (automaticMaterial && validation.owner().level() != maid.level()) {
            return AgentGoalJson.error("dimension_mismatch");
        }
        var frozen = automaticMaterial ? material.contract() : contract;
        var baseline = inventorySnapshot(maid, bookLevels(frozen));
        if (automaticMaterial && !baseline.valid()) return AgentGoalJson.error(baseline.reason());
        PerServer state = state(validation.server());
        synchronized (state) {
            purgeExpired(validation.server(), state);
            long now = validation.server().overworld().getGameTime();
            AgentGoal existing = state.goals.get(maid.getUUID());
            if (existing != null) {
                boolean protectedGoal = !existing.status().terminal()
                        && (isPaused(validation.server(), maid.getUUID(), existing.id())
                            || goalInvalidReason(existing, validation) == null);
                boolean explicitReplacement = replacement != null && !isTeamGoal(existing)
                        && goalBindingReason(existing, validation) == null
                        && !goalPauseBusy(validation.server(), state, existing)
                        && !scaffoldMatches(state, maid.getUUID(), existing.id())
                        && !state.ironWalks.containsKey(maid.getUUID());
                if (teamSlotReserved(validation.server(), existing) || protectedGoal && !explicitReplacement) {
                    return "{\"ok\":false,\"reason\":\"busy\",\"goal_id\":\""
                            + AgentGoalJson.escape(existing.id())
                            + "\",\"goal_status\":\"active\"}";
                }
                if (protectedGoal) cancelPrivateGoal(validation.server(), state, existing, maid, now);
                // 释放旧代次的资源后再安装新目标。
                closeMaterial(state, existing, maid, "goal_replaced");
                closeIronReturn(state, maid.getUUID());
                AgentGoalSavedData.get(validation.server()).removeIronReturn(maid.getUUID());
                state.goals.remove(maid.getUUID());
                dequeueVerification(state, maid.getUUID());
                cancelReachAction(state, maid.getUUID(), "goal_replaced", maid, now);
                cancelActiveAction(state, maid.getUUID(), "goal_replaced", maid, now);
                AgentWorkWalk.release(validation.server(), maid.getUUID(), maid);
                discardOutcomes(state, existing.id());
            }
            AgentGoal goal = AgentGoal.begin(UUID.randomUUID().toString(),
                    validation.owner().getUUID(), callback.getStableId(), maid.getUUID(),
                    maid.level().dimension(), request, now, frozen, baseline,
                    new AgentGoal.Origin(validation.owner().level().dimension(),
                            validation.owner().blockPosition()), delegation.mode());
            if (!automaticMaterial && (isCaveCommand(request) || isRawIronContract(frozen))) {
                goal = goal.withCaveRoute(AgentCaveRoute.fresh(maid.blockPosition()));
                state.caveActions.put(maid.getUUID(), new AgentCaveRouteAction(goal.id()));
            }
            // 上一个目标的 terminal summary 不属于新目标，避免观察时冒充新目标动作。
            state.terminals.remove(maid.getUUID());
            state.resourceResults.remove(maid.getUUID());
            state.resourceOutcomes.remove(maid.getUUID());
            state.furnaceJobs.remove(maid.getUUID());
            // 工作台记忆只属于产生它的目标；新目标不能复用旧坐标。
            state.placeMemories.remove(maid.getUUID());
            state.resourceMemories.remove(maid.getUUID());
            state.yieldedStairs.remove(maid.getUUID());
            state.prospectStairs.remove(maid.getUUID());
            state.goals.put(maid.getUUID(), goal);
            state.materialReceipts.remove(maid.getUUID());
            if (automaticMaterial) {
                state.materialRuns.put(maid.getUUID(), new AgentMaterialRun(goal, material,
                        validation.server().getLevel(goal.dimension()), maid));
            }
            AgentAutonomousWork.enter(maid, goal);
            if (!automaticMaterial) enqueueVerification(state, maid.getUUID());
            persist(validation.server(), goal);
            // 目标登记成功即交给后台续跑；首轮会等普通手机回合结束后才派发。
            if (!automaticMaterial && goal.caveRoute() == null)
                AgentDecisionLoop.onGoalBegun(validation.server(), goal, maid);
            return "{\"ok\":true,\"status\":\"begun\",\"goal_id\":\""
                    + AgentGoalJson.escape(goal.id()) + "\",\"goal\":{\"status\":\"active\""
                    + ",\"id\":\"" + AgentGoalJson.escape(goal.id())
                    + "\",\"perception_mode\":\"" + goal.perceptionMode().id()
                    + "\",\"dimension\":\"" + AgentGoalJson.escape(goal.dimension().location().toString())
                    + "\",\"request\":\"" + AgentGoalJson.escape(goal.requestText())
                    + "\",\"contract_status\":\"" + AgentGoalJson.escape(frozen.status())
                    + "\",\"contract_reason\":\"" + AgentGoalJson.escape(frozen.reason())
                    + "\",\"requirements\":" + frozen.requirements().size() + "}}";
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
            String binding = goalIdentityReason(goal, validation.owner(), maid);
            if (binding != null) {
                return AgentGoalJson.error(binding);
            }
            if (!goal.status().terminal() && (isTeamGoal(goal) || !isPaused(validation.server(), maid.getUUID(), goal.id()))) {
                String invalid = isTeamGoal(goal)
                        ? lifecycleInvalidReason(goal, maid, validation.server(), now, false)
                        : goalInvalidReason(goal, validation);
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
            if (usesPrivateMaterialRun(goal) || state.materialRuns.containsKey(maid.getUUID())
                    && goal.perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED) {
                return materialObservation(validation.server(), state, goal, report, maid);
            }
            String observation = AgentGoalObservation.build(goal, maid,
                    state.actions.get(maid.getUUID()), state.terminals.get(maid.getUUID()),
                    resourceFactJson(state, goal, maid.getUUID()),
                    activeSmeltJson(state, goal, maid.getUUID(), maidLevel), report,
                    rememberedTableFor(state, goal), goal.prospectStair(),
                    state.reachActions.get(maid.getUUID()), false, state.caveActions.get(maid.getUUID()));
            if (!goal.status().terminal() && isPaused(validation.server(), maid.getUUID(), goal.id())) {
                JsonObject view = JsonParser.parseString(observation).getAsJsonObject();
                JsonObject observedGoal = view.getAsJsonObject("goal");
                if (observedGoal != null) {
                    observedGoal.addProperty("status", "paused");
                    observedGoal.addProperty("status_reason", "goal_paused");
                }
                return view.toString();
            }
            return observation;
        }
    }

    /** Owner-scoped projection for private conversation. Team orders require group authorization. */
    public static Optional<String> ownerTaskFacts(ServerPlayer owner, EntityMaid maid, String stableId) {
        return taskFacts(owner, maid, stableId, null).map(JsonObject::toString);
    }

    /** Read only the verified work facts for a currently authorized team lease. */
    public static Optional<JsonObject> teamTaskFacts(ServerPlayer owner, EntityMaid maid, String stableId,
                                                     UUID group, String goalId) {
        var server = owner.getServer();
        if (server == null || !server.isSameThread() || !GroupTeamDelegation.permitsReportLease(
                server, group, owner.getUUID(), stableId, maid.getUUID(), goalId)) return Optional.empty();
        return taskFacts(owner, maid, stableId, goalId);
    }

    private static Optional<JsonObject> taskFacts(ServerPlayer owner, EntityMaid maid, String stableId,
                                                  String teamGoalId) {
        MinecraftServer server = owner.getServer();
        if (server == null || !server.isSameThread() || !owner.isAlive()
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner
                || !maid.isAlive() || maid.isRemoved() || maid.getServer() != server
                || !maid.isOwnedBy(owner) || !PhoneHelper.hasPhone(maid)
                || !(maid instanceof StableIdProvider provider) || stableId == null
                || !stableId.equals(provider.getStableId())) return Optional.empty();

        PerServer state = existingState(server);
        if (state == null) return Optional.empty();
        synchronized (state) {
            UUID maidId = maid.getUUID();
            AgentGoal goal = state.goals.get(maidId);
            boolean privateOwner = teamGoalId == null;
            if (goal == null || (privateOwner ? goalBindingReason(goal, owner, maid) != null
                    : !isTeamGoal(goal) || !teamGoalId.equals(goal.id())
                        || goalIdentityReason(goal, owner, maid) != null)) return Optional.empty();

            long now = server.overworld().getGameTime();
            if (!goal.status().terminal() && expired(server, goal, now - goal.createdGameTime())) {
                goal = goal.withStatus(AgentGoal.Status.EXPIRED, "goal_expired", now);
            }
            var report = progressForObservation(goal, maid);
            var facts = new JsonObject();
            facts.addProperty("status", !goal.status().terminal() && isPaused(server, maidId, goal.id())
                    ? "paused" : goal.status().jsonName());
            facts.addProperty("progress_stage", report.stage());
            facts.addProperty("counts_verified", report.verified());
            appendCurrentTaskPhase(server, state, goal, facts);
            if (privateOwner) {
                facts.addProperty("goal_id", goal.id());
                facts.addProperty("scope", "private_owner");
                facts.addProperty("server_tick", server.getTickCount());
                facts.addProperty("request", goal.requestText());
                String reason = goal.statusReason();
                if (reason == null || reason.isBlank()) reason = report.blockedReason();
                if (reason != null && !reason.isBlank()) facts.addProperty("status_reason", reason);
            } else {
                facts.remove("last_action_reason");
                facts.remove("blocked_reason");
            }

            var items = new JsonArray();
            for (var item : report.items()) {
                var counts = new JsonObject();
                counts.addProperty("item", item.itemId());
                counts.addProperty("required", item.required());
                if (report.verified()) {
                    counts.addProperty("confirmed_for_goal", item.confirmed());
                    counts.addProperty("verified_delivery", item.delivered());
                    counts.addProperty("remaining", item.remaining());
                    if (!goal.status().terminal()) counts.addProperty("currently_in_stock", item.currentCount());
                }
                items.add(counts);
            }
            facts.add("requirements", items);
            return Optional.of(facts);
        }
    }

    private static void appendCurrentTaskPhase(MinecraftServer server, PerServer state, AgentGoal goal,
                                               JsonObject facts) {
        UUID maidId = goal.maidUuid();
        var trip = AgentGoalSavedData.get(server).ironReturn(maidId);
        if (trip != null && trip.matches(goal) && trip.returning()) {
            facts.addProperty("action", "returning_to_owner");
            facts.addProperty("last_action_reason", trip.reason());
            return;
        }
        if (goal.status().terminal()) return;
        var material = state.materialRuns.get(maidId);
        var interaction = state.reachActions.get(maidId);
        var navigation = state.actions.get(maidId);
        var lastNavigation = state.terminals.get(maidId);
        if (material != null && material.matches(goal)) {
            facts.addProperty("action", material.production() == null ? material.phase() : material.production().phase());
            if (!material.reason().isBlank()) facts.addProperty("last_action_reason", material.reason());
        } else if (interaction != null && interaction.matches(goal) && interaction.running()) {
            facts.addProperty("action", interaction.interaction().id());
        } else if (goal.caveRoute() != null) {
            facts.addProperty("action", "cave_" + goal.caveRoute().phase().name().toLowerCase(java.util.Locale.ROOT));
        } else if (navigation != null && goal.id().equals(navigation.goalId())) {
            facts.addProperty("action", navigation.ownerFeet() == null ? "moving" : "returning_to_owner");
            if (navigation.yieldingExternal()) facts.addProperty("blocked_reason", "movement_priority");
        } else if (lastNavigation != null && goal.id().equals(lastNavigation.goalId())
                && lastNavigation.status() == AgentNavigation.Status.BLOCKED) {
            facts.addProperty("last_action_reason", lastNavigation.reason());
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
                var saved = AgentGoalSavedData.get(validation.server());
                var trip = saved.ironReturn(maid.getUUID());
                if (trip != null && trip.matches(goal) && trip.returning()) {
                    pauseIronReturnPath(state, maid.getUUID());
                    saved.putIronReturn(maid.getUUID(), trip.finish(AgentIronReturnState.Phase.INTERRUPTED, "goal_cancelled"));
                    return "{\"ok\":true,\"status\":\"cancelled\",\"goal_id\":\""
                            + AgentGoalJson.escape(goal.id()) + "\"}";
                }
                return AgentGoalJson.error("goal_not_active");
            }
            String invalid = isPaused(validation.server(), maid.getUUID(), goal.id())
                    ? null : goalInvalidReason(goal, validation);
            if (invalid != null) {
                markTerminal(validation.server(), state, goal,
                        terminalStatusFor(invalid), invalid, maid, now);
                return AgentGoalJson.error("goal_invalidated");
            }
            AgentGoal terminal = cancelPrivateGoal(validation.server(), state, goal, maid, now);
            return "{\"ok\":true,\"status\":\"cancelled\",\"goal_id\":\""
                    + AgentGoalJson.escape(terminal.id()) + "\"}";
        }
    }

    public record ChatGoal(String id, String request, UUID maid, boolean paused) {}

    public static ChatGoal privateChatGoal(ServerPlayer owner, String stableId) {
        var server = owner.getServer();
        if (server == null || !server.isSameThread()) return null;
        var state = state(server);
        synchronized (state) {
            var goal = findPrivateChatGoal(owner, server, state, stableId, null);
            return goal == null ? null : new ChatGoal(goal.id(), goal.requestText(), goal.maidUuid(),
                    isPaused(server, goal.maidUuid(), goal.id()));
        }
    }

    public static TeamControlResult controlPrivateChatGoal(ServerPlayer owner, String stableId, String expectedGoal,
                                                           boolean pause, boolean recall) {
        var server = owner.getServer();
        if (server == null || !server.isSameThread() || !owner.isAlive() || owner.isSpectator()
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner
                || expectedGoal == null || expectedGoal.isBlank()) return TeamControlResult.DENIED;
        var state = state(server);
        synchronized (state) {
            var goal = findPrivateChatGoal(owner, server, state, stableId, expectedGoal);
            if (goal == null) return TeamControlResult.DENIED;
            var maid = findMaidForGoal(server, goal);
            if (maid == null) return TeamControlResult.BUSY;
            long now = server.overworld().getGameTime();
            var worker = goal.maidUuid();
            var data = AgentGoalSavedData.get(server);
            if (!pause) {
                if (data.isPaused(worker, expectedGoal)) {
                    cancelActiveAction(state, worker, "goal_resumed", maid, now);
                    var resumed = data.resumePrivate(goal, now);
                    state.goals.put(worker, resumed);
                    discardOutcomes(state, expectedGoal);
                    if (!AgentMaterialRun.isLocationOrder(resumed)) AgentDecisionLoop.resumePaused(server, resumed);
                    enqueueVerification(state, worker);
                }
                return TeamControlResult.RESUMED;
            }
            if (!data.isPaused(worker, expectedGoal)) {
                if (usesPrivateMaterialRun(goal) && !AgentMaterialRun.isLocationOrder(goal)
                        || goal.caveRoute() != null || state.ironWalks.containsKey(worker)
                        || scaffoldMatches(state, worker, expectedGoal) || state.prospectStairs.containsKey(worker)
                        || goalPauseBusy(server, state, goal)) return TeamControlResult.BUSY;
                data.pausePrivate(goal, now);
                suspendGoal(server, state, goal, maid, now);
                closeMaterial(state, goal, maid, "goal_paused");
                if (AgentNativeFishing.applies(goal)) AgentNativeFishing.release(server, goal, "goal_paused");
            }
            if (recall && maid.distanceToSqr(owner) > 4) {
                if (!(maid.level() instanceof ServerLevel level) || owner.level() != level) return TeamControlResult.BUSY;
                var action = state.actions.get(worker);
                if (action != null && action.privateRecall() && action.keepsOwnerTarget(owner.blockPosition()))
                    return TeamControlResult.PAUSED;
                if (action != null && action.privateRecall()) cancelActiveAction(state, worker, "owner_moved", maid, now);
                if (!returnToOwnerLocked(state, level, maid, owner, goal, now, true).ok()) return TeamControlResult.BUSY;
            } else if (recall && owner.level() != maid.level()) {
                return TeamControlResult.BUSY;
            }
            return TeamControlResult.PAUSED;
        }
    }

    public static boolean clearPrivateChatGoal(ServerPlayer owner, String stableId, String expectedGoal) {
        if (expectedGoal == null || expectedGoal.isBlank()) return false;
        var server = owner.getServer();
        if (server == null || !server.isSameThread() || !owner.isAlive() || owner.isSpectator()
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner) return false;
        var state = existingState(server);
        if (state == null) return false;
        synchronized (state) {
            var goal = findPrivateChatGoal(owner, server, state, stableId, expectedGoal);
            if (goal == null) return false;
            cancelPrivateGoal(server, state, goal, findMaidForGoal(server, goal), server.overworld().getGameTime());
            return true;
        }
    }

    private static AgentGoal findPrivateChatGoal(ServerPlayer owner, MinecraftServer server, PerServer state,
                                                 String stableId, String expectedGoal) {
        long now = server.overworld().getGameTime();
        for (var goal : state.goals.values()) {
            if (isTeamGoal(goal) || goal.status().terminal() || !owner.getUUID().equals(goal.ownerUuid())
                    || !stableId.equals(goal.stableId()) || expectedGoal != null && !expectedGoal.equals(goal.id())
                    || expired(server, goal, now - goal.createdGameTime())) continue;
            var maid = findMaidForGoal(server, goal);
            if (maid == null && expectedGoal == null && isPaused(server, goal.maidUuid(), goal.id())) return goal;
            if (maid != null && maid.isOwnedBy(owner) && PhoneHelper.hasPhone(maid)
                    && goalBindingReason(goal, owner, maid) == null) return goal;
        }
        return null;
    }

    private static AgentGoal cancelPrivateGoal(MinecraftServer server, PerServer state, AgentGoal goal,
                                                EntityMaid maid, long now) {
        return markTerminal(server, state, goal, AgentGoal.Status.CANCELLED, "goal_cancelled", maid, now);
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
            if (goal.perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED && (isTeamGoal(goal) || usesPrivateMaterialRun(goal))) {
                return ClaimResult.fail(isSingleIronIngotGoal(goal) ? "material_kept_in_backpack" : "material_automatic_handoff");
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
            AgentGoalProgress.Baseline current = inventorySnapshot(maid, bookLevels(goal.contract()));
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

    public static String gatherKnownStone(HuhuTalkChatCallback callback, String goalId, int x, int y, int z) {
        return phoneReachInteract(callback, goalId, x, y, z, "gather_stone", null, null, null);
    }

    public static String gatherKnownLog(HuhuTalkChatCallback callback, String goalId, int x, int y, int z) {
        return phoneReachInteract(callback, goalId, x, y, z, "gather_log", null, null, null);
    }

    public static String reachKnownTarget(HuhuTalkChatCallback callback, String goalId, int x, int y, int z, String interaction, String recipe) {
        return reachKnownTarget(callback, goalId, x, y, z, interaction, recipe, null, null);
    }

    public static String reachKnownTarget(HuhuTalkChatCallback callback, String goalId, int x, int y, int z, String interaction, String recipe, String item, String fuel) {
        var kind = AgentReachInteract.Interaction.fromId(interaction);
        if (kind == null || !kind.permitsUnboundRequest() || kind == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK) return AgentGoalJson.error("invalid_interaction");
        return phoneReachInteract(callback, goalId, x, y, z, interaction, recipe, item, fuel);
    }

    static String reachKnownTarget(HuhuTalkChatCallback callback, String goalId, int x, int y, int z, String interaction, String recipe, String item, String fuel, String hand, String face) {
        return reachKnownTarget(callback, goalId, x, y, z, interaction, recipe, item, fuel, hand, face, null);
    }

    static String reachKnownTarget(HuhuTalkChatCallback callback, String goalId, int x, int y, int z, String interaction, String recipe, String item, String fuel, String hand, String face, String expectedBlock) {
        if (AgentReachInteract.Interaction.fromId(interaction) != AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK) {
            return reachKnownTarget(callback, goalId, x, y, z, interaction, recipe, item, fuel);
        }
        AgentReachInteract.ToolRequest request;
        try { request = AgentReachInteract.ToolRequest.parse(hand, face, item, expectedBlock); }
        catch (IllegalArgumentException e) { return AgentGoalJson.error(e.getMessage()); }
        return phoneReachInteract(callback, goalId, x, y, z, interaction, recipe, item, fuel, request);
    }

    /** 前台编号入口：kind+number 绑定服务端已知对象，x/y/z 只是可选提示。 */
    public static String reachKnownNumbered(HuhuTalkChatCallback callback, String goalId,
                                            String interaction, String kind, int number,
                                            Integer x, Integer y, Integer z,
                                            String recipe, String item, String fuel) {
        return runWithActiveSession(callback, () -> {
            Validation validation = validate(callback);
            if (!validation.ok()) return AgentGoalJson.error(validation.reason());
            if (goalId == null || goalId.isBlank()) return AgentGoalJson.error("goal_id_required");
            PerServer state = existingState(validation.server());
            if (state == null) return AgentGoalJson.error("no_active_goal");
            synchronized (state) {
                AgentGoal goal = state.goals.get(validation.maid().getUUID());
                if (goal == null) return AgentGoalJson.error("no_active_goal");
                String binding = goalBindingReason(goal, validation);
                if (binding != null) return AgentGoalJson.error(binding);
                ResourceAttempt attempt = reachNumberedForGoal(validation.server(),
                        validation.maid().getUUID(), goalId, interaction, kind, number, x, y, z,
                        recipe, item, fuel, false);
                return attempt.ok() ? attempt.json() : AgentGoalJson.error(attempt.reason(), goalId);
            }
        });
    }

    private static String phoneReachInteract(HuhuTalkChatCallback callback, String goalId, int x, int y, int z, String interaction, String recipe, String item, String fuel) {
        return phoneReachInteract(callback, goalId, x, y, z, interaction, recipe, item, fuel, null);
    }

    private static String phoneReachInteract(HuhuTalkChatCallback callback, String goalId, int x, int y, int z, String interaction, String recipe, String item, String fuel, AgentReachInteract.ToolRequest toolRequest) {
        return runWithActiveSession(callback, () -> {
            Validation validation = validate(callback);
            if (!validation.ok()) return AgentGoalJson.error(validation.reason());
            if (goalId == null || goalId.isBlank()) return AgentGoalJson.error("goal_id_required");
            PerServer state = existingState(validation.server());
            if (state == null) return AgentGoalJson.error("no_active_goal");
            synchronized (state) {
                AgentGoal goal = state.goals.get(validation.maid().getUUID());
                if (goal == null) return AgentGoalJson.error("no_active_goal");
                String binding = goalBindingReason(goal, validation);
                if (binding != null) return AgentGoalJson.error(binding);
                ResourceAttempt attempt = toolRequest == null
                        ? reachInteractForGoal(validation.server(), validation.maid().getUUID(), goalId, interaction, x, y, z, recipe, item, fuel)
                        : reachToolForGoal(validation.server(), validation.maid().getUUID(), goalId, x, y, z, toolRequest);
                return attempt.ok() ? attempt.json() : AgentGoalJson.error(attempt.reason(), goalId);
            }
        });
    }

    public static String returnToOwner(HuhuTalkChatCallback callback, String goalId) {
        return runWithActiveSession(callback, () -> {
            Validation v = validate(callback);
            if (!v.ok()) return AgentGoalJson.error(v.reason());
            if (goalId == null || goalId.isBlank()) return AgentGoalJson.error("goal_id_required");
            if (!(v.maid().level() instanceof ServerLevel level)) return AgentGoalJson.error("maid_unavailable");
            PerServer state = existingState(v.server());
            if (state == null) return AgentGoalJson.error("no_active_goal");
            synchronized (state) {
                AgentGoal goal = state.goals.get(v.maid().getUUID());
                if (goal == null) return AgentGoalJson.error("no_active_goal");
                String binding = goalBindingReason(goal, v);
                if (binding != null) return AgentGoalJson.error(binding);
                if (!goal.id().equals(goalId)) return AgentGoalJson.error("goal_id_mismatch");
                if (isTeamGoal(goal) || usesPrivateMaterialRun(goal))
                    return AgentGoalJson.error("material_automatic_action", goalId);
                if (goal.status().terminal()) return AgentGoalJson.error("goal_not_active");
                String invalid = goalInvalidReason(goal, v);
                if (invalid != null) return AgentGoalJson.error(invalid, goalId);
                NavigationAttempt attempt = returnToOwnerLocked(state, level, v.maid(), v.owner(), goal,
                        v.server().overworld().getGameTime());
                return attempt.ok() ? acceptedNavigationJson(goal, attempt) : AgentGoalJson.error(attempt.reason(), goalId);
            }
        });
    }

    static NavigationAttempt returnToOwnerForGoal(MinecraftServer server, UUID maidId, String goalId) {
        if (server == null || !server.isSameThread()) return NavigationAttempt.fail("not_server_thread");
        PerServer state = existingState(server);
        if (state == null) return NavigationAttempt.fail("no_active_goal");
        synchronized (state) {
            var context = backgroundContext(server, maidId, goalId);
            if (context.isEmpty()) return NavigationAttempt.fail("goal_invalidated");
            var ctx = context.get();
            return returnToOwnerLocked(state, ctx.level(), ctx.maid(), ctx.owner(), ctx.goal(), ctx.now());
        }
    }

    private static NavigationAttempt returnToOwnerLocked(PerServer state, ServerLevel level, EntityMaid maid,
                                                           ServerPlayer owner, AgentGoal goal, long now) {
        return returnToOwnerLocked(state, level, maid, owner, goal, now, false);
    }

    private static NavigationAttempt returnToOwnerLocked(PerServer state, ServerLevel level, EntityMaid maid,
                                                           ServerPlayer owner, AgentGoal goal, long now,
                                                           boolean privateRecall) {
        if (!privateRecall && !isTeamGoal(goal) && (AgentSingleBlockOrder.parse(goal.requestText()) != null
                || AgentAnimalAction.isMilkGoal(goal.contract())
                || isSingleIronIngotGoal(goal) || goal.caveRoute() != null || isCaveIron(goal)))
            return NavigationAttempt.fail("action_not_authorized_for_goal");
        if (state.actions.containsKey(maid.getUUID()) || state.reachActions.containsKey(maid.getUUID())
                || state.scaffoldSteps.containsKey(maid.getUUID()) || state.caveActions.containsKey(maid.getUUID())
                || state.furnaceJobs.containsKey(maid.getUUID())) return NavigationAttempt.fail("action_in_progress");
        var nav = maid.getNavigation();
        if (!AgentWorkWalk.highPriorityAllowsYield(maid) || maid.isUnderWater() || maid.getSwimManager().isGoingToBreath()
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent()
                || nav.getPath() != null && !nav.isDone()) return NavigationAttempt.fail("external_navigation");
        if (owner.level() != level) return NavigationAttempt.fail("owner_dimension_mismatch");
        BlockPos feet = owner.blockPosition().immutable();
        double maximum = AgentNavigation.MAX_TARGET_DISTANCE - 2;
        if (privateRecall && AgentScoutObservation.horizontalDistanceSquared(maid.blockPosition(), feet) > maximum * maximum) {
            var hop = AgentMaterialRun.nextRecallHop(maid, level, feet);
            if (hop == null) return NavigationAttempt.fail("owner_no_safe_stand");
            return navigatePrivateRecall(state, level, maid, goal, feet, hop.getTarget(), now);
        }
        String failure = "owner_no_safe_stand";
        int[][] offsets = {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
        for (int[] offset : offsets) {
            BlockPos target = feet.offset(offset[0], 0, offset[1]);
            if (!level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)
                    || !AgentNavigation.isChunkLoaded(level, target) || !AgentNavigation.isChunkLoaded(level, target.below())
                    || !AgentScoutObservation.isUsableStand(level, target)) continue;
            if (privateRecall && (!maid.isWithinRestriction(target) || !level.mayInteract(owner, target))) continue;
            NavigationAttempt attempt = privateRecall
                    ? navigatePrivateRecall(state, level, maid, goal, feet, target, now)
                    : navigateValidated(state, level, maid, goal, target, now, false, true);
            if (attempt.ok()) {
                if (!privateRecall) state.actions.get(maid.getUUID()).bindOwnerFeet(feet);
                return attempt;
            }
            failure = attempt.reason();
            if ("external_navigation".equals(failure)) break;
        }
        return NavigationAttempt.fail(failure);
    }

    private static NavigationAttempt navigatePrivateRecall(PerServer state, ServerLevel level, EntityMaid maid,
                                                            AgentGoal goal, BlockPos ownerFeet, BlockPos target, long now) {
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        if (owner == null || !level.mayInteract(owner, target)) return NavigationAttempt.fail("target_not_permitted");
        var attempt = navigateValidated(state, level, maid, goal, target, now, false, true);
        if (attempt.ok()) {
            var action = state.actions.get(maid.getUUID());
            action.bindOwnerFeet(ownerFeet);
            action.markPrivateRecall();
        }
        return attempt;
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
            if (isTeamGoal(goal) || usesPrivateMaterialRun(goal))
                return AgentGoalJson.error("material_automatic_action", goalId);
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
                    new BlockPos(x, y, z), now, false);
            if (!attempt.ok()) {
                return AgentGoalJson.error(attempt.reason(), goal.id());
            }
            return acceptedNavigationJson(goal, attempt);
        }
    }

    /**
     * 已通过目标身份/在线主人/女仆/手机校验后的唯一导航执行段。工具入口与后台续跑都走
     * 这里，避免出现第二套导航器或不同的边界判断。
     *
     * <p>只有仍可继续执行的“单个铁锭”委托允许把普通跟随暂时让给工作目标：这种动作
     * 写入原生 {@code WALK_TARGET}，由 MoveToTargetSink 正常步行和合法重算；其他目标
     * 仍沿用原有 {@link PathNavigation#moveTo} 路径语义。危险、召回或目标收尾时只释放
     * 本动作自己的目标并恢复先前只追踪主人的跟随目标。</p>
     */
    private static NavigationAttempt navigateValidated(PerServer state, ServerLevel level,
                                                       EntityMaid maid, AgentGoal goal,
                                                       BlockPos target, long now,
                                                       boolean internalReachSegment) {
        return navigateValidated(state, level, maid, goal, target, now, internalReachSegment, false);
    }

    private static NavigationAttempt navigateValidated(PerServer state, ServerLevel level,
                                                       EntityMaid maid, AgentGoal goal,
                                                       BlockPos target, long now,
                                                       boolean internalReachSegment, boolean fullApproachPath) {
        return navigateValidated(state, level, maid, goal, target, now, internalReachSegment, fullApproachPath, null);
    }

    private static NavigationAttempt navigateValidated(PerServer state, ServerLevel level,
                                                       EntityMaid maid, AgentGoal goal, BlockPos target, long now,
                                                       boolean internalReachSegment, boolean fullApproachPath,
                                                       AgentProspectStairs batch) {
        return navigateValidated(state, level, maid, goal, target, now, internalReachSegment, fullApproachPath, batch, false);
    }

    private static NavigationAttempt navigateValidated(PerServer state, ServerLevel level,
                                                       EntityMaid maid, AgentGoal goal, BlockPos target, long now,
                                                       boolean internalReachSegment, boolean fullApproachPath,
                                                       AgentProspectStairs batch, boolean exactObservationStand) {
        return navigateValidated(state, level, maid, goal, target, now, internalReachSegment, fullApproachPath,
                batch, exactObservationStand, false);
    }

    private static NavigationAttempt navigateValidated(PerServer state, ServerLevel level,
                                                       EntityMaid maid, AgentGoal goal,
                                                       BlockPos target, long now,
                                                       boolean internalReachSegment, boolean fullApproachPath,
                                                       AgentProspectStairs batch, boolean exactObservationStand,
                                                       boolean cargoWalk) {
        if (goal.caveRoute() != null && goal.caveRoute().phase() == AgentCaveRoute.Phase.RETURN_UNVERIFIED)
            return NavigationAttempt.fail("cave_return_unreachable");
        if (prospectStairsBusy(state, maid.getUUID(), batch)) return NavigationAttempt.fail("prospect_stairs_in_progress");
        if (scaffoldMatches(state, maid.getUUID(), goal.id())) return NavigationAttempt.fail("scaffold_busy");
        if (!internalReachSegment) {
            // 普通导航/工具调用抢占时，正在等待交互的动作必须立即结束，不能在两套移动之间
            // 留下无人负责的旧句柄。
            cancelReachAction(state, maid.getUUID(), "superseded_by_navigation", maid, now);
        }
        if (!level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)) {
            return NavigationAttempt.fail("target_out_of_bounds");
        }
        if (maid.blockPosition().distSqr(target)
                > AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE) {
            rememberNavigationFailure(state, goal, maid, target, "target_too_far", now);
            return NavigationAttempt.fail("target_too_far");
        }
        if (!AgentNavigation.isChunkLoaded(level, maid.blockPosition())) {
            return NavigationAttempt.fail("maid_chunk_unloaded");
        }
        if (!AgentNavigation.isChunkLoaded(level, target)) {
            rememberNavigationFailure(state, goal, maid, target, "target_chunk_unloaded", now);
            return NavigationAttempt.fail("target_chunk_unloaded");
        }

        boolean yieldFollow = AgentWorkWalk.workYieldActive(level.getServer(), goal, maid);
        PathNavigation navigation = maid.getNavigation();
        AgentNavigation existing = state.actions.get(maid.getUUID());
        boolean registeredStand = !internalReachSegment && (AgentNavigation.requiresExactStand(
                isSingleIronIngotGoal(goal), goal.id(), goal.prospectStair(), maid.blockPosition(), target));
        boolean ownWork = existing != null && existing.running() && existing.usesWalkTarget()
                && goal.id().equals(existing.goalId()) && existing.ownsWalkTarget(maid);
        boolean followPrivilege = isSingleIronIngotGoal(goal) || goal.caveRoute() != null
                || AgentLiveDelivery.isLiveGoal(goal);
        boolean followingOwner = followPrivilege && AgentNavigation.isFollowingOwner(maid);
        boolean workWalkRoute = AgentNavigation.useWorkRoute(
                yieldFollow, goal.caveRoute() != null, registeredStand, followingOwner, ownWork);
        Path currentPath = navigation.getPath();
        var initialWalk = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        var initialBrainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
        boolean ownPath = existing != null && existing.running() && existing.owns(navigation);
        boolean permittedMemory = workWalkRoute && (ownWork || followingOwner);
        if (!AgentWorkWalk.highPriorityAllowsYield(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent() && !permittedMemory
                || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent()
                && !(permittedMemory && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == currentPath)) {
            return NavigationAttempt.fail("external_navigation");
        }
        if (currentPath != null && !navigation.isDone()) {
            if (!ownPath && !(permittedMemory
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == currentPath)) {
                return NavigationAttempt.fail("external_navigation");
            }
        }
        // 每女仆只保留一个活动动作；旧动作被新动作取代时给实际终止原因，
        // 并且只停止本动作仍拥有的路径/工作目标。
        var oldBinding = existing == null ? null : existing.nativeBinding();
        cancelActiveAction(state, maid.getUUID(), "superseded", maid, now);
        var postCancelPath = AgentNativePathBinding.before(navigation);
        Path plannedAgainstPath = navigation.getPath();
        var plannedAgainstWalk = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        var plannedAgainstBrainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
        AgentGoal plannedAgainstGoal = state.goals.get(maid.getUUID());
        var plannedAgainstTask = maid.getTask();

        boolean exactStand = exactObservationStand || fullApproachPath || !internalReachSegment && (goal.caveRoute() != null
                && goal.caveRoute().phase() != AgentCaveRoute.Phase.REPLANNING
                || registeredStand);
        var egressFluid = goal.caveRoute() == null ? AgentFluidEgress.touching(level, maid) : null;
        boolean egressCandidate = goal.caveRoute() == null && AgentFluidEgress.eligible(maid.blockPosition(), target,
                egressFluid, AgentScoutObservation.isUsableStand(level, target));
        if (egressCandidate) exactStand = true;
        if (exactStand && !internalReachSegment && goal.dimension().equals(level.dimension())
                && AgentNavigationRecovery.registeredEdge(goal, maid.blockPosition(), target)
                && level.isInWorldBounds(target.below())
                && AgentNavigation.isChunkLoaded(level, target.below())
                && level.getBlockState(target.below()).isAir()) {
            rememberNavigationFailure(state, goal, maid, target, "route_support_missing", now);
            return NavigationAttempt.fail("route_support_missing");
        }
        AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, target, exactStand);
        if (!route.ok()) {
            String reason = egressCandidate ? "fluid_egress_path_unavailable" : route.failureReason();
            rememberNavigationFailure(state, goal, maid, target, reason, now);
            return NavigationAttempt.fail(reason);
        }
        AgentCaveRoute caveRoute = goal.caveRoute();
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        boolean villageReturn = cargoWalk && caveRoute == null && !egressCandidate && !AgentNativeGeometry.inLiquid(maid)
                && owner != null && owner.level() == level && target.distSqr(owner.blockPosition()) <= 144
                && maid.blockPosition().distSqr(owner.blockPosition()) <= 576;
        boolean dryVillage = false;
        if (villageReturn) {
            Path candidate = route.path();
            int safeNodes = AgentScoutRoutes.villageReturnLimit(level, maid, candidate);
            // Keep a validated route to the far bank ahead of a partial dry approach.
            var surface = AgentSurfaceSwim.inspect(level, candidate, target);
            boolean fullWaterRoute = surface.water() && surface.failure() == null
                    && AgentScoutObservation.endsAt(candidate, target);
            if (safeNodes > candidate.getNextNodeIndex()) {
                var last = candidate.getNodePos(safeNodes - 1);
                if (safeNodes == candidate.getNodeCount() && last.equals(target)) {
                    dryVillage = true;
                } else if (!fullWaterRoute && !last.equals(maid.blockPosition()) && !last.equals(owner.blockPosition())
                        && last.distSqr(target) < maid.blockPosition().distSqr(target)
                        && maid.isWithinRestriction(last) && level.mayInteract(owner, last)
                        && Math.floor(AgentScoutRoutes.villageFloor(level, maid, last)) == last.getY()) {
                    var nodes = new ArrayList<net.minecraft.world.level.pathfinder.Node>(safeNodes);
                    for (int i = 0; i < safeNodes; i++) nodes.add(candidate.getNode(i));
                    route = new AgentNavigation.PathResult(new Path(nodes, last, true), null);
                    target = last;
                    dryVillage = true;
                }
            }
        }
        boolean reverseLanding = !internalReachSegment && caveRoute != null
                && caveRoute.revisitsLanding(maid.blockPosition(), target);
        boolean surfaceSearch = !internalReachSegment && caveRoute != null
                && caveRoute.phase() == AgentCaveRoute.Phase.SEARCHING;
        boolean drySurface = dryVillage || (surfaceSearch || cargoWalk) && AgentScoutRoutes.safeSurfacePath(level, route.path());
        if (cargoWalk && (!AgentScoutObservation.endsAt(route.path(), target)
                || drySurface && !dryVillage && !AgentMaterialRun.reversible(level, route.path(), maid))) {
            return NavigationAttempt.fail("team_return_path_unsafe");
        }
        if (reverseLanding && !AgentScoutRoutes.allNodesDry(level, route.path())) {
            rememberNavigationFailure(state, goal, maid, target, "cave_path_unsafe", now);
            return NavigationAttempt.fail("cave_path_unsafe");
        }
        boolean plannedWater = false;
        boolean fluidEgress = egressCandidate && AgentFluidEgress.inspect(level, route.path(), maid.blockPosition(), target, egressFluid);
        if (egressCandidate && !fluidEgress) {
            rememberNavigationFailure(state, goal, maid, target, "fluid_egress_unsafe_path", now);
            return NavigationAttempt.fail("fluid_egress_unsafe_path");
        }
        if ((caveRoute == null || surfaceSearch && !drySurface) && !fluidEgress) {
            AgentSurfaceSwim.Result surface = AgentSurfaceSwim.inspect(level, route.path(), target);
            if (AgentSurfaceSwim.retryExact(surface, route.path(), target, exactStand)) {
                route = AgentNavigation.createPath(maid, level, target, true);
                if (!route.ok() || !AgentScoutObservation.endsAt(route.path(), target)) {
                    rememberNavigationFailure(state, goal, maid, target, "surface_path_target_unreachable", now);
                    return NavigationAttempt.fail("surface_path_target_unreachable");
                }
                surface = AgentSurfaceSwim.inspect(level, route.path(), target);
            }
            if (surface.failure() == null && surface.water() && !AgentScoutObservation.endsAt(route.path(), target)) {
                surface = new AgentSurfaceSwim.Result(true, "surface_path_target_unreachable");
            }
            if (surfaceSearch && !surface.water() && surface.failure() == null) {
                surface = new AgentSurfaceSwim.Result(false, "cave_path_unsafe");
            }
            if (surface.failure() != null) {
                rememberNavigationFailure(state, goal, maid, target, surface.failure(), now);
                return NavigationAttempt.fail(surface.failure());
            }
            boolean teamWaterExit = isTeamGoal(goal) && maid.isInWater() && !internalReachSegment;
            if (teamWaterExit && (maid.getAirSupply() <= 100
                    || !AgentSurfaceSwim.safeShoreStart(level, maid.blockPosition(), maid.getEyePosition())
                    || !surfaceRouteValid(level, maid, route.path(), target, false, maid.blockPosition()))) {
                return NavigationAttempt.fail("team_shore_path_unsafe");
            }
            plannedWater = surface.water() || teamWaterExit;
        }
        if (plannedWater && (!AgentWorkWalk.highPriorityAllowsYield(maid)
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || (navigation.getPath() != null && !navigation.isDone()))) {
            return NavigationAttempt.fail("external_navigation");
        }
        if (cargoWalk && !drySurface && !plannedWater && !fluidEgress) {
            return NavigationAttempt.fail("team_return_path_unsafe");
        }
        AgentNavigation action = new AgentNavigation(UUID.randomUUID().toString(), goal.id(),
                maid.getUUID(), level.dimension(), target, now, exactStand);
        if (drySurface) action.requireDrySurfacePath(dryVillage);
        if (plannedWater) action.useSurfaceSwim();
        if (fluidEgress) action.useFluidEgress(maid.blockPosition(), egressFluid);
        if (exactStand && (yieldFollow || reverseLanding)) {
            action.captureLandingSupport(level.getBlockState(target.below()));
        }
        if (workWalkRoute && !reverseLanding && !plannedWater && !fluidEgress) {
            // 先停掉被让路的普通跟随路径，再用同一份 WALK_TARGET 让原生移动接管；
            // 不反复重设路径，也不传送或伪造到达。
            var currentWalk = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
            var currentBrainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
            AgentGoal currentGoal = state.goals.get(maid.getUUID());
            boolean stillFollowing = followingOwner && AgentNavigation.isFollowingOwner(maid);
            boolean stillOwnWork = ownWork && existing.ownsWalkTarget(maid);
            var currentNative = AgentNativePathBinding.before(navigation);
            boolean boundOldPath = oldBinding != null && currentNative != null
                    && oldBinding.maid() == maid && oldBinding.level() == level
                    && oldBinding.navigation() == navigation && oldBinding.path() == existing.path()
                    && oldBinding.path() == currentNative.path() && oldBinding.writes() == currentNative.writes();
            if (maid.level() != level || maid.getNavigation() != navigation || maid.getTask() != plannedAgainstTask
                    || currentGoal == null || currentGoal != plannedAgainstGoal
                    || !goal.id().equals(currentGoal.id()) || currentGoal.status().terminal()
                    || state.actions.get(maid.getUUID()) != null
                    || !AgentWorkWalk.highPriorityAllowsYield(maid) || navigation.getPath() != plannedAgainstPath
                    || postCancelPath != null && (currentNative == null || currentNative.writes() != postCancelPath.writes())
                    || currentWalk != plannedAgainstWalk || currentBrainPath != plannedAgainstBrainPath
                    || currentWalk != null && (currentWalk != initialWalk || !(stillFollowing || stillOwnWork))
                    || currentBrainPath != null && (currentBrainPath != initialBrainPath
                    || currentBrainPath != navigation.getPath() || !(stillFollowing || stillOwnWork))) {
                return NavigationAttempt.fail("external_navigation");
            }
            if (navigation.getPath() != null && !navigation.isDone()) {
                if (!(boundOldPath || (stillFollowing || stillOwnWork) && currentBrainPath == navigation.getPath())) {
                    return NavigationAttempt.fail("external_navigation");
                }
                navigation.stop();
            }
            action.useWalkTarget();
            AgentWorkWalk.setTarget(level.getServer(), maid, goal, target, exactStand);
            action.captureEvidenceWalkTarget(maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null));
            state.actions.put(maid.getUUID(), action);
            var parentReach = internalReachSegment ? state.reachActions.get(maid.getUUID()) : null;
            if (parentReach == null || !AgentDecisionLoop.hasDescribedReachIntent(level.getServer(),
                    maid.getUUID(), goal.id(), parentReach.actionId(), parentReach.target())) {
                showNavigationDebugBubble(maid, target, batch);
            }
        } else {
            var before = AgentNativePathBinding.before(navigation);
            if (caveRoute == null && !plannedWater && (before == null
                    || before.path() != null && !navigation.isDone()
                    || !AgentWorkWalk.highPriorityAllowsYield(maid) || maid.isUnderWater()
                    || maid.getSwimManager().isGoingToBreath()
                    || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                    || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent())) {
                return NavigationAttempt.fail("external_navigation");
            }
            boolean started = navigation.moveTo(route.path(), NAVIGATION_SPEED);
            Path actualPath = navigation.getPath();
            if (caveRoute == null && !plannedWater) {
                var after = AgentNativePathBinding.before(navigation);
                boolean clear = maid.level() == level && maid.getNavigation() == navigation
                        && AgentWorkWalk.highPriorityAllowsYield(maid) && !maid.isUnderWater()
                        && !maid.getSwimManager().isGoingToBreath()
                        && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                        && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty();
                var installation = after == null ? AgentNativePathBinding.Installation.EXTERNAL
                        : AgentNativePathBinding.classifyInstallation(before.path(), before.writes(), route.path(),
                        after.path(), after.writes(), started, clear);
                if (installation != AgentNativePathBinding.Installation.OWNED) {
                    var current = AgentNativePathBinding.before(navigation);
                    if (installation == AgentNativePathBinding.Installation.FAILED && after != null
                            && current != null && after.path() == route.path()
                            && AgentNativePathBinding.canClearInstallation(after.path(), current.path(),
                            after.writes(), current.writes(), clear)) {
                        navigation.stop();
                    }
                    return NavigationAttempt.fail(installation == AgentNativePathBinding.Installation.EXTERNAL
                            ? "external_navigation" : "navigation_failed");
                }
            }
            if (actualPath == null || plannedWater && (!started || actualPath != route.path())) {
                if (!plannedWater || actualPath == route.path()) navigation.stop();
                rememberNavigationFailure(state, goal, maid, target, "navigation_failed", now);
                return NavigationAttempt.fail("navigation_failed");
            }
            if (fluidEgress && !AgentFluidEgress.inspect(level, actualPath, maid.blockPosition(), target, egressFluid)) {
                navigation.stop();
                return NavigationAttempt.fail("fluid_egress_unsafe_path");
            }
            if ((caveRoute == null || plannedWater) && !fluidEgress) {
                AgentSurfaceSwim.Result installed = AgentSurfaceSwim.inspect(level, actualPath, target);
                String failure = installed.failure();
                if (failure == null && plannedWater && maid.isInWater() && isTeamGoal(goal) && !internalReachSegment) {
                    if (!surfaceRouteValid(level, maid, actualPath, target, false, maid.blockPosition())) {
                        failure = "team_shore_path_unsafe";
                    }
                } else if (failure == null && installed.water() != plannedWater) {
                    failure = "surface_path_changed";
                }
                if (failure == null && installed.water() && (!actualPath.canReach() || !AgentScoutObservation.endsAt(actualPath, target))) {
                    failure = "surface_path_target_unreachable";
                }
                if (failure != null) {
                    navigation.stop();
                    rememberNavigationFailure(state, goal, maid, target, failure, now);
                    return NavigationAttempt.fail(failure);
                }
            }
            action.attachPath(actualPath);
            if (caveRoute == null || plannedWater) {
                action.bindNativePath(AgentNativePathBinding.installed(maid, level, navigation, route.path(), before, started));
            }
            state.actions.put(maid.getUUID(), action);
            var parentReach = internalReachSegment ? state.reachActions.get(maid.getUUID()) : null;
            if (parentReach == null || !AgentDecisionLoop.hasDescribedReachIntent(level.getServer(),
                    maid.getUUID(), goal.id(), parentReach.actionId(), parentReach.target())) {
                showNavigationDebugBubble(maid, target, batch);
            }
        }
        // 工具入口的受理也要通知续跑状态机：前台已经有一个真实动作在跑时，
        // 首轮后台规划必须等它的终态，而不是再叠一个决策。reach-interact 的内部
        // 分段不单独唤醒规划，只由整个交互动作结束时回执一次。
        if (!internalReachSegment && batch == null && goal.caveRoute() == null) {
            AgentDecisionLoop.onNavigationAccepted(level.getServer(), maid.getUUID(),
                    goal.id(), action.actionId(), now);
        }
        return new NavigationAttempt(true, "", action.actionId(),
                target.getX(), target.getY(), target.getZ());
    }

    /**
     * 当前委托是否属于允许普通跟随/闲逛暂时让路的范围。只认服务端已冻结、仍有效、
     * 尚未被取消/阻塞/完成/过期/卸载的“单个铁锭”契约，并保留呼吸救援、游泳、坐下、
     * 骑乘、守家召回和主动攻击等高优先级行为。这里不写世界，只读现有状态。
     */
    static boolean isSingleIronIngotGoal(AgentGoal goal) {
        if (goal == null || !goal.contract().isVerified()) {
            return false;
        }
        List<AgentGoalProgress.Requirement> requirements = goal.contract().requirements();
        return requirements.size() == 1
                && "minecraft:iron_ingot".equals(requirements.get(0).itemId())
                && requirements.get(0).count() == 1;
    }

    /**
     * Mixin 的唯一查询入口：当前这女仆是否有一个仍可继续执行的单铁锭委托，允许普通
     * 跟随的下一步让路。非服务端主线程、未安装/未恢复状态或任何边界不满足都返回 false。
     *
     * <p>具体实现放在 {@link AgentWorkWalk}：普通 JUnit 不能在没有 access transformer
     * 的情况下链接 TLM 的 {@code EntityMaid}，所以依赖该实体的字节码不进入本类的验证
     * 路径。这里保持原公开签名，供 Mixin 与游戏内路径调用。</p>
     */
    public static boolean shouldYieldFollowOwner(EntityMaid maid) {
        if (maid != null && maid.level() instanceof ServerLevel level) {
            var state = existingState(level.getServer());
            if (state != null) {
                synchronized (state) {
                    AgentGoal goal = state.goals.get(maid.getUUID());
                    if (goal != null && (usesPrivateMaterialRun(goal) || isTeamGoal(goal))) {
                        if (keepsIronReturnTask(level.getServer(), goal, maid)) {
                            return AgentWorkWalk.highPriorityAllowsYield(maid);
                        }
                        if (isTeamGoal(goal)) return AgentWorkWalk.workYieldActive(level.getServer(), goal, maid);
                        AgentMaterialRun run = state.materialRuns.get(maid.getUUID());
                        ServerPlayer owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
                        return run != null && run.matches(goal) && owner != null && owner.level() == level
                                && AgentMaterialRun.priorityClear(maid)
                                && AgentWorkWalk.workYieldActive(level.getServer(), goal, maid);
                    }
                }
            }
        }
        return AgentWorkWalk.shouldYieldFollowOwner(maid);
    }

    /** 只读目标表；供隔离的 {@link AgentWorkWalk} 在不创建新状态时查询。 */
    static AgentGoal goalFor(MinecraftServer server, UUID maidId) {
        if (server == null || maidId == null) {
            return null;
        }
        PerServer state = existingState(server);
        if (state == null) {
            return null;
        }
        synchronized (state) {
            return state.goals.get(maidId);
        }
    }

    static boolean isTeamGoal(AgentGoal goal) {
        return goal != null && goal.isTeamOrder();
    }

    public static void beforeNativeMaidPickup(MaidPickupEvent.ItemResultPre event) {
        AgentHuntPickup.before(event);
    }

    public static void afterNativeMaidPickup(MaidPickupEvent.ItemResultPost event) {
        AgentHuntPickup.after(event);
    }

    static long goalTtl(MinecraftServer server, AgentGoal goal) {
        return isTeamGoal(goal) ? GroupTeamDelegation.workerDuration(server, goal.id()) : GOAL_TTL_TICKS;
    }

    private static boolean expired(MinecraftServer server, AgentGoal goal, long age) {
        if (!isTeamGoal(goal) && isPaused(server, goal.maidUuid(), goal.id())) return false;
        long ttl = goalTtl(server, goal);
        return age < 0 || age > ttl || isTeamGoal(goal) && age == ttl;
    }

    private static boolean teamSlotReserved(MinecraftServer server, AgentGoal goal) {
        return isTeamGoal(goal) && GroupTeamDelegation.hasAssignment(server, goal.id(), goal.maidUuid());
    }

    public static boolean canStartTeamWorker(ServerPlayer owner, Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)
                || owner.level() != level || !level.getServer().isSameThread() || owner.isSpectator() || !owner.isAlive()
                || !maid.isOwnedBy(owner) || !maid.isAlive() || !PhoneHelper.hasPhone(maid)
                || !AgentWorkWalk.highPriorityAllowsYield(maid) || AgentGroupMining.isMining(maid)) return false;
        var state = state(level.getServer());
        var previous = state.goals.get(maid.getUUID());
        return (previous == null || previous.status().terminal())
                && !teamSlotReserved(level.getServer(), previous)
                && !state.ironWalks.containsKey(maid.getUUID())
                && (AgentNavigation.isFollowingOwner(maid) || !AgentAutonomousWork.hasActivePath(maid)
                && !maid.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET));
    }

    private static final String HUNTED_FERTILIZER_REQUEST =
            " Craft an axe, hunt a skeleton for bone, and convert its bone to bone meal for the crop.";

    static boolean requiresHuntedFertilizer(AgentGoal goal) {
        return goal.isTeamOrder() && goal.requestText().endsWith(HUNTED_FERTILIZER_REQUEST);
    }

    public static boolean beginTeamWorker(ServerPlayer owner, Entity entity, UUID stableId,
                                          String goalId, long started, String item, int quantity) {
        return beginTeamWorker(owner, entity, stableId, goalId, started, item, quantity, false);
    }

    public static boolean beginTeamWorker(ServerPlayer owner, Entity entity, UUID stableId,
                                          String goalId, long started, String item, int quantity,
                                          boolean huntedFertilizer) {
        return beginTeamWorker(owner, entity, stableId, goalId, started, item, quantity, huntedFertilizer, false);
    }

    static boolean beginLiveTeamWorker(ServerPlayer owner, Entity entity, UUID stableId, String goalId,
                                       long started, String species, int quantity) {
        return beginTeamWorker(owner, entity, stableId, goalId, started, species, quantity, false, true);
    }

    private static boolean beginTeamWorker(ServerPlayer owner, Entity entity, UUID stableId,
                                            String goalId, long started, String item, int quantity,
                                            boolean huntedFertilizer, boolean live) {
        if (!canStartTeamWorker(owner, entity) || !(entity instanceof EntityMaid maid)
                || !(maid instanceof StableIdProvider identity)
                || !stableId.toString().equals(identity.getStableId()) || !goalId.startsWith("team/")
                || !GroupTeamDelegation.permits(owner.getServer(), goalId, maid.getUUID())) return false;
        var server = owner.getServer();
        var counts = live ? Map.<String, Integer>of() : GroupTeamDelegation.startingStock(server, goalId, maid.getUUID());
        if (counts == null || !live && !inventorySnapshot(maid).valid()) return false;
        var baseline = AgentGoalProgress.Baseline.of(counts);
        var state = state(server);
        var previous = state.goals.get(maid.getUUID());
        if (previous != null) discardOutcomes(state, previous.id());
        state.terminals.remove(maid.getUUID());
        state.materialReceipts.remove(maid.getUUID());
        state.resourceResults.remove(maid.getUUID());
        var contract = live ? AgentGoalProgress.Contract.unverified(AgentLiveDelivery.CONTRACT)
                : AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement(item, quantity,
                        GroupTeamDelegation.bookLevels(server, goalId, maid.getUUID(), item))));
        var goal = AgentGoal.begin(goalId, owner.getUUID(), stableId.toString(), maid.getUUID(),
                maid.level().dimension(), (live ? "Bring alive " : "Acquire ") + quantity + " " + item + " for the team."
                        + (huntedFertilizer ? HUNTED_FERTILIZER_REQUEST : ""),
                started, contract,
                baseline, new AgentGoal.Origin(maid.level().dimension(), owner.blockPosition()),
                AgentGoal.PerceptionMode.UNLIMITED);
        state.goals.put(maid.getUUID(), goal);
        AgentAutonomousWork.enter(maid, goal);
        persist(server, goal);
        if (!live) resumeTeamWorker(owner, entity, goalId);
        return true;
    }

    public record TeamWorkerProgress(int delivered, boolean terminal, String reason) {}

    public static Map<String, Integer> teamStartingStock(Entity entity, String orderPrefix) {
        return teamStartingStock(entity, orderPrefix, Map.of());
    }

    public static Map<String, Integer> teamStartingStock(Entity entity, String orderPrefix,
                                                        Map<String, Integer> bookLevels) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)) return null;
        var previous = state(level.getServer()).goals.get(maid.getUUID());
        var baseline = isTeamGoal(previous) && previous.id().startsWith(orderPrefix)
                ? previous.baseline() : inventorySnapshot(maid, bookLevels);
        if (baseline.valid() && !bookLevels.isEmpty() && orderPrefix.startsWith("team/")
                && (!isTeamGoal(previous) || !previous.id().startsWith(orderPrefix))) {
            AgentExactBookCargo.capture(maid, orderPrefix);
        }
        return baseline.valid() ? baseline.counts() : null;
    }

    public static Map<String, Integer> teamCargo(Entity entity, Map<String, Integer> baseline,
                                                 java.util.Set<String> items) {
        return teamCargo(entity, baseline, items, Map.of());
    }

    public static Map<String, Integer> teamCargo(Entity entity, Map<String, Integer> baseline,
                                                 java.util.Set<String> items, Map<String, Integer> bookLevels) {
        if (!(entity instanceof EntityMaid maid)) return Map.of();
        var stock = inventorySnapshot(maid, bookLevels);
        if (!stock.valid()) return Map.of();
        var cargo = new HashMap<String, Integer>();
        for (String item : items) {
            int earned = stock.counts().getOrDefault(item, 0) - baseline.getOrDefault(item, 0);
            if (AgentNativeFishing.fishItem(item)) {
                var goal = goalFor(maid.getServer(), maid.getUUID());
                if (!AgentNativeFishing.applies(goal) || goal.status().terminal()
                        || !goal.contract().requirements().get(0).itemId().equals(item)) continue;
                int delivered = goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
                earned = Math.min(earned, AgentNativeFishing.credited(maid, goal.id()) - delivered);
            }
            if (earned > 0) {
                int available = AgentBookOrder.ITEM.equals(item) && !bookLevels.isEmpty()
                        ? stock.counts().getOrDefault(item, 0) : AgentGoalDelivery.countTeamCargo(maid, item);
                cargo.put(item, Math.min(earned, available));
            }
        }
        cargo.values().removeIf(count -> count == 0);
        return Map.copyOf(cargo);
    }

    public static int handoffTeamCargo(ServerPlayer owner, Entity source, Entity target, String item, int count) {
        return handoffTeamCargo(owner, source, target, item, count, Map.of());
    }

    public static int handoffTeamCargo(ServerPlayer owner, Entity source, Entity target, String item, int count,
                                       Map<String, Integer> storedEnchantments) {
        return AgentGoalDelivery.handoffTeamCargo(owner, source, target, item, count, storedEnchantments);
    }

    public static boolean teamMaterialAllowed(MinecraftServer server, UUID worker, String goal, String item) {
        return teamMaterialAllowed(server, worker, goal, item, null);
    }

    public static boolean teamMaterialAllowed(MinecraftServer server, UUID worker, String goal, String item,
                                               AgentBookOrder.Material material) {
        var ctx = backgroundContext(server, worker, goal).orElse(null);
        if (material != null) {
            return ctx != null && isTeamGoal(ctx.goal()) && AgentBookOrder.ITEM.equals(item)
                    && material.enchantment() != null && material.level() > 0
                    && material.level() <= material.limits().getOrDefault(material.enchantment(), 0)
                    && ctx.goal().contract().requirements().stream().anyMatch(requirement ->
                            item.equals(requirement.itemId()) && requirement.storedEnchantments().equals(material.limits()));
        }
        return ctx != null && isTeamGoal(ctx.goal())
                && ctx.goal().contract().requirements().stream().noneMatch(requirement -> requirement.itemId().equals(item))
                && (AgentFishingBookSupply.anvilMaterial(ctx, item)
                        || AgentCraftAction.authorizesMaterial(ctx.level(), ctx.goal(), item));
    }

    public static int teamMaterialCount(MinecraftServer server, UUID worker, String goal, String item) {
        return teamMaterialCount(server, worker, goal, item, null);
    }

    public static int teamMaterialCount(MinecraftServer server, UUID worker, String goal, String item,
                                        AgentBookOrder.Material material) {
        var ctx = backgroundContext(server, worker, goal).orElse(null);
        if (material != null) {
            return ctx == null ? 0 : AgentExactBookCargo.materials(ctx.maid(), goal).stream()
                    .filter(material::matches).mapToInt(ItemStack::getCount).sum();
        }
        return ctx == null ? 0 : AgentGoalDelivery.count(ctx.maid(), item)
                + AgentTeamMaterials.heldFarmSupply(ctx.maid(), item);
    }

    public record TeamMaterialSlot(UUID backpack, com.huhutalk.integration.maid.MaidGapAccess.Chest chest,
                                   int slot) {}

    public static Map<TeamMaterialSlot, Integer> teamMaterialSlots(ServerPlayer owner, UUID worker, String goal,
                                                                   String item, int retain, boolean includeBag) {
        return teamMaterialSlots(owner, worker, goal, item, null, retain, includeBag);
    }

    public static Map<TeamMaterialSlot, Integer> teamMaterialSlots(ServerPlayer owner, UUID worker, String goal,
            String item, AgentBookOrder.Material material, int retain, boolean includeBag) {
        return teamMaterialSlots(owner, worker, goal, item, material, retain, includeBag, goal);
    }

    public static Map<TeamMaterialSlot, Integer> teamMaterialSlots(ServerPlayer owner, UUID worker, String goal,
            String item, AgentBookOrder.Material material, int retain, boolean includeBag, String orderGoal) {
        var maid = teamMaterialMaid(owner, worker, goal);
        return maid == null ? Map.of() : AgentTeamMaterials.slots(maid, item, material, retain, includeBag, orderGoal);
    }

    private static EntityMaid teamMaterialMaid(ServerPlayer owner, UUID worker, String goal) {
        if (goal == null) {
            var entity = owner.serverLevel().getEntity(worker);
            return entity instanceof EntityMaid maid && canStartTeamWorker(owner, entity) ? maid : null;
        }
        var ctx = backgroundContext(owner.server, worker, goal).orElse(null);
        return ctx != null && ctx.owner() == owner ? ctx.maid() : null;
    }

    public static int takeTeamMaterial(ServerPlayer owner, UUID donor, String donorGoal, UUID recipient,
                                       String recipientGoal, TeamMaterialSlot slot, String item, int count, int retain) {
        return takeTeamMaterial(owner, donor, donorGoal, recipient, recipientGoal, slot, item, null, count, retain);
    }

    public static int takeTeamMaterial(ServerPlayer owner, UUID donor, String donorGoal, UUID recipient,
            String recipientGoal, TeamMaterialSlot slot, String item, AgentBookOrder.Material material,
            int count, int retain) {
        var server = owner.server;
        if (!server.isSameThread() || count <= 0
                || isPaused(server, recipient, recipientGoal) || isPaused(server, donor, donorGoal)
                || !GroupTeamDelegation.permitsMaterialSource(owner, recipientGoal, recipient, donor, donorGoal, item)
                || !teamMaterialAllowed(server, recipient, recipientGoal, item, material)) return 0;
        var from = teamMaterialMaid(owner, donor, donorGoal);
        var to = teamMaterialMaid(owner, recipient, recipientGoal);
        if (from == null || to == null || !AgentWorkWalk.highPriorityAllowsYield(from)
                || !AgentWorkWalk.highPriorityAllowsYield(to) || from != to && !AgentGoalDelivery.canHandoff(from, to)) {
            return 0;
        }
        var state = existingState(server);
        if (actionExclusiveError(state, from) != null || actionExclusiveError(state, to) != null
                || state.reachActions.containsKey(donor) || state.reachActions.containsKey(recipient)
                || state.furnaceJobs.containsKey(donor) || state.furnaceJobs.containsKey(recipient)) return 0;
        if (slot.backpack() != null && donorGoal != null && !GroupTeamDelegation.isSupplyWorker(server, donorGoal, donor)) {
            var goal = state.goals.get(donor);
            int owned = goal.contract().requirements().stream().filter(req -> req.itemId().equals(item))
                    .mapToInt(AgentGoalProgress.Requirement::count).sum();
            int delivered = goal.deliveries().stream().filter(row -> row.itemId().equals(item))
                    .mapToInt(AgentGoalProgress.Delivery::count).sum();
            retain = Math.max(retain, owned - delivered);
        }
        var target = state.goals.get(recipient);
        boolean huntedBone = "minecraft:bone".equals(item) && requiresHuntedFertilizer(target)
                && !fertilizerReady(server, target);
        if (huntedBone && (slot.backpack() == null || donorGoal == null
                || AgentGoalSavedData.get(server).fertilizerStage(state.goals.get(donor)) != AgentHuntDemand.BONE_PICKED_UP)) {
            return 0;
        }
        int moved = AgentTeamMaterials.take(from, to, slot, item, material, count, retain, recipientGoal);
        if (moved > 0 && huntedBone) {
            AgentGoalSavedData.get(server).setFertilizerStage(target, AgentHuntDemand.BONE_PICKED_UP);
        }
        return moved;
    }

    public enum TeamControlResult { PAUSED, RESUMED, DENIED, UNSUPPORTED, BUSY, EXPIRED }

    public static boolean isPaused(MinecraftServer server, UUID maid, String goal) {
        return AgentGoalSavedData.get(server).isPaused(maid, goal);
    }

    public static boolean canControlTeamWorker(ServerPlayer owner, UUID worker, String goalId) {
        var server = owner.getServer();
        var state = existingState(server);
        if (state == null) return false;
        synchronized (state) {
            var goal = state.goals.get(worker);
            if (!isTeamGoal(goal) || goal.status().terminal() || !goal.id().equals(goalId)
                    || !owner.getUUID().equals(goal.ownerUuid()) || !supportsTeamWorkerPause(server, goal)) return false;
            return ownedTeamWorker(server, owner, goal) != null;
        }
    }

    private static EntityMaid ownedTeamWorker(MinecraftServer server, ServerPlayer owner, AgentGoal goal) {
        var maid = findMaidForGoal(server, goal);
        if (maid == null || !maid.isOwnedBy(owner) || goalIdentityReason(goal, owner, maid) != null) return null;
        return maid;
    }

    private static boolean supportsTeamWorkerPause(MinecraftServer server, AgentGoal goal) {
        return goal.contract().isVerified()
                && "minecraft:wheat".equals(goal.contract().requirements().get(0).itemId())
                && !GroupTeamDelegation.isSupplyWorker(server, goal.id(), goal.maidUuid());
    }

    public static TeamControlResult controlTeamWorker(ServerPlayer owner, UUID group, UUID order,
                                                       UUID worker, String goalId, boolean pause) {
        var server = owner.getServer();
        if (server == null || !server.isSameThread() || !owner.isAlive() || owner.isSpectator()
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner) return TeamControlResult.DENIED;
        var state = state(server);
        synchronized (state) {
            var goal = state.goals.get(worker);
            if (!isTeamGoal(goal) || !goal.id().equals(goalId) || !owner.getUUID().equals(goal.ownerUuid())
                    || !GroupTeamDelegation.authorizesWorkerControl(owner, group, order, worker, goalId)) {
                return TeamControlResult.DENIED;
            }
            var maid = ownedTeamWorker(server, owner, goal);
            if (maid == null) return TeamControlResult.DENIED;
            if (!supportsTeamWorkerPause(server, goal)) return TeamControlResult.UNSUPPORTED;
            long now = server.overworld().getGameTime();
            if (GroupTeamDelegation.workerTicksRemaining(server, goalId, now) == 0) {
                markTerminal(server, state, goal, AgentGoal.Status.EXPIRED, "goal_expired", maid, now);
                return TeamControlResult.EXPIRED;
            }
            if (goal.status().terminal()) return TeamControlResult.DENIED;
            var data = AgentGoalSavedData.get(server);
            if (data.isPaused(worker, goalId) == pause) {
                return pause ? TeamControlResult.PAUSED : TeamControlResult.RESUMED;
            }
            if (pause) {
                if (goalPauseBusy(server, state, goal)) return TeamControlResult.BUSY;
                data.setPaused(goal, true);
                suspendGoal(server, state, goal, maid, now);
            } else {
                data.setPaused(goal, false);
                AgentDecisionLoop.resumePaused(server, goal);
            }
            return pause ? TeamControlResult.PAUSED : TeamControlResult.RESUMED;
        }
    }

    private static boolean goalPauseBusy(MinecraftServer server, PerServer state, AgentGoal goal) {
        var worker = goal.maidUuid();
        var id = goal.id();
        var furnace = state.furnaceJobs.get(worker);
        var material = state.materialRuns.get(worker);
        var reach = state.reachActions.get(worker);
        return furnace != null && id.equals(furnace.goalId())
                || material != null && material.matches(goal) && !material.locationOrder()
                || reach != null && id.equals(reach.goalId()) && reach.interaction() == AgentReachInteract.Interaction.SMELT
                || AgentDecisionLoop.hasQueuedSmelt(server, worker, id);
    }

    private static void suspendGoal(MinecraftServer server, PerServer state, AgentGoal goal, EntityMaid maid, long now) {
        var worker = goal.maidUuid();
        boolean interrupted = state.actions.containsKey(worker) || state.reachActions.containsKey(worker)
                || scaffoldMatches(state, worker, goal.id());
        AgentDecisionLoop.suspend(server, worker, goal.id(), interrupted);
        cancelReachAction(state, worker, "goal_paused", maid, now);
        var navigation = state.actions.get(worker);
        if (navigation != null) {
            finishAction(state, navigation, AgentNavigation.Status.CANCELLED, "goal_paused", now, maid, false);
        }
        finishScaffold(state, worker, goal.id(), "blocked", "goal_paused", maid);
        AgentWorkWalk.release(server, worker, maid);
    }

    public static TeamWorkerProgress teamWorkerProgress(MinecraftServer server, UUID entity, String goalId) {
        var goal = state(server).goals.get(entity);
        if (!isTeamGoal(goal) || !goal.id().equals(goalId)) {
            return new TeamWorkerProgress(0, true, "assignment_unavailable");
        }
        int count = goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
        return new TeamWorkerProgress(count, goal.status().terminal(), goal.statusReason());
    }

    public static void stopTeamWorker(MinecraftServer server, UUID entity, String goalId, String reason) {
        var state = state(server);
        var goal = state.goals.get(entity);
        if (!isTeamGoal(goal) || !goal.id().equals(goalId) || goal.status().terminal()) return;
        var level = server.getLevel(goal.dimension());
        if (level != null) AgentHuntDemand.clear(level, entity);
        var status = AgentGoal.Status.INVALIDATED;
        if (isPaused(server, entity, goalId)) {
            if ("expired".equals(reason)) status = AgentGoal.Status.EXPIRED;
            if ("cancelled".equals(reason)) status = AgentGoal.Status.CANCELLED;
        }
        markTerminal(server, state, goal, status, reason, findMaidForGoal(server, goal),
                server.overworld().getGameTime());
    }

    public static void resumeTeamWorker(ServerPlayer owner, Entity entity, String goalId) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)
                || owner.level() != level || !level.getServer().isSameThread() || owner.isSpectator()) return;
        var server = level.getServer();
        var state = state(server);
        var goal = state.goals.get(maid.getUUID());
        long now = server.overworld().getGameTime();
        if (!isTeamGoal(goal) || !goal.id().equals(goalId) || goal.status().terminal()) return;
        if (AgentLiveDelivery.isLiveGoal(goal) || isPaused(server, maid.getUUID(), goalId)) return;
        if (!AgentAutonomousWork.ownsTask(maid, goal)) {
            stopTeamWorker(server, maid.getUUID(), goalId, "maid_task_changed");
            return;
        }
        if (AgentNativeFishing.active(maid)) return;
        if (invalidReasonForTick(goal, maid, server, now) != null || !AgentWorkWalk.highPriorityAllowsYield(maid)) return;

        var requirement = goal.contract().requirements().get(0);
        AgentTeamCargo.recoverPending(owner, maid, goal, requirement.itemId());
        if (settleNearbyTeamWorker(owner, entity, goalId)) return;
        if (state.materialRuns.containsKey(maid.getUUID())) return;
        boolean fishing = AgentNativeFishing.applies(goal) && !GroupTeamDelegation.isSupplyWorker(server, goalId, maid.getUUID());
        if (teamReturnReady(goal, maid)) {
            if (state.actions.containsKey(maid.getUUID()) || state.reachActions.containsKey(maid.getUUID())
                    || state.furnaceJobs.containsKey(maid.getUUID())) return;
            if (maid.onGround() && !AgentNativeGeometry.inLiquid(maid) && owner.distanceToSqr(maid.getX(), maid.getY(), maid.getZ()) <= 9
                    && AgentGoalDelivery.handoffVisible(maid, owner)) {
                deliverTeamWorker(server, state, goal, maid, owner, now);
            } else if (fishing) {
                navigateTeamHandoff(new BackgroundContext(goal, owner, maid, level, now));
            } else {
                if (AgentDecisionLoop.statusFor(server, maid.getUUID(), goalId) == null) {
                    AgentDecisionLoop.onGoalBegun(server, goal, maid);
                }
                if (!AgentDecisionLoop.returnTeamWorker(new BackgroundContext(goal, owner, maid, level, now))) {
                    navigateTeamHandoff(new BackgroundContext(goal, owner, maid, level, now));
                }
            }
            return;
        }
        if (fishing) {
            AgentNativeFishing.advance(new BackgroundContext(goal, owner, maid, level, now));
            return;
        }
        var planner = AgentDecisionLoop.statusFor(server, maid.getUUID(), goalId);
        if (planner == null) {
            AgentDecisionLoop.onGoalBegun(server, goal, maid);
        } else if (!AgentDecisionLoop.isContinuable(server, maid.getUUID(), goalId)) {
            stopTeamWorker(server, maid.getUUID(), goalId, planner.reason());
        }
    }

    public static boolean settleNearbyTeamWorker(ServerPlayer owner, Entity entity, String goalId) {
        if (!(entity instanceof EntityMaid maid) || maid.level() != owner.level()
                || !owner.getServer().isSameThread() || owner.isSpectator()
                || !maid.onGround() || AgentNativeGeometry.inLiquid(maid) || owner.distanceToSqr(entity) > 9
                || !AgentGoalDelivery.handoffVisible(maid, owner)) return false;
        var server = owner.getServer();
        var state = state(server);
        var id = maid.getUUID();
        var goal = state.goals.get(id);
        long now = server.overworld().getGameTime();
        if (!isTeamGoal(goal) || AgentLiveDelivery.isLiveGoal(goal) || !goal.id().equals(goalId) || !owner.getUUID().equals(goal.ownerUuid())
                || invalidReasonForTick(goal, maid, server, now) != null || !AgentWorkWalk.highPriorityAllowsYield(maid)
                || GroupTeamDelegation.isSupplyWorker(server, goalId, id)
                || state.actions.containsKey(id) || state.reachActions.containsKey(id)
                || state.furnaceJobs.containsKey(id) || state.materialRuns.containsKey(id)) return false;
        return deliverTeamWorker(server, state, goal, maid, owner, now);
    }

    /** Continues the physical return of an existing expedition after recall or loss of outing permission. */
    public static boolean resumeLocationRecall(MinecraftServer server, String goalId, UUID worker, boolean requested) {
        var state = state(server);
        var goal = state.goals.get(worker);
        if (!isTeamGoal(goal) || !goal.id().equals(goalId) || goal.status().terminal()) return false;
        var data = AgentGoalSavedData.get(server);
        var trip = data.locationTrip(goal);
        if (trip == null || !requested && !trip.walkingBack()
                && !(trip.teleported() && !AgentFriendlyEncounter.enabled(server.getLevel(goal.dimension())))) return false;
        return AgentLocationSearch.recall(server, state, goal, trip, data);
    }

    static void cancelLocationActions(PerServer state, UUID worker, EntityMaid maid, long now) {
        cancelReachAction(state, worker, "location_recalled", maid, now);
        var action = state.actions.get(worker);
        if (action != null) finishAction(state, action, AgentNavigation.Status.CANCELLED, "location_recalled", now, maid);
    }

    static boolean locationWalkingBack(MinecraftServer server, UUID worker, String goalId) {
        var goal = state(server).goals.get(worker);
        if (!isTeamGoal(goal) || goal.status().terminal() || !goal.id().equals(goalId)) return false;
        var trip = AgentGoalSavedData.get(server).locationTrip(goal);
        return trip != null && trip.walkingBack();
    }

    static boolean teamMilkPending(MinecraftServer server, AgentGoal goal) {
        return state(server).goals.values().stream().anyMatch(peer -> isTeamGoal(peer) && !peer.status().terminal()
                && !AgentLiveDelivery.isLiveGoal(peer)
                && peer.contract().requirements().get(0).itemId().equals("minecraft:milk_bucket")
                && GroupTeamDelegation.sameOrder(server, goal.id(), goal.maidUuid(), peer.id(), peer.maidUuid()));
    }

    static NavigationAttempt navigateTeamHandoff(BackgroundContext ctx) {
        return navigateTeamHandoff(ctx, stand -> true);
    }

    static NavigationAttempt navigateTeamHandoff(BackgroundContext ctx, java.util.function.Predicate<BlockPos> retryable) {
        var feet = ctx.maid().blockPosition();
        var ownerFeet = ctx.owner().blockPosition().immutable();
        var stands = new ArrayList<BlockPos>();
        var state = state(ctx.level().getServer());
        for (var pos : BlockPos.withinManhattan(ownerFeet, 3, 3, 3)) {
            if (pos.equals(ownerFeet) || pos.equals(feet) || !retryable.test(pos)) continue;
            double floor = AgentScoutRoutes.villageFloor(ctx.level(), ctx.maid(), pos);
            if (Math.floor(floor) != pos.getY()) continue;
            var landing = new Vec3(pos.getX() + .5, floor, pos.getZ() + .5);
            if (!teamStandAvailable(ctx, pos) || !AgentGoalDelivery.handoffVisibleFrom(
                    ctx.level(), ctx.maid(), landing, ctx.owner())) continue;
            if (state.actions.values().stream().anyMatch(action -> action.running()
                    && action.dimension().equals(ctx.level().dimension()) && action.target().equals(pos))) continue;
            stands.add(pos.immutable());
        }
        stands.sort(java.util.Comparator.comparingDouble(feet::distSqr));
        var failure = NavigationAttempt.fail("owner_no_safe_stand");
        for (var stand : stands) {
            var result = navigateTeamReturnSegment(ctx, stand);
            if (result.ok()) {
                GroupTeamDelegation.recordReceipt(ctx.level().getServer(), ctx.goal().id(), ctx.maid().getUUID(),
                        "intent/handoff_stand", "feet=" + feet.toShortString() + " stand=" + stand.toShortString()
                                + " action=" + result.actionId());
                return result;
            }
            if ("external_navigation".equals(result.reason())) return result;
            failure = result;
        }
        return failure;
    }

    static NavigationAttempt navigateTeamReturnSegment(BackgroundContext ctx, BlockPos stand) {
        return navigateTeamSurfaceSegment(ctx, stand, true);
    }

    static void pauseLiveWalk(BackgroundContext ctx) {
        var server = ctx.level().getServer();
        var state = state(server);
        var action = state.actions.get(ctx.maid().getUUID());
        if (action != null && ctx.goal().id().equals(action.goalId())) {
            cancelActiveAction(state, ctx.maid().getUUID(), "live_delivery_replan", ctx.maid(), ctx.now());
        }
    }

    static NavigationAttempt navigateTeamSurfaceSegment(BackgroundContext ctx, BlockPos stand, boolean returningToOwner) {
        var maid = ctx.maid();
        var state = state(ctx.level().getServer());
        if (state.actions.containsKey(maid.getUUID())) return NavigationAttempt.fail("external_navigation");
        if (!teamStandAvailable(ctx, stand)) return NavigationAttempt.fail("team_return_stand_unavailable");
        var result = navigateValidated(state, ctx.level(), maid, ctx.goal(), stand, ctx.now(),
                false, true, null, true, true);
        var trip = returningToOwner ? AgentGoalSavedData.get(ctx.level().getServer()).locationTrip(ctx.goal()) : null;
        if (result.ok() && trip != null && trip.walkingBack()) state.actions.get(maid.getUUID()).markLocationRecall();
        if (result.ok() && returningToOwner
                && new BlockPos(result.x(), result.y(), result.z()).distSqr(ctx.owner().blockPosition()) <= 9) {
            state.actions.get(maid.getUUID()).bindCargoRecipient(ctx.owner().blockPosition());
        }
        return result;
    }

    private static boolean teamStandAvailable(BackgroundContext ctx, BlockPos stand) {
        var maid = ctx.maid();
        return !stand.equals(ctx.owner().blockPosition()) && maid.isWithinRestriction(stand)
                && ctx.level().mayInteract(ctx.owner(), stand)
                && ctx.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        new net.minecraft.world.phys.AABB(stand).expandTowards(0, maid.getBbHeight() - 1, 0),
                        entity -> entity.isAlive() && entity != maid).isEmpty();
    }

    static ResourceAttempt placeTeamSurfaceSupport(BackgroundContext ctx, String item, BlockPos target) {
        var maid = ctx.maid();
        var state = state(ctx.level().getServer());
        String error = targetActionError(state, ctx.level(), maid, target);
        if (error != null) return ResourceAttempt.fail(error);
        var result = AgentCraftAction.placeBasic(ctx.level(), maid, ctx.goal(), item, target);
        if (result.ok()) rememberPlacedBlock(state, ctx.goal(), maid, target, ctx.now());
        return new ResourceAttempt(result.ok(), result.reason(), result.json());
    }

    static boolean beginTeamProduction(BackgroundContext context, String item, int minimum) {
        var server = context.level().getServer();
        var maid = context.maid();
        var state = state(server);
        if (isPaused(server, maid.getUUID(), context.goal().id())
                || state.materialRuns.containsKey(maid.getUUID())) return false;
        var failure = AgentGoalSavedData.get(server).productionFailure(context.goal(), item);
        if (failure != null && !failure.changed(context.level(), maid, context.owner(), context.goal())) return false;
        var run = AgentMaterialRun.teamProduction(context, item, minimum);
        if (run == null) return false;
        state.materialRuns.put(maid.getUUID(), run);
        GroupTeamDelegation.recordReceipt(server, context.goal().id(), maid.getUUID(), "intent/production",
                item + " inventory target " + minimum);
        return true;
    }

    static boolean hasPendingTeamBatch(BackgroundContext context) {
        if (!isTeamGoal(context.goal())) return false;
        var state = state(context.level().getServer());
        var worker = context.maid().getUUID();
        return state.materialRuns.containsKey(worker) || state.furnaceJobs.containsKey(worker);
    }

    static boolean teamReturnReady(AgentGoal goal, EntityMaid maid) {
        return fertilizerReady(maid.getServer(), goal) && AgentTeamCargo.returnReady(goal, maid);
    }

    private static boolean deliverTeamWorker(MinecraftServer server, PerServer state, AgentGoal goal,
                                             EntityMaid maid, ServerPlayer owner, long now) {
        return !isPaused(server, goal.maidUuid(), goal.id())
                && fertilizerReady(server, goal) && AgentTeamCargo.deliver(server, state, goal, maid, owner, now);
    }

    static boolean fertilizerReady(MinecraftServer server, AgentGoal goal) {
        return !requiresHuntedFertilizer(goal) || GroupTeamDelegation.huntedFertilizerApplied(server, goal.id());
    }

    static int fertilizerStage(ServerLevel level, AgentGoal goal) {
        return AgentGoalSavedData.get(level.getServer()).fertilizerStage(goal);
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
        return navigateForGoal(server, maidId, goalId, x, y, z, false);
    }

    static NavigationAttempt navigateForGoal(MinecraftServer server, UUID maidId, String goalId,
                                             int x, int y, int z, boolean exactObservationStand) {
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
            BlockPos target = new BlockPos(x, y, z);
            if (isSingleIronIngotGoal(goal) && goal.caveRoute() == null
                    && mutableMemory(state, goal, maidId).isFailed(target, ctx.maid().blockPosition())) {
                return NavigationAttempt.fail("navigation_target_recently_failed");
            }
            return navigateValidated(state, ctx.level(), ctx.maid(), goal,
                    target, Math.max(now, ctx.now()), false, false, null, exactObservationStand);
        }
    }

    static NavigationAttempt navigateHeldReturn(MinecraftServer server, UUID maidId, String goalId, int x, int y, int z) {
        if (server == null || !server.isSameThread()) return NavigationAttempt.fail("not_server_thread");
        PerServer state = existingState(server);
        if (state == null) return NavigationAttempt.fail("no_active_goal");
        synchronized (state) {
            var context = backgroundContext(server, maidId, goalId);
            if (context.isEmpty()) return NavigationAttempt.fail("goal_invalidated");
            var ctx = context.get();
            var goal = ctx.goal();
            var route = goal.caveRoute();
            var cave = state.caveActions.get(maidId);
            var maid = ctx.maid();
            var level = ctx.level();
            BlockPos target = new BlockPos(x, y, z);
            BlockPos feet = maid.blockPosition().immutable();
            if (route == null || route.phase() != AgentCaveRoute.Phase.RETURN_UNVERIFIED
                    || !"cave_return_unreachable".equals(route.returnReason())
                    || cave == null || cave.failedReturnJson(goal) == null || cave.heldRecoveryId != null
                    || route.route().isEmpty() || !target.equals(route.route().get(route.route().size() - 1)))
                return NavigationAttempt.fail("cave_return_unreachable");
            if (state.actions.containsKey(maidId) || state.reachActions.containsKey(maidId)
                    || state.scaffoldSteps.containsKey(maidId) || state.furnaceJobs.containsKey(maidId)
                    || !nativePriorityClear(maid) || !maid.onGround() || AgentNativeGeometry.inLiquid(maid)
                    || !AgentWorkWalk.workYieldActive(server, goal, maid)
                    || feet.distSqr(target) > AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE
                    || !level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)
                    || !AgentNavigation.isChunkLoaded(level, feet) || !AgentNavigation.isChunkLoaded(level, target)
                    || !AgentScoutObservation.isUsableStand(level, feet))
                return NavigationAttempt.fail("native_activity_in_progress");
            var nav = maid.getNavigation();
            var before = AgentNativePathBinding.before(nav);
            if (before == null || before.path() != null) return NavigationAttempt.fail("native_activity_in_progress");
            var path = AgentNavigation.createPath(maid, level, target, true);
            if (!path.ok() || !surfaceRouteValid(level, maid, path.path(), target, true, feet))
                return NavigationAttempt.fail("cave_return_unreachable");
            var action = new AgentNavigation(UUID.randomUUID().toString(), goal.id(), maidId, level.dimension(), target, ctx.now(), true);
            action.captureLandingSupport(level.getBlockState(target.below()));
            if (state.actions.putIfAbsent(maidId, action) != null) return NavigationAttempt.fail("action_in_progress");
            if (!feet.equals(maid.blockPosition()) || !nativePriorityClear(maid)
                    || !surfaceInstall(state, level, maid, goal, action, nav, before, path.path(), target, true, feet, null)) {
                state.actions.remove(maidId, action);
                return NavigationAttempt.fail("cave_return_unreachable");
            }
            cave.heldRecoveryId = action.actionId();
            return new NavigationAttempt(true, "navigation_accepted", action.actionId(), x, y, z);
        }
    }

    static BlockPos recoveryCandidate(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                      AgentResourceMemory.State memory) {
        if (level == null || maid == null || goal == null || memory == null || !level.getServer().isSameThread()) return null;
        PerServer state = existingState(level.getServer());
        if (state == null) return null;
        synchronized (state) {
            var context = backgroundContext(level.getServer(), maid.getUUID(), goal.id());
            AgentProspectStair.State stair = goal.prospectStair();
            if (context.isEmpty() || context.get().maid() != maid || state.goals.get(maid.getUUID()) != goal
                    || !isSingleIronIngotGoal(goal) || goal.caveRoute() != null || stair == null
                    || !goal.id().equals(stair.goalId())
                    || state.reachActions.containsKey(maid.getUUID()) || state.furnaceJobs.containsKey(maid.getUUID())
                    || actionExclusiveError(state, maid) != null || maid.level() != level || !maid.onGround()
                    || !AgentScoutObservation.isUsableStand(level, maid.blockPosition())) return null;
            var diagnosis = AgentGoalObservation.diagnoseRoute(level, goal, maid.blockPosition(), memory);
            if (diagnosis == null || diagnosis.obstacle() == null) return null;
            BlockPos target = diagnosis.destination(), obstacle = diagnosis.obstacle();
            if (!level.isInWorldBounds(obstacle) || !level.getWorldBorder().isWithinBounds(obstacle)) return null;
            if ("possible_transition_clearance".equals(diagnosis.category()) && obstacle.equals(target.above(2))
                    && stair.canRecoverClearance(target) && stair.remaining() > 0 && AgentProspectAction.clearanceRecoveryRejection(level, maid, goal, obstacle) == null) return target;
            if (!stair.recoveryUsed() && "missing_support".equals(diagnosis.category()) && obstacle.equals(target.below())
                    && landingMarginSafe(level, maid.blockPosition(), target)
                    && AgentCraftAction.canPlaceRecoverySupport(level, maid, obstacle)) return target;
            return null;
        }
    }

    private static boolean landingMarginSafe(ServerLevel level, BlockPos from, BlockPos target) {
        return AgentNavigationRecovery.landingMarginSafe(from, target, neighbor -> {
            if (!level.isInWorldBounds(neighbor) || !level.isInWorldBounds(neighbor.above())
                    || !level.isInWorldBounds(neighbor.below())
                    || !level.getWorldBorder().isWithinBounds(neighbor)) return false;
            var chunk = level.getChunkSource().getChunkNow(neighbor.getX() >> 4, neighbor.getZ() >> 4);
            if (chunk == null) return false;
            if (AgentScoutObservation.isUsableStand(level, neighbor)) return true;
            BlockState state = chunk.getBlockState(neighbor);
            return state.getFluidState().isEmpty()
                    && net.minecraft.world.level.block.Block.isShapeFullBlock(state.getCollisionShape(level, neighbor));
        });
    }

    static ResourceAttempt recoverNavigationForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                     int x, int y, int z) {
        return recoverNavigationForGoal(server, maidId, goalId, x, y, z, null);
    }

    private static ResourceAttempt recoverNavigationForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                             int x, int y, int z, AgentProspectStairs batch) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank() || !server.isSameThread())
            return ResourceAttempt.fail("not_server_thread");
        PerServer state = existingState(server);
        if (state == null) return ResourceAttempt.fail("no_active_goal");
        synchronized (state) {
            purgeExpired(server, state);
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null) return ResourceAttempt.fail("no_active_goal");
            if (!goal.id().equals(goalId)) return ResourceAttempt.fail("goal_id_mismatch");
            var maybe = backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) return ResourceAttempt.fail("goal_invalidated");
            var context = maybe.get();
            AgentProspectStair.State stair = goal.prospectStair();
            if (!isSingleIronIngotGoal(goal) || goal.caveRoute() != null || stair == null
                    || !goal.id().equals(stair.goalId())) return ResourceAttempt.fail("recovery_not_available");
            if (state.reachActions.containsKey(maidId) || state.furnaceJobs.containsKey(maidId))
                return ResourceAttempt.fail("action_in_progress");
            String exclusive = actionExclusiveError(state, context.maid(), batch);
            if (exclusive != null) return ResourceAttempt.fail(exclusive);
            BlockPos from = context.maid().blockPosition();
            if (context.maid().level() != context.level() || !context.maid().onGround()
                    || !AgentScoutObservation.isUsableStand(context.level(), from))
                return ResourceAttempt.fail("no_safe_stand");
            BlockPos requested = new BlockPos(x, y, z);
            var diagnosis = AgentGoalObservation.diagnoseRoute(context.level(), goal, from,
                    mutableMemory(state, goal, maidId));
            if (diagnosis == null || !from.equals(diagnosis.from()) || !requested.equals(diagnosis.destination())
                    || diagnosis.obstacle() == null || !context.level().isInWorldBounds(diagnosis.obstacle())
                    || !context.level().getWorldBorder().isWithinBounds(diagnosis.obstacle()))
                return ResourceAttempt.fail("recovery_not_available");
            String json;
            if ("possible_transition_clearance".equals(diagnosis.category())
                    && diagnosis.obstacle().equals(requested.above(2))) {
                if (!stair.canRecoverClearance(requested)) return ResourceAttempt.fail("recovery_already_used");
                if (stair.remaining() <= 0) return ResourceAttempt.fail("prospect_budget_exhausted");
                String rejection = AgentProspectAction.clearanceRecoveryRejection(context.level(), context.maid(), goal,
                        diagnosis.obstacle());
                if (rejection != null) return ResourceAttempt.fail(rejection);
                AgentNavigation.PathResult existingRoute = AgentNavigation.createPath(
                        context.maid(), context.level(), requested, true);
                if (existingRoute.ok() && existingRoute.path().getEndNode() != null
                        && requested.equals(existingRoute.path().getEndNode().asBlockPos())) {
                    NavigationAttempt navigation = navigateValidated(state, context.level(), context.maid(), goal,
                            requested, context.now(), false, false, batch);
                    return new ResourceAttempt(navigation.ok(), "route_already_traversable",
                            "{\"ok\":true,\"reason\":\"route_already_traversable\"}", navigation);
                }
                AgentActionDebugBubble.show(context.maid(), "清理台阶过渡净空");
                var outcome = AgentProspectAction.clearanceRecovery(context.level(), context.maid(), goal, diagnosis.obstacle());
                if (!outcome.ok()) return new ResourceAttempt(false, outcome.reason(), outcome.json());
                stair = stair.recordClearanceRecovery(requested);
                json = outcome.json();
            } else if ("missing_support".equals(diagnosis.category())
                    && diagnosis.obstacle().equals(requested.below())) {
                if (stair.recoveryUsed()) return ResourceAttempt.fail("recovery_already_used");
                if (!landingMarginSafe(context.level(), from, requested))
                    return ResourceAttempt.fail("landing_margin_unsafe");
                BlockPos support = diagnosis.obstacle().below();
                if (!context.level().isInWorldBounds(support)
                        || !context.level().getWorldBorder().isWithinBounds(support)
                        || !AgentNavigation.isChunkLoaded(context.level(), support))
                    return ResourceAttempt.fail("target_needs_support");
                String item = AgentCraftAction.recoverySupportItem(context.maid());
                var outcome = AgentCraftAction.placeBasic(context.level(), context.maid(), goal,
                        item == null ? "minecraft:cobblestone" : item, diagnosis.obstacle());
                if (!outcome.ok()) return new ResourceAttempt(false, outcome.reason(), outcome.json());
                stair = stair.markRecoveryUsed();
                json = outcome.json();
            } else return ResourceAttempt.fail("recovery_not_available");
            AgentGoal updated = goal.withProspectStair(stair);
            state.goals.put(maidId, updated);
            persist(server, updated);
            NavigationAttempt navigation = navigateValidated(state, context.level(), context.maid(), updated,
                    requested, context.now(), false, false, batch);
            return new ResourceAttempt(true, "", json, navigation);
        }
    }

    /**
     * 后台“到达并交互”入口：一次提交绑定目标方块、当前目标维度、交互类型和配方。
     * 服务端先复核目标仍可信、方块类型、已加载区块、配方/材料或指定铁矿，再登记动作；
     * 后续分段移动由 tick 推进，不再逐段请求模型。
     */
    static ResourceAttempt reachInteractForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, int x, int y, int z,
                                                String recipeId) {
        return reachInteractForGoal(server, maidId, goalId, interactionId, x, y, z, recipeId, null, null);
    }

    static ResourceAttempt reachInteractForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, int x, int y, int z,
                                                String recipeId, String item, String fuel) {
        return reachInteractForGoal(server, maidId, goalId, interactionId, x, y, z, recipeId, item, fuel, null, null);
    }

    static ResourceAttempt reachInteractForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, int x, int y, int z,
                                                String recipeId, String item, String fuel, UUID entityId) {
        return reachInteractForGoal(server, maidId, goalId, interactionId, x, y, z, recipeId, item, fuel, entityId, null, false, true);
    }

    static ResourceAttempt reachToolForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                int x, int y, int z,
                                                AgentReachInteract.ToolRequest toolRequest) {
        return reachInteractForGoal(server, maidId, goalId, AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK.id(),
                x, y, z, null, null, null, null, toolRequest);
    }

    /**
     * 前后台共用的编号入口：先把 kind+number 解析成服务端真实方块，再走既有目标/距离/
     * 视线/工具与所有权检查。缺少编号、类型不符、过期或未绑定都显式拒绝，绝不按提示坐标
     * 或最近同类对象猜测。完整提示坐标与真实绑定不一致时纠正为真实坐标，并记录选择来源。
     */
    static ResourceAttempt reachNumberedForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, String kind, Integer number,
                                                Integer x, Integer y, Integer z,
                                                String recipeId, String item, String fuel,
                                                boolean background) {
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
            java.util.Optional<BackgroundContext> maybe = backgroundContext(server, maidId, goalId);
            if (maybe.isEmpty()) {
                return ResourceAttempt.fail("goal_invalidated");
            }
            BackgroundContext context = maybe.get();
            AgentKnownTargetReference.ModelKind modelKind =
                    AgentKnownTargetReference.ModelKind.fromId(kind);
            if (modelKind == null) {
                return ResourceAttempt.fail("unknown_target_kind");
            }
            AgentReachInteract.Interaction interaction = modelKind.interaction();
            if (interactionId != null && !interactionId.isBlank()) {
                AgentReachInteract.Interaction requested =
                        AgentReachInteract.Interaction.fromId(interactionId);
                if (requested == null) {
                    return ResourceAttempt.fail("invalid_interaction");
                }
                if (requested != interaction) {
                    return ResourceAttempt.fail("target_kind_interaction_mismatch");
                }
            }
            AgentKnownTargetReference.Resolution resolution = resolveKnownTarget(
                    context.maid(), goal, number, modelKind.purpose());
            if (!resolution.ok()) {
                return ResourceAttempt.fail(resolution.failure());
            }
            AgentKnownTargetReference.Binding binding = resolution.binding();
            if (!binding.kind().equals(modelKind.id())) {
                return ResourceAttempt.fail("target_number_type_mismatch");
            }
            String selection = numberedHintSelection(binding.position(), x, y, z);
            if (selection == null) {
                return ResourceAttempt.fail("target_coordinates_incomplete");
            }
            BlockPos target = binding.position();
            return reachInteractForGoal(server, maidId, goalId, interaction.id(),
                    target.getX(), target.getY(), target.getZ(), recipeId, item, fuel,
                    null, null, false, background, number, modelKind.id(), modelKind.purpose(), selection);
        }
    }

    /**
     * 提示坐标全缺省合法；只给一部分视为不完整；完整但不一致时纠正到编号真实坐标，
     * 返回 null 表示必须拒绝。编号对象本身始终以服务端注册为准。
     */
    static String numberedHintSelection(BlockPos resolved, Integer x, Integer y, Integer z) {
        if (resolved == null) {
            return null;
        }
        if (x == null && y == null && z == null) {
            return "no_hint";
        }
        if (x == null || y == null || z == null) {
            return null;
        }
        return resolved.equals(new BlockPos(x, y, z)) ? "hint_matched" : "hint_corrected";
    }

    private static ResourceAttempt reachInteractForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, int x, int y, int z,
                                                String recipeId, String item, String fuel, UUID entityId,
                                                AgentReachInteract.ToolRequest toolRequest) {
        return reachInteractForGoal(server, maidId, goalId, interactionId, x, y, z, recipeId, item, fuel, entityId, toolRequest, false, false);
    }

    static ResourceAttempt validateReachForReview(MinecraftServer server, UUID maidId, String goalId,
                                                   AgentDecisionLoop.GoalRun.Decision decision) {
        return reachInteractForGoal(server, maidId, goalId, decision.interaction(), decision.x(), decision.y(), decision.z(),
                decision.recipe(), decision.item(), decision.fuel(), decision.entityId(), decision.toolRequest(), true, true);
    }

    private static ResourceAttempt reachInteractForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, int x, int y, int z,
                                                String recipeId, String item, String fuel, UUID entityId,
                                                AgentReachInteract.ToolRequest toolRequest, boolean validateOnly, boolean background) {
        return reachInteractForGoal(server, maidId, goalId, interactionId, x, y, z, recipeId, item, fuel,
                entityId, toolRequest, validateOnly, background, null, null, null, null);
    }

    private static ResourceAttempt reachInteractForGoal(MinecraftServer server, UUID maidId, String goalId,
                                                String interactionId, int x, int y, int z,
                                                String recipeId, String item, String fuel, UUID entityId,
                                                AgentReachInteract.ToolRequest toolRequest, boolean validateOnly, boolean background,
                                                Integer targetNumber, String targetKind, String targetPurpose,
                                                String targetSelection) {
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
            AgentReachInteract.Interaction interaction =
                    AgentReachInteract.Interaction.fromId(interactionId);
            if (interaction == null) {
                return ResourceAttempt.fail("invalid_interaction");
            }
            if (interaction == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK
                    && (toolRequest == null || toolRequest.hand() == null)) return ResourceAttempt.fail("tool_request_required");
            if (interaction == AgentReachInteract.Interaction.SMELT
                    && (item == null || item.isBlank() || fuel == null || fuel.isBlank())) {
                return ResourceAttempt.fail("smelt_inputs_required");
            }
            if (state.reachActions.containsKey(maidId)) {
                return ResourceAttempt.fail("action_in_progress");
            }
            String exclusive = actionExclusiveError(state, context.maid());
            if (exclusive != null) {
                return ResourceAttempt.fail(exclusive);
            }
            BlockPos target = new BlockPos(x, y, z);
            // 先只查本目标/女仆/维度已有的有界目击、记忆和自放工作台，再决定是否领取。
            // 这里绝不按用户给定坐标读 getBlockState，避免未见铁矿/普通石得到不同回执。
            String boundBlockId = null;
            String reviewBlockId = null;
            if (interaction.singleBlockOrder()) {
                AgentSingleBlockOrder order = AgentSingleBlockOrder.parse(goal.requestText());
                if (order == null || !order.authorizes(interaction, item, target)) {
                    return ResourceAttempt.fail("single_block_order_required");
                }
                var block = BuiltInRegistries.BLOCK.get(new ResourceLocation(order.block()));
                if (block.defaultBlockState().isAir()) {
                    return ResourceAttempt.fail("invalid_block");
                }
            } else if (interaction == AgentReachInteract.Interaction.MILK) {
                Mob cow = reachAnimal(context.level(), context.maid(), goal, entityId, true);
                if (!AgentAnimalAction.permitsMilk(context.maid(), goal)
                        || cow == null || !target.equals(cow.blockPosition())) {
                    return ResourceAttempt.fail("entity_not_known");
                }
            } else if (interaction == AgentReachInteract.Interaction.HUNT) {
                var animal = reachAnimal(context.level(), context.maid(), goal, entityId, false);
                if (animal == null || !target.equals(animal.blockPosition())
                        || !AgentAnimalAction.permitsHunt(context.maid(), goal, animal, item)) {
                    return ResourceAttempt.fail("hunt_target_not_authorized");
                }
            } else if (interaction == AgentReachInteract.Interaction.HARVEST_CROP) {
                if (!isTeamGoal(goal) || !AgentCropAction.visible(context.level(), context.maid(), target)) {
                    return ResourceAttempt.fail("crop_not_known");
                }
                var crop = context.level().getBlockState(target);
                var source = AgentLocationSource.forItem(item);
                boolean locationHarvest = source != null && source.harvestAction();
                String produce = locationHarvest && source.matches(crop) ? source.item() : AgentCropAction.harvestProduct(crop);
                var products = AgentCraftAction.productionItems(context.level(), goal);
                if (!AgentCropAction.mature(crop)) return ResourceAttempt.fail("crop_not_mature");
                boolean clearingSnow = crop.is(Blocks.SNOW) && AgentCropAction.canClearSnow(context.level(), target)
                        && products.stream().anyMatch(product -> AgentCropAction.seedFor(product) != null);
                if (!clearingSnow && (produce == null || !products.contains(produce)
                        && !("minecraft:wheat_seeds".equals(produce) && products.contains("minecraft:wheat")))) {
                    return ResourceAttempt.fail("crop_not_authorized_for_goal");
                }
                boundBlockId = BuiltInRegistries.BLOCK.getKey(crop.getBlock()).toString();
            } else if (interaction == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK) {
                var memory = resourceMemoryFor(context.maid(), goal);
                boolean known = memory != null && memory.resources().stream().anyMatch(r -> target.equals(r.position()));
                var hit = AgentToolUse.hit(context.level(), context.maid(), context.maid().getEyePosition(),
                        target, null, 8.0D);
                if (!known && hit == null) return ResourceAttempt.fail("target_not_known");
                if (hit != null) reviewBlockId = BuiltInRegistries.BLOCK.getKey(context.level().getBlockState(hit.getBlockPos()).getBlock()).toString();
                else if (known) reviewBlockId = memory.resources().stream().filter(r -> target.equals(r.position()))
                        .findFirst().map(AgentResourceMemory.Resource::id).orElse(null);
                if (!validateOnly && hit != null && memory.resources().stream().noneMatch(r -> target.equals(r.position())
                        && !"tool_block".equals(r.kind()))) {
                    long observedTick = server.overworld().getGameTime();
                    String blockId = BuiltInRegistries.BLOCK.getKey(context.level().getBlockState(hit.getBlockPos()).getBlock()).toString();
                    memory = memory.observeResources(List.of(new AgentResourceMemory.Resource("tool_block", blockId,
                            hit.getBlockPos(), context.maid().blockPosition(), observedTick)), observedTick);
                    state.resourceMemories.put(maidId, memory);
                }
            } else {
                AgentOreObservation.ResourceScan visible = AgentOreObservation.scanResources(
                        context.level(), context.maid().blockPosition(), context.maid().getEyePosition(), isTeamGoal(goal));
                boundBlockId = AgentReachInteract.knownTargetId(interaction, target, visible,
                        resourceMemoryFor(context.maid(), goal), rememberedTableFor(state, goal));
                if (boundBlockId == null && interaction == AgentReachInteract.Interaction.CRAFT
                        && (AgentCraftAction.hasCraftingTableAt(context.level(), context.maid(), target)
                            || teamProductionStations(context.maid(), goal, "minecraft:crafting_table").contains(target)
                            || isTeamGoal(goal) && AgentCropAction.visible(context.level(), context.maid(), target)
                                && context.level().getBlockState(target).is(Blocks.CRAFTING_TABLE))) {
                    boundBlockId = "minecraft:crafting_table";
                }
                if (boundBlockId == null && isTeamGoal(goal) && interaction == AgentReachInteract.Interaction.MINE) {
                    boundBlockId = AgentReachInteract.knownOreId(target, visible, resourceMemoryFor(context.maid(), goal));
                }
                if (boundBlockId == null) {
                    boolean consumed = background && interaction == AgentReachInteract.Interaction.GATHER_STONE
                            && AgentFirstIngotPrerequisites.appliesTo(goal)
                            && resourceMemoryFor(context.maid(), goal).stoneConsumed(target);
                    return ResourceAttempt.fail(consumed ? "target_already_gathered" : "target_not_known");
                }
            }
            if (!context.level().isInWorldBounds(target)
                    || !context.level().getWorldBorder().isWithinBounds(target)) {
                return ResourceAttempt.fail("target_out_of_bounds");
            }
            if (boundBlockId == null && !AgentNavigation.isChunkLoaded(context.level(), target)) {
                return ResourceAttempt.fail("target_chunk_unloaded");
            }
            if (!isTeamGoal(goal) && (interaction.gatherKind() != null || interaction == AgentReachInteract.Interaction.MINE) && (AgentSingleBlockOrder.parse(goal.requestText()) != null
                    || AgentAnimalAction.isMilkGoal(goal.contract()))) {
                return ResourceAttempt.fail("action_not_authorized_for_goal");
            }
            if (interaction == AgentReachInteract.Interaction.GATHER_STONE
                    && AgentNavigationRecovery.routeSupportProtected(goal, context.level().dimension(), target)) {
                return ResourceAttempt.fail("route_support_protected");
            }
            if (interaction.singleBlockOrder() && !AgentOreObservation.isVisibleTarget(
                    context.level(), context.maid().getEyePosition(), target)) {
                return ResourceAttempt.fail("target_not_visible");
            }
            String targetError = isTeamGoal(goal) && interaction == AgentReachInteract.Interaction.MINE
                    ? null : reachInteractionTargetError(context.level(), context.maid(), interaction, recipeId);
            if (targetError != null) {
                return ResourceAttempt.fail(targetError);
            }
            if (background && interaction == AgentReachInteract.Interaction.GATHER_STONE
                    && stoneApproachBlocked(resourceMemoryFor(context.maid(), goal), target,
                    context.maid().blockPosition(), canInteractNow(context.level(), context.maid(), interaction, target))
                    && !reviewTargetChanged(context, target, boundBlockId)) {
                return ResourceAttempt.fail(AgentResourceMemory.STONE_APPROACH_EXHAUSTED);
            }
            if (interaction == AgentReachInteract.Interaction.GATHER_LOG && boundBlockId != null) {
                AgentResourceMemory.State memory = resourceMemoryFor(context.maid(), goal);
                if (knownLogApproachBlocked(context.level(), context.maid(), memory, target, boundBlockId)
                        && !reviewTargetChanged(context, target, boundBlockId)) {
                    return ResourceAttempt.fail("known_log_approach_blocked");
                }
            }
            if (isTeamGoal(goal) && resourceClaimedByPeer(server, maidId, context.level(), target, entityId)) {
                return ResourceAttempt.fail("team_resource_claimed");
            }
            if (isTeamGoal(goal) && interaction == AgentReachInteract.Interaction.CRAFT
                    && (!context.owner().mayBuild() || !context.level().mayInteract(context.owner(), target)
                        || !context.maid().isWithinRestriction(target))) {
                return ResourceAttempt.fail("station_not_permitted");
            }
            Mob routeAnimal = entityId != null && context.level().getEntity(entityId) instanceof Mob mob ? mob : null;
            if (tracksOrderRoute(goal, interaction, routeAnimal)
                    && !(routeAnimal == null ? canInteractNow(context.level(), context.maid(), interaction, target)
                        : AgentAnimalAction.inReach(context.maid(), routeAnimal) && context.maid().hasLineOfSight(routeAnimal))
                    && AgentGoalSavedData.get(server).failedOrderRoute(context.level(), goal, entityId, target,
                            context.maid().blockPosition(), null, context.now()) != null) {
                return ResourceAttempt.fail("order_approach_exhausted");
            }
            if (validateOnly) return new ResourceAttempt(true, "", boundBlockId != null ? boundBlockId
                    : reviewBlockId != null ? reviewBlockId : "");
            long now = Math.max(server.overworld().getGameTime(), context.now());
            AgentReachInteract action = new AgentReachInteract(UUID.randomUUID().toString(),
                    goal.id(), maidId, context.level().dimension(), interaction, target,
                    recipeId == null ? "" : recipeId.trim(), item, fuel, entityId, toolRequest,
                    boundBlockId, targetNumber, targetKind, targetPurpose, now, targetSelection);
            action.orderRouteOrigin = context.maid().blockPosition();
            state.reachActions.put(maidId, action);
            return new ResourceAttempt(true, "", action.acceptedJson());
        }
    }

    static boolean stoneApproachBlocked(AgentResourceMemory.State memory, BlockPos target,
                                        BlockPos feet, boolean canInteract) {
        return !canInteract && memory.stoneApproachFailed(target, feet);
    }

    static boolean knownLogApproachBlocked(ServerLevel level, EntityMaid maid,
                                           AgentResourceMemory.State memory, BlockPos target, String id) {
        BlockPos feet = maid.blockPosition();
        boolean loaded = AgentNavigation.isChunkLoaded(level, target);
        return memory.hasLogReachFailure(target, id, feet)
                && !canInteractNow(level, maid, AgentReachInteract.Interaction.GATHER_LOG, target)
                && !(loaded && AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)
                && !id.equals(BuiltInRegistries.BLOCK.getKey(level.getBlockState(target).getBlock()).toString()))
                && memory.logReachFailed(target, id, feet,
                AgentReachInteract.logReachGeometry(level, target, feet, maid.getEyeHeight()));
    }

    /** Only a loaded, visible observation can disprove an earlier target identity. */
    static boolean reviewTargetChanged(BackgroundContext context, BlockPos target, String identity) {
        int range = AgentSearchObservation.ranges(context.level(), context.owner()).precise();
        return context.level().isInWorldBounds(target)
                && context.level().getWorldBorder().isWithinBounds(target)
                && AgentSearchProgress.withinHorizontalRange(context.maid().blockPosition(), target, range)
                && context.level().hasChunkAt(target)
                && AgentOreObservation.isVisibleDistantResource(context.level(), context.maid().getEyePosition(), target)
                && !identity.equals(BuiltInRegistries.BLOCK.getKey(context.level().getBlockState(target).getBlock()).toString());
    }

    /**
     * 提交时的目标/交互预检。真正接近和交互前仍会重新执行同一组目标方块、视线、
     * 触及、工具与材料判断；这里只拒绝明确不成立的请求。
     */
    private static String reachInteractionTargetError(ServerLevel level, EntityMaid maid,
                                                      AgentReachInteract.Interaction interaction,
                                                      String recipeId) {
        if (interaction == AgentReachInteract.Interaction.CRAFT) {
            if (recipeId == null || recipeId.isBlank()) {
                return "recipe_id_required";
            }
            ResourceLocation id = ResourceLocation.tryParse(recipeId.trim());
            if (id == null) {
                return "invalid_recipe_id";
            }
            var holder =
                    level.getRecipeManager().byKey(id);
            if (holder.isEmpty()) {
                return "recipe_not_found";
            }
            if (!(holder.get() instanceof net.minecraft.world.item.crafting.CraftingRecipe recipe)) {
                return "not_a_crafting_recipe";
            }
            if (!AgentCraftAction.needsTable(recipe)) {
                return "recipe_does_not_need_table";
            }
            IItemHandler handler = AgentCraftAction.backpack(maid);
            if (handler == null) {
                return "backpack_unavailable";
            }
            return AgentCraftAction.canCraft(level, handler, recipe, true)
                    ? null : "missing_ingredients";
        }
        if (interaction == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK
                || interaction.singleBlockOrder() || interaction.animal()
                || interaction == AgentReachInteract.Interaction.HARVEST_CROP
                || interaction.gatherKind() != null
                || interaction == AgentReachInteract.Interaction.SMELT) {
            return null; // Gather verifies the observed block and its tool before execution.
        }
        // 工具门槛不需要也不允许读取用户坐标现在的方块；已授权目标按铁矿的规范
        // 掉落条件检查，真实类型留到到达后当前视线复核。
        BlockState expected = Blocks.IRON_ORE.defaultBlockState();
        if (mainHandCanMineIron(maid, expected)
                || AgentPickaxeReserve.hasSuitable(maid.getMainHandItem(), maid.getAvailableBackpackInv(), expected)) {
            return null;
        }
        return "requires_stone_or_better_pickaxe";
    }

    private static boolean mainHandCanMineIron(EntityMaid maid, BlockState state) {
        if (maid == null || state == null) {
            return false;
        }
        ItemStack tool = maid.getMainHandItem();
        return !tool.isEmpty() && tool.is(ItemTags.PICKAXES)
                && tool.isCorrectToolForDrops(state);
    }

    /** 服务端 tick：推进所有“到达并交互”句柄，每段仍只复用现有导航与动作入口。 */
    private static void tickReachActions(MinecraftServer server) {
        PerServer state;
        synchronized (SERVERS) {
            state = SERVERS.get(server);
        }
        if (state == null) {
            return;
        }
        synchronized (state) {
            if (state.reachActions.isEmpty()) {
                return;
            }
            long now = server.overworld().getGameTime();
            for (AgentReachInteract action : new ArrayList<>(state.reachActions.values())) {
                AgentGoal goal = state.goals.get(action.maidUuid());
                if (goal == null || !action.matches(goal)) {
                    cancelReachAction(state, action.maidUuid(), "goal_changed", null, now);
                    continue;
                }
                ServerLevel level = server.getLevel(action.dimension());
                Entity entity = level == null ? null : level.getEntity(action.maidUuid());
                EntityMaid maid = entity instanceof EntityMaid candidate
                        && !candidate.isRemoved() && candidate.isAlive() ? candidate : null;
                if (level == null || maid == null) {
                    cancelReachAction(state, action.maidUuid(), "entity_lost", maid, now);
                    continue;
                }
                if (invalidReasonForTick(goal, maid, server, now) != null) {
                    cancelReachAction(state, action.maidUuid(), "goal_invalidated", maid, now);
                    continue;
                }
                tickReachAction(state, level, maid, goal, action, now);
            }
        }
    }

    private static Mob reachAnimal(ServerLevel level, EntityMaid maid, AgentGoal goal, UUID id, boolean milk) {
        var seen = milk ? AgentAnimalAction.seenCow(level, maid, id) : AgentAnimalAction.seenHuntTarget(level, maid, id);
        return seen != null ? seen : AgentAnimalSearch.knownForReach(level, maid, goal, id, milk);
    }

    private static void tickReachAction(PerServer state, ServerLevel level, EntityMaid maid,
                                        AgentGoal goal, AgentReachInteract action, long now) {
        if (!action.running()) {
            state.reachActions.remove(maid.getUUID(), action);
            return;
        }
        var nativeHunt = AgentNativeHunt.forAction(maid, action);
        if (nativeHunt != null) {
            var outcome = nativeHunt.outcome(maid, goal);
            if (outcome != null) {
                if (outcome.ok()) recordGatherOutput(level, goal, action.actionId(), outcome);
                finishReach(state, maid, goal, action, outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                        : AgentReachInteract.Status.BLOCKED, outcome.ok() ? "native_hunt_step" : outcome.reason(),
                        now, outcome.json());
            }
            return;
        }
        if (action.expired(now)) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "timeout", now, null);
            return;
        }
        if ((action.interaction().singleBlockOrder() || action.interaction().animal())
                && (maid.isOrderedToSit() || maid.isPassenger() || maid.isSleeping() || maid.isUnderWater()
                || maid.getSwimManager().isGoingToBreath()
                || maid.getTarget() != null && maid.getTarget().isAlive())) {
            if (!isTeamGoal(goal)) {
                finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                        "native_activity_in_progress", now, null);
            }
            return;
        }
        Mob animal = switch (action.interaction()) {
            case MILK -> reachAnimal(level, maid, goal, action.entityId(), true);
            case HUNT -> reachAnimal(level, maid, goal, action.entityId(), false);
            default -> null;
        };
        if (action.interaction().animal() && animal == null) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "entity_lost_or_hidden", now, null);
            return;
        }
        if (action.interaction() == AgentReachInteract.Interaction.HUNT
                && !AgentAnimalAction.permitsHunt(maid, goal, animal, action.item())) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "hunt_demand_released", now, null);
            return;
        }
        boolean rangedHunt = action.interaction() == AgentReachInteract.Interaction.HUNT
                && animal != null && AgentNativeHunt.withinRange(maid, goal, animal, action.item());
        AgentNavigation segment = action.segment();
        boolean inReach = animal != null ? maid.onGround() && (rangedHunt || AgentAnimalAction.inReach(maid, animal))
                && maid.hasLineOfSight(animal) : canInteractNow(level, maid, action);
        if (segment != null && segment.running()) {
            boolean moved = animal != null && !AgentAnimalAction.standInReach(segment.target(), animal.position())
                    && action.movingTargetChanged(animal.blockPosition()) && now % 10 == 0;
            if ((!inReach && !moved) || maid.getTask() != TaskAutonomousWork.INSTANCE || !maid.onGround()
                    || AgentFluidEgress.touching(level, maid) != null || maid.getAirSupply() <= 100
                    || !AgentWorkWalk.highPriorityAllowsYield(maid)
                    || state.actions.get(maid.getUUID()) != segment || !segment.stopAtInteractionRange(maid)) {
                return;
            }
            finishAction(state, segment, AgentNavigation.Status.CANCELLED,
                    inReach ? "interaction_range_reached" : "animal_moved", now, maid, false, true);
            action.detachSegment();
        } else if (segment != null) {
            action.detachSegment();
            action.segmentFinished(segment.status(), segment.outcome().reason());
            BlockPos feet = maid.blockPosition();
            action.observeRelayArrival(segment.status(), maid.onGround()
                    && AgentNavigation.isChunkLoaded(level, feet)
                    && AgentScoutObservation.isUsableStand(level, feet) ? feet : null);
            if (segment.status() == AgentNavigation.Status.CANCELLED) {
                finishReach(state, maid, goal, action, AgentReachInteract.Status.CANCELLED,
                        segment.outcome().reason(), now, null);
                return;
            }
            if (!inReach && action.triedStand(segment.target())) {
                rememberReachRoute(level, maid, goal, action, animal, segment.target(), now, segment.outcome().reason());
            }
        }
        if (!AgentWorkWalk.highPriorityAllowsYield(maid) || maid.getAirSupply() <= 100
                || AgentFluidEgress.touching(level, maid) != null) {
            return;
        }
        // Do not consume a stand or a segment while another path or Brain activity owns movement.
        if (!maid.getNavigation().isDone()
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent()) {
            return;
        }
        if (inReach) {
            if (action.interaction().singleBlockOrder() && !maid.onGround()) {
                return;
            }
            String exclusive = actionExclusiveError(state, maid);
            if (exclusive != null) {
                finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                        exclusive, now, null);
                return;
            }
            if (rangedHunt) {
                if (!AgentNativeHunt.begin(level, maid, goal, animal, action)) {
                    finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                            "native_hunt_unavailable", now, null);
                }
                return;
            }
            // 只有当前真实视线和触及都成立后才读取目标方块；此前记忆坐标只用于走回去，
            // 不能远程查询它现在是什么或是否已被移除。
            BlockState targetState = animal == null ? level.getBlockState(action.target()) : null;
            String actualId = animal == null ? BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString() : "";
            boolean identityChanged = action.boundBlockId() != null
                    && !AgentResourceMemory.sameIdentity(action.boundBlockId(), actualId);
            if (animal == null && (!reachTargetStillValid(action, targetState, isTeamGoal(goal)) || identityChanged)
                    && !(action.toolRequest() != null && action.toolRequest().expectedBlock() != null)) {
                state.resourceMemories.put(maid.getUUID(), mutableMemory(state, goal, maid.getUUID())
                        .prune(level, maid.getEyePosition()));
                finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                        "target_removed", now, null);
                return;
            }
            executeReachInteraction(state, level, maid, goal, action, targetState, animal, now);
            return;
        }
        if (action.interaction() == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK
                && maid.getEyePosition().distanceToSqr(action.target().getCenter()) <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                && AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), action.target())
                && level.getBlockState(action.target()).isAir()) {
            if (action.toolRequest() != null && action.toolRequest().expectedBlock() != null
                    && action.confirmationStarted() >= 0) {
                action.observeToolBlock(BuiltInRegistries.BLOCK.getKey(level.getBlockState(action.target()).getBlock()).toString(), now, true);
            }
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED, "target_removed", now, null);
            return;
        }
        if (!action.canStartSegment()) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    action.expired(now) ? "timeout" : "segment_limit", now, null);
            return;
        }
        ReachMove move = startReachMovement(state, level, maid, goal, action,
                animal == null ? action.target() : animal.blockPosition(), animal, now);
        if (move.started()) {
            return;
        }
        finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                move.reason(), now, null);
    }

    private static boolean reachTargetStillValid(AgentReachInteract action, BlockState state, boolean team) {
        return switch (action.interaction()) {
            case CRAFT -> state.is(Blocks.CRAFTING_TABLE);
            case MINE -> team ? AgentResourceAction.isOre(state) : state.is(BlockTags.IRON_ORES);
            case GATHER_LOG -> state.is(BlockTags.LOGS);
            case GATHER_STONE -> AgentOreObservation.isVanillaStone(state);
            case HARVEST_CROP -> {
                var source = AgentLocationSource.forItem(action.item());
                yield source != null && source.harvestAction() ? team && source.matches(state)
                        : (team && state.is(Blocks.SNOW) || AgentCropAction.harvestProduct(state) != null)
                        && AgentCropAction.mature(state);
            }
            case SMELT -> state.is(Blocks.FURNACE);
            case PLACE_BLOCK -> state.isAir();
            case BREAK_BLOCK -> action.item().equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            case USE_ITEM_ON_BLOCK -> !state.isAir();
            case MILK, HUNT -> false;
        };
    }

    /**
     * 当前是否已到可交互距离且目标真实可见。此判断不读取目标方块种类；调用方只有在
     * 它成立后才允许读取当前方块并给出具体失败。
     */
    private static boolean canInteractNow(ServerLevel level, EntityMaid maid,
                                          AgentReachInteract action) {
        if (action.interaction() == AgentReachInteract.Interaction.HARVEST_CROP) {
            return AgentToolUse.hit(level, maid, action.target(), null) != null;
        }
        if (action.interaction() == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK) {
            var request = action.toolRequest();
            if (AgentToolUse.hit(level, maid, action.target(), request.face()) != null) return true;
            return request.expectedBlock() != null
                    && AgentToolUse.hit(level, maid, action.target(), null) != null
                    && BuiltInRegistries.BLOCK.getKey(level.getBlockState(action.target()).getBlock()).toString().equals(request.expectedBlock());
        }
        return canInteractNow(level, maid, action.interaction(), action.target());
    }

    private static boolean canInteractNow(ServerLevel level, EntityMaid maid,
                                          AgentReachInteract.Interaction interaction, BlockPos target) {
        return AgentNavigation.isChunkLoaded(level, target)
                && maid.getEyePosition().distanceToSqr(target.getCenter())
                <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                && (interaction.gatherKind() != null
                || interaction == AgentReachInteract.Interaction.MINE
                ? AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)
                : AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target));
    }

    /** 一次 tick 最多推进一个合法导航段；返回给定时收口为稳定原因。 */
    private static ReachMove startReachMovement(PerServer state, ServerLevel level, EntityMaid maid,
                                                AgentGoal goal, AgentReachInteract action,
                                                BlockPos target, Mob cow, long now) {
        AgentResourceMemory.State memory = mutableMemory(state, goal, maid.getUUID());
        BlockPos maidPos = maid.blockPosition();
        boolean anyCandidate = false;
        boolean progressRejected = false;
        boolean resourceApproach = action.interaction() == AgentReachInteract.Interaction.GATHER_STONE
                || action.interaction() == AgentReachInteract.Interaction.GATHER_LOG;
        boolean toolUse = action.interaction() == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK
                || action.interaction() == AgentReachInteract.Interaction.HARVEST_CROP;
        boolean approachUnloaded = action.boundBlockId() != null && !AgentNavigation.isChunkLoaded(level, target);
        List<BlockPos> destinations = approachUnloaded ? List.of(target)
                : AgentReachInteract.standCandidates(level, target, resourceApproach,
                        resourceApproach || toolUse ? maid.getEyeHeight() : 1.62D,
                        toolUse ? maid : null, action.toolRequest() == null ? null : action.toolRequest().face());
        for (BlockPos stand : destinations) {
            if (action.triedStand(stand) || memory.isFailed(stand, maidPos)
                    || tracksOrderRoute(goal, action.interaction(), cow)
                        && AgentGoalSavedData.get(level.getServer()).failedOrderRoute(level, goal,
                            action.entityId(), target, action.orderRouteOrigin, stand, now) != null
                    || cow != null && !AgentAnimalAction.standInReach(stand, cow.position())) {
                continue;
            }
            anyCandidate = true;
            BlockPos navTarget;
            boolean direct;
            double navSqr = AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE;
            if (!approachUnloaded && maidPos.distSqr(stand) <= navSqr) {
                if (!action.tryStand(stand)) {
                    break;
                }
                navTarget = stand;
                direct = true;
            } else {
                boolean boundRelay = cow == null && action.boundBlockId() != null;
                if (boundRelay && (!maid.onGround() || !AgentNavigation.isChunkLoaded(level, maidPos)
                        || !AgentScoutObservation.isUsableStand(level, maidPos))) {
                    return ReachMove.exhausted("no_reachable_stand");
                }
                RelayChoice choice = relayToward(level, maid, goal, memory, stand, boundRelay ? action : null);
                navTarget = choice.position();
                progressRejected |= choice.progressRejected();
                direct = false;
                if (navTarget == null) {
                    continue;
                }
            }
            if (!action.canStartSegment()) {
                return ReachMove.exhausted(action.expired(now) ? "timeout" : "segment_limit");
            }
            // 每次真实导航尝试（包括路径被拒）都消耗一段额度，避免在一 tick 内扫描大量
            // 失败候选或反复重算同一条不可达路线。
            action.countSegment();
            if (!direct && cow == null && action.boundBlockId() != null) action.relayAttempt(navTarget);
            // An ordinary arrival radius can stop the maid on the hidden side of a corner.
            // Plan the direct leg through to its viewpoint, with early completion on real reach.
            NavigationAttempt attempt = navigateValidated(state, level, maid, goal, navTarget,
                    now, true, direct && (resourceApproach || toolUse || cow != null));
            if (attempt.ok()) {
                action.segmentDispatched();
                AgentNavigation navigation = state.actions.get(maid.getUUID());
                if (navigation != null) {
                    action.attachSegment(navigation);
                    if (cow != null) action.bindMovingTarget(cow.blockPosition());
                    action.bindRelaySegment(!direct && cow == null && action.boundBlockId() != null,
                            maid.onGround() && AgentScoutObservation.isUsableStand(level, maidPos) ? maidPos : null);
                }
                return ReachMove.begin();
            }
            action.segmentRejected(attempt.reason());
            if ("external_navigation".equals(attempt.reason())
                    || "navigation_in_progress".equals(attempt.reason())) {
                return ReachMove.exhausted(attempt.reason());
            }
            if (!direct) {
                // 中继失败不计入交互站位额度；下一次仍可尝试同一目标旁的其他合法中继。
                continue;
            }
            rememberReachRoute(level, maid, goal, action, cow, stand, now, attempt.reason());
        }
        return ReachMove.exhausted(reachFailureReason(anyCandidate, action.standsTried(), progressRejected));
    }

    private static boolean tracksOrderRoute(AgentGoal goal, AgentReachInteract.Interaction kind, Mob animal) {
        return goal.isTeamOrder() && (kind == AgentReachInteract.Interaction.CRAFT
                || animal != null && (kind == AgentReachInteract.Interaction.MILK
                    || kind == AgentReachInteract.Interaction.HUNT));
    }

    private static void rememberReachRoute(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                          AgentReachInteract action, Mob animal, BlockPos stand, long now, String reason) {
        if (!tracksOrderRoute(goal, action.interaction(), animal)) return;
        var target = animal == null ? action.target() : animal.blockPosition();
        var failure = AgentOrderRouteFailure.capture(level, action.entityId(), target,
                action.orderRouteOrigin, stand, maid.getUUID(), now);
        AgentGoalSavedData.get(level.getServer()).rememberOrderRoute(goal, failure);
        GroupTeamDelegation.recordReceipt(level.getServer(), goal.id(), maid.getUUID(),
                "intent/route_failure", failure.detail() + " reason=" + reason);
    }

    static String reachFailureReason(boolean anyCandidate, int standsTried, boolean progressRejected) {
        if (!anyCandidate) return standsTried > 0 ? "all_stands_failed" : "no_interaction_stand";
        return progressRejected ? "relay_no_progress" : "all_stands_failed";
    }

    /** 仅从同轮有界探索落脚点/已见记忆附近选中继；到达后仍重新计算，不伪造到达。 */
    record RelayChoice(BlockPos position, boolean progressRejected) { }

    private static RelayChoice relayToward(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                        AgentResourceMemory.State memory, BlockPos desired,
                                        AgentReachInteract action) {
        if (action != null && !action.relayAvailable()) return new RelayChoice(null, true);
        AgentScoutObservation.Scan scout = AgentScoutObservation.scan(level,
                maid.blockPosition(), maid.getEyePosition(),
                AgentDecisionLoop.recentArrivals(level.getServer(), maid.getUUID(), goal.id()),
                memory.visits(), AgentScoutObservation.ResourceTarget.NONE);
        List<BlockPos> relays = AgentScoutObservation.relayCandidates(scout,
                maid.blockPosition(), action == null ? desired : action.target(), memory, 4);
        if (action != null) {
            List<BlockPos> candidates = new ArrayList<>(relays);
            for (BlockPos candidate : scout.candidates()) {
                if (maid.blockPosition().distSqr(candidate) <= AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE
                        && !memory.isNearVisit(candidate)
                        && !memory.isFailed(candidate, maid.blockPosition())
                        && AgentNavigation.isChunkLoaded(level, candidate)
                        && AgentScoutObservation.isUsableStand(level, candidate)
                        && !candidates.contains(candidate)) candidates.add(candidate);
            }
            return chooseBoundRelay(action, candidates);
        }
        if (!relays.isEmpty()) return new RelayChoice(relays.get(0), false);
        for (BlockPos candidate : scout.candidates()) {
            if (!memory.isFailed(candidate, maid.blockPosition())) return new RelayChoice(candidate, false);
        }
        return new RelayChoice(null, false);
    }

    private static void executeToolEffect(PerServer state, ServerLevel level, EntityMaid maid,
                                          AgentGoal goal, AgentReachInteract action, BlockState targetState, long now) {
        var request = action.toolRequest();
        String block = BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString();
        boolean matches = block.equals(request.expectedBlock());
        boolean confirming = action.confirmationStarted() >= 0;
        action.observeToolBlock(block, now, confirming && !matches);
        if (matches) {
            if (!confirming || now - action.confirmationStarted() >= 40L) {
                finishReach(state, maid, goal, action, AgentReachInteract.Status.SUCCEEDED,
                        confirming ? "effect_confirmed" : "already_satisfied", now, null);
            }
            return;
        }
        if (!action.beginToolAttempt()) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "effect_reverted", now, null);
            return;
        }
        var outcome = AgentToolUse.use(level, maid, goal, action.target(), request.hand(), request.face(),
                request.expectedItem(), request.expectedBlock());
        action.recordToolResult(outcome.json(), outcome.ok(), now);
        if (!outcome.ok()) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED, outcome.reason(), now, outcome.json());
        }
    }

    private static void executeReachInteraction(PerServer state, ServerLevel level, EntityMaid maid,
                                                AgentGoal goal, AgentReachInteract action,
                                                BlockState targetState, Mob animal, long now) {
        if (action.interaction() == AgentReachInteract.Interaction.HARVEST_CROP
                && !AgentCropAction.mature(targetState)) return; // Wait for native growth within the reach lease.
        if (action.interaction() == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK
                && action.toolRequest().expectedBlock() != null) {
            executeToolEffect(state, level, maid, goal, action, targetState, now);
            return;
        }
        if (!action.beginInteraction()) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "interaction_state_lost", now, null);
            return;
        }
        if (action.interaction() == AgentReachInteract.Interaction.USE_ITEM_ON_BLOCK) {
            var request = action.toolRequest();
            var outcome = AgentToolUse.use(level, maid, goal, action.target(), request.hand(), request.face(), request.expectedItem());
            finishReach(state, maid, goal, action, outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                    : AgentReachInteract.Status.BLOCKED, outcome.ok() ? "used_item" : outcome.reason(), now, outcome.json());
            return;
        }
        if (action.interaction() == AgentReachInteract.Interaction.HUNT && animal != null) {
            var outcome = AgentAnimalAction.hunt(level, maid, goal, animal, action.item());
            if (outcome.ok()) recordGatherOutput(level, goal, action.actionId(), outcome);
            finishReach(state, maid, goal, action, outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                    : AgentReachInteract.Status.BLOCKED, outcome.ok() ? "native_hunt_step" : outcome.reason(), now, outcome.json());
            return;
        }
        if (animal instanceof Cow || action.interaction().singleBlockOrder()) {
            executeBasicReachInteraction(state, level, maid, goal, action, targetState,
                    animal instanceof Cow cow ? cow : null, now);
            return;
        }
        if (action.interaction() == AgentReachInteract.Interaction.HARVEST_CROP) {
            var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
            var source = AgentLocationSource.forItem(action.item());
            boolean locationHarvest = source != null && source.harvestAction();
            String product = locationHarvest ? source.item() : AgentCropAction.harvestProduct(targetState);
            String crop = AgentCropAction.product(targetState);
            int before = product == null ? 0 : AgentGoalDelivery.count(maid, product);
            var outcome = owner != null && owner.mayBuild() && level.mayInteract(owner, action.target())
                    && maid.isWithinRestriction(action.target())
                    && (!isTeamGoal(goal) || crop == null || AgentGoalSavedData.get(level.getServer())
                            .mayHarvestField(goal, crop, action.target().below(), now))
                    && (!targetState.is(Blocks.SNOW) || AgentCropAction.canClearSnow(level, action.target()))
                    && !AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), action.target())
                    && (!locationHarvest || source.matches(targetState)
                        && AgentCraftAction.productionItems(level, goal).contains(source.item()))
                    ? locationHarvest
                        ? source.harvest(new BackgroundContext(goal, owner, maid, level, now), action.target(), targetState)
                        : AgentResourceAction.breakRegisteredBlock(level, maid, goal, action.target(), targetState)
                    : AgentResourceAction.Outcome.fail("crop_protection_denied", goal.id());
            String receipt = outcome.json();
            if (outcome.ok()) {
                recordGatherOutput(level, goal, action.actionId(), outcome);
                var evidence = JsonParser.parseString(receipt).getAsJsonObject();
                evidence.addProperty("crop_age", AgentCropAction.age(targetState));
                if (product != null) {
                    int after = AgentGoalDelivery.count(maid, product);
                    evidence.addProperty("product", product);
                    evidence.addProperty("backpack_before", before);
                    evidence.addProperty("backpack_after", after);
                    evidence.addProperty("backpack_gain", after - before);
                    evidence.addProperty("net", after - goal.baseline().counts().getOrDefault(product, 0));
                }
                receipt = evidence.toString();
            }
            finishReach(state, maid, goal, action, outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                    : AgentReachInteract.Status.BLOCKED, outcome.ok() ? "harvested" : outcome.reason(), now, receipt);
            return;
        }
        if (action.interaction() == AgentReachInteract.Interaction.SMELT) {
            BlockPos target = action.target();
            ResourceAttempt started = smeltForGoal(level.getServer(), maid.getUUID(), goal.id(),
                    target.getX(), target.getY(), target.getZ(), action.item(), action.fuel());
            finishReach(state, maid, goal, action, started.ok() ? AgentReachInteract.Status.SUCCEEDED
                            : AgentReachInteract.Status.BLOCKED,
                    started.ok() ? "smelting_started" : started.reason(), now, started.json());
            return;
        }
        String resultJson;
        AgentReachInteract.Status status;
        String reason;
        AgentResourceAction.Kind gatherKind = action.interaction().gatherKind();
        if (action.interaction() == AgentReachInteract.Interaction.CRAFT) {
            var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
            if (isTeamGoal(goal) && (owner == null || !owner.mayBuild() || !level.mayInteract(owner, action.target())
                    || !maid.isWithinRestriction(action.target()))) {
                finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                        "station_not_permitted", now, null);
                return;
            }
            int woodenBefore = countBackpackItem(maid, Items.WOODEN_PICKAXE);
            int stoneBefore = countBackpackItem(maid, Items.STONE_PICKAXE);
            int furnaceBefore = countBackpackItem(maid, Items.FURNACE);
            AgentCraftAction.Outcome outcome = AgentCraftAction.craftAt(level, maid, goal,
                    action.recipe(), action.target());
            resultJson = outcome.json();
            status = outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                    : AgentReachInteract.Status.BLOCKED;
            reason = outcome.ok() ? "crafted" : outcome.reason();
            if (outcome.ok()) {
                recordCraftOutput(level, goal, action.actionId(), outcome);
                if (countBackpackItem(maid, Items.WOODEN_PICKAXE) > woodenBefore) {
                    recordFirstIngotMilestone(level.getServer(), state, maid.getUUID(),
                            goal.id(), AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
                }
                if (countBackpackItem(maid, Items.STONE_PICKAXE) > stoneBefore) {
                    recordFirstIngotMilestone(level.getServer(), state, maid.getUUID(),
                            goal.id(), AgentFirstIngotBudget.Milestone.STONE_PICKAXE);
                }
                if (countBackpackItem(maid, Items.FURNACE) > furnaceBefore) {
                    recordFirstIngotMilestone(level.getServer(), state, maid.getUUID(),
                            goal.id(), AgentFirstIngotBudget.Milestone.FURNACE);
                }
            }
        } else if (gatherKind != null) {
            if (gatherKind == AgentResourceAction.Kind.LOG
                    && !AgentResourceAction.toolAllowed(gatherKind, maid.getMainHandItem(), targetState)
                    && !AgentResourceAction.canBootstrapLog(level, maid, goal, action.target(), targetState)) {
                String tool = AgentResourceAction.compatibleBackpackTool(maid, gatherKind, targetState);
                AgentResourceAction.Outcome equipped = tool == null
                        ? AgentResourceAction.Outcome.fail(gatherKind == AgentResourceAction.Kind.STONE
                                ? "requires_pickaxe" : "requires_axe", goal.id())
                        : AgentResourceAction.equip(maid, goal, tool);
                if (!equipped.ok()) {
                    finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                            equipped.reason(), now, equipped.json());
                    return;
                }
            }
            AgentResourceAction.Outcome outcome = AgentResourceAction.gather(level, maid, goal, action.target());
            resultJson = outcome.json();
            status = outcome.ok() ? AgentReachInteract.Status.SUCCEEDED : AgentReachInteract.Status.BLOCKED;
            reason = outcome.ok() ? "gathered" : outcome.reason();
            if (outcome.ok()) recordGatherOutput(level, goal, action.actionId(), outcome);
            if (outcome.ok() && gatherKind == AgentResourceAction.Kind.STONE
                    && AgentFirstIngotPrerequisites.appliesTo(goal)) {
                state.resourceMemories.put(maid.getUUID(), mutableMemory(state, goal, maid.getUUID())
                        .withConsumedStone(action.target()));
            }
        } else {
            int rawIronBefore = countAvailableItem(maid, Items.RAW_IRON);
            AgentResourceAction.Outcome outcome = isTeamGoal(goal)
                    ? AgentResourceAction.mineObservedOre(level, maid, goal, action.target(), targetState)
                    : AgentResourceAction.mineIron(level, maid, goal, action.target());
            resultJson = outcome.json();
            status = outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                    : AgentReachInteract.Status.BLOCKED;
            reason = outcome.ok() ? "mined" : outcome.reason();
            if (outcome.ok()) recordGatherOutput(level, goal, action.actionId(), outcome);
            if (outcome.ok() && countAvailableItem(maid, Items.RAW_IRON) > rawIronBefore) {
                recordFirstIngotMilestone(level.getServer(), state, maid.getUUID(), goal.id(),
                        AgentFirstIngotBudget.Milestone.RAW_IRON);
            }
        }
        finishReach(state, maid, goal, action, status, reason, now, resultJson);
    }

    private static void executeBasicReachInteraction(PerServer state, ServerLevel level, EntityMaid maid,
                                                     AgentGoal goal, AgentReachInteract action,
                                                     BlockState targetState, Cow cow, long now) {
        if (cow != null) {
            var outcome = AgentAnimalAction.milk(level, maid, goal, cow);
            finishReach(state, maid, goal, action, outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                            : AgentReachInteract.Status.BLOCKED,
                    outcome.ok() ? "milked" : outcome.reason(), now, outcome.json());
            return;
        }
        AgentSingleBlockOrder order = AgentSingleBlockOrder.parse(goal.requestText());
        if (order == null || !order.authorizes(action.interaction(), action.item(), action.target())) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "single_block_order_required", now, null);
            return;
        }
        if (!maid.isWithinRestriction(order.target())) {
            finishReach(state, maid, goal, action, AgentReachInteract.Status.BLOCKED,
                    "target_outside_restriction", now, null);
            return;
        }
        AgentResourceAction.Outcome outcome;
        if (action.interaction() == AgentReachInteract.Interaction.PLACE_BLOCK) {
            var placed = AgentCraftAction.placeBasic(level, maid, goal, order.block(), order.target());
            if (placed.ok()) rememberPlacedBlock(state, goal, maid, order.target(), now);
            outcome = new AgentResourceAction.Outcome(placed.ok(), placed.reason(), placed.json());
        } else {
            outcome = AgentResourceAction.breakRegisteredBlock(level, maid, goal, order.target(), targetState);
        }
        finishReach(state, maid, goal, action, outcome.ok() ? AgentReachInteract.Status.SUCCEEDED
                        : AgentReachInteract.Status.BLOCKED,
                outcome.ok() ? order.completionReason() : outcome.reason(), now, outcome.json());
        if (outcome.ok()) {
            markTerminal(level.getServer(), state, goal, AgentGoal.Status.COMPLETED, order.completionReason(), maid, now);
        }
    }

    static RelayChoice chooseBoundRelay(AgentReachInteract action, List<BlockPos> candidates) {
        if (!action.relayAvailable()) return new RelayChoice(null, true);
        for (BlockPos candidate : candidates) {
            if (action.permitsRelay(candidate)) return new RelayChoice(candidate, false);
        }
        return new RelayChoice(null, candidates.stream().anyMatch(action::relayProgressRejects));
    }

    private static void finishReach(PerServer state, EntityMaid maid, AgentGoal goal,
                                    AgentReachInteract action, AgentReachInteract.Status status,
                                    String reason, long now, String resultJson) {
        if (!state.reachActions.remove(action.maidUuid(), action)) {
            return;
        }
        if (maid != null && action.interaction() == AgentReachInteract.Interaction.HUNT) {
            AgentNativeHunt.release(maid, action);
        }
        AgentNavigation segment = action.detachSegment();
        if (segment != null && !segment.running()) {
            action.segmentFinished(segment.status(), segment.outcome().reason());
        }
        if (segment != null && segment.running()
                && state.actions.get(action.maidUuid()) == segment) {
            stopReachSegment(state, segment, reason, now, maid);
        }
        action.finish(status, reason, now);
        AgentGoal current = state.goals.get(action.maidUuid());
        if (current == null || !current.id().equals(action.goalId())) {
            return;
        }
        if (status == AgentReachInteract.Status.BLOCKED
                && action.interaction() == AgentReachInteract.Interaction.GATHER_STONE
                && ("no_interaction_stand".equals(reason) || "all_stands_failed".equals(reason)
                || "segment_limit".equals(reason) || "timeout".equals(reason)
                || "relay_no_progress".equals(reason))) {
            state.resourceMemories.put(maid.getUUID(), mutableMemory(state, current, maid.getUUID())
                    .withFailure(action.target(), maid.blockPosition(),
                            AgentResourceMemory.STONE_APPROACH_EXHAUSTED, now));
        }
        if (status == AgentReachInteract.Status.BLOCKED
                && action.interaction() == AgentReachInteract.Interaction.GATHER_LOG
                && ("no_interaction_stand".equals(reason) || "all_stands_failed".equals(reason)
                || "relay_no_progress".equals(reason))
                && action.boundBlockId() != null && maid.level() instanceof ServerLevel level
                && level.dimension().equals(action.dimension()) && level.dimension().equals(current.dimension())
                && ("relay_no_progress".equals(reason) || AgentNavigation.isChunkLoaded(level, action.target()))) {
            AgentResourceMemory.State memory = mutableMemory(state, current, maid.getUUID());
            BlockPos feet = maid.blockPosition();
            memory = memory.withLogReachFailure(action.target(), action.boundBlockId(), feet,
                    AgentReachInteract.logReachGeometry(level, action.target(), feet, maid.getEyeHeight()),
                    "relay_no_progress".equals(reason));
            state.resourceMemories.put(maid.getUUID(), memory);
        }
        if (AgentResourceMemory.UnreachableTable.shouldRecord(
                AgentFirstIngotPrerequisites.appliesTo(current),
                action.interaction() == AgentReachInteract.Interaction.CRAFT,
                status == AgentReachInteract.Status.BLOCKED, reason, action.target(),
                rememberedTableFor(state, current))) {
            state.unreachableTables.put(action.maidUuid(), new AgentResourceMemory.UnreachableTable(
                    current.id(), current.dimension().location().toString(), action.target().immutable()));
        }
        String json = action.terminalJson(now, resultJson);
        if (isTeamGoal(current) && maid != null) {
            GroupTeamDelegation.recordReceipt(maid.getServer(), current.id(), action.maidUuid(), action.actionId(), json);
            if (status == AgentReachInteract.Status.BLOCKED && maid.level() instanceof ServerLevel level
                    && ("no_interaction_stand".equals(reason) || "relay_no_progress".equals(reason)
                        || "all_stands_failed".equals(reason) && action.standsTried() < AgentReachInteract.MAX_STAND_ATTEMPTS)) {
                var entity = action.entityId() == null ? null : level.getEntity(action.entityId());
                rememberReachRoute(level, maid, current, action, entity instanceof Mob mob ? mob : null, null, now, reason);
            }
            if (action.interaction() == AgentReachInteract.Interaction.MILK && action.entityId() != null
                    && status == AgentReachInteract.Status.BLOCKED && maid.level() instanceof ServerLevel level) {
                AgentSurfaceObservation.recordAnimalFailure(level, current, maid, action.entityId(), now);
            }
        }
        // 终态回执保留动作句柄、目标、段数/站位尝试和真实结果；失败不能退化成只含
        // action/reason 的通用事实，否则模型无法确认是哪一次提交结束。
        state.resourceResults.put(action.maidUuid(), new ResourceFact(current.id(),
                "reach_interact", status == AgentReachInteract.Status.SUCCEEDED ? "" : reason,
                action.target(), null, status == AgentReachInteract.Status.SUCCEEDED, json));
        if (action.interaction() == AgentReachInteract.Interaction.SMELT
                && status == AgentReachInteract.Status.SUCCEEDED) {
            AgentDecisionLoop.onFurnaceHandoff(maid.getServer(), action.maidUuid(), action.goalId(), now);
        } else if (status != AgentReachInteract.Status.CANCELLED) {
            state.resourceOutcomes.put(action.maidUuid(), new ResourceOutcome(action.goalId(),
                    action.actionId(), status == AgentReachInteract.Status.SUCCEEDED
                    ? "completed" : "blocked", reason, action.target(), action.boundBlockId()));
        }
    }

    /** 取消仍未结束的交互动作；只停止它自己的内部导航段，不触碰其他路径。 */
    private static void cancelReachAction(PerServer state, UUID maidUuid, String reason,
                                          EntityMaid maid, long now) {
        AgentReachInteract action = state.reachActions.remove(maidUuid);
        if (action == null || !action.running()) {
            return;
        }
        if (maid != null && action.interaction() == AgentReachInteract.Interaction.HUNT) {
            AgentNativeHunt.release(maid, action);
        }
        AgentNavigation segment = action.detachSegment();
        if (segment != null && segment.running()
                && state.actions.get(maidUuid) == segment) {
            stopReachSegment(state, segment, reason, now, maid);
        }
        action.finish(AgentReachInteract.Status.CANCELLED, reason, now);
    }

    private static void stopReachSegment(PerServer state, AgentNavigation segment, String reason,
                                         long now, EntityMaid maid) {
        if (maid != null && maid.level() instanceof ServerLevel level
                && AgentFluidEgress.touching(level, maid) == null && maid.getAirSupply() > 100
                && AgentWorkWalk.highPriorityAllowsYield(maid)) {
            segment.stopAtInteractionRange(maid);
        }
        finishAction(state, segment, AgentNavigation.Status.CANCELLED, reason, now, maid, false, true);
    }

    private record ReachMove(boolean started, String reason) {
        static ReachMove begin() {
            return new ReachMove(true, "");
        }

        static ReachMove exhausted(String reason) {
            return new ReachMove(false, reason == null || reason.isBlank()
                    ? "no_reachable_stand" : reason);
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
            if (goal.status().terminal() || usesPrivateMaterialRun(goal)
                    || scaffoldMatches(state, maidId, goalId)) {
                return java.util.Optional.empty();
            }
            var trip = isTeamGoal(goal) ? AgentGoalSavedData.get(server).locationTrip(goal) : null;
            if (trip != null && trip.walkingBack()) return java.util.Optional.empty();
            EntityMaid maid = findMaidForGoal(server, goal);
            if (maid == null) {
                return java.util.Optional.empty();
            }
            if (invalidReasonForTick(goal, maid, server, now) != null) {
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
            AgentScaffoldOrder scaffoldOrder = AgentScaffoldOrder.parse(goal.requestText());
            if (scaffoldOrder != null) {
                String error = scaffoldPreflight(state, ctx, scaffoldOrder);
                com.google.gson.JsonObject observation = new com.google.gson.JsonObject();
                observation.addProperty("delegation", "scaffold_ascent");
                observation.addProperty("material", scaffoldOrder.block());
                observation.add("base", scaffoldPosition(scaffoldOrder.base()));
                observation.add("platform", scaffoldPosition(scaffoldOrder.platform()));
                observation.addProperty("preflight", error == null ? "available" : error);
                com.google.gson.JsonObject options = new com.google.gson.JsonObject();
                options.addProperty("status", error == null ? "available" : "unavailable");
                com.google.gson.JsonArray choices = new com.google.gson.JsonArray();
                if (error == null) {
                    com.google.gson.JsonObject choice = new com.google.gson.JsonObject();
                    choice.addProperty("action", "scaffold_ascent");
                    choices.add(choice);
                }
                options.add("options", choices);
                observation.add("action_options", options);
                return java.util.Optional.of(new PlanningSnapshot(goal.id(), maidId,
                        goal.requestText(), observation.toString()));
            }
            AgentGoalProgress.Report report = evaluateProgress(goal, ctx.maid());
            if (report.complete() && goal.caveRoute() == null && !isTeamGoal(goal)) {
                // 这是既有的服务端调度入口：先冻结完成证据并停止旧行动，然后不再
                // 产生下一轮规划快照，避免对已完成目标继续请求模型。
                markCompleted(server, state, goal, report, ctx.maid(), ctx.now());
                return java.util.Optional.empty();
            }
            String observation = AgentGoalObservation.build(goal, ctx.maid(),
                    state.actions.get(maidId), state.terminals.get(maidId),
                    resourceFactJson(state, goal, maidId),
                    activeSmeltJson(state, goal, maidId, ctx.level()), report,
                    rememberedTableFor(state, goal), goal.prospectStair(),
                    state.reachActions.get(maidId), true, state.caveActions.get(maidId));
            var planningStatus = AgentDecisionLoop.statusFor(server, maidId, goalId);
            if (!AgentDecisionLoop.returnUnverified(goal) && planningStatus != null && planningStatus.reason().contains("surface_search_finished_choose_offered_action")) {
                var json = com.google.gson.JsonParser.parseString(observation).getAsJsonObject();
                var suggestion = surfaceSearchSuggestion(json, () -> redirectSurfaceIronLook(ctx));
                json.add("surface_search_next", suggestion);
                observation = json.toString();
            }
            return java.util.Optional.of(new PlanningSnapshot(goal.id(), maidId,
                    goal.requestText(), observation));
        }
    }

    static com.google.gson.JsonObject surfaceSearchSuggestion(com.google.gson.JsonObject observation,
            java.util.function.Supplier<SurfaceSearchRedirect> preflight) {
        com.google.gson.JsonObject choice = null;
        var prospect = observation.getAsJsonObject("prospect_candidates");
        if (prospect != null && prospect.has("status") && "available".equals(prospect.get("status").getAsString())
                && prospect.has("candidates") && !prospect.getAsJsonArray("candidates").isEmpty()) {
            var candidate = prospect.getAsJsonArray("candidates").get(0).getAsJsonObject();
            var target = candidate.has("target") && candidate.get("target").isJsonObject()
                    ? candidate.getAsJsonObject("target") : candidate;
            if (target.has("x") && target.has("y") && target.has("z")
                    && target.get("x").isJsonPrimitive() && target.get("y").isJsonPrimitive()
                    && target.get("z").isJsonPrimitive()
                    && target.getAsJsonPrimitive("x").isNumber() && target.getAsJsonPrimitive("y").isNumber()
                    && target.getAsJsonPrimitive("z").isNumber()) {
                choice = new com.google.gson.JsonObject();
                choice.addProperty("action", "prospect");
                for (String coordinate : java.util.List.of("x", "y", "z")) choice.add(coordinate, target.get(coordinate));
            }
        }
        if (choice == null) {
            var redirect = preflight.get();
            var decision = redirect.applies() ? redirect.decision() : null;
            if (decision != null && decision.x() != null && decision.y() != null && decision.z() != null
                    && (decision.action() == AgentDecisionLoop.GoalRun.Action.NAVIGATE
                        || decision.action() == AgentDecisionLoop.GoalRun.Action.PROSPECT)) {
                choice = new com.google.gson.JsonObject();
                choice.addProperty("action", decision.action() == AgentDecisionLoop.GoalRun.Action.NAVIGATE ? "navigate" : "prospect");
                choice.addProperty("x", decision.x());
                choice.addProperty("y", decision.y());
                choice.addProperty("z", decision.z());
            }
        }
        var suggestion = new com.google.gson.JsonObject();
        suggestion.addProperty("status", choice == null ? "unavailable" : "available");
        if (choice != null) suggestion.add("action", choice);
        return suggestion;
    }

    /** 按目标维度与 UUID 查找在线女仆；不遍历全服实体。 */
    static EntityMaid findMaidForGoal(MinecraftServer server, AgentGoal goal) {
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
            if (isTeamGoal(goal) || usesPrivateMaterialRun(goal)
                    || AgentSingleBlockOrder.parse(goal.requestText()) != null || AgentAnimalAction.isMilkGoal(goal.contract())) {
                return AgentGoalJson.error("action_not_authorized_for_goal", goal.id());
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
        return targetActionError(state, level, maid, target, null);
    }

    private static String targetActionError(PerServer state, ServerLevel level, EntityMaid maid,
                                            BlockPos target, AgentProspectStairs batch) {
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
        if (isTeamGoal(state.goals.get(maid.getUUID()))
                && resourceClaimedByPeer(level.getServer(), maid.getUUID(), level, target, null)) {
            return "team_resource_claimed";
        }
        // 本目标自己的导航与任何外部导航都必须先结束；采集不会替换或停止别人的路径。
        return actionExclusiveError(state, maid, batch);
    }

    static boolean resourceClaimedByPeer(MinecraftServer server, UUID maid, ServerLevel level,
                                         BlockPos target, UUID entity) {
        var state = existingState(server);
        if (state == null) return false;
        return state.materialRuns.entrySet().stream().anyMatch(e ->
                    !maid.equals(e.getKey()) && e.getValue().claims(level, target))
                || state.reachActions.values().stream().anyMatch(action ->
                    !maid.equals(action.maidUuid()) && action.dimension().equals(level.dimension())
                    && (target.equals(action.target()) || entity != null && entity.equals(action.entityId())));
    }

    /** 装备/采集都要求当前没有运行中的导航，保证后台每次只有一个动作。 */
    private static String actionExclusiveError(PerServer state, EntityMaid maid) {
        return actionExclusiveError(state, maid, null);
    }

    private static String actionExclusiveError(PerServer state, EntityMaid maid, AgentProspectStairs batch) {
        if (prospectStairsBusy(state, maid.getUUID(), batch)) return "prospect_stairs_in_progress";
        return switch (navigationExclusivity(state, maid)) {
            case OWN -> "navigation_in_progress";
            case EXTERNAL -> "external_navigation";
            case IDLE -> null;
        };
    }

    /** 当前路径的占用者：本目标动作、目标之外的原生/外部导航，或空闲。 */
    private enum NavigationExclusivity {
        IDLE,
        OWN,
        EXTERNAL
    }

    private static NavigationExclusivity navigationExclusivity(PerServer state, EntityMaid maid) {
        AgentNavigation existing = state.actions.get(maid.getUUID());
        PathNavigation navigation = maid.getNavigation();
        Path currentPath = navigation.getPath();
        if (currentPath != null && !navigation.isDone()) {
            return existing != null && existing.running()
                    ? NavigationExclusivity.OWN : NavigationExclusivity.EXTERNAL;
        }
        if (existing != null && existing.running()) {
            return NavigationExclusivity.OWN;
        }
        return NavigationExclusivity.IDLE;
    }

    /**
     * 当前女仆的路径是否被本目标之外的原生/外部导航临时占用。只观察，不停止或抢占该
     * 路径；本目标自己的动作由 {@link #hasRunningNavigation} 覆盖。目标标识不匹配、
     * 女仆不在线或非服务端主线程时返回 false，由既有 goal_invalidated 路径收口。
     */
    static boolean externalNavigationBusy(MinecraftServer server, UUID maidId, String goalId) {
        if (server == null || maidId == null || goalId == null || !server.isSameThread()) {
            return false;
        }
        PerServer state = existingState(server);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId)) {
                return false;
            }
            EntityMaid maid = findMaidForGoal(server, goal);
            return maid != null
                    && navigationExclusivity(state, maid) == NavigationExclusivity.EXTERNAL;
        }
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
        var visible = AgentOreObservation.scanResources(context.level(), maid.blockPosition(),
                maid.getEyePosition());
        BlockPos target = reachableResourceTarget(maid, context.goal(), resource, visible);
        if (target == null) {
            String reason = "no_visible_" + resource.id() + "_in_reach";
            PerServer state = existingState(server);
            if (state != null) {
                synchronized (state) {
                    AgentGoal goal = state.goals.get(maidId);
                    if (goal != null && goal.id().equals(goalId)) {
                        recordActionFailure(state, maidId, goal, "gather", reason, null, resource);
                    }
                }
            }
            return ResourceAttempt.fail(reason);
        }
        ResourceAttempt attempt = gatherForGoal(server, maidId, goalId, target.getX(), target.getY(), target.getZ());
        if (resource != AgentResourceAction.Kind.LOG || attempt.ok() || !"wrong_tool".equals(attempt.reason())) {
            return attempt;
        }
        String tool = AgentResourceAction.compatibleBackpackTool(
                maid, resource, context.level().getBlockState(target));
        if (tool == null) {
            String reason = "requires_axe";
            PerServer state = existingState(server);
            if (state != null) {
                synchronized (state) {
                    AgentGoal goal = state.goals.get(maidId);
                    if (goal != null && goal.id().equals(goalId)) {
                        recordActionFailure(state, maidId, goal, "gather", reason, target, resource);
                    }
                }
            }
            return ResourceAttempt.fail(reason);
        }
        ResourceAttempt equipped = equipForGoal(server, maidId, goalId, tool);
        return equipped.ok()
                ? gatherForGoal(server, maidId, goalId, target.getX(), target.getY(), target.getZ())
                : equipped;
    }

    /**
     * 采集按资源类型选择目标：与动作入口共用同一份已加载可见样本、触及距离和最近优先规则。
     * 观察/重复失败判断都复用这一方法，避免另写一套会随女仆在同一方块内移动而漂移的签名。
     */
    static BlockPos reachableResourceTarget(EntityMaid maid, AgentGoal goal, AgentResourceAction.Kind resource,
                                            AgentOreObservation.ResourceScan visible) {
        if (maid == null || resource == null || visible == null) {
            return null;
        }
        Vec3 eye = maid.getEyePosition();
        var positions = resource == AgentResourceAction.Kind.IRON_ORE
                ? visible.ironScan().samples().stream().map(AgentOreObservation.Sample::position)
                : visible.resources().stream()
                        .filter(sample -> resource.id().equals(sample.kind()))
                        .map(AgentOreObservation.ResourceSample::position);
        return nearestUnprotectedResource(goal, maid.level().dimension(), eye, positions);
    }

    static BlockPos nearestUnprotectedResource(AgentGoal goal, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
                                               Vec3 eye, java.util.stream.Stream<BlockPos> positions) {
        double reach = AgentResourceAction.MAX_REACH;
        return positions
                .filter(pos -> !AgentNavigationRecovery.routeSupportProtected(goal, dimension, pos))
                .filter(pos -> eye.distanceToSqr(pos.getCenter()) <= reach * reach)
                .min(java.util.Comparator.comparingDouble(pos -> eye.distanceToSqr(pos.getCenter())))
                .orElse(null);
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
                recordActionFailure(state, maidId, goal, "gather", targetError, target, null);
                return ResourceAttempt.fail(targetError);
            }
            // 铁矿里程碑只认这一块真实矿石被破坏后的粗铁净增；动作内部仍要求同一次
            // 掉落实体减少与背包增加一致，任何伪造/重放/玩家给予都不会提高库存净增。
            boolean ironOre = AgentOreObservation.isVisibleResource(context.level(), context.maid().getEyePosition(), target)
                    && context.level().getBlockState(target).is(BlockTags.IRON_ORES);
            int rawIronBefore = ironOre ? countAvailableItem(context.maid(), Items.RAW_IRON) : 0;
            AgentResourceAction.Outcome outcome =
                    AgentResourceAction.gather(context.level(), context.maid(), goal, target);
            recordActionResult(state, maidId, goal, "gather", outcome.ok(), outcome.reason(),
                    target, null, outcome.json());
            if (outcome.ok()) recordGatherOutput(context.level(), goal, UUID.randomUUID().toString(), outcome);
            if (outcome.ok() && ironOre
                    && countAvailableItem(context.maid(), Items.RAW_IRON) > rawIronBefore) {
                recordFirstIngotMilestone(server, state, maidId, goal.id(),
                        AgentFirstIngotBudget.Milestone.RAW_IRON);
            }
            return new ResourceAttempt(outcome.ok(), outcome.reason(), outcome.json());
        }
    }

    /**
     * 后台探挖入口：只在已核验的首铁目标上，复用同一套目标/维度/触及/区块/串行校验，
     * 再由 {@link AgentProspectAction} 用当轮候选、逐格守卫和
     * {@link AgentResourceAction#breakAndCollect} 的真实破坏/掉落/拾取/耐久完成有界动作。
     * 预算按目标保存；失败或没有真实破坏时不会消耗预算，也不会发放物品。
     */
    static ResourceAttempt prospectForGoal(MinecraftServer server, UUID maidId, String goalId,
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
            return performProspectStep(state, context, target, null, null);
        }
    }

    public static String prospectStairs(HuhuTalkChatCallback callback, String goalId, int steps) {
        return runWithActiveSession(callback, () -> {
            Validation validation = validate(callback);
            if (!validation.ok()) return AgentGoalJson.error(validation.reason());
            AgentGoal goal = goalFor(validation.server(), validation.maid().getUUID());
            if (goal == null) return AgentGoalJson.error("no_active_goal");
            String binding = goalBindingReason(goal, validation);
            if (binding != null) return AgentGoalJson.error(binding);
            ResourceAttempt result = prospectStairsForGoal(validation.server(), validation.maid().getUUID(), goalId, steps);
            return result.ok() ? result.json() : AgentGoalJson.error(result.reason(), goalId);
        });
    }

    static ResourceAttempt prospectStairsForGoal(MinecraftServer server, UUID maidId, String goalId, int steps) {
        if (server == null || !server.isSameThread()) return ResourceAttempt.fail("not_server_thread");
        if (!AgentProspectStairs.validSteps(steps)) return ResourceAttempt.fail("invalid_prospect_steps");
        if (maidId == null || goalId == null || goalId.isBlank()) return ResourceAttempt.fail("goal_id_required");
        PerServer state = existingState(server);
        var context = backgroundContext(server, maidId, goalId).orElse(null);
        if (state == null || context == null) return ResourceAttempt.fail("goal_invalidated");
        synchronized (state) {
            AgentGoal goal = context.goal();
            EntityMaid maid = context.maid();
            if (!isSingleIronIngotGoal(goal) || goal.caveRoute() != null) {
                return ResourceAttempt.fail("prospect_stairs_not_available");
            }
            String busy = actionExclusiveError(state, maid);
            if (busy != null || state.reachActions.containsKey(maidId) || state.furnaceJobs.containsKey(maidId)) {
                return ResourceAttempt.fail(busy == null ? "action_in_progress" : busy);
            }
            if (!AgentWorkWalk.workYieldActive(server, goal, maid) || !confirmedProspectFooting(context)) {
                return ResourceAttempt.fail("no_safe_stand");
            }
            var offer = prospectOffer(state, context);
            if (!offer.available()) return ResourceAttempt.fail(offer.reason());
            ShaftHandoff handoff = state.shaftHandoffs.remove(maidId);
            BlockPos shaft = handoff != null && handoff.goalId().equals(goal.id())
                    && handoff.dimension().equals(context.level().dimension().location())
                    && handoff.rim().equals(maid.blockPosition()) && !goal.prospectStair().started()
                    && handoff.opening().equals(AgentCaveObservation.adjacentShaft(context.level(),
                            maid.blockPosition(), maid.getEyePosition(), goal.prospectStair()))
                    ? handoff.opening() : null;
            var batch = new AgentProspectStairs(goal, maid.blockPosition(), steps, context.now(), shaft);
            state.prospectStairs.put(maidId, batch);
            return new ResourceAttempt(true, "prospect_stairs_started", batch.json());
        }
    }

    private static boolean prospectStairsBusy(PerServer state, UUID maidId, AgentProspectStairs owner) {
        AgentProspectStairs run = state.prospectStairs.get(maidId);
        return run != null && run != owner && run.running();
    }

    static boolean hasRunningProspectStairs(MinecraftServer server, UUID maidId, String goalId) {
        PerServer state = existingState(server);
        if (state == null) return false;
        synchronized (state) {
            AgentProspectStairs run = state.prospectStairs.get(maidId);
            return run != null && run.goalId.equals(goalId) && run.running();
        }
    }

    static String prospectStairsSummary(MinecraftServer server, AgentGoal goal) {
        PerServer state = existingState(server);
        if (state == null) return "null";
        synchronized (state) {
            AgentProspectStairs run = state.prospectStairs.get(goal.maidUuid());
            return run != null && goal.id().equals(run.goalId) ? run.json() : "null";
        }
    }

    private static void stopProspectStairs(PerServer state, AgentGoal goal, String reason) {
        AgentProspectStairs run = state.prospectStairs.get(goal.maidUuid());
        if (run != null && run.goalId.equals(goal.id()) && run.running()) run.finish("cancelled", reason);
    }

    private static boolean confirmedProspectFooting(BackgroundContext context) {
        EntityMaid maid = context.maid();
        return maid.onGround() && !maid.isInWater()
                && AgentScoutObservation.isUsableStand(context.level(), maid.blockPosition());
    }

    private static void tickProspectStairs(MinecraftServer server) {
        PerServer state = existingState(server);
        if (state == null) return;
        synchronized (state) {
            for (var entry : new ArrayList<>(state.prospectStairs.entrySet())) {
                AgentProspectStairs run = entry.getValue();
                if (!run.running()) continue;
                var context = backgroundContext(server, entry.getKey(), run.goalId).orElse(null);
                if (context == null) {
                    run.finish("cancelled", "goal_unavailable");
                    continue;
                }
                tickProspectStairs(state, context, run);
            }
        }
    }

    private static void tickProspectStairs(PerServer state, BackgroundContext context, AgentProspectStairs run) {
        EntityMaid maid = context.maid();
        MinecraftServer server = context.level().getServer();
        AgentGoal goal = context.goal();
        UUID maidId = maid.getUUID();
        AgentNavigation action = state.actions.get(maidId);
        if (goal.caveRoute() != null || !AgentWorkWalk.workYieldActive(server, goal, maid)) {
            finishProspectStairs(state, context, run, "blocked", "native_activity_in_progress", true);
            return;
        }
        if (context.now() >= run.deadline) {
            finishProspectStairs(state, context, run, "blocked", "prospect_stairs_timeout", false);
            return;
        }
        if (action != null) {
            if (!run.owns(action)) finishProspectStairs(state, context, run, "cancelled", "navigation_replaced", true);
            return;
        }
        if (HuhuTalkChatCallback.isPhoneChatActive(maid)
                || VoiceCallService.blocksAgentWork(server, goal.stableId())) return;
        if (run.landing != null) {
            settleProspectLeg(state, context, run);
            return;
        }
        if (run.confirmed == run.requested) {
            finishProspectStairs(state, context, run, "completed", "steps_reached", false);
            return;
        }
        if (actionExclusiveError(state, maid, run) != null) {
            finishProspectStairs(state, context, run, "blocked", "external_navigation", true);
            return;
        }
        if (run.retreatReason != null) {
            retreatProspectStairs(state, context, run, run.retreatReason);
            return;
        }
        if (!maid.blockPosition().equals(run.feet) || !confirmedProspectFooting(context)) {
            finishProspectStairs(state, context, run, "blocked", "no_safe_stand", true);
            return;
        }
        var offer = prospectOffer(state, context, run);
        if (!offer.available()) {
            if ("natural_entrance_available".equals(offer.reason()) && run.shaft != null
                    && !AgentCaveObservation.scanPaths(context.level(), maid.blockPosition(), maid.getEyePosition(),
                            goal.prospectStair()).isEmpty()) {
                finishProspectStairs(state, context, run, "found", offer.reason(), false);
                AgentGoal current = state.goals.get(maidId);
                if (current == goal) {
                    AgentGoal next = current.withCaveRoute(AgentCaveRoute.shortSearch(maid.blockPosition()));
                    state.goals.put(maidId, next);
                    persist(server, next);
                }
            } else if (prospectDiscovery(offer.reason())) finishProspectStairs(state, context, run, "found", offer.reason(), false);
            else retreatProspectStairs(state, context, run, offer.reason());
            return;
        }
        var candidate = offer.candidates().get(0);
        String toolError = AgentProspectAction.prepareBatchTool(context.level(), maid, goal, candidate);
        if (toolError != null) {
            retreatProspectStairs(state, context, run, toolError);
            return;
        }
        AgentActionDebugBubble.show(maid, "准备下挖第 " + (run.confirmed + 1) + " / " + run.requested + " 级");
        var attempt = performProspectStep(state, context, candidate.target(), offer, run);
        AgentGoal updated = state.goals.get(maidId);
        if (!run.running() || updated == null || !run.goalId.equals(updated.id()) || updated.status().terminal()) return;
        run.blocks = updated.prospectStair().used() - run.initialSpent;
        if (!attempt.ok()) {
            retreatProspectStairs(state, context, run, attempt.reason());
        } else if (prospectDiscovery(updated.prospectStair().stoppedReason())) {
            finishProspectStairs(state, context, run, "found", updated.prospectStair().stoppedReason(), false);
        } else if (attempt.navigation() != null) {
            run.expect(updated.prospectStair().nextStand(), attempt.navigation());
        } else if (!updated.prospectStair().mayTryOtherDirection()) {
            String reason = updated.prospectStair().stopped() ? updated.prospectStair().stoppedReason() : "no_new_stand";
            retreatProspectStairs(state, context, run, reason);
        }
    }

    /** Only a receipt from this leg at its actual usable stand can advance the batch. */
    private static void settleProspectLeg(PerServer state, BackgroundContext context, AgentProspectStairs run) {
        EntityMaid maid = context.maid();
        AgentNavigation terminal = state.terminals.get(maid.getUUID());
        String failure = run.failure;
        if (run.navigationId != null) {
            if (!run.owns(terminal)) {
                finishProspectStairs(state, context, run, "cancelled", "navigation_replaced", true);
                return;
            }
            if (terminal.status() == AgentNavigation.Status.ARRIVED && maid.blockPosition().equals(run.landing)
                    && confirmedProspectFooting(context)) {
                run.arrived(maid.blockPosition());
                return;
            }
            if (terminal.status() == AgentNavigation.Status.CANCELLED) {
                finishProspectStairs(state, context, run, "cancelled", terminal.outcome().reason(), true);
                return;
            }
            failure = terminal.outcome().reason();
        }
        if (run.retreatReason == null && !run.recoveryTried && maid.blockPosition().equals(run.feet)
                && confirmedProspectFooting(context) && actionExclusiveError(state, maid, run) == null) {
            run.recoveryTried = true;
            BlockPos target = run.landing;
            var attempt = recoverNavigationForGoal(context.level().getServer(), maid.getUUID(), run.goalId,
                    target.getX(), target.getY(), target.getZ(), run);
            AgentGoal current = state.goals.get(maid.getUUID());
            if (current != null && run.goalId.equals(current.id())) run.blocks = current.prospectStair().used() - run.initialSpent;
            if (attempt.navigation() != null && attempt.navigation().ok()) {
                run.expect(target, attempt.navigation());
                return;
            }
            if ("guard:liquid_adjacent".equals(attempt.reason())
                    && rerouteProspectLeg(state, context, run, "避开临水台阶，重新选路")) return;
            // Only a synchronous rejection of this shaft leg can justify abandoning its stand.
            // Recheck the path after recovery, since recovery may have changed the geometry.
            NavigationAttempt retried = attempt.navigation();
            boolean synchronousFailure = run.navigationId == null
                    && ("no_path".equals(failure) || "path_unreachable".equals(failure));
            boolean recoveryAllowsCheck = retried != null
                    ? !retried.ok() && ("no_path".equals(retried.reason()) || "path_unreachable".equals(retried.reason()))
                    : "recovery_not_available".equals(attempt.reason()) || "recovery_already_used".equals(attempt.reason());
            if (run.shaft != null && synchronousFailure && recoveryAllowsCheck && current != null
                    && run.goalId.equals(current.id()) && !current.status().terminal()
                    && state.prospectStairs.get(maid.getUUID()) == run && run.running()
                    && state.actions.get(maid.getUUID()) == null && actionExclusiveError(state, maid, run) == null
                    && AgentWorkWalk.highPriorityAllowsYield(maid)
                    && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()
                    && maid.blockPosition().equals(run.feet) && confirmedProspectFooting(context)) {
                var path = AgentNavigation.createPath(maid, context.level(), target, true);
                if (("no_path".equals(path.failureReason()) || "path_unreachable".equals(path.failureReason()))) {
                    var refreshed = backgroundContext(context.level().getServer(), maid.getUUID(), run.goalId).orElse(null);
                    if (refreshed != null && rerouteProspectLeg(state, refreshed, run, "井沿台阶无法到达，重新选路")) return;
                }
            }
        }
        if (run.retreatReason == null) retreatProspectStairs(state, context, run, "navigation:" + failure);
        else finishProspectStairs(state, context, run, "blocked", run.retreatReason + ";retreat:" + failure, false);
    }

    private static boolean rerouteProspectLeg(PerServer state, BackgroundContext context, AgentProspectStairs run, String message) {
        EntityMaid maid = context.maid();
        AgentGoal goal = state.goals.get(maid.getUUID());
        if (goal != context.goal() || !run.goalId.equals(goal.id()) || !run.running()
                || !maid.blockPosition().equals(run.feet) || !confirmedProspectFooting(context)) return false;
        AgentProspectStair.State old = goal.prospectStair();
        AgentProspectStair.State next = old.abandonUnreachedStand(run.feet, run.landing);
        if (next == old) return false;
        AgentGoal updated = goal.withProspectStair(next);
        state.goals.put(maid.getUUID(), updated);
        persist(context.level().getServer(), updated);
        run.reroute();
        AgentActionDebugBubble.show(maid, message);
        return true;
    }

    private static void retreatProspectStairs(PerServer state, BackgroundContext context, AgentProspectStairs run, String reason) {
        EntityMaid maid = context.maid();
        AgentGoal goal = state.goals.get(maid.getUUID());
        if (goal == null || !run.goalId.equals(goal.id()) || !run.running()) return;
        BlockPos previous = goal.prospectStair().previousStand(maid.blockPosition());
        if (previous == null || !maid.blockPosition().equals(run.feet) || !confirmedProspectFooting(context)
                || state.actions.containsKey(maid.getUUID()) || actionExclusiveError(state, maid, run) != null
                || !AgentScoutObservation.isUsableStand(context.level(), previous)) {
            finishProspectStairs(state, context, run, "blocked", reason, true);
            return;
        }
        run.retreatReason = reason;
        var navigation = navigateValidated(state, context.level(), maid, goal, previous,
                context.now(), false, false, run);
        run.expect(previous, navigation);
    }

    private static void finishProspectStairs(PerServer state, BackgroundContext context, AgentProspectStairs run,
                                               String status, String reason, boolean preserveNavigation) {
        EntityMaid maid = context.maid();
        AgentNavigation action = state.actions.get(maid.getUUID());
        if (run.owns(action)) finishAction(state, action, AgentNavigation.Status.CANCELLED,
                reason, context.now(), maid, false, preserveNavigation);
        run.feet = maid.blockPosition().immutable();
        run.finish(status, reason);
        AgentActionDebugBubble.show(maid, "completed".equals(status) ? "阶梯下挖完成"
                : "found".equals(status) ? "发现新线索，停下观察"
                : "下挖停止：" + reason);
        AgentGoal current = state.goals.get(maid.getUUID());
        if (current != null && current.id().equals(run.goalId)) {
            recordActionResult(state, maid.getUUID(), current, "prospect_stairs",
                    !"blocked".equals(status) && !"cancelled".equals(status), reason, run.feet, null, run.json());
            if (!"cancelled".equals(status)) {
                state.resourceOutcomes.put(maid.getUUID(),
                        new ResourceOutcome(run.goalId, run.actionId, status, reason));
            }
        }
    }

    private static boolean prospectDiscovery(String reason) {
        return "iron_exposed".equals(reason) || "natural_entrance_available".equals(reason)
                || "direct_iron_available".equals(reason) || "direct_stone_available".equals(reason)
                || "raw_iron_available".equals(reason) || "stone_available_for_pickaxe".equals(reason);
    }

    private static void showNavigationDebugBubble(EntityMaid maid, BlockPos target, AgentProspectStairs run) {
        if (run == null) AgentActionDebugBubble.show(maid, "移动到 " + target.toShortString());
        else AgentActionDebugBubble.show(maid, run.retreatReason == null
                ? "走向第 " + (run.confirmed + 1) + " / " + run.requested + " 级"
                : "沿已确认台阶退回");
    }

    private static AgentProspectAction.Offer prospectOffer(PerServer state, BackgroundContext context) {
        return prospectOffer(state, context, null);
    }

    private static AgentProspectAction.Offer prospectOffer(PerServer state, BackgroundContext context,
                                                           AgentProspectStairs run) {
        AgentGoal goal = context.goal();
        EntityMaid maid = context.maid();
        var report = evaluateProgress(goal, maid);
        var scan = AgentOreObservation.scanResources(context.level(), maid.blockPosition(), maid.getEyePosition());
        var prerequisites = AgentFirstIngotPrerequisites.collect(context.level(), maid, goal, report,
                scan, rememberedTableFor(state, goal));
        prerequisites = AgentFirstIngotPrerequisites.withMemory(prerequisites,
                rememberObservation(goal, maid, scan, null));
        // The handoff was validated at the visible rim. Occlusion at a lower step does not
        // invalidate that batch-local bearing; candidates are still checked against the world.
        BlockPos shaft = run == null ? null : run.shaft;
        return AgentProspectAction.offer(context.level(), maid, goal, report, prerequisites, scan,
                goal.prospectStair(), null, shaft);
    }

    private static ResourceAttempt performProspectStep(PerServer state, BackgroundContext context, BlockPos target,
                                                       AgentProspectAction.Offer offer, AgentProspectStairs batch) {
        AgentGoal goal = context.goal();
        EntityMaid maid = context.maid();
        UUID maidId = maid.getUUID();
        String targetError = targetActionError(state, context.level(), maid, target, batch);
        if (targetError != null) {
            recordActionFailure(state, maidId, goal, "prospect", targetError, target, null);
            return ResourceAttempt.fail(targetError);
        }
        if (state.goals.get(maidId) != goal) return ResourceAttempt.fail("goal_changed");
        AgentProspectStair.State stair = goal.prospectStair();
        if (stair.pendingLanding()) {
            if (!stair.atNextStand(maid.blockPosition()) || !confirmedProspectFooting(context)) {
                recordActionFailure(state, maidId, goal, "prospect", "landing_unconfirmed", target, null);
                return ResourceAttempt.fail("landing_unconfirmed");
            }
            stair = stair.confirmLanding(maid.blockPosition());
            goal = goal.withProspectStair(stair);
            state.goals.put(maidId, goal);
            persist(context.level().getServer(), goal);
            context = new BackgroundContext(goal, context.owner(), maid, context.level(), context.now());
        }
        var result = AgentProspectAction.execute(context.level(), maid, goal, target,
                offer == null ? prospectOffer(state, context) : offer, stair);
        if (state.goals.get(maidId) != goal) return ResourceAttempt.fail("goal_changed");
        AgentProspectStair.State opened = result.state();
        AgentGoal updated = goal;
        if (!opened.equals(stair)) {
            updated = goal.withProspectStair(opened);
            state.goals.put(maidId, updated);
            persist(context.level().getServer(), updated);
        }
        recordActionResult(state, maidId, goal, "prospect", result.ok(), result.reason(), target, null, result.json());
        BlockPos next = opened.nextStand();
        BlockPos previous = stair.nextStand() == null ? maid.blockPosition() : stair.nextStand();
        NavigationAttempt navigation = null;
        if (result.ok() && result.blocksUsed() > 0 && !opened.stopped() && next != null && !next.equals(previous)) {
            navigation = navigateValidated(state, context.level(), maid, updated, next, context.now(), false, false, batch);
            if (batch == null && !navigation.ok()
                    && ("no_path".equals(navigation.reason()) || "path_unreachable".equals(navigation.reason()))
                    && state.goals.get(maidId) == updated && maid.blockPosition().equals(previous)
                    && confirmedProspectFooting(context)) {
                var reroutable = opened.abandonUnreachedStand(previous, next);
                if (reroutable != opened) {
                    AgentGoal resumed = updated.withProspectStair(reroutable);
                    state.goals.put(maidId, resumed);
                    persist(context.level().getServer(), resumed);
                }
            }
        }
        return new ResourceAttempt(result.ok(), result.reason(), result.json(), navigation);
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
            recordActionResult(state, maidId, goal, "equip", outcome.ok(), outcome.reason(),
                    null, null, outcome.json());
            if (outcome.ok() && isTeamGoal(goal) && context.maid().getMainHandItem().is(net.minecraft.tags.ItemTags.AXES)) {
                GroupTeamDelegation.recordReceipt(server, goal.id(), maidId, "equip", outcome.json());
            }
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
            // 只认真实合成造成的背包净增，不把模型选择、已有物品或玩家给予当作里程碑。
            int woodenPickaxeBefore = countBackpackItem(context.maid(), Items.WOODEN_PICKAXE);
            int stonePickaxeBefore = countBackpackItem(context.maid(), Items.STONE_PICKAXE);
            int furnaceBefore = countBackpackItem(context.maid(), Items.FURNACE);
            AgentCraftAction.Outcome outcome = AgentCraftAction.craft(
                    context.level(), context.maid(), goal, recipeId);
            recordActionResult(state, maidId, goal, "craft", outcome.ok(), outcome.reason(),
                    null, null, outcome.json());
            if (outcome.ok()) {
                recordCraftOutput(context.level(), goal, UUID.randomUUID().toString(), outcome);
                if (isTeamGoal(goal)) {
                    GroupTeamDelegation.recordReceipt(server, goal.id(), maidId, "craft", outcome.json());
                }
                if (countBackpackItem(context.maid(), Items.WOODEN_PICKAXE) > woodenPickaxeBefore) {
                    recordFirstIngotMilestone(server, state, maidId, goal.id(),
                            AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
                }
                if (countBackpackItem(context.maid(), Items.STONE_PICKAXE) > stonePickaxeBefore) {
                    recordFirstIngotMilestone(server, state, maidId, goal.id(),
                            AgentFirstIngotBudget.Milestone.STONE_PICKAXE);
                }
                if (countBackpackItem(context.maid(), Items.FURNACE) > furnaceBefore) {
                    recordFirstIngotMilestone(server, state, maidId, goal.id(),
                            AgentFirstIngotBudget.Milestone.FURNACE);
                }
            }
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
            if (outcome.ok()) rememberPlacedBlock(state, goal, context.maid(), target,
                    context.level().getServer().overworld().getGameTime());
            if (outcome.ok() && "minecraft:crafting_table".equals(itemId)) {
                // 只记录真实成功放置且仍属于当前目标/维度的工作台；记忆不表示当前可用，
                // 观察时仍以已加载方块状态确认它是否还在。
                state.placeMemories.put(maidId, placeMemory(state, goal).table(target));
                state.unreachableTables.remove(maidId);
            }
            recordActionResult(state, maidId, goal, "place", outcome.ok(), outcome.reason(),
                    target, null, outcome.json());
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
                recordActionFailure(state, maidId, goal, "smelt", targetError, target, null);
                return ResourceAttempt.fail(targetError);
            }
            if (state.furnaceJobs.containsKey(maidId)) {
                recordActionFailure(state, maidId, goal, "smelt", "smelt_in_progress", target, null);
                return ResourceAttempt.fail("smelt_in_progress");
            }
            for (AgentFurnaceAction.Job job : state.furnaceJobs.values()) {
                if (job.pos().equals(target)
                        && job.dimension().equals(context.level().dimension())) {
                    recordActionFailure(state, maidId, goal, "smelt", "furnace_in_use", target, null);
                    return ResourceAttempt.fail("furnace_in_use");
                }
            }
            AgentFurnaceAction.Start start = AgentFurnaceAction.start(
                    context.level(), context.maid(), goal, target, itemId, fuelId);
            if (!start.ok()) {
                // 失败回执必须与坐标一起进入下一轮观察；start 在任何世界/背包写入前返回。
                recordActionFailure(state, maidId, goal, "smelt", start.reason(), target, null);
                return ResourceAttempt.fail(start.reason());
            }
            state.furnaceJobs.put(maidId, start.job());
            recordActionResult(state, maidId, goal, "smelt", true, "", target, null, start.json());
            return new ResourceAttempt(true, "", start.json());
        }
    }

    /**
     * 纯判据：只覆盖审查确认的两类失败，不面向所有目标或所有失败。
     *
     * <p>熔炼仅在上次同一坐标返回 not_a_furnace、该坐标仍已加载且仍不是炉时拦截；
     * 方块变化后恢复正常校验。采集仅在上次按类型采集 log 返回 no_visible_log_in_reach、
     * 当前仍没有真实可达原木、且首铁前置确有尚缺且可制作的木棍时拦截。其它原因
     * （external_navigation、工具/背包变动、别的目标）一律返回 null，继续走原校验。</p>
     */
    static String repeatedActionRejection(AgentDecisionLoop.GoalRun.Decision decision,
                                          String lastAction, String lastReason, BlockPos lastTarget,
                                          boolean smeltTargetLoaded, boolean smeltTargetIsFurnace,
                                          boolean reachableLog, boolean readyStickRecipe) {
        if (decision == null || decision.action() == null) {
            return null;
        }
        return switch (decision.action()) {
            case SMELT -> {
                if (!"smelt".equals(lastAction) || !"not_a_furnace".equals(lastReason)
                        || lastTarget == null
                        || decision.x() == null || decision.y() == null || decision.z() == null) {
                    yield null;
                }
                BlockPos requested = new BlockPos(decision.x(), decision.y(), decision.z());
                if (!requested.equals(lastTarget) || !smeltTargetLoaded || smeltTargetIsFurnace) {
                    yield null;
                }
                yield "smelt_not_a_furnace";
            }
            case GATHER -> {
                if (decision.resource() != AgentResourceAction.Kind.LOG
                        || !"gather".equals(lastAction)
                        || !"no_visible_log_in_reach".equals(lastReason)
                        || lastTarget != null || reachableLog || !readyStickRecipe) {
                    yield null;
                }
                yield "recommend:" + AgentFirstIngotPrerequisites.STICK_RECIPE;
            }
            default -> null;
        };
    }

    /**
     * 生产入口：先用当前目标与最近失败事实做窄条件过滤，再读取同一次采集选择逻辑的
     * 真实可达原木和首铁前置。只在目标仍可信、目标恰为单个铁锭、上一事实属于同一目标
     * 且确实失败时参与判断；不写世界、不消耗预算。
     */
    static String repeatedActionRejection(MinecraftServer server, UUID maidId, String goalId,
                                          AgentDecisionLoop.GoalRun.Decision decision) {
        if (server == null || maidId == null || goalId == null || decision == null
                || !server.isSameThread()) {
            return null;
        }
        java.util.Optional<BackgroundContext> maybe = backgroundContext(server, maidId, goalId);
        if (maybe.isEmpty()) {
            return null;
        }
        BackgroundContext context = maybe.get();
        PerServer state = existingState(server);
        if (state == null) {
            return null;
        }
        synchronized (state) {
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId) || goal.status().terminal()
                    || !AgentFirstIngotPrerequisites.appliesTo(goal)) {
                return null;
            }
            ResourceFact fact = state.resourceResults.get(maidId);
            if (fact == null || !goalId.equals(fact.goalId()) || fact.ok()) {
                return null;
            }
            if (decision.action() == AgentDecisionLoop.GoalRun.Action.SMELT) {
                if (decision.x() == null || decision.y() == null || decision.z() == null) {
                    return null;
                }
                BlockPos target = new BlockPos(decision.x(), decision.y(), decision.z());
                boolean loaded = context.level().isInWorldBounds(target)
                        && context.level().hasChunkAt(target);
                boolean visible = loaded && AgentOreObservation.isVisibleTarget(
                        context.level(), context.maid().getEyePosition(), target);
                boolean isFurnace = visible && context.level().getBlockState(target).is(Blocks.FURNACE);
                return repeatedActionRejection(decision, fact.action(), fact.reason(),
                        fact.target(), visible, isFurnace, false, false);
            }
            if (decision.action() != AgentDecisionLoop.GoalRun.Action.GATHER
                    || decision.resource() != AgentResourceAction.Kind.LOG) {
                return null;
            }
            AgentOreObservation.ResourceScan scan = AgentOreObservation.scanResources(
                    context.level(), context.maid().blockPosition(),
                    context.maid().getEyePosition());
            BlockPos reachable = reachableResourceTarget(
                    context.maid(), goal, AgentResourceAction.Kind.LOG, scan);
            boolean stickReady = false;
            if (reachable == null) {
                AgentFirstIngotPrerequisites.Result prerequisites =
                        AgentFirstIngotPrerequisites.collect(context.level(), context.maid(), goal,
                                evaluateProgress(goal, context.maid()), scan,
                                rememberedTableFor(state, goal));
                prerequisites = AgentFirstIngotPrerequisites.withMemory(prerequisites,
                        rememberObservation(goal, context.maid(), scan, null));
                for (AgentFirstIngotPrerequisites.Step step : prerequisites.steps()) {
                    if ("craft".equals(step.action())
                            && AgentFirstIngotPrerequisites.STICK_RECIPE.equals(step.recipe())
                            && step.ready()) {
                        stickReady = true;
                        break;
                    }
                }
            }
            return repeatedActionRejection(decision, fact.action(), fact.reason(), fact.target(),
                    false, false, reachable != null, stickReady);
        }
    }

    /**
     * 在真正发出后台请求前持久化本目标用量。只写同一目标 ID 的记录，终态/替换目标
     * 不会被旧运行态覆盖；非首铁目标仍只有 40 次基础额度。
     */
    static void persistPlanningBudget(MinecraftServer server, UUID maidId, String goalId,
                                      AgentFirstIngotBudget.Progress budget) {
        if (server == null || maidId == null || goalId == null || budget == null
                || !server.isSameThread()) {
            return;
        }
        PerServer state = existingState(server);
        if (state == null) {
            return;
        }
        synchronized (state) {
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goal.id().equals(goalId) || goal.status().terminal()
                    || goal.planningBudget().equals(budget)) {
                return;
            }
            AgentGoal updated = goal.withPlanningBudget(budget);
            state.goals.put(maidId, updated);
            persist(server, updated);
        }
    }

    /**
     * 只在已核验唯一 1 铁锭目标上认领真实生产里程碑。重复认领不会第二次加额度；
     * 记账与动作提交同 tick 完成并立即同步到后台运行态，第 40 次请求提交的有效
     * 里程碑也能在下一轮预算判断前生效。
     */
    private static void recordFirstIngotMilestone(MinecraftServer server, PerServer state,
                                                  UUID maidId, String goalId,
                                                  AgentFirstIngotBudget.Milestone milestone) {
        if (server == null || state == null || maidId == null || goalId == null
                || milestone == null) {
            return;
        }
        AgentGoal goal = state.goals.get(maidId);
        if (goal == null || !goal.id().equals(goalId) || goal.status().terminal()
                || !AgentFirstIngotPrerequisites.appliesTo(goal)) {
            return;
        }
        AgentFirstIngotBudget.Progress updated = goal.planningBudget().claim(milestone);
        if (updated == goal.planningBudget()) {
            return;
        }
        AgentGoal next = goal.withPlanningBudget(updated);
        state.goals.put(maidId, next);
        persist(server, next);
        AgentDecisionLoop.onPlanningBudgetChanged(server, maidId, goalId, updated);
    }

    /** 记录一次成功事实；失败事实统一带动作、原因和目标坐标。 */
    private static void recordActionResult(PerServer state, UUID maidId, AgentGoal goal,
                                           String action, boolean ok, String reason,
                                           BlockPos target, AgentResourceAction.Kind resource,
                                           String json) {
        if (ok) {
            state.resourceResults.put(maidId, new ResourceFact(goal.id(), action, "", target,
                    resource, true, json));
            return;
        }
        recordActionFailure(state, maidId, goal, action, reason, target, resource);
    }

    /** 失败动作也留下一条与坐标绑定的有界事实，供下一轮规划关联原因。 */
    private static void recordActionFailure(PerServer state, UUID maidId, AgentGoal goal,
                                            String action, String reason, BlockPos target,
                                            AgentResourceAction.Kind resource) {
        StringBuilder json = new StringBuilder(192);
        json.append("{\"ok\":false,\"action\":\"").append(AgentGoalJson.escape(action))
                .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason))
                .append("\",\"goal_id\":\"").append(AgentGoalJson.escape(goal.id())).append('"');
        if (resource != null) {
            json.append(",\"resource\":\"").append(AgentGoalJson.escape(resource.id())).append('"');
        }
        if (target != null) {
            json.append(",\"target\":{\"x\":").append(target.getX())
                    .append(",\"y\":").append(target.getY())
                    .append(",\"z\":").append(target.getZ()).append('}');
        }
        json.append('}');
        state.resourceResults.put(maidId, new ResourceFact(goal.id(), action, reason, target,
                resource, false, json.toString()));
    }

    /** 女仆真实普通背包里的物品数量；与合成动作使用同一容器范围。 */
    private static int countBackpackItem(EntityMaid maid, Item item) {
        return countItem(AgentCraftAction.backpack(maid), item);
    }

    /** 女仆可用背包/装备里的物品数量；与采集动作的拾取落点保持同一语义。 */
    private static int countAvailableItem(EntityMaid maid, Item item) {
        if (maid == null) {
            return 0;
        }
        return countItem(maid.getAvailableInv(false), item);
    }

    private static int countItem(IItemHandler handler, Item item) {
        if (handler == null || item == null) {
            return 0;
        }
        int total = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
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

    /** Read an existing navigation snapshot without consuming or changing its lifecycle. */
    static Optional<String> navigationSnapshot(MinecraftServer server, UUID maidId, String goalId,
                                               BlockPos target, String actionId) {
        if (server == null || maidId == null || goalId == null || goalId.isBlank()
                || target == null || !server.isSameThread()) {
            return Optional.empty();
        }
        PerServer state = existingState(server);
        if (state == null) return Optional.empty();
        synchronized (state) {
            AgentGoal goal = state.goals.get(maidId);
            if (goal == null || !goalId.equals(goal.id())) return Optional.empty();
            for (AgentNavigation navigation : new AgentNavigation[] {
                    state.actions.get(maidId), state.terminals.get(maidId)}) {
                if (navigation != null && maidId.equals(navigation.maidUuid())
                        && goalId.equals(navigation.goalId()) && target.equals(navigation.target())
                        && (actionId == null || actionId.equals(navigation.actionId()))) {
                    return Optional.of(navigation.toJson(server.overworld().getGameTime()));
                }
            }
            return Optional.empty();
        }
    }

    /**
     * 当前服务器线程上该女仆是否仍持有有效 Agent 目标。只读既有目标表，供区块票据
     * 选择加载半径；不创建状态、不遍历世界、不加载区块。复核复用 tick 路径的
     * UUID/主人/stableId/维度/手机与游戏刻判断，失效目标不会继续扩大票据。
     */
    /** Native navigation evidence shared with the life sampler. */
    public static boolean isFollowingOwner(EntityMaid maid) {
        return AgentNavigation.isFollowingOwner(maid);
    }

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
            return goal != null && invalidReasonForTick(
                    goal, maid, server, server.overworld().getGameTime()) == null;
        }
    }

    /**
     * 当前目标是否仍有一个真实导航动作在运行。后台续跑在旧动作终态到达、但新动作仍在跑时
     * 只记录事实并继续等待，不能叠加第二个决策。
     */
    static boolean hasRunningReachInteraction(MinecraftServer server, UUID maidId, String goalId) {
        PerServer state = existingState(server);
        if (state == null) return false;
        synchronized (state) {
            AgentReachInteract action = state.reachActions.get(maidId);
            return action != null && action.running() && action.goalId().equals(goalId);
        }
    }

    static boolean drivingSearchNavigation(BackgroundContext ctx, String actionId) {
        var state = state(ctx.level().getServer());
        synchronized (state) {
            var action = state.actions.get(ctx.maid().getUUID());
            return action != null && action.running() && !action.yieldingExternal()
                    && action.goalId().equals(ctx.goal().id()) && action.actionId().equals(actionId);
        }
    }

    static boolean drivingSearchApproach(BackgroundContext ctx, String actionId) {
        var state = state(ctx.level().getServer());
        synchronized (state) {
            var reach = state.reachActions.get(ctx.maid().getUUID());
            if (reach == null || !reach.running() || !reach.goalId().equals(ctx.goal().id())
                    || !reach.actionId().equals(actionId) || reach.interactionAttempted()) return false;
            var walk = state.actions.get(ctx.maid().getUUID());
            return reach.ownsNavigation(walk) && walk.running() && !walk.yieldingExternal();
        }
    }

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
        GroupTeamDelegation.tick(server);
        tickMaterialTrips(server, state(server));
        tickIronReturns(server);
        tickScaffoldSteps(server);
        tickActions(server);
        AgentLiveDelivery.trackSearch(server);
        tickProspectStairs(server);
        tickCaveRoutes(server);
        tickReachActions(server);
        tickFurnaces(server);
        // 完成/过期核验属于目标自身生命周期，独立于后台规划是否还能发下一次模型请求；
        // 每 tick 最多核验一个目标，按队列轮转，避免全目标/全库存扫描。
        tickGoalVerification(server);
        AgentTaskReports.tick(server);
        // 即使没有运行中的导航，也要推进“目标已登记、等待普通手机回合结束/终态唤醒”的
        // 后台续跑状态；没有目标时该调用只做一次只读查表。
        AgentDecisionLoop.tick(server);
        // 只扫描真正写入过首铁工作目标的少量女仆；取消/阻塞/完成/召回/危险立即收尾。
        AgentWorkWalk.releaseInactive(server);
    }

    static boolean isRawIronContract(AgentGoalProgress.Contract contract) {
        return contract != null && contract.isVerified() && contract.requirements().size() == 1
                && "minecraft:raw_iron".equals(contract.requirements().get(0).itemId());
    }

    private static void tickMaterialTrips(MinecraftServer server, PerServer state) {
        synchronized (state) {
            long now = server.overworld().getGameTime();
            for (var entry : new ArrayList<>(state.materialRuns.entrySet())) {
                AgentGoal goal = state.goals.get(entry.getKey());
                AgentMaterialRun run = entry.getValue();
                if (goal == null || !run.matches(goal) || goal.status().terminal()) {
                    run.close(null, "goal_invalidated");
                    state.materialRuns.remove(entry.getKey(), run);
                    continue;
                }
                EntityMaid maid = findMaidForGoal(server, goal);
                ServerPlayer owner = server.getPlayerList().getPlayer(goal.ownerUuid());
                String invalid = maid == null ? "maid_unavailable" : invalidReasonForTick(goal, maid, server, now);
                if (invalid == null && owner.level() != maid.level()) invalid = "dimension_mismatch";
                if (run.teamProduction()) {
                    if (invalid != null || !AgentMaterialRun.priorityClear(maid)) {
                        if ("goal_expired".equals(invalid)) {
                            markTerminal(server, state, goal, AgentGoal.Status.EXPIRED, invalid, maid, now);
                        }
                        continue;
                    }
                    if (HuhuTalkChatCallback.isPhoneChatActive(maid)
                            || VoiceCallService.blocksAgentWork(server, goal.stableId())) continue;
                    String result = run.tickTeamProduction(maid, owner, goal, now);
                    if (result != null) {
                        var failure = "production_batch_acquired".equals(result) ? null
                                : run.production().failure(maid, goal, result);
                        AgentGoalSavedData.get(server).putProductionFailure(goal, run.teamProductionItem(), failure);
                        GroupTeamDelegation.recordReceipt(server, goal.id(), maid.getUUID(), "intent/production",
                                failure == null ? result : failure.detail());
                        closeMaterial(state, goal, maid, result);
                    }
                    continue;
                }
                if (isTeamGoal(goal) && (invalid != null || !AgentMaterialRun.priorityClear(maid))) {
                    run.close(maid, invalid == null ? "material_movement_interrupted" : invalid);
                    state.materialRuns.remove(entry.getKey(), run);
                    continue;
                }
                if (run.locationOrder() && (invalid != null || !AgentMaterialRun.priorityClear(maid))) {
                    if (maid != null) run.resetApproach(maid);
                    if ("goal_expired".equals(invalid) || "owner_changed".equals(invalid)
                            || "stable_id_mismatch".equals(invalid)
                            || maid != null && !AgentAutonomousWork.ownsTask(maid, goal)) {
                        String reason = invalid == null ? "maid_task_changed" : invalid;
                        markTerminal(server, state, goal, terminalStatusFor(reason), reason, maid, now);
                    }
                    continue;
                }
                if (invalid != null) {
                    markTerminal(server, state, goal, terminalStatusFor(invalid), invalid, maid, now);
                    continue;
                }
                if (!AgentMaterialRun.priorityClear(maid)) {
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED,
                            "material_movement_interrupted", maid, now);
                    continue;
                }
                if (HuhuTalkChatCallback.isPhoneChatActive(maid) && !run.started()) continue;
                AgentGoalProgress.Report report = evaluateProgress(goal, maid);
                if (!isTeamGoal(goal) && report.verified()) {
                    if ("craft".equals(run.phase())) {
                        taskReport(server, goal, AgentTaskReports.Kind.CRAFTED, observedTaskCounts(report), now, maid);
                    }
                    if (!report.complete() && report.confirmedTotal() > 0) {
                        taskReport(server, goal, AgentTaskReports.Kind.FIRST_MATERIAL, observedTaskCounts(report), now, maid);
                        int halfway = (report.requiredTotal() + 1) / 2;
                        if (halfway > 1 && report.confirmedTotal() >= halfway) {
                            taskReport(server, goal, AgentTaskReports.Kind.HALFWAY, observedTaskCounts(report), now, maid);
                        }
                    }
                    if ("approach".equals(run.phase()) && now - goal.createdGameTime() >= 40
                            && goal.origin() != null && goal.origin().dimension().equals(maid.level().dimension())
                            && goal.origin().position() != null
                            && AgentScoutObservation.horizontalDistanceSquared(maid.blockPosition(),
                                    goal.origin().position()) >= 64) {
                        taskReport(server, goal, AgentTaskReports.Kind.TRAVEL, observedTaskCounts(report), now, maid);
                    }
                    if ("return".equals(run.phase()) && report.items().stream().anyMatch(item -> item.confirmed() > 0)) {
                        taskReport(server, goal, AgentTaskReports.Kind.RETURN, observedTaskCounts(report), now, maid);
                    }
                }
                String result = run.tick(maid, owner, goal, report, now);
                if (result != null) {
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, result, maid, now);
                } else if (run.productionComplete()) {
                    AgentGoalProgress.Report confirmed = evaluateProgress(goal, maid);
                    if (confirmed.complete()) {
                        markCompleted(server, state, goal, confirmed, maid, now);
                        AgentGoalSavedData.get(server).putIronReturn(maid.getUUID(), new AgentIronReturnState(
                                goal.id(), owner.blockPosition(), run.productionTrail(), run.ingotsBeforeCollection(),
                                state.materialReceipts.get(maid.getUUID()), AgentIronReturnState.Phase.RETURNING,
                                "production_complete", true));
                        state.ironWalks.put(maid.getUUID(), new AgentIronReturnWalk());
                    } else {
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED,
                                "produced_ingot_progress_unverified", maid, now);
                    }
                } else if (run.handoffReady(now)) {
                    if (isTeamGoal(goal)) {
                        deliverTeamWorker(server, state, goal, maid, owner, now);
                        continue;
                    }
                    var requirement = goal.contract().requirements().get(0);
                    int ownerBefore = owner.getInventory().countItem(BuiltInRegistries.ITEM.get(new ResourceLocation(requirement.itemId())));
                    int heldBefore = AgentGoalDelivery.count(maid, requirement.itemId());
                    AgentGoalDelivery.Result delivery = AgentGoalDelivery.claim(maid, owner, goal, report);
                    run.recordDelivery(delivery);
                    if (run.locationOrder() && delivery.ok()) {
                        int ownerAfter = owner.getInventory().countItem(BuiltInRegistries.ITEM.get(new ResourceLocation(requirement.itemId())));
                        run.recordLocationDelivery(maid, owner, ownerBefore, ownerAfter, heldBefore,
                                AgentGoalDelivery.count(maid, requirement.itemId()), delivery.totalCount());
                    }
                    if (!delivery.ok()) continue;
                    AgentGoal updated = goal.withDeliveries(delivery.receipts());
                    state.goals.put(maid.getUUID(), updated);
                    AgentGoalProgress.Report confirmed = evaluateProgress(updated, maid);
                    if (run.delivered() && confirmed.complete()) {
                        markCompleted(server, state, updated, confirmed, maid, now);
                    } else {
                        persist(server, updated);
                    }
                }
            }
        }
    }

    private static void closeMaterial(PerServer state, AgentGoal goal, EntityMaid maid, String reason) {
        AgentMaterialRun run = state.materialRuns.get(goal.maidUuid());
        if (run == null || !run.matches(goal)) return;
        run.close(maid, reason);
        state.materialRuns.remove(goal.maidUuid(), run);
        state.materialReceipts.put(goal.maidUuid(), run.receipt());
    }

    static boolean keepsIronReturnTask(MinecraftServer server, AgentGoal goal, EntityMaid maid) {
        if (goal.status() != AgentGoal.Status.COMPLETED || goal.perceptionMode() != AgentGoal.PerceptionMode.UNLIMITED
                || !isSingleIronIngotGoal(goal) || !maid.level().dimension().equals(goal.dimension())
                || !ownsIronReturn(goal, maid) || !AgentAutonomousWork.ownsTask(maid, goal)) return false;
        var trip = AgentGoalSavedData.get(server).ironReturn(goal.maidUuid());
        return trip != null && trip.matches(goal) && trip.returning();
    }

    private static boolean ownsIronReturn(AgentGoal goal, EntityMaid maid) {
        return goal.ownerUuid().equals(maid.getOwnerUUID()) && maid instanceof StableIdProvider provider
                && goal.stableId().equals(provider.getStableId());
    }

    /** The ordinary item tool must leave this trip's iron to its authorized handoff. */
    public static boolean protectsIronReturn(ServerPlayer owner, EntityMaid maid) {
        var saved = AgentGoalSavedData.get(owner.server);
        var goal = saved.get(maid.getUUID());
        var trip = saved.ironReturn(maid.getUUID());
        return trip != null && trip.matches(goal) && goal.ownerUuid().equals(owner.getUUID())
                && ownsIronReturn(goal, maid);
    }

    public static MaidTransferService.IronReturnResult requestIronReturnAttachment(
            ServerPlayer owner, EntityMaid maid, String stableId, ArchiveTurnContext turn) {
        if (!owner.server.isSameThread() || !protectsIronReturn(owner, maid)) {
            return MaidTransferService.IronReturnResult.UNAVAILABLE;
        }
        var saved = AgentGoalSavedData.get(owner.server);
        var goal = saved.get(maid.getUUID());
        var trip = saved.ironReturn(maid.getUUID());
        var bag = AgentCraftAction.backpack(maid);
        boolean eligible = keepsIronReturnTask(owner.server, goal, maid)
                && owner.isAlive() && owner.level() == maid.level()
                && !maid.isOrderedToSit() && !maid.isHomeModeEnable()
                && !AgentIronReturnWalk.ownerReached(maid, owner)
                && hasFirstIronReceipt(trip)
                && bag != null && trip.hasBackpackGain(AgentIronProduction.countVanillaIngots(bag));
        return MaidTransferService.sendIronReturn(owner, maid, stableId, goal.id(), bag, eligible, turn);
    }

    public static String activeTeamCargoItem(ServerPlayer owner, EntityMaid maid) {
        return AgentTeamCargo.activeItem(owner, maid);
    }

    public static MaidTransferService.IronReturnResult requestTeamCargoAttachment(
            ServerPlayer owner, EntityMaid maid, String stableId, String item, ArchiveTurnContext turn) {
        return AgentTeamCargo.requestAttachment(owner, maid, stableId, item, turn);
    }

    static AgentGoal teamCargoGoal(MinecraftServer server, UUID maid) {
        return state(server).goals.get(maid);
    }

    static void recordTeamDelivery(MinecraftServer server, PerServer state, AgentGoal updated) {
        state.goals.put(updated.maidUuid(), updated);
        persist(server, updated);
    }

    static boolean hasFirstIronReceipt(AgentIronReturnState trip) {
        var receipt = trip.productionReceipt();
        if (!matchesReceipt(receipt, "goal_id", trip.goalId())
                || !matchesReceipt(receipt, "item", "minecraft:iron_ingot")
                || !matchesReceipt(receipt, "requested", "1") || !receipt.has("production")
                || !receipt.get("production").isJsonObject()) return false;
        var production = receipt.getAsJsonObject("production");
        if (!matchesReceipt(production, "phase", "ingot_in_backpack") || !production.has("furnace")
                || !production.get("furnace").isJsonObject()) return false;
        var furnace = production.getAsJsonObject("furnace");
        if (!matchesReceipt(furnace, "goal_id", trip.goalId())
                || !matchesReceipt(furnace, "item", "minecraft:iron_ingot")
                || !furnace.has("pickup") || !furnace.get("pickup").isJsonObject()) return false;
        var pickup = furnace.getAsJsonObject("pickup");
        return matchesReceipt(pickup, "status", "collected") && matchesReceipt(pickup, "proven_items", "1")
                && matchesReceipt(pickup, "inventory_gain", "1");
    }

    private static boolean matchesReceipt(com.google.gson.JsonObject receipt, String key, String value) {
        var field = receipt.get(key);
        return field != null && field.isJsonPrimitive() && value.equals(field.getAsString());
    }

    private static void tickIronReturns(MinecraftServer server) {
        PerServer state = existingState(server);
        if (state == null || state.ironWalks.isEmpty()) return;
        synchronized (state) {
            var saved = AgentGoalSavedData.get(server);
            long now = server.overworld().getGameTime();
            var walks = state.ironWalks.entrySet().iterator();
            while (walks.hasNext()) {
                var entry = walks.next();
                UUID maidId = entry.getKey();
                var walk = entry.getValue();
                var trip = saved.ironReturn(maidId);
                var goal = state.goals.get(maidId);
                if (trip == null || !trip.matches(goal) || !trip.gainPresent()) {
                    walk.close();
                    walks.remove();
                    continue;
                }
                if (!trip.returning() && now % 20 != 0) continue;
                var maid = findMaidForGoal(server, goal);
                var owner = server.getPlayerList().getPlayer(goal.ownerUuid());
                var updated = tickIronReturn(walk, trip, goal, maid, owner, now);
                if (updated != trip) saved.putIronReturn(maidId, updated);
            }
        }
    }

    private static AgentIronReturnState tickIronReturn(AgentIronReturnWalk walk, AgentIronReturnState trip,
                                                       AgentGoal goal, EntityMaid maid, ServerPlayer owner, long now) {
        if (maid == null) return trip.returning() ? walk.pause(trip, "maid_unloaded") : trip;
        if (!ownsIronReturn(goal, maid)) {
            walk.close();
            return trip.loseGain().finish(AgentIronReturnState.Phase.INTERRUPTED, "binding_changed");
        }
        if (owner != null && now % 20 == 0) {
            MaidTransferService.recoverIronReturnDebit(owner, maid, goal.id());
        }
        var bag = AgentCraftAction.backpack(maid);
        if (bag != null && !trip.hasBackpackGain(AgentIronProduction.countVanillaIngots(bag))
                && MaidTransferService.ironReturnHandoff(maid, goal.id(), goal.ownerUuid()) == null) {
            walk.close();
            return trip.loseGain();
        }
        if (!trip.returning()) return trip;
        if (!AgentAutonomousWork.ownsTask(maid, goal) || maid.isOrderedToSit() || maid.isHomeModeEnable()) {
            walk.close();
            return trip.finish(AgentIronReturnState.Phase.INTERRUPTED, "player_control");
        }
        if (owner == null || !owner.isAlive()) return walk.pause(trip, "owner_unavailable");
        if (owner.level() != maid.level()) return walk.pause(trip, "owner_other_dimension");
        if (bag == null) return walk.pause(trip, "backpack_unavailable");
        return walk.tick(trip, maid, owner.serverLevel(), owner, goal, now);
    }

    private static void pauseIronReturnPath(PerServer state, UUID maidId) {
        var walk = state.ironWalks.get(maidId);
        if (walk != null) walk.close();
    }

    private static void closeIronReturn(PerServer state, UUID maidId) {
        var walk = state.ironWalks.remove(maidId);
        if (walk != null) walk.close();
    }

    private static String materialObservation(MinecraftServer server, PerServer state, AgentGoal goal,
                                              AgentGoalProgress.Report progress, EntityMaid maid) {
        StringBuilder json = new StringBuilder("{\"ok\":true,\"goal\":{\"id\":\"")
                .append(AgentGoalJson.escape(goal.id())).append("\",\"status\":\"")
                .append(goal.status().jsonName()).append("\",\"perception_mode\":\"unlimited\",\"reason\":\"")
                .append(AgentGoalJson.escape(goal.statusReason())).append("\",\"request\":\"")
                .append(AgentGoalJson.escape(goal.requestText())).append("\"}");
        AgentGoalObservation.appendProgress(json, progress, goal.deliveries());
        AgentMaterialRun run = state.materialRuns.get(goal.maidUuid());
        var receipt = run != null && run.matches(goal) ? run.receipt() : null;
        if (receipt == null && (goal.status().terminal() || isTeamGoal(goal))) {
            var previous = state.materialReceipts.get(goal.maidUuid());
            if (previous != null && matchesReceipt(previous, "goal_id", goal.id())) receipt = previous;
        }
        var trip = AgentGoalSavedData.get(server).ironReturn(goal.maidUuid());
        if (trip != null && trip.matches(goal)) {
            if (receipt == null) receipt = trip.productionReceipt();
            var bag = AgentCraftAction.backpack(maid);
            int count = bag == null ? 0 : AgentIronProduction.countVanillaIngots(bag);
            var observation = trip.observation(count);
            String earlyHandoff = MaidTransferService.ironReturnHandoff(maid, goal.id(), goal.ownerUuid());
            if (earlyHandoff != null) {
                observation.addProperty("unsent_in_backpack", 0);
                observation.addProperty("handoff", earlyHandoff);
            }
            json.append(",\"iron_return\":").append(observation);
        }
        if (receipt != null) json.append(",\"material_trip\":").append(receipt);
        return json.append('}').toString();
    }

    enum LookGate { WAIT, CLUE, CLEAR }

    /** Only validated facts from the current goal may bypass the bounded sweep. */
    static LookGate lookAround(BackgroundContext context, AgentLookAround sweep) {
        EntityMaid maid = context.maid();
        ServerLevel level = context.level();
        AgentGoal goal = context.goal();
        PerServer state = existingState(level.getServer());
        if (state == null) return LookGate.CLEAR;
        synchronized (state) {
            if (state.goals.get(maid.getUUID()) != goal || state.furnaceJobs.containsKey(maid.getUUID())
                    || state.reachActions.containsKey(maid.getUUID()) || state.actions.containsKey(maid.getUUID())
                    || state.caveActions.containsKey(maid.getUUID())) {
                sweep.finishExplicit();
                return LookGate.WAIT;
            }
            var progress = progressForObservation(goal, maid);
            var memory = mutableMemory(state, goal, maid.getUUID());
            // Recheck only remembered workstations in the current view; do not make a world scan.
            var stations = new ArrayList<AgentOreObservation.ResourceSample>();
            for (var resource : memory.resources()) {
                BlockPos pos = resource.position();
                if (!"station".equals(resource.kind()) || !level.hasChunkAt(pos)
                        || !AgentLookAround.inSector(maid.getEyePosition(), pos, maid.getYHeadRot())
                        || !AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), pos)) continue;
                String id = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
                if (id.equals(resource.id())) stations.add(new AgentOreObservation.ResourceSample("station", id, pos));
            }
            var stationScan = new AgentOreObservation.ResourceScan(0, 0, 0, false, false, false,
                    List.of(), stations);
            var prerequisites = AgentFirstIngotPrerequisites.collect(level, maid, goal, progress,
                    stationScan, rememberedTableFor(state, goal));
            if (prerequisites.applicable()) {
                boolean placeReady = false;
                for (var step : prerequisites.steps()) {
                    if (!step.ready()) continue;
                    if ("craft".equals(step.action()) || "smelt".equals(step.action())) { sweep.finishExplicit(); return LookGate.CLUE; }
                    if ("place".equals(step.action())) placeReady = true;
                }
                if (placeReady && !AgentCraftAction.scanPlaceCandidates(level, maid,
                        new java.util.TreeSet<>()).candidates().isEmpty()) { sweep.finishExplicit(); return LookGate.CLUE; }
            }
            var preferred = prerequisites.applicable()
                    ? AgentScoutObservation.target(prerequisites.hasStoneCapablePickaxe(),
                        prerequisites.hasIronPickaxe(), prerequisites.hasRawIron(), prerequisites.woodChain().needsWood())
                    : AgentScoutObservation.ResourceTarget.NONE;
            boolean explicit = sweep.explicitTarget() != null;
            var target = explicit ? sweep.explicitTarget() : AgentSearchObservation.target(preferred, progress);
            if (target == AgentScoutObservation.ResourceTarget.NONE) {
                sweep.finishExplicit();
                return LookGate.CLEAR;
            }
            BlockPos origin = maid.blockPosition();
            if (!explicit) for (var resource : memory.resources()) {
                if (target.jsonName().equals(resource.kind()) && !memory.isFailed(resource.position(), origin)
                        && !memory.stoneApproachFailed(resource.position(), origin)) return LookGate.CLUE;
            }
            boolean changedStand = !sweep.matches(maid.position(), target);
            sweep.startIfNeeded(maid.position(), target, maid.getYHeadRot(), context.now());
            if (!maid.onGround() || AgentNativeGeometry.inLiquid(maid) || maid.hurtTime > 0
                    || !AgentWorkWalk.highPriorityAllowsYield(maid)
                    || maid.getBrain().getMemory(MemoryModuleType.LOOK_TARGET).isPresent()) {
                sweep.interrupt();
                if (sweep.done(context.now())) { sweep.finishExplicit(); return LookGate.CLEAR; }
                return LookGate.WAIT;
            }
            sweep.prepare(maid.position(), target, maid.getYHeadRot(), context.now());
            if (sweep.done(context.now())) {
                sweep.finishExplicit();
                return LookGate.CLEAR;
            }
            if (sweep.markExplicitStart() || changedStand) AgentActionDebugBubble.show(maid, "环顾四周，寻找 " + target.jsonName());
            if (!sweep.arrived(maid.getYHeadRot())) {
                double radians = Math.toRadians(sweep.yaw());
                Vec3 eye = maid.getEyePosition();
                maid.getLookControl().setLookAt(eye.x - Math.sin(radians) * 8.0D, eye.y,
                        eye.z + Math.cos(radians) * 8.0D, 30.0F, 30.0F);
                return LookGate.WAIT;
            }
            Vec3 eye = maid.getEyePosition();
            float heading = maid.getYHeadRot();
            int range = AgentSearchObservation.ranges(level, context.owner()).precise();
            var sight = AgentSearchObservation.preciseResources(level, origin, eye, range, target,
                    pos -> AgentLookAround.inSector(eye, pos, heading));
            var seen = new ArrayList<AgentResourceMemory.Resource>();
            var local = AgentOreObservation.scanResources(level, origin, eye,
                    pos -> AgentLookAround.inSector(eye, pos, heading));
            if (target == AgentScoutObservation.ResourceTarget.IRON) {
                for (var resource : local.ores()) seen.add(new AgentResourceMemory.Resource(
                        target.jsonName(), resource.id(), resource.position(), origin, context.now()));
            } else {
                for (var resource : local.resources()) if (target.jsonName().equals(resource.kind()))
                    seen.add(new AgentResourceMemory.Resource(target.jsonName(), resource.id(),
                            resource.position(), origin, context.now()));
            }
            for (var resource : sight.resources()) {
                seen.add(new AgentResourceMemory.Resource(target.jsonName(), resource.id(),
                        resource.position(), origin, context.now()));
            }
            var usable = new ArrayList<AgentResourceMemory.Resource>();
            for (var resource : seen) {
                if (!memory.isFailed(resource.position(), origin)
                        && !memory.stoneApproachFailed(resource.position(), origin)) usable.add(resource);
            }
            if (!usable.isEmpty()) {
                memory = memory.observeResources(usable, context.now());
                state.resourceMemories.put(maid.getUUID(), memory);
                if (!explicit) return LookGate.CLUE;
            }
            sweep.observed();
            if (sweep.done(context.now())) {
                sweep.finishExplicit();
                return LookGate.CLEAR;
            }
            return LookGate.WAIT;
        }
    }

    static boolean maybeStartFirstIngotCave(MinecraftServer server, UUID maidId, String goalId) {
        var context = backgroundContext(server, maidId, goalId).orElse(null);
        PerServer state = existingState(server);
        if (context == null || state == null) return false;
        synchronized (state) {
            AgentGoal goal = state.goals.get(maidId);
            EntityMaid maid = context.maid();
            if (goal == null || !goal.id().equals(goalId)) return false;
            boolean firstIron = isSingleIronIngotGoal(goal);
            boolean hasRoute = goal.caveRoute() != null;
            boolean claimed = goal.planningBudget().claimed().contains(AgentFirstIngotBudget.Milestone.RAW_IRON);
            boolean busy = state.furnaceJobs.containsKey(maidId) || state.reachActions.containsKey(maidId)
                    || state.actions.containsKey(maidId);
            if (!firstIron || hasRoute || claimed || busy || goal.prospectStair().surfaceSearchFinished()
                    || AgentFirstIngotPrerequisites.needsLanding(firstIron, maid.onGround(), maid.isInWater())) return false;
            boolean hasRawIron = countAvailableItem(maid, Items.RAW_IRON) > 0;
            if (hasRawIron || evaluateProgress(goal, maid).complete()) return false;
            BlockState iron = Blocks.IRON_ORE.defaultBlockState();
            boolean hasTool = mainHandCanMineIron(maid, iron) || AgentResourceAction.compatibleBackpackTool(
                    maid, AgentResourceAction.Kind.IRON_ORE, iron) != null;
            if (!AgentFirstIngotPrerequisites.shouldStartCave(firstIron, hasRoute, hasRawIron,
                    claimed, busy, false, hasTool)) return false;
            AgentGoal next = goal.withCaveRoute(AgentCaveRoute.shortSearch(maid.blockPosition()));
            state.goals.put(maidId, next);
            persist(server, next);
            return true;
        }
    }

    private static boolean isCaveIron(AgentGoal goal) {
        return goal.caveRoute() != null && isRawIronContract(goal.contract());
    }

    record SurfaceSearchRedirect(boolean applies, AgentDecisionLoop.GoalRun.Decision decision) { }

    /** Re-evaluate the current world; an old model sweep is not permission to invent a target. */
    static SurfaceSearchRedirect redirectSurfaceIronLook(BackgroundContext context) {
        AgentGoal goal = context.goal();
        EntityMaid maid = context.maid();
        ServerLevel level = context.level();
        BlockPos feet = maid.blockPosition();
        if (!isSingleIronIngotGoal(goal) || !goal.prospectStair().surfaceSearchFinished()
                || goal.caveRoute() != null || countAvailableItem(maid, Items.RAW_IRON) > 0
                || evaluateProgress(goal, maid).complete()
                || AgentCaveObservation.underNaturalRoof(level, feet, maid.getEyePosition()))
            return new SurfaceSearchRedirect(false, null);
        var scan = AgentOreObservation.scanResources(level, feet, maid.getEyePosition());
        var sight = AgentSearchObservation.preciseResources(level, feet, maid.getEyePosition(),
                AgentSearchObservation.ranges(level, context.owner()).precise(), AgentScoutObservation.ResourceTarget.IRON);
        if (!scan.ores().isEmpty() || !sight.resources().isEmpty()) return new SurfaceSearchRedirect(false, null);
        PerServer state = existingState(level.getServer());
        if (state == null) return new SurfaceSearchRedirect(true, null);
        synchronized (state) {
            if (state.goals.get(maid.getUUID()) != goal) return new SurfaceSearchRedirect(true, null);
            var memory = mutableMemory(state, goal, maid.getUUID());
            var paths = new AgentScoutRoutes(level, maid, true);
            var cave = AgentCaveObservation.scan(level, feet, maid.getEyePosition(), goal.prospectStair());
            for (BlockPos stand : cave) {
                if (!stand.equals(feet) && !memory.isFailed(stand, feet) && paths.reachable(stand))
                    return new SurfaceSearchRedirect(true, AgentDecisionLoop.GoalRun.Decision.navigate(stand.getX(), stand.getY(), stand.getZ()));
            }
            var approach = AgentCaveObservation.descentApproach(level, feet, maid.getEyePosition(),
                    goal.prospectStair(), pos -> !pos.equals(feet) && !memory.isFailed(pos, feet));
            if (approach != null && !approach.vertical() && paths.reachable(approach.stand())) {
                BlockPos stand = approach.stand();
                return new SurfaceSearchRedirect(true, AgentDecisionLoop.GoalRun.Decision.navigate(stand.getX(), stand.getY(), stand.getZ()));
            }
            var offer = prospectOffer(state, context);
            if (offer.available() && !offer.candidates().isEmpty()) {
                BlockPos target = offer.candidates().get(0).target();
                return new SurfaceSearchRedirect(true, AgentDecisionLoop.GoalRun.Decision.prospect(target.getX(), target.getY(), target.getZ()));
            }
            var scout = AgentScoutObservation.scan(level, feet, maid.getEyePosition(), List.of(), memory.visits(), null);
            var stands = new java.util.LinkedHashSet<BlockPos>();
            stands.addAll(scout.candidates());
            for (var foothold : scout.footholds()) stands.add(foothold.position());
            stands.addAll(memory.visits());
            for (BlockPos stand : stands) {
                if (!stand.equals(feet) && !memory.isFailed(stand, feet)
                        && AgentScoutObservation.isUsableStand(level, stand) && paths.reachable(stand))
                    return new SurfaceSearchRedirect(true, AgentDecisionLoop.GoalRun.Decision.navigate(stand.getX(), stand.getY(), stand.getZ()));
            }
            return new SurfaceSearchRedirect(true, null);
        }
    }

    static boolean maybeLeaveProtectedProspectArea(BackgroundContext context) {
        AgentGoal goal = context.goal();
        EntityMaid maid = context.maid();
        ServerLevel level = context.level();
        BlockPos feet = maid.blockPosition();
        var stair = goal.prospectStair();
        if (!isSingleIronIngotGoal(goal) || goal.caveRoute() != null || !stair.surfaceSearchFinished()
                || stair.started() || !maid.onGround() || !AgentScoutObservation.isUsableStand(level, feet)
                || !"order_surface_protected".equals(
                        AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), feet).reason())) return false;
        PerServer state = existingState(level.getServer());
        if (state == null) return false;
        synchronized (state) {
            if (state.goals.get(maid.getUUID()) != goal || state.actions.containsKey(maid.getUUID())
                    || state.reachActions.containsKey(maid.getUUID()) || state.furnaceJobs.containsKey(maid.getUUID())
                    || !"order_surface_protected".equals(prospectOffer(state, context).reason())) return false;
            var memory = mutableMemory(state, goal, maid.getUUID());
            var scout = AgentScoutObservation.scan(level, feet, maid.getEyePosition(), List.of(),
                    memory.visits(), null);
            var candidates = AgentScoutObservation.preferAwayFromOrder(
                    AgentScoutObservation.explorationStands(scout), feet, goal.origin(), level.dimension());
            long fromOrigin = AgentScoutObservation.horizontalDistanceSquared(feet, goal.origin().position());
            var paths = new AgentScoutRoutes(level, maid, true);
            for (BlockPos candidate : candidates) {
                if (AgentScoutObservation.horizontalDistanceSquared(candidate, goal.origin().position()) <= fromOrigin
                        || memory.isFailed(candidate, feet) || !paths.reachable(candidate)) continue;
                if (navigateValidated(state, level, maid, goal, candidate, context.now(), false, true).ok()) {
                    AgentActionDebugBubble.show(maid, "走出委托保护区，寻找下挖点");
                    return true;
                }
            }
            return false;
        }
    }

    private static boolean isCaveCommand(String request) {
        return "寻找矿洞并撤离".equals(request == null ? "" : request.trim());
    }

    private static boolean startCaveCorrectionLeg(EntityMaid maid, ServerLevel level, AgentNavigation action,
                                                   BlockPos start, BlockPos end) {
        if (!AgentCaveRouteAction.adjacent(start, end)
                || !AgentScoutObservation.isUsableStand(level, start)
                || !AgentScoutObservation.isUsableStand(level, end)) return false;
        AgentNavigation.PathResult result = AgentNavigation.createPath(maid, level, end, true);
        if (!result.ok()) return false;
        Path path = result.path();
        BlockPos previous = start;
        for (int i = 0; i < path.getNodeCount(); i++) {
            BlockPos node = path.getNode(i).asBlockPos();
            if (!AgentCaveRouteAction.correctionEdge(previous, node, start, end)
                    || !AgentScoutObservation.isUsableStand(level, node)) return false;
            previous = node;
        }
        if (!previous.equals(end)) return false;
        maid.getNavigation().stop();
        if (!maid.getNavigation().moveTo(path, NAVIGATION_SPEED) || maid.getNavigation().getPath() == null) return false;
        action.attachPath(maid.getNavigation().getPath());
        return true;
    }

    private static void resumeProspectingAfterCave(MinecraftServer server, PerServer state,
                                                   AgentGoal goal, EntityMaid maid) {
        AgentGoal next = goal.withCaveRoute(null).withProspectStair(goal.prospectStair().afterSurfaceSearch());
        state.goals.put(maid.getUUID(), next);
        state.caveActions.remove(maid.getUUID());
        state.outcomes.discard(goal.id());
        persist(server, next);
        AgentDecisionLoop.resumeAfterCave(server, next, maid);
    }

    private static boolean startSurfaceCaveScout(PerServer state, ServerLevel level, EntityMaid maid,
                                                 AgentGoal goal, AgentCaveRouteAction run,
                                                 List<BlockPos> candidates, long now) {
        for (BlockPos candidate : candidates) {
            if (!AgentScoutObservation.isUsableStand(level, candidate)) continue;
            NavigationAttempt attempt = navigateValidated(state, level, maid, goal, candidate, now, false);
            if (attempt.ok()) {
                run.target = candidate;
                run.actionId = attempt.actionId();
                run.surfaceMove = true;
                return true;
            }
            run.remember(run.failed, candidate);
        }
        return false;
    }

    private static void recoverSurfaceFooting(PerServer state, ServerLevel level, EntityMaid maid,
                                              AgentCaveRouteAction run, long now) {
        recoverSurfaceFooting(state, level, maid, run, now, false);
    }

    private static void recoverSurfaceFooting(PerServer state, ServerLevel level, EntityMaid maid,
                                              AgentCaveRouteAction run, long now, boolean landingOwned) {
        if ((!landingOwned && run.waitingForSurfaceMotion(maid.position(), now)) || !maid.onGround() || AgentNativeGeometry.inLiquid(maid)
                || !maid.isAlive() || maid.hurtTime > 0 || !AgentWorkWalk.highPriorityAllowsYield(maid)
                || (!landingOwned && surfaceNavigationBusy(state, maid))) return;
        BlockPos stand = AgentFallSupport.supportingStand(level, maid);
        if (stand != null) {
            // Recenter over the same supporting surface; wait for real footing before recording a route station.
            maid.getMoveControl().setWantedPosition(stand.getX() + .5D, stand.getY(), stand.getZ() + .5D,
                    NAVIGATION_SPEED);
        }
    }

    private static boolean surfaceNavigationBusy(PerServer state, EntityMaid maid) {
        return maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || navigationExclusivity(state, maid) != NavigationExclusivity.IDLE;
    }

    private static void tickCaveRoutes(MinecraftServer server) {
        PerServer state = existingState(server);
        if (state == null) return;
        synchronized (state) {
            long now = server.overworld().getGameTime();
            for (AgentGoal original : new ArrayList<>(state.goals.values())) {
                if (original.status().terminal() || (original.caveRoute() == null && !isCaveCommand(original.requestText()))) continue;
                AgentGoal goal = original;
                EntityMaid maid = findMaidForGoal(server, goal);
                if (goal.caveRoute() == null) {
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_route_missing", maid, now);
                    continue;
                }
                if (maid == null || invalidReasonForTick(goal, maid, server, now) != null) continue;
                if (!(maid.level() instanceof ServerLevel level)) continue;
                AgentCaveRoute route = goal.caveRoute();
                if (route.phase() == AgentCaveRoute.Phase.RETURN_UNVERIFIED) {
                    AgentCaveRouteAction held = state.caveActions.get(maid.getUUID());
                    AgentCaveRoute recovered = held == null ? route : held.consumeHeldRecovery(goal,
                            state.terminals.get(maid.getUUID()), maid.onGround(), !AgentNativeGeometry.inLiquid(maid),
                            AgentScoutObservation.isUsableStand(level, maid.blockPosition()), maid.blockPosition(), now);
                    if (recovered == route) {
                        if (isSingleIronIngotGoal(goal)) AgentDecisionLoop.resumeAfterCave(server, goal, maid);
                        continue;
                    }
                    route = recovered;
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                }
                AgentCaveRouteAction run = state.caveActions.get(maid.getUUID());
                if (run == null || !run.goalId.equals(goal.id())) {
                    if ("cave_recovery_return".equals(route.returnReason())) {
                        holdBlockedRecoveryReturn(server, state, goal, maid);
                        continue;
                    }
                    // A restored route has no trustworthy in-flight candidate: only retrace confirmed stations.
                    BlockPos tail = route.route().get(route.route().size() - 1);
                    AgentNavigation pending = state.actions.get(maid.getUUID());
                    if (AgentCaveRouteAction.refreshSearchAnchor(route.phase(), route.route().size(),
                            pending != null && pending.goalId().equals(goal.id()),
                            maid.onGround(), AgentScoutObservation.isUsableStand(level, maid.blockPosition()),
                            tail, maid.blockPosition())) {
                        route = route.atSearchStand(maid.blockPosition());
                        tail = maid.blockPosition();
                    }
                    if (!AgentCaveRouteAction.mayResettleSurface(route.phase(), route.route().size(), pending != null)
                            && (!maid.onGround() || !tail.equals(maid.blockPosition())
                            || !AgentScoutObservation.isUsableStand(level, tail))) {
                        if ("cave_recovery_return".equals(route.returnReason())) continue;
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "route_anchor_lost", maid, now);
                        continue;
                    }
                    route = route.afterReload();
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                    run = new AgentCaveRouteAction(goal.id());
                    state.caveActions.put(maid.getUUID(), run);
                }
                boolean recoveryReturn = "cave_recovery_return".equals(route.returnReason());
                if (route.phase() == AgentCaveRoute.Phase.REPLANNING) {
                    AgentDecisionLoop.Status planner = AgentDecisionLoop.statusFor(server, maid.getUUID(), goal.id());
                    boolean answered = planner != null && !planner.inFlight()
                            && planner.planningRequests() > run.planningRequestsBeforeLandingReplan;
                    if ((!answered && now - run.landingReplanStart < 1200) || !maid.onGround()
                            || state.actions.containsKey(maid.getUUID()) || state.reachActions.containsKey(maid.getUUID())
                            || externalNavigationBusy(server, maid.getUUID(), goal.id())) continue;
                    route = route.withPhase(run.phaseAfterLandingReplan);
                    BlockPos feet = maid.blockPosition();
                    AgentNavigation replanMove = state.terminals.get(maid.getUUID());
                    if (!route.route().get(route.route().size() - 1).equals(feet) && AgentScoutObservation.isUsableStand(level, feet)
                            && replanMove != null && replanMove.goalId().equals(goal.id())
                            && replanMove.startGameTime() >= run.landingReplanStart
                            && safeLandingReturn(level, maid, route)) {
                        route = route.recordLanding(replanMove.target(), feet);
                    }
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                    if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH) {
                        run.area = new AgentAreaSearch(route.route().get(route.route().size() - 1), 128);
                        run.areaRootLength = route.route().size();
                        run.areaScanned = false;
                    }
                    run.handoffStart = now;
                    continue;
                }
                if (AgentCaveRouteAction.countsSearchTick(route.phase(),
                        HuhuTalkChatCallback.isPhoneChatActive(maid),
                        AgentWorkWalk.workYieldActive(server, goal, maid), run.externalWaitStart >= 0)) {
                    if (route.remainingSearchTicks() == 0 && !isSingleIronIngotGoal(goal)) {
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_search_budget_exhausted", maid, now);
                        continue;
                    }
                    if (route.remainingSearchTicks() > 0) {
                        int spend = isSingleIronIngotGoal(goal)
                                ? Math.max(1, route.remainingSearchTicks() - AgentCaveRoute.SHORT_SEARCH_TICKS + 1) : 1;
                        route = route.spendSearchTicks(spend);
                        goal = goal.withCaveRoute(route);
                        state.goals.put(maid.getUUID(), goal);
                        persist(server, goal);
                    }
                }
                if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH && route.remainingAreaTicks() > 0
                        && !HuhuTalkChatCallback.isPhoneChatActive(maid)
                        && AgentWorkWalk.workYieldActive(server, goal, maid) && run.externalWaitStart < 0) {
                    route = route.spendAreaTick();
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                }
                if (run.actionId != null) {
                    AgentNavigation active = state.actions.get(maid.getUUID());
                    if (active != null && run.actionId.equals(active.actionId())) continue;
                    AgentNavigation terminal = state.terminals.get(maid.getUUID());
                    AgentCaveRoute held = run.preserveFailedReturn(goal, terminal, now);
                    if (held != route) {
                        goal = goal.withCaveRoute(held);
                        state.goals.put(maid.getUUID(), goal);
                        persist(server, goal);
                        continue;
                    }
                    boolean arrived = terminal != null && run.actionId.equals(terminal.actionId())
                            && terminal.status() == AgentNavigation.Status.ARRIVED && maid.onGround()
                            && (!recoveryReturn || !AgentNativeGeometry.inLiquid(maid))
                            && run.target.equals(maid.blockPosition())
                            && AgentScoutObservation.isUsableStand(level, run.target);
                    if (terminal != null && run.actionId.equals(terminal.actionId())
                            && terminal.status() == AgentNavigation.Status.LANDED
                            && (!run.surfaceMove || maid.onGround()
                                && AgentScoutObservation.isUsableStand(level, maid.blockPosition()))) {
                        BlockPos feet = maid.blockPosition();
                        if (!maid.onGround() || !AgentScoutObservation.isUsableStand(level, feet)) continue;
                        AgentCaveRoute landed = route.recordLanding(run.target, feet);
                        if (landed != route) {
                            boolean major = AgentCaveRouteAction.largeOffset(run.target, feet);
                            run.remember(run.failed, run.target);
                            run.remember(run.visited, feet);
                            if (run.surfaceMove) run.confirmSurfaceStand(feet);
                            run.surfaceMove = false;
                            run.areaRetreat = false;
                            run.clearSegment(now);
                            if (route.phase() == AgentCaveRoute.Phase.EXPLORING) {
                                run.path = List.of();
                                run.index = 0;
                            } else if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH) {
                                run.area = new AgentAreaSearch(feet, 128);
                                run.areaRootLength = landed.route().size();
                                run.areaScanned = false;
                            }
                            if (major && isSingleIronIngotGoal(goal)) {
                                run.phaseAfterLandingReplan = landed.phase();
                                run.landingReplanStart = now;
                                AgentDecisionLoop.Status planner = AgentDecisionLoop.statusFor(server, maid.getUUID(), goal.id());
                                run.planningRequestsBeforeLandingReplan = planner == null
                                        ? goal.planningBudget().used() : planner.planningRequests();
                                landed = landed.withPhase(AgentCaveRoute.Phase.REPLANNING);
                            }
                            goal = goal.withCaveRoute(landed);
                            state.goals.put(maid.getUUID(), goal);
                            persist(server, goal);
                            if (landed.phase() == AgentCaveRoute.Phase.REPLANNING) {
                                state.outcomes.discard(goal.id());
                                AgentDecisionLoop.requestLandingReplan(server, goal, maid, now);
                            }
                            continue;
                        }
                    }
                    if (run.surfaceMove) {
                        if (!arrived) run.remember(run.failed, run.target);
                        BlockPos feet = maid.blockPosition();
                        boolean safeFooting = maid.onGround() && AgentScoutObservation.isUsableStand(level, feet);
                        if (!safeFooting) {
                            recoverSurfaceFooting(state, level, maid, run, now);
                            continue;
                        }
                        run.clearSurfaceMotion();
                        if (arrived) run.remember(run.visited, run.target);
                        run.confirmSurfaceStand(feet);
                        route = route.atSearchStand(feet);
                        goal = goal.withCaveRoute(route);
                        state.goals.put(maid.getUUID(), goal);
                        persist(server, goal);
                        run.surfaceMove = false;
                        run.clearSegment(now);
                    } else {
                    if (!arrived) {
                        if (recoveryReturn) { holdBlockedRecoveryReturn(server, state, goal, maid); continue; }
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_segment_blocked", maid, now);
                        continue;
                    }
                    BlockPos from = route.route().get(route.route().size() - 1);
                    if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH
                            && (run.area == null || !run.area.observe(from, run.target, maid.blockPosition(), true))) {
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_segment_invalid", maid, now);
                        continue;
                    }
                    AgentCaveRoute next = route.returning() || run.areaRetreat
                            ? route.retreat(run.target, maid.blockPosition(), true)
                            : route.advance(run.target, maid.blockPosition(), true);
                    if (next == route) {
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_segment_invalid", maid, now);
                        continue;
                    }
                    route = next;
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                    run.clearSegment(now);
                    if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH) {
                        run.areaScanned = false;
                        run.areaRetreat = false;
                    } else if (!route.returning()) run.index++;
                    }
                }
                BlockPos tail = route.route().get(route.route().size() - 1);
                BlockPos feet = maid.blockPosition();
                boolean settled = maid.onGround() && AgentScoutObservation.isUsableStand(level, feet);
                boolean surfaceSearchAnchor =
                        AgentCaveRouteAction.mayResettleSurface(route.phase(), route.route().size(), run.actionId != null);
                if (surfaceSearchAnchor && !settled) {
                    recoverSurfaceFooting(state, level, maid, run, now);
                    continue;
                }
                if (surfaceSearchAnchor) run.clearSurfaceMotion();
                boolean localRefresh = AgentCaveRouteAction.refreshSearchAnchor(route.phase(), route.route().size(),
                        run.actionId != null, maid.onGround(), settled, tail, feet);
                if (localRefresh || surfaceSearchAnchor && !tail.equals(feet)) {
                    if (!localRefresh) run.restartSurfaceTrail(feet);
                    route = route.atSearchStand(maid.blockPosition());
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                    tail = maid.blockPosition();
                }
                if (!maid.onGround() || !tail.equals(maid.blockPosition())
                        || !AgentScoutObservation.isUsableStand(level, tail) || recoveryReturn && AgentNativeGeometry.inLiquid(maid)) {
                    if (recoveryReturn) { holdBlockedRecoveryReturn(server, state, goal, maid); continue; }
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "route_anchor_lost", maid, now);
                    continue;
                }
                if (!AgentWorkWalk.workYieldActive(server, goal, maid)) {
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_interrupted", maid, now);
                    continue;
                }
                if (run.handoffStart >= 0) {
                    var walk = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
                    if (route.phase() != AgentCaveRoute.Phase.SEARCHING && now - run.handoffStart > 20) {
                        if (recoveryReturn) { holdBlockedRecoveryReturn(server, state, goal, maid); continue; }
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_segment_blocked", maid, now);
                        continue;
                    }
                    if (now == run.handoffStart || walk.isPresent() || !maid.getNavigation().isDone()) continue;
                    run.handoffStart = -1L;
                }
                if (HuhuTalkChatCallback.isPhoneChatActive(maid)) continue;
                if (route.phase() == AgentCaveRoute.Phase.SEARCHING && run.path == null) {
                    if (surfaceNavigationBusy(state, maid)) continue;
                    run.externalWaitStart = -1L;
                    boolean shortSearch = isSingleIronIngotGoal(goal);
                    if (shortSearch && (route.remainingSearchTicks() == 0
                            || !AgentSearchProgress.withinHorizontalRange(route.searchOrigin(), tail,
                            AgentCaveRoute.SHORT_SEARCH_RANGE - AgentScoutObservation.MIN_DISTANCE))) {
                        resumeProspectingAfterCave(server, state, goal, maid);
                        continue;
                    }
                    run.confirmSurfaceStand(tail);
                    List<List<BlockPos>> paths = AgentCaveObservation.scanPaths(level, tail, maid.getEyePosition(), goal.prospectStair());
                    if (paths.isEmpty()) {
                        run.remember(run.visited, tail);
                        BlockPos searchOrigin = route.searchOrigin();
                        BlockPos surfaceFeet = tail;
                        AgentCaveRouteAction surface = run;
                        var descent = AgentCaveObservation.descentApproach(level, tail, maid.getEyePosition(),
                                goal.prospectStair(), pos -> (pos.equals(surfaceFeet)
                                        || !surface.excluded(pos)) && (!shortSearch
                                        || AgentSearchProgress.withinHorizontalRange(searchOrigin, pos,
                                                AgentCaveRoute.SHORT_SEARCH_RANGE)));
                        if (descent != null) {
                            if (descent.vertical() && descent.stand().equals(tail)) {
                                if (shortSearch && AgentProspectAction.canStartAtShaft(level, maid, goal)) {
                                    state.shaftHandoffs.put(maid.getUUID(), new ShaftHandoff(goal.id(),
                                            level.dimension().location(), tail.immutable(), descent.opening().immutable()));
                                    resumeProspectingAfterCave(server, state, goal, maid);
                                    continue;
                                }
                            } else if (startSurfaceCaveScout(state, level, maid, goal, run,
                                    List.of(descent.stand()), now)) {
                                continue;
                            }
                        }
                        AgentScoutObservation.Scan scout = AgentScoutObservation.scan(level, tail,
                                maid.getEyePosition(), List.of(), null);
                        List<BlockPos> candidates = new ArrayList<>(AgentScoutObservation.explorationStands(scout));
                        if (shortSearch) {
                            BlockPos origin = route.searchOrigin();
                            candidates.removeIf(pos -> !AgentSearchProgress.withinHorizontalRange(origin, pos,
                                    AgentCaveRoute.SHORT_SEARCH_RANGE));
                        }
                        BlockPos visibleHint = AgentCaveObservation.visibleEntranceHint(level, tail, maid.getEyePosition(),
                                goal.prospectStair());
                        candidates = run.rankSurface(candidates, visibleHint);
                        if (shortSearch && visibleHint == null) {
                            candidates = AgentScoutObservation.preferAwayFromOrder(candidates, tail, goal.origin(), level.dimension());
                        }
                        boolean started = startSurfaceCaveScout(state, level, maid, goal, run, candidates, now)
                                || startSurfaceCaveScout(state, level, maid, goal, run, run.surfaceBacktracks(), now);
                        if (!started) {
                            if (shortSearch) resumeProspectingAfterCave(server, state, goal, maid);
                            else markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED,
                                    "cave_search_no_reachable_stand", maid, now);
                        }
                        continue;
                    }
                    run.path = paths.get(0);
                    if (!run.path.isEmpty() && run.path.get(0).equals(tail)) run.index = 1;
                    route = route.withPhase(AgentCaveRoute.Phase.EXPLORING);
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                }
                if (route.phase() == AgentCaveRoute.Phase.EXPLORING && run.index >= run.path.size()) {
                    if (isCaveIron(goal) || isSingleIronIngotGoal(goal)) {
                        route = route.beginArea(AgentCaveRoute.DEFAULT_AREA_SEARCH_TICKS);
                        run.area = new AgentAreaSearch(tail, 128);
                        run.areaRootLength = route.route().size();
                    } else {
                        route = route.withPhase(AgentCaveRoute.Phase.RETURNING);
                    }
                    goal = goal.withCaveRoute(route);
                    state.goals.put(maid.getUUID(), goal);
                    persist(server, goal);
                }
                if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH) {
                    boolean firstIngot = isSingleIronIngotGoal(goal);
                    boolean collected = firstIngot
                            ? goal.planningBudget().claimed().contains(AgentFirstIngotBudget.Milestone.RAW_IRON)
                            : evaluateProgress(goal, maid).complete();
                    if (collected) {
                        route = route.beginReturn("requirements_met", true);
                    } else if (route.remainingAreaTicks() == 0) {
                        route = route.beginReturn("cave_area_budget_exhausted", false);
                    } else if (!run.areaScanned) {
                        run.areaScanned = true;
                        int rawBefore = countAvailableItem(maid, Items.RAW_IRON);
                        ResourceAttempt gathered = gatherForGoal(server, maid.getUUID(), goal.id(), AgentResourceAction.Kind.IRON_ORE);
                        goal = state.goals.get(maid.getUUID());
                        collected = firstIngot
                                ? countAvailableItem(maid, Items.RAW_IRON) > rawBefore
                                    || goal.planningBudget().claimed().contains(AgentFirstIngotBudget.Milestone.RAW_IRON)
                                : evaluateProgress(goal, maid).complete();
                        if (collected) route = route.beginReturn("requirements_met", true);
                        else if (gathered.ok()) { run.areaScanned = false; continue; }
                    }
                    if (route.returning()) {
                        goal = goal.withCaveRoute(route);
                        state.goals.put(maid.getUUID(), goal);
                        persist(server, goal);
                    }
                }
                if (route.returning() && route.route().size() == 1) {
                    boolean complete = route.phase() == AgentCaveRoute.Phase.RETURNING;
                    if (isSingleIronIngotGoal(goal) && complete) {
                        if (countAvailableItem(maid, Items.RAW_IRON) > 0
                                && goal.planningBudget().claimed().contains(AgentFirstIngotBudget.Milestone.RAW_IRON)) {
                            goal = goal.withCaveRoute(null);
                            state.goals.put(maid.getUUID(), goal);
                            state.caveActions.remove(maid.getUUID());
                            state.outcomes.discard(goal.id());
                            persist(server, goal);
                            AgentDecisionLoop.resumeAfterCave(server, goal, maid);
                        } else markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_inventory_changed", maid, now);
                    } else if (isSingleIronIngotGoal(goal) && ("cave_area_budget_exhausted".equals(route.returnReason())
                            || "cave_area_exhausted".equals(route.returnReason()) || recoveryReturn)) {
                        resumeProspectingAfterCave(server, state, goal, maid);
                    } else if (isCaveIron(goal) && complete) {
                        AgentGoalProgress.Report progress = evaluateProgress(goal, maid);
                        if (progress.complete()) markCompleted(server, state, goal, progress, maid, now);
                        else markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_inventory_changed", maid, now);
                    } else {
                        String reason = route.returnReason().isBlank() ? (complete ? "cave_returned" : "cave_interrupted") : route.returnReason();
                        markTerminal(server, state, goal, complete ? AgentGoal.Status.COMPLETED : AgentGoal.Status.INVALIDATED, reason, maid, now);
                    }
                    continue;
                }
                BlockPos target;
                if (route.phase() == AgentCaveRoute.Phase.AREA_SEARCH) {
                    BlockPos anchor = route.anchor();
                    AgentAreaSearch.Choice choice = run.area.next(tail,
                            route.route().subList(run.areaRootLength - 1, route.route().size()), null,
                            pos -> pos.getY() < anchor.getY() && AgentSearchProgress.withinHorizontalRange(anchor, pos, 96)
                                    && pos.getY() >= anchor.getY() - 64,
                            pos -> AgentScoutObservation.isUsableStand(level, pos));
                    if (choice.kind() == AgentAreaSearch.Kind.EXHAUSTED) {
                        route = route.beginReturn("cave_area_exhausted", false);
                        goal = goal.withCaveRoute(route);
                        state.goals.put(maid.getUUID(), goal);
                        persist(server, goal);
                        continue;
                    }
                    target = choice.target();
                    run.areaRetreat = choice.kind() == AgentAreaSearch.Kind.RETREAT;
                } else {
                    target = route.returning() ? route.route().get(route.route().size() - 2) : run.path.get(run.index);
                }
                if (!AgentScoutObservation.isUsableStand(level, target)) {
                    if (recoveryReturn) { holdBlockedRecoveryReturn(server, state, goal, maid); continue; }
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_segment_blocked", maid, now);
                    continue;
                }
                var pendingWalk = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
                NavigationAttempt attempt = pendingWalk.isPresent()
                        ? NavigationAttempt.fail("external_navigation")
                        : navigateValidated(state, level, maid, goal, target, now, false);
                if (!attempt.ok()) {
                    if ("external_navigation".equals(attempt.reason())) {
                        if (run.externalWaitStart < 0) run.externalWaitStart = now;
                        if (now >= run.externalWaitStart && now - run.externalWaitStart < 20) continue;
                    }
                    if (recoveryReturn) { holdBlockedRecoveryReturn(server, state, goal, maid); continue; }
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "cave_segment_blocked", maid, now);
                } else {
                    run.externalWaitStart = -1L;
                    run.target = target;
                    run.actionId = attempt.actionId();
                }
            }
        }
    }

    private static void holdBlockedRecoveryReturn(MinecraftServer server, PerServer state, AgentGoal goal, EntityMaid maid) {
        AgentCaveRoute held = goal.caveRoute().recoveryReturnBlocked();
        AgentGoal updated = goal.withCaveRoute(held);
        state.goals.put(maid.getUUID(), updated);
        persist(server, updated);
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
            if (!isTeamGoal(goal) && isPaused(server, maidId, goal.id())) return;
            if (scaffoldMatches(state, maidId, goal.id())) {
                enqueueVerification(state, maidId);
                return;
            }
            // 期限只按绝对游戏刻判断，先于所有者/手机等在线条件收口；否则所有者长期
            // 离线时过期目标会一直滞留。查找女仆不加载区块。
            long age = now - goal.createdGameTime();
            if (expired(server, goal, age)) {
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
            String invalid = invalidReasonForTick(goal, maid, server, now);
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
            if (AgentMaterialRun.isLocationOrder(goal)) {
                if (!AgentAutonomousWork.ownsTask(maid, goal)) {
                    markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED, "maid_task_changed", maid, now);
                    return;
                }
                var order = materialOrder(goal.contract());
                state.materialRuns.putIfAbsent(maidId, new AgentMaterialRun(goal, order, server.getLevel(goal.dimension()), maid));
                return;
            }
            AgentGoalProgress.Report report = evaluateProgress(goal, maid);
            if (report.complete() && goal.caveRoute() == null && !isTeamGoal(goal)) {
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

    private static void recordCraftOutput(ServerLevel level, AgentGoal goal, String reference,
                                          AgentCraftAction.Outcome outcome) {
        var receipt = JsonParser.parseString(outcome.json()).getAsJsonObject();
        var result = receipt.getAsJsonObject("result");
        var item = new ItemCount(result.get("id").getAsString(), result.get("count").getAsInt());
        if (requiresHuntedFertilizer(goal)) {
            var data = AgentGoalSavedData.get(level.getServer());
            int stage = data.fertilizerStage(goal);
            if (stage == 0 && "minecraft:wooden_axe".equals(result.get("id").getAsString())) {
                data.setFertilizerStage(goal, AgentHuntDemand.AXE_CRAFTED);
            } else if (stage == AgentHuntDemand.BONE_PICKED_UP
                    && "minecraft:bone_meal".equals(result.get("id").getAsString())
                    && "minecraft:bone_meal".equals(receipt.get("recipe").getAsString())) {
                data.setFertilizerStage(goal, AgentHuntDemand.MEAL_CRAFTED);
            }
        }
        SpaceService.recordMaidWorkOutput(level, goal.maidUuid(), goal.ownerUuid(), goal.stableId(),
                Kind.CRAFT_OUTPUT, reference, List.of(item));
    }

    private static void recordGatherOutput(ServerLevel level, AgentGoal goal, String reference,
                                           AgentResourceAction.Outcome outcome) {
        var receipt = JsonParser.parseString(outcome.json()).getAsJsonObject().getAsJsonObject("pickup");
        var items = new ArrayList<ItemCount>();
        for (var entity : receipt.getAsJsonArray("entities")) {
            var drop = entity.getAsJsonObject();
            int proven = drop.get("proven").getAsInt();
            if (proven > 0) items.add(new ItemCount(drop.get("item").getAsString(), proven));
        }
        if (!items.isEmpty()) {
            SpaceService.recordMaidWorkOutput(level, goal.maidUuid(), goal.ownerUuid(), goal.stableId(),
                    Kind.GATHER_OUTPUT, reference, items);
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
                        || invalidReasonForTick(goal, maid, server, now) != null) {
                    state.furnaceJobs.remove(maidId);
                    continue;
                }
                AgentFurnaceAction.TickResult result = AgentFurnaceAction.tick(level, maid, job, now);
                if (!result.done()) {
                    continue;
                }
                state.furnaceJobs.remove(maidId);
                boolean proved = "smelted".equals(result.status());
                AgentGoal current = state.goals.get(maidId);
                if (current != null && current.id().equals(job.goalId())) {
                    recordActionResult(state, maidId, current, "smelt", proved, result.reason(),
                            job.pos(), null, result.json());
                    if (proved) {
                        SpaceService.recordMaidWorkOutput(level, current.maidUuid(), current.ownerUuid(), current.stableId(),
                                Kind.SMELT_OUTPUT, job.actionId(),
                                List.of(new ItemCount(job.expectedId(), job.expectedCount())));
                    }
                }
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

    private record SurfaceHandoffToken(AgentNavigation action, EntityMaid maid, ServerLevel level,
                                       PathNavigation oldNavigation, Path oldPath, long oldWrites,
                                       PathNavigation next, AgentNativePathBinding.Before before) {}

    /** Observe the actual TLM installation before it switches the current navigator. */
    public static Object beginSurfaceHandoff(EntityMaid maid, PathNavigation oldNavigation, PathNavigation next, Path requested) {
        if (!(maid.level() instanceof ServerLevel level) || oldNavigation == next || requested == null
                || maid.getNavigation() != oldNavigation || maid.getAirSupply() <= 100 || maid.isUnderWater()
                || maid.getSwimManager().isGoingToBreath()
                || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent()
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || !AgentWorkWalk.highPriorityAllowsYield(maid)) return null;
        var before = AgentNativePathBinding.before(next);
        var old = AgentNativePathBinding.before(oldNavigation);
        if (before == null || old == null) return null;
        PerServer state = existingState(level.getServer());
        if (state == null) return null;
        synchronized (state) {
            AgentNavigation action = state.actions.get(maid.getUUID());
            AgentGoal goal = state.goals.get(maid.getUUID());
            var binding = action == null ? null : action.nativeBinding();
            return action != null && action.running() && action.surfaceSwim() && action.owns(oldNavigation)
                    && binding != null && binding.maid() == maid && binding.level() == level
                    && binding.navigation() == oldNavigation && binding.path() == action.path()
                    && old.path() == binding.path() && old.writes() == binding.writes()
                    && goal != null && AgentNavigation.currentGeneration(action, state.actions.get(maid.getUUID()),
                    action.goalId(), goal.id()) && action.dimension().equals(level.dimension())
                    ? new SurfaceHandoffToken(action, maid, level, oldNavigation, old.path(), old.writes(), next, before) : null;
        }
    }

    public static void endSurfaceHandoff(EntityMaid maid, Object token, PathNavigation oldNavigation,
                                         PathNavigation next, Path requested, boolean succeeded) {
        if (!(token instanceof SurfaceHandoffToken t) || t.maid() != maid || maid.level() != t.level()
                || t.oldNavigation() != oldNavigation || t.next() != next || maid.getNavigation() != oldNavigation) return;
        var old = AgentNativePathBinding.before(oldNavigation);
        var after = AgentNativePathBinding.before(next);
        if (old == null || old.path() != t.oldPath() || old.writes() != t.oldWrites() || after == null
                || AgentNativePathBinding.classifyInstallation(t.before().path(), t.before().writes(), requested,
                after.path(), after.writes(), succeeded, true) != AgentNativePathBinding.Installation.OWNED) return;
        PerServer state = existingState(t.level().getServer());
        if (state == null) return;
        synchronized (state) {
            AgentNavigation action = t.action();
            AgentGoal goal = state.goals.get(maid.getUUID());
            if (action.running() && action.owns(oldNavigation) && goal != null
                    && AgentNavigation.currentGeneration(action, state.actions.get(maid.getUUID()), action.goalId(), goal.id())
                    && action.dimension().equals(t.level().dimension()) && maid.getAirSupply() > 100
                    && !maid.isUnderWater() && !maid.getSwimManager().isGoingToBreath()
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()
                    && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                    && AgentWorkWalk.highPriorityAllowsYield(maid)) {
                action.recordHandoff(oldNavigation, t.oldPath(), t.oldWrites(), next, requested, after.writes(),
                        t.level().getServer().overworld().getGameTime());
            }
        }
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
                ? invalidReasonForTick(goal, maid, server, now, action.locationRecall(), action.privateRecall()) : null;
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
        if (action.ownerFeet() != null) {
            ServerPlayer owner = server.getPlayerList().getPlayer(goal.ownerUuid());
            if (owner == null || !owner.isAlive() || owner.level() != level || !action.keepsOwnerTarget(owner.blockPosition())) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "owner_moved_or_unavailable", now, maid);
                return;
            }
        }
        AgentCaveRouteAction heldCave = state.caveActions.get(action.maidUuid());
        if (heldCave != null && action.actionId().equals(heldCave.heldRecoveryId)) {
            var nav = maid.getNavigation();
            var binding = action.nativeBinding();
            var current = AgentNativePathBinding.before(nav);
            boolean owned = binding != null && current != null && binding.maid() == maid
                    && binding.level() == level && binding.navigation() == nav && binding.path() == action.path()
                    && current.path() == binding.path() && current.writes() == binding.writes()
                    && nativePriorityClear(maid) && nativeRecoveryContextClear(state, level, maid, goal, action, nav);
            BlockPos feet = maid.blockPosition();
            BlockPos target = action.target();
            boolean targetSafe = owned && AgentNavigation.isChunkLoaded(level, target)
                    && AgentNavigation.isChunkLoaded(level, target.below())
                    && action.landingSupportUnchanged(level.getBlockState(target.below()))
                    && AgentScoutObservation.isUsableStand(level, target);
            boolean safe = owned && current.path().getNodeCount() > 0
                    && AgentNavigation.isChunkLoaded(level, feet)
                    && AgentNavigation.isChunkLoaded(level, feet.below())
                    && AgentScoutObservation.isUsableStand(level, feet) && targetSafe
                    && maid.getAirSupply() > 100 && !AgentNativeGeometry.inLiquid(maid)
                    && AgentScoutRoutes.safeSurfacePath(level, current.path());
            boolean arrived = AgentCaveRouteAction.confirmedDryArrival(owned, maid.onGround(),
                    !AgentNativeGeometry.inLiquid(maid), targetSafe, target, feet);
            String result = AgentCaveRouteAction.heldRecoveryResult(owned,
                    AgentWorkWalk.workYieldActive(server, goal, maid), safe, arrived, nav.isDone(),
                    now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS);
            if (result != null) {
                finishAction(state, action, "arrived".equals(result) ? AgentNavigation.Status.ARRIVED
                        : AgentNavigation.Status.BLOCKED, result, now, maid, true, !owned);
            }
            return;
        }
        if (goal.caveRoute() != null && !AgentWorkWalk.workYieldActive(server, goal, maid)) {
            finishAction(state, action, AgentNavigation.Status.CANCELLED, "cave_interrupted", now, maid);
            return;
        }
        if (action.observingFall()) {
            PathNavigation nav = maid.getNavigation();
            var current = AgentNativePathBinding.before(nav);
            boolean clear = nativePriorityClear(maid) && nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                    && current != null && current.path() == null
                    && action.fallControlMatches(maid, nav, current.writes())
                    && maid.getAirSupply() > 100;
            if (!clear) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                return;
            }
            if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid, true, true);
                return;
            }
            if (now - action.fallStart() > 8) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_recovery_unsafe_route", now, maid, true, true);
                return;
            }
            if (!action.fallDescended()) {
                if (maid.getY() < action.fallY()) action.recordFallDescent(now);
            }
            if (action.fallDescended() && AgentFluidEgress.touching(level, maid) != null) {
                action.recordFallContact(now);
                action.stopObservingFall();
                String failure = startFallEgress(state, level, maid, goal, action, nav, now);
                if (failure != null) {
                    action.egressFailure(maid.blockPosition(), failure);
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, failure, now, maid, true, true);
                }
                return;
            }
            if (maid.onGround() && !AgentFallSupport.unsupported(level, maid)) {
                action.stopObservingFall();
                resumeAfterVerticalRecovery(state, level, maid, goal, action, nav, now);
            }
            return;
        }
        BlockPos target = action.target();
        if (!action.surfaceSwim() && !action.fluidEgress() && !action.usesWalkTarget()
                && !action.exactStand() && goal.caveRoute() == null
                && handleOrdinaryExternalControl(state, level, maid, goal, action, now)) return;
        if (!action.surfaceSwim() && !action.usesWalkTarget()
                && goal.caveRoute() == null
                && (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent()
                || !AgentWorkWalk.highPriorityAllowsYield(maid) || maid.isUnderWater()
                || maid.getSwimManager().isGoingToBreath())) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED,
                    "native_activity_in_progress", now, maid, true, true);
            return;
        }
        if (action.surfaceSwim()) {
            PathNavigation nav = maid.getNavigation();
            boolean rescue = maid.isUnderWater() || maid.getSwimManager().isGoingToBreath();
            if (rescue) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_native_rescue", now, maid, true, true);
                return;
            }
            if (!AgentWorkWalk.highPriorityAllowsYield(maid)) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                return;
            }
            BlockPos segmentTarget = action.surfaceSegmentTarget();
            if (!action.owns(nav) && maid.getAirSupply() > 100
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()
                    && action.consumeHandoff(maid, level, nav, now)) {
                Path next = nav.getPath();
                AgentSurfaceSwim.Result checked = AgentSurfaceSwim.inspect(level, next, segmentTarget);
                if (!next.canReach() || !AgentScoutObservation.endsAt(next, segmentTarget)
                        || checked.failure() != null || !AgentScoutObservation.isUsableStand(level, segmentTarget)
                        || action.surfaceDryContinuation() && !AgentScoutRoutes.safeSurfacePath(level, next)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_handoff_unsafe", now, maid);
                    return;
                }
            }
            if (goal.caveRoute() == null
                    && handleOrdinaryExternalControl(state, level, maid, goal, action, now)) return;
            if (!action.owns(nav)) {
                if (tryNativeRecovery(state, level, maid, goal, action, now)) return;
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "navigation_replaced", now, maid, true, true);
                return;
            }
            if (maid.getAirSupply() <= 100) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_low_air", now, maid);
                return;
            }
            boolean airSafe = AgentSurfaceSwim.safeBody(level, maid.blockPosition());
            Path ownedSurfacePath = nav.getPath();
            boolean breathingContinuation = !airSafe && maid.isInWater() && !action.surfaceDryContinuation()
                    && ownedSurfacePath != null && !ownedSurfacePath.isDone()
                    && AgentSurfaceSwim.waterExit(level, ownedSurfacePath, maid.blockPosition()) != null
                    && AgentSurfaceSwim.safeBreathingBody(level, maid.blockPosition(), maid.getEyePosition());
            BlockPos dipExit = ownedSurfacePath == null ? null
                    : AgentSurfaceSwim.waterExit(level, ownedSurfacePath, maid.blockPosition());
            var dipBinding = action.nativeBinding();
            var dipActual = AgentNativePathBinding.before(nav);
            boolean dipOwned = dipBinding != null && dipActual != null && dipBinding.maid() == maid
                    && dipBinding.level() == level && dipBinding.navigation() == nav
                    && dipBinding.path() == ownedSurfacePath && dipActual.path() == ownedSurfacePath
                    && dipBinding.writes() == dipActual.writes();
            boolean dipRoute = dipOwned && ownedSurfacePath != null && !ownedSurfacePath.isDone()
                    && !action.surfaceDryContinuation() && dipExit != null
                    && AgentSurfaceSwim.inspectRemaining(level, ownedSurfacePath, segmentTarget).failure() == null
                    && ownedSurfacePath.canReach() && AgentScoutObservation.endsAt(ownedSurfacePath, segmentTarget)
                    && AgentScoutObservation.isUsableStand(level, segmentTarget);
            boolean dipCandidate = dipRoute && maid.isInWater() && !rescue
                    && AgentSurfaceSwim.shallowDipBody(level, maid.blockPosition(), maid.getEyePosition());
            boolean briefDip = action.surfaceDipWindow.sample(ownedSurfacePath,
                    dipActual == null ? -1 : dipActual.writes(), dipExit,
                    ownedSurfacePath == null ? -1 : ownedSurfacePath.getNextNodeIndex(), maid.getAirSupply(), now,
                    airSafe || breathingContinuation, dipCandidate, dipRoute);
            if (!airSafe && !breathingContinuation && !briefDip) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_dangerous_fluid_or_body", now, maid);
                return;
            }
            if (AgentNavigation.landed(maid.onGround(), maid.isInWater(), maid.blockPosition(), target,
                    AgentNavigation.isChunkLoaded(level, target) && AgentScoutObservation.isUsableStand(level, target))) {
                finishAction(state, action, AgentNavigation.Status.ARRIVED, "arrived", now, maid);
                return;
            }
            if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid);
                return;
            }
            if (!segmentTarget.equals(target) && AgentNavigation.landed(maid.onGround(), maid.isInWater(),
                    maid.blockPosition(), segmentTarget, AgentScoutObservation.isUsableStand(level, segmentTarget))) {
                if (!surfaceStopOwned(state, level, maid, goal, action, nav)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                    return;
                }
                var beforePlan = AgentNativePathBinding.before(nav);
                AgentNavigation.PathResult dry = AgentNavigation.createPath(maid, level, target, true);
                if (!surfacePlanClear(state, level, maid, goal, action, nav, beforePlan)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                    return;
                }
                if (!dry.ok() || !AgentScoutObservation.endsAt(dry.path(), target)
                        || !AgentScoutRoutes.safeSurfacePath(level, dry.path())) {
                    action.surfaceRouteFailure(dry.ok() ? "surface_dry_route_unsafe" : dry.failureReason());
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_dry_route_unsafe", now, maid, true, true);
                    return;
                }
                if (!surfaceInstall(state, level, maid, goal, action, nav, beforePlan, dry.path(), target, true, null, null)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_dry_install_failed", now, maid, true, true);
                    return;
                }
                action.surfaceContinueDry();
                return;
            }
            Path current = nav.getPath();
            AgentSurfaceSwim.Result checked = AgentSurfaceSwim.inspectRemaining(level, current, segmentTarget);
            if (checked.failure() != null || !current.canReach()
                    || !AgentScoutObservation.endsAt(current, segmentTarget)
                    || !AgentScoutObservation.isUsableStand(level, segmentTarget)
                    || action.surfaceDryContinuation() && !AgentScoutRoutes.safeSurfacePath(level, current)) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_path_unsafe", now, maid);
                return;
            }
            boolean brainClear = maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty();
            boolean eligible = AgentSurfaceSwim.safeToReplan(action.owns(nav), brainClear, rescue, airSafe, maid.isInWater());
            boolean drift = eligible && action.surfaceDrift(maid, current, now,
                    AgentSurfaceSwim.flow(level, maid.blockPosition()));
            if (drift) {
                BlockPos exit = AgentSurfaceSwim.waterExit(level, current, maid.blockPosition());
                if (exit == null || !AgentSurfaceSwim.visibleExit(level, maid.getEyePosition(), exit)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_exit_unsafe", now, maid);
                    return;
                }
                AgentSurfaceSwim.Retry retry = action.surfaceRetryState(now);
                if (retry == AgentSurfaceSwim.Retry.EXHAUSTED) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_replan_exhausted", now, maid);
                    return;
                }
                if (retry == AgentSurfaceSwim.Retry.COOLDOWN) return;
                BlockPos feet = maid.blockPosition().immutable();
                var flow = action.surfaceFlow(current, now);
                BlockPos approach = AgentSurfaceSwim.exitApproach(current, exit);
                action.surfaceAttempt(now, feet);
                if (!surfaceStopOwned(state, level, maid, goal, action, nav)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                    return;
                }
                var beforePlan = AgentNativePathBinding.before(nav);
                Path candidate = null;
                BlockPos chosen = null;
                String failure = "surface_no_downstream_exit";
                for (BlockPos probe : segmentTarget.equals(target)
                        ? AgentSurfaceSwim.downstreamExits(approach, feet, exit, flow.x, flow.z) : java.util.List.<BlockPos>of()) {
                    if (!AgentNavigation.isChunkLoaded(level, probe) || !level.isInWorldBounds(probe)
                            || !level.getWorldBorder().isWithinBounds(probe)
                            || !AgentScoutObservation.isUsableStand(level, probe)
                            || !AgentSurfaceSwim.visibleExit(level, maid.getEyePosition(), probe)) continue;
                    AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, probe, true);
                    if (!surfacePlanClear(state, level, maid, goal, action, nav, beforePlan)) {
                        finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                        return;
                    }
                    if (!route.ok()) { failure = route.failureReason(); continue; }
                    Path path = route.path();
                    AgentSurfaceSwim.Result inspection = AgentSurfaceSwim.inspect(level, path, probe);
                    if (!AgentScoutObservation.endsAt(path, probe) || !inspection.water() || inspection.failure() != null
                            || !probe.equals(AgentSurfaceSwim.waterExit(level, path, feet))
                            || !AgentSurfaceSwim.downstreamPath(level, path, feet, flow.x, flow.z)) {
                        failure = inspection.failure() != null ? inspection.failure() : "surface_exit_not_reached";
                        continue;
                    }
                    candidate = path; chosen = probe; break;
                }
                if (candidate == null) {
                    // Continue the selected landing before returning to the action's original target.
                    AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, segmentTarget, true);
                    if (!surfacePlanClear(state, level, maid, goal, action, nav, beforePlan)) {
                        finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                        return;
                    }
                    if (route.ok()) { candidate = route.path(); chosen = segmentTarget; }
                    else failure = route.failureReason();
                }
                if (candidate != null && !surfaceInstall(state, level, maid, goal, action, nav, beforePlan,
                        candidate, chosen, false, feet, chosen.equals(segmentTarget) ? null : flow)) {
                    failure = "surface_install_failed";
                    candidate = null;
                }
                if (candidate == null) {
                    action.surfaceRouteFailure(failure);
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_replan_unsafe", now, maid, true, true);
                    return;
                }
                if (!chosen.equals(target)) action.surfaceExit(chosen);
                else action.surfaceExit(target);

            } else if (nav.isDone()) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "path_ended_before_target", now, maid);
            }
            return;
        }
        if (goal.caveRoute() == null && action.usesWalkTarget() && action.ownsWalkTarget(maid)
                && state.actions.get(maid.getUUID()) == action && goal.id().equals(action.goalId())
                && AgentWorkWalk.workYieldActive(server, goal, maid) && maid.getAirSupply() > 100
                && AgentFluidEgress.touching(level, maid) == null) {
            PathNavigation nav = maid.getNavigation();
            Path actual = nav.getPath();
            if (actual != null && !nav.isDone()
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == actual
                    && target.equals(actual.getTarget())) {
                AgentSurfaceSwim.Result checked = AgentSurfaceSwim.inspect(level, actual, target);
                if (checked.water() || checked.failure() != null) {
                    action.stopAtInteractionRange(maid);
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "surface_path_changed", now, maid, true, true);
                    return;
                }
            }
        }
        boolean emptyWalkTarget = action.usesWalkTarget()
                && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty();
        BlockState landingSupport = action.exactStand()
                && AgentNavigation.isChunkLoaded(level, target)
                ? level.getBlockState(target.below()) : null;
        AgentCaveRouteAction cave = state.caveActions.get(maid.getUUID());
        boolean caveAction = cave != null && cave.goalId.equals(goal.id())
                && action.actionId().equals(cave.actionId) && target.equals(cave.target)
                && action.exactStand() && action.usesWalkTarget();
        boolean caveOwned = cave != null && cave.goalId.equals(goal.id())
                && action.actionId().equals(cave.actionId) && target.equals(cave.target);
        AgentCaveRoute caveRoute = goal.caveRoute();
        boolean supportValid = action.landingSupportUnchanged(landingSupport)
                && AgentScoutObservation.isUsableStand(level, target);
        if (AgentCaveRouteAction.confirmedArrival(caveOwned && action.exactStand(), maid.onGround(),
                supportValid, target, maid.blockPosition())) {
            boolean externalNavigation = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                    .filter(walk -> !action.usesWalkTarget() || !AgentNavigation.sameTarget(walk, target)).isPresent()
                    || (maid.getNavigation().getPath() != null && !action.usesWalkTarget()
                    && !action.owns(maid.getNavigation()))
                    || (action.usesWalkTarget() && cave.waitingFor(action.actionId())
                    && maid.getNavigation().getPath() != null && maid.getNavigation().getPath() != cave.landingPath);
            finishAction(state, action, AgentNavigation.Status.ARRIVED, "arrived", now, maid, true, externalNavigation);
            return;
        }
        if (caveAction && cave.surfaceMove && caveRoute != null && caveRoute.phase() == AgentCaveRoute.Phase.SEARCHING
                && emptyWalkTarget && resumeCaveWaterLanding(server, state, level, maid, goal, action, cave, now)) return;
        Path currentPath = maid.getNavigation().getPath();
        if ((action.ownsWalkTarget(maid) || action.owns(maid.getNavigation()))
                && !action.fluidEgress() && action.unsafeSurfacePath(level, maid, currentPath) && action.stopAtInteractionRange(maid)) {
            String reason = caveOwned ? "cave_path_unsafe" : "surface_path_unsafe";
            finishAction(state, action, AgentNavigation.Status.BLOCKED, reason, now, maid, !caveOwned, true);
            return;
        }
        if (caveAction && caveRoute != null && !caveRoute.returning() && !cave.areaRetreat
                && observeCaveLandingOffset(state, level, maid, action, cave, caveRoute, emptyWalkTarget, now)) return;
        if (caveOwned && cave.correctionAttempted
                && (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || !action.owns(maid.getNavigation()))) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_navigation_contended", now, maid);
            return;
        }
        if (cave != null && cave.goalId.equals(goal.id()) && action.actionId().equals(cave.actionId)
                && cave.correctionAttempted && (!supportValid
                || !AgentScoutObservation.isUsableStand(level, maid.blockPosition()))) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_correction_unsafe_path", now, maid);
            return;
        }
        if (caveOwned && cave.correctionAttempted) {
            BlockPos feet = maid.blockPosition();
            if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid);
                return;
            }
            if (cave.correctionMiddle != null && maid.onGround() && feet.equals(cave.correctionMiddle)) {
                if (!startCaveCorrectionLeg(maid, level, action, feet, target)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_correction_unsafe_path", now, maid);
                    return;
                }
                cave.correctionMiddle = null;
            } else if (maid.getNavigation().isDone()) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_landing_invalid", now, maid);
            }
            return;
        }
        boolean descending = AgentCaveRouteAction.descentEligible(maid.onGround(), maid.getDeltaMovement().y,
                maid.getX(), maid.getY(), maid.getZ(), target,
                AgentWorkWalk.workYieldActive(server, goal, maid), supportValid);
        if (caveAction && cave.waitingFor(action.actionId()) && (!emptyWalkTarget
                || (maid.getNavigation().getPath() != null
                && maid.getNavigation().getPath() != cave.landingPath))) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_navigation_contended", now, maid);
            return;
        }
        if (caveAction && emptyWalkTarget && (cave.waitingFor(action.actionId()) || descending)) {
            if (cave.landingStart < 0) {
                cave.landingStart = now;
                cave.landingPath = maid.getNavigation().getPath();
            }
            if (!supportValid) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_landing_support_changed", now, maid);
                return;
            }
            if (now < cave.landingStart || now - cave.landingStart >= AgentNavigation.LANDING_TICKS
                    || now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_landing_timeout", now, maid);
                return;
            }
            if (!maid.onGround()) {
                if (descending) return;
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_landing_invalid", now, maid);
                return;
            }
            BlockPos feet = maid.blockPosition();
            if (!target.equals(feet)) {
                if ((!AgentCaveRouteAction.adjacent(feet, target)
                        && !AgentCaveRouteAction.diagonal(feet, target))
                        || !AgentScoutObservation.isUsableStand(level, feet)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_landing_invalid", now, maid);
                    return;
                }
                if (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                        || (maid.getNavigation().getPath() != null
                        && maid.getNavigation().getPath() != cave.landingPath)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_navigation_contended", now, maid);
                    return;
                }
                cave.correctionAttempted = true;
                boolean started = false;
                if (AgentCaveRouteAction.adjacent(feet, target)) {
                    started = startCaveCorrectionLeg(maid, level, action, feet, target);
                } else {
                    BlockPos[] middles = {new BlockPos(target.getX(), feet.getY(), feet.getZ()),
                            new BlockPos(feet.getX(), feet.getY(), target.getZ())};
                    for (BlockPos middle : middles) {
                        if (AgentScoutObservation.isUsableStand(level, middle)
                                && startCaveCorrectionLeg(maid, level, action, feet, middle)) {
                            cave.correctionMiddle = middle;
                            started = true;
                            break;
                        }
                    }
                }
                if (!started) finishAction(state, action, AgentNavigation.Status.BLOCKED,
                        "cave_correction_unsafe_path", now, maid);
                return;
            }
        }
        if (!caveAction && action.landingStarted() && !action.landingContextValid(now, emptyWalkTarget,
                maid.blockPosition(), AgentWorkWalk.workYieldActive(server, goal, maid),
                action.landingSupportUnchanged(landingSupport))) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED,
                    "navigation_replaced", now, maid);
            return;
        }
        action.recordRecoveryLanding(maid);
        PathNavigation navigation = maid.getNavigation();
        AgentReachInteract activeReach = state.reachActions.get(maid.getUUID());
        boolean ordinaryEvidence = !action.exactStand() && goal.caveRoute() == null
                && (activeReach == null || !activeReach.ownsNavigation(action));
        boolean nativePriorityClear = nativePriorityClear(maid);
        if (action.fluidEgress()) {
            var binding = action.nativeBinding();
            var current = AgentNativePathBinding.before(navigation);
            boolean owned = binding != null && current != null && binding.maid() == maid && binding.level() == level
                    && binding.navigation() == navigation && binding.path() == action.path()
                    && current.path() == binding.path() && current.writes() == binding.writes()
                    && nativeRecoveryContextClear(state, level, maid, goal, action, navigation);
            boolean clear = nativePriorityClear && AgentWorkWalk.highPriorityAllowsYield(maid)
                    && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty() && maid.getAirSupply() > 100;
            if (!owned && clear && current != null && binding != null && current.writes() == binding.writes()
                    && nativeRecoveryContextClear(state, level, maid, goal, action, navigation)) {
                var evidence = verifiedNativePathChange(state, action, maid);
                if (evidence != null && evidence.newPath() != null
                        && AgentFluidEgress.inspect(level, evidence.newPath(), action.egressStart(),
                        action.egressTarget(), action.egressFluid())
                        && verifiedNativePathChange(state, action, maid) == evidence) {
                    action.recordNativePathChange(evidence, maid.blockPosition());
                    action.attachPath(evidence.newPath());
                    action.bindNativePath(new AgentNativePathBinding(maid, level, navigation, evidence.newPath(), current.writes()));
                    owned = true;
                } else if (evidence != null) {
                    var candidate = AgentNativePathBinding.before(navigation);
                    if (candidate != null && verifiedNativePathChange(state, action, maid) == evidence
                            && AgentNativePathBinding.canClearInstallation(evidence.newPath(), candidate.path(),
                            current.writes(), candidate.writes(), clear && nativePriorityClear(maid)
                                    && maid.getAirSupply() > 100
                                    && nativeRecoveryContextClear(state, level, maid, goal, action, navigation))) {
                        navigation.stop();
                    }
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "fluid_egress_unsafe_path", now, maid, true, true);
                    return;
                }
            }
            if (!owned || !clear) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                return;
            }
            if (!AgentFluidEgress.inspect(level, navigation.getPath(), action.egressStart(), action.egressTarget(), action.egressFluid())) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "fluid_egress_unsafe_path", now, maid);
                return;
            }
            if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid);
                return;
            }
            if (maid.onGround() && action.egressTarget().equals(maid.blockPosition()) && AgentFluidEgress.dry(level, maid)
                    && AgentScoutObservation.isUsableStand(level, action.egressTarget())) {
                action.finishEgress(maid.blockPosition());
                if (!surfaceStopOwned(state, level, maid, goal, action, navigation)) {
                    finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_activity_in_progress", now, maid, true, true);
                } else {
                    resumeAfterVerticalRecovery(state, level, maid, goal, action, navigation, now);
                }
                return;
            }
            long elapsed = now - action.egressTick();
            if (elapsed < 0 || elapsed >= 80 || now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS || navigation.isDone()) {
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "fluid_egress_ended", now, maid);
                return;
            }
            if (AgentFluidEgress.jumpEligible(maid.blockPosition(), action.egressTarget(),
                    AgentFluidEgress.touching(level, maid) == action.egressFluid(), owned, clear,
                    AgentFluidEgress.clearAbove(level, maid), elapsed)) maid.getJumpControl().jump();
            return;
        }
        boolean evidenceEligible = ordinaryEvidence && nativePriorityClear
                && (!action.usesWalkTarget() || AgentWorkWalk.workYieldActive(server, goal, maid));
        boolean orphanedWalkTarget = action.usesWalkTarget() && emptyWalkTarget;
        if (!orphanedWalkTarget) {
            if (evidenceEligible) action.sampleEvidence(maid, now);
            else action.clearEvidence();
        }
        AgentResourceMemory.Drop drop = action.sampleDrop(maid, level, now, evidenceEligible && !orphanedWalkTarget);
        if (drop != null) {
            state.resourceMemories.put(maid.getUUID(), mutableMemory(state, goal, maid.getUUID())
                    .withDrop(drop.from(), drop.to(), drop.tick()));
        }
        if (!action.surfaceSwim() && goal.caveRoute() == null && !action.usesWalkTarget()
                && nativePriorityClear && maid.getAirSupply() > 100
                && now - action.startGameTime() <= AgentNavigation.TIMEOUT_TICKS
                && fallObservationEligible(level, maid)
                && fallPathUnsuitable(level, navigation.getPath())
                && surfaceStopOwned(state, level, maid, goal, action, navigation)) {
            var stopped = AgentNativePathBinding.before(navigation);
            if (stopped != null && stopped.path() == null) {
                action.beginFall(maid, navigation, stopped.writes(), now);
                return;
            }
        }
        if (!action.surfaceSwim() && !action.usesWalkTarget() && !action.owns(navigation)
                && fallObservationEligible(level, maid) && tryNativeRecovery(state, level, maid, goal, action, now)) return;
        double dx = maid.getX() - (target.getX() + 0.5D);
        double dz = maid.getZ() - (target.getZ() + 0.5D);
        double dy = maid.getY() - target.getY();
        if (!action.dropInProgress(now) && AgentNavigation.arrived(action.exactStand(), maid.blockPosition(), maid.onGround(),
                target, dx * dx + dz * dz, dy) && (!action.fluidEgress()
                || AgentFluidEgress.dry(level, maid)
                && AgentScoutObservation.isUsableStand(level, target))) {
            boolean awaitingGround = action.usesWalkTarget() && ordinaryEvidence
                    && !maid.onGround() && !maid.isInWater();
            if (!awaitingGround) {
                finishAction(state, action, AgentNavigation.Status.ARRIVED, "arrived", now, maid);
                return;
            }
            boolean stillOwnsRoute = action.usesWalkTarget()
                    ? emptyWalkTarget || action.ownsWalkTarget(maid) : action.owns(navigation);
            if (nativePriorityClear && stillOwnsRoute && now - action.segmentStart() <= AgentNavigation.TIMEOUT_TICKS) {
                return;
            }
        }
        if (action.usesWalkTarget()) {
            // 工作目标由原生 MoveToTargetSink 管理：相同目标的合法重算仍算自己，只有
            // 目标被其他行为改写或清空才视为被替换；精确台阶落地前的空记忆例外有界等待。
            if (!AgentNavigation.matchesWorkTarget(maid, target)) {
                if (action.waitForLanding(now, emptyWalkTarget, maid.blockPosition(), maid.onGround(),
                        maid.getDeltaMovement().y, AgentWorkWalk.workYieldActive(server, goal, maid),
                        action.landingSupportUnchanged(landingSupport))) {
                    return;
                }
                if (ordinaryEvidence && nativePriorityClear && AgentWorkWalk.workYieldActive(server, goal, maid)) {
                    action.recordPreviousHeight(now, emptyWalkTarget, navigation.getPath(), maid.blockPosition());
                } else {
                    action.recordPreviousHeight(now, false, navigation.getPath(), maid.blockPosition());
                }
                finishAction(state, action, AgentNavigation.Status.BLOCKED,
                        "navigation_replaced", now, maid);
                return;
            }
            if (ordinaryEvidence && nativePriorityClear && !navigation.isDone()
                    && trySupportEdgeRecovery(server, state, level, maid, goal, action, now)) return;
            if (ordinaryEvidence && nativePriorityClear && navigation.isDone()) recordTerminalHeight(action, now);
            if (ordinaryEvidence && nativePriorityClear && !navigation.isDone() && tryOrdinaryRecovery(server, state, level, maid, goal, action, now, false)) return;
            if (now - action.segmentStart() > AgentNavigation.TIMEOUT_TICKS) {
                if (ordinaryEvidence && nativePriorityClear) recordTerminalHeight(action, now);
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid);
            }
            return;
        }
        if (!action.owns(navigation)) {
            if (tryNativeRecovery(state, level, maid, goal, action, now)) return;
            finishAction(state, action, AgentNavigation.Status.BLOCKED,
                    "navigation_replaced", now, maid);
            return;
        }
        if (ordinaryEvidence && nativePriorityClear && !navigation.isDone()
                && trySupportEdgeRecovery(server, state, level, maid, goal, action, now)) return;
        if (ordinaryEvidence && nativePriorityClear && navigation.isDone()) recordTerminalHeight(action, now);
        if (ordinaryEvidence && nativePriorityClear && !navigation.isDone() && tryOrdinaryRecovery(server, state, level, maid, goal, action, now, false)) return;
        if (navigation.isDone()) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED,
                    "path_ended_before_target", now, maid);
            return;
        }
        if (now - action.segmentStart() > AgentNavigation.TIMEOUT_TICKS) {
            if (ordinaryEvidence && nativePriorityClear) recordTerminalHeight(action, now);
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid);
        }
    }

    private static boolean resumeCaveWaterLanding(MinecraftServer server, PerServer state, ServerLevel level,
                                                   EntityMaid maid, AgentGoal goal, AgentNavigation action,
                                                   AgentCaveRouteAction cave, long now) {
        BlockPos feet = maid.blockPosition().immutable();
        if (!AgentCaveRouteAction.nearLanding(maid.getX(), maid.getY(), maid.getZ(), action.target())
                || !AgentWorkWalk.workYieldActive(server, goal, maid)
                || maid.getAirSupply() <= 100 || !AgentSurfaceSwim.waterAtFeet(level, feet)
                || now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) return false;

        PathNavigation nav = maid.getNavigation();
        var before = AgentNativePathBinding.before(nav);
        if (!maid.onGround() && !maid.isInWater()) {
            if (!nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                    || before == null || before.path() != null && before.path() != cave.landingPath) return false;
            if (cave.landingStart < 0) cave.landingStart = now;
            return AgentCaveRouteAction.awaitingSurfaceFooting(now, cave.landingStart, false);
        }
        if (!surfacePlanClear(state, level, maid, goal, action, nav, before)) {
            // The old Brain path can outlive its WALK_TARGET briefly. Never clear a path here.
            if (before == null || before.path() == null || before.path() != cave.landingPath || !nav.isDone()) return false;
            return cave.waitingFor(action.actionId())
                    && AgentCaveRouteAction.awaitingSurfaceFooting(now, cave.landingStart, false);
        }
        AgentSurfaceSwim.Retry retry = action.nativeRetryState(now);
        if (retry != AgentSurfaceSwim.Retry.READY) return retry == AgentSurfaceSwim.Retry.COOLDOWN;
        boolean targetSafe = AgentScoutObservation.isUsableStand(level, action.target());
        action.nativeRecoveryAttempt(now, feet, targetSafe);
        List<BlockPos> shores = BlockPos.betweenClosedStream(feet.offset(-1, -1, -1), feet.offset(1, 1, 1))
                .map(BlockPos::immutable)
                .filter(pos -> AgentScoutObservation.isUsableStand(level, pos))
                .sorted(java.util.Comparator.comparingDouble((BlockPos pos) -> pos.distSqr(action.target())))
                .toList();
        String failure = "surface_no_reachable_shore";
        for (BlockPos shore : shores) {
            var route = AgentNavigation.createPath(maid, level, shore, true);
            if (!surfacePlanClear(state, level, maid, goal, action, nav, before)) {
                failure = "native_activity_in_progress";
                break;
            }
            if (!route.ok() || !surfaceRouteValid(level, maid, route.path(), shore, false, feet)) continue;
            if (!surfaceInstall(state, level, maid, goal, action, nav, before, route.path(), shore, false, feet, null)) {
                failure = "surface_install_failed";
                break;
            }
            action.useRecoveredSurfaceSwim();
            action.surfaceExit(shore);
            action.nativeRecoveryResult("surface_landing_recovered", targetSafe);
            return true;
        }
        action.nativeRecoveryResult(failure, targetSafe);
        if ("surface_no_reachable_shore".equals(failure)
                && action.nativeRetryState(now) == AgentSurfaceSwim.Retry.COOLDOWN) return true;
        finishAction(state, action, AgentNavigation.Status.BLOCKED, failure, now, maid, true, true);
        return true;
    }

    private static boolean observeCaveLandingOffset(PerServer state, ServerLevel level, EntityMaid maid,
                                                   AgentNavigation action, AgentCaveRouteAction cave,
                                                   AgentCaveRoute route, boolean emptyWalkTarget, long now) {
        BlockPos target = action.target();
        if (!AgentCaveRouteAction.nearLanding(maid.getX(), maid.getY(), maid.getZ(), target)
                || (!emptyWalkTarget && !action.ownsWalkTarget(maid))) return false;
        Path path = maid.getNavigation().getPath();
        if (path != null && (cave.waitingFor(action.actionId())
                ? path != cave.landingPath : !target.equals(path.getTarget()))) return false;
        if (!maid.onGround() && maid.getDeltaMovement().y < 0) cave.observedDescent = true;
        if (!cave.observedDescent || !emptyWalkTarget && !maid.getNavigation().isDone()) return false;
        if (cave.landingStart < 0) {
            cave.landingStart = now;
            cave.landingPath = path;
        }
        if (maid.hurtTime > 0 || now < cave.landingStart || now - cave.landingStart >= 24L
                || now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
            String reason = maid.hurtTime > 0 ? "cave_landing_hurt" : "cave_landing_timeout";
            recordCaveLanding(action, maid.blockPosition(), now - cave.landingStart, reason);
            finishAction(state, action, AgentNavigation.Status.BLOCKED, reason, now, maid, false, true);
            return true;
        }
        if (!maid.onGround()) return true;
        BlockPos feet = maid.blockPosition();
        if (target.equals(feet)) return false;
        var before = AgentNativePathBinding.before(maid.getNavigation());
        Path brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
        if (!emptyWalkTarget || before == null || before.path() != null || brainPath != null
                || !AgentWorkWalk.highPriorityAllowsYield(maid)) {
            if (emptyWalkTarget && (before == null || before.path() != cave.landingPath
                    || brainPath != null && brainPath != cave.landingPath)) {
                recordCaveLanding(action, feet, now - cave.landingStart, "cave_navigation_contended");
                finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_navigation_contended", now, maid, false, true);
            }
            return true;
        }
        if (cave.landingIdle == null) cave.landingIdle = before;
        if (before.writes() != cave.landingIdle.writes()) {
            recordCaveLanding(action, feet, now - cave.landingStart, "cave_navigation_contended");
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_navigation_contended", now, maid, false, true);
            return true;
        }
        if (!cave.stableLanding(maid.position(), now)) return true;
        if (!AgentScoutObservation.isUsableStand(level, feet)) {
            recoverSurfaceFooting(state, level, maid, cave, now, true);
            return true;
        }
        if (!safeLandingReturn(level, maid, route)) {
            recordCaveLanding(action, feet, now - cave.landingStart, "cave_return_unreachable");
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "cave_return_unreachable", now, maid, false, true);
            return true;
        }
        recordCaveLanding(action, feet, now - cave.landingStart, "cave_landing_offset");
        finishAction(state, action, AgentNavigation.Status.LANDED, "cave_landing_offset", now, maid, false);
        return true;
    }

    private static boolean safeLandingReturn(ServerLevel level, EntityMaid maid, AgentCaveRoute route) {
        if (route.phase() == AgentCaveRoute.Phase.SEARCHING) return true;
        BlockPos from = route.route().get(route.route().size() - 1);
        if (!AgentScoutObservation.isUsableStand(level, from)) return false;
        if (from.equals(maid.blockPosition())) return true;
        Path path = new AgentScoutRoutes(level, maid, true).query(from);
        return AgentScoutObservation.endsAt(path, from) && AgentScoutRoutes.safeSurfacePath(level, path);
    }

    private static void recordCaveLanding(AgentNavigation action, BlockPos feet, long elapsed, String result) {
        action.recordRecovery("{\"expected\":" + AgentNavigation.positionJson(action.target())
                + ",\"feet\":" + AgentNavigation.positionJson(feet) + ",\"elapsed_ticks\":" + Math.max(0, elapsed)
                + ",\"result\":\"" + result + "\"}", null, false);
    }

    private static void recordTerminalHeight(AgentNavigation action, long now) {
        if (action.terminalHeightDifference(now)) {
            action.recordHeightFact(action.evidenceFeet(), action.evidenceNextNode(), false);
        }
    }

    private static boolean trySupportEdgeRecovery(MinecraftServer server, PerServer state, ServerLevel level,
                                                  EntityMaid maid, AgentGoal goal, AgentNavigation action, long now) {
        if (!action.supportEdgeReady(now, maid.getX(), maid.getZ())) return false;
        var diagnosis = AgentNavigationRecovery.diagnoseOrdinary(level, action.evidenceFeet(), action.evidenceNextNode());
        if (diagnosis == null || !"missing_support".equals(diagnosis.category())) return false;
        if (!action.recoveryAttempted()
                && tryOrdinaryRecovery(server, state, level, maid, goal, action, now, true)) return true;
        maid.setDeltaMovement(0.0D, maid.getDeltaMovement().y, 0.0D);
        finishAction(state, action, AgentNavigation.Status.BLOCKED, "route_support_missing", now, maid);
        return true;
    }

    private static boolean tryOrdinaryRecovery(MinecraftServer server, PerServer state, ServerLevel level,
                                               EntityMaid maid, AgentGoal goal, AgentNavigation action, long now,
                                               boolean supportEdge) {
        if (!supportEdge && !action.recoveryReady(now)) return false;
        BlockPos from = action.evidenceFeet(), next = action.evidenceNextNode();
        AgentNavigationRecovery.Diagnosis diagnosis = AgentNavigationRecovery.diagnoseOrdinary(level, from, next);
        String category = diagnosis == null
                ? (Math.abs((long) from.getY() - next.getY()) > 1 ? "height_difference" : "no_valid_edge")
                : diagnosis.category();
        BlockPos obstacle = diagnosis == null ? null : diagnosis.obstacle();
        boolean visible = obstacle != null && AgentNavigation.isChunkLoaded(level, obstacle)
                && maid.getEyePosition().distanceToSqr(obstacle.getCenter())
                <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                && AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), obstacle);
        if (obstacle != null && !visible) category = "no_candidate";
        boolean attempted = visible;
        AgentNavigationRecovery.Execution result;
        if (!visible) {
            result = new AgentNavigationRecovery.Execution(false, "no_candidate", null);
        } else if (!action.target().equals(next) && (!AgentNavigation.isChunkLoaded(level, action.target())
                || !AgentScoutObservation.isUsableStand(level, action.target()))) {
            result = new AgentNavigationRecovery.Execution(false, "recovery_revalidation_failed", null);
        } else {
            result = AgentNavigationRecovery.executeOrdinary(level, maid, goal, diagnosis);
        }
        String fact = "{\"feet\":" + AgentNavigation.positionJson(from)
                + ",\"next_node\":" + AgentNavigation.positionJson(next)
                + ",\"category\":\"" + AgentGoalJson.escape(category) + "\",\"block\":"
                + AgentNavigation.positionJson(visible ? obstacle : null)
                + ",\"result\":\"" + AgentGoalJson.escape(result.reason()) + "\",\"edit_receipt\":"
                + (result.json() == null ? "null" : result.json()) + "}";
        action.recordRecovery(fact, result.ok() ? next : null, attempted);
        if (!result.ok()) return false;
        // Revalidate the actual stand and original destination before touching our navigation.
        if (!maid.onGround() || !maid.blockPosition().equals(from)
                || !AgentScoutObservation.isUsableStand(level, next)
                || !AgentNavigation.isChunkLoaded(level, action.target())
                || !AgentScoutObservation.isUsableStand(level, action.target())) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "recovery_revalidation_failed", now, maid);
            return true;
        }
        boolean walk = action.usesWalkTarget();
        maid.getNavigation().stop();
        AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, action.target(), false);
        if (!route.ok()) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, route.failureReason(), now, maid);
            return true;
        }
        PathNavigation recoveryNavigation = maid.getNavigation();
        var before = AgentNativePathBinding.before(recoveryNavigation);
        boolean started = recoveryNavigation.moveTo(route.path(), NAVIGATION_SPEED);
        Path actual = maid.getNavigation().getPath();
        if (!started || actual == null) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "navigation_failed", now, maid);
            return true;
        }
        if (!walk) {
            action.attachPath(actual);
            if (goal.caveRoute() == null) {
                action.bindNativePath(AgentNativePathBinding.installed(maid, level, recoveryNavigation, route.path(), before, started));
            }
        }
        action.startRetry(now);
        AgentProspectStairs batch = state.prospectStairs.get(maid.getUUID());
        if (batch == null || !batch.owns(action)) {
            AgentDecisionLoop.onNavigationRetryStarted(server, maid.getUUID(), action.goalId(), now);
        }
        return true;
    }

    static String invalidReasonForTick(AgentGoal goal, EntityMaid maid,
                                       MinecraftServer server, long now) {
        return invalidReasonForTick(goal, maid, server, now, false);
    }

    static String invalidReasonForTick(AgentGoal goal, EntityMaid maid,
                                      MinecraftServer server, long now, boolean locationRecall) {
        return invalidReasonForTick(goal, maid, server, now, locationRecall, false);
    }

    private static String invalidReasonForTick(AgentGoal goal, EntityMaid maid,
                                               MinecraftServer server, long now, boolean locationRecall,
                                               boolean privateRecall) {
        String invalid = lifecycleInvalidReason(goal, maid, server, now, locationRecall);
        if (invalid != null) return invalid;
        return !privateRecall && isPaused(server, goal.maidUuid(), goal.id()) ? "goal_paused" : null;
    }

    private static String lifecycleInvalidReason(AgentGoal goal, EntityMaid maid,
                                                  MinecraftServer server, long now, boolean locationRecall) {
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
        if (isTeamGoal(goal) && (owner.isSpectator() || owner.level() != maid.level()
                || !AgentAutonomousWork.ownsTask(maid, goal)
                || !locationRecall && !GroupTeamDelegation.permits(server, goal.id(), maid.getUUID()))) {
            return "team_authorization_unavailable";
        }
        long age = now - goal.createdGameTime();
        if (expired(server, goal, age)) {
            return "goal_expired";
        }
        return null;
    }

    /** Recover only a synchronously attributed change of the direct installation. */
    private static boolean handleOrdinaryExternalControl(PerServer state, ServerLevel level, EntityMaid maid,
                                                          AgentGoal goal, AgentNavigation action, long now) {
        PathNavigation nav = maid.getNavigation();
        var current = AgentNativePathBinding.before(nav);
        var binding = action.nativeBinding();
        boolean priority = nativePriorityClear(maid) && nativeRecoveryContextClear(state, level, maid, goal, action, nav);
        boolean owned = current != null && binding != null && binding.maid() == maid && binding.level() == level
                && binding.navigation() == nav && binding.path() == action.path()
                && current.path() == binding.path() && current.writes() == binding.writes();
        boolean nativeChange = verifiedNativePathChange(state, action, maid) != null;
        boolean externalPath = current != null && current.path() != null && !nav.isDone() && !owned && !nativeChange;
        if (!action.yieldingExternal() && !externalPath && priority) return false;
        action.yieldExternal();
        if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "timeout", now, maid, true, true);
            return true;
        }
        if (!priority || current == null || externalPath) return true;
        if (owned || nativeChange) { action.resumedExternal(); return false; }
        BlockPos arrivalTarget = action.target();
        double arrivalX = maid.getX() - (arrivalTarget.getX() + 0.5D);
        double arrivalZ = maid.getZ() - (arrivalTarget.getZ() + 0.5D);
        boolean arrived = action.surfaceSwim()
                ? AgentNavigation.landed(maid.onGround(), maid.isInWater(), maid.blockPosition(), arrivalTarget,
                AgentNavigation.isChunkLoaded(level, arrivalTarget) && AgentScoutObservation.isUsableStand(level, arrivalTarget))
                : AgentNavigation.arrived(action.exactStand(), maid.blockPosition(), maid.onGround(), arrivalTarget,
                arrivalX * arrivalX + arrivalZ * arrivalZ, maid.getY() - arrivalTarget.getY());
        if (!action.dropInProgress(now) && arrived) {
            finishAction(state, action, AgentNavigation.Status.ARRIVED, "arrived", now, maid, true, true);
            return true;
        }
        if (current.path() != null && !nav.isDone()) return true;
        var retry = action.nativeRetryState(now);
        if (retry == AgentSurfaceSwim.Retry.COOLDOWN) return true;
        if (retry == AgentSurfaceSwim.Retry.EXHAUSTED) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_recovery_exhausted", now, maid, true, true);
            return true;
        }
        BlockPos feet = maid.blockPosition();
        BlockPos recoveryTarget = action.surfaceSwim() ? action.surfaceSegmentTarget() : action.target();
        boolean safe = AgentNavigation.isChunkLoaded(level, feet)
                && (action.surfaceSwim() ? AgentSurfaceSwim.safeBody(level, feet) : AgentScoutObservation.isUsableStand(level, feet))
                && AgentScoutObservation.isUsableStand(level, recoveryTarget)
                && AgentScoutObservation.isUsableStand(level, action.target()) && maid.getAirSupply() > 100;
        if (!safe) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_recovery_unsafe_route", now, maid, true, true);
            return true;
        }
        action.nativeRecoveryAttempt(now, feet, true);
        String failure = installNativeRecovery(state, level, maid, goal, action, nav, current, feet,
                recoveryTarget, true, true);
        if ("native_recovery_external_replacement".equals(failure)) return true;
        if (failure != null) {
            finishAction(state, action, AgentNavigation.Status.BLOCKED, failure, now, maid, true, true);
            return true;
        }
        action.resumedExternal();
        return true;
    }

    private static boolean tryNativeRecovery(PerServer state, ServerLevel level, EntityMaid maid,
                                             AgentGoal goal, AgentNavigation action, long now) {
        if (goal.caveRoute() != null || action.nativeBinding() == null) return false;
        var evidence = verifiedNativePathChange(state, action, maid);
        if (evidence == null) return false;
        BlockPos feet = maid.blockPosition().immutable();
        BlockPos target = action.surfaceSwim() ? action.surfaceSegmentTarget() : action.target();
        action.recordNativePathChange(evidence, feet);
        PathNavigation observedNav = maid.getNavigation();
        if (!action.surfaceSwim() && !action.fluidEgress() && !action.usesWalkTarget()
                && now - action.startGameTime() <= AgentNavigation.TIMEOUT_TICKS
                && nativePriorityClear(maid) && maid.getAirSupply() > 100
                && fallObservationEligible(level, maid)
                && fallPathUnsuitable(level, evidence.newPath())
                && nativeRecoveryContextClear(state, level, maid, goal, action, observedNav)
                && verifiedNativePathChange(state, action, maid) == evidence) {
            if (evidence.newPath() != null) observedNav.stop();
            var stopped = AgentNativePathBinding.before(observedNav);
            if (stopped != null && stopped.path() == null
                    && stopped.writes() == evidence.writesBefore() + (evidence.newPath() == null ? 0 : 1)
                    && nativeRecoveryContextClear(state, level, maid, goal, action, observedNav)) {
                action.beginFall(maid, observedNav, stopped.writes(), now);
                return true;
            }
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_recovery_external_replacement", now, maid, true, true);
            return true;
        }
        boolean targetSafe = AgentScoutObservation.isUsableStand(level, target);
        AgentSurfaceSwim.Retry retry = action.nativeRetryState(now);
        String failure = null;
        if (retry != AgentSurfaceSwim.Retry.READY) failure = "native_recovery_" + retry.name().toLowerCase(java.util.Locale.ROOT);
        else if (now - action.startGameTime() > AgentNavigation.TIMEOUT_TICKS) failure = "timeout";
        else if (!targetSafe) failure = "native_recovery_unsafe_target";
        else if (!AgentNavigation.isChunkLoaded(level, feet)) failure = "maid_chunk_unloaded";
        else if (action.surfaceSwim() && (maid.getAirSupply() <= 100 || !AgentSurfaceSwim.safeBody(level, feet)))
            failure = "native_recovery_unsafe_body";
        if (failure != null) {
            action.nativeRecoveryResult(failure, targetSafe);
            if (evidence.newPath() != null && verifiedNativePathChange(state, action, maid) == evidence)
                maid.getNavigation().stop();
            finishAction(state, action, AgentNavigation.Status.BLOCKED, failure, now, maid, true, true);
            return true;
        }
        action.nativeRecoveryAttempt(now, feet, targetSafe);
        PathNavigation nav = maid.getNavigation();
        // Recheck immediately before the only permitted clear; null evidence needs no stop.
        if (verifiedNativePathChange(state, action, maid) != evidence) {
            failure = "native_recovery_external_replacement";
        } else {
            if (evidence.newPath() != null) nav.stop();
            var beforePlan = AgentNativePathBinding.before(nav);
            if (beforePlan == null || nav.getPath() != null || maid.getNavigation() != nav) {
                failure = "native_recovery_external_replacement";
            } else {
                failure = installNativeRecovery(state, level, maid, goal, action, nav, beforePlan,
                        feet, target, targetSafe, false);
                if (failure == null) return true;
            }
        }
        action.nativeRecoveryResult(failure, AgentScoutObservation.isUsableStand(level, target));
        finishAction(state, action, AgentNavigation.Status.BLOCKED, failure, now, maid, true, true);
        return true;
    }

    private static String installNativeRecovery(PerServer state, ServerLevel level, EntityMaid maid,
                                                AgentGoal goal, AgentNavigation action, PathNavigation nav,
                                                AgentNativePathBinding.Before beforePlan, BlockPos feet,
                                                BlockPos target, boolean targetSafe, boolean external) {
        String failure = null;
        AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, target, action.surfaceSwim() || action.exactStand());
        Path candidate = route.path();
        boolean ordinary = !action.surfaceSwim() && !action.fluidEgress() && !action.usesWalkTarget();
        if (route.ok() && ordinary) {
            AgentSurfaceSwim.Result checked = AgentSurfaceSwim.inspect(level, candidate, target);
            if (AgentSurfaceSwim.retryExact(checked, candidate, target, action.exactStand())) {
                route = AgentNavigation.createPath(maid, level, target, true);
                candidate = route.path();
            }
        }
        var afterPlan = AgentNativePathBinding.before(nav);
        if (maid.getNavigation() != nav || afterPlan == null || afterPlan.path() != beforePlan.path()
                || afterPlan.writes() != beforePlan.writes()
                || maid.getBrain().getMemory(MemoryModuleType.PATH).isPresent()
                || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || !AgentWorkWalk.highPriorityAllowsYield(maid) || maid.isUnderWater()
                || maid.getSwimManager().isGoingToBreath()
                || external && (!nativePriorityClear(maid)
                || !nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                || afterPlan.path() != null && !nav.isDone())) {
            failure = "native_recovery_external_replacement";
        } else if (!route.ok()) {
            failure = route.failureReason();
        } else if (action.surfaceSwim() || ordinary) {
            failure = nativeRecoveryPathFailure(level, maid, action, candidate, feet, target, ordinary);
        } else if (!AgentScoutRoutes.safeSurfacePath(level, candidate)) {
            failure = "native_recovery_unsafe_route";
        }
        if (failure == null) {
            boolean started = nav.moveTo(candidate, NAVIGATION_SPEED);
            var afterInstall = AgentNativePathBinding.before(nav);
            boolean clear = nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                    && (!external || nativePriorityClear(maid));
            var installation = afterInstall == null ? AgentNativePathBinding.Installation.EXTERNAL
                    : AgentNativePathBinding.classifyInstallation(afterPlan.path(), afterPlan.writes(), candidate,
                    afterInstall.path(), afterInstall.writes(), started, clear);
            if (installation == AgentNativePathBinding.Installation.EXTERNAL) {
                failure = "native_recovery_external_replacement";
            } else if (installation == AgentNativePathBinding.Installation.FAILED) {
                failure = "native_recovery_install_failed";
            } else {
                Path actual = afterInstall.path();
                if (action.surfaceSwim() || ordinary) {
                    failure = nativeRecoveryPathFailure(level, maid, action, actual, feet, target, ordinary);
                } else if (!AgentScoutRoutes.safeSurfacePath(level, actual)) {
                    failure = "native_recovery_unsafe_route";
                }
                if (failure == null) {
                    if ((ordinary || action.surfaceDryContinuation())
                            && AgentSurfaceSwim.inspect(level, actual, target).water())
                        action.useRecoveredSurfaceSwim();
                    action.attachPath(actual);
                    action.bindNativePath(AgentNativePathBinding.installed(maid, level, nav, actual, afterPlan, true));
                    action.nativeRecoveryResult("installed", targetSafe);
                    return null;
                }
            }
            if (installation != AgentNativePathBinding.Installation.EXTERNAL && afterInstall != null) {
                var current = AgentNativePathBinding.before(nav);
                if (current != null && AgentNativePathBinding.canClearInstallation(afterInstall.path(), current.path(),
                        afterInstall.writes(), current.writes(), nativeRecoveryContextClear(state, level, maid, goal, action, nav)))
                    nav.stop();
            }
        }
        return failure;
    }

    private static String nativeRecoveryPathFailure(ServerLevel level, EntityMaid maid, AgentNavigation action,
                                                    Path path, BlockPos feet, BlockPos target, boolean ordinary) {
        AgentSurfaceSwim.Result checked = AgentSurfaceSwim.inspect(level, path, target);
        if (checked.failure() != null) return checked.failure();
        if (ordinary && !checked.water())
            return (action.villageReturn() ? AgentScoutRoutes.villageReturnLimit(level, maid, path) == path.getNodeCount()
                    : AgentScoutRoutes.safeSurfacePath(level, path)) ? null : "native_recovery_unsafe_route";
        if (!path.canReach() || !AgentScoutObservation.endsAt(path, target)) return "surface_path_target_unreachable";
        if (action.surfaceDryContinuation() && !checked.water())
            return AgentScoutRoutes.safeSurfacePath(level, path) ? null : "surface_exit_unsafe";
        if (maid.getAirSupply() <= 100 || !AgentSurfaceSwim.safeBody(level, feet)) return "native_recovery_unsafe_body";
        BlockPos exit = AgentSurfaceSwim.waterExit(level, path, feet);
        return exit != null && AgentSurfaceSwim.visibleExit(level, maid.getEyePosition(), exit)
                ? null : "surface_exit_unsafe";
    }

    private static boolean fallObservationEligible(ServerLevel level, EntityMaid maid) {
        return maid.getDeltaMovement().y <= 0 && AgentFluidEgress.touching(level, maid) == null
                && AgentFallSupport.unsupported(level, maid);
    }

    private static boolean fallPathUnsuitable(ServerLevel level, Path path) {
        return path == null || path.isDone()
                || !AgentScoutObservation.isUsableStand(level, path.getNextNode().asBlockPos());
    }

    private static void resumeAfterVerticalRecovery(PerServer state, ServerLevel level, EntityMaid maid,
                                                     AgentGoal goal, AgentNavigation action, PathNavigation nav, long now) {
        BlockPos target = action.target();
        double dx = maid.getX() - (target.getX() + 0.5D), dz = maid.getZ() - (target.getZ() + 0.5D);
        if (AgentNavigation.arrived(action.exactStand(), maid.blockPosition(), maid.onGround(), target,
                dx * dx + dz * dz, maid.getY() - target.getY())) {
            finishAction(state, action, AgentNavigation.Status.ARRIVED, "arrived", now, maid, true, true);
            return;
        }
        var before = AgentNativePathBinding.before(nav);
        var route = AgentNavigation.createPath(maid, level, target, true);
        if (!route.ok() || !surfaceInstall(state, level, maid, goal, action, nav, before, route.path(), target, true, null, null))
            finishAction(state, action, AgentNavigation.Status.BLOCKED, "native_recovery_unsafe_route", now, maid, true, true);
    }

    private static String startFallEgress(PerServer state, ServerLevel level, EntityMaid maid,
                                           AgentGoal goal, AgentNavigation action, PathNavigation nav, long now) {
        var fluid = AgentFluidEgress.touching(level, maid);
        BlockPos feet = maid.blockPosition().immutable();
        var before = AgentNativePathBinding.before(nav);
        if (fluid == null || before == null || before.path() != null) return "native_activity_in_progress";
        java.util.List<BlockPos> shores = new java.util.ArrayList<>();
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) for (int y = -1; y <= 1; y++) {
            BlockPos shore = feet.offset(x, y, z);
            if (level.isInWorldBounds(shore) && level.getWorldBorder().isWithinBounds(shore)
                    && AgentNavigation.isChunkLoaded(level, shore)
                    && AgentFluidEgress.eligible(feet, shore, fluid, AgentScoutObservation.isUsableStand(level, shore))) shores.add(shore);
        }
        shores.sort(java.util.Comparator.comparingDouble((BlockPos p) -> p.distSqr(action.target()))
                .thenComparingInt(BlockPos::getY).thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ));
        for (BlockPos shore : shores) {
            var route = AgentNavigation.createPath(maid, level, shore, true);
            var afterPlan = AgentNativePathBinding.before(nav);
            if (afterPlan == null || afterPlan.path() != null || afterPlan.writes() != before.writes()
                    || !nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                    || !nativePriorityClear(maid) || maid.getAirSupply() <= 100) return "native_activity_in_progress";
            if (!route.ok() || !AgentFluidEgress.inspect(level, route.path(), feet, shore, fluid)) continue;
            boolean started = nav.moveTo(route.path(), NAVIGATION_SPEED);
            var after = AgentNativePathBinding.before(nav);
            boolean clear = nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                    && nativePriorityClear(maid) && maid.getAirSupply() > 100;
            var installation = after == null ? AgentNativePathBinding.Installation.EXTERNAL
                    : AgentNativePathBinding.classifyInstallation(before.path(), before.writes(), route.path(),
                    after.path(), after.writes(), started, clear);
            var binding = installation == AgentNativePathBinding.Installation.OWNED
                    ? AgentNativePathBinding.installed(maid, level, nav, route.path(), before, started) : null;
            if (binding != null && AgentFluidEgress.inspect(level, after.path(), feet, shore, fluid)
                    && nativeRecoveryContextClear(state, level, maid, goal, action, nav)) {
                action.attachPath(after.path()); action.bindNativePath(binding);
                action.useFluidEgress(feet, shore, fluid, now);
                return null;
            }
            if (installation == AgentNativePathBinding.Installation.OWNED && after != null) {
                var current = AgentNativePathBinding.before(nav);
                if (current != null && AgentNativePathBinding.canClearInstallation(after.path(), current.path(),
                        after.writes(), current.writes(), nativeRecoveryContextClear(state, level, maid, goal, action, nav))) nav.stop();
            }
            return installation == AgentNativePathBinding.Installation.EXTERNAL
                    ? "native_activity_in_progress" : "fluid_egress_unsafe_path";
        }
        return "fluid_egress_no_reachable_shore";
    }

    private static boolean surfaceStopOwned(PerServer state, ServerLevel level, EntityMaid maid,
                                            AgentGoal goal, AgentNavigation action, PathNavigation nav) {
        var binding = action.nativeBinding();
        var current = AgentNativePathBinding.before(nav);
        if (!nativeRecoveryContextClear(state, level, maid, goal, action, nav) || binding == null || current == null
                || binding.maid() != maid || binding.level() != level || binding.navigation() != nav
                || binding.path() != action.path() || current.path() != binding.path() || current.writes() != binding.writes()) return false;
        if (current.path() != null) nav.stop();
        return true;
    }

    private static boolean surfacePlanClear(PerServer state, ServerLevel level, EntityMaid maid, AgentGoal goal,
                                            AgentNavigation action, PathNavigation nav, AgentNativePathBinding.Before before) {
        var after = AgentNativePathBinding.before(nav);
        return before != null && before.path() == null && after != null && after.path() == before.path()
                && after.writes() == before.writes() && nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                && maid.getAirSupply() > 100 && AgentSurfaceSwim.safeBody(level, maid.blockPosition());
    }

    private static boolean surfaceRouteValid(ServerLevel level, EntityMaid maid, Path path, BlockPos target,
                                             boolean dry, BlockPos feet) {
        if (path == null || !path.canReach() || !AgentScoutObservation.endsAt(path, target)
                || !AgentScoutObservation.isUsableStand(level, target)) return false;
        if (dry) return AgentScoutRoutes.safeSurfacePath(level, path);
        var checked = AgentSurfaceSwim.inspect(level, path, target);
        BlockPos exit = AgentSurfaceSwim.waterExit(level, path, feet);
        // The navigator can omit the start node on a one-step exit onto dry ground.
        return checked.failure() == null && exit != null
                && (checked.water() || target.equals(exit) && AgentSurfaceSwim.waterAtFeet(level, feet)
                && AgentScoutRoutes.safeSurfacePath(level, path))
                && AgentSurfaceSwim.visibleExit(level, maid.getEyePosition(), exit);
    }

    private static boolean surfaceInstall(PerServer state, ServerLevel level, EntityMaid maid, AgentGoal goal,
                                          AgentNavigation action, PathNavigation nav, AgentNativePathBinding.Before before,
                                          Path candidate, BlockPos target, boolean dry, BlockPos feet, net.minecraft.world.phys.Vec3 flow) {
        if (!surfacePlanClear(state, level, maid, goal, action, nav, before)
                || !surfaceRouteValid(level, maid, candidate, target, dry, feet)) return false;
        boolean started = nav.moveTo(candidate, NAVIGATION_SPEED);
        var after = AgentNativePathBinding.before(nav);
        boolean clear = nativeRecoveryContextClear(state, level, maid, goal, action, nav)
                && maid.getAirSupply() > 100 && AgentSurfaceSwim.safeBody(level, maid.blockPosition());
        var installation = after == null ? AgentNativePathBinding.Installation.EXTERNAL
                : AgentNativePathBinding.classifyInstallation(before.path(), before.writes(), candidate,
                after.path(), after.writes(), started, clear);
        var binding = installation == AgentNativePathBinding.Installation.OWNED
                ? AgentNativePathBinding.installed(maid, level, nav, candidate, before, started) : null;
        if (binding != null && surfaceRouteValid(level, maid, after.path(), target, dry, feet)
                && (flow == null || target.equals(AgentSurfaceSwim.waterExit(level, after.path(), feet))
                && AgentSurfaceSwim.downstreamPath(level, after.path(), feet, flow.x, flow.z))
                && nativeRecoveryContextClear(state, level, maid, goal, action, nav)) {
            action.attachPath(candidate);
            action.bindNativePath(binding);
            return true;
        }
        if (installation == AgentNativePathBinding.Installation.OWNED && after != null) {
            var current = AgentNativePathBinding.before(nav);
            if (current != null && AgentNativePathBinding.canClearInstallation(after.path(), current.path(),
                    after.writes(), current.writes(), nativeRecoveryContextClear(state, level, maid, goal, action, nav))) nav.stop();
        }
        return false;
    }

    private static boolean nativePriorityClear(EntityMaid maid) {
        return !maid.isHomeModeEnable() && !maid.isOrderedToSit()
                && !maid.isPassenger() && !maid.isSleeping() && !maid.isUnderWater()
                && !maid.getSwimManager().isGoingToBreath()
                && (maid.getTarget() == null || !maid.getTarget().isAlive());
    }

    private static boolean nativeRecoveryContextClear(PerServer state, ServerLevel level, EntityMaid maid,
                                                      AgentGoal goal, AgentNavigation action, PathNavigation nav) {
        return maid.level() == level && maid.getNavigation() == nav
                && state.goals.get(action.maidUuid()) == goal
                && AgentNavigation.currentGeneration(action, state.actions.get(action.maidUuid()), action.goalId(), goal.id())
                && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()
                && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                && AgentWorkWalk.highPriorityAllowsYield(maid) && !maid.isUnderWater()
                && !maid.getSwimManager().isGoingToBreath();
    }

    /** Read-only identity and external-activity check, shared with subsequent recovery work. */
    private static NativePathObservation.Evidence<Path> verifiedNativePathChange(PerServer state,
                                                                                 AgentNavigation action, EntityMaid maid) {
        AgentNativePathBinding binding = action.nativeBinding();
        if (binding == null || maid == null || !(maid.level() instanceof ServerLevel level)) return null;
        PathNavigation navigation = maid.getNavigation();
        if (!(navigation instanceof NativePathObservationAccess access)) return null;
        AgentGoal goal = state.goals.get(action.maidUuid());
        boolean current = goal != null && AgentNavigation.currentGeneration(action, state.actions.get(action.maidUuid()),
                action.goalId(), goal.id());
        boolean clear = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()
                && AgentWorkWalk.highPriorityAllowsYield(maid) && !maid.isUnderWater()
                && !maid.getSwimManager().isGoingToBreath();
        var evidence = access.huhutalk$currentPathObservation();
        return AgentNativePathBinding.matches(binding.maid(), maid, binding.level(), level,
                binding.navigation(), navigation, binding.path(), action.path(), navigation.getPath(),
                binding.writes(), evidence, current, clear) ? evidence : null;
    }

    /** 结束一个仍处于活动表中的动作，写最近 terminal summary，并只停止自己拥有的路径。 */
    private static void finishAction(PerServer state, AgentNavigation action, AgentNavigation.Status status,
                                     String reason, long now, EntityMaid maid) {
        finishAction(state, action, status, reason, now, maid, true);
    }

    private static void finishAction(PerServer state, AgentNavigation action, AgentNavigation.Status status,
                                     String reason, long now, EntityMaid maid, boolean publishOutcome) {
        finishAction(state, action, status, reason, now, maid, publishOutcome, false);
    }

    private static void finishAction(PerServer state, AgentNavigation action, AgentNavigation.Status status,
                                     String reason, long now, EntityMaid maid, boolean publishOutcome,
                                     boolean preserveNavigation) {
        if (action != null && status == AgentNavigation.Status.BLOCKED && "navigation_replaced".equals(reason)) {
            var evidence = verifiedNativePathChange(state, action, maid);
            if (evidence != null) action.recordNativePathChange(evidence, maid.blockPosition().immutable());
        }
        if (action == null || !state.actions.remove(action.maidUuid(), action)) {
            return;
        }
        preserveNavigation = preserveNavigation || action.yieldingExternal();
        var terminalBinding = action.nativeBinding();
        action.captureSurfaceTerminal(maid);
        action.finish(status, reason, now);
        AgentGoal active = state.goals.get(action.maidUuid());
        boolean currentGoal = active != null && active.id().equals(action.goalId());
        AgentReachInteract reach = state.reachActions.get(action.maidUuid());
        boolean internalReachSegment = reach != null && reach.ownsNavigation(action);
        if (currentGoal && maid != null && !action.privateRecall()) {
            if (status == AgentNavigation.Status.ARRIVED) {
                BlockPos feet = maid.blockPosition();
                rememberArrival(state, active, maid, feet);
                if (maid.level() instanceof ServerLevel level) {
                    if (!active.status().terminal() && active.dimension().equals(level.dimension())
                            && action.target().equals(feet) && maid.onGround() && !maid.isInWater()
                            && AgentScoutObservation.isUsableStand(level, feet)) {
                        AgentProspectStair.State stair = active.prospectStair();
                        AgentProspectStair.State confirmed = stair.confirmLanding(feet);
                        if (confirmed != stair) {
                            active = active.withProspectStair(confirmed);
                            state.goals.put(maid.getUUID(), active);
                            persist(level.getServer(), active);
                        }
                    }
                    AgentDecisionLoop.scoutArrived(level.getServer(), maid.getUUID(), active.id(),
                            action.actionId(), level.dimension().location().toString(), feet);
                    if (publishOutcome && !active.status().terminal() && active.origin() != null
                            && active.origin().position() != null && active.origin().dimension().equals(level.dimension())
                            && active.dimension().equals(level.dimension()) && action.dimension().equals(level.dimension())) {
                        SpaceService.onAgentArrival(level, maid.getUUID(), active.ownerUuid(), active.stableId(),
                                active.id(), AgentScoutObservation.horizontalDistanceSquared(feet, active.origin().position()));
                    }
                }
            } else if (status == AgentNavigation.Status.BLOCKED) {
                rememberNavigationFailure(state, active, maid, action.target(), reason, now);
            }
        }
        // 迟到动作仍结束自己的路径与动作记录，但不覆盖当前代次的最近终态展示。
        if (active == null || currentGoal) {
            state.terminals.put(action.maidUuid(), action);
        }
        // 只有动作仍属于当前活动目标时才产生可消费回执；临时不可用等路径明确不发布
        // 旧回执，恢复前不会被下一次续跑重放。
        AgentProspectStairs descent = state.prospectStairs.get(action.maidUuid());
        if (publishOutcome && currentGoal && !action.privateRecall() && !internalReachSegment
                && (descent == null || !descent.owns(action))) {
            state.outcomes.add(action.outcome());
        }
        var terminalSnapshot = maid == null ? null : AgentNativePathBinding.before(maid.getNavigation());
        var cavePhase = active == null || active.caveRoute() == null ? null : active.caveRoute().phase();
        if (!preserveNavigation && maid != null && !"cave_navigation_contended".equals(reason)
                && terminalBinding != null && terminalBinding.maid() == maid && terminalBinding.level() == maid.level()
                && terminalBinding.navigation() == maid.getNavigation() && terminalBinding.path() == action.path()
                && terminalSnapshot != null && AgentNativePathBinding.canClearInstallation(
                        terminalBinding.path(), terminalSnapshot.path(), terminalBinding.writes(), terminalSnapshot.writes(), true)
                && nativePriorityClear(maid) && AgentWorkWalk.highPriorityAllowsYield(maid)
                && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()) {
            maid.getNavigation().stop();
        } else if (!preserveNavigation && maid != null && !"cave_navigation_contended".equals(reason)
                && terminalBinding == null && AgentNativePathBinding.allowLegacyCaveClear(currentGoal, cavePhase)
                && action.owns(maid.getNavigation())) {
            maid.getNavigation().stop();
        } else if (!preserveNavigation && maid != null && !"cave_navigation_contended".equals(reason)
                && AgentNativePathBinding.allowWalkTargetFallback(currentGoal, cavePhase) && action.usesWalkTarget()) {
            // 复用动作对工作目标身份及路径归属的检查。
            action.stopAtInteractionRange(maid);
        }
        if (currentGoal && action.privateRecall() && status == AgentNavigation.Status.ARRIVED
                && maid != null && maid.level() instanceof ServerLevel level
                && isPaused(level.getServer(), active.maidUuid(), active.id())) {
            var owner = level.getServer().getPlayerList().getPlayer(active.ownerUuid());
            if (owner != null && owner.level() == level && maid.distanceToSqr(owner) > 4
                    && AgentScoutObservation.horizontalDistanceSquared(maid.blockPosition(), owner.blockPosition()) > 4) {
                returnToOwnerLocked(state, level, maid, owner, active, now, true);
            }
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
        AgentLiveDelivery.stop(server);
        AgentNativeFishing.stop(server);
        HuhuTalkChatCallback.onServerStopping(server);
        PerServer state = existingState(server);
        if (state != null) {
            synchronized (state) {
                state.ironWalks.values().forEach(AgentIronReturnWalk::close);
                for (UUID maidId : new ArrayList<>(state.materialRuns.keySet())) {
                    AgentGoal goal = state.goals.get(maidId);
                    if (goal != null) {
                        if (isTeamGoal(goal) || AgentMaterialRun.isLocationOrder(goal)) {
                            closeMaterial(state, goal, findMaidForGoal(server, goal), "server_stopping");
                            continue;
                        }
                        markTerminal(server, state, goal, AgentGoal.Status.INVALIDATED,
                                "material_server_stopping", findMaidForGoal(server, goal),
                                server.overworld().getGameTime());
                    }
                }
            }
        }
        AgentWorkWalk.clear(server);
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
            if (expired(server, goal, age)) {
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
            AgentGoalSavedData saved = AgentGoalSavedData.get(server);
            for (AgentGoal stored : saved.all()) {
                AgentGoal goal = stored;
                if (goal.maidUuid() != null) {
                    if (!goal.status().terminal() && (usesPrivateMaterialRun(goal) && !AgentMaterialRun.isLocationOrder(goal)
                            || isTeamGoal(goal) && !GroupTeamDelegation.hasAssignment(server, goal.id(), goal.maidUuid()))) {
                        goal = goal.withStatus(AgentGoal.Status.INVALIDATED, "material_interrupted_on_reload",
                                server.overworld().getGameTime());
                        saved.put(goal);
                    }
                    state.goals.putIfAbsent(goal.maidUuid(), goal);
                    var iron = saved.ironReturn(goal.maidUuid());
                    if (iron != null && iron.matches(goal) && iron.gainPresent()) {
                        state.ironWalks.put(goal.maidUuid(), new AgentIronReturnWalk());
                    }
                    // 恢复只登记状态并交给服务端生命周期核验；不重放动作、不启动后台规划。
                    if (!goal.status().terminal() && !isTeamGoal(goal)) {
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
        PerServer state = existingState(server);
        if (state != null) {
            synchronized (state) {
                if (!goal.status().terminal() && scaffoldMatches(state, goal.maidUuid(), goal.id())) {
                    goal = goal.withStatus(AgentGoal.Status.INVALIDATED, "scaffold_interrupted_on_reload",
                            server.overworld().getGameTime());
                }
            }
        }
        AgentGoalSavedData.get(server).put(goal);
    }

    /** 只返回与当前目标 ID 和维度都匹配的工作台记忆；旧目标/旧维度不串用。 */
    private static BlockPos rememberedTableFor(PerServer state, AgentGoal goal) {
        if (state == null || goal == null) {
            return null;
        }
        AgentPlaceMemory.State remembered = state.placeMemories.get(goal.maidUuid());
        return remembered != null && remembered.matches(goal) ? remembered.table() : null;
    }

    private static AgentPlaceMemory.State placeMemory(PerServer state, AgentGoal goal) {
        AgentPlaceMemory.State memory = state.placeMemories.get(goal.maidUuid());
        return memory != null && memory.matches(goal) ? memory : AgentPlaceMemory.empty(goal);
    }

    static AgentPlaceMemory.State observePlaces(AgentGoal goal, EntityMaid maid,
                                                 AgentOreObservation.ResourceScan scan) {
        if (!(maid.level() instanceof ServerLevel level) || !goal.dimension().equals(level.dimension())) return null;
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) return null;
        PerServer state = existingState(server);
        if (state == null) return null;
        synchronized (state) {
            AgentGoal active = state.goals.get(maid.getUUID());
            if (active == null || active.status().terminal() || !active.id().equals(goal.id())) return null;
            var memory = AgentPlaceMemory.observe(placeMemory(state, goal), level, maid.blockPosition(), maid.getEyePosition(), scan);
            state.placeMemories.put(maid.getUUID(), memory);
            return memory;
        }
    }

    static boolean tableUnreachableForPlanning(EntityMaid maid, AgentGoal goal,
                                                AgentFirstIngotPrerequisites.TableMemory table) {
        if (maid == null || goal == null || table == null
                || !(maid.level() instanceof ServerLevel level)) {
            return false;
        }
        PerServer state = existingState(level.getServer());
        if (state == null) {
            return false;
        }
        synchronized (state) {
            AgentResourceMemory.UnreachableTable failure = state.unreachableTables.get(maid.getUUID());
            if (failure == null || !failure.matches(goal.id(),
                    goal.dimension().location().toString(), table.position())) {
                return false;
            }
            if (table.observed() && table.isTable()
                    && maid.getEyePosition().distanceToSqr(table.position().getCenter())
                    <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH) {
                state.unreachableTables.remove(maid.getUUID());
                return false;
            }
            return true;
        }
    }

    /** 当前目标自己的有界资源记忆；没有状态、目标不符或换维度时返回空。 */
    static AgentResourceMemory.State resourceMemoryFor(EntityMaid maid, AgentGoal goal) {
        if (maid == null || goal == null || !(maid.level() instanceof ServerLevel level)) {
            return AgentResourceMemory.State.empty(goal == null ? null : goal.id(), null);
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return AgentResourceMemory.State.empty(goal.id(),
                    goal.dimension().location().toString());
        }
        PerServer state = existingState(server);
        if (state == null) {
            return AgentResourceMemory.State.empty(goal.id(),
                    goal.dimension().location().toString());
        }
        synchronized (state) {
            AgentGoal active = state.goals.get(maid.getUUID());
            if (active == null || !active.id().equals(goal.id())) {
                return AgentResourceMemory.State.empty(goal.id(),
                        goal.dimension().location().toString());
            }
            String dimension = goal.dimension().location().toString();
            AgentResourceMemory.State memory = state.resourceMemories.get(maid.getUUID());
            return memory == null ? AgentResourceMemory.State.empty(goal.id(), dimension)
                    : memory.ensure(goal.id(), dimension);
        }
    }

    /** 当前目标自己的稳定编号表；目标、女仆或维度不符时返回空表，不串用旧号。 */
    static AgentKnownTargetReference.Registry knownTargetRegistryFor(EntityMaid maid, AgentGoal goal) {
        String goalId = goal == null ? null : goal.id();
        String dimension = goal == null ? null : goal.dimension().location().toString();
        UUID maidId = maid == null ? null : maid.getUUID();
        if (maid == null || goal == null || !(maid.level() instanceof ServerLevel level)) {
            return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
        }
        PerServer state = existingState(server);
        if (state == null) {
            return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
        }
        synchronized (state) {
            AgentGoal active = state.goals.get(maid.getUUID());
            if (active == null || !active.id().equals(goal.id())
                    || !goal.dimension().equals(level.dimension())) {
                return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
            }
            AgentKnownTargetReference.Registry registry = state.knownTargets.get(maid.getUUID());
            if (registry == null || !registry.matches(maid.getUUID(), goal.id(), dimension)) {
                return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
            }
            return registry;
        }
    }

    /**
     * 把本轮真实识别出的工作台与原木等对象并入编号表。只在当前目标仍活动、女仆属于该目标
     * 且维度一致时写入；已见替换的旧号标记过期而不回收，返回值是本轮观察快照。
     */
    static AgentKnownTargetReference.Registry rememberKnownTargets(AgentGoal goal, EntityMaid maid,
                                                                   BlockPos rememberedTable,
                                                                   AgentResourceMemory.State memory) {
        String goalId = goal == null ? null : goal.id();
        String dimension = goal == null ? null : goal.dimension().location().toString();
        UUID maidId = maid == null ? null : maid.getUUID();
        if (maid == null || goal == null || !(maid.level() instanceof ServerLevel level)) {
            return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return knownTargetRegistryFor(maid, goal);
        }
        PerServer state = existingState(server);
        if (state == null) {
            return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
        }
        synchronized (state) {
            AgentGoal active = state.goals.get(maid.getUUID());
            if (active == null || active.status().terminal() || !active.id().equals(goal.id())
                    || !goal.dimension().equals(level.dimension())) {
                return AgentKnownTargetReference.Registry.empty(maidId, goalId, dimension);
            }
            AgentKnownTargetReference.Registry registry = state.knownTargets.get(maid.getUUID());
            if (registry == null || !registry.matches(maid.getUUID(), goal.id(), dimension)) {
                registry = AgentKnownTargetReference.Registry.empty(maid.getUUID(), goal.id(), dimension);
            }
            registry = registry.expireVisible(level, maid.getEyePosition())
                    .observe(AgentKnownTargetReference.candidates(rememberedTable, memory),
                            level, maid.getEyePosition());
            state.knownTargets.put(maid.getUUID(), registry);
            return registry;
        }
    }

    /**
     * 两套入口共享的编号解析：类型与编号共同确定目标，未知/过期/类型不符都给稳定拒绝，
     * 绝不回退到最近同类对象。
     */
    static AgentKnownTargetReference.Resolution resolveKnownTarget(EntityMaid maid, AgentGoal goal,
                                                                   Integer number, String purpose) {
        return knownTargetRegistryFor(maid, goal).resolve(number, purpose);
    }

    static AgentKnownTargetReference.Resolution resolveKnownWorkstation(EntityMaid maid, AgentGoal goal,
                                                                       Integer number) {
        return resolveKnownTarget(maid, goal, number, AgentKnownTargetReference.PURPOSE_WORKSTATION);
    }

    static AgentKnownTargetReference.Resolution resolveKnownLog(EntityMaid maid, AgentGoal goal,
                                                                Integer number) {
        return resolveKnownTarget(maid, goal, number, AgentKnownTargetReference.PURPOSE_LOG);
    }

    record YieldedStair(String goalId, String dimension, BlockPos front) { }    static YieldedStair updateYieldedStair(YieldedStair previous, YieldedStair current,
                                            boolean atFront, boolean blocked, boolean candidate) {
        YieldedStair value = current.equals(previous) ? previous : null;
        if (atFront && blocked) return current;
        if (atFront && candidate) return null;
        return value;
    }

    static boolean yieldedStair(AgentGoal goal, EntityMaid maid,
                                AgentProspectAction.Offer offer, boolean planning) {
        if (goal == null || maid == null || offer == null
                || !(maid.level() instanceof ServerLevel level) || level.getServer() == null
                || !level.getServer().isSameThread()) return false;
        PerServer state = existingState(level.getServer());
        if (state == null) return false;
        synchronized (state) {
            AgentGoal active = state.goals.get(maid.getUUID());
            AgentProspectStair.State stair = goal.prospectStair();
            if (active != goal || active.status().terminal() || !goal.dimension().equals(level.dimension())
                    || stair == null || stair.nextStand() == null) return false;
            YieldedStair key = new YieldedStair(goal.id(), level.dimension().location().toString(), stair.nextStand());
            YieldedStair previous = state.yieldedStairs.get(maid.getUUID());
            if (!planning) return key.equals(previous);
            boolean atFront = maid.onGround() && stair.atNextStand(maid.blockPosition());
            AgentNavigation terminal = state.terminals.get(maid.getUUID());
            boolean failedFrontRoute = !atFront && maid.onGround() && "return_to_stair".equals(offer.reason())
                    && terminal != null && goal.id().equals(terminal.goalId()) && terminal.exactStand()
                    && terminal.status() == AgentNavigation.Status.BLOCKED && stair.nextStand().equals(terminal.target());
            YieldedStair value = updateYieldedStair(previous, key, atFront || failedFrontRoute,
                    failedFrontRoute || "stair_blocked".equals(offer.reason()), !offer.candidates().isEmpty());
            if (value == null) state.yieldedStairs.remove(maid.getUUID());
            else state.yieldedStairs.put(maid.getUUID(), value);
            return key.equals(value);
        }
    }

    /**
     * 把当轮真实视线确认的资源并入目标记忆，并清除已复核失效的线索。只在当前目标仍活动、
     * 女仆属于该目标时写入；返回值是本次观察应展示的不可变快照。
     */
    static AgentResourceMemory.State rememberObservation(AgentGoal goal, EntityMaid maid,
                                                         AgentOreObservation.ResourceScan scan,
                                                         AgentScoutObservation.Scan scout) {
        return rememberObservation(goal, maid, scan, scout, null, null);
    }

    static AgentResourceMemory.State rememberObservation(AgentGoal goal, EntityMaid maid,
            AgentOreObservation.ResourceScan scan, AgentScoutObservation.Scan scout,
            AgentSearchObservation.Precise distant, AgentScoutObservation.ResourceTarget target) {
        if (maid == null || goal == null || !(maid.level() instanceof ServerLevel level)) {
            return AgentResourceMemory.State.empty(goal == null ? null : goal.id(), null);
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return resourceMemoryFor(maid, goal);
        }
        PerServer state = existingState(server);
        if (state == null) {
            return AgentResourceMemory.State.empty(goal.id(),
                    goal.dimension().location().toString());
        }
        synchronized (state) {
            AgentGoal active = state.goals.get(maid.getUUID());
            String dimension = goal.dimension().location().toString();
            if (active == null || active.status().terminal() || !active.id().equals(goal.id())) {
                AgentResourceMemory.State existing = state.resourceMemories.get(maid.getUUID());
                return existing == null ? AgentResourceMemory.State.empty(goal.id(), dimension)
                        : existing.ensure(goal.id(), dimension);
            }
            long now = server.overworld().getGameTime();
            AgentResourceMemory.State memory = state.resourceMemories.get(maid.getUUID());
            memory = memory == null ? AgentResourceMemory.State.empty(goal.id(), dimension)
                    : memory.ensure(goal.id(), dimension);
            BlockPos origin = maid.blockPosition();
            List<AgentResourceMemory.Resource> seen = new ArrayList<>();
            if (scan != null) {
                for (AgentOreObservation.Sample ore : scan.ores()) {
                    if (ore != null && ore.position() != null) {
                        seen.add(new AgentResourceMemory.Resource("iron", ore.id(),
                                ore.position(), origin, now));
                    }
                }
                for (AgentOreObservation.ResourceSample sample : scan.resources()) {
                    if (sample != null && sample.position() != null) {
                        seen.add(new AgentResourceMemory.Resource(sample.kind(), sample.id(),
                                sample.position(), origin, now));
                    }
                }
            }
            if (scout != null) {
                for (AgentScoutObservation.Approach approach : scout.approaches()) {
                    if (approach != null && approach.resource() != null
                            && approach.stand() != null
                            && !("stone".equals(approach.kind()) && memory.stoneConsumed(approach.resource()))) {
                        seen.add(new AgentResourceMemory.Resource(approach.kind(), approach.id(),
                                approach.resource(), origin, now));
                    }
                }
            }
            if (distant != null && target != null && target != AgentScoutObservation.ResourceTarget.NONE) {
                for (var resource : distant.resources()) {
                    seen.add(new AgentResourceMemory.Resource(target.jsonName(), resource.id(),
                            resource.position(), origin, now));
                }
            }
            memory = memory.observeResources(seen, now)
                    .prune(level, maid.getEyePosition());
            state.resourceMemories.put(maid.getUUID(), memory);
            return memory;
        }
    }

    private static void rememberPlacedBlock(PerServer state, AgentGoal goal, EntityMaid maid,
                                            BlockPos position, long now) {
        BlockState block = maid.level().getBlockState(position);
        String id = BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString();
        String kind = block.is(net.minecraft.world.level.block.Blocks.FURNACE)
                || block.is(net.minecraft.world.level.block.Blocks.CRAFTING_TABLE) ? "station"
                : block.is(net.minecraft.tags.BlockTags.LOGS) ? "log"
                : block.is(net.minecraft.tags.BlockTags.IRON_ORES) ? "iron"
                : AgentOreObservation.isVanillaStone(block) ? "stone" : "tool_block";
        var resource = new AgentResourceMemory.Resource(kind, id, position, maid.blockPosition(), now);
        state.resourceMemories.put(maid.getUUID(), mutableMemory(state, goal, maid.getUUID())
                .observeResources(List.of(resource), now));
        if ("station".equals(kind) && isTeamGoal(goal)) {
            GroupTeamDelegation.publishStation(maid.level().getServer(), goal.id(), maid.getUUID(),
                    goal.dimension().location().toString(), id, position);
        }
    }

    static void rememberTeamProductionStation(EntityMaid maid, AgentGoal goal, BlockPos position, long now) {
        if (!isTeamGoal(goal) || !(maid.level() instanceof ServerLevel level)) return;
        var state = existingState(level.getServer());
        if (state == null) return;
        synchronized (state) {
            if (state.goals.get(maid.getUUID()) == goal) rememberPlacedBlock(state, goal, maid, position, now);
        }
    }

    static List<BlockPos> teamProductionStations(EntityMaid maid, AgentGoal goal, String block) {
        if (!isTeamGoal(goal) || !(maid.level() instanceof ServerLevel level)) return List.of();
        var server = level.getServer();
        var state = existingState(server);
        if (state == null) return List.of();
        synchronized (state) {
            var stations = GroupTeamDelegation.productionStations(server, goal.id(), maid.getUUID(),
                    goal.dimension().location().toString(), block);
            return java.util.stream.Stream.concat(stations.stream(), state.goals.values().stream()
                    .filter(peer -> peer.dimension().equals(goal.dimension()) && peer.ownerUuid().equals(goal.ownerUuid()))
                    .filter(peer -> GroupTeamDelegation.sameOrder(server, goal.id(), maid.getUUID(), peer.id(), peer.maidUuid()))
                    .flatMap(peer -> mutableMemory(state, peer, peer.maidUuid()).matching("station").stream())
                    .filter(station -> block.equals(station.id()))
                    .map(AgentResourceMemory.Resource::position)).distinct().toList();
        }
    }

    /** 当前女仆已真实抵达过的探索站位，用于对相近坐标去重。 */
    static List<BlockPos> exploredPlaces(EntityMaid maid, AgentGoal goal) {
        return resourceMemoryFor(maid, goal).visits();
    }

    private static AgentResourceMemory.State mutableMemory(PerServer state, AgentGoal goal,
                                                          UUID maidId) {
        String dimension = goal.dimension().location().toString();
        AgentResourceMemory.State memory = state.resourceMemories.get(maidId);
        return memory == null ? AgentResourceMemory.State.empty(goal.id(), dimension)
                : memory.ensure(goal.id(), dimension);
    }

    /** 真实导航失败只排除该目标/出发点附近的同一个点，直到女仆换位或有成功事实。 */
    private static void rememberNavigationFailure(PerServer state, AgentGoal goal, EntityMaid maid,
                                                  BlockPos target, String reason, long now) {
        if (state == null || goal == null || maid == null || target == null
                || !navigationFailureReason(reason)) {
            return;
        }
        AgentResourceMemory.State memory = mutableMemory(state, goal, maid.getUUID())
                .withFailure(target, maid.blockPosition(), reason, now);
        state.resourceMemories.put(maid.getUUID(), memory);
    }

    private static boolean navigationFailureReason(String reason) {
        return "target_too_far".equals(reason)
                || "target_out_of_bounds".equals(reason)
                || "target_chunk_unloaded".equals(reason)
                || "route_support_missing".equals(reason)
                || "path_unreachable".equals(reason)
                || "path_chunk_unloaded".equals(reason)
                || "cave_path_unsafe".equals(reason)
                || "no_path".equals(reason)
                || "navigation_failed".equals(reason)
                || "timeout".equals(reason)
                || "path_ended_before_target".equals(reason);
    }

    /** 成功到达才把真实站位计入已探索，并清除该格的旧失败。 */
    private static void rememberArrival(PerServer state, AgentGoal goal, EntityMaid maid,
                                        BlockPos target) {
        if (state == null || goal == null || maid == null || target == null) {
            return;
        }
        AgentResourceMemory.State memory = mutableMemory(state, goal, maid.getUUID())
                .withVisit(target);
        state.resourceMemories.put(maid.getUUID(), memory);
    }

    /** 终态只清除属于该目标的记忆，避免旧目标收尾误删新目标记录。 */
    private static void forgetTableMemory(PerServer state, AgentGoal goal) {
        if (state == null || goal == null) {
            return;
        }
        AgentPlaceMemory.State remembered = state.placeMemories.get(goal.maidUuid());
        if (remembered != null && goal.id().equals(remembered.goalId())) {
            state.placeMemories.remove(goal.maidUuid());
        }
        AgentResourceMemory.UnreachableTable failure = state.unreachableTables.get(goal.maidUuid());
        if (failure != null && goal.id().equals(failure.goalId())) {
            state.unreachableTables.remove(goal.maidUuid());
        }
    }

    /** 终态仍可读回，但不再允许旧动作或旧回执占用它。 */
    private static AgentGoal markTerminal(MinecraftServer server, PerServer state, AgentGoal goal,
                                          AgentGoal.Status status, String reason,
                                          EntityMaid maid, long now) {
        return markTerminal(server, state, goal, status, reason, maid, now, false);
    }

    private static AgentGoal markTerminal(MinecraftServer server, PerServer state, AgentGoal goal,
                                          AgentGoal.Status status, String reason,
                                          EntityMaid maid, long now, boolean scaffoldTerminal) {
        if (goal == null || goal.status().terminal()) {
            return goal;
        }
        if (!isTeamGoal(goal) && status != AgentGoal.Status.CANCELLED
                && isPaused(server, goal.maidUuid(), goal.id())) return goal;
        if (AgentNativeFishing.applies(goal)) AgentNativeFishing.release(server, goal, reason);
        closeMaterial(state, goal, maid, reason);
        boolean scaffold = finishScaffold(state, goal.maidUuid(), goal.id(), "blocked", reason, maid);
        stopProspectStairs(state, goal, reason);
        state.goals.remove(goal.maidUuid(), goal);
        state.caveActions.remove(goal.maidUuid());
        forgetTableMemory(state, goal);
        state.resourceMemories.remove(goal.maidUuid());
        state.yieldedStairs.remove(goal.maidUuid());
        dequeueVerification(state, goal.maidUuid());
        if (!scaffold && !scaffoldTerminal) {
            cancelReachAction(state, goal.maidUuid(), reason, maid, now);
            cancelActiveAction(state, goal.maidUuid(), reason, maid, now);
            AgentWorkWalk.release(server, goal.maidUuid(), maid);
        }
        discardOutcomes(state, goal.id());
        AgentGoal terminal = goal.withStatus(status, reason, now);
        state.goals.put(terminal.maidUuid(), terminal);
        persist(server, terminal);
        if (status == AgentGoal.Status.INVALIDATED || status == AgentGoal.Status.EXPIRED) {
            taskReport(server, terminal, AgentTaskReports.Kind.BLOCKED, reason, now, maid);
        }
        if (maid != null && isTeamGoal(terminal)) AgentAutonomousWork.reconcile(maid);
        return terminal;
    }

    /**
     * 完成终态由服务端行动/调度入口提交：保存每项已验证进度并停止旧行动，
     * 之后观察/回读只读该证据，不再随库存变化重算。
     */
    static AgentGoal markCompleted(MinecraftServer server, PerServer state, AgentGoal goal,
                                           AgentGoalProgress.Report report, EntityMaid maid, long now) {
        if (goal == null || goal.status().terminal() || report == null || !report.complete()
                || !isTeamGoal(goal) && isPaused(server, goal.maidUuid(), goal.id())) {
            return goal;
        }
        closeMaterial(state, goal, maid, "requirements_met");
        stopProspectStairs(state, goal, "requirements_met");
        state.goals.remove(goal.maidUuid(), goal);
        forgetTableMemory(state, goal);
        state.resourceMemories.remove(goal.maidUuid());
        state.yieldedStairs.remove(goal.maidUuid());
        dequeueVerification(state, goal.maidUuid());
        cancelReachAction(state, goal.maidUuid(), "requirements_met", maid, now);
        cancelActiveAction(state, goal.maidUuid(), "requirements_met", maid, now);
        AgentWorkWalk.release(server, goal.maidUuid(), maid);
        discardOutcomes(state, goal.id());
        AgentGoal terminal = goal.withCompletion(report.items(), "requirements_met", now);
        state.goals.put(terminal.maidUuid(), terminal);
        persist(server, terminal);
        taskReport(server, terminal, AgentTaskReports.Kind.DELIVERED, observedTaskCounts(report), now, maid);
        if (maid != null && isTeamGoal(terminal)) AgentAutonomousWork.reconcile(maid);
        return terminal;
    }

    private static String observedTaskCounts(AgentGoalProgress.Report report) {
        return report.items().stream().map(item -> "%s %d/%d (delivered %d)".formatted(
                item.itemId(), item.confirmed(), item.required(), item.delivered()))
                .collect(java.util.stream.Collectors.joining("; "));
    }

    private static void taskReport(MinecraftServer server, AgentGoal goal, AgentTaskReports.Kind kind,
                                   String detail, long now, EntityMaid maid) {
        if (!isTeamGoal(goal) && goal.contract().isVerified()) {
            AgentTaskReports.observe(server, goal.ownerUuid(), goal.maidUuid(), goal.stableId(), goal.id(),
                    kind, goal.requestText(), detail, now, maid);
        }
    }

    private static AgentGoal.Status terminalStatusFor(String reason) {
        return "goal_expired".equals(reason)
                ? AgentGoal.Status.EXPIRED : AgentGoal.Status.INVALIDATED;
    }

    /**
     * 只在明确范围内读取真实物品：女仆可用背包与已装备的主手/副手/护甲。
     * 背包处理器与装备槽不混用，聚合只看物品注册 ID，避免槽位别名重复。
     */
    private static boolean isBookContract(AgentGoalProgress.Contract contract) {
        return contract.requirements().size() == 1 && AgentBookOrder.ITEM.equals(contract.requirements().get(0).itemId());
    }

    private static boolean usesPrivateMaterialRun(AgentGoal goal) {
        return goal.perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED && !isTeamGoal(goal)
                && materialOrder(goal.contract()) != null;
    }

    static AgentMaterialRun.Order materialOrder(AgentGoalProgress.Contract contract) {
        if (!contract.isVerified() || contract.requirements().size() != 1) return null;
        var requirement = contract.requirements().get(0);
        return AgentMaterialRun.Order.resolve(requirement.itemId(), requirement.count());
    }

    private static Map<String, Integer> bookLevels(AgentGoalProgress.Contract contract) {
        return contract.requirements().stream().filter(requirement -> AgentBookOrder.ITEM.equals(requirement.itemId()))
                .findFirst().map(AgentGoalProgress.Requirement::storedEnchantments).orElse(Map.of());
    }

    private static AgentGoalProgress.Baseline inventorySnapshot(EntityMaid maid) {
        return inventorySnapshot(maid, Map.of());
    }

    private static AgentGoalProgress.Baseline inventorySnapshot(EntityMaid maid, Map<String, Integer> bookLevels) {
        if (maid == null) {
            return AgentGoalProgress.Baseline.unavailable("maid_unavailable");
        }
        Object maybeHandler = maid.getAvailableBackpackInv();
        if (!(maybeHandler instanceof IItemHandler handler)) {
            return AgentGoalProgress.Baseline.unavailable("backpack_unavailable");
        }
        Map<String, Integer> counts = new TreeMap<>();
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            var stack = handler.getStackInSlot(slot);
            if (bookLevels.isEmpty() || !stack.is(net.minecraft.world.item.Items.ENCHANTED_BOOK)
                    || AgentBookOrder.matches(stack, AgentBookOrder.ITEM, bookLevels)) addCount(counts, stack);
        }
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            var stack = maid.getItemBySlot(slot);
            if (bookLevels.isEmpty() || !stack.is(net.minecraft.world.item.Items.ENCHANTED_BOOK)) addCount(counts, stack);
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

    static int addCapped(int left, int right) {
        long sum = (long) left + (long) right;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    static AgentGoalProgress.Report evaluateProgress(AgentGoal goal, EntityMaid maid) {
        AgentGoalProgress.Baseline current = inventorySnapshot(maid, bookLevels(goal.contract()));
        var counts = current.valid() ? current.counts() : null;
        if (counts != null && isTeamGoal(goal) && !bookLevels(goal.contract()).isEmpty()) {
            var requirement = goal.contract().requirements().get(0);
            String item = requirement.itemId();
            counts = Map.of(item, addCapped(goal.baseline().counts().getOrDefault(item, 0),
                    AgentExactBookCargo.available(maid, goal.id(), requirement)));
        }
        if (counts != null && AgentNativeFishing.applies(goal)
                && AgentNativeFishing.fishItem(goal.contract().requirements().get(0).itemId())
                && !GroupTeamDelegation.isSupplyWorker(maid.getServer(), goal.id(), maid.getUUID())) {
            String item = goal.contract().requirements().get(0).itemId();
            int delivered = goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
            int available = Math.max(0, AgentNativeFishing.credited(maid, goal.id()) - delivered);
            int allowed = addCapped(goal.baseline().counts().getOrDefault(item, 0), available);
            counts = Map.of(item, Math.min(counts.getOrDefault(item, 0), allowed));
        }
        return AgentGoalProgress.evaluate(goal.contract(), goal.baseline(), goal.ownerUuid(),
                goal.maidUuid(), goal.id(), counts, goal.deliveries());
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
            state.shaftHandoffs.entrySet().removeIf(entry -> goalId.equals(entry.getValue().goalId()));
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
        return goalBindingReason(goal, validation.owner(), validation.maid());
    }

    private static String goalBindingReason(AgentGoal goal, ServerPlayer owner, EntityMaid maid) {
        if (isTeamGoal(goal)) return "team_goal_group_chat_only";
        return goalIdentityReason(goal, owner, maid);
    }

    private static String goalIdentityReason(AgentGoal goal, ServerPlayer owner, EntityMaid maid) {
        if (goal.ownerUuid() == null
                || !goal.ownerUuid().equals(owner.getUUID())) {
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
        if (expired(validation.server(), goal, age)) {
            return "goal_expired";
        }
        return null;
    }

    private record ScaffoldRun(String goalId, String actionId, AgentScaffoldStep step,
                               AgentScaffoldAscent ascent, String successReason) {
        int placedCount() { return ascent != null ? ascent.placedCount() : (step.placed() ? 1 : 0); }
        int landedCount() { return ascent != null ? ascent.landedCount() : (step.landed() ? 1 : 0); }
        String tick(ServerLevel level, EntityMaid maid, AgentGoal goal, long now) {
            return ascent != null ? ascent.tick(level, maid, goal, now) : step.tick(level, maid, goal, now);
        }
        void release(EntityMaid maid) { if (ascent != null) ascent.release(maid); }
    }
    private record ScaffoldReceipt(String goalId, String actionId, String status, String reason,
                                   int placedCount, int landedCount) { }

    private static boolean scaffoldMatches(PerServer state, UUID maidId, String goalId) {
        ScaffoldRun run = state.scaffoldSteps.get(maidId);
        return run != null && run.goalId().equals(goalId);
    }

    static boolean scaffoldActive(MinecraftServer server, UUID maidId, AgentGoal goal) {
        PerServer state = existingState(server);
        if (state == null || goal == null) return false;
        synchronized (state) { return scaffoldMatches(state, maidId, goal.id()); }
    }

    static String startScaffoldStep(MinecraftServer server, UUID maidId, String goalId) {
        if (server == null || !server.isSameThread()) return AgentGoalJson.error("not_server_thread");
        PerServer state = existingState(server);
        if (state == null || maidId == null || goalId == null) return AgentGoalJson.error("no_active_goal");
        synchronized (state) {
            if (state.scaffoldSteps.containsKey(maidId)) return AgentGoalJson.error("scaffold_busy");
            var context = backgroundContext(server, maidId, goalId).orElse(null);
            if (context == null) return AgentGoalJson.error("goal_invalidated");
            if (state.actions.containsKey(maidId) || state.reachActions.containsKey(maidId)
                    || state.furnaceJobs.containsKey(maidId) || state.caveActions.containsKey(maidId))
                return AgentGoalJson.error("action_in_progress");
            AgentSingleBlockOrder order = AgentSingleBlockOrder.parse(context.goal().requestText());
            BlockPos base = context.maid().blockPosition();
            if (order == null || !order.authorizes(AgentReachInteract.Interaction.PLACE_BLOCK, order.block(), base)
                    || !(order.block().equals("minecraft:cobblestone") || order.block().equals("minecraft:white_wool")))
                return AgentGoalJson.error("single_block_order_required");
            String error = AgentScaffoldStep.preflight(context.level(), context.maid(), context.goal(), base, order.block());
            if (error != null) return AgentGoalJson.error(error);
            String actionId = UUID.randomUUID().toString();
            state.scaffoldSteps.put(maidId, new ScaffoldRun(goalId, actionId,
                    new AgentScaffoldStep(base, order.block(), context.now()), null, order.completionReason()));
            state.scaffoldReceipts.remove(maidId);
            persist(server, context.goal());
            return "{\"ok\":true,\"action_id\":\"" + actionId + "\"}";
        }
    }

    private static com.google.gson.JsonObject scaffoldPosition(BlockPos pos) {
        com.google.gson.JsonObject value = new com.google.gson.JsonObject();
        value.addProperty("x", pos.getX());
        value.addProperty("y", pos.getY());
        value.addProperty("z", pos.getZ());
        return value;
    }

    private static String scaffoldPreflight(PerServer state, BackgroundContext context, AgentScaffoldOrder order) {
        UUID maidId = context.maid().getUUID();
        if (state.scaffoldSteps.containsKey(maidId)) return "scaffold_busy";
        if (state.actions.containsKey(maidId) || state.reachActions.containsKey(maidId)
                || state.furnaceJobs.containsKey(maidId) || state.caveActions.containsKey(maidId))
            return "action_in_progress";
        return AgentScaffoldAscent.preflight(context.level(), context.maid(), context.goal(),
                order.base(), order.platform(), order.block());
    }

    static String startScaffoldAscent(MinecraftServer server, UUID maidId, String goalId) {
        if (server == null || !server.isSameThread()) return AgentGoalJson.error("not_server_thread");
        PerServer state = existingState(server);
        if (state == null || maidId == null || goalId == null) return AgentGoalJson.error("no_active_goal");
        synchronized (state) {
            if (state.scaffoldSteps.containsKey(maidId)) return AgentGoalJson.error("scaffold_busy");
            var context = backgroundContext(server, maidId, goalId).orElse(null);
            if (context == null) return AgentGoalJson.error("goal_invalidated");
            AgentScaffoldOrder order = AgentScaffoldOrder.parse(context.goal().requestText());
            if (order == null) return AgentGoalJson.error("scaffold_order_required");
            String error = scaffoldPreflight(state, context, order);
            if (error != null) return AgentGoalJson.error(error);
            String actionId = UUID.randomUUID().toString();
            state.scaffoldSteps.put(maidId, new ScaffoldRun(goalId, actionId, null,
                    new AgentScaffoldAscent(order.base(), order.platform(), order.block(), context.now()),
                    "scaffold_platform_arrived"));
            state.scaffoldReceipts.remove(maidId);
            persist(server, context.goal());
            return "{\"ok\":true,\"action_id\":\"" + actionId + "\"}";
        }
    }

    static String scaffoldStepOutcome(MinecraftServer server, UUID maidId, String actionId) {
        if (server == null || !server.isSameThread()) return AgentGoalJson.error("not_server_thread");
        PerServer state = existingState(server);
        if (state == null || maidId == null || actionId == null) return AgentGoalJson.error("action_not_found");
        synchronized (state) {
            ScaffoldRun run = state.scaffoldSteps.get(maidId);
            if (run != null && run.actionId().equals(actionId))
                return scaffoldJson("running", "", run.placedCount(), run.landedCount());
            ScaffoldReceipt receipt = state.scaffoldReceipts.get(maidId);
            if (receipt == null || !receipt.actionId().equals(actionId)) return AgentGoalJson.error("action_not_found");
            return scaffoldJson(receipt.status(), receipt.reason(), receipt.placedCount(), receipt.landedCount());
        }
    }

    private static String scaffoldJson(String status, String reason, int placedCount, int landedCount) {
        return "{\"ok\":true,\"status\":\"" + status + "\",\"reason\":\""
                + AgentGoalJson.escape(reason) + "\",\"placed\":" + (placedCount > 0)
                + ",\"placed_count\":" + placedCount + ",\"landed_count\":" + landedCount + "}";
    }

    private static boolean finishScaffold(PerServer state, UUID maidId, String goalId, String status, String reason, EntityMaid maid) {
        ScaffoldRun run = state.scaffoldSteps.get(maidId);
        if (run == null || !run.goalId().equals(goalId) || !state.scaffoldSteps.remove(maidId, run)) return false;
        run.release(maid);
        state.scaffoldReceipts.put(maidId, new ScaffoldReceipt(goalId, run.actionId(), status, reason,
                run.placedCount(), run.landedCount()));
        return true;
    }

    private static void tickScaffoldSteps(MinecraftServer server) {
        PerServer state = existingState(server);
        if (state == null) return;
        synchronized (state) {
            long now = server.overworld().getGameTime();
            for (var entry : new ArrayList<>(state.scaffoldSteps.entrySet())) {
                UUID maidId = entry.getKey();
                ScaffoldRun run = entry.getValue();
                AgentGoal goal = state.goals.get(maidId);
                EntityMaid maid = goal != null && run.goalId().equals(goal.id()) ? findMaidForGoal(server, goal) : null;
                String result;
                if (goal == null || !run.goalId().equals(goal.id()) || goal.status().terminal()) result = "goal_invalidated";
                else if (maid == null) result = "maid_unavailable";
                else {
                    result = invalidReasonForTick(goal, maid, server, now);
                    if (result == null) result = run.tick(server.getLevel(goal.dimension()), maid, goal, now);
                }
                if (result == null || "goal_paused".equals(result)) continue;
                boolean arrived = result.equals("arrived");
                if (!finishScaffold(state, maidId, run.goalId(), arrived ? "arrived" : "blocked", result, maid)) continue;
                if (goal != null && run.goalId().equals(goal.id()) && !goal.status().terminal()) {
                    markTerminal(server, state, goal, arrived ? AgentGoal.Status.COMPLETED : AgentGoal.Status.INVALIDATED,
                            arrived ? run.successReason() : result, maid, now, true);
                }
            }
        }
    }

    static final class PerServer {
        /** 首次访问时从当前存档恢复目标；恢复只读数据，不重放任何动作。 */
        private boolean restored;
        private final Map<UUID, AgentGoal> goals = new HashMap<>();
        private final Map<UUID, AgentMaterialRun> materialRuns = new HashMap<>();
        private final Map<UUID, AgentIronReturnWalk> ironWalks = new HashMap<>();
        private final Map<UUID, com.google.gson.JsonObject> materialReceipts = new HashMap<>();
        /** 当前目标最近一次真实成功放置的工作台坐标；观察时用它避免把离开视野当成消失。 */
        private final Map<UUID, AgentPlaceMemory.State> placeMemories = new HashMap<>();
        private final Map<UUID, AgentResourceMemory.UnreachableTable> unreachableTables = new HashMap<>();
        /** 首铁目标的已见资源/已走站点/导航失败；目标或维度变化时整体重建。 */
        private final Map<UUID, AgentResourceMemory.State> resourceMemories = new HashMap<>();
        /** 已发布给模型的工作台/原木等稳定编号；随目标、女仆和维度隔离。 */
        private final Map<UUID, AgentKnownTargetReference.Registry> knownTargets = new HashMap<>();
        private final Map<UUID, YieldedStair> yieldedStairs = new HashMap<>();
        /** 每女仆最多一个活动导航动作。 */
        private final Map<UUID, AgentNavigation> actions = new HashMap<>();
        private final Map<UUID, ScaffoldRun> scaffoldSteps = new HashMap<>();
        private final Map<UUID, ScaffoldReceipt> scaffoldReceipts = new HashMap<>();
        private final Map<UUID, AgentCaveRouteAction> caveActions = new HashMap<>();
        /** 每女仆最多一个“到达并交互”动作；内部导航段仍写入上面的 actions。 */
        private final Map<UUID, AgentReachInteract> reachActions = new HashMap<>();
        /** 每女仆保留最近一个已结束动作，供下一次观察返回 arrived/blocked/cancelled。 */
        private final Map<UUID, AgentNavigation> terminals = new HashMap<>();
        private final Map<UUID, AgentProspectStairs> prospectStairs = new HashMap<>();
        private final Map<UUID, ShaftHandoff> shaftHandoffs = new HashMap<>();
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

    /** 一次真实成功放置的工作台；目标 ID 与维度用于防止跨目标/跨维度复用。 */
    private record ShaftHandoff(String goalId, ResourceLocation dimension, BlockPos rim, BlockPos opening) { }

}
