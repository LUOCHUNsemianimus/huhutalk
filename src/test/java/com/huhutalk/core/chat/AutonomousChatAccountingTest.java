package com.huhutalk.core.chat;

import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static org.junit.Assert.*;

public class AutonomousChatAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope scope = new Scope(UUID.randomUUID(), "narrator");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void separateExchangesRetainTheirOwnLateEvidence() throws Exception {
        var root = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        store.setWorld(store.world().withDailyLimit(2));
        var first = store.beginAutonomousNarration(scope, NOW, "site", "model").request();
        var second = store.beginAutonomousNarration(scope, NOW, "site", "model").request();
        assertNotEquals(first.id(), second.id());
        assertEquals(scope, first.scope());
        assertEquals(scope, second.scope());
        assertEquals(Admission.LIMIT, store.beginAutonomousNarration(scope, NOW, "site", "model").admission());

        store.observeAutonomousNarration(first, 200, null);
        store.observeAutonomousNarration(second, 429, null);
        var recovered = new SocialPolicyStore(root);
        recovered.observeAutonomousNarration(first, 200, new Usage(7));
        recovered.observeAutonomousNarration(first, 200, new Usage(99));
        recovered.observeAutonomousNarration(second, 200, new Usage(88));
        assertEquals(new Usage(7), recovered.receipt(first.id()).orElseThrow().usage());
        var secondReceipt = recovered.receipt(second.id()).orElseThrow();
        assertEquals(DispatchState.RESPONDED, secondReceipt.dispatch().state());
        assertEquals(Integer.valueOf(429), secondReceipt.dispatch().httpStatus());
        assertNull(secondReceipt.usage());
        assertEquals(2, recovered.usedToday(Stage.AUTONOMOUS_NARRATION, NOW));
        assertEquals(0, recovered.usedToday(Stage.WORLD_EVENT, NOW));
    }

    @Test public void zeroTokensRetainSuccessfulHeaders() throws Exception {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        store.setWorld(store.world().withDailyLimit(1));
        var request = store.beginAutonomousNarration(scope, NOW, "site", "model").request();
        store.observeAutonomousNarration(request, 200, null);
        assertNull(AutonomousChatAccounting.positiveUsage(0));
        var receipt = store.receipt(request.id()).orElseThrow();
        assertEquals(Integer.valueOf(200), receipt.dispatch().httpStatus());
        assertNull(receipt.usage());
        assertEquals(new Usage(3), AutonomousChatAccounting.positiveUsage(3));
    }

    @Test public void continuationRequiresTheSameMaidInstance() {
        Object maid = new Object();
        assertTrue(AutonomousChatAccounting.sameSpeaker(maid, maid));
        assertFalse(AutonomousChatAccounting.sameSpeaker(maid, new Object()));
        assertFalse(AutonomousChatAccounting.sameSpeaker(null, null));
    }

    @Test public void pausedWorldDoesNotTakeLastSlot() throws Exception {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        var enabled = store.world().withDailyLimit(1);
        store.setWorld(enabled.withActivity(SocialPolicyStore.Activity.OFF));
        assertEquals(Admission.DISABLED, store.beginAutonomousNarration(scope, NOW, "site", "model").admission());
        assertEquals(0, store.usedToday(NOW));
        store.setWorld(enabled);
        assertEquals(Admission.RESERVED, store.beginAutonomousNarration(scope, NOW, "site", "model").admission());
        assertEquals(1, store.usedToday(NOW));
    }
}
