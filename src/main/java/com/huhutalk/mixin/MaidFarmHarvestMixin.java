package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.entity.task.TaskNormalFarm", remap = false)
abstract class MaidFarmHarvestMixin {
    @WrapMethod(method = "harvest")
    private void huhutalk$observeHarvest(EntityMaid maid, BlockPos pos, BlockState crop, Operation<Void> original) {
        if (!(maid.level() instanceof ServerLevel level) || !MaidSpacePublishing.isEligible(maid)) {
            original.call(maid, pos, crop);
            return;
        }
        var before = MaidSpacePublishing.observeInventory(maid, level.getGameTime());
        original.call(maid, pos, crop);
        if (!level.getBlockState(pos).equals(crop)) MaidSpacePublishing.recordHarvest(maid, level, before);
    }
}
