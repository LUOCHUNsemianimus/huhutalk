package com.huhutalk.network;

import com.huhutalk.core.social.GroupRepairService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.phone.pages.GroupRepairPage;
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
import java.util.EnumSet;
import java.util.Set;

/** Only the selected group, aggregate checks and one opaque reference to a server-side proposal. */
public final class GroupRepairPayloads {
    private GroupRepairPayloads() {}
    public enum Topic { REPLIES, OPENING }
    public enum Fix { NONE, ONE_REPLY, START, START_ONE }
    public enum Status { OK, SAVED, STALE, DENIED, BUSY, ERROR }
    public enum Check {
        DISABLED, OFF, ZERO, NO_MAIDS, ROSTER, POLICY, COOLING, ABSENT, BUSY,
        WORLD_PAUSED, WORLD_LIMIT, EVENTS, IDLE_ZERO, WAITING, ACTIVE,
        NOT_CREATOR, NOT_PAYER, UNTRUSTED, LINKED, RESPONDING, HIGH
    }

    public record Request(UUID id, UUID group, Topic topic, UUID token) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","group_repair"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC = StreamCodec.of((b,r) -> {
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
        public static final Type<Result> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk","group_repair_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Result> CODEC = StreamCodec.of((b,r) -> {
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

    public static void register(PayloadRegistrar registrar) {
        var channel = registrar.versioned("huhutalk-group-repair-v1").optional();
        channel.playToServer(Request.TYPE, Request.CODEC, (r, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection,Request.TYPE.id())
                    && NetworkRegistry.hasChannel(p.connection,Result.TYPE.id()))
                PacketDistributor.sendToPlayer(p,GroupRepairService.handle(p,r));
        }));
        channel.playToClient(Result.TYPE,Result.CODEC,(r,ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = ctx.player();
                ctx.enqueueWork(() -> GroupRepairPage.receive(r,player));
            }
        });
    }
}
