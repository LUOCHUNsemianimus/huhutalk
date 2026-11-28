package com.huhutalk.integration.maid.mixin.targets;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.layer.LayerMaidHeldItem;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.init.HuhuTalkItems;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LayerMaidHeldItem.class)
public abstract class MaidVideoHeldItemMixin {
    @WrapOperation(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Mob;FFFFFF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;getMainHandItem()Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack huhutalk$videoPhone(Mob maid, Operation<ItemStack> original) {
        return VideoCallView.isMaidCamera(maid) ? ItemStack.EMPTY : original.call(maid);
    }

    @WrapOperation(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Mob;FFFFFF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;getOffhandItem()Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack huhutalk$hideSecondPhone(Mob maid, Operation<ItemStack> original) {
        ItemStack stack = original.call(maid);
        return VideoCallView.isMaidCamera(maid) && (stack.is(HuhuTalkItems.PHONE_SMART.get())
                || stack.is(HuhuTalkItems.PHONE_WATCH.get())) ? ItemStack.EMPTY : stack;
    }
}
