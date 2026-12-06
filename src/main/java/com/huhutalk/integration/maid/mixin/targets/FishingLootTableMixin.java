package com.huhutalk.integration.maid.mixin.targets;

import com.huhutalk.core.agent.AgentNativeFishing;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** NeoForge 21.1.243 applies global loot modifiers after the base roll. */
@Mixin(LootTable.class)
abstract class FishingLootTableMixin {
    @WrapOperation(method = "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
            at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/common/CommonHooks;modifyLoot(Lnet/minecraft/resources/ResourceLocation;Lit/unimi/dsi/fastutil/objects/ObjectArrayList;Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;", remap = false),
            require = 1, allow = 1)
    private ObjectArrayList<ItemStack> huhutalk$adjustMaidCatch(ResourceLocation table, ObjectArrayList<ItemStack> loot,
                                                              LootContext context, Operation<ObjectArrayList<ItemStack>> nativeModifiers) {
        AgentNativeFishing.adjustNativeLoot(table, loot, context);
        return nativeModifiers.call(table, loot, context);
    }
}
