package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

/** Task facts scoped to the order's group and to the speaker's role in that order. */
record GroupTaskSnapshot(GroupTeamDelegation.TaskMilestone milestone, String memberTask, JsonObject memberFacts) {
    private record AssignmentKey(UUID group, UUID order, UUID owner, GroupTeamLedger.Worker worker,
                                 String goal, String item, int quantity, UUID recipient, Set<Member> audience) {}

    static final class AssignedFacts {
        private final AssignmentKey assignment;
        private final int required;
        private final int confirmed;
        private final int delivered;
        private final long observedAt;

        private AssignedFacts(AssignmentKey assignment, int required, int confirmed, int delivered, long observedAt) {
            this.assignment = assignment;
            this.required = required;
            this.confirmed = confirmed;
            this.delivered = delivered;
            this.observedAt = observedAt;
        }

        JsonObject projection() {
            var projection = new JsonObject();
            projection.addProperty("memberTask", assignment.item());
            projection.addProperty("required", required);
            projection.addProperty("confirmed_for_goal", confirmed);
            projection.addProperty("verified_delivery", delivered);
            projection.addProperty("observed_at", observedAt);
            return projection;
        }

        boolean isStillValid(Optional<AssignedFacts> latest) {
            return latest.filter(current -> assignment.equals(current.assignment)
                    && required == current.required && current.confirmed >= confirmed
                    && current.delivered >= delivered).isPresent();
        }
    }

    static Optional<AssignedFacts> bindAssigned(MinecraftServer server, Group group, Member speaker, Entity entity,
                                                List<Member> audience) throws IOException {
        var current = GroupChatService.store(server).group(group.id());
        if (current == null || audience.isEmpty()) return Optional.empty();
        var task = read(server, current, speaker, entity, audience);
        if (task == null || task.memberFacts() == null) return Optional.empty();
        var facts = task.memberFacts();
        if (!"active".equals(facts.get("status").getAsString())
                || !facts.get("counts_verified").getAsBoolean()) return Optional.empty();
        var order = GroupTeamLedger.get(server).order(current.id());
        var assignment = order.work.get(entity.getUUID());
        long now = server.overworld().getGameTime();
        if (order.recalling || !order.terminal.isEmpty() || !current.id().equals(order.group)
                || now < order.started || now - order.started >= order.duration) return Optional.empty();
        for (var requirement : facts.getAsJsonArray("requirements")) {
            var counts = requirement.getAsJsonObject();
            if (!task.memberTask().equals(counts.get("item").getAsString())) continue;
            int required = counts.get("required").getAsInt();
            int confirmed = counts.get("confirmed_for_goal").getAsInt();
            int delivered = counts.get("verified_delivery").getAsInt();
            if (required <= 0 || confirmed < 0 || confirmed > required || delivered < 0) return Optional.empty();
            var key = new AssignmentKey(current.id(), order.id, order.owner, assignment.worker(),
                    assignment.goal(), assignment.item(), assignment.quantity(), assignment.recipient(), Set.copyOf(audience));
            return Optional.of(new AssignedFacts(key, required, confirmed, delivered, System.currentTimeMillis()));
        }
        return Optional.empty();
    }

    int acquiredInStock(String item) {
        if (memberFacts == null || !item.equals(memberTask)
                || !memberFacts.get("counts_verified").getAsBoolean()) return 0;
        for (var requirement : memberFacts.getAsJsonArray("requirements")) {
            var counts = requirement.getAsJsonObject();
            if (item.equals(counts.get("item").getAsString()) && counts.has("currently_in_stock")) {
                return Math.max(0, counts.get("confirmed_for_goal").getAsInt()
                        - counts.get("verified_delivery").getAsInt());
            }
        }
        return 0;
    }

    static GroupTaskSnapshot read(MinecraftServer server, Group group, Member speaker, Entity entity,
                                  List<Member> audience) throws IOException {
        var order = GroupTeamLedger.get(server).order(group.id());
        if (order == null || group.member(Actor.player(order.owner)) == null
                || !speaker.equals(group.member(speaker.actor())) || !(entity instanceof EntityMaid maid)
                || audience.stream().anyMatch(member -> !member.equals(group.member(member.actor())))) return null;
        var worker = order.roster.stream().filter(candidate -> candidate.stableId().equals(speaker.actor().id())
                && candidate.entity().equals(maid.getUUID())).findFirst().orElse(null);
        if (worker == null || !GroupTeamDelegation.mayReport(server, group, order, worker)
                || MaidGroupChatMembers.find(server, speaker) != maid) return null;
        var assignment = order.work.get(maid.getUUID());
        JsonObject facts = null;
        if (assignment != null && assignment.worker().equals(worker)) {
            var owner = server.getPlayerList().getPlayer(order.owner);
            if (owner != null) {
                facts = AgentGoalService.teamTaskFacts(owner, maid, worker.stableId().toString(), group.id(),
                        assignment.goal()).orElse(null);
            }
        }
        var milestone = order.roster.getFirst().equals(worker) ? GroupTeamDelegation.milestone(order) : null;
        return milestone == null && facts == null ? null
                : new GroupTaskSnapshot(milestone, facts == null ? null : assignment.item(), facts);
    }
}
