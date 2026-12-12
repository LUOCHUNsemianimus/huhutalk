package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

public record S2CMaidFramedSelfiePacket(String maid, int entityId, UUID entityUuid, UUID owner,
                                      String framing, int roll, boolean farm) implements CustomPacketPayload {
    public static final Type<S2CMaidFramedSelfiePacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "maid_framed_selfie"));
    public static final StreamCodec<FriendlyByteBuf, S2CMaidFramedSelfiePacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeUtf(packet.maid(), 128);
                buf.writeVarInt(packet.entityId());
                buf.writeUUID(packet.entityUuid());
                buf.writeUUID(packet.owner());
                buf.writeUtf(packet.framing(), 32);
                buf.writeInt(packet.roll());
                buf.writeBoolean(packet.farm());
            },
            buf -> new S2CMaidFramedSelfiePacket(buf.readUtf(128), buf.readVarInt(), buf.readUUID(),
                    buf.readUUID(), buf.readUtf(32), buf.readInt(), buf.readBoolean()));

    @Override public Type<S2CMaidFramedSelfiePacket> type() { return TYPE; }
}
