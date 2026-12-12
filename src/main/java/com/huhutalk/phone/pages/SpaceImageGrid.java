package com.huhutalk.phone.pages;

import java.util.ArrayList;
import java.util.List;

/** Card and draft grids share coordinates for rendering and hit testing. */
record SpaceImageGrid(List<Tile> tiles, int height) {
    record Tile(int x, int y, int width, int height) {
        boolean contains(double x, double y) {
            return x >= this.x && x < this.x + width && y >= this.y && y < this.y + height;
        }
    }

    static SpaceImageGrid layout(int count, int width, int gap, int singleHeight) {
        if (count == 0) return new SpaceImageGrid(List.of(), 0);
        if (count == 1) return new SpaceImageGrid(List.of(new Tile(0, 0, width, singleHeight)), singleHeight);

        int columns = count == 2 || count == 4 ? 2 : 3;
        int side = Math.max(1, (width - (columns - 1) * gap) / columns);
        int step = side + gap;
        var tiles = new ArrayList<Tile>(count);
        for (int i = 0; i < count; i++) {
            tiles.add(new Tile(i % columns * step, i / columns * step, side, side));
        }
        return new SpaceImageGrid(List.copyOf(tiles), tiles.get(tiles.size() - 1).y() + side);
    }

    int indexAt(double x, double y) {
        for (int i = 0; i < tiles.size(); i++) {
            if (tiles.get(i).contains(x, y)) return i;
        }
        return -1;
    }
}
