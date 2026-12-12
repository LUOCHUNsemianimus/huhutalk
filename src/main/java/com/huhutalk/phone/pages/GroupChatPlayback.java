package com.huhutalk.phone.pages;

import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** Reveal deadlines for the ordered messages of one group page. */
final class GroupChatPlayback {
    private final TreeMap<Long, Long> deadlines = new TreeMap<>();
    private long lastQueued;
    private final java.util.List<Long> pendingNotice = new java.util.ArrayList<>();
    private final TreeMap<Long, Long> notices = new TreeMap<>();

    void startBatch() {
        pendingNotice.clear();
    }

    void addToBatch(long sequence) {
        pendingNotice.add(sequence);
    }

    void authorizeBatch() {
        if (pendingNotice.isEmpty()) return;
        long batch = pendingNotice.get(0);
        for (long sequence : pendingNotice) notices.put(sequence, batch);
        pendingNotice.clear();
    }

    boolean revealNotice(long sequence) {
        if (waiting(sequence)) return false;
        Long batch = notices.get(sequence);
        if (batch == null) return false;
        notices.values().removeIf(batch::equals);
        return true;
    }

    void discardNotices() {
        pendingNotice.clear();
        notices.clear();
    }

    long now() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    void enqueue(long sequence, String text, long now, long charMillis, long maxMillis) {
        if (sequence <= lastQueued) return;
        long start = deadlines.isEmpty() ? now : Math.max(now, deadlines.lastEntry().getValue());
        deadlines.put(sequence, start + Math.min(text.length() * charMillis, maxMillis));
        lastQueued = sequence;
    }

    long nextSequence() {
        return deadlines.isEmpty() ? 0 : deadlines.firstKey();
    }

    boolean waiting(long sequence) {
        return deadlines.containsKey(sequence);
    }

    boolean advance(long now) {
        boolean changed = false;
        while (!deadlines.isEmpty() && deadlines.firstEntry().getValue() <= now) {
            deadlines.pollFirstEntry();
            changed = true;
        }
        return changed;
    }

    boolean flush() {
        boolean changed = !deadlines.isEmpty();
        deadlines.clear();
        return changed;
    }

    void clearThrough(long sequence) {
        deadlines.headMap(sequence, true).clear();
        notices.headMap(sequence, true).clear();
        pendingNotice.removeIf(value -> value <= sequence);
        lastQueued = Math.max(sequence, lastQueued);
    }
}
