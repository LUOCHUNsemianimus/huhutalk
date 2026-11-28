package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.List;

/** Goal-scoped, transient places. Bed positions never enter resource action memory. */
final class AgentPlaceMemory {
    record Bed(String id, BlockPos head, BlockPos foot, Direction facing, String status) { }
    record State(String goalId, ResourceLocation dimension, BlockPos table, Bed bed) {
        boolean matches(AgentGoal goal) {
            return goal != null && goal.id().equals(goalId) && goal.dimension().location().equals(dimension);
        }
        State table(BlockPos pos) { return new State(goalId, dimension, pos.immutable(), bed); }
    }
    static State empty(AgentGoal goal) { return new State(goal.id(), goal.dimension().location(), null, null); }

    static State observe(State state, ServerLevel level, BlockPos origin, Vec3 eye,
                         AgentOreObservation.ResourceScan scan) {
        BlockPos table = state.table();
        if (table == null) {
            for (var sample : scan.resources()) {
                if ("minecraft:crafting_table".equals(sample.id())) { table = sample.position(); break; }
            }
        }
        Bed previous = state.bed();
        Bed bed = previous == null ? null : new Bed(previous.id(), previous.head(), previous.foot(), previous.facing(),
                "invalidated".equals(previous.status()) ? "invalidated" : "remembered");
        if (previous != null && !"invalidated".equals(previous.status())) {
            boolean visibleMatch = false;
            boolean visibleMismatch = false;
            for (BlockPos half : List.of(previous.head(), previous.foot())) {
                if (!inScan(origin, half) || !loaded(level, half)
                        || !AgentOreObservation.isVisibleResource(level, eye, half)) continue;
                BlockState visible = level.getChunkSource().getChunkNow(half.getX() >> 4, half.getZ() >> 4).getBlockState(half);
                if (sameHalf(visible, previous, half)) visibleMatch = true;
                else visibleMismatch = true;
            }
            if (visibleMismatch) {
                bed = new Bed(previous.id(), previous.head(), previous.foot(), previous.facing(), "invalidated");
            } else if (visibleMatch && loaded(level, previous.head()) && loaded(level, previous.foot())
                    && sameHalf(level.getChunkSource().getChunkNow(previous.head().getX() >> 4, previous.head().getZ() >> 4).getBlockState(previous.head()), previous, previous.head())
                    && sameHalf(level.getChunkSource().getChunkNow(previous.foot().getX() >> 4, previous.foot().getZ() >> 4).getBlockState(previous.foot()), previous, previous.foot())) {
                bed = new Bed(previous.id(), previous.head(), previous.foot(), previous.facing(), "confirmed");
            }
        }
        // Keep the invalidation observable for this round; a later complete observation can replace it.
        if (bed == null || (previous != null && "invalidated".equals(previous.status()))) {
            for (BlockPos half : scan.visibleBeds()) {
                Bed found = readBed(level, half);
                if (found != null) { bed = found; break; }
            }
        }
        return new State(state.goalId(), state.dimension(), table, bed);
    }
    private static boolean inScan(BlockPos origin, BlockPos pos) {
        int dx = pos.getX()-origin.getX(), dz = pos.getZ()-origin.getZ();
        return Math.abs(pos.getY()-origin.getY()) <= AgentOreObservation.VERTICAL_RADIUS
                && dx*dx+dz*dz <= AgentOreObservation.HORIZONTAL_RADIUS*AgentOreObservation.HORIZONTAL_RADIUS;
    }
    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos.getY()) && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }
    private static Bed readBed(ServerLevel level, BlockPos half) {
        if (!loaded(level, half)) return null;
        BlockState block = level.getChunkSource().getChunkNow(half.getX() >> 4, half.getZ() >> 4).getBlockState(half);
        if (!(block.getBlock() instanceof BedBlock)) return null;
        Direction facing = block.getValue(BedBlock.FACING);
        BlockPos head = block.getValue(BedBlock.PART) == BedPart.HEAD ? half : half.relative(facing);
        BlockPos foot = head.relative(facing.getOpposite());
        Bed bed = new Bed(BuiltInRegistries.BLOCK.getKey(block.getBlock()).toString(), head.immutable(), foot.immutable(), facing, "confirmed");
        BlockPos other = half.equals(head) ? foot : head;
        if (!loaded(level, other)) return null;
        BlockState paired = level.getChunkSource().getChunkNow(other.getX() >> 4, other.getZ() >> 4).getBlockState(other);
        return sameHalf(paired, bed, other) ? bed : null;
    }
    private static boolean sameHalf(BlockState state, Bed bed, BlockPos pos) {
        return state.getBlock() instanceof BedBlock
                && BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(bed.id())
                && state.getValue(BedBlock.FACING) == bed.facing()
                && state.getValue(BedBlock.PART) == (pos.equals(bed.head()) ? BedPart.HEAD : BedPart.FOOT);
    }
    static String json(State state, ServerLevel level, BlockPos feet, Vec3 eye, double eyeHeight) {
        Bed bed = state == null ? null : state.bed();
        if (bed == null) return "null";
        List<BlockPos> stands = new ArrayList<>();
        if (!"invalidated".equals(bed.status())) {
            for (BlockPos half : List.of(bed.head(), bed.foot())) {
                for (BlockPos stand : AgentReachInteract.standCandidates(level, half, true, eyeHeight)) {
                    if (!stand.equals(bed.head()) && !stand.equals(bed.foot()) && !stands.contains(stand)) stands.add(stand);
                }
            }
        }
        boolean near = "confirmed".equals(bed.status()) && stands.contains(feet) && (AgentOreObservation.isVisibleResource(level, eye, bed.head())
                || AgentOreObservation.isVisibleResource(level, eye, bed.foot()));
        StringBuilder out = new StringBuilder("{\"id\":\"").append(AgentGoalJson.escape(bed.id()))
                .append("\",\"status\":\"").append(bed.status()).append("\",\"head\":");
        pos(out, bed.head()); out.append(",\"foot\":"); pos(out, bed.foot());
        out.append(",\"near_confirmed\":").append(near).append(",\"stands\":[");
        for (int i=0; i<Math.min(stands.size(), 8); i++) { if (i>0) out.append(','); pos(out, stands.get(i)); }
        return out.append("]}").toString();
    }
    private static void pos(StringBuilder out, BlockPos pos) {
        out.append("{\"x\":").append(pos.getX()).append(",\"y\":").append(pos.getY()).append(",\"z\":").append(pos.getZ()).append('}');
    }
}
