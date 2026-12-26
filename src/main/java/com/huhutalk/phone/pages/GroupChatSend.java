package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;

import java.util.List;
import java.util.UUID;

final class GroupChatSend {
    private GroupChatSend() {}

    static Request request(UUID id, UUID group, String text, List<Mention> targets, String quoteId) {
        Action action = Action.SEND_QUOTE;
        if (quoteId == null) {
            action = targets.isEmpty() ? Action.SEND : Action.SEND_MENTIONS;
        }
        return new Request(id, action, group, 0, text, List.of(), null, null, targets, quoteId);
    }

    static boolean isSend(Action action) {
        return action == Action.SEND || action == Action.SEND_MENTIONS || action == Action.SEND_QUOTE;
    }
}
