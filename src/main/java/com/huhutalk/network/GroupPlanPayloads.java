package com.huhutalk.network;

import com.huhutalk.core.social.GroupPlanService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.phone.pages.GroupPlanPage;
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
import com.huhutalk.common.chat.WorldBudgetPreset.*;

/** A read grants a short-lived single-use edit token. No account IDs or secrets on the wire. */
public final class GroupPlanPayloads {
    private GroupPlanPayloads() {}
    public enum Plan {
        SAVE(0,20), DAILY(120,50), ACTIVE(30,100), CUSTOM(-1,0);
        public final int delay, units;
        Plan(int delay, int units) { this.delay = delay; this.units = units; }
        public static Plan match(boolean opening, int seconds, int limit, boolean billed) {
            for (var plan : values()) {
                if (plan != CUSTOM && plan.delay == (opening ? seconds : 0) && (!billed || plan.units == limit))
                    return plan;
            }
            return CUSTOM;
        }
    }
    public enum Status { OK, DENIED, STALE, ERROR, BUSY }
    public record Request(UUID id, UUID group, UUID token, Plan plan, boolean schedule, boolean limit) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_plan_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeNullable(r.token(), (out, id) -> out.writeUUID(id));
            b.writeEnum(r.plan());
            b.writeBoolean(r.schedule());
            b.writeBoolean(r.limit());
        }, b -> new Request(b.readUUID(), b.readUUID(), b.readNullable(buf -> buf.readUUID()),
                b.readEnum(Plan.class), b.readBoolean(), b.readBoolean()));
        @Override public Type<Request> type() { return TYPE; }
    }
    public record Snapshot(UUID token, Plan current, boolean owner, boolean payer, boolean disabled,
                           Funding funding, TextState source, boolean paused, int cap, long used) {}
    public record Result(UUID id, UUID group, Status status, Snapshot data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_plan_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeEnum(r.status());
            b.writeNullable(r.data(), (out, v) -> {
                out.writeUUID(v.token());
                out.writeEnum(v.current());
                out.writeBoolean(v.owner());
                out.writeBoolean(v.payer());
                out.writeBoolean(v.disabled());
                out.writeEnum(v.funding());
                out.writeEnum(v.source());
                out.writeBoolean(v.paused());
                out.writeInt(v.cap());
                out.writeLong(v.used());
            });
        }, b -> new Result(b.readUUID(), b.readUUID(), b.readEnum(Status.class),
                b.readNullable(in -> new Snapshot(in.readUUID(), in.readEnum(Plan.class), in.readBoolean(),
                        in.readBoolean(), in.readBoolean(), in.readEnum(Funding.class), in.readEnum(TextState.class),
                        in.readBoolean(), in.readInt(), in.readLong()))));
        @Override public Type<Result> type() { return TYPE; }
    }

    /** Only numeric preferences. Zero seconds and -2 units mark unavailable remembered fields. */
    public record Values(boolean opening, int seconds, int units) {
        public boolean valid() { return seconds > 0 && units >= -1; }
        public boolean riskComparedTo(Values before) {
            return opening && (!before.opening || seconds < before.seconds)
                    || before.units >= 0 && (units < 0 || units > before.units);
        }
        public Values masked(boolean schedule, boolean limit) {
            return new Values(schedule && opening, schedule ? seconds : 0, limit ? units : -2);
        }
        public Values restore(Values active, boolean schedule, boolean limit) {
            return new Values(schedule && seconds > 0 ? opening : active.opening,
                    schedule && seconds > 0 ? seconds : active.seconds, limit && units >= -1 ? units : active.units);
        }
        private static void write(net.minecraft.network.FriendlyByteBuf b, Values v) {
            b.writeBoolean(v.opening);
            b.writeInt(v.seconds);
            b.writeInt(v.units);
        }
        private static Values read(net.minecraft.network.FriendlyByteBuf b) {
            return new Values(b.readBoolean(), b.readInt(), b.readInt());
        }
    }

    public record PanelRequest(Request request, Values custom) implements CustomPacketPayload {
        public static final Type<PanelRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","plan_panel_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf,PanelRequest> CODEC = StreamCodec.of((b,p) -> {
            Request.CODEC.encode(b,p.request());
            b.writeNullable(p.custom(), Values::write);
        }, b -> new PanelRequest(Request.CODEC.decode(b), b.readNullable(Values::read)));
        @Override public Type<PanelRequest> type() { return TYPE; }
    }
    public record PanelResult(Result result, Values active, Values remembered) implements CustomPacketPayload {
        public static final Type<PanelResult> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","plan_panel_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf,PanelResult> CODEC = StreamCodec.of((b,p) -> {
            Result.CODEC.encode(b,p.result());
            b.writeNullable(p.active(), Values::write);
            b.writeNullable(p.remembered(), Values::write);
        }, b -> new PanelResult(Result.CODEC.decode(b), b.readNullable(Values::read), b.readNullable(Values::read)));
        @Override public Type<PanelResult> type() { return TYPE; }
    }

    // Separate optional channel: older peers keep their original, group-only wire format.
    public record LinkedRequest(PanelRequest panel, boolean sync) implements CustomPacketPayload {
        public static final Type<LinkedRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","linked_plan"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LinkedRequest> CODEC = StreamCodec.of((b,v) -> {
            PanelRequest.CODEC.encode(b,v.panel());
            b.writeBoolean(v.sync());
        }, b -> new LinkedRequest(PanelRequest.CODEC.decode(b), b.readBoolean()));
        @Override public Type<LinkedRequest> type() { return TYPE; }
    }
    public record LinkedResult(PanelResult panel, Quote quote) implements CustomPacketPayload {
        public static final Type<LinkedResult> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","linked_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LinkedResult> CODEC = StreamCodec.of((b,v) -> {
            PanelResult.CODEC.encode(b,v.panel());
            b.writeNullable(v.quote(),(out,q) -> {
                out.writeInt(q.events());
                out.writeInt(q.calls());
                out.writeBoolean(q.paused());
                out.writeEnum(q.access());
            });
        }, b -> new LinkedResult(PanelResult.CODEC.decode(b), b.readNullable(in ->
                new Quote(in.readInt(), in.readInt(), in.readBoolean(), in.readEnum(Access.class)))));
        @Override public Type<LinkedResult> type() { return TYPE; }
    }

    public record PaceRequest(LinkedRequest linked) implements CustomPacketPayload {
        public static final Type<PaceRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","pace_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf,PaceRequest> CODEC = StreamCodec.of(
                (b,v) -> LinkedRequest.CODEC.encode(b,v.linked()), b -> new PaceRequest(LinkedRequest.CODEC.decode(b)));
        @Override public Type<PaceRequest> type() { return TYPE; }
    }
    public record RecommendedSync(LinkedRequest linked, boolean paced) implements CustomPacketPayload {
        public static final Type<RecommendedSync> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","recommended_sync"));
        public static final StreamCodec<RegistryFriendlyByteBuf,RecommendedSync> CODEC = StreamCodec.of((b,v) -> {
            LinkedRequest.CODEC.encode(b,v.linked());
            b.writeBoolean(v.paced());
        }, b -> new RecommendedSync(LinkedRequest.CODEC.decode(b),b.readBoolean()));
        @Override public Type<RecommendedSync> type() { return TYPE; }
    }
    public record PaceResult(LinkedResult linked,boolean smart) implements CustomPacketPayload {
        public static final Type<PaceResult> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","pace_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf,PaceResult> CODEC = StreamCodec.of((b,v) -> {
            LinkedResult.CODEC.encode(b,v.linked());
            b.writeBoolean(v.smart());
        },b -> new PaceResult(LinkedResult.CODEC.decode(b),b.readBoolean()));
        @Override public Type<PaceResult> type() { return TYPE; }
    }
    /** Frequency edits never carry a payment or quota change. */
    public record RhythmRequest(PanelRequest panel, int minutes, boolean raise) implements CustomPacketPayload {
        public static final Type<RhythmRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","rhythm_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf,RhythmRequest> CODEC = StreamCodec.of((b,v) -> {
            PanelRequest.CODEC.encode(b,v.panel());
            b.writeInt(v.minutes());
            b.writeBoolean(v.raise());
        },b -> new RhythmRequest(PanelRequest.CODEC.decode(b),b.readInt(),b.readBoolean()));
        @Override public Type<RhythmRequest> type() { return TYPE; }
    }

    /** Separate opt-in so v1 frequency-only confirmations can never increase a budget. */
    public record QuotaRhythmRequest(RhythmRequest edit, int events, int calls) implements CustomPacketPayload {
        public static final Type<QuotaRhythmRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","quota_rhythm_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf,QuotaRhythmRequest> CODEC = StreamCodec.of((b,v) -> {
            RhythmRequest.CODEC.encode(b,v.edit());
            b.writeInt(v.events());
            b.writeInt(v.calls());
        }, b -> new QuotaRhythmRequest(RhythmRequest.CODEC.decode(b), b.readInt(), b.readInt()));
        @Override public Type<QuotaRhythmRequest> type() { return TYPE; }
    }

    public record RhythmResult(PaceResult pace, int minutes, int remembered, int floor,
                               boolean off, boolean customWorld) implements CustomPacketPayload {
        public static final Type<RhythmResult> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","rhythm_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf,RhythmResult> CODEC = StreamCodec.of((b,v) -> {
            PaceResult.CODEC.encode(b,v.pace());
            b.writeInt(v.minutes());
            b.writeInt(v.remembered());
            b.writeInt(v.floor());
            b.writeBoolean(v.off());
            b.writeBoolean(v.customWorld());
        },b -> new RhythmResult(PaceResult.CODEC.decode(b),b.readInt(),b.readInt(),b.readInt(),b.readBoolean(),b.readBoolean()));
        @Override public Type<RhythmResult> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        var rhythm = registrar.versioned("huhutalk-group-rhythm-v1").optional();
        registrar.versioned("huhutalk-quota-rhythm-v1").optional().playToServer(
                QuotaRhythmRequest.TYPE, QuotaRhythmRequest.CODEC, (r,ctx) -> ctx.enqueueWork(() -> {
                    if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,QuotaRhythmRequest.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection,RhythmRequest.TYPE.id())
                            && NetworkRegistry.hasChannel(p.connection,RhythmResult.TYPE.id()))
                        PacketDistributor.sendToPlayer(p,GroupPlanService.handleQuotaRhythm(p,r));
                }));
        rhythm.playToServer(RhythmRequest.TYPE,RhythmRequest.CODEC,(r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,RhythmRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,RhythmResult.TYPE.id()))
                PacketDistributor.sendToPlayer(p,GroupPlanService.handleRhythm(p,r));
        }));
        rhythm.playToClient(RhythmResult.TYPE,RhythmResult.CODEC,(r,ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = ctx.player();
                ctx.enqueueWork(() -> com.huhutalk.phone.pages.GroupPlanPanel.receiveRhythm(r,player));
            }
        });
        var recommended = registrar.versioned("huhutalk-recommended-sync-v1").optional();
        recommended.playToServer(RecommendedSync.TYPE,RecommendedSync.CODEC,(r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && r.linked().sync()
                    && NetworkRegistry.hasChannel(p.connection,RecommendedSync.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,LinkedRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,LinkedResult.TYPE.id())
                    && (!r.paced() || NetworkRegistry.hasChannel(p.connection,PaceRequest.TYPE.id())
                        && NetworkRegistry.hasChannel(p.connection,PaceResult.TYPE.id()))) {
                var result = GroupPlanService.handleRecommended(p,r.linked(),r.paced());
                if (r.paced()) PacketDistributor.sendToPlayer(p,new PaceResult(result.linked(),result.smart()));
                else PacketDistributor.sendToPlayer(p,result.linked());
            }
        }));
        var pace = registrar.versioned("huhutalk-pace-v1").optional();
        pace.playToServer(PaceRequest.TYPE,PaceRequest.CODEC,(r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,PaceRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,PaceResult.TYPE.id()))
                PacketDistributor.sendToPlayer(p,GroupPlanService.handlePaced(p,r.linked()));
        }));
        pace.playToClient(PaceResult.TYPE,PaceResult.CODEC,(r,ctx) -> {
            if (FMLEnvironment.dist==Dist.CLIENT) {
                var player=ctx.player();
                ctx.enqueueWork(() -> com.huhutalk.phone.pages.GroupPlanPanel.receivePaced(r,player));
            }
        });
        var linked = registrar.versioned("huhutalk-linked-plan-v1").optional();
        linked.playToServer(LinkedRequest.TYPE, LinkedRequest.CODEC, (r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,LinkedRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,LinkedResult.TYPE.id()))
                PacketDistributor.sendToPlayer(p,GroupPlanService.handleLinked(p,r));
        }));
        linked.playToClient(LinkedResult.TYPE, LinkedResult.CODEC, (r,ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = ctx.player();
                ctx.enqueueWork(() -> com.huhutalk.phone.pages.GroupPlanPanel.receiveLinked(r,player));
            }
        });
        var panel = registrar.versioned("huhutalk-plan-panel-v1").optional();
        panel.playToServer(PanelRequest.TYPE, PanelRequest.CODEC, (r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,PanelRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,PanelResult.TYPE.id()))
                PacketDistributor.sendToPlayer(p,GroupPlanService.handlePanel(p,r));
        }));
        panel.playToClient(PanelResult.TYPE, PanelResult.CODEC, (r,ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = ctx.player();
                ctx.enqueueWork(() -> com.huhutalk.phone.pages.GroupPlanPanel.receive(r,player));
            }
        });
        var channel = registrar.versioned("huhutalk-group-plan-v1").optional();
        channel.playToServer(Request.TYPE, Request.CODEC, (r, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection, Result.TYPE.id()))
                PacketDistributor.sendToPlayer(p, GroupPlanService.handle(p, r));
        }));
        channel.playToClient(Result.TYPE, Result.CODEC, (r, ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = ctx.player();
                ctx.enqueueWork(() -> GroupPlanPage.receive(r, player));
            }
        });
    }
}
