package com.huhutalk.core.social;

import com.huhutalk.common.voice.VoiceActivityDetector;

final class GroupVideoRecognitionCapture {
    private final VoiceActivityDetector detector = new VoiceActivityDetector(8_000 / VoiceActivityDetector.FRAME_MILLIS);
    private long sequence = -1;
    private long generation = -1;
    private long consent = -1;
    private long lastFrame;
    long turn;
    boolean inFlight;

    byte[] accept(long next, long currentGeneration, long currentConsent, boolean enabled, byte[] frame, long now) {
        if (next <= sequence) return null;
        if (!enabled || generation != currentGeneration || consent != currentConsent
                || next != sequence + 1 || now - lastFrame >= 500_000_000L) reset();
        sequence = next;
        generation = currentGeneration;
        consent = currentConsent;
        lastFrame = now;
        if (!enabled) return null;
        var event = detector.accept(frame, 0, frame.length);
        if (event == VoiceActivityDetector.Event.STARTED) turn++;
        if (event != VoiceActivityDetector.Event.COMPLETED) return null;
        byte[] pcm = detector.audio();
        detector.cancel();
        return pcm;
    }

    void reset() {
        detector.cancel();
        turn++;
    }
}
