package com.huhutalk.phone.pages;

/** Shared panel geometry for drawing and hit testing. */
final class ChatToolsLayout {
    final int count;
    final int width, height, columns, rows, pad, gap, tile, labelHeight, cellHeight;
    ChatToolsLayout(int width, int maxHeight, int idealTile, int idealLabel, int spacing) {
        this(width, maxHeight, idealTile, idealLabel, spacing, 3, false);
    }

    ChatToolsLayout(int width, int maxHeight, int idealTile, int idealLabel, int spacing, int count, boolean compactLabels) {
        this.count = count;
        this.width = Math.max  (0, width);
        int available = Math.max(0, maxHeight);
        pad = Math.min(Math.max(0, spacing), Math.min(this.width / 10, available / 8));
        gap = pad;
        int usable = Math.max(0, this.width - 2 * pad);
        int preferred = Math.max(1, idealTile);
        int cols = Math.min(count, Math.max(1, (usable + gap) / (preferred + gap)));
        int r = (count + cols - 1) / cols;
        int label = Math.max(0, idealLabel);
        if (r * (preferred + label + 1) + 2 * pad > available) { cols = count; r = 1; }
        columns = cols; rows = r;
        int cellWidth = Math.max(0, (usable - (columns - 1) * gap) / columns);
        int perRow = Math.max(0, (available - 2 * pad) / rows);
        int labelBudget = Math.max(0, perRow - 5);
        int minLabelHeight = compactLabels ? Math.min(label, 5) : label;
        labelHeight = labelBudget >= minLabelHeight ? Math.min(label, labelBudget) : 0;
        tile = Math.max(0, Math.min(preferred, Math.min(cellWidth, perRow - (labelHeight > 0 ? labelHeight + 1 : 0))));
        cellHeight = tile + (labelHeight > 0 ? labelHeight + 1 : 0);
        height = Math.min(available, 2 * pad + rows * cellHeight);
    }
    int x(int i) { return pad + (i % columns) * ((width - 2 * pad + gap) / columns); }
    int y(int i) { return pad + (i / columns) * cellHeight; }
    int cellWidth(int i) { return i % columns == columns - 1 ? width - pad - x(i) : x(i + 1) - x(i) - gap; }
    boolean visible(int i) { return tile > 0 && cellWidth(i) > 0; }

    int hit(double x, double y) {
        for (int i = 0; i < count; i++) {
            if (visible(i) && x >= x(i) && x < x(i) + cellWidth(i)
                    && y >= y(i) && y < y(i) + cellHeight) return i;
        }
        return -1;
    }
}
