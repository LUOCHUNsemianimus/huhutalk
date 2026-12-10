package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static com.huhutalk.core.social.GroupActivity.Priority.FREE;
import static com.huhutalk.core.social.GroupActivity.Priority.WORK;
import static com.huhutalk.core.social.GroupChatWorldSnapshot.Availability.AVAILABLE;
import static com.huhutalk.core.social.GroupChatWorldSnapshot.Availability.BUSY;
import static com.huhutalk.core.social.GroupChatWorldSnapshot.Availability.DISABLED;
import static com.huhutalk.core.social.GroupChatWorldSnapshot.Availability.UNAVAILABLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GroupChatWorldSnapshotTest {
    @Test
    public void individualStateRequiresOwnerAndOwnerOnlyAudience() {
        var owner = GroupChat.Actor.player(UUID.randomUUID());
        var other = GroupChat.Actor.player(UUID.randomUUID());
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Maid", owner.id());
        var ownerMember = new GroupChat.Member(owner, "Owner", null);
        var otherMember = new GroupChat.Member(other, "Other", null);
        var single = new GroupChat.Group(UUID.randomUUID(), "Single", List.of(ownerMember, maid));
        var shared = new GroupChat.Group(UUID.randomUUID(), "Shared", List.of(ownerMember, maid, otherMember));

        assertTrue(GroupChatWorldSnapshot.ActorState.permits(single, owner, maid));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(single, other, maid));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(single, maid.actor(), maid));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(shared, owner, maid));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(shared, other, maid));
    }

    @Test
    public void outingRequiresPermissionAndCurrentReadiness() {
        var enabled = new SocialPolicyStore.ActivityPermissions(true, false);
        assertEquals(DISABLED, GroupChatWorldSnapshot.WorkState.outing(
                SocialPolicyStore.ActivityPermissions.DISABLED, FREE, false, true).availability());
        assertEquals(BUSY, GroupChatWorldSnapshot.WorkState.outing(enabled, FREE, true, true).availability());
        assertEquals(BUSY, GroupChatWorldSnapshot.WorkState.outing(enabled, WORK, false, true).availability());
        assertEquals(UNAVAILABLE, GroupChatWorldSnapshot.WorkState.outing(enabled, FREE, false, false).availability());
        assertEquals(AVAILABLE, GroupChatWorldSnapshot.WorkState.outing(enabled, FREE, false, true).availability());
    }

    @Test
    public void behaviorKeepsConfiguredTaskSeparateFromCurrentActivity() {
        var working = observation("work", false, WORK);
        var following = observation("work", true, GroupActivity.Priority.PLAYER);
        var resting = observation("rest", false, WORK);

        assertEquals(GroupChatWorldSnapshot.Behavior.WORKING, GroupChatWorldSnapshot.Behavior.observe(working, false, false));
        assertEquals(GroupChatWorldSnapshot.Behavior.FOLLOWING_OWNER, GroupChatWorldSnapshot.Behavior.observe(following, false, true));
        assertEquals(GroupChatWorldSnapshot.Behavior.RESTING, GroupChatWorldSnapshot.Behavior.observe(resting, false, false));

        var hidden = GroupChatWorldSnapshot.ActorState.unknown(GroupChat.Actor.maid(UUID.randomUUID()), "group_visibility", 1);
        assertNull(hidden.taskId());
        assertNull(hidden.followingOwner());
        assertEquals(GroupChatWorldSnapshot.Behavior.UNKNOWN, hidden.behavior());
    }

    private static GroupActivity.Original observation(String schedule,
                                                       boolean following, GroupActivity.Priority priority) {
        var position = new GroupActivity.Place("minecraft:overworld", new GroupActivity.Block(0, 64, 0));
        return new GroupActivity.Original(UUID.randomUUID(), position, "touhou_little_maid:farm",
                schedule, false, false, following, null, 0, null, null, null, priority);
    }
}
