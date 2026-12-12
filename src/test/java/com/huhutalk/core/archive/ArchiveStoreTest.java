package com.huhutalk.core.archive;

import com.huhutalk.core.chat.PhoneMessageQuote;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class ArchiveStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void groupPrivateReplyPreservesStableProvenanceInItsOwnerArchive() throws Exception {
        var store = new ArchiveStore(folder.getRoot().toPath());
        UUID owner = UUID.randomUUID();
        String maid = UUID.randomUUID().toString();
        String request = UUID.randomUUID().toString();
        String world = UUID.randomUUID().toString();
        var draft = new ArchiveRecord(request, request, null, ArchiveSource.GROUP_PRIVATE_REPLY,
                ArchiveRole.MAID, "Private reply", 1L, world, 0L, 0L, List.of(), null);
        store.appendOrCreate(owner, maid, world, new ArchiveCoverage(true, List.of("group_private_reply")), draft);
        var saved = store.findByMessageId(owner, maid, request).orElseThrow();

        assertEquals(ArchiveSource.GROUP_PRIVATE_REPLY, saved.source());
        assertEquals(request, saved.messageId());
        assertEquals(request, saved.turnId());
        assertNotNull(PhoneMessageQuote.fromRecord(saved));
        assertTrue(store.findByMessageId(UUID.randomUUID(), maid, request).isEmpty());
        assertTrue(store.findByMessageId(owner, UUID.randomUUID().toString(), request).isEmpty());
    }
}
