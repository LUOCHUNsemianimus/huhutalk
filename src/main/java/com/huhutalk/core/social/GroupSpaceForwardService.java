package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupSpaceForwardPayloads.Request;
import com.huhutalk.network.GroupSpaceForwardPayloads.Outcome;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;

public final class GroupSpaceForwardService {
    private static final long MIN_REQUEST_INTERVAL_NANOS = 100_000_000L;
    private static final Map<Connection, Long> LAST_REQUEST = new WeakHashMap<>();

    private GroupSpaceForwardService() {}

    private static boolean authenticated(ServerPlayer player) {
        var server = player.getServer();
        return server != null && server.isSameThread()
                && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    public static void ready(ServerPlayer player) {
        if (authenticated(player)) LAST_REQUEST.putIfAbsent(player.connection.connection, null);
    }

    public static Outcome submit(ServerPlayer player, Request request) {
        if (!authenticated(player) || GroupChat.UNAVAILABLE_SPACE_POST_ID.equals(request.post())) return Outcome.REJECTED;
        var connection = player.connection.connection;
        if (!LAST_REQUEST.containsKey(connection)) return Outcome.REJECTED;
        long now = System.nanoTime();
        Long last = LAST_REQUEST.get(connection);
        if (last != null && now - last < MIN_REQUEST_INTERVAL_NANOS) return Outcome.BUSY;
        LAST_REQUEST.put(connection, now);
        try {
            var server = player.getServer();
            var sent = GroupChatService.store(server).forwardPost(request.group(), Actor.player(player.getUUID()),
                    request.id(), request.post(), group -> SpaceService.canForwardToGroup(player, group, request.post()));
            if (sent.appended()) GroupChatService.broadcastAttachment(server, sent);
            return Outcome.SENT;
        } catch (SecurityException | IllegalArgumentException | IllegalStateException rejected) {
            return Outcome.REJECTED;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Group post share failed", failure);
            return Outcome.FAILED;
        }
    }

    static Message project(ServerPlayer player, Message message) {
        boolean ready = LAST_REQUEST.containsKey(player.connection.connection);
        boolean readable = false;
        if (ready) {
            try {
                readable = SpaceService.canReadGroupPost(player, message.attachment());
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Group post could not be read", failure);
            }
        }
        return projection(message, ready, readable);
    }

    static Message projection(Message source, boolean ready, boolean readable) {
        var text = GroupChat.SPACE_POST_PLACEHOLDER;
        if (!ready) return new Message(source.sequence(), source.sender(), text, source.timestampMillis());
        return new Message(source.sequence(), source.sender(), readable ? text : GroupChat.SPACE_POST_UNAVAILABLE,
                source.timestampMillis(), MessageType.SPACE_POST,
                readable ? source.attachment() : GroupChat.UNAVAILABLE_SPACE_POST_ID);
    }
}
