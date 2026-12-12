package com.huhutalk.mixin;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RandomizableContainerBlockEntity.class)
public interface MaidAgreementLootTableAccessor {
    @Accessor("lootTable")
    ResourceLocation huhutalk$lootTable();
}
