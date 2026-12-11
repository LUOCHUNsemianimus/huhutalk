package com.huhutalk.phone.pages;

import java.util.List;
import java.util.TreeMap;

/** Client-side presentation of complete messages, keyed by their original sequence. */
final class GroupChatPlayback {
    private final TreeMap<Long, List<String>> segments = new TreeMap<>();
    private final long clockOrigin = System.nanoTime();
    private final long millisOrigin = System.currentTimeMillis();
    private final TreeMap<Long, Reveal> pending = new TreeMap<>();

    private record Reveal(List<Long> schedule, boolean unit, int visible) {}

    void queueUnit(long sequence, String text, long now) {
        pending.put(sequence, new Reveal(ChatPage.typingSchedule(List.of(text), tail(now)), true, 0));
    }

    boolean visible(long sequence) {
        var reveal = pending.get(sequence);
        return reveal == null || !reveal.unit();
    }

    long now() {
        return millisOrigin + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - clockOrigin);
    }

    record Timing(long sequence, List<Long> schedule) {}

    Timing timing() {
        var last = pending.lastEntry();
        return last == null || last.getValue().unit()
                ? new Timing(0, List.of()) : new Timing(last.getKey(), last.getValue().schedule());
    }

    long nextSequence() {
        return pending.isEmpty() ? 0 : pending.firstKey();
    }

    private long tail(long now) {
        var last = pending.lastEntry();
        return last == null ? now : Math.max(now, last.getValue().schedule().getLast());
    }

    void queueSegments(long sequence, List<String> parts, long now) {
        if (parts.size() <= 1) return;
        show(sequence, parts, ChatPage.typingSchedule(parts, tail(now)));
    }

    void show(long sequence, List<String> parts, List<Long> timing) {
        if (parts.size() <= 1) return;
        segments.put(sequence, parts);
        if (!timing.isEmpty()) pending.put(sequence, new Reveal(timing, false, 0));
    }

    List<String> visibleParts(long sequence, String fullText) {
        var parts = segments.get(sequence);
        if (parts == null) return List.of(fullText);
        var reveal = pending.get(sequence);
        return reveal == null ? parts : parts.subList(0, reveal.visible());
    }

    boolean revealed(long sequence) {
        var reveal = pending.get(sequence);
        return reveal == null || !reveal.unit() && reveal.visible() > 0;
    }

    boolean complete(long sequence) {
        return !pending.containsKey(sequence);
    }

    boolean active() {
        return !pending.isEmpty();
    }

    boolean advance(long now) {
        boolean changed = false;
        while (!pending.isEmpty()) {
            var first = pending.firstEntry();
            var reveal = first.getValue();
            int visible = reveal.visible();
            while (visible < reveal.schedule().size() && now >= reveal.schedule().get(visible)) visible++;
            if (visible == reveal.visible()) break;
            changed = true;
            if (visible == reveal.schedule().size()) {
                pending.pollFirstEntry();
            } else {
                pending.put(first.getKey(), new Reveal(reveal.schedule(), reveal.unit(), visible));
                break;
            }
        }
        return changed;
    }

    boolean flush() {
        boolean changed = active();
        pending.clear();
        return changed;
    }

    void clearThrough(long sequence) {
        pending.headMap(sequence, true).clear();
        segments.headMap(sequence, true).clear();
    }
}
