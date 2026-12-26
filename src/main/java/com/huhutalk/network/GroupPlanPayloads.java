package com.huhutalk.network;

import com.huhutalk.common.chat.PaceProfile;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;
import com.huhutalk.common.chat.WorldBudgetPreset.*;

/** A read grants a short-lived single-use edit token. No account IDs or secrets on the wire. */
public final class GroupPlanPayloads {
    private GroupPlanPayloads() {}

    public static void registerServer(com.huhutalk.network.transport.PayloadRegistrar registrar) {
        java.util.function.Predicate<String> acceptsRhythm = version -> "1".equals(version)
                || net.minecraftforge.network.NetworkRegistry.ABSENT.version().equals(version)
                || net.minecraftforge.network.NetworkRegistry.ACCEPTVANILLA.equals(version);
        net.minecraftforge.network.NetworkRegistry.newSimpleChannel(
                RhythmRequest.TYPE.id(), () -> "1", acceptsRhythm, acceptsRhythm);
        net.minecraftforge.network.NetworkRegistry.newSimpleChannel(
                QuotaRhythmRequest.TYPE.id(), () -> "1", acceptsRhythm, acceptsRhythm);
        registrar.playToServer(QuotaRhythmRequest.TYPE, QuotaRhythmRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && supportsQuotaRhythm(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                com.huhutalk.core.social.GroupPlanService.handleQuotaRhythm(player, packet));
                    }
                }));
        registrar.playToServer(RhythmRequest.TYPE, RhythmRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && AutonomyPayloads.supportsUnified(player.connection.connection)) {
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                com.huhutalk.core.social.GroupPlanService.handleRhythm(player, packet));
                    }
                }));
        registrar.playToServer(RecommendedSync.TYPE, RecommendedSync.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer player
                            && com.huhutalk.network.transport.PacketTransport.supports(player.connection.connection)) {
                        var result = com.huhutalk.core.social.GroupPlanService.handleRecommended(
                                player, packet.linked(), packet.paced());
                        com.huhutalk.network.transport.PacketDistributor.sendToPlayer(player,
                                result);
                    }
                }));
    }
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
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_plan_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((b, r) -> {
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
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_plan_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((b, r) -> {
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
        public static final Type<PanelRequest> TYPE = new Type<>(new ResourceLocation("huhutalk","plan_panel_request"));
        public static final StreamCodec<FriendlyByteBuf,PanelRequest> CODEC = StreamCodec.of((b,p) -> {
            Request.CODEC.encode(b,p.request());
            b.writeNullable(p.custom(), Values::write);
        }, b -> new PanelRequest(Request.CODEC.decode(b), b.readNullable(Values::read)));
        @Override public Type<PanelRequest> type() { return TYPE; }
    }
    public record PanelResult(Result result, Values active, Values remembered) implements CustomPacketPayload {
        public static final Type<PanelResult> TYPE = new Type<>(new ResourceLocation("huhutalk","plan_panel_result"));
        public static final StreamCodec<FriendlyByteBuf,PanelResult> CODEC = StreamCodec.of((b,p) -> {
            Result.CODEC.encode(b,p.result());
            b.writeNullable(p.active(), Values::write);
            b.writeNullable(p.remembered(), Values::write);
        }, b -> new PanelResult(Result.CODEC.decode(b), b.readNullable(Values::read), b.readNullable(Values::read)));
        @Override public Type<PanelResult> type() { return TYPE; }
    }

    // Separate optional channel: older peers keep their original, group-only wire format.
    public record LinkedRequest(PanelRequest panel, boolean sync) implements CustomPacketPayload {
        public static final Type<LinkedRequest> TYPE = new Type<>(new ResourceLocation("huhutalk","linked_plan"));
        public static final StreamCodec<FriendlyByteBuf, LinkedRequest> CODEC = StreamCodec.of((b,v) -> {
            PanelRequest.CODEC.encode(b,v.panel());
            b.writeBoolean(v.sync());
        }, b -> new LinkedRequest(PanelRequest.CODEC.decode(b), b.readBoolean()));
        @Override public Type<LinkedRequest> type() { return TYPE; }
    }
    public record LinkedResult(PanelResult panel, Quote quote) implements CustomPacketPayload {
        public static final Type<LinkedResult> TYPE = new Type<>(new ResourceLocation("huhutalk","linked_result"));
        public static final StreamCodec<FriendlyByteBuf, LinkedResult> CODEC = StreamCodec.of((b,v) -> {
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
        public static final Type<PaceRequest> TYPE = new Type<>(new ResourceLocation("huhutalk","pace_request"));
        public static final StreamCodec<FriendlyByteBuf,PaceRequest> CODEC = StreamCodec.of(
                (b,v) -> LinkedRequest.CODEC.encode(b,v.linked()), b -> new PaceRequest(LinkedRequest.CODEC.decode(b)));
        @Override public Type<PaceRequest> type() { return TYPE; }
    }
    public record RecommendedSync(LinkedRequest linked, boolean paced) implements CustomPacketPayload {
        public static final Type<RecommendedSync> TYPE = new Type<>(new ResourceLocation("huhutalk","recommended_sync"));
        public static final StreamCodec<FriendlyByteBuf,RecommendedSync> CODEC = StreamCodec.of((b,v) -> {
            LinkedRequest.CODEC.encode(b,v.linked());
            b.writeBoolean(v.paced());
        }, b -> new RecommendedSync(LinkedRequest.CODEC.decode(b),b.readBoolean()));
        @Override public Type<RecommendedSync> type() { return TYPE; }
    }
    public record PaceResult(LinkedResult linked, boolean smart, PaceProfile savedPace) implements CustomPacketPayload {
        public PaceResult(LinkedResult linked, boolean smart) {
            this(linked, smart, null);
        }

        public static final Type<PaceResult> TYPE = new Type<>(new ResourceLocation("huhutalk","pace_result"));
        public static final StreamCodec<FriendlyByteBuf,PaceResult> CODEC = StreamCodec.of((b,v) -> {
            LinkedResult.CODEC.encode(b,v.linked());
            b.writeBoolean(v.smart());
            b.writeNullable(v.savedPace(), (out, pace) -> out.writeEnum(pace));
        }, b -> new PaceResult(LinkedResult.CODEC.decode(b), b.readBoolean(),
                b.readNullable(in -> in.readEnum(PaceProfile.class))));
        @Override public Type<PaceResult> type() { return TYPE; }
    }
    /** Frequency edits never carry a payment or quota change. */
    public record RhythmRequest(PanelRequest panel, int minutes, boolean raise) implements CustomPacketPayload {
        public static final Type<RhythmRequest> TYPE = new Type<>(new ResourceLocation("huhutalk","rhythm_request"));
        public static final StreamCodec<FriendlyByteBuf,RhythmRequest> CODEC = StreamCodec.of((b,v) -> {
            PanelRequest.CODEC.encode(b,v.panel());
            b.writeInt(v.minutes());
            b.writeBoolean(v.raise());
        },b -> new RhythmRequest(PanelRequest.CODEC.decode(b),b.readInt(),b.readBoolean()));
        @Override public Type<RhythmRequest> type() { return TYPE; }
    }

    /** Separate opt-in so v1 frequency-only confirmations can never increase a budget. */
    public record QuotaRhythmRequest(RhythmRequest edit, int events, int calls) implements CustomPacketPayload {
        public static final Type<QuotaRhythmRequest> TYPE = new Type<>(new ResourceLocation("huhutalk","quota_rhythm_request"));
        public static final StreamCodec<FriendlyByteBuf,QuotaRhythmRequest> CODEC = StreamCodec.of((b,v) -> {
            RhythmRequest.CODEC.encode(b,v.edit());
            b.writeInt(v.events());
            b.writeInt(v.calls());
        }, b -> new QuotaRhythmRequest(RhythmRequest.CODEC.decode(b), b.readInt(), b.readInt()));
        @Override public Type<QuotaRhythmRequest> type() { return TYPE; }
    }

    public static boolean supportsQuotaRhythm(net.minecraft.network.Connection connection) {
        if (!AutonomyPayloads.supportsUnified(connection)) return false;
        if (connection.isMemoryConnection()) return true;
        var data = net.minecraftforge.network.NetworkHooks.getConnectionData(connection);
        return data != null && "1".equals(data.getChannels().get(QuotaRhythmRequest.TYPE.id()));
    }

    public record RhythmResult(PaceResult pace, int minutes, int remembered, int floor,
                               boolean off, boolean customWorld) implements CustomPacketPayload {
        public static final Type<RhythmResult> TYPE = new Type<>(new ResourceLocation("huhutalk","rhythm_result"));
        public static final StreamCodec<FriendlyByteBuf,RhythmResult> CODEC = StreamCodec.of((b,v) -> {
            PaceResult.CODEC.encode(b,v.pace());
            b.writeInt(v.minutes());
            b.writeInt(v.remembered());
            b.writeInt(v.floor());
            b.writeBoolean(v.off());
            b.writeBoolean(v.customWorld());
        },b -> new RhythmResult(PaceResult.CODEC.decode(b),b.readInt(),b.readInt(),b.readInt(),b.readBoolean(),b.readBoolean()));
        @Override public Type<RhythmResult> type() { return TYPE; }
    }

}
