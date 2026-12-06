package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.agent.AgentGroupMining;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.core.social.GroupActivity.DiamondStage;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.MaidPhoneTier;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class DiamondHandoffGameTest {
    @GameTest(template = "workflow_empty", batch = "diamond_handoff_open", timeoutTicks = 600)
    public static void bothMaidsWalkToHandoffOnRecordedStairs(GameTestHelper helper) throws IOException {
        new Trial(helper, true).start();
    }

    @GameTest(template = "workflow_empty", batch = "diamond_handoff_sealed", timeoutTicks = 600)
    public static void sealedStairsRecordNoPathWithoutMovingIron(GameTestHelper helper) throws IOException {
        new Trial(helper, false).start();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "broken_diamond_passage", timeoutTicks = 2400)
    public static void repairsBrokenPassageAndReturnsTheDiamond(GameTestHelper helper) throws IOException {
        new Trial(helper, true, true).start();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "diamond_regroup_flat", timeoutTicks = 600)
    public static void sameLevelOcclusionAllowsWoodCollection(GameTestHelper helper) throws IOException {
        new Trial(helper, true, false, 0).startShelteredWork();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "diamond_regroup_step", timeoutTicks = 600)
    public static void oneStepOcclusionAllowsWoodCollection(GameTestHelper helper) throws IOException {
        new Trial(helper, true, false, 1).startShelteredWork();
    }

    private static final class Trial {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final boolean open;
        private final boolean brokenPassage;
        private final BlockPos gap;
        private final BlockPos obstruction;
        private final BlockPos diamondOre;
        private final BlockPos workLog;
        private net.minecraft.world.phys.Vec3 previousLeader;
        private net.minecraft.world.phys.Vec3 previousWorker;
        private boolean positionDiscontinuity;
        private boolean spentCarriedSupport;
        private final BlockPos bottom;
        private final BlockPos top;
        private final ServerPlayer owner;
        private final ProbeOwner.Connected connection;
        private final EntityMaid leader;
        private final EntityMaid worker;
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.WorldPolicy originalPolicy;
        private final GroupActivityService journal;
        private final List<GroupActivity.Block> stairs = new ArrayList<>();
        private final UUID id = UUID.randomUUID();

        Trial(GameTestHelper helper, boolean open) throws IOException {
            this(helper, open, false);
        }

        Trial(GameTestHelper helper, boolean open, boolean brokenPassage) throws IOException {
            this(helper, open, brokenPassage, -1);
        }

        Trial(GameTestHelper helper, boolean open, boolean brokenPassage, int localRise) throws IOException {
            this.helper = helper;
            this.open = open;
            this.brokenPassage = brokenPassage;
            level = helper.getLevel();
            bottom = localRise >= 0 ? new BlockPos(827688, 234, 827688 + 16 * localRise)
                    : brokenPassage ? new BlockPos(827591, 52, 827655)
                    : new BlockPos(827584, 52, open ? 827584 : 827616);
            top = localRise >= 0 ? bottom.offset(4, localRise, 0)
                    : brokenPassage ? bottom.offset(0, 6, 2) : bottom.offset(8, 6, 0);
            workLog = bottom.south(2);
            gap = bottom.offset(2, 0, 0);
            obstruction = bottom.offset(2, 3, 0);
            diamondOre = bottom.offset(-5, 6, 5);
            level.setChunkForced(bottom.getX() >> 4, bottom.getZ() >> 4, true);
            level.getChunk(bottom);
            if (localRise >= 0) buildShelteredWork(localRise);
            else if (brokenPassage) buildBrokenPassage();
            else buildStraightStairs();
            connection = brokenPassage ? ProbeOwner.connect(level, top.south(2))
                    : ProbeOwner.connectWithoutWorldJoin(level, top);
            owner = connection.player();
            if (brokenPassage) owner.setPos(top.getX() - .5, top.getY(), top.getZ() + 2.5);
            leader = spawn(top);
            worker = spawn(bottom);
            if (localRise >= 0) {
                helper.assertTrue(worker.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_AXE), false).isEmpty(),
                        "The worker must start with its real axe");
            } else {
                worker.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.IRON_INGOT, 3), false);
            }
            if (brokenPassage) {
                worker.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.COBBLESTONE, 1), false);
                worker.getAvailableBackpackInv().insertItem(2, new ItemStack(Items.STONE_PICKAXE), false);
                leader.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.STICK, 4), false);
                leader.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.CRAFTING_TABLE), false);
            }
            policy = SpaceService.socialPolicy(level.getServer());
            originalPolicy = policy.world();
            policy.setWorld(originalPolicy.withActivity(SocialPolicyStore.Activity.ACTIVE).withFreeWorld(true)
                    .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true)));
            for (var maid : List.of(leader, worker)) {
                var scope = scope(maid);
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                        .withActivityPermissions(new SocialPolicyStore.ActivityPermissions(true, true)));
            }
            journal = SpaceService.groupActivities(level.getServer());
        }

        private void buildShelteredWork(int localRise) {
            for (int x = -3; x <= 6; x++) for (int z = -3; z <= 4; z++) {
                var floor = bottom.offset(x, x >= 3 ? localRise - 1 : -1, z);
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
            }
            for (int z = -1; z <= 1; z++) for (int y = 0; y <= 2; y++) {
                level.setBlockAndUpdate(bottom.offset(2, y, z), Blocks.BEDROCK.defaultBlockState());
            }
            for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
                level.setBlockAndUpdate(workLog.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                level.setBlockAndUpdate(workLog.offset(x, 4, z),
                        Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false));
            }
            for (int y = 0; y < 4; y++) {
                level.setBlockAndUpdate(workLog.above(y), Blocks.OAK_LOG.defaultBlockState());
            }
            level.setBlockAndUpdate(workLog.offset(-1, 3, 0), Blocks.OAK_LOG.defaultBlockState());
        }

        void startShelteredWork() {
            helper.startSequence().thenWaitUntil(this::verifyGroupCandidates).thenExecute(() -> {
                helper.assertTrue(!worker.hasLineOfSight(leader) && !GroupMiningHandoff.canMeetNow(leader, worker),
                        "The obstruction must block a direct handoff before work starts");
                helper.assertTrue(!GroupMining.expeditionSeparated(worker, leader, false),
                        "Nearby working stands should permit independent work");
                try {
                    commitExpedition();
                    journal.recordDiamond(id, new GroupActivity.Diamond(DiamondStage.ASSIGNED, 0, 0,
                            null, "fixture_assigned", ""));
                } catch (IOException | RuntimeException failure) {
                    helper.fail("Could not commit sheltered expedition at " + bottom + ": " + failure);
                }
            }).thenWaitUntil(() -> {
                var receipt = journal.find(id).orElseThrow().mining().diamond();
                helper.assertTrue(level.getBlockState(workLog).isAir()
                                && (AgentGroupMining.count(worker, Items.OAK_LOG) > 0
                                    || AgentGroupMining.count(worker, Items.OAK_PLANKS) > 0),
                        "Work must actually harvest the log and collect it in the worker's backpack");
                helper.assertTrue(receipt.stage() == DiamondStage.ASSIGNED && receipt.handedOver() == 0
                                && !worker.hasLineOfSight(leader),
                        "Work must progress under occlusion before the handoff stage");
            }).thenExecute(this::cleanup).thenSucceed();
        }

        private void buildStraightStairs() {
            for (int x = -1; x <= 10; x++) {
                int rise = Math.clamp(x - 1, 0, 6);
                for (int z = 0; z <= 2; z++) for (int y = -1; y <= 9; y++) {
                    boolean cavity = x >= 0 && x <= 9 && (z == 0 || z == 1)
                            && y >= rise && y <= rise + 2 && (open || x != 4);
                    level.setBlockAndUpdate(bottom.offset(x, y, z),
                            (cavity ? Blocks.AIR : Blocks.BEDROCK).defaultBlockState());
                }
                if (x >= 0 && x <= 8) stairs.add(block(bottom.offset(x, rise, 0)));
            }
            // The two-block-wide tunnel is enclosed on both sides and has a three-block ceiling above each tread.
            for (int x = -1; x <= 10; x++) for (int y = -1; y <= 9; y++) {
                level.setBlockAndUpdate(bottom.offset(x, y, -1), Blocks.BEDROCK.defaultBlockState());
            }
        }

        private void buildBrokenPassage() {
            for (int x = -6; x <= 5; x++) for (int z = -1; z <= 7; z++) {
                for (int y = -1; y <= 9; y++) {
                    boolean room = x >= -5 && x <= 1 && z >= 2 && z <= 6 && y >= 6 && y <= 8;
                    level.setBlockAndUpdate(bottom.offset(x, y, z), (room ? Blocks.AIR : Blocks.BEDROCK).defaultBlockState());
                }
            }
            for (var stand : List.of(bottom, bottom.east(), bottom.offset(2, 1, 0), bottom.offset(3, 2, 0),
                    bottom.offset(4, 3, 0), bottom.offset(4, 3, 1), bottom.offset(4, 4, 2),
                    bottom.offset(3, 5, 2), bottom.offset(2, 6, 2), top.east(), top)) {
                for (int y = 0; y < 3; y++) level.setBlockAndUpdate(stand.above(y), Blocks.AIR.defaultBlockState());
                stairs.add(block(stand));
            }
            level.setBlockAndUpdate(gap, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(top.offset(-1, 0, 3), Blocks.CRAFTING_TABLE.defaultBlockState());
            level.setBlockAndUpdate(diamondOre, Blocks.DIAMOND_ORE.defaultBlockState());
        }

        void start() {
            var sequence = helper.startSequence().thenWaitUntil(this::verifyGroupCandidates)
                    .thenExecute(this::commitHandoff).thenWaitUntil(this::verify);
            if (brokenPassage) {
                sequence.thenWaitUntil(this::verifyDiamondDelivery).thenWaitUntil(this::verifyReturn);
                helper.onEachTick(this::sampleWalk);
            } else if (open) {
                sequence.thenExecute(this::beginReturn).thenWaitUntil(this::verifyReturn);
            }
            sequence.thenExecute(this::cleanup).thenSucceed();
        }

        private void sampleWalk() {
            if (previousLeader != null && (leader.position().distanceToSqr(previousLeader) > 4
                    || worker.position().distanceToSqr(previousWorker) > 4)) positionDiscontinuity = true;
            previousLeader = leader.position();
            previousWorker = worker.position();
            spentCarriedSupport |= level.getBlockState(gap).is(Blocks.COBBLESTONE)
                    && level.getBlockState(obstruction).is(Blocks.STONE)
                    && AgentGroupMining.count(worker, Items.COBBLESTONE) == 0;
        }

        private void verifyDiamondDelivery() {
            var receipt = journal.find(id).orElseThrow().mining().diamond();
            helper.assertTrue(receipt.stage() == DiamondStage.DELIVERED, "Expected camp delivery: " + receipt);
            helper.assertTrue(!positionDiscontinuity && receipt.ore().equals(block(diamondOre))
                            && level.getBlockState(diamondOre).isAir()
                            && owner.getInventory().countItem(Items.DIAMOND) == 1,
                    "A real mined diamond must reach the owner by walking");
            helper.assertTrue(AgentGroupMining.count(leader, Items.IRON_INGOT) == 0
                            && (AgentGroupMining.count(leader, Items.IRON_PICKAXE) == 1
                                || leader.getMainHandItem().is(Items.IRON_PICKAXE)),
                    "The leader must have crafted a real pick from the shared iron");
        }

        private void beginReturn() {
            try {
                journal.finishMining(id, GroupActivity.End.MINING_STOPPED);
            } catch (IOException | RuntimeException failure) {
                helper.fail("Could not commit physical handoff at " + bottom + ": " + failure);
            }
        }

        private void verifyGroupCandidates() {
            helper.assertTrue(level.getServer().getPlayerList().getPlayer(owner.getUUID()) == owner,
                    "The unique probe owner must resolve by its authenticated UUID");
            for (var maid : List.of(leader, worker)) {
                helper.assertTrue(PhoneHelper.getPhoneTier(maid) == MaidPhoneTier.WATCH && maid.isOwnedBy(owner),
                        "Expected the original owner and watch for " + maid.getUUID());
                helper.assertTrue(MaidStableIdHelper.findMaid(level.getServer(), actor(maid).id().toString()) == maid,
                        "Waiting for stable contact " + actor(maid).id() + " / entity " + maid.getUUID()
                                + " at " + maid.blockPosition());
            }
            try {
                var reply = GroupChatService.handleRequest(owner,
                        new Request(UUID.randomUUID(), Action.CONTACTS, null, 0, "", List.of()));
                helper.assertTrue(reply.status() == Status.OK && List.of(leader, worker).stream().allMatch(maid ->
                                reply.candidates().stream().anyMatch(member ->
                                        member.actor().equals(actor(maid)) && owner.getUUID().equals(member.owner()))),
                        "Both stable contacts must be offered by the real group handler for " + owner.getUUID());
            } catch (IOException | SecurityException failure) {
                helper.fail("Could not resolve group contacts for " + owner.getUUID() + ": " + failure);
            }
        }

        private void verifyReturn() {
            var activity = journal.find(id).orElseThrow();
            helper.assertTrue(activity.members().stream().allMatch(member ->
                            member.participation() == GroupActivity.Participation.RESTORED),
                    "Both maids must walk back before restoring their tasks");
            helper.assertTrue(leader.blockPosition().distSqr(top) <= 2 && worker.blockPosition().distSqr(bottom) <= 2
                            && leader.getTask() == TaskManager.getIdleTask() && worker.getTask() == TaskManager.getIdleTask(),
                    "Return must reach both original stairs on foot");
        }

        private void commitHandoff() {
            try {
                helper.assertTrue(!GroupMiningHandoff.canMeetNow(leader, worker), "The initial stands must be too far apart");
                if (!open) helper.assertTrue(GroupMining.expeditionSeparated(worker, leader, false),
                        "The sealed floors must require a real regroup path even during work");
                commitExpedition();
                // Seed the completed production stage and its inventory. The normal server tick owns all handoff movement.
                for (int produced = 0; produced <= 3; produced++) {
                    var stage = produced == 3 ? DiamondStage.HANDOFF : DiamondStage.ASSIGNED;
                    journal.recordDiamond(id, new GroupActivity.Diamond(stage, produced, 0, null, "fixture_handoff", ""));
                }
                journal.recordMining(id, Map.of(), Map.of(scope(leader).maidId(), List.of(block(top)),
                        scope(worker).maidId(), stairs.reversed()));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private void commitExpedition() throws IOException {
            var response = GroupChatService.handleRequest(owner, new Request(UUID.randomUUID(), Action.CREATE,
                    null, 0, "Handoff", List.of(actor(leader), actor(worker))));
            helper.assertTrue(response.status() == Status.OK, "Could not create the expedition group");
            var group = response.groups().getFirst().id();
            long now = level.getServer().overworld().getGameTime();
            var plan = new GroupActivity.Plan(id, GroupActivity.Source.REAL_AGENT, group, scope(leader),
                    List.of(scope(leader), scope(worker)), MaidPicnicMovement.position(leader), now, now + (brokenPassage ? 2200 : 800));
            helper.assertTrue(journal.proposeDiamond(plan), "Could not propose the expedition");
            helper.assertTrue(journal.consent(id, scope(leader), GroupActivity.Consent.ACCEPTED),
                    "The leader's consent failed at " + leader.blockPosition() + ": " + journal.find(id));
            helper.assertTrue(journal.consent(id, scope(worker), GroupActivity.Consent.ACCEPTED),
                    "The worker's consent failed at " + worker.blockPosition() + ": " + journal.find(id));
            helper.assertTrue(journal.start(id),
                    "Admission failed with leader " + MaidSpacePublishing.observeGroupActivity(leader)
                            + " and worker " + MaidSpacePublishing.observeGroupActivity(worker));
        }

        private void verify() {
            var activity = journal.find(id).orElseThrow();
            var receipt = activity.mining().diamond();
            if (open) {
                helper.assertTrue(receipt.handedOver() == 3 && receipt.failure().isEmpty(),
                        "Expecting the real transfer across the stairs: " + receipt);
                helper.assertTrue(worker.getBlockY() > bottom.getY() && (brokenPassage || leader.getBlockY() < top.getY())
                        && GroupMiningHandoff.canMeetNow(leader, worker), "Expected a visible stair rendezvous");
                if (brokenPassage) {
                    helper.assertTrue(level.getBlockState(gap).is(Blocks.COBBLESTONE)
                                    && level.getBlockState(obstruction).isAir()
                                    && !positionDiscontinuity && spentCarriedSupport,
                            "The missing tread and blocked headroom must be repaired before the handoff");
                    helper.assertTrue(AgentGroupMining.count(worker, Items.COBBLESTONE) == 1,
                            "The worker must spend the carried stone and collect the real clearance drop");
                }
            } else {
                helper.assertTrue(receipt.failure().startsWith("diamond_handoff_no_path/") && receipt.handedOver() == 0,
                        "Expecting a bounded no-path receipt for the sealed tunnel: " + receipt);
            }
            helper.assertTrue(AgentGroupMining.count(leader, Items.IRON_INGOT) == (open ? 3 : 0)
                    && AgentGroupMining.count(worker, Items.IRON_INGOT) == (open ? 0 : 3),
                    "The inventory must match the physical handoff receipt");
        }

        private EntityMaid spawn(BlockPos feet) {
            var maid = new EntityMaid(level);
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            if (brokenPassage) {
                // As in the natural-world trial, both idle participants start at their own home stand.
                maid.setHomeModeEnable(true);
                maid.getSchedulePos().setHomeModeEnable(maid, feet);
            }
            maid.setTask(TaskManager.getIdleTask());
            maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
            MaidStableIdHelper.getOrCreateStableId(maid);
            helper.assertTrue(level.addFreshEntity(maid), "Could not spawn a handoff participant");
            return maid;
        }

        private SocialPolicyStore.Scope scope(EntityMaid maid) {
            return new SocialPolicyStore.Scope(owner.getUUID(), actor(maid).id().toString());
        }

        private Actor actor(EntityMaid maid) {
            return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
        }

        private static GroupActivity.Block block(BlockPos pos) {
            return new GroupActivity.Block(pos.getX(), pos.getY(), pos.getZ());
        }

        private void cleanup() {
            leader.discard();
            worker.discard();
            connection.close();
            level.setChunkForced(bottom.getX() >> 4, bottom.getZ() >> 4, false);
            try {
                journal.finishMining(id, GroupActivity.End.MINING_STOPPED);
                policy.setWorld(originalPolicy);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
