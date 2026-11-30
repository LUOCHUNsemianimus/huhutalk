package com.huhutalk.mixin;

import com.huhutalk.integration.maid.MaidAgreementBinding;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO", remap = false)
abstract class MaidAgreementWirelessMixin {
    @WrapOperation(method = "useOn", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/item/ItemWirelessIO;setBindingPos(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/BlockPos;)V"))
    private void huhutalk$attest(ItemStack stack, BlockPos pos, Operation<Void> original, UseOnContext context) {
        original.call(stack, pos);
        MaidAgreementBinding.attest(context, stack, pos);
    }
}
