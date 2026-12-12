package com.huhutalk.core.social;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Tracks one public piece and accepts at most one terminal per original join. */
final class GroupVideoPlayback {
    private final Map<UUID, UUID> pending;
    final int turn;
    final GroupVideoSpeechFloor.Slot slot;
    private boolean played;
    String caption;
    long sequence;

    GroupVideoPlayback(int turn, GroupVideoSpeechFloor.Slot slot, Map<UUID, UUID> audience) {
        this.turn = turn;
        this.slot = slot;
        pending = new HashMap<>(audience);
    }

    boolean terminal(UUID player, UUID join, int turn, boolean completed) {
        if (this.turn != turn || !pending.remove(player, join)) return false;
        played |= completed;
        return true;
    }

    boolean done() { return pending.isEmpty(); }

    boolean played() { return played; }
}
