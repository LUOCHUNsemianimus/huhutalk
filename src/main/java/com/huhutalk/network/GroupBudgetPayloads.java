package com.huhutalk.network;

import com.huhutalk.core.social.GroupBudgetService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.phone.pages.GroupBudgetPage;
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
import com.huhutalk.common.chat.WorldBudgetPreset;

/** A read grants a short-lived single-use edit token. No account IDs or secrets on the wire. */
public final class GroupBudgetPayloads {
    private GroupBudgetPayloads() {}
    public static final UUID WORLD_ID = new UUID(0L, 0L);
    public enum Field { READ, EVENTS, CALLS, PAUSE, GROUP }
    public enum Status { OK, FORBIDDEN, STALE, INVALID, BUSY, ERROR }
    public record Request(UUID id, UUID group, UUID token, Field field, int value) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "budget_hub_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeNullable(r.token(), (out, id) -> out.writeUUID(id));
            b.writeEnum(r.field());
            b.writeInt(r.value());
        }, b -> new Request(b.readUUID(), b.readUUID(), b.readNullable(in -> in.readUUID()), b.readEnum(Field.class), b.readInt()));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record WorldRequest(Request request, WorldBudgetPreset preset) implements CustomPacketPayload {
        public static final Type<WorldRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "world_budget_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WorldRequest> CODEC = StreamCodec.of((b, r) -> {
            Request.CODEC.encode(b, r.request());
            b.writeNullable(r.preset(), (out, preset) -> out.writeEnum(preset));
        }, b -> new WorldRequest(Request.CODEC.decode(b), b.readNullable(in -> in.readEnum(WorldBudgetPreset.class))));
        @Override public Type<WorldRequest> type() { return TYPE; }
    }

    public record Model(Funding funding, TextState source, boolean configured, boolean editable,
                        boolean paused, int limit, long used) {}
    public record Snapshot(UUID token, boolean admin, int events, long eventUsed, long remaining,
                           int calls, int callUsed, boolean paused, Model model) {}
    public record Result(UUID id, UUID group, Status status, Snapshot data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "budget_hub_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeEnum(r.status());
            b.writeNullable(r.data(), (out, s) -> {
                out.writeUUID(s.token());
                out.writeBoolean(s.admin());
                out.writeInt(s.events());
                out.writeLong(s.eventUsed());
                out.writeLong(s.remaining());
                out.writeInt(s.calls());
                out.writeInt(s.callUsed());
                out.writeBoolean(s.paused());
                out.writeNullable(s.model(), (buf, m) -> {
                    buf.writeEnum(m.funding());
                    buf.writeEnum(m.source());
                    buf.writeBoolean(m.configured());
                    buf.writeBoolean(m.editable());
                    buf.writeBoolean(m.paused());
                    buf.writeInt(m.limit());
                    buf.writeLong(m.used());
                });
            });
        }, b -> new Result(b.readUUID(), b.readUUID(), b.readEnum(Status.class),
                b.readNullable(in -> new Snapshot(in.readUUID(), in.readBoolean(), in.readInt(), in.readLong(),
                        in.readLong(), in.readInt(), in.readInt(), in.readBoolean(), in.readNullable(buf ->
                        new Model(buf.readEnum(Funding.class), buf.readEnum(TextState.class), buf.readBoolean(),
                                buf.readBoolean(), buf.readBoolean(), buf.readInt(), buf.readLong()))))));
        @Override public Type<Result> type() { return TYPE; }
    }

    public record Pair(UUID id, UUID group, UUID token, WorldBudgetPreset preset) implements CustomPacketPayload {
        public static final Type<Pair> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","budget_pair"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Pair> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id());
            b.writeUUID(v.group());
            b.writeUUID(v.token());
            b.writeEnum(v.preset());
        }, b -> new Pair(b.readUUID(), b.readUUID(), b.readUUID(), b.readEnum(WorldBudgetPreset.class)));
        @Override public Type<Pair> type() { return TYPE; }
    }

    public record PacePair(Pair pair) implements CustomPacketPayload {
        public static final Type<PacePair> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","pace_pair"));
        public static final StreamCodec<RegistryFriendlyByteBuf,PacePair> CODEC=StreamCodec.of(
                (b,v) -> Pair.CODEC.encode(b,v.pair()),b -> new PacePair(Pair.CODEC.decode(b)));
        @Override public Type<PacePair> type(){return TYPE;}
    }
    /** Negotiated separately; Pair's preset names select server-owned recommendation values. */
    public record RecommendedPair(Pair pair) implements CustomPacketPayload {
        public static final Type<RecommendedPair> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "recommended_budget_pair_v1"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RecommendedPair> CODEC = StreamCodec.of(
                (b, v) -> Pair.CODEC.encode(b, v.pair()), b -> new RecommendedPair(Pair.CODEC.decode(b)));
        @Override public Type<RecommendedPair> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.versioned("huhutalk-recommended-budget-pair-v1").optional().playToServer(RecommendedPair.TYPE, RecommendedPair.CODEC,
                (r, ctx) -> ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, RecommendedPair.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection, Result.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection, (WORLD_ID.equals(r.pair().group()) ? WorldRequest.TYPE : Pair.TYPE).id()))
                        PacketDistributor.sendToPlayer(p, GroupBudgetService.handleRecommendedPair(p, r.pair()));
                }));
        registrar.versioned("huhutalk-world-budget-v1").optional().playToServer(WorldRequest.TYPE, WorldRequest.CODEC,
                (r, ctx) -> ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, WorldRequest.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection, Result.TYPE.id()))
                        PacketDistributor.sendToPlayer(p, GroupBudgetService.handleWorld(p, r));
                }));
        registrar.versioned("huhutalk-pace-pair-v1").optional().playToServer(PacePair.TYPE,PacePair.CODEC,
                (r,ctx) -> ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,PacePair.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection,Result.TYPE.id()))
                        PacketDistributor.sendToPlayer(p,GroupBudgetService.handlePacePair(p,r.pair()));
                }));
        registrar.versioned("huhutalk-budget-pair-v1").optional().playToServer(Pair.TYPE, Pair.CODEC,
                (r,ctx) -> ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,Pair.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection,Result.TYPE.id()))
                        PacketDistributor.sendToPlayer(p,GroupBudgetService.handlePair(p,r));
                }));
        var channel = registrar.versioned("huhutalk-budget-hub-v1").optional();
        channel.playToServer(Request.TYPE, Request.CODEC, (r, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection, Result.TYPE.id()))
                PacketDistributor.sendToPlayer(p, GroupBudgetService.handle(p, r));
        }));
        channel.playToClient(Result.TYPE, Result.CODEC, (r, ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = ctx.player();
                ctx.enqueueWork(() -> GroupBudgetPage.receive(r, player));
            }
        });
    }
}
