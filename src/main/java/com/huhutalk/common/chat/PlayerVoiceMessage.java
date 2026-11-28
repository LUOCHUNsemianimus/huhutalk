package com.huhutalk.common.chat;

import java.util.Objects;
import java.util.UUID;

/** Server-assigned metadata; audio is addressed only by message ID. */
public record PlayerVoiceMessage(UUID messageId, long sequence, UUID sender, long timestampMillis,
                                 int byteSize, long durationMillis, String contentHash) {
    public PlayerVoiceMessage {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(contentHash, "contentHash");
        if (sequence < 1 || timestampMillis < 0 || byteSize < 1 || byteSize > 2 * 1024 * 1024
                || durationMillis < 1 || durationMillis > 20_000 || !contentHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid player voice message");
    }
}
