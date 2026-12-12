package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.archive.ArchiveCoverage;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveStore;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveSource;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupPrivateSharingTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void persistedOwnerReplyCanSupplyAnExplicitlyAuthorizedShare() throws Exception {
        var owner = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var permission = new GroupPrivateSharing.Permission(owner, maid, UUID.randomUUID());
        var store = new ArchiveStore(folder.getRoot().toPath());
        var draft = row(ArchiveSource.GROUP_PRIVATE_REPLY, ArchiveRole.MAID);
        store.appendOrCreate(owner, maid.toString(), draft.originWorldId(),
                new ArchiveCoverage(true, List.of("group_private_reply")), draft);
        var persisted = store.findByMessageId(owner, maid.toString(), draft.messageId()).orElseThrow();
        var source = GroupPrivateSharing.selectSource(permission, List.of(persisted), "garden", "", false, 1L);
        assertEquals(permission, source.permission());
        assertEquals("garden", source.text());
        assertTrue(store.findByMessageId(UUID.randomUUID(), maid.toString(), draft.messageId()).isEmpty());
    }

    @Test
    public void privateTextSourcesAndKeywordMatchTheReference() {
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", UUID.randomUUID());
        assertEquals("garden", GroupPrivateSharing.keyword("@Maid Share Private: garden", maid));
        assertNull(GroupPrivateSharing.keyword("share private: ", maid));
        assertTrue(GroupPrivateSharing.isPrivateText(row(ArchiveSource.GROUP_PRIVATE_REPLY, ArchiveRole.MAID)));
        assertTrue(GroupPrivateSharing.isPrivateText(row(ArchiveSource.ONLINE_PHONE_TEXT, ArchiveRole.PLAYER)));
        assertTrue(GroupPrivateSharing.isPrivateText(row(ArchiveSource.VIDEO_CALL_TRANSCRIPT, ArchiveRole.MAID)));
        assertFalse(GroupPrivateSharing.isPrivateText(row(ArchiveSource.MAID_INITIATED_LIFE, ArchiveRole.MAID)));
        assertFalse(GroupPrivateSharing.isPrivateText(row(ArchiveSource.GROUP_PRIVATE_REPLY, ArchiveRole.SYSTEM)));
    }

    @Test
    public void authorityRequiresCurrentOwnerRevisionAndExactAudience() throws Exception {
        UUID groupId = UUID.randomUUID();
        UUID revision = UUID.randomUUID();
        var owner = new Member(Actor.player(UUID.randomUUID()), "Owner", null);
        var friend = new Member(Actor.player(UUID.randomUUID()), "Friend", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", owner.actor().id());
        var outsider = new Member(Actor.player(UUID.randomUUID()), "Outsider", null);
        var group = new Group(groupId, "Group", List.of(owner, friend, maid, outsider));

        var entry = new CompoundTag();
        entry.putUUID("Group", groupId);
        entry.putUUID("Owner", owner.actor().id());
        entry.putUUID("Maid", maid.actor().id());
        entry.putUUID("Revision", revision);
        entry.putBoolean("FriendsOnly", true);
        var members = new ListTag();
        for (Member member : List.of(owner, friend, maid)) {
            var tag = new CompoundTag();
            tag.putUUID("Id", member.actor().id());
            tag.putBoolean("Maid", member.equals(maid));
            members.add(tag);
        }
        entry.put("Members", members);
        var grants = new ListTag();
        grants.add(entry);
        var tag = new CompoundTag();
        tag.put("Grants", grants);
        var data = GroupPrivateSharing.load(tag);
        var permission = new GroupPrivateSharing.Permission(owner.actor().id(), maid.actor().id(), revision);
        GroupPrivateSharing.AudienceAccess trusted = (source, listener, friendsOnly) -> friendsOnly;

        var authorized = new Group(groupId, "Group", List.of(owner, friend, maid));
        assertTrue(data.allows(authorized, authorized.members(), permission, trusted));
        assertFalse(data.allows(group, group.members(), permission, trusted));
        assertTrue(data.allows(group, List.of(friend, maid), permission, trusted));
        assertFalse(data.allows(group, List.of(friend), permission, (source, listener, friendsOnly) -> false));
        assertFalse(data.allows(group, List.of(friend, outsider), permission, trusted));
        assertFalse(new GroupPrivateSharing().allows(group, List.of(friend), permission, trusted));
        var changedOwner = new Member(maid.actor(), maid.name(), friend.actor().id());
        var changedGroup = new Group(groupId, "Group", List.of(owner, friend, changedOwner));
        assertFalse(data.allows(changedGroup, List.of(friend), permission, trusted));
        var staleRevision = new GroupPrivateSharing.Permission(owner.actor().id(), maid.actor().id(), UUID.randomUUID());
        assertFalse(data.allows(group, List.of(friend), staleRevision, trusted));
    }

    private static ArchiveRecord row(ArchiveSource source, ArchiveRole role) {
        return new ArchiveRecord("message", "turn", null, source, role, "garden",
                0L, UUID.randomUUID().toString(), 0L, 0L, List.of(), null);
    }
}
