package com.huhutalk.core.social;

import java.util.UUID;
import java.util.function.LongSupplier;

/** Room-local arbitration, confined to the server thread. */
final class GroupVideoSpeechFloor<P, C> {
    enum Phase { PREPARING, MODEL, TTS, PLAYBACK, DONE }

    static final class Round {
        UUID first;
        boolean second;
    }

    static final class Slot {
        final Round round;
        final UUID maid;
        private Phase phase = Phase.PREPARING;
        private long deadline;

        private Slot(Round round, UUID maid, long deadline) {
            this.round = round;
            this.maid = maid;
            this.deadline = deadline;
        }
    }

    private final LongSupplier clock;
    private Slot active;
    private Round round;
    private P waiting;
    private C continuation;

    GroupVideoSpeechFloor(LongSupplier clock) {
        this.clock = clock;
    }

    static boolean interruptsCurrent(long requestedGeneration, long generation, int sequence, int previous) {
        return requestedGeneration == generation && sequence > previous;
    }

    void offer(P prompt) {
        waiting = prompt;
        continuation = null;
    }

    boolean hasWaiting() { return waiting != null; }

    P takeWaiting() {
        if (active != null) return null;
        P prompt = waiting;
        waiting = null;
        return prompt;
    }

    C continuation() { return continuation; }
    void continuation(C candidate) { continuation = candidate; }
    Slot active() { return active; }

    Slot start(Round previous, UUID maid, long timeout) {
        if (active != null || (previous != null && previous != round)) return null;
        if (previous != null && (previous.second || maid.equals(previous.first))) return null;
        round = previous == null ? new Round() : previous;
        if (previous == null) round.first = maid;
        else round.second = true;
        active = new Slot(round, maid, clock.getAsLong() + timeout);
        return active;
    }

    boolean owns(Slot slot, Phase phase) {
        return slot != null && slot == active && slot.phase == phase && expired() == null;
    }

    boolean advance(Slot slot, Phase from, Phase to, long timeout) {
        if (!owns(slot, from)) return false;
        slot.phase = to;
        slot.deadline = clock.getAsLong() + timeout;
        return true;
    }

    Slot expired() {
        return active != null && clock.getAsLong() - active.deadline >= 0 ? active : null;
    }

    boolean finish(Slot slot) {
        if (slot == null || slot != active) return false;
        slot.phase = Phase.DONE;
        active = null;
        return true;
    }

    Slot invalidate() {
        Slot slot = active;
        finish(slot);
        waiting = null;
        continuation = null;
        round = null;
        return slot;
    }
}
