package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static org.junit.Assert.*;

public class AgentTaskReportAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope maid = new Scope(UUID.randomUUID(), "fixture-maid");

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void revocationBeforeSendReleasesAndRetainsEventDeduplication() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        var event = UUID.randomUUID();
        var permission = store.outingPermission(maid);
        var request = store.reserveTaskReport(maid, event, "fixture", NOW).request();
        store.setOwnerRestrictions(maid.owner(), new Restrictions(false, true));
        assertFalse(store.beginTaskReportDispatch(request, permission, NOW, "provider", "model"));
        store.settleLifeFacts(request, Status.FAILED, "dispatch_denied", null, request.lifeResult());
        store.observeTaskReportResponse(request, 200, new Usage(3));
        store.setOwnerRestrictions(maid.owner(), Restrictions.INHERIT);
        var receipt = store.receipt(request.id()).orElseThrow();
        assertUndispatched(receipt);
        assertEquals(request.lifeResult(), receipt.lifeResult());
        assertEquals(0, store.usedToday(NOW));
        assertEquals(Admission.DUPLICATE, store.reserveTaskReport(maid, event, "fixture", NOW).admission());
    }

    @Test
    public void startedLastSlotRetainsDebitAndAcceptsLateMatchingHttpUsage() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withDailyLimit(1));
        var permission = store.outingPermission(maid);
        var request = store.reserveTaskReport(maid, UUID.randomUUID(), "fixture", NOW).request();
        assertFalse(store.canDeliverTaskReport(request, permission, NOW));
        assertTrue(store.beginTaskReportDispatch(request, permission, NOW, "provider", "model"));
        assertFalse(store.beginTaskReportDispatch(request, permission, NOW, "other", "other"));
        assertEquals(DispatchState.UNKNOWN, store.receipt(request.id()).orElseThrow().dispatch().state());
        assertTrue(store.canDeliverTaskReport(request, permission, NOW));
        store.setWorld(store.world().withDailyLimit(0));
        assertFalse(store.canDeliverTaskReport(request, permission, NOW));
        store.settleLifeFacts(request, Status.UNKNOWN, "no_callback", null, request.lifeResult());
        store.observeTaskReportResponse(request, 503, null);
        store.observeTaskReportResponse(request, 200, new Usage(99));
        store.observeTaskReportResponse(request, 503, new Usage(3));
        store.observeTaskReportResponse(request, 503, new Usage(99));
        var receipt = store.receipt(request.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, receipt.status());
        assertEquals("no_callback", receipt.result());
        assertEquals(DispatchState.RESPONDED, receipt.dispatch().state());
        assertEquals(Integer.valueOf(503), receipt.dispatch().httpStatus());
        assertEquals("provider", receipt.dispatch().provider());
        assertEquals("model", receipt.dispatch().model());
        assertEquals(new Usage(3), receipt.usage());
        assertEquals(1, store.usedToday(NOW));
    }

    @Test
    public void settlementReturnsFinalStatusWhenTransportNeverStarted() throws Exception {
        var world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var request = store.reserveTaskReport(maid, UUID.randomUUID(), "fixture", NOW).request();
        assertFalse(store.settleLifeFacts(request, Status.SUCCEEDED, "candidate", new Usage(3),
                request.lifeResult()));
        var reopened = new SocialPolicyStore(world);
        var receipt = reopened.receipt(request.id()).orElseThrow();
        assertUndispatched(receipt);
        assertEquals(request.lifeResult(), receipt.lifeResult());
        assertEquals(0, reopened.usedToday(NOW));
    }

    @Test
    public void reopeningReleasesOnlyTheReservationThatNeverStarted() throws Exception {
        var world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var started = store.reserveTaskReport(maid, UUID.randomUUID(), "fixture", NOW).request();
        assertTrue(store.beginTaskReportDispatch(started, store.outingPermission(maid), NOW, "provider", "model"));
        var another = new Scope(maid.owner(), "another-maid");
        var held = store.reserveTaskReport(another, UUID.randomUUID(), "fixture", NOW).request();
        var reopened = new SocialPolicyStore(world);
        assertUndispatched(reopened.receipt(held.id()).orElseThrow());
        var interrupted = reopened.receipt(started.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, interrupted.status());
        assertEquals("interrupted", interrupted.result());
        assertEquals(DispatchState.UNKNOWN, interrupted.dispatch().state());
        assertEquals("provider", interrupted.dispatch().provider());
        assertEquals("model", interrupted.dispatch().model());
        reopened.observeTaskReportResponse(started, 200, new Usage(3));
        assertEquals(new Usage(3), reopened.receipt(started.id()).orElseThrow().usage());
        assertEquals(1, reopened.usedToday(NOW));
    }

    private static void assertUndispatched(SocialPolicyStore.Request receipt) {
        assertEquals(Status.UNKNOWN, receipt.status());
        assertEquals("not_dispatched", receipt.result());
        assertEquals(DispatchState.RELEASED, receipt.dispatch().state());
        assertNull(receipt.dispatch().provider());
        assertNull(receipt.dispatch().model());
        assertNull(receipt.dispatch().httpStatus());
        assertNull(receipt.usage());
    }
}
