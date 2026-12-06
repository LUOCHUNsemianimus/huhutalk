package com.huhutalk.core.space;

import java.util.Map;

final class SpaceInteractionSchedule {
    static <K, V> Map.Entry<K, V> removeDue(Map<K, V> queue, long now, java.util.function.ToLongFunction<V> due) {
        var iterator = queue.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (due.applyAsLong(entry.getValue()) <= now) {
                var result = Map.entry(entry.getKey(), entry.getValue());
                iterator.remove();
                return result;
            }
        }
        return null;
    }

}
