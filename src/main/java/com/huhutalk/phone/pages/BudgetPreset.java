package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.network.GroupBudgetPayloads.Field;
import com.huhutalk.network.GroupPlanPayloads.Plan;

/** Suggestions only. Never infer a persisted plan or a new spending authorization. */
enum BudgetPreset {
    SAVE, DAILY, ACTIVE, CUSTOM;

    private final WorldQuotaRecommendation world = WorldQuotaRecommendation.valueOf(name());

    int idleSeconds(int original) {
        return this == CUSTOM ? original : Plan.valueOf(name()).delay;
    }

    int limit(Field field, int original) {
        return switch (field) {
            case GROUP -> this == CUSTOM ? original : Plan.valueOf(name()).units;
            case EVENTS -> world.events(original);
            case CALLS -> world.calls(original);
            default -> throw new IllegalArgumentException("Not a daily limit");
        };
    }

    static long remaining(int limit, long used) {
        if (limit < -1 || used < 0) throw new IllegalArgumentException();
        return limit == -1 ? -1 : Math.max(0L, limit - used);
    }
}
