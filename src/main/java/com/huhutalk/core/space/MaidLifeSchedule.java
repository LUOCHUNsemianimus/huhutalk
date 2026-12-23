package com.huhutalk.core.space;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Server-thread schedule. Each slot is a fixed lead time before the normal checkpoint. */
final class MaidLifeSchedule {
    private static final int WINDOW = 20;
    private final List<LinkedHashSet<String>> slots = new ArrayList<>(WINDOW);

    MaidLifeSchedule() {
        for (int i = 0; i < WINDOW; i++) slots.add(new LinkedHashSet<>());
    }

    void add(String id) {
        var smallest = slots.getFirst();
        for (var slot : slots) {
            if (slot.contains(id)) return;
            if (slot.size() < smallest.size()) smallest = slot;
        }
        // Moving existing members would break MaidLifeStore's exact 200-tick continuity check.
        smallest.add(id);
    }

    void remove(String id) {
        for (var slot : slots) if (slot.remove(id)) return;
    }

    List<String> due(long now, long previous) {
        if (previous == now) return List.of();
        int lead = Math.floorMod(-now, MaidSourceActivity.POLL_TICKS);
        if (lead >= WINDOW) return List.of();
        // Explicit clock advances can skip part of this window. Include only
        // missed slots in this cycle, never replay historical cycles.
        if (previous < now - 1 && (previous != Long.MIN_VALUE || lead == 0)) {
            var batch = new ArrayList<String>();
            for (int i = lead; i < WINDOW && now - (i - lead) > previous; i++) batch.addAll(slots.get(i));
            return batch;
        }
        var slot = slots.get(lead);
        return slot.isEmpty() ? List.of() : List.copyOf(slot);
    }
}
