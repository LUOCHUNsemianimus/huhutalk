package com.huhutalk.network;

import org.junit.Test;
import static org.junit.Assert.*;

public class PhonePosePayloadsTest {
    @Test public void codeRange() {
        assertFalse(PhonePosePayloads.valid(-1));
        for (int i = 0; i <= 4; i++) assertTrue(PhonePosePayloads.valid(i));
        assertFalse(PhonePosePayloads.valid(5));
        assertFalse(PhonePosePayloads.valid(Integer.MAX_VALUE));
    }
    @Test public void expiryAndClockReset() {
        assertFalse(PhonePosePayloads.expired(119, 0, 120));
        assertTrue(PhonePosePayloads.expired(120, 0, 120));
        assertTrue(PhonePosePayloads.expired(1, 2, 120));
    }
    @Test public void rateLimitWindow() {
        assertFalse(PhonePosePayloads.expired(11, 10, 2));
        assertTrue(PhonePosePayloads.expired(12, 10, 2));
    }
    @Test public void coalescesSameTickAndClose() {
        var pending = new PhonePosePayloads.Pending(1, 10).latest(3).latest(0);
        assertFalse(pending.due(10));
        assertFalse(pending.due(11));
        assertTrue(pending.due(12));
        assertEquals(0, pending.code());
    }
    @Test public void requiresBothChannels() {
        assertTrue(PhonePosePayloads.supported(true, true));
        assertFalse(PhonePosePayloads.supported(true, false));
        assertFalse(PhonePosePayloads.supported(false, true));
        assertFalse(PhonePosePayloads.supported(false, false));
    }
}
