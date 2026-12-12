package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.github.tartaricacid.touhoulittlemaid.item.bauble.WirelessIOBauble;
import com.huhutalk.core.social.MaidStorageTasks.Transfer;
import com.huhutalk.integration.maid.MaidActivityObservation;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.item.bauble.WirelessIOBauble", remap = false)
abstract class MaidWirelessStorageMixin {
    @Unique private static final ThreadLocal<Map<String, Transfer>> huhutalk$transfers = new ThreadLocal<>();

    @Shadow
    private void maidToChest(IItemHandler source, IItemHandler target, boolean blacklist,
                             IItemHandler filters, boolean[] slots) {
        throw new AssertionError();
    }

    @Redirect(method = "lambda$onTick$0", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/item/bauble/WirelessIOBauble;maidToChest(Lnet/minecraftforge/items/IItemHandler;Lnet/minecraftforge/items/IItemHandler;ZLnet/minecraftforge/items/IItemHandler;[Z)V"))
    private void huhutalk$observeExport(WirelessIOBauble receiver, IItemHandler source, IItemHandler target,
                                       boolean blacklist, IItemHandler filters, boolean[] slots,
                                       EntityMaid maid, ItemStack configuration, IItemHandler boundHandler) {
        var previous = huhutalk$transfers.get();
        var transfers = new LinkedHashMap<String, Transfer>();
        var pos = ItemWirelessIO.getBindingPos(configuration);
        var level = maid.level();
        var owner = maid.getOwnerUUID();
        var container = pos == null ? null : level.getBlockEntity(pos);
        boolean bound = target == boundHandler && container != null
                && container.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null) == target;
        // The verified invocation loads this as its receiver.
        huhutalk$transfers.set(bound && level instanceof ServerLevel ? transfers : null);
        try {
            maidToChest(source, target, blacklist, filters, slots);
        } finally {
            if (previous == null) huhutalk$transfers.remove();
            else huhutalk$transfers.set(previous);
        }
        if (bound && !transfers.isEmpty() && level instanceof ServerLevel serverLevel && maid.level() == level
                && pos.equals(ItemWirelessIO.getBindingPos(configuration)) && level.getBlockEntity(pos) == container
                && container.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null) == target) {
            MaidActivityObservation.recordStorageTransfer(maid, serverLevel, owner, pos, transfers);
        }
    }

    @Redirect(method = "maidToChest", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/items/ItemHandlerHelper;insertItemStacked(Lnet/minecraftforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack huhutalk$observeInsertion(IItemHandler target, ItemStack stack, boolean simulate) {
        int count = stack.getCount();
        var item = stack.getItem();
        var transfers = huhutalk$transfers.get();
        ItemStack remaining = ItemHandlerHelper.insertItemStacked(target, stack, simulate);
        if (transfers != null && !simulate && count > 0) {
            int remainder = remaining.getCount();
            String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
            transfers.merge(itemId, new Transfer(count - remainder, remainder), Transfer::plus);
        }
        return remaining;
    }
}
