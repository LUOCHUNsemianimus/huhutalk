package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.integration.maid.MaidActivityObservation;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import com.huhutalk.integration.maid.MaidActivityObservation.Schedule;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Group configuration observed for a director prompt. */
final class GroupChatWorldSnapshot {
    private GroupChatWorldSnapshot() {}

    enum Availability { AVAILABLE, DISABLED, UNAVAILABLE, BUSY, UNKNOWN }
    enum Readiness { READY, WORKING, BUSY, UNKNOWN }
    enum Behavior { WORKING, FOLLOWING_OWNER, SITTING, RESTING, AGENT_TASK, OCCUPIED, IDLE, UNKNOWN }
    record WorkState(Availability availability, String source) {}
    record ActorState(GroupChat.Actor actor, Readiness readiness, String taskId, Behavior behavior,
                      Boolean followingOwner, WorkState teamWork, WorkState autonomousOuting, WorkState pauseWork,
                      long observedAtMillis) {
        static boolean permits(GroupChat.Group group, GroupChat.Actor requester, GroupChat.Member speaker) {
            return speaker.actor().kind() == GroupChat.Kind.MAID && speaker.owner() != null
                    && GroupChat.Actor.player(speaker.owner()).equals(requester)
                    && group.member(requester) != null && speaker.equals(group.member(speaker.actor()))
                    && group.members().stream().filter(member -> member.actor().kind() == GroupChat.Kind.PLAYER)
                            .allMatch(member -> member.actor().equals(requester));
        }
        static ActorState unknown(GroupChat.Actor actor, String source, long observedAtMillis) {
            var unknown = new WorkState(Availability.UNKNOWN, source);
            return new ActorState(actor, Readiness.UNKNOWN, null, Behavior.UNKNOWN, null,
                    unknown, unknown, unknown, observedAtMillis);
        }
    }

    record ActorObservation(Readiness readiness, String taskId, Behavior behavior, Boolean followingOwner,
                            WorkState teamWork, WorkState autonomousOuting, WorkState pauseWork) {}

    static ActorState readActor(MinecraftServer server, GroupChat.Group group, GroupChat.Actor requester,
                                GroupChat.Member speaker, Entity entity, SocialPolicyStore policy) {
        return readActor(server.isSameThread(), group, requester, speaker, entity,
                () -> MaidGroupChatMembers.replyContact(server, speaker), () -> {
                    var contact = MaidContactBook.get(server).getEntry(speaker.actor().id().toString());
                    return contact == null ? null : contact.getOwnerUuid();
                }, authorized -> project(MaidActivityObservation.observe(server, speaker, authorized),
                        policy.activityPermissions(new SocialPolicyStore.Scope(
                                speaker.owner(), speaker.actor().id().toString())),
                        policy.world().teamRecruitment()));
    }

    static ActorObservation project(MaidActivityObservation current,
                                    SocialPolicyStore.ActivityPermissions permissions, boolean teamRecruitment) {
        boolean playerMovement = current.sitting() || current.followingOwner() || current.moveOrdered();
        boolean working = !playerMovement && current.workTask() && current.schedule() == Schedule.WORK;
        boolean busy = playerMovement || current.busy();
        Behavior behavior;
        if (current.schedule() == Schedule.REST) behavior = Behavior.RESTING;
        else if (current.sitting()) behavior = Behavior.SITTING;
        else if (current.followingOwner()) behavior = Behavior.FOLLOWING_OWNER;
        else if (working) behavior = Behavior.WORKING;
        else behavior = busy ? Behavior.OCCUPIED : Behavior.IDLE;

        var disabled = new WorkState(Availability.DISABLED, "effective_activity_policy");
        var occupied = new WorkState(Availability.BUSY, "live_maid_occupancy");
        WorkState team = teamRecruitment ? new WorkState(Availability.UNKNOWN, "team_worker_readiness")
                : new WorkState(Availability.DISABLED, "world_team_recruitment");
        WorkState outing = !permissions.autonomousOuting() ? disabled
                : busy || working && !permissions.pauseWork() ? occupied
                : new WorkState(Availability.UNKNOWN, "live_movement");
        WorkState pause = !permissions.pauseWork() ? disabled : playerMovement ? occupied
                : new WorkState(Availability.AVAILABLE, "effective_activity_policy");
        Readiness readiness = working ? Readiness.WORKING : busy ? Readiness.BUSY : Readiness.READY;
        return new ActorObservation(readiness, current.taskId(), behavior, current.followingOwner(), team, outing, pause);
    }

    static <E> ActorState readActor(boolean serverThread, GroupChat.Group group, GroupChat.Actor requester,
                                    GroupChat.Member speaker, E entity, Supplier<E> replyContact,
                                    Supplier<String> contactOwner, Function<E, ActorObservation> observation) {
        long now = System.currentTimeMillis();
        if (!serverThread || !ActorState.permits(group, requester, speaker))
            return ActorState.unknown(speaker.actor(), "group_visibility", now);
        if (entity == null || replyContact.get() != entity)
            return ActorState.unknown(speaker.actor(), "live_actor_unavailable", now);
        if (!speaker.owner().toString().equals(contactOwner.get()))
            return ActorState.unknown(speaker.actor(), "maid_contact_book", now);
        var observed = observation.apply(entity);
        return new ActorState(speaker.actor(), observed.readiness(), observed.taskId(), observed.behavior(),
                observed.followingOwner(), observed.teamWork(), observed.autonomousOuting(), observed.pauseWork(), now);
    }

    record GroupState(UUID groupId, String groupName, GroupChat.Scheduling scheduling,
                      GroupChat.TextProfileSnapshot textProfile, SocialPolicyStore.Activity activity,
                      boolean teamRecruitment, SocialPolicyStore.ActivityPermissions worldActivities,
                      List<GroupChatIdentityProjection.Identity> participants, long observedAtMillis) {}

    static GroupState groupState(GroupChat.Group group, GroupChatSchedulingSettings settings,
                                 SocialPolicyStore.WorldPolicy world, GroupChat.Actor self) {
        var participants = group.members().stream()
                .map(row -> GroupChatIdentityProjection.identity(row.actor(), row.name(), self)).toList();
        return new GroupState(group.id(), group.name(), settings.forGroup(group.id()),
                settings.textSnapshot(group.id()), world.activity(), world.teamRecruitment(),
                world.freeWorldActive() ? world.activities() : SocialPolicyStore.ActivityPermissions.DISABLED,
                participants, System.currentTimeMillis());
    }
}
