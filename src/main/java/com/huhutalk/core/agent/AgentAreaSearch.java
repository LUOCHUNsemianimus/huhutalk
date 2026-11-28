package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Search memory only. The caller supplies confirmed route stations and executes every move. */
final class AgentAreaSearch {
    enum Kind { EXPLORE, RETREAT, EXHAUSTED }
    record Choice(Kind kind, BlockPos target) { }
    private record Edge(BlockPos from, BlockPos to) { }

    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[] HEIGHTS = {0, 1, -1};
    private final int limit;
    private final Set<BlockPos> visited = new HashSet<>();
    private final Set<Edge> failed = new HashSet<>();
    private boolean failuresFull;
    private final AgentSearchProgress progress;

    AgentAreaSearch(BlockPos initial, int limit) {
        if (initial == null || limit < 1) throw new IllegalArgumentException("invalid search memory");
        this.limit = limit;
        this.progress = new AgentSearchProgress(initial, 8);
        visited.add(initial.immutable());
    }

    /** Route ends at current; previous is an optional confirmed predecessor outside its root. */
    Choice next(BlockPos current, List<BlockPos> route, BlockPos previous,
                Predicate<BlockPos> inArea, Predicate<BlockPos> safeStand) {
        if (current == null || route == null || route.isEmpty() || inArea == null || safeStand == null
                || !current.equals(route.get(route.size() - 1))) throw new IllegalArgumentException("invalid route");
        for (int i = 0; i < route.size(); i++) {
            if (route.get(i) == null || (i > 0 && !adjacent(route.get(i - 1), route.get(i))))
                throw new IllegalArgumentException("invalid route segment");
        }
        if (previous != null && !adjacent(route.get(0), previous))
            throw new IllegalArgumentException("invalid predecessor");
        if (visited.size() < limit && !failuresFull) {
            List<BlockPos> candidates = new ArrayList<>();
            for (int dy : HEIGHTS) for (int[] direction : DIRECTIONS) {
                BlockPos candidate = current.offset(direction[0], dy, direction[1]);
                if (inArea.test(candidate) && !visited.contains(candidate)
                        && !failed.contains(new Edge(current, candidate)) && safeStand.test(candidate))
                    candidates.add(candidate);
            }
            List<BlockPos> ranked = progress.rank(candidates, pos -> true);
            if (!ranked.isEmpty()) return new Choice(Kind.EXPLORE, ranked.getFirst());
        }
        BlockPos back = route.size() > 1 ? route.get(route.size() - 2) : previous;
        // A confirmed predecessor explicitly permits crossing the root boundary.
        if (back != null && safeStand.test(back)) return new Choice(Kind.RETREAT, back.immutable());
        return new Choice(Kind.EXHAUSTED, null);
    }

    /** A failed command records only its directed edge, independently of visits. */
    void failed(BlockPos from, BlockPos target) {
        if (from == null || target == null || !adjacent(from, target)) throw new IllegalArgumentException("invalid edge");
        Edge edge = new Edge(from.immutable(), target.immutable());
        if (!failed.contains(edge)) {
            if (failed.size() == limit) failuresFull = true;
            else failed.add(edge);
        }
    }

    /** Only an exact, safe landing confirms a visit and clears that directed failure. */
    boolean observe(BlockPos from, BlockPos target, BlockPos actual, boolean landedSafe) {
        if (from == null || target == null || !adjacent(from, target)) throw new IllegalArgumentException("invalid edge");
        if (!landedSafe || !target.equals(actual)) return false;
        if (!visited.contains(target) && visited.size() == limit) return false;
        visited.add(target.immutable());
        progress.observe(actual);
        failed.remove(new Edge(from, target));
        return true;
    }

    private static boolean adjacent(BlockPos a, BlockPos b) {
        return Math.abs((long) a.getX() - b.getX()) + Math.abs((long) a.getZ() - b.getZ()) == 1
                && Math.abs((long) a.getY() - b.getY()) <= 1;
    }
}
