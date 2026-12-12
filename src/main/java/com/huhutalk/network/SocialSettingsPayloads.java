package com.huhutalk.network;

import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.social.SocialSettingsService;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.PayloadRegistrar;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

public final class SocialSettingsPayloads {
    private static final int MAX_MAID_ID = 128;

    private SocialSettingsPayloads() {}

    public enum Field {
        READ, ACTIVITY, DAILY_LIMIT, SOCIAL, PRIVATE_CHAT, SHARING, OUTLET,
        SPACE_POST, SPACE_INTERACTION, WORLD_PRIVATE_CHAT, WORLD_SPACE_POST, WORLD_SPACE_INTERACTION,
        WORLD_GREETING, WORLD_VOICE, WORLD_VIDEO, GROUP_REMINDER, FREE_WORLD, WORLD_AUTONOMOUS_OUTING,
        WORLD_PAUSE_WORK, MAID_AUTONOMOUS_OUTING, MAID_PAUSE_WORK, WORLD_TEAM_RECRUITMENT,
        WORLD_FRIENDLY_RESOURCES, WORLD_UNLIMITED, WORLD_BUDGET_PAUSED
    }

    public enum Status { OK, UNAVAILABLE, FORBIDDEN, INVALID, STORAGE_ERROR }

    /** An empty maid ID selects the player's settings and exposes the world policy. */
    public record Request(UUID exchange, ResourceLocation dimension, String maidId, Field field, int value)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = packetType("social_settings_request");
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeResourceLocation(value.dimension());
            buf.writeUtf(value.maidId(), MAX_MAID_ID);
            buf.writeEnum(value.field());
            buf.writeVarInt(value.value());
        }, buf -> new Request(buf.readUUID(), buf.readResourceLocation(), buf.readUtf(MAX_MAID_ID),
                buf.readEnum(Field.class), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Snapshot(WorldPolicy world, int usedToday, boolean canEditWorld, Restrictions restrictions,
                           Effective effective, Preferences preferences, ActivityPermissions activityPermissions) {}

    public record Receipt(UUID exchange, Status status, Snapshot snapshot) implements CustomPacketPayload {
        public static final Type<Receipt> TYPE = packetType("social_settings_receipt");
        public static final StreamCodec<FriendlyByteBuf, Receipt> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeEnum(value.status());
            if (value.status() != Status.OK) return;
            var state = value.snapshot();
            writeWorld(buf, state.world());
            buf.writeVarInt(state.usedToday());
            buf.writeBoolean(state.canEditWorld());
            writeRestrictions(buf, state.restrictions());
            writeEffective(buf, state.effective());
            writePreferences(buf, state.preferences());
            writePermissions(buf, state.activityPermissions());
        }, buf -> {
            var id = buf.readUUID();
            var status = buf.readEnum(Status.class);
            if (status != Status.OK) return new Receipt(id, status, null);
            return new Receipt(id, status, new Snapshot(readWorld(buf), buf.readVarInt(), buf.readBoolean(),
                    readRestrictions(buf), readEffective(buf), readPreferences(buf), readPermissions(buf)));
        });

        @Override public Type<Receipt> type() { return TYPE; }
    }

    public record EventBudgetRequest(UUID exchange, ResourceLocation dimension, boolean write, int limit)
            implements CustomPacketPayload {
        public static final Type<EventBudgetRequest> TYPE = packetType("group_event_budget_request");
        public static final StreamCodec<FriendlyByteBuf, EventBudgetRequest> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeResourceLocation(value.dimension());
            buf.writeBoolean(value.write());
            buf.writeVarInt(value.limit());
        }, buf -> new EventBudgetRequest(buf.readUUID(), buf.readResourceLocation(), buf.readBoolean(), buf.readVarInt()));

        @Override public Type<EventBudgetRequest> type() { return TYPE; }
    }

    public record EventBudgetReceipt(UUID exchange, Status status, int limit, long used, long remaining)
            implements CustomPacketPayload {
        public static final Type<EventBudgetReceipt> TYPE = packetType("group_event_budget_receipt");
        public static final StreamCodec<FriendlyByteBuf, EventBudgetReceipt> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeEnum(value.status());
            buf.writeVarInt(value.limit());
            buf.writeVarLong(value.used());
            buf.writeVarLong(value.remaining());
        }, buf -> new EventBudgetReceipt(buf.readUUID(), buf.readEnum(Status.class), buf.readVarInt(),
                buf.readVarLong(), buf.readVarLong()));

        @Override public Type<EventBudgetReceipt> type() { return TYPE; }
    }

    public record SourceRequest(UUID exchange, ResourceLocation dimension, String maidId)
            implements CustomPacketPayload {
        public static final Type<SourceRequest> TYPE = packetType("social_settings_source_request");
        public static final StreamCodec<FriendlyByteBuf, SourceRequest> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeResourceLocation(value.dimension());
            buf.writeUtf(value.maidId(), MAX_MAID_ID);
        }, buf -> new SourceRequest(buf.readUUID(), buf.readResourceLocation(), buf.readUtf(MAX_MAID_ID)));

        @Override public Type<SourceRequest> type() { return TYPE; }
    }

    public record SourceReceipt(UUID exchange, Status status, AutomaticSource source) implements CustomPacketPayload {
        public static final Type<SourceReceipt> TYPE = packetType("social_settings_source_receipt");
        public static final StreamCodec<FriendlyByteBuf, SourceReceipt> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeEnum(value.status());
            if (value.status() != Status.OK) return;
            buf.writeEnum(value.source().status());
            buf.writeUtf(value.source().provider(), AutomaticSource.MAX_LABEL);
            buf.writeUtf(value.source().model(), AutomaticSource.MAX_LABEL);
        }, buf -> {
            var exchange = buf.readUUID();
            var status = buf.readEnum(Status.class);
            if (status != Status.OK) return new SourceReceipt(exchange, status, null);
            return new SourceReceipt(exchange, status, new AutomaticSource(buf.readEnum(SourceStatus.class),
                    buf.readUtf(AutomaticSource.MAX_LABEL), buf.readUtf(AutomaticSource.MAX_LABEL)));
        });

        @Override public Type<SourceReceipt> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(SourceRequest.TYPE, SourceRequest.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && SocialSettingsService.authenticated(player)) {
                context.reply(SocialSettingsService.source(player, request));
            }
        }));
        registrar.playToClient(SourceReceipt.TYPE, SourceReceipt.CODEC);
        registrar.playToServer(Request.TYPE, Request.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && SocialSettingsService.authenticated(player)) {
                context.reply(SocialSettingsService.settings(player, request));
            }
        }));
        registrar.playToServer(EventBudgetRequest.TYPE, EventBudgetRequest.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && SocialSettingsService.authenticated(player)) {
                context.reply(SocialSettingsService.eventBudget(player, request));
            }
        }));
        registrar.playToClient(Receipt.TYPE, Receipt.CODEC);
        registrar.playToClient(EventBudgetReceipt.TYPE, EventBudgetReceipt.CODEC);
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> packetType(String name) {
        return new CustomPacketPayload.Type<>(new ResourceLocation("huhutalk", name));
    }

    private static void writeWorld(FriendlyByteBuf buf, WorldPolicy value) {
        buf.writeEnum(value.activity());
        buf.writeVarInt(value.dailyLimit());
        buf.writeBoolean(value.blockPrivateChat());
        buf.writeBoolean(value.blockSpacePost());
        buf.writeEnum(value.interaction());
        buf.writeBoolean(value.freeWorld());
        writePermissions(buf, value.activities());
        buf.writeBoolean(value.teamRecruitment());
        buf.writeBoolean(value.friendlyResources());
        buf.writeBoolean(value.unlimited());
        buf.writeBoolean(value.budgetPaused());
    }

    private static WorldPolicy readWorld(FriendlyByteBuf buf) {
        return new WorldPolicy(
                buf.readEnum(Activity.class),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readEnum(Interaction.class),
                buf.readBoolean(),
                readPermissions(buf),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean());
    }

    private static void writeRestrictions(FriendlyByteBuf buf, Restrictions value) {
        buf.writeBoolean(value.blockSocial());
        buf.writeBoolean(value.blockPrivateChat());
        buf.writeBoolean(value.blockSpacePost());
        buf.writeBoolean(value.blockSpaceInteraction());
        buf.writeBoolean(value.worldGreeting());
        buf.writeBoolean(value.worldVoice());
        buf.writeBoolean(value.worldVideo());
        buf.writeBoolean(value.groupReminder());
        writePermissions(buf, value.activities());
    }

    private static Restrictions readRestrictions(FriendlyByteBuf buf) {
        return new Restrictions(
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                readPermissions(buf));
    }

    private static void writeEffective(FriendlyByteBuf buf, Effective value) {
        buf.writeEnum(value.activity());
        buf.writeBoolean(value.social());
        buf.writeBoolean(value.privateChat());
        buf.writeBoolean(value.spacePost());
        buf.writeBoolean(value.spaceComment());
        buf.writeBoolean(value.spaceReply());
    }

    private static Effective readEffective(FriendlyByteBuf buf) {
        return new Effective(
                buf.readEnum(Activity.class),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean());
    }

    private static void writePreferences(FriendlyByteBuf buf, Preferences value) {
        buf.writeVarInt(value.sharing());
        buf.writeVarInt(value.outlet());
    }

    private static Preferences readPreferences(FriendlyByteBuf buf) {
        return new Preferences(
                buf.readVarInt(),
                buf.readVarInt());
    }

    private static void writePermissions(FriendlyByteBuf buf, ActivityPermissions value) {
        buf.writeBoolean(value.autonomousOuting());
        buf.writeBoolean(value.pauseWork());
    }

    private static ActivityPermissions readPermissions(FriendlyByteBuf buf) {
        return new ActivityPermissions(
                buf.readBoolean(),
                buf.readBoolean());
    }
}
