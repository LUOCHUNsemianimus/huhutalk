package com.huhutalk.core.agent;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentFishingPityGameTest {
    @GameTest(template = "workflow_empty", batch = "team_book_fishing_persistence")
    public static void fishingPityPersistsBoundaryAndClearsOnOrderCancellation(GameTestHelper helper) {
        var registries = helper.getLevel().registryAccess();
        var data = new AgentGoalSavedData();
        String order = "team/47890882-221d-4e9a-a637-b6ea9e6f10c2/";
        for (int tick = 1; tick <= 35999; tick++) {
            data.recordFishingTick(order, tick);
            data.recordFishingTick(order, tick);
        }
        helper.assertTrue(data.fishingTicks(order) == 35999 && !data.fishingPityReady(order),
                "35999 unique observed ticks must leave the guarantee unavailable");
        data = AgentGoalSavedData.load(data.save(new CompoundTag(), registries), registries);
        data.recordFishingTick(order, 35999);
        helper.assertTrue(data.fishingTicks(order) == 35999 && !data.fishingPityReady(order),
                "A reloaded duplicate and unobserved time must not advance the order");
        data.recordFishingTick(order, 60000);
        helper.assertTrue(data.fishingTicks(order) == 36000 && data.fishingPityReady(order),
                "The next qualified tick across a pause must unlock the guarantee");
        helper.assertTrue(data.markFishingPityNotice(order) && !data.markFishingPityNotice(order),
                "An unavailable loot path must notify once and leave the guarantee pending");
        data = AgentGoalSavedData.load(data.save(new CompoundTag(), registries), registries);
        helper.assertTrue(data.fishingPityReady(order) && !data.markFishingPityNotice(order),
                "Persisted eligibility and notification must survive reload");
        UUID worker = UUID.randomUUID();
        UUID peer = UUID.randomUUID();
        UUID drop = UUID.randomUUID();
        data.holdFishingDrop(order, worker, drop);
        data = AgentGoalSavedData.load(data.save(new CompoundTag(), registries), registries);
        helper.assertTrue(drop.equals(data.pendingFishingDrop(order)) && !data.fishingPityReady(order)
                        && !data.permitsFishingStock(order, peer) && data.permitsFishingStock(order, worker),
                "A physical pending drop must survive reload and exclude concurrent or replacement workers");
        helper.assertTrue(!data.collectFishingDrop(order, UUID.randomUUID(), false)
                        && data.collectFishingDrop(order, drop, false) && data.fishingPityReady(order)
                        && !data.collectFishingDrop(order, drop, false),
                "Only one collection of the recorded component can advance the same grant");
        data.redeemFishingPity(order);
        data = AgentGoalSavedData.load(data.save(new CompoundTag(), registries), registries);
        data.recordFishingTick(order, 60001);
        helper.assertTrue(data.fishingTicks(order) == 36000 && !data.fishingPityReady(order),
                "A recorded redemption must survive reload and stay single-use");
        data.clearTeamReturnTrails(order);
        data = AgentGoalSavedData.load(data.save(new CompoundTag(), registries), registries);
        helper.assertTrue(data.fishingTicks(order) == 0 && !data.fishingPityReady(order),
                "Cancellation must remove the persisted timer and redemption");
        helper.succeed();
    }
}
