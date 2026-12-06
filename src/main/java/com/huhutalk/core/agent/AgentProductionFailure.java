package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static net.minecraft.core.registries.BuiltInRegistries.ITEM;

/** A failed production choice in the worker's saved delegation. */
record AgentProductionFailure(String reason, String phase, String resource, ChunkPos center, ChunkPos stoppedIn,
                              int radius, int scanned, int skipped, String rejection, BlockPos table, BlockPos furnace,
                              int supplies, int availableStations, Map<BlockPos, Integer> terrain) {
    static AgentProductionFailure capture(ServerLevel level, EntityMaid maid, AgentGoal goal, String reason,
                                          String phase, String resource, ChunkPos center, int radius,
                                          int scanned, int skipped, String rejection,
                                          BlockPos target, BlockPos table, BlockPos furnace) {
        var watched = new LinkedHashMap<BlockPos, Integer>();
        var feet = maid.blockPosition();
        for (var pos : BlockPos.betweenClosed(feet.offset(-2, -1, -2), feet.offset(2, 2, 2))) {
            watch(level, watched, pos);
        }
        watch(level, watched, target);
        watch(level, watched, table);
        watch(level, watched, furnace);
        return new AgentProductionFailure(reason, phase, resource, center, maid.chunkPosition(), radius, scanned, skipped,
                rejection, table, furnace, supplies(maid), availableStations(level, maid, goal), Map.copyOf(watched));
    }

    boolean changed(ServerLevel level, EntityMaid maid, ServerPlayer owner, AgentGoal goal) {
        if (reason.equals("production_world_rules_denied")) {
            return owner.mayBuild()
                    && level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_MOBGRIEFING)
                    && level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOBLOCKDROPS);
        }
        var current = maid.chunkPosition();
        if (!current.equals(stoppedIn)
                && Math.max(Math.abs(current.x - center.x), Math.abs(current.z - center.z)) > radius) return true;
        if (supplies != supplies(maid)) return true;
        int stations = availableStations(level, maid, goal);
        if (stations > availableStations) return true;
        for (var entry : terrain.entrySet()) {
            var state = AgentProductionRoute.loaded(level, entry.getKey());
            if (state != null && Block.getId(state) != entry.getValue()) return true;
        }
        return false;
    }

    String detail() {
        return reason + "/phase=" + phase + "/resource=" + resource + "/chunk_center=" + center
                + "/stopped_in=" + stoppedIn + "/radius=" + radius + "/scanned=" + scanned + "/skipped=" + skipped
                + "/table=" + table + "/furnace=" + furnace
                + (rejection.isEmpty() ? "" : "/rejected=" + rejection);
    }

    static void watch(ServerLevel level, Map<BlockPos, Integer> watched, BlockPos pos) {
        if (pos == null) return;
        var state = AgentProductionRoute.loaded(level, pos);
        if (state != null) watched.put(pos.immutable(), Block.getId(state));
    }

    private static int supplies(EntityMaid maid) {
        var counts = new TreeMap<String, Integer>();
        count(counts, maid.getMainHandItem());
        var bag = AgentCraftAction.backpack(maid);
        if (bag != null) {
            for (int slot = 0; slot < bag.getSlots(); slot++) count(counts, bag.getStackInSlot(slot));
        }
        return counts.hashCode();
    }

    private static void count(Map<String, Integer> counts, ItemStack stack) {
        if (!stack.isEmpty()) counts.merge(ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
    }

    private static int availableStations(ServerLevel level, EntityMaid maid, AgentGoal goal) {
        int count = 0;
        for (var id : java.util.List.of("minecraft:crafting_table", "minecraft:furnace")) {
            for (var pos : AgentGoalService.teamProductionStations(maid, goal, id)) {
                var state = AgentProductionRoute.loaded(level, pos);
                if (state != null && id.equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK
                        .getKey(state.getBlock()).toString())) count++;
            }
        }
        return count;
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.putString("reason", reason);
        tag.putString("phase", phase);
        tag.putString("resource", resource);
        tag.putInt("chunk_x", center.x);
        tag.putInt("chunk_z", center.z);
        tag.putLong("stopped_in", stoppedIn.toLong());
        tag.putInt("radius", radius);
        tag.putInt("scanned", scanned);
        tag.putInt("skipped", skipped);
        tag.putString("rejection", rejection);
        if (table != null) tag.putLong("table", table.asLong());
        if (furnace != null) tag.putLong("furnace", furnace.asLong());
        tag.putInt("supplies", supplies);
        tag.putInt("stations", availableStations);
        tag.put("terrain", saveTerrain(terrain));
        return tag;
    }

    static net.minecraft.nbt.ListTag saveTerrain(Map<BlockPos, Integer> terrain) {
        var voxels = new net.minecraft.nbt.ListTag();
        terrain.forEach((pos, state) -> {
            var voxel = new CompoundTag();
            voxel.putLong("pos", pos.asLong());
            voxel.putInt("state", state);
            voxels.add(voxel);
        });
        return voxels;
    }

    static Map<BlockPos, Integer> loadTerrain(CompoundTag tag) {
        var watched = new LinkedHashMap<BlockPos, Integer>();
        var voxels = tag.getList("terrain", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(voxels.size(), 103); i++) {
            var voxel = voxels.getCompound(i);
            watched.put(BlockPos.of(voxel.getLong("pos")), voxel.getInt("state"));
        }
        return Map.copyOf(watched);
    }

    static AgentProductionFailure load(CompoundTag tag) {
        if (tag.getString("reason").isEmpty()) return null;
        return new AgentProductionFailure(tag.getString("reason"), tag.getString("phase"),
                tag.getString("resource"), new ChunkPos(tag.getInt("chunk_x"), tag.getInt("chunk_z")),
                new ChunkPos(tag.getLong("stopped_in")), tag.getInt("radius"), tag.getInt("scanned"), tag.getInt("skipped"), tag.getString("rejection"),
                tag.contains("table") ? BlockPos.of(tag.getLong("table")) : null,
                tag.contains("furnace") ? BlockPos.of(tag.getLong("furnace")) : null,
                tag.getInt("supplies"), tag.getInt("stations"), loadTerrain(tag));
    }
}
