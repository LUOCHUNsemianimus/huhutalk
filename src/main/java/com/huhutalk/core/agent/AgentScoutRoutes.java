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
                && maid.onGround() && !AgentNativeGeometry.inLiquid(maid) && !maid.isPassenger()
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

    /** First unsafe node of a dry return route near camp. Native paths supply the walkable edges. */
    static int villageReturnLimit(ServerLevel level, EntityMaid maid, Path path) {
        int start = path.getNextNodeIndex();
        BlockPos previous = start == 0 ? maid.blockPosition() : path.getNodePos(start - 1);
        double previousHeight = start == 0 ? maid.getY() : villageFloor(level, maid, previous);
        for (int i = start; i < path.getNodeCount(); i++) {
            var node = path.getNodePos(i);
            double height = villageFloor(level, maid, node);
            int dx = node.getX() - previous.getX();
            int dz = node.getZ() - previous.getZ();
            if (!Double.isFinite(height) || !Double.isFinite(previousHeight)
                    || Math.abs(height - previousHeight) > 1.0001
                    || Math.abs(dx) > 1 || Math.abs(dz) > 1
                    || height != previousHeight && (dx == 0 && dz == 0
                            || !villageBodyClear(level, maid, height > previousHeight ? previous : node,
                                    Math.max(height, previousHeight)))
                    || dx != 0 && dz != 0 && (!safeCavePathSide(level, previous.offset(dx, 0, 0))
                            || !safeCavePathSide(level, previous.offset(0, 0, dz)))) return i;
            previous = node;
            previousHeight = height;
        }
        return path.getNodeCount();
    }

    static double villageFloor(ServerLevel level, EntityMaid maid, BlockPos node) {
        double height = AgentScoutObservation.standHeight(level, node);
        if (!Double.isFinite(height)) {
            // A native node can sit above partial support, or inside a stair's lower cell.
            for (var pos : java.util.List.of(node, node.below())) {
                var state = AgentProductionRoute.loaded(level, pos);
                if (state == null || !state.getFluidState().isEmpty() || AgentScoutObservation.isDangerous(state)
                        || state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return Double.NaN;
                var shape = state.getCollisionShape(level, pos);
                for (var box : shape.toAabbs()) {
                    if (box.minX <= .5 && box.maxX >= .5 && box.minZ <= .5 && box.maxZ >= .5) {
                        double top = pos.getY() + box.maxY;
                        if (Math.abs(top - node.getY()) < 1) height = Math.max(
                                Double.isFinite(height) ? height : Double.NEGATIVE_INFINITY, top);
                    }
                }
                if (Double.isFinite(height)) break;
                if (!shape.isEmpty()) return Double.NaN;
            }
        }
        if (!Double.isFinite(height)) return Double.NaN;
        var support = AgentProductionRoute.loaded(level, BlockPos.containing(
                node.getX() + .5, height - 1.0E-5, node.getZ() + .5));
        if (support == null || support.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) return Double.NaN;
        return villageBodyClear(level, maid, node, height) ? height : Double.NaN;
    }

    private static boolean villageBodyClear(ServerLevel level, EntityMaid maid, BlockPos node, double height) {
        double halfWidth = maid.getBbWidth() / 2.0;
        double x = node.getX() + .5;
        double z = node.getZ() + .5;
        var body = new net.minecraft.world.phys.AABB(x - halfWidth, height + 1.0E-5, z - halfWidth,
                x + halfWidth, height + maid.getBbHeight(), z + halfWidth);
        for (var pos : BlockPos.betweenClosed(BlockPos.containing(body.minX, body.minY, body.minZ),
                BlockPos.containing(body.maxX, body.maxY, body.maxZ))) {
            var state = AgentProductionRoute.loaded(level, pos);
            if (state == null || !state.getFluidState().isEmpty() || AgentScoutObservation.isDangerous(state)) {
                return false;
            }
        }
        return !level.getBlockCollisions(maid, body).iterator().hasNext();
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
