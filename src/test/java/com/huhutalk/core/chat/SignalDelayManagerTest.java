package com.huhutalk.core.chat;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

public class SignalDelayManagerTest {
    @Test
    public void followUpRunsAfterTransportAndSkipsThrownSends() {
        List<String> events = new ArrayList<>();
        SignalDelayManager.dispatch(() -> events.add("chat"), () -> events.add("selfie"));
        assertEquals(List.of("chat", "selfie"), events);
        assertThrows(IllegalStateException.class, () -> SignalDelayManager.dispatch(
                () -> { throw new IllegalStateException(); }, () -> events.add("unexpected selfie")));
        assertEquals(List.of("chat", "selfie"), events);
    }
}
