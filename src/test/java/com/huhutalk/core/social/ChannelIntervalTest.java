package com.huhutalk.core.social;

import com.huhutalk.core.space.SpaceDirector;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChannelIntervalTest {
    private static final long M = 60_000L;
    @Test public void customSpaceIntervalThrottlesFallbackAndConcurrency() {
        var now = new AtomicLong();
        var director = new SpaceDirector(now::get);
        var pace = SpaceDirector.Pace.DAILY;
        assertFalse(director.mayPoll(SpaceDirector.Pace.OFF, 5));
        assertEquals(SpaceDirector.Due.ORDINARY, director.begin(pace, 5, true, 1, 1));
        assertFalse(director.mayPoll(pace, 5));
        director.finish(false);
        now.set(5 * M - 1);
        assertFalse(director.mayPoll(pace, 5));
        now.incrementAndGet();
        assertTrue(director.mayPoll(pace, 5));
        assertEquals(SpaceDirector.Due.ORDINARY, director.begin(pace, 5, true, 1, 1));
        director.finish(false);
        now.set(9 * M);
        assertFalse(director.mayPoll(pace, 5));
        now.set(10 * M);
        assertEquals(SpaceDirector.Due.FALLBACK, director.begin(pace, 5, true, 1, 1));
        director.finish(true);
        assertFalse(director.mayPoll(pace, 5));
    }
    @Test public void restoredAttemptSurvivesMidnight() {
        long day = 86_400_000L;
        var now = new AtomicLong(day - M);
        var director = new SpaceDirector(now::get);
        director.restoreAttempt(now.get());
        now.set(day + M);
        assertFalse(director.mayPoll(SpaceDirector.Pace.DAILY, 5));
        now.set(day + 4 * M);
        assertTrue(director.mayPoll(SpaceDirector.Pace.DAILY, 5));
    }
    @Test public void customSpaceReservesAtMostNextPostForOptionalCalls() {
        var now = new AtomicLong();
        var d = new SpaceDirector(now::get);
        var pace = SpaceDirector.Pace.DAILY;
        assertFalse(d.canSpend(pace, 5, 1, 1, 1));
        assertTrue(d.canSpend(pace, 5, 2, 1, 1));
        assertEquals(SpaceDirector.Due.ORDINARY, d.begin(pace, 5, true, 1, 1));
        d.finish(true);
        now.set(5 * M);
        assertFalse(d.canSpend(pace, 5, 1, 1, 1));
        assertEquals(SpaceDirector.Due.ORDINARY, d.begin(pace, 5, true, 1, 1));
        d.finish(true);
        now.set(240 * M - 10 * M);
        assertFalse(d.canSpend(pace, 5, 1, 1, 1));
        assertEquals(SpaceDirector.Due.FALLBACK, d.begin(pace, 5, true, 1, 1));
        d.finish(true);
        now.set(239 * M);
        assertFalse(d.canSpend(pace, 5, 1, 1, 1));
        now.set(240 * M);
        assertTrue(d.canSpend(pace, 5, 1, 1, 1));
    }
    @Test public void customPrivateIntervalAndTwoUnansweredRemainEffective() throws Exception {
        var root = java.nio.file.Files.createTempDirectory("private-interval-");
        var store = new SocialPolicyStore(root);
        store.setWorld(store.world().withActivity(SocialPolicyStore.Activity.ACTIVE).withBudget(100, false, false));
        store.setIntervals(0, 5, 0);
        var scope = new SocialPolicyStore.Scope(java.util.UUID.randomUUID(), "maid");
        var director = new PrivateDirector(store);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        SocialModel.Tracked model = (instruction, input, observer) -> { throw new AssertionError(); };
        var candidate = new PrivateDirector.Candidate(scope, java.util.UUID.randomUUID(), "p", "m", model,
                "work", () -> true, count::incrementAndGet);
        long start = 86_400_000L;
        for (int n = 0; n < 2; n++) {
            long time = start + n * 6 * M;
            var life = store.reserveLifeFacts(scope, java.util.UUID.randomUUID(), time, true).request();
            assertNotNull(life);
            assertTrue(store.beginLifeDispatch(life, time, "p", "m"));
            var result = new SocialPolicyStore.LifeResult(null, "PRIVATE", "hello", null, null, java.util.UUID.randomUUID());
            assertTrue(store.settleLifeFacts(life, SocialPolicyStore.Status.SUCCEEDED, "ok", null, result));
            if (n == 0) {
                director.offer(candidate, time + M);
                director.tick(time + M + 12_000, Runnable::run, () -> time + M + 12_000);
                assertEquals(0, count.get());
                director.offer(candidate, time + 5 * M);
                director.tick(time + 5 * M + 12_000, Runnable::run, () -> time + 5 * M + 12_000);
                assertEquals(1, count.get());
            }
        }
        long later = start + 12 * M;
        director.offer(candidate, later);
        director.tick(later + 12_000, Runnable::run, () -> later + 12_000);
        assertEquals(1, count.get());
    }
}
