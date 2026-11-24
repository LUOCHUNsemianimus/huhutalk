package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.ai.navigation.MaidNodeEvaluator;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.navigation.MaidPathNavigation;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** A single observation's bounded, isolated native path queries. */
final class AgentScoutRoutes {
    private static final int LIMIT = 16;
    private final ServerLevel level;
    private final EntityMaid maid;
    private final BlockPos origin;
    private final NodeEvaluator actual;
    private final boolean drySurface;
    private final Map<BlockPos, Path> cache = new HashMap<>();
    private int queries;

    AgentScoutRoutes(ServerLevel level, EntityMaid maid, boolean drySurface) {
        this.drySurface = drySurface;
        this.level = level;
        this.maid = maid;
        this.origin = maid.blockPosition();
        this.actual = maid.getNavigation() instanceof MaidPathNavigation
                && maid.getNavigation().getNodeEvaluator().getClass() == MaidNodeEvaluator.class
                && maid.onGround() && !maid.isInLiquid() && !maid.isPassenger()
                ? maid.getNavigation().getNodeEvaluator() : null;
    }

    Path query(BlockPos target) {
        if (target == null) return null;
        if (cache.containsKey(target)) return cache.get(target);
        Path path = null;
        if (actual != null && queries < LIMIT && !origin.equals(target)
                && origin.distSqr(target) <= AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE
                && AgentScoutObservation.isUsableStand(level, target)) {
            queries++;
            float range = (float) maid.getAttributeValue(Attributes.FOLLOW_RANGE);
            int radius = (int) (range + 8.0F);
            PathNavigationRegion region = new PathNavigationRegion(level, origin.offset(-radius, -radius, -radius),
                    origin.offset(radius, radius, radius));
            TrackedEvaluator evaluator = new TrackedEvaluator();
            evaluator.setCanOpenDoors(actual.canOpenDoors());
            evaluator.setCanPassDoors(actual.canPassDoors());
            evaluator.setCanFloat(actual.canFloat());
            evaluator.setCanWalkOverFences(actual.canWalkOverFences());
            try {
                path = new PathFinder(evaluator, Mth.floor(range * 16.0F))
                        .findPath(region, maid, Set.of(target), range, 0, 1.0F);
            } finally {
                if (evaluator.prepared) evaluator.done();
            }
            if (path != null) {
                for (int i = 0; i < path.getNodeCount(); i++) {
                    Node node = path.getNode(i);
                    if (node == null || !AgentNavigation.isChunkLoaded(level, node.asBlockPos())) {
                        path = null;
                        break;
                    }
                }
            }
        }
        cache.put(target.immutable(), path);
        return path;
    }

    boolean reachable(BlockPos target) {
        Path path = query(target);
        if (!AgentScoutObservation.endsAt(path, target)) return false;
        if (!drySurface || safeSurfacePath(level, path)) return true;
        AgentSurfaceSwim.Result surface = AgentSurfaceSwim.inspect(level, path, target);
        return surface.water() && surface.failure() == null;
    }

    boolean dryRoute(BlockPos target) {
        if (!drySurface) return true;
        Path path = query(target);
        return AgentScoutObservation.endsAt(path, target) && safeSurfacePath(level, path);
    }

    BlockPos relay(BlockPos target, AgentResourceMemory.State memory) {
        Path path = query(target);
        if (path == null || reachable(target)) return null;
        for (int i = path.getNodeCount() - 1; i > 0; i--) {
            BlockPos pos = path.getNode(i).asBlockPos();
            if (!AgentScoutObservation.makesProgress(origin, target, pos)
                    || (memory != null && (memory.isNearVisit(pos) || memory.isFailed(pos, origin)))
                    || !AgentScoutObservation.isUsableStand(level, pos)
                    || !AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), pos)) continue;
            if (reachable(pos)) return pos;
        }
        return null;
    }

    static boolean allNodesDry(ServerLevel level, Path path) {
        for (int i = 0; i < path.getNodeCount(); i++) {
            if (!AgentScoutObservation.isUsableStand(level, path.getNode(i).asBlockPos())) return false;
        }
        return true;
    }

    static boolean safeSurfacePath(ServerLevel level, Path path) {
        if (!allNodesDry(level, path)) return false;
        for (int i = 1; i < path.getNodeCount(); i++) {
            if (!AgentCaveRouteAction.safeSurfaceEdge(path.getNode(i - 1).asBlockPos(),
                    path.getNode(i).asBlockPos(), side -> safeCavePathSide(level, side))) return false;
        }
        return true;
    }

    private static boolean safeCavePathSide(ServerLevel level, BlockPos side) {
        if (!level.isInWorldBounds(side) || !AgentNavigation.isChunkLoaded(level, side)) return false;
        return level.getBlockState(side).isCollisionShapeFullBlock(level, side)
                || AgentScoutObservation.isUsableStand(level, side)
                || AgentScoutObservation.isUsableStand(level, side.below())
                || AgentScoutObservation.isUsableStand(level, side.above());
    }

    private static final class TrackedEvaluator extends MaidNodeEvaluator {
        private boolean prepared;
        @Override public void prepare(PathNavigationRegion region, net.minecraft.world.entity.Mob mob) {
            super.prepare(region, mob);
            prepared = true;
        }
        @Override public void done() {
            try { super.done(); } finally { prepared = false; }
        }
    }
}
