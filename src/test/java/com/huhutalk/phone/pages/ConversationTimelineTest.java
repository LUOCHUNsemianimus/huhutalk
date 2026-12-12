package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.ConversationArchive.Window;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConversationTimelineTest {
    @Test public void pagingKeepsTheOppositeEdge() {
        var timeline = new ConversationTimeline();
        timeline.update(new Window<>(List.of(), true, true), Direction.AROUND);
        timeline.update(new Window<>(List.of(), false, false), Direction.OLDER);
        assertFalse(timeline.older);
        assertTrue(timeline.newer);
        timeline.update(new Window<>(List.of(), true, false), Direction.NEWER);
        assertFalse(timeline.older);
        assertFalse(timeline.newer);
    }

    @Test public void legacyTextDoesNotAcquireAnIdentity() {
        assertNull(ConversationTimeline.maidIdentity(null, null, ""));
        assertEquals("archive-id", ConversationTimeline.maidIdentity("archive-id", "voice-id", "transfer-id"));
        assertEquals("voice-id", ConversationTimeline.maidIdentity(null, "voice-id", null));
        assertEquals("transfer:transfer-id", ConversationTimeline.maidIdentity(null, null, "transfer-id"));
    }
}
