package com.huhutalk.core.chat;

import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveSource;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class OfflineMessageDelivererTest {
    private final OfflineMessageQueue.QueuedMessage quoted =
            new OfflineMessageQueue.QueuedMessage("Owner", "owner", "reply", 2, "original");

    @Test
    public void deletedOrForeignQuoteIsExcludedFromDelivery() {
        assertNull(OfflineMessageDeliverer.deliveryText(quoted, "new-owner", id -> {
            throw new AssertionError("Previous owner's archive should never be queried");
        }));
        assertNull(OfflineMessageDeliverer.deliveryText(quoted, "owner", id -> {
            throw new IllegalArgumentException("Deleted source");
        }));
        assertNull(OfflineMessageDeliverer.deliveryText(quoted, "owner", id -> {
            throw new SecurityException("Foreign source");
        }));
    }

    @Test
    public void resolvedQuoteUsesArchiveTextAndRoleAndLegacyMessageNeedsNoLookup() {
        var original = new ArchiveRecord("original", "turn", null, ArchiveSource.ONLINE_PHONE_TEXT,
                ArchiveRole.MAID, "Remember this", 1, "world", 1, 0, List.of(), null);
        var delivered = OfflineMessageDeliverer.deliveryText(quoted, "owner", id -> {
            assertEquals("original", id);
            return original;
        });
        assertTrue(delivered.startsWith("Owner: reply"));
        assertTrue(delivered.contains("\"author\":\"maid\""));
        assertTrue(delivered.contains("Remember this"));

        var legacy = new OfflineMessageQueue.QueuedMessage("Owner", "owner", "plain", 1);
        assertEquals("Owner: plain", OfflineMessageDeliverer.deliveryText(legacy, "owner", id -> {
            throw new AssertionError("Unquoted messages need no source lookup");
        }));
    }
}
