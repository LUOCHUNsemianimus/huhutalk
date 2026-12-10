package com.huhutalk.network;

import com.huhutalk.common.chat.ChatReplyUnits;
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
                                        PhoneMessageQuote quote, Quote original, java.util.List<ChatReplyUnits.Unit> units) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<S2CMaidChatResponsePacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_chat_response"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidChatResponsePacket> STREAM_CODEC =
            StreamCodec.of((b, packet) -> {
                ByteBufCodecs.STRING_UTF8.encode(b, packet.stableId);
                ByteBufCodecs.STRING_UTF8.encode(b, packet.responseText);
                ByteBufCodecs.STRING_UTF8.encode(b, packet.emote);
                b.writeUtf(packet.quote == null ? "" : packet.quote.toJson(), PhoneMessageQuote.MAX_JSON_CHARS);
                if (packet.original != null) ConversationArchivePayloads.writeQuote(b, packet.original);
                else if (!packet.units.isEmpty()) b.writeUtf("");
                if (!packet.units.isEmpty()) {
                    b.writeVarInt(packet.units.size());
                    for (var unit : packet.units) {
                        b.writeEnum(unit.kind());
                        b.writeUtf(unit.value(), ChatReplyUnits.PRIVATE_TEXT_LIMIT);
                    }
                }
            }, b -> {
                String stableId = ByteBufCodecs.STRING_UTF8.decode(b);
                String response = ByteBufCodecs.STRING_UTF8.decode(b);
                String emote = ByteBufCodecs.STRING_UTF8.decode(b);
                var quote = PhoneMessageQuote.fromJson(b.readUtf(PhoneMessageQuote.MAX_JSON_CHARS));
                Quote original = null;
                if (b.isReadable()) {
                    int start = b.readerIndex();
                    if (!b.readUtf(com.huhutalk.common.chat.ConversationArchive.ID_LIMIT).isEmpty()) {
                        b.readerIndex(start);
                        original = ConversationArchivePayloads.readQuote(b);
                    }
                }
                var units = new java.util.ArrayList<ChatReplyUnits.Unit>();
                if (b.isReadable()) {
                    int count = b.readVarInt();
                    if (count <= 0 || count > ChatReplyUnits.MAX_UNITS) {
                        throw new IllegalArgumentException("Invalid maid reply unit count");
                    }
                    for (int i = 0; i < count; i++) {
                        units.add(new ChatReplyUnits.Unit(b.readEnum(ChatReplyUnits.Kind.class),
                                b.readUtf(ChatReplyUnits.PRIVATE_TEXT_LIMIT)));
                    }
                }
                if (b.isReadable()) throw new IllegalArgumentException("Unexpected maid reply data");
                return new S2CMaidChatResponsePacket(stableId, response, emote, quote, original, units);
            });

    public S2CMaidChatResponsePacket {
        units = java.util.List.copyOf(units);
    }

    public S2CMaidChatResponsePacket(String stableId, String responseText, String emote, PhoneMessageQuote quote,
                                     Quote original) {
        this(stableId, responseText, emote, quote, original, java.util.List.of());
    }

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