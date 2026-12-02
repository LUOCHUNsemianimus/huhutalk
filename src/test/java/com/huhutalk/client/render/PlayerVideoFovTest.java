package com.huhutalk.client.render;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlayerVideoFovTest {
    private final PlayerVideoFov fov = new PlayerVideoFov();

    @Test
    public void consumesOnlyVerticalScrollInFrontPreviewWhileButtonIsHeld() {
        assertFalse(fov.scroll(false, true, 1.0));
        assertFalse(fov.scroll(true, false, 1.0));
        assertFalse(fov.scroll(true, true, 0.0));
        assertFalse(fov.scroll(true, true, Double.NaN));
        assertEquals(82.0, fov.degrees(), 0.0);
        assertTrue(fov.scroll(true, true, 1.0));
        assertEquals(87.0, fov.degrees(), 0.0);
    }

    @Test
    public void handlesFractionalScrollAndConsumesAtBothLimits() {
        for (int i = 0; i < 4; i++) {
            assertTrue(fov.scroll(true, true, -0.25));
        }
        assertEquals(77.0, fov.degrees(), 0.0);
        assertTrue(fov.scroll(true, true, -100.0));
        assertEquals(60.0, fov.degrees(), 0.0);
        assertTrue(fov.scroll(true, true, -0.5));
        assertEquals(60.0, fov.degrees(), 0.0);
        assertTrue(fov.scroll(true, true, 100.0));
        assertTrue(fov.scroll(true, true, 0.5));
        assertEquals(105.0, fov.degrees(), 0.0);
        assertTrue(fov.scroll(true, true, -0.5));
        assertEquals(102.5, fov.degrees(), 0.0);
    }
}
