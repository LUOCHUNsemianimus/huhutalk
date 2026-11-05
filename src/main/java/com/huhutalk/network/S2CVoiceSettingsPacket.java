package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceSettingsProtocol;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 服务端 → 客户端：语音设置响应。只含安全快照/创建 id/预览 ref 与分块/固定错误/
 * ACK，不引用任何客户端尚未创建的对象。
 *
 * <p>metadataJson ≤ {@value VoiceSettingsProtocol#MAX_RESPONSE_METADATA_BYTES} 字节，
 * 预览 MP3 块 ≤ {@value VoiceSettingsProtocol#MAX_BINARY_BYTES} 字节。客户端下一张卡
 * 用 {@code VoiceSettingsProtocol.Response.decodeJson(metadataJson, data)} 重建。</p>
 */
public record S2CVoiceSettingsPacket(String metadataJson, byte[] data)
        implements CustomPacketPayload {

    public static final Type<S2CVoiceSettingsPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk",
                    "voice_settings_state"));

    private static final byte[] NO_DATA = new byte[0];

    public static final StreamCodec<RegistryFriendlyByteBuf, S2CVoiceSettingsPacket>
            STREAM_CODEC = StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(VoiceSettingsProtocol.MAX_RESPONSE_METADATA_BYTES),
                    S2CVoiceSettingsPacket::metadataJson,
                    ByteBufCodecs.byteArray(VoiceSettingsProtocol.MAX_BINARY_BYTES),
                    S2CVoiceSettingsPacket::data,
                    S2CVoiceSettingsPacket::new
            );

    public S2CVoiceSettingsPacket {
        if (metadataJson == null
                || metadataJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceSettingsProtocol.MAX_RESPONSE_METADATA_BYTES) {
            throw new IllegalArgumentException("voice settings response is null or too large");
        }
        if (data == null) {
            data = NO_DATA;
        } else if (data.length > VoiceSettingsProtocol.MAX_BINARY_BYTES) {
            throw new IllegalArgumentException("voice settings preview chunk is too large");
        } else {
            data = data.clone();
        }
        VoiceSettingsProtocol.Response.decodeJson(metadataJson, data);
    }

    /** 从已校验的协议响应构造网络包；音频仍走独立字段。 */
    public static S2CVoiceSettingsPacket of(VoiceSettingsProtocol.Response response) {
        return new S2CVoiceSettingsPacket(response.toJson(), response.data());
    }

    @Override
    public byte[] data() {
        return data.length == 0 ? NO_DATA : data.clone();
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    @Override
    public String toString() {
        return "S2CVoiceSettingsPacket[metadataBytes="
                + metadataJson.getBytes(StandardCharsets.UTF_8).length
                + ", dataBytes=" + data.length + "]";
    }
}
