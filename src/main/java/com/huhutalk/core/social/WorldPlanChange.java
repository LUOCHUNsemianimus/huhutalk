package com.huhutalk.core.social;

import com.huhutalk.common.chat.WorldBudgetPreset;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.server.level.ServerPlayer;
import java.io.IOException;
import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldQuotaRecommendation;

/** Server-thread only. Neither the target values nor the permission come from the client. */
final class WorldPlanChange {
    static Access access(boolean privateHost, boolean published, int players, boolean admin) {
        if (privateHost && !published && players == 1) return Access.LOCAL;
        return admin ? Access.ADMIN : Access.VIEW;
    }

    static Quote read(ServerPlayer player) throws IOException {
        var server = player.server;
        boolean host = !server.isDedicatedServer() && server.isSingleplayer()
                && server.isSingleplayerOwner(player.getGameProfile())
                && player.connection.getConnection().isMemoryConnection();
        return read(SpaceService.socialPolicy(server), access(host,server.isPublished(),
                server.getPlayerCount(),player.hasPermissions(2)));
    }

    static Quote read(SocialPolicyStore policy, Access access) throws IOException {
        var w = policy.world();
        return new Quote(policy.controls().unlimited() ? -1 : policy.groupEvents().balance(System.currentTimeMillis()).limit(),
                w.unlimited() ? -1 : w.dailyLimit(), w.budgetPaused(), access);
    }

    static boolean permits(Quote before, Quote now, WorldBudgetPreset target, boolean scheduleChanged,
                           boolean authorizedOwner, boolean paused) {
        return before != null && before.equals(now) && before.access() != Access.VIEW && !paused
                && authorizedOwner && scheduleChanged && before.lowerThan(target);
    }

    static boolean permitsPace(Quote before,Quote now,PaceProfile profile,boolean changed,boolean owner,boolean paused) {
        return before!=null && before.equals(now) && before.access()!=Access.VIEW && changed && owner && !paused
                && profile.higherThan(before);
    }

    static boolean permitsRecommended(Quote before, Quote now, WorldQuotaRecommendation target,
                                      boolean changed, boolean owner, boolean paused) {
        return before != null && before.equals(now)
                && (before.access() == Access.LOCAL || before.access() == Access.ADMIN)
                && changed && owner && !paused && target.higherThan(before);
    }

    static boolean apply(SocialPolicyStore policy, Quote before, WorldBudgetPreset target,
                         GroupChatSchedulingSettings.LimitCommit finish) throws IOException {
        if (target == WorldBudgetPreset.CUSTOM) throw new IllegalArgumentException();
        return applyLimits(policy,before,target.events(0),target.calls(0),finish);
    }

    static boolean applyLimits(SocialPolicyStore policy,Quote before,int eventLimit,int calls,
                               GroupChatSchedulingSettings.LimitCommit finish) throws IOException {
        if (policy.controls().unlimited() || before.access() == Access.VIEW
                || !before.equals(read(policy,before.access()))) throw new IllegalStateException("World limits changed");
        var events = policy.groupEvents();
        var old = policy.world();
        var next = old.withBudget(calls, false, old.budgetPaused());
        boolean committed = false;
        events.setLimit(eventLimit);
        try {
            policy.setWorld(next);
            committed = finish.commit();
            return committed;
        } finally {
            if (!committed) {
                try {
                    if (!policy.world().equals(old)) policy.setWorld(old);
                } finally {
                    events.setLimit(before.events());
                }
            }
        }
    }
}
