package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.huhutalk.core.social.GroupTeamDelegation;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

/** Correlates native TLM pickup events with one live, order-authorized drop entity. */
final class AgentHuntPickup {
    private static final long PICKUP_TICKS = 200;
    private static final Map<ItemEntity, Lot> LOTS = new WeakHashMap<>();
    private static final Map<EntityMaid, Pickup> PENDING = new WeakHashMap<>();

    private record Lot(String goal, UUID hunter, UUID animal, String item, int left, long expires,
                       List<AgentHuntDemand.Step> path) {
        Lot withRemaining(int remaining) {
            return new Lot(goal, hunter, animal, item, remaining, expires, path);
        }
    }
    private record Pickup(WeakReference<ItemEntity> entity, Lot lot, ItemStack stack, int stock, long tick) {}

    private AgentHuntPickup() {}

    static void track(ServerLevel level, EntityMaid maid, ItemEntity drop, AgentGoal goal, UUID animal, String item, int count) {
        LOTS.put(drop, new Lot(goal.id(), goal.maidUuid(), animal, item, count,
                level.getGameTime() + PICKUP_TICKS, AgentHuntDemand.path(level, maid, goal, item)));
    }

    static void before(MaidPickupEvent.ItemResultPre event) {
        var maid = event.getMaid();
        if (!(maid.level() instanceof ServerLevel level)) return;
        PENDING.remove(maid);
        if (event.isSimulate() || event.isCanceled()) return;
        var drop = event.getEntityItem();
        var lot = LOTS.get(drop);
        if (lot == null) return;
        if (level.getGameTime() > lot.expires() || level.getEntity(drop.getUUID()) != drop
                || drop.getItem().getCount() != lot.left()
                || !lot.item().equals(BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).toString())) {
            LOTS.remove(drop);
            return;
        }
        PENDING.put(maid, new Pickup(new WeakReference<>(drop), lot, drop.getItem().copy(),
                AgentGoalDelivery.count(maid, lot.item()),
                level.getGameTime()));
    }

    static void after(MaidPickupEvent.ItemResultPost event) {
        var maid = event.getMaid();
        if (!(maid.level() instanceof ServerLevel level)) return;
        var pickup = PENDING.remove(maid);
        if (pickup == null || pickup.tick() != level.getGameTime()) return;
        var drop = pickup.entity().get();
        var lot = pickup.lot();
        if (drop == null || !LOTS.remove(drop, lot)) return;
        boolean removed = drop.isRemoved();
        if (!removed && (level.getEntity(drop.getUUID()) != drop
                || !ItemStack.isSameItemSameComponents(pickup.stack(), drop.getItem()))) return;
        int left = removed ? 0 : drop.getItem().getCount();
        int gain = AgentGoalDelivery.count(maid, lot.item()) - pickup.stock();
        var picked = event.getPickupItem();
        if (!AgentHuntPickupEvidence.provesPickup(lot.left(), left, gain, removed, picked.isEmpty(), picked.getCount(),
                picked.is(pickup.stack().getItem()))) return;
        if (left > 0) LOTS.put(drop, lot.withRemaining(left));
        var goal = AgentGoalService.goalFor(level.getServer(), lot.hunter());
        if (goal == null || goal.status().terminal() || !goal.id().equals(lot.goal())) return;
        if (lot.hunter().equals(maid.getUUID()) && "minecraft:bone".equals(lot.item())
                && AgentGoalService.requiresHuntedFertilizer(goal)
                && AgentGoalService.fertilizerStage(level, goal) == AgentHuntDemand.AXE_CRAFTED) {
            AgentGoalSavedData.get(level.getServer()).setFertilizerStage(goal, AgentHuntDemand.BONE_PICKED_UP);
        }
        var receipt = new JsonObject();
        receipt.addProperty("goal_id", lot.goal());
        receipt.addProperty("hunter_uuid", lot.hunter().toString());
        receipt.addProperty("animal_uuid", lot.animal().toString());
        receipt.addProperty("drop_uuid", drop.getUUID().toString());
        receipt.addProperty("item", lot.item());
        receipt.addProperty("initial", lot.left());
        receipt.addProperty("remaining", left);
        receipt.addProperty("inventory_gain", gain);
        receipt.addProperty("drop_removed", removed);
        receipt.addProperty("post_payload_empty", picked.isEmpty());
        var path = new com.google.gson.JsonArray();
        for (var step : lot.path()) {
            var row = new JsonObject();
            row.addProperty("recipe", step.recipe().toString());
            row.addProperty("output", step.output());
            row.addProperty("output_minimum", step.outputMinimum());
            row.addProperty("input", step.input());
            row.addProperty("input_minimum", step.inputMinimum());
            path.add(row);
        }
        receipt.add("recipe_path", path);
        GroupTeamDelegation.recordHuntPickup(level.getServer(), lot.goal(), lot.hunter(), maid, receipt);
    }

}
