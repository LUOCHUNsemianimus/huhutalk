package com.huhutalk.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveSource;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

public class MaidCallHistoryPayloadsTest {
    @Test
    public void projectsDurationAndInitiatorWithoutIncludingTranscript() {
        var records = List.of(
                record("video-call:one", ArchiveSource.VIDEO_CALL_SUMMARY, ArchiveRole.PLAYER, "0:42", 1),
                record("transcript", ArchiveSource.VIDEO_CALL_TRANSCRIPT, ArchiveRole.MAID, "private words", 2),
                record("video-call:two", ArchiveSource.VIDEO_CALL_SUMMARY, ArchiveRole.MAID, "1:02", 3));

        var entries = MaidCallHistoryPayloads.recentEntries(records);
        assertEquals(List.of("video-call:two", "video-call:one"),
                entries.stream().map(MaidCallHistoryPayloads.Entry::id).toList());
        assertFalse(entries.get(0).own());
        assertTrue(entries.get(1).own());
        assertEquals("0:42", entries.get(1).duration());
    }

    @Test
    public void resultRoundTripsWithPresentationFieldsIntact() {
        var result = new MaidCallHistoryPayloads.Result("maid-1",
                List.of(new MaidCallHistoryPayloads.Entry("video-call:one", 200, true, "0:42")));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            MaidCallHistoryPayloads.Result.CODEC.encode(buffer, result);
            assertEquals(result, MaidCallHistoryPayloads.Result.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    private static ArchiveRecord record(String id, ArchiveSource source, ArchiveRole role, String text, long sequence) {
        return new ArchiveRecord(id, id, null, source, role, text, 1000, "world", 200, sequence, List.of(), null);
    }
}
