package com.huhutalk.phone.pages;

final class SettingsLabelLayout {
    private SettingsLabelLayout() {
    }

    static float fitScale(int textWidth, int availableWidth, float requestedScale) {
        return Math.min(requestedScale, availableWidth / (float) Math.max(1, textWidth));
    }
}
