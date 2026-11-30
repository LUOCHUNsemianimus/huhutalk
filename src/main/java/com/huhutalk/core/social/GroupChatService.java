package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.GroupChatPayloads;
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
import java.util.UUID;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;

/** Group transport and the trusted server-side maid entry points. All calls run on the server thread. */
public final class GroupChatService {
    private static final Map<ServerPlayer, EnumMap<Action, Long>> LAST_REQUEST = new WeakHashMap<>();
    private static final Map<ServerPlayer, Long> LAST_READ = new WeakHashMap<>();
    private static final Map<MinecraftServer, NearbyGroupRooms> NEARBY_ROOMS = new WeakHashMap<>();
    private static final Map<ServerPlayer, UUID> LAST_ROOM_OPEN = new WeakHashMap<>();

    private GroupChatService() {}

    public record History(Group group, List<Message> messages, boolean more) {}

    /** Paged memberships for a live maid with its current owner matching the persisted authorization. */
    public static List<Group> maidGroups(MinecraftServer server, Entity maid, UUID after) throws IOException {
        var member = authenticatedMaid(server, maid);
        return page(store(server).groups(member.actor(), member.owner(), after));
    }

    /** Use before=0 for latest history, or the oldest received sequence for an older page. */
    public static History maidHistory(MinecraftServer server, Entity maid, UUID group, long before) throws IOException {
        var member = authenticatedMaid(server, maid);
        var page = store(server).history(group, member.actor(), member.owner(), before);
        return new History(page.group(), page.messages(), page.more());
    }

    /** Reuse requestId for retries of the same maid, group and text. No player payload calls this entry point. */
    public static Message sendAsMaid(MinecraftServer server, Entity maid, UUID group, UUID requestId, String text)
            throws IOException {
        var member = authenticatedMaid(server, maid);
        var sent = store(server).send(group, member.actor(), member.owner(), requestId, text);
        if (sent.appended()) {
            if (sent.reminderAdded()) GroupReminderService.track(server, group);
            broadcastMessage(server, sent, null);
        }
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
            response = handleRequest(player, request);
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

    static Response handleRequest(ServerPlayer player, Request p) throws IOException {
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
                var created = store.create(creator, p.id(), p.text(), p.selected(), resolver, contacts);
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
                        ? store.invite(player.getUUID(), groupId, p.selected(), resolver)
                        : store.addMaids(player.getUUID(), groupId, p.selected(), resolver);
                if (updated.changed()) broadcast(server, updated.group(), List.of(), player.getUUID());
                return snapshot(p.id(), updated.group(), List.of(), false);
            }
            case HISTORY -> {
                requireGroup(groupId);
                var history = store.history(groupId, actor, null, p.cursor());
                sendOptions(player, groupId, store.options(groupId, actor, history.messages()));
                return snapshot(p.id(), history.group(), history.messages(), history.more());
            }
            case SEND, SEND_MENTIONS -> {
                requireGroup(groupId);
                var sent = store.send(groupId, actor, null, p.id(), p.text(),
                        p.action() == Action.SEND_MENTIONS ? p.mentions() : List.of());
                if (sent.appended()) {
                    if (sent.reminderAdded()) GroupReminderService.track(server, groupId);
                    broadcastMessage(server, sent, player.getUUID());
                    if (GroupPicnic.isCommand(sent.group(), p.text())) {
                        GroupPicnic.handle(player, sent.group(), sent.message().sequence(), p.text());
                    } else {
                        GroupChatScheduler.onPlayerMessage(server, sent.group(), sent.message(), sent.targets());
                    }
                }
                return snapshot(p.id(), sent.group(), sent.message() == null ? List.of() : List.of(sent.message()), false);
            }
            case RENAME, SET_NICKNAME -> {
                requireGroup(groupId);
                var updated = store.updateName(groupId, actor, p.text(), p.action() == Action.RENAME);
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
        return new GroupChatStore(server.getWorldPath(LevelResource.ROOT));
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
        var group = sent.group();
        var response = snapshot(null, group, List.of(sent.message()), false);
        for (Member member : group.members()) {
            Actor actor = member.actor();
            if (actor.kind() != Kind.PLAYER || actor.id().equals(except)) continue;
            var player = server.getPlayerList().getPlayer(actor.id());
            if (player == null) continue;
            Notice notice = GroupChatStore.notice(sent.muted().contains(actor.id()), actor, sent.targets());
            send(player, response);
            if (notice != Notice.NONE) {
                sendUpdate(player, new OptionsUpdate(group.id(), 0, 0, false, false, notice, List.of()));
            }
        }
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
        boolean supported = switch (message.type()) {
            case TEXT -> true;
            case ITEM -> GroupItemService.supported(player);
            case STICKER, IMAGE, VOICE -> GroupMediaService.supported(player);
        };
        return supported ? message : GroupChatPayloads.legacyMessage(message);
    }
}
