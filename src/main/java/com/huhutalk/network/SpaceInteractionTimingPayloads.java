package com.huhutalk.network;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.UUID;

public final class SpaceInteractionTimingPayloads {
    private SpaceInteractionTimingPayloads() {}

    public enum Status { OK, INVALID, FAILED, UNAVAILABLE }

    public record Request(UUID exchange, UUID owner, ResourceLocation dimension, boolean save,
                          int firstSeconds, int intervalSeconds) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_interaction_timing_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.exchange());
            buf.writeUUID(request.owner());
            buf.writeResourceLocation(request.dimension());
            buf.writeBoolean(request.save());
            buf.writeVarInt(request.firstSeconds());
            buf.writeVarInt(request.intervalSeconds());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readResourceLocation(),
                buf.readBoolean(), buf.readVarInt(), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, Status status, int firstSeconds,
                         int intervalSeconds) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_interaction_timing_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.exchange());
            buf.writeUUID(result.owner());
            buf.writeEnum(result.status());
            buf.writeVarInt(result.firstSeconds());
            buf.writeVarInt(result.intervalSeconds());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readVarInt(), buf.readVarInt()));

        @Override public Type<Result> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        var version = registrar.versioned("huhutalk-space-interaction-timing-v1").optional();
        version.playToServer(Request.TYPE, Request.CODEC, (request, context) -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            context.enqueueWork(() -> {
                if (!NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) return;
                var result = SpaceService.interactionTiming(player, request);
                if (result != null) PacketDistributor.sendToPlayer(player, result);
            });
        });
        version.playToClient(Result.TYPE, Result.CODEC, (result, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SpaceClient.receiveTiming(result, player));
            }
        });
    }
}
