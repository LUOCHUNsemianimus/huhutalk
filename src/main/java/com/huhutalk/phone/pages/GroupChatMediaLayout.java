package com.huhutalk.phone.pages;

/** Vertical attachment layout used by both the list and its interaction targets. */
record GroupChatMediaLayout(ChatPage.TextBubbleMetrics control, int captionWidth, int captionHeight,
                            int imageHeight, int gap) {
    int width() {
        return Math.max(captionWidth, control == null ? 0 : control.bubbleWidth());
    }

    int captionOffset() {
        return control == null ? 0 : control.bubbleHeight() + (captionHeight > 0 ? gap : 0);
    }

    int imageOffset() {
        return captionOffset() + captionHeight + (captionHeight > 0 && imageHeight > 0 ? gap : 0);
    }

    int height() {
        return imageOffset() + imageHeight;
    }

    static boolean contains(int left, int top, int width, int height, double x, double y) {
        return x >= left && x < left + width && y >= top && y < top + height;
    }
}
