package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.AutonomySnapshot;
import com.huhutalk.common.chat.GroupChat.AutonomySource;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.phone.pages.GroupChatPage;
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

public final class GroupAutonomyPayloads {
    private GroupAutonomyPayloads() {}

    // No expected snapshot means read. A snapshot with no replacement means restore.
    public record Request(UUID id, UUID group, AutonomySnapshot expected, AutonomyProfile next)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_autonomy_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.id());
            buf.writeUUID(request.group());
            buf.writeNullable(request.expected(), GroupAutonomyPayloads::writeSnapshot);
            buf.writeNullable(request.next(), GroupAutonomyPayloads::writeProfile);
        }, buf -> new Request(buf.readUUID(), buf.readUUID(),
                buf.readNullable(GroupAutonomyPayloads::readSnapshot),
                buf.readNullable(GroupAutonomyPayloads::readProfile)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID id, UUID group, Status status, AutonomySnapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<Result> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_autonomy_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.id());
            buf.writeUUID(result.group());
            buf.writeEnum(result.status());
            buf.writeNullable(result.snapshot(), GroupAutonomyPayloads::writeSnapshot);
            buf.writeBoolean(result.canEdit());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupAutonomyPayloads::readSnapshot), buf.readBoolean()));

        @Override public Type<Result> type() { return TYPE; }
    }

    public enum WaitPolicy { HOLD, RESUME_SAME_SPONSOR, START_NEW_TOPIC }

    public record WaitPolicySnapshot(long version, WaitPolicy policy) {}

    public record WaitPolicyRequest(UUID id, UUID group, Long expectedVersion, WaitPolicy policy)
            implements CustomPacketPayload {
        public static final Type<WaitPolicyRequest> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_high_wait_policy_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WaitPolicyRequest> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeNullable(value.expectedVersion(), net.minecraft.network.FriendlyByteBuf::writeVarLong);
            buf.writeNullable(value.policy(), net.minecraft.network.FriendlyByteBuf::writeEnum);
        }, buf -> new WaitPolicyRequest(buf.readUUID(), buf.readUUID(),
                buf.readNullable(net.minecraft.network.FriendlyByteBuf::readVarLong),
                buf.readNullable(input -> input.readEnum(WaitPolicy.class))));
        @Override public Type<WaitPolicyRequest> type() { return TYPE; }
    }

    public record WaitPolicyResult(UUID id, UUID group, Status status, WaitPolicySnapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<WaitPolicyResult> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_high_wait_policy_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, WaitPolicyResult> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeEnum(value.status());
            buf.writeNullable(value.snapshot(), (output, snapshot) -> {
                output.writeVarLong(snapshot.version());
                output.writeEnum(snapshot.policy());
            });
            buf.writeBoolean(value.canEdit());
        }, buf -> new WaitPolicyResult(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(input -> new WaitPolicySnapshot(input.readVarLong(), input.readEnum(WaitPolicy.class))),
                buf.readBoolean()));
        @Override public Type<WaitPolicyResult> type() { return TYPE; }
    }

    public enum CadenceSource { DEFAULT, WORLD, GROUP }

    public record CadenceSnapshot(int seconds, CadenceSource source) {
        public CadenceSnapshot {
            if (seconds <= 0 || source == null || (source == CadenceSource.DEFAULT && seconds != 2)) {
                throw new IllegalArgumentException("Invalid high cadence snapshot");
            }
        }
    }

    public record CadenceRequest(UUID id, UUID group, CadenceSnapshot expected, Integer seconds) implements CustomPacketPayload {
        public static final Type<CadenceRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_high_cadence_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, CadenceRequest> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeNullable(value.expected(), GroupAutonomyPayloads::writeCadence);
            buf.writeNullable(value.seconds(), (out, seconds) -> out.writeVarInt(seconds));
        }, buf -> new CadenceRequest(buf.readUUID(), buf.readUUID(), buf.readNullable(GroupAutonomyPayloads::readCadence),
                buf.readNullable(in -> in.readVarInt())));
        @Override public Type<CadenceRequest> type() { return TYPE; }
    }

    public record CadenceResult(UUID id, UUID group, Status status, CadenceSnapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<CadenceResult> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_high_cadence_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, CadenceResult> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeEnum(value.status());
            buf.writeNullable(value.snapshot(), GroupAutonomyPayloads::writeCadence);
            buf.writeBoolean(value.canEdit());
        }, buf -> new CadenceResult(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupAutonomyPayloads::readCadence), buf.readBoolean()));
        @Override public Type<CadenceResult> type() { return TYPE; }
    }

    private static void writeCadence(net.minecraft.network.FriendlyByteBuf buf, CadenceSnapshot value) {
        buf.writeVarInt(value.seconds());
        buf.writeEnum(value.source());
    }

    private static CadenceSnapshot readCadence(net.minecraft.network.FriendlyByteBuf buf) {
        return new CadenceSnapshot(buf.readVarInt(), buf.readEnum(CadenceSource.class));
    }

    public record HighSnapshot(boolean enabled, boolean effective, boolean disabled) {}

    public record HighRequest(UUID id, UUID group, HighSnapshot expected, Boolean next) implements CustomPacketPayload {
        public static final Type<HighRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_high_budget_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, HighRequest> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeNullable(value.expected(), GroupAutonomyPayloads::writeHigh);
            buf.writeNullable(value.next(), (b, v) -> b.writeBoolean(v));
        }, buf -> new HighRequest(buf.readUUID(), buf.readUUID(), buf.readNullable(GroupAutonomyPayloads::readHigh),
                buf.readNullable(b -> b.readBoolean())));
        @Override public Type<HighRequest> type() { return TYPE; }
    }

    public record HighResult(UUID id, UUID group, Status status, HighSnapshot snapshot, boolean canEdit) implements CustomPacketPayload {
        public static final Type<HighResult> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_high_budget_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, HighResult> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeEnum(value.status());
            buf.writeNullable(value.snapshot(), GroupAutonomyPayloads::writeHigh);
            buf.writeBoolean(value.canEdit());
        }, buf -> new HighResult(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupAutonomyPayloads::readHigh), buf.readBoolean()));
        @Override public Type<HighResult> type() { return TYPE; }
    }

    private static void writeHigh(net.minecraft.network.FriendlyByteBuf buf, HighSnapshot value) {
        buf.writeBoolean(value.enabled());
        buf.writeBoolean(value.effective());
        buf.writeBoolean(value.disabled());
    }
    private static HighSnapshot readHigh(net.minecraft.network.FriendlyByteBuf buf) {
        return new HighSnapshot(buf.readBoolean(), buf.readBoolean(), buf.readBoolean());
    }

    public enum IdleSource { IDLE_OVERRIDE, TEXT_FALLBACK, LEGACY_SINGLE }

    public record IdleSnapshot(TextProfile profile, IdleSource source, boolean enabled, boolean disabled) {}

    // No expected snapshot means read. A snapshot with no replacement means restore.
    public record IdleRequest(UUID id, UUID group, IdleSnapshot expected, TextProfile next)
            implements CustomPacketPayload {
        public static final Type<IdleRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_idle_quota_v1_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, IdleRequest> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.id());
            buf.writeUUID(request.group());
            buf.writeNullable(request.expected(), GroupAutonomyPayloads::writeIdleSnapshot);
            buf.writeNullable(request.next(), GroupAutonomyPayloads::writeIdleProfile);
        }, buf -> new IdleRequest(buf.readUUID(), buf.readUUID(),
                buf.readNullable(GroupAutonomyPayloads::readIdleSnapshot),
                buf.readNullable(GroupAutonomyPayloads::readIdleProfile)));

        @Override public Type<IdleRequest> type() { return TYPE; }
    }

    public record IdleResult(UUID id, UUID group, Status status, IdleSnapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<IdleResult> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_idle_quota_v1_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, IdleResult> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.id());
            buf.writeUUID(result.group());
            buf.writeEnum(result.status());
            buf.writeNullable(result.snapshot(), GroupAutonomyPayloads::writeIdleSnapshot);
            buf.writeBoolean(result.canEdit());
        }, buf -> new IdleResult(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupAutonomyPayloads::readIdleSnapshot), buf.readBoolean()));

        @Override public Type<IdleResult> type() { return TYPE; }
    }

    public record CreateGreetingRequest(GroupChatPayloads.Request request) implements CustomPacketPayload {
        public static final Type<CreateGreetingRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_create_greeting_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, CreateGreetingRequest> CODEC = StreamCodec.of(
                (buf, value) -> GroupChatPayloads.Request.CODEC.encode(buf, value.request()),
                buf -> new CreateGreetingRequest(GroupChatPayloads.Request.CODEC.decode(buf)));

        @Override public Type<CreateGreetingRequest> type() { return TYPE; }
    }

    public record IdleRosterRequest(GroupOrdinaryParticipationPayloads.Request request) implements CustomPacketPayload {
        public static final Type<IdleRosterRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_idle_roster_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, IdleRosterRequest> CODEC = StreamCodec.of(
                (buf, value) -> GroupOrdinaryParticipationPayloads.Request.CODEC.encode(buf, value.request()),
                buf -> new IdleRosterRequest(GroupOrdinaryParticipationPayloads.Request.CODEC.decode(buf)));

        @Override public Type<IdleRosterRequest> type() { return TYPE; }
    }

    public record IdleRosterResult(GroupOrdinaryParticipationPayloads.Result result) implements CustomPacketPayload {
        public static final Type<IdleRosterResult> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_idle_roster_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, IdleRosterResult> CODEC = StreamCodec.of(
                (buf, value) -> GroupOrdinaryParticipationPayloads.Result.CODEC.encode(buf, value.result()),
                buf -> new IdleRosterResult(GroupOrdinaryParticipationPayloads.Result.CODEC.decode(buf)));

        @Override public Type<IdleRosterResult> type() { return TYPE; }
    }

    private static IdleRosterResult idleRoster(ServerPlayer player, GroupOrdinaryParticipationPayloads.Request request) {
        Status status;
        try {
            var state = GroupChatService.idleParticipation(player, request.group(), request.change());
            var snapshot = new GroupOrdinaryParticipationPayloads.Snapshot(state);
            return new IdleRosterResult(new GroupOrdinaryParticipationPayloads.Result(
                    request.id(), request.group(), Status.OK, snapshot));
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException conflict) {
            status = Status.CONFLICT;
        } catch (java.io.IOException failure) {
            com.huhutalk.HuhuTalk.LOGGER.warn("Could not process group idle roster for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new IdleRosterResult(new GroupOrdinaryParticipationPayloads.Result(request.id(), request.group(), status, null));
    }

    public record HistoryProfile(int compressionTokens, int recentMessages) {
        public static final int MIN_TOKENS = 2048;
        public static final int MAX_TOKENS = 65536;
        public static final int MIN_RECENT = 8;
        public static final int MAX_RECENT = 128;

        public boolean valid() {
            return (compressionTokens == 0 || compressionTokens >= MIN_TOKENS && compressionTokens <= MAX_TOKENS)
                    && recentMessages >= MIN_RECENT && recentMessages <= MAX_RECENT;
        }
    }

    public record HistorySnapshot(long version, HistoryProfile profile) {}

    public record HistoryRequest(UUID id, UUID group, Long expectedVersion, HistoryProfile next)
            implements CustomPacketPayload {
        public static final Type<HistoryRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_history_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, HistoryRequest> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.id());
            buf.writeUUID(packet.group());
            buf.writeNullable(packet.expectedVersion(), (out, version) -> out.writeVarLong(version));
            buf.writeNullable(packet.next(), GroupAutonomyPayloads::writeHistory);
        }, buf -> new HistoryRequest(buf.readUUID(), buf.readUUID(),
                buf.readNullable(in -> in.readVarLong()), buf.readNullable(GroupAutonomyPayloads::readHistory)));

        @Override public Type<HistoryRequest> type() { return TYPE; }
    }

    public record HistoryResult(UUID id, UUID group, Status status, HistorySnapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<HistoryResult> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_history_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, HistoryResult> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.id());
            buf.writeUUID(packet.group());
            buf.writeEnum(packet.status());
            buf.writeNullable(packet.snapshot(), (out, snapshot) -> {
                out.writeVarLong(snapshot.version());
                writeHistory(out, snapshot.profile());
            });
            buf.writeBoolean(packet.canEdit());
        }, buf -> new HistoryResult(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(in -> new HistorySnapshot(in.readVarLong(), readHistory(in))), buf.readBoolean()));

        @Override public Type<HistoryResult> type() { return TYPE; }
    }

    private static void writeHistory(net.minecraft.network.FriendlyByteBuf buf, HistoryProfile profile) {
        buf.writeVarInt(profile.compressionTokens());
        buf.writeVarInt(profile.recentMessages());
    }

    private static HistoryProfile readHistory(net.minecraft.network.FriendlyByteBuf buf) {
        return new HistoryProfile(buf.readVarInt(), buf.readVarInt());
    }

    static void register(PayloadRegistrar registrar) {
        var create = registrar.versioned("huhutalk-group-create-greeting-v1").optional();
        create.playToServer(CreateGreetingRequest.TYPE, CreateGreetingRequest.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player
                            && player.server.isSameThread()
                            && player.connection.getConnection().isConnected()
                            && player.server.getPlayerList().getPlayer(player.getUUID()) == player
                            && NetworkRegistry.hasChannel(player.connection, CreateGreetingRequest.TYPE.id())
                            && NetworkRegistry.hasChannel(player.connection, GroupChatPayloads.Request.TYPE.id())
                            && NetworkRegistry.hasChannel(player.connection, GroupChatPayloads.Response.TYPE.id())) {
                        GroupChatService.handle(player, packet.request(), true);
                    }
                }));
        GroupOutingPayloads.register(registrar.versioned("huhutalk-group-outing-v1").optional());
        var idleRosterRegistrar = registrar.versioned("huhutalk-group-idle-roster-v1").optional();
        idleRosterRegistrar.playToServer(IdleRosterRequest.TYPE, IdleRosterRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, IdleRosterRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, IdleRosterResult.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, idleRoster(player, packet.request()));
            }
        }));
        idleRosterRegistrar.playToClient(IdleRosterResult.TYPE, IdleRosterResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveIdleRoster(packet.result(), player));
            }
        });
        var waitPolicy = registrar.versioned("huhutalk-group-high-wait-policy-v1").optional();
        waitPolicy.playToServer(WaitPolicyRequest.TYPE, WaitPolicyRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && player.server.isSameThread()
                    && player.connection.getConnection().isConnected()
                    && player.server.getPlayerList().getPlayer(player.getUUID()) == player
                    && NetworkRegistry.hasChannel(player.connection, WaitPolicyRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, WaitPolicyResult.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.waitPolicy(player, packet));
            }
        }));
        waitPolicy.playToClient(WaitPolicyResult.TYPE, WaitPolicyResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveWaitPolicy(packet, player));
            }
        });
        var cadence = registrar.versioned("huhutalk-group-high-cadence-v1").optional();
        cadence.playToServer(CadenceRequest.TYPE, CadenceRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, CadenceRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, CadenceResult.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.cadence(player, packet));
            }
        }));
        cadence.playToClient(CadenceResult.TYPE, CadenceResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveCadence(packet, player));
            }
        });
        var high = registrar.versioned("huhutalk-group-high-budget-v1").optional();
        high.playToServer(HighRequest.TYPE, HighRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, HighRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, HighResult.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.highBudget(player, packet));
            }
        }));
        high.playToClient(HighResult.TYPE, HighResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveHighBudget(packet, player));
            }
        });
        var optional = registrar.versioned("huhutalk-group-autonomy-v1").optional();
        optional.playToServer(GroupMediaOutletPayloads.Request.TYPE, GroupMediaOutletPayloads.Request.CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player
                            && NetworkRegistry.hasChannel(player.connection, GroupMediaOutletPayloads.Request.TYPE.id())
                            && NetworkRegistry.hasChannel(player.connection, GroupMediaOutletPayloads.Result.TYPE.id())) {
                        PacketDistributor.sendToPlayer(player, GroupChatService.mediaOutlets(player, packet));
                    }
                }));
        optional.playToClient(GroupMediaOutletPayloads.Result.TYPE, GroupMediaOutletPayloads.Result.CODEC,
                (packet, context) -> {
                    if (FMLEnvironment.dist == Dist.CLIENT) {
                        context.enqueueWork(() -> net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(
                                new GroupMediaOutletPayloads.Received(packet)));
                    }
                });
        optional.playToServer(HistoryRequest.TYPE, HistoryRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, HistoryRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, HistoryResult.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.history(player, packet));
            }
        }));
        optional.playToClient(HistoryResult.TYPE, HistoryResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveHistory(packet, player));
            }
        });
        optional.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.autonomy(player, packet));
            }
        }));
        optional.playToClient(Result.TYPE, Result.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveAutonomy(packet, player));
            }
        });

        var idle = registrar.versioned("huhutalk-group-idle-quota-v1").optional();
        idle.playToServer(IdleRequest.TYPE, IdleRequest.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, IdleRequest.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, IdleResult.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.idleQuota(player, packet));
            }
        }));
        idle.playToClient(IdleResult.TYPE, IdleResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveIdleQuota(packet, player));
            }
        });
    }

    private static void writeIdleProfile(net.minecraft.network.FriendlyByteBuf buf, TextProfile profile) {
        buf.writeVarInt(profile.participants());
        buf.writeVarInt(profile.repliesPerParticipant());
    }

    private static TextProfile readIdleProfile(net.minecraft.network.FriendlyByteBuf buf) {
        return new TextProfile(buf.readVarInt(), buf.readVarInt());
    }

    private static void writeIdleSnapshot(net.minecraft.network.FriendlyByteBuf buf, IdleSnapshot snapshot) {
        buf.writeNullable(snapshot.profile(), GroupAutonomyPayloads::writeIdleProfile);
        buf.writeEnum(snapshot.source());
        buf.writeBoolean(snapshot.enabled());
        buf.writeBoolean(snapshot.disabled());
    }

    private static IdleSnapshot readIdleSnapshot(net.minecraft.network.FriendlyByteBuf buf) {
        return new IdleSnapshot(buf.readNullable(GroupAutonomyPayloads::readIdleProfile),
                buf.readEnum(IdleSource.class), buf.readBoolean(), buf.readBoolean());
    }

    private static void writeProfile(net.minecraft.network.FriendlyByteBuf buf, AutonomyProfile profile) {
        buf.writeVarInt(profile.openingIdleSeconds());
        buf.writeBoolean(profile.greeting());
        buf.writeVarInt(profile.existingMembers());
    }

    private static AutonomyProfile readProfile(net.minecraft.network.FriendlyByteBuf buf) {
        return new AutonomyProfile(buf.readVarInt(), buf.readBoolean(), buf.readVarInt());
    }

    private static void writeSnapshot(net.minecraft.network.FriendlyByteBuf buf, AutonomySnapshot snapshot) {
        writeProfile(buf, snapshot.profile());
        buf.writeEnum(snapshot.source());
        buf.writeBoolean(snapshot.disabled());
    }

    private static AutonomySnapshot readSnapshot(net.minecraft.network.FriendlyByteBuf buf) {
        return new AutonomySnapshot(readProfile(buf), buf.readEnum(AutonomySource.class), buf.readBoolean());
    }
}
