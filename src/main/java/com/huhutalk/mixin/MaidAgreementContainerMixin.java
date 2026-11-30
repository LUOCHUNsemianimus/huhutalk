package com.huhutalk.mixin;

import com.huhutalk.integration.maid.MaidAgreementBinding;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.LockCode;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BaseContainerBlockEntity.class)
abstract class MaidAgreementContainerMixin extends BlockEntity implements MaidAgreementBinding.LockState {
    @Shadow private LockCode lockKey;

    private MaidAgreementContainerMixin() {
        super(null, null, null);
    }

    @Override
    public boolean huhutalk$isUnlocked() {
        return LockCode.NO_LOCK.equals(lockKey);
    }

    @Inject(method = "loadAdditional", at = @At("TAIL"))
    private void huhutalk$invalidateOnLoad(CompoundTag tag, HolderLookup.Provider registries, CallbackInfo ci) {
        huhutalk$invalidateLocked();
    }

    @Inject(method = "applyImplicitComponents", at = @At("TAIL"))
    private void huhutalk$invalidateOnComponents(CallbackInfo ci) {
        huhutalk$invalidateLocked();
    }

    @org.spongepowered.asm.mixin.Unique
    private void huhutalk$invalidateLocked() {
        if (!huhutalk$isUnlocked()) getPersistentData().remove(MaidAgreementBinding.INSTANCE_TAG);
    }
}
