package com.huhutalk.common.chat;

import java.util.Objects;
import java.util.UUID;

/** Immutable server-assigned player message. */
public record PlayerTextMessage(UUID messageId, long sequence, UUID sender, String text, long timestampMillis,
                                UUID postId, ConversationArchive.Quote quote) {
    public PlayerTextMessage(UUID messageId, long sequence, UUID sender, String text, long timestampMillis,
                             UUID postId) {
        this(messageId, sequence, sender, text, timestampMillis, postId, null);
    }
    public PlayerTextMessage(UUID messageId, long sequence, UUID sender, String text, long timestampMillis) {
        this(messageId, sequence, sender, Objects.requireNonNull(text, "text"), timestampMillis, null);
    }

    public static PlayerTextMessage forwardedPost(UUID messageId, long sequence, UUID sender, long timestampMillis,
                                                   UUID postId) {
        return new PlayerTextMessage(messageId, sequence, sender, null, timestampMillis,
                Objects.requireNonNull(postId, "postId"));
    }

    public PlayerTextMessage {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(sender, "sender");
        if (sequence < 1 || timestampMillis < 0 || (postId == null) == (text == null)
                || (text != null && (text.isBlank() || text.length() > 2048))
                || (quote != null && (postId != null || quote.sequence() >= sequence)))
            throw new IllegalArgumentException("Invalid player message");
    }

    public PlayerTextMessage withQuote(ConversationArchive.Quote value) {
        return new PlayerTextMessage(messageId, sequence, sender, text, timestampMillis, postId, value);
    }
}
