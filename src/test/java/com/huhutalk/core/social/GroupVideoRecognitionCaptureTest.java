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
