package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.function.Predicate;

/** Plans over the loaded surface. Every selected stand still needs a native, validated path. */
final class AgentSurfaceJourney {
    private static final int GRID = 3;
    private static final int RADIUS = 30;
    private static final int SLICE = 100;
    private static final int MAX_NODES = 420;
    private static final int MAX_WATER = 9;
    static final int STALL_TICKS = 2400;
    private static final int[][] DIRECTIONS = {{GRID, 0}, {-GRID, 0}, {0, GRID}, {0, -GRID}};

    record Progress(UUID target, UUID worker, BlockPos destination, double start, double nearest,
                    double legNearest, long advanced) {
        static Progress begin(UUID target, UUID worker, BlockPos feet, BlockPos destination, long now) {
            double distance = Math.sqrt(feet.distSqr(destination));
            return new Progress(target, worker, destination, distance, distance, distance, now);
        }

        Progress sample(BlockPos feet, BlockPos current, long now) {
            // Rebase at the actual worker position when the entity moves. Its motion earns no travel credit.
            double distance = Math.sqrt(feet.distSqr(destination));
            boolean advancedTowardTarget = distance + 0.75 < legNearest;
            double best = advancedTowardTarget ? distance : legNearest;
            if (!destination.equals(current)) best = Math.sqrt(feet.distSqr(current));
            double observed = Math.sqrt(feet.distSqr(current));
            return new Progress(target, worker, current, start, Math.min(nearest, observed),
                    best, advancedTowardTarget ? now : advanced);
        }

        CompoundTag save() {
            var tag = new CompoundTag();
            tag.putUUID("target", target);
            tag.putUUID("worker", worker);
            tag.putLong("destination", destination.asLong());
            tag.putDouble("start", start);
            tag.putDouble("nearest", nearest);
            tag.putDouble("leg_nearest", legNearest);
            tag.putLong("advanced", advanced);
            return tag;
        }

        static Progress load(CompoundTag tag) {
            if (!tag.hasUUID("target") || !tag.hasUUID("worker")) return null;
            return new Progress(tag.getUUID("target"), tag.getUUID("worker"), BlockPos.of(tag.getLong("destination")),
                    tag.getDouble("start"), tag.getDouble("nearest"), tag.getDouble("leg_nearest"),
                    tag.getLong("advanced"));
        }
    }

    record Cell(BlockPos pos, boolean water) {}
    interface Surface { Cell at(int x, int z); }
    private record Node(Cell cell, double cost, int waterRun, BlockPos waypoint, double score) {}

    private final BlockPos start;
    private final BlockPos target;
    private final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::score));
    private final Map<BlockPos, Double> costs = new HashMap<>();
    private final List<Node> explored = new ArrayList<>();
    private final Map<Long, Cell> sampled = new HashMap<>();
    private int expanded;

    AgentSurfaceJourney(BlockPos start, BlockPos target, boolean inWater) {
        this.start = start.immutable();
        this.target = target.immutable();
        open.add(new Node(new Cell(this.start, inWater), 0, 0, null, 0));
        costs.put(this.start, 0.0);
    }

    boolean matches(BlockPos feet, BlockPos destination) {
        return start.equals(feet) && target.distSqr(destination) <= 9;
    }

    boolean advance(Surface surface, Predicate<BlockPos> unavailable) {
        for (int slice = 0; slice < SLICE && expanded < MAX_NODES && !open.isEmpty(); slice++, expanded++) {
            Node from = open.remove();
            if (from.cost() > costs.get(from.cell().pos())) continue;
            if (from.waypoint() != null && !from.cell().water()) {
                explored.add(from);
                if (from.cell().pos().distSqr(target) <= 9) return true;
            }
            for (int[] step : DIRECTIONS) expand(surface, unavailable, from, step[0], step[1]);
        }
        return open.isEmpty() || expanded >= MAX_NODES;
    }

    private void expand(Surface surface, Predicate<BlockPos> unavailable, Node from, int dx, int dz) {
        int x = from.cell().pos().getX();
        int z = from.cell().pos().getZ();
        if (Math.abs(x + dx - start.getX()) > RADIUS || Math.abs(z + dz - start.getZ()) > RADIUS) return;
        Cell previous = from.cell();
        double cost = from.cost();
        int waterRun = from.waterRun();
        BlockPos waypoint = from.waypoint();
        for (int i = 1; i <= GRID; i++) {
            int columnX = x + i * Integer.signum(dx);
            int columnZ = z + i * Integer.signum(dz);
            long key = net.minecraft.world.level.ChunkPos.asLong(columnX, columnZ);
            if (!sampled.containsKey(key)) sampled.put(key, surface.at(columnX, columnZ));
            Cell cell = sampled.get(key);
            if (cell == null) return;
            int rise = Math.abs(cell.pos().getY() - previous.pos().getY());
            if (rise > 1) return;
            waterRun = cell.water() ? waterRun + 1 : 0;
            if (waterRun > MAX_WATER) return;
            double distance = start.distSqr(cell.pos());
            if (distance <= 121 && !cell.water() && !unavailable.test(cell.pos()) && distance >= 4) {
                waypoint = cell.pos();
            }
            if (distance > 121 && waypoint == null) return;
            cost += 1 + rise * 1.5 + (cell.water() ? 2 + waterRun * 0.35 : 0)
                    + (unavailable.test(cell.pos()) ? 6 : 0);
            previous = cell;
        }
        if (cost >= costs.getOrDefault(previous.pos(), Double.POSITIVE_INFINITY)) return;
        costs.put(previous.pos(), cost);
        open.add(new Node(previous, cost, waterRun, waypoint, cost + remaining(previous.pos())));
    }

    private double remaining(BlockPos pos) {
        return Math.hypot(pos.getX() - target.getX(), pos.getZ() - target.getZ());
    }

    List<BlockPos> waypoints() {
        var result = new LinkedHashSet<BlockPos>();
        explored.stream()
                .sorted(Comparator.comparingDouble(node -> remaining(node.cell().pos()) + 0.30 * node.cost()
                        + 0.2 * Math.abs(node.cell().pos().getY() - target.getY())))
                .forEach(node -> result.add(node.waypoint()));
        return List.copyOf(result);
    }

    static Cell surface(ServerLevel level, int x, int z) {
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) return null;
        var top = new BlockPos(x, chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15), z);
        if (!level.isInWorldBounds(top) || !level.getWorldBorder().isWithinBounds(top)) return null;
        var state = chunk.getBlockState(top);
        if (state.getFluidState().is(FluidTags.WATER) && state.getCollisionShape(level, top).isEmpty()
                && chunk.getBlockState(top.above()).isAir()) return new Cell(top, true);
        for (var stand : List.of(top.above(), top, top.below())) {
            if (AgentScoutObservation.isUsableStand(level, stand)) return new Cell(stand, false);
        }
        return null;
    }
}
