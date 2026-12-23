package com.huhutalk.network;

import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.phone.pages.GroupDiagnostics;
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

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Optional, membership-scoped read. No group text, keys or member identities cross this channel. */
public final class GroupDiagnosticPayloads {
    private GroupDiagnosticPayloads() {}
    private static final Map<ServerPlayer, Long> lastRead = new WeakHashMap<>();

    public record Request(UUID id, UUID group) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_diagnostic_read"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
        }, b -> new Request(b.readUUID(), b.readUUID()));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Snapshot(int players, Funding funding, TextState source, boolean disabled, int replies,
                           boolean opening, int starters, boolean worldBudget, boolean events, long seconds) {}

    public record Result(UUID id, UUID group, Snapshot data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_diagnostic_result"));
        static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((b, r) -> {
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

    public static void register(PayloadRegistrar registrar) {
        var channel = registrar.versioned("huhutalk-group-diagnostic-v1").optional();
        channel.playToServer(Request.TYPE, Request.CODEC, (r, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, Result.TYPE.id()))
                PacketDistributor.sendToPlayer(p, new Result(r.id(), r.group(), read(p, r.group())));
        }));
        channel.playToClient(Result.TYPE, Result.CODEC, (r, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupDiagnostics.receive(r, player));
            }
        });
    }
}
