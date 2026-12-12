package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.inventory.chest.ChestManager;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import java.util.LinkedHashMap;
import java.util.List;

/** Resolves currently usable wireless bindings and gives both halves of a double chest one identity. */
public final class MaidGapAccess {
    private MaidGapAccess() {}

    public record Chest(String dimension, long position, Long otherHalf) {}

    public record Binding(Chest chest, IItemHandler inventory, ItemStack bauble) {}

    public static List<Binding> bindings(EntityMaid maid) {
        if (!(maid.level() instanceof ServerLevel level) || !level.getServer().isSameThread()
                || !(maid.getOwner() instanceof ServerPlayer owner) || !owner.isAlive()
                || owner.isSpectator() || !maid.isAlive() || maid.guiOpening) return List.of();
        var bindings = new LinkedHashMap<Chest, Binding>();
        var baubles = maid.getMaidBauble();
        double radius = maid.getRestrictRadius();
        for (int slot = 0; slot < baubles.getSlots(); slot++) {
            var bauble = baubles.getStackInSlot(slot);
            var pos = ItemWirelessIO.getBindingPos(bauble);
            if (pos == null || maid.distanceToSqr(pos.getX(), pos.getY(), pos.getZ()) > radius * radius
                    || !canAccess(level, owner, pos)) continue;
            var state = level.getBlockState(pos);
            BlockPos anchor = pos;
            Long otherHalf = null;
            if (state.getBlock() instanceof ChestBlock chest && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                var other = pos.relative(ChestBlock.getConnectedDirection(state));
                if (!canAccess(level, owner, other)
                        || ChestBlock.getContainer(chest, state, level, pos, false) == null) continue;
                if (pos.compareTo(other) > 0) {
                    anchor = other;
                    otherHalf = pos.asLong();
                } else {
                    otherHalf = other.asLong();
                }
            } else if (state.getBlock() instanceof ChestBlock chest
                    && ChestBlock.getContainer(chest, state, level, pos, false) == null) {
                continue;
            }
            var block = level.getBlockEntity(anchor);
            var inventory = block == null ? null : block.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
            if (inventory != null) {
                var key = new Chest(level.dimension().location().toString(), anchor.asLong(), otherHalf);
                bindings.putIfAbsent(key, new Binding(key, inventory, bauble));
            }
        }
        return List.copyOf(bindings.values());
    }

    private static boolean canAccess(ServerLevel level, ServerPlayer owner, BlockPos pos) {
        if (!level.hasChunkAt(pos) || !level.getWorldBorder().isWithinBounds(pos) || !level.mayInteract(owner, pos)) {
            return false;
        }
        var block = level.getBlockEntity(pos);
        return block != null && ChestManager.getAllChestTypes().stream().anyMatch(type -> type.isChest(block)
                && type.canOpenByPlayer(block, owner) && type.getOpenCount(level, pos, block) <= 0);
    }
}
