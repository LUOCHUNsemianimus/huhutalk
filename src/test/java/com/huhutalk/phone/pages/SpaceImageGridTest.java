package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SpaceImageGridTest {
    @Test
    public void laysOutAndHitTestsAllGallerySizes() {
        var expectedRows = List.of(List.of(1), List.of(2), List.of(3), List.of(2, 2), List.of(3, 2),
                List.of(3, 3), List.of(3, 3, 1), List.of(3, 3, 2), List.of(3, 3, 3));
        assertEquals(0, SpaceImageGrid.layout(0, 122, 4, 70).height());
        for (int count = 1; count <= expectedRows.size(); count++) {
            var grid = SpaceImageGrid.layout(count, 122, 4, 70);
            assertEquals(count, grid.tiles().size());
            var rows = expectedRows.get(count - 1);
            int columns = rows.getFirst();
            int side = count == 1 ? 122 : (122 - (columns - 1) * 4) / columns;
            int height = count == 1 ? 70 : side;
            int i = 0;
            for (int row = 0; row < rows.size(); row++) {
                int top = row * (height + 4);
                for (int col = 0; col < rows.get(row); col++) {
                    var tile = grid.tiles().get(i);
                    assertEquals(new SpaceImageGrid.Tile(col * (side + 4), top, side, height), tile);
                    assertEquals(i++, grid.indexAt(tile.x() + side / 2.0, top + height / 2.0));
                    assertEquals(-1, grid.indexAt(tile.x() + side, top));
                    assertTrue(tile.x() + side <= 122);
                }
                if (rows.get(row) < columns) {
                    assertEquals(-1, grid.indexAt(rows.get(row) * (side + 4), top));
                }
            }
            assertEquals(rows.size() * height + (rows.size() - 1) * 4, grid.height());
            assertEquals(-1, grid.indexAt(-1, 0));
        }
    }
}
