package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

// Milestone selection follows HuhuTalk v1.2.2 at 57cad05a3006612f51f9fc778e9b88cb1482deef.
// https://github.com/LUOCHUNsemianimus/huhutalk (Apache-2.0, see LICENSE and NOTICE).
final class GroupVideoMaidSpeech {
    private GroupVideoMaidSpeech() {}

    record Report(UUID order, Member speaker, UUID receipt, GroupTeamDelegation.TaskMilestone delivery,
                  Acquisition acquisition) {}
    record Acquisition(String item, int count, GroupTaskSnapshot.AssignedFacts facts) {}

    static Report pendingReport(MinecraftServer server, Group group, Map<UUID, Entity> maids,
                                List<Member> audience, Predicate<Report> available) throws IOException {
        var order = GroupTeamLedger.get(server).order(group.id());
        if (order == null || order.roster.isEmpty()) return null;
        var delivery = GroupTeamDelegation.milestone(order);
        var leader = group.member(Actor.maid(order.roster.get(0).stableId()));
        if (leader != null && delivery.delivered().values().stream().anyMatch(count -> count > 0)) {
            var report = new Report(order.id, leader, delivery.receipt(), delivery, null);
            if (reportStillAllowed(server, group, maids, audience, report) && available.test(report)) return report;
        }
        for (var worker : order.roster) {
            var assignment = order.work.get(worker.entity());
            var speaker = group.member(Actor.maid(worker.stableId()));
            if (assignment == null || speaker == null || !order.wanted.containsKey(assignment.item())) continue;
            var facts = GroupTaskSnapshot.bindAssigned(server, group, speaker, maids.get(worker.stableId()),
                    Set.copyOf(audience)).orElse(null);
            if (facts == null || facts.verifiedStock() <= 0) continue;
            var receipt = stableId(order.id + "/team-acquired/" + assignment.item());
            var report = new Report(order.id, speaker, receipt, delivery,
                    new Acquisition(assignment.item(), facts.verifiedStock(), facts));
            if (reportStillAllowed(server, group, maids, audience, report) && available.test(report)) return report;
        }
        return null;
    }

    static boolean reportStillAllowed(MinecraftServer server, Group group, Map<UUID, Entity> maids,
                                      List<Member> audience, Report report) throws IOException {
        var order = GroupTeamLedger.get(server).order(group.id());
        var speaker = report.speaker();
        var entity = maids.get(speaker.actor().id());
        if (order == null || !order.id.equals(report.order()) || order.roster.isEmpty()
                || group.member(Actor.player(order.owner)) == null || !audience.contains(speaker)
                || entity == null || !entity.isAlive()
                || MaidGroupChatMembers.findIdentifiedMaid(server, speaker) != entity
                || !allowsFollowUp(server, group, speaker)) return false;
        var delivery = GroupTeamDelegation.milestone(order);
        var acquisition = report.acquisition();
        if (acquisition == null) {
            var worker = new GroupTeamLedger.Worker(speaker.actor().id(), entity.getUUID());
            return delivery.equals(report.delivery()) && order.roster.get(0).equals(worker)
                    && GroupTeamDelegation.mayReport(server, group, order, worker);
        }
        if (!delivery.status().equals(report.delivery().status())
                || !delivery.requested().equals(report.delivery().requested())) return false;
        var current = GroupTaskSnapshot.bindAssigned(server, group, speaker, entity, Set.copyOf(audience));
        return acquisition.facts().isStillValid(current)
                && current.filter(facts -> facts.verifiedStock() >= acquisition.count()).isPresent();
    }

    static boolean allowsFollowUp(MinecraftServer server, Group group, Member speaker) throws IOException {
        var settings = GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false);
        return settings.allows(group.id(), true) && !settings.disabledMaids().contains(speaker.actor().id());
    }

    static UUID stableId(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }
}
