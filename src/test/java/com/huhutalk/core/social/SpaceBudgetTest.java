package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

public class SpaceBudgetTest {
    private static final long NOW = 86_400_000L;
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final Scope scope = new Scope(UUID.randomUUID(), "maid");

    @Test public void lastAttemptIgnoresReleasedAndOtherOwnersAndSurvivesReload() throws Exception {
        var path = temp.newFolder().toPath();
        var store = new SocialPolicyStore(path);
        store.setWorld(store.world().withBudget(10, false, false));
        assertTrue(store.lastSpaceAttempt(scope.owner()).isEmpty());
        var first = store.reserveSpacePost(scope, Stage.SPACE_CREATION, UUID.randomUUID(), NOW).request();
        assertTrue(store.beginSpacePostDispatch(first, store.channelPermission(scope, Channel.SPACE_POST), NOW, "p", "m"));
        var released = store.reserveSpacePost(scope, Stage.SPACE_CREATION, UUID.randomUUID(), NOW + 1).request();
        assertTrue(store.releaseKnownUnsentSpacePost(released));
        var other = new Scope(UUID.randomUUID(), "other");
        store.reserveSpacePost(other, Stage.SPACE_CREATION, UUID.randomUUID(), NOW + 2);
        assertEquals(NOW, store.lastSpaceAttempt(scope.owner()).orElseThrow());
        assertEquals(NOW, new SocialPolicyStore(path).lastSpaceAttempt(scope.owner()).orElseThrow());
    }

    @Test public void sharedBalanceAndStageDeduplication() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(2, false, false));
        UUID event = UUID.randomUUID();
        store.holdReply(UUID.randomUUID(), NOW);
        assertEquals(1, store.remainingAutomatic(NOW));
        assertEquals(Admission.LIMIT, store.reserveSpacePost(scope, Stage.SPACE_SELECTION, event, NOW).admission());
        var creation = store.reserveSpacePost(scope, Stage.SPACE_CREATION, event, NOW).request();
        assertEquals(0, store.remainingAutomatic(NOW));
        assertTrue(store.releaseKnownUnsentSpacePost(creation));
        assertEquals(Admission.DUPLICATE, store.reserveSpacePost(scope, Stage.SPACE_CREATION, event, NOW).admission());
        assertEquals(1, store.remainingAutomatic(NOW));
        assertEquals(Integer.MAX_VALUE, unlimited(store, NOW));
        store.setWorld(store.world().withBudget(2, true, true));
        assertEquals(0, store.remainingAutomatic(NOW));
    }

    private int unlimited(SocialPolicyStore store, long now) throws Exception {
        store.setWorld(store.world().withBudget(2, true, false));
        return store.remainingAutomatic(now);
    }

    @Test public void trackedDispatchRespectsRevisionsAndDay() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(3, false, false));
        var permission = store.channelPermission(scope, Channel.SPACE_POST);
        UUID event = UUID.randomUUID();
        var selection = store.reserveSpacePost(scope, Stage.SPACE_SELECTION, event, NOW).request();
        assertFalse(store.beginSpacePostDispatch(selection, permission, NOW * 2, "provider", "model"));
        assertTrue(store.beginSpacePostDispatch(selection, permission, NOW, "provider", "model"));
        assertFalse(store.beginSpacePostDispatch(selection, permission, NOW, "provider", "model"));
        assertTrue(store.canDeliverSpacePost(selection, permission, NOW));
        store.observeSpacePostResponse(selection, 200, new Usage(4));
        assertEquals(new Usage(4), store.receipt(selection.id()).orElseThrow().usage());
        store.setOwnerRestrictions(scope.owner(), new Restrictions(false, false).withBlocked(Channel.SPACE_POST, true));
        store.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT);
        assertFalse(store.canDeliverSpacePost(selection, permission, NOW));
        assertFalse(store.releaseKnownUnsentSpacePost(selection));
        var creation = store.reserveSpacePost(scope, Stage.SPACE_CREATION, event, NOW).request();
        assertNotNull(creation);
        assertTrue(store.releaseKnownUnsentSpacePost(creation));
        assertEquals(1, store.usedToday(NOW));
    }
}
