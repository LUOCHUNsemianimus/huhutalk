package com.huhutalk.core.chat;

import net.minecraft.nbt.CompoundTag;
import org.junit.Test;

import static org.junit.Assert.*;

public class OfflineMessageQueueTest {
    @Test
    public void reloadPreservesQuoteAndLegacyEntryWithoutQuote() {
        var queue = new OfflineMessageQueue();
        queue.enqueue("maid", "Owner", "owner", "legacy", 1);
        queue.enqueue("maid", "Owner", "owner", "reply", 2, "original");
        var saved = queue.save(new CompoundTag());
        assertFalse(saved.getCompound("queues").getCompound("maid").getCompound("0").contains("quoteId"));
        var reloaded = OfflineMessageQueue.load(saved);
        var entries = reloaded.drain("maid");
        assertEquals(new OfflineMessageQueue.QueuedMessage("Owner", "owner", "legacy", 1), entries.get(0));
        assertEquals(new OfflineMessageQueue.QueuedMessage("Owner", "owner", "reply", 2, "original"), entries.get(1));
        assertEquals(0, reloaded.count("maid"));
    }
}
