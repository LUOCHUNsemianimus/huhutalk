package com.huhutalk.core.social;

import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.network.GroupPlanPayloads.Values;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class GroupRhythm40Test {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private int simulate(PaceProfile profile, int minutes, int limit) {
        var clock = GroupPacePolicy.Progress.fresh(1);
        int opened = 0;
        var actor = com.huhutalk.common.chat.GroupChat.Actor.player(UUID.randomUUID());
        for (int second = 60; second <= 14400; second += 60) {
            clock = clock.advance(1, 60);
            var slot = clock.slot(profile);
            var hint = clock.select(profile, List.of(new com.huhutalk.common.chat.GroupChat.Message(second, actor, "signal", 0)), 0, false, false, false, minutes);
            if (hint == null || opened >= limit) continue;
            var decision = clock.debit(slot, hint, true, false, false, minutes);
            assertNotNull(decision);
            clock = decision.debit(slot, null, false, true, false, minutes);
            assertNotNull(clock);
            opened++;
        }
        System.out.printf("clock40 profile=%s minutes=%d limit=%d openings=%d calls=%d%n", profile, minutes, limit, opened, clock.total());
        return opened;
    }

    @Test public void fourHoursAndLimits() {
        int legacy = simulate(PaceProfile.ACTIVE, 0, 100);
        int save = simulate(PaceProfile.ACTIVE, 60, 100);
        int daily = simulate(PaceProfile.ACTIVE, 30, 100);
        int active = simulate(PaceProfile.ACTIVE, 15, 100);
        int custom = simulate(PaceProfile.ACTIVE, 45, 100);
        assertTrue(legacy > 0);
        assertTrue(save < daily && daily < active);
        assertTrue(save < custom && custom < daily);
        assertEquals(2, simulate(PaceProfile.ACTIVE, 15, 2));
        var c = SocialPolicyStore.Controls.DEFAULT;
        assertEquals(30, GroupRhythm.effective(new GroupRhythm(15, false), c, SocialPolicyStore.Activity.DAILY));
        assertEquals(60, GroupRhythm.effective(new GroupRhythm(60, false), c, SocialPolicyStore.Activity.DAILY));
        assertEquals(0, GroupRhythm.effective(null, c, SocialPolicyStore.Activity.DAILY));
    }

    @Test public void migrationMemoryAndRollback() throws Exception {
        var root = temp.newFolder().toPath();
        var id = UUID.randomUUID(); var player = UUID.randomUUID();
        var initial = GroupChatSchedulingSettings.load(root, true);
        assertNull(GroupRhythm.load(root, id));
        var values = new Values(true, 300, 20);
        var rhythm = new GroupRhythm(40, true);
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.applyPlan(root, id,
                initial.forGroup(id), initial.autonomySnapshot(id), false, true, values, player, null,
                () -> false, PaceProfile.SAVE, false, rhythm, 40));
        assertNull(GroupRhythm.load(root, id));
        assertNull(GroupRhythm.remembered(root, id, player));
        GroupChatSchedulingSettings.applyPlan(root, id, initial.forGroup(id), initial.autonomySnapshot(id),
                false, true, values, player, null, () -> true, PaceProfile.SAVE, false, rhythm, 40);
        assertEquals(rhythm, GroupRhythm.load(root, id));
        assertEquals(Integer.valueOf(40), GroupRhythm.remembered(root, id, player));
        assertNull(GroupRhythm.remembered(root, id, UUID.randomUUID()));
        assertNull(GroupRhythm.remembered(root, UUID.randomUUID(), player));
        var cache = new GroupChatSchedulingSettings.ScanCache();
        cache.load(root);
        assertEquals(rhythm, cache.rhythm(id));
        var now = GroupChatSchedulingSettings.load(root, false);
        GroupChatSchedulingSettings.applyPlan(root, id, now.forGroup(id), now.autonomySnapshot(id),
                false, true, values, player, null, () -> true, null, false, new GroupRhythm(15, false), null);
        assertEquals(PaceProfile.SAVE, GroupChatSchedulingSettings.pace(root, id));
        cache.load(root);
        assertEquals(new GroupRhythm(15, false), cache.rhythm(id));
    }
}
