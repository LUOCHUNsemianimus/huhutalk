package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupPlanPageTest {
    @Test
    public void rhythmRequiresMaidMembership() {
        UUID owner = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        var player = new GroupChat.Member(GroupChat.Actor.player(owner), "Owner", null);
        var friend = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Friend", null);
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Maid", owner);

        assertFalse(GroupPlanPage.hasMaid(new GroupChat.Group(group, "Team", List.of(player, friend))));
        assertTrue(GroupPlanPage.hasMaid(new GroupChat.Group(group, "Team", List.of(player, friend, maid))));
    }
}
