package com.huhutalk.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Mob.class)
public interface MobAgentLeashAccess {
    @Accessor("leashInfoTag")
    CompoundTag huhutalk$pendingLeash();
}
