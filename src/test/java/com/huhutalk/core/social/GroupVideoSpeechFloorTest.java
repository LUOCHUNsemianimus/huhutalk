package com.huhutalk.core.social;

import static com.huhutalk.core.social.GroupVideoSpeechFloor.Phase.*;
import static org.junit.Assert.*;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class GroupVideoSpeechFloorTest {
    private final AtomicLong time = new AtomicLong();
    private final GroupVideoSpeechFloor<String, String> floor = new GroupVideoSpeechFloor<>(time::get);
    private final UUID maid = UUID.randomUUID();

    @Test
    public void memberActivityClearsOnQuietExpiryAndGenerationChange() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        floor.signal(first, true);
        floor.signal(second, true);
        floor.signal(first, false);
        assertTrue(floor.hasPlayerActivity());
        time.addAndGet(1_500_000_000L);
        assertFalse(floor.hasPlayerActivity());
        floor.signal(first, true);
        floor.invalidate();
        assertFalse(floor.hasPlayerActivity());
    }

    @Test
    public void onlyCurrentGenerationAndFreshSequenceMayInterrupt() {
        assertFalse(GroupVideoSpeechFloor.interruptsCurrent(7, 8, 2, 1));
        assertFalse(GroupVideoSpeechFloor.interruptsCurrent(8, 8, 2, 2));
        assertFalse(GroupVideoSpeechFloor.interruptsCurrent(9, 8, 3, 2));
        assertTrue(GroupVideoSpeechFloor.interruptsCurrent(8, 8, 3, 2));
    }

    @Test
    public void cancelingPlaybackKeepsOtherPlayersSpeechActive() {
        var slot = floor.start(null, maid, 10);
        assertTrue(floor.advance(slot, PREPARING, MODEL, 10));
        assertTrue(floor.advance(slot, MODEL, TTS, 10));
        assertTrue(floor.advance(slot, TTS, PLAYBACK, 10));
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        floor.signal(first, true);
        long generation = floor.generation();
        assertSame(slot, floor.cancelSpeech());
        assertEquals(generation + 1, floor.generation());
        floor.signal(second, true);
        floor.signal(second, false);
        assertTrue(floor.hasPlayerActivity());
        floor.signal(first, false);
        assertFalse(floor.hasPlayerActivity());
    }

    @Test
    public void roundAllowsExactlyOneDifferentSuccessor() {
        var first = floor.start(null, maid, 10);
        assertTrue(floor.finish(first));
        assertNull(floor.start(first.round, maid, 10));
        var second = floor.start(first.round, UUID.randomUUID(), 10);
        assertNotNull(second);
        assertTrue(floor.finish(second));
        assertNull(floor.start(first.round, UUID.randomUUID(), 10));
    }

    @Test
    public void duplicateCompletionCannotReleaseSuccessor() {
        var first = floor.start(null, maid, 10);
        assertTrue(floor.advance(first, PREPARING, MODEL, 10));
        assertTrue(floor.advance(first, MODEL, TTS, 10));
        assertFalse(floor.owns(first, MODEL));
        assertTrue(floor.advance(first, TTS, PLAYBACK, 10));
        assertTrue(floor.finish(first));
        var next = floor.start(first.round, UUID.randomUUID(), 10);
        assertSame(first.round, next.round);
        assertNotEquals(first.maid, next.maid);
        assertFalse(floor.finish(first));
        assertFalse(floor.owns(first, PLAYBACK));
        assertTrue(floor.owns(next, PREPARING));
    }

    @Test
    public void expirationRejectsCallbacksBeforeMaintenanceReleasesSlot() {
        var first = floor.start(null, maid, 10);
        time.set(2);
        assertTrue(floor.advance(first, PREPARING, MODEL, 10));
        time.set(11);
        assertNull(floor.expired());
        floor.offer("newer input");
        assertNull(floor.takeWaiting());
        time.set(12);
        assertFalse(floor.owns(first, MODEL));
        assertFalse(floor.advance(first, MODEL, TTS, 10));
        assertSame(first, floor.expired());
        assertTrue(floor.finish(floor.expired()));
        assertEquals("newer input", floor.takeWaiting());
        var next = floor.start(null, maid, 10);
        assertFalse(floor.finish(first));
        assertTrue(floor.owns(next, PREPARING));
    }

    @Test
    public void roomInvalidationClearsSlotPendingWorkAndRound() {
        var slot = floor.start(null, maid, 10);
        floor.offer("player");
        floor.continuation("candidate");
        assertSame(slot, floor.invalidate());
        assertNull(floor.invalidate());
        assertNull(floor.takeWaiting());
        assertNull(floor.continuation());
        assertNull(floor.start(slot.round, maid, 10));
        assertFalse(floor.owns(slot, PREPARING));
    }

    @Test
    public void roomStateAndCredentialsAreIndependent() {
        var other = new GroupVideoSpeechFloor<String, String>(time::get);
        var first = floor.start(null, maid, 10);
        var second = other.start(null, maid, 10);
        assertFalse(other.owns(first, PREPARING));
        assertFalse(other.finish(first));
        floor.invalidate();
        assertTrue(other.owns(second, PREPARING));
    }

    @Test
    public void latestPlayerInputSupersedesCandidateAndPreviousInput() {
        floor.continuation("report supplement");
        floor.offer("first");
        floor.offer("latest");
        assertNull(floor.continuation());
        assertEquals("latest", floor.takeWaiting());
        assertNull(floor.takeWaiting());
    }
}
