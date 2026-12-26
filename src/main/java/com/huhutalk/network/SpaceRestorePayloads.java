package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

public final class SpaceRestorePayloads {
    private SpaceRestorePayloads() {}

    public record Request(UUID exchange, UUID owner, ResourceLocation dimension) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_participation_restore"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeResourceLocation(value.dimension());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readResourceLocation()));

        @Override public Type<Request> type() { return TYPE; }
    }
}
