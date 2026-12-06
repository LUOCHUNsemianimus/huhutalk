package com.huhutalk.core.space;

import org.junit.Test;
import java.util.LinkedHashMap;
import static org.junit.Assert.*;

public class SpaceInteractionTimingTest {
    @Test public void dueSelectionSkipsFutureEntriesAndRemovesOnlySelectedWork() {
        var queue = new LinkedHashMap<String, Long>();
        queue.put("later", 3000L);
        queue.put("ready", 1000L);
        assertNull(SpaceInteractionSchedule.removeDue(queue, 999L, Long::longValue));
        assertEquals("ready", SpaceInteractionSchedule.removeDue(queue, 1000L, Long::longValue).getKey());
        queue.put("ready", 4000L);
        assertNull(SpaceInteractionSchedule.removeDue(queue, 2999L, Long::longValue));
        assertEquals("later", SpaceInteractionSchedule.removeDue(queue, 3000L, Long::longValue).getKey());
        assertEquals("ready", SpaceInteractionSchedule.removeDue(queue, 4000L, Long::longValue).getKey());
    }
}
