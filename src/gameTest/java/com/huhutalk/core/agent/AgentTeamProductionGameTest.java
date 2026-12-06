package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.GroupChatGameTestAccess;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.block.CropBlock;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentTeamProductionGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 1200)
    public static void nativeTeamProductionDeliversThreeItems(GameTestHelper helper) throws IOException {
        new Trial(helper, true, false).start();
    }

    @GameTest(template = "workflow_empty", batch = "native_acquisition", timeoutTicks = 1200)
    public static void nativeAcquisitionKeepsBatchAndDeliversWithoutModel(GameTestHelper helper) throws IOException {
        new Trial(helper, false, false).start();
    }

    @GameTest(template = "workflow_empty", batch = "explicit_team_assignment", timeoutTicks = 1600)
    public static void explicitGroupAssignmentsDeliverWheatIronAndMilk(GameTestHelper helper) throws IOException {
        new Trial(helper, false, false, false, false, true).start();
    }

    @GameTest(template = "workflow_empty", batch = "seed_to_team_delivery", timeoutTicks = 2400)
    public static void nativeGrassSeedGrowsIntoDeliveredWheat(GameTestHelper helper) throws IOException {
        new Trial(helper, false, true).start();
    }

    @GameTest(template = "workflow_empty", batch = "team_wheat_pause", timeoutTicks = 2400)
    public static void nativeWheatWorkerPausesAndResumes(GameTestHelper helper) throws IOException {
        new Trial(helper, false, true, true, false).start();
    }

    @GameTest(template = "workflow_empty", batch = "team_wheat_pause_expiry", timeoutTicks = 600)
    public static void pausedWheatWorkerExpiresAtOrderDeadline(GameTestHelper helper) throws IOException {
        new Trial(helper, false, true, true, true).start();
    }

    @GameTest(template = "workflow_empty", batch = "team_bucket_pause", timeoutTicks = 1200)
    public static void nativeBucketWorkerPausesAfterPartialProduction(GameTestHelper helper) throws IOException {
        new Trial(helper, false, false, false, false, false, true).start();
    }

    private static final class Trial implements GameTestListener {
        private static final List<String> EXPLICIT_ITEMS =
                List.of("minecraft:wheat", "minecraft:raw_iron", "minecraft:milk_bucket");
        private static final List<Integer> EXPLICIT_COUNTS = List.of(5, 16, 1);
        private static final int WORK_WINDOW_TICKS = 32;
        private record WorkSample(int ownerCount, int backpackCount, int seeds, BlockPos feet) {}
        private record WorkStep(long tick, BlockPos target) {}
        private record WorkWindow(long start, long end, long overlapStart, long overlapEnd) {}

        private final GameTestHelper helper;
        private final ServerLevel level;
        private final ServerPlayer owner;
        private final ProbeOwner.Connected connection;
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.WorldPolicy priorPolicy;
        private final BlockPos origin;
        private final List<EntityMaid> maids = new ArrayList<>();
        private final Map<SocialPolicyStore.Scope, SocialPolicyStore.Restrictions> priorRestrictions =
                new LinkedHashMap<>();
        private final BlockPos crop;
        private final Cow cow;
        private final boolean scripted;
        private final boolean fromGrass;
        private final boolean explicit;
        private final int previousRandomTickSpeed;
        private final BlockPos secondCrop;
        private final BlockPos immature;
        private final BlockPos grass;
        private final List<BlockPos> explicitOre = new ArrayList<>();
        private final List<BlockPos> explicitMatureWheat = new ArrayList<>();
        private final Map<Long, List<WorkSample>> explicitSamples = new LinkedHashMap<>();
        private UUID group;
        private UUID milkWorker;
        private UUID ironDonor;
        private final java.util.Set<String> scriptedGoals = new java.util.HashSet<>();
        private final boolean pauseWheat;
        private final boolean expirePaused;
        private final boolean pauseBuckets;
        private BucketState pausedBuckets;
        private EntityMaid bucketMaid;
        private String bucketGoal;

        private record BucketState(int iron, int carried, int delivered, int credited,
                                   List<GroupTeamDelegation.Audit> receipts) {}
        private EntityMaid wheatMaid;
        private String wheatGoal;
        private UUID order;
        private List<ItemStack> pausedInventory;
        private List<BlockPos> pausedFarmland;
        private long pausedReceipts;

        Trial(GameTestHelper helper, boolean scripted, boolean fromGrass) throws IOException {
            this(helper, scripted, fromGrass, false, false);
        }

        Trial(GameTestHelper helper, boolean scripted, boolean fromGrass, boolean pauseWheat, boolean expirePaused) throws IOException {
            this(helper, scripted, fromGrass, pauseWheat, expirePaused, false);
        }

        Trial(GameTestHelper helper, boolean scripted, boolean fromGrass, boolean pauseWheat, boolean expirePaused,
              boolean explicit) throws IOException {
            this(helper, scripted, fromGrass, pauseWheat, expirePaused, explicit, false);
        }

        Trial(GameTestHelper helper, boolean scripted, boolean fromGrass, boolean pauseWheat, boolean expirePaused,
              boolean explicit, boolean pauseBuckets) throws IOException {
            this.helper = helper;
            this.pauseBuckets = pauseBuckets;
            this.explicit = explicit;
            this.pauseWheat = pauseWheat;
            this.expirePaused = expirePaused;
            origin = new BlockPos(pauseBuckets ? 834104 : explicit ? 833592 : expirePaused ? 833080 : pauseWheat ? 832568 : 832056, 234, 832056);
            crop = origin.offset(2, 0, -2);
            secondCrop = crop.east();
            immature = crop.north();
            grass = crop.west();
            this.scripted = scripted;
            this.fromGrass = fromGrass;
            level = helper.getLevel();
            var rule = level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_RANDOMTICKING);
            previousRandomTickSpeed = rule.get();
            if (fromGrass || explicit) rule.set(512, level.getServer());
            var chunks = new AgentGameTestCleanup(helper, () -> null, () -> null, () -> null, () -> null);
            for (int x = (origin.getX() - 5) >> 4; x <= (origin.getX() + 7) >> 4; x++) {
                for (int z = (origin.getZ() - 5) >> 4; z <= (origin.getZ() + 5) >> 4; z++) {
                    chunks.holdEntityTickingChunk(x, z);
                }
            }
            for (int x = -5; x <= 7; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                for (int y = 0; y < 3; y++) {
                    level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
            if (fromGrass) {
                level.setBlockAndUpdate(crop.below(), Blocks.WATER.defaultBlockState());
                for (int x = -5; x <= 6; x++) for (int z = -4; z <= 4; z++) {
                    if (Math.abs(x) + Math.abs(z) < 2) continue;
                    var plant = origin.offset(x, 0, z);
                    if (!plant.equals(crop)) {
                        level.setBlockAndUpdate(plant.below(), Blocks.DIRT.defaultBlockState());
                        if (x <= 0) level.setBlockAndUpdate(plant, Blocks.SHORT_GRASS.defaultBlockState());
                    }
                }
            } else {
                level.setBlockAndUpdate(crop.below(), Blocks.FARMLAND.defaultBlockState());
                level.setBlockAndUpdate(crop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
            }
            if (!scripted && !fromGrass && !explicit) {
                level.setBlockAndUpdate(secondCrop.below(), Blocks.FARMLAND.defaultBlockState());
                level.setBlockAndUpdate(secondCrop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
                level.setBlockAndUpdate(immature.below(), Blocks.FARMLAND.defaultBlockState());
                level.setBlockAndUpdate(immature, Blocks.WHEAT.defaultBlockState());
                level.setBlockAndUpdate(grass.below(), Blocks.DIRT.defaultBlockState());
                level.setBlockAndUpdate(grass, Blocks.SHORT_GRASS.defaultBlockState());
            }
            level.setBlockAndUpdate(origin.offset(0, 0, 2), Blocks.CRAFTING_TABLE.defaultBlockState());
            cow = EntityType.COW.create(level);
            cow.setNoAi(true);
            cow.setPos(origin.getX() + 2.5, origin.getY(), origin.getZ() + .5);
            if (!fromGrass && !pauseBuckets) helper.assertTrue(level.addFreshEntity(cow), "Native cow must spawn");
            connection = ProbeOwner.connect(level, origin);
            owner = connection.player();
            owner.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            policy = SpaceService.socialPolicy(level.getServer());
            priorPolicy = policy.world();
            var activity = new SocialPolicyStore.ActivityPermissions(true, true);
            policy.setWorld(priorPolicy.withActivity(SocialPolicyStore.Activity.ACTIVE)
                    .withFreeWorld(true).withActivityPermissions(activity));
            for (int z : new int[]{-2, 0, 2}) {
                var maid = new EntityMaid(level);
                maid.setPos(origin.getX() - 1.5, origin.getY(), origin.getZ() + z + .5);
                maid.setTame(true, true);
                maid.setOwnerUUID(owner.getUUID());
                maid.setHomeModeEnable(false);
                maid.setTask(TaskManager.getIdleTask());
                maid.setPersistenceRequired();
                maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                if (!scripted && !fromGrass && (!explicit || z == 2)) {
                    maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.IRON_INGOT, pauseBuckets ? 9 : 3), false);
                }
                maid.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.OAK_PLANKS, 2), false);
                if (fromGrass || explicit && z == -2) {
                    maid.getAvailableBackpackInv().insertItem(2, new ItemStack(Items.WOODEN_HOE), false);
                }
                // Sticks are also hostile loot, so dispatch requires a hunt-capable loadout
                // even though these workers obtain sticks via the plank recipe.
                maid.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                maid.getAvailableBackpackInv().setStackInSlot(3, new ItemStack(Items.IRON_AXE));
                var scope = new SocialPolicyStore.Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
                var restrictions = policy.maidRestrictions(scope);
                priorRestrictions.put(scope, restrictions);
                policy.setMaidRestrictions(scope, restrictions.withActivityPermissions(activity));
                helper.assertTrue(level.addFreshEntity(maid), "Eligible phone-equipped maid must spawn");
                maids.add(maid);
            }
            if (explicit) {
                maids.get(0).setCustomName(net.minecraft.network.chat.Component.literal("Field Worker"));
                maids.get(1).setCustomName(net.minecraft.network.chat.Component.literal("Ore Worker"));
                maids.get(2).setCustomName(net.minecraft.network.chat.Component.literal("Dairy Worker"));
                maids.get(1).getAvailableBackpackInv().setStackInSlot(4, new ItemStack(Items.IRON_PICKAXE));
                prepareExplicitWorksites();
            }
        }

        private void prepareExplicitWorksites() {
            level.setBlockAndUpdate(origin.offset(0, -1, -3), Blocks.WATER.defaultBlockState());
            for (int x = -4; x <= 3; x++) {
                for (int z = -5; z <= -2; z++) {
                    var target = origin.offset(x, 0, z);
                    if (target.equals(crop) || target.below().equals(origin.offset(0, -1, -3))) continue;
                    level.setBlockAndUpdate(target.below(), Blocks.DIRT.defaultBlockState());
                    if (x < 0) level.setBlockAndUpdate(target, Blocks.SHORT_GRASS.defaultBlockState());
                }
            }
            for (var target : List.of(crop, secondCrop, origin.offset(-1, 0, -2), origin.offset(1, 0, -2))) {
                level.setBlockAndUpdate(target.below(), Blocks.FARMLAND.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.FarmBlock.MOISTURE, 7));
                level.setBlockAndUpdate(target, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
                explicitMatureWheat.add(target);
            }
            for (int x : new int[]{1, 3, 5, 7}) {
                for (int z : new int[]{-1, 1, 3, 5}) {
                    var target = origin.offset(x, 0, z);
                    level.setBlockAndUpdate(target, Blocks.IRON_ORE.defaultBlockState());
                    explicitOre.add(target);
                }
            }
        }

        void start() {
            helper.testInfo.addListener(this);
            if (explicit) helper.onEachTick(this::sampleExplicitWork);
            var members = maids.stream().map(maid ->
                    Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)))).toList();
            var sequence = helper.startSequence().thenIdle(5)
                    .thenWaitUntil(() -> GroupChatGameTestAccess.requireCommissionContacts(helper, owner, members))
                    .thenExecute(() -> createGroup(members))
                    .thenExecute(this::verifyNativeYield).thenExecute(this::delegate)
                    .thenIdle(20).thenExecute(this::verifyWaitingAndRelease);
            if (pauseBuckets) {
                sequence.thenWaitUntil(this::pauseBucketWorker).thenIdle(60)
                        .thenExecute(this::verifyPausedBucketsAndResume)
                        .thenWaitUntil(this::verifyFinishedBuckets)
                        .thenIdle(40).thenExecute(this::verifyFinishedBuckets).thenSucceed();
                return;
            }
            if (fromGrass) sequence.thenWaitUntil(this::bind);
            if (expirePaused) {
                sequence.thenExecute(this::pauseWheatWorker).thenExecute(() -> {
                    long now = level.getServer().overworld().getGameTime();
                    GroupChatGameTestAccess.setTeamDeadline(owner, group, now + 20);
                }).thenIdle(20).thenExecute(this::verifyExpired).thenIdle(40)
                        .thenExecute(this::verifyExpired).thenSucceed();
                return;
            }
            if (pauseWheat) sequence.thenExecute(this::pauseWheatWorker).thenIdle(100)
                    .thenWaitUntil(this::verifyPausedAndResume);
            if (fromGrass) sequence.thenWaitUntil(this::verifyBucketBeforeCow)
                    .thenExecute(() -> helper.assertTrue(level.addFreshEntity(cow), "Native cow must spawn"));
            sequence.thenWaitUntil(() -> {
                if (scripted) bindScriptedWorkers();
                if (explicit) {
                    var status = GroupTeamDelegation.status(owner, group);
                    helper.assertTrue(status.state().equals("completed"),
                            "Waiting for bound deliveries: " + status.delivered());
                } else delivered();
            });
            if (explicit) sequence.thenExecute(this::verifyExplicitDelivery);
            sequence.thenSucceed();
        }

        private void createGroup(List<Actor> members) {
            try {
                var response = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.CREATE, null, 0, "Team work", members));
                helper.assertTrue(response.status() == Status.OK && !response.groups().isEmpty(),
                        "Authenticated group creation failed: " + response.status());
                group = response.groups().getFirst().id();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private AgentGoalService.TeamControlResult control(ServerPlayer player, UUID orderId, String goal,
                                                           boolean pause) {
            return AgentGoalService.controlTeamWorker(player, group, orderId, wheatMaid.getUUID(), goal, pause);
        }

        private void pauseWheatWorker() {
            var status = GroupTeamDelegation.teamStatus(owner, group);
            order = status.order();
            var wheat = status.assignments().stream().filter(a -> a.item().equals("minecraft:wheat"))
                    .findFirst().orElseThrow();
            wheatGoal = wheat.goal();
            wheatMaid = maids.stream().filter(maid -> maid.getUUID().equals(wheat.maid())).findFirst().orElseThrow();
            var result = AgentGoalService.TeamControlResult.DENIED;
            try (var visitor = ProbeOwner.connectWithoutWorldJoin(level, origin)) {
                helper.assertTrue(control(visitor.player(), order, wheatGoal, true) == result,
                        "An online non-owner cannot pause the member");
                verifyChatControls(visitor.player(), false);
            }
            helper.assertTrue(control(owner, UUID.randomUUID(), wheatGoal, true) == result
                            && control(owner, order, wheatGoal + "/old", true) == result,
                    "Wrong order and stale goal IDs must be rejected");
            var server = level.getServer();
            var goal = AgentGoalService.goalFor(server, wheatMaid.getUUID());
            var context = AgentGoalService.backgroundContext(server, wheatMaid.getUUID(), wheatGoal).orElseThrow();
            verifyRegisteredMaterialBusy(server);
            var phone = new HuhuTalkChatCallback(wheatMaid.getAiChatManager(), new ArrayList<>(), owner,
                    MaidStableIdHelper.getOrCreateStableId(wheatMaid), false, null, true) {};
            phone.enableAgentGoal("检查小麦进度");
            var before = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("goal");
            helper.assertTrue(control(owner, order, wheatGoal, true) == AgentGoalService.TeamControlResult.PAUSED
                            && control(owner, order, wheatGoal, true) == AgentGoalService.TeamControlResult.PAUSED,
                    "The wheat member must pause idempotently");
            verifyChatControls(null, true);
            helper.assertTrue(AgentGoalService.backgroundContext(server, wheatMaid.getUUID(), wheatGoal).isEmpty()
                            && !AgentGoalService.beginTeamProduction(context, "minecraft:iron_ingot", 4),
                    "A late production submission must reject a context captured before pause");
            var data = AgentGoalSavedData.get(server);
            var savedWhilePaused = data.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess());
            var paused = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("goal");
            helper.assertTrue(before != null && paused != null && "paused".equals(paused.get("status").getAsString())
                            && wheatGoal.equals(paused.get("id").getAsString())
                            && before.get("contract").equals(paused.get("contract"))
                            && before.get("progress").equals(paused.get("progress")),
                    "Owner observation must show paused with the same wheat goal, contract and verified progress");
            var target = wheatMaid.blockPosition();
            var rejected = JsonParser.parseString(AgentGoalService.navigate(phone, wheatGoal,
                    target.getX(), target.getY(), target.getZ())).getAsJsonObject();
            var cancelled = JsonParser.parseString(AgentGoalService.cancel(phone, wheatGoal)).getAsJsonObject();
            helper.assertTrue(!rejected.get("ok").getAsBoolean() && !cancelled.get("ok").getAsBoolean()
                            && GroupTeamDelegation.permits(server, wheatGoal, wheatMaid.getUUID())
                            && !AgentGoalService.teamWorkerProgress(server, wheatMaid.getUUID(), wheatGoal).terminal()
                            && data.isPaused(wheatMaid.getUUID(), wheatGoal)
                            && savedWhilePaused.equals(data.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess())),
                    "Observation and rejected private actions must leave the authorized paused assignment unchanged");
            var loaded = AgentGoalSavedData.load(savedWhilePaused, level.registryAccess());
            var stored = loaded.get(wheatMaid.getUUID());
            helper.assertTrue(loaded.isPaused(wheatMaid.getUUID(), wheatGoal)
                            && !loaded.isPaused(wheatMaid.getUUID(), wheatGoal + "/old")
                            && stored.id().equals(goal.id()) && stored.ownerUuid().equals(goal.ownerUuid())
                            && stored.stableId().equals(goal.stableId()) && stored.dimension().equals(goal.dimension())
                            && stored.contract().equals(goal.contract()) && stored.baseline().equals(goal.baseline())
                            && stored.planningBudget().equals(goal.planningBudget())
                            && stored.deliveries().equals(goal.deliveries()),
                    "SavedData must round-trip the paused assignment and its progress");
            pausedInventory = backpack();
            pausedFarmland = farmland();
            pausedReceipts = receipts();
        }

        private void pauseBucketWorker() {
            var status = GroupTeamDelegation.teamStatus(owner, group);
            var assignment = status.assignments().stream().filter(a -> a.item().equals("minecraft:bucket"))
                    .findFirst().orElse(null);
            helper.assertTrue(assignment != null, "Waiting for a native bucket assignment");
            order = status.order();
            bucketGoal = assignment.goal();
            bucketMaid = maids.stream().filter(maid -> maid.getUUID().equals(assignment.maid())).findFirst().orElseThrow();
            var state = bucketState();
            int made = state.carried() + state.delivered();
            helper.assertTrue(made > 0 && made < 3 && state.iron() == 9 - 3 * made
                            && bucketCraftCount(state) == made,
                    "Waiting for partial native bucket production: " + state);
            helper.assertTrue(AgentGoalService.controlTeamWorker(owner, group, order, bucketMaid.getUUID(), bucketGoal, true) == AgentGoalService.TeamControlResult.PAUSED,
                    "The original bucket worker must accept pause after a completed craft");
            pausedBuckets = bucketState();
        }

        private BucketState bucketState() {
            var status = GroupTeamDelegation.teamStatus(owner, group);
            int credited = status.audit().stream().filter(row -> bucketGoal.equals(row.request())
                            && "delivered".equals(row.phase()) && row.detail().startsWith("minecraft:bucket x"))
                    .mapToInt(row -> Integer.parseInt(row.detail().substring("minecraft:bucket x".length()))).sum();
            return new BucketState(AgentGoalDelivery.count(bucketMaid, "minecraft:iron_ingot"),
                    AgentGoalDelivery.count(bucketMaid, "minecraft:bucket"), owner.getInventory().countItem(Items.BUCKET),
                    credited, status.audit().stream().filter(row -> bucketMaid.getUUID().equals(row.maid())
                            && "native_receipt".equals(row.phase())).toList());
        }

        private int bucketCraftCount(BucketState state) {
            int count = 0;
            for (var receipt : state.receipts()) {
                if (receipt.detail() == null || !receipt.detail().startsWith("{")) continue;
                var result = JsonParser.parseString(receipt.detail()).getAsJsonObject();
                if (result.has("interaction") && "craft".equals(result.get("interaction").getAsString())
                        && result.has("result") && result.get("result").isJsonObject()) {
                    result = result.getAsJsonObject("result");
                }
                if (!result.has("recipe") || !"minecraft:bucket".equals(result.get("recipe").getAsString())
                        || !"crafted".equals(result.get("status").getAsString())
                        || !bucketGoal.equals(result.get("goal_id").getAsString())) continue;
                int iron = 0;
                for (var consumed : result.getAsJsonArray("consumed")) {
                    var input = consumed.getAsJsonObject();
                    helper.assertTrue("minecraft:iron_ingot".equals(input.get("item").getAsString()),
                            "The original bucket recipe must consume iron ingots");
                    iron += input.get("count").getAsInt();
                }
                int output = result.getAsJsonObject("result").get("count").getAsInt();
                helper.assertTrue(output == 1 && iron == 3, "Each native craft must exchange three ingots for one bucket");
                count += output;
            }
            return count;
        }

        private void verifyPausedBucketsAndResume() {
            helper.assertTrue(pausedBuckets.equals(bucketState())
                            && bucketGoal.equals(GroupTeamDelegation.status(owner, group).assignments().get(bucketMaid.getUUID()))
                            && AgentGoalService.isPaused(level.getServer(), bucketMaid.getUUID(), bucketGoal),
                    "Pause must preserve the bucket assignment, materials, output, delivery and native receipts");
            helper.assertTrue(AgentGoalService.controlTeamWorker(owner, group, order, bucketMaid.getUUID(), bucketGoal, false) == AgentGoalService.TeamControlResult.RESUMED,
                    "The owner must resume the original bucket assignment");
        }

        private void verifyFinishedBuckets() {
            var status = GroupTeamDelegation.status(owner, group);
            var state = bucketState();
            helper.assertTrue(status.state().equals("completed") && state.iron() == 0 && state.carried() == 0
                            && state.delivered() == 3 && state.credited() == 3 && bucketCraftCount(state) == 3
                            && state.receipts().containsAll(pausedBuckets.receipts())
                            && maids.stream().mapToInt(maid -> AgentGoalDelivery.count(maid, "minecraft:iron_ingot")).sum() == 18
                            && maids.stream().noneMatch(AgentAnimalAction::hasBucket),
                    "Resume must complete only the remaining crafts and deliver exactly three buckets: " + state);
        }

        private void verifyChatControls(ServerPlayer visitor, boolean paused) {
            try {
                if (visitor != null) {
                    helper.assertTrue(GroupTeamDelegation.chatOrder(visitor, group) == null
                                    && !GroupTeamDelegation.endChatOrder(visitor, group, order, false),
                            "A non-owner cannot see or clear the task through chat controls");
                    helper.assertTrue(!GroupTeamDelegation.endChatOrder(owner, group, UUID.randomUUID(), false),
                            "A stale order ID cannot clear the current task");
                }
                var chat = GroupTeamDelegation.chatOrder(owner, group);
                helper.assertTrue(chat != null && chat.id().equals(order) && chat.workers().stream()
                                .anyMatch(worker -> worker.entity().equals(wheatMaid.getUUID())
                                        && worker.goal().equals(wheatGoal) && worker.paused() == paused),
                        "The chat snapshot must show the current assignment and its saved pause state");
            } catch (IOException failure) {
                throw new AssertionError("Could not read chat task controls", failure);
            }
        }

        private void verifyRegisteredMaterialBusy(net.minecraft.server.MinecraftServer server) {
            try {
                var getState = AgentGoalService.class.getDeclaredMethod("state", net.minecraft.server.MinecraftServer.class);
                getState.setAccessible(true);
                var state = getState.invoke(null, server);
                var field = state.getClass().getDeclaredField("materialRuns");
                field.setAccessible(true);
                var runs = (java.util.Map<?, ?>) field.get(state);
                if (runs.containsKey(wheatMaid.getUUID())) {
                    helper.assertTrue(control(owner, order, wheatGoal, true) == AgentGoalService.TeamControlResult.BUSY,
                            "An existing material run must block pause");
                    throw new IllegalStateException("Expected a safe wheat setup before the material probe");
                }
                var ctx = AgentGoalService.backgroundContext(server, wheatMaid.getUUID(), wheatGoal).orElseThrow();
                helper.assertTrue(AgentGoalService.beginTeamProduction(ctx, "minecraft:iron_ingot", 4),
                        "The material probe must register through the real production entry");
                var registered = runs.get(wheatMaid.getUUID());
                var before = backpack();
                long beforeReceipts = receipts();
                try {
                    helper.assertTrue(control(owner, order, wheatGoal, true) == AgentGoalService.TeamControlResult.BUSY
                                    && !AgentGoalService.isPaused(server, wheatMaid.getUUID(), wheatGoal)
                                    && runs.get(wheatMaid.getUUID()) == registered && receipts() == beforeReceipts
                                    && inventoryMatches(before, backpack()),
                            "Busy must preserve the registered run, inventory and receipts");
                } finally {
                    // The probe has never ticked, so it has no physical action or item to unwind.
                    runs.remove(wheatMaid.getUUID(), registered);
                }
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }

        private boolean inventoryMatches(List<ItemStack> expected, List<ItemStack> current) {
            return current.size() == expected.size() && java.util.stream.IntStream.range(0, current.size())
                    .allMatch(i -> ItemStack.matches(expected.get(i), current.get(i)));
        }

        private List<ItemStack> backpack() {
            var bag = wheatMaid.getAvailableBackpackInv();
            return java.util.stream.IntStream.range(0, bag.getSlots())
                    .mapToObj(i -> bag.getStackInSlot(i).copy()).toList();
        }

        private List<BlockPos> farmland() {
            return BlockPos.betweenClosedStream(origin.offset(-5, -1, -4), origin.offset(6, -1, 4))
                    .filter(pos -> level.getBlockState(pos).is(Blocks.FARMLAND)).map(BlockPos::immutable).toList();
        }

        private long receipts() {
            return GroupTeamDelegation.teamStatus(owner, group).audit().stream()
                    .filter(row -> wheatMaid.getUUID().equals(row.maid()) && "native_receipt".equals(row.phase())).count();
        }

        private void verifyPausedAndResume() {
            helper.assertTrue(inventoryMatches(pausedInventory, backpack()) && farmland().equals(pausedFarmland) && receipts() == pausedReceipts,
                    "Paused worker must not consume items, till soil or add receipts");
            helper.assertTrue(wheatGoal.equals(GroupTeamDelegation.status(owner, group).assignments()
                            .get(wheatMaid.getUUID())), "Paused member must retain the original assignment");
            helper.assertTrue(owner.getInventory().countItem(Items.STICK) == 1,
                    "Another team member must physically deliver during the pause");
            helper.assertTrue(control(owner, order, wheatGoal, false) == AgentGoalService.TeamControlResult.RESUMED
                            && control(owner, order, wheatGoal, false) == AgentGoalService.TeamControlResult.RESUMED,
                    "Resume must be idempotent for the same goal");
            verifyChatControls(null, false);
        }

        private void verifyExpired() {
            helper.assertTrue(control(owner, order, wheatGoal, false) == AgentGoalService.TeamControlResult.EXPIRED
                            && !AgentGoalService.isPaused(level.getServer(), wheatMaid.getUUID(), wheatGoal)
                            && inventoryMatches(pausedInventory, backpack()) && receipts() == pausedReceipts,
                    "The hard deadline must expire the original goal without resuming work");
        }

        private void verifyBucketBeforeCow() {
            var evidence = GroupTeamDelegation.teamStatus(owner, group);
            var maid = maids.stream().filter(entity -> entity.getUUID().equals(milkWorker)).findFirst().orElseThrow();
            verifyBucketInputs(evidence.audit());
            helper.assertTrue(AgentAnimalAction.hasBucket(maid) && level.getEntity(cow.getUUID()) == null,
                    "Milk worker must craft the bucket before a cow is present. Assignments: " + evidence.assignments()
                            + ", recent audit: " + evidence.audit().reversed().stream().limit(8).toList());
            traceBucket(evidence.audit());
        }

        private boolean receivedIron(GroupTeamDelegation.Audit row) {
            if (!milkWorker.equals(row.maid()) || !"native_receipt".equals(row.phase())
                    || !"team_handoff".equals(row.request())) return false;
            var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
            return "minecraft:iron_ingot".equals(detail.get("item").getAsString())
                    && ironDonor.toString().equals(detail.get("from").getAsString());
        }

        private boolean craftedMilkBucket(GroupTeamDelegation.Audit row) {
            if (!milkWorker.equals(row.maid()) || !"native_receipt".equals(row.phase())
                    || row.detail() == null || !row.detail().startsWith("{")) return false;
            var detail = JsonParser.parseString(row.detail()).getAsJsonObject();
            if (!"craft".equals(row.request())) {
                if (!detail.has("interaction") || !"craft".equals(detail.get("interaction").getAsString())
                        || !detail.has("result") || !detail.get("result").isJsonObject()) return false;
                detail = detail.getAsJsonObject("result");
            }
            return detail.has("status") && "crafted".equals(detail.get("status").getAsString())
                    && "minecraft:bucket".equals(detail.getAsJsonObject("result").get("id").getAsString());
        }

        private void verifyBucketInputs(List<GroupTeamDelegation.Audit> audit) {
            var moves = audit.stream().filter(this::receivedIron).toList();
            int moved = moves.stream().mapToInt(row ->
                    JsonParser.parseString(row.detail()).getAsJsonObject().get("count").getAsInt()).sum();
            helper.assertTrue(moved == 3 && audit.stream().anyMatch(row -> milkWorker.equals(row.maid())
                            && "material_requested".equals(row.phase()) && row.detail().startsWith("minecraft:iron_ingot x")
                            && row.tick() <= moves.getFirst().tick()),
                    "Expected three reserved iron ingots from " + ironDonor + " to " + milkWorker
                            + ", moved=" + moved + ", recent audit: " + audit.reversed().stream().limit(12).toList());
        }

        private void traceBucket(List<GroupTeamDelegation.Audit> audit) {
            com.mojang.logging.LogUtils.getLogger().info("Team bucket fixture donor={} recipient={} events={}",
                    ironDonor, milkWorker, audit.stream().filter(row -> receivedIron(row) || craftedMilkBucket(row)).toList());
        }

        private void verifyNativeYield() {
            var maid = maids.getFirst();
            var original = MaidSpacePublishing.observeGroupActivity(maid);
            var activity = UUID.randomUUID();
            helper.assertTrue(MaidPicnicMovement.holdMining(maid, activity, original), "Mining must acquire the task");
            maid.startSleeping(maid.blockPosition());
            helper.assertTrue(MaidPicnicMovement.pauseForNativeMovement(maid, activity)
                    && !MaidPicnicMovement.hasNewPriority(maid, activity, original), "Sleep must preserve mining consent");
            maid.stopSleeping();
            helper.assertTrue(MaidPicnicMovement.holdMining(maid, activity, original), "Mining must resume on waking");
            maid.setOrderedToSit(true);
            helper.assertTrue(MaidPicnicMovement.hasNewPriority(maid, activity, original)
                    && !MaidPicnicMovement.pauseForNativeMovement(maid, activity), "Sitting order must take priority");
            MaidPicnicMovement.release(maid, activity, original, false);
            maid.setOrderedToSit(false);
        }

        private void delegate() {
            try {
                maids.forEach(maid -> maid.setOrderedToSit(true));
                String text = "【不限感知】带回小麦 x" + (scripted || fromGrass ? 1 : 2) + "、牛奶桶 x1、木棍 x1";
                if (pauseBuckets) text = "【不限感知】带回桶 x3";
                List<com.huhutalk.common.chat.GroupChat.Mention> mentions = List.of();
                if (explicit) {
                    var actor = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maids.get(1))));
                    String prefix = "Field Worker种" + EXPLICIT_COUNTS.get(0) + " 小麦，";
                    var member = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                            Action.LIST, null, 0, "", List.of())).groups().stream()
                            .filter(row -> row.id().equals(group)).findFirst().orElseThrow().member(actor);
                    text = prefix + com.huhutalk.common.chat.GroupChat.mentionText(member)
                            + " 采" + EXPLICIT_COUNTS.get(1) + " 铁，Dairy Worker挤奶";
                    mentions = List.of(new com.huhutalk.common.chat.GroupChat.Mention(actor, prefix.length()));
                }
                var reply = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        explicit ? Action.SEND_MENTIONS : Action.SEND, group, 0, text, List.of(), null, null, mentions));
                helper.assertTrue(reply.status() == Status.OK && GroupTeamDelegation.status(owner, group) != null,
                        "Authenticated group send must install a parent delegation: " + reply.status());
            } catch (IOException | IllegalArgumentException failure) {
                helper.fail("Group commission intake failed: " + failure.getMessage());
            }
        }

        private void verifyWaitingAndRelease() {
            var status = GroupTeamDelegation.teamStatus(owner, group);
            helper.assertTrue(status.terminal().isEmpty() && status.assignments().isEmpty() && status.modelCalls() == 0,
                    "Accepted commission must wait while the maids are ordered to sit");
            helper.assertTrue(maids.stream().allMatch(maid -> maid.isOrderedToSit()
                            && maid.getTask() == TaskManager.getIdleTask()),
                    "Waiting must preserve each player's sitting order and native task");
            maids.forEach(maid -> maid.setOrderedToSit(false));
        }

        private void bind() {
            var status = GroupTeamDelegation.status(owner, group);
            if (status.assignments().size() != 3) {
                var detail = GroupTeamDelegation.teamStatus(owner, group);
                helper.fail("Waiting for three independent assignments. Active items: "
                        + detail.assignments().stream().map(a -> a.item()).limit(3).toList()
                        + ", tick: " + level.getGameTime());
            }
            if (fromGrass) {
                var assignments = GroupTeamDelegation.teamStatus(owner, group).assignments();
                milkWorker = assignments.stream().filter(a -> a.item().equals("minecraft:milk_bucket"))
                        .findFirst().orElseThrow().maid();
                String donorItem = "minecraft:stick";
                ironDonor = assignments.stream().filter(a -> a.item().equals(donorItem))
                        .findFirst().orElseThrow().maid();
                var donor = maids.stream().filter(maid -> maid.getUUID().equals(ironDonor)).findFirst().orElseThrow();
                var bag = donor.getAvailableBackpackInv();
                if (pauseWheat) {
                    helper.assertTrue(bag.insertItem(0, new ItemStack(Items.IRON_INGOT, 1), false).isEmpty()
                                    && bag.insertItem(4, new ItemStack(Items.IRON_INGOT, 2), false).isEmpty(),
                            "The assigned donor must hold all three bucket inputs in two slots");
                } else {
                    helper.assertTrue(bag.insertItem(0, new ItemStack(Items.IRON_INGOT, 3), false).isEmpty(),
                            "The assigned donor must hold all three bucket inputs");
                }
            }
        }

        private void bindScriptedWorkers() {
            for (var assignment : GroupTeamDelegation.teamStatus(owner, group).assignments()) {
                if (scriptedGoals.contains(assignment.goal())
                        || GroupTeamDelegation.isSupplyWorker(level.getServer(), assignment.goal(), assignment.maid())) continue;
                var maid = maids.stream().filter(member -> member.getUUID().equals(assignment.maid()))
                        .findFirst().orElseThrow();
                if (assignment.item().equals("minecraft:milk_bucket")) milkWorker = assignment.maid();
                if (assignment.item().equals("minecraft:stick") && ironDonor == null) {
                    var bag = maid.getAvailableBackpackInv();
                    helper.assertTrue(bag.insertItem(0, new ItemStack(Items.IRON_INGOT, 1), false).isEmpty()
                                    && bag.insertItem(4, new ItemStack(Items.IRON_INGOT, 2), false).isEmpty(),
                            "The assigned donor must hold all three bucket inputs in two slots");
                    ironDonor = assignment.maid();
                }
                String goal = assignment.goal();
                helper.assertTrue(AgentDecisionLoop.bindGameTestTransport(level.getServer(), assignment.maid(), goal,
                        (manager, request, complete, fail, callback) -> complete.accept(choose(maid, goal))),
                        "Each worker must use its own planning callback");
                scriptedGoals.add(goal);
                com.mojang.logging.LogUtils.getLogger().info("Team fixture assignment worker={} goal={} item={} tick={}",
                        assignment.maid(), goal, assignment.item(), level.getGameTime());
            }
        }

        private String choose(EntityMaid maid, String id) {
            var goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            String item = goal.contract().requirements().getFirst().itemId();
            var snapshot = AgentGoalService.captureForPlanning(level.getServer(), maid.getUUID(), id).orElseThrow();
            var facts = com.google.gson.JsonParser.parseString(snapshot.observationJson()).getAsJsonObject();
            var action = new com.google.gson.JsonObject();
            action.addProperty("action", "wait");
            switch (item) {
                case "minecraft:wheat" -> {
                    if (level.isEmptyBlock(crop)) break;
                    helper.assertTrue(facts.getAsJsonArray("observed_crops").asList().stream()
                            .anyMatch(row -> row.getAsJsonObject().get("mature").getAsBoolean()),
                            "Planner must observe real mature wheat");
                    reach(action, "harvest_crop", crop);
                }
                case "minecraft:milk_bucket" -> {
                    if (AgentAnimalAction.hasBucket(maid)) {
                        helper.assertTrue(facts.getAsJsonArray("observed_animals").asList().stream()
                                .anyMatch(row -> cow.getUUID().toString().equals(
                                        row.getAsJsonObject().get("entity_uuid").getAsString())),
                                "Planner must observe the real cow UUID");
                        reach(action, "milk", cow.blockPosition());
                        action.addProperty("entity_uuid", cow.getUUID().toString());
                    } else if (facts.getAsJsonObject("craftable").getAsJsonArray("recipes").asList().stream()
                            .anyMatch(row -> "minecraft:bucket".equals(row.getAsJsonObject().get("recipe").getAsString()))) {
                        action.addProperty("action", "craft");
                        action.addProperty("recipe", "minecraft:bucket");
                    } else {
                        action.addProperty("action", "request_material");
                        action.addProperty("item", "minecraft:iron_ingot");
                        action.addProperty("quantity", 3);
                    }
                }
                case "minecraft:stick" -> {
                    if (facts.getAsJsonObject("craftable").getAsJsonArray("recipes").asList().stream()
                            .anyMatch(row -> "minecraft:stick".equals(row.getAsJsonObject().get("recipe").getAsString()))) {
                        helper.assertTrue(facts.getAsJsonArray("production_recipes").asList().stream().anyMatch(row ->
                                "minecraft:stick".equals(row.getAsJsonObject().get("recipe").getAsString())),
                                "Planner must see the live stick recipe");
                        action.addProperty("action", "craft");
                        action.addProperty("recipe", "minecraft:stick");
                    }
                }
                default -> throw new IllegalStateException("Unexpected assignment " + item);
            }
            return action.toString();
        }

        private void reach(com.google.gson.JsonObject action, String interaction, BlockPos position) {
            action.addProperty("action", "reach_interact");
            action.addProperty("interaction", interaction);
            action.addProperty("x", position.getX());
            action.addProperty("y", position.getY());
            action.addProperty("z", position.getZ());
        }

        private void delivered() {
            var status = GroupTeamDelegation.status(owner, group);
            helper.assertTrue(status.state().equals("completed"), "Waiting for actual player handoff: "
                    + status.state() + ", delivered=" + status.delivered()
                    + ", active=" + GroupTeamDelegation.teamStatus(owner, group).assignments().stream()
                            .map(GroupTeamDelegation.AssignmentStatus::item).limit(3).toList()
                    + ", tick=" + level.getGameTime());
            if (scripted) {
                var evidence = GroupTeamDelegation.teamStatus(owner, group);
                for (String item : List.of("minecraft:wheat", "minecraft:milk_bucket", "minecraft:stick")) {
                    var delivery = evidence.audit().stream().filter(row -> "delivered".equals(row.phase())
                            && (item + " x1").equals(row.detail())).findFirst();
                    helper.assertTrue(delivery.isPresent(), "Missing scripted handoff: " + item);
                    var work = requireWorkReceipt(evidence.audit(), delivery.orElseThrow(), item);
                    if ("minecraft:milk_bucket".equals(item)) {
                        var milk = JsonParser.parseString(work.detail()).getAsJsonObject().getAsJsonObject("result");
                        helper.assertTrue(milkWorker.equals(delivery.orElseThrow().maid())
                                        && milk.get("empty_buckets_used").getAsInt() == 1
                                        && milk.get("milk_buckets_added").getAsInt() == 1
                                        && milk.get("empty_buckets_after").getAsInt() == 0,
                                "The assigned milk worker must exchange exactly one empty bucket for one milk bucket");
                    }
                }
                verifyBucketInputs(evidence.audit());
                helper.assertTrue(evidence.audit().stream().filter(this::craftedMilkBucket).count() == 1,
                        "The supplied milk worker must craft exactly one bucket. Recent audit: "
                                + evidence.audit().reversed().stream().limit(12).toList());
                traceBucket(evidence.audit());
            } else {
                var evidence = GroupTeamDelegation.teamStatus(owner, group);
                helper.assertTrue(evidence.modelCalls() == 0, "Native batch must need no model requests");
                if (fromGrass) {
                    helper.assertTrue(evidence.audit().stream().anyMatch(row -> "native_receipt".equals(row.phase())
                                    && row.detail().contains("grass broken by hand")
                                    && row.detail().contains("\"item\":\"minecraft:wheat_seeds\"")),
                            "Native grass loot must yield an actual seed");
                    helper.assertTrue(evidence.audit().stream().anyMatch(row -> "native_receipt".equals(row.phase())
                                    && row.detail().contains("\"status\":\"confirmed\"")
                                    && row.detail().contains("Block{minecraft:wheat}[age=0]")
                                    && row.detail().contains("\"item\":\"minecraft:wheat_seeds\"")),
                            "A native planting receipt must confirm the consumed seed and new crop");
                } else {
                    helper.assertTrue(level.isEmptyBlock(secondCrop) && level.getBlockState(immature).is(Blocks.WHEAT)
                            && level.getBlockState(grass).is(Blocks.SHORT_GRASS),
                            "Only the mature wheat sources should be harvested");
                }
            }
            helper.assertTrue(GroupTeamDelegation.teamStatus(owner, group).audit().stream()
                            .filter(row -> "delivered".equals(row.phase()))
                            .map(GroupTeamDelegation.Audit::maid).distinct().count() == 3,
                    "Three workers must deliver");
            helper.assertTrue((fromGrass || level.isEmptyBlock(crop)) && cow.isAlive(),
                    "The harvested crop must be gone and the milk cow must survive");
            if (pauseWheat) {
                helper.assertTrue(receipts() > pausedReceipts && !farmland().equals(pausedFarmland)
                                && GroupTeamDelegation.status(owner, group).delivered().getOrDefault("minecraft:wheat", 0) == 1,
                        "Resumed member must work the field and receive one wheat credit");
            }
            for (var item : List.of(Items.WHEAT, Items.MILK_BUCKET, Items.STICK)) {
                helper.assertTrue(owner.getInventory().countItem(item) == (!scripted && !fromGrass && item == Items.WHEAT ? 2 : 1), "Exactly one requested item must reach the owner");
            }
        }

        private void sampleExplicitWork() {
            if (group == null) return;
            var items = List.of(Items.WHEAT, Items.RAW_IRON, Items.MILK_BUCKET);
            var samples = new ArrayList<WorkSample>();
            for (int index = 0; index < items.size(); index++) {
                var maid = maids.get(index);
                samples.add(new WorkSample(owner.getInventory().countItem(items.get(index)),
                        AgentGoalDelivery.count(maid, EXPLICIT_ITEMS.get(index)),
                        AgentGoalDelivery.count(maid, "minecraft:wheat_seeds"), maid.blockPosition()));
            }
            explicitSamples.put(level.getGameTime(), samples);
        }

        private void verifyExplicitDelivery() {
            var status = GroupTeamDelegation.teamStatus(owner, group);
            var steps = explicitWorkSteps(status, false);
            var items = List.of(Items.WHEAT, Items.RAW_IRON, Items.MILK_BUCKET);
            for (int index = 0; index < EXPLICIT_ITEMS.size(); index++) {
                String item = EXPLICIT_ITEMS.get(index);
                var worker = maids.get(index).getUUID();
                int expected = EXPLICIT_COUNTS.get(index);
                String goal = explicitGoal(status.audit(), worker, item, expected);
                int received = status.audit().stream().filter(row -> "delivered".equals(row.phase())
                                && worker.equals(row.maid()) && row.request().equals(goal)
                                && row.detail().startsWith(item + " x"))
                        .mapToInt(row -> Integer.parseInt(row.detail().substring(item.length() + 2))).sum();
                helper.assertTrue(received == expected && owner.getInventory().countItem(items.get(index)) == expected,
                        "Missing assigned handoff: " + item + " audit=" + received);
                helper.assertTrue(!steps.get(index).isEmpty(), "Missing physical work receipt: " + item);
            }
            helper.assertTrue(explicitOre.stream().allMatch(level::isEmptyBlock) && cow.isAlive(),
                    "Bound workers must mine the fixture ore and leave the cow alive");
            helper.assertTrue(steps.getFirst().stream().anyMatch(step -> crop.equals(step.target())),
                    "The field worker must harvest the original fixture crop");
            var sowing = explicitSowing(status.audit());
            helper.assertTrue(sowing.stream().anyMatch(seed -> !explicitMatureWheat.contains(seed.target())
                            && steps.getFirst().stream().anyMatch(harvest -> seed.target().equals(harvest.target())
                                    && seed.tick() < harvest.tick())),
                    "The field worker must sow and later harvest the same new wheat crop");
            steps.getFirst().addAll(sowing);
            steps.getFirst().sort(java.util.Comparator.comparingLong(WorkStep::tick));

            WorkWindow window = null;
            for (int left = 0; left < steps.size() && window == null; left++) {
                for (int right = left + 1; right < steps.size() && window == null; right++) {
                    window = workWindow(steps.get(left), steps.get(right));
                }
            }
            var logger = com.mojang.logging.LogUtils.getLogger();
            logger.info("Explicit team work overlap order={} window={} stepTicks={}", status.order(), window,
                    steps.stream().map(rows -> rows.stream().map(WorkStep::tick).toList()).toList());
            helper.assertTrue(window != null, "No observed overlap in native work; see explicit work tick log");
            for (long tick = window.start(); tick <= window.end(); tick++) {
                logger.info("Explicit team work sample order={} tick={} fieldOreDairy={}",
                        status.order(), tick, explicitSamples.get(tick));
            }
        }

        private WorkWindow workWindow(List<WorkStep> left, List<WorkStep> right) {
            // Two successive steps per worker. Both workers advance inside the shared portion.
            for (int a = 1; a < left.size(); a++) {
                for (int b = 1; b < right.size(); b++) {
                    long aStart = left.get(a - 1).tick();
                    long aEnd = left.get(a).tick();
                    long bStart = right.get(b - 1).tick();
                    long bEnd = right.get(b).tick();
                    if (aStart <= bStart && bStart < aEnd && aEnd <= bEnd
                            && sampledWindow(aStart, bEnd)) return new WorkWindow(aStart, bEnd, bStart, aEnd);
                    if (bStart <= aStart && aStart < bEnd && bEnd <= aEnd
                            && sampledWindow(bStart, aEnd)) return new WorkWindow(bStart, aEnd, aStart, bEnd);
                }
            }
            return null;
        }

        private boolean sampledWindow(long start, long end) {
            if (end - start >= WORK_WINDOW_TICKS) return false;
            for (long tick = start; tick <= end; tick++) {
                if (!explicitSamples.containsKey(tick)) return false;
            }
            return true;
        }

        private static String explicitGoal(List<GroupTeamDelegation.Audit> audit, UUID worker, String item, int quantity) {
            return audit.stream().filter(row -> "claimed".equals(row.phase()) && worker.equals(row.maid())
                            && (item + " x" + quantity).equals(row.detail()))
                    .map(GroupTeamDelegation.Audit::request).findFirst().orElse("");
        }

        private List<List<WorkStep>> explicitWorkSteps(GroupTeamDelegation.TeamStatus status, boolean log) {
            var steps = new ArrayList<List<WorkStep>>();
            for (int index = 0; index < EXPLICIT_ITEMS.size(); index++) {
                var maid = maids.get(index);
                UUID worker = maid.getUUID();
                String item = EXPLICIT_ITEMS.get(index);
                String goal = explicitGoal(status.audit(), worker, item, EXPLICIT_COUNTS.get(index));
                var workerSteps = new ArrayList<WorkStep>();
                for (var row : status.audit()) {
                    if (!"native_receipt".equals(row.phase()) || !worker.equals(row.maid())
                            || !provesProduction(row, goal, item)) continue;
                    var output = nativeResult(row);
                    BlockPos target = output.has("target") ? receiptPosition(output.getAsJsonObject("target")) : null;
                    if (index == 1 && !explicitOre.contains(target)) continue;
                    var step = new WorkStep(row.tick(), target);
                    if (workerSteps.contains(step)) continue;
                    workerSteps.add(step);
                    if (log) logExplicitAction(status.order(), index, goal, row);
                }
                steps.add(workerSteps);
            }
            return steps;
        }

        private List<WorkStep> explicitSowing(List<GroupTeamDelegation.Audit> audit) {
            var sowing = new ArrayList<WorkStep>();
            UUID worker = maids.getFirst().getUUID();
            String goal = explicitGoal(audit, worker, EXPLICIT_ITEMS.getFirst(), EXPLICIT_COUNTS.getFirst());
            for (var row : audit) {
                if (confirmedSowing(row, worker, goal)) {
                    var target = receiptPosition(nativeResult(row).getAsJsonObject("target")).above();
                    var step = new WorkStep(row.tick(), target);
                    if (!sowing.contains(step)) sowing.add(step);
                }
            }
            return sowing;
        }

        private static boolean confirmedSowing(GroupTeamDelegation.Audit row, UUID worker, String goal) {
            if (!"native_receipt".equals(row.phase()) || !worker.equals(row.maid())
                    || row.detail() == null || !row.detail().startsWith("{")) return false;
            var output = nativeResult(row);
            return output.has("goal_id") && goal.equals(output.get("goal_id").getAsString())
                    && output.has("count_before") && output.has("count_after")
                    && output.get("count_before").getAsInt() - output.get("count_after").getAsInt() == 1
                    && output.has("status") && "confirmed".equals(output.get("status").getAsString())
                    && output.has("item") && "minecraft:wheat_seeds".equals(output.get("item").getAsString())
                    && output.has("block_after")
                    && "Block{minecraft:wheat}[age=0]".equals(output.get("block_after").getAsString());
        }

        private static com.google.gson.JsonObject nativeResult(GroupTeamDelegation.Audit row) {
            var receipt = JsonParser.parseString(row.detail()).getAsJsonObject();
            return receipt.has("interaction") && receipt.has("result") && receipt.get("result").isJsonObject()
                    ? receipt.getAsJsonObject("result") : receipt;
        }

        private static BlockPos receiptPosition(com.google.gson.JsonObject position) {
            return new BlockPos(position.get("x").getAsInt(), position.get("y").getAsInt(),
                    position.get("z").getAsInt());
        }

        private void logExplicitAction(UUID orderId, int index, String goal, GroupTeamDelegation.Audit action) {
            var maid = maids.get(index);
            var before = explicitSamples.get(action.tick() - 1);
            var after = explicitSamples.get(action.tick() + 1);
            com.mojang.logging.LogUtils.getLogger().info(
                    "Explicit team native action order={} worker={} name={} goal={} tick={} before={} after={} receipt={}",
                    orderId, maid.getUUID(), maid.getName().getString(), goal, action.tick(),
                    before == null ? null : before.get(index), after == null ? null : after.get(index), action.detail());
        }

        private void logExplicitTimeline() {
            if (!explicit || group == null) return;
            var status = GroupTeamDelegation.teamStatus(owner, group);
            if (status == null) return;
            explicitWorkSteps(status, true);
            com.mojang.logging.LogUtils.getLogger().info(
                    "Explicit team final state order={} assignments={} workers={} remainingFixtureOre={} recentTransitions={}",
                    status.order(), status.assignments(),
                    maids.stream().map(maid -> maid.getName().getString() + "@" + maid.blockPosition()).toList(),
                    explicitOre.stream().filter(pos -> level.getBlockState(pos).is(Blocks.IRON_ORE)).toList(),
                    status.audit().reversed().stream().filter(row -> "released".equals(row.phase())
                            || "waiting".equals(row.phase()) || "intent/production".equals(row.request())
                            || "intent/farm_progress".equals(row.request())).limit(12).toList());
            UUID worker = maids.getFirst().getUUID();
            String goal = explicitGoal(status.audit(), worker, EXPLICIT_ITEMS.getFirst(), EXPLICIT_COUNTS.getFirst());
            for (var row : status.audit()) {
                if (confirmedSowing(row, worker, goal)) logExplicitAction(status.order(), 0, goal, row);
                if ("delivered".equals(row.phase())) {
                    com.mojang.logging.LogUtils.getLogger().info("Explicit team handoff order={} owner={} receipt={}",
                            status.order(), owner.getUUID(), row);
                }
            }
        }

        private GroupTeamDelegation.Audit requireWorkReceipt(List<GroupTeamDelegation.Audit> audit,
                                                              GroupTeamDelegation.Audit delivery, String item) {
            var matched = audit.stream().filter(row -> "native_receipt".equals(row.phase())
                    && delivery.maid().equals(row.maid()) && row.tick() <= delivery.tick()
                    && provesProduction(row, delivery.request(), item)).findFirst();
            helper.assertTrue(matched.isPresent(), "Missing physical work receipt: " + item + " / " + delivery.maid());
            var work = matched.orElseThrow();
            com.mojang.logging.LogUtils.getLogger().info(
                    "Team production work group={} owner={} item={} goal={} workTick={} deliveryTick={} worker={} action={} evidence={}",
                    group, owner.getUUID(), item, delivery.request(), work.tick(), delivery.tick(), work.maid(),
                    work.request(), work.detail());
            return work;
        }

        private boolean provesProduction(GroupTeamDelegation.Audit row, String goal, String item) {
            if (row.request().startsWith("intent/") || row.detail() == null || !row.detail().startsWith("{")) return false;
            var receipt = JsonParser.parseString(row.detail()).getAsJsonObject();
            if (!receipt.has("goal_id") || !goal.equals(receipt.get("goal_id").getAsString())) return false;
            var result = receipt.has("interaction") ? receipt.get("result") : receipt;
            if (result == null || !result.isJsonObject()) return false;
            var output = result.getAsJsonObject();
            if (!output.has("ok") || !output.get("ok").getAsBoolean()) return false;
            return switch (item) {
                case "minecraft:wheat" -> output.has("backpack_gain") && output.get("backpack_gain").getAsInt() > 0
                        && output.has("product") && item.equals(output.get("product").getAsString());
                case "minecraft:milk_bucket" -> "milked".equals(output.get("status").getAsString())
                        && cow.getUUID().toString().equals(output.get("entity_uuid").getAsString());
                case "minecraft:raw_iron" -> output.has("block_before")
                        && output.get("block_before").getAsString().contains("minecraft:iron_ore")
                        && output.getAsJsonObject("pickup").get("proven_items").getAsInt() > 0;
                case "minecraft:stick" -> "crafted".equals(output.get("status").getAsString())
                        && item.equals(output.getAsJsonObject("result").get("id").getAsString());
                default -> false;
            };
        }

        @Override public void testStructureLoaded(GameTestInfo test) {}
        @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        @Override
        public void testFailed(GameTestInfo test, GameTestRunner runner) {
            try {
                if (scripted && group != null) {
                    var status = GroupTeamDelegation.teamStatus(owner, group);
                    if (status != null) {
                        var logger = com.mojang.logging.LogUtils.getLogger();
                        logger.info("Team fixture failed order={} terminal={} tick={} active={} credited={}"
                                        + " owner wheat={} stick={} milk={}",
                                status.order(), status.terminal(), level.getGameTime(), status.assignments(),
                                GroupTeamDelegation.status(owner, group).delivered(),
                                owner.getInventory().countItem(Items.WHEAT),
                                owner.getInventory().countItem(Items.STICK),
                                owner.getInventory().countItem(Items.MILK_BUCKET));
                        for (var row : status.audit()) {
                            logger.info("Team fixture order={} audit={}", status.order(), row);
                        }
                    }
                }
            } finally {
                cleanup();
            }
        }
        @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}

        private void cleanup() {
            logExplicitTimeline();
            if (fromGrass || explicit) level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_RANDOMTICKING)
                    .set(previousRandomTickSpeed, level.getServer());
            try {
                var active = group == null ? null : GroupTeamDelegation.chatOrder(owner, group);
                if (active != null) GroupTeamDelegation.endChatOrder(owner, group, active.id(), false);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } finally {
                cow.discard();
                maids.forEach(EntityMaid::discard);
                connection.close();
                try {
                    policy.setWorld(priorPolicy);
                    for (var entry : priorRestrictions.entrySet()) {
                        policy.setMaidRestrictions(entry.getKey(), entry.getValue());
                    }
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        }
    }
}
