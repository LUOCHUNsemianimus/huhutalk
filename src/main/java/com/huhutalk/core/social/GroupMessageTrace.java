package com.huhutalk.core.social;

import com.huhutalk.network.GroupTracePayloads;
import com.huhutalk.network.GroupTracePayloads.Row;
import com.huhutalk.network.GroupTracePayloads.State;
import java.time.Duration;
import java.util.*;

/** Server thread only. Detached attempts can't restore expired or invalidated history. */
final class GroupMessageTrace {
    private static final long TTL = Duration.ofMinutes(10).toNanos();
    private record Key(UUID group, UUID player) {}
    private final LinkedHashMap<Key,Deque<Attempt>> recent = new LinkedHashMap<>();

    static final class Attempt {
        private final long sequence, time, started;
        private State state = State.UNCONFIRMED;

        Attempt(long sequence, long time, long started) {
            this.sequence = sequence;
            this.time = time;
            this.started = started;
        }

        void mark(State next) {
            // Several candidates may run. A public success always wins over partial failures.
            if (next == State.PUBLISHED || state == State.UNCONFIRMED || state == State.QUEUED)
                state = next;
        }

        Row snapshot(long now) {
            boolean pending = state == State.QUEUED;
            return new Row(sequence,time,pending && now-started >= Duration.ofSeconds(90).toNanos()
                    ? State.UNCONFIRMED : state);
        }
    }

    Attempt begin(UUID group, UUID player, long sequence, long time, long now) {
        var key = new Key(group, player);
        var rows = recent.remove(key);
        if (rows == null) rows = new ArrayDeque<>();
        var attempt = new Attempt(sequence,time,now);
        rows.addFirst(attempt);
        if (rows.size() > GroupTracePayloads.LIMIT) rows.removeLast();
        recent.put(key,rows);
        if (recent.size() > 256) {
            var oldest = recent.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        return attempt;
    }

    void mark(UUID group, UUID player, long sequence, State state) {
        var rows = recent.get(new Key(group, player));
        if (rows == null) return;
        for (var row : rows) {
            if (row.sequence == sequence) {
                row.mark(state);
                return;
            }
        }
    }

    List<Row> read(UUID group, UUID player, long now) {
        var rows = recent.get(new Key(group,player));
        return rows == null ? List.of() : rows.stream().filter(a -> now-a.started < TTL)
                .map(a -> a.snapshot(now)).toList();
    }

    void forget(UUID group) { recent.keySet().removeIf(k -> k.group().equals(group)); }
    void expire(long now) {
        recent.values().removeIf(rows -> {
            while (!rows.isEmpty() && now-rows.getLast().started >= TTL) rows.removeLast();
            return rows.isEmpty();
        });
    }
}
