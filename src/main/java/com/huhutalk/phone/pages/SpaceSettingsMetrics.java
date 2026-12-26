package com.huhutalk.phone.pages;

final class SpaceSettingsMetrics {
    private SpaceSettingsMetrics() {}

    static boolean compact(int width, int breakpoint) {
        return width <= breakpoint;
    }

    static int innerWidth(int width, int padding) {
        return Math.max(1, width - 2 * padding);
    }
}
