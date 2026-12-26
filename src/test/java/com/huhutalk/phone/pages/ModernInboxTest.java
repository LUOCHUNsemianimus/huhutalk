package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneList;
import net.minecraft.client.gui.GuiGraphics;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class ModernInboxTest {
    @Test
    public void narrowListsKeepSearchAndBottomPaddingCompact() {
        for (int scaledHeight : new int[] {29, 36, 44}) {
            assertEquals(25, ModernInbox.searchHeight(101, scaledHeight));
            assertEquals(scaledHeight, ModernInbox.searchHeight(160, scaledHeight));
        }
        assertEquals(30, ModernInbox.bottomPadding(101, 30));
        assertEquals(38, ModernInbox.bottomPadding(101, 38));
        assertEquals(40, ModernInbox.bottomPadding(101, 45));
        assertEquals(45, ModernInbox.bottomPadding(160, 45));
    }

    @Test
    public void lastRowFitsAboveFloatingNavigationAtMaximumScroll() {
        int width = 101;
        int contentHeight = 25 + 52 + 36 + 4;
        int searchHeight = ModernInbox.searchHeight(width, 44);
        int navigationTop = contentHeight - 36 - 4;
        int viewportHeight = contentHeight - ModernInbox.bottomPadding(width, 45) - searchHeight;

        PhoneList<Integer> list = new PhoneList<>() {
            @Override
            protected List<Integer> items() { return List.of(0, 1); }

            @Override
            protected int itemHeight() { return 52; }

            @Override
            protected void renderItem(GuiGraphics g, int index, Integer item,
                                      int x, int y, int w, int h, boolean hovered) {}
        };
        list.setViewport(0, searchHeight, width, viewportHeight);
        list.setScrollOffset(Integer.MAX_VALUE);

        assertEquals(searchHeight, list.itemY(1));
        assertEquals(navigationTop, list.itemY(1) + 52);
        assertEquals(1, list.indexAt(width / 2, navigationTop - 1));
        assertEquals(-1, list.indexAt(width / 2, navigationTop));
    }

    @Test
    public void searchHitsUseTheSameHalfOpenBoundsAsDrawing() {
        int height = ModernInbox.searchHeight(101, 44);
        int radius = (height - 1) / 2;
        assertFalse(ModernInbox.searchContains(12, -1, 101, height, 12, radius));
        assertTrue(ModernInbox.searchContains(12, 0, 101, height, 12, radius));
        assertTrue(ModernInbox.searchContains(88, 23, 101, height, 12, radius));
        assertFalse(ModernInbox.searchContains(89, 23, 101, height, 12, radius));
        assertFalse(ModernInbox.searchContains(88, 24, 101, height, 12, radius));
    }
}
