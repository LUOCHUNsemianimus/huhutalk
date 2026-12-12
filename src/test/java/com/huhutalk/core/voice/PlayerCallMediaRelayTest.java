package com.huhutalk.core.voice;

import com.huhutalk.common.voice.PlayerCallMediaFrame;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerCallMediaRelayTest {
    private static final UUID CALL = UUID.randomUUID(), PEER = UUID.randomUUID();
    private static PlayerCallMediaFrame audio(UUID call, long sequence) {
        return new PlayerCallMediaFrame(call, PEER, PlayerCallMediaFrame.Kind.AUDIO, sequence, 0, 1, new byte[640]);
    }
    private static PlayerCallMediaFrame video(long sequence, int index, int count, int size) {
        return new PlayerCallMediaFrame(CALL, PEER, PlayerCallMediaFrame.Kind.VIDEO, sequence, index, count, new byte[size]);
    }
    @Test public void orderingAndFragments() {
        var s = new PlayerCallMediaRelay.State();
        assertTrue(s.accept(audio(CALL, 2), 0));
        assertFalse(s.accept(audio(CALL, 2), 0));
        assertFalse(s.accept(audio(CALL, 1), 0));
        assertFalse(s.accept(video(1, 1, 2, 1), 0));
        assertTrue(s.accept(video(1, 0, 2, 1), 0));
        assertFalse(s.accept(video(1, 1, 3, 1), 0));
        assertTrue(s.accept(video(1, 1, 2, 1), 0));
        assertFalse(s.accept(video(1, 1, 2, 1), 0));
        assertTrue(s.accept(video(2, 0, 1, 1), 0));
        assertFalse(s.accept(video(1, 0, 2, 1), 0));
        assertTrue(s.accept(audio(UUID.randomUUID(), 0), 0));
    }
    @Test public void slidingLimitsSurviveCallChanges() {
        var s = new PlayerCallMediaRelay.State();
        for (int i = 0; i < 60; i++) assertTrue(s.accept(audio(CALL, i), 10));
        UUID next = UUID.randomUUID();
        assertFalse(s.accept(audio(next, 0), 10));
        assertTrue(s.accept(audio(next, 0), PlayerCallMediaRelay.SECOND + 10));
        var v = new PlayerCallMediaRelay.State();
        for (int i = 0; i < PlayerCallMediaRelay.VIDEO_FRAMES_PER_SECOND; i++) assertTrue(v.accept(video(i, 0, 1, 1), 10));
        assertFalse(v.accept(video(PlayerCallMediaRelay.VIDEO_FRAMES_PER_SECOND, 0, 1, 1), 10));
        assertTrue(v.accept(video(PlayerCallMediaRelay.VIDEO_FRAMES_PER_SECOND, 0, 1, 1), PlayerCallMediaRelay.SECOND + 10));
    }
    @Test public void videoByteLimitCountsFragments() {
        var s = new PlayerCallMediaRelay.State();
        int max = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES;
        int fragmentsPerFrame = PlayerCallMediaFrame.MAX_VIDEO_FRAGMENTS;
        for (int i = 0; i < 60; i++) {
            for (int j = 0; j < fragmentsPerFrame; j++) assertTrue(s.accept(video(i, j, fragmentsPerFrame, max), 0));
        }
        int remaining = PlayerCallMediaRelay.VIDEO_BYTES_PER_SECOND - 60 * PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES;
        int sequence = 60;
        while (remaining > 0) {
            int count = Math.min(fragmentsPerFrame, (remaining + max - 1) / max);
            for (int j = 0; j < count; j++) {
                int size = Math.min(max, remaining);
                assertTrue(s.accept(video(sequence, j, count, size), 0));
                remaining -= size;
            }
            sequence++;
        }
        assertFalse(s.accept(video(sequence, 0, 1, 1), 0));
        assertTrue(s.accept(video(sequence, 0, 1, 1), PlayerCallMediaRelay.SECOND));
    }
}
