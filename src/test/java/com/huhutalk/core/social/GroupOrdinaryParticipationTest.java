package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Change;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import java.util.List;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class GroupOrdinaryParticipationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void creatorWritesVersionedScopeAndMembersCanOnlyRead() throws Exception {
        var root = temporary.newFolder().toPath();
        var owner = Actor.player(UUID.randomUUID());
        var player = Actor.player(UUID.randomUUID());
        var maid = Actor.maid(UUID.randomUUID());
        var group = new Group(UUID.randomUUID(), "Group", List.of(
                new Member(owner, "Owner", null), new Member(player, "Player", null),
                new Member(maid, "Maid", player.id())));
        var initial = GroupChatSchedulingSettings.ordinaryScope(root, group.id());
        assertEquals(0, initial.version());
        assertNull(initial.mode());
        var select = new Change(0, OrdinaryMode.SELECTED, List.of(maid.id()));
        assertFalse(GroupChatService.applyOrdinaryChange(group, player, root, null));
        assertThrows(SecurityException.class, () -> GroupChatService.applyOrdinaryChange(group, player, root, select));
        assertThrows(SecurityException.class, () -> GroupChatService.applyOrdinaryChange(
                group, Actor.player(UUID.randomUUID()), root, null));
        assertThrows(IllegalArgumentException.class, () -> GroupChatService.applyOrdinaryChange(
                group, owner, root, new Change(0, OrdinaryMode.SELECTED, List.of(player.id()))));
        assertTrue(GroupChatService.applyOrdinaryChange(group, owner, root, select));
        assertThrows(IllegalStateException.class, () -> GroupChatService.applyOrdinaryChange(group, owner, root, select));
        assertEquals(new GroupChatSchedulingSettings.OrdinaryScope(1, OrdinaryMode.SELECTED, List.of(maid.id())),
                GroupChatSchedulingSettings.ordinaryScope(root, group.id()));
        GroupChatService.applyOrdinaryChange(group, owner, root, new Change(1, OrdinaryMode.ALL, List.of()));
        GroupChatService.applyOrdinaryChange(group, owner, root, new Change(2, OrdinaryMode.SMART, List.of()));
        assertEquals(new GroupChatSchedulingSettings.OrdinaryScope(3, OrdinaryMode.SMART, List.of()),
                GroupChatSchedulingSettings.ordinaryScope(root, group.id()));
    }
}
