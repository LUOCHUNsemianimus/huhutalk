package com.huhutalk.mixin;

import com.huhutalk.integration.maid.MaidAgreementBinding;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO", remap = false)
abstract class MaidAgreementWirelessMixin {
    @Inject(method = {"useOn(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;",
            "m_6225_(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;"},
            at = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/item/ItemWirelessIO;setBindingPos(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/BlockPos;)V"),
            require = 1, allow = 1)
    private void huhutalk$attestBinding(UseOnContext context, CallbackInfoReturnable<InteractionResult> callback) {
        MaidAgreementBinding.attest(context);
    }
}
