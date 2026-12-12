package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Ranking memory based solely on confirmed positions; it never grants access to a candidate. */
final class AgentSearchProgress {
    private final int cellSize;
    private final Map<Long, Integer> coverage = new HashMap<>();
    private BlockPos current;
    private int headingX;
    private int headingZ;

    AgentSearchProgress(BlockPos start, int cellSize) {
        if (start == null || cellSize < 1) throw new IllegalArgumentException("invalid search origin");
        this.cellSize = cellSize;
        observe(start);
    }

    void observe(BlockPos actual) {
        if (actual == null || actual.equals(current)) return;
        if (current != null) {
            headingX = Integer.signum(actual.getX() - current.getX());
            headingZ = Integer.signum(actual.getZ() - current.getZ());
        }
        current = actual.immutable();
        coverage.merge(cell(actual), 1, Integer::sum);
    }

    List<BlockPos> rank(List<BlockPos> candidates, Predicate<BlockPos> safe) {
        return rank(candidates, safe, null);
    }

    List<BlockPos> rank(List<BlockPos> candidates, Predicate<BlockPos> safe, BlockPos visibleHint) {
        List<BlockPos> result = new ArrayList<>();
        for (BlockPos candidate : candidates) if (candidate != null && safe.test(candidate)) result.add(candidate);
        result.sort(Comparator.comparingInt((BlockPos p) -> coverage.getOrDefault(cell(p), 0))
                .thenComparingDouble(p -> visibleHint == null ? 0.0 : p.distSqr(visibleHint))
                .thenComparing(Comparator.comparingInt((BlockPos p) ->
                        headingX * Integer.signum(p.getX() - current.getX())
                                + headingZ * Integer.signum(p.getZ() - current.getZ())).reversed()));
        return List.copyOf(result);
    }

    static boolean withinHorizontalRange(BlockPos origin, BlockPos candidate, int range) {
        long dx = (long) candidate.getX() - origin.getX();
        long dz = (long) candidate.getZ() - origin.getZ();
        return Math.abs(dx) <= range && Math.abs(dz) <= range && dx * dx + dz * dz <= (long) range * range;
    }

    private long cell(BlockPos pos) {
        return ((long) Math.floorDiv(pos.getX(), cellSize) << 32)
                ^ (Math.floorDiv(pos.getZ(), cellSize) & 0xffffffffL);
    }
}
