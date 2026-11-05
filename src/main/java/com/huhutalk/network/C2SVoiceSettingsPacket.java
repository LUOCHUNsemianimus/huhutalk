package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import com.huhutalk.core.voice.VoiceSettingsController;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 客户端 → 服务端：语音设置请求（SNAPSHOT/EDIT/SET/创建/克隆/预览/取消）。
 *
 * <p>metadataJson ≤ {@value VoiceSettingsProtocol#MAX_REQUEST_BYTES} 字节，
 * data 独立字段 ≤ {@value VoiceSettingsProtocol#MAX_BINARY_BYTES} 字节；不内嵌
 * base64。构造时先走协议严格解码与二进制 shape 校验，状态机在服务端主线程。</p>
 */
public record C2SVoiceSettingsPacket(String metadataJson, byte[] data)
        implements CustomPacketPayload {

    public static final Type<C2SVoiceSettingsPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "voice_settings"));

    private static final byte[] NO_DATA = new byte[0];

    public static final StreamCodec<RegistryFriendlyByteBuf, C2SVoiceSettingsPacket>
            STREAM_CODEC = StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(VoiceSettingsProtocol.MAX_REQUEST_BYTES),
                    C2SVoiceSettingsPacket::metadataJson,
                    ByteBufCodecs.byteArray(VoiceSettingsProtocol.MAX_BINARY_BYTES),
                    C2SVoiceSettingsPacket::data,
                    C2SVoiceSettingsPacket::new
            );

    public C2SVoiceSettingsPacket {
        if (metadataJson == null
                || metadataJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceSettingsProtocol.MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("voice settings metadata is null or too large");
        }
        if (data == null) {
            data = NO_DATA;
        } else if (data.length > VoiceSettingsProtocol.MAX_BINARY_BYTES) {
            throw new IllegalArgumentException("voice settings chunk is too large");
        } else {
            data = data.clone();
        }
        VoiceSettingsProtocol.Request request =
                VoiceSettingsProtocol.Request.decodeJson(metadataJson);
        request.validateData(data);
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
        return "C2SVoiceSettingsPacket[metadataBytes="
                + metadataJson.getBytes(StandardCharsets.UTF_8).length
                + ", dataBytes=" + data.length + "]";
    }

    public static void handle(C2SVoiceSettingsPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof net.minecraft.server.level.ServerPlayer player)) {
                return;
            }
            try {
                VoiceSettingsController.handle(player,
                        VoiceSettingsProtocol.Request.decodeJson(packet.metadataJson()),
                        packet.data());
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn(
                        "[HuhuTalk] ignored malformed voice settings packet: {}",
                        exception.getClass().getSimpleName());
            }
        });
    }
}
