package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.transfer.MaidTransferService;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.UUID;

import static com.huhutalk.core.agent.AgentGoalService.evaluateProgress;
import static com.huhutalk.core.agent.AgentGoalService.invalidReasonForTick;
import static com.huhutalk.core.agent.AgentGoalService.isTeamGoal;
import static com.huhutalk.core.agent.AgentGoalService.markCompleted;

/** Game-side cargo handling. Keep TLM hierarchy checks out of AgentGoalService verification. */
final class AgentTeamCargo {
    private AgentTeamCargo() {}

    static void recoverPending(ServerPlayer owner, EntityMaid maid, AgentGoal goal, String item) {
        if (hasTeamCargoIntent(owner.getServer(), goal)) {
            MaidTransferService.recoverTeamCargo(owner, maid, teamOrderId(goal.id()), goal.id(), item);
        }
    }

    static boolean returnReady(AgentGoal goal, EntityMaid maid) {
        if (!isTeamGoal(goal) || AgentLiveDelivery.isLiveGoal(goal)) return false;
        if (GroupTeamDelegation.isSupplyWorker(maid.level().getServer(), goal.id(), maid.getUUID())) return false;
        var requirement = goal.contract().requirements().getFirst();
        int stock = AgentGoalDelivery.countTeamCargo(maid, requirement);
        int delivered = goal.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
        try {
            var cargo = GroupTeamDelegation.cargoReceipt(maid.level().getServer(), goal.id(), maid.getUUID());
            if (cargo != null && cargo.debited()) {
                var owner = maid.level().getServer().getPlayerList().getPlayer(goal.ownerUuid());
                if (!GroupTeamDelegation.cargoReachedCamp(maid.level().getServer(), cargo) && owner != null
                        && owner.level() == maid.level() && (owner.distanceToSqr(maid) > 9
                        || !AgentGoalDelivery.handoffVisible(maid, owner))) return true;
                return stock >= requirement.count() - delivered - cargo.count()
                        && evaluateProgress(withTeamCargo(goal, cargo), maid).complete();
            }
        } catch (java.io.IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify team cargo for {}", goal.id(), failure);
            return false;
        }
        return stock >= requirement.count() - delivered && evaluateProgress(goal, maid).complete();
    }

    static boolean holdsOrderedFood(EntityMaid maid) {
        var server = maid.getServer();
        if (server == null) return false;
        var goal = AgentGoalService.teamCargoGoal(server, maid.getUUID());
        if (!isTeamGoal(goal) || goal.status().terminal() || !AgentAutonomousWork.ownsTask(maid, goal)
                || !AgentLocationSource.foodCargo(goal.contract())) return false;
        String item = goal.contract().requirements().getFirst().itemId();
        return AgentGoalDelivery.countTeamCargo(maid, item) > goal.baseline().counts().getOrDefault(item, 0);
    }

    private static boolean hasTeamCargoIntent(MinecraftServer server, AgentGoal goal) {
        try {
            var cargo = GroupTeamDelegation.cargoReceipt(server, goal.id(), goal.maidUuid());
            return cargo != null && !cargo.debited();
        } catch (java.io.IOException failure) {
            HuhuTalk.LOGGER.warn("Could not inspect team cargo for {}", goal.id(), failure);
            return false;
        }
    }

    private static AgentGoal withTeamCargo(AgentGoal goal, MaidTransferService.CargoReceipt cargo) {
        if (cargo == null) return goal;
        return goal.withDeliveries(List.of(new AgentGoalProgress.Delivery(cargo.id(), goal.id(), goal.ownerUuid(),
                goal.maidUuid(), cargo.item(), cargo.count(), true)));
    }

    static boolean deliver(MinecraftServer server, AgentGoalService.PerServer state, AgentGoal goal,
                                          EntityMaid maid, ServerPlayer owner, long now) {
        double distance = owner.distanceToSqr(maid.getX(), maid.getY(), maid.getZ());
        if (!maid.onGround() || maid.isInLiquid() || maid.level() != owner.level()
                || distance > 9 || !maid.hasLineOfSight(owner)) return false;
        MaidTransferService.CargoReceipt cargo;
        try {
            cargo = GroupTeamDelegation.cargoReceipt(server, goal.id(), maid.getUUID());
        } catch (java.io.IOException failure) {
            HuhuTalk.LOGGER.warn("Could not verify team handoff for {}", goal.id(), failure);
            return false;
        }
        if (cargo != null && !cargo.debited()) return true;
        if (cargo != null) GroupTeamDelegation.noteCargoReachedCamp(server, cargo);
        AgentGoalDelivery.observeTeamCargo(server, goal, maid);
        var requirement = goal.contract().requirements().getFirst();
        String item = requirement.itemId();
        int stockBefore = AgentGoalDelivery.countTeamCargo(maid, requirement);
        int ownerBefore = teamOwnerStock(owner, requirement);
        var delivery = AgentGoalDelivery.claimTeamCargo(maid, owner, goal, evaluateProgress(withTeamCargo(goal, cargo), maid));
        var updated = goal.withDeliveries(delivery.receipts());
        if (delivery.ok()) {
            var receipt = new com.google.gson.JsonObject();
            receipt.addProperty("goal_id", goal.id());
            receipt.addProperty("owner_uuid", owner.getUUID().toString());
            receipt.addProperty("item", item);
            receipt.addProperty("stock_before", stockBefore);
            receipt.addProperty("stock_after", AgentGoalDelivery.countTeamCargo(maid, requirement));
            receipt.addProperty("owner_before", ownerBefore);
            receipt.addProperty("owner_after", teamOwnerStock(owner, requirement));
            receipt.addProperty("transferred", delivery.totalCount());
            var evidenceIds = new com.google.gson.JsonArray();
            delivery.receipts().forEach(row -> evidenceIds.add(row.evidenceId()));
            receipt.add("evidence_ids", evidenceIds);
            receipt.addProperty("maid_feet", maid.blockPosition().asLong());
            receipt.addProperty("owner_feet", owner.blockPosition().asLong());
            receipt.addProperty("distance_squared", distance);
            GroupTeamDelegation.recordReceipt(server, goal.id(), maid.getUUID(), "delivery", receipt.toString());
            AgentGoalService.recordTeamDelivery(server, state, updated);
            AgentGoalDelivery.observeTeamCargo(server, goal, maid);
        }
        int physical = updated.deliveries().stream().mapToInt(AgentGoalProgress.Delivery::count).sum();
        int required = goal.contract().requirements().getFirst().count();
        if (physical + (cargo != null && cargo.claimed() ? cargo.count() : 0) >= required) {
            markCompleted(server, state, updated, evaluateProgress(withTeamCargo(updated, cargo), maid), maid, now);
            return true;
        }
        return delivery.ok() || cargo != null && physical + cargo.count() >= required;
    }

    private static int teamOwnerStock(ServerPlayer owner, AgentGoalProgress.Requirement requirement) {
        var inventory = owner.getInventory();
        int count = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (requirement.matches(stack)) count += stack.getCount();
        }
        return count;
    }

    static String activeItem(ServerPlayer owner, EntityMaid maid) {
        if (!owner.server.isSameThread() || !maid.isOwnedBy(owner)) return null;
        var goal = AgentGoalService.teamCargoGoal(owner.server, maid.getUUID());
        if (!isTeamGoal(goal) || AgentLiveDelivery.isLiveGoal(goal) || goal.status().terminal() || !goal.ownerUuid().equals(owner.getUUID())
                || !GroupTeamDelegation.hasAssignment(owner.server, goal.id(), maid.getUUID())
                || GroupTeamDelegation.isSupplyWorker(owner.server, goal.id(), maid.getUUID())) return null;
        return goal.contract().requirements().getFirst().itemId();
    }

    static MaidTransferService.IronReturnResult requestAttachment(
            ServerPlayer owner, EntityMaid maid, String stableId, String item, ArchiveTurnContext turn) {
        if (!item.equals(activeItem(owner, maid))) return MaidTransferService.IronReturnResult.UNAVAILABLE;
        var goal = AgentGoalService.teamCargoGoal(owner.server, maid.getUUID());
        if (invalidReasonForTick(goal, maid, owner.server, owner.server.overworld().getGameTime()) != null) {
            return MaidTransferService.IronReturnResult.UNAVAILABLE;
        }
        return MaidTransferService.sendTeamCargo(owner, maid, stableId, teamOrderId(goal.id()), goal.id(), item, turn);
    }

    private static UUID teamOrderId(String goal) {
        return UUID.fromString(goal.split("/", 3)[1]);
    }

}
