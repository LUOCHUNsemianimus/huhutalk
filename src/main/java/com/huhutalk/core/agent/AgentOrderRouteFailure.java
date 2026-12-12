package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The failed approach to an observed target, scoped by the SavedData order and dimension. */
record AgentOrderRouteFailure(UUID animal, BlockPos target, BlockPos from, BlockPos stand, UUID worker,
                              long expires, Map<BlockPos, Integer> terrain) {
    static final long RETRY_TICKS = 6000;

    static AgentOrderRouteFailure capture(ServerLevel level, UUID animal, BlockPos target, BlockPos from,
                                          BlockPos stand, UUID worker, long now) {
        var watched = new LinkedHashMap<BlockPos, Integer>();
        for (var center : new BlockPos[]{from, target, stand}) {
            if (center == null) continue;
            for (var pos : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
                AgentProductionFailure.watch(level, watched, pos);
            }
        }
        return new AgentOrderRouteFailure(animal, target.immutable(), from.immutable(),
                stand == null ? null : stand.immutable(), worker, now + RETRY_TICKS, Map.copyOf(watched));
    }

    boolean matches(UUID animal, BlockPos target, BlockPos from, BlockPos stand) {
        return java.util.Objects.equals(this.animal, animal)
                && (animal != null && stand == null ? this.target.distSqr(target) <= 9 : this.target.equals(target))
                && java.util.Objects.equals(this.stand, stand) && this.from.distSqr(from) <= 64
                && face(this.target, this.from) == face(target, from);
    }

    private static Direction face(BlockPos target, BlockPos from) {
        return Direction.getNearest(from.getX() - target.getX(), from.getY() - target.getY(),
                from.getZ() - target.getZ());
    }

    boolean changed(ServerLevel level) {
        for (var entry : terrain.entrySet()) {
            var state = AgentProductionRoute.loaded(level, entry.getKey());
            if (state != null && Block.getId(state) != entry.getValue()) return true;
        }
        return false;
    }

    String detail() {
        return "animal=" + animal + " target=" + target.toShortString() + " from=" + from.toShortString()
                + " face=" + face(target, from) + " stand=" + stand + " prior_worker=" + worker;
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        if (animal != null) tag.putUUID("animal", animal);
        tag.putLong("target", target.asLong());
        tag.putLong("from", from.asLong());
        if (stand != null) tag.putLong("stand", stand.asLong());
        tag.putUUID("worker", worker);
        tag.putLong("expires", expires);
        tag.put("terrain", AgentProductionFailure.saveTerrain(terrain));
        return tag;
    }

    static AgentOrderRouteFailure load(CompoundTag tag) {
        if (!tag.hasUUID("worker") || !tag.contains("target") || !tag.contains("from")) return null;
        return new AgentOrderRouteFailure(tag.hasUUID("animal") ? tag.getUUID("animal") : null,
                BlockPos.of(tag.getLong("target")), BlockPos.of(tag.getLong("from")),
                tag.contains("stand") ? BlockPos.of(tag.getLong("stand")) : null,
                tag.getUUID("worker"), tag.getLong("expires"), AgentProductionFailure.loadTerrain(tag));
    }
}
