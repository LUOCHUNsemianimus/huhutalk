package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceCallProtocol;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 客户端 → 服务端：一条语音通话请求（受控 JSON）。
 *
 * <p>整个包只有一个 ≤ {@value VoiceCallProtocol#MAX_REQUEST_BYTES} 字节的 JSON 字段；
 * 没有 owner、路径、key 或客户端指定的 callId。非法 JSON/字段在 packet 层丢弃并
 * 记录固定 code；合法请求交给 {@link VoiceCallService}。</p>
 *
 * <p>客户端注册由下一张卡完成；本卡只做服务端处理与注册。</p>
 */
public record C2SVoiceCallPacket(String payloadJson) implements CustomPacketPayload {

    public static final Type<C2SVoiceCallPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "voice_call"));

    public static final StreamCodec<FriendlyByteBuf, C2SVoiceCallPacket> STREAM_CODEC =
            StreamCodec.of((buf, p) -> {
                buf.writeUtf(p.payloadJson(), VoiceCallProtocol.MAX_REQUEST_BYTES);
            }, buf -> new C2SVoiceCallPacket(buf.readUtf(VoiceCallProtocol.MAX_REQUEST_BYTES)));

    public C2SVoiceCallPacket {
        if (payloadJson == null
                || payloadJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceCallProtocol.MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("voice call payload is null or too large");
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 不输出转写/请求 JSON 原文，避免日志泄露通话内容。 */
    @Override
    public String toString() {
        return "C2SVoiceCallPacket[payloadBytes="
                + payloadJson.getBytes(StandardCharsets.UTF_8).length + "]";
    }
}
