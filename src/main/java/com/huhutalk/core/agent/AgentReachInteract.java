package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 一次“到达明确目标并交互”的服务端动作句柄。
 *
 * <p>它只保存已经由调用方校验并绑定的目标事实：目标方块、维度、交互类型、配方和动作
 * 代次。导航仍由 {@link AgentGoalService} 按现有单段距离、路径、站位与失败记忆推进；
 * 本类只负责有限段数、有限站位尝试和一次性的交互终态。任何世界写入或背包变化都不在
 * 本类里发生，而由现有 {@link AgentCraftAction} / {@link AgentResourceAction} 入口完成。</p>
 */
final class AgentReachInteract {
    private BlockPos movingTargetAtDispatch;
    BlockPos orderRouteOrigin;

    void bindMovingTarget(BlockPos position) {
        movingTargetAtDispatch = position.immutable();
    }

    boolean movingTargetChanged(BlockPos position) {
        return movingTargetAtDispatch != null && movingTargetAtDispatch.distSqr(position) > 16;
    }

    /** 单个动作最多尝试的交互站位；首站失败后允许改走备选。 */
    static final int MAX_STAND_ATTEMPTS = 3;
    /** 单个动作最多启动的导航段数；中继、备选站位和合法重算共享此上限。 */
    static final int MAX_SEGMENTS = 24;
    /** 整个动作的存活上限（游戏刻）；到期稳定结束，不无限规划。 */
    static final long TIMEOUT_TICKS = 20L * 120L;
    /** 交互站位在目标周围的有界搜索半径。 */
    static final int STAND_RADIUS = 2;

    enum Interaction {
        CRAFT("craft"),
        MINE("mine"),
        GATHER_LOG("gather_log"),
        GATHER_STONE("gather_stone"),
        SMELT("smelt"),
        MILK("milk"),
        HUNT("hunt"),
        HARVEST_CROP("harvest_crop"),
        PLACE_BLOCK("place_block"),
        BREAK_BLOCK("break_block"),
        USE_ITEM_ON_BLOCK("use_item_on_block");

        private final String id;

        Interaction(String id) {
            this.id = id;
        }

        String id() {
            return id;
        }

        AgentResourceAction.Kind gatherKind() {
            return switch (this) {
                case GATHER_LOG -> AgentResourceAction.Kind.LOG;
                case GATHER_STONE -> AgentResourceAction.Kind.STONE;
                default -> null;
            };
        }

        boolean permitsUnboundRequest() {
            return !animal() && !singleBlockOrder();
        }

        boolean animal() {
            return this == MILK || this == HUNT;
        }

        static String unboundInteractionIds() {
            return java.util.Arrays.stream(values()).filter(Interaction::permitsUnboundRequest)
                    .map(Interaction::id).collect(java.util.stream.Collectors.joining(", "));
        }

        boolean needsRecipe() {
            return this == CRAFT;
        }

        boolean singleBlockOrder() {
            return this == PLACE_BLOCK || this == BREAK_BLOCK;
        }

        static Interaction fromId(String id) {
            if (id == null || id.isBlank()) {
                return null;
            }
            String normalized = id.trim().toLowerCase(Locale.ROOT);
            for (Interaction interaction : values()) {
                if (interaction.id.equals(normalized)) {
                    return interaction;
                }
            }
            return null;
        }
    }

    enum Status {
        RUNNING,
        SUCCEEDED,
        BLOCKED,
        CANCELLED
    }

    record ToolRequest(InteractionHand hand, Direction face, String expectedItem, String expectedBlock) {
        ToolRequest(InteractionHand hand, Direction face, String expectedItem) {
            this(hand, face, expectedItem, null);
        }
        static ToolRequest parse(String hand, String face, String item) {
            return parse(hand, face, item, null);
        }

        static ToolRequest parse(String hand, String face, String item, String expectedBlock) {
            if (expectedBlock != null) {
                var id = net.minecraft.resources.ResourceLocation.tryParse(expectedBlock);
                if (id == null || !id.toString().equals(expectedBlock)) throw new IllegalArgumentException("invalid_expected_block");
            }
            InteractionHand parsedHand = switch (hand == null ? "main_hand" : hand) {
                case "main_hand" -> InteractionHand.MAIN_HAND;
                case "off_hand" -> InteractionHand.OFF_HAND;
                default -> throw new IllegalArgumentException("invalid_hand");
            };
            Direction parsedFace = null;
            if (face != null) {
                parsedFace = Direction.byName(face);
                if (parsedFace == null) throw new IllegalArgumentException("invalid_face");
            }
            return new ToolRequest(parsedHand, parsedFace, item, expectedBlock);
        }
    }

    private final String boundBlockId;
    private final ToolRequest toolRequest;
    private final Integer targetNumber;
    private final String targetKind;
    private final String targetPurpose;
    /** 编号解析时提示坐标是否匹配：no_hint / hint_matched / hint_corrected。 */
    private final String targetSelection;
    private final String actionId;
    private final String goalId;
    private final UUID maidUuid;
    private final ResourceKey<Level> dimension;
    private final Interaction interaction;
    private final BlockPos target;
    private final String recipe;
    private final String item;
    private final String fuel;
    private final UUID entityId;
    private final long startGameTime;
    private final List<BlockPos> attemptedStands = new ArrayList<>();
    private final List<BlockPos> attemptedRelays = new ArrayList<>();
    private double bestRelayDistance = Double.POSITIVE_INFINITY;
    private boolean relayAllowance = true;
    private boolean relayExhausted;
    private boolean relaySegment;
    private AgentNavigation segment;
    private Status status = Status.RUNNING;
    private String reason = "running";
    private long endGameTime = -1L;
    private int segments;
    private int segmentsDispatched;
    private int segmentsArrived;
    private String lastSegmentFailure = "";
    private boolean interactionAttempted;
    private int toolAttempts;
    private long confirmationStarted = -1L;
    private long lastToolObservation = -1L;
    private final List<String> toolObservations = new ArrayList<>();
    private final List<String> toolResults = new ArrayList<>();

    AgentReachInteract(String actionId, String goalId, UUID maidUuid,
                       ResourceKey<Level> dimension, Interaction interaction, BlockPos target,
                       String recipe, long startGameTime) {
        this(actionId, goalId, maidUuid, dimension, interaction, target, recipe, null, null, startGameTime);
    }

    AgentReachInteract(String actionId, String goalId, UUID maidUuid,
                       ResourceKey<Level> dimension, Interaction interaction, BlockPos target,
                       String recipe, String item, String fuel, long startGameTime) {
        this(actionId, goalId, maidUuid, dimension, interaction, target, recipe, item, fuel, null, startGameTime);
    }

    AgentReachInteract(String actionId, String goalId, UUID maidUuid,
                       ResourceKey<Level> dimension, Interaction interaction, BlockPos target,
                       String recipe, String item, String fuel, UUID entityId, long startGameTime) {
        this(actionId, goalId, maidUuid, dimension, interaction, target, recipe, item, fuel, entityId, null, startGameTime);
    }

    AgentReachInteract(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                       Interaction interaction, BlockPos target, String recipe, String item, String fuel,
                       UUID entityId, ToolRequest toolRequest, long startGameTime) {
        this(actionId, goalId, maidUuid, dimension, interaction, target, recipe, item, fuel, entityId, toolRequest, null, startGameTime);
    }

    AgentReachInteract(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                       Interaction interaction, BlockPos target, String recipe, String item, String fuel,
                       UUID entityId, ToolRequest toolRequest, String boundBlockId, long startGameTime) {
        this(actionId, goalId, maidUuid, dimension, interaction, target, recipe, item, fuel, entityId,
                toolRequest, boundBlockId, null, null, null, startGameTime);
    }

    AgentReachInteract(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                       Interaction interaction, BlockPos target, String recipe, String item, String fuel,
                       UUID entityId, ToolRequest toolRequest, String boundBlockId,
                       Integer targetNumber, String targetKind, String targetPurpose,
                       long startGameTime) {
        this(actionId, goalId, maidUuid, dimension, interaction, target, recipe, item, fuel, entityId,
                toolRequest, boundBlockId, targetNumber, targetKind, targetPurpose, startGameTime, null);
    }

    AgentReachInteract(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                       Interaction interaction, BlockPos target, String recipe, String item, String fuel,
                       UUID entityId, ToolRequest toolRequest, String boundBlockId,
                       Integer targetNumber, String targetKind, String targetPurpose,
                       long startGameTime, String targetSelection) {
        this.boundBlockId = boundBlockId;
        this.toolRequest = toolRequest;
        this.targetNumber = targetNumber;
        this.targetKind = targetKind;
        this.targetPurpose = targetPurpose;
        this.targetSelection = targetSelection;
        this.actionId = actionId;
        this.goalId = goalId;
        this.maidUuid = maidUuid;
        this.dimension = dimension;
        this.interaction = interaction;
        this.target = target.immutable();
        this.recipe = recipe == null ? "" : recipe;
        this.item = item;
        this.fuel = fuel;
        this.entityId = entityId;
        this.startGameTime = startGameTime;
    }

    ToolRequest toolRequest() { return toolRequest; }

    String boundBlockId() { return boundBlockId; }

    Integer targetNumber() { return targetNumber; }

    String targetKind() { return targetKind; }

    String targetPurpose() { return targetPurpose; }

    String item() {
        return item;
    }

    String fuel() {
        return fuel;
    }

    UUID entityId() {
        return entityId;
    }

    String actionId() {
        return actionId;
    }

    String goalId() {
        return goalId;
    }

    UUID maidUuid() {
        return maidUuid;
    }

    ResourceKey<Level> dimension() {
        return dimension;
    }

    Interaction interaction() {
        return interaction;
    }

    BlockPos target() {
        return target;
    }

    String recipe() {
        return recipe;
    }

    long startGameTime() {
        return startGameTime;
    }

    boolean running() {
        return status == Status.RUNNING;
    }

    Status status() {
        return status;
    }

    String reason() {
        return reason;
    }

    /** 句柄是否仍属于同一个目标代次、女仆和维度。 */
    boolean matches(AgentGoal goal) {
        return goal != null
                && goal.id().equals(goalId)
                && goal.maidUuid().equals(maidUuid)
                && goal.dimension().equals(dimension);
    }

    AgentNavigation segment() {
        return segment;
    }

    void attachSegment(AgentNavigation navigation) {
        this.segment = navigation;
    }

    private double horizontalDistance(BlockPos position) {
        double dx = (double) position.getX() - target.getX();
        double dz = (double) position.getZ() - target.getZ();
        return dx * dx + dz * dz;
    }

    boolean relayAvailable() { return !relayExhausted; }

    boolean permitsRelay(BlockPos position) {
        return !relayExhausted && !triedRelay(position)
                && (relayAllowance || horizontalDistance(position) < bestRelayDistance);
    }

    boolean relayProgressRejects(BlockPos position) {
        return !relayAllowance && !triedRelay(position)
                && (relayExhausted || horizontalDistance(position) >= bestRelayDistance);
    }

    boolean triedRelay(BlockPos position) { return attemptedRelays.contains(position); }

    void relayAttempt(BlockPos position) { attemptedRelays.add(position.immutable()); }

    void bindRelaySegment(boolean relay, BlockPos actualStart) {
        relaySegment = relay;
        if (relay && actualStart != null) {
            bestRelayDistance = Math.min(bestRelayDistance, horizontalDistance(actualStart));
        } else if (relay && bestRelayDistance == Double.POSITIVE_INFINITY) {
            relayExhausted = true;
        }
    }

    void observeRelayArrival(AgentNavigation.Status result, BlockPos actualFeet) {
        if (relaySegment && result == AgentNavigation.Status.ARRIVED && actualFeet != null) {
            if (horizontalDistance(actualFeet) < bestRelayDistance) {
                bestRelayDistance = horizontalDistance(actualFeet);
                relayAllowance = true;
            } else {
                if (!relayAllowance) relayExhausted = true;
                relayAllowance = false;
            }
        }
        relaySegment = false;
    }

    AgentNavigation detachSegment() {
        AgentNavigation current = segment;
        segment = null;
        return current;
    }

    boolean ownsNavigation(AgentNavigation navigation) {
        return navigation != null && segment == navigation;
    }

    /** 只允许有限个真实导航段；调用方在启动前检查。 */
    boolean canStartSegment() {
        return status == Status.RUNNING && segments < MAX_SEGMENTS;
    }

    void countSegment() {
        segments++;
    }

    int segments() {
        return segments;
    }

    void segmentDispatched() { segmentsDispatched++; }

    void segmentFinished(AgentNavigation.Status status, String reason) {
        if (status == AgentNavigation.Status.ARRIVED) {
            segmentsArrived++;
        } else if (reason != null) {
            lastSegmentFailure = reason;
        }
    }

    void segmentRejected(String reason) { lastSegmentFailure = reason == null ? "" : reason; }

    /**
     * 登记一次交互站位尝试。重复坐标不再消耗额度；超过上限后返回 false，供调用方
     * 收口为稳定的 all_stands_failed，而不是继续找新点。
     */
    boolean tryStand(BlockPos stand) {
        if (status != Status.RUNNING || stand == null) {
            return false;
        }
        BlockPos immutable = stand.immutable();
        if (attemptedStands.contains(immutable)) {
            return false;
        }
        if (attemptedStands.size() >= MAX_STAND_ATTEMPTS) {
            return false;
        }
        attemptedStands.add(immutable);
        return true;
    }

    int standsTried() {
        return attemptedStands.size();
    }

    List<BlockPos> attemptedStands() {
        return List.copyOf(attemptedStands);
    }

    boolean triedStand(BlockPos stand) {
        return stand != null && attemptedStands.contains(stand.immutable());
    }

    /** 一次动作只允许进入真实交互入口一次，成功后重复 tick 不会再次合成/破坏。 */
    boolean beginInteraction() {
        if (status != Status.RUNNING || interactionAttempted) {
            return false;
        }
        interactionAttempted = true;
        return true;
    }

    boolean beginToolAttempt() {
        if (status != Status.RUNNING || toolAttempts >= 2) return false;
        toolAttempts++;
        return true;
    }

    long confirmationStarted() { return confirmationStarted; }
    void recordToolResult(String json, boolean success, long now) {
        toolResults.add(json == null ? "null" : json);
        if (success) {
            confirmationStarted = now;
            lastToolObservation = now;
            toolObservations.add("{\"tick\":" + now + ",\"block\":\""
                    + AgentGoalJson.escape(toolRequest.expectedBlock()) + "\",\"rollback\":false}");
        }
    }
    void observeToolBlock(String block, long now, boolean rollback) {
        if (confirmationStarted >= 0 && lastToolObservation >= 0 && now - lastToolObservation > 1) {
            confirmationStarted = now;
        }
        lastToolObservation = now;
        if (toolObservations.isEmpty() || rollback) {
            toolObservations.add("{\"tick\":" + now + ",\"block\":\"" + AgentGoalJson.escape(block)
                    + "\",\"rollback\":" + rollback + "}");
        }
    }

    boolean interactionAttempted() {
        return interactionAttempted;
    }

    boolean expired(long now) {
        return now - startGameTime > TIMEOUT_TICKS;
    }

    boolean cannotPlanFurther(long now) {
        return expired(now) || (!interactionAttempted && segments >= MAX_SEGMENTS);
    }

    void finish(Status terminalStatus, String terminalReason, long now) {
        if (status != Status.RUNNING || terminalStatus == null || terminalStatus == Status.RUNNING) {
            return;
        }
        this.status = terminalStatus;
        this.reason = terminalReason == null || terminalReason.isBlank()
                ? "unspecified" : terminalReason;
        this.endGameTime = Math.max(startGameTime, now);
        this.segment = null;
    }

    String acceptedJson() {
        StringBuilder json = new StringBuilder(256);
        json.append("{\"ok\":true,\"status\":\"accepted\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goalId))
                .append("\",\"action_id\":\"").append(AgentGoalJson.escape(actionId))
                .append("\",\"interaction\":\"").append(interaction.id())
                .append("\",\"target\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ())
                .append("},\"dimension\":\"")
                .append(AgentGoalJson.escape(dimension.location().toString())).append('"');
        if (interaction.needsRecipe()) {
            json.append(",\"recipe\":\"").append(AgentGoalJson.escape(recipe)).append('"');
        }
        if (entityId != null) {
            json.append(",\"entity_uuid\":\"").append(entityId).append('"');
        }
        appendTargetIdentity(json);
        json.append('}');
        return json.toString();
    }

    /** 回执附带最终对象来源、编号与用途；旧坐标请求仍标明 request_coordinates。 */
    private void appendTargetIdentity(StringBuilder json) {
        json.append(",\"position_source\":\"")
                .append(targetNumber == null ? "request_coordinates" : "numbered_lookup").append('"');
        if (targetNumber == null) {
            return;
        }
        json.append(",\"target_number\":").append(targetNumber);
        if (targetKind != null) {
            json.append(",\"target_kind\":\"").append(AgentGoalJson.escape(targetKind)).append('"');
        }
        if (targetPurpose != null) {
            json.append(",\"target_purpose\":\"").append(AgentGoalJson.escape(targetPurpose)).append('"');
        }
        if (targetSelection != null) {
            json.append(",\"target_selection\":\"").append(AgentGoalJson.escape(targetSelection)).append('"');
        }
    }

    /** 观察中的动作句柄；running 带剩余刻数，终态保留稳定结束原因。 */
    String toJson(long now) {
        long end = endGameTime >= 0L ? endGameTime : now;
        long elapsed = Math.max(0L, end - startGameTime);
        StringBuilder json = new StringBuilder(384);
        json.append("{\"action_id\":\"").append(AgentGoalJson.escape(actionId))
                .append("\",\"goal_id\":\"").append(AgentGoalJson.escape(goalId))
                .append("\",\"status\":\"").append(status.name().toLowerCase(Locale.ROOT))
                .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason))
                .append("\",\"interaction\":\"").append(interaction.id())
                .append("\",\"target\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ())
                .append("},\"dimension\":\"")
                .append(AgentGoalJson.escape(dimension.location().toString())).append('"');
        appendTargetIdentity(json);
        if (entityId != null) json.append(",\"entity_uuid\":\"").append(entityId).append('"');
        if (interaction.needsRecipe()) {
            json.append(",\"recipe\":\"").append(AgentGoalJson.escape(recipe)).append('"');
        }
        json.append(",\"segments\":").append(segments)
                .append(",\"segments_dispatched\":").append(segmentsDispatched)
                .append(",\"segments_arrived\":").append(segmentsArrived)
                .append(",\"segment_classification\":\"")
                .append(segmentsDispatched == 0 ? "none_dispatched"
                        : segmentsArrived == 0 ? "dispatched_not_arrived" : "arrived")
                .append("\",\"last_segment_failure\":\"")
                .append(AgentGoalJson.escape(lastSegmentFailure)).append('"')
                .append(",\"max_segments\":").append(MAX_SEGMENTS)
                .append(",\"stands_tried\":").append(attemptedStands.size())
                .append(",\"max_stand_attempts\":").append(MAX_STAND_ATTEMPTS)
                .append(",\"elapsed_ticks\":").append(elapsed)
                .append(",\"timeout_ticks\":").append(TIMEOUT_TICKS);
        if (status == Status.RUNNING && !expired(now)) {
            json.append(",\"remaining_ticks\":").append(TIMEOUT_TICKS - elapsed);
        }
        return json.append('}').toString();
    }

    /**
     * 领取已知位置前的纯坐标授权：只承认本目标/维度已有的当前可见样本、资源记忆或
     * 自放工作台。它不读取目标坐标现在的方块状态，因此未见目标只能得到同一拒绝原因，
     * 不会泄露该位置是铁矿还是普通石。
     */
    static boolean knownTarget(Interaction interaction, BlockPos target,
                               AgentOreObservation.ResourceScan visible,
                               AgentResourceMemory.State memory,
                               BlockPos rememberedTable) {
        return knownTargetId(interaction, target, visible, memory, rememberedTable) != null;
    }

    /** The same evidence that authorizes the request supplies its immutable block identity. */
    static String knownTargetId(Interaction interaction, BlockPos target,
                                AgentOreObservation.ResourceScan visible,
                                AgentResourceMemory.State memory, BlockPos rememberedTable) {
        if (interaction == null || target == null) return null;
        String kind = interaction.gatherKind() != null ? interaction.gatherKind().id()
                : interaction == Interaction.CRAFT || interaction == Interaction.SMELT ? "station" : "iron";
        String requiredId = interaction == Interaction.CRAFT ? "minecraft:crafting_table"
                : interaction == Interaction.SMELT ? "minecraft:furnace" : null;
        if (visible != null) {
            if ("iron".equals(kind)) {
                for (var sample : visible.ores()) {
                    if (sample != null && target.equals(sample.position())) return sample.id();
                }
            } else {
                for (var sample : visible.resources()) {
                    if (sample != null && target.equals(sample.position()) && kind.equals(sample.kind())
                            && (requiredId == null || requiredId.equals(sample.id()))) return sample.id();
                }
            }
        }
        if (memory != null) {
            for (var resource : memory.matching(kind)) {
                if (target.equals(resource.position()) && (requiredId == null || requiredId.equals(resource.id())))
                    return resource.id();
            }
        }
        return interaction == Interaction.CRAFT && target.equals(rememberedTable) ? requiredId : null;
    }

    static String knownOreId(BlockPos target, AgentOreObservation.ResourceScan visible,
                             AgentResourceMemory.State memory) {
        for (var sample : visible.resources()) {
            if ("ore".equals(sample.kind()) && target.equals(sample.position())) return sample.id();
        }
        if (memory != null) {
            for (var resource : memory.matching("ore")) {
                if (target.equals(resource.position())) return resource.id();
            }
        }
        return null;
    }

    /** 终态回执附上真实生产动作 JSON；结果仍由现有合成/采集入口生成。 */
    String terminalJson(long now, String resultJson) {
        String base = toJson(now);
        String targetState = "target_removed".equals(reason) ? "removed"
                : toolRequest != null && toolRequest.expectedBlock() != null
                ? (lastToolObservation >= 0 ? "confirmed" : "not_reconfirmed")
                : interactionAttempted || toolAttempts > 0 ? "confirmed" : "not_reconfirmed";
        return base.substring(0, base.length() - 1)
                + ",\"target_state\":\"" + targetState + "\""
                + (status == Status.BLOCKED ? ",\"next_capabilities\":[\"observe\",\"navigate\",\"select_known_target\"]" : "")
                + (toolRequest != null && toolRequest.expectedBlock() != null
                ? ",\"expected_block\":\"" + AgentGoalJson.escape(toolRequest.expectedBlock()) + "\",\"tool_attempts\":" + toolAttempts
                + ",\"confirmation_started\":" + confirmationStarted + ",\"last_observation_tick\":" + lastToolObservation
                + ",\"tool_observations\":[" + String.join(",", toolObservations) + "]"
                + ",\"tool_results\":[" + String.join(",", toolResults) + "]" : "")
                + ",\"result\":" + (resultJson == null ? "null" : resultJson) + "}";
    }

    /**
     * 目标周围少量真实可站、视线和触及都成立的交互站位。只读取已加载区块；候选顺序
     * 稳定，不承诺可达，实际导航仍逐段复核路径和失败记忆。
     */
    static List<BlockPos> standCandidates(ServerLevel level, BlockPos target, boolean resourceSight,
                                         double eyeHeight) {
        return standCandidates(level, target, resourceSight, eyeHeight, null, null);
    }

    static List<BlockPos> standCandidates(ServerLevel level, BlockPos target, boolean resourceSight,
                                         double eyeHeight, EntityMaid maid, Direction face) {
        if (level == null || target == null) {
            return List.of();
        }
        List<BlockPos> candidates = new ArrayList<>();
        double reachSqr = AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH;
        for (int dy = -2; dy <= 1; dy++) {
            for (int dx = -STAND_RADIUS; dx <= STAND_RADIUS; dx++) {
                for (int dz = -STAND_RADIUS; dz <= STAND_RADIUS; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    BlockPos stand = target.offset(dx, dy, dz);
                    double height = AgentScoutObservation.standHeight(level, stand);
                    if (!Double.isFinite(height)) {
                        continue;
                    }
                    Vec3 eye = new Vec3(stand.getX() + 0.5D, height + eyeHeight,
                            stand.getZ() + 0.5D);
                    if (maid == null && eye.distanceToSqr(target.getCenter()) > reachSqr) {
                        continue;
                    }
                    boolean visible = maid != null ? AgentToolUse.hit(level, maid, eye, target, face, AgentResourceAction.MAX_REACH) != null
                            && (!resourceSight || AgentOreObservation.isVisibleResource(level, eye, target)) : resourceSight
                            ? AgentOreObservation.isVisibleResource(level, eye, target)
                            : AgentOreObservation.isVisibleTarget(level, eye, target);
                    if (visible) {
                        candidates.add(stand.immutable());
                    }
                }
            }
        }
        candidates.sort(Comparator
                .comparingInt((BlockPos stand) -> stand.getY() == target.getY() ? 0 : 1)
                .thenComparing((left, right) -> comparePositions(left, right)));
        return List.copyOf(candidates);
    }

    static AgentResourceMemory.ReachGeometry logReachGeometry(ServerLevel level, BlockPos target,
                                                                BlockPos feet, double eyeHeight) {
        boolean targetLoaded = level.isInWorldBounds(target) && AgentNavigation.isChunkLoaded(level, target);
        List<BlockPos> stands = targetLoaded ? standCandidates(level, target, true, eyeHeight) : List.of();
        List<Boolean> local = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos pos = feet.offset(dx, dy, dz);
                    boolean loaded = level.isInWorldBounds(pos) && AgentNavigation.isChunkLoaded(level, pos);
                    local.add(loaded && AgentScoutObservation.isUsableStand(level, pos));
                    if (!loaded) {
                        local.add(false);
                    } else {
                        var state = level.getBlockState(pos);
                        local.add(state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty());
                    }
                }
            }
        }
        return new AgentResourceMemory.ReachGeometry(stands, local, targetLoaded);
    }

    private static int comparePositions(BlockPos left, BlockPos right) {
        int byX = Integer.compare(left.getX(), right.getX());
        if (byX != 0) {
            return byX;
        }
        int byY = Integer.compare(left.getY(), right.getY());
        return byY != 0 ? byY : Integer.compare(left.getZ(), right.getZ());
    }
}
