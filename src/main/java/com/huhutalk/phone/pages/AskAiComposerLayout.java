package com.huhutalk.phone.pages;

record AskAiComposerLayout(int fieldX, int fieldWidth, int sendX, int sendWidth) {
    static AskAiComposerLayout fit(int width, int preferredPadding, int preferredGap, int preferredSendWidth) {
        int padding = Math.min(preferredPadding, Math.min(7, width / 10));
        int gap = Math.min(preferredGap, Math.min(4, width / 12));
        int usable = width - 2 * padding - gap;
        int sendWidth = Math.min(preferredSendWidth, usable / 2);
        int fieldWidth = usable - sendWidth;
        return new AskAiComposerLayout(padding, fieldWidth, padding + fieldWidth + gap, sendWidth);
    }
}
