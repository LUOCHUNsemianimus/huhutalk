package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.List;

/**
 * 单个首铁目标的唯一探挖阶梯状态。
 *
 * <p>状态只保存已经真实发生的几何事实：固定入口、唯一水平朝向、已真实开出且按顺序相邻的
 * 台阶、已经真实破坏的总块数，以及停止原因。首个台阶由模型从当轮候选里选择后写入；
 * 之后只能沿同一方向、从上一步继续。女仆没有实际走到最新台阶时不会产生新的挖掘候选，
 * 观察只给出回到已开入口/最新台阶的导航建议。这样离开、重载或重新规划都不会在别处
 * 另开一条阶梯，也不会把同一目标的总预算重新归零。</p>
 *
 * <p>{@link State} 是不可变值；{@link AgentGoal} 按目标 ID 持久化它。旧存档没有该字段时
 * 按全新阶梯恢复，因为上一版的 6 块预算只存在本次服务端内存中，无法从存档可靠还原；
 * 新版从恢复点起仍受 64 块总上限约束，不推断任何额外额度。</p>
 */
final class AgentProspectStair {

    /** 单目标总破坏上限；包含未拾取成功的真实破坏。 */
    static final int MAX_TOTAL_BLOCKS = 64;
    /** 一个阶梯单元最多先清头部挡块、再清脚部台阶，共两块。 */
    static final int MAX_BLOCKS_PER_UNIT = 2;
    /** 相邻台阶最多下降一格，保证可以沿原路走回。 */
    static final int MAX_DROP_PER_STEP = 1;

    private static final String TAG_STAIR = "prospect_stair";
    private static final String TAG_GOAL = "goal";
    private static final String TAG_USED = "used";
    private static final String TAG_RECOVERY_USED = "recovery_used";
    private static final String TAG_STOPPED = "stopped";
    private static final String TAG_HAS_ENTRANCE = "has_entrance";
    private static final String TAG_ENTRANCE = "entrance";
    private static final String TAG_DIRECTION = "direction";
    private static final String TAG_STEPS = "steps";
    private static final String TAG_X = "x";
    private static final String TAG_Y = "y";
    private static final String TAG_Z = "z";

    private AgentProspectStair() {
    }

    /**
     * 一个目标唯一阶梯的不可变快照。{@code entrance == null} 表示还没有任何真实破坏，
     * 仍允许模型从当前位置选择第一步；一旦入口确定，后续候选只能从最新台阶继续。
     */
    record State(String goalId, BlockPos entrance, Direction direction, List<BlockPos> steps,
                 int used, String stoppedReason, boolean recoveryUsed) {

        State(String goalId, BlockPos entrance, Direction direction, List<BlockPos> steps,
              int used, String stoppedReason) {
            this(goalId, entrance, direction, steps, used, stoppedReason, false);
        }

        State {
            goalId = goalId == null ? "" : goalId;
            used = Math.max(0, Math.min(MAX_TOTAL_BLOCKS, used));
            steps = steps == null ? List.of() : List.copyOf(steps);
            stoppedReason = stoppedReason == null ? "" : stoppedReason;
            if (entrance == null || direction == null) {
                entrance = null;
                direction = null;
                steps = List.of();
            } else {
                steps = sanitizeSteps(entrance, direction, steps);
            }
        }

        static State fresh(String goalId) {
            return new State(goalId, null, null, List.of(), 0, "");
        }

        boolean started() {
            return entrance != null && direction != null;
        }

        /** The preceding recorded foothold on the way to this stair's entrance. */
        BlockPos previousStand(BlockPos feet) {
            int index = steps.indexOf(feet);
            if (index < 0) return null;
            return index == 0 ? entrance : steps.get(index - 1);
        }

        boolean stopped() {
            return !stoppedReason.isEmpty();
        }

        int remaining() {
            return Math.max(0, MAX_TOTAL_BLOCKS - used);
        }

        /** 已真实开出、等待女仆实际走到的最近台阶；没有时为 null。 */
        BlockPos nextStand() {
            return steps.isEmpty() ? null : steps.get(steps.size() - 1);
        }

        /** 女仆当前是否确实站在最新已开台阶上；只有这时才允许继续向下开。 */
        boolean atNextStand(BlockPos maidPos) {
            BlockPos next = nextStand();
            return next != null && maidPos != null && next.equals(maidPos);
        }

        /**
         * 离开阶梯后的返回点：在入口或已开台阶上时回到最新台阶，否则先回到固定入口。
         * 不允许从女仆当前位置另开新方向。
         */
        BlockPos returnStand(BlockPos maidPos) {
            if (!started()) {
                return null;
            }
            if (steps.isEmpty()) {
                return entrance;
            }
            if (maidPos != null && (maidPos.equals(entrance) || steps.contains(maidPos))) {
                return nextStand();
            }
            return entrance;
        }

        /** 第一块真实破坏发生后就固定入口与唯一方向，即使脚部台阶尚未开出。 */
        State begin(BlockPos startEntrance, Direction startDirection) {
            if (started() || startEntrance == null || startDirection == null) {
                return this;
            }
            return new State(goalId, startEntrance.immutable(), startDirection, List.of(),
                    used, stoppedReason, recoveryUsed);
        }

        /** 首个真实台阶确定入口与唯一方向；不合法几何不会被写入。 */
        State start(BlockPos startEntrance, Direction startDirection, BlockPos stand, int blocks) {
            if (startEntrance == null || startDirection == null || stand == null
                    || blocks < 0 || used + blocks > MAX_TOTAL_BLOCKS
                    || !isNextStep(startEntrance, stand, startDirection)) {
                return this;
            }
            return new State(goalId, startEntrance.immutable(), startDirection,
                    List.of(stand.immutable()), used + blocks, "", recoveryUsed);
        }

        /** 已开阶梯继续；新台阶必须是上一台阶同方向的相邻一格且最多下降一格。 */
        State advance(BlockPos stand, int blocks) {
            if (!started() || stand == null || blocks < 0
                    || used + blocks > MAX_TOTAL_BLOCKS) {
                return this;
            }
            BlockPos previous = nextStand() == null ? entrance : nextStand();
            if (!isNextStep(previous, stand, direction)) {
                return stop("invalid_stair_step");
            }
            List<BlockPos> next = new ArrayList<>(steps.size() + 1);
            next.addAll(steps);
            next.add(stand.immutable());
            return new State(goalId, entrance, direction, next, used + blocks, stoppedReason, recoveryUsed);
        }

        /** 只记账、不新增台阶；用于头部挡块已破坏但脚部未安全开出的子步骤。 */
        State consume(int blocks) {
            if (blocks <= 0) {
                return this;
            }
            int nextUsed = Math.min(MAX_TOTAL_BLOCKS, used + blocks);
            return new State(goalId, entrance, direction, steps, nextUsed, stoppedReason, recoveryUsed);
        }

        /** 记录稳定停止原因；空原因不会覆盖已有停止。 */
        State stop(String reason) {
            if (reason == null || reason.isBlank()) {
                return this;
            }
            return new State(goalId, entrance, direction, steps, used, reason, recoveryUsed);
        }

        /** 旧存档/损坏几何的保守恢复：保留已用块数，但不再继续挖掘。 */
        State invalid(String reason) {
            return new State(goalId, null, null, List.of(), used, reason, recoveryUsed);
        }

        State markRecoveryUsed() {
            return recoveryUsed ? this : new State(goalId, entrance, direction, steps, used, stoppedReason, true);
        }

        String directionName() {
            return direction == null ? "" : direction.getName();
        }

        String toJson() {
            StringBuilder json = new StringBuilder(384);
            json.append("{\"started\":").append(started())
                    .append(",\"entrance\":")
                    .append(entrance == null ? "null" : positionJson(entrance))
                    .append(",\"direction\":\"").append(AgentGoalJson.escape(directionName()))
                    .append("\",\"steps\":").append(steps.size())
                    .append(",\"next_stand\":")
                    .append(nextStand() == null ? "null" : positionJson(nextStand()))
                    .append(",\"stopped\":")
                    .append(stoppedReason.isEmpty() ? "null"
                            : "\"" + AgentGoalJson.escape(stoppedReason) + "\"");
            json.append(",\"step_path\":[");
            for (int index = 0; index < steps.size(); index++) {
                if (index > 0) {
                    json.append(',');
                }
                json.append(positionJson(steps.get(index)));
            }
            return json.append("]}").toString();
        }
    }

    /** 两格是否构成同方向的紧邻阶梯：水平恰好一格，垂直不升高且最多下降一格。 */
    static boolean isNextStep(BlockPos from, BlockPos to, Direction direction) {
        if (from == null || to == null || direction == null) {
            return false;
        }
        int dy = to.getY() - from.getY();
        if (dy > 0 || dy < -MAX_DROP_PER_STEP) {
            return false;
        }
        return to.getX() - from.getX() == direction.getStepX()
                && to.getZ() - from.getZ() == direction.getStepZ();
    }

    /** 已开台阶中只保留从入口开始连续合法的前缀；损坏后缀不能放大预算或跳跃。 */
    private static List<BlockPos> sanitizeSteps(BlockPos entrance, Direction direction,
                                                List<BlockPos> steps) {
        if (steps.isEmpty()) {
            return List.of();
        }
        List<BlockPos> valid = new ArrayList<>(steps.size());
        BlockPos previous = entrance;
        for (BlockPos step : steps) {
            if (step == null || !isNextStep(previous, step, direction)) {
                break;
            }
            valid.add(step.immutable());
            previous = step;
        }
        return List.copyOf(valid);
    }

    /** 把单个目标的阶梯快照写入目标存档；不保存世界对象或进行中的动作。 */
    static void save(CompoundTag goalTag, State state) {
        if (goalTag == null) {
            return;
        }
        State value = state == null ? State.fresh("") : state;
        CompoundTag stair = new CompoundTag();
        stair.putString(TAG_GOAL, value.goalId());
        stair.putInt(TAG_USED, value.used());
        stair.putBoolean(TAG_RECOVERY_USED, value.recoveryUsed());
        stair.putString(TAG_STOPPED, value.stoppedReason());
        stair.putBoolean(TAG_HAS_ENTRANCE, value.entrance() != null);
        if (value.entrance() != null) {
            stair.put(TAG_ENTRANCE, savePos(value.entrance()));
        }
        stair.putString(TAG_DIRECTION, value.directionName());
        ListTag steps = new ListTag();
        for (BlockPos step : value.steps()) {
            steps.add(savePos(step));
        }
        stair.put(TAG_STEPS, steps);
        goalTag.put(TAG_STAIR, stair);
    }

    /**
     * 读取阶梯状态。缺失字段（旧存档）按全新阶梯恢复；存在但几何损坏时保留已用块数并
     * 以 {@code invalid_saved_stair} 停止继续挖掘，避免损坏数据变成额外额度或跳跃。
     */
    static State load(CompoundTag goalTag, String goalId) {
        if (goalTag == null || !goalTag.contains(TAG_STAIR, Tag.TAG_COMPOUND)) {
            return State.fresh(goalId);
        }
        CompoundTag stair = goalTag.getCompound(TAG_STAIR);
        int used = Math.max(0, Math.min(MAX_TOTAL_BLOCKS, stair.getInt(TAG_USED)));
        boolean recoveryUsed = stair.getBoolean(TAG_RECOVERY_USED);
        String stopped = stair.getString(TAG_STOPPED);
        if ("stair_blocked".equals(stopped)) stopped = "";
        String savedGoal = stair.getString(TAG_GOAL);
        if (!savedGoal.isBlank() && goalId != null && !savedGoal.equals(goalId)) {
            return new State(goalId, null, null, List.of(), used, "stair_goal_mismatch", recoveryUsed);
        }
        if (!stair.getBoolean(TAG_HAS_ENTRANCE)) {
            if (used > 0 || !stopped.isBlank()) {
                return new State(goalId, null, null, List.of(), used,
                        stopped.isBlank() ? "invalid_saved_stair" : stopped, recoveryUsed);
            }
            return new State(goalId, null, null, List.of(), used, stopped, recoveryUsed);
        }
        Direction direction = directionByName(stair.getString(TAG_DIRECTION));
        BlockPos entrance = readPos(stair.getCompound(TAG_ENTRANCE));
        List<BlockPos> steps = new ArrayList<>();
        ListTag list = stair.getList(TAG_STEPS, Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            BlockPos step = readPos(list.getCompound(index));
            if (step == null) {
                return new State(goalId, null, null, List.of(), used, "invalid_saved_stair", recoveryUsed);
            }
            steps.add(step);
        }
        if (entrance == null || direction == null) {
            return new State(goalId, null, null, List.of(), used, "invalid_saved_stair", recoveryUsed);
        }
        State state = new State(goalId, entrance, direction, steps, used, stopped, recoveryUsed);
        if (state.steps().size() != steps.size()) {
            return new State(goalId, null, null, List.of(), used, "invalid_saved_stair", recoveryUsed);
        }
        return state;
    }

    private static Direction directionByName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            if (direction.getName().equals(name) || direction.name().equalsIgnoreCase(name)) {
                return direction;
            }
        }
        return null;
    }

    private static CompoundTag savePos(BlockPos pos) {
        CompoundTag tag = new CompoundTag();
        tag.putInt(TAG_X, pos.getX());
        tag.putInt(TAG_Y, pos.getY());
        tag.putInt(TAG_Z, pos.getZ());
        return tag;
    }

    private static BlockPos readPos(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        return new BlockPos(tag.getInt(TAG_X), tag.getInt(TAG_Y), tag.getInt(TAG_Z));
    }

    private static String positionJson(BlockPos pos) {
        return "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY()
                + ",\"z\":" + pos.getZ() + "}";
    }
}
