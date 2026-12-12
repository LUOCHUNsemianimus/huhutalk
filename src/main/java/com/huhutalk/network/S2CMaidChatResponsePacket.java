package com.huhutalk.network;

import com.huhutalk.common.chat.ChatReplyUnits;

import com.huhutalk.core.chat.PhoneMessageQuote;

import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.ByteBufCodecs;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import io.netty.handler.codec.DecoderException;

import java.util.List;
import org.jetbrains.annotations.NotNull;

/**
 * 服务端 → 客户端：一条女仆聊天回复。
 *
 * <p>第 4 项 {@code quote} 以有界 JSON 承载（空串 = 无引用）；复用
 * {@link PhoneMessageQuote} 的严格解析，不在网络层另造一套格式。</p>
 */
public record S2CMaidChatResponsePacket(String stableId, String responseText, String emote,
                                        PhoneMessageQuote quote, List<ChatReplyUnits.Unit> units) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<S2CMaidChatResponsePacket> TYPE =
            new CustomPacketPayload.Type<>(new net.minecraft.resources.ResourceLocation("huhutalk", "maid_chat_response"));
    private static final StreamCodec<FriendlyByteBuf, S2CMaidChatResponsePacket> LEGACY_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8,
            S2CMaidChatResponsePacket::stableId,
            ByteBufCodecs.STRING_UTF8,
            S2CMaidChatResponsePacket::responseText,
            ByteBufCodecs.STRING_UTF8,
            S2CMaidChatResponsePacket::emote,
            ByteBufCodecs.stringUtf8(PhoneMessageQuote.MAX_JSON_CHARS),
            S2CMaidChatResponsePacket::quoteJson,
            S2CMaidChatResponsePacket::fromWire
    );

    private static final StreamCodec<FriendlyByteBuf, List<ChatReplyUnits.Unit>> UNITS_CODEC =
            StreamCodec.<FriendlyByteBuf, ChatReplyUnits.Unit>of((buffer, unit) -> {
                buffer.writeEnum(unit.kind());
                ByteBufCodecs.stringUtf8(ChatReplyUnits.PRIVATE_TEXT_LIMIT).encode(buffer, unit.value());
            }, buffer -> new ChatReplyUnits.Unit(buffer.readEnum(ChatReplyUnits.Kind.class),
                    ByteBufCodecs.stringUtf8(ChatReplyUnits.PRIVATE_TEXT_LIMIT).decode(buffer)))
                    .apply(ByteBufCodecs.list(ChatReplyUnits.MAX_UNITS));

    public static final StreamCodec<FriendlyByteBuf, S2CMaidChatResponsePacket> STREAM_CODEC =
            StreamCodec.of((buffer, packet) -> {
                LEGACY_CODEC.encode(buffer, packet);
                if (!packet.units().isEmpty()) UNITS_CODEC.encode(buffer, packet.units());
            }, buffer -> {
                // A reply from before quote support ends immediately after the third field.
                String stableId = ByteBufCodecs.STRING_UTF8.decode(buffer);
                String text = ByteBufCodecs.STRING_UTF8.decode(buffer);
                String emote = ByteBufCodecs.STRING_UTF8.decode(buffer);
                if (!buffer.isReadable()) return new S2CMaidChatResponsePacket(stableId, text, emote);
                var quote = PhoneMessageQuote.fromJson(
                        ByteBufCodecs.stringUtf8(PhoneMessageQuote.MAX_JSON_CHARS).decode(buffer));
                if (!buffer.isReadable()) return new S2CMaidChatResponsePacket(stableId, text, emote, quote);
                var units = UNITS_CODEC.decode(buffer);
                if (units.isEmpty() || buffer.isReadable()) {
                    throw new DecoderException("Invalid maid reply unit data");
                }
                return new S2CMaidChatResponsePacket(stableId, text, emote, quote, units);
            });

    public S2CMaidChatResponsePacket {
        units = List.copyOf(units);
    }

    public S2CMaidChatResponsePacket(String stableId, String responseText, String emote, PhoneMessageQuote quote) {
        this(stableId, responseText, emote, quote, List.of());
    }

    /** 旧 Java 3 参构造：兼容未带引用的旧调用点。 */
    public S2CMaidChatResponsePacket(String stableId, String responseText, String emote) {
        this(stableId, responseText, emote, null);
    }

    /** 无引用时写空串，有引用时复用 DTO 自带的有界 JSON。 */
    private String quoteJson() {
        return quote == null ? "" : quote.toJson();
    }

    private static S2CMaidChatResponsePacket fromWire(String stableId, String responseText,
                                                      String emote, String quoteJson) {
        return new S2CMaidChatResponsePacket(stableId, responseText, emote,
                PhoneMessageQuote.fromJson(quoteJson));
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}