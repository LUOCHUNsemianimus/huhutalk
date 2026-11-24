package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.fluids.FluidType;

/** A deliberately short, one-way escape from fluid already touching the entity. */
final class AgentFluidEgress {
    record Cell(Object fluid, boolean dangerous, boolean clear) { }
    interface Grid {
        Cell cell(BlockPos pos);
        boolean stand(BlockPos pos);
    }

    static FluidType touching(ServerLevel level, EntityMaid entity) {
        var box = entity.getBoundingBox();
        FluidType found = null;
        for (int x = net.minecraft.util.Mth.floor(box.minX); x <= net.minecraft.util.Mth.floor(box.maxX - 1.0E-7); x++)
            for (int y = net.minecraft.util.Mth.floor(box.minY); y <= net.minecraft.util.Mth.floor(box.maxY - 1.0E-7); y++)
                for (int z = net.minecraft.util.Mth.floor(box.minZ); z <= net.minecraft.util.Mth.floor(box.maxZ - 1.0E-7); z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!available(level, p)) return null;
                    var fluid = level.getFluidState(p);
                    if (!fluid.isEmpty() && box.minY < y + fluid.getHeight(level, p)) {
                        if (!qualifiesFluid(fluid.is(FluidTags.WATER))) return null;
                        FluidType type = fluid.getFluidType();
                        if (found != null && found != type) return null;
                        found = type;
                    }
                }
        return found;
    }

    static boolean qualifiesFluid(boolean water) {
        return !water;
    }

    static boolean dry(ServerLevel level, EntityMaid entity) {
        var box = entity.getBoundingBox();
        for (int x = net.minecraft.util.Mth.floor(box.minX); x <= net.minecraft.util.Mth.floor(box.maxX - 1.0E-7); x++)
            for (int y = net.minecraft.util.Mth.floor(box.minY); y <= net.minecraft.util.Mth.floor(box.maxY - 1.0E-7); y++)
                for (int z = net.minecraft.util.Mth.floor(box.minZ); z <= net.minecraft.util.Mth.floor(box.maxZ - 1.0E-7); z++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!available(level, p)) return false;
                    var fluid = level.getFluidState(p);
                    if (!fluid.isEmpty() && box.minY < y + fluid.getHeight(level, p)) return false;
                }
        return true;
    }

    static boolean eligible(BlockPos feet, BlockPos target, Object contact, boolean stand) {
        return contact != null && stand && Math.abs(feet.getX() - target.getX()) <= 1
                && Math.abs(feet.getZ() - target.getZ()) <= 1
                && Math.abs(feet.getY() - target.getY()) <= 1 && !feet.equals(target);
    }

    static boolean jumpEligible(BlockPos feet, BlockPos target, boolean contact, boolean owned,
                                boolean priorityClear, boolean clearAbove, long elapsed) {
        int dx = Math.abs(feet.getX() - target.getX()), dz = Math.abs(feet.getZ() - target.getZ());
        return contact && owned && priorityClear && clearAbove && dx + dz == 1
                && target.getY() == feet.getY() + 1 && elapsed >= 0 && elapsed < 80;
    }

    static boolean clearAbove(ServerLevel level, EntityMaid maid) {
        var box = maid.getBoundingBox().expandTowards(0, 1.0D, 0);
        for (int x = net.minecraft.util.Mth.floor(box.minX); x <= net.minecraft.util.Mth.floor(box.maxX - 1.0E-7); x++)
            for (int y = net.minecraft.util.Mth.floor(box.minY); y <= net.minecraft.util.Mth.floor(box.maxY - 1.0E-7); y++)
                for (int z = net.minecraft.util.Mth.floor(box.minZ); z <= net.minecraft.util.Mth.floor(box.maxZ - 1.0E-7); z++)
                    if (!available(level, new BlockPos(x, y, z))) return false;
        return !level.getBlockCollisions(null, box).iterator().hasNext();
    }

    static boolean inspect(ServerLevel level, Path path, BlockPos feet, BlockPos target, FluidType contact) {
        return inspect(path, feet, target, contact, new Grid() {
            public Cell cell(BlockPos p) {
                if (!available(level, p)) return null;
                var state = level.getBlockState(p);
                var fluid = state.getFluidState();
                return new Cell(fluid.isEmpty() ? null : fluid.getFluidType(),
                        AgentScoutObservation.isDangerousTerrain(state), state.getCollisionShape(level, p).isEmpty());
            }
            public boolean stand(BlockPos p) { return available(level, p) && available(level, p.below())
                    && available(level, p.above()) && AgentScoutObservation.isUsableStand(level, p); }
        });
    }

    static boolean inspect(Path path, BlockPos feet, BlockPos target, Object contact, Grid grid) {
        if (contact == null || path == null || !path.canReach() || path.getNodeCount() == 0
                || path.getNodeCount() > 4 || !AgentScoutObservation.endsAt(path, target) || !grid.stand(target)) return false;
        BlockPos previous = feet;
        boolean dry = false;
        int wet = 0;
        for (int i = 0; i < path.getNodeCount(); i++) {
            BlockPos p = path.getNode(i).asBlockPos();
            int dx = Math.abs(p.getX() - previous.getX()), dy = Math.abs(p.getY() - previous.getY());
            int dz = Math.abs(p.getZ() - previous.getZ());
            if (dx > 1 || dy > 1 || dz > 1 || dx != 0 && dz != 0) return false;
            Cell below = grid.cell(p.below()), body = grid.cell(p), head = grid.cell(p.above());
            if (below == null || body == null || head == null || below.dangerous() || body.dangerous()
                    || head.dangerous() || !body.clear() || !head.clear()) return false;
            boolean fluid = below.fluid() != null || body.fluid() != null || head.fluid() != null;
            for (Cell c : new Cell[] {below, body, head})
                if (c.fluid() != null && c.fluid() != contact) return false;
            if (fluid) {
                if (dry || ++wet > 2) return false;
            } else {
                if (below.fluid() != null || !grid.stand(p)) return false;
                dry = true;
            }
            previous = p;
        }
        return dry;
    }

    private static boolean available(ServerLevel level, BlockPos p) {
        return level.isInWorldBounds(p) && level.getWorldBorder().isWithinBounds(p)
                && AgentNavigation.isChunkLoaded(level, p);
    }
}
