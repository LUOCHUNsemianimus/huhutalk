package com.huhutalk.common.chat;

/** Shared server defaults and client suggestions. Neither value is a payer's group allowance. */
public enum WorldBudgetPreset {
    SAVE(1, 12), DAILY(3, 32), ACTIVE(8, 80), CUSTOM(0, 0);

    private final int events, calls;

    WorldBudgetPreset(int events, int calls) {
        this.events = events;
        this.calls = calls;
    }

    public int events(int current) { return this == CUSTOM ? current : events; }
    public int calls(int current) { return this == CUSTOM ? current : calls; }

    public static WorldBudgetPreset match(int events, int calls) {
        for (var profile : values()) {
            if (profile != CUSTOM && profile.events == events && profile.calls == calls) return profile;
        }
        return CUSTOM;
    }

    public enum Access { LOCAL, ADMIN, VIEW }

    public record Quote(int events, int calls, boolean paused, Access access) {
        public WorldBudgetPreset current() { return match(events, calls); }

        public boolean lowerThan(WorldBudgetPreset target) {
            return !paused && target != CUSTOM && current() != CUSTOM
                    && events < target.events && calls < target.calls;
        }
    }
}
