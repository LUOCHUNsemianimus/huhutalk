package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;

/** Bounded, visible walking evidence only; navigation performs its own path checks. */
final class AgentCaveObservation {
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int RADIUS = 8;
    private static final int MAX_VISITED = 512;
    private static final int MAX_RESULTS = 3;

    private AgentCaveObservation() { }

    interface View {
        boolean stand(BlockPos pos);
        boolean rockRoof(BlockPos pos);
    }

    static List<BlockPos> scan(ServerLevel level, BlockPos origin, Vec3 eye) {
        return scan(level, origin, eye, null);
    }

    static List<BlockPos> scan(ServerLevel level, BlockPos origin, Vec3 eye,
                               AgentProspectStair.State stair) {
        return scanPaths(level, origin, eye, stair).stream().map(path -> path.get(path.size() - 1)).toList();
    }

    static List<List<BlockPos>> scanPaths(ServerLevel level, BlockPos origin, Vec3 eye,
                                          AgentProspectStair.State stair) {
        return scanPaths(origin, new View() {
            public boolean stand(BlockPos pos) {
                return AgentScoutObservation.isUsableStand(level, pos)
                        && (AgentOreObservation.isVisibleTarget(level, eye, pos)
                        || AgentOreObservation.isVisibleTarget(level, eye, pos.above()));
            }

            public boolean rockRoof(BlockPos pos) {
                for (int height = 2; height <= 4; height++) {
                    BlockPos roof = pos.above(height);
                    if (!level.isInWorldBounds(roof) || !level.getWorldBorder().isWithinBounds(roof)) {
                        break;
                    }
                    LevelChunk chunk = level.getChunkSource().getChunkNow(roof.getX() >> 4, roof.getZ() >> 4);
                    if (chunk == null) return false;
                    var block = chunk.getBlockState(roof);
                    if (block.isAir()) continue;
                    return (AgentOreObservation.isVanillaStone(block) || block.is(BlockTags.DIRT))
                            && block.getFluidState().isEmpty() && block.isCollisionShapeFullBlock(level, roof)
                            && AgentOreObservation.isVisibleTarget(level, eye, roof);
                }
                return false;
            }
        }, stair);
    }

    static List<BlockPos> scan(BlockPos origin, View view) {
        return scan(origin, view, null);
    }

    static boolean isNaturalCandidate(BlockPos pos, AgentProspectStair.State stair) {
        return stair == null || (!pos.equals(stair.entrance()) && !stair.steps().contains(pos));
    }

    static List<BlockPos> scan(BlockPos origin, View view, AgentProspectStair.State stair) {
        return scanPaths(origin, view, stair).stream().map(path -> path.get(path.size() - 1)).toList();
    }

    private static boolean visibleStand(BlockPos origin, View view, BlockPos pos) {
        return origin.distSqr(pos) <= RADIUS * RADIUS && view.stand(pos);
    }

    private static BlockPos caveContinuation(BlockPos origin, View view, BlockPos down, int[] direction) {
        BlockPos further = down.offset(direction[0], -1, direction[1]);
        boolean furtherVisible = visibleStand(origin, view, further);
        if (furtherVisible && view.rockRoof(further)) return further;
        BlockPos forward = down.offset(direction[0], 0, direction[1]);
        if (visibleStand(origin, view, forward) && view.rockRoof(forward)) return forward;
        if (view.rockRoof(down)) return furtherVisible ? further : down;
        for (int[] side : DIRECTIONS) {
            if (direction[0] * side[0] + direction[1] * side[1] != 0) continue;
            BlockPos turn = down.offset(side[0], -1, side[1]);
            if (visibleStand(origin, view, turn) && view.rockRoof(turn)) return turn;
            turn = turn.above();
            if (visibleStand(origin, view, turn) && view.rockRoof(turn)) return turn;
        }
        return null;
    }

    static List<List<BlockPos>> scanPaths(BlockPos origin, View view, AgentProspectStair.State stair) {
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        List<List<BlockPos>> results = new ArrayList<>();
        Set<BlockPos> destinations = new HashSet<>();
        Map<BlockPos, BlockPos> parents = new HashMap<>();
        queue.add(origin);
        seen.add(origin);
        while (!queue.isEmpty() && seen.size() <= MAX_VISITED && results.size() < MAX_RESULTS) {
            BlockPos current = queue.removeFirst();
            for (int[] dir : DIRECTIONS) {
                for (int dy : new int[]{0, -1, 1}) {
                    BlockPos next = current.offset(dir[0], dy, dir[1]);
                    if (origin.distSqr(next) > RADIUS * RADIUS || seen.size() >= MAX_VISITED
                            || !seen.add(next) || !view.stand(next)) {
                        continue;
                    }
                    parents.put(next, current);
                    queue.addLast(next);
                    // A roofed continuation may be immediately around the corner of the lip.
                    BlockPos down = next.offset(dir[0], -1, dir[1]);
                    if (visibleStand(origin, view, down)) {
                        BlockPos destination = caveContinuation(origin, view, down, dir);
                        if (destination != null && destination.getY() < origin.getY()
                                && isNaturalCandidate(destination, stair) && destinations.add(destination)) {
                            List<BlockPos> path = new ArrayList<>();
                            for (BlockPos step = next; step != null; step = parents.get(step)) {
                                path.add(0, step.immutable());
                            }
                            path.add(down.immutable());
                            if (!destination.equals(down)) path.add(destination.immutable());
                            results.add(List.copyOf(path));
                        }
                        if (results.size() >= MAX_RESULTS) break;
                    }
                }
                if (results.size() >= MAX_RESULTS) break;
            }
        }
        return List.copyOf(results);
    }
}
