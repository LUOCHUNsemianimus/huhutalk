package com.huhutalk.core.social;

import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupVideoPlaybackTest {
    @Test public void failureDuplicateAndRejoinCannotProvePlayback() {
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        UUID firstJoin = UUID.randomUUID(), secondJoin = UUID.randomUUID();
        var joined = Map.of(first, firstJoin, second, secondJoin);
        var playback = new GroupVideoPlayback(joined);
        playback.terminal(first, firstJoin, false);
        playback.terminal(first, firstJoin, true);
        playback.terminal(second, firstJoin, true);
        assertFalse(playback.done(joined));
        assertTrue(playback.done(Map.of(first, firstJoin, second, UUID.randomUUID())));
        assertFalse(playback.played());
    }

    @Test public void oneConfirmedListenerSuppliesProof() {
        UUID player = UUID.randomUUID(), join = UUID.randomUUID();
        var playback = new GroupVideoPlayback(Map.of(player, join));
        playback.terminal(player, join, true);
        assertTrue(playback.done(Map.of(player, join)));
        assertTrue(playback.played());
    }
}
