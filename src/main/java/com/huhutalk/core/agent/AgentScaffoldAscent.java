package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;

/** Three independently confirmed scaffold steps followed by one exact adjacent walk. */
final class AgentScaffoldAscent {
    private final BlockPos base;
    private final BlockPos platform;
    private final String itemId;
    private final long startTick;
    private AgentScaffoldStep step;
    private int landed;
    private Path path;
    private long walkStart;
    private long settleStart;
    private int settledTicks;
    private BlockState platformSupport;
    private boolean settling;
    private boolean started;
    private String terminal;

    AgentScaffoldAscent(BlockPos base, BlockPos platform, String itemId, long startTick) {
        this.base = base.immutable();
        this.platform = platform.immutable();
        this.itemId = itemId;
        this.startTick = startTick;
    }

    static String preflight(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos base, BlockPos platform, String itemId) {
        if (level == null || maid == null || goal == null || base == null || platform == null) return "invalid_context";
        if (platform.getY() != base.getY() + 3
                || Math.abs(platform.getX() - base.getX()) + Math.abs(platform.getZ() - base.getZ()) != 1) return "invalid_platform";
        String check = AgentScaffoldStep.preflight(level, maid, goal, base, itemId, false);
        if (check != null) return check;
        if (!maid.blockPosition().equals(base)) return "invalid_start";
        check = areaCheck(level, maid, base, platform, itemId, 0, false);
        if (check != null) return check;
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        var item = itemId.equals("minecraft:cobblestone") ? Items.COBBLESTONE : Items.WHITE_WOOL;
        int count = 0;
        for (int i = 0; i < inventory.getSlots(); i++) {
            var stack = inventory.extractItem(i, 3, true);
            if (stack.is(item)) count += stack.getCount();
            if (count >= 3) return null;
        }
        return "item_not_in_backpack";
    }

    String tick(ServerLevel level, EntityMaid maid, AgentGoal goal, long now) {
        if (terminal != null) return terminal;
        if (level == null || maid == null || goal == null) return finish(maid, "invalid_context");
        if (now < startTick || now - startTick >= 160) return finish(maid, "timeout");
        if (!started) {
            String check = preflight(level, maid, goal, base, platform, itemId);
            if (check != null) return finish(maid, check);
            started = true;
        }
        if (maid.level() != level || !maid.isAlive() || maid.isNoAi() || AgentNativeGeometry.inLiquid(maid)) return finish(maid, "maid_unavailable");
        if (!AgentWorkWalk.highPriorityAllowsYield(maid)) return finish(maid, "priority_interrupted");
        String check = areaCheck(level, maid, base, platform, itemId, landed, step != null && step.placed());
        if (check != null) return finish(maid, check);
        if (landed < 3) {
            if (step == null) step = new AgentScaffoldStep(base.above(landed), itemId, now, false);
            String result = step.tick(level, maid, goal, now);
            if (result == null) return null;
            if (!result.equals("arrived")) return finish(maid, result);
            landed++;
            step = null;
            return null;
        }
        if (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()) return finish(maid, "navigation_changed");
        BlockPos top = base.above(3);
        if (settling) {
            Path current = maid.getNavigation().getPath();
            if (current != null && current != path) return finish(maid, "navigation_changed");
            if (!maid.blockPosition().equals(platform)) return finish(maid, "path_deviated");
            if (!level.getBlockState(platform.below()).equals(platformSupport)) return finish(maid, "high_platform_missing");
            if (now < settleStart || now - settleStart >= 15) return finish(maid, "navigation_timeout");
            if (maid.onGround() && Math.abs(maid.getBoundingBox().minY - platform.getY()) < 0.08D
                    && maid.getDeltaMovement().horizontalDistanceSqr() <= 0.06D * 0.06D) {
                if (++settledTicks >= 2) return finish(maid, "arrived");
            } else {
                settledTicks = 0;
            }
            return null;
        }
        if (path == null) {
            if (!maid.onGround() || !maid.blockPosition().equals(top) || !maid.getNavigation().isDone()) return finish(maid, "navigation_changed");
            AgentNavigation.PathResult route = AgentNavigation.createPath(maid, level, platform, true);
            if (!route.ok()) return finish(maid, route.failureReason());
            Path candidate = route.path();
            BlockPos last = top;
            for (int i = 0; i < candidate.getNodeCount(); i++) {
                BlockPos node = candidate.getNode(i).asBlockPos();
                if (!node.equals(top) && !node.equals(platform)) return finish(maid, "path_unsafe");
                last = node;
            }
            if (!last.equals(platform)) return finish(maid, "path_unsafe");
            if (!maid.getNavigation().moveTo(candidate, 0.35D)) return finish(maid, "navigation_failed");
            path = candidate;
            if (maid.getNavigation().getPath() != path) return finish(maid, "navigation_changed");
            walkStart = now;
            return null;
        }
        if (maid.getNavigation().getPath() != path) return finish(maid, "navigation_changed");
        if (!maid.blockPosition().equals(top) && !maid.blockPosition().equals(platform)) return finish(maid, "path_deviated");
        double localX = maid.getX() - platform.getX();
        double localZ = maid.getZ() - platform.getZ();
        if (maid.onGround() && maid.blockPosition().equals(platform)
                && Math.abs(maid.getBoundingBox().minY - platform.getY()) < 0.08D
                && (maid.getNavigation().isDone()
                || (localX >= 0.2D && localX <= 0.8D && localZ >= 0.2D && localZ <= 0.8D))) {
            platformSupport = level.getBlockState(platform.below());
            maid.getNavigation().stop();
            maid.getMoveControl().setWantedPosition(maid.getX(), maid.getY(), maid.getZ(), 0.0D);
            settling = true;
            settleStart = now;
            return null;
        }
        if (now < walkStart || now - walkStart >= 40) return finish(maid, "navigation_timeout");
        return null;
    }

    int placedCount() { return landed + (step != null && step.placed() ? 1 : 0); }
    int landedCount() { return landed; }

    void release(EntityMaid maid) {
        if (maid != null && path != null && maid.getNavigation().getPath() == path) maid.getNavigation().stop();
        if (terminal == null) terminal = "released";
    }

    private String finish(EntityMaid maid, String reason) {
        release(maid);
        terminal = reason;
        return reason;
    }

    private static String areaCheck(ServerLevel level, EntityMaid maid, BlockPos base, BlockPos platform,
                                    String itemId, int landed, boolean currentPlaced) {
        for (int y = -1; y <= 5; y++) {
            BlockPos pos = base.above(y);
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || !AgentNavigation.isChunkLoaded(level, pos)) return "area_unavailable";
        }
        for (int y = -1; y <= 1; y++) {
            BlockPos pos = platform.above(y);
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || !AgentNavigation.isChunkLoaded(level, pos)) return "area_unavailable";
        }
        if (!maid.isWithinRestriction(platform)) return "target_outside_restriction";
        if (!AgentScoutObservation.isUsableStand(level, platform)
                || !AgentScaffoldStep.safeFullSupport(level, platform.below(), level.getBlockState(platform.below()))) return "high_platform_missing";
        if (!AgentScaffoldStep.safeFullSupport(level, base.below(), level.getBlockState(base.below()))) return "support_unsafe";
        for (int y = 0; y < 3; y++) {
            BlockPos pos = base.above(y);
            if (!maid.isWithinRestriction(pos)) return "place_not_permitted";
            var state = level.getBlockState(pos);
            if (y < landed || (y == landed && currentPlaced)) {
                if (!(itemId.equals("minecraft:cobblestone") ? state.is(Blocks.COBBLESTONE) : state.is(Blocks.WHITE_WOOL))
                        || !AgentScaffoldStep.safeFullSupport(level, pos, state)) return "placed_support_changed";
            } else {
                if (!state.isAir() || !state.getFluidState().isEmpty()) return "target_not_empty";
                if (!maid.canPlaceBlock(pos)) return "place_not_permitted";
            }
        }
        for (int y = 3; y <= 5; y++) {
            var state = level.getBlockState(base.above(y));
            if (!state.isAir() || !state.getFluidState().isEmpty()) return "clearance_blocked";
        }
        return null;
    }
}

