package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 单个服务端导航动作的有界状态与路径语义。
 *
 * <p>动作只保存建立时校验过的事实和女仆原版导航实际使用的路径引用。它不迁移家点、
 * 不传送、不加载区块：路径由 {@link PathNavigation#createPath} 在已加载地形上生成，
 * 且每个节点必须能通过 {@code getChunkNow} 读到。动作的生命周期独立于某个 LLM
 * 回调；回调只用于接受操作。</p>
 */
final class AgentNavigation {

    /** 目标与女仆的最大直线距离（格）。 */
    static final double MAX_TARGET_DISTANCE = 12.0D;
    /** 动作存活上限（游戏刻）。 */
    static final int TIMEOUT_TICKS = 200;
    static final int LANDING_TICKS = 8;

    enum Status {
        RUNNING,
        ARRIVED,
        LANDED,
        BLOCKED,
        CANCELLED
    }

    private final String actionId;
    private final String goalId;
    private final UUID maidUuid;
    private final ResourceKey<Level> dimension;
    private final BlockPos target;
    private final long startGameTime;
    private final boolean exactStand;
    private Path path;
    private boolean drySurface;
    private Path previouslyCheckedSurfacePath;
    private boolean viaWalkTarget;
    private Status status = Status.RUNNING;
    private String reason = "running";
    private long endGameTime = -1L;
    private long landingStart = -1L;
    private BlockState landingSupport;
    private WalkTarget evidenceWalkTarget;
    private Path evidencePath;
    private BlockPos evidenceFeet;
    private BlockPos evidenceNextNode;
    private boolean evidenceOnGround;
    private long evidenceTime = -1L;
    private long evidencePathTicks;
    private double evidenceStartX, evidenceStartZ;
    private int evidencePathProgress;
    private long stalledSince = -1L;
    private boolean recoveryAttempted;
    private long retryStart = -1L;
    private String recoveryJson;
    private BlockPos repairedStand;
    private String landingJson;
    private BlockPos dropDeparture;
    private long dropTick = -1;
    private double dropX, dropY, dropZ;
    private float dropHealth;
    private boolean dropAir, dropFalling;
    private int dropUnsupportedTicks;

    /** Observe only uninterrupted, owned navigation; all coordinates are actual entity samples. */
    AgentResourceMemory.Drop sampleDrop(EntityMaid maid, ServerLevel level, long now, boolean eligible) {
        if (!eligible || evidenceTime != now || now - startGameTime > TIMEOUT_TICKS) {
            dropDeparture = null;
            dropTick = -1;
            return null;
        }
        double x = maid.getX(), y = maid.getY(), z = maid.getZ();
        float health = maid.getHealth();
        boolean continuous = dropTick == now - 1
                && (x - dropX) * (x - dropX) + (z - dropZ) * (z - dropZ) <= 2.25D
                && Math.abs(y - dropY) <= 4.0D;
        if (health < dropHealth) continuous = false;
        if (!continuous) {
            dropDeparture = null;
            dropAir = false;
            dropFalling = false;
        }
        AgentResourceMemory.Drop result = null;
        BlockPos feet = maid.blockPosition();
        if (maid.onGround()) {
            boolean safe = isChunkLoaded(level, feet) && isChunkLoaded(level, feet.below())
                    && AgentScoutObservation.isUsableStand(level, feet);
            if (safe && continuous && dropDeparture != null && dropAir && dropFalling
                    && dropDeparture.getY() - feet.getY() >= 2
                    && (dropDeparture.getX() != feet.getX() || dropDeparture.getZ() != feet.getZ())
                    && isChunkLoaded(level, dropDeparture) && isChunkLoaded(level, dropDeparture.below())
                    && AgentScoutObservation.isUsableStand(level, dropDeparture)) {
                result = new AgentResourceMemory.Drop(dropDeparture, feet.immutable(), now);
            }
            if (safe) {
                dropDeparture = feet.immutable();
                dropUnsupportedTicks = 0;
            } else if (!continuous || dropAir || !retainDropDeparture(dropDeparture, feet, x, z, ++dropUnsupportedTicks)) {
                dropDeparture = null;
                dropUnsupportedTicks = 0;
            }
            dropAir = false;
            dropFalling = false;
        } else if (continuous && dropDeparture != null) {
            dropAir = true;
            if (y < dropY) dropFalling = true;
        }
        dropTick = now;
        dropX = x; dropY = y; dropZ = z; dropHealth = health;
        return result;
    }

    static boolean retainDropDeparture(BlockPos departure, BlockPos feet, double x, double z, int ticks) {
        if (departure == null || feet == null || feet.getY() != departure.getY() || ticks > 3) return false;
        double dx = x - departure.getX() - 0.5D, dz = z - departure.getZ() - 0.5D;
        return dx * dx + dz * dz <= 1.45D * 1.45D;
    }

    boolean dropInProgress(long now) {
        return dropTick == now && dropDeparture != null && dropAir && dropFalling;
    }

    static boolean recoveryEligible(boolean attempted, long pathTicks, long stalledTicks) {
        return !attempted && pathTicks > 0 && stalledTicks >= 15;
    }

    long segmentStart() { return retryStart >= 0 ? retryStart : startGameTime; }
    boolean recoveryReady(long now) {
        return evidenceTime == now && evidenceOnGround && evidenceNextNode != null
                && recoveryEligible(recoveryAttempted, evidencePathTicks, now - stalledSince);
    }
    static boolean supportEdgeProgress(long pathTicks, double startX, double startZ, double x, double z) {
        double dx = x - startX, dz = z - startZ;
        return pathTicks > 0 && dx * dx + dz * dz >= 0.15D * 0.15D;
    }
    boolean supportEdgeReady(long now, double x, double z) {
        return evidenceTime == now && evidenceOnGround && evidenceFeet != null && evidenceNextNode != null
                && supportEdgeProgress(evidencePathTicks, evidenceStartX, evidenceStartZ, x, z);
    }
    boolean recoveryAttempted() { return recoveryAttempted; }
    BlockPos evidenceFeet() { return evidenceFeet; }
    BlockPos evidenceNextNode() { return evidenceNextNode; }
    void recordRecovery(String json, BlockPos stand, boolean attempted) {
        if (recoveryAttempted) return;
        recoveryAttempted = attempted;
        recoveryJson = json;
        repairedStand = stand;
    }
    void startRetry(long now) { retryStart = now; clearEvidence(); }
    void recordRecoveryLanding(EntityMaid maid) {
        if (retryStart >= 0 && repairedStand != null && maid.onGround() && repairedStand.equals(maid.blockPosition())) {
            landingJson = "{\"feet\":" + positionJson(maid.blockPosition())
                    + ",\"on_ground\":" + maid.onGround() + "}";
        }
    }
    boolean terminalHeightDifference(long now) {
        return evidenceTime == now && evidenceFeet != null && evidenceNextNode != null
                && higherThanStep(evidenceFeet, evidenceNextNode);
    }
    static boolean previousEvidenceValid(long now, long sampled, boolean emptyMemory, Object actual, Object evidence) {
        return emptyMemory && evidence != null && (actual == null || actual == evidence)
                && sampled >= 0 && now > sampled && now - sampled == 1;
    }
    void recordPreviousHeight(long now, boolean emptyMemory, Path actual, BlockPos feet) {
        if (previousEvidenceValid(now, evidenceTime, emptyMemory, actual, evidencePath)
                && feet != null && evidenceNextNode != null && higherThanStep(feet, evidenceNextNode)) {
            recordHeightFact(feet, evidenceNextNode, true);
        } else if (!recoveryAttempted) {
            recoveryJson = null;
        }
    }
    void recordHeightFact(BlockPos feet, BlockPos next, boolean previousSample) {
        if (feet == null || next == null || !higherThanStep(feet, next)) return;
        recordRecovery("{\"feet\":" + positionJson(feet) + ",\"next_node\":" + positionJson(next)
                + ",\"category\":\"height_difference\",\"block\":null,\"result\":\"no_candidate\",\"edit_receipt\":null,\"previous_sample\":"
                + previousSample + "}", null, false);
    }
    static boolean higherThanStep(BlockPos feet, BlockPos next) {
        return (long) next.getY() - feet.getY() > 1;
    }
    String recoverySummary() {
        if (recoveryJson == null) return "null";
        return "{\"fact\":" + recoveryJson + ",\"retry_started\":" + (retryStart >= 0)
                + ",\"landing\":" + (landingJson == null ? "null" : landingJson) + "}";
    }
    static String positionJson(BlockPos p) {
        return p == null ? "null" : "{\"x\":" + p.getX() + ",\"y\":" + p.getY() + ",\"z\":" + p.getZ() + "}";
    }

    AgentNavigation(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                    BlockPos target, long startGameTime, boolean exactStand) {
        this.actionId = actionId;
        this.goalId = goalId;
        this.maidUuid = maidUuid;
        this.dimension = dimension;
        this.target = target;
        this.startGameTime = startGameTime;
        this.exactStand = exactStand;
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

    BlockPos target() {
        return target;
    }

    boolean exactStand() {
        return exactStand;
    }

    void captureLandingSupport(BlockState support) {
        landingSupport = support;
    }

    boolean landingStarted() {
        return landingStart >= 0L;
    }

    boolean landingContextValid(long now, boolean emptyMemory, BlockPos feet,
                                boolean workActive, boolean supportUnchanged) {
        return landingStarted() && now >= landingStart && now - landingStart < LANDING_TICKS
                && now - startGameTime <= TIMEOUT_TICKS && emptyMemory && target.equals(feet)
                && workActive && supportUnchanged;
    }

    boolean waitForLanding(long now, boolean emptyMemory, BlockPos feet, boolean onGround,
                           double verticalSpeed, boolean workActive, boolean supportUnchanged) {
        if (!exactStand || !emptyMemory || !target.equals(feet) || onGround
                || verticalSpeed > 0.0D || !workActive || !supportUnchanged
                || now - startGameTime > TIMEOUT_TICKS) {
            return false;
        }
        if (landingStart < 0L) {
            landingStart = now;
        }
        return now >= landingStart && now - landingStart < LANDING_TICKS;
    }

    boolean landingSupportUnchanged(BlockState support) {
        return landingSupport != null && landingSupport.equals(support)
                && support.isSolid() && support.getFluidState().isEmpty();
    }

    static boolean requiresExactStand(boolean firstIron, String goalId,
                                      AgentProspectStair.State stair, BlockPos target) {
        return firstIron && stair != null && stair.started() && goalId != null
                && goalId.equals(stair.goalId()) && target != null
                && (target.equals(stair.entrance()) || target.equals(stair.nextStand()));
    }

    static boolean arrived(boolean exact, BlockPos feet, boolean onGround, BlockPos target,
                           double horizontalSq, double vertical) {
        return exact ? onGround && target.equals(feet)
                : horizontalSq <= 1.5D * 1.5D && Math.abs(vertical) <= 1.5D;
    }

    long startGameTime() {
        return startGameTime;
    }

    void requireDrySurfacePath() {
        drySurface = true;
    }

    boolean unsafeSurfacePath(ServerLevel level, Path candidate) {
        if (!drySurface || candidate == null || candidate.isDone()) return false;
        if (!AgentScoutObservation.isSafeLandedStand(level, candidate.getNextNode().asBlockPos())) return true;
        if (previouslyCheckedSurfacePath != candidate) {
            if (!AgentScoutRoutes.safeSurfacePath(level, candidate)) return true;
            previouslyCheckedSurfacePath = candidate;
        }
        return false;
    }

    Path path() {
        return path;
    }

    boolean running() {
        return status == Status.RUNNING;
    }

    /** 已结束/运行中的真实导航状态；供上层组合动作读取，不改变路径所有权。 */
    Status status() {
        return status;
    }

    /** 当前导航路径是否仍是本动作设置的那一条；调用方据此只停止自己的路。 */
    boolean owns(PathNavigation navigation) {
        return path != null && navigation.getPath() == path;
    }

    void attachPath(Path path) {
        this.path = path;
        this.viaWalkTarget = false;
    }

    /**
     * 本动作改由原生 {@code WALK_TARGET} 驱动：路径由 MoveToTargetSink 自建和重算，
     * 因此不持有路径引用；完成/替换判断只认目标位置本身。
     */
    void useWalkTarget() {
        this.viaWalkTarget = true;
        this.path = null;
    }

    boolean usesWalkTarget() {
        return viaWalkTarget;
    }

    void captureEvidenceWalkTarget(WalkTarget target) {
        evidenceWalkTarget = target;
    }

    boolean ownsWalkTarget(EntityMaid maid) {
        return viaWalkTarget && evidenceWalkTarget != null
                && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == evidenceWalkTarget;
    }

    /** Stop only the direct path or the native walk target installed by this action. */
    boolean stopAtInteractionRange(EntityMaid maid) {
        PathNavigation navigation = maid.getNavigation();
        if (owns(navigation)) {
            navigation.stop();
            return true;
        }
        var brain = maid.getBrain();
        if (!viaWalkTarget || evidenceWalkTarget == null
                || brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null) != evidenceWalkTarget) {
            return false;
        }
        Path actual = navigation.getPath();
        if (actual != null && !navigation.isDone()
                && (!target.equals(actual.getTarget())
                || brain.getMemory(MemoryModuleType.PATH).orElse(null) != actual)) {
            return false;
        }
        brain.eraseMemory(MemoryModuleType.WALK_TARGET);
        if (actual != null && !navigation.isDone()) navigation.stop();
        return true;
    }

    void clearEvidence() {
        evidencePath = null;
        evidenceFeet = null;
        evidenceNextNode = null;
        evidenceTime = -1L;
        evidencePathTicks = 0L;
        stalledSince = -1L;
    }

    /** 只记录当前动作确实拥有的路径；不影响原生导航或它的归属判定。 */
    void sampleEvidence(EntityMaid maid, long now) {
        PathNavigation navigation = maid.getNavigation();
        Path actual = navigation.getPath();
        WalkTarget current = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        Path brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
        if (actual == null || !target.equals(actual.getTarget())
                || (viaWalkTarget ? evidenceWalkTarget == null || current != evidenceWalkTarget
                : !owns(navigation)) || (brainPath != null && brainPath != actual)) {
            clearEvidence();
            return;
        }
        boolean retainTerminalNode = actual.isDone() && evidencePath == actual
                && evidenceTime >= 0 && now >= evidenceTime && now - evidenceTime <= 1;
        BlockPos terminalNode = retainTerminalNode ? evidenceNextNode : null;
        if (evidencePath != actual || evidenceTime < 0 || now < evidenceTime || now - evidenceTime > 1) {
            evidenceStartX = maid.getX();
            evidenceStartZ = maid.getZ();
            evidencePathTicks = 0L;
            evidenceNextNode = null;
            stalledSince = -1L;
        } else if (evidenceTime >= 0L) {
            evidencePathTicks += now - evidenceTime;
        }
        BlockPos feetNow = maid.blockPosition();
        BlockPos nextNow = actual.isDone() ? terminalNode : actual.getNextNode().asBlockPos();
        if (stalledSince < 0 || !feetNow.equals(evidenceFeet) || !java.util.Objects.equals(nextNow, evidenceNextNode)) {
            stalledSince = now;
        }
        evidencePath = actual;
        evidenceTime = now;
        evidenceFeet = maid.blockPosition().immutable();
        evidenceOnGround = maid.onGround();
        evidencePathProgress = actual.getNextNodeIndex();
        evidenceNextNode = nextNow == null ? null : nextNow.immutable();
    }

    /** 记忆中的行走目标是否仍指向本动作的目标方块。 */
    static boolean matchesWorkTarget(EntityMaid maid, BlockPos target) {
        if (maid == null || target == null) {
            return false;
        }
        Optional<WalkTarget> memory = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
        return memory.isPresent() && sameTarget(memory.get(), target);
    }

    /** {@link WalkTarget} 的当前方块位置是否等于给定目标；实体追踪目标会随实体移动。 */
    static boolean sameTarget(WalkTarget walkTarget, BlockPos target) {
        return walkTarget != null && target != null
                && walkTarget.getTarget().currentBlockPosition().equals(target);
    }

    /** 该行走目标是否只是普通的“跟随主人”：只有这种原生命令允许被授权目标暂时让路。 */
    static boolean tracksOwner(EntityMaid maid, WalkTarget walkTarget) {
        return maid != null && walkTarget != null
                && walkTarget.getTarget() instanceof EntityTracker tracker
                && tracker.getEntity() == maid.getOwner();
    }

    /** 当前记忆是否仍是原生跟随主人的命令（用于判断能否停止该跟随路径）。 */
    static boolean isFollowingOwner(EntityMaid maid) {
        if (maid == null) {
            return false;
        }
        return maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                .map(target -> tracksOwner(maid, target))
                .orElse(false);
    }

    /** 目标追踪者实际指向的实体，用于恢复只属于当前主人的跟随目标。 */
    static Entity trackedEntity(WalkTarget walkTarget) {
        return walkTarget != null && walkTarget.getTarget() instanceof EntityTracker tracker
                ? tracker.getEntity() : null;
    }

    void finish(Status status, String reason, long endGameTime) {
        this.status = status;
        this.reason = reason == null ? "" : reason;
        this.endGameTime = endGameTime;
    }

    /** 已结束动作的不可变终态回执；未结束时按开始刻收口，避免暴露负的结束时间。 */
    AgentActionOutcome outcome() {
        long end = endGameTime >= 0L ? endGameTime : startGameTime;
        return new AgentActionOutcome(goalId, actionId, status.name().toLowerCase(Locale.ROOT), reason,
                target.getX(), target.getY(), target.getZ(), dimension.location().toString(),
                startGameTime, end, Math.max(0L, end - startGameTime));
    }

    /** 已加载区块检查；只读 {@code getChunkNow}，绝不触发加载。 */
    static boolean isChunkLoaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /** 原版寻路结果；失败时带回实际原因。 */
    record PathResult(Path path, String failureReason) {
        boolean ok() {
            return path != null;
        }
    }

    /**
     * 用女仆原版导航生成路径，并要求目标、女仆当前所在列和路径的每个节点都已加载。
     * 不添加票据、不加载区块，也不接受 {@link Path#canReach()} 为假的路线。
     */
    static PathResult createPath(EntityMaid maid, ServerLevel level, BlockPos target, boolean exactStand) {
        Path path = maid.getNavigation().createPath(target, exactStand ? 0 : 1);
        if (path == null) {
            return new PathResult(null, "no_path");
        }
        if (!path.canReach()) {
            return new PathResult(null, "path_unreachable");
        }
        for (int i = 0; i < path.getNodeCount(); i++) {
            Node node = path.getNode(i);
            if (node == null || !isChunkLoaded(level, node.asBlockPos())) {
                return new PathResult(null, "path_chunk_unloaded");
            }
        }
        return new PathResult(path, null);
    }

    /** 观察使用的有界动作 JSON；running 带剩余刻数，terminal 保留结束原因。 */
    String toJson(long now) {
        long end = endGameTime >= 0L ? endGameTime : now;
        long elapsed = Math.max(0L, end - startGameTime);
        StringBuilder json = new StringBuilder(256);
        json.append("{\"action_id\":\"").append(AgentGoalJson.escape(actionId))
                .append("\",\"goal_id\":\"").append(AgentGoalJson.escape(goalId))
                .append("\",\"status\":\"").append(status.name().toLowerCase(Locale.ROOT))
                .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason))
                .append("\",\"target\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ()).append('}')
                .append(",\"dimension\":\"").append(AgentGoalJson.escape(dimension.location().toString()))
                .append("\",\"elapsed_ticks\":").append(elapsed)
                .append(",\"timeout_ticks\":").append(TIMEOUT_TICKS);
        if (status == Status.RUNNING) {
            json.append(",\"remaining_ticks\":").append(Math.max(0L, TIMEOUT_TICKS - Math.max(0L, now - segmentStart())));
        }
        if (status == Status.BLOCKED && ("timeout".equals(reason) || "path_ended_before_target".equals(reason))
                && evidenceFeet != null && evidenceTime == endGameTime) {
            json.append(",\"start_game_time\":").append(startGameTime)
                    .append(",\"evidence_game_time\":").append(evidenceTime)
                    .append(",\"path_valid_ticks\":").append(evidencePathTicks)
                    .append(",\"path_progress\":").append(evidencePathProgress)
                    .append(",\"current_feet\":{\"x\":").append(evidenceFeet.getX())
                    .append(",\"y\":").append(evidenceFeet.getY())
                    .append(",\"z\":").append(evidenceFeet.getZ()).append('}')
                    .append(",\"on_ground\":").append(evidenceOnGround);
            if (evidenceNextNode != null) {
                json.append(",\"next_node\":{\"x\":").append(evidenceNextNode.getX())
                        .append(",\"y\":").append(evidenceNextNode.getY())
                        .append(",\"z\":").append(evidenceNextNode.getZ()).append('}')
                        .append(",\"vertical_delta\":").append(evidenceNextNode.getY() - evidenceFeet.getY());
            }
        }
        json.append(",\"recovery\":").append(recoverySummary());
        return json.append('}').toString();
    }
}
