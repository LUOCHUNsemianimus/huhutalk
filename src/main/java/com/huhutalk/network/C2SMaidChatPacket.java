package com.huhutalk.network;

import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.common.chat.ConversationArchive;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

public record C2SMaidChatPacket(String stableId, String message,
                                boolean bubbleMute, boolean chatBannerMute, String quoteId, UUID requestId) implements CustomPacketPayload {
    public C2SMaidChatPacket(String stableId, String message, boolean bubbleMute, boolean chatBannerMute) {
        this(stableId, message, bubbleMute, chatBannerMute, null);
    }
    public C2SMaidChatPacket(String stableId, String message, boolean bubbleMute, boolean chatBannerMute, String quoteId) {
        this(stableId, message, bubbleMute, chatBannerMute, quoteId, null);
    }

    public static final CustomPacketPayload.Type<C2SMaidChatPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_chat"));

    public static final StreamCodec<RegistryFriendlyByteBuf, C2SMaidChatPacket> STREAM_CODEC =
            StreamCodec.of((b, p) -> {
                ByteBufCodecs.STRING_UTF8.encode(b, p.stableId);
                ByteBufCodecs.STRING_UTF8.encode(b, p.message);
                b.writeBoolean(p.bubbleMute);
                b.writeBoolean(p.chatBannerMute);
                if (p.quoteId != null || p.requestId != null) {
                    b.writeUtf(p.quoteId == null ? "" : p.quoteId, ConversationArchive.ID_LIMIT);
                }
                if (p.requestId != null) b.writeUUID(p.requestId);
            }, b -> {
                String stableId = ByteBufCodecs.STRING_UTF8.decode(b);
                String message = ByteBufCodecs.STRING_UTF8.decode(b);
                boolean bubbleMute = b.readBoolean(), chatBannerMute = b.readBoolean();
                String quote = b.isReadable() ? b.readUtf(ConversationArchive.ID_LIMIT) : null;
                UUID requestId = b.isReadable() ? b.readUUID() : null;
                if (b.isReadable()) throw new IllegalArgumentException("Unexpected maid text request data");
                return new C2SMaidChatPacket(stableId, message, bubbleMute, chatBannerMute,
                        "".equals(quote) ? null : quote, requestId);
            });

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }

    public static void handle(C2SMaidChatPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                MaidChatHandler.handlePhoneTextChat(serverPlayer, packet.stableId(), packet.message(),
                        packet.bubbleMute(), packet.chatBannerMute(), packet.quoteId(), packet.requestId());
            }
        });
    }
}
