package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.PlayerVoiceService;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import com.huhutalk.network.transport.IPayloadContext;
import com.huhutalk.integration.maid.MaidModPresence;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 客户端 → 服务端：玩家 WAV 分块上传（BEGIN/CHUNK/COMMIT/CANCEL）。
 *
 * <p>metadataJson 严格 ≤ {@value VoiceUploadProtocol#MAX_METADATA_BYTES} 字节，
 * data 独立字段 ≤ {@value VoiceUploadProtocol#MAX_CHUNK_BYTES} 字节；不内嵌 base64。
 * 构造时先走协议解码与二进制 shape 校验，实际状态机在服务端主线程。</p>
 */
public record C2SVoiceUploadPacket(String metadataJson, byte[] data)
        implements CustomPacketPayload {

    public static final Type<C2SVoiceUploadPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "voice_upload"));

    private static final byte[] NO_DATA = new byte[0];

    public static final StreamCodec<FriendlyByteBuf, C2SVoiceUploadPacket> STREAM_CODEC =
            StreamCodec.of((buf, packet) -> {
                buf.writeUtf(packet.metadataJson(), VoiceUploadProtocol.MAX_METADATA_BYTES);
                buf.writeByteArray(packet.data());
            }, buf -> new C2SVoiceUploadPacket(
                    buf.readUtf(VoiceUploadProtocol.MAX_METADATA_BYTES),
                    buf.readByteArray(VoiceUploadProtocol.MAX_CHUNK_BYTES)));

    public C2SVoiceUploadPacket {
        if (metadataJson == null
                || metadataJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceUploadProtocol.MAX_METADATA_BYTES) {
            throw new IllegalArgumentException("voice upload metadata is null or too large");
        }
        if (data == null) {
            data = NO_DATA;
        } else if (data.length > VoiceUploadProtocol.MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("voice upload chunk is too large");
        } else {
            data = data.clone();
        }
        VoiceUploadProtocol.Metadata metadata = VoiceUploadProtocol.decodeJson(metadataJson);
        metadata.validateData(data);
    }

    @Override
    public byte[] data() {
        return data.length == 0 ? NO_DATA : data.clone();
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(C2SVoiceUploadPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (MaidModPresence.isLoaded()
                    && context.player() instanceof net.minecraft.server.level.ServerPlayer player) {
                try {
                    VoiceUploadProtocol.Metadata metadata =
                            VoiceUploadProtocol.decodeJson(packet.metadataJson());
                    PlayerVoiceService.handle(player, metadata, packet.data());
                } catch (RuntimeException exception) {
                    // 构造/解码已校验；这里只记录固定类别，不回传异常正文。
                    com.huhutalk.HuhuTalk.LOGGER.warn(
                            "[HuhuTalk] ignored malformed voice upload packet: {}",
                            exception.getClass().getSimpleName());
                }
            }
        });
    }
}
