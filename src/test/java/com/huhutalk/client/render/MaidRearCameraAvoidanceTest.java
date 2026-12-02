package com.huhutalk.client.render;

import com.huhutalk.client.render.MaidRearCameraAvoidance.Clearance;
import com.huhutalk.client.render.MaidRearCameraAvoidance.Offset;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MaidRearCameraAvoidanceTest {
    private static final Offset STRAIGHT = new Offset(0, 0);
    private static final Clearance OPEN = offset -> 0.85;
    private static final Clearance TRAPPED = offset -> 0.15;
    private static final Clearance OPEN_RIGHT = offset -> offset.yaw() > 0 ? 0.85 : 0.15;
    private final MaidRearCameraAvoidance avoidance = new MaidRearCameraAvoidance();
    private Object world = new Object();
    private Object maid = new Object();
    private String call = "first";
    private long now;

    @Test
    public void openViewSkipsCandidatesAndTrappedViewKeepsForward() {
        assertEquals(STRAIGHT, frame(offset -> {
            assertEquals(STRAIGHT, offset);
            return 0.85;
        }));
        assertEquals(STRAIGHT, frame(TRAPPED));
    }

    @Test
    public void nearWallTurnsSmoothlyAndReturnsAfterClearanceRestores() {
        float initial = frame(OPEN_RIGHT).yaw();
        assertTrue(initial > 0 && initial < 24);
        assertTrue(frame(OPEN_RIGHT).yaw() > initial);
        float held = frame(offset -> offset.yaw() > 0 ? 0.85 : 0.43).yaw();
        float returning = frame(OPEN).yaw();
        assertTrue(returning > 0 && returning < held);
        for (int i = 0; i < 60; i++) frame(OPEN);
        assertEquals(STRAIGHT, frame(OPEN));
    }

    @Test
    public void cornerCanLookUpAndKeepsThatDirectionWhenAnEqualSideOpens() {
        assertTrue(frame(offset -> offset.pitch() < 0 ? 0.85 : 0.15).pitch() < 0);
        Offset next = frame(offset -> offset.pitch() < 0 || offset.yaw() > 0 ? 0.85 : 0.15);
        assertEquals(0.0, next.yaw(), 0.0);
        assertTrue(next.pitch() < 0);
    }

    @Test
    public void clearsOldOffsetAcrossSubjectWorldCallAndExplicitReset() {
        frame(OPEN_RIGHT);
        maid = new Object();
        assertEquals(STRAIGHT, frame(OPEN));
        frame(OPEN_RIGHT);
        world = new Object();
        assertEquals(STRAIGHT, frame(OPEN));
        frame(OPEN_RIGHT);
        call = "second";
        assertEquals(STRAIGHT, frame(OPEN));
        frame(OPEN_RIGHT);
        avoidance.reset();
        assertEquals(STRAIGHT, frame(OPEN));
    }

    private Offset frame(Clearance clearance) {
        now += 33_000_000L;
        return avoidance.update(world, maid, call, now, clearance);
    }
}
