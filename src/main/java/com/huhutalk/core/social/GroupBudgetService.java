package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.LimitKey;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupBudgetPayloads;
import com.huhutalk.network.GroupBudgetPayloads.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.huhutalk.common.chat.WorldBudgetPreset;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import java.util.WeakHashMap;

/** Server-thread only. Every edit consumes one preview token. */
public final class GroupBudgetService {
    private GroupBudgetService() {}
    private static final Map<ServerPlayer, Ticket> edits = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> reads = new WeakHashMap<>();
    private static final Map<ServerPlayer, WorldTicket> worldEdits = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> worldReads = new WeakHashMap<>();
    private record WorldTicket(ResourceLocation dimension, long expires, Snapshot before) {}
    private record Ticket(UUID group, ResourceLocation dimension, List<Member> members, long expires,
                          Snapshot before, LimitKey key) {}

    static void membershipChanged(net.minecraft.server.MinecraftServer server, UUID group) {
        edits.entrySet().removeIf(entry -> entry.getKey().getServer() == server
                && entry.getValue().group().equals(group));
    }

    public static Result handleRecommendedPair(ServerPlayer player, Pair pair) {
        var request = new Request(pair.id(), pair.group(), pair.token(), Field.EVENTS, 0);
        return GroupBudgetPayloads.WORLD_ID.equals(pair.group())
                ? handleWorld(player, new WorldRequest(request, pair.preset()), true)
                : handle(player, request, pair.preset(), false, true);
    }

    public static Result handlePacePair(ServerPlayer player, Pair pair) {
        return handle(player,new Request(pair.id(),pair.group(),pair.token(),Field.EVENTS,0),pair.preset(),true, false);
    }
    public static Result handlePair(ServerPlayer player, Pair pair) {
        return handle(player,new Request(pair.id(),pair.group(),pair.token(),Field.EVENTS,0),pair.preset(),false, false);
    }

    public static Result handle(ServerPlayer player, Request r) {
        return handle(player,r,null,false, false);
    }

    private static Result handle(ServerPlayer player, Request r, WorldBudgetPreset preset,boolean paced, boolean recommended) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.hasDisconnected() || player.connection == null || !player.connection.connection.isConnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player)
            return result(r, Status.FORBIDDEN);
        long now = System.nanoTime();
        boolean read = r.field() == Field.READ;
        Ticket ticket = edits.get(player);
        if (read) {
            if (r.token() != null || r.value() != 0) return result(r, Status.INVALID);
            var last = reads.get(player);
            if (last != null && now - last < 150_000_000L) return result(r, Status.BUSY);
            reads.put(player, now);
            edits.remove(player);
        } else {
            if (ticket == null || !ticket.before().token().equals(r.token()) || !ticket.group().equals(r.group()))
                return result(r, Status.STALE);
            edits.remove(player);
            if (now - ticket.expires() >= 0 || !ticket.dimension().equals(player.serverLevel().dimension().location()))
                return result(r, Status.STALE);
        }
        try {
            var chat = GroupChatService.store(server);
            var group = chat.playerGroup(r.group(), Actor.player(player.getUUID()));
            if (!read && !group.members().equals(ticket.members())) return result(r, Status.STALE);
            boolean admin = player.hasPermissions(2);
            var policy = SpaceService.socialPolicy(server);
            if (!read) {
                if (preset != null) {
                    var status = changePair(policy,admin,ticket.before(),preset,paced,recommended);
                    if (status != Status.OK) return result(r,status);
                } else if (r.field() == Field.GROUP) {
                    if (!GroupPaymentAccess.paymentConnection(player) || ticket.key() == null
                            || !ticket.before().model().editable()) return result(r, Status.FORBIDDEN);
                    if (r.value() < -1) return result(r, Status.INVALID);
                    if (!GroupPaymentAccess.payments(server).updateLimit(player, group.id(), true, ticket.key(), r.value()))
                        return result(r, Status.STALE);
                    if (ticket.key().limit() != r.value()) GroupChatScheduler.settingsChanged(server, group.id());
                } else {
                    var status = changeWorld(policy, admin, ticket.before(), r.field(), r.value());
                    if (status != Status.OK) return result(r, status);
                }
            }
            var events = policy.groupEvents();
            events.recover(chat);
            long time = System.currentTimeMillis();
            var balance = events.balance(time);
            var world = policy.world();
            Model model = null;
            LimitKey key = null;
            if (GroupPaymentAccess.paymentConnection(player)) {
                var view = GroupPaymentAccess.payments(server).inspectLimit(player, group.id(), true);
                key = view.key();
                model = new Model(view.funding(), view.source(), key != null, view.editable(),
                        key != null && key.paused(), key == null ? 0 : key.limit(), view.used());
            }
            var snapshot = new Snapshot(UUID.randomUUID(), admin, balance.limit(), balance.used(), balance.remaining(),
                    world.unlimited() ? -1 : world.dailyLimit(), policy.usedToday(time), world.budgetPaused(), model);
            edits.put(player, new Ticket(group.id(), player.serverLevel().dimension().location(), group.members(),
                    now + 180_000_000_000L, snapshot, key));
            return new Result(r.id(), group.id(), Status.OK, snapshot);
        } catch (SecurityException denied) {
            return result(r, Status.FORBIDDEN);
        } catch (IOException | IllegalStateException | IllegalArgumentException failure) {
            return result(r, Status.ERROR);
        }
    }

    static boolean validWorldRequest(Request r, WorldBudgetPreset preset) {
        if (!GroupBudgetPayloads.WORLD_ID.equals(r.group()) || r.field() == null || r.field() == Field.GROUP) return false;
        if (preset != null) return r.field() == Field.EVENTS && r.value() == 0 && preset != WorldBudgetPreset.CUSTOM;
        return r.field() != Field.READ || (r.token() == null && r.value() == 0);
    }

    static boolean validWorldTicket(UUID token, ResourceLocation dimension, long now,
                                    UUID expectedToken, ResourceLocation expectedDimension, long expires) {
        return expectedToken.equals(token) && expectedDimension.equals(dimension) && now - expires < 0;
    }

    static boolean worldUnchanged(SocialPolicyStore policy, Snapshot before) throws IOException {
        var world = policy.world();
        return (policy.controls().unlimited() == (before.remaining() == Long.MAX_VALUE))
                && policy.groupEvents().balance(System.currentTimeMillis()).limit() == before.events()
                && (world.unlimited() ? -1 : world.dailyLimit()) == before.calls()
                && world.budgetPaused() == before.paused();
    }

    public static Result handleWorld(ServerPlayer player, WorldRequest request) {
        return handleWorld(player, request, false);
    }

    private static Result handleWorld(ServerPlayer player, WorldRequest request, boolean recommended) {
        Request r = request.request();
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.hasDisconnected() || player.connection == null || !player.connection.connection.isConnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player)
            return result(r, Status.FORBIDDEN);
        if (!validWorldRequest(r, request.preset())) return result(r, Status.INVALID);
        long now = System.nanoTime();
        boolean read = r.field() == Field.READ;
        WorldTicket ticket = worldEdits.get(player);
        if (read) {
            var last = worldReads.get(player);
            if (last != null && now - last < 150_000_000L) return result(r, Status.BUSY);
            worldReads.put(player, now);
            worldEdits.remove(player);
        } else {
            if (ticket == null || !ticket.before().token().equals(r.token())) return result(r, Status.STALE);
            worldEdits.remove(player);
            if (!validWorldTicket(r.token(), player.serverLevel().dimension().location(), now,
                    ticket.before().token(), ticket.dimension(), ticket.expires())) return result(r, Status.STALE);
        }
        try {
            boolean admin = player.hasPermissions(2);
            var policy = SpaceService.socialPolicy(server);
            var events = policy.groupEvents();
            events.recover(GroupChatService.store(server));
            if (!read) {
                if (!admin || !ticket.before().admin()) return result(r, Status.FORBIDDEN);
                if (!worldUnchanged(policy, ticket.before())) return result(r, Status.STALE);
                var status = request.preset() != null
                        ? changePair(policy, admin, ticket.before(), request.preset(), true, recommended)
                        : changeWorld(policy, admin, ticket.before(), r.field(), r.value());
                if (status != Status.OK) return result(r, status);
            }
            long time = System.currentTimeMillis();
            var balance = events.balance(time);
            var world = policy.world();
            var snapshot = new Snapshot(UUID.randomUUID(), admin, balance.limit(), balance.used(), balance.remaining(),
                    world.unlimited() ? -1 : world.dailyLimit(), policy.usedToday(time), world.budgetPaused(), null);
            worldEdits.put(player, new WorldTicket(player.serverLevel().dimension().location(), now + 180_000_000_000L, snapshot));
            return new Result(r.id(), GroupBudgetPayloads.WORLD_ID, Status.OK, snapshot);
        } catch (SecurityException denied) {
            return result(r, Status.FORBIDDEN);
        } catch (IOException | IllegalStateException | IllegalArgumentException failure) {
            return result(r, Status.ERROR);
        }
    }

    static Status changePair(SocialPolicyStore policy, boolean admin, Snapshot before, WorldBudgetPreset preset)
            throws IOException {
        return changePair(policy,admin,before,preset,false);
    }

    static Status changePair(SocialPolicyStore policy,boolean admin, Snapshot before,WorldBudgetPreset preset,
                             boolean paced) throws IOException {
        return changePair(policy, admin, before, preset, paced, false);
    }

    static Status changePair(SocialPolicyStore policy, boolean admin, Snapshot before, WorldBudgetPreset preset,
                             boolean paced, boolean recommended) throws IOException {
        if (!admin || !before.admin()) return Status.FORBIDDEN;
        if (preset == WorldBudgetPreset.CUSTOM) return Status.INVALID;
        if (policy.controls().unlimited() || before.remaining() == Long.MAX_VALUE) return Status.STALE;
        var quote = new Quote(before.events(),before.calls(),before.paused(),Access.ADMIN);
        if (!quote.equals(WorldPlanChange.read(policy,Access.ADMIN))) return Status.STALE;
        if (recommended) {
            var target = WorldQuotaRecommendation.valueOf(preset.name());
            if (!WorldPlanChange.applyLimits(policy, quote, target.events(0), target.calls(0), () -> true)) return Status.STALE;
        } else if (paced) {
            var p=com.huhutalk.common.chat.PaceProfile.valueOf(preset.name());
            if (!WorldPlanChange.applyLimits(policy,quote,p.events,p.calls,() -> true)) return Status.STALE;
        } else if (!WorldPlanChange.apply(policy,quote,preset,() -> true)) return Status.STALE;
        return Status.OK;
    }

    static Status changeWorld(SocialPolicyStore policy, boolean admin, Snapshot before, Field field, int next)
            throws IOException {
        if (!admin || !before.admin()) return Status.FORBIDDEN;
        if (policy.controls().unlimited() != (before.remaining() == Long.MAX_VALUE)) return Status.STALE;
        if (policy.controls().unlimited() && (field == Field.EVENTS || field == Field.CALLS)) return Status.FORBIDDEN;
        if (field == Field.EVENTS) {
            if (next < 0) return Status.INVALID;
            var events = policy.groupEvents();
            if (events.balance(System.currentTimeMillis()).limit() != before.events()) return Status.STALE;
            events.setLimit(next);
            return Status.OK;
        }
        var world = policy.world();
        if ((world.unlimited() ? -1 : world.dailyLimit()) != before.calls()
                || world.budgetPaused() != before.paused()) return Status.STALE;
        if (field == Field.CALLS && next >= -1) {
            policy.setWorld(world.withBudget(next == -1 ? world.dailyLimit() : next, next == -1, world.budgetPaused()));
        } else if (field == Field.PAUSE && (next == 0 || next == 1)) {
            policy.setWorld(world.withBudget(world.dailyLimit(), world.unlimited(), next == 1));
        } else return Status.INVALID;
        return Status.OK;
    }

    private static Result result(Request r, Status status) {
        return new Result(r.id(), r.group(), status, null);
    }
}
