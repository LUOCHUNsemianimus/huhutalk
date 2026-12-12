package com.huhutalk.core.social;

import org.junit.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupVideoPlaybackTest {
    @Test
    public void finishWaitsForEveryOriginalListenerEvenIfOneHasMutedAudio() {
        var player = UUID.randomUUID();
        var other = UUID.randomUUID();
        var join = UUID.randomUUID();
        var otherJoin = UUID.randomUUID();
        var floor = new GroupVideoSpeechFloor<Void, Void>(() -> 0);
        var playback = new GroupVideoPlayback(4, floor.start(null, UUID.randomUUID(), 100),
                Map.of(player, join, other, otherJoin));
        assertTrue(playback.terminal(player, join, 4, true));
        assertFalse(playback.done());
        assertFalse(playback.terminal(other, join, 4, true));
        assertTrue(playback.terminal(other, otherJoin, 4, false));
        assertTrue(playback.done());
        assertTrue(playback.played());
        assertFalse(playback.terminal(other, otherJoin, 4, true));
    }

    @Test
    public void terminalsRequireTheOriginalJoinAndTurn() {
        var player = UUID.randomUUID();
        var join = UUID.randomUUID();
        var other = UUID.randomUUID();
        var floor = new GroupVideoSpeechFloor<Void, Void>(() -> 0);
        var playback = new GroupVideoPlayback(3, floor.start(null, UUID.randomUUID(), 100),
                Map.of(player, join, other, join));
        assertFalse(playback.terminal(player, UUID.randomUUID(), 3, true));
        assertFalse(playback.terminal(player, join, 2, true));
        assertTrue(playback.terminal(player, join, 3, false));
        assertFalse(playback.terminal(player, join, 3, true));
        assertFalse(playback.played());
        assertFalse(playback.done());
        assertTrue(playback.terminal(other, join, 3, true));
        assertTrue(playback.done());
        assertTrue(playback.played());
    }
}
