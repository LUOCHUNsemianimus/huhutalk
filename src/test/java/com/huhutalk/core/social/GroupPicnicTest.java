package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupActivity.Priority;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupPicnicTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void proposalIdentityIsStableAndScopedToGroupMessage() {
        UUID group = UUID.randomUUID();
        UUID proposal = GroupPicnic.proposalId(group, 6);
        assertTrue(proposal.equals(GroupPicnic.proposalId(group, 6)));
        assertFalse(proposal.equals(GroupPicnic.proposalId(group, 7)));
        assertFalse(proposal.equals(GroupPicnic.proposalId(UUID.randomUUID(), 6)));
    }

    @Test public void autonomousOrganizerRequiresGroupAndWorldPermissions() throws IOException {
        UUID owner = UUID.randomUUID();
        var player = new Member(Actor.player(owner), "Owner", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Organizer", owner);
        var group = new Group(UUID.randomUUID(), "Outings", List.of(player, maid));
        var scope = new Scope(owner, maid.actor().id().toString());
        var policy = new SocialPolicyStore(temporary.newFolder().toPath());
        var settings = new GroupChatSchedulingSettings(true, 2, 2, Set.of(group.id()), Set.of(), Set.of(), Map.of());
        var disabledGroup = new GroupChatSchedulingSettings(true, 2, 2, Set.of(group.id()), Set.of(group.id()),
                Set.of(), Map.of());
        var disabledMaid = new GroupChatSchedulingSettings(true, 2, 2, Set.of(group.id()), Set.of(),
                Set.of(maid.actor().id()), Map.of());
        var permission = new ActivityPermissions(true, false);
        policy.setWorld(policy.world().withActivity(Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(permission));
        assertFalse(GroupPicnic.allowsAutonomous(settings, group, maid, policy));

        policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(permission));
        assertTrue(GroupPicnic.allowsAutonomous(settings, group, maid, policy));
        assertFalse(GroupPicnic.allowsAutonomous(settings, group, player, policy));
        assertFalse(GroupPicnic.allowsAutonomous(settings, group,
                new Member(maid.actor(), maid.name(), UUID.randomUUID()), policy));
        assertFalse(GroupPicnic.allowsAutonomous(disabledGroup, group, maid, policy));
        assertFalse(GroupPicnic.allowsAutonomous(disabledMaid, group, maid, policy));
        policy.setWorld(policy.world().withFreeWorld(false));
        assertFalse(GroupPicnic.allowsAutonomous(settings, group, maid, policy));
        policy.setWorld(policy.world().withFreeWorld(true).withActivity(Activity.DAILY));
        assertFalse(GroupPicnic.allowsAutonomous(settings, group, maid, policy));
    }

    @Test public void willingnessRespectsPersonaAndWorkPermission() {
        var eager = new SocialPersona(.5, .5, .5, .5, 1, 0, 1);
        var homebody = new SocialPersona(.5, .5, .5, .5, 0, 1, 0);
        var willingWhenFree = new SocialPersona(.5, .5, .5, .5, .5, .5, .5);
        assertTrue(GroupPicnic.accepts(Priority.FREE, false, eager));
        assertFalse(GroupPicnic.accepts(Priority.FREE, true, homebody));
        assertTrue(GroupPicnic.accepts(Priority.FREE, false, willingWhenFree));
        assertFalse(GroupPicnic.accepts(Priority.WORK, true, willingWhenFree));
        assertFalse(GroupPicnic.accepts(Priority.WORK, false, eager));
        assertTrue(GroupPicnic.accepts(Priority.WORK, true, eager));
        assertFalse(GroupPicnic.accepts(Priority.PLAYER, true, eager));
        assertTrue(GroupPicnic.accepts(Priority.FREE, false, null));
    }
}
