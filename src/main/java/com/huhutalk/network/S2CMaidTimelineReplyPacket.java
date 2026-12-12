// Original/quote distinction adapted from HuhuTalk v1.2.2 (57cad05a3006612f51f9fc778e9b88cb1482deef).
// https://github.com/LUOCHUNsemianimus/huhutalk — Apache-2.0, see LICENSE and NOTICE.
package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

public record S2CMaidTimelineReplyPacket(S2CMaidChatResponsePacket reply, Quote original)
        implements CustomPacketPayload {
    public static final Type<S2CMaidTimelineReplyPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "maid_timeline_reply_v1"));
    public static final StreamCodec<FriendlyByteBuf, S2CMaidTimelineReplyPacket> CODEC =
            StreamCodec.of((buf, packet) -> {
                ConversationArchivePayloads.writeQuote(buf, packet.original());
                S2CMaidChatResponsePacket.STREAM_CODEC.encode(buf, packet.reply());
            }, buf -> {
                var original = ConversationArchivePayloads.readQuote(buf);
                return new S2CMaidTimelineReplyPacket(S2CMaidChatResponsePacket.STREAM_CODEC.decode(buf), original);
            });

    public static void send(ServerPlayer player, S2CMaidChatResponsePacket reply, Quote original) {
        send(player, reply, original, reply);
    }

    public static void send(ServerPlayer player, S2CMaidChatResponsePacket reply, Quote original,
                            S2CMaidChatResponsePacket legacyReply) {
        if (original != null && ServerFeaturePayloads.supportsMaidTimelineReply(player)) {
            PacketDistributor.sendToPlayer(player, new S2CMaidTimelineReplyPacket(reply, original));
        } else {
            PacketDistributor.sendToPlayer(player, legacyReply);
        }
    }

    @Override public Type<S2CMaidTimelineReplyPacket> type() { return TYPE; }
}
