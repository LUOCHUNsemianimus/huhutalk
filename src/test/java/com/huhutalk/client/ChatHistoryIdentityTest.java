package com.huhutalk.client;

import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChatHistoryIdentityTest {
    @Test public void offlineRoundTripPreservesRequestAndArchiveIdentity() {
        UUID request = UUID.randomUUID();
        var sent = new ChatHistoryStorage.ChatMessageEntry("same", true, false, false, 42,
                null, null, null, null, null, false, request, "video-text:" + request);
        var queued = sent.withPending(true);
        assertTrue(queued.pending());
        assertEquals(request, queued.requestId());
        assertEquals(sent.archiveMessageId(), queued.archiveMessageId());
        assertEquals(sent, queued.withPending(false));
    }
}
