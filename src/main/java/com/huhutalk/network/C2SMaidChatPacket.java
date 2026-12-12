package com.huhutalk.network;

import com.huhutalk.core.chat.MaidChatHandler;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.ByteBufCodecs;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import io.netty.handler.codec.DecoderException;

import java.util.UUID;
import com.huhutalk.network.transport.IPayloadContext;
import org.jetbrains.annotations.NotNull;

public record C2SMaidChatPacket(String stableId, String message,
                                boolean bubbleMute, boolean chatBannerMute, UUID requestId, String quoteId) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<C2SMaidChatPacket> TYPE =
            new Type<>(new net.minecraft.resources.ResourceLocation("huhutalk", "maid_chat"));

    public C2SMaidChatPacket(String stableId, String message, boolean bubbleMute, boolean chatBannerMute) {
        this(stableId, message, bubbleMute, chatBannerMute, null);
    }

    public C2SMaidChatPacket(String stableId, String message, boolean bubbleMute, boolean chatBannerMute, UUID requestId) {
        this(stableId, message, bubbleMute, chatBannerMute, requestId, null);
    }

    private static final StreamCodec<FriendlyByteBuf, C2SMaidChatPacket> LEGACY_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8,
                    C2SMaidChatPacket::stableId,
                    ByteBufCodecs.STRING_UTF8,
                    C2SMaidChatPacket::message,
                    ByteBufCodecs.BOOL,
                    C2SMaidChatPacket::bubbleMute,
                    ByteBufCodecs.BOOL,
                    C2SMaidChatPacket::chatBannerMute,
                    C2SMaidChatPacket::new
            );

    public static final StreamCodec<FriendlyByteBuf, C2SMaidChatPacket> STREAM_CODEC = StreamCodec.of(
            (buffer, packet) -> {
                LEGACY_CODEC.encode(buffer, packet);
                if (packet.requestId() != null) buffer.writeUUID(packet.requestId());
                if (packet.quoteId() != null) {
                    if (packet.requestId() == null) throw new IllegalArgumentException("Quote requires a request ID");
                    buffer.writeUtf(packet.quoteId(), com.huhutalk.common.chat.ConversationArchive.ID_LIMIT);
                }
            },
            buffer -> {
                C2SMaidChatPacket old = LEGACY_CODEC.decode(buffer);
                if (!buffer.isReadable()) return old;
                if (buffer.readableBytes() < 16) throw new DecoderException("Invalid maid chat request ID");
                UUID requestId = buffer.readUUID();
                String quoteId = buffer.isReadable()
                        ? buffer.readUtf(com.huhutalk.common.chat.ConversationArchive.ID_LIMIT) : null;
                return new C2SMaidChatPacket(old.stableId(), old.message(), old.bubbleMute(),
                        old.chatBannerMute(), requestId, quoteId);
            });

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }

    public static void handle(C2SMaidChatPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                MaidChatHandler.handleOnlineOwnerText(serverPlayer, packet.stableId(), packet.message(),
                        packet.bubbleMute(), packet.chatBannerMute(), packet.requestId(), packet.quoteId());
            }
        });
    }
}