package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.move.MaidMoveToTask;
import com.huhutalk.core.move.TaskMoveTo;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import net.minecraft.core.BlockPos;

import java.util.Map;
import java.util.WeakHashMap;

/** 只决定临时实体运算需求。是否持票始终由 TicketManager 判断。 */
final class MaidTickDemand {
    private static final int STALL_TICKS = 400;
    private static final int RETRY_INTERVAL = 1200;
    private static final int RETRY_TICKS = 100;
    private final Map<EntityMaid, Progress> walks = new WeakHashMap<>();

    boolean needsTicks(EntityMaid maid, int now) {
        BlockPos target = null;
        long request = 0;
        if (maid.isAlive() && !maid.isOrderedToSit()) {
            if (maid.getTask() == TaskMoveTo.INSTANCE && MaidMoveData.hasTarget(maid)) {
                if (!MaidMoveToTask.waitingForOwner(maid)) {
                    target = MaidMoveData.resolveTarget(maid);
                    // 无效目标仍需一次行为更新执行原本的取消和恢复逻辑。
                    if (target == null) target = maid.blockPosition();
                    request = MaidMoveData.requestTime(maid);
                }
            } else if (maid.getTask() == MaidPicnicMovement.TASK) {
                target = MaidPicnicMovement.walkDestination(maid, now);
            }
        }
        if (target == null) {
            walks.remove(maid);
            return false;
        }
        var state = walks.get(maid);
        double distance = maid.distanceToSqr(target.getX()+0.5, target.getY(), target.getZ()+0.5);
        if (state == null || state.request != request || !state.target.equals(target)) {
            walks.put(maid, new Progress(target, request, now, distance));
            return true;
        }
        if (distance < state.best - 0.25) {
            state.best = distance;
            state.lastProgress = now;
        }
        int stalled = now - state.lastProgress;
        // 不取消玩家的指令。长期无进展时只短时重试，外部帮助或重发后可继续。
        return stalled < STALL_TICKS || stalled % RETRY_INTERVAL < RETRY_TICKS;
    }

    void clear() {
        walks.clear();
    }

    private static final class Progress {
        final BlockPos target;
        final long request;
        int lastProgress;
        double best;

        Progress(BlockPos target, long request, int now, double distance) {
            this.target = target;
            this.request = request;
            this.lastProgress = now;
            this.best = distance;
        }
    }
}
