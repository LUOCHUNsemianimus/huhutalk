package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.UUID;
import static com.huhutalk.core.social.SocialPolicyStore.*;
import static org.junit.Assert.*;

public class PrivateLedgerTest {
    private static final long NOW = 86_400_000L;
    private static final long MINUTE = 60_000L;
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final Scope scope = new Scope(UUID.randomUUID(), "maid");

    @Test public void cancellationAndRestartDeduplicate() throws Exception {
        var path = temp.newFolder().toPath();
        var store = new SocialPolicyStore(path);
        store.setWorld(store.world().withBudget(2, false, false));
        UUID event = UUID.randomUUID();
        var request = store.reservePrivateSelection(scope, event, NOW).request();
        assertNotNull(request);
        assertEquals(0, store.remainingAutomatic(NOW));
        assertEquals(Admission.DUPLICATE, store.reservePrivateSelection(scope, event, NOW).admission());
        store.releaseReply(event);
        store.settleLifeFacts(request, Status.FAILED, "cancelled", null, null);
        assertEquals(0, store.usedToday(NOW));
        assertTrue(store.privateHistory(scope.owner(), 0).isEmpty());
        var reopened = new SocialPolicyStore(path);
        assertEquals(Admission.DUPLICATE, reopened.reservePrivateSelection(scope, event, NOW).admission());
        var interrupted = reopened.reservePrivateSelection(scope, UUID.randomUUID(), NOW).request();
        assertNotNull(interrupted);
        reopened = new SocialPolicyStore(path);
        assertEquals(0, reopened.usedToday(NOW));
        assertEquals(DispatchState.RELEASED, reopened.receipt(interrupted.id()).orElseThrow().dispatch().state());
    }

    @Test public void sentIsChargedAndHistoryIsOwnerScoped() throws Exception {
        var path = temp.newFolder().toPath();
        var store = new SocialPolicyStore(path);
        store.setWorld(store.world().withBudget(4, false, false));
        UUID event = UUID.randomUUID();
        var request = store.reservePrivateSelection(scope, event, NOW).request();
        assertTrue(store.takePrivateHold(event, NOW));
        assertFalse(store.takePrivateHold(event, NOW));
        assertTrue(store.beginLifeDispatch(request, NOW, "provider", "model"));
        assertTrue(store.canDeliverLifeDispatch(request, NOW));
        store.observeLifeResponse(request, 200, new Usage(7));
        assertTrue(store.settleLifeFacts(request, Status.SUCCEEDED, "ok", null, null));
        assertEquals(1, store.usedToday(NOW));
        assertEquals(new Usage(7), store.receipt(request.id()).orElseThrow().usage());
        var reopened = new SocialPolicyStore(path);
        assertEquals(1, reopened.privateHistory(scope.owner(), NOW).size());
        assertTrue(reopened.privateHistory(scope.owner(), NOW + 1).isEmpty());
        assertTrue(reopened.privateHistory(UUID.randomUUID(), 0).isEmpty());
        assertEquals(Admission.DUPLICATE, reopened.reservePrivateSelection(scope, event, NOW).admission());
    }

    @Test public void budgetPermissionsAndExpiry() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(1, false, false));
        assertEquals(Admission.LIMIT, store.reservePrivateSelection(scope, UUID.randomUUID(), NOW).admission());
        store.setWorld(store.world().withBudget(4, false, false));
        store.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT.withBlocked(Channel.PRIVATE_CHAT, true));
        assertEquals(Admission.DISABLED, store.reservePrivateSelection(scope, UUID.randomUUID(), NOW).admission());
        store.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT.withSocialBlocked(true));
        assertEquals(Admission.DISABLED, store.reservePrivateSelection(scope, UUID.randomUUID(), NOW).admission());
        store.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT);
        UUID event = UUID.randomUUID();
        assertNotNull(store.reservePrivateSelection(scope, event, NOW).request());
        assertFalse(store.takePrivateHold(event, NOW + 90_000));
    }

    @Test public void preferenceUsesActivityAndSharingIntervals() throws Exception {
        int[][] intervals = {{240, 180, 140}, {180, 110, 70}, {120, 80, 45}};
        Activity[] activities = {Activity.QUIET, Activity.DAILY, Activity.ACTIVE};
        for (int a = 0; a < activities.length; a++) {
            for (int sharing = -1; sharing <= 1; sharing++) {
                var store = new SocialPolicyStore(temp.newFolder().toPath());
                store.setWorld(store.world().withActivity(activities[a]).withBudget(10, false, false));
                store.setPreferences(scope, new Preferences(sharing, -1));
                assertNotNull(store.reserveLifeFacts(scope, UUID.randomUUID(), NOW).request());
                long due = NOW + intervals[a][sharing + 1] * MINUTE;
                assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, UUID.randomUUID(), due - 1));
                assertEquals(Admission.RESERVED, store.lifeFactsAdmission(scope, UUID.randomUUID(), due));
            }
        }
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(10, false, false));
        assertNotNull(store.reserveLifeFacts(scope, UUID.randomUUID(), NOW).request());
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, UUID.randomUUID(), NOW + 180 * MINUTE));
        store.setPreferences(scope, new Preferences(0, -1));
        store.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT.withBlocked(Channel.PRIVATE_CHAT, true));
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, UUID.randomUUID(), NOW + 180 * MINUTE));
    }
}
