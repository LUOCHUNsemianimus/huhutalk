package com.huhutalk.phone.pages;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupChatPlaybackTest {
    @Test public void revealsSegmentsOnThePrivateChatScheduleAndCompletesTheOriginalSequence() {
        var playback = new GroupChatPlayback();
        String text = "短，第二句话很长！";
        var parts = ChatPage.messageSegments(text);
        assertEquals(List.of("短", "第二句话很长！"), parts);
        long start = 10_000;
        long charMs = HuhuTalkClientSettings.getCharTypingMs();
        long capMs = HuhuTalkClientSettings.getMaxTypingMs();
        long first = start + Math.min(charMs, capMs);
        long last = first + Math.min(7 * charMs, capMs);
        var schedule = ChatPage.typingSchedule(parts, start);
        assertEquals(List.of(first, last), schedule);

        playback.show(18, parts, schedule);
        assertEquals(List.of(), playback.visibleParts(18, text));
        assertFalse(playback.revealed(18));
        assertFalse(playback.advance(first - 1));
        assertTrue(playback.advance(first));
        assertEquals(List.of("短"), playback.visibleParts(18, text));
        assertTrue(playback.revealed(18));
        assertFalse(playback.complete(18));
        assertTrue(playback.advance(last));
        assertTrue(playback.complete(18));
        assertEquals(parts, playback.visibleParts(18, text));
    }

    @Test public void historyAndUnsplitRowsAreImmediateAndFlushingPreservesPriorSegments() {
        var playback = new GroupChatPlayback();
        var parts = List.of("第一段", "第二段");
        playback.show(11, parts, List.of(100L, 200L));
        playback.show(7, parts, List.of());
        assertEquals(parts, playback.visibleParts(7, "历史"));
        assertEquals(List.of("图片说明，保持整段"), playback.visibleParts(10, "图片说明，保持整段"));
        assertFalse(playback.complete(11));

        assertTrue(playback.flush());
        playback.show(12, parts, List.of(300L, 400L));
        assertEquals(parts, playback.visibleParts(11, "全文"));
        playback.clearThrough(11);
        assertEquals(List.of("全文"), playback.visibleParts(11, "全文"));
        assertFalse(playback.complete(12));
        playback.clearThrough(12);
        assertFalse(playback.advance(400));
    }

    @Test public void twoArrivalsKeepTheirOrderUntilAPlayerInterrupts() {
        var playback = new GroupChatPlayback();
        long start = 10_000;
        var schedule = ChatPage.typingSchedule(List.of("甲", "乙", "丙"), start);
        playback.queueUnit(20, "甲", start);
        playback.queueUnit(21, "乙", start);
        playback.queueUnit(22, "丙", schedule.getFirst() - 1);

        assertEquals(20, playback.nextSequence());
        assertFalse(playback.advance(schedule.getFirst() - 1));
        assertTrue(playback.advance(schedule.getFirst()));
        assertTrue(playback.visible(20));
        assertFalse(playback.visible(21));
        assertFalse(playback.visible(22));
        assertTrue(playback.advance(schedule.get(1)));
        assertTrue(playback.visible(21));
        assertFalse(playback.visible(22));

        assertTrue(playback.flush());
        assertTrue(playback.visible(22));
        assertEquals(0, playback.nextSequence());
        playback.queueUnit(23, "丁", schedule.get(1));
        assertTrue(playback.advance(schedule.getLast()));
        assertTrue(playback.visible(23));
    }

    @Test public void legacySegmentsAndStructuredBubblesShareTheSameTypingTimeline() {
        var playback = new GroupChatPlayback();
        long start = 10_000;
        var parts = List.of("甲", "乙");
        var schedule = ChatPage.typingSchedule(List.of("甲", "乙", "丙"), start);
        playback.queueSegments(20, parts, start);
        playback.queueUnit(21, "丙", start + 1);
        assertTrue(playback.advance(schedule.getFirst()));
        assertEquals(List.of("甲"), playback.visibleParts(20, "甲乙"));
        assertFalse(playback.visible(21));
        assertTrue(playback.advance(schedule.get(1)));
        assertEquals(parts, playback.visibleParts(20, "甲乙"));
        assertFalse(playback.visible(21));
        assertTrue(playback.advance(schedule.getLast()));
        assertTrue(playback.visible(21));
    }
}
