package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.*;

public class ChatQuoteDockTest {
    @Test public void previewAndCancelHaveDistinctHalfOpenBounds() {
        var dock = ChatQuoteDock.layout(101, 106, 13, 30);
        assertEquals(13, dock.height());
        assertFalse(dock.contains(0, 46, 60));
        assertTrue(dock.contains(0, 47, 60));
        assertFalse(dock.cancelAt(dock.cancelX() - .01, 47, 60));
        assertTrue(dock.cancelAt(dock.cancelX(), 47, 60));
        assertTrue(dock.cancelAt(100.99, 59.99, 60));
        assertFalse(dock.cancelAt(101, 59, 60));
        assertFalse(dock.contains(95, 60, 60));
    }

    @Test public void absentQuoteLeavesComposerAndMessagesAdjacent() {
        var dock = ChatQuoteDock.layout(101, 106, 13, 0);
        assertEquals(0, dock.height());
        assertFalse(dock.contains(100, 59.99, 60));
        assertFalse(dock.cancelAt(100, 60, 60));
    }

    @Test public void expandedGroupPanelRetainsEditorAndToolbarAtDoubleScale() {
        int width = 101, fontHeight = 9, goals = 8;
        for (int height : new int[]{106, 125}) {
            int hint = height / 8;
            int quoteBudget = GroupChatComposerLayout.expandedQuoteBudget(width, height, hint, goals, 10, 14,
                    fontHeight, 2f);
            var quote = ChatQuoteDock.layout(width, height, quoteBudget, 30);
            assertTrue(quote.height() >= 12);
            int reserved = goals + quote.height();
            var spacing = GroupChatComposerLayout.panelSpacing(width, height, hint, reserved, 10, 14,
                    fontHeight, 2f, true, height / 5);
            int extension = GroupChatComposerLayout.extensionBudget(width, height, hint, reserved, spacing,
                    fontHeight, 2f);
            int toolbar = ChatPage.groupBarHeight(extension, height / 5, true);
            assertTrue(toolbar >= GroupChatComposerLayout.COMPACT_BAR_HEIGHT);
            assertTrue(extension - toolbar >= GroupChatComposerLayout.MIN_PANEL_HEIGHT);
            var field = GroupChatComposerLayout.fit(width, height, hint, reserved, extension, spacing, fontHeight, 2f, true);
            assertEquals(2f, field.scale(), 0f);
            int fieldHeight = field.fieldHeight(field.visibleRows(3));
            var dock = GroupChatLayout.dock(height, fieldHeight + field.gap(), goals, extension);
            assertTrue(dock.goalY() - quote.height() >= hint + spacing.messageReserve());
            assertTrue(quote.cancelAt(width - 1, dock.inputY() - 1, dock.inputY()));
            assertFalse(quote.contains(width - 1, dock.inputY(), dock.inputY()));
            assertTrue(dock.inputY() + fieldHeight <= dock.panelY());
        }
    }
}
