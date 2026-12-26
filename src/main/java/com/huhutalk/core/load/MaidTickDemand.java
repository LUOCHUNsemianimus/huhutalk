package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.move.MaidMoveToTask;
import com.huhutalk.core.move.TaskMoveTo;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import net.minecraft.core.BlockPos;

import java.util.Map;
import java.util.WeakHashMap;

final class MaidTickDemand {
    private final Map<EntityMaid, WalkProgress> walks = new WeakHashMap<>();

    boolean needsTicks(EntityMaid maid, int now) {
        BlockPos target = null;
        long request = 0;
        if (maid.isAlive() && !maid.isOrderedToSit()) {
            if (maid.getTask() == TaskMoveTo.INSTANCE && MaidMoveData.hasTarget(maid)
                    && !MaidMoveToTask.waitingForOwner(maid)) {
                target = MaidMoveData.resolveTarget(maid);
                // Let the existing behavior process an invalid target on its next update.
                if (target == null) target = maid.blockPosition();
                request = MaidMoveData.requestTime(maid);
            } else if (maid.getTask() == MaidPicnicMovement.TASK) {
                target = MaidPicnicMovement.walkDestination(maid, now);
            }
        }
        if (target == null) {
            walks.remove(maid);
            return false;
        }
        double distance = maid.distanceToSqr(target.getX() + 0.5, target.getY(), target.getZ() + 0.5);
        return walks.computeIfAbsent(maid, ignored -> new WalkProgress()).update(target, request, now, distance);
    }

    void clear() {
        walks.clear();
    }

    static final class WalkProgress {
        private BlockPos target;
        private long request;
        private double best;
        private int lastProgress;

        boolean update(BlockPos destination, long requestTime, int now, double distance) {
            if (!destination.equals(target) || requestTime != request || distance < best - 0.25) {
                target = destination;
                request = requestTime;
                best = distance;
                lastProgress = now;
            }
            int stalled = now - lastProgress;
            return stalled < 400 || stalled % 1200 < 100;
        }
    }
}
