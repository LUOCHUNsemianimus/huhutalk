package com.huhutalk.core.agent;

import net.minecraft.world.entity.EntityType;

import java.util.Set;

/** A worker's current search. World storage merges reports from workers on the same order. */
final class AgentSpeciesSearch {
    private Set<EntityType<?>> species = Set.of();
    private long until;
    private String navigation;
    private String approach;

    void clear() {
        species = Set.of();
        navigation = null;
        approach = null;
    }

    void begin(AgentGoalService.BackgroundContext ctx, Set<EntityType<?>> species, long until,
               String navigation, String approach) {
        this.species = Set.copyOf(species);
        this.until = until;
        this.navigation = navigation;
        this.approach = approach;
        tick(ctx, navigation != null, approach != null, true);
    }

    void tick(AgentGoalService.BackgroundContext ctx, boolean walking, boolean reaching, boolean idle) {
        if (species.isEmpty() || ctx.maid().hurtTime > 0) return;
        boolean searching;
        if (reaching) {
            searching = approach != null && AgentGoalService.drivingSearchApproach(ctx, approach);
        } else if (walking) {
            searching = navigation != null && AgentGoalService.drivingSearchNavigation(ctx, navigation);
        } else {
            searching = idle && ctx.now() < until && approach == null;
        }
        if (searching) for (var type : species) AgentFriendlyEncounter.searched(ctx, type);
    }
}
