package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class SpaceAutomaticDispatchAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope maid = new Scope(UUID.randomUUID(), "fixture-maid");

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void revokedPermissionReleasesReservationAndRetainsDeduplication() throws Exception {
        for (var stage : List.of(Stage.SPACE_COMMENT, Stage.SPACE_REPLY)) {
            var store = new SocialPolicyStore(temp.newFolder().toPath());
            var event = UUID.randomUUID();
            var permission = store.channelPermission(maid, Channel.SPACE_INTERACTION);
            var held = store.reserveSpaceInteraction(maid, stage, event, 1, NOW, true).request();
            store.setOwnerRestrictions(maid.owner(), new Restrictions(true, false));
            store.setOwnerRestrictions(maid.owner(), Restrictions.INHERIT);
            assertFalse(store.beginSpaceDispatch(held, permission, NOW, "provider", "model"));
            store.observeSpaceResponse(held, 200, new Usage(10));
            assertFalse(store.settle(held.id(), Status.FAILED, "denied", new Usage(10), null));
            var receipt = store.receipt(held.id()).orElseThrow();
            assertEquals(Status.UNKNOWN, receipt.status());
            assertEquals("not_dispatched", receipt.result());
            assertEquals(DispatchState.RELEASED, receipt.dispatch().state());
            assertNull(receipt.usage());
            assertNull(receipt.dispatch().httpStatus());
            assertEquals(0, store.usedToday(NOW));
            assertEquals(Admission.DUPLICATE, store.reserveSpaceInteraction(maid, stage, event, 1, NOW, true).admission());
        }
    }

    @Test
    public void lastHeldSlotStartsOnceAndLateUsageUpdatesOriginalReceipt() throws Exception {
        for (var stage : List.of(Stage.SPACE_COMMENT, Stage.SPACE_REPLY)) {
            var world = temp.newFolder().toPath();
            var store = new SocialPolicyStore(world);
            store.setWorld(store.world().withDailyLimit(1));
            var permission = store.channelPermission(maid, Channel.SPACE_INTERACTION);
            var held = store.reserveSpaceInteraction(maid, stage, UUID.randomUUID(), 1, NOW, true).request();
            assertFalse(store.hasBudgetForNewRequest(NOW));
            assertFalse(store.canDeliverSpaceInteraction(held, permission, NOW));
            assertFalse(store.beginSpaceDispatch(held, permission, NOW + NOW, "provider", "model"));
            assertTrue(store.beginSpaceDispatch(held, permission, NOW, "provider", "model"));
            assertFalse(store.beginSpaceDispatch(held, permission, NOW, "other", "model"));
            assertTrue(store.canDeliverSpaceInteraction(held, permission, NOW));
            store.setOwnerRestrictions(maid.owner(), new Restrictions(true, false));
            assertFalse(store.canDeliverSpaceInteraction(held, permission, NOW));

            var reopened = new SocialPolicyStore(world);
            var interrupted = reopened.receipt(held.id()).orElseThrow();
            assertEquals(Status.UNKNOWN, interrupted.status());
            assertEquals(DispatchState.UNKNOWN, interrupted.dispatch().state());
            assertEquals("provider", interrupted.dispatch().provider());
            assertEquals("model", interrupted.dispatch().model());

            reopened.observeSpaceResponse(held, 503, null);
            reopened.observeSpaceResponse(held, 200, new Usage(99));
            reopened.observeSpaceResponse(held, 503, new Usage(3));
            reopened.observeSpaceResponse(held, 503, new Usage(99));
            var receipt = reopened.receipt(held.id()).orElseThrow();
            assertEquals(Status.UNKNOWN, receipt.status());
            assertEquals(DispatchState.RESPONDED, receipt.dispatch().state());
            assertEquals(Integer.valueOf(503), receipt.dispatch().httpStatus());
            assertEquals(new Usage(3), receipt.usage());
            assertEquals(1, reopened.usedToday(NOW));
        }
    }

    @Test
    public void reopenReleasesUnsentTrackedAndKeepsLegacyAccounting() throws Exception {
        var world = temp.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        var held = store.reserveSpaceInteraction(maid, Stage.SPACE_REPLY, UUID.randomUUID(), 1, NOW, true).request();
        var legacy = store.reserveSpaceInteraction(maid, Stage.SPACE_COMMENT, UUID.randomUUID(), 1, NOW).request();
        assertTrue(store.settle(legacy.id(), Status.SUCCEEDED, "space_comment", new Usage(5), null));
        var reopened = new SocialPolicyStore(world);
        var released = reopened.receipt(held.id()).orElseThrow();
        assertEquals(DispatchState.RELEASED, released.dispatch().state());
        assertEquals("not_dispatched", released.result());
        reopened.observeSpaceResponse(legacy, 200, new Usage(99));
        var historical = reopened.receipt(legacy.id()).orElseThrow();
        assertNull(historical.dispatch());
        assertEquals(new Usage(5), historical.usage());
        assertEquals(1, reopened.usedToday(NOW));
    }
}
