package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** One in-memory jump and placement; the caller owns the goal and lifecycle. */
final class AgentScaffoldStep {
    private final BlockPos base;
    private final String itemId;
    private final long startTick;
    private final boolean requireAdjacentPlatform;
    private boolean jumpStarted;
    private boolean placed;
    private String terminal;

    AgentScaffoldStep(BlockPos base, String itemId, long startTick) {
        this(base, itemId, startTick, true);
    }

    AgentScaffoldStep(BlockPos base, String itemId, long startTick, boolean requireAdjacentPlatform) {
        this.base = base.immutable();
        this.itemId = itemId;
        this.startTick = startTick;
        this.requireAdjacentPlatform = requireAdjacentPlatform;
    }

    static String preflight(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos base, String itemId) {
        return preflight(level, maid, goal, base, itemId, true);
    }

    static String preflight(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos base, String itemId, boolean requireAdjacentPlatform) {
        if (level == null || maid == null || goal == null || base == null) return "invalid_context";
        if (!"minecraft:cobblestone".equals(itemId) && !"minecraft:white_wool".equals(itemId)) return "unsupported_item";
        String common = commonCheck(level, maid, base, false, itemId, requireAdjacentPlatform);
        if (common != null) return common;
        if (!maid.onGround() || Math.abs(maid.getBoundingBox().minY - base.getY()) >= 0.08D) return "not_grounded";
        if (!maid.canPlaceBlock(base)) return "place_not_permitted";
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return "backpack_unavailable";
        var item = itemId.equals("minecraft:cobblestone") ? Items.COBBLESTONE : Items.WHITE_WOOL;
        int slot = AgentResourceAction.findItemSlot(inventory, BuiltInRegistries.ITEM.getKey(item));
        if (slot < 0 || inventory.extractItem(slot, 1, true).isEmpty()) return "item_not_in_backpack";
        return null;
    }

    String tick(ServerLevel level, EntityMaid maid, AgentGoal goal, long now) {
        if (terminal != null) return terminal;
        if (now < startTick || now - startTick >= 40) return finish("timeout");
        if (level == null || maid == null || goal == null) return finish("invalid_context");
        String check = commonCheck(level, maid, base, placed, itemId, requireAdjacentPlatform);
        if (check != null) return finish(check);
        if (!jumpStarted) {
            check = preflight(level, maid, goal, base, itemId, requireAdjacentPlatform);
            if (check != null) return finish(check);
            jumpStarted = true;
            maid.getJumpControl().jump();
            return null;
        }
        if (!placed) {
            if (!maid.canPlaceBlock(base)) return finish("place_not_permitted");
            if (!maid.onGround() && maid.getBoundingBox().minY > base.getY() + 1.0D) {
                BlockState before = level.getBlockState(base);
                var result = AgentCraftAction.placeBasic(level, maid, goal, itemId, base);
                placed = !level.getBlockState(base).equals(before);
                if (!result.ok()) return finish(result.reason());
                placed = true;
            }
            return null;
        }
        if (maid.onGround() && maid.blockPosition().equals(base.above())
                && Math.abs(maid.getBoundingBox().minY - (base.getY() + 1.0D)) < 0.08D) {
            return finish("arrived");
        }
        return null;
    }

    boolean placed() { return placed; }
    boolean landed() { return "arrived".equals(terminal); }

    private String finish(String reason) {
        terminal = reason;
        return reason;
    }

    private static String commonCheck(ServerLevel level, EntityMaid maid, BlockPos base, boolean placed, String itemId, boolean requireAdjacentPlatform) {
        if (maid.level() != level || !maid.isAlive() || maid.isNoAi()) return "maid_unavailable";
        if (!AgentWorkWalk.highPriorityAllowsYield(maid)) return "priority_interrupted";
        if (AgentNativeGeometry.inLiquid(maid)) return "maid_unavailable";
        if (!maid.isWithinRestriction(base)) return "target_outside_restriction";
        if (maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isPresent()
                || !maid.getNavigation().isDone()) return "navigation_changed";
        if (Math.abs(maid.getX() - (base.getX() + 0.5D)) >= 0.27D
                || Math.abs(maid.getZ() - (base.getZ() + 0.5D)) >= 0.27D) return "column_changed";
        if (maid.getBoundingBox().minY < base.getY() - 0.08D
                || maid.getBoundingBox().minY > base.getY() + 1.3D) return "height_changed";
        for (int y = -1; y <= 3; y++) {
            BlockPos pos = base.above(y);
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || !AgentNavigation.isChunkLoaded(level, pos)) return "area_unavailable";
        }
        BlockState support = level.getBlockState(base.below());
        if (!safeFullSupport(level, base.below(), support)) return "support_unsafe";
        if (placed) {
            BlockState state = level.getBlockState(base);
            if (!(itemId.equals("minecraft:cobblestone") ? state.is(Blocks.COBBLESTONE) : state.is(Blocks.WHITE_WOOL))
                    || !safeFullSupport(level, base, state)) return "placed_support_changed";
        } else if (!level.getBlockState(base).isAir() || !level.getFluidState(base).isEmpty()) {
            return "target_not_empty";
        }
        for (int y = 1; y <= 3; y++) {
            BlockState state = level.getBlockState(base.above(y));
            if (!state.isAir() || !state.getFluidState().isEmpty()) return "clearance_blocked";
        }
        if (!requireAdjacentPlatform) return null;
        boolean platform = false;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos stand = base.relative(direction).above();
            BlockPos floor = stand.below();
            if (AgentScoutObservation.isUsableStand(level, stand)
                    && safeFullSupport(level, floor, level.getBlockState(floor))) {
                platform = true;
                break;
            }
        }
        return platform ? null : "high_platform_missing";
    }

    static boolean safeFullSupport(ServerLevel level, BlockPos pos, BlockState state) {
        return state.isSolid() && state.getFluidState().isEmpty()
                && !state.is(Blocks.MAGMA_BLOCK) && !state.is(Blocks.CACTUS)
                && !state.is(Blocks.FIRE) && !state.is(Blocks.SOUL_FIRE) && !state.is(Blocks.POWDER_SNOW)
                && state.isCollisionShapeFullBlock(level, pos) && state.isFaceSturdy(level, pos, Direction.UP);
    }
}
