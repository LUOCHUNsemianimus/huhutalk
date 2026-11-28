package com.huhutalk.common.chat;

import java.util.Objects;
import java.util.UUID;

/** Immutable server-assigned player message. */
public record PlayerTextMessage(UUID messageId, long sequence, UUID sender, String text, long timestampMillis) {
    public PlayerTextMessage {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(text, "text");
        if (sequence < 1 || text.isBlank() || text.length() > 2048 || timestampMillis < 0)
            throw new IllegalArgumentException("Invalid player message");
    }
}
