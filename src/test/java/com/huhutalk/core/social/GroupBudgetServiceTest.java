package com.huhutalk.core.social;

import com.huhutalk.network.GroupBudgetPayloads.*;
import com.huhutalk.network.GroupBudgetPayloads;
import com.huhutalk.common.chat.WorldBudgetPreset;
import net.minecraft.resources.ResourceLocation;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.GroupBudgetService.changeWorld;

public class GroupBudgetServiceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void adminRequiredAtBothEndsAndLimitsRemainIndependent() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        policy.setWorld(policy.world().withBudget(5, false, true));
        policy.groupEvents().setLimit(8);
        var before = new Snapshot(UUID.randomUUID(), true, 8, 0, 8, 5, 0, true, null);
        var guest = new Snapshot(UUID.randomUUID(), false, 8, 0, 8, 5, 0, true, null);
        assertEquals(Status.FORBIDDEN, changeWorld(policy, false, before, Field.CALLS, 10));
        assertEquals(Status.FORBIDDEN, changeWorld(policy, true, guest, Field.EVENTS, 4));
        assertEquals(Status.INVALID, changeWorld(policy, true, before, Field.EVENTS, -1));
        assertEquals(Status.OK, changeWorld(policy, true, before, Field.EVENTS, 0));
        assertEquals(Status.STALE, changeWorld(policy, true, before, Field.EVENTS, 1));
        assertEquals(Status.OK, changeWorld(policy, true, before, Field.CALLS, -1));
        assertTrue(policy.world().unlimited());
        assertTrue(policy.world().budgetPaused());
        assertEquals(Status.STALE, changeWorld(policy, true, before, Field.PAUSE, 0));
        assertEquals(0, policy.groupEvents().balance(System.currentTimeMillis()).limit());
    }

    @Test public void dailyPairAndEachExplicitApprovalSurviveRestart() throws Exception {
        var root = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        assertEquals(64, policy.world().dailyLimit());
        policy.setWorld(policy.world().withDailyLimit(32));
        assertEquals(3, policy.groupEvents().balance(0).remaining());
        assertEquals(32, policy.world().dailyLimit());
        var before = new Snapshot(UUID.randomUUID(), true, 3, 0, 3, 32, 0, false, null);
        assertEquals(Status.FORBIDDEN, changeWorld(policy, false, before, Field.CALLS, 80));
        assertEquals(Status.OK, changeWorld(policy, true, before, Field.EVENTS, 8));
        policy = new SocialPolicyStore(root);
        assertEquals(8, policy.groupEvents().balance(0).limit());
        assertEquals(32, policy.world().dailyLimit());
        var next = new Snapshot(UUID.randomUUID(), true, 8, 0, 8, 32, 0, false, null);
        assertEquals(Status.OK, changeWorld(policy, true, next, Field.CALLS, 80));
        assertEquals(Status.STALE, changeWorld(policy, true, next, Field.CALLS, 12));
        assertEquals(80, new SocialPolicyStore(root).world().dailyLimit());
        assertEquals(0, policy.usedToday(System.currentTimeMillis()));
    }
    @Test public void recommendedPairUsesSeparateValuesAndExistingGuards() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        policy.setWorld(policy.world().withDailyLimit(32));
        var before = new Snapshot(UUID.randomUUID(), true, 3, 0, 3, 32, 0, false, null);
        assertEquals(Status.FORBIDDEN, GroupBudgetService.changePair(policy, false, before, WorldBudgetPreset.DAILY, false, true));
        assertEquals(Status.INVALID, GroupBudgetService.changePair(policy, true, before, WorldBudgetPreset.CUSTOM, false, true));
        assertEquals(Status.OK, GroupBudgetService.changePair(policy, true, before, WorldBudgetPreset.DAILY, false, true));
        assertEquals(64, policy.world().dailyLimit());
        assertEquals(Status.STALE, GroupBudgetService.changePair(policy, true, before, WorldBudgetPreset.ACTIVE, false, true));
        var paused = new Snapshot(UUID.randomUUID(), true, 3, 0, 3, 64, 0, true, null);
        policy.setWorld(policy.world().withBudget(64, false, true));
        assertEquals(Status.OK, GroupBudgetService.changePair(policy, true, paused, WorldBudgetPreset.SAVE, false, true));
        assertEquals(1, policy.groupEvents().balance(0).limit());
        assertEquals(24, policy.world().dailyLimit());
        assertTrue(policy.world().budgetPaused());
        policy.groupEvents().setLimit(3);
        policy.setWorld(policy.world().withBudget(32, false, false));
        assertEquals(Status.OK, GroupBudgetService.changePair(policy, true, before, WorldBudgetPreset.ACTIVE, false));
        assertEquals(80, policy.world().dailyLimit());
    }

    @Test public void eachRecommendedPairAppliesTheSameLimitsForWorldAndGroup() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        var presets = new WorldBudgetPreset[]{WorldBudgetPreset.SAVE, WorldBudgetPreset.DAILY, WorldBudgetPreset.ACTIVE};
        int[] events = {1, 3, 8};
        int[] calls = {24, 64, 128};
        for (boolean paced : new boolean[]{false, true}) {
            for (int i = 0; i < presets.length; i++) {
                policy.groupEvents().setLimit(19);
                policy.setWorld(policy.world().withBudget(200, false, false));
                var before = new Snapshot(UUID.randomUUID(), true, 19, 0, 19, 200, 0, false, null);
                assertEquals(Status.OK, GroupBudgetService.changePair(policy, true, before, presets[i], paced, true));
                assertEquals(events[i], policy.groupEvents().balance(0).limit());
                assertEquals(calls[i], policy.world().dailyLimit());
                assertEquals(Status.STALE, GroupBudgetService.changePair(policy, true, before, presets[i], paced, true));
            }
        }
    }

    @Test public void recommendedPairCanReplaceCustomAndDowngrade() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        policy.groupEvents().setLimit(19);
        policy.setWorld(policy.world().withBudget(200, false, false));
        var custom = new Snapshot(UUID.randomUUID(), true, 19, 0, 19, 200, 0, false, null);
        assertEquals(Status.OK, GroupBudgetService.changePair(policy, true, custom, WorldBudgetPreset.DAILY, false, true));
        assertEquals(3, policy.groupEvents().balance(0).limit());
        assertEquals(64, policy.world().dailyLimit());
        var daily = new Snapshot(UUID.randomUUID(), true, 3, 0, 3, 64, 0, false, null);
        assertEquals(Status.OK, GroupBudgetService.changePair(policy, true, daily, WorldBudgetPreset.SAVE, false, true));
        assertEquals(1, policy.groupEvents().balance(0).limit());
        assertEquals(24, policy.world().dailyLimit());
    }

    @Test public void worldRequestRejectsInvalidCombinations() {
        UUID id = UUID.randomUUID(), token = UUID.randomUUID();
        for (Field field : Field.values()) {
            var request = new Request(id, GroupBudgetPayloads.WORLD_ID, token, field, 0);
            assertEquals(field != Field.READ && field != Field.GROUP, GroupBudgetService.validWorldRequest(request, null));
            assertEquals(field == Field.EVENTS, GroupBudgetService.validWorldRequest(request, WorldBudgetPreset.DAILY));
            assertFalse(GroupBudgetService.validWorldRequest(request, WorldBudgetPreset.CUSTOM));
        }
        assertTrue(GroupBudgetService.validWorldRequest(new Request(id, GroupBudgetPayloads.WORLD_ID, null, Field.READ, 0), null));
        assertFalse(GroupBudgetService.validWorldRequest(new Request(id, UUID.randomUUID(), null, Field.READ, 0), null));
        assertFalse(GroupBudgetService.validWorldRequest(new Request(id, GroupBudgetPayloads.WORLD_ID, token, Field.EVENTS, 1), WorldBudgetPreset.SAVE));
    }

    @Test public void worldTicketExpiresAndIsDimensionAndTokenBound() {
        UUID token = UUID.randomUUID();
        var dimension = new ResourceLocation("minecraft", "overworld");
        var other = new ResourceLocation("minecraft", "the_nether");
        assertTrue(GroupBudgetService.validWorldTicket(token, dimension, 99, token, dimension, 100));
        assertFalse(GroupBudgetService.validWorldTicket(token, dimension, 100, token, dimension, 100));
        assertFalse(GroupBudgetService.validWorldTicket(UUID.randomUUID(), dimension, 99, token, dimension, 100));
        assertFalse(GroupBudgetService.validWorldTicket(token, other, 99, token, dimension, 100));
    }

    @Test public void worldPreviewRejectsConcurrentChangesAndRevokedPermission() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        policy.setWorld(policy.world().withDailyLimit(32));
        var before = new Snapshot(UUID.randomUUID(), true, 3, 0, 3, 32, 0, false, null);
        assertTrue(GroupBudgetService.worldUnchanged(policy, before));
        assertEquals(Status.FORBIDDEN, GroupBudgetService.changePair(policy, false, before, WorldBudgetPreset.SAVE, true));
        var guest = new Snapshot(UUID.randomUUID(), false, 3, 0, 3, 32, 0, false, null);
        assertEquals(Status.FORBIDDEN, GroupBudgetService.changePair(policy, true, guest, WorldBudgetPreset.SAVE, true));
        policy.groupEvents().setLimit(4);
        assertFalse(GroupBudgetService.worldUnchanged(policy, before));
        policy.groupEvents().setLimit(3);
        policy.setWorld(policy.world().withBudget(32, false, true));
        assertFalse(GroupBudgetService.worldUnchanged(policy, before));
    }
}
