package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskFeedAnimal;
import com.github.tartaricacid.touhoulittlemaid.init.InitItems;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupRanchStockGameTest {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final String WHEAT = "minecraft:wheat";
    private static final String BREAD = "minecraft:bread";
    private static final String BUCKET = "minecraft:bucket";
    private static final Item UNRELATED_ASSET = Items.COPPER_INGOT;
    private static final TicketType<UUID> WORKSITE_TICKET =
            TicketType.create("huhutalk_group_ranch_gametest", UUID::compareTo);
    private static final int ENTITY_TICKING_DISTANCE = 2;
    private static final int OUTSIDE_RECRUIT_WAIT_TICKS = 300;
    // GameTest clears terrain around each tiny template as the next batch starts.
    private static final BlockPos ISOLATED_RANCH = new BlockPos(834_504, 234, 834_504);

    @GameTest(template = "workflow_empty", timeoutTicks = 120)
    public static void physicalReservationsSurviveOrderReload(GameTestHelper helper) throws IOException {
        var level = helper.getLevel();
        var server = level.getServer();
        var origin = helper.absolutePos(new BlockPos(3, 1, 3));
        holdWorksiteChunks(helper, origin, 3);
        for (var position : BlockPos.betweenClosed(origin.offset(-3, -1, -3), origin.offset(3, -1, 3))) {
            level.setBlockAndUpdate(position, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(position.above(), Blocks.AIR.defaultBlockState());
        }
        var left = origin.north(2);
        var right = left.east();
        var chest = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
        level.setBlock(left, chest.setValue(ChestBlock.TYPE, ChestType.LEFT), Block.UPDATE_CLIENTS);
        level.setBlock(right, chest.setValue(ChestBlock.TYPE, ChestType.RIGHT), Block.UPDATE_CLIENTS);
        if (!(level.getBlockEntity(right) instanceof ChestBlockEntity stock)) {
            helper.fail("The second chest half must exist");
            return;
        }

        var connection = ProbeOwner.connect(level, origin.south(2));
        var owner = connection.player();
        var first = spawn(helper, level, origin, owner.getUUID());
        var second = spawn(helper, level, origin.east(2), owner.getUUID());
        var standby = spawn(helper, level, origin.west(2), owner.getUUID());
        standby.setOrderedToSit(true);
        bind(first, 1, left);
        bind(first, 2, right);
        bind(second, 1, right);

        var policy = SpaceService.socialPolicy(server);
        var prior = policy.world();
        policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true))
                .withTeamRecruitment(false));
        try {
            exerciseReservations(helper, owner, first, second, standby, stock, policy);
        } finally {
            first.discard();
            second.discard();
            standby.discard();
            connection.close();
            policy.setWorld(prior);
        }
    }

    @GameTest(template = "workflow_empty", batch = "ranch_recruitment", timeoutTicks = 500)
    public static void outsideSupplierRequiresBothPermissionsAndReturnsToWork(GameTestHelper helper) throws IOException {
        runOrderScenarios(helper, false);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_order_comparisons", timeoutTicks = 2400)
    public static void ranchOrderComparisons(GameTestHelper helper) throws IOException {
        runOrderScenarios(helper, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_cargo_water", timeoutTicks = 600)
    public static void ranchMilkOrderReturnsAcrossStillWater(GameTestHelper helper) throws IOException {
        milkWaterTrial(helper, ISOLATED_RANCH, WaterStart.FAR_BANK);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_wet_start", timeoutTicks = 750)
    public static void ranchMilkWorkerStartsInWaterAndRecovers(GameTestHelper helper) throws IOException {
        milkWaterTrial(helper, ISOLATED_RANCH.east(16_384), WaterStart.BASIN);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_falling_current", timeoutTicks = 600)
    public static void ranchWorkerReportsBlockedFallingCurrent(GameTestHelper helper) throws IOException {
        milkWaterTrial(helper, ISOLATED_RANCH.east(32_768), WaterStart.FALLING_CURRENT);
    }

    private enum WaterStart { FAR_BANK, BASIN, FALLING_CURRENT }

    private static void milkWaterTrial(GameTestHelper helper, BlockPos origin, WaterStart start) throws IOException {
        var level = helper.getLevel();
        holdWorksiteChunks(helper, origin.east(5), 12);
        for (int x = -3; x <= 14; x++) {
            for (int z = -3; z <= 3; z++) {
                var feet = origin.offset(x, 0, z);
                boolean wall = z == -3 || z == 3 || x == -3 || x == 14;
                boolean basin = !wall && x >= 3 && x <= 7;
                level.setBlockAndUpdate(feet.below(2), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(feet.below(),
                        (basin ? Blocks.WATER : Blocks.STONE).defaultBlockState());
                for (int y = 0; y <= 3; y++) {
                    level.setBlockAndUpdate(feet.above(y), (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState());
                }
            }
        }
        if (start == WaterStart.FALLING_CURRENT) {
            // Feed both sides of the basin from raised channels. Every route to dry ground
            // crosses falling water, and the side walls prevent walking around the channels.
            for (int x : new int[]{3, 7}) for (int z = -2; z <= 2; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, 2, z), Blocks.WATER.defaultBlockState());
                for (int y = -1; y <= 1; y++) {
                    level.setBlockAndUpdate(origin.offset(x, y, z),
                            Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 8));
                }
                for (int dx : new int[]{-1, 1}) {
                    level.setBlockAndUpdate(origin.offset(x + dx, 2, z), Blocks.GLASS.defaultBlockState());
                }
            }
        }
        var connection = ProbeOwner.connect(level, origin);
        var owner = connection.player();
        var initialFeet = start == WaterStart.FAR_BANK ? origin.east(10) : origin.east(5).below();
        var maid = spawn(helper, level, initialFeet, owner.getUUID());
        maid.setOrderedToSit(true);
        if (start == WaterStart.FAR_BANK) maid.setNoAi(true);
        var firstStandby = spawn(helper, level, origin.north(2), owner.getUUID());
        var secondStandby = spawn(helper, level, origin.south(2), owner.getUUID());
        var participants = List.of(maid, firstStandby, secondStandby);
        firstStandby.setOrderedToSit(true);
        secondStandby.setOrderedToSit(true);
        var cowFeet = origin.east(11);
        var cow = spawnCow(helper, cowFeet, true);
        seedStock(maid, Items.BUCKET);
        var policy = SpaceService.socialPolicy(level.getServer());
        var prior = policy.world();
        var groupId = new UUID[1];
        helper.testInfo.addListener(new GameTestListener() {
            private void cleanup() {
                participants.forEach(EntityMaid::discard);
                cow.discard();
                connection.close();
                try {
                    policy.setWorld(prior);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }

            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) {
                try {
                    LOGGER.info("Ranch water {} failure: {} worker={} cow={} order={}", start,
                            test.getError().getMessage(), ranchEntityState(level, maid), ranchEntityState(level, cow),
                            groupId[0] == null ? "pending commission group" : ranchOrderState(owner, groupId[0]));
                } finally {
                    cleanup();
                }
            }
        });
        policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true))
                .withTeamRecruitment(false).withFriendlyResources(false));
        String milk = "minecraft:milk_bucket";
        var sequence = helper.startSequence().thenWaitUntil(() -> {
            commissionReady(helper, owner, participants);
            helper.assertTrue(ranchAdultReady(level, cow, cowFeet), "Waiting for the adult cow on supported far bank");
            helper.assertTrue(ranchEntityTicking(level, maid) && (start == WaterStart.FAR_BANK
                            ? dryBank(level, maid, origin.east(8), origin.east(13))
                            : maid.isInWater() && Math.abs(maid.getBlockX() - initialFeet.getX()) <= 1),
                    "Waiting for worker at prepared start: " + ranchEntityState(level, maid));
            if (start == WaterStart.FALLING_CURRENT) {
                for (int x : new int[]{3, 7}) {
                    var current = origin.offset(x, 0, -2);
                    var fluid = level.getFluidState(current);
                    helper.assertTrue(fluid.hasProperty(FlowingFluid.FALLING) && fluid.getValue(FlowingFluid.FALLING)
                                    && fluid.getFlow(level, current).y < -.5,
                            "Waiting for a strong vanilla falling current at " + current + " state=" + fluid
                                    + " flow=" + fluid.getFlow(level, current));
                }
                helper.assertTrue(level.getFluidState(origin).isEmpty() && level.getFluidState(cowFeet).isEmpty(),
                        "Both banks must remain dry around the prepared current");
            }
        }).thenExecute(() -> {
            groupId[0] = createReadyCommissionGroup(helper, owner, policy, participants);
            beginRound(helper, owner, groupId[0], "milk_across_water", milk, participants);
            if (start == WaterStart.FAR_BANK) maid.setNoAi(false);
            maid.setOrderedToSit(false);
        });
        if (start == WaterStart.FALLING_CURRENT) {
            sequence.thenWaitUntil(() -> {
                var status = requireRanchOrder(helper, owner, groupId[0]);
                helper.assertTrue(status.audit().stream().anyMatch(row -> maid.getUUID().equals(row.maid())
                                && "intent/footing_blocked".equals(row.request())
                                && row.detail().startsWith("team_no_safe_shore")),
                        "The team must report rejected shore recovery from the falling current");
                helper.assertTrue(maid.isInWater() && maidStock(maid, Items.BUCKET) == 1
                                && level.getFluidState(origin).isEmpty() && level.getFluidState(cowFeet).isEmpty()
                                && owner.getInventory().countItem(Items.MILK_BUCKET) == 0 && status.delivered().isEmpty(),
                        "The blocked worker must retain the bucket and issue no delivery");
            }).thenExecute(() -> sendRanchOrder(helper, owner, groupId[0], "取消")).thenSucceed();
            return;
        }
        if (start == WaterStart.BASIN) {
            sequence.thenWaitUntil(() -> helper.assertTrue(maid.onGround() && !maid.isInWater()
                            && ranchSupportingBlock(level, maid).isPresent(),
                    "Waiting for physical dry footing after the wet start: " + ranchEntityState(level, maid)));
            sequence.thenWaitUntil(() -> {
                var status = requireRanchOrder(helper, owner, groupId[0]);
                helper.assertTrue(status.audit().stream().anyMatch(row -> maid.getUUID().equals(row.maid())
                                && "intent/shore_result".equals(row.request()) && row.detail().startsWith("arrived:")),
                        "Waiting for the executor shore receipt: " + ranchOrderState(owner, groupId[0]));
            });
        }
        sequence.thenWaitUntil(() -> helper.assertTrue(maid.isInWater() && maidStock(maid, Items.MILK_BUCKET) == 1,
                        "The worker must enter the basin carrying the actual milk bucket"))
                .thenWaitUntil(() -> completed(helper, owner, groupId[0], "milk_across_water", milk))
                .thenExecute(() -> {
                    var status = GroupTeamDelegation.teamStatus(owner, groupId[0]);
                    helper.assertTrue(status.audit().stream().anyMatch(row -> maid.getUUID().equals(row.maid())
                                    && "native_receipt".equals(row.phase()) && row.detail() != null
                                    && row.detail().contains("\"status\":\"milked\"")
                                    && row.detail().contains(cow.getUUID().toString())
                                    && row.detail().contains("\"empty_buckets_used\":1")),
                            "The native milk receipt must identify the original cow and consumed empty bucket");
                    helper.assertTrue(cow.isAlive() && maid.onGround() && !maid.isInWater()
                                    && maid.getBlockX() < origin.getX() + 3
                                    && maidStock(maid, Items.MILK_BUCKET) == 0
                                    && owner.getInventory().countItem(Items.MILK_BUCKET) == 1,
                            "The worker must reach the near bank and put the actual bucket in the owner's inventory");
                })
                .thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_live_delivery", timeoutTicks = 1200)
    public static void ranchGroupOrderWalksTwoLiveCowsToOwner(GameTestHelper helper) throws IOException {
        var level = helper.getLevel();
        var origin = ISOLATED_RANCH.east(49_152);
        holdWorksiteChunks(helper, origin.east(5), 12);
        for (int x = -3; x <= 13; x++) for (int z = -4; z <= 4; z++) {
            var feet = origin.offset(x, 0, z);
            boolean wall = x == -3 || x == 13 || Math.abs(z) == 4;
            level.setBlockAndUpdate(feet.below(), Blocks.STONE.defaultBlockState());
            for (int y = 0; y <= 2; y++) {
                level.setBlockAndUpdate(feet.above(y), (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState());
            }
        }
        var connection = ProbeOwner.connect(level, origin);
        var owner = connection.player();
        var maid = spawn(helper, level, origin.east(7), owner.getUUID());
        maid.setOrderedToSit(true);
        maid.setNoAi(true);
        var firstStandby = spawn(helper, level, origin.north(3), owner.getUUID());
        var secondStandby = spawn(helper, level, origin.south(3), owner.getUUID());
        firstStandby.setOrderedToSit(true);
        secondStandby.setOrderedToSit(true);
        var participants = List.of(maid, firstStandby, secondStandby);
        var firstFeet = origin.east(8).north();
        var secondFeet = origin.east(10).south();
        var first = spawnCow(helper, firstFeet, true);
        var second = spawnCow(helper, secondFeet, true);
        var animals = List.of(first, second);
        var expected = Set.of(first.getUUID(), second.getUUID());
        var observed = new HashMap<UUID, Boolean>();
        var policy = SpaceService.socialPolicy(level.getServer());
        var prior = policy.world();
        var groupId = new UUID[1];
        var lastSend = new Response[1];
        helper.testInfo.addListener(new GameTestListener() {
            private void cleanup() {
                participants.forEach(EntityMaid::discard);
                animals.forEach(Cow::discard);
                connection.close();
                try {
                    policy.setWorld(prior);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }

            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) {
                try {
                    LOGGER.info("Live ranch order failure: {} maid={} animals={} send={} order={}", test.getError().getMessage(),
                            ranchEntityState(level, maid), animals.stream().map(cow -> ranchEntityState(level, cow)).toList(),
                            lastSend[0] == null ? "pending" : lastSend[0].status(),
                            groupId[0] == null ? "pending commission group" : ranchOrderState(owner, groupId[0]));
                } finally {
                    cleanup();
                }
            }
        });
        policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true))
                .withTeamRecruitment(false).withFriendlyResources(false));
        var firstOrder = new UUID[1];
        String species = "minecraft:cow";
        helper.startSequence().thenWaitUntil(() -> {
                    helper.assertTrue(ranchEntityTicking(level, maid) && dryBank(level, maid, origin.east(6), origin.east(9))
                                    && maid.getTask() == TaskManager.getIdleTask() && maid.isOrderedToSit()
                                    && maid.getOwner() == owner && owner.isAlive() && owner.mayBuild()
                                    && owner.blockPosition().equals(origin) && ranchSupportingBlock(level, owner).isPresent()
                                    && participants.stream().allMatch(participant -> participant.getOwner() == owner
                                        && participant.getTask() == TaskManager.getIdleTask()
                                        && participant.isOrderedToSit())
                                    && ranchAdultReady(level, first, firstFeet) && ranchAdultReady(level, second, secondFeet),
                            "Waiting for the owner, standby crew and both original cows on the prepared site");
                })
                .thenWaitUntil(() -> commissionReady(helper, owner, participants))
                .thenExecute(() -> {
                    groupId[0] = createReadyCommissionGroup(helper, owner, policy, participants);
                    helper.assertTrue(maid.distanceToSqr(owner) > 16
                                    && animals.stream().allMatch(cow -> cow.distanceToSqr(owner) > 16),
                            "The maid and both cows must start outside the handoff radius");
                    lastSend[0] = sendRanchOrder(helper, owner, groupId[0], "带回两头活牛");
                }).thenWaitUntil(() -> {
                    var status = requireRanchOrder(helper, owner, groupId[0]);
                    helper.assertTrue(status.live() && status.requested().getOrDefault(species, 0) == 2,
                            "Natural Chinese group text must create a typed order for two live cows");
                    firstOrder[0] = status.order();
                }).thenExecute(() -> {
                    animals.forEach(cow -> cow.setNoAi(false));
                    maid.setNoAi(false);
                    maid.setOrderedToSit(false);
                }).thenWaitUntil(() -> {
                    var status = requireRanchOrder(helper, owner, groupId[0]);
                    helper.assertTrue(expected.containsAll(status.deliveredAnimals())
                                    && status.deliveredAnimals().size() == status.delivered().getOrDefault(species, 0),
                            "The receipt must count only distinct original UUIDs");
                    for (var cow : animals) {
                        if (status.deliveredAnimals().contains(cow.getUUID())) {
                            observed.computeIfAbsent(cow.getUUID(), id ->
                                    ranchEntityTicking(level, cow) && cow.onGround() && !cow.isInLiquid()
                                            && cow.distanceToSqr(owner) <= 16 && cow.getLeashData() == null
                                            && maid.onGround() && !maid.isInLiquid() && maid.distanceToSqr(owner) <= 16);
                        }
                    }
                    helper.assertTrue("completed".equals(status.terminal()) && observed.keySet().equals(expected),
                            "Waiting for both physical live handoffs: " + ranchOrderState(owner, groupId[0]));
                }).thenWaitUntil(() -> helper.assertTrue(maid.getTask() == TaskManager.getIdleTask(),
                        "Completion must restore the original maid task on a subsequent entity tick"))
                .thenExecute(() -> {
                    helper.assertTrue(observed.values().stream().allMatch(Boolean::booleanValue),
                            "The maid and original cow must be on dry ground at the owner when each receipt appears");
                    var ledger = GroupTeamLedger.get(level.getServer());
                    var reopened = GroupTeamLedger.load(ledger.save(new CompoundTag(), level.registryAccess()), level.registryAccess());
                    var saved = reopened.order(groupId[0]);
                    helper.assertTrue(saved != null && saved.liveReceipts.equals(expected)
                                    && expected.stream().noneMatch(id -> reopened.availableAnimal(saved, id)),
                            "The saved ledger must preserve both receipts and reject repeated UUIDs");
                    lastSend[0] = sendRanchOrder(helper, owner, groupId[0], "带回1头活体 minecraft:cow");
                }).thenWaitUntil(() -> {
                    var secondOrder = requireRanchOrder(helper, owner, groupId[0]);
                    helper.assertTrue(secondOrder.live() && !firstOrder[0].equals(secondOrder.order())
                                    && secondOrder.requested().getOrDefault(species, 0) == 1,
                            "The registry ID and Arabic quantity must create a new typed order");
                }).thenIdle(60).thenExecute(() -> {
                    var status = requireRanchOrder(helper, owner, groupId[0]);
                    helper.assertTrue(status.audit().stream().anyMatch(row -> "live_worker".equals(row.phase()))
                                    && status.deliveredAnimals().isEmpty() && status.delivered().isEmpty(),
                            "A new dispatched order must not count either already delivered cow again");
                    helper.assertTrue(owner.getInventory().items.stream().allMatch(ItemStack::isEmpty)
                                    && maid.getMainHandItem().isEmpty() && maid.getOffhandItem().isEmpty()
                                    && IntStream.range(0, maid.getAvailableBackpackInv().getSlots())
                                    .allMatch(slot -> maid.getAvailableBackpackInv().getStackInSlot(slot).isEmpty()),
                            "Live orders must leave both inventories free of fabricated items");
                    lastSend[0] = sendRanchOrder(helper, owner, groupId[0], "取消");
                }).thenWaitUntil(() -> {
                    var status = requireRanchOrder(helper, owner, groupId[0]);
                    helper.assertTrue(animals.stream().allMatch(cow -> cow.isAlive() && level.getEntity(cow.getUUID()) == cow)
                                    && "cancelled".equals(status.terminal())
                                    && maid.getTask() == TaskManager.getIdleTask(),
                            "Cancellation must preserve both animals and restore the maid task");
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_physical_enclosure", timeoutTicks = 6400)
    public static void spruceRanchConstructionGuidesTwoAdultsBeforeClosing(GameTestHelper helper) throws IOException {
        var level = helper.getLevel();
        var server = level.getServer();
        var center = ISOLATED_RANCH.east(65_536);
        var gate = center.south(2);
        var fences = new ArrayList<BlockPos>();
        var worksiteChunks = holdWorksiteChunks(helper, center, 7);
        for (int x = -7; x <= 7; x++) {
            for (int z = -7; z <= 7; z++) {
                var pos = center.offset(x, 0, z);
                boolean square = Math.abs(x) <= 2 && Math.abs(z) <= 2;
                boolean lane = Math.abs(x) <= 1 && z >= 3 && z <= 5;
                boolean workshop = Math.abs(x) <= 1 && (z == -3 || z == -4);
                level.setBlockAndUpdate(pos.below(), (square || lane || workshop ? Blocks.STONE : Blocks.AIR).defaultBlockState());
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(pos.above(), Blocks.AIR.defaultBlockState());
                if (square && (Math.abs(x) == 2 || Math.abs(z) == 2) && !pos.equals(gate)) fences.add(pos);
            }
        }
        level.setBlockAndUpdate(center.north(4), Blocks.CRAFTING_TABLE.defaultBlockState());
        var connection = ProbeOwner.connect(level, center.north(3));
        var owner = connection.player();
        var builder = spawn(helper, level, center, owner.getUUID());
        var left = spawn(helper, level, center.north(3).west(), owner.getUUID());
        var right = spawn(helper, level, center.north(3).east(), owner.getUUID());
        var participants = List.of(builder, left, right);
        left.setOrderedToSit(true);
        right.setOrderedToSit(true);
        var bag = builder.getAvailableBackpackInv();
        bag.setStackInSlot(0, new ItemStack(Items.SPRUCE_PLANKS, 22));
        bag.setStackInSlot(1, new ItemStack(Items.STICK, 14));
        bag.setStackInSlot(2, new ItemStack(Items.WHEAT, 2));
        var first = spawnCow(helper, gate.south(), true);
        var second = spawnCow(helper, gate.south(2), true);
        var policy = SpaceService.socialPolicy(server);
        var prior = policy.world();
        var group = new UUID[1];
        helper.testInfo.addListener(new GameTestListener() {
            private void cleanup() {
                participants.forEach(EntityMaid::discard);
                first.discard();
                second.discard();
                connection.close();
                try {
                    policy.setWorld(prior);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }

            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) {
                try {
                    LOGGER.info("Ranch construction failure: {}. Worksite chunks={} builder={} adults={} blocks={} inventory={} order={}",
                            test.getError().getMessage(),
                            worksiteChunks.stream().map(chunk -> chunk + "=" + level.isPositionEntityTicking(
                                    new BlockPos(chunk.getMinBlockX(), center.getY(), chunk.getMinBlockZ()))).toList(),
                            ranchEntityState(level, builder),
                            List.of(ranchEntityState(level, first), ranchEntityState(level, second)),
                            Stream.concat(fences.stream(), Stream.of(gate, center.north(4)))
                                    .map(pos -> pos.toShortString() + "=" + level.getBlockState(pos)).toList(),
                            inventory(owner, List.of(builder)),
                            group[0] == null ? "pending commission group" : ranchOrderState(owner, group[0]));
                } finally {
                    cleanup();
                }
            }
        });
        policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true)).withTeamRecruitment(false));
        LOGGER.info("Ranch construction initial inventory {} entrance={} adults={} at {} and {} at {}",
                inventory(owner, participants), gate, first.getUUID(), first.blockPosition(), second.getUUID(), second.blockPosition());
        helper.startSequence().thenWaitUntil(() -> {
            helper.assertTrue(worksiteChunks.stream().allMatch(chunk -> level.isPositionEntityTicking(
                            new BlockPos(chunk.getMinBlockX(), center.getY(), chunk.getMinBlockZ())))
                            && ranchEntityTicking(level, builder) && builder.onGround()
                            && ranchAdultReady(level, first, gate.south())
                            && ranchAdultReady(level, second, gate.south(2)),
                    "Waiting for the builder and both adults to tick and stand on the prepared worksite");
        }).thenWaitUntil(() -> commissionReady(helper, owner, participants)).thenExecute(() -> {
            group[0] = createReadyCommissionGroup(helper, owner, policy, participants);
            beginRound(helper, owner, group[0], "spruce_enclosure", "minecraft:beef", 8, participants);
        }).thenWaitUntil(() -> {
            helper.assertTrue(fences.stream().allMatch(pos -> level.getBlockState(pos).is(Blocks.SPRUCE_FENCE)),
                    "Waiting for 15 recipe-built spruce fences");
            helper.assertTrue(level.isEmptyBlock(gate), "The gate must still be open while both adults are outside");
        }).thenExecute(() -> {
            logRound(owner, participants, "spruce_fences_placed", GroupTeamDelegation.teamStatus(owner, group[0]));
            first.setNoAi(false);
            second.setNoAi(false);
        }).thenWaitUntil(() -> {
            var status = requireRanchOrder(helper, owner, group[0]);
            helper.assertTrue(status.audit().stream().anyMatch(row -> "intent/ranch_field".equals(row.request())
                            && "closed_visible count=2".equals(row.detail())),
                    "Waiting for the post-closure world census gate=" + level.getBlockState(gate)
                            + " adult_max_z=" + first.getBoundingBox().maxZ + "," + second.getBoundingBox().maxZ
                            + " gate_z=" + gate.getZ() + " order=" + ranchOrderState(owner, group[0]));
        }).thenExecute(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, group[0]);
            logRound(owner, participants, "spruce_gate_closed", status);
            var entrance = level.getBlockState(gate);
            helper.assertTrue(entrance.is(Blocks.SPRUCE_FENCE_GATE) && !entrance.getValue(FenceGateBlock.OPEN),
                    "The final world state must have a closed spruce gate");
            for (var adult : List.of(first, second)) {
                helper.assertTrue(adult.isAlive() && adult.blockPosition().getY() == center.getY()
                                && Math.abs(adult.blockPosition().getX() - center.getX()) < 2
                                && Math.abs(adult.blockPosition().getZ() - center.getZ()) < 2
                                && adult.getBoundingBox().maxZ <= gate.getZ(),
                        "Both original adults must have physically entered the completed pen");
                helper.assertTrue(status.audit().stream().anyMatch(row ->
                                ("intent/ranch_guide/" + adult.getUUID()).equals(row.request())),
                        "The native guide path must be issued for adult " + adult.getUUID());
            }
            helper.assertTrue(maidStock(builder, Items.SPRUCE_PLANKS) == 0 && maidStock(builder, Items.STICK) == 0,
                    "Vanilla spruce recipes must consume the supplied 22 planks and 14 sticks");
        }).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, group[0]);
            for (var adult : List.of(first, second)) {
                helper.assertTrue(status.audit().stream().anyMatch(row -> "intent/ranch_feed".equals(row.request())
                                && row.detail().contains("\"consumed\":1") && row.detail().contains(adult.getUUID().toString())),
                        "Waiting for a native feed receipt for parent " + adult.getUUID());
            }
            var young = level.getEntitiesOfClass(Cow.class, new AABB(center).inflate(2, 1, 2), Cow::isBaby);
            helper.assertTrue(!young.isEmpty() && maidStock(builder, Items.WHEAT) == 0,
                    "The two supplied wheat must feed both original adults and produce a real calf");
            LOGGER.info("Ranch breeding adults={} calf={} tick={}", List.of(first.getUUID(), second.getUUID()),
                    young.stream().map(calf -> calf.getUUID() + " at " + calf.blockPosition() + " age=" + calf.getAge()).toList(),
                    level.getGameTime());
            logRound(owner, participants, "spruce_calf_born", status);
        }).thenSucceed();
    }

    private static boolean ranchEntityTicking(ServerLevel level, Entity entity) {
        return entity.isAlive() && entity.tickCount > 0 && level.getEntity(entity.getUUID()) == entity
                && level.isPositionEntityTicking(entity.blockPosition());
    }

    private static boolean ranchAdultReady(ServerLevel level, Cow adult, BlockPos lanePos) {
        return ranchEntityTicking(level, adult) && !adult.isBaby() && adult.blockPosition().equals(lanePos)
                && level.noBlockCollision(adult, adult.getBoundingBox())
                && ranchSupportingBlock(level, adult).filter(lanePos.below()::equals).isPresent();
    }

    private static Optional<BlockPos> ranchSupportingBlock(ServerLevel level, Entity entity) {
        // NoAI skips the movement that updates onGround. Probe the feet as vanilla does when recording support.
        var box = entity.getBoundingBox();
        var feet = new AABB(box.minX, box.minY - 1.0E-6, box.minZ, box.maxX, box.minY, box.maxZ);
        return level.findSupportingBlock(entity, feet);
    }

    private static boolean dryBank(ServerLevel level, Entity entity, BlockPos first, BlockPos last) {
        var feet = entity.blockPosition();
        return feet.getY() == first.getY() && feet.getX() >= first.getX() && feet.getX() <= last.getX()
                && Math.abs(feet.getZ() - first.getZ()) <= 2 && !entity.isInLiquid()
                && ranchSupportingBlock(level, entity).isPresent();
    }

    private static GroupTeamDelegation.TeamStatus requireRanchOrder(GameTestHelper helper, ServerPlayer owner, UUID group) {
        var status = GroupTeamDelegation.teamStatus(owner, group);
        helper.assertTrue(status != null, "Waiting for a saved ranch order group=" + group
                + " owner=" + owner.blockPosition().toShortString());
        return status;
    }

    private static String ranchEntityState(ServerLevel level, Entity entity) {
        return entity.getUUID() + " pos=" + entity.position() + " alive=" + entity.isAlive()
                + " ticks=" + entity.tickCount + " ticking=" + ranchEntityTicking(level, entity)
                + " onGround=" + entity.onGround() + " blockBelow=" + level.getBlockState(entity.blockPosition().below())
                + " support=" + ranchSupportingBlock(level, entity).map(pos -> pos.toShortString() + "=" + level.getBlockState(pos))
                + " bodyClear=" + level.noBlockCollision(entity, entity.getBoundingBox());
    }

    private static String ranchOrderState(ServerPlayer owner, UUID group) {
        var status = GroupTeamDelegation.teamStatus(owner, group);
        if (status == null) return "no order";
        var audit = status.audit();
        var recent = audit.subList(Math.max(0, audit.size() - 8), audit.size()).stream().map(row -> {
            var detail = row.detail();
            return row.tick() + " " + row.maid() + " " + row.phase() + " " + row.request() + " "
                    + (detail != null && detail.length() > 240 ? detail.substring(0, 240) + "…" : detail);
        }).toList();
        return status.order() + " terminal=" + status.terminal() + " calls=" + status.modelCalls() + "/" + status.modelLimit()
                + " requested=" + status.requested() + " assignments=" + status.assignments()
                + " delivered=" + status.delivered() + " recent=" + recent;
    }

    private static void runOrderScenarios(GameTestHelper helper, boolean compare) throws IOException {
        var level = helper.getLevel();
        var origin = helper.absolutePos(new BlockPos(3, 1, 3));
        holdWorksiteChunks(helper, origin, 4);
        for (var position : BlockPos.betweenClosed(origin.offset(-4, -1, -4), origin.offset(4, -1, 4))) {
            level.setBlockAndUpdate(position, Blocks.STONE.defaultBlockState());
            // Keep native idle movement within the four-round fixture between assignments.
            boolean perimeter = Math.abs(position.getX() - origin.getX()) == 4
                    || Math.abs(position.getZ() - origin.getZ()) == 4;
            level.setBlockAndUpdate(position.above(), (perimeter ? Blocks.OAK_FENCE : Blocks.AIR).defaultBlockState());
            level.setBlockAndUpdate(position.above(2), Blocks.AIR.defaultBlockState());
        }
        var connection = ProbeOwner.connect(level, origin.south(2));
        var owner = connection.player();
        var server = level.getServer();
        var collector = spawn(helper, level, origin, owner.getUUID());
        var firstStandby = spawn(helper, level, origin.west(3), owner.getUUID());
        var secondStandby = spawn(helper, level, origin.east(3), owner.getUUID());
        firstStandby.setOrderedToSit(true);
        secondStandby.setOrderedToSit(true);
        var supplier = spawn(helper, level, origin.west(2), owner.getUUID());
        var feedTask = new TaskFeedAnimal();
        supplier.setTask(feedTask);
        var bag = supplier.getAvailableBackpackInv();
        bag.setStackInSlot(0, new ItemStack(Items.BUCKET));
        bag.setStackInSlot(1, new ItemStack(UNRELATED_ASSET));
        var cow = helper.spawn(EntityType.COW, new BlockPos(3, 1, 2));
        cow.setNoAi(true);
        int[] applesEaten = {0};
        Consumer<LivingEntityUseItemEvent.Finish> trackApple = event -> {
            if (event.getEntity() == supplier && event.getItem().is(Items.APPLE)
                    && event.getResultStack().isEmpty()) {
                applesEaten[0]++;
                LOGGER.info("Ranch supplier {} finished eating an apple at tick {}", supplier.getUUID(), level.getGameTime());
            }
        };
        NeoForge.EVENT_BUS.addListener(LivingEntityUseItemEvent.Finish.class, trackApple);

        var policy = SpaceService.socialPolicy(server);
        var prior = policy.world();
        var randomTicks = level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING);
        int priorRandomTicks = randomTicks.get();
        helper.testInfo.addListener(new GameTestListener() {
            private void cleanup() {
                NeoForge.EVENT_BUS.unregister(trackApple);
                List.of(collector, firstStandby, secondStandby, supplier).forEach(EntityMaid::discard);
                cow.discard();
                connection.close();
                if (compare) randomTicks.set(priorRandomTicks, server);
                try {
                    policy.setWorld(prior);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }

            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        });
        var settings = prior.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true)).withTeamRecruitment(false);
        policy.setWorld(settings);
        authorize(policy, owner, supplier, true);
        UUID groupId = createCommissionGroup(helper, owner, policy, List.of(collector, firstStandby, secondStandby));
        var sequence = helper.startSequence().thenWaitUntil(() ->
                helper.assertTrue(collector.onGround() && collector.tickCount > 0 && cow.tickCount > 0,
                        "Waiting for the collector and cow to tick in the world"));
        if (compare) {
            var participants = List.of(collector, firstStandby, secondStandby, supplier);
            var cells = List.of(origin.east().north(), origin.east(2).north(),
                    origin.east().north(2), origin.east(2).north(2));
            var water = origin.east(3).north().below();
            int wheatBefore = owner.getInventory().countItem(Items.WHEAT);
            int milkBefore = owner.getInventory().countItem(Items.MILK_BUCKET);
            var boneMealBefore = new int[1];
            var standbyTask = firstStandby.getTask().getUid();
            sequence.thenExecute(() -> {
                randomTicks.set(1, server);
                level.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
                sowWheat(level, cells, 5);
                beginRound(helper, owner, groupId, "natural_growth", "minecraft:wheat", participants);
            }).thenWaitUntil(() -> {
                var status = GroupTeamDelegation.teamStatus(owner, groupId);
                helper.assertTrue(status != null && status.audit().stream()
                                .anyMatch(row -> "intent/farm_wait/minecraft:wheat".equals(row.request())),
                        "The worker must observe and wait for immature wheat. Receipt=" + status);
            }).thenExecute(() -> randomTicks.set(512, server)).thenWaitUntil(() -> {
                completed(helper, owner, groupId, "natural_growth", "minecraft:wheat");
            }).thenExecute(() -> {
                var status = GroupTeamDelegation.teamStatus(owner, groupId);
                logRound(owner, participants, "natural_growth", status);
                helper.assertTrue(owner.getInventory().countItem(Items.WHEAT) - wheatBefore == 1
                                && status.audit().stream().noneMatch(row -> row.detail() != null
                                        && row.detail().contains("\"bone_meal_used\"")),
                        "Random ticks must grow the wheat and provide exactly one owner delivery without fertilizer");
                randomTicks.set(0, server);
                sowWheat(level, cells, 6);
                boneMealBefore[0] = maidStock(collector, Items.BONE_MEAL);
                seedStock(collector, Items.BONE);
                beginRound(helper, owner, groupId, "self_fertilization", "minecraft:wheat", participants);
            }).thenWaitUntil(() -> {
                completed(helper, owner, groupId, "self_fertilization", "minecraft:wheat");
            }).thenExecute(() -> {
                var status = GroupTeamDelegation.teamStatus(owner, groupId);
                logRound(owner, participants, "self_fertilization", status);
                helper.assertTrue(status.audit().stream().anyMatch(row -> collector.getUUID().equals(row.maid())
                                && row.detail() != null && row.detail().contains("\"recipe\":\"minecraft:bone_meal\"")),
                        "The collector must craft fertilizer from her own bone");
                long applications = status.audit().stream().filter(row -> collector.getUUID().equals(row.maid())
                                && row.detail() != null && row.detail().contains("\"bone_meal_used\":1")).count();
                helper.assertTrue(applications > 0,
                        "The collector must actually use fertilizer on the planted crop");
                helper.assertTrue(owner.getInventory().countItem(Items.WHEAT) - wheatBefore == 2
                                && maidStock(collector, Items.BONE) == 0
                                && maidStock(collector, Items.BONE_MEAL) - boneMealBefore[0] == 3 - applications,
                        "One bone must become three bone meal, less actual uses, and yield one owner delivery");
                seedStock(firstStandby, Items.BUCKET);
                beginRound(helper, owner, groupId, "roster_supply", "minecraft:milk_bucket", participants);
            }).thenWaitUntil(() -> {
                var order = GroupTeamLedger.get(server).order(groupId);
                helper.assertTrue(order.work.containsKey(collector.getUUID()), "Waiting for the collector to claim the milk order");
            }).thenExecute(() -> {
                // Keep the original collector as the milk worker and release the stocked teammate from the fixture's sit order.
                firstStandby.setOrderedToSit(false);
                LOGGER.info("Ranch roster supplier available for native bucket acquisition {}", inventory(owner, participants));
            }).thenWaitUntil(() -> {
                completed(helper, owner, groupId, "roster_supply", "minecraft:milk_bucket");
            }).thenExecute(() -> {
                var status = GroupTeamDelegation.teamStatus(owner, groupId);
                logRound(owner, participants, "roster_supply", status);
                helper.assertTrue(status.audit().stream().anyMatch(row -> "material_handoff".equals(row.phase())
                                && ("minecraft:bucket x1 from " + firstStandby.getUUID()).equals(row.detail())),
                        "The bucket must come from a member of the original roster");
                helper.assertTrue(status.audit().stream().noneMatch(row -> "intent/production".equals(row.request())
                                || "minecraft:crafting_table x1".equals(row.detail())),
                        "The reserved empty bucket must avoid the iron and crafting table route");
                helper.assertTrue(maidStock(firstStandby, Items.BUCKET) == 0
                                && owner.getInventory().countItem(Items.MILK_BUCKET) - milkBefore == 1,
                        "The roster member must lose exactly one bucket and the owner must receive one milk");
                helper.assertTrue(firstStandby.getTask().getUid().equals(standbyTask)
                                && !GroupTeamLedger.get(server).order(groupId).work.containsKey(firstStandby.getUUID()),
                        "The roster supplier must be available for native work after handing off its stock");
                firstStandby.setOrderedToSit(true);
            });
        }
        beginOutsideRound(helper, sequence, owner, groupId, collector, firstStandby, secondStandby, supplier,
                policy, settings, applesEaten);
    }

    private static List<ChunkPos> holdWorksiteChunks(GameTestHelper helper, BlockPos center, int radius) {
        var chunkSource = helper.getLevel().getChunkSource();
        var fixtureKey = UUID.randomUUID();
        var chunks = new ArrayList<ChunkPos>();
        // The runner can start the next batch before it calls fixture listeners.
        helper.testInfo.addListener(new GameTestListener() {
            private void release() {
                for (var chunk : chunks) {
                    chunkSource.removeRegionTicket(WORKSITE_TICKET, chunk, ENTITY_TICKING_DISTANCE, fixtureKey);
                }
            }

            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { release(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) { release(); }
        });
        for (int x = (center.getX() - radius) >> 4; x <= (center.getX() + radius) >> 4; x++) {
            for (int z = (center.getZ() - radius) >> 4; z <= (center.getZ() + radius) >> 4; z++) {
                var chunk = new ChunkPos(x, z);
                chunkSource.addRegionTicket(WORKSITE_TICKET, chunk, ENTITY_TICKING_DISTANCE, fixtureKey);
                chunks.add(chunk);
            }
        }
        return chunks;
    }

    private static void sowWheat(ServerLevel level, List<BlockPos> cells, int age) {
        for (var crop : cells) {
            level.setBlockAndUpdate(crop.below(), Blocks.FARMLAND.defaultBlockState().setValue(FarmBlock.MOISTURE, 7));
            level.setBlockAndUpdate(crop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, age));
        }
    }

    private static void seedStock(EntityMaid maid, Item item) {
        var bag = maid.getAvailableBackpackInv();
        if (!net.neoforged.neoforge.items.ItemHandlerHelper.insertItemStacked(bag, new ItemStack(item), false).isEmpty()) {
            throw new IllegalStateException("Unable to set up ranch comparison stock for " + maid.getUUID());
        }
    }

    private static void beginRound(GameTestHelper helper, ServerPlayer owner, UUID group, String round,
                                   String item, List<EntityMaid> participants) {
        beginRound(helper, owner, group, round, item, 1, participants);
    }

    private static void beginRound(GameTestHelper helper, ServerPlayer owner, UUID group, String round,
                                   String item, int quantity, List<EntityMaid> participants) {
        LOGGER.info("Ranch round {} initial inventory {}", round, inventory(owner, participants));
        var previous = GroupTeamDelegation.teamStatus(owner, group);
        try {
            sendOrder(helper, owner, group, "bring " + item + " x" + quantity);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        var current = GroupTeamDelegation.teamStatus(owner, group);
        helper.assertTrue(current != null && (previous == null || !current.order().equals(previous.order()))
                        && current.terminal().isEmpty() && current.requested().getOrDefault(item, 0) == quantity,
                "The normal group command must create a fresh order for " + round);
    }

    private static void completed(GameTestHelper helper, ServerPlayer owner, UUID group, String round, String item) {
        var status = GroupTeamDelegation.teamStatus(owner, group);
        helper.assertTrue(status != null && "completed".equals(status.terminal())
                        && status.delivered().getOrDefault(item, 0) == 1,
                "Waiting for " + round + " delivery and return. Receipt=" + status);
    }

    private static void logRound(ServerPlayer owner, List<EntityMaid> participants, String round,
                                 GroupTeamDelegation.TeamStatus status) {
        LOGGER.info("Ranch round {} final inventory {} receipt={}", round, inventory(owner, participants), status);
    }

    private static void beginOutsideRound(GameTestHelper helper, net.minecraft.gametest.framework.GameTestSequence sequence,
                                          ServerPlayer owner, UUID groupId, EntityMaid collector, EntityMaid firstStandby,
                                          EntityMaid secondStandby, EntityMaid supplier, SocialPolicyStore policy,
                                          SocialPolicyStore.WorldPolicy settings, int[] applesEaten) {
        var server = owner.getServer();
        var participants = List.of(collector, firstStandby, secondStandby, supplier);
        var initialMilk = new int[1];
        var initialBuckets = new int[1];
        var ownerApples = new int[1];
        var startingTask = supplier.getTask().getUid();
        var outsideWorker = worker(supplier);
        sequence.thenExecute(() -> {
            initialMilk[0] = owner.getInventory().countItem(Items.MILK_BUCKET);
            initialBuckets[0] = maidStock(supplier, Items.BUCKET);
            helper.assertTrue(owner.getInventory().add(new ItemStack(Items.APPLE)), "Seed one owner-owned apple");
            ownerApples[0] = owner.getInventory().countItem(Items.APPLE);
            seedStock(supplier, Items.APPLE);
            helper.assertTrue(initialBuckets[0] == 1 && maidStock(supplier, UNRELATED_ASSET) == 1,
                    "The supplier must start the round with one bucket and one unrelated copper ingot");
            settleRanchSupplier(supplier);
        }).thenWaitUntil(() -> {
            commissionReady(helper, owner, participants);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), outsideWorker.stableId().toString());
            var stock = AgentGoalService.teamMaterialSlots(owner, supplier.getUUID(), null, BUCKET, 0, true);
            helper.assertTrue(!policy.world().teamRecruitment() && policy.activityPermissions(scope).pauseWork()
                            && supplier.onGround() && supplier.getNavigation().isDone()
                            && stock.entrySet().stream().anyMatch(entry -> entry.getKey().backpack() != null
                                    && entry.getValue() == 1),
                    "Waiting for the standing outside supplier's real bucket and initial policy to be visible");
        }).thenExecute(() -> {
            beginRound(helper, owner, groupId, "outside_supply", "minecraft:milk_bucket", participants);
            var order = GroupTeamLedger.get(server).order(groupId);
            helper.assertTrue(order != null && order.terminal.isEmpty() && !order.roster.contains(outsideWorker),
                    "The bucket holder must be outside the active team");
        }).thenWaitUntil(() -> {
            var order = GroupTeamLedger.get(server).order(groupId);
            if (!order.work.containsKey(collector.getUUID()) || !collector.onGround() || !supplier.onGround()
                    || collector.tickCount == 0 || supplier.tickCount == 0) {
                helper.fail("Waiting for the real milk assignment and entity ticks. " + inventory(owner, participants));
            }
        }).thenExecute(() -> {
            var order = GroupTeamLedger.get(server).order(groupId);
            var assignment = order.work.get(collector.getUUID());
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), outsideWorker.stableId().toString());
            if (policy.world().teamRecruitment() || !policy.activityPermissions(scope).pauseWork()
                    || !GroupTeamDelegation.permits(server, assignment.goal(), collector.getUUID())
                    || !AgentGoalService.teamMaterialAllowed(server, collector.getUUID(), assignment.goal(), BUCKET)
                    || maidStock(collector, Items.BUCKET) != 0) {
                helper.fail("Expected a live milk assignment missing a bucket, with only world recruitment disabled. "
                        + outsideSupplyState(owner, order, collector, outsideWorker, participants));
            }
            assertOutsideSupplyDenied(helper, owner, order, collector, supplier, outsideWorker, initialBuckets[0],
                    participants, "A permitted outsider must remain at work while world recruitment is off");
            try {
                authorize(policy, owner, supplier, false);
                policy.setWorld(settings.withTeamRecruitment(true));
                helper.assertTrue(policy.world().teamRecruitment() && !policy.activityPermissions(scope).pauseWork(),
                        "Expected world recruitment on and the supplier's pause-work permission off");
                assertOutsideSupplyDenied(helper, owner, order, collector, supplier, outsideWorker, initialBuckets[0],
                        participants, "World recruitment must respect the supplier's pause-work permission");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenExecuteAfter(1, () -> {
            settleRanchSupplier(supplier);
            try {
                authorize(policy, owner, supplier, true);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            var order = GroupTeamLedger.get(server).order(groupId);
            LOGGER.info("Ranch outside supplier authorized {}",
                    outsideSupplyState(owner, order, collector, outsideWorker, participants));
            helper.runAfterDelay(OUTSIDE_RECRUIT_WAIT_TICKS, () -> {
                if (!outsideSupplyStarted(order, collector.getUUID(), supplier.getUUID())) {
                    helper.fail("The authorized milk order did not recruit its stocked outsider within "
                            + OUTSIDE_RECRUIT_WAIT_TICKS + " ticks. "
                            + outsideSupplyState(owner, order, collector, outsideWorker, participants));
                }
            });
        }).thenWaitUntil(() -> {
            var order = GroupTeamLedger.get(server).order(groupId);
            helper.assertTrue(outsideSupplyStarted(order, collector.getUUID(), supplier.getUUID()),
                    "Waiting for the order to recruit its authorized outside bucket holder");
        }).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, groupId);
            if (!status.terminal().equals("completed")) {
                var order = GroupTeamLedger.get(server).order(groupId);
                helper.fail("Waiting for milk delivery and return. " + outsideSupplyState(owner, order, collector,
                        outsideWorker, participants));
            }
        }).thenExecute(() -> {
            var order = GroupTeamLedger.get(server).order(groupId);
            var status = GroupTeamDelegation.teamStatus(owner, groupId);
            int milk = owner.getInventory().countItem(Items.MILK_BUCKET) - initialMilk[0];
            int buckets = maidStock(supplier, Items.BUCKET) - initialBuckets[0];
            int supplierApples = maidStock(supplier, Items.APPLE);
            boolean released = !order.work.containsKey(supplier.getUUID());
            boolean resumed = supplier.getTask().getUid().equals(startingTask);
            LOGGER.info("Ranch order {} final inventory {}", order.id, inventory(owner, participants));
            LOGGER.info("Ranch order {} net owner milk={} supplier buckets={} apples retained={} eaten={} released={} resumed={} receipt={}",
                    order.id, milk, buckets, supplierApples, applesEaten[0], released, resumed, status);
            helper.assertTrue(status.audit().stream().anyMatch(row -> row.phase().equals("recruited")
                            && supplier.getUUID().equals(row.maid()) && row.detail().equals("stock_supply minecraft:bucket")),
                    "The outside bucket holder must join through a supply assignment");
            var handoffs = status.audit().stream().filter(row -> row.phase().equals("material_handoff")).toList();
            helper.assertTrue(handoffs.size() == 1 && collector.getUUID().equals(handoffs.getFirst().maid())
                            && handoffs.getFirst().detail().equals("minecraft:bucket x1 from " + supplier.getUUID()),
                    "The only task handoff must move one bucket from the outside worker to the collector");
            helper.assertTrue(milk == 1, "The owner must receive exactly one milk bucket, net=" + milk);
            helper.assertTrue(buckets == -1, "The supplier must lose exactly one empty bucket, net=" + buckets);
            helper.assertTrue(maidStock(supplier, UNRELATED_ASSET) == 1
                            && owner.getInventory().countItem(UNRELATED_ASSET) == 0
                            && participants.stream().filter(maid -> maid != supplier)
                                    .allMatch(maid -> maidStock(maid, UNRELATED_ASSET) == 0),
                    "The unrelated copper ingot must remain with the supplier");
            helper.assertTrue(supplierApples + applesEaten[0] == 1
                            && owner.getInventory().countItem(Items.APPLE) == ownerApples[0]
                            && participants.stream().filter(maid -> maid != supplier)
                                    .allMatch(maid -> maidStock(maid, Items.APPLE) == 0),
                    "Account for the supplier apple through inventory or native consumption and preserve the owner's apple");
            helper.assertTrue(released, "The supplier must be released from the assignment");
            helper.assertTrue(resumed, "The supplier must resume native feeding work");
        }).thenSucceed();
    }

    private static void settleRanchSupplier(EntityMaid supplier) {
        supplier.getNavigation().stop();
        supplier.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
    }

    private static void assertOutsideSupplyDenied(GameTestHelper helper, ServerPlayer owner, GroupTeamLedger.Order order,
                                                  EntityMaid collector, EntityMaid supplier, GroupTeamLedger.Worker outsideWorker,
                                                  int initialBuckets, List<EntityMaid> participants, String message) {
        var assignment = order.work.get(collector.getUUID());
        boolean reserved = GroupTeamDelegation.reserveStockedMaterial(owner.getServer(), assignment.goal(),
                collector.getUUID(), BUCKET, 1);
        if (reserved || order.work.containsKey(supplier.getUUID())
                || outsideSupplyStarted(order, collector.getUUID(), supplier.getUUID())
                || maidStock(supplier, Items.BUCKET) != initialBuckets) {
            helper.fail(message + ". " + outsideSupplyState(owner, order, collector, outsideWorker, participants));
        }
    }

    private static boolean outsideSupplyStarted(GroupTeamLedger.Order order, UUID collector, UUID supplier) {
        var assignment = order.work.get(supplier);
        return assignment != null && collector.equals(assignment.recipient()) && BUCKET.equals(assignment.item())
                || order.audit.stream().anyMatch(row -> "material_handoff".equals(row.phase())
                        && collector.equals(row.maid()) && (BUCKET + " x1 from " + supplier).equals(row.detail()));
    }

    private static String outsideSupplyState(ServerPlayer owner, GroupTeamLedger.Order order, EntityMaid collector,
                                             GroupTeamLedger.Worker supplier, List<EntityMaid> participants) {
        String candidate;
        try {
            candidate = GroupTeamDelegation.stockRecruitmentDiagnostic(owner, order, supplier, BUCKET);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        var server = owner.getServer();
        var recipient = order.work.get(collector.getUUID());
        return "order=" + order.id + " terminal=" + order.terminal
                + " demand=" + order.remaining("minecraft:milk_bucket") + " assignments=" + order.work
                + " recipientPermitted=" + (recipient != null && GroupTeamDelegation.permits(server, recipient.goal(), collector.getUUID()))
                + " awaitingBucket=" + (recipient != null && GroupTeamDelegation.awaitingMaterial(server,
                        recipient.goal(), collector.getUUID(), BUCKET))
                + " requests=" + order.reservations + " attempts=" + order.attempts + " candidate=" + candidate
                + " modelCalls=" + order.modelCalls + " recent=" + order.audit.stream()
                        .skip(Math.max(0, order.audit.size() - 10)).toList()
                + " inventory=" + inventory(owner, participants);
    }

    private static int maidStock(EntityMaid maid, Item item) {
        var bag = maid.getAvailableBackpackInv();
        int count = IntStream.range(0, bag.getSlots()).mapToObj(bag::getStackInSlot)
                .filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
        for (var hand : net.minecraft.world.InteractionHand.values()) {
            var stack = maid.getItemInHand(hand);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static String inventory(ServerPlayer owner, List<EntityMaid> maids) {
        var inventory = owner.getInventory();
        var ownerSlots = IntStream.range(0, inventory.getContainerSize())
                .filter(slot -> !inventory.getItem(slot).isEmpty())
                .mapToObj(slot -> slot + "=" + stack(inventory.getItem(slot))).toList();
        var maidSlots = maids.stream().map(maid -> {
            var bag = maid.getAvailableBackpackInv();
            var slots = IntStream.range(0, bag.getSlots()).filter(slot -> !bag.getStackInSlot(slot).isEmpty())
                    .mapToObj(slot -> slot + "=" + stack(bag.getStackInSlot(slot))).toList();
            return maid.getUUID() + " pos=" + maid.position() + " task=" + maid.getTask().getUid()
                    + " sitting=" + maid.isOrderedToSit() + " bag=" + slots
                    + " main=" + stack(maid.getMainHandItem()) + " off=" + stack(maid.getOffhandItem());
        }).toList();
        return "owner=" + owner.getUUID() + " pos=" + owner.position() + " slots=" + ownerSlots + " maids=" + maidSlots;
    }

    private static String stack(ItemStack stack) {
        return stack.isEmpty() ? "empty" : BuiltInRegistries.ITEM.getKey(stack.getItem()) + " x" + stack.getCount();
    }

    private static void exerciseReservations(GameTestHelper helper, ServerPlayer owner, EntityMaid first,
                                             EntityMaid second, EntityMaid standby, ChestBlockEntity stock,
                                             SocialPolicyStore policy) throws IOException {
        var level = helper.getLevel();
        var server = level.getServer();
        UUID groupId = createCommissionGroup(helper, owner, policy, List.of(first, second, standby));
        sendOrder(helper, owner, groupId, "bring minecraft:bread x2");
        var group = GroupChatService.store(server).group(groupId);
        var ledger = GroupTeamLedger.get(server);
        var order = ledger.order(groupId);
        var authority = new GroupTeamDelegation.Authority(group,
                GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false), policy);
        helper.assertTrue(order != null, "The real group player command must initialize the order");
        String firstGoal = "team/" + order.id + "/first";
        String secondGoal = "team/" + order.id + "/second";
        startStockWorker(helper, owner, authority, order, first, firstGoal);
        startStockWorker(helper, owner, authority, order, second, secondGoal);
        stock.setItem(0, new ItemStack(Items.WHEAT));
        helper.assertTrue(GroupTeamDelegation.reserveStockedMaterial(server, firstGoal, first.getUUID(), WHEAT, 1)
                        && !GroupTeamDelegation.reserveStockedMaterial(server, secondGoal, second.getUUID(), WHEAT, 1),
                "Both halves and all bindings must contend for the same last physical wheat");
        var reservation = order.reservations.get(first.getUUID());
        helper.assertTrue(reservation.stock().size() == 1 && reservation.handedOver() == 0,
                "Reservation must hold one slot and credit zero transfers");
        helper.assertTrue(owner.getInventory().add(stock.removeItem(0, 1)), "The owner takes the reserved stack");

        long now = server.overworld().getGameTime();
        GroupTeamDelegation.handoffMaterials(server, ledger, order, authority, owner, now);
        var after = order.reservations.get(first.getUUID());
        helper.assertTrue(after.stock().isEmpty() && after.handedOver() == 0 && wheat(first) == 0 && wheat(second) == 0,
                "The owner taking the stock must invalidate the claim without materializing wheat");
        stock.setItem(0, new ItemStack(Items.WHEAT));
        helper.assertTrue(GroupTeamDelegation.reserveStockedMaterial(server, firstGoal, first.getUUID(), WHEAT, 1),
                "The request may reserve replenished stock");
        GroupTeamDelegation.handoffMaterials(server, ledger, order, authority, owner, now);
        helper.assertTrue(wheat(first) == 1 && stock.getItem(0).isEmpty()
                        && order.reservations.get(first.getUUID()).handedOver() == 1,
                "The team tick must debit the live chest and credit the real backpack exactly once");
        var reopened = GroupTeamLedger.load(ledger.save(new CompoundTag(), level.registryAccess()),
                level.registryAccess()).order(group.id());
        helper.assertTrue(reopened.reservations.get(first.getUUID()).remaining() == 0
                        && reopened.reservations.get(first.getUUID()).stock().isEmpty(),
                "A reopened order must retain the completed handoff with no pending slots");
        ledger.put(reopened);
        removeWheat(first);
        stock.setItem(0, new ItemStack(Items.WHEAT));
        GroupTeamDelegation.handoffMaterials(server, ledger, reopened, authority, owner, now);
        helper.assertTrue(wheat(first) == 0 && stock.getItem(0).getCount() == 1
                        && reopened.reservations.get(first.getUUID()).handedOver() == 1,
                "Resuming a settled request must leave the replenished wheat in the chest");
        sendOrder(helper, owner, groupId, "cancel");
        helper.succeed();
    }

    private static void startStockWorker(GameTestHelper helper, ServerPlayer owner,
                                         GroupTeamDelegation.Authority authority, GroupTeamLedger.Order order,
                                         EntityMaid maid, String goal) {
        var server = owner.getServer();
        var worker = worker(maid);
        var member = authority.group().member(Actor.maid(worker.stableId()));
        String label = "Worker " + maid.getUUID() + " ";
        helper.assertTrue(server.getPlayerList().getPlayer(owner.getUUID()) == owner && maid.isOwnedBy(owner),
                label + "requires the authenticated owner in the maid's level");
        helper.assertTrue(member != null && owner.getUUID().equals(member.owner()) && order.roster.contains(worker),
                label + "must be admitted to the formal roster, admissions=" + order.audit);
        helper.assertTrue(PhoneHelper.hasPhone(maid) && MaidGroupChatMembers.find(server, member) == maid,
                label + "must resolve the equipped phone and bound stable ID");
        helper.assertTrue(authority.denial(member) == null, label + "denial=" + authority.denial(member));
        helper.assertTrue(AgentGoalService.canStartTeamWorker(owner, maid), label + "cannot yield task or navigation");
        helper.assertTrue(order.startingStock.containsKey(maid.getUUID())
                        && AgentGoalService.teamStartingStock(maid, "team/" + order.id + "/") != null,
                label + "is missing a valid starting inventory");
        order.work.put(maid.getUUID(), new GroupTeamLedger.Assignment(worker, BREAD, 1, goal, 0, null));
        helper.assertTrue(GroupTeamDelegation.permits(server, goal, maid.getUUID()), label + "assignment not authorized");
        helper.assertTrue(AgentGoalService.beginTeamWorker(owner, maid, worker.stableId(), goal, order.started, BREAD, 1),
                label + "failed beginTeamWorker after passing the individual admission checks");
    }

    private static void commissionReady(GameTestHelper helper, ServerPlayer owner, List<EntityMaid> maids) {
        helper.assertTrue(maids.stream().allMatch(maid -> ranchEntityTicking(owner.serverLevel(), maid)),
                "Waiting for the commission crew to enter the entity tick list");
        GroupChatGameTestAccess.requireCommissionContacts(helper, owner,
                maids.stream().map(maid -> Actor.maid(worker(maid).stableId())).toList());
    }

    private static UUID createReadyCommissionGroup(GameTestHelper helper, ServerPlayer owner, SocialPolicyStore policy,
                                                   List<EntityMaid> maids) {
        try {
            return createCommissionGroup(helper, owner, policy, maids);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static UUID createCommissionGroup(GameTestHelper helper, ServerPlayer owner, SocialPolicyStore policy,
                                              List<EntityMaid> maids) throws IOException {
        for (var maid : maids) authorize(policy, owner, maid, true);
        var members = maids.stream().map(maid -> Actor.maid(worker(maid).stableId())).toList();
        var created = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.CREATE,
                null, 0, "Ranch Stock", members));
        helper.assertTrue(created.status() == Status.OK && created.groups().size() == 1,
                "The group settings service must accept the authenticated contacts");
        UUID id = created.groups().getFirst().id();
        var previous = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.SCHEDULING,
                id, 0, "", List.of())).scheduling();
        helper.assertTrue(previous != null, "The group must have player scheduling settings");
        var next = new Scheduling(previous.opening(), Math.max(1, previous.playerRounds()), previous.autonomousRounds());
        var updated = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.UPDATE_SCHEDULING,
                id, 0, "", List.of(), previous, next));
        helper.assertTrue(updated.status() == Status.OK && next.equals(updated.scheduling()),
                "The group must allow player commissions");
        return id;
    }

    private static void authorize(SocialPolicyStore policy, ServerPlayer owner, EntityMaid maid, boolean pauseWork)
            throws IOException {
        var scope = new SocialPolicyStore.Scope(owner.getUUID(), worker(maid).stableId().toString());
        policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, pauseWork)));
    }

    private static Response sendOrder(GameTestHelper helper, ServerPlayer owner, UUID group, String text) throws IOException {
        var response = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.SEND,
                group, 0, "【不限感知】" + text, List.of()));
        helper.assertTrue(response.status() == Status.OK, "The normal commission command must reach the group, send="
                + response.status() + ", order=" + ranchOrderState(owner, group));
        return response;
    }

    private static Response sendRanchOrder(GameTestHelper helper, ServerPlayer owner, UUID group, String text) {
        try {
            return sendOrder(helper, owner, group, text);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static GroupTeamLedger.Worker worker(EntityMaid maid) {
        return new GroupTeamLedger.Worker(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)), maid.getUUID());
    }

    private static EntityMaid spawn(GameTestHelper helper, ServerLevel level, BlockPos pos, UUID owner) {
        var maid = new EntityMaid(level);
        maid.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner);
        maid.setTask(TaskManager.getIdleTask());
        maid.setHomeModeEnable(false);
        maid.setMaidBackpackType(new BigBackpack());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        MaidStableIdHelper.getOrCreateStableId(maid);
        helper.assertTrue(level.addFreshEntity(maid), "The maid must spawn");
        return maid;
    }

    private static Cow spawnCow(GameTestHelper helper, BlockPos feet, boolean noAi) {
        var level = helper.getLevel();
        var cow = EntityType.COW.create(level);
        cow.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
        cow.setNoAi(noAi);
        cow.setPersistenceRequired();
        helper.assertTrue(level.addFreshEntity(cow), "The original adult cow must spawn at " + feet);
        return cow;
    }

    private static void bind(EntityMaid maid, int slot, BlockPos chest) {
        var bauble = new ItemStack(InitItems.WIRELESS_IO.get());
        ItemWirelessIO.setBindingPos(bauble, chest);
        maid.getMaidBauble().setStackInSlot(slot, bauble);
    }

    private static int wheat(EntityMaid maid) {
        var bag = maid.getAvailableBackpackInv();
        int count = 0;
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            var stack = bag.getStackInSlot(slot);
            if (stack.is(Items.WHEAT)) count += stack.getCount();
        }
        return count;
    }

    private static void removeWheat(EntityMaid maid) {
        var bag = maid.getAvailableBackpackInv();
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            if (bag.getStackInSlot(slot).is(Items.WHEAT)) bag.extractItem(slot, 1, false);
        }
    }
}
