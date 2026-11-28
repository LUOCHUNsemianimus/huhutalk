package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import java.util.function.Predicate;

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
    private static final int APPROACH_RADIUS = 11;
    private static final int MAX_VISITED = 512;
    private static final int MAX_RESULTS = 3;

    private AgentCaveObservation() { }

    interface View {
        boolean stand(BlockPos pos);
        boolean rockRoof(BlockPos pos);
        default boolean footing(BlockPos pos) { return stand(pos); }
        default boolean shaft(BlockPos opening) { return false; }
        default boolean visibleOpening(BlockPos opening) { return true; }
    }

    record Approach(BlockPos stand, BlockPos opening, boolean vertical) { }

    static Approach descentApproach(ServerLevel level, BlockPos origin, Vec3 eye,
                                    AgentProspectStair.State stair, Predicate<BlockPos> eligible) {
        return descentApproach(origin, view(level, eye), stair, eligible);
    }

    /** An exposed descent offers a vantage point. Only scanPaths can confirm cave entry. */
    static Approach descentApproach(BlockPos origin, View view, AgentProspectStair.State stair,
                                    Predicate<BlockPos> eligible) {
        Approach shaft = null;
        for (BlockPos rim : BlockPos.withinManhattan(origin, APPROACH_RADIUS, 2, APPROACH_RADIUS)) {
            if (origin.distSqr(rim) > APPROACH_RADIUS * APPROACH_RADIUS
                    || !isNaturalCandidate(rim, stair) || !view.footing(rim)) continue;
            for (int[] dir : DIRECTIONS) {
                BlockPos opening = rim.offset(dir[0], 0, dir[1]);
                BlockPos first = opening.below();
                if (isNaturalCandidate(first, stair) && view.footing(first)) {
                    BlockPos next = first.offset(dir[0], -1, dir[1]);
                    BlockPos target = rim.equals(origin) ? first : rim;
                    if (eligible.test(target) && view.footing(next)
                            && isNaturalCandidate(next, stair) && view.stand(rim)
                            && view.stand(first) && view.stand(next)) {
                        return new Approach(target.immutable(), first.immutable(), false);
                    }
                } else if (shaft == null && eligible.test(rim) && isNaturalCandidate(opening, stair)
                        && view.shaft(opening) && view.stand(rim) && view.visibleOpening(opening)) {
                    shaft = new Approach(rim.immutable(), opening.immutable(), true);
                }
            }
            if (shaft != null && rim.equals(origin)) return shaft;
        }
        return shaft;
    }

    static BlockPos adjacentShaft(ServerLevel level, BlockPos rim, Vec3 eye, AgentProspectStair.State stair) {
        View view = view(level, eye);
        for (int[] dir : DIRECTIONS) {
            BlockPos opening = rim.offset(dir[0], 0, dir[1]);
            if (isNaturalCandidate(opening, stair) && view.shaft(opening) && view.visibleOpening(opening)) return opening;
        }
        return null;
    }

    /** Recheck the previously observed shaft column at the current level before using its bearing. */
    static boolean shaftBearingVisible(ServerLevel level, BlockPos feet, Vec3 eye, BlockPos opening) {
        if (opening == null || Math.abs(feet.getX() - opening.getX())
                + Math.abs(feet.getZ() - opening.getZ()) > 3 || feet.getY() > opening.getY()) return false;
        BlockPos column = new BlockPos(opening.getX(), feet.getY(), opening.getZ());
        BlockState current = loadedState(level, column);
        BlockState below = loadedState(level, column.below());
        return current != null && below != null && current.isAir() && below.isAir()
                && AgentOreObservation.isVisibleTarget(level, eye, column);
    }

    static List<BlockPos> scan(ServerLevel level, BlockPos origin, Vec3 eye) {
        return scan(level, origin, eye, null);
    }

    static boolean underNaturalRoof(ServerLevel level, BlockPos feet, Vec3 eye) {
        return view(level, eye).rockRoof(feet);
    }

    static List<BlockPos> scan(ServerLevel level, BlockPos origin, Vec3 eye,
                               AgentProspectStair.State stair) {
        return scanPaths(level, origin, eye, stair).stream().map(path -> path.get(path.size() - 1)).toList();
    }

    static List<List<BlockPos>> scanPaths(ServerLevel level, BlockPos origin, Vec3 eye,
                                          AgentProspectStair.State stair) {
        return scanPaths(origin, view(level, eye), stair);
    }

    /** A visible lower opening can guide an approach; only a near route confirms entry. */
    static BlockPos visibleEntranceHint(ServerLevel level, BlockPos origin, Vec3 eye, AgentProspectStair.State stair) {
        View visible = view(level, eye);
        for (BlockPos column : AgentSearchObservation.sampleColumns(origin, 12, 16, 20, 24)) {
            for (int drop = 1; drop <= 7; drop++) {
                BlockPos candidate = column.below(drop);
                if (isNaturalCandidate(candidate, stair) && visible.stand(candidate) && visible.rockRoof(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static View view(ServerLevel level, Vec3 eye) {
        return new View() {
            public boolean footing(BlockPos pos) {
                return AgentScoutObservation.isUsableStand(level, pos);
            }

            public boolean stand(BlockPos pos) {
                return footing(pos)
                        && (AgentOreObservation.isVisibleTarget(level, eye, pos)
                        || AgentOreObservation.isVisibleTarget(level, eye, pos.above()));
            }

            public boolean visibleOpening(BlockPos opening) {
                return AgentOreObservation.isVisibleTarget(level, eye, opening);
            }

            public boolean shaft(BlockPos opening) {
                for (int depth = 0; depth <= 3; depth++) {
                    var block = loadedState(level, opening.below(depth));
                    if (block == null || !block.isAir()) return false;
                }
                int walls = 0;
                for (int[] dir : DIRECTIONS) {
                    BlockPos side = opening.offset(dir[0], -2, dir[1]);
                    var block = loadedState(level, side);
                    if (block != null && block.isSolid() && block.getFluidState().isEmpty()) walls++;
                }
                return walls >= 2;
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
        };
    }

    private static BlockState loadedState(ServerLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) return null;
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? null : chunk.getBlockState(pos);
    }

    static List<BlockPos> scan(BlockPos origin, View view) {
        return scan(origin, view, null);
    }

    static boolean isNaturalCandidate(BlockPos pos, AgentProspectStair.State stair) {
        return stair == null || (!pos.equals(stair.entrance()) && !stair.steps().contains(pos)
                && !stair.abandonedStands().contains(pos));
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
