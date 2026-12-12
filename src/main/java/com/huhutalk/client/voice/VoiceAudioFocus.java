package com.huhutalk.client.voice;

/** Client audio focus for connected calls and phone playback. */
public final class VoiceAudioFocus {

    private static volatile boolean callActive;
    private static volatile boolean playerCallActive;
    private static volatile boolean groupVideoActive;

    private VoiceAudioFocus() {
    }

    public static boolean isCallActive() {
        return callActive || playerCallActive || groupVideoActive;
    }

    static void setGroupVideoActive(boolean active) { groupVideoActive = active; }

    static void acquire() {
        callActive = true;
    }

    static void acquirePlayer() { playerCallActive = true; }

    static void releasePlayer() { playerCallActive = false; }

    static void release() {
        callActive = false;
    }
}
