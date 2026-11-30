package com.huhutalk.core.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class AgentIronReturnStateTest {
    @Test
    public void savesTheMovingTargetAndOnlyTheRemainingWalkedStands() {
        BlockPos origin = new BlockPos(-3, 72, -19);
        BlockPos turn = origin.east().below();
        BlockPos furnace = turn.south().below();
        var trail = new ArrayList<BlockPos>();
        for (BlockPos feet : List.of(origin, turn, turn.east(), turn, furnace)) {
            AgentIronReturnState.recordStand(trail, feet);
        }
        assertEquals(List.of(origin, turn, furnace), trail);

        var trip = new AgentIronReturnState("iron-job", origin, trail, 4, new JsonObject(),
                AgentIronReturnState.Phase.RETURNING, "production_complete", true);
        var movingOwner = origin.west(3);
        var paused = trip.advance(2).retarget(movingOwner, "owner_unavailable");
        var restored = AgentIronReturnState.load(paused.save());
        assertEquals(paused, restored);
        assertEquals(List.of(origin, turn), restored.trail());
        assertTrue(restored.returning());
    }

    @Test
    public void onlyOneUnsentIngotCountsAndARecordedLossDoesNotRevive() {
        var trip = new AgentIronReturnState("iron-job", BlockPos.ZERO, List.of(), 2, new JsonObject(),
                AgentIronReturnState.Phase.RETURNING, "walking", true);
        assertEquals(1, trip.observation(8).get("unsent_in_backpack").getAsInt());
        assertEquals(0, trip.observation(2).get("unsent_in_backpack").getAsInt());
        var arrived = trip.finish(AgentIronReturnState.Phase.ARRIVED, "owner_reached");
        var depleted = AgentIronReturnState.load(arrived.loseGain().save());
        assertEquals(AgentIronReturnState.Phase.ARRIVED, depleted.phase());
        assertFalse(depleted.hasBackpackGain(8));
        assertEquals(AgentIronReturnState.Phase.INTERRUPTED, trip.loseGain().phase());
    }

    @Test
    public void earlyAttachmentRequiresTheMatchingSingleFurnacePickupReceipt() {
        var receipt = JsonParser.parseString("""
                {"goal_id":"iron-job","item":"minecraft:iron_ingot","requested":1,"production":{
                  "phase":"ingot_in_backpack","furnace":{"goal_id":"iron-job","item":"minecraft:iron_ingot",
                  "pickup":{"status":"collected","proven_items":1,"inventory_gain":1}}}}
                """).getAsJsonObject();
        var trip = new AgentIronReturnState("iron-job", BlockPos.ZERO, List.of(), 2, receipt,
                AgentIronReturnState.Phase.RETURNING, "walking", true);
        assertTrue(AgentGoalService.hasFirstIronReceipt(trip));
        receipt.getAsJsonObject("production").getAsJsonObject("furnace").addProperty("goal_id", "other-job");
        assertFalse(AgentGoalService.hasFirstIronReceipt(trip));
    }

    @Test
    public void recoveryUsesTheExactFurnaceFromTheSavedProductionReceipt() {
        var receipt = JsonParser.parseString("""
                {"goal_id":"iron-job","item":"minecraft:iron_ingot","requested":1,"production":{
                  "phase":"ingot_in_backpack","furnace":{"status":"smelted","goal_id":"iron-job","item":"minecraft:iron_ingot",
                  "furnace":{"x":8,"y":56,"z":39},"pickup":{"status":"collected","proven_items":1,"inventory_gain":1}}}}
                """).getAsJsonObject();
        var trip = new AgentIronReturnState("iron-job", new BlockPos(32, 70, 40), List.of(), 0, receipt,
                AgentIronReturnState.Phase.RETURNING, "egress_no_supported_route", true);
        assertEquals(new BlockPos(8, 56, 39), AgentIronReturnState.load(trip.save()).productionFurnace());

        var furnaceReceipt = receipt.getAsJsonObject("production").getAsJsonObject("furnace");
        furnaceReceipt.getAsJsonObject("furnace").addProperty("y", 56.5);
        assertNull(trip.productionFurnace());
        furnaceReceipt.getAsJsonObject("furnace").addProperty("y", 56);
        furnaceReceipt.addProperty("goal_id", "other-job");
        assertNull(trip.productionFurnace());
    }
}
