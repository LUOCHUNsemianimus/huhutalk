package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

public final class SpaceInteractionTimingPayloads {
    private SpaceInteractionTimingPayloads() {}

    public enum Status { OK, INVALID, FAILED, UNAVAILABLE }

    public record Request(UUID exchange, UUID owner, ResourceLocation dimension, boolean save,
                          int firstSeconds, int intervalSeconds) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_interaction_timing_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeResourceLocation(value.dimension());
            buf.writeBoolean(value.save());
            buf.writeVarInt(value.firstSeconds());
            buf.writeVarInt(value.intervalSeconds());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readResourceLocation(), buf.readBoolean(),
                buf.readVarInt(), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, Status status, int firstSeconds, int intervalSeconds)
            implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_interaction_timing_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeEnum(value.status());
            buf.writeVarInt(value.firstSeconds());
            buf.writeVarInt(value.intervalSeconds());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class), buf.readVarInt(), buf.readVarInt()));

        @Override public Type<Result> type() { return TYPE; }
    }
}
