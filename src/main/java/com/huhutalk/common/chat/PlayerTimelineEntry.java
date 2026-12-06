package com.huhutalk.common.chat;

import java.util.UUID;

/** A single visible entry in the shared player conversation sequence. */
public record PlayerTimelineEntry(PlayerTextMessage text, PlayerVoiceMessage voice,
                                  PlayerImageMessage image, PlayerItemMessage item) {
    public PlayerTimelineEntry {
        int count = (text == null ? 0 : 1) + (voice == null ? 0 : 1)
                + (image == null ? 0 : 1) + (item == null ? 0 : 1);
        if (count != 1) throw new IllegalArgumentException("Expected a single timeline entry");
    }

    public UUID id() {
        if (text != null) return text.messageId();
        if (voice != null) return voice.messageId();
        if (image != null) return image.messageId();
        return item.messageId();
    }

    public long sequence() {
        if (text != null) return text.sequence();
        if (voice != null) return voice.sequence();
        if (image != null) return image.sequence();
        return item.sequence();
    }

    public UUID sender() {
        if (text != null) return text.sender();
        if (voice != null) return voice.sender();
        if (image != null) return image.sender();
        return item.sender();
    }

    public String archiveText() {
        if (text != null) return text.postId() == null ? text.text() : ConversationArchive.Media.POST.summary("");
        if (voice != null) return ConversationArchive.Media.VOICE.summary("");
        if (image != null) {
            var type = image.kind() == PlayerImageMessage.Kind.STICKER
                    ? ConversationArchive.Media.STICKER : ConversationArchive.Media.IMAGE;
            return type.summary(image.caption());
        }
        return ConversationArchive.Media.ITEMS.summary("");
    }
}
