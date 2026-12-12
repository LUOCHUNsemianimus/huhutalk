package com.huhutalk.core.social;

import org.junit.Test;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class GroupVideoIdleChatTest {
    private final AtomicLong clock = new AtomicLong();
    private final GroupVideoIdleChat idle = new GroupVideoIdleChat(clock::get);
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final Set<UUID> joins = Set.of(first, second);

    private void refresh(int seconds) {
        for (int i = 0; i <= seconds; i++) {
            if (i > 0) clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            idle.signal(first, true);
            idle.signal(second, true);
        }
    }

    @Test
    public void requiresFreshSignalsFromEveryCurrentJoinAndTwoAvailableMaids() {
        idle.configure(true, 2);
        refresh(19);
        assertFalse(idle.tryStart(joins, 2, false));
        refresh(1);
        assertFalse(idle.tryStart(joins, 1, false));
        assertFalse(idle.tryStart(joins, 2, true));
        assertFalse(idle.tryStart(Set.of(first, UUID.randomUUID()), 2, false));
        assertTrue(idle.tryStart(joins, 2, false));
        clock.addAndGet(TimeUnit.SECONDS.toNanos(3));
        assertFalse(idle.quiet(joins));
    }

    @Test
    public void enforcesRollingLimitAndRestartsSilenceAfterSpeechOrSettings() {
        idle.configure(true, 1);
        refresh(20);
        assertTrue(idle.tryStart(joins, 2, false));
        refresh(20);
        assertFalse(idle.tryStart(joins, 2, false));
        idle.signal(first, false);
        assertFalse(idle.quiet(joins));
        refresh(40);
        assertTrue(idle.tryStart(joins, 2, false));
        idle.configure(true, 2);
        assertFalse(idle.quiet(joins));
        refresh(19);
        assertFalse(idle.tryStart(joins, 2, false));
        refresh(1);
        assertTrue(idle.tryStart(joins, 2, false));
        idle.configure(false, 2);
        assertFalse(idle.quiet(joins));
    }
}
