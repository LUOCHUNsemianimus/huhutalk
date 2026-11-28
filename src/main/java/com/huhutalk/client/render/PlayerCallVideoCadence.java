package com.huhutalk.client.render;

/** Keeps the original phase while skipping missed slots after a slow frame or stall. */
final class PlayerCallVideoCadence {
    private int fps = -1;
    private long deadline;
    private boolean scheduled;

    void reset() { fps = -1; scheduled = false; }

    boolean ready(long now, int currentFps) {
        if (fps != currentFps) {
            fps = currentFps;
            scheduled = false;
        }
        return fps == 0 || !scheduled || now - deadline >= 0;
    }

    void captured(long now) {
        if (fps == 0) return;
        long period = 1_000_000_000L / fps;
        if (!scheduled) {
            deadline = now + period;
            scheduled = true;
        } else {
            long late = now - deadline;
            deadline += (late / period + 1) * period;
        }
    }
}
