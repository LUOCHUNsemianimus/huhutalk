package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupSpaceForwardPayloads;
import com.huhutalk.network.GroupSpaceForwardPayloads.Outcome;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;

public final class GroupSpaceForwardService {
    private static final Map<ServerPlayer, Long> LAST_REQUEST = new WeakHashMap<>();

    private GroupSpaceForwardService() {}

    public static Outcome submit(ServerPlayer player, GroupSpaceForwardPayloads.Request request) {
        var server = player.getServer();
        if (GroupChat.UNAVAILABLE_SPACE_POST_ID.equals(request.postId()) || server == null || !server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            return Outcome.INVALID;
        }
        long now = System.nanoTime();
        Long last = LAST_REQUEST.get(player);
        if (last != null && now - last < 100_000_000L) return Outcome.BUSY;
        LAST_REQUEST.put(player, now);
        try {
            var sent = GroupChatService.store(server).forwardPost(request.group(), Actor.player(player.getUUID()),
                    request.id(), request.postId(), group -> SpaceService.canForwardToGroup(player, group, request.postId()));
            if (sent.appended()) GroupChatService.broadcastAttachment(server, sent);
            return Outcome.FORWARDED;
        } catch (SecurityException failure) {
            return Outcome.NOT_FOUND;
        } catch (IllegalArgumentException failure) {
            return Outcome.INVALID;
        } catch (IllegalStateException failure) {
            return Outcome.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not forward group space post", failure);
            return Outcome.INTERNAL;
        }
    }

    static Message project(ServerPlayer player, Message message) {
        if (message.type() != MessageType.SPACE_POST) return message;
        if (!GroupSpaceForwardPayloads.supported(player)) return placeholder(message, GroupChat.SPACE_POST_PLACEHOLDER);
        try {
            if (SpaceService.canReadGroupPost(player, message.attachment())) {
                return new Message(message.sequence(), message.sender(), GroupChat.SPACE_POST_PLACEHOLDER,
                        message.timestampMillis(), MessageType.SPACE_POST, message.attachment());
            }
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not resolve group space post", failure);
        }
        return new Message(message.sequence(), message.sender(), GroupChat.SPACE_POST_UNAVAILABLE,
                message.timestampMillis(), MessageType.SPACE_POST, GroupChat.UNAVAILABLE_SPACE_POST_ID);
    }

    private static Message placeholder(Message message, String text) {
        return new Message(message.sequence(), message.sender(), text, message.timestampMillis());
    }
}
