package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.*;

public class GroupSettingsRowLayoutTest {
    @Test
    public void narrowRowsReserveSpaceForTheLabelAndRightControl() {
        for (int width = 1; width <= 120; width++) {
            var row = GroupSettingsRowLayout.create(width, 8, 9, 100);
            assertTrue(row.labelWidth() > 0);
            assertTrue(2 * row.inset() + row.labelWidth() <= row.valueX());
            assertTrue(row.valueX() + row.valueWidth() <= row.controlX());
            assertTrue(row.controlX() + row.controlWidth() <= width);
        }
    }

    @Test
    public void muteHitUsesTheSameRightHandControlBounds() {
        var row = GroupSettingsRowLayout.create(60, 6, 32, 0);
        assertEquals(0, row.valueWidth());
        assertFalse(row.hitsControl(row.controlX() - 1));
        assertTrue(row.hitsControl(row.controlX()));
        assertTrue(row.hitsControl(row.controlX() + row.controlWidth() - 1));
        assertFalse(row.hitsControl(row.controlX() + row.controlWidth()));
    }

    @Test
    public void widerNameCellsKeepPreviewAndInviteAligned() {
        var grid = GroupMemberGridLayout.create(120, 5, 48, 24, 14, 8, 42);
        assertEquals(2, grid.columns());
        assertTrue(grid.cellWidth() >= 42);
        assertEquals(24, grid.avatarSize());
        int invite = grid.previewCount();
        assertEquals(invite, grid.slotAt(grid.left(invite), grid.top(invite)));
    }
}
