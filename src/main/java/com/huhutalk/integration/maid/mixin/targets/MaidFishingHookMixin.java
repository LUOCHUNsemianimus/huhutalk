package com.huhutalk.integration.maid.mixin.targets;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.projectile.MaidFishingHook;
import com.huhutalk.core.agent.AgentNativeFishing;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.LootParams;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/** TLM 1.5.3 for NeoForge 1.21.1 spawns the item and orb at two call sites in spawnLoot. */
@Mixin(value = MaidFishingHook.class, remap = false)
abstract class MaidFishingHookMixin extends Projectile {
    protected MaidFishingHookMixin(EntityType<? extends Projectile> type, Level level) {
        super(type, level);
    }

    @Shadow public abstract EntityMaid getMaidOwner();

    @WrapOperation(method = "retrieve",
            at = @At(value = "INVOKE", target = "Lcom/github/tartaricacid/touhoulittlemaid/entity/projectile/MaidFishingHook;getLoot(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/world/level/storage/loot/LootParams;)Ljava/util/List;"),
            require = 1, allow = 1)
    private List<ItemStack> huhutalk$scopeFishingLoot(MaidFishingHook hook, MinecraftServer server,
                                                    LootParams params, Operation<List<ItemStack>> original) {
        return AgentNativeFishing.nativeLoot(getMaidOwner(), getUUID(), () -> original.call(hook, server, params));
    }

    @WrapOperation(method = "spawnLoot(Ljava/util/List;Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"),
            require = 2, allow = 2)
    private boolean huhutalk$observeFishingSpawn(Level level, Entity entity, Operation<Boolean> original) {
        boolean added = original.call(level, entity);
        if (added) AgentNativeFishing.observeNativeSpawn(getMaidOwner(), getUUID(), entity);
        return added;
    }
}
