package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static org.junit.Assert.assertEquals;

public class PrivateDirectorTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void preferenceRevisionsTrackCommittedChangesPerScope() throws Exception {
        var path = temp.newFolder().toPath();
        var store = new SocialPolicyStore(path);
        var first = new SocialPolicyStore.Scope(UUID.randomUUID(), "first");
        var second = new SocialPolicyStore.Scope(first.owner(), "second");
        store.setPreferences(first, SocialPolicyStore.Preferences.DEFAULT);
        assertEquals(0L, store.preferenceRevision(first));
        store.setPreferences(first, new SocialPolicyStore.Preferences(1, 0));
        store.setPreferences(first, new SocialPolicyStore.Preferences(1, 0));
        assertEquals(1L, store.preferenceRevision(first));
        assertEquals(0L, store.preferenceRevision(second));
        store.setPreferences(first, SocialPolicyStore.Preferences.DEFAULT);
        assertEquals(2L, store.preferenceRevision(first));
        assertEquals(0L, new SocialPolicyStore(path).preferenceRevision(first));
    }

    @Test public void collectsAcrossCycleAndRejectsChangedPreferences() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(20, false, false));
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var director = new PrivateDirector(store);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> { throw new AssertionError(); };
        var candidate = new PrivateDirector.Candidate(scope, UUID.randomUUID(), "p", "m", model,
                "work", () -> true, count::incrementAndGet);
        long now = 86_400_000L;
        director.offer(candidate, now);
        director.offer(candidate, now + 10_000);
        director.tick(now + 11_999, Runnable::run, () -> now + 11_999);
        assertEquals(0, count.get());
        store.setPreferences(scope, new SocialPolicyStore.Preferences(1, 0));
        director.tick(now + 12_000, Runnable::run, () -> now + 12_000);
        assertEquals(0, count.get());
        director.offer(candidate, now + 13_000);
        director.tick(now + 25_000, Runnable::run, () -> now + 25_000);
        assertEquals(1, count.get());
    }

    @Test public void recentReplyAndLowBudgetDropCandidates() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(2, false, false));
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var director = new PrivateDirector(store);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> { throw new AssertionError(); };
        var candidate = new PrivateDirector.Candidate(scope, UUID.randomUUID(), "p", "m", model,
                "work", () -> true, count::incrementAndGet);
        long now = 86_400_000L;
        director.offer(candidate, now);
        director.tick(now + 12_000, Runnable::run, () -> now + 12_000);
        assertEquals(0, count.get());
        store.setWorld(store.world().withBudget(20, false, false));
        director.replied(scope.owner(), now + 13_000);
        director.offer(candidate, now + 13_000);
        director.tick(now + 25_000, Runnable::run, () -> now + 25_000);
        assertEquals(0, count.get());
    }
    @Test public void jitterAndExpiredWindow() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withBudget(20, false, false));
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var director = new PrivateDirector(store);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> { throw new AssertionError(); };
        var candidate = new PrivateDirector.Candidate(scope, UUID.randomUUID(), "p", "m", model,
                "work", () -> true, count::incrementAndGet);
        long now = 86_400_000L;
        director.offer(candidate, now);
        director.tick(now + 12_050, Runnable::run, () -> now + 12_050);
        assertEquals(1, count.get());
        director.offer(candidate, now + 100_000);
        director.tick(now + 130_001, Runnable::run, () -> now + 130_001);
        director.tick(now + 140_000, Runnable::run, () -> now + 140_000);
        assertEquals(1, count.get());
    }

    @Test public void fourSameTimeSelectionAndCreationPairsCountAsFourRounds() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withActivity(SocialPolicyStore.Activity.ACTIVE).withBudget(100, false, false));
        var owner = UUID.randomUUID();
        long now = 86_400_000L;
        for (int i = 0; i < 4; i++) {
            var scope = new SocialPolicyStore.Scope(owner, "maid" + i);
            store.setPreferences(scope, new SocialPolicyStore.Preferences(1, 0));
            long time = now + i * 50 * 60_000L;
            var event = UUID.randomUUID();
            var batch = UUID.randomUUID();
            var selection = store.reservePrivateSelection(scope, event, time).request();
            org.junit.Assert.assertNotNull(selection);
            org.junit.Assert.assertTrue(store.beginLifeDispatch(selection, time, "p", "m"));
            org.junit.Assert.assertTrue(store.settleLifeFacts(selection, SocialPolicyStore.Status.SUCCEEDED, "selected:" + batch, null, null));
            store.releaseReply(event);
            var life = store.reserveLifeFacts(scope, batch, time, true).request();
            org.junit.Assert.assertNotNull(life);
            org.junit.Assert.assertTrue(store.beginLifeDispatch(life, time, "p", "m"));
            org.junit.Assert.assertTrue(store.settleLifeFacts(life, SocialPolicyStore.Status.SUCCEEDED, "ok", null, null));
        }
        var scope = new SocialPolicyStore.Scope(owner, "next");
        store.setPreferences(scope, new SocialPolicyStore.Preferences(1, 0));
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> { throw new AssertionError(); };
        var candidate = new PrivateDirector.Candidate(scope, UUID.randomUUID(), "p", "m", model,
                "work", () -> true, count::incrementAndGet);
        var director = new PrivateDirector(store);
        long later = now + 200 * 60_000L;
        director.offer(candidate, later);
        director.tick(later + 12_050, Runnable::run, () -> later + 12_050);
        assertEquals(1, count.get());
    }
    @Test public void twoUnansweredDeliveriesPauseUntilReplyAndQuietPeriod() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setWorld(store.world().withActivity(SocialPolicyStore.Activity.ACTIVE).withBudget(100, false, false));
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        store.setPreferences(scope, new SocialPolicyStore.Preferences(1, -1));
        long start = 86_400_000L;
        for (int i = 0; i < 2; i++) {
            long time = start + i * 50 * 60_000L;
            var life = store.reserveLifeFacts(scope, UUID.randomUUID(), time, true).request();
            org.junit.Assert.assertNotNull(life);
            org.junit.Assert.assertTrue(store.beginLifeDispatch(life, time, "p", "m"));
            var result = new SocialPolicyStore.LifeResult(null, "PRIVATE", "hello", null, null, UUID.randomUUID());
            org.junit.Assert.assertTrue(store.settleLifeFacts(life, SocialPolicyStore.Status.SUCCEEDED, "ok", null, result));
        }
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> { throw new AssertionError(); };
        var candidate = new PrivateDirector.Candidate(scope, UUID.randomUUID(), "p", "m", model,
                "work", () -> true, count::incrementAndGet);
        var director = new PrivateDirector(store);
        long later = start + 100 * 60_000L;
        director.offer(candidate, later);
        director.tick(later + 12_000, Runnable::run, () -> later + 12_000);
        assertEquals(0, count.get());
        director.replied(scope.owner(), later + 13_000);
        director.offer(candidate, later + 13_000);
        director.tick(later + 25_000, Runnable::run, () -> later + 25_000);
        assertEquals(0, count.get());
        director.offer(candidate, later + 313_000);
        director.tick(later + 325_000, Runnable::run, () -> later + 325_000);
        assertEquals(1, count.get());
    }
}
