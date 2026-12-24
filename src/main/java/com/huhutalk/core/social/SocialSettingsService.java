package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import com.huhutalk.core.social.SocialPolicyStore.WorldContact;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.SocialSettingsPayloads.BudgetReceipt;
import com.huhutalk.network.SocialSettingsPayloads.BudgetRequest;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.EventBudgetRequest;
import com.huhutalk.network.SocialSettingsPayloads.EventBudgetReceipt;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.network.SocialSettingsPayloads.SourceRequest;
import com.huhutalk.network.SocialSettingsPayloads.SourceReceipt;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public final class SocialSettingsService {
    private SocialSettingsService() {}

    public static void handle(ServerPlayer player, Request request) {
        handle(player, request, false);
    }

    public static void handleBudget(ServerPlayer player, BudgetRequest packet) {
        handle(player, packet.request(), true);
    }

    public static void handleEventBudget(ServerPlayer player, EventBudgetRequest request) {
        if (!authenticated(player, EventBudgetRequest.TYPE.id(), EventBudgetReceipt.TYPE.id())) return;
        EventBudgetReceipt receipt;
        try {
            if (!player.level().dimension().location().equals(request.dimension())) {
                receipt = eventBudgetError(request, Status.UNAVAILABLE);
            } else if (request.write() && !player.hasPermissions(2)) {
                receipt = eventBudgetError(request, Status.FORBIDDEN);
            } else if (request.limit() < 0) {
                receipt = eventBudgetError(request, Status.INVALID);
            } else {
                var server = player.getServer();
                var policy = SpaceService.socialPolicy(server);
                var budget = policy.groupEvents();
                budget.recover(GroupChatService.store(server));
                if (request.write() && policy.controls().unlimited()) {
                    PacketDistributor.sendToPlayer(player, eventBudgetError(request, Status.UNAVAILABLE));
                    return;
                }
                if (request.write()) budget.setLimit(request.limit());
                var balance = budget.balance(System.currentTimeMillis());
                receipt = new EventBudgetReceipt(request.exchange(), Status.OK,
                        balance.limit(), balance.used(), balance.remaining());
            }
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Could not access group event budget", error);
            receipt = eventBudgetError(request, Status.STORAGE_ERROR);
        }
        PacketDistributor.sendToPlayer(player, receipt);
    }

    private static EventBudgetReceipt eventBudgetError(EventBudgetRequest request, Status status) {
        return new EventBudgetReceipt(request.exchange(), status, 0, 0, 0);
    }

    public static void handleSource(ServerPlayer player, SourceRequest request) {
        if (!authenticated(player, SourceRequest.TYPE.id(), SourceReceipt.TYPE.id())) return;
        String id = request.maidId();
        var source = player.level().dimension().location().equals(request.dimension()) && !id.isBlank() && !id.contains("/")
                ? SpaceService.automaticSource(player, id)
                : SpaceService.AutomaticSource.unavailable(SpaceService.SourceStatus.MAID_UNAVAILABLE);
        PacketDistributor.sendToPlayer(player, new SourceReceipt(request, source));
    }

    private static boolean authenticated(ServerPlayer player, net.minecraft.resources.ResourceLocation requestChannel,
                                         net.minecraft.resources.ResourceLocation receiptChannel) {
        var server = player.getServer();
        return server != null && server.isSameThread() && server.getPlayerList().getPlayer(player.getUUID()) == player
                && !player.hasDisconnected() && player.connection.getConnection().isConnected()
                && NetworkRegistry.hasChannel(player.connection, receiptChannel)
                && NetworkRegistry.hasChannel(player.connection, requestChannel);
    }

    private static void handle(ServerPlayer player, Request request, boolean extended) {
        var server = player.getServer();
        if (!authenticated(player, extended ? BudgetRequest.TYPE.id() : Request.TYPE.id(),
                extended ? BudgetReceipt.TYPE.id() : Receipt.TYPE.id())) {
            return;
        }
        Receipt receipt;
        try {
            if (!player.level().dimension().location().equals(request.dimension())) {
                receipt = reject(request, Status.UNAVAILABLE);
            } else {
                receipt = apply(SpaceService.socialPolicy(server), player.getUUID(), player.hasPermissions(2),
                        id -> SpaceService.ownedSocialMaid(player, id), request, System.currentTimeMillis(), extended);
            }
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Could not access social settings", error);
            receipt = reject(request, Status.STORAGE_ERROR);
        }
        PacketDistributor.sendToPlayer(player, extended ? new BudgetReceipt(receipt) : receipt);
    }

    static Receipt apply(SocialPolicyStore store, UUID actor, boolean admin, Function<String, Optional<Scope>> ownedMaid,
                         Request request, long now) throws IOException {
        return apply(store, actor, admin, ownedMaid, request, now, false);
    }

    static Receipt apply(SocialPolicyStore store, UUID actor, boolean admin, Function<String, Optional<Scope>> ownedMaid,
                         Request request, long now, boolean extended) throws IOException {
        if (!extended && request.field().requiresBudgetChannel()) return reject(request, Status.INVALID);
        String id = request.maidId();
        boolean ownerSettings = id.isEmpty();
        boolean canEditWorld = ownerSettings && admin;
        boolean worldChange = switch (request.field()) {
            case ACTIVITY, DAILY_LIMIT, WORLD_PRIVATE_CHAT, WORLD_SPACE_POST, WORLD_SPACE_INTERACTION,
                    FREE_WORLD, WORLD_AUTONOMOUS_OUTING, WORLD_PAUSE_WORK, WORLD_TEAM_RECRUITMENT,
                    WORLD_FRIENDLY_RESOURCES, WORLD_UNLIMITED, WORLD_BUDGET_PAUSED -> true;
            default -> false;
        };
        if (worldChange && !canEditWorld) return reject(request, Status.FORBIDDEN);
        if (!ownerSettings && (request.field() == Field.WORLD_GREETING || request.field() == Field.WORLD_VOICE
                || request.field() == Field.WORLD_VIDEO || request.field() == Field.GROUP_REMINDER)) return reject(request, Status.FORBIDDEN);
        if (ownerSettings && (request.field() == Field.SHARING || request.field() == Field.OUTLET
                || request.field() == Field.MAID_AUTONOMOUS_OUTING || request.field() == Field.MAID_PAUSE_WORK)) {
            return reject(request, Status.FORBIDDEN);
        }
        if (!validValue(request.field(), request.value())) return reject(request, Status.INVALID);

        Scope scope = null;
        if (!ownerSettings) {
            if (id.isBlank() || id.contains("/")) return reject(request, Status.INVALID);
            scope = ownedMaid.apply(id).filter(owned -> actor.equals(owned.owner()) && id.equals(owned.maidId()))
                    .orElse(null);
            if (scope == null) return reject(request, Status.UNAVAILABLE);
        }
        // Each request changes one field using the latest stored values.
        synchronized (store) {
            WorldPolicy world = store.world();
            Restrictions rules = scope == null ? store.ownerRestrictions(actor) : store.maidRestrictions(scope);
            Preferences preferences = scope == null ? Preferences.DEFAULT : store.preferences(scope);
            int value = request.value();
            if (store.controls().unlimited() && (request.field() == Field.DAILY_LIMIT
                    || request.field() == Field.WORLD_UNLIMITED)) return reject(request, Status.UNAVAILABLE);
            switch (request.field()) {
                case READ -> {}
                case ACTIVITY -> store.setWorld(world.withActivity(Activity.values()[value]));
                case DAILY_LIMIT -> {
                    if (!extended && (world.unlimited() || world.budgetPaused())) {
                        return reject(request, Status.UNAVAILABLE);
                    }
                    store.setWorld(world.withBudget(value, false, world.budgetPaused()));
                }
                case WORLD_UNLIMITED -> store.setWorld(world.withBudget(world.dailyLimit(), true, world.budgetPaused()));
                case WORLD_BUDGET_PAUSED -> store.setWorld(world.withBudget(world.dailyLimit(), world.unlimited(), value == 1));
                case WORLD_PRIVATE_CHAT -> store.setWorld(world.withChannels(value == 0, world.blockSpacePost(), world.interaction()));
                case WORLD_SPACE_POST -> store.setWorld(world.withChannels(world.blockPrivateChat(), value == 0, world.interaction()));
                case WORLD_SPACE_INTERACTION -> store.setWorld(world.withChannels(world.blockPrivateChat(),
                        world.blockSpacePost(), Interaction.values()[value]));
                case FREE_WORLD -> store.setWorld(world.withFreeWorld(value == 1));
                case WORLD_TEAM_RECRUITMENT -> store.setWorld(world.withTeamRecruitment(value == 1));
                case WORLD_FRIENDLY_RESOURCES -> store.setWorld(world.withFriendlyResources(value == 1));
                case WORLD_AUTONOMOUS_OUTING -> store.setWorld(world.withActivityPermissions(world.activities().withOuting(value == 1)));
                case WORLD_PAUSE_WORK -> store.setWorld(world.withActivityPermissions(world.activities().withPauseWork(value == 1)));
                case SOCIAL -> setRestrictions(store, actor, scope, rules.withSocialBlocked(value == 0));
                case PRIVATE_CHAT -> setRestrictions(store, actor, scope, rules.withBlocked(Channel.PRIVATE_CHAT, value == 0));
                case SPACE_POST -> setRestrictions(store, actor, scope, rules.withBlocked(Channel.SPACE_POST, value == 0));
                case SPACE_INTERACTION -> setRestrictions(store, actor, scope,
                        rules.withBlocked(Channel.SPACE_INTERACTION, value == 0));
                case SHARING -> store.setPreferences(scope, new Preferences(value, preferences.outlet()));
                case OUTLET -> store.setPreferences(scope, new Preferences(preferences.sharing(), value));
                case WORLD_GREETING -> store.setOwnerRestrictions(actor, rules.withWorldContact(WorldContact.GREETING, value == 1));
                case WORLD_VOICE -> store.setOwnerRestrictions(actor, rules.withWorldContact(WorldContact.VOICE, value == 1));
                case WORLD_VIDEO -> store.setOwnerRestrictions(actor, rules.withWorldContact(WorldContact.VIDEO, value == 1));
                case GROUP_REMINDER -> store.setOwnerRestrictions(actor, rules.withGroupReminder(value == 1));
                case MAID_AUTONOMOUS_OUTING -> store.setMaidRestrictions(scope, rules.withActivityPermissions(rules.activities().withOuting(value == 1)));
                case MAID_PAUSE_WORK -> store.setMaidRestrictions(scope, rules.withActivityPermissions(rules.activities().withPauseWork(value == 1)));
            }
            var snapshot = new Snapshot(store.world(), store.usedToday(now), canEditWorld,
                    scope == null ? store.ownerRestrictions(actor) : store.maidRestrictions(scope),
                    scope == null ? store.effectiveOwner(actor) : store.effective(scope),
                    scope == null ? Preferences.DEFAULT : store.preferences(scope),
                    scope == null ? SocialPolicyStore.ActivityPermissions.DISABLED : store.activityPermissions(scope));
            return new Receipt(request.exchange(), Status.OK, snapshot);
        }
    }

    private static boolean validValue(Field field, int value) {
        return switch (field) {
            case READ, WORLD_UNLIMITED -> value == 0;
            case ACTIVITY -> value >= 0 && value < Activity.values().length;
            case DAILY_LIMIT -> value >= 0;
            case SOCIAL, PRIVATE_CHAT, SPACE_POST, SPACE_INTERACTION, WORLD_PRIVATE_CHAT, WORLD_SPACE_POST,
                    WORLD_GREETING, WORLD_VOICE, WORLD_VIDEO, GROUP_REMINDER, FREE_WORLD,
                    WORLD_AUTONOMOUS_OUTING, WORLD_PAUSE_WORK, MAID_AUTONOMOUS_OUTING, MAID_PAUSE_WORK,
                    WORLD_TEAM_RECRUITMENT, WORLD_FRIENDLY_RESOURCES, WORLD_BUDGET_PAUSED ->
                    value == 0 || value == 1;
            case WORLD_SPACE_INTERACTION -> value >= 0 && value < Interaction.values().length;
            case SHARING, OUTLET -> value >= -1 && value <= 1;
        };
    }

    private static void setRestrictions(SocialPolicyStore store, UUID actor, Scope scope, Restrictions rules)
            throws IOException {
        if (scope == null) store.setOwnerRestrictions(actor, rules);
        else store.setMaidRestrictions(scope, rules);
    }

    private static Receipt reject(Request request, Status status) {
        return new Receipt(request.exchange(), status, null);
    }
}
