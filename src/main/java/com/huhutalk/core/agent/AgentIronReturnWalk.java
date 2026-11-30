package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

/** Runtime navigation only. A loaded trip always plans from the maid's actual position. */
final class AgentIronReturnWalk {
    private static final int PATH_TIMEOUT = 160;
    private static final int RETRY_INTERVAL = 10;
    private static final int DIRECT_RANGE = 24;
    private static final double HANDOFF_DISTANCE_SQ = 9;
    private static final int TRAIL_PROBES = 6;

    private final AgentIronReturnEgress egress = new AgentIronReturnEgress();
    private AgentNativePathBinding binding;
    private BlockPos pathOwnerTarget;
    private boolean pathTracksOwner;
    private long pathStarted;
    private long nextPlan;
    private EntityMaid sampledMaid;
    private Vec3 lastPosition;
    private long sampledAt;

    AgentIronReturnState tick(AgentIronReturnState trip, EntityMaid maid, ServerLevel level, ServerPlayer owner,
                              AgentGoal goal, long now) {
        BlockPos target = owner.blockPosition();
        BlockPos feet = maid.blockPosition();
        Vec3 current = maid.position();
        boolean discontinuity = sampledMaid == maid && sampledAt == now - 1 && current.distanceTo(lastPosition) > 4;
        sampledMaid = maid;
        lastPosition = current;
        sampledAt = now;
        trip = trip.retarget(target, trip.reason());
        if (discontinuity) {
            close();
            return trip.finish(AgentIronReturnState.Phase.INTERRUPTED, "position_discontinuity");
        }
        if (!AgentMaterialRun.priorityClear(maid)) return pause(trip, "movement_priority");
        if (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()) return pause(trip, "navigation_busy");
        if (binding != null && (binding.maid() != maid || !binding.owns())) {
            return pause(trip, "navigation_busy");
        }
        if (binding == null && AgentAutonomousWork.hasActivePath(maid)) return pause(trip, "navigation_busy");
        if (ownerReached(maid, owner)) {
            close();
            return trip.finish(AgentIronReturnState.Phase.ARRIVED, "owner_reached");
        }
        if (!maid.onGround()) return trip;
        if (binding != null) {
            boolean movedTarget = pathTracksOwner
                    && (pathOwnerTarget.distSqr(target) >= 4 || pathOwnerTarget.getY() != target.getY());
            if (!binding.navigation().isDone() && now - pathStarted < PATH_TIMEOUT
                    && (!movedTarget || now - pathStarted < RETRY_INTERVAL)) return trip;
            releasePath();
            egress.settleStep(maid, now);
        }
        if (now < nextPlan) return trip;
        nextPlan = now + RETRY_INTERVAL;

        var trail = trip.trail();
        for (int i = 0; i < trail.size(); i++) {
            if (feet.equals(trail.get(i))) {
                trip = trip.advance(i);
                break;
            }
        }
        Path path = directPath(maid, level, feet, target);
        pathTracksOwner = path != null;
        if (path == null) {
            if (!egress.active()) {
                path = trailPath(maid, level, feet, trip);
                if (path == null) {
                    path = AgentMaterialRun.nextHop(maid, level, feet, target);
                    pathTracksOwner = path != null;
                }
            }
        }
        String reason = "walking";
        if (path == null) {
            var step = egress.next(trip, maid, level, owner, goal, now);
            path = step.path();
            reason = step.reason();
            if (path == null) return trip.retarget(target, reason);
        } else {
            egress.resetRoute();
        }

        var navigation = maid.getNavigation();
        var before = AgentNativePathBinding.before(navigation);
        if (before == null) return pause(trip, "navigation_unavailable");
        binding = AgentNativePathBinding.installed(maid, level, navigation, path, before,
                navigation.moveTo(path, AgentGoalService.NAVIGATION_SPEED));
        if (binding == null) return pause(trip, "navigation_busy");
        pathStarted = now;
        pathOwnerTarget = target;
        return trip.retarget(target, reason);
    }

    static boolean ownerReached(EntityMaid maid, ServerPlayer owner) {
        return maid.onGround() && maid.distanceToSqr(owner.getX(), owner.getY(), owner.getZ()) <= HANDOFF_DISTANCE_SQ
                && Math.abs(maid.getY() - owner.getY()) <= 1.5 && maid.hasLineOfSight(owner);
    }

    private static Path directPath(EntityMaid maid, ServerLevel level, BlockPos feet, BlockPos target) {
        if (feet.distSqr(target) > DIRECT_RANGE * DIRECT_RANGE) return null;
        if (!feet.equals(target)) {
            Path path = AgentMaterialRun.pathTo(maid, level, target, true);
            if (path != null) return path;
        }
        for (var direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos stand = target.relative(direction);
            if (!feet.equals(stand) && AgentScoutObservation.isUsableStand(level, stand)) {
                Path path = AgentMaterialRun.pathTo(maid, level, stand, true);
                if (path != null) return path;
            }
        }
        return null;
    }

    private static Path trailPath(EntityMaid maid, ServerLevel level, BlockPos feet, AgentIronReturnState trip) {
        int probes = 0;
        var trail = trip.trail();
        // Prefer the latest reachable station when reconnecting after a detour. Every leg is replanned.
        for (int i = trail.size() - 1; i >= 0; i--) {
            BlockPos stand = trail.get(i);
            if (stand.distSqr(feet) > DIRECT_RANGE * DIRECT_RANGE || !AgentScoutObservation.isUsableStand(level, stand)) continue;
            Path path = AgentMaterialRun.pathTo(maid, level, stand, true);
            if (path != null) return path;
            if (++probes == TRAIL_PROBES) break;
        }
        return null;
    }

    AgentIronReturnState pause(AgentIronReturnState trip, String reason) {
        close();
        sampledMaid = null;
        lastPosition = null;
        return trip.retarget(trip.target(), reason);
    }

    void close() {
        releasePath();
        egress.resetRoute();
    }

    private void releasePath() {
        if (binding != null) {
            binding.release();
            binding = null;
        }
    }
}
