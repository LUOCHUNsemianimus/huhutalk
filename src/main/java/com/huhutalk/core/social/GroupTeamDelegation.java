package com.huhutalk.core.social;

import com.huhutalk.core.agent.AgentNativeGeometry;
import com.huhutalk.core.agent.AgentBookOrder;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.agent.AgentLiveDelivery;
import com.huhutalk.core.agent.AgentGoalService.TeamMaterialSlot;
import com.huhutalk.core.agent.AgentRanch;
import com.huhutalk.core.agent.AgentAnimalAction;
import com.huhutalk.core.agent.AgentCropAction;
import com.huhutalk.core.transfer.MaidTransferService;
import com.huhutalk.core.transfer.MaidTransferService.CargoReceipt;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidActivityObservation;
import com.huhutalk.mixin.IronTransferStorageAccess;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.huhutalk.core.social.GroupTeamLedger.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

import net.minecraft.core.BlockPos;

/** Authenticated group entry, parent budget and independent, server-thread worker claims. */
public final class GroupTeamDelegation {
    private static final String TEXT = "message.huhutalk.team.";
    private static final int MIN_WORKERS = 3;
    private static final int MAX_PARALLEL_WORKERS = 3;
    public static final long TEAM_TTL_TICKS = com.huhutalk.core.agent.AgentGoal.TEAM_TTL_TICKS;
    private static final int POLL_INTERVAL = 10;
    private static final int RESERVATION_TICKS = 20 * 60;
    private static final String BONE = "minecraft:bone";
    private static final int WORKER_TICKET_DISTANCE = 3;
    private static final TicketType<String> WORKER_TICKET =
            TicketType.create("huhutalk_team_worker", String::compareTo, 100);

    public record Audit(long tick, UUID maid, String phase, String request, String provider,
                        String model, Integer tokens, String detail) {}

    public record AssignmentStatus(UUID maid, String item, int quantity, int delivered, String goal) {}

    public record TaskMilestone(UUID receipt, String status, Map<String, Integer> requested,
                                Map<String, Integer> delivered) {
        public TaskMilestone {
            requested = Map.copyOf(requested);
            delivered = Map.copyOf(delivered);
        }
    }

    /** Read-only event data for private owner reporting and the authorized group outlets. */
    public static java.util.Optional<TaskMilestone> ownerMilestone(ServerPlayer owner, UUID group) throws IOException {
        var server = owner.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(owner.getUUID()) != owner) {
            return java.util.Optional.empty();
        }
        var order = GroupTeamLedger.get(server).order(group);
        var current = GroupChatService.store(server).group(group);
        return order != null && order.owner.equals(owner.getUUID()) && current != null
                && current.member(Actor.player(owner.getUUID())) != null
                ? java.util.Optional.of(milestone(order)) : java.util.Optional.empty();
    }

    static TaskMilestone milestone(Order order) {
        String status = order.terminal.isEmpty() ? "running" : order.terminal;
        var counts = new java.util.TreeMap<>(order.delivered);
        UUID receipt = UUID.nameUUIDFromBytes((order.id + "/team-progress/" + status + "/" + counts)
                .getBytes(StandardCharsets.UTF_8));
        return new TaskMilestone(receipt, status, order.wanted, counts);
    }

    public record TeamStatus(UUID order, String terminal, boolean announced, int modelCalls, int modelLimit,
                             Map<String, Integer> requested, Map<String, Integer> delivered,
                             List<AssignmentStatus> assignments, List<Audit> audit,
                             boolean live, java.util.Set<UUID> deliveredAnimals) {}

    /** Owner-scoped projection shared with in-game diagnostics and acceptance observers. */
    public static TeamStatus teamStatus(ServerPlayer owner, UUID group) {
        var order = GroupTeamLedger.get(owner.getServer()).order(group);
        if (order == null || !order.owner.equals(owner.getUUID())) return null;
        return new TeamStatus(order.id, order.terminal, order.announced, order.modelCalls, order.modelLimit,
                Map.copyOf(order.wanted), Map.copyOf(order.delivered), order.work.values().stream()
                        .map(a -> new AssignmentStatus(a.worker().entity(), a.item(), a.quantity(), a.reported(), a.goal()))
                        .toList(), List.copyOf(order.audit), order.live(), java.util.Set.copyOf(order.liveReceipts));
    }

    public record ChatOrder(UUID id, List<ChatWorker> workers) {}

    public record ChatWorker(UUID entity, String goal, String name, boolean paused) {}

    public static ChatOrder chatOrder(ServerPlayer owner, UUID groupId) throws IOException {
        var server = owner.getServer();
        var order = GroupTeamLedger.get(server).order(groupId);
        var group = GroupChatService.store(server).group(groupId);
        if (!chatOrderActive(owner, group, order)) return null;
        List<ChatWorker> workers = new ArrayList<>();
        if (!order.recalling) {
            var authority = loadAuthority(server, group);
            for (var assignment : order.work.values()) {
                var worker = assignment.worker();
                if (!"minecraft:wheat".equals(assignment.item()) || assignment.recipient() != null
                        || !order.roster.contains(worker)
                        || !permitted(server, authority, order, worker)
                        || !AgentGoalService.canControlTeamWorker(owner, worker.entity(), assignment.goal())) continue;
                var member = group.member(Actor.maid(worker.stableId()));
                if (member != null) {
                    workers.add(new ChatWorker(worker.entity(), assignment.goal(), member.name(),
                            AgentGoalService.isPaused(server, worker.entity(), assignment.goal())));
                }
            }
            workers.sort(Comparator.comparing(ChatWorker::name).thenComparing(ChatWorker::entity));
        }
        return new ChatOrder(order.id, List.copyOf(workers));
    }

    public static boolean endChatOrder(ServerPlayer owner, UUID groupId, UUID orderId, boolean recall) throws IOException {
        var server = owner.getServer();
        var ledger = GroupTeamLedger.get(server);
        var order = ledger.order(groupId);
        var group = GroupChatService.store(server).group(groupId);
        if (!chatOrderActive(owner, group, order) || !order.id.equals(orderId)) return false;
        if (recall) recallOrder(server, ledger, order);
        else cancelOrder(owner, group, ledger, order);
        return true;
    }

    private static boolean chatOrderActive(ServerPlayer owner, Group group, Order order) {
        var server = owner.getServer();
        return order != null && order.terminal.isEmpty() && order.owner.equals(owner.getUUID())
                && group != null && group.member(Actor.player(owner.getUUID())) != null
                && server.overworld().getGameTime() - order.started < order.duration;
    }

    private GroupTeamDelegation() {}

    static boolean handleRole(ServerPlayer owner, Group group, Message message, List<Mention> mentions,
                              Set<Actor> targets) throws IOException {
        return MaidWorkers.handleRole(owner, group, message, mentions, targets);
    }

    private static boolean roleNotice(ServerPlayer owner, String message) {
        owner.sendSystemMessage(Component.literal(message));
        return true;
    }

    private static GroupTeamRoles.Role role(Order order, Worker worker) {
        return order.roles.getOrDefault(worker.stableId(), GroupTeamRoles.Role.AUTO);
    }

    private static boolean roleMatches(ServerLevel level, Order order, GroupTeamRoles.Role role, String item) {
        return role == GroupTeamRoles.Role.AUTO || role == GroupTeamRoles.workRole(level, item, order.live());
    }

    public static void reconcileGuard(Entity maid) {
        MaidWorkers.reconcileGuard(maid);
    }

    public static boolean permitsHostileHunt(Entity maid, String goal, String item) {
        return MaidWorkers.permitsHostileHunt(maid, goal, item);
    }

    static boolean handle(ServerPlayer player, Group group, Message message) throws IOException {
        if (!message.text().stripLeading().startsWith(GroupTeamRequest.PREFIX)) return false;
        var request = GroupTeamRequest.parseRegistered(message.text(), player.serverLevel().registryAccess());
        if (request == null) return notice(player, "syntax");
        return submit(player, group, message, request, Map.of(), null, null);
    }

    static boolean handleBindings(ServerPlayer player, Group group, Message message,
                                  List<Mention> mentions, Set<Actor> targets) throws IOException {
        if (message.quote() != null || message.text().stripLeading().startsWith(GroupTeamRequest.PREFIX)) return false;
        var parsed = GroupTeamRequest.parseBindings(message.text(), group, mentions, targets, player.serverLevel().registryAccess());
        if (parsed == null) return false;
        if (parsed.workers().isEmpty()) return roleNotice(player, "请为每项工作指定唯一的现有队员和明确的物品。");
        return submit(player, group, message, parsed.request(), parsed.workers(), null, null);
    }

    static void considerPlan(ServerPlayer player, Group group, Message message, GroupTeamRequest.Plan plan,
                             GroupTeamRequest request, UUID soloMember) throws IOException {
        var server = player.getServer();
        if (server == null || !server.isSameThread()
                || server.getPlayerList().getPlayer(player.getUUID()) != player
                || !Actor.player(player.getUUID()).equals(message.sender()) || group.member(message.sender()) == null
                || !plan.validFor(request)
                || !request.equals(GroupTeamRequest.naturalOrder(message, player.serverLevel().registryAccess()))) return;
        var store = GroupChatService.store(server);
        if (!group.equals(store.group(group.id()))
                || !store.history(group.id(), message.sender(), null, 0).messages().contains(message)) return;
        submit(player, group, message, request, Map.of(), plan, soloMember);
    }

    private static boolean submit(ServerPlayer player, Group group, Message message,
                                  GroupTeamRequest request, Map<String, UUID> bindings, GroupTeamRequest.Plan plan, UUID soloMember) throws IOException {
        if (!bindings.isEmpty() || plan != null) {
            var server = player.getServer();
            if (server == null || !server.isSameThread()
                    || server.getPlayerList().getPlayer(player.getUUID()) != player
                    || !player.mayBuild() || !Actor.player(player.getUUID()).equals(message.sender())
                    || group.member(message.sender()) == null) return notice(player, "unavailable");
        }
        if (!MaidModPresence.isLoaded()) return notice(player, "unavailable");
        if (request.live() && !GroupTeamRequest.acceptsLiveSpecies(player,
                request.items().keySet().iterator().next())) return notice(player, "syntax");
        var server = player.getServer();
        var ledger = GroupTeamLedger.get(server);
        var order = ledger.order(group.id());
        var previous = order;
        if (plan != null && previous != null && previous.sequence >= message.sequence()) return false;
        boolean active = order != null && order.terminal.isEmpty();
        if (order != null && !order.owner.equals(player.getUUID()) && (active || request.mode() != GroupTeamRequest.Mode.START)) {
            return notice(player, "unavailable");
        }
        switch (request.mode()) {
            case START -> {
                if (active) return notice(player, "busy");
                if (previous != null) {
                    var cargo = cargoReceipts(server, previous);
                    creditClaimedCargo(server, previous, cargo);
                    if (cargo.stream().anyMatch(receipt -> !receipt.claimed())) return notice(player, "busy");
                }
                if (!player.isAlive() || player.isSpectator() || request.live() && !player.mayBuild()) {
                    return notice(player, "unavailable");
                }
                var roster = new ArrayList<Worker>();
                var admissions = new ArrayList<Audit>();
                var authority = loadAuthority(server, group);
                long now = server.overworld().getGameTime();
                for (Member member : group.members()) {
                    if (member.actor().kind() != Kind.MAID) continue;
                    if (soloMember != null && !soloMember.equals(member.actor().id())) continue;
                    String reason = player.getUUID().equals(member.owner())
                            ? authority.denial(member) : "different_owner";
                    UUID entityId = null;
                    if (reason == null) {
                        var contact = MaidGroupChatMembers.resolveReplyContact(server, member);
                        reason = contact.unavailableReason();
                        var maid = contact.maid();
                        if (maid != null) {
                            entityId = maid.getUUID();
                            if (maid.level() != player.level()) {
                                reason = "different_dimension";
                            } else {
                                roster.add(new Worker(member.actor().id(), entityId));
                                String wait = waitReason(player, maid, member, authority);
                                reason = wait == null ? "ready" : "queued:" + wait;
                            }
                        }
                    }
                    admissions.add(new Audit(now, entityId, "admission", member.actor().id().toString(),
                            null, null, null, reason));
                }
                HuhuTalk.LOGGER.info("Team commission group={} message={} eligible={} admissions={}", group.id(),
                        message.sequence(), roster.size(), admissions);
                if (roster.size() < (request.live() || soloMember != null ? 1 : plan != null ? 2 : MIN_WORKERS)) {
                    return notice(player, request.live() ? "live_roster" : "roster");
                }
                if (!bindings.values().stream().allMatch(id -> roster.stream().anyMatch(w -> w.stableId().equals(id)))) {
                    return roleNotice(player, "指定的队员当前不具备参加该订单的资格。");
                }
                order = new Order(UUID.randomUUID(), group.id(), player.getUUID(), now,
                        message.sequence(), roster, request.items());
                order.bindings.putAll(bindings);
                if (plan != null) {
                    var candidateOrder = order;
                    candidateOrder.after.putAll(plan.after());
                    var capabilities = new java.util.LinkedHashMap<Worker, GroupTeamRoles.Capability>();
                    MaidWorkers.inspect(server, order, authority, player, capabilities);
                    var openings = new java.util.LinkedHashMap<Worker, List<String>>();
                    for (var entry : capabilities.entrySet()) {
                        var worker = entry.getKey();
                        var options = candidateOrder.available(worker).stream().filter(item ->
                                canDispatch(player.serverLevel(), candidateOrder, worker, entry.getValue(), Set.of(), item))
                                .toList();
                        if (!options.isEmpty()) openings.put(worker, options);
                    }
                    boolean parallel = openings.entrySet().stream().anyMatch(entry -> openings.entrySet().stream()
                            .anyMatch(peer -> !peer.getKey().equals(entry.getKey()) && entry.getValue().stream()
                                    .anyMatch(item -> peer.getValue().stream().anyMatch(other -> !item.equals(other)))));
                    if (soloMember != null ? openings.isEmpty() : !parallel) return false;
                    order.record(new Audit(now, soloMember == null ? null : roster.get(0).entity(),
                            soloMember == null ? "collaboration_suggested" : "solo_accepted", Long.toString(message.sequence()),
                            null, null, null, plan.reason()));
                    plan.after().forEach((item, prerequisite) -> candidateOrder.record(new Audit(now, null,
                            "collaboration_dependency", item, null, null, null, prerequisite)));
                }
                order.bookLevels = request.storedEnchantments();
                if (request.live()) order.liveDimension = player.level().dimension().location().toString();
                order.fertilizerCrop = request.fertilizerCrop();
                if (request.minutes() > 0) order.duration = duration(request.minutes());
                order.record(new Audit(now, null, "deadline", order.id.toString(), null, null, null,
                        Long.toString(now + order.duration)));
                order.modelLimit = request.live() ? 0 : configuredModelLimit();
                admissions.forEach(order::record);
                if (!order.live()) {
                    for (var worker : roster) {
                        refreshCargo(order, worker, MaidGroupChatMembers.findIdentifiedMaid(server,
                                group.member(Actor.maid(worker.stableId()))));
                    }
                    if (previous != null && !previous.live() && previous.owner.equals(order.owner)
                            && previous.terminal.equals("expired")) {
                        com.huhutalk.core.agent.AgentGoalSavedData.get(server).continueTeamFields(
                                goalPrefix(previous), goalPrefix(order), order.wanted.keySet(), now);
                    }
                }
                ledger.put(order);
                return notice(player, "accepted", order.id.toString());
            }
            case STATUS -> {
                if (order == null) return notice(player, "unavailable");
                if (order.live()) return notice(player, "live_status", summary(order), order.work.size());
                return notice(player, "status", summary(order), order.modelCalls, order.modelLimit,
                        order.terminal.isEmpty() ? order.work.size() : 0);
            }
            case REVISE -> {
                if (!active || order.recalling || server.overworld().getGameTime() - order.started >= order.duration) {
                    return notice(player, "unavailable");
                }
                if (request.live() != order.live() || order.live() && (!request.items().keySet().equals(order.wanted.keySet())
                        || request.items().values().iterator().next() < order.liveReceipts.size())) {
                    return notice(player, "syntax");
                }
                if (order.fertilizerCrop != null && !request.items().containsKey(order.fertilizerCrop)) {
                    return notice(player, "syntax");
                }
                // Component-specific baselines and existing receipts are bound to the original specification.
                if (!order.bookLevels.equals(request.storedEnchantments())) return notice(player, "syntax");
                var currentOrder = order;
                if (!currentOrder.after.isEmpty() && !currentOrder.wanted.equals(request.items())) {
                    return roleNotice(player, "此订单包含工作依赖，请保留原物品和数量。");
                }
                if (currentOrder.bindings.keySet().stream().anyMatch(item ->
                        !java.util.Objects.equals(currentOrder.wanted.get(item), request.items().get(item)))) {
                    return roleNotice(player, "已指定队员的工作须保留原物品和数量。");
                }
                var wantedBeforeRevision = order.wanted;
                if (cargoReceipts(server, order).stream().anyMatch(receipt -> !receipt.claimed()
                        && !java.util.Objects.equals(wantedBeforeRevision.get(receipt.item()),
                                request.items().get(receipt.item())))) {
                    return notice(player, "busy");
                }
                order.sequence = message.sequence();
                if (request.minutes() > 0) {
                    long now = server.overworld().getGameTime();
                    order.duration = Math.min(duration(MAX_MINUTES), now - order.started + duration(request.minutes()));
                    record(server, order, null, "deadline", order.id.toString(), null, null, null,
                            Long.toString(order.started + order.duration));
                }
                var earlier = new java.util.LinkedHashMap<>(order.wanted);
                order.wanted.clear();
                order.wanted.putAll(request.items());
                for (var assignment : List.copyOf(order.work.values())) {
                    if (!java.util.Objects.equals(earlier.get(assignment.item()), order.wanted.get(assignment.item()))) {
                        retire(server, order, assignment, "team_goal_revised", false);
                    }
                }
                var wanted = order.wanted;
                order.attempts.removeIf(a -> !java.util.Objects.equals(earlier.get(a.item()), wanted.get(a.item())));
                ledger.put(order);
                return notice(player, "revised", order.id.toString());
            }
            case RECALL -> {
                if (!active) return notice(player, "unavailable");
                recallOrder(server, ledger, order);
                return notice(player, "recalling", order.id.toString());
            }
            case CANCEL -> {
                if (!active) return notice(player, "unavailable");
                cancelOrder(player, group, ledger, order);
                return notice(player, "cancelled", order.id.toString());
            }
        }
        throw new IllegalStateException("Unhandled team request");
    }

    private static void recallOrder(MinecraftServer server, GroupTeamLedger ledger, Order order) {
        if (order.live()) {
            finish(server, ledger, order, "recalled");
        } else {
            order.recalling = true;
            ledger.put(order);
        }
    }

    private static void cancelOrder(ServerPlayer player, Group group, GroupTeamLedger ledger, Order order) throws IOException {
        var server = player.getServer();
        if (!order.live()) {
            var authority = loadAuthority(server, group);
            for (var assignment : order.work.values()) {
                var worker = assignment.worker();
                if (assignment.recipient() == null && permitted(server, authority, order, worker)) {
                    AgentGoalService.settleNearbyTeamWorker(player,
                            player.serverLevel().getEntity(worker.entity()), assignment.goal());
                }
            }
        }
        finish(server, ledger, order, "cancelled");
    }

    private static long duration(int minutes) {
        int policy = net.minecraft.util.Mth.clamp(Integer.getInteger("huhutalk.teamMaxMinutes", MAX_MINUTES), 45, MAX_MINUTES);
        return Math.min(minutes, policy) * TICKS_PER_MINUTE;
    }

    public static long workerDuration(MinecraftServer server, String goal) {
        var order = parent(server, goal);
        return order == null ? TEAM_TTL_TICKS : order.duration;
    }

    public static long workerTicksRemaining(MinecraftServer server, String goal, long now) {
        var order = parent(server, goal);
        return order == null ? 0 : Math.max(0, order.duration - (now - order.started));
    }

    private static boolean notice(ServerPlayer player, String key, Object... args) {
        var message = Component.translatable(TEXT + key, args);
        HuhuTalk.LOGGER.info("Team commission notice player={} key={} text={} args={}", player.getUUID(),
                TEXT + key, message.getString(), java.util.Arrays.toString(args));
        player.sendSystemMessage(message);
        return true;
    }

    private static String waitReason(ServerPlayer owner, Entity maid, Member member, Authority authority) {
        if (maid.level() != owner.level()) return "different_dimension";
        var permissions = authority.policy.activityPermissions(new Scope(member.owner(), member.actor().id().toString()));
        var priority = MaidActivityObservation.observeGroupActivity(maid).priority();
        if (priority == GroupActivity.Priority.PLAYER) return "player_activity";
        if (priority == GroupActivity.Priority.WORK && !permissions.pauseWork()) return "pause_work_denied";
        if (!MaidPicnicMovement.canLeave(maid)) return "movement_unavailable";
        if (MaidGroupChatMembers.busy(owner.getServer(), member, maid)) return "maid_busy";
        if (!AgentGoalService.canStartTeamWorker(owner, maid)) return "agent_slot_or_navigation_busy";
        return null;
    }

    record Authority(Group group, GroupChatSchedulingSettings settings, SocialPolicyStore policy) {
        String denial(Member member) {
            if (!settings.allows(group.id(), false)) return "group_player_scheduling_disabled";
            if (settings.disabledMaids().contains(member.actor().id())) return "group_maid_disabled";
            var scope = new Scope(member.owner(), member.actor().id().toString());
            if (!policy.effective(scope).social()) return "social_disabled";
            if (!policy.world().freeWorldActive()) return "free_world_disabled";
            if (!policy.activityPermissions(scope).autonomousOuting()) return "outing_denied";
            return null;
        }
    }

    private static Authority loadAuthority(MinecraftServer server, Group group) throws IOException {
        return new Authority(group, GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false),
                new SocialPolicyStore(server.getWorldPath(LevelResource.ROOT)));
    }

    static boolean mayReport(MinecraftServer server, Group group, Order order, Worker worker) throws IOException {
        return permitted(server, loadAuthority(server, group), order, worker);
    }

    public static boolean permitsReportLease(MinecraftServer server, UUID group, UUID owner, String stableId,
                                              UUID entity, String goal) {
        var order = GroupTeamLedger.get(server).order(group);
        if (goal == null || stableId == null || !matchesAssignment(order, goal, entity)
                || !order.owner.equals(owner) || !goal.startsWith(goalPrefix(order))) return false;
        var assignment = order.work.get(entity);
        return assignment.worker().stableId().toString().equals(stableId) && permits(server, goal, entity);
    }

    public static boolean authorizesWorkerControl(ServerPlayer owner, UUID group, UUID orderId,
                                                   UUID worker, String goal) {
        var server = owner.getServer();
        var order = GroupTeamLedger.get(server).order(group);
        if (order == null || order.recalling || !order.id.equals(orderId) || !order.owner.equals(owner.getUUID())
                || !order.terminal.isEmpty() && !"expired".equals(order.terminal)) return false;
        var assignment = order.work.get(worker);
        if (assignment != null) {
            return assignment.goal().equals(goal) && order.roster.contains(assignment.worker())
                    && permitsWorker(server, order, assignment.worker());
        }
        return "expired".equals(order.terminal) && goal.startsWith(goalPrefix(order))
                && order.roster.stream().anyMatch(member -> member.entity().equals(worker)
                        && permitsWorker(server, order, member));
    }

    public static boolean permits(MinecraftServer server, String goal, UUID entity) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, entity)) return false;
        return permitsWorker(server, order, order.work.get(entity).worker());
    }

    private static boolean permitsWorker(MinecraftServer server, Order order, Worker worker) {
        try {
            var group = GroupChatService.store(server).group(order.group);
            return group != null && group.member(Actor.player(order.owner)) != null
                    && permitted(server, loadAuthority(server, group), order, worker);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify team delegation {}", order.id, failure);
            return false;
        }
    }

    public static boolean hasAssignment(MinecraftServer server, String goal, UUID entity) {
        return matchesAssignment(parent(server, goal), goal, entity);
    }

    public static boolean permitsLocationOuting(MinecraftServer server, String goal, UUID entity) {
        var order = parent(server, goal);
        return order != null && !order.recalling && permits(server, goal, entity);
    }

    public static boolean claimsAnimal(MinecraftServer server, UUID animal) {
        return GroupTeamLedger.get(server).claimedAnimal(animal);
    }

    public static Map<String, Integer> startingStock(MinecraftServer server, String goal, UUID worker) {
        var order = parent(server, goal);
        return matchesAssignment(order, goal, worker) ? order.startingStock.get(worker) : null;
    }

    public static Map<String, Integer> bookLevels(MinecraftServer server, String goal, UUID worker, String item) {
        if (!AgentBookOrder.ITEM.equals(item)) return Map.of();
        var order = parent(server, goal);
        return matchesAssignment(order, goal, worker) && item.equals(order.work.get(worker).item()) ? order.bookLevels : Map.of();
    }

    public static void observeCargo(MinecraftServer server, String goal, Entity maid) {
        var order = parent(server, goal);
        if (matchesAssignment(order, goal, maid.getUUID())
                && !AgentGoalService.isPaused(server, maid.getUUID(), goal)
                && refreshCargo(order, order.work.get(maid.getUUID()).worker(), maid)) {
            GroupTeamLedger.get(server).put(order);
        }
    }

    public static boolean sameOrder(MinecraftServer server, String source, UUID donor, String target, UUID recipient) {
        var order = parent(server, source);
        return matchesAssignment(order, source, donor) && matchesAssignment(order, target, recipient);
    }

    public static boolean permitsMaterialSource(ServerPlayer owner, String goal, UUID recipient,
                                                 UUID donor, String donorGoal, String item) {
        var server = owner.server;
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, recipient) || !order.owner.equals(owner.getUUID())
                || order.recalling || !permits(server, goal, recipient)) return false;
        var assignment = order.work.get(donor);
        if (huntedBoneRequest(order, recipient, item) && !provenBoneSupplier(order, assignment, recipient)) return false;
        if (assignment != null) return assignment.goal().equals(donorGoal) && canSupply(assignment, recipient, item)
                && (order.roster.contains(assignment.worker())
                    || recipient.equals(assignment.recipient()) && item.equals(assignment.item()))
                && permits(server, donorGoal, donor);
        if (donorGoal != null) return false;
        try {
            var group = GroupChatService.store(server).group(order.group);
            if (group == null) return false;
            var authority = loadAuthority(server, group);
            return order.roster.stream().anyMatch(worker -> worker.entity().equals(donor)
                    && permitted(server, authority, order, worker));
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify material donor for {}", order.id, failure);
            return false;
        }
    }

    public static void publishStation(MinecraftServer server, String goal, UUID worker, String dimension,
                                      String block, BlockPos pos) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker)) return;
        var station = new GroupTeamLedger.Station(dimension, block, pos.asLong());
        if (order.stations.contains(station)) return;
        if (order.stations.size() >= 32) order.stations.remove(0);
        order.stations.add(station);
        GroupTeamLedger.get(server).put(order);
    }

    public static void removeStation(MinecraftServer server, String goal, UUID worker, String dimension, BlockPos pos) {
        var order = parent(server, goal);
        if (matchesAssignment(order, goal, worker) && order.stations.removeIf(station ->
                station.dimension().equals(dimension) && station.position() == pos.asLong())) {
            GroupTeamLedger.get(server).put(order);
        }
    }

    public static List<BlockPos> productionStations(MinecraftServer server, String goal, UUID worker,
                                                     String dimension, String block) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker)) return List.of();
        return order.stations.stream().filter(s -> s.dimension().equals(dimension) && s.block().equals(block))
                .map(s -> BlockPos.of(s.position())).toList();
    }

    public record Status(UUID order, String state, Map<String, Integer> wanted,
                         Map<String, Integer> delivered, Map<UUID, String> assignments) {}

    public static Status status(ServerPlayer owner, UUID group) {
        var server = owner.getServer();
        if (server == null || !server.isSameThread()) return null;
        var order = GroupTeamLedger.get(server).order(group);
        if (order == null || !order.owner.equals(owner.getUUID())) return null;
        return new Status(order.id, order.terminal.isEmpty() ? "active" : order.terminal,
                Map.copyOf(order.wanted), Map.copyOf(order.delivered), order.work.values().stream()
                        .collect(Collectors.toUnmodifiableMap(assignment -> assignment.worker().entity(), Assignment::goal)));
    }

    public static boolean reserveMaterial(MinecraftServer server, String goal, UUID worker, String item, int quantity) {
        return reserveMaterial(server, goal, worker, item, quantity, false, null);
    }

    public static boolean reserveStockedBookMaterial(MinecraftServer server, String goal, UUID worker,
                                                     AgentBookOrder.Material material, int quantity) {
        if (material == null) return false;
        return reserveMaterial(server, goal, worker, AgentBookOrder.ITEM, quantity, true, material);
    }

    private static boolean reserveMaterial(MinecraftServer server, String goal, UUID worker, String item,
                                           int quantity, boolean stockedOnly, AgentBookOrder.Material material) {
        if (!server.isSameThread() || quantity < 1 || quantity > 64
                || AgentGoalService.isPaused(server, worker, goal) || !permits(server, goal, worker)
                || !AgentGoalService.teamMaterialAllowed(server, worker, goal, item, material)) return false;
        var order = parent(server, goal);
        var previous = order.reservations.get(worker);
        long now = server.overworld().getGameTime();
        int missing = quantity - AgentGoalService.teamMaterialCount(server, worker, goal, item, material);
        if (missing <= 0) return false;
        if (previous != null && now < previous.expires() && outstanding(server, worker, previous) > 0) {
            if (!previous.item().equals(item) || previous.minimum() != quantity
                    || !java.util.Objects.equals(previous.material(), material)) return false;
            if (!stockedOnly) return !huntedBoneRequest(order, worker, item)
                    || order.work.values().stream().anyMatch(a -> worker.equals(a.recipient()))
                    || hasCropBoneSupplier(server, order, worker);
            var stock = allocateStock(server, order, worker, item, material, outstanding(server, worker, previous), now);
            if (stock.isEmpty() && (material != null
                    || !hasRecruitStock(server, order, worker, item, outstanding(server, worker, previous)))) {
                return false;
            }
            order.reservations.put(worker, previous.update(0, stock));
            GroupTeamLedger.get(server).put(order);
            return true;
        }
        var stock = allocateStock(server, order, worker, item, material, missing, now);
        if (stockedOnly && stock.isEmpty() && (material != null || !hasRecruitStock(server, order, worker, item, missing))) {
            return false;
        }
        if (!stockedOnly && stock.isEmpty() && cropBoneRequest(order, worker, item)
                && !hasCropBoneSupplier(server, order, worker)) return false;
        order.reservations.put(worker, new GroupTeamLedger.Reservation(
                goal, item, missing, 0, huntedBoneRequest(order, worker, item)
                        ? order.started + order.duration : now + RESERVATION_TICKS, quantity, stock, material));
        record(server, order, worker, "material_requested", goal, null, null, null, item + " x" + missing
                + (material == null ? "" : " " + material.enchantment() + " " + material.level()));
        return true;
    }

    private static boolean cropBoneRequest(Order order, UUID recipient, String item) {
        var assignment = order.work.get(recipient);
        return BONE.equals(item) && assignment != null && AgentCropAction.seedFor(assignment.item()) != null;
    }

    private static boolean huntedBoneRequest(Order order, UUID recipient, String item) {
        return !order.fertilizerApplied && cropBoneRequest(order, recipient, item)
                && order.work.get(recipient).item().equals(order.fertilizerCrop);
    }

    private static boolean provenBoneSupplier(Order order, Assignment supplier, UUID recipient) {
        return supplier != null && recipient.equals(supplier.recipient()) && BONE.equals(supplier.item())
                && order.audit.stream().anyMatch(row -> supplier.worker().entity().equals(row.maid())
                        && "hunt_pickup".equals(row.request())
                        && row.detail().contains("\"goal_id\":\"" + supplier.goal() + "\"")
                        && row.detail().contains("\"item\":\"minecraft:bone\""));
    }

    private static boolean hasCropBoneSupplier(MinecraftServer server, Order order, UUID recipient) {
        var owner = server.getPlayerList().getPlayer(order.owner);
        if (owner == null || order.recalling || (!huntedBoneRequest(order, recipient, BONE) && !owner.serverLevel().isNight())
                || order.work.size() >= MAX_PARALLEL_WORKERS) return false;
        try {
            var group = GroupChatService.store(server).group(order.group);
            if (group == null) return false;
            var authority = loadAuthority(server, group);
            return order.roster.stream().anyMatch(peer -> !peer.entity().equals(recipient)
                    && !order.work.containsKey(peer.entity()) && permitted(server, authority, order, peer)
                    && order.attempts.stream().noneMatch(a -> a.worker().equals(peer) && BONE.equals(a.item()))
                    && availableBoneSupplier(owner, group, authority, peer, huntedBoneRequest(order, recipient, BONE)));
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify bone suppliers for {}", order.id, failure);
            return false;
        }
    }

    private static boolean availableBoneSupplier(ServerPlayer owner, Group group, Authority authority,
                                                 Worker peer, boolean hunted) {
        var member = group.member(Actor.maid(peer.stableId()));
        var maid = owner.serverLevel().getEntity(peer.entity());
        return readyBoneSupplier(owner, maid, hunted) && waitReason(owner, maid, member, authority) == null;
    }

    private static boolean readyBoneSupplier(ServerPlayer owner, Entity entity, boolean hunted) {
        return AgentGoalService.canStartTeamWorker(owner, entity)
                && (!hunted || MaidWorkers.hasWatch(entity)
                    && idleMaterialCount(entity, BONE) == 0);
    }

    public static boolean isSupplyWorker(MinecraftServer server, String goal, UUID worker) {
        var order = parent(server, goal);
        return matchesAssignment(order, goal, worker) && order.work.get(worker).recipient() != null;
    }

    public static boolean isRecruitedSupplier(MinecraftServer server, String goal, UUID worker) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker)) return false;
        var assignment = order.work.get(worker);
        return assignment.recipient() != null && !order.roster.contains(assignment.worker());
    }

    public static BlockPos supplyDestination(MinecraftServer server, String goal, UUID worker) {
        var entity = supplyRecipient(server, goal, worker);
        return entity == null ? null : entity.blockPosition();
    }

    public static Entity supplyRecipient(MinecraftServer server, String goal, UUID worker) {
        if (!isSupplyWorker(server, goal, worker) || !permits(server, goal, worker)) return null;
        var order = parent(server, goal);
        var recipient = order.work.get(order.work.get(worker).recipient());
        var owner = server.getPlayerList().getPlayer(order.owner);
        if (recipient == null || owner == null || !permits(server, recipient.goal(), recipient.worker().entity())) return null;
        var entity = owner.serverLevel().getEntity(recipient.worker().entity());
        var courier = owner.serverLevel().getEntity(worker);
        if (entity == null || courier == null
                || courier.distanceToSqr(entity) <= 25
                && courier instanceof net.minecraft.world.entity.LivingEntity living && living.hasLineOfSight(entity)) return null;
        return entity;
    }

    public static boolean awaitingMaterial(MinecraftServer server, String goal, UUID worker, String item) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker)) return false;
        var reservation = order.reservations.get(worker);
        return reservation != null && reservation.item().equals(item) && outstanding(server, worker, reservation) > 0
                && reservation.expires() > server.overworld().getGameTime()
                && (!huntedBoneRequest(order, worker, item)
                    || order.work.values().stream().anyMatch(a -> worker.equals(a.recipient()))
                    || hasCropBoneSupplier(server, order, worker));
    }

    private static int outstanding(MinecraftServer server, UUID worker, GroupTeamLedger.Reservation reservation) {
        if (reservation.minimum() == 0) return reservation.remaining();
        int stock = AgentGoalService.teamMaterialCount(server, worker, reservation.goal(), reservation.item(),
                reservation.material());
        return Math.max(0, Math.min(reservation.remaining(), reservation.minimum() - stock));
    }

    public static boolean reserveStockedMaterial(MinecraftServer server, String goal, UUID worker,
                                                  String item, int quantity) {
        return reserveMaterial(server, goal, worker, item, quantity, true, null);
    }

    public static BlockPos materialSupplier(MinecraftServer server, String goal, UUID worker) {
        var entity = materialDonor(server, goal, worker);
        return entity == null ? null : entity.blockPosition();
    }

    public static Entity materialDonor(MinecraftServer server, String goal, UUID worker) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker) || !permits(server, goal, worker)) return null;
        var reservation = order.reservations.get(worker);
        if (reservation == null || outstanding(server, worker, reservation) <= 0
                || reservation.expires() <= server.overworld().getGameTime()) return null;
        var owner = server.getPlayerList().getPlayer(order.owner);
        if (owner == null) return null;
        var level = owner.serverLevel();
        var recipient = level.getEntity(worker);
        if (recipient == null) return null;
        return reservation.stock().stream().filter(claim -> !worker.equals(claim.donor()))
                .filter(claim -> {
                    var assignment = order.work.get(claim.donor());
                    if (cropBoneRequest(order, worker, reservation.item()) && assignment != null
                            && worker.equals(assignment.recipient())) return false;
                    return permitsMaterialSource(owner, goal, worker, claim.donor(),
                            assignment == null ? null : assignment.goal(), reservation.item());
                })
                .map(claim -> level.getEntity(claim.donor()))
                .filter(supplier -> supplier != null && supplier.onGround() && !AgentNativeGeometry.inLiquid(supplier)
                        && supplier.distanceToSqr(recipient) > 16)
                .findFirst().orElse(null);
    }

    private static List<StockClaim> allocateStock(MinecraftServer server, Order order, UUID worker,
                                                  String item, AgentBookOrder.Material material, int missing, long now) {
        try {
            var group = GroupChatService.store(server).group(order.group);
            return group == null ? List.of() : allocateStock(server, order, loadAuthority(server, group),
                    worker, item, material, missing, now);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify stock sources for {}", order.id, failure);
            return List.of();
        }
    }

    private static List<StockClaim> allocateStock(MinecraftServer server, Order order, Authority authority,
                                                  UUID worker, String item, AgentBookOrder.Material material,
                                                  int missing, long now) {
        var owner = server.getPlayerList().getPlayer(order.owner);
        if (owner == null || missing <= 0) return List.of();
        var unavailable = new java.util.HashMap<TeamMaterialSlot, Integer>();
        for (var other : GroupTeamLedger.get(server).orders()) {
            if (!other.terminal.isEmpty() || other.recalling || now - other.started >= other.duration) continue;
            for (var entry : other.reservations.entrySet()) {
                if ((other == order && worker.equals(entry.getKey())) || entry.getValue().expires() <= now) continue;
                for (var claim : entry.getValue().stock()) unavailable.merge(claim.slot(), claim.count(), Integer::sum);
            }
        }
        var sources = new java.util.LinkedHashMap<TeamMaterialSlot, StockClaim>();
        var recipient = order.work.get(worker);
        boolean hunted = huntedBoneRequest(order, worker, item);
        if (!hunted) addStockSources(sources, owner, worker, recipient.goal(), item, material, 0, false, recipient.goal());
        for (var peer : order.roster) {
            if (worker.equals(peer.entity()) || !permitted(server, authority, order, peer)) continue;
            var assignment = order.work.get(peer.entity());
            if (!canSupply(assignment, worker, item) || hunted && !provenBoneSupplier(order, assignment, worker)) continue;
            if (hunted) {
                AgentGoalService.teamMaterialSlots(owner, peer.entity(), assignment.goal(), item, material, 0, true)
                        .forEach((slot, count) -> {
                            if (slot.backpack() != null) sources.putIfAbsent(slot, new StockClaim(peer.entity(), slot, count));
                        });
            } else {
                addStockSources(sources, owner, peer.entity(), assignment == null ? null : assignment.goal(), item, material,
                        assignment == null ? 0 : retainedStock(order, assignment, item), true, recipient.goal());
            }
        }
        for (var assignment : order.work.values()) {
            var peer = assignment.worker();
            if (order.roster.contains(peer) || !worker.equals(assignment.recipient()) || !item.equals(assignment.item())
                    || !permitted(server, authority, order, peer)) continue;
            AgentGoalService.teamMaterialSlots(owner, peer.entity(), assignment.goal(), item, material, 0, true)
                    .forEach((slot, count) -> {
                        if (slot.backpack() != null) sources.putIfAbsent(slot, new StockClaim(peer.entity(), slot, count));
                    });
        }
        var result = new ArrayList<StockClaim>();
        for (var claim : sources.values()) {
            int count = Math.min(missing, claim.count() - unavailable.getOrDefault(claim.slot(), 0));
            if (count <= 0) continue;
            result.add(new StockClaim(claim.donor(), claim.slot(), count));
            missing -= count;
            if (missing == 0) break;
        }
        return List.copyOf(result);
    }

    private static void addStockSources(Map<TeamMaterialSlot, StockClaim> sources, ServerPlayer owner, UUID donor,
                                        String goal, String item, AgentBookOrder.Material material,
                                        int retain, boolean includeBag, String orderGoal) {
        AgentGoalService.teamMaterialSlots(owner, donor, goal, item, material, retain, includeBag, orderGoal)
                .forEach((slot, count) -> sources.putIfAbsent(slot, new StockClaim(donor, slot, count)));
    }

    private static boolean canSupply(Assignment assignment, UUID recipient, String item) {
        return assignment == null || assignment.recipient() == null
                || assignment.recipient().equals(recipient) && assignment.item().equals(item);
    }

    private static int idleMaterialCount(Entity entity, String item) {
        return AgentGoalService.teamCargo(entity, Map.of(), java.util.Set.of(item)).getOrDefault(item, 0);
    }

    private static int retainedStock(Order order, Assignment donor, String item) {
        int retained = donor.recipient() == null && donor.item().equals(item) ? donor.quantity() - donor.reported() : 0;
        if (order.remaining(item) > 0 && donor.recipient() == null) {
            int baseline = order.startingStock.getOrDefault(donor.worker().entity(), Map.of()).getOrDefault(item, 0);
            retained = baseline + Math.max(retained, Math.min(order.remaining(item), order.cargo(donor.worker(), item)));
        }
        var ownMaterials = order.reservations.get(donor.worker().entity());
        if (ownMaterials != null && ownMaterials.item().equals(item)) retained += ownMaterials.handedOver();
        return retained;
    }

    public static void appendMaterials(StringBuilder json, MinecraftServer server, String goal, UUID worker) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker)) return;
        var materials = new com.google.gson.JsonObject();
        var reservation = order.reservations.get(worker);
        if (reservation != null) {
            materials.addProperty("requested", reservation.item());
            materials.addProperty("requested_quantity", reservation.quantity());
            materials.addProperty("handed_over", reservation.handedOver());
            materials.addProperty("reserved_stock", reservation.stock().stream().mapToInt(StockClaim::count).sum());
        }
        var team = new com.google.gson.JsonArray();
        for (var assignment : order.work.values()) {
            if (worker.equals(assignment.worker().entity())) continue;
            var peer = new com.google.gson.JsonObject();
            peer.addProperty("deliverable", assignment.item());
            peer.addProperty("reserved_for_owner", assignment.recipient() == null
                    ? assignment.quantity() - assignment.reported() : 0);
            if (reservation != null && reservation.remaining() > 0) {
                int stock = reservation.stock().stream().filter(claim -> claim.donor().equals(assignment.worker().entity()))
                        .mapToInt(StockClaim::count).sum();
                peer.addProperty("stock_for_request", stock);
            }
            var request = order.reservations.get(assignment.worker().entity());
            if (request != null && request.remaining() > 0) {
                peer.addProperty("requested", request.item());
                peer.addProperty("requested_quantity", request.remaining());
            }
            team.add(peer);
        }
        materials.add("peers", team);
        json.append(",\"team_materials\":").append(materials);
    }

    public static List<String> requestedMaterials(MinecraftServer server, String goal, UUID worker) {
        var order = parent(server, goal);
        if (!matchesAssignment(order, goal, worker)) return List.of();
        long now = server.overworld().getGameTime();
        var requests = order.reservations.entrySet().stream()
                .filter(entry -> !worker.equals(entry.getKey()) && entry.getValue().remaining() > 0
                        && now < entry.getValue().expires() && permits(server, entry.getValue().goal(), entry.getKey())
                        && outstanding(server, entry.getKey(), entry.getValue()) > 0)
                .map(entry -> entry.getValue().item());
        if (AgentCropAction.seedFor(order.work.get(worker).item()) != null) {
            var cargo = java.util.stream.Stream.of("minecraft:bone", "minecraft:bone_meal")
                    .filter(item -> order.remaining(item) > 0);
            return java.util.stream.Stream.concat(cargo, requests).distinct().limit(3).toList();
        }
        return requests.distinct().sorted().limit(3).toList();
    }

    static void handoffMaterials(MinecraftServer server, GroupTeamLedger ledger, Order order,
                                 Authority authority, ServerPlayer owner, long now) {
        for (var entry : List.copyOf(order.reservations.entrySet())) {
            var recipient = order.work.get(entry.getKey());
            var reservation = entry.getValue();
            if (recipient != null && AgentGoalService.isPaused(server, entry.getKey(), recipient.goal())) continue;
            if (recipient == null || !recipient.goal().equals(reservation.goal()) || reservation.expires() <= now) {
                order.reservations.remove(entry.getKey());
                ledger.put(order);
                continue;
            }
            int missing = outstanding(server, entry.getKey(), reservation);
            var stock = !permitted(server, authority, order, recipient.worker()) || missing <= 0 ? List.<StockClaim>of()
                    : reservation.stock().isEmpty()
                        ? allocateStock(server, order, authority, entry.getKey(), reservation.item(),
                                reservation.material(), missing, now)
                        : reservation.stock();
            var pending = new ArrayList<StockClaim>();
            int credited = 0;
            for (var claim : stock) {
                if (missing == 0) break;
                var donor = order.work.get(claim.donor());
                var worker = donor == null ? order.roster.stream().filter(peer -> peer.entity().equals(claim.donor()))
                        .findFirst().orElse(null) : donor.worker();
                if (worker == null || !permitted(server, authority, order, worker)
                        || !canSupply(donor, entry.getKey(), reservation.item())) continue;
                String donorGoal = donor == null ? null : donor.goal();
                if (AgentGoalService.isPaused(server, claim.donor(), donorGoal)) {
                    pending.add(claim);
                    continue;
                }
                int retained = donor == null ? 0 : retainedStock(order, donor, reservation.item());
                var live = AgentGoalService.teamMaterialSlots(owner, claim.donor(), donorGoal, reservation.item(),
                        reservation.material(), retained, !claim.donor().equals(entry.getKey()), recipient.goal());
                int count = Math.min(missing, claim.count());
                int stockBefore = live.getOrDefault(claim.slot(), 0);
                if (stockBefore < count) continue;
                int moved = AgentGoalService.takeTeamMaterial(owner, claim.donor(), donorGoal, entry.getKey(),
                        recipient.goal(), claim.slot(), reservation.item(), reservation.material(), count, retained);
                if (moved > 0) {
                    record(server, order, entry.getKey(), "material_handoff", recipient.goal(),
                            null, null, null, reservation.item() + " x" + moved + " from " + claim.donor());
                    if (claim.slot().backpack() != null) {
                        int bagBefore = AgentGoalService.teamMaterialCount(server, claim.donor(), donorGoal,
                                reservation.item(), reservation.material()) + moved;
                        recordItemMove(server, order, entry.getKey(), claim.donor(), reservation.item(), moved,
                                donorGoal == null ? stockBefore : bagBefore);
                    } else {
                        recordItemMove(server, order, entry.getKey(), claim.donor(), reservation.item(), moved, stockBefore);
                    }
                    if ("minecraft:bone".equals(reservation.item()) || "minecraft:bone_meal".equals(reservation.item())) {
                        var material = new com.google.gson.JsonObject();
                        material.addProperty("item", reservation.item());
                        material.addProperty("count", moved);
                        var chest = claim.slot().chest();
                        material.addProperty("source", chest == null ? "maid_backpack/" + claim.donor()
                                : "bound_chest/" + chest.dimension() + "/" + BlockPos.of(chest.position()).toShortString());
                        record(server, order, entry.getKey(), "native_receipt", "fertilizer_stock",
                                null, null, null, material.toString());
                    }
                    credited += moved;
                    missing -= moved;
                }
                if (count > moved) pending.add(new StockClaim(claim.donor(), claim.slot(), count - moved));
            }
            if (missing == 0) pending.clear();
            var updated = reservation.update(credited, pending);
            if (!updated.equals(reservation)) {
                order.reservations.put(entry.getKey(), updated);
                ledger.put(order);
            }
        }
    }

    private static boolean matchesAssignment(Order order, String goal, UUID entity) {
        if (order == null || !order.terminal.isEmpty()) return false;
        var assignment = order.work.get(entity);
        return assignment != null && assignment.goal().equals(goal);
    }

    public static String explicitCargoItem(String label) {
        return GroupTeamRequest.explicitItem(label);
    }

    public static int earlyCargoLimit(ServerPlayer owner, Entity maid, UUID orderId, String goal, String item) {
        var server = owner.getServer();
        if (!server.isSameThread() || maid.level() != owner.level() || owner.distanceToSqr(maid) <= 9) return 0;
        var order = parent(server, goal);
        if (AgentGoalService.isPaused(server, maid.getUUID(), goal)
                || !matchesAssignment(order, goal, maid.getUUID()) || order.live() || !order.id.equals(orderId)
                || !order.owner.equals(owner.getUUID()) || !permits(server, goal, maid.getUUID())
                || server.overworld().getGameTime() - order.started >= order.duration) return 0;
        var assignment = order.work.get(maid.getUUID());
        var baseline = order.startingStock.get(maid.getUUID());
        if (assignment.recipient() != null || !assignment.item().equals(item) || baseline == null) return 0;
        var progress = AgentGoalService.teamWorkerProgress(server, maid.getUUID(), goal);
        if (progress.terminal()) return 0;
        int due = order.remaining(item) - Math.max(0, progress.delivered() - assignment.reported());
        return Math.min(Math.min(due, assignment.quantity() - progress.delivered()),
                orderCargo(order, maid, baseline, java.util.Set.of(item)).getOrDefault(item, 0));
    }

    public static CargoReceipt cargoReceipt(MinecraftServer server, String goal, UUID worker) throws IOException {
        var order = parent(server, goal);
        if (order == null) return null;
        return cargoReceipts(server, order).stream().filter(r -> r.goal().equals(goal) && r.maid().equals(worker))
                .findFirst().orElse(null);
    }

    private static List<CargoReceipt> cargoReceipts(MinecraftServer server, Order order) throws IOException {
        if (order.live()) return List.of();
        return MaidTransferService.teamCargoReceipts(server, order.id).stream()
                .filter(receipt -> receipt.owner().equals(order.owner)
                        && receipt.storedEnchantments().equals(AgentBookOrder.ITEM.equals(receipt.item())
                                ? order.bookLevels : Map.of())).toList();
    }

    public static boolean cargoReachedCamp(MinecraftServer server, CargoReceipt receipt) {
        var order = parent(server, receipt.goal());
        return order != null && order.cargoArrivals.contains(receipt.id());
    }

    public static void noteCargoReachedCamp(MinecraftServer server, CargoReceipt receipt) {
        var order = parent(server, receipt.goal());
        if (order != null && order.cargoArrivals.add(receipt.id())) {
            record(server, order, receipt.maid(), "cargo_returned", receipt.goal(), null, null, null, receipt.id());
        }
    }

    private static void creditClaimedCargo(MinecraftServer server, Order order, List<CargoReceipt> receipts) {
        order.cargoPending.clear();
        for (var receipt : receipts) {
            if (AgentGoalService.isPaused(server, receipt.maid(), receipt.goal())) {
                if (!order.cargoCredits.contains(receipt.id())) order.cargoPending.add(receipt.item());
                continue;
            }
            if (!receipt.claimed()) {
                order.cargoPending.add(receipt.item());
                continue;
            }
            if (!order.cargoCredits.add(receipt.id())) continue;
            order.delivered.merge(receipt.item(), receipt.count(), Integer::sum);
            record(server, order, receipt.maid(), "delivered", receipt.goal(), null, null, null,
                    receipt.item() + " x" + receipt.count());
            var detail = new com.google.gson.JsonObject();
            detail.addProperty("transfer_id", receipt.id());
            detail.addProperty("goal_id", receipt.goal());
            detail.addProperty("item", receipt.item());
            detail.addProperty("transferred", receipt.count());
            record(server, order, receipt.maid(), "native_receipt", "cargo_claim", null, null, null, detail.toString());
        }
    }

    public static boolean permitsPlan(MinecraftServer server, String goal, UUID maid, Scope scope) {
        var order = parent(server, goal);
        return matchesAssignment(order, goal, maid) && order.owner.equals(scope.owner())
                && order.work.get(maid).worker().stableId().toString().equals(scope.maidId())
                && !AgentGoalService.isPaused(server, maid, goal) && permits(server, goal, maid);
    }

    public static SocialPolicyStore.Reservation beginPlanDispatch(MinecraftServer server, String goal, UUID maid,
            long request, Scope scope, UUID operation, SocialPolicyStore policy, String provider, String model)
            throws IOException {
        var order = parent(server, goal);
        if (!permitsPlan(server, goal, maid, scope)) {
            return new SocialPolicyStore.Reservation(SocialPolicyStore.Admission.DISABLED, null);
        }
        if (!order.canCharge()) {
            AgentGoalService.stopTeamWorker(server, maid, goal, "team_model_budget_exhausted");
            return new SocialPolicyStore.Reservation(SocialPolicyStore.Admission.DISABLED, null);
        }
        var admission = policy.beginTeamPlan(scope, operation, planId(goal, request),
                System.currentTimeMillis(), provider, model);
        if (admission.admission() == SocialPolicyStore.Admission.RESERVED) {
            // The server thread owns the order; the world snapshot commits before the in-memory allowance.
            order.charge();
            record(server, order, maid, "plan_sent", planId(goal, request), provider, model, null,
                    order.work.get(maid).item());
        }
        return admission;
    }

    public static void recordPlan(MinecraftServer server, String goal, UUID maid, long request,
                                  String provider, String model, Integer tokens, String detail) {
        var order = parent(server, goal);
        if (order != null && !AgentGoalService.isPaused(server, maid, goal)) record(server, order, maid, "plan_returned", planId(goal, request), provider, model, tokens, detail);
    }

    public static void recordExecution(MinecraftServer server, String goal, UUID maid, long request, String detail) {
        var order = parent(server, goal);
        if (order != null && !AgentGoalService.isPaused(server, maid, goal)) record(server, order, maid, "action_dispatched", planId(goal, request), null, null, null, detail);
    }

    public static boolean huntedFertilizerApplied(MinecraftServer server, String goal) {
        var order = parent(server, goal);
        return order != null && order.fertilizerApplied;
    }

    public static void recordReceipt(MinecraftServer server, String goal, UUID maid, String action, String receipt) {
        var order = parent(server, goal);
        if (order == null || AgentGoalService.isPaused(server, maid, goal)) return;
        var assignment = order.work.get(maid);
        if (order.fertilizerCrop != null && !order.fertilizerApplied && assignment != null
                && goal.equals(assignment.goal()) && order.fertilizerCrop.equals(assignment.item())
                && !action.startsWith("intent/") && receipt.contains("\"bone_meal_used\"")) {
            var result = com.google.gson.JsonParser.parseString(receipt).getAsJsonObject().getAsJsonObject("result");
            if (result != null && result.get("ok").getAsBoolean() && result.get("bone_meal_used").getAsInt() > 0) {
                order.fertilizerApplied = true;
            }
        }
        record(server, order, maid, "native_receipt", action, null, null, null, receipt);
    }

    public static boolean recordBookSupplyWait(MinecraftServer server, String goal, UUID maid, String detail) {
        var order = parent(server, goal);
        String missing = detail.split(" ", 2)[0];
        if (!matchesAssignment(order, goal, maid) || order.recalling || order.audit.stream()
                .anyMatch(row -> "fishing_book_supply_wait".equals(row.request())
                        && (row.detail().equals(missing) || row.detail().startsWith(missing + " ")))) return false;
        recordReceipt(server, goal, maid, "fishing_book_supply_wait", detail);
        return true;
    }

    public static void recordHuntPickup(MinecraftServer server, String goal, UUID hunter, Entity maid,
                                        com.google.gson.JsonObject receipt) {
        var order = parent(server, goal);
        if (AgentGoalService.isPaused(server, hunter, goal)
                || !matchesAssignment(order, goal, hunter) || !permits(server, goal, hunter)) return;
        if (!hunter.equals(maid.getUUID())) {
            try {
                var group = GroupChatService.store(server).group(order.group);
                if (group == null) return;
                var authority = loadAuthority(server, group);
                boolean member = order.roster.stream().anyMatch(worker -> worker.entity().equals(maid.getUUID())
                        && permitted(server, authority, order, worker)
                        && MaidGroupChatMembers.findIdentifiedMaid(server, group.member(Actor.maid(worker.stableId()))) == maid);
                if (!member) return;
            } catch (IOException error) {
                com.huhutalk.HuhuTalk.LOGGER.warn("Could not validate team pickup for order {}", order.id, error);
                return;
            }
        }
        record(server, order, maid.getUUID(), "native_receipt", "hunt_pickup", null, null, null, receipt.toString());
    }

    private static void recordItemMove(MinecraftServer server, Order order, UUID recipient, UUID donor,
                                       String item, int count, int stockBefore) {
        var receipt = new com.google.gson.JsonObject();
        receipt.addProperty("from", donor.toString());
        receipt.addProperty("item", item);
        receipt.addProperty("count", count);
        receipt.addProperty("stock_before", stockBefore);
        record(server, order, recipient, "native_receipt", "team_handoff", null, null, null, receipt.toString());
    }

    private static String planId(String goal, long request) { return goal + "/" + request; }

    private static void record(MinecraftServer server, Order order, UUID maid, String phase, String request,
                               String provider, String model, Integer tokens, String detail) {
        if (GroupTeamLedger.get(server).order(order.group) != order) return;
        order.record(new Audit(server.overworld().getGameTime(), maid, phase, request, provider, model, tokens, detail));
        GroupTeamLedger.get(server).put(order);
    }

    private static Order parent(MinecraftServer server, String goal) {
        return GroupTeamLedger.get(server).orders().stream()
                .filter(order -> goal.startsWith(goalPrefix(order))).findFirst().orElse(null);
    }

    private static String goalPrefix(Order order) { return "team/" + order.id + "/"; }

    private static boolean permitted(MinecraftServer server, Authority authority, Order order, Worker worker) {
        var member = authority.group.member(Actor.maid(worker.stableId()));
        if (order.roster.contains(worker)) {
            return member != null && order.owner.equals(member.owner()) && authority.denial(member) == null;
        }
        var assignment = order.work.get(worker.entity());
        return assignment != null && assignment.worker().equals(worker)
                && recruitedMaid(server, authority, order, worker) != null;
    }

    private static Entity recruitedMaid(MinecraftServer server, Authority authority, Order order, Worker worker) {
        if (!authority.policy.world().teamRecruitment()) return null;
        var actor = Actor.maid(worker.stableId());
        var groupMember = authority.group.member(actor);
        if (groupMember != null && !order.owner.equals(groupMember.owner())) return null;
        var contact = new Member(actor, "Maid", order.owner);
        var scope = new Scope(order.owner, worker.stableId().toString());
        if (authority.denial(contact) != null || !authority.policy.activityPermissions(scope).pauseWork()) return null;
        var maid = MaidGroupChatMembers.findIdentifiedMaid(server, contact);
        return maid != null && worker.entity().equals(maid.getUUID()) ? maid : null;
    }

    private static boolean refreshCargo(Order order, Worker worker, Entity maid) {
        if (maid == null || !maid.isAlive() || !worker.entity().equals(maid.getUUID())) return false;
        var baseline = order.startingStock.get(worker.entity());
        boolean captured = baseline == null;
        if (captured) {
            baseline = AgentGoalService.teamStartingStock(maid, goalPrefix(order), order.bookLevels);
            if (baseline == null) return false;
            if (maid.level() instanceof ServerLevel level) {
                var productionBaseline = new java.util.HashMap<>(baseline);
                order.wanted.keySet().stream().filter(item -> AgentAnimalAction.isAnimalProduct(level, item))
                        .forEach(productionBaseline::remove);
                baseline = Map.copyOf(productionBaseline);
            }
            order.startingStock.put(worker.entity(), baseline);
        }
        var assignment = order.work.get(worker.entity());
        if (!order.roster.contains(worker) && (assignment == null || assignment.recipient() != null)) return captured;
        var items = order.roster.contains(worker) ? order.wanted.keySet() : java.util.Set.of(assignment.item());
        var cargo = orderCargo(order, maid, baseline, items);
        var previous = order.cargo.put(worker.entity(), cargo);
        for (var entry : cargo.entrySet()) {
            String item = entry.getKey();
            if ((previous == null || previous.getOrDefault(item, 0) == 0)
                    && order.audit.stream().noneMatch(row -> row.phase().equals("cargo_acquired") && row.request().equals(item))) {
                order.record(new Audit(maid.level().getGameTime(), worker.entity(), "cargo_acquired", item,
                        null, null, null, "backpack x" + entry.getValue()));
            }
        }
        return captured || !cargo.equals(previous);
    }

    private static Map<String, Integer> orderCargo(Order order, Entity maid, Map<String, Integer> baseline,
                                                  java.util.Set<String> items) {
        if (order.bookLevels.isEmpty() || !items.contains(AgentBookOrder.ITEM)) {
            return AgentGoalService.teamCargo(maid, baseline, items, order.bookLevels);
        }
        int count = com.huhutalk.core.agent.AgentExactBookCargo.available(
                maid, goalPrefix(order), AgentBookOrder.ITEM, order.bookLevels);
        if (items.size() == 1) return count > 0 ? Map.of(AgentBookOrder.ITEM, count) : Map.of();
        var cargo = new java.util.HashMap<>(AgentGoalService.teamCargo(maid, baseline, items, order.bookLevels));
        cargo.remove(AgentBookOrder.ITEM);
        if (count > 0) cargo.put(AgentBookOrder.ITEM, count);
        return Map.copyOf(cargo);
    }

    private static void relayCargo(MinecraftServer server, Order order, Authority authority,
                                   ServerPlayer owner, Assignment stalled) {
        if (order.bindings.containsKey(stalled.item())) return;
        var source = owner.serverLevel().getEntity(stalled.worker().entity());
        int quantity = Math.min(order.remaining(stalled.item()), order.cargo(stalled.worker(), stalled.item()));
        if (source == null || quantity <= 0) return;
        var nearby = order.roster.stream().filter(worker -> !worker.equals(stalled.worker())
                        && !order.work.containsKey(worker.entity()) && order.startingStock.containsKey(worker.entity())
                        && permitted(server, authority, order, worker))
                .map(worker -> owner.serverLevel().getEntity(worker.entity()))
                .filter(entity -> entity != null && entity.distanceToSqr(source) <= 25
                        && entity.distanceToSqr(owner) < source.distanceToSqr(owner)
                        && AgentGoalService.canStartTeamWorker(owner, entity))
                .sorted(java.util.Comparator.comparingDouble(source::distanceToSqr)).toList();
        for (var peer : nearby) {
            var levels = bookLevels(server, stalled.goal(), source.getUUID(), stalled.item());
            int stockBefore = AgentGoalService.teamCargo(source, Map.of(), java.util.Set.of(stalled.item()), levels)
                    .getOrDefault(stalled.item(), 0);
            int moved = AgentGoalService.handoffTeamCargo(owner, source, peer, stalled.item(), quantity, levels);
            if (moved <= 0) continue;
            refreshCargo(order, stalled.worker(), source);
            var recipient = order.roster.stream().filter(worker -> worker.entity().equals(peer.getUUID()))
                    .findFirst().orElseThrow();
            refreshCargo(order, recipient, peer);
            record(server, order, peer.getUUID(), "cargo_handoff", stalled.goal(), null, null, null,
                    stalled.item() + " x" + moved + " from " + source.getUUID());
            recordItemMove(server, order, peer.getUUID(), source.getUUID(), stalled.item(), moved, stockBefore);
            return;
        }
    }

    public static void tick(MinecraftServer server) {
        long now = server.overworld().getGameTime();
        if (now % POLL_INTERVAL != 0) return;
        var ledger = GroupTeamLedger.get(server);
        for (var order : ledger.orders()) {
            try {
                var cargo = cargoReceipts(server, order);
                creditClaimedCargo(server, order, cargo);
                if (!order.announced) tick(server, ledger, order, now, cargo);
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not advance team delegation {}", order.id, failure);
            }
        }
    }

    public static void workerLeftLevel(EntityLeaveLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !MaidModPresence.isLoaded()
                || !MaidWorkers.isMaid(event.getEntity())
                || event.getEntity().getRemovalReason() != Entity.RemovalReason.KILLED) return;
        var server = level.getServer();
        var ledger = GroupTeamLedger.get(server);
        var worker = event.getEntity().getUUID();
        for (var order : ledger.orders()) {
            if (!order.terminal.isEmpty() || order.live()) continue;
            var assignment = order.work.get(worker);
            var position = order.workerPositions.remove(worker);
            var cargo = order.cargo.remove(worker);
            if (assignment == null && position == null && cargo == null) continue;
            var ticket = order.workerChunks.remove(worker);
            if (ticket != null) removeWorkerTicket(order, worker, ticket);
            order.reservations.replaceAll((recipient, request) -> request.update(0,
                    request.stock().stream().filter(claim -> !claim.donor().equals(worker)).toList()));
            if (assignment != null) retire(server, order, assignment, "worker_died", true);
            ledger.put(order);
        }
    }

    private static void tick(MinecraftServer server, GroupTeamLedger ledger, Order order, long now,
                             List<CargoReceipt> cargo) throws IOException {
        var group = GroupChatService.store(server).group(order.group);
        if (group == null || group.member(Actor.player(order.owner)) == null) {
            finish(server, ledger, order, "permission_lost");
            order.announced = true;
            ledger.put(order);
            return;
        }
        var authority = loadAuthority(server, group);
        if (!order.terminal.isEmpty()) {
            report(server, ledger, order, authority);
            return;
        }
        reportProgress(server, order, authority);
        if (now < order.started || now - order.started >= order.duration) {
            finish(server, ledger, order, "expired");
            return;
        }
        var owner = server.getPlayerList().getPlayer(order.owner);
        Map<Worker, GroupTeamRoles.Capability> capabilities = new java.util.LinkedHashMap<>();
        Set<Worker> guards = Set.of();
        if (!order.recalling && owner != null && owner.isAlive() && !owner.isSpectator()) {
            MaidWorkers.inspect(server, order, authority, owner, capabilities);
            if (owner.mayBuild()) guards = MaidWorkers.advanceGuards(order, authority, owner, capabilities);
        }
        if (order.live()) {
            tickLive(server, ledger, order, authority, owner, guards);
            return;
        }
        for (var worker : order.roster) {
            if (!permitted(server, authority, order, worker)) {
                if (order.cargo.remove(worker.entity()) != null) ledger.put(order);
                if (!order.work.containsKey(worker.entity())) releaseWorkerChunk(order, worker.entity());
                continue;
            }
            var maid = MaidGroupChatMembers.findIdentifiedMaid(server, group.member(Actor.maid(worker.stableId())));
            if (order.work.containsKey(worker.entity()) || order.workerPositions.containsKey(worker.entity())) {
                keepWorkerChunk(server, order, worker.entity(), maid);
            }
            var assignment = order.work.get(worker.entity());
            if (assignment == null || !AgentGoalService.isPaused(server, worker.entity(), assignment.goal())) {
                if (refreshCargo(order, worker, maid)) ledger.put(order);
            }
        }
        if (!order.recalling && owner != null && owner.isAlive() && !owner.isSpectator()) {
            handoffMaterials(server, ledger, order, authority, owner, now);
        }
        for (var initial : List.copyOf(order.work.values())) {
            var worker = initial.worker();
            var attachment = cargo.stream().filter(r -> r.goal().equals(initial.goal())).findFirst().orElse(null);
            boolean allowed = permitted(server, authority, order, worker);
            if (AgentGoalService.resumeLocationRecall(server, initial.goal(), worker.entity(), !allowed || order.recalling)) {
                continue;
            }
            if (!allowed) {
                retire(server, order, initial, "permission_lost", true);
                releaseWorkerChunk(order, worker.entity());
                ledger.put(order);
                continue;
            }
            if (AgentGoalService.isPaused(server, worker.entity(), initial.goal()) && !order.recalling) continue;
            if (attachment == null && order.recalling && (initial.recipient() != null
                    || order.cargo(worker, initial.item()) < initial.quantity() - initial.reported())) {
                retire(server, order, initial, "team_recalled", false);
                continue;
            }
            boolean recruited = !order.roster.contains(worker);
            var recruit = recruited ? recruitedMaid(server, authority, order, worker) : null;
            if (recruit != null) keepWorkerChunk(server, order, worker.entity(), recruit);
            if (initial.recipient() != null) {
                var request = order.reservations.get(initial.recipient());
                if (request == null || request.expires() <= now || outstanding(server, initial.recipient(), request) <= 0
                        || !request.item().equals(initial.item())
                        || recruited && AgentGoalService.teamMaterialCount(server, worker.entity(),
                            initial.goal(), initial.item()) == 0) {
                    retire(server, order, initial, "team_supply_released", false);
                    continue;
                }
            }
            var result = AgentGoalService.teamWorkerProgress(server, worker.entity(), initial.goal());
            int credited = order.credit(initial, result.delivered());
            if (credited > 0) record(server, order, worker.entity(), "delivered", initial.goal(),
                    null, null, null, initial.item() + " x" + credited);
            var assignment = order.work.get(worker.entity());
            var capability = capabilities.get(worker);
            if (attachment == null && !order.recalling && assignment.recipient() == null
                    && capability != null && !order.hasCargo(worker, assignment.item())
                    && GroupTeamRoles.workRole(owner.serverLevel(), assignment.item(), false) == GroupTeamRoles.Role.HUNTER
                    && !capability.canHunt(GroupTeamRoles.dangerous(owner.serverLevel(), assignment.item()))) {
                retire(server, order, assignment, "team_hunter_unfit", false);
                continue;
            }
            if (result.terminal()) {
                retire(server, order, assignment, result.reason(),
                        assignment.recipient() != null || order.remaining(assignment.item()) > 0);
                if (!recruited && "team_handoff_unreachable".equals(result.reason()) && owner != null) {
                    relayCargo(server, order, authority, owner, assignment);
                }
                ledger.put(order);
            } else if (!recruited && attachment == null && assignment.recipient() == null
                    && !order.bindings.containsKey(assignment.item())
                    && order.cargo(worker, assignment.item()) < assignment.quantity() - assignment.reported()
                    && owner != null && owner.isAlive() && !owner.isSpectator()
                    && order.roster.stream().anyMatch(peer -> !order.work.containsKey(peer.entity())
                        && order.hasCargo(peer, assignment.item()) && permitted(server, authority, order, peer)
                        && AgentGoalService.canStartTeamWorker(owner, owner.serverLevel().getEntity(peer.entity())))) {
                retire(server, order, assignment, "team_cargo_ready_elsewhere", false);
                ledger.put(order);
            } else if (!recruited && attachment == null && assignment.recipient() == null && order.cargo(worker, assignment.item()) == 0
                    && !order.bindings.containsKey(assignment.item())
                    && order.wanted.keySet().stream().anyMatch(item -> order.hasCargo(worker, item)
                        && order.work.values().stream().noneMatch(other -> other.recipient() == null
                            && other.item().equals(item)))) {
                retire(server, order, assignment, "team_cargo_prioritized", false);
                ledger.put(order);
            } else if (owner != null && owner.isAlive() && !owner.isSpectator()) {
                var maid = recruited ? recruit
                        : MaidGroupChatMembers.findIdentifiedMaid(server, group.member(Actor.maid(worker.stableId())));
                if (maid != null && worker.entity().equals(maid.getUUID())
                        && maid.isAlive() && maid.level() instanceof ServerLevel level
                        && level.isPositionEntityTicking(maid.blockPosition())) {
                    AgentGoalService.resumeTeamWorker(owner, maid, assignment.goal());
                } else if (now % 400 == 0) {
                    record(server, order, worker.entity(), "resume_wait", assignment.goal(),
                            null, null, null, "worker_not_entity_ticking");
                }
            }
        }
        if (order.wanted.keySet().stream().allMatch(item -> order.remaining(item) == 0)
                && order.work.values().stream().noneMatch(a -> cargo.stream().anyMatch(r -> r.goal().equals(a.goal())))) {
            finish(server, ledger, order, "completed");
            return;
        }
        boolean optionsRemain = recheckProduction(server, order, authority, now);
        var dispatch = order.dispatchOrder();
        if (owner != null) {
            var activeGuards = guards;
            dispatch = dispatch.stream().sorted(Comparator.comparingDouble((Worker worker) -> {
                var capability = capabilities.get(worker);
                if (capability == null) return 0;
                return order.available(worker).stream()
                        .filter(item -> canDispatch(owner.serverLevel(), order, worker, capability, activeGuards, item))
                        .mapToDouble(item -> order.hasCargo(worker, item) ? 100
                                : capability.score(GroupTeamRoles.workRole(owner.serverLevel(), item, false), item)
                                    + (role(order, worker) == GroupTeamRoles.Role.AUTO ? 0 : 30))
                        .max().orElse(0);
            }).reversed()).toList();
        }
        if (owner != null && order.remaining("minecraft:milk_bucket") > 0) {
            var level = owner.serverLevel();
            var target = com.huhutalk.core.agent.AgentGoalSavedData.get(server)
                    .teamAnimalDestination(goalPrefix(order), level.dimension(), "minecraft:milk_bucket");
            if (target != null) {
                dispatch = dispatch.stream().sorted(java.util.Comparator
                        .comparingInt((Worker worker) -> order.available(worker).contains("minecraft:milk_bucket")
                                ? order.hasCargo(worker, "minecraft:milk_bucket") ? 0
                                : idleMaterialCount(level.getEntity(worker.entity()), "minecraft:bucket") > 0 ? 1 : 2
                                : 3)
                        .thenComparingDouble(worker -> {
                            var maid = level.getEntity(worker.entity());
                            return maid == null ? Double.POSITIVE_INFINITY : maid.blockPosition().distSqr(target);
                        })).toList();
            }
        }
        var stocked = new java.util.HashSet<UUID>();
        if (owner != null && !order.reservations.isEmpty()) {
            for (var worker : dispatch) {
                if (order.work.containsKey(worker.entity())) continue;
                var entity = owner.serverLevel().getEntity(worker.entity());
                if (order.reservations.values().stream().anyMatch(request -> request.expires() > now
                        && idleMaterialCount(entity, request.item()) > 0)) stocked.add(worker.entity());
            }
            dispatch = dispatch.stream().sorted(java.util.Comparator.comparing(worker -> !stocked.contains(worker.entity()))).toList();
        }
        Worker diamondMiner = null;
        if (owner != null && order.remaining("minecraft:diamond") > 0) {
            for (var worker : dispatch) {
                if (!order.available(worker).contains("minecraft:diamond") || !permitted(server, authority, order, worker)) continue;
                var member = group.member(Actor.maid(worker.stableId()));
                var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
                if (MaidWorkers.hasIronPick(maid) && waitReason(owner, maid, member, authority) == null) {
                    diamondMiner = worker;
                    break;
                }
            }
            if (diamondMiner != null) {
                var preferredMiner = diamondMiner;
                dispatch = dispatch.stream().sorted(java.util.Comparator.comparing(worker -> !worker.equals(preferredMiner))).toList();
            }
        }
        var ranch = owner == null || !owner.mayBuild() || order.recalling ? Map.<Worker, RanchDispatch>of()
                : ranchDispatch(server, order, authority, owner, dispatch);
        if (!ranch.isEmpty()) {
            var preferredMiner = diamondMiner;
            dispatch = dispatch.stream().sorted(java.util.Comparator.<Worker>comparingInt(worker -> {
                if (worker.equals(preferredMiner) || stocked.contains(worker.entity())
                        || order.available(worker).stream().anyMatch(item -> order.hasCargo(worker, item))) return -1;
                var preferred = ranch.get(worker);
                return preferred == null ? Integer.MAX_VALUE : preferred.missing();
            }).thenComparingDouble(worker -> {
                var preferred = ranch.get(worker);
                return preferred == null ? Double.POSITIVE_INFINITY : preferred.distance();
            })).toList();
        }
        recruitWorkers(server, order, authority, owner, ranch, now);
        for (var worker : dispatch) {
            if (order.work.containsKey(worker.entity()) || !permitted(server, authority, order, worker)) continue;
            if (order.reservations.values().stream().flatMap(request -> request.stock().stream())
                    .anyMatch(claim -> claim.donor().equals(worker.entity()))) continue;
            var options = order.available(worker);
            var capability = capabilities.get(worker);
            var activeGuards = guards;
            if (capability != null) {
                options = options.stream()
                        .filter(item -> canDispatch(owner.serverLevel(), order, worker, capability, activeGuards, item))
                        .sorted(Comparator.comparingDouble((String item) -> order.hasCargo(worker, item) ? 100
                                : item.equals("minecraft:milk_bucket") ? 50
                                : capability.score(GroupTeamRoles.workRole(owner.serverLevel(), item, false), item))
                                .reversed())
                        .toList();
            }
            if (guards.contains(worker) || role(order, worker) == GroupTeamRoles.Role.GUARD) continue;
            if (worker.equals(diamondMiner) && options.contains("minecraft:diamond")
                    && options.stream().noneMatch(item -> order.hasCargo(worker, item))) {
                options = List.of("minecraft:diamond");
            }
            var ranchTask = ranch.get(worker);
            if (ranchTask != null && !worker.equals(diamondMiner) && options.contains(ranchTask.item())
                    && options.stream().noneMatch(item -> order.hasCargo(worker, item))) {
                options = List.of(ranchTask.item());
            }
            var supply = order.reservations.entrySet().stream()
                    .filter(entry -> !order.recalling && entry.getValue().expires() > now
                            && outstanding(server, entry.getKey(), entry.getValue()) > 0
                            && entry.getValue().stock().isEmpty() && entry.getValue().material() == null
                            && order.work.containsKey(entry.getKey()))
                    .filter(entry -> order.work.values().stream().noneMatch(a -> entry.getKey().equals(a.recipient())))
                    .filter(entry -> order.attempts.stream().noneMatch(a -> a.worker().equals(worker)
                            && a.item().equals(entry.getValue().item())))
                    .filter(entry -> owner == null || roleMatches(owner.serverLevel(), order, role(order, worker),
                            entry.getValue().item()))
                    .filter(entry -> !cropBoneRequest(order, entry.getKey(), entry.getValue().item())
                            || owner != null && readyBoneSupplier(owner, owner.serverLevel().getEntity(worker.entity()),
                                huntedBoneRequest(order, entry.getKey(), entry.getValue().item())))
                    .findFirst().orElse(null);
            if (options.isEmpty() && supply == null) continue;
            optionsRemain = true;
            if (order.work.size() >= MAX_PARALLEL_WORKERS || owner == null
                    || !owner.isAlive() || owner.isSpectator()) continue;
            var member = group.member(Actor.maid(worker.stableId()));
            var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
            String waiting = maid == null || !worker.entity().equals(maid.getUUID())
                    ? "maid_unavailable" : waitReason(owner, maid, member, authority);
            if (waiting != null) {
                if (now % 400 == 0) record(server, order, worker.entity(), "dispatch_wait", order.id.toString(),
                        null, null, null, (supply == null ? options.get(0) : supply.getValue().item()) + " " + waiting);
                continue;
            }
            if (supply == null || !options.isEmpty()
                    && (worker.equals(diamondMiner) || order.hasCargo(worker, options.get(0)))) {
                assign(server, order, worker, owner, maid, options.get(0));
            } else {
                var request = supply.getValue();
                var assignment = new Assignment(worker, request.item(), outstanding(server, supply.getKey(), request),
                        goalPrefix(order) + UUID.randomUUID(), 0, supply.getKey());
                order.work.put(worker.entity(), assignment);
                startAssignment(server, order, assignment, owner, maid);
            }
        }
        if (order.work.isEmpty() && !optionsRemain) {
            finish(server, ledger, order, order.recalling ? "recalled" : "blocked");
        }
    }

    private static boolean canDispatch(ServerLevel level, Order order, Worker worker, GroupTeamRoles.Capability capability,
                                       Set<Worker> guards, String item) {
        var needed = GroupTeamRoles.workRole(level, item, order.live());
        var chosen = role(order, worker);
        return !guards.contains(worker) && (chosen == GroupTeamRoles.Role.AUTO || chosen == needed)
                && (needed != GroupTeamRoles.Role.HUNTER || order.hasCargo(worker, item)
                    || capability.canHunt(GroupTeamRoles.dangerous(level, item)));
    }

    private static void tickLive(MinecraftServer server, GroupTeamLedger ledger, Order order,
                                 Authority authority, ServerPlayer owner, Set<Worker> guards) {
        String species = order.wanted.keySet().iterator().next();
        if (order.remaining(species) == 0) {
            finish(server, ledger, order, "completed");
            return;
        }
        var assignment = order.work.values().stream().findFirst().orElse(null);
        if (owner == null || !owner.isAlive() || owner.isSpectator() || !owner.mayBuild()
                || !order.liveDimension.equals(owner.level().dimension().location().toString())) {
            if (assignment != null) releaseLive(server, ledger, order, assignment, "owner_unavailable");
            return;
        }
        if (assignment == null) {
            if (!GroupTeamRequest.acceptsLiveSpecies(owner, species)) {
                finish(server, ledger, order, "blocked");
                return;
            }
            for (var worker : order.roster) {
                if (guards.contains(worker) || !roleMatches(owner.serverLevel(), order, role(order, worker), species)) continue;
                if (!permitted(server, authority, order, worker)) continue;
                var member = authority.group.member(Actor.maid(worker.stableId()));
                var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
                if (maid == null || !worker.entity().equals(maid.getUUID())
                        || waitReason(owner, maid, member, authority) != null) continue;
                String goal = goalPrefix(order) + UUID.randomUUID();
                var work = new Assignment(worker, species, order.remaining(species), goal, 0, null);
                order.work.put(worker.entity(), work);
                if (AgentLiveDelivery.start(owner, maid, worker.stableId(), goal, order.started, species, work.quantity())) {
                    keepWorkerChunk(server, order, worker.entity(), maid);
                    record(server, order, worker.entity(), "live_worker", goal, null, null, null, species);
                    return;
                }
                order.work.remove(worker.entity());
            }
            return;
        }
        var worker = assignment.worker();
        var member = authority.group.member(Actor.maid(worker.stableId()));
        if (!permitted(server, authority, order, worker)
                || AgentGoalService.teamWorkerProgress(server, worker.entity(), assignment.goal()).terminal()) {
            releaseLive(server, ledger, order, assignment, "live_worker_unavailable");
            return;
        }
        var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
        if (maid == null) {
            keepWorkerChunk(server, order, worker.entity(), null);
            return;
        }
        if (!MaidWorkers.liveWorkerOwnedBy(maid, worker, owner)
                || !MaidPicnicMovement.canLeave(maid) || MaidGroupChatMembers.busy(server, member, maid)) {
            releaseLive(server, ledger, order, assignment, "live_worker_unavailable");
            return;
        }
        keepWorkerChunk(server, order, worker.entity(), maid);
        var step = AgentLiveDelivery.advance(server, worker.entity(), assignment.goal(), species, order.liveTarget,
                animal -> ledger.availableAnimal(order, animal));
        if (step.arrived() && ledger.deliverAnimal(order, species, step.target())) {
            order.work.put(worker.entity(), assignment.withReported(assignment.reported() + 1));
            record(server, order, worker.entity(), "live_delivered", assignment.goal(), null, null, null,
                    species + " " + step.target());
            if (order.remaining(species) == 0) finish(server, ledger, order, "completed");
        } else if (!java.util.Objects.equals(order.liveTarget, step.target())) {
            order.liveTarget = step.target();
            ledger.put(order);
        }
    }

    private static void releaseLive(MinecraftServer server, GroupTeamLedger ledger, Order order,
                                    Assignment assignment, String reason) {
        var worker = assignment.worker().entity();
        AgentLiveDelivery.release(server, assignment.goal());
        AgentGoalService.stopTeamWorker(server, worker, assignment.goal(), reason);
        order.liveTarget = null;
        order.work.remove(worker);
        order.workerPositions.remove(worker);
        releaseWorkerChunk(order, worker);
        ledger.put(order);
    }

    private static boolean recheckProduction(MinecraftServer server, Order order, Authority authority, long now) {
        if (order.recalling) return false;
        boolean waiting = false;
        for (var attempt : order.attempts) {
            var worker = attempt.worker();
            if (!Order.retryableProduction(attempt) || order.remaining(attempt.item()) == 0
                    || order.work.containsKey(worker.entity()) || !permitted(server, authority, order, worker)
                    || order.attempts.stream().filter(row -> row.worker().equals(worker)
                            && row.item().equals(attempt.item())).count() != 1) continue;
            if (!order.roster.contains(worker)) continue;
            var maid = MaidGroupChatMembers.findIdentifiedMaid(server, authority.group().member(Actor.maid(worker.stableId())));
            var previous = order.failedProduction.get(attempt);
            var current = MaidWorkers.productionReadiness(order, worker, maid);
            if (current != null && (previous == null ? current.usableAxe() || current.ironPick()
                    : !current.equals(previous))) {
                if (order.recoveredProduction.add(attempt)) {
                    record(server, order, worker.entity(), "dispatch_recheck", attempt.item(),
                            null, null, null, previous == null ? "usable_tool_after_reload" : "production_conditions_changed");
                }
                continue;
            }
            order.recoveredProduction.remove(attempt);
            var release = order.audit.stream().filter(row -> row.maid().equals(worker.entity())
                    && row.phase().equals("released") && attempt.reason().equals(row.detail())).reduce((a, b) -> b);
            if (release.isPresent() && now - release.get().tick() < RESERVATION_TICKS) {
                waiting = true;
                if (now % 400 == 0) record(server, order, worker.entity(), "dispatch_wait", attempt.item(),
                        null, null, null, "production_conditions_unchanged");
            }
        }
        return waiting;
    }

    private record Recruit(Worker worker, Entity maid) {}

    private static boolean canRecruit(Order order, Authority authority, ServerPlayer owner) {
        return authority.policy.world().teamRecruitment() && !order.recalling
                && owner != null && owner.isAlive() && !owner.isSpectator() && owner.mayBuild()
                && order.work.size() < MAX_PARALLEL_WORKERS;
    }

    private static List<Recruit> recruits(MinecraftServer server, Order order, Authority authority, ServerPlayer owner) {
        var roster = order.roster.stream().map(Worker::stableId).collect(Collectors.toSet());
        var candidates = new ArrayList<Recruit>();
        for (var member : MaidGroupChatMembers.owned(owner).values()) {
            if (roster.contains(member.actor().id()) || authority.group.member(member.actor()) != null) continue;
            var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
            if (maid == null || maid.level() != owner.level() || order.work.containsKey(maid.getUUID())) continue;
            var worker = new Worker(member.actor().id(), maid.getUUID());
            if (recruitedMaid(server, authority, order, worker) == maid
                    && waitReason(owner, maid, member, authority) == null) {
                candidates.add(new Recruit(worker, maid));
            }
        }
        candidates.sort(Comparator.comparingDouble((Recruit candidate) -> candidate.maid().distanceToSqr(owner))
                .thenComparing(candidate -> candidate.worker().stableId()));
        return candidates;
    }

    private static int recruitStock(ServerPlayer owner, Recruit candidate, String item, int maximum) {
        var slots = AgentGoalService.teamMaterialSlots(owner, candidate.worker().entity(), null, item, 0, true);
        long stock = slots.entrySet().stream().filter(entry -> entry.getKey().backpack() != null)
                .mapToLong(Map.Entry::getValue).sum();
        return (int) Math.min(maximum, stock);
    }

    static String stockRecruitmentDiagnostic(ServerPlayer owner, Order order, Worker supplier, String item)
            throws IOException {
        var server = owner.getServer();
        var group = GroupChatService.store(server).group(order.group);
        if (group == null) return "group_unavailable";
        var authority = loadAuthority(server, group);
        var actor = Actor.maid(supplier.stableId());
        var contact = MaidGroupChatMembers.owned(owner).get(actor);
        if (contact == null) return "owned_contact_unavailable";
        if (order.roster.contains(supplier) || group.member(actor) != null) return "supplier_inside_group";
        var assignment = order.work.get(supplier.entity());
        if (assignment != null) return "supplier_assigned=" + assignment;
        if (!authority.policy.world().teamRecruitment()) return "world_recruitment_disabled";
        var scope = new Scope(order.owner, supplier.stableId().toString());
        if (!authority.policy.activityPermissions(scope).pauseWork()) return "pause_work_denied";
        String denial = authority.denial(contact);
        if (denial != null) return denial;
        var maid = recruitedMaid(server, authority, order, supplier);
        if (maid == null) return "supplier_entity_unavailable";
        String waiting = waitReason(owner, maid, contact, authority);
        if (waiting != null) return waiting;
        if (!canRecruit(order, authority, owner)) return "order_not_dispatching_recruits";
        return recruitStock(owner, new Recruit(supplier, maid), item, 1) > 0
                ? "candidate_ready_with_stock" : "no_eligible_backpack_stock";
    }

    private static boolean hasRecruitStock(MinecraftServer server, Order order, UUID recipient, String item, int missing) {
        var owner = server.getPlayerList().getPlayer(order.owner);
        try {
            var group = GroupChatService.store(server).group(order.group);
            if (group == null) return false;
            var authority = loadAuthority(server, group);
            return canRecruit(order, authority, owner)
                    && order.work.values().stream().noneMatch(worker -> recipient.equals(worker.recipient()))
                    && recruits(server, order, authority, owner).stream()
                        .anyMatch(candidate -> recruitStock(owner, candidate, item, missing) > 0);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify outside material sources for {}", order.id, failure);
            return false;
        }
    }

    private static void recruitWorkers(MinecraftServer server, Order order, Authority authority, ServerPlayer owner,
                                       Map<Worker, RanchDispatch> ranch, long now) {
        if (!canRecruit(order, authority, owner)) return;
        var requests = order.reservations.entrySet().stream()
                .filter(entry -> entry.getValue().expires() > now && entry.getValue().stock().isEmpty()
                        && entry.getValue().material() == null
                        && !huntedBoneRequest(order, entry.getKey(), entry.getValue().item())
                        && outstanding(server, entry.getKey(), entry.getValue()) > 0
                        && order.work.containsKey(entry.getKey())
                        && permitted(server, authority, order, order.work.get(entry.getKey()).worker()))
                .map(Map.Entry::getKey).toList();
        var products = order.wanted.keySet().stream()
                .filter(item -> AgentAnimalAction.isAnimalProduct(owner.serverLevel(), item)
                        && !order.bindings.containsKey(item)
                        && order.remaining(item) > 0 && !order.cargoPending.contains(item)
                        && ranch.values().stream().noneMatch(dispatch -> dispatch.item().equals(item))
                        && order.work.values().stream().noneMatch(assignment -> assignment.recipient() == null
                            && assignment.item().equals(item))).toList();
        if (requests.isEmpty() && products.isEmpty()) return;
        var candidates = recruits(server, order, authority, owner);
        for (var recipient : requests) {
            if (!canRecruit(order, authority, owner)) return;
            if (order.work.values().stream().anyMatch(assignment -> recipient.equals(assignment.recipient()))) continue;
            var request = order.reservations.get(recipient);
            int missing = outstanding(server, recipient, request);
            for (var candidate : candidates) {
                if (order.work.containsKey(candidate.worker().entity())) continue;
                int stock = recruitStock(owner, candidate, request.item(), missing);
                if (stock > 0 && startRecruit(server, order, owner, candidate, request.item(), stock, recipient)) break;
            }
        }
        for (String item : products) {
            if (!canRecruit(order, authority, owner)) return;
            for (var candidate : candidates) {
                if (!order.available(candidate.worker()).contains(item)
                        || AgentRanch.nearestFeeding(owner, candidate.maid(), item) == null) continue;
                if (startRecruit(server, order, owner, candidate, item, order.remaining(item), null)) break;
            }
        }
    }

    private static boolean startRecruit(MinecraftServer server, Order order, ServerPlayer owner,
                                        Recruit recruit, String item, int count, UUID recipient) {
        var worker = recruit.worker();
        var snapshot = AgentGoalService.teamStartingStock(recruit.maid(), goalPrefix(order));
        if (snapshot == null) return false;
        int keep = recipient == null ? 0 : snapshot.getOrDefault(item, 0);
        order.startingStock.put(worker.entity(), keep > 0 ? Map.of(item, keep) : Map.of());
        var assignment = new Assignment(worker, item, count, goalPrefix(order) + UUID.randomUUID(), 0, recipient);
        order.work.put(worker.entity(), assignment);
        startAssignment(server, order, assignment, owner, recruit.maid());
        if (!order.work.containsKey(worker.entity())) {
            order.startingStock.remove(worker.entity());
            return false;
        }
        record(server, order, worker.entity(), "recruited", assignment.goal(), null, null, null,
                recipient == null ? "ranch_investigation " + item : "stock_supply " + item);
        return true;
    }

    private record RanchDispatch(String item, int missing, double distance) {}

    private static Map<Worker, RanchDispatch> ranchDispatch(MinecraftServer server, Order order, Authority authority,
                                                            ServerPlayer owner, List<Worker> dispatch) {
        var choices = new java.util.HashMap<Worker, RanchDispatch>();
        for (var worker : dispatch) {
            if (order.work.containsKey(worker.entity()) || !permitted(server, authority, order, worker)) continue;
            var member = authority.group().member(Actor.maid(worker.stableId()));
            var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
            if (maid == null || !worker.entity().equals(maid.getUUID()) || waitReason(owner, maid, member, authority) != null) continue;
            var options = order.available(worker);
            if (options.stream().anyMatch(item -> order.hasCargo(worker, item))) continue;
            for (String item : options) {
                if (!AgentAnimalAction.isAnimalProduct(owner.serverLevel(), item)) continue;
                var lead = AgentRanch.nearest(owner, maid, item);
                int stock = order.cargo(worker, item);
                if (lead == null && stock == 0) continue;
                int missing = Math.max(0, order.remaining(item) - stock);
                var distance = lead == null ? Double.POSITIVE_INFINITY : maid.blockPosition().distSqr(lead.position());
                var current = choices.get(worker);
                if (current == null || missing < current.missing()
                        || missing == current.missing() && distance < current.distance()) {
                    choices.put(worker, new RanchDispatch(item, missing, distance));
                }
            }
        }
        return choices;
    }

    private static void assign(MinecraftServer server, Order order, Worker worker,
                               ServerPlayer owner, Entity maid, String item) {
        String goal = goalPrefix(order) + UUID.randomUUID();
        var assignment = order.claim(worker, item, goal);
        if (assignment == null) return;
        startAssignment(server, order, assignment, owner, maid);
    }

    private static void startAssignment(MinecraftServer server, Order order, Assignment assignment,
                                        ServerPlayer owner, Entity maid) {
        var worker = assignment.worker();
        if (!AgentGoalService.beginTeamWorker(owner, maid, worker.stableId(), assignment.goal(), order.started, assignment.item(),
                assignment.quantity(), assignment.recipient() == null ? assignment.item().equals(order.fertilizerCrop)
                        : huntedBoneRequest(order, assignment.recipient(), assignment.item()))) {
            order.work.remove(worker.entity());
            return;
        }
        keepWorkerChunk(server, order, worker.entity(), maid);
        record(server, order, worker.entity(), assignment.recipient() == null ? "claimed" : "material_claimed",
                assignment.goal(), null, null, null, assignment.item() + " x" + assignment.quantity()
                        + (assignment.recipient() == null ? "" : " for " + assignment.recipient()));
    }

    private static void keepWorkerChunk(MinecraftServer server, Order order, UUID worker, Entity maid) {
        if (maid != null && worker.equals(maid.getUUID()) && maid.isAlive() && maid.level() instanceof ServerLevel level) {
            var chunk = maid.chunkPosition();
            var position = new WorkerPosition(level.dimension().location().toString(), chunk.toLong());
            if (!position.equals(order.workerPositions.put(worker, position))) GroupTeamLedger.get(server).put(order);
            updateWorkerTicket(order, worker, new WorkerChunk(level, chunk));
            return;
        }
        // One bounded load attempt for a saved location. A matched live entity will renew the ticket.
        var position = order.workerPositions.get(worker);
        if (position == null || order.workerChunks.containsKey(worker)) return;
        var dimension = ResourceLocation.tryParse(position.dimension());
        if (dimension == null) return;
        var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        if (level != null) updateWorkerTicket(order, worker, new WorkerChunk(level, new ChunkPos(position.chunk())));
    }

    private static void updateWorkerTicket(Order order, UUID worker, WorkerChunk current) {
        current.level().getChunkSource().addRegionTicket(WORKER_TICKET, current.chunk(),
                WORKER_TICKET_DISTANCE, ticketKey(order, worker));
        var previous = order.workerChunks.put(worker, current);
        if (previous != null && !previous.equals(current)) removeWorkerTicket(order, worker, previous);
    }

    private static String ticketKey(Order order, UUID worker) {
        return order.id + "/" + worker;
    }

    private static void removeWorkerTicket(Order order, UUID worker, WorkerChunk ticket) {
        ticket.level().getChunkSource().removeRegionTicket(WORKER_TICKET, ticket.chunk(),
                WORKER_TICKET_DISTANCE, ticketKey(order, worker));
    }

    private static void releaseWorkerChunk(Order order, UUID worker) {
        var ticket = order.workerChunks.get(worker);
        if (ticket == null) return;
        saveWorkerEntities(ticket.level());
        removeWorkerTicket(order, worker, ticket);
        order.workerChunks.remove(worker);
    }

    private static void saveWorkerEntities(ServerLevel level) {
        ((IronTransferStorageAccess.Level) level).huhutalk$entityManager().saveAll();
    }

    private static void retire(MinecraftServer server, Order order, Assignment assignment, String reason, boolean tried) {
        var result = AgentGoalService.teamWorkerProgress(server, assignment.worker().entity(), assignment.goal());
        int credited = order.credit(assignment, result.delivered());
        if (credited > 0) record(server, order, assignment.worker().entity(), "delivered", assignment.goal(),
                null, null, null, assignment.item() + " x" + credited);
        AgentGoalService.stopTeamWorker(server, assignment.worker().entity(), assignment.goal(), reason);
        order.work.remove(assignment.worker().entity());
        order.reservations.remove(assignment.worker().entity());
        if (!order.roster.contains(assignment.worker())) {
            var worker = assignment.worker().entity();
            order.startingStock.remove(worker);
            order.cargo.remove(worker);
            order.workerPositions.remove(worker);
            order.reservations.replaceAll((recipient, request) ->
                    request.update(0, request.stock().stream().filter(claim -> !claim.donor().equals(worker)).toList()));
            releaseWorkerChunk(order, worker);
        }
        if (tried) {
            var attempt = new Attempt(assignment.worker(), assignment.item(), reason);
            order.attempts.add(attempt);
            if (Order.retryableProduction(attempt)) {
                var worker = assignment.worker();
                var owner = server.getPlayerList().getPlayer(order.owner);
                if (owner != null) {
                    var readiness = MaidWorkers.productionReadiness(order, worker, owner.serverLevel().getEntity(worker.entity()));
                    if (readiness != null) order.failedProduction.put(attempt, readiness);
                }
            }
        }
        record(server, order, assignment.worker().entity(), "released", assignment.goal(), null, null, null, reason);
    }

    private static void finish(MinecraftServer server, GroupTeamLedger ledger, Order order, String status) {
        order.terminal = status;
        for (var assignment : List.copyOf(order.work.values())) {
            if (order.live()) releaseLive(server, ledger, order, assignment, status);
            else retire(server, order, assignment, status, false);
        }
        // Retain rotated workers while their order can assign them again, then flush their native inventories.
        order.workerChunks.values().stream().map(WorkerChunk::level).distinct().forEach(GroupTeamDelegation::saveWorkerEntities);
        order.workerChunks.forEach((worker, ticket) -> removeWorkerTicket(order, worker, ticket));
        order.workerChunks.clear();
        com.huhutalk.core.agent.AgentGoalSavedData.get(server).clearTeamReturnTrails(goalPrefix(order));
        ledger.put(order);
    }

    private static void report(MinecraftServer server, GroupTeamLedger ledger, Order order, Authority authority) throws IOException {
        for (var worker : order.roster) {
            if (!permitted(server, authority, order, worker)) continue;
            var member = authority.group.member(Actor.maid(worker.stableId()));
            var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
            if (maid == null || !worker.entity().equals(maid.getUUID())) continue;
            String key = switch (order.terminal) {
                case "completed", "expired", "recalled" -> order.terminal;
                default -> "closed";
            };
            if (order.live()) key = "live_" + key;
            UUID receipt = UUID.nameUUIDFromBytes((order.id + "/team-report").getBytes(StandardCharsets.UTF_8));
            GroupChatService.sendAsMaid(server, maid, order.group, receipt,
                    encodeReport(key, summary(order)));
            order.announced = true;
            ledger.put(order);
            return;
        }
    }

    private static void reportProgress(MinecraftServer server, Order order, Authority authority) throws IOException {
        if (order.delivered.values().stream().noneMatch(count -> count > 0)) return;
        var event = milestone(order);
        if (event.receipt().equals(order.lastProgressReceipt)) return;
        var leader = order.roster.get(0);
        if (!permitted(server, authority, order, leader)) return;
        var member = authority.group.member(Actor.maid(leader.stableId()));
        var maid = MaidGroupChatMembers.findIdentifiedMaid(server, member);
        if (maid == null || !leader.entity().equals(maid.getUUID())) return;
        String confirmed = new java.util.TreeMap<>(event.requested()).entrySet().stream()
                .map(item -> item.getKey() + " " + event.delivered().getOrDefault(item.getKey(), 0)
                        + "/" + item.getValue()).collect(Collectors.joining(", "));
        GroupChatService.sendAsMaid(server, maid, order.group, event.receipt(), encodeReport("progress", confirmed));
        order.lastProgressReceipt = event.receipt();
    }

    static String encodeReport(String key, String summary) {
        String translation = TEXT + key;
        String encoded = SystemText.of(translation, summary);
        if (encoded.length() <= GroupChat.MAX_TEXT) return encoded;

        // The wire limit counts UTF-16 units after escaping. Search whole code points
        // in the argument and keep the translated message envelope intact.
        int low = 0;
        int high = summary.codePointCount(0, summary.length());
        String fitted = SystemText.of(translation, "…");
        while (low < high) {
            int middle = low + (high - low + 1) / 2;
            int end = summary.offsetByCodePoints(0, middle);
            String candidate = SystemText.of(translation, summary.substring(0, end) + "…");
            if (candidate.length() <= GroupChat.MAX_TEXT) {
                fitted = candidate;
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return fitted;
    }

    private static String summary(Order order) {
        String delivered = order.wanted.entrySet().stream().map(entry ->
                entry.getKey() + " " + order.delivered.getOrDefault(entry.getKey(), 0) + "/" + entry.getValue())
                .collect(Collectors.joining(", "));
        String reasons = order.attempts.stream().map(a -> a.item() + " " + a.reason()).distinct()
                .collect(Collectors.joining(", "));
        String fertilizer = fertilizerSummary(order);
        if (!fertilizer.isEmpty()) delivered += " | " + fertilizer;
        var acceleration = order.audit.stream().filter(row -> "intent/farm_acceleration".equals(row.request()))
                .map(Audit::detail).reduce((earlier, later) -> later);
        if (acceleration.isPresent()) delivered += " | " + acceleration.get();
        if (!reasons.isEmpty()) delivered += " (" + reasons + ")";
        if (!order.terminal.equals("completed")) {
            var farm = order.audit.stream().filter(row -> "intent/farm_progress".equals(row.request()))
                    .reduce((earlier, later) -> later);
            if (farm.isPresent()) delivered += " | " + farm.get().detail();
        }
        return delivered;
    }
    private static String fertilizerSummary(Order order) {
        int bonesTaken = 0;
        int bonesCrafted = 0;
        int mealCrafted = 0;
        int mealUsed = 0;
        var sources = new java.util.LinkedHashSet<String>();
        for (var row : order.audit) {
            if (!"native_receipt".equals(row.phase()) || row.detail() == null || !row.detail().startsWith("{")) continue;
            if (!"fertilizer_stock".equals(row.request()) && !"craft".equals(row.request())
                    && !row.detail().contains("\"bone_meal_used\"")) continue;
            var detail = com.google.gson.JsonParser.parseString(row.detail()).getAsJsonObject();
            if ("fertilizer_stock".equals(row.request())) {
                String item = detail.get("item").getAsString();
                if ("minecraft:bone".equals(item)) bonesTaken += detail.get("count").getAsInt();
                sources.add(item + " x" + detail.get("count").getAsInt() + " " + detail.get("source").getAsString());
            } else if ("craft".equals(row.request()) && detail.has("result")
                    && "minecraft:bone_meal".equals(detail.getAsJsonObject("result").get("id").getAsString())) {
                for (var input : detail.getAsJsonArray("consumed")) {
                    var stack = input.getAsJsonObject();
                    if ("minecraft:bone".equals(stack.get("item").getAsString())) {
                        bonesCrafted += stack.get("count").getAsInt();
                    }
                }
                mealCrafted += detail.get("net_gain").getAsInt();
            } else if (!row.request().startsWith("intent/")) {
                var effect = detail.has("interaction") && detail.get("result").isJsonObject()
                        ? detail.getAsJsonObject("result") : detail;
                if (effect.has("bone_meal_used") && effect.get("ok").getAsBoolean()) {
                    mealUsed += effect.get("bone_meal_used").getAsInt();
                }
            }
        }
        if (bonesTaken == 0 && mealCrafted == 0 && mealUsed == 0 && sources.isEmpty()) return "";
        return "minecraft:bone taken=" + bonesTaken + " crafted_input=" + bonesCrafted
                + ", minecraft:bone_meal crafted=" + mealCrafted + " used=" + mealUsed
                + ", stock=" + (sources.isEmpty() ? "worker_inventory" : String.join(" / ", sources));
    }

    // The ledger and report encoder can load before the game's maid classes are transformed.
    private static final class MaidWorkers {
        static boolean handleRole(ServerPlayer owner, Group group, Message message, List<Mention> mentions,
                                  Set<Actor> targets) throws IOException {
            var request = GroupTeamRoles.Request.parse(message.text());
            if (request == null || message.quote() != null) return false;
            if (request.role() == null) return roleNotice(owner, "可用职责：猎手、护卫、采集、自动。");
            var server = owner.getServer();
            if (!MaidModPresence.isLoaded() || server == null || !server.isSameThread()
                    || server.getPlayerList().getPlayer(owner.getUUID()) != owner
                    || !owner.isAlive() || owner.isSpectator() || !message.sender().equals(Actor.player(owner.getUUID()))
                    || group.member(message.sender()) == null) return notice(owner, "unavailable");
            var member = request.target(group, mentions, targets);
            if (member == null) return roleNotice(owner, "请使用当前队员的准确姓名或群聊 @。同名时请使用 @。");
            var ledger = GroupTeamLedger.get(server);
            var order = ledger.order(group.id());
            if (order == null || !order.terminal.isEmpty() || order.recalling || !order.owner.equals(owner.getUUID())
                    || !owner.getUUID().equals(member.owner())
                    || server.overworld().getGameTime() - order.started >= order.duration) return notice(owner, "unavailable");
            var worker = order.roster.stream().filter(w -> w.stableId().equals(member.actor().id())).findFirst().orElse(null);
            if (worker == null || !permitted(server, loadAuthority(server, group), order, worker)
                    || !(MaidGroupChatMembers.findIdentifiedMaid(server, member) instanceof EntityMaid maid)
                    || !worker.entity().equals(maid.getUUID()) || maid.level() != owner.level()) {
                return notice(owner, "unavailable");
            }
            var role = request.role();
            if (order.bindings.entrySet().stream().anyMatch(binding -> binding.getValue().equals(worker.stableId())
                    && order.remaining(binding.getKey()) > 0
                    && !roleMatches(owner.serverLevel(), order, role, binding.getKey()))) {
                return roleNotice(owner, member.name() + "仍有与该职责不兼容的指定工作。");
            }
            var capability = new GroupTeamRoles.Capability(maid, null);
            if (role == GroupTeamRoles.Role.GUARD && (maid.isHomeModeEnable() || capability.guardTask() == null)
                    || role == GroupTeamRoles.Role.HUNTER && !capability.canHunt(order.wanted.keySet().stream()
                        .anyMatch(item -> GroupTeamRoles.dangerous(owner.serverLevel(), item)))) {
                return roleNotice(owner, member.name() + " 当前的生命、防护或装备不足，无法担任" + role.label + "。");
            }
            var assignment = order.work.get(worker.entity());
            if (assignment != null && !roleMatches(owner.serverLevel(), order, role, assignment.item())) {
                if (cargoReceipts(server, order).stream().anyMatch(r -> !r.claimed() && r.goal().equals(assignment.goal()))) {
                    return notice(owner, "busy");
                }
                if (order.live()) releaseLive(server, ledger, order, assignment, "team_role_changed");
                else retire(server, order, assignment, "team_role_changed", false);
            }
            GroupTeamGuard.release(order, maid);
            if (role == GroupTeamRoles.Role.AUTO) order.roles.remove(worker.stableId());
            else order.roles.put(worker.stableId(), role);
            record(server, order, worker.entity(), "role", worker.stableId().toString(), null, null, null, role.name());
            return roleNotice(owner, member.name() + "的小队职责已设为" + role.label + "。");
        }

        static void reconcileGuard(Entity entity) {
            if (entity instanceof EntityMaid maid) GroupTeamGuard.reconcile(maid);
        }

        static boolean permitsHostileHunt(Entity entity, String goal, String item) {
            if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)) return false;
            var order = parent(level.getServer(), goal);
            if (!matchesAssignment(order, goal, maid.getUUID()) || order.recalling) return false;
            var assignment = order.work.get(maid.getUUID());
            var chosen = role(order, assignment.worker());
            if (chosen == GroupTeamRoles.Role.GATHERER || chosen == GroupTeamRoles.Role.GUARD) return false;
            boolean commissionHunt = assignment.recipient() == null
                    && (assignment.item().equals(item) || item == null
                        && GroupTeamRoles.dangerous(level, assignment.item()));
            return !commissionHunt || new GroupTeamRoles.Capability(maid, null).canHunt(true);
        }

        private static Set<Worker> advanceGuards(Order order, Authority authority, ServerPlayer owner,
                                                 Map<Worker, GroupTeamRoles.Capability> capabilities) {
            var level = owner.serverLevel();
            var weak = capabilities.entrySet().stream()
                    .filter(entry -> role(order, entry.getKey()) != GroupTeamRoles.Role.GUARD
                            && entry.getValue().needsEscort()
                            && (order.work.containsKey(entry.getKey().entity()) || order.available(entry.getKey()).stream()
                                .anyMatch(item -> canDispatch(level, order, entry.getKey(), entry.getValue(), Set.of(), item))))
                    .min(Comparator.<Map.Entry<Worker, GroupTeamRoles.Capability>>comparingInt(
                                entry -> order.work.containsKey(entry.getKey().entity()) ? 0 : 1)
                            .thenComparingDouble(entry -> entry.getValue().health())).map(Map.Entry::getValue);
            var eligible = capabilities.entrySet().stream().filter(entry -> {
                var worker = entry.getKey();
                var maid = entry.getValue().maid();
                var member = authority.group.member(Actor.maid(worker.stableId()));
                boolean available = !order.work.containsKey(worker.entity()) && !maid.isHomeModeEnable()
                        && order.bindings.entrySet().stream().noneMatch(binding ->
                                binding.getValue().equals(worker.stableId()) && order.remaining(binding.getKey()) > 0)
                        && entry.getValue().guardTask() != null;
                if (!available) return false;
                String wait = GroupTeamGuard.owns(maid, order) ? null : waitReason(owner, maid, member, authority);
                if (wait != null && (weak.isPresent() || role(order, worker) == GroupTeamRoles.Role.GUARD)
                        && order.audit.stream().noneMatch(row -> "guard_wait".equals(row.phase())
                                && worker.entity().equals(row.maid()) && wait.equals(row.detail()))) {
                    record(owner.getServer(), order, worker.entity(), "guard_wait", order.id.toString(),
                            null, null, null, wait);
                    HuhuTalk.LOGGER.info("Team guard wait tick={} order={} maid={} reason={}",
                            level.getGameTime(), order.id, worker.entity(), wait);
                }
                return wait == null;
            }).toList();
            var selected = new java.util.LinkedHashSet<Worker>();
            eligible.stream().filter(entry -> role(order, entry.getKey()) == GroupTeamRoles.Role.GUARD)
                    .forEach(entry -> selected.add(entry.getKey()));
            if (selected.isEmpty() && !eligible.isEmpty() && weak.isPresent() && order.reservations.isEmpty()) {
                var escort = weak.get();
                var openings = new java.util.LinkedHashMap<Worker, List<String>>();
                capabilities.forEach((worker, capability) -> {
                    var member = authority.group.member(Actor.maid(worker.stableId()));
                    if (!GroupTeamGuard.owns(capability.maid(), order)
                            && waitReason(owner, capability.maid(), member, authority) != null) return;
                    var options = order.available(worker).stream()
                            .filter(item -> canDispatch(level, order, worker, capability, Set.of(), item)).toList();
                    if (!options.isEmpty()) openings.put(worker, options);
                });
                // Count roles by distinct outputs, and require a different available worker for each.
                var items = openings.values().stream().flatMap(List::stream).distinct().toList();
                eligible.stream().filter(entry -> role(order, entry.getKey()) == GroupTeamRoles.Role.AUTO)
                        .filter(entry -> entry.getValue() != escort)
                        .filter(entry -> items.size() <= MAX_PARALLEL_WORKERS - order.work.size()
                                && coversOpenings(items, 0, openings, new java.util.HashSet<>(Set.of(entry.getKey()))))
                        .filter(entry -> escort.health() < 0.5
                                || GroupTeamGuard.nearbyThreat(owner, entry.getValue().maid(), escort.maid()) != null)
                        .max(Comparator.comparingDouble(entry -> entry.getValue().score(GroupTeamRoles.Role.GUARD, null)))
                        .ifPresent(entry -> selected.add(entry.getKey()));
            }
            var activeCollector = capabilities.entrySet().stream()
                    .filter(entry -> {
                        var assignment = order.work.get(entry.getKey().entity());
                        return assignment != null && assignment.recipient() == null
                                && role(order, entry.getKey()) != GroupTeamRoles.Role.GUARD;
                    })
                    .map(entry -> entry.getValue().maid()).findFirst();
            for (var entry : capabilities.entrySet()) {
                var worker = entry.getKey();
                var capability = entry.getValue();
                var escort = weak.map(GroupTeamRoles.Capability::maid);
                if (escort.isEmpty() && role(order, worker) == GroupTeamRoles.Role.GUARD) escort = activeCollector;
                if (selected.contains(worker) && GroupTeamGuard.advance(order, owner, capability,
                        escort.orElse(null))) continue;
                selected.remove(worker);
                GroupTeamGuard.release(order, capability.maid());
            }
            return selected;
        }

        private static boolean coversOpenings(List<String> items, int index, Map<Worker, List<String>> openings,
                                              Set<Worker> occupied) {
            if (index == items.size()) return true;
            for (var entry : openings.entrySet()) {
                if (!entry.getValue().contains(items.get(index)) || !occupied.add(entry.getKey())) continue;
                if (coversOpenings(items, index + 1, openings, occupied)) return true;
                occupied.remove(entry.getKey());
            }
            return false;
        }

        private static ProductionReadiness productionReadiness(Order order, Worker worker, Entity entity) {
            if (!(entity instanceof EntityMaid maid) || !worker.entity().equals(maid.getUUID())
                    || !(maid.level() instanceof ServerLevel level)) return null;
            var feet = maid.blockPosition();
            var supplies = AgentGoalService.teamStartingStock(entity, "");
            if (supplies == null) return null;
            var terrain = new ArrayList<Integer>();
            for (var pos : BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 2, 1))) {
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                terrain.add(chunk == null ? -1 : Block.getId(chunk.getBlockState(pos)));
            }
            int stations = 0;
            for (var station : order.stations) {
                if (!station.dimension().equals(level.dimension().location().toString())) continue;
                var pos = BlockPos.of(station.position());
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk != null && station.block().equals(BuiltInRegistries.BLOCK.getKey(chunk.getBlockState(pos).getBlock()).toString())) {
                    stations++;
                }
            }
            boolean axe = usableAxe(maid.getMainHandItem());
            var bag = maid.getAvailableBackpackInv();
            for (int slot = 0; !axe && bag != null && slot < bag.getSlots(); slot++) axe = usableAxe(bag.getStackInSlot(slot));
            return new ProductionReadiness(axe, hasIronPick(entity), supplies, maid.chunkPosition().toLong(), terrain, stations);
        }

        private static boolean usableAxe(ItemStack stack) {
            return stack.getItem() instanceof AxeItem && stack.getDamageValue() < stack.getMaxDamage();
        }

        private static boolean hasIronPick(Entity entity) {
            if (!(entity instanceof EntityMaid maid)) return false;
            if (usableIronPick(maid.getMainHandItem())) return true;
            var bag = maid.getAvailableBackpackInv();
            for (int slot = 0; bag != null && slot < bag.getSlots(); slot++) {
                if (usableIronPick(bag.getStackInSlot(slot))) return true;
            }
            return false;
        }

        private static boolean usableIronPick(net.minecraft.world.item.ItemStack stack) {
            return stack.is(net.minecraft.world.item.Items.IRON_PICKAXE)
                    && stack.getMaxDamage() - stack.getDamageValue() > 0;
        }


        static boolean isMaid(Entity entity) {
            return entity instanceof EntityMaid;
        }

        static boolean liveWorkerOwnedBy(Entity entity, Worker worker, ServerPlayer owner) {
            return entity instanceof EntityMaid maid && maid.level() == owner.level()
                    && maid.getUUID().equals(worker.entity()) && maid.isOwnedBy(owner);
        }

        static boolean hasWatch(Entity entity) {
            return entity instanceof EntityMaid maid
                    && com.huhutalk.common.PhoneHelper.getPhoneTier(maid) == com.huhutalk.init.MaidPhoneTier.WATCH;
        }

        static void inspect(MinecraftServer server, Order order, Authority authority, ServerPlayer owner,
                            Map<Worker, GroupTeamRoles.Capability> capabilities) throws IOException {
            var group = authority.group();
            for (var worker : order.roster) {
                if (!permitted(server, authority, order, worker)) continue;
                var member = group.member(Actor.maid(worker.stableId()));
                if (MaidGroupChatMembers.findIdentifiedMaid(server, member) instanceof EntityMaid maid
                        && worker.entity().equals(maid.getUUID()) && maid.level() == owner.level()) {
                    capabilities.put(worker, GroupTeamRoles.inspect(owner, maid, worker));
                }
            }
        }
    }

}
