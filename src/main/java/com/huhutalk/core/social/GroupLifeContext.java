package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.space.SpaceService;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;

/** A bounded work topic. The life archive's native samples are owner-only. */
record GroupLifeContext(MaidLifeProfile.Source source, String topic, long firstAt, long lastAt,
                        String observation) {
    static GroupLifeContext read(MinecraftServer server, UUID group, Member speaker, Entity maid, List<Member> audience,
                                 GroupTaskSnapshot sharedTask) throws IOException {
        boolean ownerOnly = audience.stream().allMatch(member -> speaker.owner().equals(
                member.actor().kind() == Kind.PLAYER ? member.actor().id() : member.owner()));
        var owner = server.getPlayerList().getPlayer(speaker.owner());
        if (ownerOnly && owner != null) {
            var observed = SpaceService.maidLifeProfile(owner, maid, speaker.actor().id().toString())
                    .flatMap(profile -> profile.recentWorkModes().reversed().stream()
                            .filter(mode -> mode.lastAt() > mode.firstAt()).findFirst());
            if (observed.isPresent()) {
                var mode = observed.get();
                return new GroupLifeContext(mode.source(), mode.taskId(), mode.firstAt(), mode.lastAt(),
                        "sampled_task_mode");
            }
        }
        return shared(server, group, sharedTask);
    }

    static GroupLifeContext shared(MinecraftServer server, UUID group, GroupTaskSnapshot sharedTask) {
        if (sharedTask == null || sharedTask.memberFacts() == null) return null;
        var order = GroupTeamLedger.get(server).order(group);
        return new GroupLifeContext(MaidLifeProfile.Source.AGENT, sharedTask.memberTask(),
                order.started, server.overworld().getGameTime(), "elapsed_since_team_order");
    }
}
