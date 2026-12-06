package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class GroupTeamRolesTest {
    @Test
    public void resolvesExactNamesAndUsesValidatedMentionsToDisambiguate() {
        var owner = UUID.randomUUID();
        var player = new Member(Actor.player(owner), "Owner", null);
        var first = new Member(Actor.maid(UUID.randomUUID()), "Field Worker", owner);
        var second = new Member(Actor.maid(UUID.randomUUID()), "Field Worker", owner);
        var group = new Group(UUID.randomUUID(), "Team", List.of(player, first, second));
        var byName = GroupTeamRoles.Request.parse("【不限感知】职责 Field Worker 采集");
        assertEquals(GroupTeamRoles.Role.GATHERER, byName.role());
        assertEquals(first, byName.target(new Group(group.id(), group.name(), List.of(player, first)), List.of(), Set.of()));
        assertNull(byName.target(group, List.of(), Set.of()));

        var byMention = GroupTeamRoles.Request.parse(GroupChat.mentionText(second) + " 请改为护卫");
        assertEquals(GroupTeamRoles.Role.GUARD, byMention.role());
        assertEquals(second, byMention.target(group, List.of(new Mention(second.actor(), 0)), Set.of(second.actor())));
        assertNull(byMention.target(group, List.of(new Mention(second.actor(), 0)), Set.of(first.actor())));
        assertEquals(GroupTeamRoles.Role.AUTO, GroupTeamRoles.Request.parse("role Field Worker auto").role());
        assertNull(GroupTeamRoles.Request.parse("Field Worker 是不是适合当护卫？"));
    }
}
