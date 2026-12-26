package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceActivityDetector;
import org.junit.Test;
import static org.junit.Assert.*;

public class CallSpeechGateTest {
    private static byte[] speech() {
        byte[] frame = new byte[VoiceActivityDetector.FRAME_BYTES];
        for (int i = 0; i < frame.length; i += 2) { frame[i] = 0; frame[i + 1] = 32; }
        return frame;
    }

    @Test public void manualReleaseDiscardsShortInputAndCompletesSpeech() {
        var detector = new VoiceActivityDetector();
        detector.startManual();
        assertEquals(VoiceActivityDetector.Event.DISCARDED, detector.stopManual());
        detector.startManual();
        byte[] frame = speech();
        for (int i = 0; i < 13; i++) detector.accept(frame, 0, frame.length);
        assertEquals(VoiceActivityDetector.Event.COMPLETED, detector.stopManual());
        assertNotNull(detector.audio());
    }

    @Test public void automaticThresholdAndSilenceAreConfigurable() {
        var detector = new VoiceActivityDetector();
        detector.configure(-15, 200);
        byte[] frame = speech();
        for (int i = 1; i < frame.length; i += 2) frame[i] = 16;
        for (int i = 0; i < 8; i++) detector.accept(frame, 0, frame.length);
        assertFalse(detector.isTriggered());
        detector.configure(-38, 200);
        for (int i = 0; i < 18; i++) detector.accept(frame, 0, frame.length);
        assertTrue(detector.isTriggered());
        byte[] silence = new byte[frame.length];
        VoiceActivityDetector.Event event = VoiceActivityDetector.Event.NONE;
        for (int i = 0; i < 10; i++) event = detector.accept(silence, 0, silence.length);
        assertEquals(VoiceActivityDetector.Event.COMPLETED, event);
    }
}
