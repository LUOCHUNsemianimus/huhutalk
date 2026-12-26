package com.huhutalk.network;

import com.huhutalk.network.transport.PayloadRegistrar;

import com.huhutalk.network.transport.PacketDistributor;

import com.huhutalk.network.transport.PacketTransport;

import net.minecraft.server.level.ServerPlayer;

import com.huhutalk.core.social.GroupRepairService;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;
import java.util.EnumSet;
import java.util.Set;

/** Only the selected group, aggregate checks and one opaque reference to a server-side proposal. */
public final class GroupRepairPayloads {
    private GroupRepairPayloads() {}
    public static Topic intent(String question, boolean scoped) {
        String q = question.toLowerCase(java.util.Locale.ROOT).replace(" ", "");
        if (!scoped && !q.contains("群") && !q.contains("group")) return null;
        if (q.contains("@") || q.contains("＠") || q.contains("私聊") || q.contains("privatechat")) return null;
        if (java.util.List.of("不主动","不自己","不会主动","不再主动","不发起","不开聊","没有主动","不自动发言",
                "不主动发言","neverstarts","notstarting","notproactive","doesntstart","doesn'tstart").stream().anyMatch(q::contains))
            return Topic.OPENING;
        if (java.util.List.of("不回","没回","没反应","不理","不说话","不发言","不聊天","不答","没有回复","无回复",
                "不响应","notreplying","notresponding","norepl","silent","doesn'treply","won'treply").stream().anyMatch(q::contains))
            return Topic.REPLIES;
        return null;
    }

    public enum Topic { REPLIES, OPENING }
    public enum Fix { NONE, ONE_REPLY, START, START_ONE }
    public enum Status { OK, SAVED, STALE, DENIED, BUSY, ERROR }
    public enum Check {
        DISABLED, OFF, ZERO, NO_MAIDS, ROSTER, POLICY, COOLING, ABSENT, BUSY,
        WORLD_PAUSED, WORLD_LIMIT, EVENTS, IDLE_ZERO, WAITING, ACTIVE,
        NOT_CREATOR, NOT_PAYER, UNTRUSTED, LINKED, RESPONDING, HIGH
    }

    public record Request(UUID id, UUID group, Topic topic, UUID token) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk","group_repair"));
        public static final StreamCodec<FriendlyByteBuf,Request> CODEC = StreamCodec.of((b,r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeEnum(r.topic());
            b.writeNullable(r.token(),(out,v) -> out.writeUUID(v));
        }, b -> new Request(b.readUUID(),b.readUUID(),b.readEnum(Topic.class),b.readNullable(in -> in.readUUID())));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Report(String name, Funding funding, TextState source, Set<Check> checks,
                         int available, int total, long waitSeconds, int idleSeconds, long events,
                         Fix fix, UUID token) {
        public Report { checks = Set.copyOf(checks); }
    }
    public record Result(UUID id, UUID group, Topic topic, Status status, Report data) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk","group_repair_result"));
        public static final StreamCodec<FriendlyByteBuf,Result> CODEC = StreamCodec.of((b,r) -> {
            b.writeUUID(r.id());
            b.writeUUID(r.group());
            b.writeEnum(r.topic());
            b.writeEnum(r.status());
            b.writeNullable(r.data(),(out,s) -> {
                out.writeUtf(s.name(),128);
                out.writeEnum(s.funding());
                out.writeEnum(s.source());
                for (var c : Check.values()) out.writeBoolean(s.checks().contains(c));
                out.writeVarInt(s.available());
                out.writeVarInt(s.total());
                out.writeVarLong(s.waitSeconds());
                out.writeVarInt(s.idleSeconds());
                out.writeVarLong(s.events());
                out.writeEnum(s.fix());
                out.writeNullable(s.token(),(buf,v) -> buf.writeUUID(v));
            });
        }, b -> new Result(b.readUUID(),b.readUUID(),b.readEnum(Topic.class),b.readEnum(Status.class),
                b.readNullable(in -> {
                    String name = in.readUtf(128);
                    var funding = in.readEnum(Funding.class);
                    var source = in.readEnum(TextState.class);
                    var checks = EnumSet.noneOf(Check.class);
                    for (var c : Check.values()) if (in.readBoolean()) checks.add(c);
                    return new Report(name,funding,source,checks,in.readVarInt(),in.readVarInt(),in.readVarLong(),
                            in.readVarInt(),in.readVarLong(),in.readEnum(Fix.class),in.readNullable(buf -> buf.readUUID()));
                })));
        @Override public Type<Result> type() { return TYPE; }
    }
    public static void registerServer(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && player.connection != null
                    && PacketTransport.supports(player.connection.connection)) {
                PacketDistributor.sendToPlayer(player, GroupRepairService.handle(player, packet));
            }
        }));
    }
}
