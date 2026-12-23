package com.huhutalk.core.social;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;

/** Ephemeral topic-only private delivery history. */
final class PrivateMemory {
    private static final long TTL = 24L * 60 * 60 * 1000;
    private static final int LIMIT = 256;
    record Key(SocialPolicyStore.Scope scope, SocialPolicyStore.OutingPermission permission,
               String persona, String provider, String model) {}
    private record Entry(String topic, long time) {}
    private final LinkedHashMap<Key, ArrayDeque<Entry>> entries = new LinkedHashMap<>(16, .75f, true);

    synchronized List<String> recent(Key key, long now) {
        var history = entries.get(key);
        if (history == null) return List.of();
        history.removeIf(e -> now < e.time() || now - e.time() >= TTL);
        if (history.isEmpty()) { entries.remove(key); return List.of(); }
        return history.stream().map(Entry::topic).toList();
    }

    synchronized void delivered(Key key, String topic, long now, boolean reset) {
        recent(key, now);
        if (reset) { entries.remove(key); return; }
        var history = entries.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        history.addLast(new Entry(topic == null ? "unknown" : topic, now));
        while (history.size() > 3) history.removeFirst();
        while (entries.size() > LIMIT) entries.remove(entries.keySet().iterator().next());
    }

    static String topic(MaidLifeFacts.Batch batch) {
        if (!MaidLifeStore.purelyPublic(batch) || !batch.photos().isEmpty() || MaidLifeDecision.privateFacts(batch)) return null;
        var hint = LifePostHint.from(batch, new MaidLifeDecision.Decision(MaidLifeDecision.Outlet.SPACE, null, null, null));
        return hint != null && hint.topic().contains("|") ? hint.topic() : null;
    }

    static boolean repeat(List<String> recent, String topic, int count) {
        return topic != null && recent.size() >= count
                && recent.subList(recent.size() - count, recent.size()).stream().allMatch(topic::equals);
    }
}
