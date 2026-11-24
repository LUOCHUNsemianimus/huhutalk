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

    /** 单个动作最多尝试的交互站位；首站失败后允许改走备选。 */
    static final int MAX_STAND_ATTEMPTS = 3;
    /** 单个动作最多启动的导航段数；中继、备选站位和合法重算共享此上限。 */
    static final int MAX_SEGMENTS = 8;
    /** 整个动作的存活上限（游戏刻）；到期稳定结束，不无限规划。 */
    static final long TIMEOUT_TICKS = 20L * 40L;
    /** 交互站位在目标周围的有界搜索半径。 */
    static final int STAND_RADIUS = 2;

    enum Interaction {
        CRAFT("craft"),
        MINE("mine"),
        GATHER_LOG("gather_log"),
        GATHER_STONE("gather_stone"),
        SMELT("smelt"),
        MILK("milk"),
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
            return this != MILK && !singleBlockOrder();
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

    private final ToolRequest toolRequest;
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
        this.toolRequest = toolRequest;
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
        json.append('}');
        return json.toString();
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
        if (interaction == null || target == null) {
            return false;
        }
        BlockPos exact = target.immutable();
        if (interaction == Interaction.SMELT) {
            return visible != null && visible.resources().stream().anyMatch(sample ->
                    sample != null && exact.equals(sample.position()) && "station".equals(sample.kind())
                            && "minecraft:furnace".equals(sample.id()))
                    || memory != null && memory.matching("station").stream().anyMatch(resource ->
                    exact.equals(resource.position()) && "minecraft:furnace".equals(resource.id()));
        }
        AgentResourceAction.Kind gatherKind = interaction.gatherKind();
        if (gatherKind != null) {
            String kind = gatherKind.id();
            return visible != null && visible.resources().stream().anyMatch(sample ->
                    sample != null && exact.equals(sample.position()) && kind.equals(sample.kind()))
                    || memory != null && memory.matching(kind).stream().anyMatch(resource ->
                    exact.equals(resource.position()));
        }
        if (interaction == Interaction.CRAFT) {
            if (rememberedTable != null && rememberedTable.equals(exact)) {
                return true;
            }
            if (visible != null) {
                for (AgentOreObservation.ResourceSample sample : visible.resources()) {
                    if (sample != null && exact.equals(sample.position())
                            && "station".equals(sample.kind())
                            && "minecraft:crafting_table".equals(sample.id())) {
                        return true;
                    }
                }
            }
            if (memory != null) {
                for (AgentResourceMemory.Resource resource : memory.matching("station")) {
                    if (exact.equals(resource.position())
                            && "minecraft:crafting_table".equals(resource.id())) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (visible != null) {
            for (AgentOreObservation.Sample sample : visible.ores()) {
                if (sample != null && exact.equals(sample.position())) {
                    return true;
                }
            }
        }
        if (memory != null) {
            for (AgentResourceMemory.Resource resource : memory.matching("iron")) {
                if (exact.equals(resource.position())) {
                    return true;
                }
            }
        }
        return false;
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
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -STAND_RADIUS; dx <= STAND_RADIUS; dx++) {
                for (int dz = -STAND_RADIUS; dz <= STAND_RADIUS; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    BlockPos stand = target.offset(dx, dy, dz);
                    if (!AgentScoutObservation.isUsableStand(level, stand)) {
                        continue;
                    }
                    Vec3 eye = new Vec3(stand.getX() + 0.5D, stand.getY() + eyeHeight,
                            stand.getZ() + 0.5D);
                    if (maid == null && eye.distanceToSqr(target.getCenter()) > reachSqr) {
                        continue;
                    }
                    boolean visible = maid != null ? AgentToolUse.hit(level, maid, eye, target, face, AgentResourceAction.MAX_REACH) != null : resourceSight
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

    private static int comparePositions(BlockPos left, BlockPos right) {
        int byX = Integer.compare(left.getX(), right.getX());
        if (byX != 0) {
            return byX;
        }
        int byY = Integer.compare(left.getY(), right.getY());
        return byY != 0 ? byY : Integer.compare(left.getZ(), right.getZ());
    }
}
