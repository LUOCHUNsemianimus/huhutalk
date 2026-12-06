package com.huhutalk.core.social;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class GroupVideoPlayback {
    private final Map<UUID, UUID> pending;
    private boolean played;

    GroupVideoPlayback(Map<UUID, UUID> receivers) {
        pending = new HashMap<>(receivers);
    }

    void terminal(UUID player, UUID join, boolean played) {
        if (pending.remove(player, join)) this.played |= played;
    }

    boolean done(Map<UUID, UUID> joined) {
        pending.entrySet().removeIf(entry -> !entry.getValue().equals(joined.get(entry.getKey())));
        return pending.isEmpty();
    }

    boolean played() { return played; }
}
