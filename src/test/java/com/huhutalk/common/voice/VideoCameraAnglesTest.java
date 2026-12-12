package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class VideoCameraAnglesTest {
    @Test
    public void accumulatesAndClampsEachAxisWithoutOverflow() {
        VideoCameraAngles angles = VideoCameraAngles.ZERO.add(10, -10, 5)
                .add(Integer.MAX_VALUE, Integer.MIN_VALUE, 0);
        assertEquals(new VideoCameraAngles(30, -30, 5), angles);
        assertEquals(new VideoCameraAngles(22, -30, 5), angles.add(-8, 0, 0));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidSnapshot() {
        new VideoCameraAngles(0, 31, 0);
    }
}
