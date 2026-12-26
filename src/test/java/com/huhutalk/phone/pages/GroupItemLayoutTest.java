package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GroupItemLayoutTest {
    @Test
    public void narrowGroupComposerFitsOneBackpackRowAndTwoQueueRows() {
        assertRowsFit(101, 98, 10, 38);
        assertRowsFit(101, 139, 5, 22);
    }

    @Test
    public void wideGroupComposerKeepsPreferredGeometry() {
        GroupItemLayout controls = GroupItemLayout.fit(201, 280, 9, 5, 22);
        assertEquals(5, controls.pad());
        assertEquals(22, controls.rowHeight());
        FileTransferLayout grid = assertRowsFit(201, 280, 5, 22);
        assertEquals(33, grid.cell());
        assertEquals(6, grid.gap());
        assertEquals(9, grid.barHeight());
    }

    @Test
    public void visibleRecipientAndClaimRowsUseTheSameScrolledHitArea() {
        for (int row : new int[]{22, 26, 32}) {
            int top = 35;
            int bottom = top + 2 * row;
            assertEquals(1, GroupItemLayout.listIndex(5, top, 101, 5, top, bottom, row, row, 3));
            assertEquals(1, GroupItemLayout.listIndex(95, top, 101, 5, top, bottom, row, row, 3));
            assertEquals(2, GroupItemLayout.listIndex(50, top + row, 101, 5, top, bottom, row, row, 3));
            assertEquals(-1, GroupItemLayout.listIndex(96, top, 101, 5, top, bottom, row, row, 3));
            assertEquals(-1, GroupItemLayout.listIndex(50, top - 1, 101, 5, top, bottom, row, row, 3));
            assertEquals(-1, GroupItemLayout.listIndex(50, bottom, 101, 5, top, bottom, row, row, 3));
            assertEquals(-1, GroupItemLayout.listIndex(50, top + row, 101, 5, top, bottom, row, row, 2));
        }
    }

    private static FileTransferLayout assertRowsFit(int width, int height, int pad, int rowHeight) {
        GroupItemLayout controls = GroupItemLayout.fit(width, height, 9, pad, rowHeight);
        int reserved = controls.reservedHeight();
        FileTransferLayout grid = FileTransferLayout.fit(width, height, 9, reserved, reserved);
        assertTrue(controls.pad() + controls.rowHeight() <= reserved);
        assertEquals(reserved + grid.barHeight() + 1, grid.backpackTop());
        assertTrue(grid.backpackTop() + grid.cell() <= grid.queueTitleTop());
        assertEquals(grid.queueTitleTop() + grid.barHeight() + 1, grid.queueTop());
        assertTrue(grid.queueTop() + 2 * grid.cell() + grid.gap() <= height - reserved);
        assertEquals(5, FileTransferLayout.COLUMNS);
        assertTrue(5 * grid.cell() + 4 * grid.gap() <= width);
        return grid;
    }
}
