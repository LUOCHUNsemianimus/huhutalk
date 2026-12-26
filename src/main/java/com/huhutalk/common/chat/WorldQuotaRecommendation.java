package com.huhutalk.common.chat;

/** New recommendations; the legacy wire presets deliberately keep their original values. */
public enum WorldQuotaRecommendation {
    SAVE(1, 24), DAILY(3, 64), ACTIVE(8, 128), CUSTOM(0, 0);

    private final int events, calls;
    WorldQuotaRecommendation(int events, int calls) { this.events = events; this.calls = calls; }
    public int events(int current) { return this == CUSTOM ? current : events; }
    public int calls(int current) { return this == CUSTOM ? current : calls; }
    public static WorldQuotaRecommendation match(int events, int calls) {
        for (var item : values())
            if (item != CUSTOM && item.events == events && item.calls == calls) return item;
        return CUSTOM;
    }
    /** Only a known, lower world preset is eligible. Never normalize a custom pair. */
    public boolean canSync(WorldBudgetPreset.Quote quote, boolean off, boolean paused, int previousMinutes) {
        return !off && !paused && quote != null
                && (quote.access() == WorldBudgetPreset.Access.LOCAL || quote.access() == WorldBudgetPreset.Access.ADMIN)
                && match(quote.events(), quote.calls()) != CUSTOM && higherThan(quote)
                && previousMinutes >= PaceProfile.valueOf(name()).window() / 60;
    }

    public boolean higherThan(WorldBudgetPreset.Quote quote) {
        if (quote == null || quote.paused() || this == CUSTOM || quote.events() <= 0 || quote.calls() <= 0
                || (WorldBudgetPreset.match(quote.events(), quote.calls()) == WorldBudgetPreset.CUSTOM
                    && match(quote.events(), quote.calls()) == CUSTOM
                    && PaceProfile.match(quote.events(), quote.calls()) == null)) return false;
        return events >= quote.events() && calls >= quote.calls()
                && (events > quote.events() || calls > quote.calls());
    }
}
