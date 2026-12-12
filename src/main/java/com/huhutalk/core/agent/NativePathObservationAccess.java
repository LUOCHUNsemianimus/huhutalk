package com.huhutalk.core.agent;

import net.minecraft.world.level.pathfinder.Path;
import javax.annotation.Nullable;

public interface NativePathObservationAccess {
    @Nullable NativePathObservation.Evidence<Path> huhutalk$currentPathObservation();
    long huhutalk$pathWriteCount();

    /** Drops a deferred native recomputation after the caller has verified path ownership. */
    void huhutalk$clearDelayedRecomputation();
}
