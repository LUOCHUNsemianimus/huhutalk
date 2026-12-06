package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentProductionWorksiteGameTest {
    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "woodland_supplies", timeoutTicks = 800)
    public static void findsSpruceBelowACrestAndWalksBackAcrossSnow(GameTestHelper helper) {
        var level = helper.getLevel();
        var root = new BlockPos(832392, 234, 832392);
        var camp = root.offset(5, 2, 3);
        level.setChunkForced(root.getX() >> 4, root.getZ() >> 4, true);
        for (int x = -1; x <= 6; x++) {
            int rise = x >= 4 ? 2 : x >= 2 ? 1 : 0;
            for (int z = -1; z <= 4; z++) {
                level.setBlockAndUpdate(root.offset(x, rise - 1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = rise; y < 7; y++) {
                    level.setBlockAndUpdate(root.offset(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        level.setBlockAndUpdate(root.below(), Blocks.DIRT.defaultBlockState());
        for (var log : List.of(root, root.above(), root.above(2), root.above(2).west())) {
            level.setBlockAndUpdate(log, Blocks.SPRUCE_LOG.defaultBlockState());
        }
        level.setBlockAndUpdate(root.above(3).west(), Blocks.SPRUCE_LEAVES.defaultBlockState());
        var snow = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4);
        level.setBlockAndUpdate(camp, snow);
        level.setBlockAndUpdate(camp.north(), Blocks.SHORT_GRASS.defaultBlockState());
        helper.assertTrue(AgentScoutObservation.isUsableStand(level, camp)
                        && AgentScoutObservation.isUsableStand(level, camp.north())
                        && !AgentScoutObservation.isUsableStand(level, camp.above(4)),
                "Snow and short grass have footing, unsupported air does not");

        var connection = ProbeOwner.connect(level, camp.east());
        var owner = connection.player();
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setHomeModeEnable(false);
        maid.setTask(TaskAutonomousWork.INSTANCE);
        maid.setPos(camp.getX() + .5, AgentScoutObservation.standHeight(level, camp), camp.getZ() + .5);
        var axe = new ItemStack(Items.WOODEN_AXE);
        axe.setDamageValue(axe.getMaxDamage() - 1);
        maid.getAvailableBackpackInv().insertItem(0, axe, false);
        helper.assertTrue(level.addFreshEntity(maid), "Worker must spawn");
        var goal = AgentGoal.begin(UUID.randomUUID().toString(), owner.getUUID(), UUID.randomUUID().toString(),
                maid.getUUID(), level.dimension(), "group mining", level.getGameTime(),
                AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement("minecraft:diamond", 1))),
                AgentGoalProgress.Baseline.of(Map.of()), new AgentGoal.Origin(level.dimension(), camp),
                AgentGoal.PerceptionMode.UNLIMITED);
        var order = new AgentMaterialRun.Order("minecraft:diamond", 1, null);
        var trip = new AgentMaterialRun[]{new AgentMaterialRun(goal, order, level, maid, true, true)};
        UUID expedition = UUID.fromString(goal.id());
        long[] reassigned = {-1};
        trip[0].production().shareTrunksInExpedition(expedition);
        helper.startSequence().thenIdle(5).thenExecute(() -> {
            helper.assertTrue(AgentScoutObservation.MaidFooting.isGroundedStand(level, maid), "Maid stands on the snow collision shape");
            helper.assertTrue(AgentToolUse.hit(level, maid, root, null) == null, "The root cannot be reached from camp");
        }).thenWaitUntil(() -> {
            tickWoodSupply(trip[0], maid, owner, goal);
            helper.assertTrue(level.getBlockState(root).isAir()
                            && AgentGoalDelivery.count(maid, "minecraft:spruce_log") == 1,
                    "Waiting for the first native harvest and pickup at " + maid.blockPosition()
                            + ": " + trip[0].production().receipt());
        }).thenExecute(() -> {
            helper.assertTrue(AgentGoalDelivery.count(maid, "minecraft:wooden_axe") == 0,
                    "The axe spent its last use harvesting the root");
            helper.assertTrue(level.getBlockState(root.above()).is(Blocks.SPRUCE_LOG),
                    "The confirmed tree must still have a suspended trunk when reassigning work");
            trip[0].close(maid, "test_reassign");
            trip[0] = new AgentMaterialRun(goal, order, level, maid, true, true);
            trip[0].production().shareTrunksInExpedition(expedition);
            reassigned[0] = level.getGameTime();
        }).thenWaitUntil(() -> {
            tickWoodSupply(trip[0], maid, owner, goal);
            helper.assertTrue(trip[0].production().expeditionSuppliesReady(maid),
                    "Waiting for gathered spruce to become table and sticks: " + trip[0].production().receipt());
        }).thenExecute(() -> {
            helper.assertTrue(!maid.blockPosition().equals(camp), "The maid must walk to the spruce within actual reach");
            helper.assertTrue(level.getBlockState(root).isAir() && level.getBlockState(root.above()).isAir(),
                    "Production must harvest the physical root and continue the same suspended spruce trunk");
            helper.assertTrue(level.getGameTime() - reassigned[0] >= 59
                            && AgentGoalDelivery.count(maid, "minecraft:wooden_axe") == 0,
                    "The second log requires native hand-breaking time and no replacement axe");
        }).thenWaitUntil(() -> {
            if (maid.blockPosition().equals(camp) && AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) return;
            if (!trip[0].walkStep(maid, camp, level.getGameTime())) throw new IllegalStateException("Native return path failed");
            helper.assertTrue(false, "Waiting for the maid to return across the slope to camp");
        }).thenExecute(() -> {
            helper.assertTrue(level.getBlockState(camp).equals(snow), "Return leaves the snow in place");
            trip[0].close(maid, "test_complete");
            maid.discard();
            connection.close();
            level.setChunkForced(root.getX() >> 4, root.getZ() >> 4, false);
        }).thenSucceed();
    }

    private static void tickWoodSupply(AgentMaterialRun trip, EntityMaid maid,
                                       net.minecraft.server.level.ServerPlayer owner, AgentGoal goal) {
        long now = maid.level().getGameTime();
        var production = trip.production();
        if (production.expeditionNavigationReady(trip, maid, goal, now, maid.onGround())) {
            String reason = production.prepareExpeditionSupplies(trip, maid, owner, goal, now);
            if (reason != null) throw new IllegalStateException(reason + "/" + production.receipt());
        }
    }

    @GameTest(template = "workflow_empty", batch = "production_worksite", timeoutTicks = 100)
    public static void craftsIronPickAtTheFootOfAReversibleStair(GameTestHelper helper) {
        var level = helper.getLevel();
        var stand = helper.absolutePos(new BlockPos(2, 5, 2));
        var landing = stand.east().above();
        for (var cell : BlockPos.betweenClosed(stand.offset(-1, -1, -1), stand.offset(2, 3, 1))) {
            level.setBlockAndUpdate(cell, Blocks.STONE.defaultBlockState());
        }
        var niche = stand.south();
        for (var cell : List.of(stand, stand.above(), stand.above(2), landing, landing.above(), niche)) {
            level.setBlockAndUpdate(cell, Blocks.AIR.defaultBlockState());
        }

        var connection = ProbeOwner.connectWithoutWorldJoin(level, landing);
        var owner = connection.player();
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setHomeModeEnable(false);
        maid.setTask(TaskAutonomousWork.INSTANCE);
        maid.setPos(Vec3.atBottomCenterOf(stand));
        var backpack = maid.getAvailableBackpackInv();
        helper.assertTrue(backpack.insertItem(0, new ItemStack(Items.IRON_INGOT, 3), false).isEmpty()
                        && backpack.insertItem(1, new ItemStack(Items.STICK, 2), false).isEmpty()
                        && backpack.insertItem(2, new ItemStack(Items.CRAFTING_TABLE), false).isEmpty(),
                "Stock must fit in the native backpack");
        helper.assertTrue(level.addFreshEntity(maid), "Worker must spawn");
        var goal = new AgentGoal(UUID.randomUUID().toString(), owner.getUUID(), UUID.randomUUID().toString(),
                maid.getUUID(), level.dimension(), "收集钻石", level.getGameTime(),
                AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement("minecraft:diamond", 1))),
                AgentGoalProgress.Baseline.of(Map.of()), List.of(), List.of(), AgentGoal.Status.ACTIVE, "", -1,
                null, null, new AgentGoal.Origin(level.dimension(), landing));
        var trip = new AgentMaterialRun(goal, new AgentMaterialRun.Order("minecraft:diamond", 1, null),
                level, maid, false, true);
        var production = trip.production();
        helper.startSequence().thenIdle(5).thenWaitUntil(() -> {
            if (AgentGoalDelivery.count(maid, "minecraft:iron_pickaxe") == 1) return;
            trip.rememberPassageStand(maid);
            String reason = production.tickDiamond(trip, maid, owner, goal, level.getGameTime());
            if (reason != null) throw new IllegalStateException(reason + "/" + production.receipt());
            helper.assertTrue(AgentGoalDelivery.count(maid, "minecraft:iron_pickaxe") == 1, "Waiting for native crafting");
        }).thenExecute(() -> {
            helper.assertTrue(maid.blockPosition().equals(stand) && production.table().equals(niche)
                            && level.getBlockState(niche).is(Blocks.CRAFTING_TABLE),
                    "The real table must fit in the one-block niche, beside the current working stand");
            helper.assertTrue(AgentGoalDelivery.count(maid, "minecraft:iron_ingot") == 0
                            && AgentGoalDelivery.count(maid, "minecraft:stick") == 0,
                    "The vanilla pick must consume three iron ingots and two sticks");
            helper.assertTrue(AgentProductionWorksite.exits(level, maid, owner).stream()
                            .anyMatch(path -> path.getTarget().equals(landing)),
                    "The native path out must still be reversible after placing the table");
        }).thenWaitUntil(() -> {
            if (maid.blockPosition().equals(landing)) return;
            if (!trip.walkStep(maid, landing, level.getGameTime())) throw new IllegalStateException("Native stair walk failed");
            helper.assertTrue(maid.blockPosition().equals(landing), "Waiting for native stair movement");
        }).thenExecute(() -> {
            trip.close(maid, "test_complete");
            maid.discard();
            connection.close();
        }).thenSucceed();
    }
}
