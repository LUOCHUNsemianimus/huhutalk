package com.huhutalk.phone.pages;

/** Height budget for the single conversation composer and its open tools panel. */
final class ChatViewport {
    final int nav, padding, row, lines, messageReserve;
    ChatViewport(int height, int desiredNav, int lineHeight, int desiredPadding, int goals, int maxLines) {
        this(height, desiredNav, lineHeight, desiredPadding, goals, maxLines, false);
    }
    ChatViewport(int height, int desiredNav, int lineHeight, int desiredPadding, int goals, int maxLines, boolean classic) {
        int h = Math.max  (1, height);
        int line = Math.max(1, lineHeight + 1);
        messageReserve = Math.max(8, h / 10);
        int tools = Math.max(16, h / 7);
        int budget = Math.max(0, h - goals - 2 - messageReserve - tools);
        nav = desiredNav + 2 * (line + 2 * desiredPadding) <= budget ? desiredNav
                : Math.min(desiredNav, Math.max(1, Math.min(h / 5, budget - 2 * line)));
        padding = Math.min(desiredPadding, Math.max(0, (budget - nav - 2 * line) / 4));
        row = line + 2 * padding - (classic ? 1 : 0);
        lines = Math.max(1, Math.min(maxLines, (budget - nav - row - 2 * padding) / line));
    }
}
