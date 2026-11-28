package com.huhutalk.integration.maid.mixin.targets;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.MaidNavigationManager;
import com.huhutalk.core.agent.AgentGoalService;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = MaidNavigationManager.class, remap = false)
public abstract class MaidNavigationManagerMixin {
    @Shadow @Final private EntityMaid maid;

    @WrapOperation(method = "switchToNavigation", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;moveTo(Lnet/minecraft/world/level/pathfinder/Path;D)Z"))
    private boolean huhutalk$observeHandoff(PathNavigation next, Path path, double speed, Operation<Boolean> original) {
        PathNavigation old = maid.getNavigation();
        Object token = AgentGoalService.beginSurfaceHandoff(maid, old, next, path);
        boolean result = original.call(next, path, speed);
        AgentGoalService.endSurfaceHandoff(maid, token, old, next, path, result);
        return result;
    }
}
