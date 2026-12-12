package com.huhutalk.common.voice;

import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.core.voice.VoiceAudioInfo;
import java.util.List;
import java.util.Objects;

/** Shared limits for the independent player-to-player voice wire protocol. */
public final class PlayerVoiceMessageProtocol {
    public static final int MAX_HISTORY = 40;
    public static final int MAX_CHUNK_BYTES = VoiceProtocol.MAX_CHUNK_BYTES;
    public static final int MAX_CHUNKS = VoiceProtocol.MAX_CHUNKS;
    public static final int MAX_AUDIO_BYTES = VoiceAudioInfo.MAX_AUDIO_BYTES;
    private PlayerVoiceMessageProtocol() {}

    public enum ErrorCode { INVALID_REQUEST, UNKNOWN_PLAYER, NO_PERMISSION, NOT_FOUND, CONFLICT, RATE_LIMITED, BUSY, AUDIO_INVALID, AUDIO_TOO_LARGE, INTERNAL }
    public enum UploadStage { BEGIN, CHUNK, COMMIT, CANCEL }

    public static void requireHash(String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid SHA-256");
    }
    public static void requireSize(int size) {
        if (size < 1 || size > MAX_AUDIO_BYTES) throw new IllegalArgumentException("Invalid audio size");
    }
    public static byte[] copyChunk(byte[] data) {
        Objects.requireNonNull(data, "data");
        if (data.length < 1 || data.length > MAX_CHUNK_BYTES) throw new IllegalArgumentException("Invalid chunk size");
        return data.clone();
    }
    public static void requireIndex(int index) {
        if (index < 0 || index >= MAX_CHUNKS) throw new IllegalArgumentException("Invalid chunk index");
    }
    /** Pages are ascending, exclusive of the requested cursor; the last sequence is the next cursor. */
    public static List<PlayerVoiceMessage> page(List<PlayerVoiceMessage> messages) {
        List<PlayerVoiceMessage> copy = List.copyOf(messages);
        if (copy.size() > MAX_HISTORY) throw new IllegalArgumentException("History page too large");
        long previous = 0;
        for (PlayerVoiceMessage message : copy) {
            if (message.sequence() <= previous) throw new IllegalArgumentException("History must be strictly ascending");
            previous = message.sequence();
        }
        return copy;
    }
}
