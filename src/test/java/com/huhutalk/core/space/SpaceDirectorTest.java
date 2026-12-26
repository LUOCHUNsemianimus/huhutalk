package com.huhutalk.core.space;

import com.huhutalk.core.social.LifePostHint;
import com.huhutalk.core.social.MaidLifeDecision;
import org.junit.Test;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class SpaceDirectorTest {
    private static final long M = 60_000L;
    @Test public void pollingAndRestoredAttemptBoundaries() {
        var now = new AtomicLong(100 * M); var d = new SpaceDirector(now::get);
        assertFalse(d.mayPoll(SpaceDirector.Pace.OFF));
        assertTrue(d.mayPoll(SpaceDirector.Pace.DAILY));
        assertEquals(SpaceDirector.Due.NONE, d.due(SpaceDirector.Pace.DAILY, false, 100, 1));
        assertTrue(d.mayPoll(SpaceDirector.Pace.DAILY));
        d.restoreAttempt(now.get());
        now.addAndGet(25 * M - 1); assertFalse(d.mayPoll(SpaceDirector.Pace.DAILY));
        now.incrementAndGet(); assertTrue(d.mayPoll(SpaceDirector.Pace.DAILY));
        assertEquals(SpaceDirector.Due.ORDINARY, d.begin(SpaceDirector.Pace.DAILY, true, 100, 1));
        assertFalse(d.mayPoll(SpaceDirector.Pace.DAILY));
        d.finish(false);
        now.set(145 * M - 1); assertFalse(d.mayPoll(SpaceDirector.Pace.DAILY));
        now.incrementAndGet(); assertTrue(d.mayPoll(SpaceDirector.Pace.DAILY));
        now.set(99 * M); assertFalse(d.mayPoll(SpaceDirector.Pace.DAILY));
    }
    @Test public void timingQuotaAndFailureThrottle() {
        var now = new AtomicLong(0); var d = new SpaceDirector(now::get);
        assertEquals(SpaceDirector.Due.NONE, d.begin(SpaceDirector.Pace.OFF, true, 100, 2));
        assertEquals(SpaceDirector.Due.NONE, d.begin(SpaceDirector.Pace.DAILY, true, 10, 2));
        assertEquals(10, d.protectedCalls(SpaceDirector.Pace.DAILY, 0, 2));
        assertEquals(SpaceDirector.Due.ORDINARY, d.begin(SpaceDirector.Pace.DAILY, true, 12, 2));
        assertEquals(SpaceDirector.Due.NONE, d.begin(SpaceDirector.Pace.DAILY, true, 100, 2));
        d.finish(false);
        now.set(25*M); assertEquals(SpaceDirector.Due.ORDINARY, d.begin(SpaceDirector.Pace.DAILY, true, 100, 2)); d.finish(false);
        now.set(45*M); assertEquals(SpaceDirector.Due.FALLBACK, d.begin(SpaceDirector.Pace.DAILY, true, 2, 2)); d.finish(false);
        assertEquals(SpaceDirector.Due.NONE, d.begin(SpaceDirector.Pace.DAILY, true, 2, 2));
        now.set(70*M); assertEquals(SpaceDirector.Due.FALLBACK, d.begin(SpaceDirector.Pace.DAILY, true, 2, 2)); d.finish(true);
        now.set(240*M); assertEquals(0, d.protectedCalls(SpaceDirector.Pace.DAILY, now.get(), 2));
    }
    @Test public void strictAnonymousSelectionAndCreation() {
        var list = List.of(new SpaceDirector.Candidate(new LifePostHint("work", "humor", false), 20, true),
                           new SpaceDirector.Candidate(null, 30, true));
        String input = SpaceDirector.selectionInput(list, true);
        assertTrue(input.contains("c0")); assertFalse(input.contains("humor"));
        assertTrue(SpaceDirector.parseSelection("{\"author\":\"c0\",\"angle\":\"humor\",\"commenters\":[\"c1\"]}", list, false).isPresent());
        assertTrue(SpaceDirector.parseSelection("{\"author\":\"real-id\",\"angle\":\"humor\"}", list, false).isEmpty());
        assertTrue(SpaceDirector.parseSelection("{\"silent\":true}", list, false).isEmpty());
        assertTrue(SpaceDirector.parseSelection("{\"author\":\"c0\",\"author\":\"c1\",\"angle\":\"humor\"}", list, true).isEmpty());
        var post = SpaceDirector.parseCreation("{\"outlet\":\"space\",\"body\":\"hello\",\"angle\":\"humor\",\"photo\":\"space_photo\"}", false, true);
        assertEquals(MaidLifeDecision.Outlet.SPACE, post.orElseThrow().outlet());
        assertTrue(SpaceDirector.parseCreation("{\"outlet\":\"space\",\"body\":\"x\",\"angle\":\"humor\",\"photo\":\"space_photo\"}", false, false).isEmpty());
        assertTrue(SpaceDirector.parseCreation("{\"outlet\":\"silent\"}", false, true).isEmpty());
    }
    @Test public void commentAttemptsRotateEvenWithoutSuggestions() {
        var d = new SpaceDirector(() -> 0); var ids = List.of("a", "b", "c");
        assertEquals(List.of("b"), d.chooseCommenters(ids, List.of("b"), 1));
        d.recordCommentAttempt("b"); assertEquals(List.of("a"), d.chooseCommenters(ids, List.of(), 1));
        d.recordCommentAttempt("a"); assertEquals(List.of("c"), d.chooseCommenters(ids, List.of("b"), 1));
    }
    @Test public void newUtcDayRestartsProtectionWithoutResettingThrottle() {
        long day = 86_400_000L;
        var now = new AtomicLong(day - 10 * M); var d = new SpaceDirector(now::get);
        assertEquals(SpaceDirector.Due.ORDINARY, d.begin(SpaceDirector.Pace.DAILY, true, 100, 1));
        d.finish(true);
        now.set(day);
        assertEquals(SpaceDirector.Due.NONE, d.due(SpaceDirector.Pace.DAILY, false, 100, 1));
        assertEquals(0, d.protectedCalls(SpaceDirector.Pace.DAILY, now.get(), 1));
        assertEquals(SpaceDirector.Due.NONE, d.due(SpaceDirector.Pace.DAILY, true, 100, 1));
        assertEquals(5, d.protectedCalls(SpaceDirector.Pace.DAILY, now.get(), 1));
        now.set(day + 15 * M);
        assertEquals(4, d.protectedCalls(SpaceDirector.Pace.DAILY, now.get(), 1));
        assertEquals(SpaceDirector.Due.NONE, d.due(SpaceDirector.Pace.DAILY, true, 4, 1));
        assertEquals(SpaceDirector.Due.ORDINARY, d.due(SpaceDirector.Pace.DAILY, true, 5, 1));
        assertEquals(SpaceDirector.Due.ORDINARY, d.begin(SpaceDirector.Pace.DAILY, true, 100, 1));
        d.finish(false);
        assertEquals(SpaceDirector.Due.NONE, d.due(SpaceDirector.Pace.DAILY, true, 100, 1));
    }
    @Test public void preferenceInputsDefaultAndDistinct() {
        var candidates = List.of(new SpaceDirector.Candidate(null, 0, true), new SpaceDirector.Candidate(null, 0, false));
        var defaults = SpaceDirector.selectionInput(candidates, true);
        assertTrue(defaults.contains("\"sharing_preference\":\"personality\""));
        assertTrue(defaults.contains("\"outlet_preference\":\"personality\""));
        var input = SpaceDirector.selectionInput(candidates, true, List.of(), List.of(
                new com.huhutalk.core.social.SocialPolicyStore.Preferences(-1, -1),
                new com.huhutalk.core.social.SocialPolicyStore.Preferences(1, 1)));
        assertTrue(input.contains("\"sharing_preference\":\"less\""));
        assertTrue(input.contains("\"outlet_preference\":\"private\""));
        assertTrue(input.contains("\"sharing_preference\":\"more\""));
        assertTrue(input.contains("\"outlet_preference\":\"space\""));
        var creation = SpaceDirector.creationInput("setting", "en", List.of(), List.of(), false, false, null,
                new com.huhutalk.core.social.SocialPolicyStore.Preferences(1, -1));
        assertTrue(creation.contains("\"sharing_preference\":\"more\""));
        assertTrue(creation.contains("\"outlet_preference\":\"private\""));
        assertTrue(SpaceDirector.SELECTION_PROMPT.contains("consecutively"));
    }
    @Test public void creativeInputHidesMaterialAndPreservesControls() {
        var hint = new LifePostHint("craft_output|minecraft:bread", "feeling", false);
        var recent = List.of(new LifePostHint.Recent(hint, "today"));
        var preferences = com.huhutalk.core.social.SocialPolicyStore.Preferences.DEFAULT;
        String free = SpaceDirector.creationInput("role", "en", recent, List.of(hint), true, true,
                "humor", preferences, true, true);
        assertTrue(free.contains("role")); assertTrue(free.contains("privacy"));
        assertTrue(free.contains("silence_allowed"));
        assertFalse(free.contains("minecraft:bread")); assertFalse(free.contains("humor"));
        assertFalse(free.contains("space_photo"));
        String repeat = SpaceDirector.creationInput("role", "en", recent, List.of(hint), false, false,
                null, preferences, false, true);
        assertTrue(repeat.contains("different angle")); assertTrue(repeat.contains("minecraft:bread"));
    }

    @Test public void automaticCommentUsesCurrentSourceGroupAndReserveBoundary() {
        var director = new SpaceDirector(() -> 0L);
        var pace = SpaceDirector.Pace.DAILY;
        assertEquals(SpaceDirector.Due.ORDINARY, director.begin(pace, true, 100, 1));
        director.finish(true);

        assertTrue(SpaceService.canSpendAutomaticComment(director, pace, 1, 1, java.util.List.of()));
        assertFalse(SpaceService.canSpendAutomaticComment(director, pace, 5, 1, java.util.List.of(2, 1)));
        assertTrue(SpaceService.canSpendAutomaticComment(director, pace, 6, 1, java.util.List.of(2, 1)));
        assertFalse(SpaceService.canSpendAutomaticComment(director, pace, 6, 1, java.util.List.of(2)));
        assertFalse(SpaceService.canSpendAutomaticComment(director, pace, 10, 1, java.util.List.of(2)));
        assertTrue(SpaceService.canSpendAutomaticComment(director, pace, 11, 1, java.util.List.of(2)));
    }
}
