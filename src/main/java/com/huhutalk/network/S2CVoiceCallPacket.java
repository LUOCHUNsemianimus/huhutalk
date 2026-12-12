package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceCallProtocol;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 服务端 → 客户端：语音通话 STATE / AUDIO_CHUNK / ERROR。
 *
 * <p>元数据 JSON ≤ {@value VoiceCallProtocol#MAX_RESPONSE_METADATA_BYTES} 字节；
 * 音频字段 ≤ {@value VoiceCallProtocol#MAX_CHUNK_BYTES} 字节且只允许 AUDIO_CHUNK
 * 携带。构造时用同一协议重建响应，保证 shape/type/块长度一致。客户端注册由下一张卡完成。</p>
 */
public record S2CVoiceCallPacket(String metadataJson, byte[] data)
        implements CustomPacketPayload {

    public static final Type<S2CVoiceCallPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "voice_call_state"));

    private static final byte[] NO_DATA = new byte[0];

    public static final StreamCodec<FriendlyByteBuf, S2CVoiceCallPacket> STREAM_CODEC =
            StreamCodec.of((buf, p) -> {
                buf.writeUtf(p.metadataJson(), VoiceCallProtocol.MAX_RESPONSE_METADATA_BYTES);
                buf.writeByteArray(p.data());
            }, buf -> new S2CVoiceCallPacket(
                    buf.readUtf(VoiceCallProtocol.MAX_RESPONSE_METADATA_BYTES),
                    buf.readByteArray(VoiceCallProtocol.MAX_CHUNK_BYTES)));

    public S2CVoiceCallPacket {
        if (metadataJson == null
                || metadataJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceCallProtocol.MAX_RESPONSE_METADATA_BYTES) {
            throw new IllegalArgumentException("voice call metadata is null or too large");
        }
        if (data == null) {
            data = NO_DATA;
        } else {
            if (data.length > VoiceCallProtocol.MAX_CHUNK_BYTES) {
                throw new IllegalArgumentException("voice call audio chunk is too large");
            }
            data = data.clone();
        }
        try {
            VoiceCallProtocol.Response decoded =
                    VoiceCallProtocol.Response.decodeJson(metadataJson, data);
            if (decoded.type() != VoiceCallProtocol.Type.AUDIO_CHUNK && data.length != 0) {
                throw new IllegalArgumentException(
                        "only AUDIO_CHUNK may carry a binary payload");
            }
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("voice call metadata does not match the packet");
        }
    }

    @Override
    public byte[] data() {
        return data.length == 0 ? NO_DATA : data.clone();
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 不输出回复文本/引用/音频内容，只保留结构长度。 */
    @Override
    public String toString() {
        return "S2CVoiceCallPacket[metadataBytes="
                + metadataJson.getBytes(StandardCharsets.UTF_8).length
                + ", dataBytes=" + data.length + "]";
    }
}
