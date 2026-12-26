package com.huhutalk.network;

import com.huhutalk.core.social.AutonomyService;
import com.huhutalk.core.social.SocialPolicyStore.Rhythm;
import com.huhutalk.core.social.AutonomyService.*;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.network.transport.PayloadRegistrar;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;

import java.util.UUID;

public final class AutonomyPayloads {
    private AutonomyPayloads() {}
    public record Request(UUID id, UUID group, Action action, UUID token, int groupMinutes, int privateMinutes, int spaceMinutes) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "autonomy_v2_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id()); b.writeUUID(v.group()); b.writeUtf(v.action().name()); b.writeNullable(v.token(), (out, id) -> out.writeUUID(id));
            b.writeVarInt(v.groupMinutes()); b.writeVarInt(v.privateMinutes()); b.writeVarInt(v.spaceMinutes());
        }, b -> new Request(b.readUUID(), b.readUUID(), Action.valueOf(b.readUtf()), b.readNullable(in -> in.readUUID()), b.readVarInt(), b.readVarInt(), b.readVarInt()));
        @Override public Type<Request> type() { return TYPE; }
    }
    public record Result(UUID id, UUID group, State state) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "autonomy_v2_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((b,v) -> {
            b.writeUUID(v.id()); b.writeUUID(v.group()); writeState(b,v.state());
        }, b -> new Result(b.readUUID(), b.readUUID(), readState(b)));
        @Override public Type<Result> type() { return TYPE; }
    }
    public record RequestV3(UUID id, UUID group, Action action, UUID token, int groupMinutes, int privateMinutes, int spaceMinutes) implements CustomPacketPayload {
        public static final Type<RequestV3> TYPE = new Type<>(new ResourceLocation("huhutalk", "autonomy_v3_request"));
        public static final StreamCodec<FriendlyByteBuf, RequestV3> CODEC = StreamCodec.of((b,v) ->
                Request.CODEC.encode(b, new Request(v.id(), v.group(), v.action(), v.token(), v.groupMinutes(), v.privateMinutes(), v.spaceMinutes())), b -> {
            var r = Request.CODEC.decode(b); return new RequestV3(r.id(), r.group(), r.action(), r.token(), r.groupMinutes(), r.privateMinutes(), r.spaceMinutes());
        });
        @Override public Type<RequestV3> type() { return TYPE; }
    }
    public record ResultV3(UUID id, UUID group, State state) implements CustomPacketPayload {
        public static final Type<ResultV3> TYPE = new Type<>(new ResourceLocation("huhutalk", "autonomy_v3_result"));
        public static final StreamCodec<FriendlyByteBuf, ResultV3> CODEC = StreamCodec.of((b,v) -> {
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
    private static final String VERSION = "1";
    private static final ResourceLocation V2_CHANNEL = new ResourceLocation("huhutalk", "autonomy_v2");
    private static final ResourceLocation V3_CHANNEL = new ResourceLocation("huhutalk", "autonomy_v3");

    private static boolean acceptsVersion(String version) {
        return VERSION.equals(version) || NetworkRegistry.ABSENT.version().equals(version)
                || NetworkRegistry.ACCEPTVANILLA.equals(version);
    }

    private static boolean supports(Connection connection, ResourceLocation channel) {
        if (!connection.isConnected() || !PacketTransport.supports(connection)) return false;
        if (connection.isMemoryConnection()) return true;
        var data = NetworkHooks.getConnectionData(connection);
        return data != null && VERSION.equals(data.getChannels().get(channel));
    }

    public static boolean supportsV2(Connection connection) {
        return supports(connection, V2_CHANNEL);
    }

    public static boolean supportsV3(Connection connection) {
        return supports(connection, V3_CHANNEL);
    }

    public static boolean supportsUnified(Connection connection) {
        // The group page registers these descriptors and negotiates its capability separately.
        var request = GroupPlanPayloads.RhythmRequest.TYPE.id();
        var result = GroupPlanPayloads.RhythmResult.TYPE.id();
        var registered = PacketTransport.registeredOrder();
        return supportsV3(connection) && registered.contains(request) && registered.contains(result)
                && supports(connection, request);
    }

    public static void registerServer(PayloadRegistrar registrar) {
        // Forge negotiates whole channels. These markers advertise the paired payloads
        // carried by the existing shared transport.
        NetworkRegistry.newSimpleChannel(V2_CHANNEL, () -> VERSION,
                AutonomyPayloads::acceptsVersion, AutonomyPayloads::acceptsVersion);
        NetworkRegistry.newSimpleChannel(V3_CHANNEL, () -> VERSION,
                AutonomyPayloads::acceptsVersion, AutonomyPayloads::acceptsVersion);
        registrar.playToServer(Request.TYPE, Request.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && supportsV2(player.connection.connection)) {
                Action action = request.action();
                if (action == Action.RHYTHM_SAVE || action == Action.RHYTHM_DAILY || action == Action.RHYTHM_ACTIVE
                        || AutonomyService.unifiedAction(action)) action = null;
                var state = AutonomyService.handle(player, request.group(), action, request.token(),
                        request.groupMinutes(), request.privateMinutes(), request.spaceMinutes());
                PacketDistributor.sendToPlayer(player, new Result(request.id(), request.group(), state));
            }
        }));
        registrar.playToServer(RequestV3.TYPE, RequestV3.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && supportsV3(player.connection.connection)) {
                Action action = request.action();
                if (AutonomyService.unifiedAction(action) && !supportsUnified(player.connection.connection)) action = null;
                var state = AutonomyService.handle(player, request.group(), action, request.token(),
                        request.groupMinutes(), request.privateMinutes(), request.spaceMinutes());
                PacketDistributor.sendToPlayer(player, new ResultV3(request.id(), request.group(), state));
            }
        }));
    }
}
