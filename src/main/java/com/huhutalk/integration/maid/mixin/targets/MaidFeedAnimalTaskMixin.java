package com.huhutalk.integration.maid.mixin.targets;

import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.task.MaidFeedAnimalTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.agent.AgentRanch;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = MaidFeedAnimalTask.class, remap = false)
abstract class MaidFeedAnimalTaskMixin {
    @WrapOperation(method = "start(Lnet/minecraft/server/level/ServerLevel;Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;shrink(I)V"))
    private void huhutalk$observeFeedDebit(ItemStack stack, int count, Operation<Void> original,
                                           ServerLevel level, EntityMaid maid, @Share("food") LocalRef<Item> food, @Share("consumed") LocalIntRef consumed) {
        Item item = stack.getItem();
        int before = AgentRanch.feedStock(maid, item);
        original.call(stack, count);
        food.set(item);
        consumed.set(before - AgentRanch.feedStock(maid, item));
    }

    @WrapOperation(method = "start(Lnet/minecraft/server/level/ServerLevel;Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/animal/Animal;setInLove(Lnet/minecraft/world/entity/player/Player;)V"))
    private void huhutalk$observeFeedSuccess(Animal animal, Player player, Operation<Void> original,
                                             ServerLevel level, EntityMaid maid,
                                             @Share("food") LocalRef<Item> food, @Share("consumed") LocalIntRef consumed) {
        boolean alreadyInLove = animal.isInLove();
        original.call(animal, player);
        if (!alreadyInLove && animal.isInLove() && food.get() != null && consumed.get() > 0) {
            AgentRanch.fed(level, maid, animal, food.get(), consumed.get());
        }
    }
}
