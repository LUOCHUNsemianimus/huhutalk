package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static org.junit.Assert.*;

public class GroupMiningAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope leader = new Scope(UUID.randomUUID(), "leader");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void lastSlotAndLateHttpEvidenceSurviveRecovery() throws Exception {
        var root = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        store.setWorld(store.world().withDailyLimit(1));
        String trigger = UUID.randomUUID() + "/diamond/ASSIGNED/member_in_danger";
        var request = store.reserveMining(leader, trigger, NOW).request();
        assertFalse(store.hasBudgetForNewRequest(NOW));
        assertTrue(store.beginMining(request, NOW, "provider", "model"));
        store.releaseMining(request);
        assertFalse(store.canDeliverMining(request, NOW));

        var recovered = new SocialPolicyStore(root);
        assertEquals(DispatchState.UNKNOWN, recovered.receipt(request.id()).orElseThrow().dispatch().state());
        recovered.observeMining(request, 200, null);
        recovered.observeMining(request, 200, new Usage(3));
        recovered.observeMining(request, 200, new Usage(99));
        var receipt = recovered.receipt(request.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, receipt.status());
        assertEquals(DispatchState.RESPONDED, receipt.dispatch().state());
        assertEquals(new Usage(3), receipt.usage());
        assertFalse(recovered.canDeliverMining(request, NOW));
        assertEquals(1, recovered.usedToday(NOW));
        assertEquals(Admission.DUPLICATE, recovered.reserveMining(leader, trigger, NOW).admission());
    }

    @Test public void releasedTriggersRemainUniqueWithinTheirEntityScope() throws Exception {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        String plan = UUID.randomUUID().toString();
        var first = store.reserveMining(leader, plan + "/iron/1", NOW).request();
        assertNull(first.groupScope());
        store.releaseMining(first);
        store.releaseMining(first);
        store.observeMining(first, 200, new Usage(4));
        assertEquals(DispatchState.RELEASED, store.receipt(first.id()).orElseThrow().dispatch().state());
        assertEquals(0, store.usedToday(NOW));
        assertEquals(Admission.DUPLICATE, store.reserveMining(leader, plan + "/iron/1", NOW).admission());
        var second = store.reserveMining(leader, plan + "/iron/2", NOW).request();
        var otherOwner = new Scope(UUID.randomUUID(), leader.maidId());
        var other = store.reserveMining(otherOwner, plan + "/iron/1", NOW).request();
        assertNotEquals(first.id(), second.id());
        assertNotEquals(first.id(), other.id());
        assertEquals(2, store.usedToday(Stage.GROUP_MINING, NOW));
        assertEquals(0, store.usedToday(Stage.GROUP_AUTONOMOUS_REPLY, NOW));
    }
}
