package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：通话 VAD 的静音、pre-roll、尾静音、18s 上限与取消。 */
public class VoiceActivityDetectorTest {

    @Test
    public void silenceNeverProducesAudio() {
        VoiceActivityDetector detector = new VoiceActivityDetector();
        for (int i = 0; i < 100; i++) {
            assertEquals(VoiceActivityDetector.Event.NONE,
                    detector.accept(frame(0), 0, VoiceActivityDetector.FRAME_BYTES));
        }
        assertNull(detector.audio());
    }

    @Test
    public void shortNoiseIsDiscarded() {
        VoiceActivityDetector detector = new VoiceActivityDetector();
        assertEquals(VoiceActivityDetector.Event.STARTED, feed(detector, 5, 10_000));
        assertEquals(VoiceActivityDetector.Event.DISCARDED, feed(detector, 30, 0));
        assertNull(detector.audio());
    }

    @Test
    public void speechKeepsPreRollAndTrailingSilence() {
        VoiceActivityDetector detector = new VoiceActivityDetector();
        feed(detector, 10, 0);
        feed(detector, 20, 10_000);
        assertEquals(VoiceActivityDetector.Event.COMPLETED, feed(detector, 30, 0));
        byte[] audio = detector.audio();
        // pre-roll 10 帧（5 静音 + 触发用的 5 语音）+ 后续 15 语音 + 30 尾静音。
        assertEquals(55 * VoiceActivityDetector.FRAME_BYTES, audio.length);
        assertEquals(0, sampleAt(audio, 0));
        assertEquals(0, sampleAt(audio, 30 * VoiceActivityDetector.FRAME_BYTES));
        for (int i = 0; i < 30; i++) {
            int frameStart = (55 - 30 + i) * VoiceActivityDetector.FRAME_BYTES;
            assertEquals(0, sampleAt(audio, frameStart));
        }
    }

    @Test
    public void hardStopsAtEighteenSeconds() {
        VoiceActivityDetector detector = new VoiceActivityDetector();
        VoiceActivityDetector.Event event = VoiceActivityDetector.Event.NONE;
        int frames = 0;
        while (event != VoiceActivityDetector.Event.COMPLETED
                && frames < VoiceActivityDetector.MAX_FRAMES + 20) {
            event = detector.accept(frame(10_000), 0, VoiceActivityDetector.FRAME_BYTES);
            frames++;
        }
        assertEquals(VoiceActivityDetector.Event.COMPLETED, event);
        assertEquals(VoiceActivityDetector.MAX_FRAMES * VoiceActivityDetector.FRAME_BYTES,
                detector.audio().length);
    }

    @Test
    public void cancelDropsBufferedSpeech() {
        VoiceActivityDetector detector = new VoiceActivityDetector();
        feed(detector, 20, 10_000);
        detector.cancel();
        assertNull(detector.audio());
        assertEquals(VoiceActivityDetector.Event.NONE, feed(detector, 30, 0));
        assertNull(detector.audio());
    }

    @Test
    public void partialInputIsAggregatedIntoFrames() {
        VoiceActivityDetector detector = new VoiceActivityDetector();
        byte[] frame = frame(10_000);
        for (int f = 0; f < VoiceActivityDetector.SPEECH_TRIGGER_FRAMES; f++) {
            for (int i = 0; i < frame.length; i += 64) {
                detector.accept(frame, i, 64);
            }
        }
        assertTrue(detector.isTriggered());
    }

    @Test
    public void configurableThresholdFiltersNoiseAndKeepsShortPauses() {
        var detector = new VoiceActivityDetector();
        detector.configure(-20, 800);
        assertEquals(VoiceActivityDetector.Event.NONE, feed(detector, 20, 1000));
        assertEquals(VoiceActivityDetector.Event.STARTED, feed(detector, 5, 8000));
        assertEquals(VoiceActivityDetector.Event.NONE, feed(detector, 20, 8000));
        assertEquals(VoiceActivityDetector.Event.NONE, feed(detector, 35, 0));
        assertEquals(VoiceActivityDetector.Event.NONE, feed(detector, 3, 8000));
        assertEquals(VoiceActivityDetector.Event.COMPLETED, feed(detector, 40, 0));
    }

    @Test
    public void pushToTalkKeepsSilenceUntilReleaseAndRejectsBriefNoise() {
        var detector = new VoiceActivityDetector();
        detector.startManual();
        feed(detector, 20, 10000);
        assertEquals(VoiceActivityDetector.Event.NONE, feed(detector, 50, 0));
        assertEquals(VoiceActivityDetector.Event.COMPLETED, detector.stopManual());
        assertEquals(70 * VoiceActivityDetector.FRAME_BYTES, detector.audio().length);
        detector.startManual();
        feed(detector, 3, 10000);
        assertEquals(VoiceActivityDetector.Event.DISCARDED, detector.stopManual());
        assertNull(detector.audio());
    }

    private static VoiceActivityDetector.Event feed(VoiceActivityDetector detector, int count,
                                                    int amplitude) {
        VoiceActivityDetector.Event result = VoiceActivityDetector.Event.NONE;
        for (int i = 0; i < count; i++) {
            result = detector.accept(frame(amplitude), 0, VoiceActivityDetector.FRAME_BYTES);
        }
        return result;
    }

    private static int sampleAt(byte[] pcm, int offset) {
        return (short) ((pcm[offset + 1] & 0xFF) << 8 | (pcm[offset] & 0xFF));
    }

    private static byte[] frame(int amplitude) {
        byte[] frame = new byte[VoiceActivityDetector.FRAME_BYTES];
        for (int i = 0; i < frame.length; i += 2) {
            frame[i] = (byte) (amplitude & 0xFF);
            frame[i + 1] = (byte) ((amplitude >> 8) & 0xFF);
        }
        return frame;
    }
}
