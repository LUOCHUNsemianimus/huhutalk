package com.huhutalk.core.social;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

public class GroupVideoIdleChatTest {
    @Test public void busyEdgeRevokesAnOtherwiseValidQuietLease() {
        var time = new AtomicLong();
        var idle = new GroupVideoIdleChat(time::get);
        var join = UUID.randomUUID();
        var joined = Set.of(join);
        idle.settings(true, 2);
        for (int seconds = 0; seconds <= 20; seconds++) {
            time.set(SECONDS.toNanos(seconds));
            idle.signal(join, true);
        }
        assertTrue(idle.quiet(joined));
        idle.signal(join, false);
        assertFalse(idle.quiet(joined));
        assertFalse(idle.tryStart(joined, 2, false));
        idle.signal(join, true);
        assertFalse(idle.tryStart(joined, 2, false));
    }

    @Test public void effectiveSettingsChangesInvalidateAnEarlierRevision() {
        var idle = new GroupVideoIdleChat(() -> 0L);
        idle.settings(true, 2);
        long original = idle.settingsRevision();
        idle.settings(true, 2);
        idle.settings(false, 0);
        assertEquals(original, idle.settingsRevision());
        idle.settings(true, 1);
        assertNotEquals(original, idle.settingsRevision());
        long beforeClose = idle.settingsRevision();
        idle.settings(false, 1);
        idle.settings(true, 1);
        assertNotEquals(beforeClose, idle.settingsRevision());
    }

    @Test public void attemptsSurviveSettingsChangesAndExpireInRollingWindow() {
        var time = new AtomicLong();
        var idle = new GroupVideoIdleChat(time::get);
        UUID player = UUID.randomUUID();
        var joined = Set.of(player);
        idle.signal(player, true);
        for (int second = 1; second <= 80; second++) {
            time.set(SECONDS.toNanos(second));
            idle.signal(player, true);
            if (second == 20) {
                assertFalse(idle.tryStart(joined, 2, false));
                idle.settings(true, 2);
                assertFalse(idle.tryStart(joined, 2, true));
                assertFalse(idle.tryStart(joined, 1, false));
                assertTrue(idle.tryStart(joined, 2, false));
                idle.activity();
            }
            if (second == 40) {
                idle.settings(false, 1);
                idle.settings(true, 1);
                assertFalse(idle.tryStart(joined, 2, false));
                idle.settings(true, 2);
                assertTrue(idle.tryStart(joined, 2, false));
            }
            if (second == 79) assertFalse(idle.tryStart(joined, 2, false));
            if (second == 80) assertTrue(idle.tryStart(joined, 2, false));
        }
        idle.signal(player, false);
        assertFalse(idle.tryStart(joined, 2, false));
    }
}
