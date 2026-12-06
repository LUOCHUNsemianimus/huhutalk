package com.huhutalk.core.chat;

import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class PendingSystemMessageBusTest {
    @Test
    public void confirmsOnlyTheBroadcastEntriesFromTheLaunchedSnapshot() {
        String maid = UUID.randomUUID().toString();
        try {
            PendingSystemMessageBus.queueSilent(maid, "context");
            PendingSystemMessageBus.queue(maid, "fact");
            var snapshot = PendingSystemMessageBus.snapshotBroadcastable(maid);
            assertEquals(1, snapshot.size());
            assertSame(snapshot.getFirst(), PendingSystemMessageBus.snapshotBroadcastable(maid).getFirst());

            PendingSystemMessageBus.queue(maid, "fact");
            var newer = PendingSystemMessageBus.snapshotBroadcastable(maid).getLast();
            PendingSystemMessageBus.acknowledgeBroadcastable(maid, snapshot);
            PendingSystemMessageBus.acknowledgeBroadcastable(maid, snapshot);

            var remaining = PendingSystemMessageBus.snapshotBroadcastable(maid);
            assertEquals(1, remaining.size());
            assertSame(newer, remaining.getFirst());
            assertEquals(List.of("context", "fact"), PendingSystemMessageBus.drain(maid));
        } finally {
            PendingSystemMessageBus.drain(maid);
        }
    }
}
