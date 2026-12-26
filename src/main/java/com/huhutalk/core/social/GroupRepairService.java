package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.GroupRepairPayloads.*;
import com.huhutalk.network.GroupRepairPayloads.Request;
import com.huhutalk.network.GroupRepairPayloads.Status;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** Server thread only. Never requests a model, resumes sponsorship or changes spending limits. */
public final class GroupRepairService {
    private GroupRepairService() {}
    private static final Map<ServerPlayer,Ticket> tickets = new WeakHashMap<>();
    private static final Map<ServerPlayer,Long> lastRead = new WeakHashMap<>();
    record Guard(Group group, Topic topic, Scheduling schedule, TextProfileSnapshot text,
                 GroupChatSchedulingSettings.OrdinaryScope ordinary, GroupChatSchedulingSettings.OrdinaryScope idle,
                 GroupChatSchedulingSettings.IdleTextSnapshot idleText, AutonomySnapshot timing,
                 LimitKey payer, Fix fix, ResourceLocation dimension) {}
    record Ticket(UUID token, long expires, Guard guard) {
        boolean matches(Request r,long now) {
            return now - expires < 0 && token.equals(r.token()) && guard.group().id().equals(r.group())
                    && guard.topic() == r.topic();
        }
    }

    static Fix propose(Topic topic, Set<Check> checks, TextState source, boolean smart, Scheduling schedule) {
        if (source != TextState.READY) return Fix.NONE;
        for (var check : checks) {
            if (check != Check.OFF && check != Check.ZERO) return Fix.NONE;
        }
        if (topic == Topic.REPLIES) return checks.contains(Check.ZERO) && !smart ? Fix.ONE_REPLY : Fix.NONE;
        if (!checks.contains(Check.OFF)) return Fix.NONE;
        return !smart && schedule.autonomousRounds() == 0 ? Fix.START_ONE : Fix.START;
    }

    static void apply(Path root, Guard before, Guard live) throws IOException {
        if (before.payer() == null || before.payer().paused() || before.fix() == Fix.NONE
                || !before.payer().owner().equals(before.group().members().get(0).actor().id())
                || !before.equals(live)) throw new IllegalStateException("Stale proposal");
        var id = before.group().id();
        var old = before.schedule();
        if (before.fix() == Fix.ONE_REPLY) {
            GroupChatSchedulingSettings.updateTextOverride(root,id,before.text(),
                    new TextProfile(1,before.text().profile().repliesPerParticipant()));
        } else {
            GroupChatSchedulingSettings.update(root,id,old,new Scheduling(true,old.playerRounds(),
                    before.fix() == Fix.START_ONE ? 1 : old.autonomousRounds()));
        }
    }

    public static Result handle(ServerPlayer player,Request r) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.connection == null
                || !player.connection.connection.isConnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) return fail(r,Status.DENIED);
        boolean write = r.token() != null;
        long now = System.nanoTime();
        Ticket ticket = tickets.remove(player);
        if (write) {
            if (ticket == null || !ticket.matches(r,now)) return fail(r,Status.STALE);
        } else {
            var last = lastRead.get(player);
            if (last != null && now - last < 250_000_000L) return fail(r,Status.BUSY);
            lastRead.put(player,now);
        }
        try {
            UUID id = r.group();
            var actor = Actor.player(player.getUUID());
            var store = GroupChatService.store(server);
            var group = store.playerGroup(id,actor);
            var root = server.getWorldPath(LevelResource.ROOT);
            var settings = GroupChatSchedulingSettings.load(root,false);
            var ordinary = GroupChatSchedulingSettings.ordinaryScope(root,id);
            var idle = settings.idleScope(id);
            var schedule = settings.forGroup(id);
            boolean opening = r.topic() == Topic.OPENING;
            boolean smart = GroupChatScheduler.usesSmartLifecycle(settings,id,ordinary);
            var checks = EnumSet.noneOf(Check.class);
            var diag = GroupChatScheduler.diagnose(player,id);
            var policy = SpaceService.socialPolicy(server);
            long time = System.currentTimeMillis();
            long remaining = policy.groupEvents().balance(time).remaining();
            var idleText = settings.idleTextSnapshot(id);
            boolean high = settings.highBudget(id);
            if (settings.disabledGroups().contains(id)) checks.add(Check.DISABLED);
            else if (opening) {
                if (!schedule.opening() || (!smart && schedule.autonomousRounds() == 0)) checks.add(Check.OFF);
                if (!smart && !high && idleText.profile() != null && idleText.profile().participants() == 0)
                    checks.add(Check.IDLE_ZERO);
                if (remaining == 0) checks.add(Check.EVENTS);
                if (diag.seconds() > 0) checks.add(Check.WAITING);
                var cycle = store.dialogueSnapshot(id).cycle();
                if (cycle != null && cycle.state().active()) checks.add(Check.ACTIVE);
            } else if (!smart && !high && settings.ordinaryParticipantLimit(id,ordinary) == 0) {
                checks.add(Check.ZERO);
                if (idleText.source() != GroupChatSchedulingSettings.IdleTextSource.IDLE_OVERRIDE
                        && schedule.opening()) checks.add(Check.LINKED);
            }
            if (high && !smart) checks.add(Check.HIGH);
            if (policy.world().budgetPaused()) checks.add(Check.WORLD_PAUSED);
            else if (!policy.hasBudgetForNewRequest(time)) checks.add(Check.WORLD_LIMIT);
            int eligible = GroupChatScheduler.availableForRepair(server,group,opening,
                    opening ? idle : ordinary,checks);
            if (!GroupChatStore.isOwner(group,actor)) checks.add(Check.NOT_CREATOR);
            LimitKey payer = null;
            if (!GroupPaymentAccess.paymentConnection(player)) checks.add(Check.UNTRUSTED);
            else {
                var view = GroupPaymentAccess.payments(server).inspectLimit(player,id,true);
                if (view.editable() && view.key() != null && !view.key().paused()
                        && player.getUUID().equals(view.key().owner()) && view.source() == TextState.READY
                        && (view.funding() == Funding.SOLE || view.funding() == Funding.SELF)) payer = view.key();
                else checks.add(Check.NOT_PAYER);
            }
            var timing = settings.autonomySnapshot(id,store.createGreeting(id));
            Fix fix = propose(r.topic(),checks,diag.source(),smart,schedule);
            var guard = new Guard(group,r.topic(),schedule,settings.textSnapshot(id),ordinary,idle,idleText,timing,
                    payer,fix,player.level().dimension().location());
            if (write) {
                if (payer == null || !GroupChatStore.isOwner(group,actor)) return fail(r,Status.DENIED);
                apply(root,ticket.guard(),guard);
                GroupChatScheduler.settingsChanged(server, id);
                return fail(r,Status.SAVED);
            }
            UUID token = null;
            if (fix != Fix.NONE && payer != null) {
                token = UUID.randomUUID();
                tickets.put(player,new Ticket(token,now+90_000_000_000L,guard));
            }
            return new Result(r.id(),id,r.topic(),Status.OK,new Report(group.name(),diag.funding(),diag.source(),checks,
                    eligible,group.members().size()-group.playerCount(),diag.seconds(),
                    timing.profile().openingIdleSeconds(),remaining,fix,token));
        } catch (SecurityException denied) {
            return fail(r,Status.DENIED);
        } catch (IllegalStateException | IllegalArgumentException stale) {
            return fail(r,Status.STALE);
        } catch (IOException error) {
            return fail(r,Status.ERROR);
        }
    }

    static void stop(net.minecraft.server.MinecraftServer server) {
        tickets.keySet().removeIf(player -> player.getServer() == server);
        lastRead.keySet().removeIf(player -> player.getServer() == server);
    }

    private static Result fail(Request request,Status status) {
        return new Result(request.id(),request.group(),request.topic(),status,null);
    }
}
