package com.huhutalk.mixin;

import com.huhutalk.core.load.LoadedMaidIndex;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PersistentEntitySectionManager.class)
public abstract class MaidTrackingMixin {
    @Inject(method = "startTracking(Lnet/minecraft/world/level/entity/EntityAccess;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/entity/EntityLookup;add(Lnet/minecraft/world/level/entity/EntityAccess;)V",
                    shift = At.Shift.AFTER), require = 1)
    private void huhutalk$startTracking(EntityAccess entity, CallbackInfo ci) {
        LoadedMaidIndex.trackingChanged(entity, true);
    }

    @Inject(method = "stopTracking(Lnet/minecraft/world/level/entity/EntityAccess;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/entity/EntityLookup;remove(Lnet/minecraft/world/level/entity/EntityAccess;)V",
                    shift = At.Shift.AFTER), require = 1)
    private void huhutalk$stopTracking(EntityAccess entity, CallbackInfo ci) {
        LoadedMaidIndex.trackingChanged(entity, false);
    }
}
