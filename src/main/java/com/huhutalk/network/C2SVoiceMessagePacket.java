package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceMessageService;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * 客户端 → 服务端：一条语音请求（JSON）。
 *
 * <p>整个包只有一个受控 JSON 字段，≤ {@value VoiceProtocol#MAX_REQUEST_BYTES} 字节；
 * 没有 owner、磁盘路径、云端 voiceId 或 key。处理统一 {@code enqueueWork} 到服务端
 * 主线程，再交给 {@link VoiceMessageService}；非法 JSON/枚举/越界字段直接丢弃并记录
 * 固定类别，不回显异常消息。</p>
 *
 * <p>客户端注册由下一张卡完成；本卡只冻结协议与服务端注册。</p>
 */
public record C2SVoiceMessagePacket(String payloadJson) implements CustomPacketPayload {

    public static final Type<C2SVoiceMessagePacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "voice_message"));

    public static final StreamCodec<RegistryFriendlyByteBuf, C2SVoiceMessagePacket> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(VoiceProtocol.MAX_REQUEST_BYTES),
                    C2SVoiceMessagePacket::payloadJson,
                    C2SVoiceMessagePacket::new
            );

    public C2SVoiceMessagePacket {
        if (payloadJson == null
                || payloadJson.getBytes(StandardCharsets.UTF_8).length
                > VoiceProtocol.MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("voice request payload is null or too large");
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(C2SVoiceMessagePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            VoiceProtocol.Request request;
            try {
                request = VoiceProtocol.Request.decodeJson(packet.payloadJson());
            } catch (VoiceException exception) {
                // 请求本身不可信：没有可信 requestId，不回包，只记录固定 code。
                HuhuTalk.LOGGER.warn("[HuhuTalk] rejected voice request from {}: {}",
                        player.getUUID(), exception.code());
                return;
            }
            VoiceMessageService.handle(player, request, response -> {
                try {
                    context.reply(new S2CVoiceMessagePacket(response.toJson(), response.data()));
                } catch (RuntimeException exception) {
                    // 连接在投递窗口内失效：丢弃，不把异常内容或堆栈发给客户端。
                    HuhuTalk.LOGGER.warn("[HuhuTalk] dropped voice response for {}: {}",
                            player.getUUID(), exception.getClass().getSimpleName());
                }
            });
        });
    }
}
