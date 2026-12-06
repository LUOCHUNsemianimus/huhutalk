package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Keeps facility blocks out of the working stand and its route to an exit. */
final class AgentProductionWorksite {
    private AgentProductionWorksite() {}

    static List<Path> exits(ServerLevel level, EntityMaid maid, ServerPlayer owner) {
        BlockPos feet = maid.blockPosition();
        var exits = new ArrayList<Path>();
        for (Direction side : Direction.Plane.HORIZONTAL) {
            for (int rise = -1; rise <= 1; rise++) {
                BlockPos stand = feet.relative(side).offset(0, rise, 0);
                if (!maid.isWithinRestriction(stand) || !level.mayInteract(owner, stand)
                        || !AgentScoutObservation.isUsableStand(level, stand)) continue;
                var path = AgentMaterialRun.pathTo(maid, level, stand, true);
                if (path != null && AgentMaterialRun.reversible(level, path, maid)) exits.add(path);
            }
        }
        return exits;
    }

    static boolean leavesExit(List<Path> exits, BlockPos feet, BlockPos site, BlockPos newSupport,
                              Predicate<BlockPos> reserved) {
        return freeForPlacement(site, reserved) && freeForPlacement(newSupport, reserved)
                && exits.stream().anyMatch(path -> avoids(path, feet, site) && avoids(path, feet, newSupport));
    }

    private static boolean freeForPlacement(BlockPos cell, Predicate<BlockPos> reserved) {
        return cell == null || !reserved.test(cell);
    }

    private static boolean avoids(Path path, BlockPos feet, BlockPos obstacle) {
        if (obstacle == null) return true;
        for (int i = path.getNextNodeIndex(); i < path.getNodeCount(); i++) {
            BlockPos next = path.getNodePos(i);
            if (AgentProductionRoute.blocksStep(obstacle, feet, next)) return false;
            feet = next;
        }
        return true;
    }
}
