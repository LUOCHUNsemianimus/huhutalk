package com.huhutalk.client.render;

import org.junit.Test;
import static org.junit.Assert.*;

public class VideoCallMetricsTest {
    private final VideoCallMetrics.StageTrace trace = new VideoCallMetrics.StageTrace();

    @Test public void completePassAccountsForEveryNanosecond() {
        trace.begin("maid", 1, 100);
        for (int i = 1; i <= 8; i++) trace.mark(i, 100 + i * 10);
        assertFalse(trace.matches("maid", 1));
        trace.finish(195, 203);
        assertTrue(trace.matches("maid", 1));
        assertFalse(trace.matches("player", 1));
        assertFalse(trace.matches("maid", 2));
        long sum = 0;
        for (int i = 0; i < 9; i++) sum += trace.interval(i);
        assertEquals(95, sum);
    }

    @Test public void missingBoundariesAreNotReusedFromPreviousPass() {
        trace.begin("maid", 1, 1);
        trace.mark(1, 2);
        trace.mark(2, 3);
        trace.finish(10, 12);
        trace.reset();
        trace.begin("player", 2, 20);
        trace.mark(1, 25);
        trace.mark(3, 27);
        trace.mark(4, 29);
        trace.finish(31, 32);
        assertEquals(5, trace.interval(0));
        assertEquals(-1, trace.interval(1));
        assertEquals(-1, trace.interval(2));
        assertEquals(2, trace.interval(3));
    }

    @Test public void ignoresPreSkyTerrainAndRejectsDuplicateOrReorderedEvents() {
        trace.begin("maid", 1, 10);
        trace.mark(2, 11);
        trace.mark(3, 12);
        trace.mark(1, 14);
        trace.mark(2, 17);
        trace.finish(18, 19);
        assertEquals(4, trace.interval(0));
        assertEquals(3, trace.interval(1));
        for (int index : new int[]{1, 2}) {
            trace.reset();
            trace.begin("maid", 1, 10);
            trace.mark(1, 12);
            trace.mark(2, 13);
            trace.mark(index, 14);
            trace.finish(21, 22);
            assertEquals(-1, trace.interval(0));
        }
    }

    @Test public void nestedPassAndAbortedFrameCannotLeakIntoRedial() {
        trace.begin("maid", 1, 1);
        trace.begin("player", 1, 2);
        trace.finish(3, 4);
        assertFalse(trace.matches("maid", 1));
        assertFalse(trace.matches("player", 1));
        trace.begin("player", 2, 5);
        trace.mark(1, 6);
        trace.reset();
        trace.mark(2, 7);
        trace.begin("maid", 3, 8);
        trace.mark(1, 9);
        trace.finish(10, 12);
        assertTrue(trace.matches("maid", 3));
        assertEquals(1, trace.interval(0));
        assertEquals(-1, trace.interval(1));
    }

    @Test public void successfulMaidPortraitRecordsProbeOutsideRenderTime() {
        var state = videoState();
        state.probe(15);
        state.finishFrame(true, true, 100, 160, true, 320, 180);

        assertEquals(1, state.window.maid.probe.total());
        assertEquals(15, state.window.maid.probe.sum());
        assertEquals(45, state.window.maid.render.sum());
        assertEquals(0, state.window.maid.world.total());
        assertEquals("portrait/entity-offscreen,output=320x180", state.window.maid.path);
    }

    @Test public void failedPortraitDiscardsProbeBeforeNextFrame() {
        var state = videoState();
        state.probe(15);
        state.finishFrame(true, true, 100, 160, false, 320, 180);
        state.finishFrame(true, true, 200, 240, true, 320, 180);

        assertEquals(1, state.window.maid.failures);
        assertEquals(0, state.window.maid.probe.total());
        assertEquals(1, state.window.maid.render.total());
        assertEquals(40, state.window.maid.render.sum());
    }

    @Test public void windowEndReportsNewSamplesEvenInsidePeriodicLimit() {
        long interval = 10_000_000_000L;
        var state = videoState();
        assertFalse(state.flush(1, true));
        state.finishFrame(true, true, 10, 20, true, 320, 180);
        assertFalse(state.flush(20, false));
        assertTrue(state.flush(20, true));
        assertFalse(state.flush(21, true));

        state.window = videoState().window;
        state.finishFrame(true, true, 22, 30, true, 320, 180);
        assertFalse(state.flush(20 + interval - 1, false));
        assertTrue(state.flush(20 + interval, false));
        assertFalse(state.flush(21 + interval, true));
        state.finishFrame(true, true, 22 + interval, 30 + interval, true, 320, 180);
        assertFalse(state.flush(30 + interval, false));
        assertTrue(state.flush(30 + interval, true));
    }

    private static VideoCallMetrics.State videoState() {
        var state = new VideoCallMetrics.State(0);
        state.window = new VideoCallMetrics.Window(new Object(), new Object(), null, null, 30, false, false, null);
        return state;
    }
}
