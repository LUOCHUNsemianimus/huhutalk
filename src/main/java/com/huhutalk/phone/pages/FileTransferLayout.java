package com.huhutalk.phone.pages;

record FileTransferLayout(int cell, int gap, int barHeight, int backpackTop, int queueTitleTop, int queueTop) {
    static final int COLUMNS = 5;

    static FileTransferLayout fit(int width, int height, int lineHeight, int header, int footer) {
        int gap = preferredGap(width);
        int bottom = Math.max(2, lineHeight / 2);
        int available = height - header - footer;
        int cell = preferredCell(width, gap);
        int bar = lineHeight;
        if (available < required(cell, gap, bar, bottom)) {
            gap = 1;
            bottom = 1;
            bar = Math.min(lineHeight, 7);
            cell = Math.max(1, Math.min(cell, (available - 2 * (bar + 1) - gap - bottom) / 3));
        }
        int queueTop = height - footer - bottom - 2 * cell - gap;
        return new FileTransferLayout(cell, gap, bar, header + bar + 1, queueTop - bar - 1, queueTop);
    }

    static int preferredHeight(int width, int lineHeight) {
        int gap = preferredGap(width);
        return required(preferredCell(width, gap), gap, lineHeight, Math.max(2, lineHeight / 2));
    }

    private static int preferredGap(int width) {
        return Math.max(3, (int) (width * 0.03));
    }

    private static int preferredCell(int width, int gap) {
        int side = Math.max(2, width / 40);
        return Math.max(8, (width - 2 * side - gap * (COLUMNS - 1)) / COLUMNS);
    }

    private static int required(int cell, int gap, int bar, int bottom) {
        return 3 * cell + gap + 2 * (bar + 1) + bottom;
    }
}
