package com.huhutalk.network;

import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/**
 * 服务端 → 客户端：一条女仆聊天回复。
 *
 * <p>第 4 项 {@code quote} 以有界 JSON 承载（空串 = 无引用）；复用
 * {@link PhoneMessageQuote} 的严格解析，不在网络层另造一套格式。</p>
 */
public record S2CMaidChatResponsePacket(String stableId, String responseText, String emote,
                                        PhoneMessageQuote quote, Quote original) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<S2CMaidChatResponsePacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_chat_response"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidChatResponsePacket> STREAM_CODEC =
            StreamCodec.of((b, packet) -> {
                ByteBufCodecs.STRING_UTF8.encode(b, packet.stableId);
                ByteBufCodecs.STRING_UTF8.encode(b, packet.responseText);
                ByteBufCodecs.STRING_UTF8.encode(b, packet.emote);
                b.writeUtf(packet.quote == null ? "" : packet.quote.toJson(), PhoneMessageQuote.MAX_JSON_CHARS);
                if (packet.original != null) ConversationArchivePayloads.writeQuote(b, packet.original);
            }, b -> {
                String stableId = ByteBufCodecs.STRING_UTF8.decode(b);
                String response = ByteBufCodecs.STRING_UTF8.decode(b);
                String emote = ByteBufCodecs.STRING_UTF8.decode(b);
                var quote = PhoneMessageQuote.fromJson(b.readUtf(PhoneMessageQuote.MAX_JSON_CHARS));
                var original = b.isReadable() ? ConversationArchivePayloads.readQuote(b) : null;
                if (b.isReadable()) throw new IllegalArgumentException("Unexpected maid reply data");
                return new S2CMaidChatResponsePacket(stableId, response, emote, quote, original);
            });

    public S2CMaidChatResponsePacket(String stableId, String responseText, String emote, PhoneMessageQuote quote) {
        this(stableId, responseText, emote, quote, null);
    }

    public S2CMaidChatResponsePacket(String stableId, String responseText, String emote) {
        this(stableId, responseText, emote, null);
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}