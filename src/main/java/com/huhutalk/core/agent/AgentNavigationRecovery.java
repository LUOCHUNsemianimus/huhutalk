package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;

final class AgentNavigationRecovery {
    private AgentNavigationRecovery() {}

    /** Only supports below the current goal's recorded stands are protected. */
    static boolean routeSupportProtected(AgentGoal goal, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
                                         BlockPos target) {
        if (goal == null || goal.status().terminal() || target == null || !goal.dimension().equals(dimension)) {
            return false;
        }
        BlockPos stand = target.above();
        AgentProspectStair.State stair = goal.prospectStair();
        if (stair != null && goal.id().equals(stair.goalId())
                && (stand.equals(stair.entrance()) || stair.steps().contains(stand)
                || stair.abandonedStands().contains(stand))) {
            return true;
        }
        return goal.caveRoute() != null && goal.caveRoute().route().contains(stand);
    }

    record Diagnosis(BlockPos from, BlockPos destination, BlockPos obstacle, String category, String proposedAction) {}

    record Execution(boolean ok, String reason, String json) {}

    static Diagnosis classifyOrdinary(BlockPos from, BlockPos next, boolean loaded, boolean originSafe,
                                      boolean feetAir, boolean headAir, boolean supportAir,
                                      boolean supportSafe, boolean feetSolid, boolean headSolid) {
        if (from == null || next == null || Math.abs((long) from.getX() - next.getX())
                + Math.abs((long) from.getZ() - next.getZ()) != 1
                || Math.abs((long) from.getY() - next.getY()) > 1) return null;
        if (loaded && originSafe) {
            if (feetAir && headAir && supportAir)
                return new Diagnosis(from, next, next.below(), "missing_support", "consider_support_after_safety_and_permission_review");
            BlockPos obstacle = feetSolid && headAir ? next : headSolid && feetAir ? next.above() : null;
            if (supportSafe && obstacle != null && !obstacle.equals(from) && !obstacle.equals(from.above()))
                return new Diagnosis(from, next, obstacle, "possible_clearance", "consider_clearance_after_safety_and_permission_review");
        }
        return new Diagnosis(from, next, null, "unknown", "inspect_without_repeating_failed_path");
    }

    static Diagnosis diagnoseOrdinary(ServerLevel level, BlockPos from, BlockPos next) {
        if (level == null || from == null || next == null) return null;
        BlockState feet = loadedState(level, next), head = loadedState(level, next.above());
        BlockState support = loadedState(level, next.below());
        boolean loaded = feet != null && head != null && support != null
                && loadedState(level, from) != null && loadedState(level, from.above()) != null
                && loadedState(level, from.below()) != null;
        if (!loaded) return classifyOrdinary(from, next, false, false, false, false, false, false, false, false);
        boolean safeSupport = support.isSolid() && support.getFluidState().isEmpty()
                && !support.is(Blocks.MAGMA_BLOCK) && !support.is(Blocks.CACTUS)
                && !support.is(Blocks.FIRE) && !support.is(Blocks.SOUL_FIRE) && !support.is(Blocks.POWDER_SNOW);
        return classifyOrdinary(from, next, true, AgentScoutObservation.isUsableStand(level, from),
                feet.isAir() && feet.getFluidState().isEmpty(), head.isAir() && head.getFluidState().isEmpty(),
                support.isAir() && support.getFluidState().isEmpty(), safeSupport,
                feet.getFluidState().isEmpty() && Block.isShapeFullBlock(feet.getCollisionShape(level, next)),
                head.getFluidState().isEmpty() && Block.isShapeFullBlock(head.getCollisionShape(level, next.above())));
    }

    private static BlockState loadedState(ServerLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) return null;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? null : chunk.getBlockState(pos);
    }

    static Execution executeOrdinary(ServerLevel level, EntityMaid maid, AgentGoal goal, Diagnosis diagnosis) {
        if (level == null || maid == null || goal == null || diagnosis == null || goal.status().terminal()
                || !AgentGoalService.isSingleIronIngotGoal(goal) || !maid.getUUID().equals(goal.maidUuid())
                || maid.level() != level || !level.dimension().equals(goal.dimension()) || !maid.onGround()
                || !maid.blockPosition().equals(diagnosis.from())) return new Execution(false, "recovery_not_authorized", null);
        Diagnosis current = diagnoseOrdinary(level, diagnosis.from(), diagnosis.destination());
        if (!diagnosis.equals(current) || diagnosis.obstacle() == null)
            return new Execution(false, "diagnosis_changed", null);
        if ("missing_support".equals(diagnosis.category()) || "possible_clearance".equals(diagnosis.category())) {
            if (!ordinaryLandingMarginSafe(level, diagnosis.from(), diagnosis.destination()))
                return new Execution(false, "landing_margin_unsafe", null);
        }
        if ("missing_support".equals(diagnosis.category())) {
            BlockPos base = diagnosis.obstacle().below();
            BlockState baseState = loadedState(level, base);
            if (baseState == null || !baseState.isFaceSturdy(level, base, Direction.UP))
                return new Execution(false, "target_needs_support", null);
            String item = AgentCraftAction.recoverySupportItem(maid);
            var outcome = AgentCraftAction.placeBasic(level, maid, goal, item == null ? "minecraft:cobblestone" : item, diagnosis.obstacle());
            return new Execution(outcome.ok(), outcome.reason(), outcome.json());
        }
        if ("possible_clearance".equals(diagnosis.category())) {
            var outcome = AgentProspectAction.ordinaryClearance(level, maid, goal, diagnosis.obstacle());
            return new Execution(outcome.ok(), outcome.reason(), outcome.json());
        }
        return new Execution(false, "recovery_not_available", null);
    }

    static boolean ordinaryLandingMarginSafe(ServerLevel level, BlockPos from, BlockPos destination) {
        return landingMarginSafe(from, destination, neighbor -> {
            BlockState state = loadedState(level, neighbor);
            if (state == null || loadedState(level, neighbor.above()) == null || loadedState(level, neighbor.below()) == null) return false;
            return AgentScoutObservation.isUsableStand(level, neighbor) || state.getFluidState().isEmpty()
                    && Block.isShapeFullBlock(state.getCollisionShape(level, neighbor));
        });
    }

    static boolean landingMarginSafe(BlockPos from, BlockPos destination,
                                     java.util.function.Predicate<BlockPos> safeNeighbor) {
        if (from == null || destination == null || safeNeighbor == null
                || Math.abs((long) from.getX() - destination.getX())
                + Math.abs((long) from.getZ() - destination.getZ()) != 1
                || Math.abs((long) from.getY() - destination.getY()) > 1) return false;
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = destination.relative(direction);
            if (neighbor.getX() == from.getX() && neighbor.getZ() == from.getZ()) continue;
            if (!safeNeighbor.test(neighbor)) return false;
        }
        return true;
    }

    static Diagnosis classify(BlockPos from, BlockPos destination, boolean registered, boolean loaded,
                              boolean originSafe, boolean feetOpen, boolean headOpen,
                              boolean supportAir, boolean destinationSafe, boolean transitionOpen,
                              boolean transitionSolid) {
        if (from == null || destination == null || !registered
                || Math.abs((long) from.getX() - destination.getX())
                + Math.abs((long) from.getZ() - destination.getZ()) != 1
                || Math.abs((long) from.getY() - destination.getY()) > 1) return null;
        if (!loaded) return new Diagnosis(from, destination, null, "unknown", "inspect_without_repeating_failed_path");
        if (originSafe && feetOpen && headOpen && supportAir && transitionOpen)
            return new Diagnosis(from, destination, destination.below(), "missing_support", "consider_support_after_safety_and_permission_review");
        if (originSafe && destinationSafe && from.getY() == destination.getY() + 1 && transitionSolid)
            return new Diagnosis(from, destination, destination.above(2), "possible_transition_clearance", "consider_clearance_after_safety_and_permission_review");
        return new Diagnosis(from, destination, null, "unknown", "inspect_without_repeating_failed_path");
    }

    static boolean registeredEdge(AgentGoal goal, BlockPos from, BlockPos to) {
        if (goal == null || from == null || to == null) return false;
        AgentCaveRoute cave = goal.caveRoute();
        if (cave != null && cave.returning() && adjacentIn(cave.route(), from, to)) return true;
        AgentProspectStair.State stair = goal.prospectStair();
        if (stair == null || !goal.id().equals(stair.goalId()) || stair.entrance() == null) return false;
        java.util.List<BlockPos> route = new java.util.ArrayList<>();
        route.add(stair.entrance());
        route.addAll(stair.steps());
        return adjacentIn(route, from, to) || adjacentIn(route, to, from);
    }

    private static boolean adjacentIn(java.util.List<BlockPos> route, BlockPos from, BlockPos to) {
        for (int i = 1; i < route.size(); i++)
            if (route.get(i).equals(from) && route.get(i - 1).equals(to)) return true;
        return false;
    }
}
