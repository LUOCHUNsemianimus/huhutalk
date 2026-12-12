package com.huhutalk.core.social;

import java.util.UUID;

/** Owner-only context for one observed stay near home. Times use overworld game ticks. */
public record HomeOuting(UUID id, String homeKey, long observedTicks, Outlet outlet,
                         Long sharedAt, Long unansweredAt, Long respondedAt, Long completedAt) {
    public enum Outlet { LEGACY_PENDING, LEGACY_POSTED, PRIVATE }

    public enum Update { SHARED, UNANSWERED, RESPONDED }

    public boolean available() {
        return outlet == Outlet.PRIVATE && !shared() && completedAt == null;
    }

    public boolean shared() {
        return outlet == Outlet.LEGACY_POSTED || sharedAt != null;
    }

    public HomeOuting withOutlet(Outlet next, Long shareTime) {
        return new HomeOuting(id, homeKey, observedTicks, next, shareTime, unansweredAt, respondedAt, completedAt);
    }

    public HomeOuting withObservedTicks(long ticks) {
        return new HomeOuting(id, homeKey, ticks, outlet, sharedAt, unansweredAt, respondedAt, completedAt);
    }

    public HomeOuting completed(long now) {
        return completedAt == null
                ? new HomeOuting(id, homeKey, observedTicks, outlet, sharedAt, unansweredAt, respondedAt, now)
                : this;
    }

    public HomeOuting update(Update mark, long now) {
        if (outlet != Outlet.PRIVATE) return this;
        return switch (mark) {
            case SHARED -> available() ? withOutlet(outlet, now) : this;
            case UNANSWERED -> sharedAt != null && unansweredAt == null && respondedAt == null
                    ? new HomeOuting(id, homeKey, observedTicks, outlet, sharedAt, now, null, completedAt) : this;
            case RESPONDED -> sharedAt != null && respondedAt == null
                    ? new HomeOuting(id, homeKey, observedTicks, outlet, sharedAt, unansweredAt, now, completedAt) : this;
        };
    }
}
