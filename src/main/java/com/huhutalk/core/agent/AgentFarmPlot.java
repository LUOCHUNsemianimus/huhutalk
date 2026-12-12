package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/** An order's field, with the last observed crop state for each soil block. */
record AgentFarmPlot(BlockPos access, UUID caretaker, List<Cell> cells, long started) {
    static final int CAPACITY = 16;

    record Cell(BlockPos soil, int age, boolean mature) {
        static Cell empty(BlockPos soil) { return new Cell(soil, -1, false); }
        boolean sown() { return age >= 0; }

        Cell observe(ServerLevel level, String product) {
            if (!AgentNavigation.isChunkLoaded(level, soil)) return this;
            var crop = level.getBlockState(soil.above());
            return product.equals(AgentCropAction.product(crop))
                    ? new Cell(soil, AgentCropAction.age(crop), AgentCropAction.mature(crop)) : empty(soil);
        }
    }

    AgentFarmPlot {
        cells = List.copyOf(cells);
    }

    AgentFarmPlot observe(ServerLevel level, String product, UUID worker) {
        return new AgentFarmPlot(access, worker, cells.stream().map(cell -> cell.observe(level, product)).toList(), started);
    }

    static List<Cell> connected(BlockPos first, BlockPos access, Predicate<BlockPos> usable) {
        var cells = new ArrayList<Cell>();
        var seen = new HashSet<BlockPos>();
        var pending = new ArrayDeque<BlockPos>();
        pending.add(first);
        while (!pending.isEmpty() && cells.size() < CAPACITY) {
            var soil = pending.removeFirst();
            if (!seen.add(soil) || soil.equals(access.below()) || soil.distSqr(access) > 36 || !usable.test(soil)) continue;
            cells.add(Cell.empty(soil));
            for (var direction : Direction.Plane.HORIZONTAL) pending.add(soil.relative(direction));
        }
        return List.copyOf(cells);
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.putLong("access", access.asLong());
        tag.putUUID("caretaker", caretaker);
        tag.putLong("started", started);
        var list = new ListTag();
        for (var cell : cells) {
            var entry = new CompoundTag();
            entry.putLong("soil", cell.soil().asLong());
            entry.putInt("age", cell.age());
            entry.putBoolean("mature", cell.mature());
            list.add(entry);
        }
        tag.put("cells", list);
        return tag;
    }

    static AgentFarmPlot load(CompoundTag tag) {
        var list = tag.getList("cells", Tag.TAG_COMPOUND);
        if (!tag.hasUUID("caretaker") || list.isEmpty() || list.size() > CAPACITY) return null;
        var cells = new ArrayList<Cell>();
        for (int index = 0; index < list.size(); index++) {
            var entry = list.getCompound(index);
            cells.add(new Cell(BlockPos.of(entry.getLong("soil")), entry.getInt("age"), entry.getBoolean("mature")));
        }
        return new AgentFarmPlot(BlockPos.of(tag.getLong("access")), tag.getUUID("caretaker"), cells, tag.getLong("started"));
    }
}
