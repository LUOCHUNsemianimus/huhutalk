package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;

/** Identity of one direct installation; brain WALK_TARGET installations are deliberately excluded. */
record AgentNativePathBinding(EntityMaid maid, ServerLevel level, PathNavigation navigation, Path path, long writes) {
    record Before(Path path, long writes) {}

    static Before before(PathNavigation navigation) {
        return navigation instanceof NativePathObservationAccess access
                ? new Before(navigation.getPath(), access.huhutalk$pathWriteCount()) : null;
    }

    static AgentNativePathBinding installed(EntityMaid maid, ServerLevel level, PathNavigation navigation,
                                             Path requested, Before before, boolean started) {
        if (before == null || !(navigation instanceof NativePathObservationAccess access)) return null;
        long after = access.huhutalk$pathWriteCount();
        return started && maid.level() == level && maid.getNavigation() == navigation
                && requested != null && navigation.getPath() == requested && before.path() != requested
                && after == before.writes() + 1
                ? new AgentNativePathBinding(maid, level, navigation, requested, after) : null;
    }

    boolean owns() {
        var current = before(navigation);
        return maid.level() == level && maid.getNavigation() == navigation && current != null
                && canClearInstallation(path, current.path(), writes, current.writes(), true);
    }

    void release() {
        if (maid.level() != level || maid.getNavigation() != navigation
                || !(navigation instanceof NativePathObservationAccess access)) return;
        var current = navigation.getPath();
        boolean sameDestination = path.getTarget().equals(navigation.getTargetPos());
        if (owns() || nativeChange() != null) {
            if (current != null) navigation.stop();
            if (sameDestination) access.huhutalk$clearDelayedRecomputation();
        }
    }

    NativePathObservation.Source nativeChange() {
        if (maid.level() != level || maid.getNavigation() != navigation
                || !(navigation instanceof NativePathObservationAccess access)) return null;
        var change = access.huhutalk$currentPathObservation();
        // Native recomputation may replace our path without another caller installing a path.
        boolean sameDestination = path.getTarget().equals(navigation.getTargetPos());
        return sameDestination && change != null && change.oldPath() == path
                && change.newPath() == navigation.getPath() && change.writesBefore() == writes
                && access.huhutalk$pathWriteCount() == writes
                        + (change.source() == NativePathObservation.Source.RECOMPUTE ? 0 : 1)
                ? change.source() : null;
    }

    enum Installation { OWNED, FAILED, EXTERNAL }

    static Installation classifyInstallation(Object beforePath, long beforeWrites, Object candidate,
                                             Object currentPath, long currentWrites, boolean started,
                                             boolean identityAndActivityClear) {
        if (!identityAndActivityClear || currentWrites < beforeWrites || currentWrites > beforeWrites + 1)
            return Installation.EXTERNAL;
        if (currentWrites == beforeWrites)
            return currentPath == beforePath && currentPath == null ? Installation.FAILED : Installation.EXTERNAL;
        if (currentPath != null && currentPath != candidate) return Installation.EXTERNAL;
        if (!started || currentPath == null || candidate == null || beforePath == candidate)
            return Installation.FAILED;
        return Installation.OWNED;
    }

    static boolean canClearInstallation(Object expectedPath, Object currentPath, long expectedWrites,
                                        long currentWrites, boolean identityAndActivityClear) {
        return identityAndActivityClear && expectedPath != null && expectedPath == currentPath
                && expectedWrites == currentWrites;
    }

    static boolean allowLegacyCaveClear(boolean currentGoal, AgentCaveRoute.Phase phase) {
        return currentGoal && phase != null && phase != AgentCaveRoute.Phase.RETURN_UNVERIFIED;
    }

    static boolean allowWalkTargetFallback(boolean currentGoal, AgentCaveRoute.Phase phase) {
        return !currentGoal || phase != AgentCaveRoute.Phase.RETURN_UNVERIFIED;
    }

    static boolean matches(Object boundMaid, Object maid, Object boundLevel, Object level,
                           Object boundNavigation, Object navigation, Object boundPath, Object actionPath,
                           Object currentPath, long writes, NativePathObservation.Evidence<?> evidence,
                           boolean currentAction, boolean clear) {
        return currentAction && clear && boundMaid == maid && boundLevel == level
                && boundNavigation == navigation && boundPath != null && boundPath == actionPath
                && evidence != null && evidence.oldPath() == boundPath
                && evidence.newPath() == currentPath && evidence.writesBefore() == writes;
    }
}
