package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupChatResumeTest {
    @Test
    public void acknowledgedItemSendRefreshesBeforeInboxPush() {
        assertTrue(GroupChatResume.refresh(true, 2, 2, 2));
    }

    @Test
    public void childReturnRefreshesWhenInboxAdvancesPastLoadedRows() {
        assertTrue(GroupChatResume.refresh(false, 3, 2, 2));
        assertFalse(GroupChatResume.refresh(false, 3, 2, 3));
    }

    @Test
    public void unchangedInboxDoesNotReloadAnOlderWindow() {
        assertFalse(GroupChatResume.refresh(false, 50, 50, 2));
        assertFalse(GroupChatResume.refresh(false, 50, Long.MAX_VALUE, 0));
    }
}
