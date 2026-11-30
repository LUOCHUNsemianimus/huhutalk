package com.huhutalk.core.social;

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
import com.huhutalk.core.voice.VoiceAudioInfo;

import com.huhutalk.core.social.GroupItemEscrow.Stage;
import com.huhutalk.network.GroupChatPayloads.Summary;
import com.huhutalk.network.GroupChatPayloads.Notice;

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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Server-thread-only store with one atomically replaced document per group. */
final class GroupChatStore {
    private static final Gson JSON = new Gson();
    private final Path root;

    GroupChatStore(Path worldRoot) {
        root = worldRoot.resolve("huhutalk_group_chat");
    }

    Updated create(Member creator, UUID request, String name, List<Actor> selected,
                 Function<Actor, Member> authorize) throws IOException {
        return create(creator, request, name, selected, authorize, false);
    }

    Updated create(Member creator, UUID request, String name, List<Actor> selected,
                   Function<Actor, Member> authorize, boolean autoName) throws IOException {
        boolean automatic = autoName && name.isBlank();
        if (!automatic) GroupChat.requireText(name, GroupChat.MAX_NAME);
        if (creator.actor().kind() != Kind.PLAYER || selected.isEmpty()
                || selected.size() >= GroupChat.MAX_MEMBERS || selected.contains(creator.actor())
                || new HashSet<>(selected).size() != selected.size()) {
            throw new IllegalArgumentException("Invalid group selection");
        }
        UUID id = UUID.nameUUIDFromBytes(("huhutalk:group:" + creator.actor().id() + ":" + request)
                .getBytes(StandardCharsets.UTF_8));
        Document existing = load(id);
        if (existing != null) {
            if (!creator.actor().id().equals(existing.creator)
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
        write(new Document(1, group, List.copyOf(selected), List.of(), Map.of(), List.of(),
                creator.actor().id(), List.of(), Map.of(), Set.of(), false, Map.of(), name));
        return new Updated(group, true);
    }

    /** Re-adding the same authorized maid leaves membership unchanged. */
    Updated addMaids(UUID player, UUID id, List<Actor> selected, Function<Actor, Member> authorize) throws IOException {
        if (selected.stream().anyMatch(actor -> actor.kind() != Kind.MAID)) {
            throw new IllegalArgumentException("Invalid maid selection");
        }
        return invite(player, id, selected, authorize);
    }

    Updated invite(UUID player, UUID id, List<Actor> selected, Function<Actor, Member> authorize) throws IOException {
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
        write(document.membership(group, document.former, document.muted, false));
        return new Updated(group, true);
    }

    Group remove(UUID id, Actor player, Actor target) throws IOException {
        Document document = require(id, player, null);
        boolean leaving = player.equals(target);
        if (!leaving && !document.group.members().getFirst().actor().equals(player)) {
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
        if (renameGroup && !group.members().getFirst().actor().equals(player)) {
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
                document.former, cleared, document.muted, false, document.items, document.creationName));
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
            Message latest = document.entries.size() <= cleared ? null : document.entries.getLast().message;
            long activity = latest == null ? Files.getLastModifiedTime(file(document.group.id())).toMillis()
                    : latest.timestampMillis();
            int read = Math.toIntExact(document.readThrough.getOrDefault(actor.id(), 0L));
            int unread = 0;
            for (int i = read; i < document.entries.size(); i++) {
                if (!document.entries.get(i).message.sender().equals(actor)) unread++;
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
        int floor = actor.kind() == Kind.PLAYER ? Math.toIntExact(document.cleared.getOrDefault(actor.id(), 0L)) : 0;
        if (end <= floor) return new Page(document.group, List.of(), false);
        int start = Math.max(floor, end - GroupChat.PAGE_SIZE);
        var messages = document.entries.subList(start, end).stream().map(Entry::message).toList();
        return new Page(document.group, messages, start > floor);
    }

    Group group(UUID id) throws IOException {
        Document document = load(id);
        return document == null || document.closed ? null : document.group;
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

    Sent sendMedia(UUID group, Actor actor, UUID request, MessageType type, String caption, byte[] bytes)
            throws IOException {
        var document = require(group, actor, null);
        UUID attachment = GroupItemEscrow.id(group, actor, request);
        if (!type.media() || document.items.containsKey(attachment)) {
            throw new IllegalArgumentException("Invalid group media request");
        }
        var asset = mediaPath(group, attachment);
        for (var entry : document.entries) {
            var prior = entry.message;
            if (!entry.request.equals(request) || !prior.sender().equals(actor)) continue;
            if (prior.type() != type || !prior.text().equals(caption) || !Arrays.equals(mediaBytes(asset), bytes)) {
                throw new IllegalStateException("Conflicting group media request");
            }
            boolean cleared = prior.sequence() <= document.cleared.getOrDefault(actor.id(), 0L);
            return new Sent(document.group, cleared ? null : prior, false, false, Set.of(), document.muted);
        }
        var message = new Message(document.entries.size() + 1L, actor, caption, System.currentTimeMillis(), type, attachment);
        PlayerImageMessageProtocol.requireSize(bytes.length);
        if (type == MessageType.VOICE) VoiceAudioInfo.parseWav(bytes);
        else ArchiveAssetStore.validatePngBytes(bytes);
        var entries = new ArrayList<>(document.entries);
        entries.add(new Entry(request, message, List.of()));
        Files.createDirectories(asset.getParent());
        Path temp = Files.createTempFile(asset.getParent(), ".media-", ".tmp");
        try {
            Files.write(temp, bytes);
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temp, asset, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try {
                write(document.history(entries, document.readThrough, document.reminders));
            } catch (IOException failure) {
                try {
                    Files.deleteIfExists(asset);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return new Sent(document.group, message, true, false, Set.of(), document.muted);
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
                text, slots, selected, stacks, Stage.PREPARED, null);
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
        replaceItem(document, item.id(), item.advance(Stage.OPEN, null), entries);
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
        Document document = require(id, actor, owner);
        Objects.requireNonNull(request);
        GroupChat.requireText(text, GroupChat.MAX_TEXT);
        mentions = List.copyOf(mentions);
        for (Entry entry : document.entries) {
            if (entry.request.equals(request) && entry.message.sender().equals(actor)) {
                if (entry.message.type() != MessageType.TEXT || !entry.message.text().equals(text)
                        || !entry.mentions.equals(mentions)) {
                    throw new IllegalStateException("Conflicting group message request");
                }
                boolean cleared = actor.kind() == Kind.PLAYER
                        && entry.message.sequence() <= document.cleared.getOrDefault(actor.id(), 0L);
                return new Sent(document.group, cleared ? null : entry.message, false, false, Set.of(), document.muted);
            }
        }
        if (document.items.containsKey(GroupItemEscrow.id(id, actor, request))) {
            throw new IllegalStateException("Conflicting group item request");
        }
        Set<Actor> targets = validateMentions(document.group, actor, text, mentions);
        Message message = new Message(document.entries.size() + 1L, actor, text, System.currentTimeMillis());
        ArrayList<Entry> entries = new ArrayList<>(document.entries);
        entries.add(new Entry(request, message, mentions));
        List<GroupReminderSource> added = GroupReminderSource.detect(document.group, message, targets);
        List<GroupReminderSource> pending = new ArrayList<>(document.reminders);
        pending.removeIf(source -> source.expired(message.timestampMillis())
                || source.resolvedBy(message, document.entries.get((int) source.sequence() - 1).message));
        pending.addAll(added);
        write(document.history(entries, document.readThrough, pending));
        return new Sent(document.group, message, true, !added.isEmpty(), targets, document.muted);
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

    private Document load(UUID id) throws IOException {
        try {
            String data = Files.readString(file(id));
            Document doc = JSON.fromJson(data, Document.class);
            if (doc == null || doc.schema != 1 || !id.equals(doc.group.id())
                    || doc.group.members().getFirst().actor().kind() != Kind.PLAYER
                    || doc.initial.isEmpty()) {
                throw new IllegalArgumentException("Invalid group document");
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
                } else if (entry.message.type().media() && (entry.message.sender().kind() != Kind.PLAYER
                        || !entry.message.attachment().equals(GroupItemEscrow.id(id, entry.message.sender(), entry.request)))) {
                    throw new IllegalArgumentException("Invalid group media timeline");
                }
            }
            for (var stored : doc.items.entrySet()) {
                var item = stored.getValue();
                if (!stored.getKey().equals(item.id()) || !known.contains(item.sender())
                        || !item.id().equals(GroupItemEscrow.id(id, item.sender(), item.request()))
                        || (item.stage() != Stage.PREPARED) != publishedItems.contains(item.id())) {
                    throw new IllegalArgumentException("Invalid group item state");
                }
            }
            long latest = sequence;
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

    private Path file(UUID id) {
        return root.resolve(id.toString() + ".json");
    }

    private void write(Document document) throws IOException {
        Files.createDirectories(root);
        Path temp = Files.createTempFile(root, ".group-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(document));
            if (!document.items.isEmpty()) {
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

    record Page(Group group, List<Message> messages, boolean more) {}
    record Sent(Group group, Message message, boolean appended, boolean reminderAdded,
                Set<Actor> targets, Set<UUID> muted) {}
    record Options(long cleared, long latest, boolean muted, List<Member> former) {}
    record ReminderPage(Group group, List<GroupReminderSource> sources, Set<UUID> muted) {}
    record Updated(Group group, boolean changed) {}
    private record Document(int schema, Group group, List<Actor> initial, List<Entry> entries,
                            Map<UUID, Long> readThrough, List<GroupReminderSource> reminders, UUID creator,
                            List<Member> former, Map<UUID, Long> cleared, Set<UUID> muted, boolean closed,
                            Map<UUID, GroupItemEscrow> items, String creationName) {
        private Document {
            readThrough = readThrough == null ? Map.of() : readThrough;
            reminders = reminders == null ? List.of() : reminders;
            creator = creator == null ? group.members().getFirst().actor().id() : creator;
            creationName = creationName == null ? group.name() : creationName;
            former = former == null ? List.of() : former;
            cleared = cleared == null ? Map.of() : cleared;
            muted = muted == null ? Set.of() : muted;
            items = items == null ? Map.of() : items;
        }

        Document escrow(Map<UUID, GroupItemEscrow> items, List<Entry> entries) {
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName);
        }

        Document membership(Group group, List<Member> former, Set<UUID> muted, boolean closed) {
            return new Document(schema, group, initial, entries, readThrough, reminders, creator, former, cleared,
                    muted, closed, items, creationName);
        }

        Document history(List<Entry> entries, Map<UUID, Long> read, List<GroupReminderSource> pending) {
            return new Document(schema, group, initial, entries, read, pending, creator, former, cleared,
                    muted, closed, items, creationName);
        }
    }

    private record Entry(UUID request, Message message, List<Mention> mentions) {
        private Entry {
            mentions = mentions == null ? List.of() : mentions;
        }
    }
    private record RequestKey(Actor actor, UUID request) {}
}
