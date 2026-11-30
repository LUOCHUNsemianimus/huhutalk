package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 每个存档一份的目标契约与有限验收状态（主世界 SavedData）。
 *
 * <p>只持久化目标、冻结契约、开始库存、已接受交付证据和终态原因；不保存进行中的
 * 导航对象、熔炉、LLM 请求或动作队列。首铁返程只保存已走脚格和状态。读取不会刷新创建刻。</p>
 *
 * <p>键是女仆实体 UUID；所有者、stableId、维度、当前 goal ID 由服务层按现有规则
 * 复验。跨存档不会共享实例，错误所有者也读不到该目标。</p>
 */
public final class AgentGoalSavedData extends SavedData {

    private static final String DATA_NAME = "huhutalk_agent_goals";
    private static final String ROOT_GOALS = "goals";
    private static final String PERCEPTION_MODE = "perception_mode";

    private final Map<UUID, AgentGoal> goals = new LinkedHashMap<>();
    private final Map<UUID, AgentIronReturnState> ironReturns = new LinkedHashMap<>();

    public AgentGoalSavedData() {
    }

    @NotNull
    public static AgentGoalSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(AgentGoalSavedData::new, AgentGoalSavedData::load),
                DATA_NAME
        );
    }

    /** 已恢复目标；没有时返回 null。 */
    AgentGoal get(UUID maidId) {
        return maidId == null ? null : goals.get(maidId);
    }

    List<AgentGoal> all() {
        return List.copyOf(goals.values());
    }

    /** 写入/替换一个女仆目标；同一 UUID 只保留当前一个目标。 */
    void put(AgentGoal goal) {
        if (goal == null || goal.maidUuid() == null) {
            return;
        }
        goals.put(goal.maidUuid(), goal);
        setDirty();
    }

    /** 目标被取消或实体彻底丢失时移除持久记录。 */
    void remove(UUID maidId) {
        if (maidId != null && goals.remove(maidId) != null) {
            ironReturns.remove(maidId);
            setDirty();
        }
    }

    AgentIronReturnState ironReturn(UUID maidId) { return ironReturns.get(maidId); }

    void putIronReturn(UUID maidId, AgentIronReturnState value) {
        ironReturns.put(maidId, value);
        setDirty();
    }

    void removeIronReturn(UUID maidId) {
        if (ironReturns.remove(maidId) != null) setDirty();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (AgentGoal goal : goals.values()) {
            CompoundTag entry = saveGoal(goal);
            var iron = ironReturns.get(goal.maidUuid());
            if (iron != null && iron.matches(goal)) entry.put("iron_return", iron.save());
            list.add(entry);
        }
        tag.put(ROOT_GOALS, list);
        return tag;
    }

    public static AgentGoalSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        AgentGoalSavedData data = new AgentGoalSavedData();
        ListTag list = tag.getList(ROOT_GOALS, Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            AgentGoal goal = loadGoal(entry);
            if (goal != null) {
                data.goals.put(goal.maidUuid(), goal);
                var iron = AgentIronReturnState.load(entry.getCompound("iron_return"));
                if (goal.status() == AgentGoal.Status.COMPLETED && iron != null && iron.matches(goal)) {
                    data.ironReturns.put(goal.maidUuid(), iron);
                }
            }
        }
        return data;
    }

    private static CompoundTag saveGoal(AgentGoal goal) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", goal.id());
        tag.putString("owner", goal.ownerUuid() == null ? "" : goal.ownerUuid().toString());
        tag.putString("stable_id", goal.stableId() == null ? "" : goal.stableId());
        tag.putString("maid", goal.maidUuid() == null ? "" : goal.maidUuid().toString());
        tag.putString("dimension", goal.dimension() == null
                ? "" : goal.dimension().location().toString());
        tag.putString("request", goal.requestText() == null ? "" : goal.requestText());
        tag.putString(PERCEPTION_MODE, goal.perceptionMode().id());
        tag.putLong("created", goal.createdGameTime());
        tag.putString("status", goal.status().jsonName());
        tag.putString("status_reason", goal.statusReason());
        tag.putLong("ended", goal.endedGameTime());
        AgentFirstIngotBudget.save(tag, goal.planningBudget());
        AgentProspectStair.save(tag, goal.prospectStair());
        saveCaveRoute(tag, goal.caveRoute());
        if (goal.origin() != null && goal.origin().dimension() != null
                && goal.origin().position() != null) {
            CompoundTag origin = new CompoundTag();
            origin.putString("dimension", goal.origin().dimension().location().toString());
            origin.putInt("x", goal.origin().position().getX());
            origin.putInt("y", goal.origin().position().getY());
            origin.putInt("z", goal.origin().position().getZ());
            tag.put("order_origin", origin);
        }

        CompoundTag contract = new CompoundTag();
        contract.putString("status", goal.contract().status());
        contract.putString("reason", goal.contract().reason());
        ListTag requirements = new ListTag();
        for (AgentGoalProgress.Requirement requirement : goal.contract().requirements()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", requirement.itemId());
            entry.putInt("count", requirement.count());
            requirements.add(entry);
        }
        contract.put("requirements", requirements);
        tag.put("contract", contract);

        CompoundTag baseline = new CompoundTag();
        baseline.putBoolean("valid", goal.baseline().valid());
        baseline.putString("reason", goal.baseline().reason());
        ListTag counts = new ListTag();
        for (Map.Entry<String, Integer> entry : goal.baseline().counts().entrySet()) {
            CompoundTag count = new CompoundTag();
            count.putString("item", entry.getKey());
            count.putInt("count", entry.getValue());
            counts.add(count);
        }
        baseline.put("counts", counts);
        tag.put("baseline", baseline);

        ListTag deliveries = new ListTag();
        for (AgentGoalProgress.Delivery delivery : goal.deliveries()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("evidence", delivery.evidenceId());
            entry.putString("goal", delivery.goalId());
            entry.putString("owner", delivery.ownerUuid() == null
                    ? "" : delivery.ownerUuid().toString());
            entry.putString("maid", delivery.maidUuid() == null
                    ? "" : delivery.maidUuid().toString());
            entry.putString("item", delivery.itemId());
            entry.putInt("count", delivery.count());
            entry.putBoolean("removed", delivery.removedFromInventory());
            deliveries.add(entry);
        }
        tag.put("deliveries", deliveries);

        ListTag completion = new ListTag();
        for (AgentGoalProgress.ItemProgress item : goal.completionEvidence()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", item.itemId());
            entry.putInt("required", item.required());
            entry.putInt("start_count", item.startCount());
            entry.putInt("current_count", item.currentCount());
            entry.putInt("delivered", item.delivered());
            entry.putInt("confirmed", item.confirmed());
            entry.putInt("remaining", item.remaining());
            entry.putBoolean("satisfied", item.satisfied());
            completion.add(entry);
        }
        tag.put("completion", completion);
        return tag;
    }

    private static AgentGoal loadGoal(CompoundTag tag) {
        UUID maidId = parseUuid(tag.getString("maid"));
        UUID ownerId = parseUuid(tag.getString("owner"));
        String id = tag.getString("id");
        ResourceLocation dimensionId = ResourceLocation.tryParse(tag.getString("dimension"));
        if (maidId == null || ownerId == null || id.isBlank() || dimensionId == null) {
            return null;
        }
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, dimensionId);

        AgentGoalProgress.Contract contract = loadContract(tag.getCompound("contract"));
        AgentGoalProgress.Baseline baseline = loadBaseline(tag.getCompound("baseline"));
        List<AgentGoalProgress.Delivery> deliveries = loadDeliveries(tag.getList(
                "deliveries", Tag.TAG_COMPOUND));
        List<AgentGoalProgress.ItemProgress> completion = loadCompletionEvidence(tag.getList(
                "completion", Tag.TAG_COMPOUND));
        AgentGoal.Status status = AgentGoal.Status.byJsonName(tag.getString("status"));
        return new AgentGoal(id, ownerId, tag.getString("stable_id"), maidId, dimension,
                tag.getString("request"), tag.getLong("created"), contract, baseline,
                deliveries, completion, status, tag.getString("status_reason"),
                tag.getLong("ended"), AgentFirstIngotBudget.load(tag),
                AgentProspectStair.load(tag, id), loadOrigin(tag), loadCaveRoute(tag),
                AgentGoal.PerceptionMode.fromSavedId(tag.getString(PERCEPTION_MODE)));
    }

    private static void saveCaveRoute(CompoundTag goal, AgentCaveRoute state) {
        if (state == null) return;
        CompoundTag tag = new CompoundTag();
        tag.putString("phase", state.phase().name());
        tag.putInt("remaining", state.remainingSearchTicks());
        tag.putInt("area_remaining", state.remainingAreaTicks());
        tag.putString("return_reason", state.returnReason());
        tag.putLong("search_origin", state.searchOrigin().asLong());
        ListTag route = new ListTag();
        for (BlockPos pos : state.route()) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("x", pos.getX());
            entry.putInt("y", pos.getY());
            entry.putInt("z", pos.getZ());
            route.add(entry);
        }
        tag.put("route", route);
        ListTag landings = new ListTag();
        for (AgentCaveRoute.Landing landing : state.landings()) {
            CompoundTag entry = new CompoundTag();
            entry.putLong("from", landing.from().asLong());
            entry.putLong("expected", landing.expected().asLong());
            entry.putLong("actual", landing.actual().asLong());
            landings.add(entry);
        }
        tag.put("landings", landings);
        goal.put("cave_route", tag);
    }

    private static AgentCaveRoute loadCaveRoute(CompoundTag goal) {
        if (!goal.contains("cave_route", Tag.TAG_COMPOUND)) return null;
        CompoundTag tag = goal.getCompound("cave_route");
        if (!tag.contains("phase", Tag.TAG_STRING) || !tag.contains("remaining", Tag.TAG_INT)
                || !tag.contains("route", Tag.TAG_LIST)) return null;
        ListTag list = tag.getList("route", Tag.TAG_COMPOUND);
        if (list.isEmpty() || list.size() > AgentCaveRoute.MAX_ROUTE_LENGTH) return null;
        List<BlockPos> route = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            if (!entry.contains("x", Tag.TAG_INT) || !entry.contains("y", Tag.TAG_INT)
                    || !entry.contains("z", Tag.TAG_INT)) return null;
            route.add(new BlockPos(entry.getInt("x"), entry.getInt("y"), entry.getInt("z")));
        }
        ListTag landingTags = tag.getList("landings", Tag.TAG_COMPOUND);
        if (landingTags.size() > AgentCaveRoute.MAX_ROUTE_LENGTH) return null;
        List<AgentCaveRoute.Landing> landings = new ArrayList<>();
        for (int i = 0; i < landingTags.size(); i++) {
            CompoundTag entry = landingTags.getCompound(i);
            if (!entry.contains("from", Tag.TAG_LONG) || !entry.contains("expected", Tag.TAG_LONG)
                    || !entry.contains("actual", Tag.TAG_LONG)) return null;
            landings.add(new AgentCaveRoute.Landing(BlockPos.of(entry.getLong("from")),
                    BlockPos.of(entry.getLong("expected")), BlockPos.of(entry.getLong("actual"))));
        }
        try {
            return new AgentCaveRoute(AgentCaveRoute.Phase.valueOf(tag.getString("phase")),
                    tag.getInt("remaining"), route.get(0), route,
                    tag.getInt("area_remaining"), tag.getString("return_reason"), landings,
                    tag.contains("search_origin", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("search_origin")) : route.getFirst());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static AgentGoal.Origin loadOrigin(CompoundTag tag) {
        if (!tag.contains("order_origin", Tag.TAG_COMPOUND)) return null;
        CompoundTag origin = tag.getCompound("order_origin");
        ResourceLocation dimension = ResourceLocation.tryParse(origin.getString("dimension"));
        if (dimension == null || !origin.contains("x", Tag.TAG_INT)
                || !origin.contains("y", Tag.TAG_INT) || !origin.contains("z", Tag.TAG_INT)) return null;
        return new AgentGoal.Origin(ResourceKey.create(Registries.DIMENSION, dimension),
                new BlockPos(origin.getInt("x"), origin.getInt("y"), origin.getInt("z")));
    }

    private static AgentGoalProgress.Contract loadContract(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return AgentGoalProgress.Contract.unverified("missing_contract");
        }
        List<AgentGoalProgress.Requirement> requirements = new ArrayList<>();
        ListTag list = tag.getList("requirements", Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            try {
                requirements.add(new AgentGoalProgress.Requirement(
                        entry.getString("item"), entry.getInt("count")));
            } catch (IllegalArgumentException ignored) {
                // 单条损坏的要求不能让整份存档无法加载；契约降级为未核验。
                return AgentGoalProgress.Contract.unverified("invalid_contract");
            }
        }
        String status = tag.getString("status");
        if (!AgentGoalProgress.CONTRACT_VERIFIED.equals(status) || requirements.isEmpty()) {
            String reason = tag.getString("reason");
            return AgentGoalProgress.Contract.unverified(
                    reason.isBlank() ? "invalid_contract" : reason);
        }
        return AgentGoalProgress.Contract.verified(requirements);
    }

    private static AgentGoalProgress.Baseline loadBaseline(CompoundTag tag) {
        if (tag == null || tag.isEmpty() || !tag.getBoolean("valid")) {
            String reason = tag == null ? "" : tag.getString("reason");
            return AgentGoalProgress.Baseline.unavailable(
                    reason.isBlank() ? "missing_baseline" : reason);
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        ListTag list = tag.getList("counts", Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            String item = entry.getString("item");
            int count = entry.getInt("count");
            if (!item.isBlank() && count > 0) {
                counts.put(item, count);
            }
        }
        return AgentGoalProgress.Baseline.of(counts);
    }

    private static List<AgentGoalProgress.Delivery> loadDeliveries(ListTag list) {
        List<AgentGoalProgress.Delivery> deliveries = new ArrayList<>();
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            UUID owner = parseUuid(entry.getString("owner"));
            UUID maid = parseUuid(entry.getString("maid"));
            String evidence = entry.getString("evidence");
            String goal = entry.getString("goal");
            String item = entry.getString("item");
            int count = entry.getInt("count");
            if (owner == null || maid == null || evidence.isBlank() || goal.isBlank()
                    || item.isBlank() || count <= 0) {
                continue;
            }
            deliveries.add(new AgentGoalProgress.Delivery(evidence, goal, owner, maid, item,
                    count, entry.getBoolean("removed")));
        }
        return deliveries;
    }

    /**
     * 完成证据只接受结构完整的条目；任何损坏/重复都整表丢弃，由观察侧保守显示
     * 未核验，而不是猜测完成。
     */
    private static List<AgentGoalProgress.ItemProgress> loadCompletionEvidence(ListTag list) {
        List<AgentGoalProgress.ItemProgress> evidence = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            String item = entry.getString("item");
            int required = entry.getInt("required");
            int startCount = entry.getInt("start_count");
            int currentCount = entry.getInt("current_count");
            int delivered = entry.getInt("delivered");
            int confirmed = entry.getInt("confirmed");
            int remaining = entry.getInt("remaining");
            boolean satisfied = entry.getBoolean("satisfied");
            if (item.isBlank() || required <= 0 || startCount < 0 || currentCount < 0
                    || delivered < 0 || confirmed < 0 || remaining < 0 || seen.put(item, true) != null) {
                return List.of();
            }
            evidence.add(new AgentGoalProgress.ItemProgress(item, required, startCount,
                    currentCount, delivered, confirmed, remaining, satisfied));
        }
        return evidence;
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
