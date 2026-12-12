package com.huhutalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.api.task.IFarmTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskNormalFarm;
import com.huhutalk.integration.maid.MaidActivityObservation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.task.MaidFarmPlantTask", remap = false)
abstract class MaidFarmHarvestMixin {
    @Redirect(method = "lambda$start$1", at = @At(value = "INVOKE",
            target = "Lcom/github/tartaricacid/touhoulittlemaid/api/task/IFarmTask;harvest(Lcom/github/tartaricacid/touhoulittlemaid/entity/passive/EntityMaid;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V"))
    private void huhutalk$observeHarvest(IFarmTask task, EntityMaid maid, BlockPos pos, BlockState crop) {
        if (!(task instanceof TaskNormalFarm) || !(maid.level() instanceof ServerLevel level)
                || !MaidActivityObservation.isEligible(maid) || !level.getBlockState(pos).equals(crop)) {
            task.harvest(maid, pos, crop);
            return;
        }
        var owner = maid.getOwnerUUID();
        var before = MaidActivityObservation.observeInventory(maid, level.getGameTime());
        task.harvest(maid, pos, crop);
        if (maid.level() == level && !level.getBlockState(pos).equals(crop)) {
            MaidActivityObservation.recordHarvest(maid, level, owner, before);
        }
    }
}
