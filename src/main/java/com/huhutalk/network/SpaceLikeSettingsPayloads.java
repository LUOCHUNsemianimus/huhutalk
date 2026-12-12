package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

public final class SpaceLikeSettingsPayloads {
    private SpaceLikeSettingsPayloads() {}

    public enum Status { OK, INVALID, FAILED, UNAVAILABLE }

    public record Request(UUID exchange, UUID owner, ResourceLocation dimension, boolean save,
                          boolean enabled, int probability, int delaySeconds, int scope) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_random_like_settings_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeResourceLocation(value.dimension());
            buf.writeBoolean(value.save());
            buf.writeBoolean(value.enabled());
            buf.writeVarInt(value.probability());
            buf.writeVarInt(value.delaySeconds());
            buf.writeVarInt(value.scope());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readResourceLocation(), buf.readBoolean(),
                buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, Status status, boolean enabled, int probability, int delaySeconds, int scope)
            implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_random_like_settings_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeEnum(value.status());
            buf.writeBoolean(value.enabled());
            buf.writeVarInt(value.probability());
            buf.writeVarInt(value.delaySeconds());
            buf.writeVarInt(value.scope());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class), buf.readBoolean(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

        @Override public Type<Result> type() { return TYPE; }
    }
}
