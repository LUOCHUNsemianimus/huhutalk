package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class FileTransferLayoutTest {
    @Test
    public void singleChatKeepsWidthSizedCells() {
        for (int height : new int[]{98, 139}) {
            FileTransferLayout layout = FileTransferLayout.fit(101, height, 9, 0, 0);
            assertEquals(17, layout.cell());
            assertEquals(3, layout.gap());
            assertEquals(10, layout.backpackTop());
            assertTrue(layout.backpackTop() + layout.cell() <= layout.queueTitleTop());
            assertEquals(height - 4, layout.queueTop() + 2 * layout.cell() + layout.gap());
        }
    }
}
