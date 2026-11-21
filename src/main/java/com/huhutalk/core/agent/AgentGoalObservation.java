package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 只读、有界的服务端观察。只访问女仆所在已加载维度的附近区块，不触发加载、
 * 不扫描全服、不读取玩家私有信息，也不产生任何“完成/进度”状态。
 */
final class AgentGoalObservation {

    /** 水平观察半径（格）。 */
    private static final int RADIUS = 4;
    /** 背包与线索列表的输出条数上限。 */
    private static final int MAX_ITEM_TYPES = 24;
    /** 单次最多读取的背包槽位，避免异常大的处理器放大成本。 */
    private static final int MAX_BACKPACK_SLOTS = 64;
    /** 单次工具结果的硬输出上限（字符）；新增配方/熔炉事实后仍保持有界。 */
    static final int MAX_OUTPUT_CHARS = 8192;
    /** 观察中最多展示的持久交付收据条数；超出只标记截断，不影响库存/进度计数。 */
    private static final int MAX_DELIVERY_RECEIPTS = 16;

    private AgentGoalObservation() {
    }

    static String build(AgentGoal goal, EntityMaid maid,
                        AgentNavigation action, AgentNavigation terminal,
                        String resourceActionJson, String activeSmeltJson,
                        AgentGoalProgress.Report progress) {
        if (!(maid.level() instanceof ServerLevel level)) {
            return AgentGoalJson.error("chunk_unavailable");
        }
        BlockPos origin = maid.blockPosition();
        if (!level.hasChunkAt(origin)) {
            return AgentGoalJson.error("chunk_unavailable");
        }

        StringBuilder json = new StringBuilder(1024);
        TreeSet<String> unknown = new TreeSet<>();
        // 与后台/期限判断使用同一主世界绝对游戏刻，避免跨维度 clock 差异。
        long now = level.getServer() == null
                ? level.getGameTime() : level.getServer().overworld().getGameTime();
        long ageTicks = Math.max(0L, now - goal.createdGameTime());

        String stage = goal.status().terminal() ? goal.status().jsonName() : progress.stage();
        json.append("{\"ok\":true,\"goal\":{\"id\":\"").append(AgentGoalJson.escape(goal.id()))
                .append("\",\"status\":\"").append(goal.status().jsonName())
                .append("\",\"stage\":\"").append(AgentGoalJson.escape(stage))
                .append("\",\"request\":\"").append(AgentGoalJson.escape(goal.requestText()))
                .append("\",\"dimension\":\"").append(AgentGoalJson.escape(goal.dimension().location().toString()))
                .append("\",\"age_ticks\":").append(ageTicks)
                .append(",\"status_reason\":\"").append(AgentGoalJson.escape(goal.statusReason()))
                .append("\",\"blocked_reason\":");
        if (goal.status().terminal()) {
            appendNullable(json, goal.statusReason());
        } else {
            appendNullable(json, progress.blockedReason());
        }
        appendContract(json, goal.contract());
        appendProgress(json, progress, goal.deliveries());
        json.append('}');

        json.append(",\"maid\":{\"uuid\":\"").append(AgentGoalJson.escape(maid.getUUID().toString()))
                .append("\",\"stable_id\":\"").append(AgentGoalJson.escape(goal.stableId()))
                .append("\",\"dimension\":\"").append(AgentGoalJson.escape(level.dimension().location().toString()))
                .append("\",\"position\":{\"x\":").append(origin.getX())
                .append(",\"y\":").append(origin.getY())
                .append(",\"z\":").append(origin.getZ()).append('}')
                .append(",\"day\":").append(level.isDay())
                .append(",\"local_light\":").append(level.getMaxLocalRawBrightness(origin))
                .append(",\"health\":{\"current\":").append(round(maid.getHealth()))
                .append(",\"max\":").append(round(maid.getMaxHealth())).append("}}");

        // 活动动作优先；没有活动动作时展示最近一次 terminal summary；都没有时为 null。
        json.append(",\"action\":");
        AgentNavigation shown = action != null ? action : terminal;
        if (shown == null) {
            json.append("null");
        } else {
            json.append(shown.toJson(now));
        }

        appendMainHand(json, maid);
        appendBackpack(json, maid, unknown);
        appendNearby(json, level, origin, unknown);
        appendScoutCandidates(json, level, origin, maid.getEyePosition(),
                AgentDecisionLoop.recentArrivals(level.getServer(), maid.getUUID(), goal.id()), unknown);
        AgentOreObservation.ResourceScan scan =
                AgentOreObservation.scanResources(level, origin, maid.getEyePosition());
        appendResources(json, scan, unknown);
        appendOres(json, scan.ironScan(), unknown);
        AgentCraftAction.appendCraftable(json, level, maid, unknown);
        // 最近一次生产动作与当前熔炉任务都是服务端真实事实；旧目标结果由服务层清空。
        json.append(",\"last_resource_action\":")
                .append(resourceActionJson == null ? "null" : resourceActionJson);
        json.append(",\"active_smelt\":")
                .append(activeSmeltJson == null ? "null" : activeSmeltJson);

        // 后台续跑的当前状态：waiting/blocked 明确展示，不能把没有动作的目标表现为正在工作。
        AgentDecisionLoop.Status decision = level.getServer() == null ? null
                : AgentDecisionLoop.statusFor(level.getServer(), maid.getUUID(), goal.id());
        json.append(",\"decision\":")
                .append(decision == null ? "{\"status\":\"unknown\"}" : decision.toJson());

        json.append(",\"unknown\":[");
        boolean first = true;
        for (String entry : unknown) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('"').append(AgentGoalJson.escape(entry)).append('"');
        }
        json.append("]}");

        String result = json.toString();
        if (result.length() > MAX_OUTPUT_CHARS) {
            // 超长时先省略环境字段；授权目标原话、冻结契约与每项数量/进度仍保留，
            // 并明确标记环境观察被截断。
            StringBuilder minimal = new StringBuilder(512);
            minimal.append("{\"ok\":true,\"truncated\":true,\"goal\":{\"id\":\"")
                    .append(AgentGoalJson.escape(goal.id()))
                    .append("\",\"status\":\"").append(goal.status().jsonName())
                    .append("\",\"stage\":\"").append(AgentGoalJson.escape(stage))
                    .append("\",\"request\":\"").append(AgentGoalJson.escape(goal.requestText()))
                    .append("\",\"status_reason\":\"")
                    .append(AgentGoalJson.escape(goal.statusReason())).append('"');
            appendContract(minimal, goal.contract());
            appendProgress(minimal, progress, goal.deliveries());
            minimal.append("},\"maid\":{\"dimension\":\"")
                    .append(AgentGoalJson.escape(level.dimension().location().toString()))
                    .append("\",\"position\":{\"x\":").append(origin.getX())
                    .append(",\"y\":").append(origin.getY()).append(",\"z\":").append(origin.getZ())
                    .append("},\"health\":{\"current\":").append(round(maid.getHealth()))
                    .append(",\"max\":").append(round(maid.getMaxHealth()))
                    .append("}},\"action\":\"unknown\",\"backpack\":\"unknown\",")
                    .append("\"nearby\":\"unknown\",\"scout_candidates\":\"unknown\",")
                    .append("\"ores\":\"unknown\",\"craftable\":\"unknown\",")
                    .append("\"active_smelt\":\"unknown\",")
                    .append("\"unknown\":[\"observation_truncated\"]}");
            return minimal.toString();
        }
        return result;
    }

    /** 冻结契约原样输出；未核验时不携带部分要求。 */
    private static void appendContract(StringBuilder json, AgentGoalProgress.Contract contract) {
        json.append(",\"contract\":{\"status\":\"")
                .append(AgentGoalJson.escape(contract.status()))
                .append("\",\"reason\":\"").append(AgentGoalJson.escape(contract.reason()))
                .append("\",\"requirements\":[");
        boolean first = true;
        for (AgentGoalProgress.Requirement requirement : contract.requirements()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"item\":\"").append(AgentGoalJson.escape(requirement.itemId()))
                    .append("\",\"required\":").append(requirement.count()).append('}');
        }
        json.append("]}");
    }

    /**
     * 服务端对账结果；verified=false 表示当前进度缺少有效证据，不是已完成。
     * 交付证据直接来自目标记录中持久化的收据，观察只读展示，不重新转移物品。
     */
    private static void appendProgress(StringBuilder json, AgentGoalProgress.Report progress,
                                       List<AgentGoalProgress.Delivery> deliveries) {
        List<AgentGoalProgress.Delivery> receipts = new ArrayList<>();
        if (deliveries != null) {
            for (AgentGoalProgress.Delivery delivery : deliveries) {
                if (delivery != null && delivery.count() > 0
                        && delivery.removedFromInventory()
                        && delivery.evidenceId() != null && !delivery.evidenceId().isBlank()
                        && delivery.itemId() != null && !delivery.itemId().isBlank()) {
                    receipts.add(delivery);
                }
            }
        }
        int shown = Math.min(receipts.size(), MAX_DELIVERY_RECEIPTS);
        json.append(",\"progress\":{\"verified\":").append(progress.verified())
                .append(",\"reason\":\"").append(AgentGoalJson.escape(progress.reason()))
                .append("\",\"count_scope\":\"").append(AgentGoalJson.escape(AgentGoalProgress.COUNT_SCOPE))
                .append("\",\"delivery_evidence\":\"")
                .append(receipts.isEmpty() ? "no_server_receipts" : "server_receipts")
                .append("\",\"delivery_receipt_count\":").append(receipts.size())
                .append(",\"delivery_receipts_truncated\":")
                .append(receipts.size() > MAX_DELIVERY_RECEIPTS)
                .append(",\"delivery_receipts\":[");
        for (int index = 0; index < shown; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentGoalProgress.Delivery receipt = receipts.get(index);
            json.append("{\"evidence\":\"").append(AgentGoalJson.escape(receipt.evidenceId()))
                    .append("\",\"item\":\"").append(AgentGoalJson.escape(receipt.itemId()))
                    .append("\",\"count\":").append(receipt.count()).append('}');
        }
        json.append("],\"required_total\":").append(progress.requiredTotal())
                .append(",\"confirmed_total\":").append(progress.confirmedTotal())
                .append(",\"complete\":").append(progress.complete())
                .append(",\"rejected_evidence\":").append(progress.rejectedEvidence())
                .append(",\"items\":[");
        boolean first = true;
        for (AgentGoalProgress.ItemProgress item : progress.items()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"item\":\"").append(AgentGoalJson.escape(item.itemId()))
                    .append("\",\"required\":").append(item.required())
                    .append(",\"start_count\":").append(item.startCount())
                    .append(",\"current_count\":").append(item.currentCount())
                    .append(",\"delivered\":").append(item.delivered())
                    .append(",\"confirmed\":").append(item.confirmed())
                    .append(",\"remaining\":").append(item.remaining())
                    .append(",\"satisfied\":").append(item.satisfied()).append('}');
        }
        json.append("]}");
    }

    private static void appendNullable(StringBuilder json, String value) {
        if (value == null || value.isBlank()) {
            json.append("null");
        } else {
            json.append('"').append(AgentGoalJson.escape(value)).append('"');
        }
    }

    /** 只读当前主手真实物品；空手也明确输出，便于模型先 equip 再 gather。 */
    private static void appendMainHand(StringBuilder json, EntityMaid maid) {
        ItemStack stack = maid.getMainHandItem();
        json.append(",\"main_hand\":{\"id\":\"")
                .append(stack.isEmpty() ? ""
                        : AgentGoalJson.escape(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()))
                .append("\",\"count\":").append(stack.getCount())
                .append(",\"damage\":").append(stack.isEmpty() ? -1 : stack.getDamageValue())
                .append(",\"max_damage\":").append(stack.isEmpty() ? -1 : stack.getMaxDamage())
                .append('}');
    }

    private static void appendBackpack(StringBuilder json, EntityMaid maid, TreeSet<String> unknown) {
        Object maybeHandler = maid.getAvailableBackpackInv();
        if (!(maybeHandler instanceof IItemHandler handler)) {
            json.append(",\"backpack\":\"unknown\"");
            unknown.add("backpack");
            return;
        }
        int totalSlots = handler.getSlots();
        int slotsToRead = Math.min(totalSlots, MAX_BACKPACK_SLOTS);
        boolean slotsTruncated = totalSlots > MAX_BACKPACK_SLOTS;
        Map<String, Integer> counts = new HashMap<>();
        int totalItems = 0;
        for (int slot = 0; slot < slotsToRead; slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (stack.isEmpty()) {
                continue;
            }
            totalItems += stack.getCount();
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
        });
        boolean truncated = entries.size() > MAX_ITEM_TYPES;
        if (truncated) {
            unknown.add("backpack.more_item_types");
        }
        if (slotsTruncated) {
            unknown.add("backpack.more_slots");
        }
        json.append(",\"backpack\":{\"slots_read\":").append(slotsToRead)
                .append(",\"slots_total\":").append(totalSlots)
                .append(",\"total_items\":").append(totalItems)
                .append(",\"distinct_types\":").append(counts.size())
                .append(",\"items\":[");
        int limit = Math.min(entries.size(), MAX_ITEM_TYPES);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                json.append(',');
            }
            Map.Entry<String, Integer> entry = entries.get(i);
            json.append("{\"id\":\"").append(AgentGoalJson.escape(entry.getKey()))
                    .append("\",\"count\":").append(entry.getValue()).append('}');
        }
        json.append("],\"truncated\":").append(truncated || slotsTruncated).append('}');
    }

    /**
     * 逐列采样女仆脚部周围已加载区块的原始方块状态：脚部/头部是否为空、脚部流体类型。
     * 只读取方块自身保存的状态，不把 {@link ServerLevel} 传给支撑、碰撞或形状方法，
     * 避免这些方法访问相邻位置而触发区块加载；结果不推断可行走、路径或可达性。
     */
    private static void appendNearby(StringBuilder json, ServerLevel level, BlockPos origin,
                                     TreeSet<String> unknown) {
        int columns = 0;
        int unavailable = 0;
        int feetAir = 0;
        int headAir = 0;
        int lava = 0;
        int water = 0;

        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                if (dx * dx + dz * dz > RADIUS * RADIUS) {
                    continue;
                }
                BlockPos feetPos = origin.offset(dx, 0, dz);
                BlockPos groundPos = feetPos.below();
                BlockPos headPos = feetPos.above();
                if (!level.hasChunkAt(groundPos) || !level.hasChunkAt(feetPos)
                        || !level.hasChunkAt(headPos)) {
                    unavailable++;
                    continue;
                }
                columns++;
                BlockState feet = level.getBlockState(feetPos);
                BlockState head = level.getBlockState(headPos);
                if (feet.isAir()) {
                    feetAir++;
                }
                if (head.isAir()) {
                    headAir++;
                }
                FluidState fluid = feet.getFluidState();
                if (fluid.is(FluidTags.LAVA)) {
                    lava++;
                } else if (fluid.is(FluidTags.WATER)) {
                    water++;
                }
            }
        }

        if (unavailable > 0) {
            unknown.add("nearby.chunks");
        }
        json.append(",\"nearby\":{\"radius\":").append(RADIUS)
                .append(",\"columns_sampled\":").append(columns)
                .append(",\"columns_unavailable\":").append(unavailable)
                .append(",\"feet_air_samples\":").append(feetAir)
                .append(",\"head_air_samples\":").append(headAir)
                .append(",\"lava_samples\":").append(lava)
                .append(",\"water_samples\":").append(water)
                .append(",\"sample_semantics\":\"raw loaded block-state samples around the maid's ")
                .append("foot level; not a path, walkability, support, or collision result\"}");
    }

    /**
     * 追加少量已加载、可见且有支撑的落脚候选。候选只用于扩大观察方向，不是可达或保留承诺；
     * 模型选择后仍走普通 navigate 的原有路径、距离、预算和回执。
     */
    private static void appendScoutCandidates(StringBuilder json, ServerLevel level, BlockPos origin,
                                              Vec3 eye,
                                              List<BlockPos> recentArrivals,
                                              TreeSet<String> unknown) {
        AgentScoutObservation.Scan scan = AgentScoutObservation.scan(level, origin, eye, recentArrivals);
        if (scan.unloadedColumns() > 0) {
            unknown.add("scout_candidates.chunks");
        }
        json.append(",\"scout_candidates\":{\"min_distance\":")
                .append(AgentScoutObservation.MIN_DISTANCE)
                .append(",\"max_distance\":").append(AgentScoutObservation.MAX_DISTANCE)
                .append(",\"max_candidates\":").append(AgentScoutObservation.MAX_CANDIDATES)
                .append(",\"columns_sampled\":").append(scan.columnsSampled())
                .append(",\"unloaded_columns\":").append(scan.unloadedColumns())
                .append(",\"candidates\":[");
        boolean first = true;
        for (BlockPos pos : scan.candidates()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"x\":").append(pos.getX())
                    .append(",\"y\":").append(pos.getY())
                    .append(",\"z\":").append(pos.getZ()).append('}');
        }
        json.append("],\"sample_semantics\":\"bounded loaded surface footholds with empty feet/head, ")
                .append("solid non-fluid support, no obvious dangerous floor, and a conservative ")
                .append("line of sight from the maid's eyes; not reachable, walkable, reserved, or ")
                .append("path-validated; navigation still checks the route\"}");
    }

    /**
     * 追加有界、保守可见的原木/石头/工作台熔炉样本。只输出已加载区块中与女仆眼睛之间
     * 满足空气通道的方块；遮挡样本不输出，也不提供候选计数。
     */
    private static void appendResources(StringBuilder json, AgentOreObservation.ResourceScan scan,
                                        TreeSet<String> unknown) {
        if (scan.unloadedPositions() > 0) {
            unknown.add("resources.chunks");
        }
        if (scan.scanTruncated()) {
            unknown.add("resources.more_positions");
        }
        if (scan.resourcesTruncated()) {
            unknown.add("resources.more_visible");
        }
        if (scan.partial()) {
            unknown.add("resources.partial");
        }
        json.append(",\"resources\":{\"horizontal_radius\":").append(AgentOreObservation.HORIZONTAL_RADIUS)
                .append(",\"vertical_radius\":").append(AgentOreObservation.VERTICAL_RADIUS)
                .append(",\"max_logs\":").append(AgentOreObservation.MAX_LOGS)
                .append(",\"max_stone\":").append(AgentOreObservation.MAX_STONE)
                .append(",\"max_stations\":").append(AgentOreObservation.MAX_STATIONS)
                .append(",\"positions_inspected\":").append(scan.positionsInspected())
                .append(",\"chunks_read\":").append(scan.chunksRead())
                .append(",\"unloaded_positions\":").append(scan.unloadedPositions())
                .append(",\"samples\":[");
        boolean first = true;
        for (AgentOreObservation.ResourceSample sample : scan.resources()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            BlockPos pos = sample.position();
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(sample.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(sample.id()))
                    .append("\",\"position\":{\"x\":").append(pos.getX())
                    .append(",\"y\":").append(pos.getY())
                    .append(",\"z\":").append(pos.getZ()).append("}}");
        }
        json.append("],\"sample_semantics\":\"bounded loaded log/vanilla-stone/crafting-table/")
                .append("furnace block states with a clear conservative air corridor from the ")
                .append("maid's eyes; occluded samples are omitted; not reachable or obtained\"}");
    }

    /**
     * 追加有界铁矿发现结果。只包含已加载区块中、且与女仆眼睛之间满足保守空气通道的样本；
     * 被遮挡或无法确认视线的方块不会出现，也不产生候选/遮挡计数。只有采样位置所在区块
     * 未加载或触发固定预算时才通过 unknown 明确标记缺失信息。
     */
    private static void appendOres(StringBuilder json, AgentOreObservation.Scan scan,
                                   TreeSet<String> unknown) {
        if (scan.unloadedPositions() > 0) {
            unknown.add("ores.chunks");
        }
        if (scan.scanTruncated()) {
            unknown.add("ores.more_positions");
        }
        if (scan.resultsTruncated()) {
            unknown.add("ores.more_visible");
        }
        if (scan.partial()) {
            unknown.add("ores.partial");
        }
        json.append(",\"ores\":{\"horizontal_radius\":").append(AgentOreObservation.HORIZONTAL_RADIUS)
                .append(",\"vertical_radius\":").append(AgentOreObservation.VERTICAL_RADIUS)
                .append(",\"positions_inspected\":").append(scan.positionsInspected())
                .append(",\"max_positions\":").append(AgentOreObservation.MAX_POSITIONS)
                .append(",\"chunks_read\":").append(scan.chunksRead())
                .append(",\"max_samples\":").append(AgentOreObservation.MAX_RESULTS)
                .append(",\"unloaded_positions\":").append(scan.unloadedPositions())
                .append(",\"partial\":").append(scan.partial())
                .append(",\"samples\":[");
        boolean first = true;
        for (AgentOreObservation.Sample sample : scan.samples()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            BlockPos pos = sample.position();
            json.append("{\"id\":\"").append(AgentGoalJson.escape(sample.id()))
                    .append("\",\"position\":{\"x\":").append(pos.getX())
                    .append(",\"y\":").append(pos.getY())
                    .append(",\"z\":").append(pos.getZ()).append("}}");
        }
        json.append("],\"sample_semantics\":\"loaded iron-ore block states with a clear conservative ")
                .append("air corridor from the maid's eyes; occluded or unconfirmed lines are ")
                .append("omitted without a candidate count; not reachable, mineable, reserved, or ")
                .append("obtained\"}");
    }

    private static double round(float value) {
        return Math.round(value * 10.0F) / 10.0D;
    }
}
