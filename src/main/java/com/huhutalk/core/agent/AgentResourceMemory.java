package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * 单个首铁目标内的有界、只读观察记忆。
 *
 * <p>只保存曾经由真实视线确认过的暴露资源、那次确认时女仆实际站过的位置，以及真实导航
 * 失败的目标/出发位置。它不读取隐藏方块、不记录未通过视线的坐标，也不替代当轮观察：
 * 记忆只用于给出“回到旧站位重新看一眼”的合法导航，真正采集仍要求当前视线、触及和工具
 * 全部成立。目标 ID 或维度变化会立即清空；条目数量与失败原因都有固定上限。</p>
 */
final class AgentResourceMemory {

    static final int MAX_RESOURCES = 8;
    static final int MAX_VISITS = 8;
    static final int MAX_FAILURES = 8;
    static final int MAX_DROPS = 3;
    /** 附近重复判定的半径；一格斜向或相邻坐标不能骗过“已探索”检查。 */
    static final double DEDUPE_DISTANCE = 2.0D;
    private static final double SAME_TARGET_SQR = 2.25D;
    private static final double SAME_ORIGIN_SQR = 4.0D;
    static final String STONE_APPROACH_EXHAUSTED = "stone_approach_exhausted";

    private AgentResourceMemory() {
    }

    /** 曾经真实可见的暴露资源；{@code stand} 是当时确认视线的真实站位。 */
    record Resource(String kind, String id, BlockPos position, BlockPos stand, long seenTick) {
    }

    /** 一次真实导航失败；同一目标只在女仆仍站在相近出发点时保持排除。 */
    record Failure(BlockPos target, BlockPos from, String reason, long tick) {
    }

    record Drop(BlockPos from, BlockPos to, long tick) { }

    /** A terminal reach failure applies only to the exact table in the same goal and dimension. */
    record UnreachableTable(String goalId, String dimension, BlockPos position) {
        boolean matches(String goal, String world, BlockPos table) {
            return goalId != null && goalId.equals(goal) && dimension != null
                    && dimension.equals(world) && position != null && position.equals(table);
        }

        static boolean shouldRecord(boolean firstIngot, boolean craft, boolean blocked,
                                    String reason, BlockPos target, BlockPos remembered) {
            return firstIngot && craft && blocked && target != null && target.equals(remembered)
                    && ("all_stands_failed".equals(reason) || "no_interaction_stand".equals(reason));
        }
    }

    /** 不可变快照；{@code goalId}/{@code dimension} 不匹配时视为空记忆。 */
    record State(String goalId, String dimension, List<Resource> resources,
                 List<BlockPos> visits, List<Failure> failures, List<Drop> drops) {
        State(String goalId, String dimension, List<Resource> resources,
              List<BlockPos> visits, List<Failure> failures) {
            this(goalId, dimension, resources, visits, failures, List.of());
        }
        State {
            resources = resources == null ? List.of() : List.copyOf(resources);
            visits = visits == null ? List.of() : List.copyOf(visits);
            failures = failures == null ? List.of() : List.copyOf(failures);
            drops = drops == null ? List.of() : List.copyOf(drops);
        }

        static State empty(String goalId, String dimension) {
            return new State(goalId, dimension, List.of(), List.of(), List.of());
        }

        /** 只复用同一目标、同一维度的记忆；换目标或换世界立即清空。 */
        State ensure(String expectedGoalId, String expectedDimension) {
            if (expectedGoalId == null || expectedDimension == null
                    || !expectedGoalId.equals(goalId) || !expectedDimension.equals(dimension)) {
                return empty(expectedGoalId, expectedDimension);
            }
            return this;
        }

        /**
         * 合并当前视线确认的资源。同一坐标更新为最新 id/站位；总量按最近确认时间有界裁剪。
         */
        State observeResources(List<Resource> seen, long tick) {
            if (seen == null || seen.isEmpty()) {
                return this;
            }
            List<Resource> merged = new ArrayList<>(resources);
            for (Resource resource : seen) {
                if (resource == null || resource.position() == null || resource.stand() == null
                        || resource.kind() == null || resource.id() == null) {
                    continue;
                }
                merged.removeIf(existing -> existing.position().equals(resource.position()));
                merged.add(new Resource(resource.kind(), resource.id(),
                        resource.position().immutable(), resource.stand().immutable(), tick));
            }
            while (merged.size() > MAX_RESOURCES) {
                merged.remove(0);
            }
            return new State(goalId, dimension, merged, visits, failures, drops);
        }

        /**
         * Forget a resource only when its loaded position is visible and the observed type changed.
         * A blocked view or an unusable historical stand leaves the last observation intact.
         */
        State prune(ServerLevel level, Vec3 eye) {
            if (level == null || eye == null || resources.isEmpty()) {
                return this;
            }
            List<Resource> kept = new ArrayList<>(resources.size());
            for (Resource resource : resources) {
                BlockPos position = resource.position();
                LevelChunk chunk = loadedChunk(level, position);
                if (chunk == null) {
                    kept.add(resource);
                    continue;
                }
                boolean visible = "station".equals(resource.kind())
                        ? AgentOreObservation.isVisibleTarget(level, eye, position)
                        : AgentOreObservation.isVisibleResource(level, eye, position);
                if (visible && !matches(resource, position, chunk)) {
                    continue;
                }
                kept.add(resource);
            }
            return kept.size() == resources.size()
                    ? this : new State(goalId, dimension, kept, visits, failures, drops);
        }

        State withoutResource(BlockPos position, String kind) {
            List<Resource> kept = resources.stream()
                    .filter(entry -> !entry.position().equals(position) || !entry.kind().equals(kind))
                    .toList();
            return kept.size() == resources.size()
                    ? this : new State(goalId, dimension, kept, visits, failures, drops);
        }

        /** 记录实际落脚格，只清除该格的旧失败。 */
        State withVisit(BlockPos position) {
            if (position == null) {
                return this;
            }
            List<BlockPos> merged = new ArrayList<>(visits);
            merged.removeIf(existing -> existing.distSqr(position) <= DEDUPE_DISTANCE
                    * DEDUPE_DISTANCE);
            merged.add(position.immutable());
            while (merged.size() > MAX_VISITS) {
                merged.remove(0);
            }
            List<Failure> kept = new ArrayList<>(failures.size());
            for (Failure failure : failures) {
                if (!failure.target().equals(position)) {
                    kept.add(failure);
                }
            }
            return new State(goalId, dimension, resources, merged, kept, drops);
        }

        /** 记录一次真实导航失败；同一目标/出发点去重并保持有界。 */
        State withFailure(BlockPos target, BlockPos from, String reason, long tick) {
            if (target == null || from == null) {
                return this;
            }
            List<Failure> merged = new ArrayList<>(failures.size() + 1);
            boolean stoneApproach = STONE_APPROACH_EXHAUSTED.equals(reason);
            for (Failure failure : failures) {
                boolean priorStoneApproach = STONE_APPROACH_EXHAUSTED.equals(failure.reason());
                boolean same = stoneApproach == priorStoneApproach
                        && (stoneApproach ? failure.target().equals(target)
                        : failure.target().distSqr(target) <= SAME_TARGET_SQR)
                        && failure.from().distSqr(from) <= SAME_ORIGIN_SQR;
                if (!same) {
                    merged.add(failure);
                }
            }
            merged.add(new Failure(target.immutable(), from.immutable(),
                    reason == null ? "unknown" : reason, tick));
            while (merged.size() > MAX_FAILURES) {
                merged.remove(0);
            }
            return new State(goalId, dimension, resources, visits, merged, drops);
        }

        State withDrop(BlockPos from, BlockPos to, long tick) {
            if (from == null || to == null) return this;
            List<Drop> merged = new ArrayList<>(drops);
            merged.removeIf(drop -> drop.from().equals(from) && drop.to().equals(to));
            merged.add(new Drop(from.immutable(), to.immutable(), tick));
            while (merged.size() > MAX_DROPS) merged.remove(0);
            return new State(goalId, dimension, resources, visits, failures, merged);
        }

        /**
         * 该目标坐标是否仍应被排除：只有同一目标且女仆仍站在失败时的相近出发点附近才排除；
         * 女仆走到新的位置说明相关事实已变化，允许用新路线重试。
         */
        boolean isFailed(BlockPos target, BlockPos maidPosition) {
            if (target == null || maidPosition == null) {
                return false;
            }
            for (Failure failure : failures) {
                if (!STONE_APPROACH_EXHAUSTED.equals(failure.reason())
                        && failure.target().distSqr(target) <= SAME_TARGET_SQR
                        && failure.from().distSqr(maidPosition) <= SAME_ORIGIN_SQR) {
                    return true;
                }
            }
            return false;
        }

        boolean stoneApproachFailed(BlockPos target, BlockPos from) {
            return from != null && failures.stream().anyMatch(failure -> STONE_APPROACH_EXHAUSTED.equals(failure.reason())
                    && failure.target().equals(target) && failure.from().distSqr(from) <= SAME_ORIGIN_SQR);
        }

        /** 是否靠近已经真实抵达过的采样站；用于探索候选的空间去重。 */
        boolean isNearVisit(BlockPos position) {
            if (position == null) {
                return false;
            }
            double limit = DEDUPE_DISTANCE * DEDUPE_DISTANCE;
            for (BlockPos visit : visits) {
                if (visit.distSqr(position) <= limit) {
                    return true;
                }
            }
            return false;
        }

        /** 当前阶段匹配的资源线索，按最近确认顺序返回。 */
        List<Resource> matching(String kind) {
            if (kind == null) {
                return List.of();
            }
            List<Resource> result = new ArrayList<>();
            for (Resource resource : resources) {
                if (kind.equals(resource.kind())) {
                    result.add(resource);
                }
            }
            return List.copyOf(result);
        }

        /** 当前可见资源目标里最近的一个，供选项优先返回。 */
        Resource nearest(String kind, Vec3 eye) {
            if (eye == null) {
                return null;
            }
            Resource best = null;
            double bestDistance = Double.MAX_VALUE;
            for (Resource resource : matching(kind)) {
                double distance = eye.distanceToSqr(resource.position().getCenter());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = resource;
                }
            }
            return best;
        }
    }

    private static LevelChunk loadedChunk(ServerLevel level, BlockPos pos) {
        if (pos == null || !level.isInWorldBounds(pos)) {
            return null;
        }
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private static boolean matches(Resource resource, BlockPos position, LevelChunk chunk) {
        BlockState state = chunk.getBlockState(position);
        return switch (resource.kind()) {
            case "iron" -> state.is(BlockTags.IRON_ORES);
            case "log" -> state.is(BlockTags.LOGS);
            case "stone" -> AgentOreObservation.isVanillaStone(state);
            case "station" -> state.is(Blocks.CRAFTING_TABLE) || state.is(Blocks.FURNACE);
            case "tool_block" -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(resource.id());
            default -> false;
        };
    }
}
