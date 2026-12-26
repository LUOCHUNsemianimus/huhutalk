package com.huhutalk.phone.pages;

final class ProfileLayout {
    private ProfileLayout() {}

    static SettingsButton settingsButton(int width, int height, int pad, int controlHeight, int contentWidth) {
        int available = Math.max(0, width - 2 * pad);
        int buttonWidth = Math.min(available, Math.max(available / 2, contentWidth + 2 * pad));
        return new SettingsButton(pad, height - controlHeight - pad, buttonWidth, controlHeight);
    }

    record SettingsButton(int left, int top, int width, int height) {
        boolean contains(double x, double y) {
            return x >= left && x < left + width && y >= top && y < top + height;
        }
    }
}
