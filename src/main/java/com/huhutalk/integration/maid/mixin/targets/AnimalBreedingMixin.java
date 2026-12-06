package com.huhutalk.integration.maid.mixin.targets;

import com.huhutalk.core.agent.AgentRanch;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Animal.class)
abstract class AnimalBreedingMixin {
    @Inject(method = "setInLove", at = @At("HEAD"))
    private void huhutalk$clearPreviousFeed(Player player, CallbackInfo ci) {
        ((Animal) (Object) this).getPersistentData().remove(AgentRanch.FEED_PROOF);
    }

    @Inject(method = "setInLoveTime", at = @At("HEAD"))
    private void huhutalk$clearSetLoveTime(int ticks, CallbackInfo ci) {
        ((Animal) (Object) this).getPersistentData().remove(AgentRanch.FEED_PROOF);
    }

    @WrapOperation(method = "spawnChildFromBreeding", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/animal/Animal;finalizeSpawnChildFromBreeding(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/Animal;Lnet/minecraft/world/entity/AgeableMob;)V"))
    private void huhutalk$captureParents(Animal first, ServerLevel level, Animal second, AgeableMob child,
                                        Operation<Void> original, @Share("parents") LocalRef<AgentRanch.Parents> parents) {
        parents.set(AgentRanch.parents(level, first, second));
        original.call(first, level, second, child);
    }

    @WrapOperation(method = "spawnChildFromBreeding", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;addFreshEntityWithPassengers(Lnet/minecraft/world/entity/Entity;)V"))
    private void huhutalk$observeBirth(ServerLevel level, Entity child, Operation<Void> original,
                                       @Share("parents") LocalRef<AgentRanch.Parents> parents) {
        original.call(level, child);
        if (parents.get() != null) AgentRanch.bred(level, parents.get(), child);
    }
}
