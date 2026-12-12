package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.space.SpaceService;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

// Adapted from HuhuTalk GroupLifeContext.java at 57cad05a3006612f51f9fc778e9b88cb1482deef
// (Apache-2.0, https://github.com/LUOCHUNsemianimus/huhutalk, see LICENSE and NOTICE).
record GroupLifeContext(Member speaker, Entity entity, Set<Member> audience,
                        Optional<GroupTaskSnapshot.AssignedFacts> task, Work work) {
    record Work(String topic, long firstAt, long lastAt, String observation) {}

    static GroupLifeContext read(MinecraftServer server, Group group, Member speaker,
                                 Entity entity, List<Member> audience) throws IOException {
        if (entity == null || audience.isEmpty() || !audience.contains(speaker)) return null;
        var members = Set.copyOf(audience);
        var task = GroupTaskSnapshot.bindAssigned(server, group, speaker, entity, members);
        Work work = null;
        var owner = server.getPlayerList().getPlayer(speaker.owner());
        if (owner != null && ownerOnly(speaker, members)) {
            var profile = SpaceService.maidLifeProfile(owner, entity, speaker.actor().id().toString());
            if (profile.isPresent()) {
                var modes = profile.get().recentWorkModes();
                for (int i = modes.size() - 1; i >= 0; i--) {
                    var mode = modes.get(i);
                    if (mode.lastAt() > mode.firstAt()) {
                        work = new Work(mode.taskId(), mode.firstAt(), mode.lastAt(), "sampled_task_mode");
                        break;
                    }
                }
            }
        }
        if (work == null && task.isPresent()) {
            var order = GroupTeamLedger.get(server).order(group.id());
            work = new Work(task.get().item(), order.started, server.overworld().getGameTime(),
                    "elapsed_since_team_order");
        }
        return work == null ? null : new GroupLifeContext(speaker, entity, members, task, work);
    }

    static GroupLifeContext shared(MinecraftServer server, Group group, Member speaker,
                                   Entity entity, List<Member> audience) throws IOException {
        var members = Set.copyOf(audience);
        var task = GroupTaskSnapshot.bindAssigned(server, group, speaker, entity, members);
        if (task.isEmpty()) return null;
        var order = GroupTeamLedger.get(server).order(group.id());
        var work = new Work(task.get().item(), order.started, server.overworld().getGameTime(),
                "elapsed_since_team_order");
        return new GroupLifeContext(speaker, entity, members, task, work);
    }

    static boolean ownerOnly(Member speaker, Set<Member> audience) {
        return audience.stream().allMatch(member -> speaker.owner().equals(
                member.actor().kind() == Kind.PLAYER ? member.actor().id() : member.owner()));
    }

    boolean stillValid(GroupLifeContext current) {
        return current != null && speaker.equals(current.speaker) && entity == current.entity
                && audience.equals(current.audience) && task.isPresent() == current.task.isPresent()
                && task.map(facts -> facts.isStillValid(current.task)).orElse(true)
                && work.topic().equals(current.work.topic()) && work.observation().equals(current.work.observation())
                && work.firstAt() == current.work.firstAt() && work.lastAt() <= current.work.lastAt();
    }

    String appendTo(String prompt) {
        var input = JsonParser.parseString(prompt).getAsJsonObject();
        task.ifPresent(facts -> input.add("taskFacts", facts.projection()));
        input.add("recentWork", new Gson().toJsonTree(work));
        return input.toString();
    }
}
