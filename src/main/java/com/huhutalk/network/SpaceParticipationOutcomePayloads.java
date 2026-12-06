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

import java.util.List;
import java.util.UUID;

import com.huhutalk.network.S2CSpacePacket.ReminderOutcome;
import com.huhutalk.network.S2CSpacePacket.ReminderRow;

public final class SpaceParticipationOutcomePayloads {
    private SpaceParticipationOutcomePayloads() {}

    public static final int PAGE_SIZE = 128;

    public enum Status { OK, FAILED, UNAVAILABLE }

    public record Request(UUID exchange, UUID postId, int cursor) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_participation_outcomes_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.exchange());
            buf.writeUUID(request.postId());
            buf.writeVarInt(request.cursor());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, UUID postId, int cursor, Status status,
                         int nextCursor, List<ReminderRow> rows) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_participation_outcomes_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.exchange());
            buf.writeUUID(result.owner());
            buf.writeUUID(result.postId());
            buf.writeVarInt(result.cursor());
            buf.writeEnum(result.status());
            buf.writeVarInt(result.nextCursor());
            buf.writeCollection(result.rows(), (b, row) -> {
                b.writeUtf(row.maid(), 128);
                b.writeUtf(row.name(), 128);
                b.writeEnum(row.outcome());
            });
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readUUID(), buf.readVarInt(),
                buf.readEnum(Status.class), buf.readVarInt(), buf.readCollection(
                        net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, PAGE_SIZE),
                        b -> new ReminderRow(b.readUtf(128), b.readUtf(128), b.readEnum(ReminderOutcome.class)))));

        @Override public Type<Result> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        var version = registrar.versioned("huhutalk-space-participation-outcomes-v1").optional();
        version.playToServer(Request.TYPE, Request.CODEC, (request, context) -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            context.enqueueWork(() -> {
                if (!NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) return;
                var result = SpaceService.participationOutcomes(player, request);
                if (result != null) PacketDistributor.sendToPlayer(player, result);
            });
        });
        version.playToClient(Result.TYPE, Result.CODEC, (result, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SpaceClient.receiveParticipationOutcomes(result, player));
            }
        });
    }
}
