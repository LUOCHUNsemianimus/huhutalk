package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatGameTestAccess;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentRanchWheatPreparationGameTest {
    private static final int INITIAL_SEEDS = 8;
    private static final int MIN_SOWN_CELLS = 4;

    @GameTest(template = "workflow_empty", batch = "wheat_bank", timeoutTicks = 1000)
    public static void wheatOrderGradesBankAndSows(GameTestHelper helper) throws IOException {
        trial(helper, false);
    }

    @GameTest(template = "workflow_empty", batch = "wheat_irrigation", timeoutTicks = 2200)
    public static void wheatOrderCarriesWaterAndSows(GameTestHelper helper) throws IOException {
        trial(helper, true);
    }

    private static void trial(GameTestHelper helper, boolean irrigate) throws IOException {
        var level = helper.getLevel();
        var origin = new BlockPos(irrigate ? 867_848 : 867_720, 230, 867_720);
        int farEdge = irrigate ? 18 : 10;
        var source = origin.offset(irrigate ? 16 : 4, -1, 0);
        var well = origin.offset(0, -1, -1);
        var raised = origin.offset(2, 0, 1);
        for (var pos : BlockPos.betweenClosed(origin.offset(-4, -2, -5), origin.offset(farEdge, 2, 5))) {
            level.setBlockAndUpdate(pos, (pos.getY() < origin.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState());
        }
        var soils = List.of(origin.offset(1, -1, 0), origin.offset(2, -1, 0),
                origin.offset(1, -1, 1), origin.offset(2, -1, 1));
        for (var soil : soils) level.setBlockAndUpdate(soil, Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(origin.offset(2, -1, 2), Blocks.SEA_LANTERN.defaultBlockState());
        if (irrigate) {
            for (var side : Direction.Plane.HORIZONTAL) level.setBlockAndUpdate(well.relative(side), Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(well.below(), Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(well, Blocks.DIRT.defaultBlockState());
        } else {
            level.setBlockAndUpdate(soils.getFirst().above(), Blocks.SHORT_GRASS.defaultBlockState());
            level.setBlockAndUpdate(raised, Blocks.GRASS_BLOCK.defaultBlockState());
        }
        level.setBlockAndUpdate(source, Blocks.WATER.defaultBlockState());

        var connection = ProbeOwner.connect(level, origin.offset(-1, 0, 3));
        var owner = connection.player();
        int initialWheat = owner.getInventory().countItem(Items.WHEAT);
        var grownCell = new BlockPos[1];
        var observedCells = new LinkedHashMap<BlockPos, CellState>();
        var fieldEvents = new ArrayList<String>();
        var policy = SpaceService.socialPolicy(level.getServer());
        var previousPolicy = policy.world();
        var randomTicks = level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING);
        int previousRandomTicks = randomTicks.get();
        var permissions = new SocialPolicyStore.ActivityPermissions(true, true);
        var participants = new ArrayList<EntityMaid>();
        var members = new ArrayList<Actor>();
        var groupId = new UUID[1];
        helper.testInfo.addListener(new GameTestListener() {
            private void cleanup() {
                try {
                    var order = groupId[0] == null ? null : GroupTeamDelegation.teamStatus(owner, groupId[0]);
                    if (order != null && order.terminal().isEmpty()) {
                        GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.SEND,
                                groupId[0], 0, "【不限感知】取消", List.of()));
                    }
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                } finally {
                    randomTicks.set(previousRandomTicks, level.getServer());
                    connection.close();
                    try {
                        policy.setWorld(previousPolicy);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }
            }

            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }

            @Override
            public void testFailed(GameTestInfo test, GameTestRunner runner) {
                try {
                    var order = groupId[0] == null ? null : GroupTeamDelegation.teamStatus(owner, groupId[0]);
                    var recent = order == null ? List.of() : order.audit().reversed().stream()
                            .filter(row -> !row.request().startsWith("intent/scout"))
                            .limit(6).map(row -> row.phase() + "/" + row.request() + "="
                                    + row.detail().substring(0, Math.min(180, row.detail().length()))).toList();
                    var workers = participants.stream().map(maid -> {
                        var goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
                        var plot = plot(level, maid);
                        var unsownStands = plot == null ? List.of() : plot.cells().stream()
                                .filter(cell -> !level.getBlockState(cell.soil().above()).is(Blocks.WHEAT))
                                .map(cell -> cell.soil().toShortString() + "=" + AgentReachInteract.standCandidates(
                                        level, cell.soil(), false, maid.getEyeHeight()).stream()
                                        .limit(4).map(BlockPos::toShortString).toList()).toList();
                        return maid.blockPosition().toShortString() + " goal=" + (goal == null ? "-" : goal.status())
                                + " plot=" + plot + " unsownStands=" + unsownStands
                                + " hand=" + maid.getMainHandItem() + " bag=" + java.util.stream.IntStream
                                .range(0, maid.getAvailableBackpackInv().getSlots())
                                .mapToObj(slot -> maid.getAvailableBackpackInv().getStackInSlot(slot))
                                .filter(stack -> !stack.isEmpty()).toList();
                    }).toList();
                    var cells = observedCells.keySet().stream().map(soil -> soil.toShortString() + "=" + level.getBlockState(soil)
                            + "/" + level.getBlockState(soil.above())).toList();
                    System.out.println("[wheat-preparation] order=" + (order == null ? "-" : order.order()
                            + " terminal=" + order.terminal() + " assignments=" + order.assignments())
                            + " workers=" + workers + " cells=" + cells + " source=" + level.getFluidState(source)
                            + " well=" + level.getBlockState(well) + "/" + level.getFluidState(well)
                            + " minimumSown=" + MIN_SOWN_CELLS + " seeds=" + seedStock(participants.getFirst())
                            + " fieldEvents=" + fieldEvents + " seedUses=" + seedUses(order, participants.getFirst())
                            + " randomTicks=" + randomTicks.get() + " recent=" + recent);
                } finally {
                    cleanup();
                }
            }
        });
        randomTicks.set(1, level.getServer());
        policy.setWorld(previousPolicy.withActivity(SocialPolicyStore.Activity.ACTIVE)
                .withFreeWorld(true).withActivityPermissions(permissions));
        for (int index = 0; index < 3; index++) {
            var maid = new EntityMaid(level);
            var spawn = index == 0 ? origin : origin.offset(-3, 0, -index);
            var cleanup = new AgentGameTestCleanup(helper, () -> null,
                    () -> maid, () -> null, () -> null);
            if (index == 0) {
                for (var chunkPos : List.of(origin.west(4), origin.east(10), origin.east(farEdge))) {
                    cleanup.forceChunk(chunkPos.getX() >> 4, chunkPos.getZ() >> 4);
                    cleanup.holdEntityTickingChunk(chunkPos.getX() >> 4, chunkPos.getZ() >> 4);
                }
            }
            maid.setPos(spawn.getX() + .5, spawn.getY(), spawn.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setTask(TaskManager.getIdleTask());
            maid.setOrderedToSit(index != 0);
            maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            var bag = maid.getAvailableBackpackInv();
            if (index == 0) {
                bag.setStackInSlot(0, new ItemStack(Items.IRON_HOE));
                bag.setStackInSlot(1, new ItemStack(Items.WHEAT_SEEDS, INITIAL_SEEDS));
                maid.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BUCKET));
            }
            String stable = MaidStableIdHelper.getOrCreateStableId(maid);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), stable);
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(permissions));
            members.add(Actor.maid(UUID.fromString(stable)));
            participants.add(maid);
            helper.assertTrue(level.addFreshEntity(maid), "Phone-equipped commission worker must spawn");
        }

        var worker = participants.getFirst();
        helper.onEachTick(() -> {
            var plot = plot(level, worker);
            if (plot == null) return;
            for (var cell : plot.cells()) {
                var soil = cell.soil();
                var state = new CellState(level.getBlockState(soil), level.getBlockState(soil.above()));
                var before = observedCells.put(soil, state);
                if (before == null || before.farmland() != state.farmland() || before.sown() != state.sown()) {
                    fieldEvents.add(level.getGameTime() + " " + soil.toShortString() + " " + before + " -> " + state
                            + " seeds=" + seedStock(worker));
                }
            }
        });

        helper.startSequence().thenIdle(5).thenWaitUntil(() -> {
            helper.assertTrue(participants.stream().allMatch(maid -> maid.tickCount > 0 && maid.onGround()),
                    "Waiting for the commission workers to stand");
            GroupChatGameTestAccess.requireCommissionContacts(helper, owner, members);
        }).thenExecute(() -> {
            helper.assertTrue(initialWheat == 0 && BlockPos.betweenClosedStream(
                            origin.offset(-10, -2, -10), origin.offset(10, 3, 10))
                            .noneMatch(pos -> level.getBlockState(pos).is(Blocks.WHEAT)
                                    || level.getBlockState(pos).is(Blocks.HAY_BLOCK)),
                    "The worksite starts with soil and supplies, without existing wheat or hay");
            try {
                var create = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.CREATE, null, 0, "Wheat preparation", members));
                helper.assertTrue(create.status() == Status.OK && create.groups().size() == 1, "Group creation");
                var group = create.groups().getFirst().id();
                groupId[0] = group;
                var previous = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.SCHEDULING, group, 0, "", List.of())).scheduling();
                var enabled = new Scheduling(previous.opening(), Math.max(1, previous.playerRounds()), previous.autonomousRounds());
                GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.UPDATE_SCHEDULING,
                        group, 0, "", List.of(), previous, enabled));
                var sent = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.SEND,
                        group, 0, "【不限感知】带回小麦 x1", List.of()));
                helper.assertTrue(sent.status() == Status.OK, "Group-chat wheat commission must be accepted");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenWaitUntil(() -> {
            var plot = plot(level, worker);
            helper.assertTrue(plot != null && plot.cells().size() >= MIN_SOWN_CELLS,
                    "Waiting for a planned field large enough for four crops");
            var live = plot.cells().stream().map(AgentFarmPlot.Cell::soil)
                    .filter(soil -> level.getBlockState(soil).is(Blocks.FARMLAND)
                            && level.getBlockState(soil.above()).is(Blocks.WHEAT)).toList();
            helper.assertTrue(live.size() >= MIN_SOWN_CELLS,
                    "Four distinct cells in the planned field must support living wheat");
            var uses = seedUses(GroupTeamDelegation.teamStatus(owner, groupId[0]), worker);
            helper.assertTrue(uses.size() == INITIAL_SEEDS - seedStock(worker)
                            && live.stream().allMatch(soil -> uses.stream().anyMatch(use -> use.soil().equals(soil))),
                    "Each living cell must have a confirmed native sowing and each seed use must balance the inventory");
            grownCell[0] = live.getFirst().above();
        })
          .thenExecute(() -> {
              helper.assertTrue(level.getBlockState(source).is(Blocks.WATER) != irrigate, "Only the irrigation route must take source water");
              helper.assertTrue(level.getBlockState(well).is(Blocks.WATER) == irrigate, "Only the dry plot should receive a source in its dug well");
              helper.assertTrue(level.getFluidState(irrigate ? well : source).isSource(),
                      "Irrigation must use a real source rather than flowing water");
              helper.assertTrue(level.isEmptyBlock(well.above()), "Water must stay below the walking surface");
              helper.assertTrue(participants.stream().mapToInt(maid -> AgentGoalDelivery.count(maid, "minecraft:bucket")
                      + (maid.getMainHandItem().is(Items.BUCKET) ? maid.getMainHandItem().getCount() : 0)).sum() == 1,
                      "Bucket exchange must preserve the number of empty buckets after sowing");
              var order = GroupTeamDelegation.teamStatus(owner, groupId[0]);
              var crop = grownCell[0];
              helper.assertTrue(owner.getInventory().countItem(Items.WHEAT) == initialWheat
                              && !AgentCropAction.mature(level.getBlockState(crop)),
                      "Record the immature crop and empty owner inventory before growth");
              int ageBefore = AgentCropAction.age(level.getBlockState(crop));
              System.out.println("[wheat-preparation] order=" + order.order() + " events=" + fieldEvents
                      + " seedUses=" + seedUses(order, worker) + " growthCell=" + crop.toShortString()
                      + " ageBefore=" + ageBefore + " source=" + level.getFluidState(source)
                      + " well=" + level.getFluidState(well));
              var random = RandomSource.create(1202);
              // Drive vanilla crop ticks on the observed planted cell within the fixture's time budget.
              for (int attempt = 0; attempt < 4096 && !AgentCropAction.mature(level.getBlockState(crop)); attempt++) {
                  level.getBlockState(crop).randomTick(level, crop, random);
              }
              helper.assertTrue(AgentCropAction.mature(level.getBlockState(crop))
                              && AgentCropAction.age(level.getBlockState(crop)) > ageBefore,
                      "Vanilla crop ticks must mature the same planted cell");
          }).thenWaitUntil(() -> {
              var order = GroupTeamDelegation.teamStatus(owner, groupId[0]);
              helper.assertTrue(order != null && "completed".equals(order.terminal()),
                      "Waiting for physical delivery of the cultivated wheat");
              helper.assertTrue(owner.getInventory().countItem(Items.WHEAT) - initialWheat == 1,
                      "The owner must receive one net wheat from the prepared field");
              helper.assertTrue(order.audit().stream().anyMatch(row -> harvestedCell(row.detail(), grownCell[0])),
                      "The harvest receipt must identify the same mature cell and a real backpack gain");
              helper.assertTrue(participants.stream().allMatch(maid -> maid.getTask() == TaskManager.getIdleTask())
                              && !participants.getFirst().isOrderedToSit()
                              && participants.subList(1, participants.size()).stream().allMatch(EntityMaid::isOrderedToSit),
                      "Workers must restore their original task and sitting state");
          }).thenSucceed();
    }

    private static AgentFarmPlot plot(ServerLevel level, EntityMaid worker) {
        var goal = AgentGoalService.goalFor(level.getServer(), worker.getUUID());
        return goal == null ? null : AgentGoalSavedData.get(level.getServer()).teamField(goal, "minecraft:wheat");
    }

    private static int seedStock(EntityMaid worker) {
        return AgentGoalDelivery.count(worker, "minecraft:wheat_seeds")
                + (worker.getMainHandItem().is(Items.WHEAT_SEEDS) ? worker.getMainHandItem().getCount() : 0)
                + (worker.getOffhandItem().is(Items.WHEAT_SEEDS) ? worker.getOffhandItem().getCount() : 0);
    }

    private static List<SeedUse> seedUses(GroupTeamDelegation.TeamStatus order, EntityMaid worker) {
        if (order == null) return List.of();
        var uses = new ArrayList<SeedUse>();
        for (var row : order.audit()) {
            if (!worker.getUUID().equals(row.maid()) || !"native_receipt".equals(row.phase())
                    || !row.detail().contains("\"reason\":\"used_item\"")
                    || !row.detail().contains("\"item\":\"minecraft:wheat_seeds\"")) continue;
            var receipt = JsonParser.parseString(row.detail()).getAsJsonObject();
            var result = receipt.getAsJsonObject("result");
            int before = result.get("count_before").getAsInt();
            int after = result.get("count_after").getAsInt();
            if (!result.get("ok").getAsBoolean() || before - after != 1
                    || !result.get("block_after").getAsString().contains("minecraft:wheat")) continue;
            var target = result.getAsJsonObject("target");
            uses.add(new SeedUse(row.tick(), new BlockPos(target.get("x").getAsInt(),
                    target.get("y").getAsInt(), target.get("z").getAsInt()), before, after));
        }
        return uses;
    }

    private record CellState(BlockState soil, BlockState crop) {
        boolean farmland() { return soil.is(Blocks.FARMLAND); }
        boolean sown() { return crop.is(Blocks.WHEAT); }
    }

    private record SeedUse(long tick, BlockPos soil, int before, int after) {}

    private static boolean harvestedCell(String detail, BlockPos cell) {
        if (!detail.startsWith("{") || !detail.contains("\"reason\":\"harvested\"")) return false;
        var receipt = com.google.gson.JsonParser.parseString(detail).getAsJsonObject();
        var target = receipt.getAsJsonObject("target");
        var result = receipt.getAsJsonObject("result");
        return target.get("x").getAsInt() == cell.getX() && target.get("y").getAsInt() == cell.getY()
                && target.get("z").getAsInt() == cell.getZ() && result.get("crop_age").getAsInt() == 7
                && result.get("backpack_gain").getAsInt() == 1;
    }
}
