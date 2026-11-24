package com.huhutalk.core.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class NativePathObservationTest {
    @Test
    public void recordsReferenceChangesAndExpires() {
        var state = new NativePathObservation<Object>();
        Object old = new Object(), next = new Object();
        var scope = state.begin(old);
        state.recomputePathWrite(); state.recomputePathWrite();
        state.complete(scope, next, 10);
        state.end(scope);
        assertSame(old, state.current(next, 10).oldPath());
        assertEquals(NativePathObservation.Source.RECOMPUTE, state.current(next, 10).source());
        assertEquals(0, state.current(next, 10).writesBefore());
        assertSame(next, state.current(next, 11).newPath());
        assertNull(state.current(next, 12));
        assertNull(state.current(old, 10));
        scope = state.begin(old);
        state.recomputePathWrite(); state.recomputePathWrite();
        state.complete(scope, null, 20);
        state.end(scope);
        assertSame(old, state.current(null, 20).oldPath());
        state.invalidate();
        assertNull(state.current(null, 20));
    }

    @Test
    public void preservesOnlyConfirmedNoWriteCallsWithoutRefreshingEvidence() {
        var state = new NativePathObservation<Object>();
        Object old = new Object(), next = new Object();
        var scope = state.begin(old);
        state.recomputePathWrite(); state.recomputePathWrite();
        state.complete(scope, next, 10); state.end(scope);
        var evidence = state.current(next, 10);
        scope = state.begin(next); state.complete(scope, next, 11); state.end(scope);
        assertSame(evidence, state.current(next, 11));
        assertNull(state.current(next, 12));
        scope = state.begin(next);
        state.recomputePathWrite(); state.recomputePathWrite();
        state.complete(scope, null, 20); state.end(scope);
        evidence = state.current(null, 20);
        assertSame(next, evidence.oldPath());
        scope = state.begin(null); state.complete(scope, null, 21); state.end(scope);
        assertSame(evidence, state.current(null, 21));
        assertNull(state.current(null, 22));
        scope = state.begin(null); state.recomputePathWrite(); state.recomputePathWrite();
        state.complete(scope, null, 21); state.end(scope);
        assertNull(state.current(null, 21));
    }

    @Test
    public void rejectsActivitiesAndIncompleteOrNestedNoOps() {
        for (int activity = 0; activity < 6; activity++) {
            var state = new NativePathObservation<Object>();
            Object old = new Object(), next = new Object();
            var scope = state.begin(old);
            state.recomputePathWrite(); state.recomputePathWrite();
            state.complete(scope, next, 10); state.end(scope);
            scope = state.begin(next);
            switch (activity) {
                case 0 -> state.moveToHead();
                case 1 -> state.stopHead();
                case 2 -> state.recomputePathWrite();
                case 3 -> { var inner = state.begin(next); state.complete(inner, next, 10); state.end(inner); }
                case 4 -> { state.end(scope); assertNull(state.current(next, 10)); continue; }
                case 5 -> { state.recomputePathWrite(); state.recomputePathWrite(); state.recomputePathWrite(); }
            }
            state.complete(scope, next, 10); state.end(scope);
            assertNull(state.current(next, 10));
        }
    }

    @Test
    public void recordsBothNativeStopsAndInvalidatesLaterWrites() {
        var state = new NativePathObservation<Object>();
        Object old = new Object();
        for (var source : new NativePathObservation.Source[] {
                NativePathObservation.Source.DISTANCE_STUCK, NativePathObservation.Source.NODE_TIMEOUT }) {
            long before = state.writes();
            var scope = state.begin(old);
            state.stopHead();
            state.completeStop(scope, null, 5, source);
            state.end(scope);
            var evidence = state.current(null, 5);
            assertNotNull(evidence);
            assertEquals(source, evidence.source());
            assertSame(old, evidence.oldPath());
            assertEquals(before, evidence.writesBefore());
            assertEquals(before + 1, state.writes());
            assertNotNull(state.current(null, 6));
            assertNull(state.current(null, 7));
            state.stopHead(); // another same-tick write of null
            assertNull(state.current(null, 5));
        }
        var scope = state.begin(old);
        state.stopHead();
        state.completeStop(scope, null, 8, NativePathObservation.Source.DISTANCE_STUCK);
        state.end(scope);
        state.moveToHead();
        assertNull(state.current(null, 8));
    }

    @Test
    public void rejectsInvalidStopScopes() {
        var state = new NativePathObservation<Object>();
        Object old = new Object();
        var source = NativePathObservation.Source.DISTANCE_STUCK;
        var scope = state.begin(null);
        state.stopHead();
        state.completeStop(scope, null, 1, source);
        state.end(scope);
        assertNull(state.current(null, 1));
        scope = state.begin(old);
        state.completeStop(scope, null, 1, source); // missing HEAD
        state.end(scope);
        assertNull(state.current(null, 1));
        scope = state.begin(old);
        state.moveToHead(); // wrong HEAD
        state.completeStop(scope, null, 1, source);
        state.end(scope);
        assertNull(state.current(null, 1));
        scope = state.begin(old);
        state.stopHead();
        state.stopHead();
        state.completeStop(scope, null, 1, source);
        state.end(scope);
        assertNull(state.current(null, 1));
        scope = state.begin(old);
        state.stopHead();
        state.completeStop(scope, old, 1, source);
        state.end(scope);
        assertNull(state.current(old, 1));
        scope = state.begin(old);
        var inner = state.begin(old);
        state.stopHead();
        state.completeStop(inner, null, 1, source);
        state.end(inner);
        state.completeStop(scope, null, 1, source);
        state.end(scope);
        assertNull(state.current(null, 1));
        scope = state.begin(old);
        state.stopHead();
        state.end(scope); // exception: completion is skipped
        assertNull(state.current(null, 1));
    }

    @Test
    public void ignoresUnchangedEmptyNestedAndExceptionalRecomputations() {
        var state = new NativePathObservation<Object>();
        Object old = new Object(), next = new Object();
        var scope = state.begin(old);
        state.complete(scope, old, 1);
        state.end(scope);
        assertNull(state.current(old, 1));
        scope = state.begin(null);
        state.complete(scope, next, 1);
        state.end(scope);
        assertNull(state.current(next, 1));
        scope = state.begin(old);
        var inner = state.begin(old);
        state.complete(inner, next, 1);
        state.end(inner);
        state.complete(scope, next, 1);
        state.end(scope);
        assertNull(state.current(next, 1));
        scope = state.begin(old);
        state.end(scope); // exceptional return: no completion
        assertNull(state.current(next, 1));
        scope = state.begin(old);
        state.invalidate(); // moveTo or stop during recomputation
        state.complete(scope, null, 1);
        state.end(scope);
        assertNull(state.current(null, 1));
    }
}
