package com.huhutalk.network;

import com.huhutalk.network.transport.PayloadRegistrar;

import com.huhutalk.network.transport.PacketDistributor;

import com.huhutalk.network.transport.PacketTransport;

import net.minecraft.server.level.ServerPlayer;

import com.huhutalk.core.social.GroupChatScheduler;

import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import com.huhutalk.common.chat.GroupChat;
import java.util.List;
import java.util.UUID;

public final class GroupTracePayloads {
    private GroupTracePayloads() {}
    public static final int LIMIT = 8;
    public enum State {
        UNCONFIRMED, QUEUED, BUSY, REPLACED, WAITING, DISABLED, NO_CANDIDATE,
        MISSING_CREDENTIAL, DAILY_LIMIT, SPONSOR_DISABLED, SPONSOR_REVOKED,
        BUDGET, FAILED, CHANGED, SILENT, INVALID, PUBLISHED
    }
    public record Row(long sequence, long time, State state) {}
    public record Request(UUID id, UUID group) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk","group_trace"));
        public static final StreamCodec<FriendlyByteBuf,Request> CODEC = StreamCodec.of((b,r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
        }, b -> new Request(b.readUUID(),b.readUUID()));
        @Override public Type<Request> type() { return TYPE; }
    }
    public record Result(UUID id, UUID group, boolean available, List<Row> rows) implements CustomPacketPayload {
        public Result {
            rows = List.copyOf(rows);
            if (rows.size() > LIMIT || !available && !rows.isEmpty()) throw new IllegalArgumentException();
        }
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk","group_trace_result"));
        public static final StreamCodec<FriendlyByteBuf,Result> CODEC = StreamCodec.of((b,r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeBoolean(r.available());
            b.writeCollection(r.rows(),(out,row) -> {
                out.writeVarLong(row.sequence());
                out.writeLong(row.time());
                out.writeEnum(row.state());
            });
        }, b -> new Result(b.readUUID(), b.readUUID(), b.readBoolean(),
                b.readCollection(FriendlyByteBuf.limitValue(java.util.ArrayList::new,LIMIT),
                        buf -> new Row(buf.readVarLong(),buf.readLong(),buf.readEnum(State.class)))));
        @Override public Type<Result> type() { return TYPE; }
    }

    // No search term on the wire. Older clients still receive only the original metadata.
    public record Find(Request request) implements CustomPacketPayload {
        public static final Type<Find> TYPE = new Type<>(new ResourceLocation("huhutalk","trace_find"));
        static final StreamCodec<FriendlyByteBuf,Find> CODEC = StreamCodec.of(
                (b,r) -> Request.CODEC.encode(b,r.request()), b -> new Find(Request.CODEC.decode(b)));
        @Override public Type<Find> type() { return TYPE; }
    }

    public record Candidates(Result result, List<String> texts) implements CustomPacketPayload {
        public Candidates {
            texts = List.copyOf(texts);
            if (texts.size() != result.rows().size()) throw new IllegalArgumentException();
        }
        @Override public String toString() { return "Candidates[count="+texts.size()+"]"; }
        public static final Type<Candidates> TYPE = new Type<>(new ResourceLocation("huhutalk","trace_candidates"));
        public static final StreamCodec<FriendlyByteBuf,Candidates> CODEC = StreamCodec.of((b,r) -> {
            Result.CODEC.encode(b,r.result());
            for (String text : r.texts()) b.writeUtf(text,GroupChat.MAX_TEXT);
        }, b -> {
            var result = Result.CODEC.decode(b);
            var texts = new java.util.ArrayList<String>();
            for (var ignored : result.rows()) texts.add(b.readUtf(GroupChat.MAX_TEXT));
            return new Candidates(result,texts);
        });
        @Override public Type<Candidates> type() { return TYPE; }
    }
    public static void registerServer(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && player.connection != null
                    && PacketTransport.supports(player.connection.connection)) {
                PacketDistributor.sendToPlayer(player, GroupChatScheduler.history(player, packet));
            }
        }));
        registrar.playToServer(Find.TYPE, Find.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && player.connection != null
                    && PacketTransport.supports(player.connection.connection)) {
                PacketDistributor.sendToPlayer(player, GroupChatScheduler.candidates(player, packet.request()));
            }
        }));
    }
}
