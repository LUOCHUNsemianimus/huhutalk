package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

import java.util.Locale;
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

    enum Status {
        RUNNING,
        ARRIVED,
        BLOCKED,
        CANCELLED
    }

    private final String actionId;
    private final String goalId;
    private final UUID maidUuid;
    private final ResourceKey<Level> dimension;
    private final BlockPos target;
    private final long startGameTime;
    private Path path;
    private Status status = Status.RUNNING;
    private String reason = "running";
    private long endGameTime = -1L;

    AgentNavigation(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                    BlockPos target, long startGameTime) {
        this.actionId = actionId;
        this.goalId = goalId;
        this.maidUuid = maidUuid;
        this.dimension = dimension;
        this.target = target;
        this.startGameTime = startGameTime;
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

    long startGameTime() {
        return startGameTime;
    }

    Path path() {
        return path;
    }

    boolean running() {
        return status == Status.RUNNING;
    }

    /** 当前导航路径是否仍是本动作设置的那一条；调用方据此只停止自己的路。 */
    boolean owns(PathNavigation navigation) {
        return path != null && navigation.getPath() == path;
    }

    void attachPath(Path path) {
        this.path = path;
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
    static PathResult createPath(EntityMaid maid, ServerLevel level, BlockPos target) {
        Path path = maid.getNavigation().createPath(target, 1);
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
            json.append(",\"remaining_ticks\":").append(Math.max(0L, TIMEOUT_TICKS - elapsed));
        }
        return json.append('}').toString();
    }
}
