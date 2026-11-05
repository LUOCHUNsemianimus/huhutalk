package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceException;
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
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "voice_call"));

    public static final StreamCodec<RegistryFriendlyByteBuf, C2SVoiceCallPacket> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(VoiceCallProtocol.MAX_REQUEST_BYTES),
                    C2SVoiceCallPacket::payloadJson,
                    C2SVoiceCallPacket::new
            );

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

    public static void handle(C2SVoiceCallPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            VoiceCallProtocol.Request request;
            try {
                request = VoiceCallProtocol.Request.decodeJson(packet.payloadJson());
            } catch (VoiceException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] rejected voice call request from {}: {}",
                        player.getUUID(), exception.code());
                return;
            }
            VoiceCallService.handle(player, request);
        });
    }
}
