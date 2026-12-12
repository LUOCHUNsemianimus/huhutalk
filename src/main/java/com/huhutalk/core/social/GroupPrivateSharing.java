package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.space.SpaceStore;
import java.time.Duration;
import net.minecraft.world.entity.Entity;
import java.io.IOException;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;

/** Consent is scoped to the authenticated owner, their maid and a named group. */
public final class GroupPrivateSharing extends SavedData {

    private static final int NATURAL_WINDOW = 24;
    private static final long NATURAL_MAX_AGE = Duration.ofDays(7).toMillis();

    public enum Audience { OFF, FRIENDS, FRIENDS_AND_STRANGERS }

    public record Option(UUID group, String groupName, UUID maid, String maidName, Audience audience) {}
    public record Options(List<Option> rows, UUID nextGroup) {
        public Options { rows = List.copyOf(rows); }
    }

    private record Scope(UUID group, UUID owner, UUID maid) {}
    private record Grant(UUID revision, Audience audience, Set<Actor> approvedMembers) {}
    record Permission(UUID owner, UUID maid, UUID revision) {}

    record Source(Permission permission, String text) {}

    private final Map<Scope, Grant> grants = new HashMap<>();

    private static GroupPrivateSharing get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                GroupPrivateSharing::load, GroupPrivateSharing::new,
                "huhutalk_group_private_sharing");
    }

    public static Options options(ServerPlayer owner, UUID after) throws IOException {
        var server = owner.getServer();
        var groups = GroupChatService.store(server).groups(Actor.player(owner.getUUID()), null, after);
        var rows = new ArrayList<Option>();
        int count = Math.min(groups.size(), GroupChat.PAGE_SIZE);
        for (Group group : groups.subList(0, count)) {
            for (Member member : group.members()) {
                if (!owner.getUUID().equals(member.owner())) continue;
                var grant = get(server).grants.get(new Scope(group.id(), owner.getUUID(), member.actor().id()));
                rows.add(new Option(group.id(), group.name(), member.actor().id(), member.name(),
                        grant == null ? Audience.OFF : grant.audience()));
            }
        }
        return new Options(rows, groups.size() > count ? groups.get(count - 1).id() : null);
    }

    public static void set(ServerPlayer player, UUID groupId, UUID maid, Audience audience) throws IOException {
        var server = player.getServer();
        UUID owner = player.getUUID();
        var group = GroupChatService.store(server).group(groupId);
        Member member = group == null ? null : group.member(Actor.maid(maid));
        if (server.getPlayerList().getPlayer(owner) != player || member == null
                || group.member(Actor.player(owner)) == null || !owner.equals(member.owner())) {
            throw new IllegalArgumentException("Group sharing scope unavailable");
        }
        if (audience != Audience.OFF && (!MaidModPresence.isLoaded()
                || MaidGroupChatMembers.findIdentifiedMaid(server, member) == null)) {
            throw new IllegalArgumentException("Group sharing maid unavailable");
        }
        var data = get(server);
        var scope = new Scope(groupId, owner, maid);
        if (audience == Audience.OFF) data.grants.remove(scope);
        else data.grants.put(scope, new Grant(UUID.randomUUID(), audience, actors(group)));
        data.setDirty();
    }

    static void membershipChanged(MinecraftServer server, UUID group, Group current) {
        var data = get(server);
        var currentActors = current == null ? Set.<Actor>of() : actors(current);
        var iterator = data.grants.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var scope = entry.getKey();
            if (!scope.group().equals(group)) continue;
            var grant = entry.getValue();
            if (!currentActors.containsAll(grant.approvedMembers())) {
                iterator.remove();
                data.setDirty();
            }
        }
    }

    private static Set<Actor> actors(Group group) {
        return group.members().stream().map(Member::actor).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    // Adapted from HuhuTalk 57cad05 (Apache-2.0, see NOTICE).
    static String keyword(String text, Member maid) {
        String mention = GroupChat.mentionText(maid);
        if (text.startsWith(mention)) text = text.substring(mention.length()).stripLeading();
        for (String prefix : List.of("分享私聊：", "分享私聊:", "share private:")) {
            if (!text.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
            String key = text.substring(prefix.length()).strip();
            return key.isEmpty() || key.length() > 100 ? null : key;
        }
        return null;
    }

    static Source retrieve(MinecraftServer server, Group group, Member maid, Entity entity,
                           Actor requester, List<Member> audience, String key, String topic, boolean opening)
            throws IOException {
        var current = GroupChatService.store(server).group(group.id());
        if (current == null || maid.owner() == null || entity == null
                || !maid.equals(current.member(maid.actor()))) return null;
        if ((key != null && !Actor.player(maid.owner()).equals(requester))
                || MaidGroupChatMembers.findIdentifiedMaid(server, maid) != entity) return null;
        var scope = new Scope(group.id(), maid.owner(), maid.actor().id());
        var grant = get(server).grants.get(scope);
        if (grant == null) return null;
        var permission = new Permission(scope.owner(), scope.maid(), grant.revision());
        if (!allows(server, current, audience, permission)) return null;
        try {
            var page = ArchiveService.query(server, scope.owner(), scope.maid().toString(), 0, 1, null, key);
            if (page.totalMatching() == 0) return null;
            int limit = key == null ? NATURAL_WINDOW : 16;
            var recent = ArchiveService.query(server, scope.owner(), scope.maid().toString(),
                    Math.max(0, page.totalMatching() - limit), limit, null, key);
            return selectSource(permission, recent.records(), key, topic, opening, System.currentTimeMillis());
        } catch (ArchiveException failure) {
            throw new IOException("Could not read the authorized private archive", failure);
        }
    }

    static Source selectSource(Permission permission, List<ArchiveRecord> records, String key,
                               String topic, boolean opening, long now) {
        long cutoff = now - NATURAL_MAX_AGE;
        ArchiveRecord best = null;
        int bestScore = -1;
        for (int i = records.size() - 1; i >= 0; i--) {
            var record = records.get(i);
            if (!isPrivateText(record)) continue;
            if (key != null) return new Source(permission, record.text());
            if (record.recordedAtEpochMillis() < cutoff) continue;
            int score = GroupChatSelection.topicOverlap(topic, record.text());
            if ((score > 0 || opening) && score > bestScore) {
                best = record;
                bestScore = score;
            }
        }
        if (best != null) return new Source(permission, best.text());
        return null;
    }

    static boolean isPrivateText(ArchiveRecord record) {
        return (record.source() == ArchiveSource.ONLINE_PHONE_TEXT || record.source() == ArchiveSource.VIDEO_CALL_TRANSCRIPT
                || record.source() == ArchiveSource.GROUP_PRIVATE_REPLY)
                && (record.role() == ArchiveRole.PLAYER || record.role() == ArchiveRole.MAID)
                && !record.text().isBlank() && record.text().length() <= GroupChat.MAX_TEXT;
    }

    static boolean allows(MinecraftServer server, Group group, List<Member> audience, Permission permission)
            throws IOException {
        return get(server).allows(group, audience, permission,
                (owner, principal, friendsOnly) -> SpaceStore.allowsPrivateGroupAudience(
                        server, owner, principal, friendsOnly));
    }

    @FunctionalInterface
    interface AudienceAccess {
        boolean allows(UUID owner, UUID principal, boolean friendsOnly) throws IOException;
    }

    boolean allows(Group group, List<Member> audience, Permission permission, AudienceAccess access)
            throws IOException {
        var grant = grants.get(new Scope(group.id(), permission.owner(), permission.maid()));
        var maid = group.member(Actor.maid(permission.maid()));
        if (grant == null || !grant.revision().equals(permission.revision()) || maid == null
                || !permission.owner().equals(maid.owner()) || group.member(Actor.player(permission.owner())) == null) {
            return false;
        }
        for (Member listener : audience) {
            if (!listener.equals(group.member(listener.actor())) || !grant.approvedMembers().contains(listener.actor())) {
                return false;
            }
            UUID principal = listener.actor().kind() == Kind.PLAYER ? listener.actor().id() : listener.owner();
            if (!access.allows(permission.owner(), principal,
                    grant.audience() == Audience.FRIENDS)) return false;
        }
        return true;
    }

    @Override public CompoundTag save(CompoundTag tag) {
        var saved = new ListTag();
        grants.forEach((scope, grant) -> {
            var entry = new CompoundTag();
            entry.putUUID("Group", scope.group());
            entry.putUUID("Owner", scope.owner());
            entry.putUUID("Maid", scope.maid());
            entry.putUUID("Revision", grant.revision());
            entry.putBoolean("FriendsOnly", grant.audience() == Audience.FRIENDS);
            var members = new ListTag();
            for (Actor actor : grant.approvedMembers()) {
                var member = new CompoundTag();
                member.putUUID("Id", actor.id());
                member.putBoolean("Maid", actor.kind() == Kind.MAID);
                members.add(member);
            }
            entry.put("Members", members);
            saved.add(entry);
        });
        tag.put("Grants", saved);
        return tag;
    }

    static GroupPrivateSharing load(CompoundTag tag) {
        var data = new GroupPrivateSharing();
        for (Tag saved : tag.getList("Grants", Tag.TAG_COMPOUND)) {
            if (saved instanceof CompoundTag entry && entry.hasUUID("Group") && entry.hasUUID("Owner")
                    && entry.hasUUID("Maid") && entry.hasUUID("Revision")
                    && entry.contains("FriendsOnly", Tag.TAG_BYTE)) {
                var approvedMembers = new java.util.HashSet<Actor>();
                for (Tag savedMember : entry.getList("Members", Tag.TAG_COMPOUND)) {
                    if (savedMember instanceof CompoundTag member && member.hasUUID("Id")
                            && member.contains("Maid", Tag.TAG_BYTE)) {
                        approvedMembers.add(member.getBoolean("Maid")
                                ? Actor.maid(member.getUUID("Id")) : Actor.player(member.getUUID("Id")));
                    }
                }
                data.grants.put(new Scope(entry.getUUID("Group"), entry.getUUID("Owner"), entry.getUUID("Maid")),
                        new Grant(entry.getUUID("Revision"), entry.getBoolean("FriendsOnly")
                                ? Audience.FRIENDS : Audience.FRIENDS_AND_STRANGERS, Set.copyOf(approvedMembers)));
            }
        }
        return data;
    }
}
