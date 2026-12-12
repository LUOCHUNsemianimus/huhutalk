package com.huhutalk.common.voice;

import java.util.Objects;
import java.util.UUID;

/** One audio frame or one JPEG frame fragment. Sequence increases per media stream;
 * fragments of the same video frame share a sequence. Ordering is enforced by the session. */
public record PlayerCallMediaFrame(UUID callId, UUID peer, Kind kind, long sequence,
                                   int fragmentIndex, int fragmentCount, byte[] data) {
    public static final int AUDIO_SAMPLE_RATE = 16_000;
    public static final int AUDIO_BITS_PER_SAMPLE = 16;
    public static final int AUDIO_CHANNELS = 1;
    public static final int AUDIO_FRAME_MILLIS = 20;
    public static final int AUDIO_FRAME_BYTES = 640;
    public static final int MAX_VIDEO_FRAGMENT_BYTES = VoiceProtocol.MAX_CHUNK_BYTES;
    public static final int MAX_VIDEO_FRAGMENTS = 4;
    public static final int MAX_VIDEO_FRAME_BYTES = MAX_VIDEO_FRAGMENT_BYTES * MAX_VIDEO_FRAGMENTS;

    /** AUDIO is signed 16-bit little-endian PCM; VIDEO is JPEG bytes. */
    public enum Kind { AUDIO, VIDEO }

    public PlayerCallMediaFrame {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(peer, "peer");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(data, "data");
        if (sequence < 0) throw new IllegalArgumentException("Negative media sequence");
        if (kind == Kind.AUDIO) {
            if (fragmentIndex != 0 || fragmentCount != 1 || data.length != AUDIO_FRAME_BYTES)
                throw new IllegalArgumentException("Invalid PCM frame");
        } else if (fragmentCount < 1 || fragmentCount > MAX_VIDEO_FRAGMENTS
                || fragmentIndex < 0 || fragmentIndex >= fragmentCount
                || data.length < 1 || data.length > MAX_VIDEO_FRAGMENT_BYTES) {
            throw new IllegalArgumentException("Invalid JPEG fragment");
        }
        data = data.clone();
    }

    @Override public byte[] data() { return data.clone(); }
}
