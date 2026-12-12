package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupChatPlaybackTest {
    @Test public void consecutiveBubblesShareOneTimelineEvenAcrossArrivals() {
        var playback = new GroupChatPlayback();
        playback.enqueue(20, "甲", 1000, 100, 250);
        playback.enqueue(21, "乙", 1000, 100, 250);
        playback.enqueue(22, "第三条较长", 1099, 100, 250);

        assertEquals(20, playback.nextSequence());
        assertFalse(playback.advance(1099));
        assertTrue(playback.advance(1100));
        assertEquals(21, playback.nextSequence());
        assertTrue(playback.advance(1200));
        assertEquals(22, playback.nextSequence());
        assertFalse(playback.advance(1449));
        assertTrue(playback.advance(1450));
        assertEquals(0, playback.nextSequence());
    }

    @Test public void slowFollowUpStartsFromItsOwnArrival() {
        var playback = new GroupChatPlayback();
        playback.enqueue(20, "甲", 1000, 100, 250);
        playback.enqueue(21, "乙", 1300, 100, 250);

        assertTrue(playback.advance(1300));
        assertEquals(21, playback.nextSequence());
        assertFalse(playback.advance(1399));
        assertTrue(playback.advance(1400));
    }

    @Test public void duplicateDoesNotMoveTheDeadlineOrReplayAnAlreadyRevealedMessage() {
        var playback = new GroupChatPlayback();
        playback.enqueue(20, "甲", 1000, 100, 250);
        playback.enqueue(20, "第二条", 1050, 100, 250);
        assertTrue(playback.advance(1100));
        playback.enqueue(20, "甲", 1100, 100, 250);
        assertFalse(playback.waiting(20));
    }

    @Test public void historyIsImmediateAndSwitchingGroupsDiscardsTheOldDelay() {
        var firstGroup = new GroupChatPlayback();
        firstGroup.enqueue(20, "甲", 1000, 100, 250);
        firstGroup.enqueue(21, "乙", 1000, 100, 250);
        assertFalse(firstGroup.waiting(19));
        firstGroup.clearThrough(20);
        assertEquals(21, firstGroup.nextSequence());
        assertTrue(firstGroup.flush());
        assertFalse(firstGroup.waiting(21));
        firstGroup.enqueue(21, "乙", 1000, 100, 250);
        assertFalse(firstGroup.waiting(21));

        var secondGroup = new GroupChatPlayback();
        secondGroup.enqueue(20, "丙", 1000, 100, 250);
        assertEquals(20, secondGroup.nextSequence());
        assertTrue(secondGroup.advance(1100));
    }
    @Test public void oneAuthorizedBatchSoundsWhenItsFirstVisibleBubbleIsRevealed() {
        var playback = new GroupChatPlayback();
        playback.startBatch();
        playback.enqueue(20, "甲", 1000, 100, 250);
        playback.enqueue(21, "乙", 1000, 100, 250);
        playback.addToBatch(20);
        playback.addToBatch(21);
        playback.authorizeBatch();

        assertFalse(playback.revealNotice(20));
        assertTrue(playback.advance(1100));
        assertTrue(playback.revealNotice(20));
        assertFalse(playback.revealNotice(20));
        assertTrue(playback.advance(1200));
        assertFalse(playback.revealNotice(21));
    }

    @Test public void silentBatchesAndDiscardedHistoryDoNotSound() {
        var playback = new GroupChatPlayback();
        playback.addToBatch(20);
        assertFalse(playback.revealNotice(20));
        playback.startBatch();
        playback.authorizeBatch();
        assertFalse(playback.revealNotice(20));

        playback.addToBatch(21);
        playback.authorizeBatch();
        playback.discardNotices();
        assertFalse(playback.revealNotice(21));
    }

}
