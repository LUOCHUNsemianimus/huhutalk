package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 只读、有界的可见落脚候选观察。用于起点附近没有可见原料时，给模型少量可以亲自走去的
 * 观察方向，避免它只能原地 wait。
 *
 * <p>候选只来自 {@code ServerChunkCache.getChunkNow} 返回的已加载区块，不触发区块加载。
 * 每个候选都要求脚部与头部为空、脚下有实心且无流体的支撑、没有明显危险的底部，并且从
 * 女仆眼睛到脚部站位之间存在与 {@link AgentOreObservation} 相同的保守空气通道。结果只表示
 * “当前已加载、可见、站得下的少量位置”，不表示可达、可寻路或已被保留；实际移动仍由普通
 * {@code navigate} 按原有距离、路径、预算和回执复核。</p>
 */
final class AgentScoutObservation {

    /** 候选与本卡导航上限之间留出余量，避免给出超出普通导航距离的位置。 */
    static final int MIN_DISTANCE = 4;
    static final int MAX_DISTANCE = 10;
    /** 单次最多返回的候选数。 */
    static final int MAX_CANDIDATES = 6;
    /** 每个方位只取近、中、远三档，保持“4–10 格邻近方位抽样”。 */
    private static final int[] SAMPLE_DISTANCES = {MIN_DISTANCE, 7, MAX_DISTANCE};
    /** 在同一列内优先尝试与女仆脚部同一高度，再向上下小幅搜索。 */
    private static final int[] VERTICAL_OFFSETS = {0, 1, -1, 2, -2, 3, -3, 4, -4};
    /** 八个基本方位，斜向按 1/√2 折算为整数偏移。 */
    private static final int[][] BEARING_VECTORS = {
            {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}
    };

    private AgentScoutObservation() {
    }

    /**
     * 一次有界抽样；{@code unloadedColumns} 仅用于标记观察不完整，不把未加载区块当作候选。
     */
    record Scan(int columnsSampled, int unloadedColumns, List<BlockPos> candidates) {
    }

    static Scan scan(ServerLevel level, BlockPos origin, Vec3 eye, List<BlockPos> recentArrivals) {
        List<BlockPos> candidates = new ArrayList<>();
        Set<Long> seenColumns = new HashSet<>();
        int sampled = 0;
        int unloaded = 0;

        scan:
        for (int distance : SAMPLE_DISTANCES) {
            for (int[] bearing : BEARING_VECTORS) {
                boolean diagonal = bearing[0] != 0 && bearing[1] != 0;
                int step = diagonal ? (int) Math.round(distance / Math.sqrt(2.0D)) : distance;
                BlockPos column = origin.offset(step * bearing[0], 0, step * bearing[1]);
                if (!level.getWorldBorder().isWithinBounds(column) || !seenColumns.add(column.asLong())) {
                    continue;
                }
                LevelChunk chunk = level.getChunkSource()
                        .getChunkNow(column.getX() >> 4, column.getZ() >> 4);
                if (chunk == null) {
                    // 未加载区块不读取、不加载；该方位没有被当作候选。
                    unloaded++;
                    continue;
                }
                sampled++;
                for (int verticalOffset : VERTICAL_OFFSETS) {
                    int y = origin.getY() + verticalOffset;
                    if (level.isOutsideBuildHeight(y - 1) || level.isOutsideBuildHeight(y)
                            || level.isOutsideBuildHeight(y + 1)) {
                        continue;
                    }
                    BlockPos feetPos = new BlockPos(column.getX(), y, column.getZ());
                    if (recentArrivals.contains(feetPos)) {
                        continue;
                    }
                    BlockState feet = chunk.getBlockState(feetPos);
                    BlockState head = chunk.getBlockState(feetPos.above());
                    BlockState support = chunk.getBlockState(feetPos.below());
                    if (!isOpen(feet) || !isOpen(head) || !isSafeSupport(support)) {
                        continue;
                    }
                    if (!AgentOreObservation.isVisibleTarget(level, eye, feetPos)) {
                        continue;
                    }
                    candidates.add(feetPos.immutable());
                    if (candidates.size() >= MAX_CANDIDATES) {
                        break scan;
                    }
                    // 每列只取一个站位，避免同一方位刷满候选列表。
                    break;
                }
            }
        }
        return new Scan(sampled, unloaded, List.copyOf(candidates));
    }

    /** 脚部与头部必须是无流体的空气。 */
    private static boolean isOpen(BlockState state) {
        return state.isAir() && state.getFluidState().isEmpty();
    }

    /** 支撑必须是实心、无流体且不是明显危险的方块。 */
    private static boolean isSafeSupport(BlockState state) {
        return !state.isAir()
                && state.isSolid()
                && state.getFluidState().isEmpty()
                && !isDangerous(state);
    }

    /** 只拒绝明确危险的底部；不尝试推断完整伤害或寻路代价。 */
    private static boolean isDangerous(BlockState state) {
        return state.getFluidState().is(FluidTags.LAVA)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POWDER_SNOW);
    }
}
