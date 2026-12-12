package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.GroupChatIdentityProjection.Identity;
import com.huhutalk.core.social.GroupChatIdentityProjection.Role;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.GroupChatWorldSnapshot.Availability;
import com.huhutalk.core.social.GroupChatWorldSnapshot.Behavior;
import com.huhutalk.core.social.GroupChatWorldSnapshot.Readiness;
import com.huhutalk.integration.maid.MaidActivityObservation;
import net.minecraft.nbt.CompoundTag;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class GroupChatWorldSnapshotTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void projectsObservedBehaviorInPriorityOrder() {
        var rest = MaidActivityObservation.Schedule.REST;
        var work = MaidActivityObservation.Schedule.WORK;
        var idle = MaidActivityObservation.Schedule.OTHER;
        var allowed = new ActivityPermissions(true, true);
        String task = "touhou_little_maid:farm";
        var resting = GroupChatWorldSnapshot.project(
                new MaidActivityObservation(task, true, rest, true, true, true, true), allowed, true);
        assertEquals(Behavior.RESTING, resting.behavior());
        assertEquals(Readiness.BUSY, resting.readiness());
        assertEquals(Behavior.SITTING, GroupChatWorldSnapshot.project(
                new MaidActivityObservation(task, true, work, true, true, false, false), allowed, true).behavior());
        assertEquals(Behavior.FOLLOWING_OWNER, GroupChatWorldSnapshot.project(
                new MaidActivityObservation(task, true, work, false, true, false, false), allowed, true).behavior());
        assertEquals(Behavior.WORKING, GroupChatWorldSnapshot.project(
                new MaidActivityObservation(task, true, work, false, false, false, true), allowed, true).behavior());
        assertEquals(Behavior.OCCUPIED, GroupChatWorldSnapshot.project(
                new MaidActivityObservation(task, true, work, false, false, true, false), allowed, true).behavior());
        assertEquals(Behavior.OCCUPIED, GroupChatWorldSnapshot.project(
                new MaidActivityObservation(null, false, work, false, false, false, true), allowed, true).behavior());
        var configured = GroupChatWorldSnapshot.project(
                new MaidActivityObservation(task, true, idle, false, false, false, false), allowed, true);
        assertEquals(task, configured.taskId());
        assertEquals(Behavior.IDLE, configured.behavior());
        assertEquals(Readiness.READY, configured.readiness());
    }

    @Test
    public void permissionsAndKnownPlayerMovementConstrainAvailability() {
        var work = MaidActivityObservation.Schedule.WORK;
        var current = new MaidActivityObservation("touhou_little_maid:farm", true, work, false, false, false, false);
        var disabled = GroupChatWorldSnapshot.project(current, ActivityPermissions.DISABLED, false);
        assertEquals(Availability.DISABLED, disabled.teamWork().availability());
        assertEquals(Availability.DISABLED, disabled.autonomousOuting().availability());
        assertEquals(Availability.DISABLED, disabled.pauseWork().availability());

        var allowed = new ActivityPermissions(true, true);
        var working = GroupChatWorldSnapshot.project(current, allowed, true);
        assertEquals(Availability.UNKNOWN, working.teamWork().availability());
        assertEquals(Availability.UNKNOWN, working.autonomousOuting().availability());
        assertEquals(Availability.AVAILABLE, working.pauseWork().availability());
        assertEquals(Availability.BUSY, GroupChatWorldSnapshot.project(
                current, new ActivityPermissions(true, false), true).autonomousOuting().availability());

        var moving = GroupChatWorldSnapshot.project(
                new MaidActivityObservation(null, false, work, false, false, true, false), allowed, true);
        assertEquals(Availability.BUSY, moving.autonomousOuting().availability());
        assertEquals(Availability.BUSY, moving.pauseWork().availability());
    }

    @Test
    public void projectsSavedGroupIdentityAndTextOverride() throws Exception {
        var root = temporary.newFolder().toPath();
        var player = member("Alex", null);
        var first = member("Maid", player.actor().id());
        var second = member("Maid", player.actor().id());
        var group = saveGroup(root, player, first, second);
        Files.writeString(root.resolve("huhutalk_group_scheduling.json"), """
                {"playerRounds":3,"autonomousRounds":2,"textProfile":{"participants":2,"repliesPerParticipant":1}}
                """);
        var settings = GroupChatSchedulingSettings.load(root, false);
        var world = new SocialPolicyStore(root).world();
        var before = GroupChatWorldSnapshot.groupState(group, settings, world, first.actor());
        assertEquals(new GroupChat.Scheduling(false, 3, 2), before.scheduling());
        assertEquals(new GroupChat.TextProfileSnapshot(new GroupChat.TextProfile(2, 1),
                GroupChat.TextProfileSource.WORLD_DEFAULT, false), before.textProfile());

        var override = new GroupChat.TextProfile(1, 3);
        GroupChatSchedulingSettings.updateTextOverride(root, group.id(), before.textProfile(), override);
        var after = GroupChatWorldSnapshot.groupState(group, GroupChatSchedulingSettings.load(root, false),
                world, second.actor());
        assertEquals(group.id(), after.groupId());
        assertEquals("Workshop", after.groupName());
        assertEquals(before.scheduling(), after.scheduling());
        assertEquals(new GroupChat.TextProfileSnapshot(override, GroupChat.TextProfileSource.GROUP_OVERRIDE, false),
                after.textProfile());
        assertEquals(List.of(new Identity(player.actor(), "Alex", Role.PLAYER),
                new Identity(first.actor(), "Maid", Role.SELF),
                new Identity(second.actor(), "Maid", Role.OTHER_MAID)), before.participants());
        assertEquals(List.of(new Identity(player.actor(), "Alex", Role.PLAYER),
                new Identity(first.actor(), "Maid", Role.OTHER_MAID),
                new Identity(second.actor(), "Maid", Role.SELF)), after.participants());
    }

    @Test
    public void exposesSavedWorldPermissionsOnlyInActiveFreeWorld() throws Exception {
        var root = temporary.newFolder().toPath();
        var player = member("Alex", null);
        var first = member("First", player.actor().id());
        var second = member("Second", player.actor().id());
        var group = saveGroup(root, player, first, second);
        var settings = GroupChatSchedulingSettings.load(root, true);
        var store = new SocialPolicyStore(root);
        var permissions = new ActivityPermissions(true, true);
        var policy = store.world().withActivity(Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(permissions).withTeamRecruitment(true);

        for (var activity : Activity.values()) {
            store.setWorld(policy.withActivity(activity));
            var persisted = new SocialPolicyStore(root).world();
            var snapshot = GroupChatWorldSnapshot.groupState(group, settings, persisted, first.actor());
            assertEquals(activity, snapshot.activity());
            assertTrue(snapshot.teamRecruitment());
            assertEquals(permissions, persisted.activities());
            assertEquals(activity == Activity.ACTIVE ? permissions : ActivityPermissions.DISABLED,
                    snapshot.worldActivities());
        }

        store.setWorld(policy.withFreeWorld(false).withTeamRecruitment(false));
        var snapshot = GroupChatWorldSnapshot.groupState(group, settings,
                new SocialPolicyStore(root).world(), first.actor());
        assertEquals(Activity.ACTIVE, snapshot.activity());
        assertFalse(snapshot.teamRecruitment());
        assertEquals(ActivityPermissions.DISABLED, snapshot.worldActivities());
    }

    @Test
    public void actorVisibilityRequiresTheSoleOwnerAndMatchingMember() throws Exception {
        var root = temporary.newFolder().toPath();
        var owner = member("Owner", null);
        var maid = member("Maid", owner.actor().id());
        var otherMaid = member("Other", owner.actor().id());
        var group = saveGroup(root, owner, maid, otherMaid);
        assertTrue(GroupChatWorldSnapshot.ActorState.permits(group, owner.actor(), maid));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(group, otherMaid.actor(), maid));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(group, owner.actor(),
                new GroupChat.Member(maid.actor(), maid.name(), UUID.randomUUID())));
        assertFalse(GroupChatWorldSnapshot.ActorState.permits(group, owner.actor(), member("Missing", owner.actor().id())));
    }

    @Test
    public void deniedAudienceDoesNotResolveAnEntityOrReadObservation() {
        var owner = member("Owner", null);
        var other = member("Other", null);
        var maid = member("Maid", owner.actor().id());
        var group = new GroupChat.Group(UUID.randomUUID(), "Single", List.of(owner, maid));
        var shared = new GroupChat.Group(UUID.randomUUID(), "Shared", List.of(owner, maid, other));
        Supplier<Object> noLookup = () -> { throw new AssertionError("Entity lookup on denied access"); };

        assertDenied("group_visibility", false, group, owner.actor(), maid, new Object(), noLookup);
        assertDenied("group_visibility", true, group, other.actor(), maid, new Object(), noLookup);
        assertDenied("group_visibility", true, shared, owner.actor(), maid, new Object(), noLookup);
    }

    @Test
    public void requiresCurrentDeliveryEntityAndContactOwnershipBeforeObserving() {
        var owner = member("Owner", null);
        var maid = member("Maid", owner.actor().id());
        var group = new GroupChat.Group(UUID.randomUUID(), "Single", List.of(owner, maid));
        var current = new Object();

        assertDenied("live_actor_unavailable", true, group, owner.actor(), maid, new Object(), () -> current);
        // Delivery stops resolving the maid when her live ownership no longer matches.
        assertDenied("live_actor_unavailable", true, group, owner.actor(), maid, current, () -> null);
        for (String contactOwner : java.util.Arrays.asList(null, UUID.randomUUID().toString())) {
            assertUnknown("maid_contact_book", maid, GroupChatWorldSnapshot.readActor(
                    true, group, owner.actor(), maid, current, () -> current, () -> contactOwner,
                    entity -> { throw new AssertionError("Observation with missing or changed contact owner"); }));
        }

        long before = System.currentTimeMillis();
        var state = GroupChatWorldSnapshot.readActor(true, group, owner.actor(), maid, current,
                () -> current, () -> owner.actor().id().toString(), entity -> {
                    assertSame(current, entity);
                    var unknown = new GroupChatWorldSnapshot.WorkState(
                            GroupChatWorldSnapshot.Availability.UNKNOWN, "activity_source_unavailable");
                    return new GroupChatWorldSnapshot.ActorObservation(GroupChatWorldSnapshot.Readiness.UNKNOWN,
                            null, GroupChatWorldSnapshot.Behavior.UNKNOWN, null, unknown, unknown, unknown);
                });
        assertUnknown("activity_source_unavailable", maid, state);
        assertTrue(state.observedAtMillis() >= before);
        assertTrue(state.observedAtMillis() <= System.currentTimeMillis());
    }

    private static void assertDenied(String reason, boolean serverThread, GroupChat.Group group,
                                     GroupChat.Actor requester, GroupChat.Member maid, Object entity,
                                     Supplier<Object> replyContact) {
        assertUnknown(reason, maid, GroupChatWorldSnapshot.readActor(
                serverThread, group, requester, maid, entity, replyContact,
                () -> { throw new AssertionError("Contact lookup on denied access"); },
                value -> { throw new AssertionError("Observation on denied access"); }));
    }

    private static void assertUnknown(String reason, GroupChat.Member maid, GroupChatWorldSnapshot.ActorState state) {
        assertEquals(maid.actor(), state.actor());
        assertEquals(GroupChatWorldSnapshot.Readiness.UNKNOWN, state.readiness());
        assertEquals(GroupChatWorldSnapshot.Behavior.UNKNOWN, state.behavior());
        assertNull(state.taskId());
        assertNull(state.followingOwner());
        var unknown = new GroupChatWorldSnapshot.WorkState(GroupChatWorldSnapshot.Availability.UNKNOWN, reason);
        assertEquals(unknown, state.teamWork());
        assertEquals(unknown, state.autonomousOuting());
        assertEquals(unknown, state.pauseWork());
    }

    private static GroupChat.Group saveGroup(Path root, GroupChat.Member player, GroupChat.Member first,
                                             GroupChat.Member second) throws Exception {
        var members = Map.of(first.actor(), first, second.actor(), second);
        var created = new GroupChatStore(root).create(player, UUID.randomUUID(), "Workshop",
                List.of(first.actor(), second.actor()), members::get).group();
        return new GroupChatStore(root).group(created.id());
    }

    private static GroupChat.Member member(String name, UUID owner) {
        var tag = new CompoundTag();
        tag.putUUID("Id", UUID.randomUUID());
        tag.putString("Name", name);
        if (owner != null) tag.putUUID("Owner", owner);
        var id = tag.getUUID("Id");
        return tag.hasUUID("Owner")
                ? new GroupChat.Member(GroupChat.Actor.maid(id), tag.getString("Name"), tag.getUUID("Owner"))
                : new GroupChat.Member(GroupChat.Actor.player(id), tag.getString("Name"), null);
    }
}
