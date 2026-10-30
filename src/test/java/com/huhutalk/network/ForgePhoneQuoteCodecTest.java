package com.huhutalk.network;

import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.network.transport.ByteBufCodecs;
import com.huhutalk.network.transport.StreamCodec;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

/**
 * 真实 Forge {@link S2CMaidChatResponsePacket} wire codec 的行为测试。
 *
 * <p>不重复断言同名常量，而是直接驱动实际 codec：旧 3 参构造的空引用往返、真实四字段
 * 引用往返、第 4 字段 2048 上限的写/读双向拒绝，以及畸形引用 JSON 在 decode 时显式失败。
 * 每个 buffer 都在 finally 释放。</p>
 */
public class ForgePhoneQuoteCodecTest {
    @Test
    public void legacyThreeArgConstructorRoundTripsNullQuote() {
        S2CMaidChatResponsePacket original =
                new S2CMaidChatResponsePacket("stable-legacy", "旧回复", "emote-a");
        FriendlyByteBuf buffer = buffer();
        try {
            S2CMaidChatResponsePacket.STREAM_CODEC.encode(buffer, original);
            S2CMaidChatResponsePacket decoded =
                    S2CMaidChatResponsePacket.STREAM_CODEC.decode(buffer);
            assertEquals("stable-legacy", decoded.stableId());
            assertEquals("旧回复", decoded.responseText());
            assertEquals("emote-a", decoded.emote());
            assertNull(decoded.quote());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void fourFieldQuoteRoundTripsThroughRealCodec() {
        PhoneMessageQuote quote = new PhoneMessageQuote("msg-wire-1", ArchiveRole.MAID,
                PhoneMessageQuote.Kind.ITEMS, "钻石×2、面包×3", 1_700_000_000_000L);
        S2CMaidChatResponsePacket original =
                new S2CMaidChatResponsePacket("stable-quote", "给你留了东西", "emote-b", quote);
        FriendlyByteBuf buffer = buffer();
        try {
            S2CMaidChatResponsePacket.STREAM_CODEC.encode(buffer, original);
            S2CMaidChatResponsePacket decoded =
                    S2CMaidChatResponsePacket.STREAM_CODEC.decode(buffer);
            assertEquals("stable-quote", decoded.stableId());
            assertEquals("给你留了东西", decoded.responseText());
            assertEquals("emote-b", decoded.emote());
            assertEquals(quote, decoded.quote());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void fourthFieldBoundedStringRejectsBothDirections() {
        StreamCodec<FriendlyByteBuf, String> fieldCodec =
                ByteBufCodecs.stringUtf8(PhoneMessageQuote.MAX_JSON_CHARS);
        String atLimit = "y".repeat(PhoneMessageQuote.MAX_JSON_CHARS);
        String overLimit = atLimit + "y";

        FriendlyByteBuf accepted = buffer();
        try {
            fieldCodec.encode(accepted, atLimit);
            assertEquals(atLimit, fieldCodec.decode(accepted));
        } finally {
            accepted.release();
        }

        FriendlyByteBuf encodeBuffer = buffer();
        try {
            assertThrows(EncoderException.class, () -> fieldCodec.encode(encodeBuffer, overLimit));
        } finally {
            encodeBuffer.release();
        }

        FriendlyByteBuf decodeBuffer = buffer();
        try {
            decodeBuffer.writeUtf("stable-malicious");
            decodeBuffer.writeUtf("reply");
            decodeBuffer.writeUtf("");
            // 直接按 wire 格式写入 2049 字符的第 4 字段，模拟对端绕过写方向校验。
            decodeBuffer.writeUtf(overLimit);
            assertThrows(DecoderException.class,
                    () -> S2CMaidChatResponsePacket.STREAM_CODEC.decode(decodeBuffer));
        } finally {
            decodeBuffer.release();
        }
    }

    @Test
    public void malformedQuoteJsonFailsRealCodecDecode() {
        FriendlyByteBuf buffer = buffer();
        try {
            buffer.writeUtf("stable-corrupt");
            buffer.writeUtf("reply");
            buffer.writeUtf("");
            buffer.writeUtf("{broken-json");
            ArchiveException exception = assertThrows(ArchiveException.class,
                    () -> S2CMaidChatResponsePacket.STREAM_CODEC.decode(buffer));
            assertEquals(ArchiveException.Code.CORRUPT, exception.code());
        } finally {
            buffer.release();
        }
    }

    private static FriendlyByteBuf buffer() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }
}
