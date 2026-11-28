package com.huhutalk.client.render;

import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerCallVideoCaptureCadenceTest {
    @Test public void preservesPhaseAtNearMatchingRefresh() {
        for (int fps : new int[] {60, 30, 15}) {
            var cadence = new PlayerCallVideoCapture.Cadence();
            long refresh = 1_000_000_000L / fps + 1000;
            int captured = 0;
            for (int i = 0; i < 200; i++) {
                long now = i * refresh;
                if (cadence.ready(now, fps)) { cadence.captured(now); captured++; }
            }
            assertEquals(200, captured);
        }
    }

    @Test public void skipsStallsAndResetsOnSettingOrCallChange() {
        var cadence = new PlayerCallVideoCapture.Cadence();
        assertTrue(cadence.ready(0, 30));
        cadence.captured(0);
        assertFalse(cadence.ready(1, 30));
        assertTrue(cadence.ready(1_000_000_000L, 30));
        cadence.captured(1_000_000_000L);
        assertFalse(cadence.ready(1_000_000_000L, 30));
        assertTrue(cadence.ready(1_000_000_001L, 15));
        cadence.captured(1_000_000_001L);
        cadence.reset();
        assertTrue(cadence.ready(1_000_000_002L, 15));
        assertTrue(cadence.ready(1_000_000_002L, 0));
        cadence.captured(1_000_000_002L);
        assertTrue(cadence.ready(1_000_000_002L, 0));
    }
}
