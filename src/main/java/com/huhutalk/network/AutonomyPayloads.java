package com.huhutalk.network;

import com.huhutalk.core.social.AutonomyService;
import com.huhutalk.core.social.SocialPolicyStore.Rhythm;
import com.huhutalk.core.social.AutonomyService.*;
import com.huhutalk.phone.pages.AutonomyClient;
import net.minecraft.network.FriendlyByteBuf;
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

public final class AutonomyPayloads {
    private AutonomyPayloads() {}
    public record Request(UUID id, UUID group, Action action, UUID token, int groupMinutes, int privateMinutes, int spaceMinutes) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "autonomy_v2_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id()); b.writeUUID(v.group()); b.writeUtf(v.action().name()); b.writeNullable(v.token(), (out, id) -> out.writeUUID(id));
            b.writeVarInt(v.groupMinutes()); b.writeVarInt(v.privateMinutes()); b.writeVarInt(v.spaceMinutes());
        }, b -> new Request(b.readUUID(), b.readUUID(), Action.valueOf(b.readUtf()), b.readNullable(in -> in.readUUID()), b.readVarInt(), b.readVarInt(), b.readVarInt()));
        @Override public Type<Request> type() { return TYPE; }
    }
    public record Result(UUID id, UUID group, State state) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "autonomy_v2_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id()); b.writeUUID(v.group()); writeState(b,v.state());
        }, b -> new Result(b.readUUID(), b.readUUID(), readState(b)));
        @Override public Type<Result> type() { return TYPE; }
    }
    public record RequestV3(UUID id, UUID group, Action action, UUID token, int groupMinutes, int privateMinutes, int spaceMinutes) implements CustomPacketPayload {
        public static final Type<RequestV3> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "autonomy_v3_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestV3> CODEC = StreamCodec.of((b,v) ->
                Request.CODEC.encode(b, new Request(v.id(), v.group(), v.action(), v.token(), v.groupMinutes(), v.privateMinutes(), v.spaceMinutes())), b -> {
            var r = Request.CODEC.decode(b); return new RequestV3(r.id(), r.group(), r.action(), r.token(), r.groupMinutes(), r.privateMinutes(), r.spaceMinutes());
        });
        @Override public Type<RequestV3> type() { return TYPE; }
    }
    public record ResultV3(UUID id, UUID group, State state) implements CustomPacketPayload {
        public static final Type<ResultV3> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "autonomy_v3_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ResultV3> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id()); b.writeUUID(v.group()); writeState(b, v.state());
            var m = v.state().minutes();
            b.writeNullable(m == null ? null : m.rhythm(), (out, rhythm) -> out.writeUtf(rhythm.name()));
            b.writeVarInt(m == null ? 0 : m.savedGroup()); b.writeVarInt(m == null ? 0 : m.savedPrivate());
            b.writeVarInt(m == null ? 0 : m.savedSpace()); b.writeBoolean(m != null && m.hasSavedCustom());
        }, b -> {
            UUID id = b.readUUID(), group = b.readUUID(); State s = readState(b);
            Rhythm rhythm = b.readNullable(in -> Rhythm.valueOf(in.readUtf()));
            int sg = b.readVarInt(), sp = b.readVarInt(), ss = b.readVarInt(); boolean saved = b.readBoolean();
            Minutes m = s.minutes();
            if (m != null) m = new Minutes(m.group(), m.privateChat(), m.space(), rhythm, sg, sp, ss, saved);
            return new ResultV3(id, group, new State(s.status(), s.token(), s.canManageWorld(), s.canManageMine(), s.world(), s.mine(), m,
                    s.restoreDefaultPossible(), s.notice(), s.worldRecovered(), s.paymentRecovered()));
        });
        @Override public Type<ResultV3> type() { return TYPE; }
    }
    private static void writeState(FriendlyByteBuf b, State s) {
        b.writeUtf(s.status().name()); b.writeNullable(s.token(), (out, id) -> out.writeUUID(id));
        b.writeBoolean(s.canManageWorld()); b.writeBoolean(s.canManageMine());
        b.writeNullable(s.world(), (out,w) -> { out.writeLong(w.used()); out.writeLong(w.total()); out.writeVarInt(w.limit()); out.writeLong(w.eventsUsed()); out.writeLong(w.eventsTotal()); out.writeVarInt(w.eventsLimit()); out.writeBoolean(w.unlimited()); out.writeBoolean(w.legacyUnlimited()); out.writeBoolean(w.paused()); out.writeUtf(w.reason().name()); });
        b.writeNullable(s.mine(), (out,m) -> { out.writeLong(m.used()); out.writeVarInt(m.limit()); out.writeBoolean(m.unlimited()); out.writeBoolean(m.paused()); out.writeUtf(m.reason().name()); });
        b.writeNullable(s.minutes(), (out,m) -> { out.writeVarInt(m.group()); out.writeVarInt(m.privateChat()); out.writeVarInt(m.space()); });
        b.writeBoolean(s.restoreDefaultPossible()); b.writeUtf(s.notice().name()); b.writeBoolean(s.worldRecovered()); b.writeBoolean(s.paymentRecovered());
    }
    private static State readState(FriendlyByteBuf b) {
        return new State(Status.valueOf(b.readUtf()), b.readNullable(in -> in.readUUID()), b.readBoolean(), b.readBoolean(),
                b.readNullable(in -> new World(in.readLong(),in.readLong(),in.readVarInt(),in.readLong(),in.readLong(),in.readVarInt(),in.readBoolean(),in.readBoolean(),in.readBoolean(),Reason.valueOf(in.readUtf()))),
                b.readNullable(in -> new Mine(in.readLong(),in.readVarInt(),in.readBoolean(),in.readBoolean(),Reason.valueOf(in.readUtf()))),
                b.readNullable(in -> new Minutes(in.readVarInt(),in.readVarInt(),in.readVarInt())), b.readBoolean(),Notice.valueOf(b.readUtf()), b.readBoolean(), b.readBoolean());
    }
    public static void register(PayloadRegistrar registrar) {
        var channel = registrar.versioned("huhutalk-autonomy-v2").optional();
        channel.playToServer(Request.TYPE, Request.CODEC, (r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, Request.TYPE.id()) && NetworkRegistry.hasChannel(p.connection, Result.TYPE.id())) {
                var state = AutonomyService.handle(p,r.group(),
                        r.action() == Action.RHYTHM_SAVE || r.action() == Action.RHYTHM_DAILY || r.action() == Action.RHYTHM_ACTIVE || AutonomyService.unifiedAction(r.action()) ? null : r.action(),
                        r.token(),r.groupMinutes(),r.privateMinutes(),r.spaceMinutes());
                PacketDistributor.sendToPlayer(p,new Result(r.id(),r.group(),state));
            }
        }));
        channel.playToClient(Result.TYPE, Result.CODEC, (r,ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) { var p = ctx.player(); ctx.enqueueWork(() -> AutonomyClient.receive(r,p)); }
        });
        var v3 = registrar.versioned("huhutalk-autonomy-v3").optional();
        v3.playToServer(RequestV3.TYPE, RequestV3.CODEC, (r,ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer p && NetworkRegistry.hasChannel(p.connection, RequestV3.TYPE.id()) && NetworkRegistry.hasChannel(p.connection, ResultV3.TYPE.id())) {
                var state = AutonomyService.handle(p,r.group(),AutonomyService.unifiedAction(r.action())
                        && !(NetworkRegistry.hasChannel(p.connection, GroupPlanPayloads.RhythmRequest.TYPE.id())
                        && NetworkRegistry.hasChannel(p.connection, GroupPlanPayloads.RhythmResult.TYPE.id())) ? null : r.action(),r.token(),r.groupMinutes(),r.privateMinutes(),r.spaceMinutes());
                PacketDistributor.sendToPlayer(p,new ResultV3(r.id(),r.group(),state));
            }
        }));
        v3.playToClient(ResultV3.TYPE, ResultV3.CODEC, (r,ctx) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) { var p = ctx.player(); ctx.enqueueWork(() -> AutonomyClient.receive(r,p)); }
        });
    }
}
