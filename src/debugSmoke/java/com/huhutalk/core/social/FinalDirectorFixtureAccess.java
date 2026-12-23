package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only acceptance views for the isolated client. */
public final class FinalDirectorFixtureAccess {
    private FinalDirectorFixtureAccess() {}

    public static Object balance(MinecraftServer server) throws IOException {
        return SpaceService.socialPolicy(server).groupEvents().balance(System.currentTimeMillis());
    }

    public static void setLimit(MinecraftServer server, int limit) throws IOException {
        SpaceService.socialPolicy(server).groupEvents().setLimit(limit);
    }

    public static String state(MinecraftServer server, Group group) throws IOException {
        var snapshot = GroupChatService.store(server).dialogueSnapshot(group.id());
        return snapshot.cycle() == null ? "ABSENT" : snapshot.cycle().state().name();
    }

    public static boolean waitingAutonomous(MinecraftServer server, Group group) throws IOException {
        var snapshot = GroupChatService.store(server).dialogueSnapshot(group.id());
        return snapshot.cycle() != null && snapshot.cycle().highIdle()
                && snapshot.cycle().state() == GroupDialogueCycle.State.WAITING_FOR_PLAYER;
    }

    public static Object cycle(MinecraftServer server, Group group) throws IOException {
        return GroupChatService.store(server).dialogueSnapshot(group.id());
    }

    public static List<Map<String, Object>> actors(MinecraftServer server, Group group,
                                                  List<EntityMaid> maids) throws IOException {
        var policy = SpaceService.socialPolicy(server);
        var requester = group.members().getFirst().actor();
        return maids.stream().map(maid -> {
            String stable = com.huhutalk.common.MaidStableIdHelper.getOrCreateStableId(maid);
            var actor = com.huhutalk.common.chat.GroupChat.Actor.maid(java.util.UUID.fromString(stable));
            var member = group.member(actor);
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("id", stable);
            facts.put("name", maid.getName().getString());
            facts.put("task", maid.getTask().getUid().toString());
            facts.put("schedule", maid.getScheduleDetail().toString());
            facts.put("followingOwnerPath", AgentGoalService.isFollowingOwner(maid));
            facts.put("position", maid.blockPosition().toShortString());
            facts.put("activeGoal", AgentGoalService.hasActiveGoal(maid));
            facts.put("effectivePermissions", policy.activityPermissions(
                    new SocialPolicyStore.Scope(maid.getOwnerUUID(), stable)));
            facts.put("directorSnapshot", GroupChatWorldSnapshot.readActor(server, group, requester, member, maid, policy));
            return facts;
        }).toList();
    }
}
