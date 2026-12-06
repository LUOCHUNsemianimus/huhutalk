package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.task.MaidFeedAnimalTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskFeedAnimal;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.NearestVisibleLivingEntities;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentRanchGameTest {
    private static final String MILK = "minecraft:milk_bucket";

    @GameTest(template = "workflow_empty")
    public static void ranchQuantityAndTimeSelectProduction(GameTestHelper helper) {
        var small = new AgentRanch.Timing(4, 0, 0, 0, 24000, 200, 400);
        var shortOrder = new AgentRanch.Timing(4, 1, 1, 100, 24000, 200, 400);
        var longOrder = new AgentRanch.Timing(0, 5, 1, 100, 24000, 200, 30000);
        var outOfTime = new AgentRanch.Timing(0, 5, 0, 0, 24000, 200, 24000);
        helper.assertTrue(small.choose() == AgentRanch.Production.STOCK, "Four units of stock cover an order for one");
        helper.assertTrue(shortOrder.choose() == AgentRanch.Production.HUNT, "One nearby adult can cover the estimated deficit");
        helper.assertTrue(longOrder.choose() == AgentRanch.Production.BREED, "A larger order with time can invest in breeding");
        helper.assertTrue(outOfTime.choose() == AgentRanch.Production.UNAVAILABLE, "Reserve delivery time before breeding");
        helper.succeed();
    }

    @GameTest(template = "workflow_empty")
    public static void ranchWorkAndNextDayCensus(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = helper.absolutePos(new BlockPos(3, 1, 3));
        var gate = anchor.north(2);
        for (BlockPos pos : BlockPos.betweenClosed(anchor.offset(-2, 0, -2), anchor.offset(2, 0, 2))) {
            level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
            boolean edge = Math.abs(pos.getX() - anchor.getX()) == 2 || Math.abs(pos.getZ() - anchor.getZ()) == 2;
            var block = pos.equals(gate) ? Blocks.OAK_FENCE_GATE : edge ? Blocks.OAK_FENCE : Blocks.AIR;
            level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlockAndUpdate(pos.above(), Blocks.AIR.defaultBlockState());
        }
        long day = level.getDayTime();
        var first = helper.spawn(EntityType.COW, new BlockPos(3, 1, 3));
        var second = helper.spawn(EntityType.COW, new BlockPos(4, 1, 3));
        first.setNoAi(true);
        second.setNoAi(true);
        var maid = new EntityMaid(level);
        maid.setMaidBackpackType(new BigBackpack());
        maid.setPos(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() - 0.5);
        var connection = ProbeOwner.connect(level, anchor);
        var cleanup = new AgentGameTestCleanup(helper, connection::player, () -> maid, () -> null, () -> null);
        for (int x = (anchor.getX() - 2) >> 4; x <= (anchor.getX() + 2) >> 4; x++) {
            for (int z = (anchor.getZ() - 2) >> 4; z <= (anchor.getZ() + 2) >> 4; z++) {
                cleanup.holdEntityTickingChunk(x, z);
            }
        }
        maid.setTame(true, true);
        maid.setOwnerUUID(connection.player().getUUID());
        maid.setHomeModeEnable(true);
        maid.getSchedulePos().setHomeModeEnable(maid, anchor);
        maid.restrictTo(anchor, 8);
        maid.setTask(new TaskFeedAnimal());
        if (!level.addFreshEntity(maid)) {
            connection.close();
            helper.fail("The feeding maid must join the server world");
            return;
        }
        helper.runAfterDelay(1, () -> awaitFeedingPosition(helper, connection, maid, first, second, anchor, gate, day, 80));
    }

    private static void awaitFeedingPosition(GameTestHelper helper, ProbeOwner.Connected connection,
                                             EntityMaid maid, Animal first, Animal second,
                                             BlockPos anchor, BlockPos gate, long day, int remaining) {
        var level = helper.getLevel();
        boolean ready = level.isPositionEntityTicking(maid.blockPosition()) && maid.tickCount > 0
                && first.tickCount > 0 && second.tickCount > 0 && maid.onGround()
                && level.getEntity(maid.getUUID()) == maid && canFeed(maid, first) && canFeed(maid, second);
        if (!ready && remaining > 0) {
            helper.runAfterDelay(1, () -> awaitFeedingPosition(helper, connection, maid, first, second,
                    anchor, gate, day, remaining - 1));
            return;
        }
        String beforeFeed = feedConditions(level, maid, first, second);
        long previousDay = level.getDayTime();
        try (connection) {
            helper.assertTrue(ready, "Native feeding preconditions: " + beforeFeed);
            var owner = connection.player();
            var taskId = BuiltInRegistries.ENTITY_TYPE.getKey(EntityType.COW);
            helper.assertTrue(AgentRanch.nearest(owner, maid, MILK) == null,
                    "Selecting feeding mode alone must not make a ranch known");
            var nativeFeed = new NativeFeed();
            nativeFeed.tryFeed(level, maid, first);
            helper.assertTrue(!first.isInLove() && AgentRanch.nearest(owner, maid, MILK) == null,
                    "A feeding attempt without stock must not record a fact");

            var bag = maid.getAvailableBackpackInv();
            bag.setStackInSlot(0, new ItemStack(Items.WHEAT, 2));
            nativeFeed.tryFeed(level, maid, first);
            nativeFeed.tryFeed(level, maid, second);
            helper.assertTrue(first.isInLove() && second.isInLove() && bag.getStackInSlot(0).isEmpty(),
                    "The native feeding task must spend both units and put both cows in love. Before: "
                            + beforeFeed + "; after: " + feedConditions(level, maid, first, second));
            var history = AgentRanchWork.get(level);
            var lead = AgentRanch.nearest(owner, maid, MILK);
            helper.assertTrue(lead != null && lead.position().equals(anchor), "Native success must create the ranch lead");
            var before = AgentRanchCensus.observe(level, owner, maid, anchor, taskId, pos -> true);
            helper.assertTrue(before.complete() && before.seen().size() == 2, "A visible closed pen must count both cows");
            var pair = AgentRanch.reserve(level, lead, before);
            helper.assertTrue(pair.size() == 2 && pair.contains(first.getUUID()) && pair.contains(second.getUUID()),
                    "A completed census must reserve the two adult identities");
            var alternate = new AgentRanch.Lead(anchor.east(), taskId, level.getGameTime());
            helper.assertTrue(AgentRanch.reserve(level, alternate, before).equals(pair),
                    "Another order observing the same enclosure from a different anchor must keep the same pair");
            var saved = history.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess());
            var restored = AgentRanchWork.load(saved, level.registryAccess());
            helper.assertTrue(pair.stream().allMatch(restored::protectedParent),
                    "Both parent identities must survive a SavedData round trip");

            first.spawnChildFromBreeding(level, second);
            var facts = history.known(owner.getUUID(), maid.getUUID(), level.dimension().location(), MILK);
            helper.assertTrue(facts.stream().filter(fact -> fact.kind() == AgentRanchWork.Kind.FEED).count() == 2,
                    "Each debit and love transition must produce exactly one feeding fact");
            var birth = facts.stream().filter(fact -> fact.kind() == AgentRanchWork.Kind.BREED).findFirst().orElseThrow();
            helper.assertTrue(birth.entities().get(0).equals(first.getUUID()) && birth.entities().get(1).equals(second.getUUID())
                            && level.getEntity(birth.entities().get(2)) instanceof Animal baby && baby.isBaby(),
                    "Breeding evidence must identify both parents and the child actually added to the world");
            helper.assertTrue(!AgentRanch.permitsStrike(level, owner, maid, first),
                    "A juvenile plus one adult must not satisfy the parent reserve");

            var calf = helper.spawn(EntityType.COW, new BlockPos(4, 1, 4));
            calf.setBaby(true);
            calf.setNoAi(true);
            first.setLeashedTo(owner, true);
            var leashed = AgentRanchCensus.observe(level, owner, maid, anchor, taskId, pos -> true);
            helper.assertTrue(AgentRanch.reserve(level, lead, leashed).size() == 1
                            && !AgentRanch.permitsStrike(level, owner, maid, second),
                    "A cow taken on a lead and two calves leave only one eligible adult");
            first.dropLeash(true, false);
            calf.discard();

            level.setDayTime(day + 24000);
            first.discard();
            second.discard();
            level.getEntity(birth.entities().get(2)).discard();
            var empty = AgentRanchCensus.observe(level, owner, maid, anchor, taskId, pos -> true);
            helper.assertTrue(empty.complete() && empty.seen().isEmpty(),
                    "Removing every cow the next day must give a confirmed empty pen despite persisted work history");
            helper.assertTrue(AgentRanch.nearest(owner, maid, MILK) != null, "An empty pen can still have a work history");
            level.setBlockAndUpdate(gate, level.getBlockState(gate).setValue(FenceGateBlock.OPEN, true));
            var open = AgentRanchCensus.observe(level, owner, maid, anchor, taskId, pos -> true);
            helper.assertTrue(!open.complete() && open.seen().isEmpty(), "An empty observation with an open gate is unknown");
            helper.succeed();
        } finally {
            first.discard();
            second.discard();
            maid.discard();
            level.setDayTime(previousDay);
        }
    }

    private static boolean canFeed(EntityMaid maid, Animal animal) {
        return animal.isAlive() && animal.getAge() == 0 && animal.canFallInLove()
                && maid.isWithinRestriction(animal.blockPosition()) && animal.closerThan(maid, 2)
                && maid.hasLineOfSight(animal) && maid.canPathReach(animal);
    }

    private static String feedConditions(ServerLevel level, EntityMaid maid, Animal first, Animal second) {
        return "joined=" + (level.getEntity(maid.getUUID()) == maid)
                + " entityTicking=" + level.isPositionEntityTicking(maid.blockPosition())
                + " ticks=" + maid.tickCount
                + " grounded=" + maid.onGround() + " restriction=" + maid.getRestrictCenter().toShortString()
                + "/" + maid.getRestrictRadius() + " wheat=" + AgentRanch.feedStock(maid, Items.WHEAT)
                + " animals=" + List.of(first, second).stream().map(animal -> "ticks=" + animal.tickCount + " age=" + animal.getAge()
                + " alive=" + animal.isAlive() + " love=" + animal.isInLove() + " canLove=" + animal.canFallInLove()
                + " inRange=" + maid.isWithinRestriction(animal.blockPosition()) + " distance=" + maid.distanceTo(animal)
                + " visible=" + maid.hasLineOfSight(animal) + " path=" + maid.canPathReach(animal)).toList();
    }

    private static final class NativeFeed extends MaidFeedAnimalTask {
        NativeFeed() {
            super(0.5F, 10);
        }

        void tryFeed(ServerLevel level, EntityMaid maid, Animal animal) {
            maid.getBrain().setMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES,
                    new NearestVisibleLivingEntities(maid, List.of(animal)));
            start(level, maid, level.getGameTime());
        }
    }
}
