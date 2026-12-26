package com.huhutalk.network;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;
import com.huhutalk.common.chat.WorldBudgetPreset;

/** A read grants a short-lived single-use edit token. No account IDs or secrets on the wire. */
public final class GroupBudgetPayloads {
    private GroupBudgetPayloads() {}
    public static final UUID WORLD_ID = new UUID(0L, 0L);
    public enum Field { READ, EVENTS, CALLS, PAUSE, GROUP }
    public enum Status { OK, FORBIDDEN, STALE, INVALID, BUSY, ERROR }
    public record Request(UUID id, UUID group, UUID token, Field field, int value) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "budget_hub_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((b, r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeNullable(r.token(), (out, id) -> out.writeUUID(id));
            b.writeEnum(r.field());
            b.writeInt(r.value());
        }, b -> new Request(b.readUUID(), b.readUUID(), b.readNullable(in -> in.readUUID()), b.readEnum(Field.class), b.readInt()));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record WorldRequest(Request request, WorldBudgetPreset preset) implements CustomPacketPayload {
        public static final Type<WorldRequest> TYPE = new Type<>(new ResourceLocation("huhutalk", "world_budget_request"));
        public static final StreamCodec<FriendlyByteBuf, WorldRequest> CODEC = StreamCodec.of((b, r) -> {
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
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "budget_hub_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((b, r) -> {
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
        public static final Type<Pair> TYPE = new Type<>(new ResourceLocation("huhutalk","budget_pair"));
        public static final StreamCodec<FriendlyByteBuf,Pair> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id());
            b.writeUUID(v.group());
            b.writeUUID(v.token());
            b.writeEnum(v.preset());
        }, b -> new Pair(b.readUUID(), b.readUUID(), b.readUUID(), b.readEnum(WorldBudgetPreset.class)));
        @Override public Type<Pair> type() { return TYPE; }
    }

    public record PacePair(Pair pair) implements CustomPacketPayload {
        public static final Type<PacePair> TYPE = new Type<>(new ResourceLocation("huhutalk","pace_pair"));
        public static final StreamCodec<FriendlyByteBuf,PacePair> CODEC=StreamCodec.of(
                (b,v) -> Pair.CODEC.encode(b,v.pair()),b -> new PacePair(Pair.CODEC.decode(b)));
        @Override public Type<PacePair> type(){return TYPE;}
    }
    /** Negotiated separately; Pair's preset names select server-owned recommendation values. */
    public record RecommendedPair(Pair pair) implements CustomPacketPayload {
        public static final Type<RecommendedPair> TYPE = new Type<>(new ResourceLocation("huhutalk", "recommended_budget_pair_v1"));
        public static final StreamCodec<FriendlyByteBuf, RecommendedPair> CODEC = StreamCodec.of(
                (b, v) -> Pair.CODEC.encode(b, v.pair()), b -> new RecommendedPair(Pair.CODEC.decode(b)));
        @Override public Type<RecommendedPair> type() { return TYPE; }
    }
}
