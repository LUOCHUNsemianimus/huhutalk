package com.huhutalk.common.voice;

import org.junit.Test;
import static org.junit.Assert.*;

public class MaidSelfieFramingTest {
    @Test
    public void allPresetsRoundTripAndKeepTheirModes() {
        assertEquals(7, MaidSelfieFraming.values().length);
        for (var preset : MaidSelfieFraming.values()) {
            assertSame(preset, MaidSelfieFraming.fromId(preset.id()));
        }
        assertNull(MaidSelfieFraming.fromId("other"));
        assertEquals(VideoCameraAngles.ZERO, MaidSelfieFraming.PORTRAIT.angles(0));
        assertEquals(130f, MaidSelfieFraming.SCENIC.fov(), 0f);
        assertEquals(-26, MaidSelfieFraming.SCENIC_LEFT.angles(-100).roll());
        assertEquals(26, MaidSelfieFraming.SCENIC_RIGHT.angles(100).roll());
        assertTrue(MaidSelfieFraming.GROUP.isGroupPhoto());
        assertTrue(MaidSelfieFraming.MAIDS.isGroupPhoto());
        assertFalse(MaidSelfieFraming.SCENIC_CENTER.isGroupPhoto());
    }
}
