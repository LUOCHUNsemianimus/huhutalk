package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/** A private proactive message paired with its server archive ID. */
public record S2CMaidOutingPacket(String stableId, UUID messageId, String body) implements CustomPacketPayload {
    public static final Type<S2CMaidOutingPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "maid_outing"));
    public static final StreamCodec<FriendlyByteBuf, S2CMaidOutingPacket> STREAM_CODEC = StreamCodec.of(
            (buffer, packet) -> {
                buffer.writeUtf(packet.stableId(), 128);
                buffer.writeUUID(packet.messageId());
                buffer.writeUtf(packet.body(), 280);
            }, buffer -> new S2CMaidOutingPacket(buffer.readUtf(128), buffer.readUUID(), buffer.readUtf(280)));

    @Override
    public Type<S2CMaidOutingPacket> type() {
        return TYPE;
    }
}
