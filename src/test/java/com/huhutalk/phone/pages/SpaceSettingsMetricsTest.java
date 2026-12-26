package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpaceSettingsMetricsTest {
    @Test
    public void narrowCardsRecoverWidthFromBothInsets() {
        for (float scale : new float[]{1f, 1.25f, 1.5f}) {
            int width = Math.round(120 * scale);
            int breakpoint = Math.round(128 * scale);
            int inset = Math.round(4 * scale);
            assertTrue(SpaceSettingsMetrics.compact(width, breakpoint));
            assertFalse(SpaceSettingsMetrics.compact(breakpoint + 1, breakpoint));
            int card = SpaceSettingsMetrics.innerWidth(width, inset);
            assertEquals(width - 4 * inset, SpaceSettingsMetrics.innerWidth(card, inset));
        }
        assertEquals(1, SpaceSettingsMetrics.innerWidth(3, 4));
    }
}
