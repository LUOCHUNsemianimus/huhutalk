package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class GroupMemberGridTest {
    @Test
    public void capsPreviewAtTwoRowsAndReservesLastSlotForInvite() {
        var layout = GroupMemberGridLayout.create(120, 5, 48, 24, 14, 20);
        assertEquals(4, layout.columns());
        assertEquals(7, layout.previewCount());
        int invite = layout.previewCount();
        assertEquals(invite, layout.slotAt(layout.left(invite), layout.top(invite)));
        assertEquals(-1, layout.slotAt(layout.left(invite), layout.height() - layout.inset()));
        assertTrue(layout.hitsLink(layout.linkX(), 24));
        assertEquals(-1, layout.slotAt(layout.linkX(), 24));
    }

    @Test
    public void narrowGridKeepsAvatarsAndLargeLabelsInsideCells() {
        var layout = GroupMemberGridLayout.create(58, 5, 48, 24, 31, 2);
        assertEquals(2, layout.columns());
        assertTrue(layout.avatarSize() <= layout.cellWidth());
        assertEquals(31, layout.cellHeight() - layout.avatarSize());
        assertEquals(2, layout.slotAt(layout.left(2), layout.top(2)));
        assertEquals(-1, layout.slotAt(layout.left(3), layout.top(3)));
        assertEquals(-1, layout.slotAt(53, layout.top(0)));
    }

    @Test
    public void scrollingTranslatesSlotAndClippingRejectsHiddenCells() {
        var grid = GroupMemberGridLayout.create(120, 5, 48, 24, 14, 10);
        var list = new com.huhutalk.api.phone.ui.PhoneList<Integer>() {
            @Override protected List<Integer> items() { return List.of(0, 1); }
            @Override protected int itemHeight(int index) { return grid.height(); }
            @Override protected void renderItem(net.minecraft.client.gui.GuiGraphics graphics, int index,
                    Integer item, int x, int y, int width, int height, boolean hovered) {}
        };
        list.setViewport(0, 12, 120, 48);
        list.setScrollOffset(60);
        int origin = list.itemY(0);
        assertEquals(-1, list.indexAt(grid.left(0), origin + grid.top(0)));
        int invite = grid.previewCount();
        int visibleY = origin + grid.top(invite);
        assertEquals(0, list.indexAt(grid.left(invite), visibleY));
        assertEquals(invite, grid.slotAt(grid.left(invite), visibleY - origin));
        assertEquals(-1, list.indexAt(grid.left(invite), 60));
    }

    @Test
    public void filtersNamesWithoutChangingTheOriginalMemberIndex() {
        var names = List.of("Owner", "Alice", "Bob", "MALICE");
        String query = GroupMemberGridLayout.query("  aLiCe  ");
        var matched = java.util.stream.IntStream.range(0, names.size())
                .filter(index -> GroupMemberGridLayout.matches(names.get(index), query)).boxed().toList();
        assertEquals(List.of(1, 3), matched);
        assertTrue(GroupMemberGridLayout.matches("Bob", GroupMemberGridLayout.query("  ")));
        assertFalse(GroupMemberGridLayout.matches("Bob", query));
    }
}
