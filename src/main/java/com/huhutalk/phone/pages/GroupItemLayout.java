package com.huhutalk.phone.pages;

record GroupItemLayout(int pad, int rowHeight) {
    static GroupItemLayout fit(int width, int height, int lineHeight, int pad, int rowHeight) {
        if (height >= FileTransferLayout.preferredHeight(width, lineHeight) + 2 * (rowHeight + 2 * pad)) {
            return new GroupItemLayout(pad, rowHeight);
        }
        return new GroupItemLayout(Math.min(pad, 2), Math.min(rowHeight, 14));
    }

    static int listIndex(double x, double y, int width, int pad, int top, int bottom,
                         int scroll, int rowHeight, int rows) {
        if (x < pad || x >= width - pad || y < top || y >= bottom) return -1;
        int index = (int) ((y - top + scroll) / rowHeight);
        return index < rows ? index : -1;
    }

    int reservedHeight() {
        return rowHeight + 2 * pad;
    }
}
