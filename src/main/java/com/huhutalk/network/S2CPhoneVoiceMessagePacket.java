package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceProtocol;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 服务端 → 客户端：一条<b>已持久化</b>的独立语音消息（只含 READY 元数据，不含音频）。
 *
 * <p>metadataJson 必须能由 {@link VoiceProtocol.Response#decodeJson(String)} 严格解析为
 * READY，且带 ref/text/maid/message/world、dataLength=0：{@code S2CVoiceMessagePacket}
 * 仍只负责手动生成/读取的音频块，本包不传音频、不触发自动播放。</p>
 *
 * <p>{@code isPlayer} 描述方向（女仆语音=false，玩家原声=true）。服务端工具固定写 false；
 * 客户端永远只读取该字段，不能自行决定方向。</p>
 */
public record S2CPhoneVoiceMessagePacket(String metadataJson, boolean isPlayer)
        implements CustomPacketPayload {

    public static final Type<S2CPhoneVoiceMessagePacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "phone_voice_message"));

    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPhoneVoiceMessagePacket> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(VoiceProtocol.MAX_RESPONSE_METADATA_BYTES),
                    S2CPhoneVoiceMessagePacket::metadataJson,
                    ByteBufCodecs.BOOL,
                    S2CPhoneVoiceMessagePacket::isPlayer,
                    S2CPhoneVoiceMessagePacket::new
            );

    public S2CPhoneVoiceMessagePacket {
        if (metadataJson == null
                || metadataJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceProtocol.MAX_RESPONSE_METADATA_BYTES) {
            throw new IllegalArgumentException("phone voice metadata is null or too large");
        }
        VoiceProtocol.Response response;
        try {
            // 不带音频字段解码：READY 要求 ref + 非空 text，且 dataLength 必须为 0。
            response = VoiceProtocol.Response.decodeJson(metadataJson);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("phone voice metadata is not a valid READY response");
        }
        if (response.status() != VoiceProtocol.Status.READY || response.ref() == null) {
            throw new IllegalArgumentException("phone voice metadata must be a READY response with ref");
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
