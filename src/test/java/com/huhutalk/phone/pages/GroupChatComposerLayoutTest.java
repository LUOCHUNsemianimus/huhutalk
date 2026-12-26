package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.*;

public class GroupChatComposerLayoutTest {
    @Test public void draftGrowsToThreeRowsAndKeepsSendCentered() {
        var field = GroupChatComposerLayout.fit(180, 250, 13, 20, 30, 5, 7, 9, 1f, true);
        int rows = field.visibleRows(8);
        assertEquals(3, rows);
        assertEquals(2 * field.lineHeight(), field.fieldHeight(rows) - field.fieldHeight(1));

        var dock = GroupChatLayout.dock(250, field.fieldHeight(rows) + field.gap(), 20, 30);
        int sendY = field.sendY(dock.inputY(), rows);
        assertEquals(dock.inputY() + field.lineHeight(), sendY);
        assertTrue(field.hitsSend(field.sendX(), sendY, dock.inputY(), rows));
        assertFalse(field.hitsSend(field.sendX(), sendY - 1, dock.inputY(), rows));
        assertFalse(field.hitsSend(field.sendX(), sendY + field.fieldHeight(1), dock.inputY(), rows));
        assertFalse(field.hitsSend(field.sendX() + field.sendWidth(), sendY, dock.inputY(), rows));
        assertEquals(220, dock.panelY());
    }

    @Test public void compactComposerAtDoubleFontScaleReservesMessages() {
        int height = 100, hint = 20, goals = 18, extensions = 20;
        var field = GroupChatComposerLayout.fit(96, height, hint, goals, extensions, 10, 14, 9, 2f, true);
        int rows = field.visibleRows(12);
        assertEquals(1, rows);
        assertTrue(field.textWidth() > 0);
        assertTrue(field.scale() > 0 && field.scale() <= 2f);
        var dock = GroupChatLayout.dock(height, field.fieldHeight(rows) + field.gap(), goals, extensions);
        assertTrue(dock.goalY() - hint >= height / 4);
        assertEquals(height - extensions, dock.panelY());
    }

    @Test public void narrowGroupReservesAFullLineForExpandedAndEmptyEmotes() {
        int width = 101, height = 125, fontHeight = 9;
        for (float scale : new float[]{.75f, 1f, 2f}) {
            int padding = Math.round(7 * scale), gap = Math.round(5 * scale);
            int hint = Math.round(13 * scale), goals = Math.round(4 * scale);
            int budget = GroupChatComposerLayout.extensionBudget(width, height, 0, 0, gap, padding, fontHeight, scale);
            int withControls = GroupChatComposerLayout.extensionBudget(width, height, hint, goals, gap, padding, fontHeight, scale);
            assertEquals(hint + goals, budget - withControls);
            for (int reserved : new int[]{0, hint + goals}) {
                int available = budget - reserved;
                int icons = Math.min(24, available);
                for (int desiredPanel : new int[]{0, Math.round(17 * scale), 59}) {
                    int extensions = icons + Math.min(desiredPanel, available - icons);
                    var field = GroupChatComposerLayout.fit(width, height, reserved, 0, extensions,
                            gap, padding, fontHeight, scale, true);
                    assertEquals(scale, field.scale(), 0f);
                    assertEquals(field.lineHeight() + 2 * padding, field.fieldHeight(1));
                    for (int lines : new int[]{1, 12}) {
                        int rows = field.visibleRows(lines);
                        var dock = GroupChatLayout.dock(height, field.fieldHeight(rows) + field.gap(), 0, extensions);
                        assertTrue(dock.goalY() - reserved >= height / 4);
                        assertTrue(rows >= 1 && rows <= Math.min(lines, 3));
                    }
                }
            }
        }
    }

    @Test public void expandedPanelsFitNarrowDoubleScaleWithHintAndGoals() {
        int width = 101, hint = 26, goals = 8;
        for (int height : new int[]{106, 125}) {
            int preferredBar = height / 5;
            var spacing = GroupChatComposerLayout.panelSpacing(width, height, hint, goals, 10, 14,
                    9, 2f, true, preferredBar);
            int budget = GroupChatComposerLayout.extensionBudget(width, height, hint, goals, spacing, 9, 2f);
            int bar = ChatPage.groupBarHeight(budget, preferredBar, true);
            int panel = budget - bar;
            assertTrue(panel >= 22);
            assertTrue(bar >= 16);
            var field = GroupChatComposerLayout.fit(width, height, hint, goals, bar + panel, spacing, 9, 2f, true);
            var dock = GroupChatLayout.dock(height, field.fieldHeight(field.visibleRows(3)) + field.gap(),
                    goals, bar + panel);
            assertEquals(2f, field.scale(), 0f);
            assertTrue(dock.goalY() - hint >= spacing.messageReserve());
            assertTrue(dock.inputY() + field.fieldHeight(1) <= dock.panelY());
            var voice = ChatPage.groupVoiceButton(width, dock.panelY(), height - bar);
            assertTrue(voice.contains(width / 2, voice.y()));
            assertFalse(voice.contains(width / 2, voice.y() - 1));
            assertFalse(voice.contains(width / 2, height - bar));
            for (int count = 1; count <= 3; count++) {
                var tools = new ChatToolsLayout(width, panel, 36, 14, 12, count, true);
                assertTrue(tools.labelHeight >= 8);
                for (int tool = 0; tool < count; tool++) {
                    assertEquals(tool, tools.hit(tools.x(tool), tools.y(tool) + tools.cellHeight - 1));
                }
            }
        }
    }

    @Test public void closedDefaultComposerKeepsOrdinarySpacingAndBar() {
        var spacing = GroupChatComposerLayout.panelSpacing(101, 125, 0, 0, 5, 7, 9, 1f, false, 24);
        assertEquals(new GroupChatComposerLayout.Spacing(5, 7, 31), spacing);
        assertEquals(24, ChatPage.groupBarHeight(65, 24, false));
    }

    @Test public void collapsedModernComposerFitsDoubleFontWithAndWithoutQuote() {
        int width = 101, height = 106, hint = 13, goals = 8, fontHeight = 9;
        int preferredBar = height / 5;
        for (int preferredQuote : new int[]{0, 30}) {
            var quote = ChatQuoteDock.layout(width, height, height, preferredQuote);
            int reserved = goals + quote.height();
            var spacing = GroupChatComposerLayout.panelSpacing(width, height, hint, reserved, 10, 14,
                    fontHeight, 2f, false, preferredBar);
            int budget = GroupChatComposerLayout.extensionBudget(width, height, hint, reserved, spacing, fontHeight, 2f);
            int bar = ChatPage.groupBarHeight(budget, preferredBar, false);
            var field = GroupChatComposerLayout.fit(width, height, hint, reserved, bar, spacing, fontHeight, 2f, true);
            int rows = field.visibleRows(12);
            var dock = GroupChatLayout.dock(height, field.fieldHeight(rows) + field.gap(), goals, bar);

            assertEquals(3, field.gap());
            assertEquals(2, field.textPadding());
            assertEquals(40, field.sendWidth());
            assertTrue(field.textWidth() >= 45);
            assertEquals(2f, field.scale(), 0f);
            assertEquals(23, field.fieldHeight(1));
            assertEquals(preferredBar, bar);
            assertTrue(dock.goalY() - quote.height() - hint >= field.lineHeight());
            assertTrue(field.hitsSend(field.sendX(), field.sendY(dock.inputY(), rows), dock.inputY(), rows));
            if (preferredQuote > 0) {
                assertEquals(17, quote.height());
                assertTrue(quote.cancelAt(quote.cancelX(), dock.inputY() - 1, dock.inputY()));
            }
        }
    }

    @Test public void groupToolsUseOnlyAvailableCellsAndKeepCompactLabels() {
        var one = new ChatToolsLayout(101, 12, 18, 9, 6, 1, true);
        assertTrue(one.labelHeight > 0);
        assertEquals(0, one.hit(one.x(0), one.y(0)));
        assertEquals(-1, one.hit(101, one.y(0)));
        var four = new ChatToolsLayout(101, 24, 18, 9, 6, 4, true);
        assertEquals(3, four.hit(four.x(3), four.y(3)));
    }
}
