package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.LimitView;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.lang.ref.WeakReference;
import net.minecraft.world.level.storage.LevelResource;
import com.huhutalk.common.chat.GroupChat.Kind;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Server-thread only; confirmation tickets are bound to the live player connection. */
public final class AutonomyService {
    private AutonomyService() {}
    public static final UUID WORLD = new UUID(0, 0);
    public enum Action { READ, RESET_WORLD, UNLIMIT_WORLD, RESTORE_WORLD, RESET_MINE, UNLIMIT_MINE, RESTORE_MINE, INTERVALS, RHYTHM_SAVE, RHYTHM_DAILY, RHYTHM_ACTIVE, UNIFIED_SAVE, UNIFIED_DAILY, UNIFIED_ACTIVE }
    public enum Status { OK, INVALID, FORBIDDEN, STALE, BUSY, ERROR }
    public enum Notice { NONE, PAYMENT_MINE, PAYMENT_OTHER, WORLD_CALLS, WORLD_EVENTS, WORLD_RESERVE, PAYMENT_RESERVE }
    public enum Reason { NONE, DISABLED, PAUSED, PENDING, EXHAUSTED, LOW, UNLIMITED, UNAVAILABLE }
    public record Minutes(int group, int privateChat, int space, SocialPolicyStore.Rhythm rhythm,
                          int savedGroup, int savedPrivate, int savedSpace, boolean hasSavedCustom) {
        public Minutes(int group, int privateChat, int space) { this(group, privateChat, space, null, 0, 0, 0, false); }
    }
    public static boolean rhythmAction(Action action) {
        return action == Action.INTERVALS || action == Action.RHYTHM_SAVE || action == Action.RHYTHM_DAILY || action == Action.RHYTHM_ACTIVE || unifiedAction(action);
    }
    public static boolean unifiedAction(Action action) {
        return action == Action.UNIFIED_SAVE || action == Action.UNIFIED_DAILY || action == Action.UNIFIED_ACTIVE;
    }
    static boolean validParameters(Action action, int group, int dm, int space) {
        return action == Action.INTERVALS ? validMinutes(group) && validMinutes(dm) && validMinutes(space)
                : group == 0 && dm == 0 && space == 0;
    }
    public record World(long used, long total, int limit, long eventsUsed, long eventsTotal, int eventsLimit,
                        boolean unlimited, boolean legacyUnlimited, boolean paused, Reason reason) {}
    public record Mine(long used, int limit, boolean unlimited, boolean paused, Reason reason) {}
    public record State(Status status, UUID token, boolean canManageWorld, boolean canManageMine,
                        World world, Mine mine, Minutes minutes, boolean restoreDefaultPossible, Notice notice, boolean worldRecovered, boolean paymentRecovered) {}

    private record Guard(ResourceLocation dimension, UUID group, List<Member> members,
                         long day, Access access, SocialPolicyStore.WorldPolicy policy,
                         SocialPolicyStore.Controls controls, long used, long gross, GroupEventBudget.Balance events,
                         long eventGross, boolean pending, LimitView payer, boolean payerPending, boolean opening, GroupPaymentService.Diagnostic diagnostic, boolean payerCanJudge) {}
    private record Ticket(UUID token, long expires, Guard guard, WeakReference<Object> connection) {}
    private static final Map<ServerPlayer, Ticket> TICKETS = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> READS = new WeakHashMap<>();
    private static final long DAY = 86_400_000L;
    private static State fail(Status status) { return new State(status, null, false, false, null, null, null, false, Notice.NONE, false, false); }
    static boolean validMinutes(int n) { return n == 0 || n >= 5 && n <= 240; }
    static boolean permitted(Access access) { return access == Access.LOCAL || access == Access.ADMIN; }
    static boolean validTicket(UUID supplied, UUID expected, long now, long expires) {
        return supplied != null && supplied.equals(expected) && now - expires < 0;
    }
    static Reason reason(boolean paused, boolean enabled, boolean unlimited, boolean pending, long used, long limit) {
        if (paused) return Reason.PAUSED;
        if (!enabled) return Reason.DISABLED;
        if (unlimited) return Reason.UNLIMITED;
        if (pending) return Reason.PENDING;
        if (used >= limit) return Reason.EXHAUSTED;
        return used * 4 >= limit * 3 ? Reason.LOW : Reason.NONE;
    }

    /** Shared eligibility for the current snapshot; the service also checks live reservations. */
    public static boolean eligible(Action action, State s) {
        if (s == null || s.status() != Status.OK) return false;
        if (rhythmAction(action)) return s.canManageWorld();
        World w = s.world();
        if (action == Action.RESET_WORLD || action == Action.UNLIMIT_WORLD || action == Action.RESTORE_WORLD) {
            if (!s.canManageWorld() || w == null) return false;
            if (action == Action.RESTORE_WORLD) return w.unlimited();
            if (w.paused() || w.reason() == Reason.PENDING || w.limit() <= 0 || w.eventsLimit() <= 0 || w.unlimited()) return false;
            if (action == Action.UNLIMIT_WORLD) return true;
            return (!w.legacyUnlimited() && w.used() > 0) || w.eventsUsed() > 0;
        }
        Mine m = s.mine();
        if (!s.canManageMine() || m == null || m.paused()) return false;
        return switch (action) {
            case RESET_MINE -> !m.unlimited() && m.limit() > 0 && m.used() > 0;
            case UNLIMIT_MINE -> !m.unlimited() && m.limit() > 0;
            case RESTORE_MINE -> m.unlimited();
            default -> false;
        };
    }

    public static State handle(ServerPlayer player, UUID group, Action action, UUID token,
                               int groupMinutes, int privateMinutes, int spaceMinutes) {
        if (player == null || group == null || action == null) return fail(Status.INVALID);
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.hasDisconnected() || player.connection == null
                || !player.connection.connection.isConnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) return fail(Status.FORBIDDEN);
        long tick = System.nanoTime();
        Ticket ticket = TICKETS.remove(player);
        if (action == Action.READ) {
            if (token != null || groupMinutes != 0 || privateMinutes != 0 || spaceMinutes != 0) return fail(Status.INVALID);
            Long last = READS.get(player);
            if (last != null && tick - last < 250_000_000L) return fail(Status.BUSY);
            READS.put(player, tick);
        } else {
            if (ticket == null || !validTicket(token, ticket.token(), tick, ticket.expires())) return fail(Status.STALE);
            if (!validParameters(action, groupMinutes, privateMinutes, spaceMinutes)) return fail(Status.INVALID);
        }
        try {
            long now = System.currentTimeMillis();
            var policy = SpaceService.socialPolicy(server);
            Guard live = guard(player, group, policy, now);
            if (action != Action.READ) {
                if (ticket.connection().get() != player.connection.connection || !live.equals(ticket.guard())) return fail(Status.STALE);
                Status result = apply(player, policy, live, action, now, groupMinutes, privateMinutes, spaceMinutes);
                if (result != Status.OK) return fail(result);
                live = guard(player, group, policy, System.currentTimeMillis());
            }
            UUID next = UUID.randomUUID();
            TICKETS.put(player, new Ticket(next, System.nanoTime() + 180_000_000_000L, live, new WeakReference<>(player.connection.connection)));
            return state(live, next, action == Action.RESTORE_MINE);
        } catch (SecurityException denied) {
            return fail(Status.FORBIDDEN);
        } catch (IOException | IllegalStateException | IllegalArgumentException | ArithmeticException failure) {
            return fail(Status.ERROR);
        }
    }

    private static Guard guard(ServerPlayer player, UUID id, SocialPolicyStore policy, long now) throws IOException {
        List<Member> members = null;
        LimitView payer = null;
        boolean payerPending = false;
        boolean opening = false;
        boolean payerCanJudge = false;
        boolean paymentEnabled = false;
        GroupPaymentService.Diagnostic diagnostic = null;
        if (!WORLD.equals(id)) {
            var group = GroupChatService.store(player.server).playerGroup(id, Actor.player(player.getUUID()));
            members = List.copyOf(group.members());
            opening = members.stream().anyMatch(m -> m.actor().kind() == Kind.MAID)
                    && GroupChatSchedulingSettings.load(player.server.getWorldPath(LevelResource.ROOT), false).openingEnabled(id);
            var payments = GroupPaymentAccess.payments(player.server);
            diagnostic = payments.diagnostic(id, player.getUUID(), group.solePlayer().isPresent());
            paymentEnabled = payments.autonomyPaymentEnabled(id);
            payerPending = payments.hasPending(id);
            payerCanJudge = payments.canJudgeAutonomously(id, true);
            if (!paymentEnabled) diagnostic = null;
            if (GroupPaymentAccess.paymentConnection(player)) {
                var view = payments.inspectLimit(player, id, true);
                if (view.key() != null && view.key().owner().equals(player.getUUID())) {
                    payer = view;
                }
            }
        }
        var events = policy.groupEvents();
        return new Guard(player.serverLevel().dimension().location(), id, members,
                Math.floorDiv(now, DAY), WorldPlanChange.read(player).access(), policy.world(), policy.controls(),
                policy.usedToday(now), policy.grossToday(now), events.balance(now), events.grossUsed(now),
                policy.hasPendingAutomation(now), payer, payerPending, opening, diagnostic, payerCanJudge);
    }

    private static State state(Guard g, UUID token, boolean restore) {
        var w = g.policy(); var c = g.controls(); var e = g.events();
        Reason calls = reason(w.budgetPaused(), (w.unlimited() || w.dailyLimit() > 0), w.unlimited() || c.unlimited(), g.pending(), g.used(), w.dailyLimit());
        Reason event = reason(w.budgetPaused(), e.limit() > 0, c.unlimited(), g.pending(), e.used(), e.limit());
        Reason combined = g.pending() && !w.budgetPaused() ? Reason.PENDING : calls == Reason.EXHAUSTED || event == Reason.EXHAUSTED ? Reason.EXHAUSTED
                : calls == Reason.LOW || event == Reason.LOW ? Reason.LOW
                : calls == Reason.NONE ? event : calls;
        World world = new World(g.used(), g.gross(), w.dailyLimit(), e.used(), g.eventGross(), e.limit(),
                c.unlimited(), w.unlimited(), w.budgetPaused(), combined);
        Mine mine = null; boolean canMine = false;
        if (g.payer() != null) {
            var v = g.payer(); var k = v.key();
            canMine = v.editable() && !k.paused() && !g.payerPending()
                    && (v.source() == GroupPaymentService.TextState.READY || v.source() == GroupPaymentService.TextState.DAILY_LIMIT);
            mine = new Mine(v.used(), k.limit(), k.limit() == -1, k.paused(),
                    canMine || k.paused() || g.payerPending()
                            ? reason(k.paused(), k.limit() != 0, k.limit() == -1, g.payerPending(), v.used(), k.limit())
                            : Reason.UNAVAILABLE);
        }
        return new State(Status.OK, token, permitted(g.access()), canMine, world, mine,
                new Minutes(c.groupMinutes(), c.privateMinutes(), c.spaceMinutes(), c.rhythm(), permitted(g.access()) ? c.savedGroup() : 0, permitted(g.access()) ? c.savedPrivate() : 0, permitted(g.access()) ? c.savedSpace() : 0, permitted(g.access()) && c.hasSavedCustom()), restore, notice(g),
                worldRecovered(g), paymentRecovered(g));
    }

    static boolean ownFunding(GroupPaymentService.Funding funding) {
        return funding == GroupPaymentService.Funding.SOLE || funding == GroupPaymentService.Funding.SELF;
    }
    static Notice decideNotice(boolean active, GroupPaymentService.Diagnostic d, boolean payerCanJudge,
                               boolean worldUnlimited, long worldUsed, int worldLimit,
                               boolean eventsUnlimited, long eventsUsed, int eventsLimit) {
        if (!active || d == null || (d.state() != GroupPaymentService.TextState.READY
                && d.state() != GroupPaymentService.TextState.DAILY_LIMIT)) return Notice.NONE;
        if (d.state() == GroupPaymentService.TextState.DAILY_LIMIT)
            return ownFunding(d.funding()) ? Notice.PAYMENT_MINE : Notice.PAYMENT_OTHER;
        if (!worldUnlimited && worldUsed >= worldLimit) return Notice.WORLD_CALLS;
        if (!eventsUnlimited && eventsUsed >= eventsLimit) return Notice.WORLD_EVENTS;
        if (!worldUnlimited && !com.huhutalk.common.chat.PaceProfile.canJudge(worldUsed, worldLimit, true)) return Notice.WORLD_RESERVE;
        if (ownFunding(d.funding()) && !payerCanJudge) return Notice.PAYMENT_RESERVE;
        return Notice.NONE;
    }
    private static boolean active(Guard g) {
        return !WORLD.equals(g.group()) && g.opening() && !g.policy().budgetPaused()
                && g.policy().dailyLimit() != 0 && g.events().limit() != 0 && !g.pending() && !g.payerPending();
    }
    private static Notice notice(Guard g) {
        return decideNotice(active(g), g.diagnostic(), g.payerCanJudge(),
                g.policy().unlimited() || g.controls().unlimited(), g.used(), g.policy().dailyLimit(),
                g.controls().unlimited(), g.events().used(), g.events().limit());
    }
    private static boolean worldRecovered(Guard g) {
        return active(g) && (g.policy().unlimited() || g.controls().unlimited()
                || com.huhutalk.common.chat.PaceProfile.canJudge(g.used(), g.policy().dailyLimit(), true))
                && (g.controls().unlimited() || g.events().used() < g.events().limit());
    }
    private static boolean paymentRecovered(Guard g) {
        return active(g) && g.diagnostic() != null && g.diagnostic().state() == GroupPaymentService.TextState.READY
                && g.payerCanJudge();
    }

    private static Status apply(ServerPlayer player, SocialPolicyStore policy, Guard g, Action action, long now,
                                int group, int dm, int space) throws IOException {
        if (action == Action.RESET_MINE || action == Action.UNLIMIT_MINE || action == Action.RESTORE_MINE) {
            if (WORLD.equals(g.group()) || !state(g, null, false).canManageMine()) return Status.FORBIDDEN;
            var v = g.payer(); var key = v.key();
            if (!eligible(action, state(g, null, false))) return Status.INVALID;
            var payments = GroupPaymentAccess.payments(player.server);
            boolean done = action == Action.RESTORE_MINE
                    ? payments.restoreLimit(player, g.group(), true, key, v.used(), payments.quotaDay())
                    : payments.renewLimit(player, g.group(), true, key, v.used(), payments.quotaDay(), action == Action.UNLIMIT_MINE);
            return done ? Status.OK : Status.STALE;
        }
        if (!permitted(g.access())) return Status.FORBIDDEN;
        if (!rhythmAction(action) && (!eligible(action, state(g, null, false))
                || (action != Action.RESTORE_WORLD && g.pending()))) return Status.INVALID;
        switch (action) {
            case RESET_WORLD: return policy.resetToday(now) ? Status.OK : Status.STALE;
            case UNLIMIT_WORLD:
                if (g.policy().budgetPaused() || g.policy().dailyLimit() <= 0 || g.events().limit() <= 0) return Status.FORBIDDEN;
                return policy.unlimitedAutomation(true) ? Status.OK : Status.STALE;
            case RESTORE_WORLD: return policy.unlimitedAutomation(false) ? Status.OK : Status.STALE;
            case INTERVALS: policy.setRhythm(SocialPolicyStore.Rhythm.CUSTOM, group, dm, space); return Status.OK;
            case RHYTHM_SAVE: policy.setRhythm(SocialPolicyStore.Rhythm.SAVE, 0, 0, 0); return Status.OK;
            case RHYTHM_DAILY: policy.setRhythm(SocialPolicyStore.Rhythm.DAILY, 0, 0, 0); return Status.OK;
            case RHYTHM_ACTIVE: policy.setRhythm(SocialPolicyStore.Rhythm.ACTIVE, 0, 0, 0); return Status.OK;
            case UNIFIED_SAVE: return policy.setUnifiedRhythm(SocialPolicyStore.Rhythm.SAVE) ? Status.OK : Status.INVALID;
            case UNIFIED_DAILY: return policy.setUnifiedRhythm(SocialPolicyStore.Rhythm.DAILY) ? Status.OK : Status.INVALID;
            case UNIFIED_ACTIVE: return policy.setUnifiedRhythm(SocialPolicyStore.Rhythm.ACTIVE) ? Status.OK : Status.INVALID;
            default: return Status.INVALID;
        }
    }
}
