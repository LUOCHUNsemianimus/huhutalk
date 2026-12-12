package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;

final class SpaceForwardBubble {
    private SpaceForwardBubble() {}

    static boolean clickable(Message message) {
        return message.type() == MessageType.SPACE_POST && message.attachment() != null
                && !GroupChat.UNAVAILABLE_SPACE_POST_ID.equals(message.attachment());
    }

    static String label(Message message) {
        return SpacePhonePage.tr(clickable(message) ? "forwarded_post" : "forward_post_unavailable");
    }
}
