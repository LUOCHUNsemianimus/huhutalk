package com.huhutalk.core.space;

import org.junit.Test;
import static org.junit.Assert.*;

public class LifeSamplingTest {
    @Test public void fourHoursAndStaggering() {
        var sampling = new LifeSampling();
        Object entity = new Object();
        int environment = 0, inventory = 0;
        for (long tick = 0; tick < 4L * 60 * 60 * 20; tick += 200) {
            var due = sampling.due(tick, "maid", entity, "owner", "dimension");
            if (due.environment()) environment++;
            if (due.inventory()) inventory++;
        }
        assertTrue(environment >= 480 && environment <= 481);
        assertTrue(inventory >= 80 && inventory <= 81);
        var a = new LifeSampling();
        var b = new LifeSampling();
        a.due(0, "a", entity, "owner", "dimension");
        b.due(0, "b", entity, "owner", "dimension");
        boolean different = false;
        for (long tick = 200; tick <= 3600; tick += 200) {
            if (a.due(tick, "a", entity, "owner", "dimension").inventory()
                    != b.due(tick, "b", entity, "owner", "dimension").inventory()) different = true;
        }
        assertTrue(different);
    }

    @Test public void resetOnIdentityAndClockChanges() {
        var sampling = new LifeSampling();
        Object entity = new Object();
        assertTrue(sampling.due(1000, "maid", entity, "owner", "a").reset());
        assertFalse(sampling.due(1200, "maid", entity, "owner", "a").reset());
        assertTrue(sampling.due(1400, "maid", entity, "other", "a").inventory());
        assertTrue(sampling.due(1600, "maid", entity, "other", "b").environment());
        assertTrue(sampling.due(1800, "maid", new Object(), "other", "b").reset());
        assertTrue(sampling.due(1, "maid", entity, "other", "b").reset());
    }
}
