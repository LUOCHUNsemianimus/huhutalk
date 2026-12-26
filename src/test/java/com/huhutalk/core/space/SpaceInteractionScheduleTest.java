package com.huhutalk.core.space;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SpaceInteractionScheduleTest {
    @Test
    public void removesFirstDueEntryWithoutSkippingFutureWork() {
        var queue = new LinkedHashMap<String, Long>();
        queue.put("future", 20L);
        queue.put("first", 10L);
        queue.put("second", 5L);

        assertEquals(Map.entry("first", 10L), SpaceInteractionSchedule.removeDue(queue, 10L, Long::longValue));
        assertEquals(Map.entry("second", 5L), SpaceInteractionSchedule.removeDue(queue, 10L, Long::longValue));
        assertNull(SpaceInteractionSchedule.removeDue(queue, 10L, Long::longValue));
        assertEquals(Map.entry("future", 20L), SpaceInteractionSchedule.removeDue(queue, 20L, Long::longValue));
    }
}
