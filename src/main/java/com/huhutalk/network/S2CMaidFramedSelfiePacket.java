package com.huhutalk.network;

import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 服务端 → 当前主人客户端：请求为指定女仆拍一张带取景选项的自拍。
 *
 * <p>只承载一次有界请求与取景/滚转选项，不携带图片、归档或任何视觉数据。
 * 客户端收到后仍沿用旧请求的当前世界/实体校验：
 * 按 {@code entityId} 查找实体，交叉核对类型、UUID、stableId 与存活状态；取景标识未知时
 * 明确失败，绝不静默退回别的构图。</p>
 *
 * <p>旧无参自拍继续使用 {@link S2CMaidSelfiePacket}，本包只在服务端确认客户端已注册
 * 该通道后发送。</p>
 *
 * @param stableId   会话稳定 ID
 * @param entityId   服务端女仆实体 ID（只在本世界内有意义）
 * @param entityUuid 服务端女仆实体 UUID（用于防止实体 ID 复用后拍错人）
 * @param framing    {@code MaidSelfieFraming} 的稳定小写标识
 * @param roll       每张照片的相对滚转增量，已由服务端限制为 {@code +/-10}
 */
public record S2CMaidFramedSelfiePacket(String stableId, int entityId, UUID entityUuid,
                                        String framing, int roll)
        implements CustomPacketPayload {

    public static final Type<S2CMaidFramedSelfiePacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_framed_selfie"));

    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidFramedSelfiePacket> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(128),
                    S2CMaidFramedSelfiePacket::stableId,
                    ByteBufCodecs.VAR_INT,
                    S2CMaidFramedSelfiePacket::entityId,
                    UUIDUtil.STREAM_CODEC,
                    S2CMaidFramedSelfiePacket::entityUuid,
                    ByteBufCodecs.stringUtf8(32),
                    S2CMaidFramedSelfiePacket::framing,
                    ByteBufCodecs.VAR_INT,
                    S2CMaidFramedSelfiePacket::roll,
                    S2CMaidFramedSelfiePacket::new
            );

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
