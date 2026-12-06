package com.huhutalk.core.social;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import static java.util.concurrent.TimeUnit.SECONDS;

final class GroupVideoIdleChat {
    private final LongSupplier clock;
    private final ArrayDeque<Long> attempts = new ArrayDeque<>();
    private final HashMap<UUID, Long> quiet = new HashMap<>();
    private long lastActivity;
    private boolean enabled;
    private long settingsRevision;
    private int frequency = 2;

    GroupVideoIdleChat(LongSupplier clock) {
        this.clock = clock;
        activity();
    }

    boolean enabled() { return enabled; }
    int frequency() { return frequency; }

    long settingsRevision() { return settingsRevision; }

    void settings(boolean enabled, int frequency) {
        if (frequency < 1 || frequency > 2) return;
        if (this.enabled != enabled || this.frequency != frequency) settingsRevision++;
        this.enabled = enabled;
        this.frequency = frequency;
    }

    void activity() { lastActivity = clock.getAsLong(); }

    boolean signal(UUID join, boolean idle) {
        long now = clock.getAsLong();
        Long previous = idle ? quiet.put(join, now) : quiet.remove(join);
        boolean activity = !idle || previous == null || now - previous >= SECONDS.toNanos(3);
        if (activity) lastActivity = now;
        return activity;
    }

    void leave(UUID join) {
        quiet.remove(join);
        activity();
    }

    boolean quiet(java.util.Collection<UUID> joined) {
        long now = clock.getAsLong();
        return !joined.isEmpty() && joined.stream().allMatch(join ->
                quiet.containsKey(join) && now - quiet.get(join) < SECONDS.toNanos(3));
    }

    boolean tryStart(Set<UUID> joined, int availableMaids, boolean busy) {
        return clock.getAsLong() - lastActivity >= SECONDS.toNanos(20)
                && tryScheduledStart(joined, availableMaids, busy);
    }

    boolean tryScheduledStart(Set<UUID> joined, int availableMaids, boolean busy) {
        long now = clock.getAsLong();
        while (!attempts.isEmpty() && now - attempts.getFirst() >= SECONDS.toNanos(60)) attempts.removeFirst();
        if (!enabled || busy || availableMaids < 2 || joined.isEmpty()
                || attempts.size() >= frequency || !quiet(joined)) return false;
        attempts.addLast(now);
        return true;
    }
}
