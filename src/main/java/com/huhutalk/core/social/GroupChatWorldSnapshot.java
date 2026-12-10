package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

/** Current group configuration and actor-local readiness. Team slot readiness is not task authorization. */
record GroupChatWorldSnapshot(GroupState group, ActorState actor) {
    enum Availability { AVAILABLE, DISABLED, UNAVAILABLE, BUSY, UNKNOWN }
    enum Readiness { READY, WORKING, BUSY, UNKNOWN }

    enum Behavior {
        WORKING, FOLLOWING_OWNER, SITTING, RESTING, AGENT_TASK, OCCUPIED, IDLE, UNKNOWN;

        static Behavior observe(GroupActivity.Original current, boolean activeGoal, boolean busy) {
            if (current.schedule().equals("rest")) return Behavior.RESTING;
            if (current.sitting()) return Behavior.SITTING;
            if (current.followingOwner()) return Behavior.FOLLOWING_OWNER;
            if (activeGoal) return Behavior.AGENT_TASK;
            if (current.priority() == GroupActivity.Priority.WORK
                    && current.schedule().equals("work")) return Behavior.WORKING;
            return busy ? Behavior.OCCUPIED : Behavior.IDLE;
        }
    }

    record ActorState(GroupChat.Actor actor, Readiness readiness, String taskId, Behavior behavior,
                      Boolean followingOwner, WorkState teamWork, WorkState autonomousOuting, WorkState pauseWork,
                      long observedAtMillis) {
        static boolean permits(GroupChat.Group group, GroupChat.Actor requester, Member speaker) {
            return speaker.owner() != null && GroupChat.Actor.player(speaker.owner()).equals(requester)
                    && speaker.equals(group.member(speaker.actor()))
                    && group.members().stream().filter(member -> member.actor().kind() == GroupChat.Kind.PLAYER)
                            .allMatch(member -> member.actor().equals(requester));
        }

        static ActorState unknown(GroupChat.Actor actor, String source, long observedAtMillis) {
            var unknown = new WorkState(Availability.UNKNOWN, source);
            return new ActorState(actor, Readiness.UNKNOWN, null, Behavior.UNKNOWN, null,
                    unknown, unknown, unknown, observedAtMillis);
        }
    }

    record WorkState(Availability availability, String source) {
        static WorkState outing(SocialPolicyStore.ActivityPermissions permissions,
                                GroupActivity.Priority priority, boolean busy, boolean canLeave) {
            if (!permissions.autonomousOuting()) {
                return new WorkState(Availability.DISABLED, "effective_activity_policy");
            }
            if (busy || priority == GroupActivity.Priority.WORK && !permissions.pauseWork()) {
                return new WorkState(Availability.BUSY, "live_maid_occupancy");
            }
            return new WorkState(canLeave ? Availability.AVAILABLE : Availability.UNAVAILABLE, "live_movement");
        }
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

    static ActorState readActor(MinecraftServer server, GroupChat.Group group, GroupChat.Actor requester,
                                Member speaker, Entity entity, SocialPolicyStore policy) {
        long observedAt = System.currentTimeMillis();
        if (!server.isSameThread() || !ActorState.permits(group, requester, speaker)) {
            return ActorState.unknown(speaker.actor(), "group_visibility", observedAt);
        }
        try {
            return readAuthorizedActor(server, speaker, entity, policy, observedAt);
        } catch (RuntimeException failure) {
            HuhuTalk.LOGGER.debug("Could not read authorized group actor state", failure);
            return ActorState.unknown(speaker.actor(), "actor_state_read_failed", observedAt);
        }
    }

    private static ActorState readAuthorizedActor(MinecraftServer server, Member speaker, Entity entity,
                                                   SocialPolicyStore policy, long observedAt) {
        // The scheduler already resolved this entity. Check its identity in place.
        if (!(entity instanceof EntityMaid maid) || !(maid instanceof StableIdProvider stable)
                || !speaker.actor().id().toString().equals(stable.getStableId())
                || !speaker.owner().equals(maid.getOwnerUUID()) || maid.getServer() != server || !maid.isAlive()) {
            return ActorState.unknown(speaker.actor(), "live_actor_unavailable", observedAt);
        }
        var scope = new SocialPolicyStore.Scope(speaker.owner(), speaker.actor().id().toString());
        var contact = MaidContactBook.get(server).getAllEntries().get(speaker.actor().id().toString());
        if (contact == null || !speaker.owner().toString().equals(contact.getOwnerUuid())) {
            return ActorState.unknown(speaker.actor(), "maid_contact_book", observedAt);
        }
        var permissions = policy.activityPermissions(scope);
        var current = MaidSpacePublishing.observeGroupActivity(maid);
        var priority = current.priority();
        boolean activeGoal = AgentGoalService.hasActiveGoal(maid);
        boolean busy = activeGoal || MaidGroupChatMembers.busy(server, speaker, maid) || priority == GroupActivity.Priority.PLAYER;
        var readiness = activeGoal || priority == GroupActivity.Priority.WORK
                ? Readiness.WORKING : busy ? Readiness.BUSY : Readiness.READY;
        var outing = WorkState.outing(permissions, priority, busy, MaidPicnicMovement.canLeave(maid));
        var pause = pauseWork(permissions, activeGoal || priority == GroupActivity.Priority.PLAYER);
        String taskId = current.taskId().isBlank() ? null : current.taskId();
        return new ActorState(speaker.actor(), readiness, taskId, Behavior.observe(current, activeGoal, busy),
                current.followingOwner(), teamWork(server, speaker, maid, policy, busy), outing, pause,
                observedAt);
    }

    private static WorkState pauseWork(SocialPolicyStore.ActivityPermissions permissions, boolean occupied) {
        if (!permissions.pauseWork()) return new WorkState(Availability.DISABLED, "effective_activity_policy");
        if (occupied) return new WorkState(Availability.BUSY, "live_maid_occupancy");
        return new WorkState(Availability.AVAILABLE, "effective_activity_policy");
    }

    private static WorkState teamWork(MinecraftServer server, Member speaker, EntityMaid maid,
                                      SocialPolicyStore policy, boolean busy) {
        if (!policy.world().teamRecruitment()) {
            return new WorkState(Availability.DISABLED, "world_team_recruitment");
        }
        if (busy) return new WorkState(Availability.BUSY, "live_maid_occupancy");
        var owner = server.getPlayerList().getPlayer(speaker.owner());
        if (owner == null) return new WorkState(Availability.UNKNOWN, "owner_unavailable");
        return new WorkState(AgentGoalService.canStartTeamWorker(owner, maid)
                ? Availability.AVAILABLE : Availability.UNAVAILABLE, "team_worker_readiness");
    }
}
