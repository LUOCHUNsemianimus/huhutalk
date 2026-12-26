package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import com.huhutalk.network.GroupPlanPayloads.*;
import com.huhutalk.network.GroupPlanPayloads.Status;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import java.io.IOException;
import java.util.*;
import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.common.chat.WorldBudgetPreset;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import com.huhutalk.core.space.SpaceService;

/** Short-lived preview bound to a live player. Only the linked channel can request a world increase. */
public final class GroupPlanService {
    private GroupPlanService() {}
    private static final Map<ServerPlayer, Ticket> pending = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> reads = new WeakHashMap<>();

    record Guard(Group group, Scheduling schedule, AutonomySnapshot timing, boolean greeting,
                 LimitKey key, boolean owner, boolean payer, Funding funding, TextState source,
                 ResourceLocation dimension) {
        boolean permits(Request request) {
            return permits(request, null);
        }
        boolean permits(Request request, Values custom) {
            return (request.plan() == Plan.CUSTOM ? custom != null && custom.valid() : custom == null)
                    && (request.schedule() || request.limit())
                    && (!request.schedule() || owner && !timing.disabled())
                    && (!request.limit() || payer && key != null && !key.paused())
                    && group.members().stream().anyMatch(m -> m.actor().kind() == Kind.MAID);
        }
    }
    record Ticket(UUID token, long expires, Guard guard, Quote quote, boolean smart, PaceProfile profile, boolean initialize, RhythmGuard rhythm) {
        Ticket(UUID token, long expires, Guard guard) { this(token,expires,guard,null,false,null,false,null); }
        boolean valid(Request request, Guard fresh, long now) {
            return valid(request, fresh, now, null);
        }
        boolean valid(Request request, Guard fresh, long now, Values custom) {
            return now - expires < 0 && token.equals(request.token()) && request.group().equals(guard.group().id())
                    && guard.equals(fresh) && fresh.permits(request, custom);
        }
    }

    // Only the private sole owner can opt an unconfigured group in via the paced preset UI.
    static boolean canInitialize(GroupChatSchedulingSettings.OrdinaryScope scope,
                                 WorldBudgetPreset.Access access, boolean owner, boolean sole) {
        return scope != null && scope.mode() == null && scope.version() == 0 && scope.selected().isEmpty()
                && access == WorldBudgetPreset.Access.LOCAL && owner && sole;
    }

    record RhythmGuard(java.lang.ref.WeakReference<Object> connection, GroupRhythm current, Integer remembered,
                       GroupChatSchedulingSettings.OrdinaryScope scope, SocialPolicyStore.WorldPolicy world,
                       SocialPolicyStore.Controls controls, long day) {
        boolean matches(RhythmGuard other) {
            return other != null && connection.get() != null && connection.get() == other.connection.get()
                    && Objects.equals(current, other.current) && Objects.equals(remembered, other.remembered)
                    && scope.equals(other.scope) && world.equals(other.world) && controls.equals(other.controls)
                    && day == other.day;
        }
        int floor() { return SocialPolicyStore.effectiveWorldGroupMinutes(controls,world.activity()); }
    }

    public static RhythmResult handleRhythm(ServerPlayer player, RhythmRequest request) {
        return handleRhythm(player, request, null);
    }

    public static RhythmResult handleQuotaRhythm(ServerPlayer player, QuotaRhythmRequest confirmation) {
        return handleRhythm(player, confirmation.edit(), confirmation);
    }

    private static RhythmResult handleRhythm(ServerPlayer player, RhythmRequest request, QuotaRhythmRequest confirmation) {
        var panel = request.panel();
        var response = process(player,panel.request(),panel.custom(),true,true,false,true,false,request,confirmation);
        var ticket = response.result().data() == null ? null : pending.get(player);
        var pace = new PaceResult(new LinkedResult(response,ticket == null ? null : ticket.quote()),ticket != null && ticket.smart(),
                ticket == null ? null : ticket.profile());
        if (ticket == null || ticket.rhythm() == null) return new RhythmResult(pace,0,0,0,false,false);
        var state = ticket.rhythm();
        return new RhythmResult(pace,state.current() == null ? 0 : state.current().minutes(),
                state.remembered() == null || !ticket.guard().owner() ? 0 : state.remembered(),state.floor(),
                state.world().activity() == SocialPolicyStore.Activity.OFF,state.controls().rhythm() == SocialPolicyStore.Rhythm.CUSTOM);
    }

    static boolean mayRaise(WorldBudgetPreset.Access access, boolean opening, boolean paused, boolean off, int floor, int minutes) {
        return (access == WorldBudgetPreset.Access.LOCAL || access == WorldBudgetPreset.Access.ADMIN)
                && opening && !paused && !off && minutes >= 5 && minutes <= 240 && floor > minutes;
    }

    public static PaceResult handlePaced(ServerPlayer player,LinkedRequest linked) {
        var p=linked.panel();
        var result=process(player,p.request(),p.custom(),true,true,linked.sync(),true);
        var ticket=result.result().data()==null ? null : pending.get(player);
        return new PaceResult(new LinkedResult(result,ticket==null?null:ticket.quote()),ticket!=null && ticket.smart(),
                ticket == null ? null : ticket.profile());
    }

    public static PaceResult handleRecommended(ServerPlayer player, LinkedRequest linked, boolean paced) {
        var p = linked.panel();
        var result = process(player,p.request(),p.custom(),true,true,linked.sync(),paced,true);
        var ticket = result.result().data() == null ? null : pending.get(player);
        var response = new LinkedResult(result,ticket == null ? null : ticket.quote());
        return new PaceResult(response, ticket != null && ticket.smart(), ticket == null ? null : ticket.profile());
    }

    public static Result handle(ServerPlayer player, Request r) {
        return process(player, r, null, false, false, false).result();
    }

    public static PanelResult handlePanel(ServerPlayer player, PanelRequest panel) {
        return process(player, panel.request(), panel.custom(), true, false, false);
    }

    public static LinkedResult handleLinked(ServerPlayer player, LinkedRequest linked) {
        var p = linked.panel();
        var result = process(player,p.request(),p.custom(),true,true,linked.sync());
        var ticket = result.result().data() == null ? null : pending.get(player);
        return new LinkedResult(result,ticket == null ? null : ticket.quote());
    }

    private static PanelResult process(ServerPlayer player, Request r, Values custom, boolean panel,
                                       boolean linked, boolean sync) {
        return process(player,r,custom,panel,linked,sync,false);
    }

    private static PanelResult process(ServerPlayer player, Request r, Values custom, boolean panel,
                                       boolean linked, boolean sync,boolean paced) {
        return process(player,r,custom,panel,linked,sync,paced,false);
    }

    private static PanelResult process(ServerPlayer player, Request r, Values custom, boolean panel,
                                       boolean linked, boolean sync, boolean paced, boolean recommended) {
        return process(player,r,custom,panel,linked,sync,paced,recommended,null,null);
    }

    private static PanelResult process(ServerPlayer player, Request r, Values custom, boolean panel,
                                       boolean linked, boolean sync, boolean paced, boolean recommended,
                                       RhythmRequest edit, QuotaRhythmRequest confirmation) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.hasDisconnected()
                || player.connection == null || !player.connection.connection.isConnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) return fail(r, Status.DENIED);
        long now = System.nanoTime();
        boolean write = r.token() != null;
        if (confirmation != null && (!write || !edit.raise())) return fail(r, Status.DENIED);
        if (sync && (!linked || !write)) return fail(r, Status.DENIED);
        if (!write) {
            var last = reads.get(player);
            if (last != null && now - last < 150_000_000L) return fail(r, Status.BUSY);
            reads.put(player, now);
        }
        var ticket = pending.remove(player);
        if (write && (ticket == null || !ticket.token().equals(r.token()))) return fail(r, Status.STALE);
        try {
            var id = r.group();
            var actor = Actor.player(player.getUUID());
            var store = GroupChatService.store(server);
            var group = store.playerGroup(id, actor);
            var root = server.getWorldPath(LevelResource.ROOT);
            boolean greeting = store.createGreeting(id);
            var settings = GroupChatSchedulingSettings.load(root, false);
            var timing = settings.autonomySnapshot(id, greeting);
            var schedule = settings.forGroup(id);
            var view = GroupPaymentAccess.paymentConnection(player)
                    ? GroupPaymentAccess.payments(server).inspectLimit(player, id, true)
                    : new LimitView(null, Funding.UNAVAILABLE, TextState.SPONSOR_DISABLED, 0, false);
            var key = view.key();
            boolean paused = key != null && key.paused();
            boolean owner = GroupChatStore.isOwner(group, actor);
            var guard = new Guard(group, schedule, timing, greeting, key, owner, view.editable() && !paused,
                    view.funding(), view.source(), player.level().dimension().location());
            int cap = key == null ? 0 : key.limit();
            var active = new Values(schedule.opening(), timing.profile().openingIdleSeconds(), cap);
            var plan = Plan.match(active.opening(), active.seconds(), cap, key != null && (!panel || !owner || guard.payer()));
            var scope = paced ? GroupChatSchedulingSettings.ordinaryScope(root,id) : null;
            var quote = linked ? WorldPlanChange.read(player) : null;
            boolean initialize = paced && canInitialize(scope, quote.access(), owner,
                    group.solePlayer().filter(player.getUUID()::equals).isPresent());
            boolean smart = initialize || paced && scope.mode() == OrdinaryMode.SMART;
            var profile=GroupChatSchedulingSettings.pace(root,id);
            if (smart) {
                plan = profile!=null && active.opening() && profile.quiet==active.seconds()
                        ? Plan.valueOf(profile.name()) : Plan.CUSTOM;
                if (plan!=Plan.CUSTOM && guard.payer() && plan.units!=cap) plan=Plan.CUSTOM;
            }
            RhythmGuard rhythm = null;
            if (edit != null) {
                var policy = SpaceService.socialPolicy(server);
                rhythm = new RhythmGuard(new java.lang.ref.WeakReference<>(player.connection.connection),
                        GroupRhythm.load(root,id), owner ? GroupRhythm.remembered(root,id,player.getUUID()) : null,
                        scope,policy.world(),policy.controls(),Math.floorDiv(System.currentTimeMillis(),86_400_000L));
                var current = rhythm.current();
                if (current != null) {
                    plan = Plan.CUSTOM;
                    if (!current.custom() && active.opening()) {
                        for (var option : PaceProfile.values()) {
                            if (option.window() / 60 == current.minutes() && option.quiet == active.seconds())
                                plan = Plan.valueOf(option.name());
                        }
                    }
                } else if (smart) {
                    plan = profile != null && active.opening() && profile.quiet == active.seconds()
                            ? Plan.valueOf(profile.name()) : Plan.CUSTOM;
                } else plan = Plan.match(active.opening(),active.seconds(),0,false);
                if (write) {
                    if (!r.schedule() || r.limit() || !ticket.valid(r,guard,now,custom)) return fail(r,Status.DENIED);
                    if (!rhythm.matches(ticket.rhythm()) || !quote.equals(ticket.quote()) || ticket.smart()!=smart
                            || ticket.profile()!=profile || ticket.initialize()!=initialize) return fail(r,Status.STALE);
                    var mode = SocialPolicyStore.Rhythm.valueOf(r.plan().name());
                    boolean manual = mode == SocialPolicyStore.Rhythm.CUSTOM;
                    if (manual ? edit.minutes()<5 || edit.minutes()>240 : edit.minutes()!=0) return fail(r,Status.DENIED);
                    var nextRhythm = manual ? new GroupRhythm(edit.minutes(),true) : GroupRhythm.preset(mode);
                    var selected = manual ? null : PaceProfile.valueOf(mode.name());
                    Values next = manual ? new Values(custom.opening(),custom.seconds(),cap)
                            : new Values(true,selected.quiet,cap);
                    boolean off = policy.world().activity() == SocialPolicyStore.Activity.OFF;
                    boolean speedUp = edit.raise() && mayRaise(quote.access(), next.opening(),
                            paused || policy.world().budgetPaused(), off, rhythm.floor(), nextRhythm.minutes());
                    GroupChatSchedulingSettings.LimitCommit commit =
                            () -> !speedUp || policy.raiseGroupRhythm(nextRhythm.minutes(), mode);
                    if (confirmation != null) {
                        var target = WorldQuotaRecommendation.valueOf(r.plan().name());
                        int previous = current == null ? 240 : current.minutes();
                        if (manual || !target.canSync(quote, off, paused, previous)
                                || confirmation.events() != target.events(0) || confirmation.calls() != target.calls(0))
                            return fail(r, Status.DENIED);
                        var frequency = commit;
                        commit = () -> WorldPlanChange.applyLimits(policy, quote,
                                target.events(0), target.calls(0), frequency);
                    } else if (edit.raise() && !speedUp) return fail(r, Status.DENIED);
                    boolean changed = GroupChatSchedulingSettings.applyPlan(root,id,schedule,timing,greeting,true,next,player.getUUID(),
                            manual ? new Values(next.opening(),next.seconds(),0) : null,
                            commit,
                            smart ? selected : null,initialize && selected!=null,nextRhythm,manual ? Integer.valueOf(nextRhythm.minutes()) : null);
                    if (changed || edit.raise()) GroupChatScheduler.settingsChanged(server, id);
                    return new PanelResult(new Result(r.id(),id,Status.OK,null),null,null);
                }
                if (edit.raise() || r.limit() || r.schedule() || custom != null || edit.minutes() != 0)
                    return fail(r,Status.DENIED);
            }
            if (write) {
                if (ticket.rhythm()!=null) return fail(r,Status.STALE);
                if (r.schedule() && com.huhutalk.network.AutonomyPayloads.supportsUnified(player.connection.connection))
                    return fail(r,Status.DENIED);
                if (paced && (ticket.smart()!=smart || ticket.profile()!=profile || ticket.initialize()!=initialize)) return fail(r,Status.STALE);
                if (!ticket.valid(r, guard, now, custom)) return fail(r, Status.STALE);
                var requested = custom != null ? custom : new Values(r.plan().delay > 0,
                        r.plan().delay > 0 ? r.plan().delay : active.seconds(), r.plan().units);
                PaceProfile selected=smart && r.schedule() && r.plan()!=Plan.CUSTOM
                        ? PaceProfile.valueOf(r.plan().name()) : null;
                if (selected!=null) requested=new Values(true,selected.quiet,r.plan().units);
                var next = requested.restore(active, r.schedule(), r.limit());
                boolean canSchedule = owner && !timing.disabled();
                Values memory = null;
                if (custom != null) memory = next.masked(canSchedule, guard.payer());
                else if (plan == Plan.CUSTOM) memory = active.masked(canSchedule, guard.payer());
                GroupChatSchedulingSettings.LimitCommit limit = () -> !r.limit()
                        || GroupPaymentAccess.payments(server).updateLimit(player, id, true, key, next.units());
                if (sync) {
                    var target = WorldBudgetPreset.valueOf(r.plan().name());
                    var fresh = WorldPlanChange.read(player);
                    boolean change = r.schedule() && next.opening()
                            && (!active.opening() || next.seconds() != active.seconds());
                    var payerCommit = limit;
                    if (recommended) {
                        var recommendation = WorldQuotaRecommendation.valueOf(r.plan().name());
                        if (!WorldPlanChange.permitsRecommended(ticket.quote(),fresh,recommendation,
                                change || smart && selected != null && profile != selected,canSchedule,paused))
                            return fail(r,Status.STALE);
                        limit = () -> WorldPlanChange.applyLimits(SpaceService.socialPolicy(server),fresh,
                                recommendation.events(0),recommendation.calls(0),payerCommit);
                    } else if (smart) {
                        if (selected==null || !WorldPlanChange.permitsPace(ticket.quote(),fresh,selected,
                                change || profile!=selected,canSchedule,paused)) return fail(r,Status.STALE);
                        limit = () -> WorldPlanChange.applyLimits(SpaceService.socialPolicy(server),fresh,
                                selected.events,selected.calls,payerCommit);
                    } else {
                        if (!WorldPlanChange.permits(ticket.quote(),fresh,target,change,canSchedule,paused))
                            return fail(r,Status.STALE);
                        limit = () -> WorldPlanChange.apply(SpaceService.socialPolicy(server),fresh,target,payerCommit);
                    }
                }
                boolean scheduleChanged = GroupChatSchedulingSettings.applyPlan(root, id, schedule, timing, greeting, r.schedule(), next,
                        player.getUUID(), memory, limit, selected, initialize && selected != null);
                if (scheduleChanged || sync || r.limit() && active.units() != next.units()) {
                    GroupChatScheduler.settingsChanged(server, id);
                }
                return new PanelResult(new Result(r.id(), id, Status.OK, null), null, null);
            }
            var memory = panel ? GroupChatSchedulingSettings.remembered(root,id,player.getUUID()) : null;
            if (memory != null) memory = memory.masked(owner && !timing.disabled(), guard.payer());
            UUID token = UUID.randomUUID();
            pending.put(player, new Ticket(token, now + 120_000_000_000L, guard, quote,smart,profile,initialize,rhythm));
            var snapshot = new Snapshot(token, plan, owner, guard.payer(), timing.disabled(),
                    view.funding(), view.source(), paused, cap, view.used());
            return new PanelResult(new Result(r.id(), id, Status.OK, snapshot), active, memory);
        } catch (SecurityException e) {
            return fail(r, Status.DENIED);
        } catch (IllegalStateException e) {
            return fail(r, Status.STALE);
        } catch (IOException | RuntimeException e) {
            return fail(r, Status.ERROR);
        }
    }

    private static PanelResult fail(Request r, Status status) {
        return new PanelResult(new Result(r.id(), r.group(), status, null), null, null);
    }
}
