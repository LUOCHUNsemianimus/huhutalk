package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.SocialSettingsPayloads.*;
import com.huhutalk.network.SocialSettingsPayloads.Request;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public final class SocialSettingsService {
    private SocialSettingsService() {}

    public static boolean authenticated(ServerPlayer player) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.connection == null
                || server.getPlayerList().getPlayer(player.getUUID()) != player) return false;
        var connection = player.connection.connection;
        return connection.isConnected() && PacketTransport.supports(connection);
    }

    public static Receipt settings(ServerPlayer player, Request request) {
        if (!authenticated(player) || !player.level().dimension().location().equals(request.dimension())) {
            return new Receipt(request.exchange(), Status.UNAVAILABLE, null);
        }
        try {
            return apply(SpaceService.socialPolicy(player.getServer()), player.getUUID(), player.hasPermissions(2),
                    id -> SpaceService.ownedSocialMaid(player, id), request, System.currentTimeMillis());
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Unable to access social policy", error);
            return new Receipt(request.exchange(), Status.STORAGE_ERROR, null);
        }
    }

    public static SourceReceipt source(ServerPlayer player, SourceRequest request) {
        return readSource(authenticated(player), player.level().dimension().location(),
                request, id -> SpaceService.automaticSource(player, id));
    }

    static SourceReceipt readSource(boolean authenticated, ResourceLocation dimension, SourceRequest request,
                                    Function<String, SpaceService.AutomaticSource> ownedSource) {
        if (!authenticated || !dimension.equals(request.dimension())) {
            return new SourceReceipt(request.exchange(), Status.UNAVAILABLE, null);
        }
        String maidId = request.maidId();
        if (maidId.isBlank() || maidId.contains("/")) {
            return new SourceReceipt(request.exchange(), Status.INVALID, null);
        }
        var source = ownedSource.apply(maidId);
        if (source.status() == SpaceService.SourceStatus.MAID_UNAVAILABLE) {
            return new SourceReceipt(request.exchange(), Status.UNAVAILABLE, null);
        }
        return new SourceReceipt(request.exchange(), Status.OK, source);
    }

    public static EventBudgetReceipt eventBudget(ServerPlayer player, EventBudgetRequest request) {
        if (!authenticated(player)) return budgetFailure(request, Status.UNAVAILABLE);
        boolean admin = player.hasPermissions(2);
        var status = budgetPermission(player.level().dimension().location(), admin, request);
        if (status != Status.OK) return budgetFailure(request, status);
        var server = player.getServer();
        try {
            return applyBudget(SpaceService.socialPolicy(server).groupEvents(), GroupChatService.store(server),
                    player.level().dimension().location(), admin, request, System.currentTimeMillis());
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Unable to access the event budget", error);
            return budgetFailure(request, Status.STORAGE_ERROR);
        }
    }

    static EventBudgetReceipt applyBudget(GroupEventBudget budget, GroupChatStore chat, ResourceLocation dimension,
                                          boolean admin, EventBudgetRequest request, long now) throws IOException {
        var status = budgetPermission(dimension, admin, request);
        if (status != Status.OK) return budgetFailure(request, status);
        synchronized (budget) {
            if (request.write() && budget.unlimited()) return budgetFailure(request, Status.FORBIDDEN);
            if (request.write()) {
                budget.recover(chat);
                budget.setLimit(request.limit());
            }
            var balance = budget.balance(now, chat);
            return new EventBudgetReceipt(request.exchange(), Status.OK, balance.limit(), balance.used(),
                    balance.remaining());
        }
    }

    private static Status budgetPermission(ResourceLocation dimension, boolean admin, EventBudgetRequest request) {
        if (!dimension.equals(request.dimension())) return Status.UNAVAILABLE;
        if (request.write() && !admin) return Status.FORBIDDEN;
        return request.limit() < 0 ? Status.INVALID : Status.OK;
    }

    private static EventBudgetReceipt budgetFailure(EventBudgetRequest request, Status status) {
        return new EventBudgetReceipt(request.exchange(), status, 0, 0, 0);
    }

    static Receipt apply(SocialPolicyStore store, UUID actor, boolean admin, Function<String, Optional<Scope>> ownedMaid,
                         Request request, long now) throws IOException {
        String maidId = request.maidId();
        boolean maidSettings = !maidId.isEmpty();
        Field field = request.field();
        boolean worldEditor = admin && !maidSettings;
        if (!permitted(field, maidSettings, worldEditor)) {
            return new Receipt(request.exchange(), Status.FORBIDDEN, null);
        }
        if (!valid(field, request.value()) || (maidSettings && (maidId.isBlank() || maidId.contains("/")))) {
            return new Receipt(request.exchange(), Status.INVALID, null);
        }

        Scope scope = maidSettings ? new Scope(actor, maidId) : null;
        if (maidSettings && ownedMaid.apply(maidId).filter(scope::equals).isEmpty()) {
            return new Receipt(request.exchange(), Status.UNAVAILABLE, null);
        }
        synchronized (store) {
            if (store.controls().unlimited() && (field == Field.DAILY_LIMIT || field == Field.WORLD_UNLIMITED))
                return new Receipt(request.exchange(), Status.FORBIDDEN, null);
            update(store, actor, scope, field, request.value());
            var snapshot = new Snapshot(store.world(), store.usedToday(now), worldEditor,
                    restrictions(store, actor, scope),
                    maidSettings ? store.effective(scope) : store.effectiveOwner(actor),
                    maidSettings ? store.preferences(scope) : Preferences.DEFAULT,
                    maidSettings ? store.activityPermissions(scope) : ActivityPermissions.DISABLED);
            return new Receipt(request.exchange(), Status.OK, snapshot);
        }
    }

    private static boolean permitted(Field field, boolean maidSettings, boolean worldEditor) {
        return switch (field) {
            case ACTIVITY, DAILY_LIMIT, WORLD_UNLIMITED, WORLD_BUDGET_PAUSED, WORLD_PRIVATE_CHAT,
                    WORLD_SPACE_POST, WORLD_SPACE_INTERACTION, FREE_WORLD, WORLD_AUTONOMOUS_OUTING,
                    WORLD_PAUSE_WORK, WORLD_TEAM_RECRUITMENT, WORLD_FRIENDLY_RESOURCES -> worldEditor;
            case WORLD_GREETING, WORLD_VOICE, WORLD_VIDEO, GROUP_REMINDER -> !maidSettings;
            case SHARING, OUTLET, MAID_AUTONOMOUS_OUTING, MAID_PAUSE_WORK -> maidSettings;
            default -> true;
        };
    }

    private static boolean valid(Field field, int value) {
        return switch (field) {
            case READ, WORLD_UNLIMITED -> value == 0;
            case ACTIVITY -> value >= 0 && value < Activity.values().length;
            case WORLD_SPACE_INTERACTION -> value >= 0 && value < Interaction.values().length;
            case DAILY_LIMIT -> value >= 0;
            case SHARING, OUTLET -> value >= -1 && value <= 1;
            default -> value == 0 || value == 1;
        };
    }

    private static Restrictions restrictions(SocialPolicyStore store, UUID actor, Scope scope) {
        return scope == null ? store.ownerRestrictions(actor) : store.maidRestrictions(scope);
    }

    private static void update(SocialPolicyStore store, UUID actor, Scope scope, Field field, int value)
            throws IOException {
        boolean enabled = value == 1;
        var world = store.world();
        var rules = restrictions(store, actor, scope);
        switch (field) {
            case READ -> {}
            case ACTIVITY -> store.setWorld(world.withActivity(Activity.values()[value]));
            case DAILY_LIMIT -> store.setWorld(world.withBudget(value, false, world.budgetPaused()));
            case WORLD_UNLIMITED -> store.setWorld(world.withBudget(world.dailyLimit(), true, world.budgetPaused()));
            case WORLD_BUDGET_PAUSED -> store.setWorld(world.withBudget(world.dailyLimit(), world.unlimited(), enabled));
            case WORLD_PRIVATE_CHAT -> store.setWorld(world.withChannels(!enabled, world.blockSpacePost(), world.interaction()));
            case WORLD_SPACE_POST -> store.setWorld(world.withChannels(world.blockPrivateChat(), !enabled, world.interaction()));
            case WORLD_SPACE_INTERACTION -> store.setWorld(world.withChannels(world.blockPrivateChat(), world.blockSpacePost(), Interaction.values()[value]));
            case FREE_WORLD -> store.setWorld(world.withFreeWorld(enabled));
            case WORLD_AUTONOMOUS_OUTING -> store.setWorld(world.withActivityPermissions(world.activities().withOuting(enabled)));
            case WORLD_PAUSE_WORK -> store.setWorld(world.withActivityPermissions(world.activities().withPauseWork(enabled)));
            case WORLD_TEAM_RECRUITMENT -> store.setWorld(world.withTeamRecruitment(enabled));
            case WORLD_FRIENDLY_RESOURCES -> store.setWorld(world.withFriendlyResources(enabled));
            case SHARING -> store.setPreferences(scope, new Preferences(value, store.preferences(scope).outlet()));
            case OUTLET -> store.setPreferences(scope, new Preferences(store.preferences(scope).sharing(), value));
            default -> {
                Restrictions updated = switch (field) {
                    case SOCIAL -> rules.withSocialBlocked(!enabled);
                    case PRIVATE_CHAT -> rules.withBlocked(Channel.PRIVATE_CHAT, !enabled);
                    case SPACE_POST -> rules.withBlocked(Channel.SPACE_POST, !enabled);
                    case SPACE_INTERACTION -> rules.withBlocked(Channel.SPACE_INTERACTION, !enabled);
                    case WORLD_GREETING -> rules.withWorldContact(WorldContact.GREETING, enabled);
                    case WORLD_VOICE -> rules.withWorldContact(WorldContact.VOICE, enabled);
                    case WORLD_VIDEO -> rules.withWorldContact(WorldContact.VIDEO, enabled);
                    case GROUP_REMINDER -> rules.withGroupReminder(enabled);
                    case MAID_AUTONOMOUS_OUTING -> rules.withActivityPermissions(rules.activities().withOuting(enabled));
                    case MAID_PAUSE_WORK -> rules.withActivityPermissions(rules.activities().withPauseWork(enabled));
                    default -> throw new IllegalStateException("Unexpected restriction: " + field);
                };
                if (scope == null) store.setOwnerRestrictions(actor, updated);
                else store.setMaidRestrictions(scope, updated);
            }
        }
    }
}
