package com.huhutalk.phone.pages;

record GroupChatComposerLayout(int left, int width, int sendX, int sendWidth, int gap,
                               int budget, int padding, float scale, int textHeight) {
    static final int MIN_PANEL_HEIGHT = 22;
    static final int COMPACT_BAR_HEIGHT = 16;

    record Spacing(int gap, int padding, int messageReserve) {}

    static Spacing panelSpacing(int width, int height, int hint, int goals, int gap, int padding,
                                int fontHeight, float scale, boolean expanded, int preferredBar) {
        int reserve = Math.max(1, height / 4);
        if (!expanded) {
            if (width > 110 || scale < 1.5f) return new Spacing(gap, padding, reserve);
            gap = Math.min(gap, 3);
            padding = Math.min(padding, 2);
            int line = Math.max(1, (int) (fontHeight * scale)) + 1;
            int spaceForMessages = composerBudget(width, height, hint, goals, gap, 0)
                    - 2 * padding - line - preferredBar;
            return new Spacing(gap, padding, Math.min(reserve, Math.max(1, spaceForMessages)));
        }
        if (extensionBudget(width, height, hint, goals, gap, padding, fontHeight, scale)
                >= preferredBar + MIN_PANEL_HEIGHT) {
            return new Spacing(gap, padding, reserve);
        }
        gap = Math.min(gap, 3);
        padding = Math.min(padding, 2);
        int line = Math.max(1, (int) (fontHeight * scale)) + 1;
        int spaceForMessages = composerBudget(width, height, hint, goals, gap, 0)
                - 2 * padding - line - COMPACT_BAR_HEIGHT - MIN_PANEL_HEIGHT;
        int minimumReserve = Math.min(8, Math.max(1, height / 6));
        return new Spacing(gap, padding, Math.min(reserve, Math.max(minimumReserve, spaceForMessages)));
    }

    static int expandedQuoteBudget(int width, int height, int hint, int goals, int gap, int padding,
                                   int fontHeight, float scale) {
        var compact = new Spacing(Math.min(gap, 3), Math.min(padding, 2), Math.min(8, Math.max(1, height / 6)));
        return Math.max(1, extensionBudget(width, height, hint, goals, compact, fontHeight, scale)
                - COMPACT_BAR_HEIGHT - MIN_PANEL_HEIGHT);
    }

    static int extensionBudget(int width, int height, int hint, int goals, Spacing spacing,
                               int fontHeight, float scale) {
        int line = Math.max(1, (int) (fontHeight * scale)) + 1;
        return Math.max(0, composerBudget(width, height, hint, goals, spacing.gap(), spacing.messageReserve())
                - line - 2 * spacing.padding());
    }

    static int extensionBudget(int width, int height, int hint, int goals, int gap, int padding,
                               int fontHeight, float scale) {
        int line = Math.max(1, (int) (fontHeight * scale)) + 1;
        return Math.max(0, composerBudget(width, height, hint, goals, gap, Math.max(1, height / 4)) - line - 2 * padding);
    }

    private static int composerBudget(int width, int height, int hint, int goals, int gap, int reserve) {
        int fittedGap = Math.min(gap, Math.max(0, (width - 2) / 4));
        return height - hint - reserve - goals - fittedGap;
    }

    static GroupChatComposerLayout fit(int width, int height, int hint, int goals, int extensions,
                                       int gap, int padding, int fontHeight, float preferredScale, boolean modern) {
        return fit(width, height, hint, goals, extensions, new Spacing(gap, padding, Math.max(1, height / 4)),
                fontHeight, preferredScale, modern);
    }

    static GroupChatComposerLayout fit(int width, int height, int hint, int goals, int extensions,
                                       Spacing spacing, int fontHeight, float preferredScale, boolean modern) {
        int gap = Math.min(spacing.gap(), Math.max(0, (width - 2) / 4));
        int sendWidth = Math.min(Math.max(1, width - 3 * gap - 1), Math.max(40, width / (modern ? 5 : 4)));
        int sendX = width - gap - sendWidth;
        int budget = Math.max(1, composerBudget(width, height, hint, goals, gap, spacing.messageReserve()) - extensions);
        float scale = Math.min(preferredScale, (float) budget / fontHeight);
        int textHeight = Math.max(1, (int) (fontHeight * scale));
        int verticalPadding = Math.min(spacing.padding(), Math.max(0, (budget - textHeight - 1) / 2));
        return new GroupChatComposerLayout(gap, Math.max(1, sendX - 2 * gap), sendX, sendWidth, gap,
                budget, verticalPadding, scale, textHeight);
    }

    GroupChatComposerLayout withMentionSlot(int preferred, int minimumFieldWidth) {
        int slot = Math.max(18, Math.min(34, preferred));
        if (width < slot + minimumFieldWidth) return this;
        return new GroupChatComposerLayout(left + slot, width - slot, sendX, sendWidth, gap,
                budget, padding, scale, textHeight);
    }

    int lineHeight() { return textHeight + 1; }

    int visibleRows(int lines) {
        return Math.max(1, Math.min(Math.min(lines, ChatPage.MAX_VISIBLE_INPUT_LINES),
                (budget - 2 * padding) / lineHeight()));
    }

    int fieldHeight(int rows) { return Math.min(budget, rows * lineHeight() + 2 * padding); }
    int textPadding() {
        int limit = gap <= 3 && padding <= 2 ? padding : 10;
        return Math.min(limit, Math.max(0, (width - 2) / 3));
    }
    int textWidth() { return Math.max(1, width - 2 * textPadding()); }

    boolean hitsSend(double x, double y, int fieldY, int rows) {
        int sendY = sendY(fieldY, rows);
        return x >= sendX && x < sendX + sendWidth && y >= sendY && y < sendY + fieldHeight(1);
    }

    int sendY(int fieldY, int rows) { return fieldY + (fieldHeight(rows) - fieldHeight(1)) / 2; }
}
