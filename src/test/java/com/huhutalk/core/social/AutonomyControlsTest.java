package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

public class AutonomyControlsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final long NOW = 1_700_000_000_000L, DAY = 86_400_000L;

    @Test public void resetPreservesGrossAndSurvivesRestartAndMidnight() throws Exception {
        var root = temp.newFolder().toPath();
        var p = new SocialPolicyStore(root);
        p.setWorld(p.world().withBudget(2, false, false));
        var scope = new Scope(UUID.randomUUID(), "maid");
        var r = p.reserveGroup(scope, Stage.GROUP_OPENING, UUID.randomUUID(), UUID.randomUUID(), NOW).request();
        assertFalse(p.resetToday(NOW));
        assertTrue(p.settle(r.id(), Status.SUCCEEDED, "sent", null, null));
        assertTrue(p.resetToday(NOW));
        assertFalse(p.resetToday(NOW));
        assertEquals(1, p.grossToday(NOW));
        assertEquals(0, p.usedToday(NOW));
        p = new SocialPolicyStore(root);
        assertEquals(1, p.grossToday(NOW));
        assertEquals(0, p.usedToday(NOW));
        var next = p.reserveGroup(scope, Stage.GROUP_OPENING, UUID.randomUUID(), UUID.randomUUID(), NOW).request();
        assertTrue(p.settle(next.id(), Status.SUCCEEDED, "sent", null, null));
        assertEquals(2, p.grossToday(NOW));
        assertEquals(1, p.usedToday(NOW));
        assertEquals(0, p.usedToday(NOW + DAY));
        assertEquals(0, p.grossToday(NOW + DAY));
    }

    @Test public void controlsRespectLimitsHoldsAndIntervals() throws Exception {
        var root = temp.newFolder().toPath();
        var p = new SocialPolicyStore(root);
        p.setWorld(p.world().withBudget(3, true, false));
        p.setIntervals(5, 0, 240);
        assertThrows(IllegalArgumentException.class, () -> p.setIntervals(4, 0, 0));
        assertTrue(p.unlimitedAutomation(true));
        assertEquals(Long.MAX_VALUE, p.groupEvents().balance(NOW).remaining());
        var ticket = p.groupEvents().reserve(UUID.randomUUID(), UUID.randomUUID(), NOW);
        assertNotNull(ticket);
        assertFalse(p.resetToday(NOW));
        p.groupEvents().reconcile(ticket, null, true);
        assertTrue(p.resetToday(NOW));
        assertTrue(p.unlimitedAutomation(false));
        assertTrue(p.world().unlimited());
        assertEquals(5, new SocialPolicyStore(root).controls().groupMinutes());
        p.setWorld(p.world().withBudget(3, false, true));
        assertFalse(p.resetToday(NOW + DAY));
        p.setWorld(p.world().withBudget(0, false, false));
        assertFalse(p.resetToday(NOW + DAY));
    }
    @Test public void unlimitedRejectsLegacyEditsAndRestoresPreviousLimits() throws Exception {
        var p = new SocialPolicyStore(temp.newFolder().toPath());
        p.setWorld(p.world().withBudget(20, false, false));
        int events = p.groupEvents().balance(NOW).limit();
        var before = new com.huhutalk.network.GroupBudgetPayloads.Snapshot(UUID.randomUUID(), true,
                events, 0, events, 20, 0, false, null);
        var quote = WorldPlanChange.read(p, com.huhutalk.common.chat.WorldBudgetPreset.Access.ADMIN);
        assertTrue(p.unlimitedAutomation(true));
        assertFalse(GroupBudgetService.worldUnchanged(p, before));
        assertEquals(com.huhutalk.network.GroupBudgetPayloads.Status.STALE,
                GroupBudgetService.changePair(p, true, before, com.huhutalk.common.chat.WorldBudgetPreset.DAILY));
        assertThrows(IllegalStateException.class, () -> WorldPlanChange.applyLimits(p, quote, 8, 50, () -> true));
        assertThrows(IllegalStateException.class, () -> p.groupEvents().setLimit(1));
        assertThrows(IllegalStateException.class, () -> p.setWorld(p.world().withBudget(99, false, false)));
        var unlimited = new com.huhutalk.network.GroupBudgetPayloads.Snapshot(UUID.randomUUID(), true,
                events, 0, Long.MAX_VALUE, 20, 0, false, null);
        assertEquals(com.huhutalk.network.GroupBudgetPayloads.Status.FORBIDDEN,
                GroupBudgetService.changeWorld(p, true, unlimited, com.huhutalk.network.GroupBudgetPayloads.Field.EVENTS, 1));
        assertEquals(com.huhutalk.network.GroupBudgetPayloads.Status.FORBIDDEN,
                GroupBudgetService.changeWorld(p, true, unlimited, com.huhutalk.network.GroupBudgetPayloads.Field.CALLS, 20));
        assertEquals(com.huhutalk.network.GroupBudgetPayloads.Status.OK,
                GroupBudgetService.changeWorld(p, true, unlimited, com.huhutalk.network.GroupBudgetPayloads.Field.PAUSE, 1));
        assertFalse(p.hasBudgetForNewRequest(NOW));
        p.setWorld(p.world().withBudget(20, false, false));
        assertTrue(p.unlimitedAutomation(false));
        assertEquals(20, p.world().dailyLimit());
        assertEquals(events, p.groupEvents().balance(NOW).limit());
        assertFalse(GroupBudgetService.worldUnchanged(p, unlimited));
    }
    @Test public void legacyCallUnlimitedDoesNotUnlimitEventsAndDisabledCannotEnable() throws Exception {
        var p = new SocialPolicyStore(temp.newFolder().toPath());
        p.setWorld(p.world().withBudget(4, true, false));
        assertEquals(Integer.MAX_VALUE, p.remainingAutomatic(NOW));
        assertNotEquals(Long.MAX_VALUE, p.groupEvents().balance(NOW).remaining());
        p.setWorld(p.world().withBudget(4, true, true));
        assertFalse(p.unlimitedAutomation(true));
        p.setWorld(p.world().withBudget(0, false, false));
        assertFalse(p.unlimitedAutomation(true));
        p.setWorld(p.world().withBudget(4, false, false));
        p.groupEvents().setLimit(0);
        assertFalse(p.unlimitedAutomation(true));
    }

    @Test public void eventOnlyAndCombinedResetKeepBothGrossCounters() throws Exception {
        for (boolean withCall : new boolean[]{false, true}) {
            var root = temp.newFolder().toPath();
            var id = UUID.randomUUID();
            var group = UUID.randomUUID();
            var ticket = new GroupEventBudget.Ticket(id, group, GroupEventBudget.utcDay(NOW));
            var used = new GroupEventBudget.Entry(ticket, UUID.randomUUID(), GroupEventBudget.Status.USED);
            var ledger = new GroupEventBudget.State(1, java.util.Map.of(id, used));
            java.nio.file.Files.writeString(root.resolve("huhutalk-group-event-budget.json"),
                    new com.google.gson.Gson().toJson(ledger));
            var p = new SocialPolicyStore(root);
            p.setWorld(p.world().withBudget(1, false, false));
            if (withCall) {
                var r = p.reserveGroup(new Scope(UUID.randomUUID(), "maid"), Stage.GROUP_OPENING,
                        group, UUID.randomUUID(), NOW).request();
                assertTrue(p.settle(r.id(), Status.SUCCEEDED, "sent", null, null));
            }
            assertEquals(0, p.groupEvents().balance(NOW).remaining());
            assertEquals(withCall ? 1 : 0, p.usedToday(NOW));
            assertTrue(p.resetToday(NOW));
            p = new SocialPolicyStore(root);
            assertFalse(p.resetToday(NOW));
            assertEquals(1, p.groupEvents().balance(NOW).remaining());
            assertEquals(1, p.groupEvents().grossUsed(NOW));
            assertEquals(0, p.usedToday(NOW));
            assertEquals(withCall ? 1 : 0, p.grossToday(NOW));
            assertNull(p.groupEvents().reserve(id, group, NOW));
            assertNotNull(p.groupEvents().reserve(UUID.randomUUID(), group, NOW));
        }
    }
}
