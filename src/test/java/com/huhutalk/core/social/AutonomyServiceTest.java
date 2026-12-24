package com.huhutalk.core.social;

import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.AutonomyService.*;

public class AutonomyServiceTest {
    @Test public void accessFollowsWorldAuthority() {
        assertFalse(permitted(WorldPlanChange.access(false, true, 2, false)));
        assertTrue(permitted(WorldPlanChange.access(false, true, 2, true)));
        assertTrue(permitted(WorldPlanChange.access(true, false, 1, false)));
        assertEquals(Access.VIEW, WorldPlanChange.access(true, true, 1, false));
    }

    @Test public void ticketExpiresAndRequiresExactToken() {
        UUID token = UUID.randomUUID();
        assertTrue(validTicket(token, token, 9, 10));
        assertFalse(validTicket(token, token, 10, 10));
        assertFalse(validTicket(UUID.randomUUID(), token, 9, 10));
        assertFalse(validTicket(null, token, 9, 10));
    }

    @Test public void remindersUseNetUsageAndSuppressPending() {
        assertEquals(Reason.NONE, reason(false, true, false, false, 74, 100));
        assertEquals(Reason.LOW, reason(false, true, false, false, 75, 100));
        assertEquals(Reason.EXHAUSTED, reason(false, true, false, false, 100, 100));
        assertEquals(Reason.PENDING, reason(false, true, false, true, 100, 100));
        assertEquals(Reason.PAUSED, reason(true, true, true, false, 100, 100));
        assertEquals(Reason.DISABLED, reason(false, false, false, false, 0, 0));
        assertEquals(Reason.UNLIMITED, reason(false, true, true, false, 100, 100));
        assertFalse(validMinutes(4));
        assertTrue(validMinutes(0));
        assertTrue(validMinutes(240));
        assertFalse(validMinutes(241));
    }

    @Test public void paymentAndReserveNoticesRespectStopConditions() {
        var ready = new com.huhutalk.core.social.groupdialogue.GroupPaymentService.Diagnostic(
                com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding.SOLE,
                com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.READY);
        var exhausted = new com.huhutalk.core.social.groupdialogue.GroupPaymentService.Diagnostic(
                ready.funding(), com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.DAILY_LIMIT);
        assertEquals(Notice.PAYMENT_MINE, decideNotice(true, exhausted, false, false, 100, 100, false, 100, 100));
        assertEquals(Notice.NONE, decideNotice(false, exhausted, false, false, 100, 100, false, 0, 100));
        assertEquals(Notice.PAYMENT_RESERVE, decideNotice(true, ready, false, false, 0, 100, false, 0, 100));
        assertEquals(Notice.WORLD_RESERVE, decideNotice(true, ready, true, false, 75, 100, false, 0, 100));
        assertEquals(Notice.WORLD_CALLS, decideNotice(true, ready, true, false, 100, 100, false, 100, 100));
        assertEquals(Notice.WORLD_EVENTS, decideNotice(true, ready, true, false, 0, 100, false, 100, 100));
        assertEquals(Notice.NONE, decideNotice(true, ready, true, false, 74, 100, false, 0, 100));
        var shared = new com.huhutalk.core.social.groupdialogue.GroupPaymentService.Diagnostic(
                com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding.SHARED, ready.state());
        assertEquals(Notice.NONE, decideNotice(true, shared, false, false, 0, 100, false, 0, 100));
    }
    private static State snapshot(boolean authority, World world, Mine mine, boolean mineAuthority) {
        return new State(Status.OK, null, authority, mineAuthority, world, mine, null, false, Notice.NONE, false, false);
    }
    @Test public void worldActionsRespectUsageAndReservations() {
        World finite = new World(1, 1, 10, 0, 0, 10, false, false, false, Reason.NONE);
        assertTrue(eligible(Action.RESET_WORLD, snapshot(true, finite, null, false)));
        assertFalse(eligible(Action.RESET_WORLD, snapshot(false, finite, null, false)));
        assertFalse(eligible(Action.RESET_WORLD, snapshot(true, new World(0, 1, 10, 0, 1, 10, false, false, false, Reason.NONE), null, false)));
        assertFalse(eligible(Action.RESET_WORLD, snapshot(true, new World(2, 2, 10, 0, 0, 10, false, true, false, Reason.UNLIMITED), null, false)));
        assertTrue(eligible(Action.RESET_WORLD, snapshot(true, new World(2, 2, 10, 1, 1, 10, false, true, false, Reason.UNLIMITED), null, false)));
        assertFalse(eligible(Action.UNLIMIT_WORLD, snapshot(true, new World(1, 1, 10, 0, 0, 0, false, false, false, Reason.DISABLED), null, false)));
        assertFalse(eligible(Action.UNLIMIT_WORLD, snapshot(true, new World(1, 1, 10, 0, 0, 10, false, false, false, Reason.PENDING), null, false)));
        World pausedUnlimited = new World(1, 1, 10, 1, 1, 10, true, false, true, Reason.PAUSED);
        assertTrue(eligible(Action.RESTORE_WORLD, snapshot(true, pausedUnlimited, null, false)));
        assertFalse(eligible(Action.RESET_WORLD, snapshot(true, pausedUnlimited, null, false)));
    }
    @Test public void paymentActionsRespectLimitsAndAuthority() {
        Mine finite = new Mine(1, 10, false, false, Reason.NONE);
        assertTrue(eligible(Action.RESET_MINE, snapshot(false, null, finite, true)));
        assertFalse(eligible(Action.RESET_MINE, snapshot(false, null, finite, false)));
        assertFalse(eligible(Action.RESET_MINE, snapshot(false, null, new Mine(0, 10, false, false, Reason.NONE), true)));
        assertFalse(eligible(Action.UNLIMIT_MINE, snapshot(false, null, new Mine(0, 0, false, false, Reason.DISABLED), true)));
        Mine unlimited = new Mine(3, -1, true, false, Reason.UNLIMITED);
        assertTrue(eligible(Action.RESTORE_MINE, snapshot(false, null, unlimited, true)));
        assertFalse(eligible(Action.RESET_MINE, snapshot(false, null, unlimited, true)));
        assertFalse(eligible(Action.RESTORE_MINE, snapshot(false, null, new Mine(3, -1, true, true, Reason.PAUSED), true)));
    }
    @Test public void rhythmActionsRequireWorldAuthorityAndExactParameters() {
        for (Action action : new Action[]{Action.INTERVALS, Action.RHYTHM_SAVE, Action.RHYTHM_DAILY, Action.RHYTHM_ACTIVE}) {
            assertFalse(eligible(action, snapshot(false, null, null, true)));
            assertTrue(eligible(action, snapshot(true, null, null, false)));
            assertTrue(validParameters(action, 0, 0, 0));
            if (action != Action.INTERVALS) assertFalse(validParameters(action, 5, 0, 0));
        }
        assertTrue(validParameters(Action.INTERVALS, 5, 0, 240));
        assertFalse(validParameters(Action.INTERVALS, 4, 0, 0));
        assertFalse(validParameters(Action.INTERVALS, 0, 241, 0));
    }

    @Test public void unifiedAndIntervalActionsRequireOkWorldAuthority() {
        Action[] actions = {Action.UNIFIED_SAVE, Action.UNIFIED_DAILY, Action.UNIFIED_ACTIVE, Action.INTERVALS};
        for (Action action : actions) {
            assertFalse(eligible(action, null));
            for (Status status : Status.values()) {
                for (boolean worldAuthority : new boolean[]{false, true}) {
                    for (boolean mineAuthority : new boolean[]{false, true}) {
                        State state = new State(status, null, worldAuthority, mineAuthority,
                                null, null, null, false, Notice.NONE, false, false);
                        assertEquals(action + " " + status + " world=" + worldAuthority + " mine=" + mineAuthority,
                                status == Status.OK && worldAuthority, eligible(action, state));
                    }
                }
            }
            Access local = WorldPlanChange.access(true, false, 1, false);
            Access admin = WorldPlanChange.access(false, true, 2, true);
            Access view = WorldPlanChange.access(true, true, 1, false);
            assertEquals(Access.LOCAL, local);
            assertEquals(Access.ADMIN, admin);
            assertEquals(Access.VIEW, view);
            assertTrue(eligible(action, snapshot(permitted(local), null, null, false)));
            assertTrue(eligible(action, snapshot(permitted(admin), null, null, false)));
            assertFalse(eligible(action, snapshot(permitted(view), null, null, true)));
        }
    }

    @Test public void unifiedPresetsRejectMinutesAndIntervalsEnforceEachBoundary() {
        for (Action action : new Action[]{Action.UNIFIED_SAVE, Action.UNIFIED_DAILY, Action.UNIFIED_ACTIVE}) {
            assertTrue(validParameters(action, 0, 0, 0));
            assertFalse(validParameters(action, 5, 0, 0));
            assertFalse(validParameters(action, 0, 5, 0));
            assertFalse(validParameters(action, 0, 0, 5));
            assertFalse(validParameters(action, -1, 0, 0));
        }
        for (int minutes : new int[]{-1, 1, 4, 241}) {
            assertFalse(validParameters(Action.INTERVALS, minutes, 0, 0));
            assertFalse(validParameters(Action.INTERVALS, 0, minutes, 0));
            assertFalse(validParameters(Action.INTERVALS, 0, 0, minutes));
        }
        for (int minutes : new int[]{0, 5, 240}) {
            assertTrue(validParameters(Action.INTERVALS, minutes, 0, 0));
            assertTrue(validParameters(Action.INTERVALS, 0, minutes, 0));
            assertTrue(validParameters(Action.INTERVALS, 0, 0, minutes));
        }
    }
}
