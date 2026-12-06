package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentMineFaceGameTest {
    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "mine_face_cut", timeoutTicks = 3000)
    public static void cutsThroughThirtyByTwentyTwoAndMinesWithOneUseLeft(GameTestHelper helper) {
        var level = helper.getLevel();
        var start = new BlockPos(832200, 118, 832200);
        var ore = start.offset(30, -22, 0);
        var forced = load(level, start.offset(-9, 0, -9), ore.offset(9, 0, 9));
        for (var cell : BlockPos.betweenClosed(start.offset(-5, -27, -7), start.offset(35, 7, 7))) {
            level.setBlockAndUpdate(cell, Blocks.ANDESITE.defaultBlockState());
        }
        var oldStair = List.of(start, start.north().above(), start.north(2).above(2),
                start.north(2).east().above(2), start.north(2).east(2).above(2),
                start.north().east(2).above(2), start.east(2).above(2));
        for (int i = 0; i < oldStair.size(); i++) {
            BlockPos stand = oldStair.get(i);
            level.setBlockAndUpdate(stand, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(stand.above(), Blocks.AIR.defaultBlockState());
            if (i + 1 < oldStair.size() && oldStair.get(i + 1).getY() > stand.getY()) {
                level.setBlockAndUpdate(stand.above(2), Blocks.AIR.defaultBlockState());
            }
        }
        level.setBlockAndUpdate(ore, Blocks.DEEPSLATE_DIAMOND_ORE.defaultBlockState());
        var connection = ProbeOwner.connectWithoutWorldJoin(level, start.west(6).above(8));
        var owner = connection.player();
        var maid = worker(level, owner, start);
        var iron = new ItemStack(Items.IRON_PICKAXE);
        iron.setDamageValue(iron.getMaxDamage() - 1);
        maid.setItemInHand(InteractionHand.MAIN_HAND, iron);
        var stone = new ItemStack(Items.STONE_PICKAXE);
        stone.setDamageValue(21);
        helper.assertTrue(maid.getAvailableBackpackInv().insertItem(0, stone, false).isEmpty(), "Stone pick fits");
        helper.assertTrue(level.addFreshEntity(maid), "Worker spawns at the old mine face");
        var goal = goal(level, owner, maid);
        var trip = trip(level, maid, goal);
        var production = trip.production();
        helper.startSequence().thenWaitUntil(() -> {
            long now = level.getGameTime();
            if (production.expeditionNavigationReady(trip, maid, goal, now,
                    AgentScoutObservation.MaidFooting.isGroundedStand(level, maid))) {
                String reason = production.tickDiamond(trip, maid, owner, goal, now);
                if (reason != null) throw new IllegalStateException(reason + "/" + production.receipt());
            }
            helper.assertTrue(ore.equals(production.minedDiamond()), "Waiting for the physically mined diamond: "
                    + maid.blockPosition() + " / " + production.receipt());
        }).thenExecute(() -> {
            helper.assertTrue(level.getBlockState(ore).isAir() && AgentGoalDelivery.count(maid, "minecraft:diamond") == 1,
                    "The real ore supplies one diamond to the worker");
            helper.assertTrue(AgentGoalDelivery.count(maid, "minecraft:iron_pickaxe") == 0,
                    "The iron pick spends its last use on the diamond");
            var backpack = maid.getAvailableBackpackInv();
            boolean usedStone = java.util.stream.IntStream.range(0, backpack.getSlots())
                    .mapToObj(backpack::getStackInSlot)
                    .anyMatch(stack -> stack.is(Items.STONE_PICKAXE) && stack.getDamageValue() > 21);
            helper.assertTrue(usedStone || maid.getMainHandItem().is(Items.STONE_PICKAXE)
                            && maid.getMainHandItem().getDamageValue() > 21,
                    "A real ordinary pick must have spent durability clearing the passage");
            helper.assertTrue(oldStair.stream().allMatch(stand -> level.getBlockState(stand.below()).is(Blocks.ANDESITE)),
                    "The original return treads remain solid");
            trip.close(maid, "test_complete");
            maid.discard();
            connection.close();
            forced.forEach(chunk -> level.setChunkForced(chunk.x, chunk.z, false));
        }).thenSucceed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "village_footing", timeoutTicks = 140)
    public static void threeStationaryVillageWorkersCanStartNativeWalking(GameTestHelper helper) {
        var level = helper.getLevel();
        var first = new BlockPos(-337, 63, 160);
        var starts = List.of(first, first.south().west(), first.south().west(2));
        var destinations = List.of(first.east(2), starts.get(1).south(2), starts.get(2).west(2));
        var forced = load(level, first.offset(-6, 0, -6), first.offset(6, 0, 6));
        for (var feet : BlockPos.betweenClosed(first.offset(-5, 0, -2), first.offset(4, 0, 4))) {
            level.setBlockAndUpdate(feet.below(), Blocks.GRASS_BLOCK.defaultBlockState());
            for (int y = 0; y < 3; y++) level.setBlockAndUpdate(feet.above(y), Blocks.AIR.defaultBlockState());
        }
        var connection = ProbeOwner.connectWithoutWorldJoin(level, first.north(2));
        var owner = connection.player();
        var maids = new ArrayList<EntityMaid>();
        var trips = new ArrayList<AgentMaterialRun>();
        for (int i = 0; i < starts.size(); i++) {
            var maid = worker(level, owner, starts.get(i));
            helper.assertTrue(!maid.onGround() && AgentScoutObservation.MaidFooting.isGroundedStand(level, maid),
                    "A motionless worker touching the grass is ready before its first entity tick");
            helper.assertTrue(level.addFreshEntity(maid), "Village worker spawns");
            var trip = trip(level, maid, goal(level, owner, maid));
            helper.assertTrue(trip.walkStep(maid, destinations.get(i), level.getGameTime()) && trip.routeActive(),
                    "The worker starts its native path from the supported stand");
            maids.add(maid);
            trips.add(trip);
        }
        var suspended = worker(level, owner, first.above());
        helper.assertTrue(!AgentScoutObservation.MaidFooting.isGroundedStand(level, suspended),
                "Stationary air does not count as support");
        helper.startSequence().thenWaitUntil(() -> {
            for (int i = 0; i < maids.size(); i++) {
                var maid = maids.get(i);
                helper.assertTrue(maid.blockPosition().equals(destinations.get(i)) && maid.onGround(),
                        "Waiting for real movement and vanilla landing at each destination");
            }
        }).thenExecute(() -> {
            for (int i = 0; i < maids.size(); i++) {
                trips.get(i).close(maids.get(i), "test_complete");
                maids.get(i).discard();
            }
            connection.close();
            forced.forEach(chunk -> level.setChunkForced(chunk.x, chunk.z, false));
        }).thenSucceed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty", batch = "village_return")
    public static void returnRouteKeepsVillageFootingBeforeDrop(GameTestHelper helper) {
        var level = helper.getLevel();
        var start = helper.absolutePos(new BlockPos(1, 4, 1));
        var pathBlock = start.east();
        var farmland = start.east(2);
        var snow = start.east(3);
        var drop = start.east(4).below(2);
        for (int x = 0; x <= 4; x++) {
            for (int y = -2; y <= 2; y++) {
                level.setBlockAndUpdate(start.offset(x, y, 0), Blocks.AIR.defaultBlockState());
            }
        }
        level.setBlockAndUpdate(start.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pathBlock.below(), Blocks.DIRT_PATH.defaultBlockState());
        level.setBlockAndUpdate(farmland.below(), Blocks.FARMLAND.defaultBlockState());
        level.setBlockAndUpdate(snow.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(snow, Blocks.SNOW.defaultBlockState());
        level.setBlockAndUpdate(drop.below(), Blocks.STONE.defaultBlockState());
        var maid = new EntityMaid(level);
        maid.setPos(Vec3.atBottomCenterOf(start));
        var nodes = List.of(start, pathBlock, farmland, snow, drop).stream()
                .map(pos -> new net.minecraft.world.level.pathfinder.Node(pos.getX(), pos.getY(), pos.getZ())).toList();
        var path = new net.minecraft.world.level.pathfinder.Path(nodes, drop, true);
        helper.assertTrue(AgentScoutRoutes.villageReturnLimit(level, maid, path) == 4,
                "The dry return prefix crosses path blocks, farmland and snow, then stops before the drop");
        level.setBlockAndUpdate(snow.above(), Blocks.STONE.defaultBlockState());
        helper.assertTrue(AgentScoutRoutes.villageReturnLimit(level, maid, path) == 3,
                "The same route stops earlier when the body loses headroom");
        helper.succeed();
    }

    private static List<ChunkPos> load(ServerLevel level, BlockPos min, BlockPos max) {
        var forced = new ArrayList<ChunkPos>();
        for (int x = min.getX() >> 4; x <= max.getX() >> 4; x++) {
            for (int z = min.getZ() >> 4; z <= max.getZ() >> 4; z++) {
                if (level.setChunkForced(x, z, true)) forced.add(new ChunkPos(x, z));
                level.getChunk(x, z);
            }
        }
        return forced;
    }

    private static EntityMaid worker(ServerLevel level, ServerPlayer owner, BlockPos feet) {
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setHomeModeEnable(false);
        maid.setTask(TaskAutonomousWork.INSTANCE);
        maid.setPos(Vec3.atBottomCenterOf(feet));
        return maid;
    }

    private static AgentGoal goal(ServerLevel level, ServerPlayer owner, EntityMaid maid) {
        return AgentGoal.begin(UUID.randomUUID().toString(), owner.getUUID(), UUID.randomUUID().toString(),
                maid.getUUID(), level.dimension(), "Mine a diamond", level.getGameTime(),
                AgentGoalProgress.Contract.verified(List.of(new AgentGoalProgress.Requirement("minecraft:diamond", 1))),
                AgentGoalProgress.Baseline.of(Map.of()), new AgentGoal.Origin(level.dimension(), maid.blockPosition()),
                AgentGoal.PerceptionMode.UNLIMITED);
    }

    private static AgentMaterialRun trip(ServerLevel level, EntityMaid maid, AgentGoal goal) {
        return new AgentMaterialRun(goal, new AgentMaterialRun.Order("minecraft:diamond", 1, null), level, maid, true, true);
    }
}
