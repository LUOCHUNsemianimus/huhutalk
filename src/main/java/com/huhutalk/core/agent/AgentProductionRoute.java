package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.ToIntFunction;

/** Plans supported walking steps, with optional clearance of natural soil or rock. */
final class AgentProductionRoute {
    private static final int MAX_NODES = 2048;
    private static final int MAX_HORIZONTAL = 24;
    private static final int MAX_VERTICAL = 32;
    // A descending step can cut three cells. Give progress toward a buried target enough
    // weight to reach depth before the bounded search spends its nodes on lateral tunnels.
    private static final int TARGET_WEIGHT = 12;
    private static final List<Integer> ELEVATIONS = List.of(0, -1, 1);

    record Step(BlockPos stand, List<BlockPos> clearance, BlockPos supportToPlace) {
        Step(BlockPos stand, List<BlockPos> clearance) {
            this(stand, clearance, null);
        }
    }
    private record Node(BlockPos stand, int cost, Node previous) {}

    private AgentProductionRoute() {}

    @FunctionalInterface
    interface Terrain {
        Step step(BlockPos from, BlockPos to);
    }

    static ArrayDeque<BlockPos> plan(BlockPos start, BlockPos target, Terrain terrain) {
        return plan(start, stand -> distance(stand, target), terrain, false);
    }

    static ArrayDeque<BlockPos> planToStand(BlockPos start, BlockPos target, Terrain terrain) {
        return plan(start, stand -> Math.max(horizontal(stand, target), Math.abs(stand.getY() - target.getY())), terrain, true);
    }

    private static ArrayDeque<BlockPos> plan(BlockPos start, ToIntFunction<BlockPos> remaining, Terrain terrain,
                                            boolean singleVisitPerColumn) {
        var queue = new PriorityQueue<>(Comparator.comparingInt((Node node) ->
                        node.cost() + TARGET_WEIGHT * remaining.applyAsInt(node.stand()))
                .thenComparingLong(node -> node.stand().asLong()));
        var best = new HashMap<BlockPos, Integer>();
        queue.add(new Node(start, 0, null));
        best.put(start, 0);
        for (int visited = 0; visited < MAX_NODES && !queue.isEmpty(); visited++) {
            Node node = queue.remove();
            BlockPos from = node.stand();
            if (node.cost() != best.get(from)) continue;
            if (node.previous() != null && remaining.applyAsInt(from) == 0) {
                var route = new ArrayDeque<BlockPos>();
                for (Node cursor = node; cursor.previous() != null; cursor = cursor.previous()) {
                    route.addFirst(cursor.stand());
                }
                return route;
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                for (int dy : ELEVATIONS) {
                    BlockPos to = from.relative(direction).offset(0, dy, 0);
                    if (Math.abs(start.getY() - to.getY()) > MAX_VERTICAL
                            || horizontal(start, to) > MAX_HORIZONTAL
                            || (singleVisitPerColumn && hasColumn(node, to))) continue;
                    Step step = terrain.step(from, to);
                    if (step == null) continue;
                    int cost = node.cost() + 1 + 3 * step.clearance().size()
                            + (step.supportToPlace() == null ? 0 : 3);
                    if (cost >= best.getOrDefault(to, Integer.MAX_VALUE)) continue;
                    best.put(to, cost);
                    queue.add(new Node(to, cost, node));
                }
            }
        }
        return new ArrayDeque<>();
    }

    // An egress route clears headroom in each tread's column. Do not reuse that cleared space as a later support.
    private static boolean hasColumn(Node node, BlockPos to) {
        for (Node cursor = node; cursor != null; cursor = cursor.previous()) {
            if (horizontal(cursor.stand(), to) == 0) return true;
        }
        return false;
    }

    private static int distance(BlockPos stand, BlockPos target) {
        return Math.abs(horizontal(stand, target) - 1)
                + Math.max(0, Math.max(stand.getY() - target.getY(), target.getY() - stand.getY() - 1));
    }

    static int horizontal(BlockPos from, BlockPos to) {
        return Math.abs(from.getX() - to.getX()) + Math.abs(from.getZ() - to.getZ());
    }

    static Step step(ServerLevel level, BlockPos from, BlockPos to, BlockPos target) {
        int dy = to.getY() - from.getY();
        if (horizontal(from, to) != 1 || Math.abs(dy) > 1 || to.below().equals(target)) return null;
        if (!solidSupport(level, to.below())) return null;
        if (dy > 0 && !isClear(level, from.above(2))) return null;

        var clearance = new ArrayList<BlockPos>(3);
        if (dy < 0 && !requireClearance(level, to.above(2), target, clearance)) return null;
        if (!requireClearance(level, to.above(), target, clearance)
                || !requireClearance(level, to, target, clearance)) return null;
        return new Step(to, List.copyOf(clearance));
    }

    static Step egressStep(ServerLevel level, BlockPos from, BlockPos to, BlockPos exit,
                           boolean firstStep, boolean hasSupportItem) {
        int dy = to.getY() - from.getY();
        if (horizontal(from, to) != 1 || Math.abs(dy) > 1) return null;
        if (dy > 0 && firstStep && !isClear(level, from.above(2))) return null;

        BlockPos supportToPlace = null;
        if (!solidSupport(level, to.below())) {
            BlockState support = loaded(level, to.below());
            if (dy != 1 || !hasSupportItem || support == null || !support.isAir()
                    || !solidSupport(level, to.below(2))) return null;
            supportToPlace = to.below();
        }

        var clearance = new ArrayList<BlockPos>(3);
        // Open the launch space from the previous tread, outside the maid's overhead safety guard.
        if ((dy < 0 || !to.equals(exit)) && !requireClearance(level, to.above(2), null, clearance)) return null;
        if (!requireClearance(level, to.above(), null, clearance)
                || !requireClearance(level, to, null, clearance)) return null;
        return new Step(to, List.copyOf(clearance), supportToPlace);
    }

    private static boolean solidSupport(ServerLevel level, BlockPos cell) {
        BlockState support = loaded(level, cell);
        return support != null && !(support.getBlock() instanceof FallingBlock) && support.getFluidState().isEmpty()
                && !AgentScoutObservation.isDangerous(support) && support.isFaceSturdy(level, cell, Direction.UP);
    }

    private static boolean requireClearance(ServerLevel level, BlockPos cell, BlockPos target, List<BlockPos> cuts) {
        if (cell.equals(target)) return false;
        if (isClear(level, cell)) return true;
        if (!clearable(level, cell)) return false;
        cuts.add(cell);
        return true;
    }

    private static boolean isClear(ServerLevel level, BlockPos cell) {
        BlockState state = loaded(level, cell);
        return state != null && state.getFluidState().isEmpty() && !AgentScoutObservation.isDangerous(state)
                && state.getCollisionShape(level, cell).isEmpty();
    }

    static boolean clearable(ServerLevel level, BlockPos cell) {
        BlockState state = loaded(level, cell);
        if (state == null || !state.getFluidState().isEmpty() || state.getDestroySpeed(level, cell) < 0
                || !(state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.STONE)
                || state.is(Blocks.DEEPSLATE) || state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE)
                || state.is(Blocks.ANDESITE) || state.is(Blocks.TUFF))) return false;
        for (Direction direction : Direction.values()) {
            BlockState adjacent = loaded(level, cell.relative(direction));
            if (adjacent == null || !adjacent.getFluidState().isEmpty() || AgentScoutObservation.isDangerous(adjacent)
                    || (direction == Direction.UP && adjacent.getBlock() instanceof FallingBlock)) return false;
        }
        return true;
    }

    static BlockState loaded(ServerLevel level, BlockPos cell) {
        if (!level.isInWorldBounds(cell) || !level.getWorldBorder().isWithinBounds(cell)) return null;
        var chunk = level.getChunkSource().getChunkNow(cell.getX() >> 4, cell.getZ() >> 4);
        return chunk == null ? null : chunk.getBlockState(cell);
    }
}
