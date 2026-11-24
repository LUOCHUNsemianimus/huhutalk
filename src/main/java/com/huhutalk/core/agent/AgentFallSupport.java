package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

final class AgentFallSupport {
    private AgentFallSupport() {
    }

    // Only return true when the entire thin foot layer and neighboring collision shapes are known.
    static boolean unsupported(ServerLevel level, EntityMaid entity) {
        var box = entity.getBoundingBox();
        var layer = new net.minecraft.world.phys.AABB(box.minX, box.minY - 0.0625D, box.minZ,
                box.maxX, box.minY, box.maxZ);
        int minX = net.minecraft.util.Mth.floor(layer.minX) - 1, maxX = net.minecraft.util.Mth.floor(layer.maxX) + 1;
        int minY = net.minecraft.util.Mth.floor(layer.minY) - 1, maxY = net.minecraft.util.Mth.floor(layer.maxY) + 1;
        int minZ = net.minecraft.util.Mth.floor(layer.minZ) - 1, maxZ = net.minecraft.util.Mth.floor(layer.maxZ) + 1;
        for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos p = new BlockPos(x, y, z);
                if (!(level.isInWorldBounds(p) && level.getWorldBorder().isWithinBounds(p)
                        && AgentNavigation.isChunkLoaded(level, p))) return false;
                var shape = level.getBlockState(p).getCollisionShape(level, p,
                        net.minecraft.world.phys.shapes.CollisionContext.of(entity));
                for (var part : shape.toAabbs()) if (part.move(p).intersects(layer)) return false;
            }
        return true;
    }

}
