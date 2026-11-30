package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.github.tartaricacid.touhoulittlemaid.item.bauble.WirelessIOBauble;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.item.bauble.WirelessIOBauble", remap = false)
abstract class MaidWirelessStorageMixin {
    @Unique private static final ThreadLocal<Map<String, Transfer>> huhutalk$transfers = new ThreadLocal<>();

    @WrapOperation(method = "onTick", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/item/bauble/WirelessIOBauble;maidToChest(Lnet/neoforged/neoforge/items/IItemHandler;Lnet/neoforged/neoforge/items/IItemHandler;ZLnet/neoforged/neoforge/items/IItemHandler;Ljava/util/List;)V"))
    private void huhutalk$observeExport(WirelessIOBauble bauble, IItemHandler source, IItemHandler target,
                                       boolean blacklist, IItemHandler filters, List<Boolean> slots,
                                       Operation<Void> original, EntityMaid maid, ItemStack configuration) {
        Map<String, Transfer> transfers = new LinkedHashMap<>();
        var previous = huhutalk$transfers.get();
        huhutalk$transfers.set(transfers);
        try {
            original.call(bauble, source, target, blacklist, filters, slots);
        } finally {
            if (previous == null) huhutalk$transfers.remove();
            else huhutalk$transfers.set(previous);
        }
        if (maid.level() instanceof ServerLevel level && !transfers.isEmpty()) {
            var pos = ItemWirelessIO.getBindingPos(configuration);
            if (pos != null) MaidSpacePublishing.recordStorageTransfer(maid, level, pos, transfers);
        }
    }

    @WrapOperation(method = "maidToChest", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/items/ItemHandlerHelper;insertItemStacked(Lnet/neoforged/neoforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack huhutalk$observeInsertion(IItemHandler target, ItemStack stack, boolean simulate,
                                                Operation<ItemStack> original) {
        int count = stack.getCount();
        var item = stack.getItem();
        ItemStack remaining = original.call(target, stack, simulate);
        var transfers = huhutalk$transfers.get();
        if (transfers != null && !simulate && count > 0) {
            String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
            transfers.merge(itemId, new Transfer(count - remaining.getCount(), remaining.getCount()), Transfer::plus);
        }
        return remaining;
    }
}
