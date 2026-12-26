package com.huhutalk.phone.pages;

import com.huhutalk.network.GroupItemPayloads.Result;
import com.huhutalk.network.GroupItemPayloads.State;
import com.huhutalk.network.GroupItemPayloads.TransferResult;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class GroupItemPreviewsTest {
    private final GroupItemPreviews previews = new GroupItemPreviews();
    private final UUID attachment = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final Set<UUID> visible = Set.of(attachment);

    private TransferResult result(UUID id) {
        return new TransferResult(id, UUID.randomUUID(), Result.OK, State.CLAIMED, List.of(), List.of());
    }

    @Test public void onlyMatchingReceiptUpdatesVisibleSnapshot() {
        previews.retainVisible(visible);
        assertEquals(attachment, previews.next(visible, 0));
        previews.begin(request, attachment, 0);
        assertNull(previews.next(visible, 1));
        assertFalse(previews.receive(result(UUID.randomUUID()), 1));
        assertTrue(previews.receive(result(request), 2));
        assertEquals(State.CLAIMED, previews.snapshot(attachment).result().state());
        assertNull(previews.next(visible, 3));
        assertTrue(previews.retainVisible(Set.of()));
        assertNull(previews.snapshot(attachment));
    }

    @Test public void ignoresExpiredScrolledAwayAndClearedReceipts() {
        previews.retainVisible(visible);
        previews.begin(request, attachment, 0);
        long timeout = TimeUnit.SECONDS.toNanos(3);
        assertFalse(previews.receive(result(request), timeout));
        assertTrue(previews.expire(timeout));
        assertNull(previews.next(visible, timeout));
        previews.begin(request, attachment, timeout);
        previews.retainVisible(Set.of());
        assertFalse(previews.receive(result(request), timeout + 1));
        previews.retainVisible(visible);
        previews.begin(request, attachment, timeout);
        previews.clear();
        assertFalse(previews.receive(result(request), timeout + 1));
    }
}
