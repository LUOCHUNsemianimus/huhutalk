package com.huhutalk.core.chat;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PhoneChatOccupancyTest {
    private final HuhuTalkChatCallback.Occupancy occupancy = new HuhuTalkChatCallback.Occupancy();
    private final UUID maid = UUID.randomUUID();

    @Test
    public void handoffKeepsMaidOccupiedUntilCallbackCloses() {
        var pending = occupancy.reserve(maid, 0, 120);
        assertTrue(occupancy.isActive(maid, 0));
        var callback = occupancy.reserve(maid, 30, 180);
        pending.close();
        pending.close();
        assertTrue(occupancy.isActive(maid, 30));
        callback.close();
        assertFalse(occupancy.isActive(maid, 30));
    }

    @Test
    public void lateCompletionCannotReleaseNewRequest() {
        var expired = occupancy.reserve(maid, 0, 180);
        assertFalse(occupancy.isActive(maid, 180));
        var current = occupancy.reserve(maid, 181, 180);
        expired.close();
        assertTrue(occupancy.isActive(maid, 181));
        assertFalse(occupancy.isActive(UUID.randomUUID(), 181));
        current.close();
        assertFalse(occupancy.isActive(maid, 181));
    }

    @Test
    public void abandonedAndExpiredWaitsReleaseIndependently() {
        var failed = occupancy.reserve(maid, 0, 120);
        var waiting = occupancy.reserve(maid, 5, 120);
        failed.close();
        assertTrue(occupancy.isActive(maid, 120));
        assertFalse(occupancy.isActive(maid, 125));
        var next = occupancy.reserve(maid, 125, 120);
        waiting.close();
        assertTrue(occupancy.isActive(maid, 125));
        next.close();
    }
}
