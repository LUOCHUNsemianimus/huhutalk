package com.huhutalk.mixin;

import com.huhutalk.core.agent.NativePathObservation;
import com.huhutalk.core.agent.NativePathObservationAccess;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.objectweb.asm.Opcodes;

@Mixin(PathNavigation.class)
public abstract class PathNavigationMixin implements NativePathObservationAccess {
    @Shadow @Final protected Level level;
    @Shadow protected boolean hasDelayedRecomputation;
    @Shadow public abstract Path getPath();
    @Unique private final NativePathObservation<Path> huhutalk$observation = new NativePathObservation<>();

    @WrapMethod(method = "recomputePath()V")
    private void huhutalk$observeRecompute(Operation<Void> original) {
        var scope = huhutalk$observation.begin(getPath());
        try {
            original.call();
            huhutalk$observation.complete(scope, getPath(), level.getGameTime());
        } finally {
            huhutalk$observation.end(scope);
        }
    }

    @Inject(method = "recomputePath()V", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;path:Lnet/minecraft/world/level/pathfinder/Path;",
            opcode = Opcodes.PUTFIELD))
    private void huhutalk$observeRecomputeWrite(CallbackInfo ci) {
        huhutalk$observation.recomputePathWrite();
    }

    @Inject(method = "moveTo(Lnet/minecraft/world/level/pathfinder/Path;D)Z", at = @At("HEAD"))
    private void huhutalk$invalidateMove(Path path, double speed, CallbackInfoReturnable<Boolean> cir) {
        huhutalk$observation.moveToHead();
    }

    @Inject(method = "stop()V", at = @At("HEAD"))
    private void huhutalk$invalidateStop(CallbackInfo ci) {
        huhutalk$observation.stopHead();
    }

    @WrapOperation(method = "doStuckDetection(Lnet/minecraft/world/phys/Vec3;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;stop()V"))
    private void huhutalk$observeDistanceStop(PathNavigation navigation, Operation<Void> original) {
        huhutalk$observeStop(navigation, original, NativePathObservation.Source.DISTANCE_STUCK);
    }

    @WrapOperation(method = "timeoutPath()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;stop()V"))
    private void huhutalk$observeTimeoutStop(PathNavigation navigation, Operation<Void> original) {
        huhutalk$observeStop(navigation, original, NativePathObservation.Source.NODE_TIMEOUT);
    }

    @Unique
    private void huhutalk$observeStop(PathNavigation navigation, Operation<Void> original, NativePathObservation.Source source) {
        var scope = huhutalk$observation.begin(getPath());
        try {
            original.call(navigation);
            huhutalk$observation.completeStop(scope, getPath(), level.getGameTime(), source);
        } finally {
            huhutalk$observation.end(scope);
        }
    }

    @Override
    public NativePathObservation.Evidence<Path> huhutalk$currentPathObservation() {
        return huhutalk$observation.current(getPath(), level.getGameTime());
    }

    @Override
    public long huhutalk$pathWriteCount() {
        return huhutalk$observation.writes();
    }

    @Override
    public void huhutalk$clearDelayedRecomputation() {
        hasDelayedRecomputation = false;
    }
}
