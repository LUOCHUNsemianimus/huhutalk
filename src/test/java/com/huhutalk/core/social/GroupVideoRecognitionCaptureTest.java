package com.huhutalk.core.social;

import com.huhutalk.common.voice.VoiceActivityDetector;
import java.util.Arrays;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupVideoRecognitionCaptureTest {
    private static final byte[] VOICE = new byte[VoiceActivityDetector.FRAME_BYTES];
    private static final byte[] QUIET = new byte[VoiceActivityDetector.FRAME_BYTES];

    static {
        Arrays.fill(VOICE, (byte) 0x30);
    }

    private final GroupVideoRecognitionCapture capture = new GroupVideoRecognitionCapture();
    private long sequence;

    private byte[] feed(int frames, long generation, long consent, boolean enabled, byte[] audio) {
        byte[] result = null;
        for (int i = 0; i < frames; i++) {
            sequence++;
            result = capture.accept(sequence, generation, consent, enabled, audio, sequence * 20_000_000L);
        }
        return result;
    }

    @Test
    public void clientVideoSpeechSharesIdentityAndVersionChecksWithManualText() {
        var connection = new Object();
        var call = java.util.UUID.randomUUID();
        var join = java.util.UUID.randomUUID();
        var ingress = new GroupVideoService.TranscriptIngress(connection, call, join);
        var first = new com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2(call, join, 4, 1, "one", 0);
        var second = new com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2(call, join, 4, 2, "two", 0);
        assertFalse(ingress.accept(new Object(), 4, first, 1, true));
        assertFalse(ingress.accept(connection, 5, first, 1, true));
        assertTrue(ingress.accept(connection, 4, first, 1, true));
        assertFalse(ingress.accept(connection, 4, first, 500_000_001L, true));
        assertTrue(ingress.accept(connection, 4, second, 500_000_001L, true));
        var replacement = new GroupVideoService.TranscriptIngress(connection, call, java.util.UUID.randomUUID());
        assertFalse(replacement.accept(connection, 4, second, 1_000_000_001L, true));
    }

    @Test
    public void completedUtteranceUsesRealPcmAndNewSpeechInvalidatesPreviousTurn() {
        assertNull(feed(13, 1, 1, true, VOICE));
        byte[] pcm = feed(30, 1, 1, true, QUIET);
        assertNotNull(pcm);
        assertEquals(43 * VoiceActivityDetector.FRAME_BYTES, pcm.length);
        assertArrayEquals(VOICE, Arrays.copyOf(pcm, VOICE.length));
        long previous = capture.turn;
        assertNull(feed(5, 1, 1, true, VOICE));
        assertTrue(capture.turn > previous);
    }

    @Test
    public void disabledInterruptedAndReplayedFramesCannotCompleteAnUtterance() {
        assertNull(feed(40, 1, 0, false, VOICE));
        assertNull(feed(30, 1, 1, true, QUIET));
        assertNull(feed(13, 1, 1, true, VOICE));
        long previous = capture.turn;
        assertNull(feed(30, 2, 1, true, QUIET));
        assertTrue(capture.turn > previous);
        for (int i = 0; i < 40; i++) {
            assertNull(capture.accept(sequence, 2, 1, true, VOICE, 9_000_000_000L + i));
        }
        assertNull(feed(30, 2, 1, true, QUIET));
        assertNull(feed(13, 2, 1, true, VOICE));
        assertNull(feed(30, 2, 2, false, QUIET));
    }

    @Test
    public void sustainedSpeechIsBoundedToEightSeconds() {
        byte[] pcm = feed(400, 1, 1, true, VOICE);
        assertNotNull(pcm);
        assertEquals(256_000, pcm.length);
    }
}
