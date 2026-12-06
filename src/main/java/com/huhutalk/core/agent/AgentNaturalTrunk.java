package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** A continuous path from a verified root to its crown, with a prefix cut by this order. */
record AgentNaturalTrunk(ResourceLocation block, List<BlockPos> logs, int cut) {
    static final int MAX_LOGS = 128;

    private record TrunkStep(BlockPos log, TrunkStep previous) {}

    static List<BlockPos> findRooted(ServerLevel level, BlockPos root) {
        var base = AgentProductionRoute.loaded(level, root);
        if (base == null || !base.is(BlockTags.LOGS) || !hasNaturalSoil(level, root)) return List.of();
        var open = new ArrayDeque<TrunkStep>();
        var visited = new HashSet<BlockPos>();
        open.add(new TrunkStep(root, null));
        visited.add(root);
        for (int inspected = 0; inspected < AgentNaturalTrunk.MAX_LOGS && !open.isEmpty(); inspected++) {
            var step = open.removeFirst();
            for (Direction direction : Direction.values()) {
                if (direction == Direction.DOWN) continue;
                var pos = step.log().relative(direction);
                if (pos.getY() - root.getY() > 32 || AgentProductionRoute.horizontal(root, pos) > 5
                        || !visited.add(pos)) continue;
                var state = AgentProductionRoute.loaded(level, pos);
                if (state == null) continue;
                if (!step.log().equals(root) && state.is(BlockTags.LEAVES)
                        && state.hasProperty(LeavesBlock.PERSISTENT) && !state.getValue(LeavesBlock.PERSISTENT)) {
                    var trunk = new ArrayDeque<BlockPos>();
                    for (var part = step; part != null; part = part.previous()) trunk.addFirst(part.log());
                    return List.copyOf(trunk);
                }
                if (state.is(base.getBlock())) open.addLast(new TrunkStep(pos, step));
            }
        }
        return List.of();
    }

    static boolean hasNaturalSoil(ServerLevel level, BlockPos root) {
        var floor = AgentProductionRoute.loaded(level, root.below());
        return floor != null && (floor.is(BlockTags.DIRT) || floor.is(Blocks.SNOW_BLOCK) || floor.is(Blocks.MOSS_BLOCK));
    }

    BlockPos root() { return logs.getFirst(); }

    BlockPos next() { return cut == logs.size() ? null : logs.get(cut); }

    AgentNaturalTrunk afterHarvest() { return new AgentNaturalTrunk(block, logs, cut + 1); }

    boolean canContinue(ServerLevel level) {
        var next = next();
        if (next == null) return false;
        var state = AgentProductionRoute.loaded(level, next);
        if (state == null || !state.is(BlockTags.LOGS)
                || !block.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()))) return false;
        for (int i = 0; i < cut; i++) {
            var removed = AgentProductionRoute.loaded(level, logs.get(i));
            if (removed == null || removed.is(BlockTags.LOGS)) return false;
        }
        return true;
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.putString("block", block.toString());
        tag.putInt("cut", cut);
        tag.putLongArray("logs", logs.stream().mapToLong(BlockPos::asLong).toArray());
        return tag;
    }

    static AgentNaturalTrunk load(CompoundTag tag) {
        var block = ResourceLocation.tryParse(tag.getString("block"));
        int cut = tag.getInt("cut");
        long[] positions = tag.getLongArray("logs");
        if (block == null || cut <= 0 || cut >= positions.length || positions.length > MAX_LOGS) return null;
        var logs = Arrays.stream(positions).mapToObj(BlockPos::of).toList();
        for (int i = 1; i < logs.size(); i++) {
            var previous = logs.get(i - 1);
            var next = logs.get(i);
            if (previous.distManhattan(next) != 1 || next.getY() < previous.getY()) return null;
        }
        return new AgentNaturalTrunk(block, logs, cut);
    }
}
