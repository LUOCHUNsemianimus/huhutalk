package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceProtocol;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 服务端 → 客户端：语音状态/引用元数据 + 最多一块音频。
 *
 * <p>元数据 JSON ≤ {@value VoiceProtocol#MAX_RESPONSE_METADATA_BYTES} 字节，音频
 * 字段 ≤ {@value VoiceProtocol#MAX_CHUNK_BYTES} 字节；JSON <b>不</b>内嵌 base64。
 * 客户端用 {@code VoiceProtocol.Response.decodeJson(metadataJson, data)}
 * 重建响应。字节数组做防御性复制。</p>
 */
public record S2CVoiceMessagePacket(String metadataJson, byte[] data)
        implements CustomPacketPayload {

    public static final Type<S2CVoiceMessagePacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "voice_message_state"));

    private static final byte[] NO_DATA = new byte[0];

    public static final StreamCodec<FriendlyByteBuf, S2CVoiceMessagePacket> STREAM_CODEC =
            StreamCodec.of((buffer, value) -> {
                buffer.writeUtf(value.metadataJson(), VoiceProtocol.MAX_RESPONSE_METADATA_BYTES);
                buffer.writeByteArray(value.data());
            }, buffer -> new S2CVoiceMessagePacket(buffer.readUtf(VoiceProtocol.MAX_RESPONSE_METADATA_BYTES),
                    buffer.readByteArray(VoiceProtocol.MAX_CHUNK_BYTES)));

    public S2CVoiceMessagePacket {
        if (metadataJson == null
                || metadataJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceProtocol.MAX_RESPONSE_METADATA_BYTES) {
            throw new IllegalArgumentException("voice response metadata is null or too large");
        }
        if (data == null) {
            data = NO_DATA;
        } else if (data.length > VoiceProtocol.MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("voice response audio chunk is too large");
        } else {
            data = data.clone();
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
}
