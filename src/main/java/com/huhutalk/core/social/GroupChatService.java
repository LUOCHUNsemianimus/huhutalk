package com.huhutalk.core.social;

import com.huhutalk.common.chat.ChatReplyUnits;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupMediaOutletPayloads;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.huhutalk.network.GroupChatPayloads.OptionsUpdate;
import com.huhutalk.network.GroupChatPayloads.InboxResponse;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupChatPayloads.Summary;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/** Group transport and the trusted server-side maid entry points. All calls run on the server thread. */
public final class GroupChatService {
    private static final Map<ServerPlayer, EnumMap<Action, Long>> LAST_REQUEST = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> LAST_READ = new WeakHashMap<>();
    private static final Map<MinecraftServer, NearbyGroupRooms> NEARBY_ROOMS = new WeakHashMap<>();
    private static final Map<ServerPlayer, UUID> LAST_ROOM_OPEN = new WeakHashMap<>();

    private GroupChatService() {}

    public record History(Group group, List<Message> messages, boolean more) {}

    public static com.huhutalk.network.ConversationTimelinePayloads.GroupWindow timeline(ServerPlayer player, UUID group,
            com.huhutalk.common.chat.ConversationArchive.Direction direction, long sequence, String target) throws IOException {
        var timeline = store(player.getServer()).timeline(group, Actor.player(player.getUUID()), direction, sequence, target);
        var window = timeline.window();
        var rows = window.rows().stream().map(message -> message.type() == MessageType.CALL_RECORD
                ? messageFor(player, message) : GroupSpaceForwardService.project(player, message)).toList();
        return new com.huhutalk.network.ConversationTimelinePayloads.GroupWindow(timeline.group(),
                new com.huhutalk.common.chat.ConversationArchive.Window<>(rows, window.older(), window.newer()), timeline.former());
    }

    public static List<com.huhutalk.common.chat.ConversationArchive.Row> archive(ServerPlayer player, UUID group)
            throws IOException {
        return store(player.getServer()).archive(group, Actor.player(player.getUUID()));
    }

    static com.huhutalk.common.chat.ConversationArchive.Row maidQuote(MinecraftServer server, Entity maid, UUID group,
            com.huhutalk.common.chat.ConversationArchive.Quote quote) throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).maidQuote(group, member.actor(), member.owner(), quote);
    }

    /** Paged memberships for a live maid with its current owner matching the persisted authorization. */
    public static List<Group> maidGroups(MinecraftServer server, Entity maid, UUID after) throws IOException {
        var member = authenticatedMaid(server, maid);
        return page(store(server).groups(member.actor(), member.owner(), after));
    }

    /** Use before=0 for latest history, or the oldest received sequence for an older page. */
    public static History maidHistory(MinecraftServer server, Entity maid, UUID group, long before) throws IOException {
        var member = authenticatedMaid(server, maid);
        var page = store(server).history(group, member.actor(), member.owner(), before);
        var rows = page.messages().stream().map(message -> message.type() == MessageType.SPACE_POST
                ? GroupChatPayloads.legacyMessage(message) : message).toList();
        return new History(page.group(), rows, page.more());
    }

    /** Re-read before each use that requires current authorization. */
    static GroupChatStore.AuthorizedHistory maidAuthorizedHistory(MinecraftServer server, Entity maid, UUID group,
            long afterExclusive, long throughInclusive) throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).authorizedHistory(group, member, List.of(member), afterExclusive, throughInclusive);
    }

    static boolean maidCanSeeMessage(MinecraftServer server, Entity maid, UUID group, long sequence)
            throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).canSeeMessage(group, member.actor(), member.owner(), sequence);
    }

    public static boolean changeAutonomousSpaceOutlet(ServerPlayer owner, UUID groupId, UUID maidId,
                                                        boolean expected, boolean enabled) throws IOException {
        var server = owner.getServer();
        if (server == null || !server.isSameThread() || owner.hasDisconnected() || owner.isSpectator()
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner) return false;
        var store = store(server);
        var group = store.group(groupId);
        if (group == null || group.member(Actor.player(owner.getUUID())) == null) return false;
        var maid = group.member(new Actor(Kind.MAID, maidId));
        if (maid == null || !owner.getUUID().equals(maid.owner())
                || MaidGroupChatMembers.replyContact(server, maid).maid() == null) return false;
        return store.changeSpaceOutlet(groupId, maidId, owner.getUUID(), expected, enabled);
    }

    static GroupChatStore.AuthorizedHistory publicAuthorizedHistory(MinecraftServer server, Entity maid, UUID group)
            throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).publicAuthorizedHistory(group, member, onlinePlayers(server));
    }

    static GroupChatStore.HistorySearch searchPublicHistory(MinecraftServer server, Entity maid, UUID group,
                                                            GroupHistoryRetrievalReply.Query query, long through)
            throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).searchPublicHistory(group, member, onlinePlayers(server), query.topic(), query.sender(),
                query.sequence() == 0 ? 0 : query.sequence() - 1,
                query.sequence() == 0 ? through : query.sequence());
    }

    static Optional<GroupHistorySummaryStore.Summary> readPublicSummary(
            MinecraftServer server, Entity maid, UUID group) throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).readPublicSummary(group, member, onlinePlayers(server));
    }

    static Optional<GroupChatStore.SummaryPreparation> preparePublicSummary(
            MinecraftServer server, Entity maid, UUID group, long through) throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).preparePublicSummary(group, member, onlinePlayers(server), through);
    }

    static GroupHistorySummaryStore.Summary commitPublicSummary(
            MinecraftServer server, Entity maid, UUID group, GroupChatStore.SummaryPreparation prepared,
            GroupHistorySummaryStore.Content content) throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).commitPublicSummary(group, member, onlinePlayers(server), prepared, content);
    }

    private static Predicate<UUID> onlinePlayers(MinecraftServer server) {
        return id -> server.getPlayerList().getPlayer(id) != null;
    }

    /** The complete intended maid audience must include the initiator and authenticate on every read. */
    static GroupChatStore.AuthorizedHistory sharedAuthorizedHistory(MinecraftServer server, Entity initiator, UUID group,
            List<Entity> audience, long afterExclusive, long throughInclusive) throws IOException {
        var member = authenticatedMaid(server, initiator);
        var members = new java.util.ArrayList<Member>(audience.size());
        for (var maid : audience) members.add(authenticatedMaid(server, maid));
        return store(server).authorizedHistory(group, member, members, afterExclusive, throughInclusive);
    }

    static List<GroupChatStore.MaidMemory> maidMemories(MinecraftServer server, Entity maid, UUID group,
            long before, String topic) throws IOException {
        var member = authenticatedMaid(server, maid);
        return store(server).maidMemories(group, member.actor(), member.owner(), before, topic);
    }

    /** Reuse requestId for retries of the same maid, group and text. No player payload calls this entry point. */
    public static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text)
            throws IOException {
        return sendAsMaid(server, maid, group, requestId, text, null);
    }

    static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text,
                              Message trigger) throws IOException {
        return sendAsMaid(server, maid, group, requestId, text, trigger, null);
    }

    static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text,
                              Message trigger, GroupDialogueCycle.Snapshot cycle) throws IOException {
        return sendAsMaid(server, maid, group, requestId, text, trigger, cycle, false);
    }

    static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text,
                              Message trigger, GroupDialogueCycle.Snapshot cycle, boolean waitForPlayer) throws IOException {
        return sendAsMaid(server, maid, group, requestId, text, trigger, cycle, waitForPlayer, null);
    }

    static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text,
                              Message trigger, GroupDialogueCycle.Snapshot cycle, boolean waitForPlayer,
                              Message directorQuote) throws IOException {
        return sendAsMaid(server, maid, group, requestId, text, trigger, cycle, waitForPlayer, directorQuote, null);
    }

    static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text,
                              Message trigger, GroupDialogueCycle.Snapshot cycle, boolean waitForPlayer,
                              Message directorQuote, UUID stickerId) throws IOException {
        var member = authenticatedMaid(server, maid);
        var store = store(server);
        var quote = store.maidReplyQuote(group, member.actor(), member.owner(), trigger);
        var sent = store.send(group, member.actor(), member.owner(), requestId, text, List.of(), quote, null,
                cycle, waitForPlayer, directorQuote, stickerId);
        if (sent.appended()) {
            if (sent.reminderAdded()) GroupReminderService.track(server, group);
            broadcastMessage(server, sent, null);
        }
        return sent.message();
    }

    static Message sendMaidReplyUnits(MinecraftServer server, Entity maid, UUID group, UUID requestId, String transcript,
                              Message trigger, GroupDialogueCycle.Snapshot cycle, boolean waitForPlayer,
                              Message directorQuote, List<ChatReplyUnits.Unit> units) throws IOException {
        var member = authenticatedMaid(server, maid);
        var store = store(server);
        var quote = store.maidReplyQuote(group, member.actor(), member.owner(), trigger);
        var batch = store.sendReply(group, member.actor(), member.owner(), requestId, transcript,
                List.of(), quote, null, cycle, waitForPlayer, directorQuote, null, units);
        if (batch.last().appended()) {
            if (batch.last().reminderAdded()) GroupReminderService.track(server, group);
            broadcastMessages(server, batch.last(), batch.messages(), null);
        }
        return batch.last().message();
    }

    static Message sendMaidMedia(MinecraftServer server, Entity maid, UUID group, UUID requestId,
                                 MessageType type, String caption, byte[] bytes, Message trigger) throws IOException {
        var member = authenticatedMaid(server, maid);
        var store = store(server);
        var quote = store.maidReplyQuote(group, member.actor(), member.owner(), trigger);
        var sent = store.sendMedia(group, member.actor(), member.owner(), requestId, type, caption, bytes, quote);
        if (sent.appended()) broadcastMessage(server, sent, null);
        return sent.message();
    }

    public static boolean markRead(ServerPlayer player, UUID group, long sequence) {
        long now = System.nanoTime();
        Long previous = LAST_READ.get(player);
        if (previous != null && now - previous < 100_000_000L) return false;
        LAST_READ.put(player, now);
        try {
            store(player.getServer()).markRead(group, Actor.player(player.getUUID()), sequence);
            return true;
        } catch (SecurityException | IllegalArgumentException rejected) {
            HuhuTalk.LOGGER.debug("Rejected group read receipt for {}", group);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not persist group read receipt for {}", group, failure);
        }
        return false;
    }

    private static Member authenticatedMaid(MinecraftServer server, Entity maid) {
        if (!server.isSameThread()) throw new IllegalStateException("Group chat requires the server thread");
        if (!MaidModPresence.isLoaded()) throw new SecurityException("Maid integration unavailable");
        return MaidGroupChatMembers.authenticated(server, maid);
    }

    public static void handle(ServerPlayer player, Request request) {
        handle(player, request, false);
    }

    public static void handle(ServerPlayer player, Request request, boolean createGreeting) {
        if (!available(player)) return;
        long now = System.nanoTime();
        var times = LAST_REQUEST.computeIfAbsent(player, ignored -> new EnumMap<>(Action.class));
        Long last = times.get(request.action());
        if (last != null && now - last < 100_000_000L) {
            send(player, failure(request, Status.BUSY));
            return;
        }
        times.put(request.action(), now);
        Response response;
        try {
            if (createGreeting && request.action() != Action.CREATE && request.action() != Action.CREATE_FROM_CONTACTS) {
                throw new IllegalArgumentException("Greeting opt-in requires group creation");
            }
            if (request.action() == Action.INBOX) {
                if (!NetworkRegistry.hasChannel(player.connection, InboxResponse.TYPE.id())) return;
                var rows = store(player.getServer()).inbox(Actor.player(player.getUUID()), request.group());
                var summaries = page(rows);
                summaries = summaries.stream().map(row -> new Summary(row.group(),
                        messageFor(player, row.latest()), row.activity(), row.unread())).toList();
                PacketDistributor.sendToPlayer(player,
                        new InboxResponse(request.id(), summaries, rows.size() > GroupChat.PAGE_SIZE));
                return;
            }
            response = handleRequest(player, request, createGreeting);
        } catch (SecurityException denied) {
            response = failure(request, Status.DENIED);
        } catch (IllegalArgumentException invalid) {
            response = failure(request, Status.INVALID);
        } catch (IllegalStateException conflict) {
            response = failure(request, Status.CONFLICT);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group chat action {}", request.action(), failure);
            response = failure(request, Status.ERROR);
        }
        send(player, response);
    }

    public record OutingPolicy(boolean enabled, Set<UUID> maids, int maxParticipants,
                               int maxDistance, int maxSeconds, int intervalSeconds, boolean pauseWork) {
        public OutingPolicy {
            maids = Set.copyOf(maids);
            if (maids.size() >= GroupChat.MAX_MEMBERS || maxParticipants < 0 || maxParticipants > maids.size()
                    || maxDistance < 5 || maxDistance > 24 || maxSeconds < 1 || maxSeconds > 120
                    || intervalSeconds < 0
                    || enabled && (maxParticipants < GroupActivity.MIN_PARTICIPANTS || intervalSeconds == 0)) {
                throw new IllegalArgumentException("Invalid group outing policy");
            }
        }
    }

    public record OutingSettingsSnapshot(long version, OutingPolicy policy) {}

    private static Group requireOutingMember(ServerPlayer player, UUID group) throws IOException {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.hasDisconnected() || player.isSpectator()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            throw new SecurityException("Group outing settings require a connected server player");
        }
        return store(server).playerGroup(group, Actor.player(player.getUUID()));
    }

    private static Group requireOutingController(ServerPlayer player, UUID group) throws IOException {
        var roster = requireOutingMember(player, group);
        if (!roster.members().getFirst().actor().equals(Actor.player(player.getUUID()))) {
            throw new SecurityException("Group outing settings require the creator");
        }
        return roster;
    }

    public static boolean approveOuting(ServerPlayer player, UUID group, UUID plan, long proposedAt) throws IOException {
        return GroupPicnic.approve(player, requireOutingMember(player, group), plan, proposedAt);
    }

    public static OutingSettingsSnapshot readOutingSettings(ServerPlayer player, UUID group) throws IOException {
        requireOutingController(player, group);
        return GroupChatSchedulingSettings.outing(player.getServer().getWorldPath(LevelResource.ROOT), group);
    }

    public static OutingSettingsSnapshot updateOutingSettings(ServerPlayer player, UUID group, long expectedVersion,
                                                               OutingPolicy next) throws IOException {
        var roster = requireOutingController(player, group);
        if (next.maids().stream().anyMatch(id -> roster.member(Actor.maid(id)) == null)) {
            throw new IllegalArgumentException("Outing scope contains a maid outside the group");
        }
        return GroupChatSchedulingSettings.updateOuting(player.getServer().getWorldPath(LevelResource.ROOT),
                group, expectedVersion, next);
    }

    public static com.huhutalk.network.GroupOutingPayloads.Result outingControl(ServerPlayer player,
            com.huhutalk.network.GroupOutingPayloads.Request request) {
        var server = player.getServer();
        Status status;
        try {
            var group = requireOutingMember(player, request.group());
            var owner = player.getUUID();
            var me = Actor.player(owner);
            var activities = com.huhutalk.core.space.SpaceService.groupActivities(server);
            switch (request.action()) {
                case READ -> {
                    if (request.policy() != null || request.plan() != null || request.version() != -1
                            || request.proposedAt() != -1) throw new IllegalArgumentException("Invalid outing read");
                }
                case SAVE -> {
                    if (request.policy() == null || request.plan() != null || request.version() < 0
                            || request.proposedAt() != -1) throw new IllegalArgumentException("Invalid outing change");
                    updateOutingSettings(player, group.id(), request.version(), request.policy());
                }
                case APPROVE, RECALL, CANCEL -> {
                    if (request.policy() != null || request.plan() == null || request.version() != -1
                            || request.proposedAt() < 0) throw new IllegalArgumentException("Invalid outing action");
                    var activity = activities.find(request.plan()).orElse(null);
                    if (activity == null || !activity.plan().groupId().equals(group.id())
                            || activity.plan().outingOrigin() == null
                            || activity.plan().outingOrigin().proposedAt() != request.proposedAt()) {
                        throw new IllegalStateException("Outing proposal changed");
                    }
                    var plan = activity.plan();
                    var organizer = group.member(Actor.maid(UUID.fromString(plan.organizer().maidId())));
                    boolean organizerOwned = organizer != null && owner.equals(organizer.owner())
                            && owner.equals(plan.organizer().owner());
                    boolean accepted = switch (request.action()) {
                        case APPROVE -> {
                            if (!organizerOwned) throw new SecurityException("Only the organizer owner can approve");
                            yield approveOuting(player, group.id(), plan.id(), request.proposedAt());
                        }
                        case CANCEL -> {
                            if (!organizerOwned) throw new SecurityException("Only the organizer owner can cancel");
                            yield activities.cancel(plan.id(), owner);
                        }
                        case RECALL -> {
                            boolean recalled = false;
                            boolean ownsParticipant = false;
                            for (var member : activity.members()) {
                                if (!ownedOutingMember(group, owner, member)) continue;
                                if (member.consent() == GroupActivity.Consent.ACCEPTED) {
                                    ownsParticipant = true;
                                    recalled |= activities.recall(plan.id(), owner, member.scope());
                                }
                            }
                            if (!ownsParticipant) throw new SecurityException("No consenting participant to recall");
                            yield recalled;
                        }
                        default -> throw new IllegalArgumentException("Unknown outing action");
                    };
                    if (!accepted) throw new IllegalStateException("Outing action no longer available");
                }
            }
            var policy = group.members().getFirst().actor().equals(me)
                    ? readOutingSettings(player, group.id()) : null;
            long now = server.overworld().getGameTime();
            var plan = activities.outings(group.id()).stream().filter(activity -> !activity.terminal())
                    .filter(activity -> activity.members().stream().anyMatch(member -> ownedOutingMember(group, owner, member)))
                    .max(java.util.Comparator.comparingLong(activity -> activity.plan().outingOrigin().proposedAt()))
                    .map(activity -> outingView(activity, group, owner, now)).orElse(null);
            return new com.huhutalk.network.GroupOutingPayloads.Result(request.id(), group.id(), Status.OK,
                    policy == null ? -1 : policy.version(), policy == null ? null : policy.policy(), plan);
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalStateException stale) {
            status = Status.CONFLICT;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IOException | com.google.gson.JsonParseException failure) {
            HuhuTalk.LOGGER.warn("Could not process group outing control for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new com.huhutalk.network.GroupOutingPayloads.Result(request.id(), request.group(), status, -1, null, null);
    }

    private static boolean ownedOutingMember(Group group, UUID owner, GroupActivity.Member member) {
        var roster = group.member(Actor.maid(UUID.fromString(member.scope().maidId())));
        return roster != null && owner.equals(member.scope().owner()) && owner.equals(roster.owner());
    }

    private static com.huhutalk.network.GroupOutingPayloads.Plan outingView(GroupActivity activity, Group group,
            UUID owner, long now) {
        var plan = activity.plan();
        var out = plan.outingOrigin();
        var organizer = group.member(Actor.maid(UUID.fromString(plan.organizer().maidId())));
        boolean ownsOrganizer = owner.equals(plan.organizer().owner()) && organizer != null && owner.equals(organizer.owner());
        var phase = switch (activity.phase()) {
            case PLANNED -> plan.awaitingOwnerApproval()
                    ? com.huhutalk.network.GroupOutingPayloads.Phase.WAITING_APPROVAL
                    : com.huhutalk.network.GroupOutingPayloads.Phase.DEPARTING;
            case ACTIVE -> com.huhutalk.network.GroupOutingPayloads.Phase.ACTIVE;
            case RETURNING -> com.huhutalk.network.GroupOutingPayloads.Phase.RETURNING;
            default -> throw new IllegalStateException("Expected active outing view");
        };
        long end = phase == com.huhutalk.network.GroupOutingPayloads.Phase.DEPARTING ? plan.startsAt() : plan.endsAt();
        int seconds = Math.toIntExact(Math.clamp((Math.max(0, end - now) + 19) / 20, 0, Integer.MAX_VALUE));
        boolean mayRecall = activity.phase() == GroupActivity.Phase.ACTIVE && activity.members().stream()
                .anyMatch(member -> ownedOutingMember(group, owner, member)
                        && member.participation() == GroupActivity.Participation.ACTIVE);
        boolean mayCancel = ownsOrganizer && (activity.phase() == GroupActivity.Phase.PLANNED
                || activity.phase() == GroupActivity.Phase.ACTIVE);
        return new com.huhutalk.network.GroupOutingPayloads.Plan(plan.id(), out.proposedAt(), phase, seconds,
                ownsOrganizer && phase == com.huhutalk.network.GroupOutingPayloads.Phase.WAITING_APPROVAL && now < plan.endsAt(), mayRecall, mayCancel);
    }


    record HighBudgetResult(Status status, GroupChatSchedulingSettings.HighBudgetSnapshot snapshot, boolean canEdit) {}

    static HighBudgetResult highBudget(GroupChatStore store, java.nio.file.Path root, Actor actor, UUID groupId,
                                       GroupChatSchedulingSettings.HighBudgetSnapshot expected, Boolean next) {
        try {
            var group = store.playerGroup(groupId, actor);
            boolean creator = group.members().getFirst().actor().equals(actor);
            if ((expected == null) != (next == null)) throw new IllegalArgumentException("Missing high budget edit value");
            GroupChatSchedulingSettings.HighBudgetSnapshot snapshot;
            if (expected != null) {
                if (!creator) throw new SecurityException("Group high budget settings require the creator");
                snapshot = GroupChatSchedulingSettings.updateHighBudget(root, groupId, expected, next);
            } else {
                snapshot = GroupChatSchedulingSettings.load(root, false).highBudgetSnapshot(groupId);
            }
            return new HighBudgetResult(Status.OK, snapshot, creator && !snapshot.disabled());
        } catch (SecurityException denied) {
            return new HighBudgetResult(Status.DENIED, null, false);
        } catch (IllegalArgumentException invalid) {
            return new HighBudgetResult(Status.INVALID, null, false);
        } catch (IllegalStateException conflict) {
            return new HighBudgetResult(Status.CONFLICT, null, false);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group high budget settings for {}", groupId, failure);
            return new HighBudgetResult(Status.ERROR, null, false);
        }
    }

    public static GroupAutonomyPayloads.HighResult highBudget(ServerPlayer player, GroupAutonomyPayloads.HighRequest request) {
        var server = player.getServer();
        var value = request.expected();
        var expected = value == null ? null : new GroupChatSchedulingSettings.HighBudgetSnapshot(
                value.enabled(), value.effective(), value.disabled());
        var result = highBudget(store(server), server.getWorldPath(LevelResource.ROOT), Actor.player(player.getUUID()),
                request.group(), expected, request.next());
        var snapshot = result.snapshot();
        return new GroupAutonomyPayloads.HighResult(request.id(), request.group(), result.status(),
                snapshot == null ? null : new GroupAutonomyPayloads.HighSnapshot(snapshot.enabled(), snapshot.effective(), snapshot.disabled()),
                result.canEdit());
    }

    static GroupAutonomyPayloads.WaitPolicySnapshot waitPolicy(GroupChatStore store, java.nio.file.Path root,
            Actor actor, UUID group, Long expected, GroupAutonomyPayloads.WaitPolicy policy) throws IOException {
        var current = store.playerGroup(group, actor);
        if (expected == null && policy == null) return GroupChatSchedulingSettings.waitPolicy(root, group);
        if (!current.members().getFirst().actor().equals(actor)) throw new SecurityException("Group wait policy requires the creator");
        if (expected == null || policy == null) throw new IllegalArgumentException("Missing wait policy or version");
        return GroupChatSchedulingSettings.updateWaitPolicy(root, group, expected, policy);
    }

    public static GroupAutonomyPayloads.WaitPolicyResult waitPolicy(ServerPlayer player,
            GroupAutonomyPayloads.WaitPolicyRequest request) {
        var server = player.server;
        var group = request.group();
        var actor = Actor.player(player.getUUID());
        Status status;
        try {
            var store = store(server);
            var root = server.getWorldPath(LevelResource.ROOT);
            var snapshot = waitPolicy(store, root, actor, group, request.expectedVersion(), request.policy());
            boolean canEdit = store.playerGroup(group, actor).members().getFirst().actor().equals(actor)
                    && !GroupChatSchedulingSettings.load(root, false).disabledGroups().contains(group);
            return new GroupAutonomyPayloads.WaitPolicyResult(request.id(), group, Status.OK, snapshot, canEdit);
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException conflict) {
            status = Status.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group wait policy for {}", group, failure);
            status = Status.ERROR;
        }
        return new GroupAutonomyPayloads.WaitPolicyResult(request.id(), group, status, null, false);
    }

    record CadenceResult(Status status, GroupAutonomyPayloads.CadenceSnapshot snapshot, boolean canEdit) {}

    static CadenceResult cadence(GroupChatStore store, java.nio.file.Path root, Actor actor, UUID groupId,
                                 GroupAutonomyPayloads.CadenceSnapshot expected, Integer seconds) {
        try {
            var group = store.playerGroup(groupId, actor);
            boolean creator = group.members().getFirst().actor().equals(actor);
            if (expected == null && seconds != null) throw new IllegalArgumentException("Missing cadence snapshot");
            if (expected != null && !creator) throw new SecurityException("Group cadence requires the creator");
            var settings = expected == null ? GroupChatSchedulingSettings.load(root, false)
                    : GroupChatSchedulingSettings.updateCadence(root, groupId, expected, seconds);
            return new CadenceResult(Status.OK, settings.cadence(groupId), creator && !settings.disabledGroups().contains(groupId));
        } catch (SecurityException denied) {
            return new CadenceResult(Status.DENIED, null, false);
        } catch (IllegalArgumentException invalid) {
            return new CadenceResult(Status.INVALID, null, false);
        } catch (IllegalStateException conflict) {
            return new CadenceResult(Status.CONFLICT, null, false);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group cadence for {}", groupId, failure);
            return new CadenceResult(Status.ERROR, null, false);
        }
    }

    public static GroupAutonomyPayloads.CadenceResult cadence(ServerPlayer player, GroupAutonomyPayloads.CadenceRequest request) {
        var server = player.getServer();
        var result = cadence(store(server), server.getWorldPath(LevelResource.ROOT), Actor.player(player.getUUID()),
                request.group(), request.expected(), request.seconds());
        return new GroupAutonomyPayloads.CadenceResult(request.id(), request.group(), result.status(),
                result.snapshot(), result.canEdit());
    }

    public enum QuickSetup { READY, NEEDS_KEY, OTHER_SPONSOR, DENIED, UNAVAILABLE }

    public static QuickSetup quickSetup(ServerPlayer player, UUID groupId) {
        if (!GroupChatScheduler.paymentConnection(player)) return QuickSetup.DENIED;
        try {
            var server = requireOrdinaryParticipationPlayer(player);
            var actor = Actor.player(player.getUUID());
            var groups = store(server);
            var group = groups.playerGroup(groupId, actor);
            if (!group.members().getFirst().actor().equals(actor)) return QuickSetup.DENIED;
            var root = server.getWorldPath(LevelResource.ROOT);
            var payments = GroupChatScheduler.payments(server);
            GroupChatSchedulingSettings.configureQuietDirector(root, groupId, groups.createGreeting(groupId));
            GroupChatScheduler.audienceChanged(server, groupId);
            // Quick setup changes scheduling only. It must never appoint a payer or resume a paused budget.
            var status = payments.sponsorStatus(player, groupId, true);
            if (!status.own() || status.paused() || status.version() != 0 && !status.enabled())
                return QuickSetup.OTHER_SPONSOR;
            return status.enabled() ? QuickSetup.READY : QuickSetup.NEEDS_KEY;
        } catch (SecurityException denied) {
            return QuickSetup.DENIED;
        } catch (IOException | IllegalStateException unavailable) {
            HuhuTalk.LOGGER.warn("Could not complete group quick setup {}", groupId, unavailable);
            return QuickSetup.UNAVAILABLE;
        }
    }

    public enum OrdinaryMode { SMART, SELECTED, ALL }

    public record OrdinaryParticipation(long version, OrdinaryMode mode, List<UUID> selected,
            List<UUID> eligible, int participants, int repliesPerParticipant, int effectiveCapacity,
            boolean canEdit, boolean highBudget, String reason) {
        public OrdinaryParticipation {
            selected = List.copyOf(selected);
            eligible = List.copyOf(eligible);
        }
    }

    public static OrdinaryParticipation readOrdinaryParticipation(ServerPlayer player, UUID groupId)
            throws IOException {
        var server = requireOrdinaryParticipationPlayer(player);
        var actor = Actor.player(player.getUUID());
        var group = store(server).playerGroup(groupId, actor);
        var source = GroupChatScheduler.ordinarySponsorState(server, groupId);
        return GroupChatScheduler.ordinaryParticipation(server, group, group.members().getFirst().actor().equals(actor), source);
    }

    public static OrdinaryParticipation updateOrdinaryParticipation(ServerPlayer player, UUID groupId,
            long expected, OrdinaryMode mode, List<UUID> selected) throws IOException {
        var server = requireOrdinaryParticipationPlayer(player);
        var actor = Actor.player(player.getUUID());
        var group = store(server).playerGroup(groupId, actor);
        if (!group.members().getFirst().actor().equals(actor)) {
            throw new SecurityException("Group participation requires the creator");
        }
        var ids = validateParticipationSelection(group, mode, selected);
        var source = GroupChatScheduler.ordinarySponsorState(server, groupId);
        GroupChatSchedulingSettings.updateOrdinaryScope(server.getWorldPath(LevelResource.ROOT),
                groupId, expected, mode, ids);
        return GroupChatScheduler.ordinaryParticipation(server, group, true, source);
    }

    public static OrdinaryParticipation idleParticipation(ServerPlayer player, UUID groupId,
            com.huhutalk.network.GroupOrdinaryParticipationPayloads.Change change) throws IOException {
        var server = requireOrdinaryParticipationPlayer(player);
        var actor = Actor.player(player.getUUID());
        var group = store(server).playerGroup(groupId, actor);
        boolean canEdit = group.members().getFirst().actor().equals(actor);
        if (change != null) {
            if (!canEdit) throw new SecurityException("Group idle participation requires the creator");
            if (change.mode() == OrdinaryMode.SMART) throw new IllegalArgumentException("Invalid idle participation mode");
            var ids = validateParticipationSelection(group, change.mode(), change.selected());
            GroupChatSchedulingSettings.updateIdleScope(server.getWorldPath(LevelResource.ROOT),
                    groupId, change.expectedVersion(), change.mode(), ids);
            GroupChatScheduler.idleScopeChanged(server, groupId);
        }
        return GroupChatScheduler.idleParticipation(server, group, canEdit);
    }

    private static List<UUID> validateParticipationSelection(Group group, OrdinaryMode mode, List<UUID> selected) {
        var ids = List.copyOf(selected);
        if (mode == null || mode != OrdinaryMode.SELECTED && !ids.isEmpty()
                || ids.stream().distinct().count() != ids.size()
                || ids.stream().anyMatch(id -> group.members().stream().noneMatch(member ->
                        member.actor().kind() == Kind.MAID && member.actor().id().equals(id)))) {
            throw new IllegalArgumentException("Invalid group participation scope");
        }
        return ids;
    }

    private static MinecraftServer requireOrdinaryParticipationPlayer(ServerPlayer player) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || player.hasDisconnected()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            throw new SecurityException("Group participation requires a connected server player");
        }
        return server;
    }

    public static GroupTextSchedulingPayloads.Result textScheduling(ServerPlayer player,
            GroupTextSchedulingPayloads.Request request) {
        var server = player.getServer();
        return textScheduling(store(server), server.getWorldPath(LevelResource.ROOT),
                Actor.player(player.getUUID()), request);
    }

    static GroupTextSchedulingPayloads.Result textScheduling(GroupChatStore store, java.nio.file.Path root,
            Actor actor, GroupTextSchedulingPayloads.Request request) {
        Status status;
        try {
            var group = store.playerGroup(request.group(), actor);
            boolean canEdit = group.members().getFirst().actor().equals(actor);
            if (request.expected() == null && request.next() != null) {
                throw new IllegalArgumentException("Missing expected group text profile");
            }
            if (request.expected() != null) {
                if (!canEdit) throw new SecurityException("Group text scheduling requires the creator");
                GroupChatSchedulingSettings.updateTextOverride(root, request.group(), request.expected(), request.next());
            }
            var snapshot = GroupChatSchedulingSettings.load(root, false).textSnapshot(request.group());
            return new GroupTextSchedulingPayloads.Result(request.id(), request.group(), Status.OK, snapshot, canEdit);
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException conflict) {
            status = Status.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group text scheduling for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new GroupTextSchedulingPayloads.Result(request.id(), request.group(), status, null, false);
    }

    public static GroupAutonomyPayloads.Result autonomy(ServerPlayer player,
            GroupAutonomyPayloads.Request request) {
        var server = player.getServer();
        return autonomy(store(server), server.getWorldPath(LevelResource.ROOT),
                Actor.player(player.getUUID()), request);
    }

    static GroupAutonomyPayloads.Result autonomy(GroupChatStore store, java.nio.file.Path root,
            Actor actor, GroupAutonomyPayloads.Request request) {
        Status status;
        try {
            var group = store.playerGroup(request.group(), actor);
            boolean canEdit = group.members().getFirst().actor().equals(actor);
            if (request.expected() == null && request.next() != null) {
                throw new IllegalArgumentException("Missing expected group autonomy profile");
            }
            boolean createGreeting = store.createGreeting(request.group());
            if (request.expected() != null) {
                if (!canEdit) throw new SecurityException("Group autonomy settings requires the creator");
                GroupChatSchedulingSettings.updateAutonomyOverride(root, request.group(), request.expected(), request.next(), createGreeting);
            }
            var snapshot = GroupChatSchedulingSettings.load(root, false).autonomySnapshot(request.group(), createGreeting);
            return new GroupAutonomyPayloads.Result(request.id(), request.group(), Status.OK, snapshot,
                    canEdit && !snapshot.disabled());
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException conflict) {
            status = Status.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group text scheduling for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new GroupAutonomyPayloads.Result(request.id(), request.group(), status, null, false);
    }

    public static GroupAutonomyPayloads.IdleResult idleQuota(ServerPlayer player,
            GroupAutonomyPayloads.IdleRequest request) {
        var server = player.getServer();
        return idleQuota(store(server), server.getWorldPath(LevelResource.ROOT),
                Actor.player(player.getUUID()), request);
    }

    static GroupAutonomyPayloads.IdleResult idleQuota(GroupChatStore store, java.nio.file.Path root,
            Actor actor, GroupAutonomyPayloads.IdleRequest request) {
        Status status;
        try {
            var group = store.playerGroup(request.group(), actor);
            boolean canEdit = group.members().getFirst().actor().equals(actor);
            if (request.expected() == null && request.next() != null) {
                throw new IllegalArgumentException("Missing expected idle quota snapshot");
            }
            if (request.expected() != null) {
                if (!canEdit) throw new SecurityException("Group idle quota settings requires the creator");
                var expected = request.expected();
                GroupChatSchedulingSettings.updateIdleTextOverride(root, request.group(),
                        new GroupChatSchedulingSettings.IdleTextSnapshot(expected.profile(),
                                GroupChatSchedulingSettings.IdleTextSource.valueOf(expected.source().name()),
                                expected.enabled(), expected.disabled()), request.next());
            }
            var snapshot = GroupChatSchedulingSettings.load(root, false).idleTextSnapshot(request.group());
            return new GroupAutonomyPayloads.IdleResult(request.id(), request.group(), Status.OK,
                    new GroupAutonomyPayloads.IdleSnapshot(snapshot.profile(),
                            GroupAutonomyPayloads.IdleSource.valueOf(snapshot.source().name()),
                            snapshot.enabled(), snapshot.disabled()),
                    canEdit && !snapshot.disabled());
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException conflict) {
            status = Status.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group idle quota settings for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new GroupAutonomyPayloads.IdleResult(request.id(), request.group(), status, null, false);
    }

    public static GroupAutonomyPayloads.HistoryResult history(ServerPlayer player,
            GroupAutonomyPayloads.HistoryRequest request) {
        var server = player.getServer();
        var root = server.getWorldPath(LevelResource.ROOT);
        var actor = Actor.player(player.getUUID());
        Status status;
        try {
            var group = store(server).playerGroup(request.group(), actor);
            boolean creator = group.members().getFirst().actor().equals(actor);
            boolean update = request.expectedVersion() != null;
            if (update != (request.next() != null)) throw new IllegalArgumentException("Incomplete history update");
            if (update && !creator) throw new SecurityException("Group history settings require the creator");
            boolean disabled = GroupChatSchedulingSettings.load(root, false).disabledGroups().contains(request.group());
            var snapshot = update
                    ? GroupChatSchedulingSettings.updateHistory(root, request.group(), request.expectedVersion(), request.next())
                    : GroupChatSchedulingSettings.history(root, request.group());
            return new GroupAutonomyPayloads.HistoryResult(request.id(), request.group(), Status.OK, snapshot,
                    creator && !disabled);
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException stale) {
            status = Status.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group history settings for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new GroupAutonomyPayloads.HistoryResult(request.id(), request.group(), status, null, false);
    }

    public static GroupMediaOutletPayloads.Result mediaOutlets(ServerPlayer player,
            GroupMediaOutletPayloads.Request request) {
        var server = player.getServer();
        var root = server.getWorldPath(LevelResource.ROOT);
        var actor = Actor.player(player.getUUID());
        Status status;
        try {
            var group = store(server).playerGroup(request.group(), actor);
            boolean creator = group.members().getFirst().actor().equals(actor);
            boolean update = request.expectedVersion() != null;
            if (update != (request.next() != null)) throw new IllegalArgumentException("Incomplete media outlet update");
            if (update && !creator) throw new SecurityException("Group media outlet settings require the creator");
            boolean disabled = GroupChatSchedulingSettings.load(root, false).disabledGroups().contains(request.group());
            var snapshot = update
                    ? GroupChatSchedulingSettings.updateMediaOutlets(root, request.group(), request.expectedVersion(), request.next())
                    : GroupChatSchedulingSettings.mediaOutlets(root, request.group());
            return new GroupMediaOutletPayloads.Result(request.id(), request.group(), Status.OK, snapshot,
                    creator && !disabled);
        } catch (SecurityException denied) {
            status = Status.DENIED;
        } catch (IllegalArgumentException invalid) {
            status = Status.INVALID;
        } catch (IllegalStateException stale) {
            status = Status.CONFLICT;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not process group media outlet settings for {}", request.group(), failure);
            status = Status.ERROR;
        }
        return new GroupMediaOutletPayloads.Result(request.id(), request.group(), status, null, false);
    }

    static Response handleRequest(ServerPlayer player, Request p) throws IOException {
        return handleRequest(player, p, false);
    }

    private static Response handleRequest(ServerPlayer player, Request p, boolean createGreeting) throws IOException {
        var server = player.getServer();
        var store = store(server);
        var actor = Actor.player(player.getUUID());
        UUID groupId = p.group();
        switch (p.action()) {
            case LIST -> {
                var groups = store.groups(actor, null, groupId);
                return new Response(p.id(), Status.OK, page(groups), List.of(), List.of(), groups.size() > GroupChat.PAGE_SIZE);
            }
            case CANDIDATES, CONTACTS, INVITE_CANDIDATES -> {
                Group group = groupId == null ? null : store.history(groupId, actor, null, 0).group();
                var available = p.action() == Action.CONTACTS ? contactCandidates(player) : candidates(player, group != null && p.action() != Action.INVITE_CANDIDATES);
                List<Member> members = available.values().stream()
                        .filter(member -> group == null || group.member(member.actor()) == null)
                        .sorted(Comparator.comparing((Member m) -> m.actor().kind())
                                .thenComparing(Member::name, String.CASE_INSENSITIVE_ORDER).thenComparing(m -> m.actor().id()))
                        .toList();
                if (p.cursor() < 0) throw new IllegalArgumentException("Invalid candidate cursor");
                int from = (int) Math.min(p.cursor(), members.size());
                int to = from + Math.min(members.size() - from, GroupChat.PAGE_SIZE);
                return new Response(p.id(), Status.OK, List.of(), members.subList(from, to), List.of(), to < members.size());
            }
            case CREATE, CREATE_FROM_CONTACTS -> {
                var creator = playerMember(player.getUUID(), player.getGameProfile().getName());
                boolean contacts = p.action() == Action.CREATE_FROM_CONTACTS;
                Function<Actor, Member> resolver = contacts ? contactCandidates(player)::get : selectionResolver(player);
                var created = store.create(creator, p.id(), p.text(), p.selected(), resolver, contacts, createGreeting);
                if (createGreeting && created.changed()) GroupChatScheduler.trackCreateGreeting(server, created.group().id());
                if (created.changed()) broadcast(server, created.group(), List.of(), player.getUUID());
                return snapshot(p.id(), created.group(), List.of(), false);
            }
            case NEARBY_OPEN, NEARBY_JOIN, NEARBY_FINISH -> {
                return nearby(player, p, store);
            }
            case ADD_MAIDS, INVITE -> {
                requireGroup(groupId);
                var resolver = selectionResolver(player);
                var updated = p.action() == Action.INVITE
                        ? store.invite(player.getUUID(), groupId, p.selected(), resolver, p.id())
                        : store.addMaids(player.getUUID(), groupId, p.selected(), resolver, p.id());
                if (updated.changed()) GroupVideoService.groupChanged(server, groupId, updated.group());
                if (updated.changed()) broadcast(server, updated.group(), List.of(), player.getUUID());
                return snapshot(p.id(), updated.group(), List.of(), false);
            }
            case HISTORY -> {
                requireGroup(groupId);
                var history = store.history(groupId, actor, null, p.cursor());
                sendOptions(player, groupId, store.options(groupId, actor, history.messages()));
                return snapshot(p.id(), history.group(), history.messages(), history.more());
            }
            case SEND, SEND_MENTIONS, SEND_QUOTE -> {
                requireGroup(groupId);
                var sent = store.send(groupId, actor, null, p.id(), p.text(),
                        p.mentions(), p.quoteId());
                if (sent.appended()) {
                    if (sent.reminderAdded()) GroupReminderService.track(server, groupId);
                    broadcastMessage(server, sent, player.getUUID());
                }
                if (sent.message() != null && GroupSpacePublication.handle(player, sent.group(), sent.message(), p.mentions(), sent.targets(), store)) {
                    return snapshot(p.id(), sent.group(), List.of(sent.message()), false);
                }
                if (sent.appended()) {
                    if (GroupTeamDelegation.handleRole(player, sent.group(), sent.message(), p.mentions(), sent.targets())) {
                        return snapshot(p.id(), sent.group(), List.of(sent.message()), false);
                    }
                    if (GroupTeamDelegation.handle(player, sent.group(), sent.message())) {
                        return snapshot(p.id(), sent.group(), List.of(sent.message()), false);
                    }
                    if (GroupMining.isCommand(p.text())) {
                        GroupMining.handle(player, sent.group(), sent.message().sequence(), p.text());
                    } else if (GroupMining.isDiamondRequest(p.text())) {
                        GroupMining.requestDiamond(player, sent.group(), sent.message().sequence());
                    } else if (GroupPicnic.isCommand(sent.group(), p.text())) {
                        GroupPicnic.handle(player, sent.group(), sent.message().sequence(), p.text());
                    } else if (!GroupTeamDelegation.handleBindings(player, sent.group(), sent.message(), p.mentions(), sent.targets())) {
                        GroupChatScheduler.onPlayerMessage(server, player, sent.group(), sent.message(), sent.replyTargets(), sent.targets());
                    }
                }
                return snapshot(p.id(), sent.group(), sent.message() == null ? List.of() : List.of(sent.message()), false);
            }
            case RENAME, SET_NICKNAME -> {
                requireGroup(groupId);
                var updated = store.updateName(groupId, actor, p.text(), p.action() == Action.RENAME);
                if (updated.changed()) GroupVideoService.groupChanged(server, groupId, updated.group());
                if (updated.changed()) broadcast(server, updated.group(), List.of(), player.getUUID());
                return snapshot(p.id(), updated.group(), List.of(), false);
            }
            case OPTIONS, SET_MUTED, CLEAR_HISTORY -> {
                requireGroup(groupId);
                var group = store.playerGroup(groupId, actor);
                if (p.action() == Action.SET_MUTED) {
                    if (p.cursor() != 0 && p.cursor() != 1) throw new IllegalArgumentException("Invalid mute setting");
                    store.setMuted(groupId, actor, p.cursor() == 1);
                } else if (p.action() == Action.CLEAR_HISTORY) {
                    store.clear(groupId, actor, p.cursor());
                }
                sendOptions(player, groupId, store.options(groupId, actor, List.of()));
                return snapshot(p.id(), group, List.of(), false);
            }
            case LEAVE, KICK -> {
                requireGroup(groupId);
                if (p.action() == Action.KICK && (p.selected().size() != 1 || p.selected().contains(actor))) {
                    throw new IllegalArgumentException("Invalid removal target");
                }
                Actor target = p.action() == Action.LEAVE ? actor : p.selected().getFirst();
                var group = store.remove(groupId, actor, target);
                GroupVideoService.groupChanged(server, groupId, group);
                if (target.kind() == Kind.PLAYER) {
                    var removed = server.getPlayerList().getPlayer(target.id());
                    if (removed != null) sendUpdate(removed, new OptionsUpdate(groupId, 0, 0, false, true, Notice.NONE, List.of()));
                }
                if (group != null) broadcast(server, group, List.of(), player.getUUID());
                return p.action() == Action.LEAVE
                        ? new Response(p.id(), Status.OK, List.of(), List.of(), List.of(), false)
                        : snapshot(p.id(), group, List.of(), false);
            }
            case SCHEDULING, UPDATE_SCHEDULING -> {
                requireGroup(groupId);
                var group = store.playerGroup(groupId, actor);
                var root = server.getWorldPath(LevelResource.ROOT);
                Scheduling settings;
                if (p.action() == Action.UPDATE_SCHEDULING) {
                    if (!group.members().getFirst().actor().equals(actor)) {
                        throw new SecurityException("Group scheduling requires the creator");
                    }
                    if (p.expected() == null || p.scheduling() == null) {
                        throw new IllegalArgumentException("Missing group scheduling settings");
                    }
                    GroupChatSchedulingSettings.update(root, groupId, p.expected(), p.scheduling());
                    settings = p.scheduling();
                } else {
                    settings = GroupChatSchedulingSettings.load(root, false).forGroup(groupId);
                }
                return new Response(p.id(), Status.OK, List.of(group), List.of(), List.of(), false, settings);
            }
        }
        throw new IllegalArgumentException("Unknown group chat action");
    }

    private static Response nearby(ServerPlayer player, Request request, GroupChatStore store) throws IOException {
        NearbyGroupRooms.validateCode(request.text());
        var server = player.getServer();
        var rooms = NEARBY_ROOMS.computeIfAbsent(server, ignored -> new NearbyGroupRooms());
        long now = System.nanoTime();
        UUID playerId = player.getUUID();
        var position = nearbyPosition(player);
        if (position == null) throw new SecurityException("Player unavailable");
        Function<UUID, NearbyGroupRooms.Position> positions =
                id -> nearbyPosition(server.getPlayerList().getPlayer(id));
        if (request.action() == Action.NEARBY_OPEN) {
            if (request.id().equals(LAST_ROOM_OPEN.get(player)) && rooms.owned(playerId, now) == null) {
                throw new IllegalStateException("Nearby room expired");
            }
            rooms.open(playerId, request.id(), request.text(), position, now);
            LAST_ROOM_OPEN.put(player, request.id());
        } else if (request.action() == Action.NEARBY_JOIN) {
            rooms.join(playerId, request.text(), position, now, positions);
        } else {
            var room = rooms.owned(playerId, now);
            if (room == null || !room.code.equals(request.text()) || !room.anchor.near(position, 5)) {
                throw new SecurityException("No eligible room owned by player");
            }
            if (room.created != null) return snapshot(request.id(), room.created, List.of(), false);
            var guests = new LinkedHashMap<Actor, Member>();
            for (UUID id : room.activeGuests(position, positions)) {
                var guest = server.getPlayerList().getPlayer(id);
                guests.put(Actor.player(id), playerMember(id, guest.getGameProfile().getName()));
            }
            if (guests.isEmpty()) throw new IllegalStateException("No active nearby participants");
            var creator = playerMember(playerId, player.getGameProfile().getName());
            var created = store.create(creator, room.request, "", List.copyOf(guests.keySet()), guests::get, true);
            room.created = created.group();
            if (created.changed()) broadcast(server, created.group(), List.of(), playerId);
            return snapshot(request.id(), created.group(), List.of(), false);
        }
        return new Response(request.id(), Status.OK, List.of(), List.of(), List.of(), false);
    }

    private static NearbyGroupRooms.Position nearbyPosition(ServerPlayer player) {
        if (player == null || !player.isAlive() || player.isSpectator()
                || !NetworkRegistry.hasChannel(player.connection, InboxResponse.TYPE.id())) return null;
        return new NearbyGroupRooms.Position(player.level().dimension().location().toString(), player.position());
    }

    private static void requireGroup(UUID id) {
        if (id == null) throw new IllegalArgumentException("Missing group ID");
    }

    private static Function<Actor, Member> selectionResolver(ServerPlayer player) {
        var resolved = new EnumMap<Kind, Map<Actor, Member>>(Kind.class);
        return actor -> resolved.computeIfAbsent(actor.kind(),
                kind -> kind == Kind.PLAYER ? playerCandidates(player) : maidCandidates(player)).get(actor);
    }

    private static Map<Actor, Member> candidates(ServerPlayer player, boolean onlyMaids) {
        if (onlyMaids) return maidCandidates(player);
        var candidates = playerCandidates(player);
        candidates.putAll(maidCandidates(player));
        return candidates;
    }

    private static Map<Actor, Member> playerCandidates(ServerPlayer player) {
        var result = playerContacts(player);
        for (ServerPlayer peer : player.getServer().getPlayerList().getPlayers()) {
            if (!peer.getUUID().equals(player.getUUID())) {
                result.put(Actor.player(peer.getUUID()), playerMember(peer.getUUID(), peer.getGameProfile().getName()));
            }
        }
        return result;
    }

    private static Map<Actor, Member> contactCandidates(ServerPlayer player) {
        var result = playerContacts(player);
        result.putAll(maidCandidates(player));
        return result;
    }

    private static Map<Actor, Member> playerContacts(ServerPlayer player) {
        var result = new LinkedHashMap<Actor, Member>();
        var server = player.getServer();
        PlayerContactBook.get(server).list(new PlayerIdentity(player.getUUID())).forEach((peer, name) -> {
            if (name != null && !name.isBlank()) result.put(Actor.player(peer.uuid()), playerMember(peer.uuid(), name));
        });
        result.remove(Actor.player(player.getUUID()));
        return result;
    }

    private static Map<Actor, Member> maidCandidates(ServerPlayer player) {
        return MaidModPresence.isLoaded() ? MaidGroupChatMembers.owned(player) : Map.of();
    }

    private static Member playerMember(UUID id, String name) {
        return new Member(Actor.player(id), name.substring(0, Math.min(name.length(), GroupChat.MAX_NAME)), null);
    }

    private static <T> List<T> page(List<T> items) {
        return items.subList(0, Math.min(GroupChat.PAGE_SIZE, items.size()));
    }

    static GroupChatStore store(MinecraftServer server) {
        return new GroupChatStore(server.getWorldPath(LevelResource.ROOT), server);
    }

    static Message sendPrivateShare(MinecraftServer server, Entity maid, UUID group, UUID request, String text,
                                    GroupPrivateSharing.Permission permission) throws IOException {
        Member member = authenticatedMaid(server, maid);
        var sent = store(server).send(group, member.actor(), member.owner(), request, text, List.of(), null, permission);
        if (sent.appended()) broadcastMessage(server, sent, null);
        return sent.message();
    }

    private static Response snapshot(UUID request, Group group, List<Message> messages, boolean more) {
        return new Response(request, Status.OK, List.of(group), List.of(), messages, more);
    }

    private static Response failure(Request request, Status status) {
        return new Response(request.id(), status, List.of(), List.of(), List.of(), false);
    }

    private static void broadcast(MinecraftServer server, Group group, List<Message> messages, UUID except) {
        var packet = snapshot(null, group, messages, false);
        for (Member member : group.members()) {
            if (member.actor().kind() != Kind.PLAYER || member.actor().id().equals(except)) continue;
            var target = server.getPlayerList().getPlayer(member.actor().id());
            if (target != null) send(target, packet);
        }
    }

    private static void broadcastMessage(MinecraftServer server, GroupChatStore.Sent sent, UUID except) {
        broadcastMessages(server, sent, List.of(sent.message()), except);
    }

    private static void broadcastMessages(MinecraftServer server, GroupChatStore.Sent sent, List<Message> messages, UUID except) {
        var group = sent.group();
        for (Member member : group.members()) {
            Actor actor = member.actor();
            if (actor.kind() != Kind.PLAYER || actor.id().equals(except)) continue;
            var player = server.getPlayerList().getPlayer(actor.id());
            if (player == null) continue;
            Notice notice = GroupChatStore.notice(sent.muted().contains(actor.id()), actor, sent.targets());
            long cleared = sent.cleared().getOrDefault(actor.id(), 0L);
            var visible = messages.stream().map(message -> message.visibleAfter(cleared)).toList();
            send(player, snapshot(null, group, visible, false));
            if (notice != Notice.NONE) {
                sendUpdate(player, new OptionsUpdate(group.id(), 0, 0, false, false, notice, List.of()));
            }
        }
    }

    static void recordCall(MinecraftServer server, UUID group, UUID call, UUID host, long elapsedSeconds) throws IOException {
        var sent = store(server).recordCall(group, call, host, elapsedSeconds);
        if (sent != null) broadcast(server, sent.group(), List.of(sent.message()), null);
    }

    static void broadcastItem(MinecraftServer server, GroupChatStore.Sent sent) {
        broadcastAttachment(server, sent);
    }

    static void broadcastAttachment(MinecraftServer server, GroupChatStore.Sent sent) {
        UUID sender = sent.message().sender().id();
        broadcastMessage(server, sent, sender);
        var player = server.getPlayerList().getPlayer(sender);
        if (player != null && sent.group().member(sent.message().sender()) != null) {
            send(player, snapshot(null, sent.group(), List.of(sent.message()), false));
        }
    }

    private static void sendOptions(ServerPlayer player, UUID group, GroupChatStore.Options options) {
        sendUpdate(player, new OptionsUpdate(group, options.cleared(), options.latest(), options.muted(), false,
                Notice.NONE, options.former()));
    }

    private static void sendUpdate(ServerPlayer player, OptionsUpdate update) {
        if (available(player) && NetworkRegistry.hasChannel(player.connection, OptionsUpdate.TYPE.id())) {
            PacketDistributor.sendToPlayer(player, update);
        }
    }

    private static boolean available(ServerPlayer player) {
        return NetworkRegistry.hasChannel(player.connection, Response.TYPE.id());
    }

    private static void send(ServerPlayer player, Response response) {
        if (!available(player)) return;
        if (!response.messages().isEmpty()) {
            response = new Response(response.request(), response.status(), response.groups(), response.candidates(),
                    response.messages().stream().map(message -> messageFor(player, message)).toList(),
                    response.more(), response.scheduling());
        }
        PacketDistributor.sendToPlayer(player, response);
    }

    private static Message messageFor(ServerPlayer player, Message message) {
        if (message == null) return null;
        if (message.type() == MessageType.SPACE_POST) return GroupSpaceForwardService.project(player, message);
        boolean maidMedia = GroupMediaService.supportsMaidMedia(player);
        if (message.quote() != null && ((!maidMedia && message.type().media())
                || !NetworkRegistry.hasChannel(player.connection,
                        com.huhutalk.network.ConversationArchivePayloads.Result.TYPE.id()))) {
            message = message.visibleAfter(Long.MAX_VALUE);
        }
        boolean supported = switch (message.type()) {
            case TEXT, SPACE_POST -> true;
            case CALL_RECORD -> NetworkRegistry.hasChannel(player.connection,
                    com.huhutalk.network.GroupVideoPayloads.Progress.TYPE.id());
            case ITEM -> GroupItemService.supported(player);
            case STICKER, IMAGE -> GroupMediaService.supported(player);
            case VOICE -> GroupMediaService.supported(player) && (message.sender().kind() == Kind.PLAYER || maidMedia);
        };
        return supported ? message : GroupChatPayloads.legacyMessage(message);
    }
}
