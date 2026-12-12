package com.huhutalk.core.archive;

import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class ForwardedPostArchiveTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void sharesPersistAsReferencesAndLegacyHistoryKeepsTheSameMessage() throws Exception {
        var root = temporary.newFolder().toPath();
        var owner = UUID.randomUUID();
        var requestId = UUID.randomUUID();
        var postId = UUID.randomUUID();
        var turn = ArchiveService.recordForwardedPost(new ArchiveStore(root), owner, "maid",
                requestId, postId, "world", 10).orElseThrow();
        var reopened = new ArchiveStore(root);
        assertTrue(ArchiveService.recordForwardedPost(reopened, owner, "maid",
                requestId, postId, "world", 11).isEmpty());
        assertThrows(IllegalStateException.class, () -> ArchiveService.recordForwardedPost(reopened, owner,
                "maid", requestId, UUID.randomUUID(), "world", 12));
        var archive = reopened.load(owner, "maid").orElseThrow();
        assertEquals(1, archive.records().size());
        var request = new ArchiveHistoryRequest("request", "maid", "world", -1, -1, 5);
        var typed = ArchiveHistoryProtocol.buildPage("request", "maid", "world", archive, request, true)
                .records().get(0);
        var legacy = ArchiveHistoryProtocol.buildPage("request", "maid", "world", archive, request, false)
                .records().get(0);
        assertEquals(turn.playerMessageId(), typed.messageId());
        assertEquals(postId, typed.event().postId());
        assertEquals(typed.messageId(), legacy.messageId());
        assertEquals(typed.sequence(), legacy.sequence());
        assertEquals(ArchiveSource.ONLINE_PHONE_TEXT, legacy.source());
        assertFalse(legacy.text().isEmpty());
        assertNull(legacy.event());
    }
}
