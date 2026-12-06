package com.huhutalk.network;

import com.huhutalk.client.space.GroupSpaceForwardClient;
import com.huhutalk.core.social.GroupSpaceForwardService;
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

public final class GroupSpaceForwardPayloads {
    private GroupSpaceForwardPayloads() {}

    public enum Outcome { FORWARDED, NOT_FOUND, INVALID, CONFLICT, BUSY, INTERNAL }

    public record Request(UUID id, UUID group, UUID postId) implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_space_forward_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.id());
            buf.writeUUID(request.group());
            buf.writeUUID(request.postId());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readUUID()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID id, Outcome outcome) implements CustomPacketPayload {
        public static final Type<Result> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_space_forward_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.id());
            buf.writeEnum(result.outcome());
        }, buf -> new Result(buf.readUUID(), buf.readEnum(Outcome.class)));

        @Override public Type<Result> type() { return TYPE; }
    }

    public static boolean supported(ServerPlayer player) {
        return NetworkRegistry.hasChannel(player.connection, Request.TYPE.id())
                && NetworkRegistry.hasChannel(player.connection, Result.TYPE.id());
    }

    static void register(PayloadRegistrar registrar) {
        var optional = registrar.versioned("huhutalk-group-space-forward-v1").optional();
        optional.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && supported(player)) {
                PacketDistributor.sendToPlayer(player, new Result(packet.id(), GroupSpaceForwardService.submit(player, packet)));
            }
        }));
        optional.playToClient(Result.TYPE, Result.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                context.enqueueWork(() -> GroupSpaceForwardClient.receive(packet, context.player()));
            }
        });
    }
}
