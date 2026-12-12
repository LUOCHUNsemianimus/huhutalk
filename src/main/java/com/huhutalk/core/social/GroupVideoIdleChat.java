package com.huhutalk.core.social;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

final class GroupVideoIdleChat {
    private static final long FRESH = Duration.ofSeconds(3).toNanos();
    private static final long SILENCE = Duration.ofSeconds(20).toNanos();
    private static final long MINUTE = Duration.ofMinutes(1).toNanos();

    private final LongSupplier clock;
    private final Map<UUID, Long> signals = new HashMap<>();
    private final ArrayDeque<Long> starts = new ArrayDeque<>();
    private long lastActivity;
    private boolean enabled;
    private int frequency = 2;

    GroupVideoIdleChat(LongSupplier clock) {
        this.clock = clock;
        activity();
    }

    boolean enabled() { return enabled; }
    int frequency() { return frequency; }

    boolean configure(boolean enabled, int frequency) {
        if (this.enabled == enabled && this.frequency == frequency) return false;
        this.enabled = enabled;
        this.frequency = frequency;
        signals.clear();
        activity();
        return true;
    }

    void activity() { lastActivity = clock.getAsLong(); }

    boolean signal(UUID join, boolean quiet) {
        long now = clock.getAsLong();
        if (!quiet) {
            signals.remove(join);
            activity();
            return false;
        }
        Long previous = signals.put(join, now);
        boolean continuous = previous != null && now - previous < FRESH;
        if (!continuous) lastActivity = now;
        return continuous;
    }

    boolean quiet(Collection<UUID> joins) {
        long now = clock.getAsLong();
        return enabled && !joins.isEmpty() && joins.stream().allMatch(join -> {
            Long sample = signals.get(join);
            return sample != null && now - sample < FRESH;
        });
    }

    boolean ready(Collection<UUID> joins) {
        long now = clock.getAsLong();
        while (!starts.isEmpty() && now - starts.element() >= MINUTE) starts.remove();
        return starts.size() < frequency && now - lastActivity >= SILENCE && quiet(joins);
    }

    boolean tryStart(Collection<UUID> joins, int availableMaids, boolean busy) {
        if (busy || availableMaids < 2 || !ready(joins)) return false;
        long now = clock.getAsLong();
        starts.add(now);
        lastActivity = now;
        return true;
    }
}
