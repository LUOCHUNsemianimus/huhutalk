package com.huhutalk.core.space;

import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.*;

public class MaidLifeScheduleTest {
    @Test
    public void repeatedJoinAndMembershipChangesDoNotShiftExistingObservations() {
        var schedule = new MaidLifeSchedule();
        for (int i = 0; i < 60; i++) {
            schedule.add("m" + i);
            schedule.add("m" + i);
        }
        var last = new HashMap<String, Long>();
        for (long now = 1; now <= 600; now++) {
            if (now == 244) {
                schedule.remove("m1");
                schedule.add("replacement");
            }
            var batch = schedule.due(now, now-1);
            assertTrue(batch.size() <= 3);
            assertTrue(schedule.due(now, now).isEmpty());
            for (String id : batch) {
                Long prev = last.put(id, now);
                if (prev != null) assertEquals(200L, now - prev);
            }
        }
        assertEquals(61, last.size());
        assertEquals(199L, (long) last.get("m1"));
        assertEquals(599L, (long) last.get("replacement"));
        for (int i = 0; i < 60; i++) if (i != 1) assertTrue(last.get("m" + i) > 580);
    }

    @Test
    public void clockStepsDoNotReplayAlreadySampledMembers() {
        var schedule = new MaidLifeSchedule();
        for (int i = 0; i < 20; i++) schedule.add("m" + i);
        assertEquals(20, schedule.due(200, Long.MIN_VALUE).size());
        assertEquals(20, schedule.due(600, 200).size());
        var sampled = new HashSet<String>();
        long previous = 600;
        for (long now : List.of(780L, 786L, 793L, 800L)) {
            for (var id : schedule.due(now, previous)) assertTrue(sampled.add(id));
            previous = now;
        }
        assertEquals(20, sampled.size());
    }

    @Test
    public void removalDoesNotInvalidateInFlightBatch() {
        var schedule = new MaidLifeSchedule();
        schedule.add("maid");
        var snapshot = schedule.due(200, 199);
        schedule.remove("maid");
        assertEquals(List.of("maid"), snapshot);
        assertTrue(schedule.due(400, 399).isEmpty());
        schedule.add("maid");
        assertEquals(List.of("maid"), schedule.due(600, 599));
    }
}
