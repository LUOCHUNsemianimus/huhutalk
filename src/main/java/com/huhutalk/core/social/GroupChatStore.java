package com.huhutalk.core.social;

import com.huhutalk.common.chat.ChatReplyUnits;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Row;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.voice.VoiceAudioInfo;

import com.huhutalk.core.social.GroupDialogueCycle.Event;
import com.huhutalk.core.social.GroupDialogueCycle.Snapshot;
import com.huhutalk.core.social.GroupDialogueCycle.State;
import com.huhutalk.core.social.GroupItemEscrow.Stage;
import com.huhutalk.core.social.GroupHistorySummaryStore.Content;
import com.huhutalk.core.social.GroupHistorySummaryStore.PublicPlayer;
import com.huhutalk.core.social.GroupHistorySummaryStore.Recipient;
import com.huhutalk.core.social.GroupHistorySummaryStore.View;
import com.huhutalk.network.GroupChatPayloads.Summary;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.huhutalk.network.GroupMediaOutletPayloads;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.EnumMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.server.MinecraftServer;

/** Server-thread-only store with one atomically replaced document per group. */
final class GroupChatStore {
    private static final Gson JSON = new Gson();
    private static final int MEMORY_LOOKBACK = 128;
    private static final int MEMORY_LIMIT = 8;
    private final Path root;
    private final Path worldRoot;
    private final MinecraftServer server;
    private final GroupHistorySummaryStore summaries;

    GroupChatStore(Path worldRoot) {
        this(worldRoot, null);
    }

    GroupChatStore(Path worldRoot, MinecraftServer server) {
        this.worldRoot = worldRoot;
        root = worldRoot.resolve("huhutalk_group_chat");
        this.server = server;
        summaries = new GroupHistorySummaryStore(root, JSON);
    }

    Updated create(Member creator, UUID request, String name, List<Actor> selected,
                 Function<Actor, Member> authorize) throws IOException {
        return create(creator, request, name, selected, authorize, false);
    }

    Updated create(Member creator, UUID request, String name, List<Actor> selected,
                   Function<Actor, Member> authorize, boolean autoName) throws IOException {
        return create(creator, request, name, selected, authorize, autoName, false);
    }

    Updated create(Member creator, UUID request, String name, List<Actor> selected,
                   Function<Actor, Member> authorize, boolean autoName, boolean createGreeting) throws IOException {
        boolean automatic = autoName && name.isBlank();
        if (!automatic) GroupChat.requireText(name, GroupChat.MAX_NAME);
        if (creator.actor().kind() != Kind.PLAYER || selected.isEmpty()
                || selected.size() >= GroupChat.MAX_MEMBERS || selected.contains(creator.actor())
                || new HashSet<>(selected).size() != selected.size()) {
            throw new IllegalArgumentException("Invalid group selection");
        }
        UUID id = creationId(creator.actor().id(), request);
        Document existing = load(id);
        if (existing != null) {
            if (!creator.actor().id().equals(existing.creator)
                    || existing.createGreeting != createGreeting
                    || (!automatic && !existing.creationName.equals(name))
                    || !Set.copyOf(existing.initial).equals(Set.copyOf(selected))) {
                throw new IllegalStateException("Conflicting group creation request");
            }
            if (existing.closed || existing.group.member(creator.actor()) == null) throw new SecurityException("Group unavailable");
            return new Updated(existing.group, false);
        }
        List<Member> members = new ArrayList<>();
        members.add(creator);
        for (Actor actor : selected) members.add(authorize(actor, creator.actor().id(), authorize));
        if (automatic) {
            name = members.stream().map(Member::name).collect(java.util.stream.Collectors.joining(", "));
            if (name.length() > GroupChat.MAX_NAME) {
                int end = GroupChat.MAX_NAME - 1;
                if (Character.isHighSurrogate(name.charAt(end - 1))) end--;
                name = name.substring(0, end) + "…";
            }
        }
        Group group = new Group(id, name, members);
        var newcomers = members.stream().filter(member -> member.actor().kind() == Kind.MAID).toList();
        var waves = createGreeting && !newcomers.isEmpty()
                ? List.of(new GroupGreetingWave(id, creator.actor().id(), request, 0, newcomers, List.of(creator), false, true))
                : List.<GroupGreetingWave>of();
        write(new Document(1, group, List.copyOf(selected), List.of(), Map.of(), List.of(),
                creator.actor().id(), List.of(), Map.of(), Set.of(), false, Map.of(), name, null, null, null, waves, createGreeting, Map.of()));
        return new Updated(group, true);
    }

    /** Re-adding the same authorized maid leaves membership unchanged. */
    Updated addMaids(UUID player, UUID id, List<Actor> selected, Function<Actor, Member> authorize) throws IOException {
        return addMaids(player, id, selected, authorize, null);
    }

    Updated addMaids(UUID player, UUID id, List<Actor> selected, Function<Actor, Member> authorize, UUID request)
            throws IOException {
        if (selected.stream().anyMatch(actor -> actor.kind() != Kind.MAID)) {
            throw new IllegalArgumentException("Invalid maid selection");
        }
        return invite(player, id, selected, authorize, request);
    }

    Updated invite(UUID player, UUID id, List<Actor> selected, Function<Actor, Member> authorize) throws IOException {
        return invite(player, id, selected, authorize, null);
    }

    Updated invite(UUID player, UUID id, List<Actor> selected, Function<Actor, Member> authorize, UUID request)
            throws IOException {
        Document document = require(id, Actor.player(player), null);
        if (selected.isEmpty() || selected.size() >= GroupChat.MAX_MEMBERS
                || new HashSet<>(selected).size() != selected.size()) {
            throw new IllegalArgumentException("Invalid member selection");
        }
        List<Member> members = new ArrayList<>(document.group.members());
        for (Actor actor : selected) {
            Member current = document.group.member(actor);
            if (current == null) members.add(authorize(actor, player, authorize));
            else if (actor.kind() == Kind.MAID && !player.equals(current.owner())) {
                throw new SecurityException("Maid owned by another member");
            }
        }
        if (members.size() == document.group.members().size()) return new Updated(document.group, false);
        Group group = new Group(id, document.group.name(), members);
        if (request != null && document.greetingWaves.stream()
                .anyMatch(wave -> !wave.creationOrigin()
                        && wave.initiator().equals(player) && wave.request().equals(request))) {
            return new Updated(document.group, false);
        }
        Document updated = document.membership(group, document.former, document.muted, false);
        if (request != null && greetingEnabled(document)) {
            var newcomers = members.subList(document.group.members().size(), members.size()).stream()
                    .filter(member -> member.actor().kind() == Kind.MAID)
                    .toList();
            if (!newcomers.isEmpty()) {
                var waves = new ArrayList<>(updated.greetingWaves);
                waves.add(new GroupGreetingWave(id, player, request, document.entries.size(),
                        newcomers, document.group.members(), false));
                updated = updated.withGreetings(waves);
            }
        }
        write(updated);
        return new Updated(group, true);
    }

    private boolean greetingEnabled(Document document) {
        try {
            return GroupChatSchedulingSettings.load(worldRoot, false)
                    .autonomySnapshot(document.group.id(), document.createGreeting).profile().greeting();
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Group greeting settings unavailable for {}", document.group.id(), failure);
            return false;
        }
    }

    List<GroupGreetingWave> pendingGreetings(UUID group, Predicate<Member> currentlyAuthorized) throws IOException {
        Document document = load(group);
        if (document == null || document.closed || document.greetingWaves.isEmpty() || !greetingEnabled(document)) {
            return List.of();
        }
        return document.greetingWaves.stream()
                .filter(wave -> !document.cycleEvents.contains(wave.id())
                        && !wave.invalidated() && wave.matches(document.group))
                .filter(wave -> wave.scope().map(member -> document.group.member(member.actor()))
                        .allMatch(currentlyAuthorized))
                .toList();
    }

    Group remove(UUID id, Actor player, Actor target) throws IOException {
        Document document = require(id, player, null);
        boolean leaving = player.equals(target);
        if (!leaving && !isOwner(document.group, player)) {
            throw new SecurityException("Removing members requires the group owner");
        }
        if (document.group.member(target) == null) throw new SecurityException("Member unavailable");

        List<Member> members = new ArrayList<>();
        Map<Actor, Member> former = new java.util.LinkedHashMap<>();
        document.former.forEach(member -> former.put(member.actor(), member));
        for (Member member : document.group.members()) {
            if (member.actor().equals(target) || (target.kind() == Kind.PLAYER && target.id().equals(member.owner()))) {
                former.put(member.actor(), member);
            } else {
                members.add(member);
            }
        }
        Member nextOwner = members.stream().filter(member -> member.actor().kind() == Kind.PLAYER).findFirst().orElse(null);
        var muted = new HashSet<>(document.muted);
        if (target.kind() == Kind.PLAYER) muted.remove(target.id());
        if (nextOwner == null) {
            write(document.membership(document.group, List.copyOf(former.values()), muted, true));
            return null;
        }
        members.remove(nextOwner);
        members.addFirst(nextOwner);
        Group group = new Group(id, document.group.name(), members);
        write(document.membership(group, List.copyOf(former.values()), muted, false));
        return group;
    }

    void setMuted(UUID id, Actor player, boolean value) throws IOException {
        Document document = require(id, player, null);
        var muted = new HashSet<>(document.muted);
        if (value ? muted.add(player.id()) : muted.remove(player.id())) {
            write(document.membership(document.group, document.former, muted, false));
        }
    }

    Updated updateName(UUID id, Actor player, String name, boolean renameGroup) throws IOException {
        if (player.kind() != Kind.PLAYER) throw new SecurityException("Player required");
        var document = require(id, player, null);
        var group = document.group;
        if (renameGroup && !isOwner(group, player)) {
            throw new SecurityException("Renaming requires the group owner");
        }
        name = name.strip();
        GroupChat.requireText(name, GroupChat.MAX_NAME);
        if (name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid group name or nickname");
        }
        var members = new ArrayList<>(group.members());
        if (!renameGroup) {
            var current = group.member(player);
            members.set(members.indexOf(current), new Member(player, name, current.owner()));
        }
        var updated = new Group(id, renameGroup ? name : group.name(), members);
        if (updated.equals(group)) return new Updated(group, false);
        write(document.membership(updated, document.former, document.muted, false));
        return new Updated(updated, true);
    }

    void clear(UUID id, Actor player, long through) throws IOException {
        Document document = require(id, player, null);
        if (through < 0 || through > document.entries.size()) throw new IllegalArgumentException("Invalid clear cursor");
        if (through <= document.cleared.getOrDefault(player.id(), 0L)) return;
        var cleared = new HashMap<>(document.cleared);
        cleared.put(player.id(), through);
        var read = new HashMap<>(document.readThrough);
        read.merge(player.id(), through, Math::max);
        var pending = document.reminders.stream().filter(source -> !source.recipient().equals(player.id()) || source.sequence() > through).toList();
        write(new Document(1, document.group, document.initial, document.entries, read, pending, document.creator,
                document.former, cleared, document.muted, false, document.items, document.creationName,
                document.maidJoinedAfter, document.cycle, document.cycleEvents, document.greetingWaves, document.createGreeting, document.outletTempo));
    }

    Options options(UUID id, Actor player, List<Message> messages) throws IOException {
        var document = require(id, player, null);
        var actors = messages.stream().map(Message::sender)
                .filter(actor -> document.group.member(actor) == null).collect(java.util.stream.Collectors.toSet());
        var former = document.former.stream().filter(member -> actors.contains(member.actor())).toList();
        return new Options(document.cleared.getOrDefault(player.id(), 0L), document.entries.size(),
                document.muted.contains(player.id()), former);
    }

    static Notice notice(boolean muted, Actor recipient, Set<Actor> targets) {
        if (targets.contains(recipient)) return Notice.MENTION;
        return muted ? Notice.NONE : Notice.NORMAL;
    }

    private static Member authorize(Actor actor, UUID player, Function<Actor, Member> resolve) {
        Member member = resolve.apply(actor);
        if (member == null || !actor.equals(member.actor())
                || (actor.kind() == Kind.MAID && !player.equals(member.owner()))) {
            throw new SecurityException("Member unavailable");
        }
        return member;
    }

    List<Group> groups(Actor actor, UUID owner, UUID after) throws IOException {
        return memberships(actor, owner, after).stream().map(Document::group).toList();
    }

    List<Summary> inbox(Actor actor, UUID after) throws IOException {
        List<Summary> summaries = new ArrayList<>();
        for (Document document : memberships(actor, null, after)) {
            long cleared = document.cleared.getOrDefault(actor.id(), 0L);
            Message latest = null;
            for (int i = document.entries.size() - 1; i >= cleared; i--) {
                var entry = document.entries.get(i);
                if (visible(document, actor, entry)) {
                    latest = entry.message;
                    break;
                }
            }
            long activity = latest == null ? Files.getLastModifiedTime(file(document.group.id())).toMillis()
                    : latest.timestampMillis();
            int read = Math.toIntExact(document.readThrough.getOrDefault(actor.id(), 0L));
            int unread = 0;
            for (int i = read; i < document.entries.size(); i++) {
                var entry = document.entries.get(i);
                if (!entry.message.sender().equals(actor) && visible(document, actor, entry)) unread++;
            }
            summaries.add(new Summary(document.group, latest, activity, unread));
        }
        return summaries;
    }

    private List<Document> memberships(Actor actor, UUID owner, UUID after) throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        List<Document> result = new ArrayList<>();
        try (var files = Files.list(root)) {
            var ids = files.map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".json")).sorted().iterator();
            while (ids.hasNext() && result.size() < GroupChat.PAGE_SIZE + 1) {
                String file = ids.next();
                UUID id = UUID.fromString(file.substring(0, file.length() - 5));
                if (after != null && id.toString().compareTo(after.toString()) <= 0) continue;
                Document document = load(id);
                if (document != null && !document.closed && allowed(document.group, actor, owner)) result.add(document);
            }
        }
        return List.copyOf(result);
    }

    Page history(UUID id, Actor actor, UUID owner, long before) throws IOException {
        Document document = require(id, actor, owner);
        if (before < 0) throw new IllegalArgumentException("Invalid group cursor");
        int end = before == 0 ? document.entries.size() : (int) Math.min(before - 1, document.entries.size());
        int floor = visibilityFloor(document, actor, owner);
        if (end <= floor) return new Page(document.group, List.of(), false);
        var messages = new ArrayList<Message>();
        for (int index = end - 1; index >= floor; index--) {
            var entry = document.entries.get(index);
            if (!visible(document, actor, entry)) continue;
            if (messages.size() == GroupChat.PAGE_SIZE) {
                return new Page(document.group, List.copyOf(messages.reversed()), true);
            }
            messages.add(entry.message.visibleAfter(floor));
        }
        return new Page(document.group, List.copyOf(messages.reversed()), false);
    }

    // Resolve all trace rows against the same membership and visibility snapshot.
    java.util.Map<Long,String> traceTexts(UUID id, Actor player,
            List<com.huhutalk.network.GroupTracePayloads.Row> rows) throws IOException {
        var doc = require(id,player,null);
        long floor = visibilityFloor(doc,player,null);
        var found = new java.util.HashMap<Long,String>();
        for (var row : rows) {
            long seq = row.sequence();
            if (seq <= floor || seq <= 0 || seq > doc.entries.size()) continue;
            var entry = doc.entries.get(Math.toIntExact(seq-1));
            var msg = entry.message;
            if (msg.type() == MessageType.TEXT && msg.sender().equals(player) && msg.sequence() == seq
                    && msg.timestampMillis() == row.time() && visible(doc,player,entry)) found.put(seq,msg.text());
        }
        return found;
    }

    boolean canSeeMessage(UUID group, Actor actor, UUID owner, long sequence) throws IOException {
        var document = require(group, actor, owner);
        return sequence > visibilityFloor(document, actor, owner) && sequence <= document.entries.size()
                && visible(document, actor, document.entries.get(Math.toIntExact(sequence - 1)));
    }

    record HistoryLine(Actor sender, String author, long sequence, long timestampMillis, MessageType type,
                       String text, ConversationArchive.Quote quote, Actor quoteSender, String attachmentFact) {
        HistoryLine(Actor sender, String author, long sequence, long timestampMillis, MessageType type,
                    String text, ConversationArchive.Quote quote, Actor quoteSender) {
            this(sender, author, sequence, timestampMillis, type, text, quote, quoteSender, null);
        }

        HistoryLine(Actor sender, String author, long sequence, long timestampMillis, MessageType type,
                    String text, ConversationArchive.Quote quote) {
            this(sender, author, sequence, timestampMillis, type, text, quote, null);
        }
    }

    // The scheduler has already intersected these rows with the required audiences.
    List<HistoryLine> identityRows(UUID group, List<Message> visible) throws IOException {
        var document = load(group);
        var bySequence = new HashMap<Long, Message>();
        for (var row : visible) bySequence.put(row.sequence(), row);
        return visible.stream().map(row -> {
            var reference = row.quote();
            var source = reference == null ? null : bySequence.get(reference.sequence());
            if (source != null && !archiveId(group, source.sequence()).equals(reference.id())) source = null;
            return new HistoryLine(row.sender(), author(document, row), row.sequence(), row.timestampMillis(),
                    row.type(), row.text(), source == null ? null : ConversationArchive.Quote.from(archiveRow(document, source)),
                    source == null ? null : source.sender(), attachmentFact(document, row));
        }).toList();
    }

    record AuthorizedHistory(long committedThrough, List<HistoryLine> messages) {
        AuthorizedHistory {
            messages = List.copyOf(messages);
        }
    }

    AuthorizedHistory authorizedHistory(UUID group, Member initiator, List<Member> audience,
                                        long afterExclusive, long throughInclusive) throws IOException {
        if (afterExclusive < 0 || throughInclusive < afterExclusive) {
            throw new IllegalArgumentException("Invalid group history range");
        }
        var history = historyView(group, initiator, audience);
        return historyRange(history, afterExclusive, throughInclusive);
    }

    AuthorizedHistory publicAuthorizedHistory(UUID group, Member maid, Predicate<UUID> online)
            throws IOException {
        return historyRange(publicHistoryView(group, maid, online), 0, Long.MAX_VALUE);
    }

    record HistorySearchPage(List<HistoryLine> messages, boolean more) {
        HistorySearchPage { messages = List.copyOf(messages); }
    }

    /** An immutable, authorized snapshot, ordered newest first. Offset counts visible matches only. */
    static final class HistorySearch {
        private final List<HistoryLine> matches;

        private HistorySearch(List<HistoryLine> matches) { this.matches = List.copyOf(matches); }

        HistorySearchPage page(int offset, int limit) {
            if (offset < 0 || limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid search page");
            int start = Math.min(offset, matches.size());
            int end = (int) Math.min((long) start + limit, matches.size());
            return new HistorySearchPage(matches.subList(start, end), end < matches.size());
        }
    }

    HistorySearch searchHistory(UUID group, Member initiator, List<Member> audience, String text, Actor sender,
                                long afterExclusive, long throughInclusive) throws IOException {
        return searchHistory(historyView(group, initiator, audience), text, sender, afterExclusive, throughInclusive);
    }

    HistorySearch searchPublicHistory(UUID group, Member maid, Predicate<UUID> online, String text, Actor sender,
                                      long afterExclusive, long throughInclusive) throws IOException {
        return searchHistory(publicHistoryView(group, maid, online), text, sender, afterExclusive, throughInclusive);
    }

    private HistorySearch searchHistory(HistoryView view, String text, Actor sender,
                                        long afterExclusive, long throughInclusive) {
        if (afterExclusive < 0 || throughInclusive < afterExclusive) {
            throw new IllegalArgumentException("Invalid group history range");
        }
        String needle = text == null ? "" : text.toLowerCase(Locale.ROOT);
        var snapshot = historyRange(view, afterExclusive, throughInclusive);
        var matches = snapshot.messages().stream()
                .filter(line -> sender == null || sender.equals(line.sender()))
                .filter(line -> needle.isEmpty() || line.text().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        return new HistorySearch(matches.reversed());
    }

    private HistoryView publicHistoryView(UUID group, Member maid, Predicate<UUID> online) throws IOException {
        var history = historyView(group, maid, List.of(maid));
        var document = history.document();
        var players = document.group.members().stream().map(Member::actor)
                .filter(actor -> actor.kind() == Kind.PLAYER).map(Actor::id).sorted()
                .map(id -> new PublicPlayer(id, online.test(id), document.cleared.getOrDefault(id, 0L)))
                .toList();
        return new HistoryView(document, new View(group, history.view().audience(), players));
    }

    private static int publicPlayerFloor(Document document) {
        return Math.toIntExact(document.group.members().stream().map(Member::actor)
                .filter(actor -> actor.kind() == Kind.PLAYER)
                .mapToLong(actor -> document.cleared.getOrDefault(actor.id(), 0L)).max().orElse(0));
    }

    private record HistoryView(Document document, View view) {
        boolean visibleAuthor(Actor actor) {
            return view.publicPlayers() == null || actor.kind() != Kind.PLAYER
                    || view.publicPlayers().stream().anyMatch(player -> player.online() && player.id().equals(actor.id()));
        }
    }

    private HistoryView historyView(UUID group, Member initiator, List<Member> audience) throws IOException {
        if (initiator.actor().kind() != Kind.MAID || !audience.contains(initiator)) {
            throw new SecurityException("Group history requires the maid initiator");
        }
        var document = require(group, initiator.actor(), initiator.owner());
        var recipients = new ArrayList<Recipient>();
        for (var member : audience) {
            if (member.actor().kind() != Kind.MAID || !allowed(document.group, member.actor(), member.owner())) {
                throw new SecurityException("Group history audience unavailable");
            }
            var current = document.group.member(member.actor());
            recipients.add(new Recipient(current.actor().id(), current.owner(),
                    document.maidJoinedAfter.get(current.actor().id()),
                    document.cleared.getOrDefault(current.owner(), 0L)));
        }
        return new HistoryView(document, new View(group, recipients.stream().distinct()
                .sorted(Comparator.comparing(Recipient::maid)).toList(), null));
    }

    private AuthorizedHistory historyRange(HistoryView history, long afterExclusive, long throughInclusive) {
        var document = history.document();
        int floor = Math.toIntExact(history.view().floor());
        int committedThrough = document.entries.size();
        int end = (int) Math.min(throughInclusive, committedThrough);
        var messages = new ArrayList<HistoryLine>();
        for (long index = Math.max(floor, afterExclusive); index < end; index++) {
            var entry = document.entries.get(Math.toIntExact(index));
            // The model audience consists of maids. Private shares are player-only.
            if (entry.privatePermission != null || entry.message.type() == MessageType.CALL_RECORD
                    || !history.visibleAuthor(entry.message.sender())) continue;
            var message = entry.message;
            var quote = message.quote();
            Actor quoteSender = null;
            if (quote != null) {
                var source = publicQuoteSource(document, floor, quote.id(), quote.sequence());
                quote = source == null || !history.visibleAuthor(source.sender())
                        ? null : ConversationArchive.Quote.from(archiveRow(document, source));
                if (quote != null) quoteSender = source.sender();
            }
            messages.add(new HistoryLine(message.sender(), author(document, message), message.sequence(),
                    message.timestampMillis(), message.type(), message.text(), quote, quoteSender, attachmentFact(document, message)));
        }
        return new AuthorizedHistory(committedThrough, messages);
    }

    static final class SummaryPreparation {
        private final View view;
        private final GroupHistorySummaryStore.Summary stored;
        private final GroupHistorySummaryStore.Summary previous;
        private final long after;
        private final long through;
        private final String digest;
        private final List<HistoryLine> messages;

        private SummaryPreparation(View view, GroupHistorySummaryStore.Summary stored,
                                   GroupHistorySummaryStore.Summary previous, long after,
                                   long through, String digest, List<HistoryLine> messages) {
            this.view = view;
            this.stored = stored;
            this.previous = previous;
            this.after = after;
            this.through = through;
            this.digest = digest;
            this.messages = messages;
        }

        Optional<GroupHistorySummaryStore.Summary> previous() { return Optional.ofNullable(previous); }
        long afterExclusive() { return after; }
        long throughInclusive() { return through; }
        List<HistoryLine> messages() { return messages; }
    }

    Optional<GroupHistorySummaryStore.Summary> readSummary(UUID group, Member initiator,
                                                          List<Member> audience) throws IOException {
        return readSummary(historyView(group, initiator, audience));
    }

    Optional<GroupHistorySummaryStore.Summary> readPublicSummary(UUID group, Member maid, Predicate<UUID> online)
            throws IOException {
        return readSummary(publicHistoryView(group, maid, online));
    }

    private Optional<GroupHistorySummaryStore.Summary> readSummary(HistoryView history) throws IOException {
        var stored = summaries.read(history.view());
        return summaryMatches(history, stored) ? Optional.of(stored) : Optional.empty();
    }

    Optional<SummaryPreparation> prepareSummary(UUID group, Member initiator, List<Member> audience,
                                               long through) throws IOException {
        return prepareSummary(historyView(group, initiator, audience), through);
    }

    Optional<SummaryPreparation> preparePublicSummary(UUID group, Member maid, Predicate<UUID> online, long through)
            throws IOException {
        return prepareSummary(publicHistoryView(group, maid, online), through);
    }

    private Optional<SummaryPreparation> prepareSummary(HistoryView history, long through) throws IOException {
        var stored = summaries.read(history.view());
        var previous = summaryMatches(history, stored) ? stored : null;
        long after = previous == null ? history.view().floor() : previous.through();
        long watermark = stored == null ? after : stored.through();
        if (through < 0 || through > history.document().entries.size()) {
            throw new IllegalArgumentException("Invalid group summary range");
        }
        if (through <= watermark) return Optional.empty();
        var prefix = historyRange(history, history.view().floor(), through).messages();
        var messages = prefix.stream().filter(line -> line.sequence() > after).toList();
        if (messages.isEmpty()) return Optional.empty();
        return Optional.of(new SummaryPreparation(history.view(), stored, previous, after, through,
                summaries.historyDigest(prefix), messages));
    }

    GroupHistorySummaryStore.Summary commitSummary(UUID group, Member initiator, List<Member> audience,
                                                   SummaryPreparation prepared, Content content) throws IOException {
        return commitSummary(historyView(group, initiator, audience), prepared, content);
    }

    GroupHistorySummaryStore.Summary commitPublicSummary(UUID group, Member maid, Predicate<UUID> online,
                                                         SummaryPreparation prepared, Content content)
            throws IOException {
        return commitSummary(publicHistoryView(group, maid, online), prepared, content);
    }

    private GroupHistorySummaryStore.Summary commitSummary(HistoryView history, SummaryPreparation prepared,
                                                          Content content) throws IOException {
        if (!history.view().equals(prepared.view)) throw new SecurityException("Group summary view changed");
        var stored = summaries.read(history.view());
        if (!Objects.equals(stored, prepared.stored) || prepared.through > history.document().entries.size()
                || prepared.previous != null && !summaryMatches(history, stored)) {
            throw new IllegalStateException("Group summary preparation expired");
        }
        var prefix = historyRange(history, history.view().floor(), prepared.through).messages();
        if (!summaries.historyDigest(prefix).equals(prepared.digest)) {
            throw new IllegalStateException("Group summary input changed");
        }
        var summary = new GroupHistorySummaryStore.Summary(UUID.randomUUID(), history.view(),
                prepared.through, prepared.digest, content);
        summaries.write(summary);
        return summary;
    }

    private boolean summaryMatches(HistoryView history, GroupHistorySummaryStore.Summary summary) {
        return summary != null && summary.through() <= history.document().entries.size()
                && summaries.historyDigest(historyRange(history, history.view().floor(), summary.through()).messages())
                        .equals(summary.historyDigest());
    }

    private boolean visible(Document document, Actor actor, Entry entry) throws IOException {
        return entry.privatePermission == null || actor.kind() == Kind.PLAYER && server != null
                && GroupPrivateSharing.allows(server, document.group, document.group.members(), entry.privatePermission);
    }

    private static int visibilityFloor(Document document, Actor actor, UUID owner) {
        if (actor.kind() == Kind.PLAYER) return Math.toIntExact(document.cleared.getOrDefault(actor.id(), 0L));
        return Math.max(document.maidJoinedAfter.get(actor.id()),
                Math.toIntExact(document.cleared.getOrDefault(owner, 0L)));
    }

    List<MaidMemory> sharedTextHistory(UUID group, List<Member> audience) throws IOException {
        var document = require(group, audience.getFirst().actor(), audience.getFirst().owner());
        int floor = 0;
        for (var member : audience) {
            if (!member.equals(document.group.member(member.actor()))) return List.of();
            floor = Math.max(floor, visibilityFloor(document, member.actor(), member.owner()));
        }
        int end = document.entries.size();
        int start = Math.max(floor, end - MEMORY_LOOKBACK);
        return document.entries.subList(start, end).reversed().stream()
                .filter(entry -> entry.privatePermission == null && entry.message.type() == MessageType.TEXT)
                .map(entry -> memory(document, entry.message))
                .limit(MEMORY_LIMIT).toList().reversed();
    }

    record MaidMemory(String id, long sequence, UUID speakerId, String author, long timestampMillis, String text) {}

    List<MaidMemory> maidMemories(UUID id, Actor maid, UUID owner, long before, String topic) throws IOException {
        if (maid.kind() != Kind.MAID || before < 0) throw new IllegalArgumentException("Invalid maid memory query");
        var document = require(id, maid, owner);
        int latest = document.entries.size();
        int end = before == 0 ? latest : (int) Math.min(before - 1, latest);
        int start = Math.max(visibilityFloor(document, maid, owner), latest - MEMORY_LOOKBACK);
        if (end <= start) return List.of();
        return document.entries.subList(start, end).stream().filter(entry -> entry.privatePermission == null).map(Entry::message)
                .filter(message -> message.sender().kind() == Kind.MAID && !message.sender().equals(maid)
                        && message.type() == MessageType.TEXT)
                .sorted(java.util.Comparator
                        .comparingInt((Message message) -> GroupChatSelection.topicOverlap(topic, message.text()))
                        .thenComparingLong(Message::sequence).reversed())
                .limit(MEMORY_LIMIT)
                .map(message -> memory(document, message))
                .toList();
    }

    private static MaidMemory memory(Document document, Message message) {
        return new MaidMemory(archiveId(document.group.id(), message.sequence()), message.sequence(),
                message.sender().id(), author(document, message), message.timestampMillis(), message.text());
    }

    record Timeline(Group group, ConversationArchive.Window<Message> window, List<Member> former) {}

    Timeline timeline(UUID id, Actor actor, ConversationArchive.Direction direction, long sequence, String target)
            throws IOException {
        var document = require(id, actor, null);
        long floor = document.cleared.getOrDefault(actor.id(), 0L);
        var entries = visibleEntries(document, actor, Math.toIntExact(floor));
        var window = ConversationArchive.window(entries, direction, sequence,
                entry -> entry.message.sequence(), entry -> true,
                entry -> archiveId(id, entry.message.sequence()).equals(target),
                entry -> entry.message.visibleAfter(floor));
        var actors = window.rows().stream().map(Message::sender).collect(java.util.stream.Collectors.toSet());
        return new Timeline(document.group, window, document.former.stream()
                .filter(member -> actors.contains(member.actor())).toList());
    }

    List<Row> archive(UUID id, Actor player) throws IOException {
        var document = require(id, player, null);
        int floor = Math.toIntExact(document.cleared.getOrDefault(player.id(), 0L));
        return visibleEntries(document, player, floor).stream()
                .map(entry -> archiveRow(document, entry.message)).toList();
    }

    private List<Entry> visibleEntries(Document document, Actor actor, int floor) throws IOException {
        var entries = new ArrayList<Entry>();
        for (var entry : document.entries.subList(floor, document.entries.size())) {
            if (visible(document, actor, entry)) entries.add(entry);
        }
        return entries;
    }

    String maidReplyQuote(UUID group, Actor maid, UUID owner, Message trigger) throws IOException {
        var document = require(group, maid, owner);
        if (trigger == null || trigger.type() != MessageType.TEXT
                || trigger.sequence() <= visibilityFloor(document, maid, owner)) return null;
        return archiveId(group, trigger.sequence());
    }

    static String archiveId(UUID group, long sequence) {
        return group + ":" + sequence;
    }

    private static String author(Document document, Message message) {
        Member author = document.group.member(message.sender());
        if (author == null) {
            author = document.former.stream().filter(member -> member.actor().equals(message.sender()))
                    .findFirst().orElse(null);
        }
        return author == null ? message.sender().id().toString() : author.name();
    }

    private static Row archiveRow(Document document, Message message) {
        return new Row(archiveId(document.group.id(), message.sequence()), message.sequence(),
                author(document, message), GroupChat.archiveText(message));
    }

    Row maidQuote(UUID id, Actor maid, UUID owner, ConversationArchive.Quote reference) throws IOException {
        var document = require(id, maid, owner);
        int floor = visibilityFloor(document, maid, owner);
        if (reference.sequence() <= floor) return null;
        return archiveRow(document, quoteSource(document, floor, reference.id()));
    }

    private static Message quoteSource(Document document, int floor, String id) {
        ConversationArchive.requireId(id);
        String prefix = document.group.id() + ":";
        if (!id.startsWith(prefix)) throw new SecurityException("Quote belongs to another group");
        long sequence = Long.parseLong(id.substring(prefix.length()));
        var source = publicQuoteSource(document, floor, id, sequence);
        if (source == null) throw new SecurityException("Group quote unavailable");
        return source;
    }

    private static Message publicQuoteSource(Document document, int floor, String id, long sequence) {
        if (sequence <= floor || sequence > document.entries.size()
                || !id.equals(archiveId(document.group.id(), sequence))) return null;
        var source = document.entries.get(Math.toIntExact(sequence) - 1);
        return source.privatePermission == null ? source.message : null;
    }

    PriorExchange priorExchange(UUID id, Message trigger) throws IOException {
        Document document = require(id, trigger.sender(), null);
        int end = document.entries.size();
        long cleared = document.cleared.getOrDefault(trigger.sender().id(), 0L);
        if (trigger.sequence() != end || end - cleared < 3) return null;
        var prompt = document.entries.get(end - 3);
        var reply = document.entries.get(end - 2);
        if (prompt.privatePermission != null || reply.privatePermission != null) return null;
        return new PriorExchange(prompt.message, prompt.mentions, reply.message, speechRequest(reply));
    }

    Group group(UUID id) throws IOException {
        Document document = load(id);
        return document == null || document.closed ? null : document.group;
    }

    Message latestMessage(UUID id) throws IOException {
        Document document = load(id);
        return document == null || document.closed || document.entries.isEmpty() ? null : document.entries.getLast().message;
    }

    Group playerGroup(UUID id, Actor player) throws IOException {
        return require(id, player, null).group;
    }

    record Media(Message message, byte[] bytes) {}

    Media readMedia(UUID group, Actor actor, long sequence, UUID attachment) throws IOException {
        var document = require(group, actor, null);
        if (sequence <= document.cleared.getOrDefault(actor.id(), 0L) || sequence > document.entries.size()) {
            throw new SecurityException("Group media unavailable");
        }
        var message = document.entries.get(Math.toIntExact(sequence) - 1).message;
        if (!message.type().media() || !message.attachment().equals(attachment)) {
            throw new SecurityException("Group media unavailable");
        }
        return new Media(message, mediaBytes(mediaPath(group, attachment)));
    }

    private static java.util.stream.Stream<Message> directorStickerSources(Document document, Actor maid, UUID owner) {
        int floor = Math.max(publicPlayerFloor(document), visibilityFloor(document, maid, owner));
        return document.entries.subList(floor, document.entries.size()).reversed().stream()
                .filter(entry -> entry.privatePermission == null && entry.message.type() == MessageType.STICKER)
                .map(Entry::message);
    }

    Map<UUID, String> directorStickers(UUID group, Actor maid, UUID owner) throws IOException {
        var result = new java.util.LinkedHashMap<UUID, String>();
        for (var message : directorStickerSources(require(group, maid, owner), maid, owner).limit(8).toList()) {
            result.put(message.attachment(), message.text());
        }
        return result;
    }

    Message maidImageSource(UUID group, Actor maid, UUID owner, String messageId) throws IOException {
        var document = require(group, maid, owner);
        var source = quoteSource(document, visibilityFloor(document, maid, owner), messageId);
        return source.type() == MessageType.IMAGE ? source : null;
    }

    byte[] readMaidImage(UUID group, Actor maid, UUID owner, String messageId) throws IOException {
        var source = maidImageSource(group, maid, owner, messageId);
        if (source == null) throw new SecurityException("Group image unavailable");
        return mediaBytes(mediaPath(group, source.attachment()));
    }

    Sent sendMedia(UUID group, Actor actor, UUID request, MessageType type, String caption, byte[] bytes)
            throws IOException {
        return sendMedia(group, actor, null, request, type, caption, bytes, null);
    }

    Sent sendMedia(UUID group, Actor actor, UUID owner, UUID request, MessageType type, String caption,
                   byte[] bytes, String quoteId) throws IOException {
        var document = require(group, actor, owner);
        var source = quoteId == null ? null : quoteSource(document, visibilityFloor(document, actor, owner), quoteId);
        var quote = source == null ? null : ConversationArchive.Quote.from(archiveRow(document, source));
        UUID attachment = GroupItemEscrow.id(group, actor, request);
        if (!type.media() || document.items.containsKey(attachment)) {
            throw new IllegalArgumentException("Invalid group media request");
        }
        var asset = mediaPath(group, attachment);
        for (var entry : document.entries) {
            var prior = entry.message;
            if (!entry.request.equals(request) || !prior.sender().equals(actor)) continue;
            if (prior.type() != type || !prior.text().equals(caption) || !Objects.equals(quoteId, prior.quote() == null ? null : prior.quote().id())
                    || !Arrays.equals(mediaBytes(asset), bytes)) {
                throw new IllegalStateException("Conflicting group media request");
            }
            boolean cleared = prior.sequence() <= document.cleared.getOrDefault(actor.id(), 0L);
            return new Sent(document.group, cleared ? null : prior, false, false, Set.of(), document.muted);
        }
        var message = new Message(document.entries.size() + 1L, actor, caption, System.currentTimeMillis(),
                type, attachment, quote);
        PlayerImageMessageProtocol.requireSize(bytes.length);
        if (type == MessageType.VOICE) {
            if (actor.kind() == Kind.MAID) VoiceAudioInfo.parse(bytes);
            else VoiceAudioInfo.parseWav(bytes);
        } else ArchiveAssetStore.validatePngBytes(bytes);
        var entries = new ArrayList<>(document.entries);
        entries.add(new Entry(request, message, List.of()));
        writeWithMedia(document.history(entries, document.readThrough, document.reminders), asset, bytes);
        return new Sent(document.group, message, true, false, Set.of(), document.muted,
                document.cleared, source == null ? null : source.sender());
    }

    private void writeWithMedia(Document updated, Path asset, byte[] bytes) throws IOException {
        writeWithMedia(updated, Map.of(asset, bytes));
    }

    private void writeWithMedia(Document updated, Map<Path, byte[]> assets) throws IOException {
        List<Path> written = new ArrayList<>(assets.size());
        try {
            for (var asset : assets.entrySet()) {
                writeMedia(asset.getKey(), asset.getValue());
                written.add(asset.getKey());
            }
            write(updated);
        } catch (IOException failure) {
            for (var asset : written) {
                try {
                    Files.deleteIfExists(asset);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    Group requireAvatarManager(UUID id, Actor player) throws IOException {
        var group = playerGroup(id, player);
        if (player.kind() != Kind.PLAYER || !isOwner(group, player)) {
            throw new SecurityException("Changing the avatar requires the group owner");
        }
        return group;
    }

    Group saveAvatar(UUID id, Actor player, byte[] bytes) throws IOException {
        var group = requireAvatarManager(id, player);
        PlayerImageMessageProtocol.requireSize(bytes.length);
        ArchiveAssetStore.validatePngBytes(bytes);
        writeMedia(avatarPath(id), bytes);
        return group;
    }

    byte[] readAvatar(UUID id, Actor player) throws IOException {
        playerGroup(id, player);
        try {
            return mediaBytes(avatarPath(id));
        } catch (java.nio.file.NoSuchFileException absent) {
            return null;
        }
    }

    private Path avatarPath(UUID id) {
        return root.resolve("media").resolve(id.toString()).resolve("avatar.png");
    }

    private static void writeMedia(Path asset, byte[] bytes) throws IOException {
        Files.createDirectories(asset.getParent());
        Path temp = Files.createTempFile(asset.getParent(), ".media-", ".tmp");
        try {
            Files.write(temp, bytes);
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temp, asset, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void saveImageDescription(UUID group, Message message, String description) throws IOException {
        var document = require(group, message.sender(), null);
        if (message.type() != MessageType.IMAGE || message.sequence() <= visibilityFloor(document, message.sender(), null)
                || message.sequence() > document.entries.size()
                || !document.entries.get(Math.toIntExact(message.sequence() - 1)).message.equals(message)) {
            throw new SecurityException("Image is no longer visible");
        }
        String cleaned = description.strip();
        int length = cleaned.codePointCount(0, cleaned.length());
        if (length > 600) cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, 600));
        writeMedia(imageDescriptionPath(group, message.attachment()), cleaned.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private Path imageDescriptionPath(UUID group, UUID attachment) {
        return mediaPath(group, attachment).resolveSibling(attachment + ".description");
    }

    private String attachmentFact(Document document, Message message) {
        if (message.type() == MessageType.ITEM) {
            var item = document.items.get(message.attachment());
            if (item == null) return null;
            String contents = item.stacks().stream().map(stack -> stack.count() + " × " + stack.itemId())
                    .collect(java.util.stream.Collectors.joining(", "));
            if (!item.split()) return "Items offered to the group: " + contents + ". Status: " + itemState(item);
            return "Item transfer: " + contents + ". "
                    + itemShares(document, item).stream().map(share -> share.targets().getFirst().name()
                            + " (" + share.targets().getFirst().actor().id() + "): " + itemState(share) + " "
                            + share.stacks().stream().map(stack -> stack.count() + " × " + stack.itemId())
                                    .collect(java.util.stream.Collectors.joining(", ")))
                            .collect(java.util.stream.Collectors.joining("; "));
        }
        if (message.type() != MessageType.IMAGE) return null;
        var path = imageDescriptionPath(document.group.id(), message.attachment());
        try (var stream = Files.newInputStream(path)) {
            return "Visual description: " + new String(stream.readNBytes(2400), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.nio.file.NoSuchFileException missing) {
            return null;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not read group image description {}", message.attachment(), failure);
            return null;
        }
    }

    private static String itemState(GroupItemEscrow item) {
        return switch (item.stage()) {
            case CLAIMED -> "delivered";
            case RETURNED -> "returned to sender";
            case RETURN, RETURNING -> "being returned to sender";
            default -> "delivery not confirmed";
        };
    }

    private Path mediaPath(UUID group, UUID attachment) {
        return root.resolve("media").resolve(group.toString()).resolve(attachment.toString());
    }

    private static byte[] mediaBytes(Path asset) throws IOException {
        try (var stream = Files.newInputStream(asset)) {
            byte[] bytes = stream.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1);
            PlayerImageMessageProtocol.requireSize(bytes.length);
            return bytes;
        }
    }

    record ItemView(Group group, GroupItemEscrow item) {}

    ItemView item(UUID group, Actor actor, UUID id) throws IOException {
        var document = require(group, actor, null);
        var item = document.items.get(id);
        if (item == null || item.stage() == Stage.PREPARED) throw new SecurityException("Group item unavailable");
        return new ItemView(document.group, item);
    }

    List<GroupItemEscrow> itemShares(UUID group, GroupItemEscrow parent) throws IOException {
        return itemShares(load(group), parent);
    }

    private static List<GroupItemEscrow> itemShares(Document document, GroupItemEscrow parent) {
        return parent.targets().stream().map(target -> document.items.get(GroupItemEscrow.id(document.group.id(),
                parent.sender(), GroupItemEscrow.shareRequest(parent.id(), target.actor()))))
                .filter(Objects::nonNull).toList();
    }

    GroupItemEscrow outgoing(UUID group, Actor sender, UUID request, String text,
                             List<Integer> slots, List<Actor> targets) throws IOException {
        var document = require(group, sender, null);
        var prior = document.items.get(GroupItemEscrow.id(group, sender, request));
        if (prior != null && (!prior.text().equals(text) || !prior.slots().equals(slots)
                || !prior.targets().stream().map(Member::actor).toList().equals(targets))) {
            throw new IllegalStateException("Conflicting group item retry");
        }
        return prior;
    }

    GroupItemEscrow prepareItem(UUID group, Actor sender, UUID request, String text, List<Integer> slots,
                                List<Actor> targets, List<PlayerItemMessage.Stack> stacks, long gameTime)
            throws IOException {
        return prepareItem(group, sender, request, text, slots, targets, stacks, gameTime, false);
    }

    GroupItemEscrow prepareItem(UUID group, Actor sender, UUID request, String text, List<Integer> slots,
                                List<Actor> targets, List<PlayerItemMessage.Stack> stacks, long gameTime,
                                boolean split) throws IOException {
        var document = require(group, sender, null);
        UUID id = GroupItemEscrow.id(group, sender, request);
        if (document.items.containsKey(id) || document.entries.stream().anyMatch(entry ->
                entry.request.equals(request) && entry.message.sender().equals(sender))) {
            throw new IllegalStateException("Conflicting group message request");
        }
        if (text.length() > GroupChat.MAX_TEXT || new HashSet<>(targets).size() != targets.size()) {
            throw new IllegalArgumentException("Invalid group item request");
        }
        var selected = new ArrayList<Member>();
        for (Actor target : targets) {
            var member = document.group.member(target);
            if (member == null) throw new SecurityException("Group item target unavailable");
            selected.add(member);
        }
        var item = new GroupItemEscrow(id, request, sender, Math.addExact(gameTime, GroupItemEscrow.LIFETIME),
                text, slots, selected, stacks, Stage.PREPARED, null, null, split);
        if (split) {
            if (selected.isEmpty() || selected.stream().anyMatch(member -> member.actor().kind() != Kind.MAID)) {
                throw new IllegalArgumentException("Split transfers require designated maids");
            }
            item.shares(group);
        }
        replaceItem(document, id, item, document.entries);
        return item;
    }

    Sent finishItemSend(UUID group, GroupItemEscrow item, boolean debited) throws IOException {
        var document = requireItemState(group, item);
        if (item.stage() != Stage.PREPARED) throw new IllegalStateException("Group item debit is resolved");
        if (!debited) {
            replaceItem(document, item.id(), null, document.entries);
            return null;
        }
        var message = new Message(document.entries.size() + 1L, item.sender(), item.text(),
                System.currentTimeMillis(), MessageType.ITEM, item.id());
        var entries = new ArrayList<>(document.entries);
        entries.add(new Entry(item.request(), message, List.of()));
        if (item.split()) {
            var items = new HashMap<>(document.items);
            for (var share : item.shares(group)) {
                if (items.putIfAbsent(share.id(), share) != null) {
                    throw new IllegalStateException("Conflicting group item share");
                }
            }
            items.put(item.id(), item.advance(Stage.CLAIMED, null));
            write(document.escrow(items, entries));
        } else {
            replaceItem(document, item.id(), item.advance(Stage.OPEN, null), entries);
        }
        var targets = new HashSet<Actor>();
        for (Member target : item.targets()) {
            if (!item.eligible(document.group, target)) continue;
            targets.add(target.actor().kind() == Kind.PLAYER ? target.actor() : Actor.player(target.owner()));
        }
        targets.remove(item.sender());
        return document.closed ? null : new Sent(document.group, message, true, false, targets, document.muted);
    }

    GroupItemEscrow expireItem(UUID group, GroupItemEscrow item, long gameTime) throws IOException {
        if (item.stage() != Stage.OPEN || !item.expired(gameTime)) return item;
        return changeItem(group, item, Stage.RETURN, null);
    }

    GroupItemEscrow reserveItem(UUID group, GroupItemEscrow item, GroupItemEscrow.Delivery delivery,
                                long gameTime) throws IOException {
        var document = requireItemState(group, item);
        var member = delivery.recipient();
        Stage next;
        if (item.stage() == Stage.OPEN && !item.expired(gameTime)) {
            if (document.closed || !item.eligible(document.group, member)) {
                throw new SecurityException("Group item pickup unavailable");
            }
            next = Stage.CLAIMING;
        } else if (item.stage() == Stage.RETURN && item.sender().equals(member.actor())) {
            next = Stage.RETURNING;
        } else {
            throw new IllegalStateException("Group item is unavailable");
        }
        var reserved = item.advance(next, delivery);
        replaceItem(document, item.id(), reserved, document.entries);
        return reserved;
    }

    GroupItemEscrow finishItemDelivery(UUID group, GroupItemEscrow item, boolean credited, long gameTime)
            throws IOException {
        Stage next = switch (item.stage()) {
            case CLAIMING -> credited ? Stage.CLAIMED : item.expired(gameTime) ? Stage.RETURN : Stage.OPEN;
            case RETURNING -> credited ? Stage.RETURNED : Stage.RETURN;
            default -> throw new IllegalStateException("Group item has no reserved recipient");
        };
        return changeItem(group, item, next, null);
    }

    private static UUID creationId(UUID creator, UUID request) {
        return UUID.nameUUIDFromBytes(("huhutalk:group:" + creator + ":" + request)
                .getBytes(StandardCharsets.UTF_8));
    }

    boolean createGreeting(UUID group) throws IOException {
        var document = load(group);
        return document != null && document.createGreeting;
    }

    Set<UUID> createGreetingGroups() throws IOException {
        if (Files.notExists(root)) return Set.of();
        var groups = new HashSet<UUID>();
        try (var files = Files.list(root)) {
            for (var path : files.filter(file -> file.getFileName().toString().endsWith(".json")).toList()) {
                String name = path.getFileName().toString();
                try {
                    UUID id = UUID.fromString(name.substring(0, name.length() - 5));
                    var document = load(id);
                    if (document != null && !document.closed && document.createGreeting) groups.add(id);
                } catch (IOException | IllegalArgumentException failure) {
                    com.huhutalk.HuhuTalk.LOGGER.warn("Could not read group greeting recovery state in {}", name, failure);
                }
            }
        }
        return groups;
    }

    Set<UUID> activeItemGroups() throws IOException {
        if (Files.notExists(root)) return Set.of();
        var groups = new HashSet<UUID>();
        try (var files = Files.list(root)) {
            for (var path : files.filter(file -> file.getFileName().toString().endsWith(".json")).toList()) {
                String name = path.getFileName().toString();
                try {
                    UUID id = UUID.fromString(name.substring(0, name.length() - 5));
                    if (!activeItems(id).isEmpty()) groups.add(id);
                } catch (IOException | IllegalArgumentException failure) {
                    com.huhutalk.HuhuTalk.LOGGER.warn("Could not read group item recovery state in {}", name, failure);
                }
            }
        }
        return groups;
    }

    List<GroupItemEscrow> activeItems(UUID group) throws IOException {
        var document = load(group);
        return document == null ? List.of() : document.items.values().stream().filter(GroupItemEscrow::active).toList();
    }

    private GroupItemEscrow changeItem(UUID group, GroupItemEscrow current, Stage stage,
                                       GroupItemEscrow.Delivery delivery) throws IOException {
        var document = requireItemState(group, current);
        var updated = current.advance(stage, delivery);
        replaceItem(document, current.id(), updated, document.entries);
        return updated;
    }

    private Document requireItemState(UUID group, GroupItemEscrow item) throws IOException {
        var document = load(group);
        if (document == null || !item.equals(document.items.get(item.id()))) {
            throw new IllegalStateException("Group item escrow state changed");
        }
        return document;
    }

    private void replaceItem(Document document, UUID id, GroupItemEscrow item, List<Entry> entries)
            throws IOException {
        var items = new HashMap<>(document.items);
        if (item == null) items.remove(id);
        else items.put(id, item);
        write(document.escrow(items, entries));
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text) throws IOException {
        return send(id, actor, owner, request, text, List.of());
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions) throws IOException {
        return send(id, actor, owner, request, text, mentions, null);
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions, String quoteId)
            throws IOException {
        return send(id, actor, owner, request, text, mentions, quoteId, null);
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions, String quoteId,
              GroupPrivateSharing.Permission privatePermission) throws IOException {
        return send(id, actor, owner, request, text, mentions, quoteId, privatePermission, null);
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions, String quoteId,
              GroupPrivateSharing.Permission privatePermission, Snapshot replyCycle) throws IOException {
        return send(id, actor, owner, request, text, mentions, quoteId, privatePermission, replyCycle, false);
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions, String quoteId,
              GroupPrivateSharing.Permission privatePermission, Snapshot replyCycle, boolean waitForPlayer)
            throws IOException {
        return send(id, actor, owner, request, text, mentions, quoteId, privatePermission, replyCycle, waitForPlayer, null);
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions, String quoteId,
              GroupPrivateSharing.Permission privatePermission, Snapshot replyCycle, boolean waitForPlayer,
              Message directorQuote) throws IOException {
        return send(id, actor, owner, request, text, mentions, quoteId, privatePermission, replyCycle,
                waitForPlayer, directorQuote, null);
    }

    Sent send(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions, String quoteId,
              GroupPrivateSharing.Permission privatePermission, Snapshot replyCycle, boolean waitForPlayer,
              Message directorQuote, UUID stickerId) throws IOException {
        return sendReply(id, actor, owner, request, text, mentions, quoteId, privatePermission, replyCycle,
                waitForPlayer, directorQuote, stickerId, List.of()).last();
    }

    ReplyBatch sendReply(UUID id, Actor actor, UUID owner, UUID request, String text, List<Mention> mentions,
                         String quoteId, GroupPrivateSharing.Permission privatePermission, Snapshot replyCycle,
                         boolean waitForPlayer, Message directorQuote, UUID stickerId,
                         List<ChatReplyUnits.Unit> units) throws IOException {
        Document document = require(id, actor, owner);
        byte[] sticker = null;
        if (stickerId != null && actor.kind() == Kind.MAID && replyCycle != null && replyCycle.cycle() != null
                && replyCycle.cycle().quota() != null && replyCycle.cycle().quota().unbounded()
                && !waitForPlayer && privatePermission == null && mentions.isEmpty()) {
            var candidate = directorStickerSources(document, actor, owner)
                    .filter(message -> message.attachment().equals(stickerId)).findFirst().orElse(null);
            if (candidate != null) {
                try {
                    var bytes = mediaBytes(mediaPath(id, candidate.attachment()));
                    ArchiveAssetStore.validatePngBytes(bytes);
                    sticker = bytes;
                } catch (java.nio.file.NoSuchFileException | IllegalArgumentException | ArchiveException unavailable) {
                    // The authorized asset is unavailable. Use the actor's separately supplied text.
                }
            }
        }
        var type = sticker == null ? MessageType.TEXT : MessageType.STICKER;
        var attachment = sticker == null ? null : GroupItemEscrow.id(id, actor, request);
        if (sticker != null) text = "";
        if (privatePermission != null && (server == null || !actor.equals(Actor.maid(privatePermission.maid()))
                || !privatePermission.owner().equals(owner) || quoteId != null
                || !GroupPrivateSharing.allows(server, document.group, document.group.members(), privatePermission))) {
            throw new SecurityException("Private group share permission changed");
        }
        Objects.requireNonNull(request);
        if (sticker == null && units.isEmpty()) GroupChat.requireText(text, GroupChat.MAX_TEXT);
        mentions = List.copyOf(mentions);
        var source = quoteId == null ? null : quoteSource(document, visibilityFloor(document, actor, owner), quoteId);
        if (replyCycle != null && replyCycle.cycle() != null && replyCycle.cycle().quota() != null
                && (!id.equals(replyCycle.group()) || !actor.equals(replyCycle.cycle().replyActor())
                    || !request.equals(replyCycle.cycle().activeRequest()))) {
            throw new SecurityException("Group dialogue reply binding mismatch");
        }
        String committedQuote = directorQuote == null ? quoteId : archiveId(id, directorQuote.sequence());
        for (Entry entry : document.entries) {
            if (entry.request.equals(request) && entry.message.sender().equals(actor)) {
                if (!units.isEmpty() && request.equals(entry.message.replyTurn())) {
                    var last = document.entries.stream().map(Entry::message)
                            .filter(message -> request.equals(message.replyTurn()) && actor.equals(message.sender()))
                            .reduce((first, second) -> second).orElseThrow();
                    return new ReplyBatch(new Sent(document.group, last, false, false, Set.of(), document.muted), List.of());
                }
                if (entry.message.type() != type || !entry.message.text().equals(text)
                        || sticker != null && !Arrays.equals(sticker, mediaBytes(mediaPath(id, attachment)))
                        || !entry.mentions.equals(mentions)
                        || !Objects.equals(privatePermission, entry.privatePermission)
                        || !Objects.equals(committedQuote, entry.message.quote() == null ? null : entry.message.quote().id())) {
                    throw new IllegalStateException("Conflicting group message request");
                }
                boolean cleared = actor.kind() == Kind.PLAYER
                        && entry.message.sequence() <= document.cleared.getOrDefault(actor.id(), 0L);
                return new ReplyBatch(new Sent(document.group, cleared ? null : entry.message, false, false,
                        cleared ? Set.of() : entry.mentions.stream().map(Mention::target)
                                .filter(target -> document.group.member(target) != null).collect(java.util.stream.Collectors.toSet()), document.muted), List.of());
            }
        }
        if (document.items.containsKey(GroupItemEscrow.id(id, actor, request))) {
            throw new IllegalStateException("Conflicting group item request");
        }
        if (replyCycle != null) {
            compareDialogue(id, replyCycle);
            var cycle = document.cycle;
            if (cycle == null || cycle.state() != State.CONTINUING || cycle.paymentOperation() == null
                    || !cycle.activeRequest().equals(request) || !actor.equals(cycle.replyActor())
                    || ((cycle.joined() || cycle.idleText() || cycle.idleOpening() && cycle.triggerSequence() == 0) ? source != null
                        : source == null || source.sequence() != cycle.triggerSequence())
                    || cycle.highProfile() && publicQuoteSource(document, visibilityFloor(document, actor, owner),
                        quoteId, cycle.triggerSequence()) == null
                    || cycle.joined() && greetingWave(document, cycle.trigger().id()) == null
                    || privatePermission != null) {
                throw new SecurityException("Group dialogue reply no longer authorized");
            }
        }
        if (directorQuote != null) {
            if (replyCycle == null || replyCycle.cycle().quota() == null || !replyCycle.cycle().quota().unbounded()
                    || !directorQuote.equals(publicQuoteSource(document, visibilityFloor(document, actor, owner),
                            committedQuote, directorQuote.sequence()))) {
                throw new SecurityException("Director reply relationship no longer visible");
            }
            source = quoteSource(document, visibilityFloor(document, actor, owner), committedQuote);
        }
        Set<Actor> targets = validateMentions(document.group, actor, text, mentions);
        var quote = source == null ? null : ConversationArchive.Quote.from(archiveRow(document, source));
        boolean structured = !units.isEmpty();
        List<GroupReplyPart> parts = new ArrayList<>();
        if (structured) {
            if (actor.kind() != Kind.MAID || privatePermission != null || !mentions.isEmpty()) {
                throw new SecurityException("Ordered group reply is not public");
            }
            for (var unit : units) {
                if (unit.isText()) {
                    GroupChat.requireText(unit.value(), GroupChat.MAX_TEXT);
                    parts.add(new GroupReplyPart(unit.value(), null));
                } else {
                    byte[] bytes = readReplySticker(id, document, actor, owner, unit.value());
                    if (bytes != null) parts.add(new GroupReplyPart("", bytes));
                }
            }
            if (parts.isEmpty()) throw new IllegalArgumentException("Group reply has no available message");
        } else {
            parts.add(new GroupReplyPart(text, sticker));
        }

        long timestamp = System.currentTimeMillis();
        ArrayList<Entry> entries = new ArrayList<>(document.entries);
        List<Message> messages = new ArrayList<>(parts.size());
        Map<Path, byte[]> assets = new LinkedHashMap<>();
        List<GroupReminderSource> pending = new ArrayList<>(document.reminders);
        boolean addedReminder = false;
        for (int index = 0; index < parts.size(); index++) {
            var part = parts.get(index);
            UUID rowRequest = index == 0 ? request : UUID.nameUUIDFromBytes(
                    (request + ":reply-unit:" + index).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            UUID rowAsset = part.sticker() == null ? null : GroupItemEscrow.id(id, actor, rowRequest);
            var rowType = rowAsset == null ? MessageType.TEXT : MessageType.STICKER;
            Message message = new Message(entries.size() + 1L, actor, part.text(), timestamp, rowType, rowAsset,
                    index == 0 ? quote : null, structured ? request : null);
            var rowMentions = index == 0 ? mentions : List.<Mention>of();
            entries.add(new Entry(rowRequest, message, rowMentions, privatePermission));
            messages.add(message);
            if (rowAsset != null) assets.put(mediaPath(id, rowAsset), part.sticker());
            pending.removeIf(reminder -> reminder.expired(timestamp)
                    || privatePermission == null && reminder.resolvedBy(message, entries.get((int) reminder.sequence() - 1).message));
            if (privatePermission == null) {
                var added = GroupReminderSource.detect(document.group, message, index == 0 ? targets : Set.of());
                pending.addAll(added);
                addedReminder |= !added.isEmpty();
            }
        }

        var last = messages.getLast();
        var updated = document.history(entries, document.readThrough, pending);
        if (replyCycle != null) {
            updated = updated.dialogue(document.cycle.completeReply(last.sequence(), waitForPlayer), document.cycleEvents);
        }
        writeWithMedia(updated, assets);
        return new ReplyBatch(new Sent(document.group, last, true, addedReminder, targets, document.muted,
                document.cleared, source == null ? null : source.sender()), List.copyOf(messages));
    }

    private record GroupReplyPart(String text, byte[] sticker) {}

    record ReplyBatch(Sent last, List<Message> messages) {}

    private byte[] readReplySticker(UUID group, Document document, Actor actor, UUID owner, String reference)
            throws IOException {
        var candidate = directorStickerSources(document, actor, owner)
                .filter(message -> message.attachment().toString().equals(reference)).findFirst().orElse(null);
        if (candidate == null) return null;
        try {
            var bytes = mediaBytes(mediaPath(group, candidate.attachment()));
            ArchiveAssetStore.validatePngBytes(bytes);
            return bytes;
        } catch (java.nio.file.NoSuchFileException | IllegalArgumentException | ArchiveException unavailable) {
            return null;
        }
    }

    @FunctionalInterface
    interface PostAudience {
        boolean allows(Group group) throws IOException;
    }

    Sent forwardPost(UUID id, Actor actor, UUID request, UUID postId, PostAudience audience) throws IOException {
        var document = require(id, actor, null);
        if (actor.kind() != Kind.PLAYER || !audience.allows(document.group)) {
            throw new SecurityException("Group post unavailable");
        }
        for (var entry : document.entries) {
            var prior = entry.message;
            if (!entry.request.equals(request) || !prior.sender().equals(actor)) continue;
            if (prior.type() != MessageType.SPACE_POST || !postId.equals(prior.attachment())) {
                throw new IllegalStateException("Conflicting group message request");
            }
            return new Sent(document.group, prior, false, false, Set.of(), document.muted);
        }
        if (document.items.containsKey(GroupItemEscrow.id(id, actor, request))) {
            throw new IllegalStateException("Conflicting group item request");
        }
        var message = new Message(document.entries.size() + 1L, actor, "", System.currentTimeMillis(),
                MessageType.SPACE_POST, postId);
        var entries = new ArrayList<>(document.entries);
        entries.add(new Entry(request, message, List.of()));
        write(document.history(entries, document.readThrough, document.reminders));
        return new Sent(document.group, message, true, false, Set.of(), document.muted);
    }

    Sent recordCall(UUID group, UUID call, UUID host, long seconds) throws IOException {
        var document = load(group);
        if (document == null || document.closed) return null;
        var actor = Actor.player(host);
        if (document.group.member(actor) == null && document.former.stream().noneMatch(member -> member.actor().equals(actor))) {
            return null;
        }
        UUID request = UUID.nameUUIDFromBytes(("huhutalk:group-call:" + call)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (document.entries.stream().anyMatch(entry -> entry.request.equals(request)
                && entry.message.sender().equals(actor))) return null;
        long elapsed = Math.max(0, seconds);
        long hours = elapsed / 3600;
        long minutes = elapsed / 60 % 60;
        long remainder = elapsed % 60;
        String duration = hours > 0 ? String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", hours, minutes, remainder)
                : String.format(java.util.Locale.ROOT, "%02d:%02d", minutes, remainder);
        var message = new Message(document.entries.size() + 1L, actor, duration, System.currentTimeMillis(),
                MessageType.CALL_RECORD, call);
        var entries = new ArrayList<>(document.entries);
        entries.add(new Entry(request, message, List.of()));
        write(document.history(entries, document.readThrough, document.reminders));
        return new Sent(document.group, message, true, false, Set.of(), document.muted);
    }

    boolean hasMessageRequest(UUID group, Actor player, Actor sender, UUID request) throws IOException {
        Document document = require(group, player, null);
        return document.entries.stream().anyMatch(entry -> entry.request.equals(request)
                && entry.message.sender().equals(sender));
    }

    static Set<Actor> validateMentions(Group group, Actor sender, String text, List<Mention> mentions) {
        if (mentions.size() > GroupChat.MAX_MENTIONS) throw new IllegalArgumentException("Too many mentions");
        Set<Actor> targets = new HashSet<>();
        int previousEnd = 0;
        for (Mention mention : mentions) {
            var member = group.member(mention.target());
            if (member == null || sender.equals(mention.target())) throw new SecurityException("Mention target unavailable");
            String label = GroupChat.mentionText(member);
            if (mention.start() < previousEnd || !text.startsWith(label, mention.start())
                    || !GroupChat.mentionStartsAt(text, mention.start())) {
                throw new IllegalArgumentException("Invalid mention range");
            }
            previousEnd = mention.start() + label.length();
            if (!GroupChat.mentionEndsAt(text, previousEnd)) throw new IllegalArgumentException("Invalid mention ending");
            targets.add(mention.target());
        }
        return Set.copyOf(targets);
    }

    void markRead(UUID id, Actor player, long sequence) throws IOException {
        Document document = require(id, player, null);
        if (sequence <= 0 || sequence > document.entries.size()) {
            throw new IllegalArgumentException("Invalid read sequence");
        }
        if (sequence <= document.readThrough.getOrDefault(player.id(), 0L)) return;
        var cursors = new HashMap<>(document.readThrough);
        cursors.put(player.id(), sequence);
        var pending = document.reminders.stream()
                .filter(source -> !source.recipient().equals(player.id()) || source.sequence() > sequence)
                .toList();
        write(document.history(document.entries, cursors, pending));
    }

    Set<UUID> reminderGroups(long now) throws IOException {
        Set<UUID> groups = new HashSet<>();
        if (!Files.isDirectory(root)) return groups;
        try (var files = Files.list(root)) {
            var names = files.map(path -> path.getFileName().toString()).filter(name -> name.endsWith(".json")).iterator();
            while (names.hasNext()) {
                String name = names.next();
                UUID id = UUID.fromString(name.substring(0, name.length() - 5));
                try {
                    if (reminders(id, now) != null) groups.add(id);
                } catch (IOException failure) {
                    com.huhutalk.HuhuTalk.LOGGER.warn("Could not load group reminder sources for {}", id, failure);
                }
            }
        }
        return groups;
    }

    ReminderPage reminders(UUID id, long now) throws IOException {
        Document document = load(id);
        if (document == null || document.closed) return null;
        var pending = document.reminders.stream().filter(source ->
                !source.expired(now)
                && source.sequence() > document.readThrough.getOrDefault(source.recipient(), 0L)
                && allowed(document.group, Actor.player(source.recipient()), null)
                && document.group.member(document.entries.get((int) source.sequence() - 1).message.sender()) != null)
                .toList();
        return pending.isEmpty() ? null : new ReminderPage(document.group, pending, document.muted);
    }

    void retireReminder(UUID id, GroupReminderSource source) throws IOException {
        Document document = load(id);
        if (document == null || !document.reminders.contains(source)) return;
        var pending = new ArrayList<>(document.reminders);
        pending.remove(source);
        write(document.history(document.entries, document.readThrough, pending));
    }

    static boolean isOwner(Group group, Actor actor) {
        return actor.kind() == Kind.PLAYER && group.members().getFirst().actor().equals(actor);
    }

    private static boolean allowed(Group group, Actor actor, UUID owner) {
        Member member = group.member(actor);
        return member != null && Objects.equals(member.owner(), owner);
    }

    private Document require(UUID id, Actor actor, UUID owner) throws IOException {
        Document document = load(id);
        if (document == null || document.closed || !allowed(document.group, actor, owner)) {
            throw new SecurityException("Group unavailable");
        }
        return document;
    }

    boolean hasCommittedPublicReply(UUID group, UUID request) throws IOException {
        var document = load(group);
        return document != null && document.entries.stream().anyMatch(entry -> entry.request.equals(request)
                && entry.message.sender().kind() == Kind.MAID
                && (entry.message.type() == MessageType.TEXT || entry.message.type() == MessageType.STICKER
                    && request.equals(entry.message.replyTurn()))
                && entry.privatePermission == null);
    }

    private Document load(UUID id) throws IOException {
        try {
            String data = Files.readString(file(id));
            Document doc = JSON.fromJson(data, Document.class);
            if (doc == null || doc.schema != 1 || !id.equals(doc.group.id())
                    || doc.group.members().getFirst().actor().kind() != Kind.PLAYER
                    || doc.initial.isEmpty()) {
                throw new IllegalArgumentException("Invalid group document");
            }
            var initialMaids = doc.initial.stream().filter(actor -> actor.kind() == Kind.MAID).toList();
            var creationWaves = doc.greetingWaves.stream().filter(GroupGreetingWave::creationOrigin).toList();
            if (creationWaves.size() > 1 || creationWaves.stream().anyMatch(wave ->
                    !doc.createGreeting || !id.equals(wave.group()) || !doc.creator.equals(wave.initiator())
                            || !id.equals(creationId(doc.creator, wave.request())) || wave.joinedAfter() != 0
                            || initialMaids.isEmpty()
                            || !initialMaids.equals(wave.newcomers().stream().map(Member::actor).toList())
                            || !List.of(Actor.player(doc.creator)).equals(
                                    wave.existing().stream().map(Member::actor).toList()))) {
                throw new IllegalArgumentException("Invalid creation greeting");
            }
            long sequence = 0;
            Set<RequestKey> requests = new HashSet<>();
            Set<UUID> publishedItems = new HashSet<>();
            Set<Actor> known = new HashSet<>();
            doc.group.members().forEach(member -> known.add(member.actor()));
            doc.former.forEach(member -> known.add(member.actor()));
            for (Entry entry : doc.entries) {
                if (entry.message.sequence() != ++sequence || !known.contains(entry.message.sender())
                        || entry.request == null || !requests.add(new RequestKey(entry.message.sender(), entry.request))) {
                    throw new IllegalArgumentException("Invalid group message");
                }
                if (entry.message.type() == MessageType.ITEM) {
                    var item = doc.items.get(entry.message.attachment());
                    if (item == null || item.stage() == Stage.PREPARED || !item.sender().equals(entry.message.sender())
                            || !item.request().equals(entry.request) || !item.text().equals(entry.message.text())
                            || !publishedItems.add(item.id())) {
                        throw new IllegalArgumentException("Invalid group item timeline");
                    }
                } else if (entry.message.type().media()
                        && !entry.message.attachment().equals(GroupItemEscrow.id(id, entry.message.sender(), entry.request))) {
                    throw new IllegalArgumentException("Invalid group media timeline");
                }
            }
            for (var stored : doc.items.entrySet()) {
                var item = stored.getValue();
                if (!stored.getKey().equals(item.id()) || !known.contains(item.sender())
                        || !item.id().equals(GroupItemEscrow.id(id, item.sender(), item.request()))
                        || (item.parent() == null && item.stage() != Stage.PREPARED) != publishedItems.contains(item.id())
                        || item.parent() != null && (doc.items.get(item.parent()) == null
                            || !doc.items.get(item.parent()).split() || !publishedItems.contains(item.parent())
                            || !item.request().equals(GroupItemEscrow.shareRequest(item.parent(), item.targets().getFirst().actor())))) {
                    throw new IllegalArgumentException("Invalid group item state");
                }
            }
            long latest = sequence;
            if (doc.cycle != null && (!id.equals(doc.cycle.trigger().group())
                    || doc.cycle.committedThrough() > latest || !doc.cycleEvents.contains(doc.cycle.trigger().id()))) {
                throw new IllegalArgumentException("Invalid group dialogue state");
            }
            if (doc.maidJoinedAfter.values().stream().anyMatch(joined -> joined < 0 || joined > latest)
                    || !doc.maidJoinedAfter.keySet().equals(doc.group.members().stream()
                            .map(Member::actor).filter(actor -> actor.kind() == Kind.MAID).map(Actor::id)
                            .collect(java.util.stream.Collectors.toSet()))) {
                throw new IllegalArgumentException("Invalid maid membership visibility");
            }
            if (doc.cleared.entrySet().stream().anyMatch(entry -> entry.getValue() <= 0
                    || entry.getValue() > doc.readThrough.getOrDefault(entry.getKey(), 0L))
                    || doc.readThrough.values().stream().anyMatch(cursor -> cursor <= 0 || cursor > latest)
                    || doc.reminders.stream().anyMatch(source -> source.sequence() <= 0 || source.sequence() > latest
                    || source.createdAt() != doc.entries.get((int) source.sequence() - 1).message.timestampMillis())) {
                throw new IllegalArgumentException("Invalid group reminder state");
            }
            return doc;
        } catch (NoSuchFileException absent) {
            return null;
        } catch (JsonParseException | IllegalArgumentException | NullPointerException malformed) {
            throw new IOException("Unreadable group " + id, malformed);
        }
    }

    GroupDialoguePrivateIntent.Ledger privateOutletLedger(UUID group, UUID cycle) throws IOException {
        Path path = root.resolve(group + ".private-outlet");
        if (Files.notExists(path)) return new GroupDialoguePrivateIntent.Ledger(cycle, List.of());
        try {
            var ledger = JSON.fromJson(Files.readString(path), GroupDialoguePrivateIntent.Ledger.class);
            return ledger.cycle().equals(cycle) ? ledger : new GroupDialoguePrivateIntent.Ledger(cycle, List.of());
        } catch (JsonParseException | IllegalArgumentException | NullPointerException malformed) {
            throw new IOException("Unreadable private outlet ledger", malformed);
        }
    }

    void writePrivateOutletLedger(UUID group, GroupDialoguePrivateIntent.Ledger ledger) throws IOException {
        writeOutletLedger(root.resolve(group + ".private-outlet"), ledger);
    }

    List<GroupDialogueVideoIntent.Receipt> videoOutletReceipts(UUID group, UUID cycle) throws IOException {
        Path path = videoOutletPath(group, cycle);
        if (Files.notExists(path)) return List.of();
        try {
            return List.of(JSON.fromJson(Files.readString(path), GroupDialogueVideoIntent.Receipt[].class));
        } catch (JsonParseException | IllegalArgumentException | NullPointerException malformed) {
            throw new IOException("Unreadable video outlet ledger", malformed);
        }
    }

    void writeVideoOutletReceipts(UUID group, UUID cycle, List<GroupDialogueVideoIntent.Receipt> receipts) throws IOException {
        writeOutletLedger(videoOutletPath(group, cycle), receipts);
    }

    private Path videoOutletPath(UUID group, UUID cycle) {
        return root.resolve(group + "." + cycle + ".video-outlet");
    }

    boolean spaceOutlet(UUID group, UUID maid, UUID owner) {
        return Files.exists(spaceOutletPath(group, maid, owner));
    }

    boolean changeSpaceOutlet(UUID group, UUID maid, UUID owner, boolean expected, boolean enabled)
            throws IOException {
        if (spaceOutlet(group, maid, owner) != expected) return false;
        var path = spaceOutletPath(group, maid, owner);
        if (enabled) writeOutletLedger(path, Boolean.TRUE);
        else Files.deleteIfExists(path);
        return true;
    }

    private Path spaceOutletPath(UUID group, UUID maid, UUID owner) {
        return root.resolve(group + "." + maid + "." + owner + ".space-opt-in");
    }

    List<GroupDialogueSpaceIntent.Receipt> spaceOutletReceipts(UUID group, UUID cycle) throws IOException {
        var path = root.resolve(group + "." + cycle + ".space-outlet");
        if (Files.notExists(path)) return List.of();
        try {
            return List.of(JSON.fromJson(Files.readString(path), GroupDialogueSpaceIntent.Receipt[].class));
        } catch (JsonParseException | IllegalArgumentException | NullPointerException malformed) {
            throw new IOException("Unreadable Space outlet ledger", malformed);
        }
    }

    void writeSpaceOutletReceipts(UUID group, UUID cycle, List<GroupDialogueSpaceIntent.Receipt> receipts)
            throws IOException {
        writeOutletLedger(root.resolve(group + "." + cycle + ".space-outlet"), receipts);
    }

    List<GroupDialogueOutingIntent.Receipt> outingReceipts(UUID group, UUID cycle) throws IOException {
        var path = root.resolve(group + "." + cycle + ".outing-outlet");
        if (Files.notExists(path)) return List.of();
        try {
            return List.of(JSON.fromJson(Files.readString(path), GroupDialogueOutingIntent.Receipt[].class));
        } catch (JsonParseException | IllegalArgumentException | NullPointerException malformed) {
            throw new IOException("Unreadable outing outlet ledger", malformed);
        }
    }

    void writeOutingReceipts(UUID group, UUID cycle, List<GroupDialogueOutingIntent.Receipt> receipts)
            throws IOException {
        writeOutletLedger(root.resolve(group + "." + cycle + ".outing-outlet"), receipts);
    }

    private void writeOutletLedger(Path path, Object ledger) throws IOException {
        Files.createDirectories(root);
        Path temp = Files.createTempFile(root, ".group-outlet-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(ledger));
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private Path file(UUID id) {
        return root.resolve(id.toString() + ".json");
    }

    private void write(Document document) throws IOException {
        Files.createDirectories(root);
        Path temp = Files.createTempFile(root, ".group-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(document));
            if (!document.items.isEmpty() || !document.outletTempo.isEmpty()) {
                try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
            }
            Files.move(temp, file(document.group.id()), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    boolean tryClaimOutletTempo(UUID group, GroupMediaOutletPayloads.Kind kind,
                                long gameTick, int intervalSeconds) throws IOException {
        Objects.requireNonNull(kind);
        if (gameTick < 0 || intervalSeconds < 0 || intervalSeconds > 3600) {
            throw new IllegalArgumentException("Invalid group outlet timing");
        }
        if (intervalSeconds == 0) return true;
        var document = dialogueDocument(group);
        var previous = document.outletTempo.get(kind);
        if (previous != null && gameTick - previous < 20L * intervalSeconds) return false;
        var claimed = new EnumMap<GroupMediaOutletPayloads.Kind, Long>(GroupMediaOutletPayloads.Kind.class);
        claimed.putAll(document.outletTempo);
        claimed.put(kind, gameTick);
        write(document.withOutletTempo(claimed));
        return true;
    }

    Snapshot dialogueSnapshot(UUID group) throws IOException {
        return dialogueSnapshot(dialogueDocument(group));
    }

    private boolean currentSmartSource(Document document, Message source) {
        if (source.sequence() <= 0 || source.sequence() > document.entries.size()
                || source.sender().kind() != Kind.PLAYER || !allowed(document.group, source.sender(), null)
                || !source.equals(publicQuoteSource(document, publicPlayerFloor(document),
                        archiveId(document.group.id(), source.sequence()), source.sequence()))) return false;
        if (source.type() == MessageType.TEXT) return source.sequence() == document.entries.size();
        if (attachmentFact(document, source) == null) return false;
        // Recognition may finish after an already-running maid reply. A newer player input takes precedence.
        return document.entries.subList(Math.toIntExact(source.sequence()), document.entries.size()).stream()
                .noneMatch(entry -> entry.privatePermission == null
                        && entry.message.sender().kind() == Kind.PLAYER);
    }

    boolean currentSmartAttachment(UUID group, Message source) throws IOException {
        return currentSmartSource(load(group), source);
    }

    Snapshot admitSmartInput(Snapshot expected, Message source) throws IOException {
        var document = compareDialogue(expected.group(), expected);
        var event = GroupDialogueCycle.publicMentionEvent(expected.group(), source.sequence());
        if (document.cycleEvents.contains(event.id()) || !currentSmartSource(document, source)) return null;

        var previous = document.cycle;
        var cycle = new GroupDialogueCycle(previous != null && previous.state().active() ? previous.id() : event.id(),
                event, GroupDialogueCycle.SMART_INPUT, previous == null ? 1 : previous.version() + 1,
                expected.ledgerThrough(), source.text(), List.of(), 0, State.ENDED, null, source.sequence(), null);
        var events = new HashSet<>(document.cycleEvents);
        events.add(event.id());
        write(document.dialogue(cycle, Set.copyOf(events)));
        return new Snapshot(expected.group(), cycle, expected.ledgerThrough());
    }

    boolean mayStartLiveDialogue(Snapshot expected, UUID request, Message trigger, Actor candidate)
            throws IOException {
        var document = compareDialogue(expected.group(), expected);
        var current = document.cycle;
        if (document.cycleEvents.contains(request)
                || current != null && current.state().active()
                    && (current.state() == State.WAITING_FOR_PLAYER || current.paymentOperation() == null
                        || trigger.sequence() <= current.triggerSequence())) return false;
        if (trigger.sequence() <= 0 || trigger.sequence() > expected.ledgerThrough()
                || trigger.sender().kind() != Kind.PLAYER || trigger.type() != MessageType.TEXT) return false;
        var entry = document.entries.get(Math.toIntExact(trigger.sequence() - 1));
        return entry.message.equals(trigger) && entry.privatePermission == null
                && document.entries.stream().noneMatch(row -> row.request.equals(request)
                    && row.message.sender().equals(candidate));
    }

    boolean openingAvailable(Snapshot expected) throws IOException {
        var document = compareDialogue(expected.group(), expected);
        return (document.cycle == null || !document.cycle.state().active())
                && !document.cycleEvents.contains(
                        GroupDialogueCycle.openingEvent(expected.group(), expected.ledgerThrough()).id());
    }

    Actor lastIdleTextActor(Snapshot expected) throws IOException {
        var document = compareDialogue(expected.group(), expected);
        var cycle = document.cycle;
        if (cycle == null || !cycle.idleText() || cycle.successfulTurns() == 0
                || cycle.committedThrough() != expected.ledgerThrough()) return null;
        var entry = document.entries.getLast();
        return document.cycleEvents.contains(speechRequest(entry)) && cycle.candidates().contains(entry.message.sender())
                ? entry.message.sender() : null;
    }

    Snapshot bindIdleText(Snapshot expected, List<Actor> candidates, GroupDialogueCycle.Quota quota,
                          Actor actor, UUID request, UUID operation) throws IOException {
        var document = compareDialogue(expected.group(), expected);
        var cycle = document.cycle;
        var events = new HashSet<>(document.cycleEvents);
        if (quota != null) {
            if (cycle != null && cycle.state().active() || !events.add(request)) {
                throw new SecurityException("Idle text cycle unavailable");
            }
            cycle = new GroupDialogueCycle(request, new GroupDialogueCycle.Event(expected.group(), request),
                    quota.unbounded() ? GroupDialogueCycle.HIGH_IDLE : GroupDialogueCycle.IDLE_TEXT,
                    1, expected.ledgerThrough(), "", candidates, 0,
                    State.CONTINUING, null, 0, null, quota, null);
        }
        if (cycle == null || !cycle.idleText() || cycle.committedThrough() != expected.ledgerThrough()
                || !cycle.mayBind(actor) || quota == null && (!request.equals(cycle.idleStep()) || !events.add(request))) {
            throw new SecurityException("Idle text reply unavailable");
        }
        requireDialogueCandidates(document, cycle.candidates());
        var bound = cycle.bind(actor, operation, request, 0);
        write(document.dialogue(bound, Set.copyOf(events)));
        return new Snapshot(expected.group(), bound, expected.ledgerThrough());
    }

    Snapshot startOpening(Snapshot expected, Actor candidate, UUID operation) throws IOException {
        if (!openingAvailable(expected)) throw new SecurityException("Group opening already consumed");
        var document = compareDialogue(expected.group(), expected);
        requireDialogueCandidates(document, List.of(candidate));
        var event = GroupDialogueCycle.openingEvent(expected.group(), expected.ledgerThrough());
        var cycle = new GroupDialogueCycle(UUID.randomUUID(), event, GroupDialogueCycle.IDLE_OPENING,
                1, expected.ledgerThrough(), "", List.of(candidate), 0, State.CONTINUING,
                Objects.requireNonNull(operation), 0, null);
        var events = new HashSet<>(document.cycleEvents);
        events.add(event.id());
        write(document.dialogue(cycle, Set.copyOf(events)));
        return new Snapshot(expected.group(), cycle, expected.ledgerThrough());
    }

    Snapshot startLiveDialogue(Snapshot expected, UUID request, Message trigger, Actor candidate, UUID operation)
            throws IOException {
        if (!mayStartLiveDialogue(expected, request, trigger, candidate)) {
            throw new SecurityException("Group dialogue trigger no longer authorized");
        }
        var document = compareDialogue(expected.group(), expected);
        requireDialogueCandidates(document, List.of(candidate));
        var input = document.cycle;
        boolean smart = input != null && input.smartInput(trigger.sequence());
        var cycle = new GroupDialogueCycle(smart ? input.id() : UUID.randomUUID(), new Event(expected.group(), request),
                "explicit-text", smart ? input.version() + 1 : 1, expected.ledgerThrough(), trigger.text(), List.of(candidate), 0,
                State.CONTINUING, Objects.requireNonNull(operation), trigger.sequence(), null);
        var events = new HashSet<>(document.cycleEvents);
        events.add(request);
        write(document.dialogue(cycle, Set.copyOf(events)));
        return new Snapshot(expected.group(), cycle, expected.ledgerThrough());
    }

    void cancelStalePlayerWait(Snapshot expected, Message incoming) throws IOException {
        var group = expected.group();
        var document = compareDialogue(group, expected);
        var cycle = document.cycle;
        if (cycle != null && cycle.idleText() && cycle.state().active()
                && incoming.sender().kind() == Kind.PLAYER && incoming.sequence() > cycle.committedThrough()) {
            transitionDialogue(group, expected, State.SUPERSEDED);
            return;
        }
        if (cycle == null || cycle.highProfile() || cycle.state() != State.WAITING_FOR_PLAYER || cycle.paymentOperation() == null
                || cycle.successfulTurns() == 0 || cycle.candidates().size() != 1
                || incoming.sender().kind() != Kind.PLAYER || incoming.type() != MessageType.TEXT
                || !allowed(document.group, incoming.sender(), null)
                || incoming.sequence() <= cycle.committedThrough()
                || !incoming.equals(publicQuoteSource(document, visibilityFloor(document, incoming.sender(), null),
                        archiveId(group, incoming.sequence()), incoming.sequence()))) return;
        var candidate = cycle.candidates().getFirst();
        var member = document.group.member(candidate);
        if (member != null) {
            int floor = Math.max(publicPlayerFloor(document), visibilityFloor(document, candidate, member.owner()));
            long sequence = cycle.committedThrough();
            var question = publicQuoteSource(document, floor, archiveId(group, sequence), sequence);
            if (question != null && question.sender().equals(candidate) && question.type() == MessageType.TEXT) return;
        }
        transitionDialogue(group, expected, State.CANCELLED);
    }

    boolean mayResumeLiveDialogue(Snapshot expected, UUID request, Message message, Actor candidate)
            throws IOException {
        var document = compareDialogue(expected.group(), expected);
        var cycle = document.cycle;
        if (cycle == null || cycle.state() != State.WAITING_FOR_PLAYER || cycle.paymentOperation() == null
                || cycle.successfulTurns() == 0 || !cycle.candidates().equals(List.of(candidate))
                || document.cycleEvents.contains(request) || message.sequence() <= cycle.committedThrough()
                || message.sender().kind() != Kind.PLAYER || message.type() != MessageType.TEXT
                || !allowed(document.group, message.sender(), null)) return false;
        var member = document.group.member(candidate);
        if (member == null) return false;
        long floor = Math.max(visibilityFloor(document, message.sender(), null),
                visibilityFloor(document, candidate, member.owner()));
        if (cycle.committedThrough() <= floor || message.sequence() > expected.ledgerThrough()) return false;
        var entry = document.entries.get(Math.toIntExact(message.sequence() - 1));
        return entry.privatePermission == null && entry.message.equals(message);
    }

    Snapshot resumeLiveDialogue(Snapshot expected, UUID request, Message message, Actor candidate, UUID operation)
            throws IOException {
        if (!mayResumeLiveDialogue(expected, request, message, candidate)) {
            throw new SecurityException("Group dialogue continuation no longer authorized");
        }
        var document = compareDialogue(expected.group(), expected);
        var cycle = document.cycle;
        var resumed = new GroupDialogueCycle(cycle.id(), cycle.trigger(), cycle.profile(), cycle.version() + 1,
                expected.ledgerThrough(), cycle.topic(), cycle.candidates(), cycle.successfulTurns(), State.CONTINUING,
                Objects.requireNonNull(operation), message.sequence(), request);
        var events = new HashSet<>(document.cycleEvents);
        events.add(request);
        write(document.dialogue(resumed, Set.copyOf(events)));
        return new Snapshot(expected.group(), resumed, expected.ledgerThrough());
    }

    GroupDialogueCycle startDialogue(UUID group, Snapshot expected, Event event, String profile,
                                     String topic, List<Actor> candidates) throws IOException {
        return startDialogue(group, expected, event, profile, topic, candidates, null, 0);
    }

    GroupDialogueCycle startDialogue(UUID group, Snapshot expected, Event event, String profile,
                                     String topic, List<Actor> candidates, int candidateLimit, int turnsPerActor)
            throws IOException {
        return startDialogue(group, expected, event, profile, topic, candidates,
                new GroupDialogueCycle.Quota(candidateLimit, turnsPerActor, Map.of()), 0);
    }

    private GroupDialogueCycle startDialogue(UUID group, Snapshot expected, Event event, String profile,
                                             String topic, List<Actor> candidates, GroupDialogueCycle.Quota quota,
                                             long sourceSequence)
            throws IOException {
        var document = compareDialogue(group, expected);
        if (!group.equals(event.group())) throw new IllegalArgumentException("Wrong dialogue event group");
        var current = document.cycle;
        if (current != null && current.trigger().equals(event)) return current;
        if (document.cycleEvents.contains(event.id()) || current != null && current.state().active()) {
            throw new IllegalStateException("Dialogue event already consumed or cycle active");
        }
        if (candidates.isEmpty() || new HashSet<>(candidates).size() != candidates.size()) {
            throw new IllegalArgumentException("Invalid dialogue candidates");
        }
        requireDialogueCandidates(document, candidates);
        var cycle = new GroupDialogueCycle(UUID.randomUUID(), event, profile, 1, expected.ledgerThrough(),
                topic, candidates, 0, State.CONTINUING, null, sourceSequence, null, quota, null);
        var events = new HashSet<>(document.cycleEvents);
        events.add(event.id());
        write(document.dialogue(cycle, Set.copyOf(events)));
        return cycle;
    }

    record HighWaitQuestion(Actor actor, UUID request) {}

    HighWaitQuestion highWaitQuestion(Snapshot expected, Message answer) throws IOException {
        return highWaitQuestion(expected, answer, false);
    }

    HighWaitQuestion highWaitQuestion(Snapshot expected, Message answer, boolean allowAdjacent) throws IOException {
        var document = compareDialogue(expected.group(), expected);
        var cycle = document.cycle;
        var quote = answer.quote();
        if (cycle == null || !cycle.highProfile() || cycle.state() != State.WAITING_FOR_PLAYER
                || cycle.successfulTurns() == 0
                || quote == null && (!allowAdjacent || answer.sequence() != cycle.committedThrough() + 1)
                || answer.sequence() != expected.ledgerThrough() || answer.sequence() <= cycle.committedThrough()
                || answer.sender().kind() != Kind.PLAYER || answer.type() != MessageType.TEXT
                || !allowed(document.group, answer.sender(), null)) return null;
        int floor = visibilityFloor(document, answer.sender(), null);
        long questionSequence = cycle.committedThrough();
        var last = document.entries.get(Math.toIntExact(questionSequence - 1)).message;
        UUID turn = last.replyTurn();
        if (turn != null) {
            while (questionSequence > 1 && turn.equals(document.entries.get(
                    Math.toIntExact(questionSequence - 2)).message.replyTurn())) questionSequence--;
        }
        if (quote != null && (quote.sequence() < questionSequence || quote.sequence() > last.sequence()
                || publicQuoteSource(document, floor, quote.id(), quote.sequence()) == null)) return null;
        var question = publicQuoteSource(document, floor, archiveId(expected.group(), questionSequence), questionSequence);
        if (question == null || question.type() != MessageType.TEXT || question.sender().kind() != Kind.MAID
                || !cycle.candidates().contains(question.sender()) || question.quote() == null
                || question.quote().sequence() != cycle.triggerSequence()
                || !question.quote().id().equals(archiveId(expected.group(), cycle.triggerSequence()))) return null;
        var member = document.group.member(question.sender());
        if (member == null) return null;
        floor = Math.max(floor, visibilityFloor(document, member.actor(), member.owner()));
        if (question.sequence() <= floor || !answer.equals(publicQuoteSource(document, floor,
                archiveId(expected.group(), answer.sequence()), answer.sequence()))) return null;
        return new HighWaitQuestion(member.actor(),
                speechRequest(document.entries.get(Math.toIntExact(question.sequence() - 1))));
    }

    Snapshot bindHighWaitAnswer(Snapshot expected, Actor actor, UUID operation, UUID request, Message answer)
            throws IOException {
        return bindHighWaitAnswer(expected, actor, operation, request, answer, false);
    }

    Snapshot bindHighWaitAnswer(Snapshot expected, Actor actor, UUID operation, UUID request, Message answer,
                                boolean allowAdjacent) throws IOException {
        var question = highWaitQuestion(expected, answer, allowAdjacent);
        if (question == null || !actor.equals(question.actor())) {
            throw new SecurityException("High dialogue answer unavailable");
        }
        return bindDialogueReply(expected, actor, operation, request, answer, true);
    }

    Snapshot bindDialogueReply(Snapshot expected, Actor actor, UUID operation, UUID request, Message source)
            throws IOException {
        return bindDialogueReply(expected, actor, operation, request, source, false);
    }

    private Snapshot bindDialogueReply(Snapshot expected, Actor actor, UUID operation, UUID request, Message source,
                                       boolean resumeHigh)
            throws IOException {
        var group = expected.group();
        var document = compareDialogue(group, expected);
        var cycle = document.cycle;
        if (resumeHigh) {
            requireDialogueCandidates(document, cycle.candidates());
            cycle = cycle.advance(State.CONTINUING, expected.ledgerThrough(), source.sequence());
        }
        var bound = validatedDialogueReply(document, group, cycle, actor, operation, request, source);
        var events = new HashSet<>(document.cycleEvents);
        events.add(request);
        write(document.dialogue(bound, Set.copyOf(events)));
        return new Snapshot(group, bound, expected.ledgerThrough());
    }

    private GroupDialogueCycle validatedDialogueReply(Document document, UUID group, GroupDialogueCycle cycle,
            Actor actor, UUID operation, UUID request, Message source) {
        requireDialogueCandidates(document, List.of(actor));
        int floor = visibilityFloor(document, actor, document.group.member(actor).owner());
        if (cycle == null || !cycle.mayBind(actor) || source.type() != MessageType.TEXT
                || cycle.highProfile() && source.sequence() != cycle.triggerSequence()
                || cycle.pooledPublic() && !cycle.trigger().equals(
                        GroupDialogueCycle.publicMentionEvent(group, source.sequence()))
                || !source.equals(publicQuoteSource(document, floor, archiveId(group, source.sequence()), source.sequence()))
                || document.cycleEvents.contains(request)
                || document.entries.stream().anyMatch(row -> row.request.equals(request)
                    && row.message.sender().equals(actor))) {
            throw new SecurityException("Group dialogue turn unavailable");
        }
        return cycle.bind(actor, Objects.requireNonNull(operation), Objects.requireNonNull(request), source.sequence());
    }

    Snapshot startHighProfile(Snapshot expected, Message source, List<Actor> candidates,
            Actor actor, UUID operation, UUID request) throws IOException {
        UUID group = expected.group();
        var document = compareDialogue(group, expected);
        var current = document.cycle;
        var event = GroupDialogueCycle.publicMentionEvent(group, source.sequence());
        if (current == null || !current.highProfile() || current.state() != State.WAITING_FOR_PLAYER
                || source.sequence() != expected.ledgerThrough() || source.sequence() <= current.committedThrough()
                || source.quote() != null) {
            throw new SecurityException("High dialogue successor unavailable");
        }
        requirePublicDialogueSource(document, group, event, source);
        if (candidates.isEmpty() || new HashSet<>(candidates).size() != candidates.size()) {
            throw new IllegalArgumentException("Invalid dialogue candidates");
        }
        requireDialogueCandidates(document, candidates);
        var cycle = new GroupDialogueCycle(UUID.randomUUID(), event, GroupDialogueCycle.HIGH_PROFILE, 1,
                expected.ledgerThrough(), source.text(), candidates, 0, State.CONTINUING, null,
                source.sequence(), null, GroupDialogueCycle.Quota.withoutLimits(), null);
        var bound = validatedDialogueReply(document, group, cycle, actor, operation, request, source);
        var events = new HashSet<>(document.cycleEvents);
        events.add(event.id());
        events.add(request);
        write(document.dialogue(bound, Set.copyOf(events)));
        return new Snapshot(group, bound, expected.ledgerThrough());
    }

    GroupDialogueCycle startPublicMentions(Snapshot expected, Message source, List<Actor> candidates, int limit, int turnsPerActor)
            throws IOException {
        if (candidates.size() < 2 || candidates.size() > limit) {
            throw new SecurityException("Public mention dialogue trigger unavailable");
        }
        return startPublicDialogue(expected, source, candidates, GroupDialogueCycle.PUBLIC_MENTIONS,
                new GroupDialogueCycle.Quota(limit, turnsPerActor, Map.of()), 0);
    }

    GroupDialogueCycle startOrdinaryContext(Snapshot expected, Message source, List<Actor> candidates,
            int limit, int ordinaryN, int turnsPerActor) throws IOException {
        var quota = expected.cycle() != null && expected.cycle().smartInput(source.sequence())
                ? GroupDialogueCycle.Quota.withoutLimits()
                : new GroupDialogueCycle.Quota(limit, turnsPerActor, Map.of(), false, ordinaryN);
        return startPublicDialogue(expected, source, candidates, GroupDialogueCycle.ORDINARY_CONTEXT, quota, 0);
    }

    GroupDialogueCycle startHighProfile(Snapshot expected, Message source, List<Actor> candidates) throws IOException {
        return startPublicDialogue(expected, source, candidates, GroupDialogueCycle.HIGH_PROFILE,
                GroupDialogueCycle.Quota.withoutLimits(), source.sequence());
    }

    private GroupDialogueCycle startPublicDialogue(Snapshot expected, Message source, List<Actor> candidates,
                                                   String profile, GroupDialogueCycle.Quota quota, long sourceSequence)
            throws IOException {
        var group = expected.group();
        var event = GroupDialogueCycle.publicMentionEvent(group, source.sequence());
        var document = compareDialogue(group, expected);
        var input = document.cycle;
        if (input != null && input.smartInput(source.sequence()) && input.trigger().equals(event)) {
            if (!source.equals(publicQuoteSource(document, publicPlayerFloor(document),
                    archiveId(group, source.sequence()), source.sequence()))
                    || candidates.isEmpty() || new HashSet<>(candidates).size() != candidates.size()) {
                throw new SecurityException("Smart public dialogue trigger unavailable");
            }
            requireDialogueCandidates(document, candidates);
            var cycle = new GroupDialogueCycle(input.id(), event, profile, input.version() + 1,
                    expected.ledgerThrough(), source.text(), candidates, 0, State.CONTINUING, null,
                    sourceSequence, null, quota, null);
            write(document.dialogue(cycle, document.cycleEvents));
            return cycle;
        }
        requirePublicDialogueSource(document, group, event, source);
        return startDialogue(group, expected, event, profile, source.text(), candidates, quota, sourceSequence);
    }

    private void requirePublicDialogueSource(Document document, UUID group, Event event, Message source) {
        if (document.cycleEvents.contains(event.id())
                || source.sender().kind() != Kind.PLAYER || source.type() != MessageType.TEXT
                || !allowed(document.group, source.sender(), null)
                || !source.equals(publicQuoteSource(document, publicPlayerFloor(document),
                        archiveId(group, source.sequence()), source.sequence()))) {
            throw new SecurityException("Public dialogue trigger unavailable");
        }
    }

    void finishPublicMentionReply(Snapshot sent) throws IOException {
        var current = dialogueSnapshot(sent.group());
        if ((!sent.cycle().pooledPublic() && !sent.cycle().highProfile()) || sent.cycle().pendingActor() == null
                || !sent.cycle().equals(current.cycle())) return;
        var document = compareDialogue(current.group(), current);
        write(document.dialogue(current.cycle().advance(State.CONTINUING, current.ledgerThrough()),
                document.cycleEvents));
    }

    private GroupGreetingWave greetingWave(Document document, UUID waveId) {
        if (document.closed || !greetingEnabled(document)) return null;
        return document.greetingWaves.stream().filter(wave -> wave.id().equals(waveId)
                && !wave.invalidated() && wave.matches(document.group)
                && wave.joinedAfter() <= document.entries.size()).findFirst().orElse(null);
    }

    GroupGreetingWave recoverableGreeting(Snapshot expected) throws IOException {
        var cycle = expected.cycle();
        if (cycle == null || !cycle.joined() || cycle.state() != State.CONTINUING
                || cycle.pendingActor() != null || cycle.paymentOperation() != null || cycle.replyRequest() != null
                || cycle.successfulTurns() == 0 || cycle.successfulTurns() >= cycle.candidates().size()
                || cycle.committedThrough() != expected.ledgerThrough()) return null;
        var document = compareDialogue(expected.group(), expected);
        var wave = greetingWave(document, cycle.id());
        if (wave == null || !sameGreetingAudience(document, wave)
                || !document.cycleEvents.contains(wave.id())
                || expected.ledgerThrough() - cycle.successfulTurns() < wave.joinedAfter()) return null;

        // Replies advance the quota and append the public row in the same store write.
        int first = document.entries.size() - cycle.successfulTurns();
        for (int index = 0; index < cycle.candidates().size(); index++) {
            var actor = cycle.candidates().get(index);
            var step = wave.step(actor);
            boolean completed = index < cycle.successfulTurns();
            if (cycle.quota().used().getOrDefault(actor.id(), 0) != (completed ? 1 : 0)
                    || document.cycleEvents.contains(step) != completed) return null;
            if (completed) {
                var row = document.entries.get(first + index);
                if (!step.equals(row.request) || !actor.equals(row.message.sender())
                        || row.message.type() != MessageType.TEXT || row.privatePermission != null) return null;
            }
        }
        return wave;
    }

    private static boolean sameGreetingAudience(Document document, GroupGreetingWave wave) {
        if (!wave.creationOrigin()) return wave.scope().count() == document.group.members().size();
        var current = document.group.members().stream().map(Member::actor).collect(java.util.stream.Collectors.toSet());
        var original = new HashSet<>(document.initial);
        original.add(Actor.player(document.creator));
        return current.equals(original);
    }

    boolean greetingValid(Snapshot expected, GroupGreetingWave wave) throws IOException {
        var document = dialogueDocument(expected.group());
        return dialogueSnapshot(document).equals(expected)
                && wave.equals(greetingWave(document, wave.id()));
    }

    Snapshot bindGreeting(Snapshot expected, GroupGreetingWave wave, List<Actor> candidates,
                          Actor actor, UUID operation) throws IOException {
        var document = compareDialogue(expected.group(), expected);
        if (!wave.equals(greetingWave(document, wave.id()))) throw new SecurityException("Join unavailable");
        var cycle = document.cycle;
        var events = new HashSet<>(document.cycleEvents);
        if (events.add(wave.id())) {
            if (cycle != null && cycle.state().active()) throw new IllegalStateException("Dialogue active");
            var ordered = wave.scope().map(Member::actor).filter(candidates::contains).toList();
            if (!ordered.equals(candidates) || candidates.isEmpty()
                    || wave.newcomers().stream().noneMatch(member -> member.actor().equals(actor))) {
                throw new SecurityException("Invalid greeting candidates");
            }
            requireDialogueCandidates(document, candidates);
            cycle = new GroupDialogueCycle(wave.id(), new Event(expected.group(), wave.id()),
                    GroupDialogueCycle.JOIN, 1, expected.ledgerThrough(), "Member joined", candidates, 0,
                    State.CONTINUING, null, 0, null, new GroupDialogueCycle.Quota(candidates.size(), 1, Map.of()), null);
        }
        if (cycle == null || !cycle.joined() || !cycle.id().equals(wave.id())
                || cycle.committedThrough() != expected.ledgerThrough()
                || !cycle.mayBind(actor)
                || !cycle.candidates().stream().filter(cycle.quota()::hasTurn).findFirst().orElseThrow().equals(actor)
                || !events.add(wave.step(actor))) throw new SecurityException("Greeting step unavailable");
        var bound = cycle.bind(actor, operation, wave.step(actor), 0);
        write(document.dialogue(bound, Set.copyOf(events)));
        return new Snapshot(expected.group(), bound, expected.ledgerThrough());
    }

    void cancelLiveDialogue(Snapshot sent) throws IOException {
        var current = dialogueSnapshot(sent.group());
        if (sent.cycle().equals(current.cycle())) {
            transitionDialogue(current.group(), current, State.CANCELLED);
        }
    }

    GroupDialogueCycle transitionDialogue(UUID group, Snapshot expected, State next) throws IOException {
        var document = compareDialogue(group, expected);
        var cycle = document.cycle;
        if (cycle == null || !cycle.state().active()
                || cycle.state() == State.WAITING_FOR_PLAYER
                    && (next == State.CONTINUING || next == State.WAITING_FOR_PLAYER)) {
            throw new IllegalStateException("Invalid dialogue transition");
        }
        if (next.active()) requireDialogueCandidates(document, cycle.candidates());
        var updated = cycle.advance(next, expected.ledgerThrough());
        write(document.dialogue(updated, document.cycleEvents));
        return updated;
    }

    // The caller authenticates the player. The ledger proves authorship and public visibility.
    GroupDialogueCycle resumeDialogue(UUID group, Snapshot expected, Actor player,
                                      String messageId, long sequence) throws IOException {
        var document = compareDialogue(group, expected);
        var cycle = document.cycle;
        if (cycle == null || cycle.state() != State.WAITING_FOR_PLAYER) {
            throw new IllegalStateException("Dialogue is not waiting for a player");
        }
        if (player.kind() != Kind.PLAYER || !allowed(document.group, player, null)) {
            throw new SecurityException("Dialogue player unavailable");
        }
        requireDialogueCandidates(document, cycle.candidates());
        long floor = Math.max(cycle.committedThrough(), visibilityFloor(document, player, null));
        for (Actor candidate : cycle.candidates()) {
            floor = Math.max(floor, visibilityFloor(document, candidate, document.group.member(candidate).owner()));
        }
        var message = publicQuoteSource(document, Math.toIntExact(floor), messageId, sequence);
        if (message == null || message.type() != MessageType.TEXT || !player.equals(message.sender())) {
            throw new IllegalStateException("No newer visible player text");
        }
        var updated = cycle.advance(State.CONTINUING, expected.ledgerThrough(), message.sequence());
        write(document.dialogue(updated, document.cycleEvents));
        return updated;
    }

    private Document dialogueDocument(UUID group) throws IOException {
        if (server != null && !server.isSameThread()) throw new IllegalStateException("Group chat requires the server thread");
        var document = load(group);
        if (document == null || document.closed) throw new SecurityException("Group unavailable");
        return document;
    }

    private static Snapshot dialogueSnapshot(Document document) {
        return new Snapshot(document.group.id(), document.cycle, document.entries.size());
    }

    private Document compareDialogue(UUID group, Snapshot expected) throws IOException {
        var document = dialogueDocument(group);
        if (!dialogueSnapshot(document).equals(expected)) throw new IllegalStateException("Stale dialogue snapshot");
        return document;
    }

    private static void requireDialogueCandidates(Document document, List<Actor> candidates) {
        for (Actor candidate : candidates) {
            if (candidate.kind() != Kind.MAID || document.group.member(candidate) == null) {
                throw new SecurityException("Dialogue candidate unavailable");
            }
        }
    }

    record Page(Group group, List<Message> messages, boolean more) {}
    record PriorExchange(Message prompt, List<Mention> mentions, Message reply, UUID replyRequest) {}
    record Sent(Group group, Message message, boolean appended, boolean reminderAdded,
                Set<Actor> targets, Set<UUID> muted, Map<UUID, Long> cleared, Actor quotedSender) {
        Sent(Group group, Message message, boolean appended, boolean reminderAdded, Set<Actor> targets, Set<UUID> muted) {
            this(group, message, appended, reminderAdded, targets, muted, Map.of(), null);
        }

        Set<Actor> replyTargets() {
            if (!targets.isEmpty() || quotedSender == null || quotedSender.kind() != Kind.MAID) return targets;
            var member = group.member(quotedSender);
            return member != null && message.quote().sequence() > cleared.getOrDefault(member.owner(), 0L)
                    ? Set.of(quotedSender) : targets;
        }
    }
    record Options(long cleared, long latest, boolean muted, List<Member> former) {}
    record ReminderPage(Group group, List<GroupReminderSource> sources, Set<UUID> muted) {}
    record Updated(Group group, boolean changed) {}
    private record Document(int schema, Group group, List<Actor> initial, List<Entry> entries,
                            Map<UUID, Long> readThrough, List<GroupReminderSource> reminders, UUID creator,
                            List<Member> former, Map<UUID, Long> cleared, Set<UUID> muted, boolean closed,
                            Map<UUID, GroupItemEscrow> items, String creationName, Map<UUID, Integer> maidJoinedAfter,
                            GroupDialogueCycle cycle, Set<UUID> cycleEvents, List<GroupGreetingWave> greetingWaves,
                            boolean createGreeting, Map<GroupMediaOutletPayloads.Kind, Long> outletTempo) {
        private Document {
            outletTempo = outletTempo == null ? Map.of() : Map.copyOf(outletTempo);
            if (outletTempo.values().stream().anyMatch(tick -> tick < 0)) {
                throw new IllegalArgumentException("Invalid group outlet watermark");
            }
            greetingWaves = greetingWaves == null ? List.of() : List.copyOf(greetingWaves);
            cycleEvents = cycleEvents == null ? Set.of() : Set.copyOf(cycleEvents);
            readThrough = readThrough == null ? Map.of() : readThrough;
            reminders = reminders == null ? List.of() : reminders;
            creator = creator == null ? group.members().getFirst().actor().id() : creator;
            creationName = creationName == null ? group.name() : creationName;
            former = former == null ? List.of() : former;
            cleared = cleared == null ? Map.of() : cleared;
            muted = muted == null ? Set.of() : muted;
            items = items == null ? Map.of() : items;
            if (maidJoinedAfter == null) {
                // Legacy documents only prove continuous membership for initial members never recorded as former.
                var joined = new HashMap<UUID, Integer>();
                var departed = former.stream().map(Member::actor).collect(java.util.stream.Collectors.toSet());
                for (Member member : group.members()) {
                    Actor actor = member.actor();
                    if (actor.kind() == Kind.MAID) {
                        joined.put(actor.id(), initial.contains(actor) && !departed.contains(actor) ? 0 : entries.size());
                    }
                }
                maidJoinedAfter = Map.copyOf(joined);
            }
        }

        Document dialogue(GroupDialogueCycle cycle, Set<UUID> events) {
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName, maidJoinedAfter, cycle, events, greetingWaves, createGreeting, outletTempo);
        }

        Document escrow(Map<UUID, GroupItemEscrow> items, List<Entry> entries) {
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName, maidJoinedAfter, cycle, cycleEvents, greetingWaves, createGreeting, outletTempo);
        }

        Document membership(Group group, List<Member> former, Set<UUID> muted, boolean closed) {
            var joined = new HashMap<UUID, Integer>();
            for (Member member : group.members()) {
                Actor actor = member.actor();
                if (actor.kind() == Kind.MAID) {
                    joined.put(actor.id(), maidJoinedAfter.getOrDefault(actor.id(), entries.size()));
                }
            }
            var waves = greetingWaves.stream()
                    .map(wave -> closed || !wave.matches(group) ? wave.invalidate() : wave)
                    .toList();
            var nextCycle = cycle;
            if (cycle != null && cycle.idleText() && cycle.state().active()
                    && (closed || !this.group.members().equals(group.members()))) {
                nextCycle = cycle.advance(State.CANCELLED, cycle.committedThrough());
            }
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName, joined, nextCycle, cycleEvents, waves, createGreeting, outletTempo);
        }

        Document withOutletTempo(Map<GroupMediaOutletPayloads.Kind, Long> next) {
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName, maidJoinedAfter, cycle, cycleEvents, greetingWaves, createGreeting, next);
        }

        Document withGreetings(List<GroupGreetingWave> waves) {
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName, maidJoinedAfter, cycle, cycleEvents, waves, createGreeting, outletTempo);
        }

        Document history(List<Entry> entries, Map<UUID, Long> read, List<GroupReminderSource> pending) {
            return new Document(schema, group, initial, entries, read, pending, creator, former, cleared,
                    muted, closed, items, creationName, maidJoinedAfter, cycle, cycleEvents, greetingWaves, createGreeting, outletTempo);
        }
    }

    private static UUID speechRequest(Entry entry) {
        return entry.message.replyTurn() == null ? entry.request : entry.message.replyTurn();
    }

    private record Entry(UUID request, Message message, List<Mention> mentions,
                         GroupPrivateSharing.Permission privatePermission) {
        Entry(UUID request, Message message, List<Mention> mentions) {
            this(request, message, mentions, null);
        }
        private Entry {
            mentions = mentions == null ? List.of() : mentions;
        }
    }
    private record RequestKey(Actor actor, UUID request) {}
}
