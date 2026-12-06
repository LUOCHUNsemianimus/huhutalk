package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.material.FlowingFluid;

/** Read-only validation of the path selected by the native navigator. */
final class AgentSurfaceSwim {
    record Result(boolean water, String failure) { }
    record Cell(boolean water, boolean fluid, boolean dangerous, boolean clear) { }
    interface Grid {
        // Null means outside the accessible world or an unloaded chunk.
        Cell cell(BlockPos pos);
        boolean stand(BlockPos pos);
        default boolean falling(BlockPos pos) { return false; }
    }

    static Result inspect(ServerLevel level, Path path, BlockPos target) {
        return inspect(path, target, grid(level), 0);
    }

    static Result inspectRemaining(ServerLevel level, Path path, BlockPos target) {
        return inspect(path, target, grid(level), Math.min(path.getNextNodeIndex(), path.getNodeCount()));
    }

    private static Grid grid(ServerLevel level) {
        return new Grid() {
            public Cell cell(BlockPos pos) {
                if (!available(level, pos)) return null;
                BlockState state = level.getBlockState(pos);
                var fluid = state.getFluidState();
                return new Cell(fluid.is(FluidTags.WATER), !fluid.isEmpty(),
                        AgentScoutObservation.isDangerous(state), state.getCollisionShape(level, pos).isEmpty());
            }
            public boolean stand(BlockPos pos) {
                return available(level, pos) && available(level, pos.below()) && available(level, pos.above())
                        && AgentScoutObservation.isUsableStand(level, pos);
            }
            public boolean falling(BlockPos pos) {
                if (!available(level, pos)) return false;
                var fluid = level.getFluidState(pos);
                return fluid.is(FluidTags.WATER) && fluid.hasProperty(FlowingFluid.FALLING)
                        && fluid.getValue(FlowingFluid.FALLING);
            }
        };
    }

    static Result inspect(Path path, BlockPos target, Grid grid) {
        return inspect(path, target, grid, 0);
    }

    static Result inspect(Path path, BlockPos target, Grid grid, int start) {
        boolean water = false;
        // Missing unused vertical neighbours must not change dry-path behaviour.
        for (int i = start; i < path.getNodeCount(); i++) {
            BlockPos p = path.getNode(i).asBlockPos();
            for (BlockPos pos : new BlockPos[] {p.below(), p, p.above()}) {
                Cell c = grid.cell(pos);
                if (c != null && c.fluid()) {
                    if (!c.water()) return new Result(false, "surface_path_dangerous_fluid");
                    if (grid.falling(pos)) return new Result(true, "surface_path_falling_water");
                    water = true;
                }
            }
        }
        if (!water) return new Result(false, null);
        if (!grid.stand(target)) return new Result(true, "surface_path_unsafe_target");
        BlockPos previous = null;
        boolean previousWater = false;
        for (int i = start; i < path.getNodeCount(); i++) {
            BlockPos p = path.getNode(i).asBlockPos();
            Cell below = grid.cell(p.below()), feet = grid.cell(p), head = grid.cell(p.above());
            if (below == null || feet == null || head == null)
                return new Result(true, "surface_path_unloaded_or_out_of_bounds");
            boolean inWater = feet.water() || below.water();
            if (inWater) {
                if (below.dangerous() || !body(feet, true) || !body(head, false))
                    return new Result(true, "surface_path_obstructed_or_submerged");
            } else if (!grid.stand(p)) {
                return new Result(true, "surface_path_unsafe_footing");
            }
            if (previous != null && (inWater || previousWater)) {
                int dx = p.getX() - previous.getX(), dy = p.getY() - previous.getY();
                int dz = p.getZ() - previous.getZ();
                if (Math.abs(dx) > 1 || Math.abs(dz) > 1 || Math.abs(dy) > 1
                        || (dx == 0 && dz == 0 && !shallowExitRise(path, i, previous, p, grid)))
                    return new Result(true, "surface_path_invalid_transition");
                // A step up/down needs clearance over the lower endpoint.
                BlockPos lower = dy > 0 ? previous : p;
                if (dy != 0 && !clear(grid, lower.above(2)))
                    return new Result(true, "surface_path_blocked_transition");
                if (dx != 0 && dz != 0) {
                    for (int y = Math.min(previous.getY(), p.getY()); y <= Math.max(previous.getY(), p.getY()) + 1; y++) {
                        if (!clear(grid, new BlockPos(previous.getX() + dx, y, previous.getZ()))
                                || !clear(grid, new BlockPos(previous.getX(), y, previous.getZ() + dz)))
                            return new Result(true, "surface_path_blocked_corner");
                    }
                }
            }
            previous = p;
            previousWater = inWater;
        }
        if (previousWater) return new Result(true, "surface_path_no_safe_exit");
        return new Result(true, null);
    }

    private static boolean shallowExitRise(Path path, int i, BlockPos from, BlockPos above, Grid grid) {
        if (above.getY() - from.getY() != 1 || i + 1 >= path.getNodeCount()) return false;
        Cell bottom = grid.cell(from.below()), water = grid.cell(from);
        if (bottom == null || bottom.fluid() || bottom.dangerous()
                || water == null || !water.water() || !body(water, true)
                || !body(grid.cell(above), false) || !body(grid.cell(above.above()), false)) return false;
        BlockPos shore = path.getNode(i + 1).asBlockPos();
        int dx = Math.abs(shore.getX() - above.getX()), dz = Math.abs(shore.getZ() - above.getZ());
        Cell shoreBelow = grid.cell(shore.below());
        return shore.getY() == above.getY() && dx + dz == 1 && shoreBelow != null
                && !shoreBelow.fluid() && !shoreBelow.dangerous()
                && body(grid.cell(shore), false) && body(grid.cell(shore.above()), false) && grid.stand(shore);
    }

    // Evidence requires a current and displacement across the local path direction.
    static boolean drift(double flowX, double flowZ, double dx, double dz,
                         double routeX, double routeZ, double distanceSq, int progress) {
        double flowSq = flowX * flowX + flowZ * flowZ;
        double routeSq = routeX * routeX + routeZ * routeZ;
        if (flowSq < 0.000001D || routeSq < 0.000001D || progress > 0) return false;
        double cross = dx * routeZ - dz * routeX;
        return dx * flowX + dz * flowZ > 0.01D
                && cross * cross / routeSq >= 0.16D && distanceSq >= 1.0D;
    }

    // The approach to the original exit fixes the shore axis even after lateral drift.
    static java.util.List<BlockPos> downstreamExits(BlockPos approach, BlockPos feet, BlockPos exit, double flowX, double flowZ) {
        int dx = exit.getX() - approach.getX(), dz = exit.getZ() - approach.getZ();
        if (dx == 0 && dz == 0 || flowX * flowX + flowZ * flowZ < 0.000001D) return java.util.List.of();
        boolean shoreAlongZ = Math.abs(dx) >= Math.abs(dz);
        double along = shoreAlongZ ? flowZ : flowX;
        if (Math.abs(along) < 0.000001D) return java.util.List.of();
        int sign = along > 0 ? 1 : -1;
        int offset = shoreAlongZ ? feet.getZ() - exit.getZ() : feet.getX() - exit.getX();
        int first = Math.max(1, sign * offset);
        java.util.List<BlockPos> result = new java.util.ArrayList<>();
        int[] order = sign * offset >= 1 ? new int[] {2, 3, 1, 0} : new int[] {1, 2, 0, 3};
        for (int extra : order) {
            int n = first + extra;
            BlockPos candidate = exit.offset(shoreAlongZ ? 0 : sign * n, 0, shoreAlongZ ? sign * n : 0);
            if ((candidate.getX() - feet.getX()) * flowX + (candidate.getZ() - feet.getZ()) * flowZ >= 0)
                result.add(candidate);
        }
        return result;
    }

    static boolean downstreamPath(Path path, BlockPos feet, double flowX, double flowZ, Grid grid) {
        for (int i = 0; i < path.getNodeCount(); i++) {
            BlockPos p = path.getNode(i).asBlockPos();
            Cell cell = grid.cell(p), below = grid.cell(p.below());
            if (cell == null || below == null) return false;
            if ((cell.water() || below.water())
                    && (p.getX() - feet.getX()) * flowX + (p.getZ() - feet.getZ()) * flowZ < -0.000001D)
                return false;
        }
        return true;
    }

    static boolean downstreamPath(ServerLevel level, Path path, BlockPos feet, double flowX, double flowZ) {
        return downstreamPath(path, feet, flowX, flowZ, grid(level));
    }

    static BlockPos exitApproach(Path path, BlockPos exit) {
        for (int i = 1; i < path.getNodeCount(); i++)
            if (path.getNode(i).asBlockPos().equals(exit)) return path.getNode(i - 1).asBlockPos();
        return exit;
    }

    enum Retry { READY, COOLDOWN, EXHAUSTED }
    static Retry retryState(int attempts, long last, long now) {
        if (attempts >= 2) return Retry.EXHAUSTED;
        return last < 0 || now >= last && now - last >= 20 ? Retry.READY : Retry.COOLDOWN;
    }
    static boolean retryAllowed(int attempts, long last, long now) {
        return retryState(attempts, last, now) == Retry.READY;
    }

    static boolean safeToReplan(boolean owned, boolean brainClear, boolean rescue,
                                boolean airSafe, boolean inWater) {
        return owned && brainClear && !rescue && airSafe && inWater;
    }

    static BlockPos waterExit(ServerLevel level, Path path, BlockPos feet) {
        return waterExit(path, feet, grid(level));
    }

    static BlockPos waterExit(Path path, BlockPos feet, Grid grid) {
        int start = Math.max(0, Math.min(path.getNextNodeIndex() - 1, path.getNodeCount() - 2));
        boolean waterSeen = false;
        Cell here = grid.cell(feet), below = grid.cell(feet.below());
        boolean currentWater = here != null && below != null && (here.water() || below.water());
        for (int i = start; i < path.getNodeCount(); i++) {
            BlockPos p = path.getNode(i).asBlockPos();
            Cell c = grid.cell(p), b = grid.cell(p.below()), h = grid.cell(p.above());
            if (c == null || b == null || h == null || c.dangerous() || b.dangerous() || h.dangerous()) return null;
            boolean water = c.water() || b.water();
            if (water) waterSeen = true;
            else if (waterSeen || i == 0 && currentWater && adjacent(feet, p))
                return grid.stand(p) ? p : null;
        }
        return null;
    }

    private static boolean adjacent(BlockPos a, BlockPos b) {
        return Math.abs(a.getX() - b.getX()) <= 1 && Math.abs(a.getY() - b.getY()) <= 1
                && Math.abs(a.getZ() - b.getZ()) <= 1 && (a.getX() != b.getX() || a.getZ() != b.getZ());
    }

    static boolean visibleExit(ServerLevel level, net.minecraft.world.phys.Vec3 eye, BlockPos exit) {
        BlockPos from = BlockPos.containing(eye);
        // Preflight the ray and a one-block margin before collision shapes can inspect neighbours.
        for (int x = Math.min(from.getX(), exit.getX()) - 1; x <= Math.max(from.getX(), exit.getX()) + 1; x++)
            for (int y = Math.min(from.getY(), exit.getY()) - 1; y <= Math.max(from.getY(), exit.getY()) + 1; y++)
                for (int z = Math.min(from.getZ(), exit.getZ()) - 1; z <= Math.max(from.getZ(), exit.getZ()) + 1; z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!available(level, p)) return false;
                    BlockState state = level.getBlockState(p);
                    if (AgentScoutObservation.isDangerous(state)
                            || !state.getFluidState().isEmpty() && !state.getFluidState().is(FluidTags.WATER)) return false;
                }
        return level.clip(new net.minecraft.world.level.ClipContext(eye,
                net.minecraft.world.phys.Vec3.atCenterOf(exit), net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty())).getType()
                == net.minecraft.world.phys.HitResult.Type.MISS;
    }

    static net.minecraft.world.phys.Vec3 flow(ServerLevel level, BlockPos feet) {
        net.minecraft.world.phys.Vec3 flow = net.minecraft.world.phys.Vec3.ZERO;
        for (BlockPos p : new BlockPos[] {feet, feet.below()}) {
            if (!available(level, p)) return net.minecraft.world.phys.Vec3.ZERO;
            var fluid = level.getFluidState(p);
            if (fluid.is(FluidTags.WATER)) {
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    if (!available(level, p.relative(d)) || !available(level, p.relative(d).below()))
                        return net.minecraft.world.phys.Vec3.ZERO;
                }
                flow = flow.add(fluid.getFlow(level, p));
            }
        }
        return flow;
    }

    static boolean waterAtFeet(ServerLevel level, BlockPos feet) {
        return safeBody(level, feet) && (level.getFluidState(feet).is(FluidTags.WATER)
                || level.getFluidState(feet.below()).is(FluidTags.WATER));
    }

    static boolean safeShoreStart(ServerLevel level, BlockPos feet, net.minecraft.world.phys.Vec3 eye) {
        if (safeBreathingBody(level, feet, eye)) return true;
        if (!waterAtFeet(level, feet)) return false;
        Grid grid = grid(level);
        return !grid.falling(feet.below()) && !grid.falling(feet)
                && body(grid.cell(feet), true) && body(grid.cell(feet.above()), false);
    }

    static boolean safeBody(ServerLevel level, BlockPos feet) {
        if (!available(level, feet) || !available(level, feet.below()) || !available(level, feet.above())) return false;
        for (BlockPos p : new BlockPos[] {feet.below(), feet, feet.above()}) {
            BlockState state = level.getBlockState(p);
            if (AgentScoutObservation.isDangerous(state)) return false;
            if (!state.getFluidState().isEmpty() && !state.getFluidState().is(FluidTags.WATER)) return false;
        }
        return level.getFluidState(feet.above()).isEmpty();
    }

    // Only for continuing an already owned water path; static path checks stay strict.
    static boolean safeBreathingBody(ServerLevel level, BlockPos feet, net.minecraft.world.phys.Vec3 eye) {
        return breathingBody(level, feet, eye, 0);
    }

    static boolean shallowDipBody(ServerLevel level, BlockPos feet, net.minecraft.world.phys.Vec3 eye) {
        return breathingBody(level, feet, eye, 1.0D / 32.0D)
                && !safeBreathingBody(level, feet, eye);
    }

    private static boolean breathingBody(ServerLevel level, BlockPos feet, net.minecraft.world.phys.Vec3 eye, double margin) {
        Grid grid = grid(level);
        Cell below = grid.cell(feet.below()), body = grid.cell(feet), head = grid.cell(feet.above());
        if (below == null || below.dangerous() || !body(body, true) || !body(head, true)
                || !head.water() || !(below.water() || body.water())
                || below.fluid() && !below.water()) return false;
        for (BlockPos p : new BlockPos[] {feet.below(), feet, feet.above()})
            if (grid.falling(p)) return false;
        BlockPos eyePos = BlockPos.containing(eye);
        Cell eyeCell = grid.cell(eyePos);
        if (!body(eyeCell, true) || !available(level, eyePos.above()) || grid.falling(eyePos)) return false;
        var fluid = level.getFluidState(eyePos);
        return fluid.isEmpty() || fluid.is(FluidTags.WATER)
                && withinSurfaceMargin(eye.y, eyePos.getY() + fluid.getHeight(level, eyePos), margin);
    }

    static boolean withinSurfaceMargin(double eyeY, double surfaceY, double margin) {
        return eyeY >= surfaceY - margin;
    }

    // State is action-scoped: replacement paths cannot replenish either budget.
    static final class DipWindow {
        private Object path, exit;
        private long writes, lastTick = -1, progressTick = -1;
        private int lastIndex, lastAir, consecutive, total;

        boolean sample(Object path, long writes, Object exit, int index, int air, long now,
                       boolean strict, boolean candidate, boolean owned) {
            boolean same = owned && path != null && path == this.path && writes == this.writes
                    && exit != null && exit.equals(this.exit);
            boolean next = same && now == lastTick + 1;
            if (next && index > lastIndex) progressTick = now;
            boolean allowed = candidate && next && air > 100 && air >= lastAir
                    && progressTick >= 0 && now - progressTick <= 20
                    && consecutive < 2 && total < 4;
            if (strict && next) consecutive = 0;
            if (allowed) { consecutive++; total++; }
            if (!same) progressTick = -1;
            if (now > lastTick) {
                this.path = owned ? path : null; this.writes = writes; this.exit = exit;
                lastIndex = index; lastAir = air; lastTick = now;
            }
            return allowed;
        }
    }

    static boolean retryExact(Result result, Path path, BlockPos target, boolean exact) {
        return !exact && result.water() && (result.failure() == null
                || result.failure().equals("surface_path_no_safe_exit"))
                && !AgentScoutObservation.endsAt(path, target);
    }

    private static boolean body(Cell c, boolean allowWater) {
        return c != null && !c.dangerous() && c.clear() && (!c.fluid() || allowWater && c.water());
    }
    private static boolean clear(Grid grid, BlockPos pos) {
        return body(grid.cell(pos), true);
    }
    private static boolean available(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.getWorldBorder().isWithinBounds(pos)
                && AgentNavigation.isChunkLoaded(level, pos);
    }
}
