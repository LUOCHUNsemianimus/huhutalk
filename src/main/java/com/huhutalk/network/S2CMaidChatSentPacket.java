package com.huhutalk.network;

import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

public record S2CMaidChatSentPacket(String stableId, UUID requestId, String messageId,
                                   String originalText) implements CustomPacketPayload {
    public static final Type<S2CMaidChatSentPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "maid_chat_sent"));

    public static final StreamCodec<FriendlyByteBuf, S2CMaidChatSentPacket> STREAM_CODEC = StreamCodec.of(
            (buffer, packet) -> {
                buffer.writeUtf(packet.stableId(), ConversationArchive.ID_LIMIT);
                buffer.writeUUID(packet.requestId());
                buffer.writeUtf(packet.messageId(), ConversationArchive.ID_LIMIT);
                buffer.writeUtf(packet.originalText());
            },
            buffer -> new S2CMaidChatSentPacket(buffer.readUtf(ConversationArchive.ID_LIMIT),
                    buffer.readUUID(), buffer.readUtf(ConversationArchive.ID_LIMIT), buffer.readUtf()));

    @Override
    public Type<S2CMaidChatSentPacket> type() {
        return TYPE;
    }
}
