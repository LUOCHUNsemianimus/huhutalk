package com.huhutalk.common.chat;

import com.huhutalk.common.voice.VoiceProtocol;

import java.util.List;
import java.util.Objects;

/** Shared limits for the independent player-to-player image wire protocol. */
public final class PlayerImageMessageProtocol {
    public static final int MAX_HISTORY = 40;
    public static final int MAX_CHUNK_BYTES = VoiceProtocol.MAX_CHUNK_BYTES;
    public static final int MAX_IMAGE_BYTES = 1_000_000;
    public static final int MAX_CHUNKS = (MAX_IMAGE_BYTES + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES;
    public static final int MAX_CAPTION_CHARS = VoiceProtocol.MAX_TEXT_CHARS;
    private PlayerImageMessageProtocol() {}

    public static void requireCaption(String caption) {
        Objects.requireNonNull(caption, "caption");
        if (caption.length() > MAX_CAPTION_CHARS) throw new IllegalArgumentException("Caption too long");
    }
    public static int chunkCount(int size) { requireSize(size); return (size + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES; }
    public static int chunkLength(int size, int index) {
        if (index < 0 || index >= chunkCount(size)) throw new IllegalArgumentException("Invalid chunk index");
        return Math.min(MAX_CHUNK_BYTES, size - index * MAX_CHUNK_BYTES);
    }

    public enum ErrorCode { INVALID_REQUEST, UNKNOWN_PLAYER, NO_PERMISSION, NOT_FOUND, CONFLICT, RATE_LIMITED, BUSY, IMAGE_INVALID, IMAGE_TOO_LARGE, INTERNAL }
    public enum UploadStage { BEGIN, CHUNK, COMMIT, CANCEL }

    public static void requireHash(String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid SHA-256");
    }
    public static void requireSize(int size) {
        if (size < 1 || size > MAX_IMAGE_BYTES) throw new IllegalArgumentException("Invalid image size");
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
    public static List<PlayerImageMessage> page(List<PlayerImageMessage> messages) {
        List<PlayerImageMessage> copy = List.copyOf(messages);
        if (copy.size() > MAX_HISTORY) throw new IllegalArgumentException("History page too large");
        long previous = 0;
        for (PlayerImageMessage message : copy) {
            requireCaption(message.caption());
            if (message.sequence() <= previous) throw new IllegalArgumentException("History must be strictly ascending");
            previous = message.sequence();
        }
        return copy;
    }
}
