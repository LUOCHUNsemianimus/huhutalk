package com.huhutalk.phone.pages;

import java.util.List;
import java.util.TreeMap;

/** Client-side presentation of complete messages, keyed by their original sequence. */
final class GroupChatPlayback {
    private final TreeMap<Long, List<String>> segments = new TreeMap<>();
    private final long clockOrigin = System.nanoTime();
    private final long millisOrigin = System.currentTimeMillis();
    private long active;
    private final TreeMap<Long, Long> pendingUnits = new TreeMap<>();

    void queueUnit(long sequence, long revealAt) {
        pendingUnits.put(sequence, revealAt);
    }

    boolean visible(long sequence) {
        return !pendingUnits.containsKey(sequence);
    }

    long now() {
        return millisOrigin + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - clockOrigin);
    }

    record Timing(long sequence, List<Long> schedule) {}

    Timing timing() {
        return new Timing(active, schedule);
    }
    private List<Long> schedule = List.of();
    private int visible;

    void show(long sequence, List<String> parts, List<Long> timing) {
        if (parts.size() <= 1) return;
        segments.put(sequence, parts);
        if (!timing.isEmpty()) {
            active = sequence;
            schedule = timing;
            visible = 0;
        }
    }

    List<String> visibleParts(long sequence, String fullText) {
        var parts = segments.get(sequence);
        if (parts == null) return List.of(fullText);
        return sequence == active ? parts.subList(0, visible) : parts;
    }

    boolean complete(long sequence) {
        return sequence != active;
    }

    boolean active() {
        return active != 0 || !pendingUnits.isEmpty();
    }

    boolean advance(long now) {
        boolean changed = pendingUnits.values().removeIf(revealAt -> now >= revealAt);
        int before = visible;
        while (visible < schedule.size() && now >= schedule.get(visible)) visible++;
        if (before == visible) return changed;
        if (visible == schedule.size()) clearLegacy();
        return true;
    }

    boolean flush() {
        boolean changed = active();
        pendingUnits.clear();
        clearLegacy();
        return changed;
    }

    private void clearLegacy() {
        active = 0;
        schedule = List.of();
        visible = 0;
    }

    void clearThrough(long sequence) {
        if (active <= sequence) clearLegacy();
        pendingUnits.headMap(sequence, true).clear();
        segments.headMap(sequence, true).clear();
    }
}
