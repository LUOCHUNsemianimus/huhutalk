package com.huhutalk.core.agent;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 首铁目标的单目标规划请求预算。
 *
 * <p>基础额度为 40 次后台 Flash 请求；只有已核验唯一需求恰为 1 个铁锭的目标，才在
 * 服务端真实生产回执命中下列四个不同里程碑时各增加 20 次：木镐、石镐、熔炉、粗铁。
 * 同一个里程碑只授予一次，累计上限固定为 120。普通目标不认领任何里程碑，仍只有
 * 原有 40 次。预算按目标 ID 保存在 {@link AgentGoal} 中，正常存档回读不会重置用量或
 * 已认领集合；老存档没有该字段时保守恢复为 0/40/未认领，不凭空发放奖励额度。</p>
 *
 * <p>{@link Progress} 是不可变值；请求发出前先 {@link Progress#reserve()} 预留，动作
 * 成功后再 {@link Progress#claim(Milestone)}。两者都只改变本目标记录，重复认领和
 * 非首铁目标由调用方与 {@code firstIron} 标志共同约束。</p>
 */
final class AgentFirstIngotBudget {

    static final int BASE_LIMIT = 40;
    static final int MILESTONE_BONUS = 20;
    static final int HARD_LIMIT = 120;

    private static final String TAG_BUDGET = "planning_budget";
    private static final String TAG_USED = "used";
    private static final String TAG_LIMIT = "limit";
    private static final String TAG_CLAIMED = "claimed";

    private AgentFirstIngotBudget() {
    }

    /** 四个真实生产里程碑；每个目标最多各认领一次。 */
    enum Milestone {
        WOODEN_PICKAXE("wooden_pickaxe", "minecraft:wooden_pickaxe"),
        STONE_PICKAXE("stone_pickaxe", "minecraft:stone_pickaxe"),
        FURNACE("furnace", "minecraft:furnace"),
        RAW_IRON("raw_iron", "minecraft:raw_iron");

        private final String id;
        private final String itemId;

        Milestone(String id, String itemId) {
            this.id = id;
            this.itemId = itemId;
        }

        String id() {
            return id;
        }

        String itemId() {
            return itemId;
        }

        static Milestone byId(String value) {
            if (value != null) {
                for (Milestone milestone : values()) {
                    if (milestone.id.equals(value)) {
                        return milestone;
                    }
                }
            }
            return null;
        }
    }

    /**
     * 单目标预算快照：已发出的请求数与已认领里程碑集合。用量与里程碑都只增不减，
     * 上限由已认领集合重新计算，不信任存档里的旧上限字段。
     */
    record Progress(int used, Set<Milestone> claimed) {

        Progress {
            used = Math.max(0, used);
            if (claimed == null || claimed.isEmpty()) {
                claimed = Set.of();
            } else {
                claimed = Collections.unmodifiableSet(EnumSet.copyOf(claimed));
            }
        }

        static Progress fresh() {
            return new Progress(0, Set.of());
        }

        int limit() {
            long limit = (long) BASE_LIMIT + (long) MILESTONE_BONUS * claimed.size();
            return (int) Math.min(HARD_LIMIT, limit);
        }

        int remaining() {
            return Math.max(0, limit() - used);
        }

        boolean canReserve() {
            return used < limit();
        }

        /** 预留一次即将发出的后台请求；额度用尽时原样返回，不越界增加。 */
        Progress reserve() {
            return canReserve() ? new Progress(used + 1, claimed) : this;
        }

        /** 认领一次真实生产里程碑；重复认领或非首铁目标由调用方先行过滤。 */
        Progress claim(Milestone milestone) {
            if (milestone == null || claimed.contains(milestone)) {
                return this;
            }
            EnumSet<Milestone> next = claimed.isEmpty()
                    ? EnumSet.noneOf(Milestone.class) : EnumSet.copyOf(claimed);
            next.add(milestone);
            return new Progress(used, next);
        }

        String toJson() {
            StringBuilder json = new StringBuilder(192);
            json.append("{\"used\":").append(used)
                    .append(",\"limit\":").append(limit())
                    .append(",\"base_limit\":").append(BASE_LIMIT)
                    .append(",\"milestone_bonus\":").append(MILESTONE_BONUS)
                    .append(",\"hard_limit\":").append(HARD_LIMIT)
                    .append(",\"remaining\":").append(remaining())
                    .append(",\"claimed\":[");
            boolean first = true;
            for (Milestone milestone : claimed) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append('"').append(AgentGoalJson.escape(milestone.id())).append('"');
            }
            return json.append("]}").toString();
        }
    }

    /** 把预算写入目标存档；旧存档没有该复合标签时读取保持保守默认。 */
    static void save(CompoundTag goalTag, Progress progress) {
        if (goalTag == null) {
            return;
        }
        Progress value = progress == null ? Progress.fresh() : progress;
        CompoundTag budget = new CompoundTag();
        budget.putInt(TAG_USED, value.used());
        // limit 只作为审查证据写入；读取时仍由已认领里程碑重新计算，不能伪造额度。
        budget.putInt(TAG_LIMIT, value.limit());
        ListTag claimed = new ListTag();
        for (Milestone milestone : value.claimed()) {
            claimed.add(StringTag.valueOf(milestone.id()));
        }
        budget.put(TAG_CLAIMED, claimed);
        goalTag.put(TAG_BUDGET, budget);
    }

    /**
     * 读取预算。缺失预算（老存档）返回 0/40/未认领，保留原有“重载后重新计 40 次”的
     * 恢复行为，但不赠送任何未记录的首铁奖励；未知里程碑 ID 直接忽略。
     */
    static Progress load(CompoundTag goalTag) {
        if (goalTag == null || !goalTag.contains(TAG_BUDGET, Tag.TAG_COMPOUND)) {
            return Progress.fresh();
        }
        CompoundTag budget = goalTag.getCompound(TAG_BUDGET);
        int used = Math.max(0, budget.getInt(TAG_USED));
        EnumSet<Milestone> claimed = EnumSet.noneOf(Milestone.class);
        ListTag list = budget.getList(TAG_CLAIMED, Tag.TAG_STRING);
        for (int index = 0; index < list.size(); index++) {
            Milestone milestone = Milestone.byId(list.getString(index));
            if (milestone != null) {
                claimed.add(milestone);
            }
        }
        return new Progress(used, claimed);
    }
}
