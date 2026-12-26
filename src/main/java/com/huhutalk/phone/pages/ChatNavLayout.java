package com.huhutalk.phone.pages;

/** Horizontal navigation regions shared by drawing and hit testing. */
final class ChatNavLayout {
    final int width, back, action, archive, titleLeft, titleRight;
    ChatNavLayout(int width, int preferredBack, int preferredAction, boolean hasAction, boolean hasArchive, int portrait) {
        this.width = Math.max(0, width);
        int limit = this.width / 5;
        back = Math.min(limit, Math.max(0, preferredBack));
        action = hasAction ? Math.min(limit, Math.max(0, preferredAction)) : 0;
        archive = hasArchive ? Math.min(limit, Math.max(0, preferredAction)) : 0;
        titleRight = this.width - action - archive;
        int portraitBudget = Math.max(0, titleRight - back) / 3;
        titleLeft = back + (portrait > 0 && portrait <= portraitBudget ? portrait : 0);
    }
    static int portraitSpace(int width, int size, int minimumRemainder, int gap) {
        return width >= size + minimumRemainder ? size + gap : 0;
    }

    int portraitWidth() { return titleLeft - back; }

    int textWidth() { return Math.max(0, titleWidth() - 2); }

    float titleScale(int naturalWidth, float preferred) {
        if (naturalWidth <= 0) return preferred;
        float readable = Math.min(preferred, 0.8f);
        return Math.max(readable, Math.min(preferred, (float) textWidth() / naturalWidth));
    }

    int titleWidth() { return Math.max(0, titleRight - titleLeft); }
    boolean backAt(double x) { return x >= 0 && x < back; }
    boolean actionAt(double x) { return action > 0 && x >= width - action && x < width; }
    boolean archiveAt(double x) { return archive > 0 && x >= titleRight && x < width - action; }
}
