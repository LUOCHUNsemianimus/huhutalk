package com.huhutalk.core.archive;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.UUID;

import static org.junit.Assert.*;

public class VideoCallTextArchiveTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void deduplicatesAcrossStoreInstancesAndPreservesOriginal() throws IOException {
        var root = temporary.newFolder().toPath();
        var owner = UUID.randomUUID();
        var request = UUID.randomUUID();
        var first = ArchiveService.recordVideoCallText(new ArchiveStore(root), owner, "maid",
                "Original text", request, "world", 1);
        var reopened = new ArchiveStore(root);
        var retry = ArchiveService.recordVideoCallText(reopened, owner, "maid",
                "Original text", request, "world", 2);
        assertTrue(first.created());
        assertFalse(retry.created());
        assertEquals(first.turn(), retry.turn());
        assertEquals("Original text", reopened.findByMessageId(owner, "maid",
                first.turn().playerMessageId()).orElseThrow().text());
        assertThrows(ArchiveException.class, () -> ArchiveService.recordVideoCallText(reopened,
                owner, "maid", "changed", request, "world", 3));
        assertEquals(1, reopened.load(owner, "maid").orElseThrow().records().size());
    }

    @Test
    public void repeatedLegacyTextWithoutAnIdCreatesTwoTurns() throws IOException {
        var archive = new ArchiveStore(temporary.newFolder().toPath());
        var owner = UUID.randomUUID();
        var first = ArchiveService.recordVideoCallText(archive, owner, "maid", "same", null, "world", 1);
        var second = ArchiveService.recordVideoCallText(archive, owner, "maid", "same", null, "world", 2);
        assertTrue(first.created());
        assertTrue(second.created());
        assertNotEquals(first.turn().playerMessageId(), second.turn().playerMessageId());
    }
}
