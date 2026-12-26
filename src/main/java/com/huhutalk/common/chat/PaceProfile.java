package com.huhutalk.common.chat;

/** Opt-in smart group pacing. Durations and gaps are in seconds, never a promise of a reply. */
public enum PaceProfile {
    SAVE(300,4,32,2,25,9,60),
    DAILY(120,8,80,3,45,10,30),
    ACTIVE(30,16,160,4,70,12,15);

    public final int quiet, events, calls, replies, seconds, gap, groupMinutes;
    PaceProfile(int quiet,int events,int calls,int replies,int seconds,int gap,int groupMinutes) {
        this.quiet=quiet;
        this.events=events;
        this.calls=calls;
        this.replies=replies;
        this.seconds=seconds;
        this.gap=gap;
        this.groupMinutes=groupMinutes;
    }

    /** Tail allowance is part of the approved hard limit, never extra credit. */
    public static int target(int limit) { return limit < 0 ? limit : limit - limit / 4; }

    public static boolean canJudge(long used, int limit, boolean opening) {
        return limit < 0 || used <= limit - 2L && (!opening || used < target(limit));
    }

    public int window() { return 14400 / events; }

    public boolean higherThan(WorldBudgetPreset.Quote before) {
        if (before == null || before.paused() || before.events() <= 0 || before.calls() <= 0) return false;
        boolean standard = before.current() != WorldBudgetPreset.CUSTOM || match(before.events(),before.calls()) != null;
        return standard && before.events() <= events && before.calls() <= calls
                && (before.events() < events || before.calls() < calls);
    }

    public static PaceProfile match(int events,int calls) {
        for (var p : values()) if (events == p.events && calls == p.calls) return p;
        return null;
    }
}
