package com.huhutalk.network;

import com.huhutalk.network.transport.PayloadRegistrar;

import com.huhutalk.network.transport.PacketDistributor;

import com.huhutalk.network.transport.PacketTransport;

import net.minecraft.server.level.ServerPlayer;

import com.huhutalk.core.social.GroupChatScheduler;

import java.io.IOException;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Optional, membership-scoped read. No group text, keys or member identities cross this channel. */
public final class GroupDiagnosticPayloads {
    private GroupDiagnosticPayloads() {}

    public record Request(UUID id, UUID group) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_diagnostic_read"));
        static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
        }, b -> new Request(b.readUUID(), b.readUUID()));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Snapshot(int players, Funding funding, TextState source, boolean disabled, int replies,
                           boolean opening, int starters, boolean worldBudget, boolean events, long seconds) {}

    public record Result(UUID id, UUID group, Snapshot data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_diagnostic_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeNullable(r.data(), (out, s) -> {
                out.writeVarInt(s.players());
                out.writeEnum(s.funding());
                out.writeEnum(s.source());
                out.writeBoolean(s.disabled());
                out.writeVarInt(s.replies());
                out.writeBoolean(s.opening());
                out.writeVarInt(s.starters());
                out.writeBoolean(s.worldBudget());
                out.writeBoolean(s.events());
                out.writeVarLong(s.seconds());
            });
        }, b -> new Result(b.readUUID(), b.readUUID(), b.readNullable(in -> new Snapshot(
                in.readVarInt(), in.readEnum(Funding.class), in.readEnum(TextState.class), in.readBoolean(),
                in.readVarInt(), in.readBoolean(), in.readVarInt(), in.readBoolean(), in.readBoolean(), in.readVarLong()))));
        @Override public Type<Result> type() { return TYPE; }
    }
    private static final java.util.Map<ServerPlayer, Long> lastRead = new java.util.WeakHashMap<>();

    private static Snapshot read(ServerPlayer player, UUID group) {
        long now = System.nanoTime();
        Long last = lastRead.get(player);
        if (last != null && now - last < 200_000_000L) return null;
        lastRead.put(player, now);
        try {
            return GroupChatScheduler.diagnose(player, group);
        } catch (IOException | SecurityException | IllegalStateException | IllegalArgumentException unavailable) {
            return null;
        }
    }

    public static void registerServer(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && player.connection != null
                    && PacketTransport.supports(player.connection.connection)) {
                PacketDistributor.sendToPlayer(player, new Result(packet.id(), packet.group(), read(player, packet.group())));
            }
        }));
    }
}
