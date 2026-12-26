package com.huhutalk.phone.pages;

/** Geometry shared by the group chat controls and message viewport. */
final class GroupChatLayout {
    private GroupChatLayout() {}

    record Dock(int inputY, int panelY, int panelHeight, int iconsY, int row, int goalY) {
        int footer(int height) { return height - goalY; }
        int iconAt(double x, int width) {
            return cellAt(x, width, 5);
        }
        int panelAt(double x, int width) {
            return cellAt(x, width, 3);
        }
        private int cellAt(double x, int width, int count) {
            if (x < 0 || x >= width) return -1;
            for (int i = 0; i < count; i++) if (x < (i + 1) * width / count) return i;
            return -1;
        }
    }

    static Dock dock(int height, int row, int goalHeight, boolean expanded, int top) {
        int panelHeight = expanded ? Math.max(0, Math.min(row, height - top - 2 * row - goalHeight - 1)) : 0;
        return dock(height, row, goalHeight, row + panelHeight, row);
    }

    static Dock dock(int height, int row, int goalHeight, int extensionHeight) {
        return dock(height, row, goalHeight, extensionHeight, extensionHeight);
    }

    private static Dock dock(int height, int row, int goalHeight, int extensionHeight, int iconsHeight) {
        int panelY = height - extensionHeight;
        int inputY = panelY - row;
        return new Dock(inputY, panelY, extensionHeight - iconsHeight, height - iconsHeight, row, inputY - goalHeight);
    }

    static float textScale(int rawWidth, int rawHeight, int width, int height, float preferred) {
        if (width <= 0 || height <= 0) return 0;
        float scale = preferred;
        if (rawWidth > 0) scale = Math.min(scale, width / (float) rawWidth);
        if (rawHeight > 0) scale = Math.min(scale, height / (float) rawHeight);
        return scale;
    }

    static int bar(int availableHeight, int preferredBar, int goalPadding, boolean vision, boolean goal) {
        int rows = 3 + (vision ? 1 : 0) + (goal ? 2 : 0);
        // Reserve at least one quarter of the content for messages.
        int budget = Math.max(1, availableHeight * 3 / 4 - (goal ? goalPadding : 0));
        return Math.max(1, Math.min(preferredBar, budget / rows));
    }
    static int clampAvatarTop(int top, int clipTop, int lastTopInRow) {
        return top < clipTop ? Math.min(clipTop, lastTopInRow) : top;
    }
}
