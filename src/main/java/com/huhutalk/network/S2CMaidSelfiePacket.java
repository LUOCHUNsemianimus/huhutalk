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
 * 服务端 → 当前主人客户端：请求为指定女仆拍一张自拍。
 *
 * <p>只承载一次有界请求，不携带图片、归档或任何视觉数据。客户端收到后必须用
 * <b>当前世界</b>按 {@code entityId} 查找实体，并交叉核对实体类型、UUID、stableId 与存活状态；
 * 任一项不匹配就拒绝，绝不使用旧图或别的实体替代。</p>
 *
 * @param stableId   会话稳定 ID
 * @param entityId   服务端女仆实体 ID（只在本世界内有意义）
 * @param entityUuid 服务端女仆实体 UUID（用于防止实体 ID 复用后拍错人）
 */
public record S2CMaidSelfiePacket(String stableId, int entityId, UUID entityUuid)
        implements CustomPacketPayload {

    public static final Type<S2CMaidSelfiePacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_selfie"));

    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidSelfiePacket> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(128),
                    S2CMaidSelfiePacket::stableId,
                    ByteBufCodecs.VAR_INT,
                    S2CMaidSelfiePacket::entityId,
                    UUIDUtil.STREAM_CODEC,
                    S2CMaidSelfiePacket::entityUuid,
                    S2CMaidSelfiePacket::new
            );

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
