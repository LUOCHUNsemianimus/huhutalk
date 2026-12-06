package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Conservative census of a connected pen from the worker's current observation point. */
final class AgentRanchCensus {
    private static final int MAX_RADIUS = 16;
    private static final int MAX_CELLS = 256;
    static final int VIEW_RANGE = 16;
    private static final double[] VIEW_HEIGHTS = {0.2, 0.9, 1.6};
    private static final double[] CELL_CORNERS = {0.1, 0.9};

    record Result(boolean complete, String reason, List<Animal> seen, Set<BlockPos> interior) {
        Result {
            seen = List.copyOf(seen);
            interior = Set.copyOf(interior);
        }
    }

    private AgentRanchCensus() {}

    static Result observe(ServerLevel level, ServerPlayer owner, LivingEntity observer, BlockPos anchor,
                          ResourceLocation species, Predicate<BlockPos> allowed) {
        if (owner.level() != level || observer.level() != level
                || observer.distanceToSqr(anchor.getCenter()) > VIEW_RANGE * VIEW_RANGE) {
            return unknown("out_of_view");
        }

        var pending = new ArrayDeque<BlockPos>();
        var visited = new HashSet<BlockPos>();
        var interior = new HashSet<BlockPos>();
        var gates = new HashMap<BlockPos, Direction.Axis>();
        pending.add(anchor);
        String incomplete = null;
        while (!pending.isEmpty()) {
            var pos = pending.removeFirst();
            if (!visited.add(pos)) continue;
            if (pos.distSqr(anchor) > MAX_RADIUS * MAX_RADIUS || visited.size() > MAX_CELLS) {
                incomplete = "open_or_overflow";
                break;
            }
            if (!level.isInWorldBounds(pos.below()) || !level.isInWorldBounds(pos.above())
                    || !level.getWorldBorder().isWithinBounds(pos) || !allowed.test(pos)
                    || !level.mayInteract(owner, pos)) {
                incomplete = "outside_permission";
                continue;
            }
            if (!level.hasChunkAt(pos) || !level.areEntitiesLoaded(ChunkPos.asLong(pos))) {
                incomplete = "unloaded";
                continue;
            }
            var feet = level.getBlockState(pos);
            var head = level.getBlockState(pos.above());
            if (feet.getBlock() instanceof FenceGateBlock) {
                if (feet.getValue(FenceGateBlock.OPEN)) {
                    incomplete = "open_gate";
                } else {
                    gates.put(pos, feet.getValue(FenceGateBlock.FACING).getAxis());
                }
                continue;
            }
            boolean fence = (feet.is(BlockTags.FENCES) || feet.is(BlockTags.WALLS))
                    && !feet.getCollisionShape(level, pos).isEmpty();
            boolean wall = fence
                    || feet.isCollisionShapeFullBlock(level, pos) && head.isCollisionShapeFullBlock(level, pos.above());
            if (wall) continue;
            if (!feet.getCollisionShape(level, pos).isEmpty() || !head.getCollisionShape(level, pos.above()).isEmpty()
                    || !feet.getFluidState().isEmpty() || !head.getFluidState().isEmpty()
                    || !level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)) {
                incomplete = "unresolved_terrain";
                continue;
            }
            interior.add(pos);
            for (Direction side : Direction.Plane.HORIZONTAL) pending.addLast(pos.relative(side));
        }
        if (interior.isEmpty()) return unknown(incomplete == null ? "anchor_obstructed" : incomplete);
        if (incomplete == null) {
            for (var gate : gates.entrySet()) {
                var along = gate.getValue() == Direction.Axis.X ? Direction.SOUTH : Direction.EAST;
                if (interior.contains(gate.getKey().relative(along))
                        || interior.contains(gate.getKey().relative(along.getOpposite()))) {
                    incomplete = "gate_alignment";
                    break;
                }
            }
        }

        var eye = observer.getEyePosition();
        if (incomplete == null && interior.stream().anyMatch(cell -> !visibleCell(level, observer, eye, cell))) {
            incomplete = "obscured";
        }

        var seen = new ArrayList<Animal>();
        var box = new AABB(anchor).inflate(MAX_RADIUS, 1, MAX_RADIUS);
        for (Animal animal : level.getEntitiesOfClass(Animal.class, box,
                entity -> entity.isAlive() && species.equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType())))) {
            var feet = animal.blockPosition();
            if (!interior.contains(feet) && !(feet.getY() == anchor.getY() + 1 && interior.contains(feet.below()))) continue;
            if (animal.distanceToSqr(eye) <= VIEW_RANGE * VIEW_RANGE
                    && loadedSightline(level, eye, feet) && observer.hasLineOfSight(animal)) {
                seen.add(animal);
            } else if (incomplete == null) {
                incomplete = "obscured";
            }
        }
        return new Result(incomplete == null, incomplete == null ? "closed_visible" : incomplete, seen, interior);
    }

    private static boolean visibleCell(ServerLevel level, LivingEntity observer, Vec3 eye, BlockPos cell) {
        if (!loadedSightline(level, eye, cell)) return false;
        for (double height : VIEW_HEIGHTS) {
            for (double x : CELL_CORNERS) {
                for (double z : CELL_CORNERS) {
                    var point = new Vec3(cell.getX() + x, cell.getY() + height, cell.getZ() + z);
                    if (eye.distanceToSqr(point) > VIEW_RANGE * VIEW_RANGE
                            || level.clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER,
                            ClipContext.Fluid.NONE, observer)).getType() != HitResult.Type.MISS) return false;
                }
            }
        }
        return true;
    }

    private static boolean loadedSightline(ServerLevel level, Vec3 eye, BlockPos target) {
        var start = new ChunkPos(BlockPos.containing(eye));
        var end = new ChunkPos(target);
        for (int x = Math.min(start.x, end.x); x <= Math.max(start.x, end.x); x++) {
            for (int z = Math.min(start.z, end.z); z <= Math.max(start.z, end.z); z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    private static Result unknown(String reason) {
        return new Result(false, reason, List.of(), Set.of());
    }
}
