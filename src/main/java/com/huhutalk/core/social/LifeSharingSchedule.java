package com.huhutalk.core.social;

/** Stable per-reservation spacing, using the persisted real-time reservation clock. */
final class LifeSharingSchedule {
    private LifeSharingSchedule() {}

    static long interval(SocialPolicyStore.Activity activity, SocialPolicyStore.Scope scope, long previous) {
        int min = switch (activity) {
            case QUIET -> 90;
            case DAILY -> 45;
            case ACTIVE -> 15;
            case OFF -> 0;
        };
        int spread = activity == SocialPolicyStore.Activity.QUIET ? 31 : 16;
        long seed = 31L * scope.key().hashCode() + Long.hashCode(previous);
        return (min + Math.floorMod(seed, spread)) * 60_000L;
    }
}
