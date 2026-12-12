package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;

final class AgentFallSupport {
    private AgentFallSupport() {
    }

    // Only return true when the entire thin foot layer and neighboring collision shapes are known.
    static boolean unsupported(ServerLevel level, EntityMaid entity) {
        AABB layer = footLayer(entity);
        int minX = Mth.floor(layer.minX) - 1, maxX = Mth.floor(layer.maxX) + 1;
        int minY = Mth.floor(layer.minY) - 1, maxY = Mth.floor(layer.maxY) + 1;
        int minZ = Mth.floor(layer.minZ) - 1, maxZ = Mth.floor(layer.maxZ) + 1;
        for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos p = new BlockPos(x, y, z);
                if (!(level.isInWorldBounds(p) && level.getWorldBorder().isWithinBounds(p)
                        && AgentNavigation.isChunkLoaded(level, p))) return false;
                if (touchesSupport(level, entity, layer, p)) return false;
            }
        return true;
    }

    /** Find a dry, same-height cell on a block that already supports the entity. */
    static BlockPos supportingStand(ServerLevel level, EntityMaid entity) {
        AABB layer = footLayer(entity);
        int y = entity.blockPosition().getY();
        BlockPos best = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (BlockPos stand : BlockPos.betweenClosed(Mth.floor(layer.minX), y, Mth.floor(layer.minZ),
                Mth.floor(layer.maxX), y, Mth.floor(layer.maxZ))) {
            if (!AgentScoutObservation.isUsableStand(level, stand)
                    || !touchesSupport(level, entity, layer, stand.below())) continue;
            double distance = net.minecraft.world.phys.Vec3.atBottomCenterOf(stand).distanceToSqr(entity.position());
            if (distance < nearest) {
                best = stand.immutable();
                nearest = distance;
            }
        }
        return best;
    }

    private static AABB footLayer(EntityMaid entity) {
        AABB box = entity.getBoundingBox();
        return new AABB(box.minX, box.minY - 0.0625D, box.minZ, box.maxX, box.minY, box.maxZ);
    }

    private static boolean touchesSupport(ServerLevel level, EntityMaid entity, AABB layer, BlockPos pos) {
        var shape = level.getBlockState(pos).getCollisionShape(level, pos, CollisionContext.of(entity));
        for (var part : shape.toAabbs()) if (part.move(pos).intersects(layer)) return true;
        return false;
    }
}
