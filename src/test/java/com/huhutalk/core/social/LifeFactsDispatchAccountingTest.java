package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static org.junit.Assert.*;

public class LifeFactsDispatchAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope scope = new Scope(UUID.randomUUID(), "maid");

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void reopenPreservesStartedStorageAndReleasesUnsentBatch() throws Exception {
        var world = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        var batch = UUID.randomUUID();
        var life = policy.reserveLifeFacts(scope, batch, NOW, true).request();
        var storage = policy.reserveStorageNotice(scope, UUID.randomUUID(), NOW, true).request();
        assertTrue(policy.beginLifeDispatch(storage, NOW, "provider", "model"));
        assertFalse(policy.beginLifeDispatch(storage, NOW, "provider", "model"));
        assertTrue(policy.canDeliverLifeDispatch(storage, NOW));

        var reopened = new SocialPolicyStore(world);
        reopened.observeLifeResponse(life, 200, new Usage(12));
        var released = reopened.receipt(life.id()).orElseThrow();
        assertEquals("not_dispatched", released.result());
        assertEquals(DispatchState.RELEASED, released.dispatch().state());
        assertNull(released.dispatch().httpStatus());
        assertNull(released.dispatch().provider());
        assertNull(released.usage());
        assertEquals(Admission.DUPLICATE, reopened.reserveLifeFacts(scope, batch, NOW, true).admission());

        reopened.observeLifeResponse(storage, 503, null);
        reopened.observeLifeResponse(storage, 200, new Usage(99));
        reopened.observeLifeResponse(storage, 503, new Usage(7));
        reopened.observeLifeResponse(storage, 503, new Usage(99));
        var receipt = reopened.receipt(storage.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, receipt.status());
        assertEquals(DispatchState.RESPONDED, receipt.dispatch().state());
        assertEquals(Integer.valueOf(503), receipt.dispatch().httpStatus());
        assertEquals(new Usage(7), receipt.usage());
        assertEquals(1, reopened.usedToday(NOW));
    }

    @Test public void unsentSettlementDropsUsageAndLegacySettlementKeepsIt() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        var storage = policy.reserveStorageNotice(scope, UUID.randomUUID(), NOW, true).request();
        var legacy = policy.reserveLifeFacts(scope, UUID.randomUUID(), NOW).request();
        assertFalse(policy.canDeliverLifeDispatch(storage, NOW));
        assertFalse(policy.settleLifeFacts(storage, Status.SUCCEEDED, "fixture", new Usage(3), null));
        assertNull(policy.receipt(storage.id()).orElseThrow().usage());
        assertEquals("not_dispatched", policy.receipt(storage.id()).orElseThrow().result());
        assertNull(legacy.dispatch());
        assertTrue(policy.settleLifeFacts(legacy, Status.SUCCEEDED, "fixture", new Usage(5), null));
        assertEquals(new Usage(5), policy.receipt(legacy.id()).orElseThrow().usage());
        assertEquals(1, policy.usedToday(NOW));
    }
}
