package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.pathfinder.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.function.Predicate;

/** Transient candidate and navigation identity; only confirmed route stations are persisted. */
final class AgentCaveRouteAction {
    final String goalId;
    final List<BlockPos> visited = new ArrayList<>();
    final List<BlockPos> failed = new ArrayList<>();
    private final List<BlockPos> surfaceTrail = new ArrayList<>();
    boolean surfaceMove;
    AgentAreaSearch area;
    int areaRootLength;
    boolean areaRetreat;
    boolean areaScanned;
    static final int MAX_MEMORY = 128;

    void remember(List<BlockPos> memory, BlockPos pos) {
        if (!memory.contains(pos)) {
            if (memory.size() >= MAX_MEMORY) memory.remove(0);
            memory.add(pos.immutable());
        }
    }

    /** Record only the actual safe endpoint. Returning to a previous branch folds the trail. */
    void confirmSurfaceStand(BlockPos feet) {
        int previous = surfaceTrail.indexOf(feet);
        if (previous >= 0) {
            surfaceTrail.subList(previous + 1, surfaceTrail.size()).clear();
            return;
        }
        remember(surfaceTrail, feet);
    }

    void restartSurfaceTrail(BlockPos actual) {
        surfaceTrail.clear();
        confirmSurfaceStand(actual);
    }

    static boolean mayResettleSurface(AgentCaveRoute.Phase phase, int routeSize, boolean actionPending) {
        return phase == AgentCaveRoute.Phase.SEARCHING && routeSize == 1 && !actionPending;
    }

    List<BlockPos> surfaceBacktracks() {
        List<BlockPos> candidates = new ArrayList<>();
        for (int index = surfaceTrail.size() - 2; index >= 0 && candidates.size() < 8; index--) {
            BlockPos pos = surfaceTrail.get(index);
            if (!failed.contains(pos)) candidates.add(pos);
        }
        return candidates;
    }

    boolean excluded(BlockPos pos) {
        return visited.contains(pos) || failed.contains(pos);
    }
    List<BlockPos> path;
    int index;
    String actionId;
    BlockPos target;
    long handoffStart = -1L;
    long landingStart = -1L;
    boolean correctionAttempted;
    Path landingPath;
    BlockPos correctionMiddle;
    long externalWaitStart = -1L;
    long surfaceAnchorUnstableSince = -1L;
    boolean observedDescent;
    long landingReplanStart;
    int planningRequestsBeforeLandingReplan;
    AgentCaveRoute.Phase phaseAfterLandingReplan;

    static boolean nearLanding(double x, double y, double z, BlockPos target) {
        return Math.abs(x - target.getX() - 0.5D) <= 3.0D
                && Math.abs(z - target.getZ() - 0.5D) <= 3.0D
                && y >= target.getY() - 8.0D && y <= target.getY() + 2.0D;
    }

    static boolean largeOffset(BlockPos target, BlockPos actual) {
        return Math.abs(target.getY() - actual.getY()) > 1
                || Math.abs(target.getX() - actual.getX()) + Math.abs(target.getZ() - actual.getZ()) > 2;
    }

    /** Turn or hop edges need dry adjacent footing or a blocking wall on either side. */
    static boolean safeSurfaceEdge(BlockPos from, BlockPos to, Predicate<BlockPos> safeSide) {
        int x = Integer.signum(to.getX() - from.getX());
        int z = Integer.signum(to.getZ() - from.getZ());
        if (x != 0 && z != 0) {
            return safeSide.test(from.offset(x, 0, 0)) && safeSide.test(from.offset(0, 0, z));
        }
        if (from.getY() == to.getY() || x == 0 && z == 0) return true;
        return safeSide.test(from.offset(z, 0, x)) && safeSide.test(from.offset(-z, 0, -x))
                && safeSide.test(to.offset(z, 0, x)) && safeSide.test(to.offset(-z, 0, -x));
    }

    static boolean awaitingSurfaceFooting(long now, long terminalTick, boolean safeFooting) {
        return !safeFooting && now >= terminalTick && now - terminalTick < 20;
    }

    void clearSegment(long now) {
        actionId = null;
        landingStart = -1L;
        landingPath = null;
        correctionAttempted = false;
        correctionMiddle = null;
        observedDescent = false;
        handoffStart = now;
    }

    static boolean countsSearchTick(AgentCaveRoute.Phase phase, boolean phoneActive,
                                    boolean workActive, boolean externalWait) {
        return phase == AgentCaveRoute.Phase.SEARCHING && !phoneActive && workActive && !externalWait;
    }

    static boolean descentEligible(boolean onGround, double speed, double x, double y, double z,
                                   BlockPos target, boolean workActive, boolean supportValid) {
        return !onGround && speed <= 0.0D && workActive && supportValid
                && y >= target.getY() && y <= target.getY() + 1.1D
                && Math.abs(x - target.getX() - 0.5D) <= 0.85D
                && Math.abs(z - target.getZ() - 0.5D) <= 0.85D;
    }

    boolean waitingFor(String id) {
        return landingStart >= 0 && actionId != null && actionId.equals(id);
    }

    static boolean adjacent(BlockPos feet, BlockPos target) {
        return feet.getY() == target.getY()
                && Math.abs(feet.getX() - target.getX()) + Math.abs(feet.getZ() - target.getZ()) == 1;
    }

    static boolean diagonal(BlockPos a, BlockPos b) {
        return a.getY() == b.getY() && Math.abs(a.getX() - b.getX()) == 1
                && Math.abs(a.getZ() - b.getZ()) == 1;
    }

    static boolean refreshSearchAnchor(AgentCaveRoute.Phase phase, int routeSize, boolean actionPending,
                                       boolean onGround, boolean safe, BlockPos anchor, BlockPos feet) {
        return phase == AgentCaveRoute.Phase.SEARCHING && routeSize == 1 && !actionPending
                && onGround && safe && (adjacent(anchor, feet) || diagonal(anchor, feet));
    }

    static boolean confirmedArrival(boolean caveOwned, boolean onGround, boolean supportValid,
                                    BlockPos target, BlockPos feet) {
        return caveOwned && onGround && supportValid && target.equals(feet);
    }

    static boolean correctionEdge(BlockPos previous, BlockPos node, BlockPos start, BlockPos end) {
        return (node.equals(start) || node.equals(end))
                && !(previous.equals(end) && node.equals(start))
                && (node.equals(previous) || adjacent(previous, node));
    }

    AgentCaveRouteAction(String goalId) {
        this.goalId = goalId;
    }
}
