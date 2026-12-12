package com.huhutalk.core.agent;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;

public final class AgentNativeGeometry {
    private AgentNativeGeometry() {}

    public static boolean inLiquid(Entity entity) {
        return entity.isInWaterOrBubble() || entity.isInLava();
    }

    static int chunkDistanceSquared(ChunkPos origin, ChunkPos position) {
        int dx = position.x - origin.x;
        int dz = position.z - origin.z;
        return dx * dx + dz * dz;
    }
}
