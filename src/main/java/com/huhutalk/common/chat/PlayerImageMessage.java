package com.huhutalk.common.chat;

import java.util.Objects;
import java.util.UUID;

/** Server-assigned metadata; image content is addressed by message ID. */
public record PlayerImageMessage(UUID messageId, long sequence, UUID sender, long createdAtMillis,
                                 int byteSize, String contentHash, String caption, Kind kind) {
    public enum Kind { IMAGE, STICKER }

    public PlayerImageMessage(UUID messageId, long sequence, UUID sender, long createdAtMillis,
                              int byteSize, String contentHash, String caption) {
        this(messageId, sequence, sender, createdAtMillis, byteSize, contentHash, caption, Kind.IMAGE);
    }
    public PlayerImageMessage {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(contentHash, "contentHash");
        Objects.requireNonNull(caption, "caption");
        Objects.requireNonNull(kind, "kind");
        if (sequence < 1 || createdAtMillis < 0 || byteSize < 1 || byteSize > 1_000_000
                || !contentHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid player image message");
    }
}
