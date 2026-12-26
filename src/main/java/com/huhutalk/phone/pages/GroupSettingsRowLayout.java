package com.huhutalk.phone.pages;

record GroupSettingsRowLayout(int inset, int labelWidth, int valueX, int valueWidth,
                              int controlX, int controlWidth) {
    static GroupSettingsRowLayout create(int width, int padding, int preferredControl, int preferredValue) {
        int inset = Math.min(padding, width / 8);
        int contentWidth = width - 4 * inset;
        int controlWidth = Math.min(preferredControl, contentWidth / 2);
        int controlX = width - 2 * inset - controlWidth;
        int gap = Math.min(inset, (contentWidth - controlWidth) / 4);
        int textWidth = contentWidth - controlWidth - gap;
        int valueWidth = Math.min(preferredValue, textWidth / 2);
        int valueX = controlX - gap - valueWidth;
        int labelWidth = textWidth - valueWidth - (valueWidth > 0 ? gap : 0);
        return new GroupSettingsRowLayout(inset, labelWidth, valueX, valueWidth, controlX, controlWidth);
    }

    boolean hitsControl(double x) {
        return x >= controlX && x < controlX + controlWidth;
    }
}
