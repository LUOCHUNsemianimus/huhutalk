package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupItemDeadlineTest {
    @Test
    public void expiresAtEightSeconds() {
        long sentAt = 42L;
        long deadline = sentAt + TimeUnit.SECONDS.toNanos(8);

        assertFalse(GroupItemPage.deadlineReached(deadline - 1, deadline));
        assertTrue(GroupItemPage.deadlineReached(deadline, deadline));
        assertTrue(GroupItemPage.deadlineReached(deadline + 1, deadline));
    }

    @Test
    public void comparisonHandlesNanoTimeWraparound() {
        long deadline = Long.MIN_VALUE;

        assertFalse(GroupItemPage.deadlineReached(Long.MAX_VALUE, deadline));
        assertTrue(GroupItemPage.deadlineReached(deadline, deadline));
        assertTrue(GroupItemPage.deadlineReached(deadline + 1, deadline));
    }
}
