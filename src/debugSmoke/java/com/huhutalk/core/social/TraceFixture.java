package com.huhutalk.core.social;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupChatPayloads;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

public final class TraceFixture {
    public static void send(ServerPlayer player,UUID group) {
        send(player,group,"Hello everyone");
    }

    public static void seedMatches(ServerPlayer player,UUID group) {
        send(player,group,"大家一起去采矿吧");
        send(player,group,"明天去山里采矿好吗");
    }

    private static void send(ServerPlayer player,UUID group,String body) {
        try {
            if (player == null || !player.server.isSingleplayer() ||
                    GroupChatScheduler.diagnose(player,group).source() != TextState.MISSING_CREDENTIAL)
                throw new IllegalStateException("Expected isolated world without model credentials");
            GroupChatService.handleRequest(player,new GroupChatPayloads.Request(UUID.randomUUID(),
                    GroupChatPayloads.Action.SEND,group,0,body,List.of()));
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
}
