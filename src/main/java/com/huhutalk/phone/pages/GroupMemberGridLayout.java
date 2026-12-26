package com.huhutalk.phone.pages;

import java.util.Locale;

record GroupMemberGridLayout(int width, int inset, int headerHeight, int columns, int cellWidth,
                             int avatarSize, int cellHeight, int previewCount) {
    static GroupMemberGridLayout create(int width, int pad, int headerHeight, int preferredAvatar,
                                        int labelHeight, int memberCount) {
        return create(width, pad, headerHeight, preferredAvatar, labelHeight, memberCount, preferredAvatar);
    }

    static GroupMemberGridLayout create(int width, int pad, int headerHeight, int preferredAvatar,
                                        int labelHeight, int memberCount, int minimumCellWidth) {
        int inset = Math.min(pad, (width - 1) / 2);
        int available = width - 2 * inset;
        int columns = Math.max(1, Math.min(4, available / Math.max(1, Math.max(preferredAvatar, minimumCellWidth))));
        int cellWidth = available / columns;
        int avatarSize = Math.min(preferredAvatar, Math.max(1, cellWidth - 2));
        return new GroupMemberGridLayout(width, inset, headerHeight, columns, cellWidth,
                avatarSize, avatarSize + labelHeight, Math.min(memberCount, 2 * columns - 1));
    }

    int height() {
        return headerHeight + (previewCount / columns + 1) * cellHeight + inset;
    }

    int left(int slot) {
        return inset + slot % columns * cellWidth;
    }

    int top(int slot) {
        return headerHeight + slot / columns * cellHeight;
    }

    int slotAt(double x, double y) {
        if (x < inset || x >= inset + columns * cellWidth || y < headerHeight || y >= height() - inset) {
            return -1;
        }
        int slot = (int) (y - headerHeight) / cellHeight * columns + (int) (x - inset) / cellWidth;
        return slot <= previewCount ? slot : -1;
    }

    int linkX() {
        return width / 2;
    }

    boolean hitsLink(double x, double y) {
        return x >= linkX() && x < width && y >= headerHeight / 2 && y < headerHeight;
    }

    static String query(String text) {
        return text.strip().toLowerCase(Locale.ROOT);
    }

    static boolean matches(String name, String query) {
        return name.toLowerCase(Locale.ROOT).contains(query);
    }
}
