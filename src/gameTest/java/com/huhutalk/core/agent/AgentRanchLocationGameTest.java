package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.social.GroupChatGameTestAccess;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentRanchLocationGameTest {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    @GameTest(template = "workflow_empty", batch = "location_sources")
    public static void locationSourcesAndSavedClock(GameTestHelper helper) {
        var crop = AgentLocationSource.forItem("minecraft:carrot");
        var spr = AgentLocationSource.forItem("minecraft:spruce_wood");
        var clay = AgentLocationSource.forItem("minecraft:clay_ball");
        var sand = AgentLocationSource.forItem("minecraft:sand");
        var berry = AgentLocationSource.forItem("minecraft:sweet_berries");
        helper.assertTrue(crop.matches(Blocks.CARROTS.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.CarrotBlock.AGE, 7))
                        && !crop.matches(Blocks.CARROTS.defaultBlockState()), "Require mature carrots");
        helper.assertTrue(spr.matches(Blocks.SPRUCE_WOOD.defaultBlockState())
                        && !spr.matches(Blocks.BIRCH_WOOD.defaultBlockState())
                        && !spr.matches(Blocks.SPRUCE_LOG.defaultBlockState()), "Require the ordered wood variant");
        var stripped = AgentLocationSource.forSearch("minecraft:stripped_spruce_log");
        helper.assertTrue(AgentLocationSource.forSearch("minecraft:spruce_wood") == null
                        && "minecraft:spruce_log".equals(AgentLocationSource.vanillaCraftInput("minecraft:spruce_wood"))
                        && stripped != null && stripped.strips()
                        && stripped.matches(Blocks.SPRUCE_LOG.defaultBlockState())
                        && !stripped.matches(Blocks.BIRCH_LOG.defaultBlockState()),
                "Prospect for the matching natural trunk and process it with the vanilla recipe or axe");
        helper.assertTrue(clay.matches(Blocks.CLAY.defaultBlockState()) && !clay.matches(Blocks.SAND.defaultBlockState())
                        && sand.matches(Blocks.SAND.defaultBlockState()) && !sand.matches(Blocks.RED_SAND.defaultBlockState()),
                "Require the actual terrain block for each material");
        helper.assertTrue(berry.matches(Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 3))
                        && !berry.matches(Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 1)),
                "Require a ripe bush");
        var search = new AgentLocationSearch.Search();
        for (int tick = 1; tick < AgentLocationSearch.SEARCH_TICKS; tick++) search.advance(tick);
        var reopened = AgentLocationSearch.Search.load(search.save());
        helper.assertTrue(!reopened.ready() && !reopened.advance(3599), "Reload and duplicate worker ticks must keep 3599 ticks");
        helper.assertTrue(reopened.advance(10_000) && reopened.ready(), "Only one tick accrues after an inactive gap");
        helper.assertTrue(!new AgentLocationSearch.Search().ready(), "A different search target starts independently");
        helper.succeed();
    }

    @GameTest(template = "workflow_empty", batch = "location_friendly", timeoutTicks = 900)
    public static void locationFriendlyBerriesReturnToPlayer(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.SWEET_BERRIES, 0);
    }

    @GameTest(template = "workflow_empty", batch = "location_walking", timeoutTicks = 900)
    public static void locationWalkingBerriesReturnToPlayer(GameTestHelper helper) throws IOException {
        collect(helper, false, Items.SWEET_BERRIES, 128);
    }

    @GameTest(template = "workflow_empty", batch = "location_crop", timeoutTicks = 900)
    public static void locationHarvestsBeetrootAndDeliversIt(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.BEETROOT, 256);
    }

    @GameTest(template = "workflow_empty", batch = "location_wood", timeoutTicks = 1800)
    public static void locationFindsBirchBeyondTheObservedChunks(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.BIRCH_LOG, 384);
    }

    @GameTest(template = "workflow_empty", batch = "location_terrain", timeoutTicks = 900)
    public static void locationExtractsClayAndDeliversIt(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.CLAY_BALL, 896);
    }

    @GameTest(template = "workflow_empty", batch = "location_sand", timeoutTicks = 900)
    public static void locationDeliversSandAndLeavesRedSand(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.SAND, 1152);
    }

    @GameTest(template = "workflow_empty", batch = "location_red_sand", timeoutTicks = 900)
    public static void locationDeliversRedSandAndLeavesSand(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.RED_SAND, 1408);
    }

    @GameTest(template = "workflow_empty", batch = "location_clay_recipe", timeoutTicks = 1200)
    public static void locationExtractsClayAndCraftsOrderedClayBlock(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.CLAY, 1664);
    }

    @GameTest(template = "workflow_empty", batch = "location_spruce_recipe", timeoutTicks = 1200)
    public static void locationHarvestsSpruceLogsAndCraftsOrderedWood(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.SPRUCE_WOOD, 1920);
    }

    @GameTest(template = "workflow_empty", batch = "location_owner_crop", timeoutTicks = 5000)
    public static void privateLocationBeetrootRequiresOwnerOutingPermission(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.BEETROOT, 2176, true);
    }

    @GameTest(template = "workflow_empty", batch = "location_owner_sand", timeoutTicks = 2400)
    public static void privateLocationSandWalksWithFriendlyOff(GameTestHelper helper) throws IOException {
        collect(helper, false, Items.SAND, 2432, true);
    }

    @GameTest(template = "workflow_empty", batch = "location_owner_stripped_wood", timeoutTicks = 1200)
    public static void privateLocationUsesAxeOnNaturalSpruce(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.STRIPPED_SPRUCE_LOG, 2688, true);
    }

    @GameTest(template = "workflow_empty", batch = "location_owner_local_wood", timeoutTicks = 1200)
    public static void privateWarpedStemsAtWalkingDistanceNeedNoOutingPermission(GameTestHelper helper) throws IOException {
        collect(helper, true, Items.WARPED_STEM, 2944, true);
    }

    @GameTest(template = "workflow_empty", batch = "location_reassigned", timeoutTicks = 1800)
    public static void replacementWorkerDoesNotSendAnotherOutingNotice(GameTestHelper helper) throws IOException {
        collect(helper, false, Items.SAND, 3200, false, true);
    }

    private static void collect(GameTestHelper helper, boolean friendly, Item item, int offset) throws IOException {
        collect(helper, friendly, item, offset, false);
    }

    private static void collect(GameTestHelper helper, boolean friendly, Item item, int offset, boolean privateOrder)
            throws IOException {
        collect(helper, friendly, item, offset, privateOrder, false);
    }

    private static void collect(GameTestHelper helper, boolean friendly, Item item, int offset, boolean privateOrder,
                                boolean replaceWorker) throws IOException {
        var level = helper.getLevel();
        var server = level.getServer();
        var origin = new BlockPos(867_792 + offset, 230, 867_792);
        boolean remote = item == Items.BIRCH_LOG;
        boolean localWood = item == Items.WARPED_STEM;
        boolean realClock = privateOrder && item == Items.BEETROOT;
        var target = origin.east(remote ? 190 : localWood ? 35 : privateOrder ? 59 : 27);
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        String recipeInput = AgentLocationSource.vanillaCraftInput(itemId);
        String sourceItemId = recipeInput == null ? itemId : recipeInput;
        var source = AgentLocationSource.forSearch(sourceItemId);
        var decoy = target.west(3);
        var decoyBlock = item == Items.SAND ? Blocks.RED_SAND : item == Items.RED_SAND ? Blocks.SAND
                : item == Items.SPRUCE_WOOD || item == Items.STRIPPED_SPRUCE_LOG ? Blocks.BIRCH_LOG : null;
        boolean splitCargo = item == Items.SWEET_BERRIES && !friendly;
        int quantity = splitCargo ? 2 : 1;
        int floorEnd = privateOrder ? target.getX() - origin.getX() + 8 : 31;
        for (var pos : BlockPos.betweenClosed(origin.offset(-5, -1, -4), origin.offset(floorEnd, 2, 4))) {
            level.setBlockAndUpdate(pos, (pos.getY() < origin.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState());
        }
        if (item == Items.SWEET_BERRIES) {
            level.setBlockAndUpdate(target.below(), Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(target, Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 3));
        } else if (item == Items.BEETROOT) {
            level.setBlockAndUpdate(target.below().south(2), Blocks.WATER.defaultBlockState());
            level.setBlockAndUpdate(target.below(), Blocks.FARMLAND.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.FarmBlock.MOISTURE, 7));
            if (!realClock) level.setBlockAndUpdate(target, matureBeetroot());
        } else if (remote) {
            for (var pos : BlockPos.betweenClosed(target.offset(-3, -1, -3), target.offset(3, -1, 3))) {
                level.setBlockAndUpdate(pos, Blocks.DIRT.defaultBlockState());
            }
            level.setBlockAndUpdate(target, Blocks.BIRCH_LOG.defaultBlockState());
            level.setBlockAndUpdate(target.above(), Blocks.BIRCH_LOG.defaultBlockState());
            level.setBlockAndUpdate(target.above(2), Blocks.BIRCH_LEAVES.defaultBlockState());
        } else {
            level.setBlockAndUpdate(target, source.block().defaultBlockState());
            if (item == Items.SPRUCE_WOOD) {
                level.setBlockAndUpdate(target.north(), Blocks.SPRUCE_LOG.defaultBlockState());
                level.setBlockAndUpdate(target.south(), Blocks.SPRUCE_LOG.defaultBlockState());
                level.setBlockAndUpdate(target.east(), Blocks.SPRUCE_LOG.defaultBlockState());
            }
            if (localWood) level.setBlockAndUpdate(target.east(6), source.block().defaultBlockState());
            if (decoyBlock != null) level.setBlockAndUpdate(decoy, decoyBlock.defaultBlockState());
        }
        var connection = ProbeOwner.connect(level, origin.west(2));
        var owner = connection.player();
        var policy = SpaceService.socialPolicy(server);
        var previous = policy.world();
        var permissions = new SocialPolicyStore.ActivityPermissions(true, true);
        policy.setWorld(previous.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(permissions).withFriendlyResources(friendly));
        helper.testInfo.addListener(new GameTestListener() {
            private void cleanup() {
                connection.close();
                try { policy.setWorld(previous); }
                catch (IOException failure) { throw new UncheckedIOException(failure); }
            }
            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        });

        var workers = new ArrayList<EntityMaid>();
        var contacts = new ArrayList<Actor>();
        for (int index = 0; index < (privateOrder ? 1 : 3); index++) {
            var maid = new EntityMaid(level);
            var cleanup = new AgentGameTestCleanup(helper, () -> null, () -> maid, () -> null, () -> null);
            if (index == 0) {
                var held = new ArrayList<>(List.of(origin.west(5), origin.east(10)));
                if (!remote) held.add(target);
                if (privateOrder) {
                    held.add(origin.east(17));
                    held.add(origin.east(33));
                }
                for (var pos : held) {
                    cleanup.forceChunk(pos.getX() >> 4, pos.getZ() >> 4);
                    cleanup.holdEntityTickingChunk(pos.getX() >> 4, pos.getZ() >> 4);
                }
            }
            var feet = origin.south(index);
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setTask(TaskManager.getIdleTask());
            if (replaceWorker && index > 0) maid.setOrderedToSit(true);
            maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack());
            if (source.kind() == AgentLocationSource.Kind.WOOD) maid.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            String id = MaidStableIdHelper.getOrCreateStableId(maid);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), id);
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(permissions));
            contacts.add(Actor.maid(UUID.fromString(id)));
            workers.add(maid);
            helper.assertTrue(level.addFreshEntity(maid), "Spawn a phone-equipped worker");
        }

        if (privateOrder) {
            privateCommission(helper, connection, workers.getFirst(), policy, item, source, target, decoy, decoyBlock, friendly);
            return;
        }
        if (item == Items.SPRUCE_WOOD) {
            helper.assertTrue(owner.getInventory().countItem(Items.SPRUCE_LOG) == 0
                            && owner.getInventory().countItem(item) == 0
                            && workers.stream().allMatch(worker -> AgentGoalDelivery.count(worker, sourceItemId) == 0
                                    && AgentGoalDelivery.count(worker, itemId) == 0),
                    "The spruce order starts with empty input and output inventories");
        }

        var group = new UUID[1];
        var sequence = helper.startSequence().thenIdle(5).thenWaitUntil(() -> {
            helper.assertTrue(workers.stream().allMatch(EntityMaid::onGround), "Workers must be grounded");
            GroupChatGameTestAccess.requireCommissionContacts(helper, owner, contacts);
        }).thenExecute(() -> {
            try {
                var created = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.CREATE, null, 0, "Location " + itemId, contacts));
                helper.assertTrue(created.status() == Status.OK && created.groups().size() == 1, "Create commission group");
                group[0] = created.groups().getFirst().id();
                var scheduling = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.SCHEDULING, group[0], 0, "", List.of())).scheduling();
                GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.UPDATE_SCHEDULING,
                        group[0], 0, "", List.of(), scheduling, new Scheduling(scheduling.opening(),
                        Math.max(1, scheduling.playerRounds()), scheduling.autonomousRounds())));
                var sent = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.SEND, group[0], 0, "【不限感知】带回" + itemId + " x" + quantity, List.of()));
                helper.assertTrue(sent.status() == Status.OK, "Start the location commission through group chat");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenWaitUntil(() -> helper.assertTrue(workers.stream().anyMatch(maid -> AgentGoalService.goalFor(server,
                maid.getUUID()) != null), "Waiting for a commission assignment"))
          .thenExecute(() -> {
              var goal = workers.stream().map(maid -> AgentGoalService.goalFor(server, maid.getUUID()))
                      .filter(java.util.Objects::nonNull).findFirst().orElseThrow();
              var data = AgentGoalSavedData.get(server);
              var clock = data.locationSearch(goal, sourceItemId);
              for (long tick = -4000; tick < -4000 + AgentLocationSearch.SEARCH_TICKS; tick++) clock.advance(tick);
              data.setDirty();
              helper.assertTrue(owner.getInventory().countItem(item) == 0, "No item before collection");
          });
        if (replaceWorker) {
            var original = workers.getFirst();
            var replacement = workers.get(1);
            var originalGoal = new String[1];
            var order = new UUID[1];
            sequence.thenWaitUntil(() -> {
                var goal = AgentGoalService.goalFor(server, original.getUUID());
                helper.assertTrue(goal != null && AgentGoalSavedData.get(server).locationTrip(goal) != null,
                        "Waiting for the original worker's actual walking outing");
                var status = GroupTeamDelegation.teamStatus(owner, group[0]);
                helper.assertTrue(status.audit().stream().filter(row -> row.request().equals("location_outing")).count() == 1
                                && source.matches(level.getBlockState(target)) && owner.getInventory().countItem(item) == 0,
                        "Reassign only after the notice and before collecting the target");
                originalGoal[0] = goal.id();
                order[0] = status.order();
                reloadLocationData(helper, goal, sourceItemId);
                try {
                    var scope = new SocialPolicyStore.Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(original));
                    policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(
                            new SocialPolicyStore.ActivityPermissions(false, false)));
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                replacement.setOrderedToSit(false);
            }).thenWaitUntil(() -> {
                var status = GroupTeamDelegation.teamStatus(owner, group[0]);
                var goal = AgentGoalService.goalFor(server, replacement.getUUID());
                helper.assertTrue(order[0].equals(status.order()) && goal != null && !originalGoal[0].equals(goal.id())
                                && AgentGoalSavedData.get(server).locationSearch(goal, sourceItemId).notices() == 1,
                        "Waiting for a new worker lease on the same order with its saved notice marker");
            });
        }
        sequence.thenWaitUntil(() -> {
              if (!splitCargo) return;
              for (var maid : workers) {
                  var goal = AgentGoalService.goalFor(server, maid.getUUID());
                  if (goal == null || AgentGoalDelivery.count(maid, itemId) < quantity) continue;
                  helper.assertTrue(maid.getMainHandItem().isEmpty()
                          && owner.getInventory().countItem(item) == 0 && owner.distanceToSqr(maid) > 9,
                          "Split real harvested cargo before the walking handoff");
                  var bag = maid.getAvailableBackpackInv();
                  for (int slot = 0; slot < bag.getSlots(); slot++) {
                      var stack = bag.getStackInSlot(slot);
                      if (!stack.is(item) || stack.getCount() < quantity) continue;
                      maid.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                              bag.extractItem(slot, stack.getCount() - 1, false));
                      helper.assertTrue(maid.getMainHandItem().is(item)
                              && AgentGoalDelivery.count(maid, itemId) == 1 && AgentTeamCargo.returnReady(goal, maid),
                              "Real cargo split across bag and hand is ready to return");
                      return;
                  }
              }
              helper.fail("Waiting for real walking berry cargo in the worker backpack");
          }).thenWaitUntil(() -> helper.assertTrue(owner.getInventory().countItem(item) == quantity,
                  "A harvested " + itemId + " must reach the player inventory"))
          .thenExecute(() -> {
              var status = GroupTeamDelegation.teamStatus(owner, group[0]);
              helper.assertTrue(status.audit().stream().filter(row -> row.request().equals("location_outing")).count() == 1,
                      "Exactly one outing message is recorded");
              helper.assertTrue(status.audit().stream().anyMatch(row -> row.request().equals("location_arrived")) == friendly
                              && status.audit().stream().anyMatch(row -> row.request().equals("location_return")) == friendly,
                      "Only friendly travel uses the verified teleport stands");
              helper.assertTrue(status.modelCalls() == 0, "Deterministic trip does not consume model calls");
              var delivery = status.audit().stream().filter(row -> row.request().equals("delivery")).findFirst().orElseThrow();
              if (replaceWorker) {
                  int notices = outingMessages(connection);
                  helper.assertTrue(delivery.maid().equals(workers.get(1).getUUID()) && notices == 1,
                          "The replacement must collect and deliver while the owner receives exactly one notice");
                  LOGGER.info("Location reassignment order={} original={} replacement={} owner_notices={} movement=walk destination={} dimension={} delivery={}",
                          status.order(), workers.getFirst().getUUID(), delivery.maid(), notices, target,
                          level.dimension().location(), delivery.detail());
              }
              var receipt = JsonParser.parseString(delivery.detail()).getAsJsonObject();
              helper.assertTrue(receipt.get("transferred").getAsInt() == quantity
                              && receipt.get("owner_after").getAsInt() - receipt.get("owner_before").getAsInt() == quantity
                              && receipt.get("stock_before").getAsInt() - receipt.get("stock_after").getAsInt() == quantity
                              && receipt.get("distance_squared").getAsDouble() <= 9,
                      "Handoff receipt must reconcile both physical inventories within handoff range");
              if (!remote && item != Items.SPRUCE_WOOD) {
                  String targetJson = "\"target\":{\"x\":" + target.getX() + ",\"y\":" + target.getY()
                          + ",\"z\":" + target.getZ() + "}";
                  var harvest = status.audit().stream().filter(row -> delivery.maid().equals(row.maid())
                          && row.detail().contains("\"reason\":\"harvested\"")
                          && row.detail().contains(targetJson) && row.detail().contains("\"backpack_gain\":")
                          && !row.detail().contains("\"backpack_gain\":0")).findFirst().orElseThrow();
                  helper.assertTrue(harvest.tick() <= delivery.tick()
                                  && status.audit().stream().noneMatch(row -> delivery.maid().equals(row.maid())
                                      && row.tick() > harvest.tick() && row.tick() <= delivery.tick()
                                      && row.request().startsWith("intent/scout/")),
                          "The worker must harvest the ordered block and return without starting another scout");
                  if (source.kind() == AgentLocationSource.Kind.TERRAIN) {
                      LOGGER.info("Terrain order={} source={} harvest={} delivery={}",
                              itemId, sourceItemId, harvest.detail(), delivery.detail());
                  }
              }
              helper.assertTrue(!source.matches(level.getBlockState(target)), "Harvest must consume the source");
              if (decoyBlock != null) {
                  helper.assertTrue(level.getBlockState(decoy).is(decoyBlock)
                                  && owner.getInventory().countItem(decoyBlock.asItem()) == 0,
                          "The other material variant must stay in place and out of the player's inventory");
              }
              if (recipeInput != null) {
                  var craft = status.audit().stream().filter(row -> delivery.maid().equals(row.maid())
                                  && row.request().equals("craft") && row.detail().contains("\"recipe\":\"" + itemId + "\""))
                          .findFirst().orElseThrow();
                  var result = JsonParser.parseString(craft.detail()).getAsJsonObject();
                  int consumed = 0;
                  for (var entry : result.getAsJsonArray("consumed")) {
                      var input = entry.getAsJsonObject();
                      helper.assertTrue(input.get("item").getAsString().equals(sourceItemId), "The recipe consumes the harvested input");
                      consumed += input.get("count").getAsInt();
                  }
                  var input = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(recipeInput));
                  helper.assertTrue(owner.getInventory().countItem(input) == 0 && consumed == 4
                                  && result.get("net_gain").getAsInt() == (item == Items.CLAY ? 1 : 3)
                                  && craft.tick() <= delivery.tick(),
                          "The worker must craft and hand over the ordered variant from its harvested inputs");
                  LOGGER.info("Terrain order={} craft={}", itemId, craft.detail());
                  if (item == Items.SPRUCE_WOOD) {
                      var worker = workers.stream().filter(maid -> delivery.maid().equals(maid.getUUID())).findFirst().orElseThrow();
                      var spruceTargets = Set.of(target, target.north(), target.south(), target.east());
                      var harvests = spruceHarvests(helper, status.audit(), craft, spruceTargets, sourceItemId);
                      helper.assertTrue(spruceTargets.stream().allMatch(pos -> level.getBlockState(pos).isAir())
                                      && result.getAsJsonObject("input_stock_before").get(sourceItemId).getAsInt() == 4
                                      && result.get("inventory_before").getAsInt() == 0
                                      && result.get("inventory_after").getAsInt() == 3
                                      && receipt.get("stock_before").getAsInt() == 3
                                      && receipt.get("stock_after").getAsInt() == 2
                                      && receipt.get("owner_before").getAsInt() == 0
                                      && receipt.get("owner_after").getAsInt() == 1
                                      && AgentGoalDelivery.count(worker, sourceItemId) == 0
                                      && AgentGoalDelivery.count(worker, itemId) == 2,
                              "Four natural logs must become three wood, with one delivered and two remaining");
                      LOGGER.info("Spruce order={} harvests={} craft={} delivery={} remaining_logs=0 remaining_wood=2",
                              status.order(), harvests, craft.detail(), delivery.detail());
                  }
              }
              if (item == Items.SWEET_BERRIES) {
                  helper.assertTrue(level.getBlockState(target).is(Blocks.SWEET_BERRY_BUSH),
                          "Native picking leaves the bush in place");
              }
          }).thenSucceed();
    }

    private static List<GroupTeamDelegation.Audit> spruceHarvests(GameTestHelper helper,
            List<GroupTeamDelegation.Audit> audit, GroupTeamDelegation.Audit craft, Set<BlockPos> expected, String item) {
        var harvests = new ArrayList<GroupTeamDelegation.Audit>();
        var targets = new HashSet<BlockPos>();
        var actions = new HashSet<String>();
        for (var intent : audit) {
            if (!craft.maid().equals(intent.maid()) || !intent.request().startsWith("intent/gather_log/")
                    || intent.tick() > craft.tick()) continue;
            var accepted = JsonParser.parseString(intent.detail()).getAsJsonObject();
            var target = accepted.getAsJsonObject("target");
            var pos = new BlockPos(target.get("x").getAsInt(), target.get("y").getAsInt(), target.get("z").getAsInt());
            var action = UUID.fromString(accepted.get("action_id").getAsString()).toString();
            helper.assertTrue(accepted.get("ok").getAsBoolean() && "accepted".equals(accepted.get("status").getAsString())
                            && intent.request().equals("intent/gather_log/" + pos.asLong())
                            && expected.contains(pos) && targets.add(pos) && actions.add(action),
                    "Each spruce log has one accepted intent for its exact block position");
            var receipts = audit.stream().filter(row -> craft.maid().equals(row.maid())
                    && row.request().equals(action) && "native_receipt".equals(row.phase())
                    && row.tick() >= intent.tick() && row.tick() <= craft.tick()).toList();
            helper.assertTrue(receipts.size() == 1, "Each accepted spruce intent has exactly one native completion");
            var receipt = JsonParser.parseString(receipts.getFirst().detail()).getAsJsonObject();
            var result = receipt.getAsJsonObject("result");
            var pickup = result.getAsJsonObject("pickup");
            helper.assertTrue("succeeded".equals(receipt.get("status").getAsString())
                            && "gathered".equals(receipt.get("reason").getAsString())
                            && "gather_log".equals(receipt.get("interaction").getAsString())
                            && action.equals(receipt.get("action_id").getAsString())
                            && accepted.get("goal_id").equals(receipt.get("goal_id"))
                            && target.equals(receipt.get("target")) && target.equals(result.get("target"))
                            && result.get("broken").getAsBoolean() && item.equals(result.get("block_before").getAsString())
                            && pickup.get("inventory_gain").getAsInt() == 1 && pickup.get("proven_items").getAsInt() == 1,
                    "Native completion verifies the matching log and one item of inventory gain");
            harvests.add(receipts.getFirst());
        }
        helper.assertTrue(targets.equals(expected), "All four commissioned spruce logs were collected");
        return harvests;
    }

    private static net.minecraft.world.level.block.state.BlockState matureBeetroot() {
        return Blocks.BEETROOTS.defaultBlockState().setValue(net.minecraft.world.level.block.BeetrootBlock.AGE, 3);
    }

    private static void privateCommission(GameTestHelper helper, ProbeOwner.Connected connection,
                                          EntityMaid maid, SocialPolicyStore policy, Item item, AgentLocationSource source,
                                          BlockPos target, BlockPos decoy, net.minecraft.world.level.block.Block decoyBlock,
                                          boolean friendly) throws IOException {
        var level = helper.getLevel();
        var server = level.getServer();
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        var owner = connection.player();
        String stable = MaidStableIdHelper.getOrCreateStableId(maid);
        var scope = new SocialPolicyStore.Scope(owner.getUUID(), stable);
        var restrictions = policy.maidRestrictions(scope);
        policy.setMaidRestrictions(scope, restrictions.withActivityPermissions(
                new SocialPolicyStore.ActivityPermissions(false, false)));

        var intruder = ProbeOwner.connect(level, owner.blockPosition().west(2));
        helper.testInfo.addListener(new GameTestListener() {
            @Override public void testStructureLoaded(GameTestInfo test) {}
            @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
            @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { intruder.close(); }
            @Override public void testFailed(GameTestInfo test, GameTestRunner runner) { intruder.close(); }
        });
        var otherPhone = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), intruder.player(), stable,
                false, null, true) {};
        var phone = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, stable,
                false, null, true) {};
        new AgentGameTestCleanup(helper, () -> null, () -> maid, () -> phone, () -> null);
        boolean localWood = item == Items.WARPED_STEM;
        boolean realClock = item == Items.BEETROOT;
        int quantity = localWood ? 2 : 1;
        var positions = new BlockPos[1];
        var sequence = helper.startSequence().thenIdle(5).thenExecute(() -> {
            String text = "【不限感知】带回" + itemId + " x" + quantity;
            var request = new AgentGoalBeginTool.Result(itemId, quantity);
            otherPhone.enableAgentGoal(text);
            var refused = JsonParser.parseString(AgentGoalService.begin(otherPhone, request)).getAsJsonObject();
            helper.assertTrue(!refused.get("ok").getAsBoolean()
                            && "owner_mismatch".equals(refused.get("reason").getAsString()),
                    "A different online player cannot commission the owner's maid");
            phone.enableAgentGoal(text);
            var begun = JsonParser.parseString(AgentGoalService.begin(phone, request)).getAsJsonObject();
            helper.assertTrue(begun.get("ok").getAsBoolean(), "Start normal phone-text commission " + begun);
            var goal = AgentGoalService.goalFor(server, maid.getUUID());
            helper.assertTrue(!goal.isTeamOrder() && UUID.fromString(goal.id()) != null,
                    "A single private commission has an ordinary UUID goal");
            var data = AgentGoalSavedData.get(server);
            var search = data.locationSearch(goal, source.item());
            helper.assertTrue(search.ticks() == 0, "A new order starts with zero search time");
            if (!localWood && !realClock) {
                for (long tick = -4000; tick < -4000 + AgentLocationSearch.SEARCH_TICKS; tick++) search.advance(tick);
                data.setDirty();
            }
            if (realClock) maid.setOrderedToSit(true);
            positions[0] = maid.blockPosition();
        });
        if (localWood) {
            sequence.thenWaitUntil(() -> helper.assertTrue(owner.getInventory().countItem(item) == quantity,
                    "Two real 35/41-block warped stems must reach the private owner"))
                    .thenExecute(() -> {
                        var trip = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject()
                                .getAsJsonObject("material_trip");
                        var delivery = trip.getAsJsonObject("location").getAsJsonObject("delivery");
                        int ownerNotices = outingMessages(connection);
                        int otherNotices = outingMessages(intruder);
                        helper.assertTrue(level.getBlockState(target).isAir() && level.getBlockState(target.east(6)).isAir()
                                        && trip.get("targets_examined").getAsInt() >= 2 && trip.get("walked").getAsDouble() >= 35
                                        && trip.get("picked").getAsInt() == 2 && delivery.get("transferred").getAsInt() == 2
                                        && ownerNotices == 0 && otherNotices == 0,
                                "The worker must walk to two actual blocks, harvest them and deliver without an outing");
                        LOGGER.info("Short private wood friendly={} outing_permission=false targets=[{},{}] owner_notices={} other_notices={} trip={}",
                                friendly, target, target.east(6), ownerNotices, otherNotices, trip);
                    }).thenSucceed();
            return;
        }
        if (realClock) {
            var firstActive = new long[1];
            sequence.thenIdle(20).thenExecute(() -> {
                var goal = AgentGoalService.goalFor(server, maid.getUUID());
                var data = AgentGoalSavedData.get(server);
                helper.assertTrue(goal != null && data.locationSearch(goal, source.item()).ticks() == 0,
                        "Twenty sitting ticks must not count as active search");
                maid.setOrderedToSit(false);
            }).thenWaitUntil(() -> {
                var goal = AgentGoalService.goalFor(server, maid.getUUID());
                var data = AgentGoalSavedData.get(server);
                helper.assertTrue(data.locationSearch(goal, source.item()).ticks() == 1, "Waiting for the first active tick");
                firstActive[0] = server.overworld().getGameTime();
            }).thenWaitUntil(() -> {
                var goal = AgentGoalService.goalFor(server, maid.getUUID());
                var data = AgentGoalSavedData.get(server);
                var search = data.locationSearch(goal, source.item());
                long now = server.overworld().getGameTime();
                helper.assertTrue(data.locationTrip(goal) == null && search.notices() == 0 && outingMessages(connection) == 0,
                        "The empty search must not start an outing before 3600 active ticks");
                helper.assertTrue(search.ticks() == 3599 && now - firstActive[0] == 3598,
                        "Waiting for 3599 consecutive active ticks from zero");
                helper.assertTrue(!search.advance(search.save().getLong("last_tick")),
                        "A repeated worker tick for the same order in the same game tick must be ignored");
                level.setBlockAndUpdate(target, matureBeetroot());
                LOGGER.info("Private location clock goal={} first_active={} tick_3599={} notices=0 source={}",
                        goal.id(), firstActive[0], now, target);
            });
        } else {
            sequence.thenIdle(40);
        }
        sequence.thenExecute(() -> {
            var goal = AgentGoalService.goalFor(server, maid.getUUID());
            helper.assertTrue(AgentGoalSavedData.get(server).locationTrip(goal) == null
                            && source.matches(level.getBlockState(target))
                            && maid.blockPosition().distSqr(positions[0]) < 9
                            && owner.getInventory().countItem(item) == 0
                            && outingMessages(connection) == 0,
                    "The per-maid setting must prevent an outing even with a ready search clock");
            try {
                policy.setMaidRestrictions(scope, restrictions);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenWaitUntil(() -> {
            var goal = AgentGoalService.goalFor(server, maid.getUUID());
            var data = AgentGoalSavedData.get(server);
            var active = data.locationTrip(goal);
            helper.assertTrue(active != null && active.block().equals(target) && owner.getInventory().countItem(item) == 0,
                    "The actual location must be saved before delivery");
            if (realClock) reloadLocationData(helper, goal, source.item());
        }).thenWaitUntil(() -> helper.assertTrue(owner.getInventory().countItem(item) == 1,
                "Waiting for the private order's physical handoff"))
          .thenExecute(() -> {
              var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
              var trip = observed.getAsJsonObject("material_trip");
              var location = trip.getAsJsonObject("location");
              var outing = location.get("location_outing").getAsString();
              var delivery = location.getAsJsonObject("delivery");
              var harvest = trip.getAsJsonObject("last_harvest");
              helper.assertTrue(outing.contains("search_ticks=3600")
                              && outing.contains("friendly=" + friendly)
                              && outing.contains("movement=" + (friendly ? "teleport" : "walk"))
                              && outing.contains("dimension=" + level.dimension().location()),
                      "Record the shared clock, actual destination dimension and movement choice");
              helper.assertTrue(outingMessages(connection) == 1 && outingMessages(intruder) == 0,
                      "Exactly one outing notice reaches the real owner");
              helper.assertTrue(location.has("location_arrived") == friendly && location.has("location_return") == friendly,
                      "Friendly controls both teleport legs of a private order");
              helper.assertTrue(harvest.getAsJsonObject("target").get("x").getAsInt() == target.getX()
                              && harvest.get("backpack_gain").getAsInt() > 0 && !source.matches(level.getBlockState(target)),
                      "Actual target harvest must precede private delivery");
              helper.assertTrue(delivery.get("transferred").getAsInt() == 1
                              && delivery.get("owner_after").getAsInt() - delivery.get("owner_before").getAsInt() == 1
                              && delivery.get("stock_before").getAsInt() - delivery.get("stock_after").getAsInt() == 1
                              && delivery.get("distance_squared").getAsDouble() <= 9,
                      "Private handoff must reconcile both physical inventories");
              if (source.strips()) {
                  helper.assertTrue(trip.has("last_strip") && maid.getMainHandItem().getDamageValue() == 2,
                          "The axe must strip and harvest");
              }
              if (decoyBlock != null) helper.assertTrue(level.getBlockState(decoy).is(decoyBlock),
                      "The other material variant must stay in place");
              LOGGER.info("Private location goal={} item={} destination={} movement={} harvest={} handoff={}",
                      trip.get("goal_id"), itemId, target, outing, harvest, delivery);
          }).thenSucceed();
    }

    private static void reloadLocationData(GameTestHelper helper, AgentGoal goal, String item) {
        var server = helper.getLevel().getServer();
        var level = server.overworld();
        var storage = level.getDataStorage();
        var data = AgentGoalSavedData.get(server);
        var trip = data.locationTrip(goal);
        var search = data.locationSearch(goal, item);
        storage.save();
        var disk = new DimensionDataStorage(server.getWorldPath(LevelResource.ROOT).resolve("data").toFile(),
                server.getFixerUpper(), level.registryAccess());
        String name = "huhutalk_agent_goals";
        var reopened = disk.get(new SavedData.Factory<>(AgentGoalSavedData::new, AgentGoalSavedData::load), name);
        helper.assertTrue(reopened != null && reopened != data && trip.equals(reopened.locationTrip(goal))
                        && reopened.locationSearch(goal, item).ticks() == search.ticks()
                        && reopened.locationSearch(goal, item).notices() == 1,
                "The saved data file must restore trip, clock and owner notice state");
        storage.set(name, reopened);
        LOGGER.info("Reloaded on-disk location data into the running server goal={} trip={} ticks={} notices=1",
                goal.id(), trip, search.ticks());
    }

    private static int outingMessages(ProbeOwner.Connected connection) {
        int count = 0;
        connection.channel().runPendingTasks();
        for (Object packet; (packet = connection.channel().readOutbound()) != null; ) {
            if (packet instanceof ClientboundSystemChatPacket chat
                    && chat.content().getContents() instanceof TranslatableContents translated
                    && translated.getKey().equals("huhutalk.agent.location.outing")) count++;
        }
        return count;
    }

}
