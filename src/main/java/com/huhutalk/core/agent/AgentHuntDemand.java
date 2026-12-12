package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

/** Short-lived authorization for a missing ingredient of the worker's current recipe path. */
final class AgentHuntDemand {
    static final int AXE_CRAFTED = 1;
    static final int BONE_PICKED_UP = 2;
    static final int MEAL_CRAFTED = 3;
    record Step(ResourceLocation recipe, String output, int outputMinimum, String input, int inputMinimum) {}
    private record Demand(String goal, List<Step> steps, long expires) {}

    private static final Map<ServerLevel, Map<UUID, Demand>> ACTIVE = new WeakHashMap<>();

    private AgentHuntDemand() {}

    static void clear(ServerLevel level, UUID worker) {
        var demands = ACTIVE.get(level);
        if (demands != null) demands.remove(worker);
    }

    static void offer(AgentGoalService.BackgroundContext ctx, List<Step> steps) {
        if (steps.isEmpty()) return;
        var demands = ACTIVE.computeIfAbsent(ctx.level(), ignored -> new HashMap<>());
        demands.put(ctx.maid().getUUID(), new Demand(ctx.goal().id(), List.copyOf(steps),
                ctx.now() + AgentReachInteract.TIMEOUT_TICKS));
    }

    static int remaining(ServerLevel level, EntityMaid maid, AgentGoal goal, String item) {
        var demands = ACTIVE.get(level);
        var demand = demands == null ? null : demands.get(maid.getUUID());
        if (demand == null || !demand.goal().equals(goal.id())
                || level.getServer().overworld().getGameTime() > demand.expires() || goal.status().terminal()
                || !item.equals(demand.steps().get(demand.steps().size() - 1).input())) return 0;
        for (var step : demand.steps()) {
            if (AgentGoalDelivery.count(maid, step.output()) >= step.outputMinimum()) return 0;
            var recipe = level.getRecipeManager().byKey(step.recipe()).orElse(null);
            if (recipe == null || !AgentCraftAction.acceptsHuntIngredient(level, recipe, step.output(), step.input())) return 0;
        }
        return Math.max(0, demand.steps().get(demand.steps().size() - 1).inputMinimum() - AgentGoalDelivery.count(maid, item));
    }

    static List<Step> path(ServerLevel level, EntityMaid maid, AgentGoal goal, String item) {
        return remaining(level, maid, goal, item) > 0
                ? ACTIVE.get(level).get(maid.getUUID()).steps() : List.of();
    }
}
