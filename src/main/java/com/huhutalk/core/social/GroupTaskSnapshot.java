package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

// Adapted from HuhuTalk v1.2.2 GroupTaskSnapshot.java (57cad05), Apache-2.0, see NOTICE.
final class GroupTaskSnapshot {
    private GroupTaskSnapshot() {}
    private record AssignmentKey(UUID group, UUID order, UUID owner, GroupTeamLedger.Worker worker,
                                 String goal, String item, int quantity, UUID recipient, Set<Member> audience) {}

    static final class AssignedFacts {
        private final AssignmentKey assignment;
        private final int required;
        private final int confirmed;
        private final int delivered;
        private final long observedAt;
        private final int stock;

        private AssignedFacts(AssignmentKey assignment, int required, int confirmed, int delivered, long observedAt, int stock) {
            this.assignment = assignment;
            this.required = required;
            this.confirmed = confirmed;
            this.delivered = delivered;
            this.observedAt = observedAt;
            this.stock = stock;
        }

        String item() {
            return assignment.item();
        }

        int verifiedStock() {
            return Math.max(0, Math.min(stock, confirmed - delivered));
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
                                                Set<Member> audience) throws IOException {
        if (group == null || audience.isEmpty() || !group.members().containsAll(audience)
                || !speaker.equals(group.member(speaker.actor())) || !(entity instanceof EntityMaid maid)
                || MaidGroupChatMembers.findIdentifiedMaid(server, speaker) != maid) return Optional.empty();
        var order = GroupTeamLedger.get(server).order(group.id());
        long now = server.overworld().getGameTime();
        if (order == null || order.recalling || !order.terminal.isEmpty() || !group.id().equals(order.group)
                || group.member(Actor.player(order.owner)) == null
                || now < order.started || now - order.started >= order.duration) return Optional.empty();
        var assignment = order.work.get(maid.getUUID());
        var worker = new GroupTeamLedger.Worker(speaker.actor().id(), maid.getUUID());
        if (assignment == null || !assignment.worker().equals(worker) || !order.roster.contains(worker)
                || !GroupTeamDelegation.mayReport(server, group, order, worker)) return Optional.empty();
        var owner = server.getPlayerList().getPlayer(order.owner);
        if (owner == null) return Optional.empty();
        var facts = AgentGoalService.teamTaskFacts(owner, maid, worker.stableId().toString(), group.id(),
                assignment.goal()).orElse(null);
        if (facts == null || !"active".equals(facts.get("status").getAsString())
                || !facts.get("counts_verified").getAsBoolean()) return Optional.empty();
        for (var requirement : facts.getAsJsonArray("requirements")) {
            var counts = requirement.getAsJsonObject();
            if (!assignment.item().equals(counts.get("item").getAsString())) continue;
            int required = counts.get("required").getAsInt();
            int confirmed = counts.get("confirmed_for_goal").getAsInt();
            int delivered = counts.get("verified_delivery").getAsInt();
            if (required <= 0 || confirmed < 0 || confirmed > required || delivered < 0) return Optional.empty();
            var key = new AssignmentKey(group.id(), order.id, order.owner, assignment.worker(),
                    assignment.goal(), assignment.item(), assignment.quantity(), assignment.recipient(), audience);
            return Optional.of(new AssignedFacts(key, required, confirmed, delivered, System.currentTimeMillis(),
                    counts.has("currently_in_stock") ? counts.get("currently_in_stock").getAsInt() : 0));
        }
        return Optional.empty();
    }

}
