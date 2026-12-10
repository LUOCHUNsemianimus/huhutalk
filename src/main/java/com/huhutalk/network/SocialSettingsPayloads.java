package com.huhutalk.network;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Effective;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.SocialSettingsService;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;

import java.util.UUID;

public final class SocialSettingsPayloads {
    private static final int MAX_MAID_ID = 128;

    private SocialSettingsPayloads() {}

    public enum Field { READ, ACTIVITY, DAILY_LIMIT, SOCIAL, PRIVATE_CHAT, SHARING, OUTLET,
        SPACE_POST, SPACE_INTERACTION, WORLD_PRIVATE_CHAT, WORLD_SPACE_POST, WORLD_SPACE_INTERACTION,
        WORLD_GREETING, WORLD_VOICE, WORLD_VIDEO, GROUP_REMINDER, FREE_WORLD,
        WORLD_AUTONOMOUS_OUTING, WORLD_PAUSE_WORK, MAID_AUTONOMOUS_OUTING, MAID_PAUSE_WORK, WORLD_TEAM_RECRUITMENT, WORLD_FRIENDLY_RESOURCES, WORLD_UNLIMITED, WORLD_BUDGET_PAUSED;

        public boolean requiresBudgetChannel() {
            return this == WORLD_UNLIMITED || this == WORLD_BUDGET_PAUSED;
        }
    }
    public enum Status { OK, UNAVAILABLE, FORBIDDEN, INVALID, STORAGE_ERROR }

    /** Empty maid ID selects the authenticated player's own settings. */
    public record Request(UUID exchange, ResourceLocation dimension, String maidId, Field field, int value)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = typeId("social_settings_request");
        public static final StreamCodec<FriendlyByteBuf, Request> STREAM_CODEC =
                StreamCodec.of((buf, packet) -> {
                    if (packet.field().requiresBudgetChannel()) throw new EncoderException("World budget channel required");
                    encode(buf, packet);
                }, buf -> {
                    var packet = decode(buf);
                    if (packet.field().requiresBudgetChannel()) throw new DecoderException("World budget channel required");
                    return packet;
                });

        private static void encode(FriendlyByteBuf buf, Request request) {
            buf.writeUUID(request.exchange());
            buf.writeResourceLocation(request.dimension());
            buf.writeUtf(request.maidId(), MAX_MAID_ID);
            buf.writeEnum(request.field());
            buf.writeVarInt(request.value());
        }

        private static Request decode(FriendlyByteBuf buf) {
            return new Request(buf.readUUID(), buf.readResourceLocation(), buf.readUtf(MAX_MAID_ID),
                    buf.readEnum(Field.class), buf.readVarInt());
        }

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Snapshot(WorldPolicy world, int usedToday, boolean canEditWorld, Restrictions restrictions,
                           Effective effective, Preferences preferences, ActivityPermissions activityPermissions) {
        public Snapshot(WorldPolicy world, int usedToday, boolean canEditWorld, Restrictions restrictions,
                        Effective effective) {
            this(world, usedToday, canEditWorld, restrictions, effective, Preferences.DEFAULT);
        }

        public Snapshot(WorldPolicy world, int usedToday, boolean canEditWorld, Restrictions restrictions,
                        Effective effective, Preferences preferences) {
            this(world, usedToday, canEditWorld, restrictions, effective, preferences, ActivityPermissions.DISABLED);
        }
    }

    public record Receipt(UUID exchange, Status status, Snapshot snapshot) implements CustomPacketPayload {
        public static final Type<Receipt> TYPE = typeId("social_settings_receipt");
        public static final StreamCodec<FriendlyByteBuf, Receipt> STREAM_CODEC =
                StreamCodec.of((buf, receipt) -> encode(buf, receipt, false), buf -> decode(buf, false));

        private static void encode(FriendlyByteBuf buf, Receipt receipt, boolean extended) {
            buf.writeUUID(receipt.exchange());
            buf.writeEnum(receipt.status());
            if (receipt.status() != Status.OK) return;
            Snapshot snapshot = receipt.snapshot();
            buf.writeEnum(snapshot.world().activity());
            WorldPolicy world = snapshot.world();
            buf.writeVarInt(!extended && (world.unlimited() || world.budgetPaused()) ? 0 : world.dailyLimit());
            buf.writeVarInt(snapshot.usedToday());
            buf.writeBoolean(snapshot.canEditWorld());
            buf.writeBoolean(snapshot.restrictions().blockSocial());
            buf.writeBoolean(snapshot.restrictions().blockPrivateChat());
            buf.writeBoolean(snapshot.effective().social());
            buf.writeBoolean(snapshot.effective().privateChat());
            buf.writeByte(snapshot.preferences().sharing());
            buf.writeByte(snapshot.preferences().outlet());
            buf.writeBoolean(snapshot.world().blockPrivateChat());
            buf.writeBoolean(snapshot.world().blockSpacePost());
            buf.writeEnum(snapshot.world().interaction());
            buf.writeBoolean(snapshot.restrictions().blockSpacePost());
            buf.writeBoolean(snapshot.restrictions().blockSpaceInteraction());
            buf.writeBoolean(snapshot.effective().spacePost());
            buf.writeBoolean(snapshot.effective().spaceComment());
            buf.writeBoolean(snapshot.effective().spaceReply());
            buf.writeBoolean(snapshot.restrictions().worldGreeting());
            buf.writeBoolean(snapshot.restrictions().worldVoice());
            buf.writeBoolean(snapshot.restrictions().worldVideo());
            buf.writeBoolean(snapshot.restrictions().groupReminder());
            buf.writeBoolean(snapshot.world().freeWorld());
            writeActivityPermissions(buf, snapshot.world().activities());
            writeActivityPermissions(buf, snapshot.restrictions().activities());
            writeActivityPermissions(buf, snapshot.activityPermissions());
            buf.writeBoolean(snapshot.world().teamRecruitment());
            buf.writeBoolean(world.friendlyResources());
            if (extended) {
                buf.writeBoolean(world.unlimited());
                buf.writeBoolean(world.budgetPaused());
            }
        }

        private static Receipt decode(FriendlyByteBuf buf, boolean extended) {
            UUID exchange = buf.readUUID();
            Status status = buf.readEnum(Status.class);
            if (status != Status.OK) return new Receipt(exchange, status, null);
            Activity activity = buf.readEnum(Activity.class);
            int limit = buf.readVarInt();
            int used = buf.readVarInt();
            boolean canEditWorld = buf.readBoolean();
            boolean blockSocial = buf.readBoolean();
            boolean blockPrivate = buf.readBoolean();
            boolean social = buf.readBoolean();
            boolean privateChat = buf.readBoolean();
            var preferences = new Preferences(buf.readByte(), buf.readByte());
            var world = new WorldPolicy(activity, limit, buf.readBoolean(), buf.readBoolean(),
                    buf.readEnum(Interaction.class));
            boolean blockPost = buf.readBoolean();
            boolean blockInteraction = buf.readBoolean();
            var effective = new Effective(activity, social, privateChat, buf.readBoolean(), buf.readBoolean(),
                    buf.readBoolean());
            var restrictions = new Restrictions(blockSocial, blockPrivate, blockPost, blockInteraction,
                    buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean());
            world = world.withFreeWorld(buf.readBoolean()).withActivityPermissions(readActivityPermissions(buf));
            restrictions = restrictions.withActivityPermissions(readActivityPermissions(buf));
            var permissions = readActivityPermissions(buf);
            world = world.withTeamRecruitment(buf.readBoolean()).withFriendlyResources(buf.readBoolean());
            if (extended) world = world.withBudget(limit, buf.readBoolean(), buf.readBoolean());
            return new Receipt(exchange, status, new Snapshot(world, used, canEditWorld, restrictions, effective,
                    preferences, permissions));
        }

        @Override public Type<Receipt> type() { return TYPE; }
    }

    public record BudgetRequest(Request request) implements CustomPacketPayload {
        public static final Type<BudgetRequest> TYPE = typeId("social_settings_budget_request");
        public static final StreamCodec<FriendlyByteBuf, BudgetRequest> STREAM_CODEC =
                StreamCodec.of((buf, packet) -> Request.encode(buf, packet.request()),
                        buf -> new BudgetRequest(Request.decode(buf)));

        @Override public Type<BudgetRequest> type() { return TYPE; }
    }

    public record BudgetReceipt(Receipt receipt) implements CustomPacketPayload {
        public static final Type<BudgetReceipt> TYPE = typeId("social_settings_budget_receipt");
        public static final StreamCodec<FriendlyByteBuf, BudgetReceipt> STREAM_CODEC =
                StreamCodec.of((buf, packet) -> Receipt.encode(buf, packet.receipt(), true),
                        buf -> new BudgetReceipt(Receipt.decode(buf, true)));

        @Override public Type<BudgetReceipt> type() { return TYPE; }
    }

    public record EventBudgetRequest(UUID exchange, ResourceLocation dimension, boolean write, int limit)
            implements CustomPacketPayload {
        public static final Type<EventBudgetRequest> TYPE = typeId("group_event_budget_request");
        public static final StreamCodec<FriendlyByteBuf, EventBudgetRequest> STREAM_CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.exchange());
            buf.writeResourceLocation(packet.dimension());
            buf.writeBoolean(packet.write());
            buf.writeVarInt(packet.limit());
        }, buf -> new EventBudgetRequest(buf.readUUID(), buf.readResourceLocation(), buf.readBoolean(), buf.readVarInt()));

        @Override public Type<EventBudgetRequest> type() { return TYPE; }
    }

    public record EventBudgetReceipt(UUID exchange, Status status, int limit, long used, long remaining)
            implements CustomPacketPayload {
        public static final Type<EventBudgetReceipt> TYPE = typeId("group_event_budget_receipt");
        public static final StreamCodec<FriendlyByteBuf, EventBudgetReceipt> STREAM_CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.exchange());
            buf.writeEnum(packet.status());
            buf.writeVarInt(packet.limit());
            buf.writeVarLong(packet.used());
            buf.writeVarLong(packet.remaining());
        }, buf -> new EventBudgetReceipt(buf.readUUID(), buf.readEnum(Status.class), buf.readVarInt(),
                buf.readVarLong(), buf.readVarLong()));

        @Override public Type<EventBudgetReceipt> type() { return TYPE; }
    }

    public record SourceRequest(UUID exchange, ResourceLocation dimension, String maidId) implements CustomPacketPayload {
        public static final Type<SourceRequest> TYPE = typeId("social_settings_source_request");
        public static final StreamCodec<FriendlyByteBuf, SourceRequest> STREAM_CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.exchange());
            buf.writeResourceLocation(packet.dimension());
            buf.writeUtf(packet.maidId(), MAX_MAID_ID);
        }, buf -> new SourceRequest(buf.readUUID(), buf.readResourceLocation(), buf.readUtf(MAX_MAID_ID)));

        @Override public Type<SourceRequest> type() { return TYPE; }
    }

    public record SourceReceipt(SourceRequest request, AutomaticSource source) implements CustomPacketPayload {
        public static final Type<SourceReceipt> TYPE = typeId("social_settings_source_receipt");
        public static final StreamCodec<FriendlyByteBuf, SourceReceipt> STREAM_CODEC = StreamCodec.of((buf, packet) -> {
            SourceRequest.STREAM_CODEC.encode(buf, packet.request());
            var source = packet.source();
            buf.writeEnum(source.status());
            if (source.status() == SourceStatus.AVAILABLE) {
                buf.writeUtf(source.provider(), AutomaticSource.MAX_LABEL);
                buf.writeUtf(source.model(), AutomaticSource.MAX_LABEL);
            }
        }, buf -> {
            var request = SourceRequest.STREAM_CODEC.decode(buf);
            var status = buf.readEnum(SourceStatus.class);
            var source = status == SourceStatus.AVAILABLE
                    ? new AutomaticSource(status, buf.readUtf(AutomaticSource.MAX_LABEL),
                            buf.readUtf(AutomaticSource.MAX_LABEL))
                    : AutomaticSource.unavailable(status);
            return new SourceReceipt(request, source);
        });

        @Override public Type<SourceReceipt> type() { return TYPE; }
    }

    private static void writeActivityPermissions(FriendlyByteBuf buf, ActivityPermissions permissions) {
        buf.writeBoolean(permissions.autonomousOuting());
        buf.writeBoolean(permissions.pauseWork());
    }

    private static ActivityPermissions readActivityPermissions(FriendlyByteBuf buf) {
        return new ActivityPermissions(buf.readBoolean(), buf.readBoolean());
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeId(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(HuhuTalk.MOD_ID, path));
    }

    public static void register(PayloadRegistrar registrar) {
        var optional = registrar.versioned("huhutalk-social-settings-v8").optional();
        var budget = registrar.versioned("huhutalk-social-settings-budget-v1").optional();
        var events = registrar.versioned("huhutalk-group-event-budget-v1").optional();
        events.playToServer(EventBudgetRequest.TYPE, EventBudgetRequest.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) SocialSettingsService.handleEventBudget(player, packet);
                }));
        events.playToClient(EventBudgetReceipt.TYPE, EventBudgetReceipt.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SocialSettingsClient.receiveEventBudget(packet, player));
            }
        });
        var source = registrar.versioned("huhutalk-social-settings-source-v1").optional();
        source.playToServer(SourceRequest.TYPE, SourceRequest.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) SocialSettingsService.handleSource(player, packet);
                }));
        source.playToClient(SourceReceipt.TYPE, SourceReceipt.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SocialSettingsClient.receiveSource(packet, player));
            }
        });
        budget.playToServer(BudgetRequest.TYPE, BudgetRequest.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        SocialSettingsService.handleBudget(player, packet);
                    }
                }));
        budget.playToClient(BudgetReceipt.TYPE, BudgetReceipt.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SocialSettingsClient.receiveBudget(packet, player));
            }
        });
        optional.playToServer(Request.TYPE, Request.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) SocialSettingsService.handle(player, packet);
                }));
        optional.playToClient(Receipt.TYPE, Receipt.STREAM_CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SocialSettingsClient.receive(packet, player));
            }
        });
    }
}
