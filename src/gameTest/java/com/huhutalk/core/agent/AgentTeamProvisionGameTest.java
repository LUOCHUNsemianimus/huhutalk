package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatGameTestAccess;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Rabbit;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentTeamProvisionGameTest {
    // The vanilla template namespace lets the fixture select this test independently.
    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "team_provision", timeoutTicks = 1800)
    public static void teammateCraftsAndCarriesTableForIronPick(GameTestHelper helper) throws IOException {
        var level = helper.getLevel();
        var origin = new BlockPos(833080, 234, 833080);
        level.setChunkForced(origin.getX() >> 4, origin.getZ() >> 4, true);
        for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) {
            level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            for (int y = 0; y < 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
        }
        var connection = ProbeOwner.connect(level, origin.offset(-4, 0, -2));
        var owner = connection.player();
        var policy = SpaceService.socialPolicy(level.getServer());
        var prior = policy.world();
        var permissions = new SocialPolicyStore.ActivityPermissions(true, true);
        policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE)
                .withFreeWorld(true).withActivityPermissions(permissions));
        var miner = spawn(helper, level, origin.west(4), owner.getUUID());
        var supplier = spawn(helper, level, origin.east(4), owner.getUUID());
        var reserve = spawn(helper, level, origin.south(4), owner.getUUID());
        supplier.setOrderedToSit(true);
        reserve.setOrderedToSit(true);
        helper.assertTrue(miner.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.IRON_INGOT, 3), false).isEmpty()
                && miner.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.STICK, 2), false).isEmpty()
                && supplier.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.OAK_PLANKS, 4), false).isEmpty(),
                "The controlled ingredients must fit in the real backpacks");
        var maids = List.of(miner, supplier, reserve);
        var members = maids.stream().map(maid -> {
            var stableId = MaidStableIdHelper.getOrCreateStableId(maid);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), stableId);
            try {
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(permissions));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return Actor.maid(UUID.fromString(stableId));
        }).toList();
        var sequence = helper.startSequence().thenIdle(5).thenWaitUntil(() -> {
            try {
                var contacts = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.CONTACTS,
                        null, 0, "", List.of()));
                helper.assertTrue(contacts.status() == Status.OK && maids.stream().allMatch(maid ->
                                contacts.candidates().stream().anyMatch(contact -> owner.getUUID().equals(contact.owner())
                                        && MaidGroupChatMembers.replyContact(level.getServer(), contact).maid() == maid)),
                        "All three phone-equipped maids must resolve through the real contacts and stable IDs");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
        var groupId = new UUID[1];
        sequence.thenExecute(() -> {
            try {
                var created = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.CREATE,
                        null, 0, "Provision", members));
                helper.assertTrue(created.status() == Status.OK && created.groups().size() == 1,
                        "The real group must accept the three contacts");
                var group = created.groups().getFirst().id();
                groupId[0] = group;
                var previous = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.SCHEDULING,
                        group, 0, "", List.of())).scheduling();
                helper.assertTrue(previous != null, "Group scheduling must be available");
                var enabled = new Scheduling(previous.opening(), Math.max(1, previous.playerRounds()),
                        previous.autonomousRounds());
                var updated = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.UPDATE_SCHEDULING, group, 0, "", List.of(), previous, enabled));
                helper.assertTrue(updated.status() == Status.OK && enabled.equals(updated.scheduling()),
                        "Player scheduling must be enabled through the group request");
                GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.SEND, group, 0,
                        "【不限感知】带回铁镐 x1", List.of()));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, groupId[0]);
            helper.assertTrue(status != null && status.audit().stream().anyMatch(row ->
                    row.phase().equals("material_requested") && miner.getUUID().equals(row.maid())
                            && row.detail().equals("minecraft:crafting_table x1")), "Miner must request the missing table");
            helper.assertTrue(AgentGoalDelivery.count(miner, "minecraft:iron_ingot") == 3
                    && AgentGoalDelivery.count(miner, "minecraft:stick") == 2
                    && AgentGoalDelivery.count(miner, "minecraft:crafting_table") == 0,
                    "The missing workstation alone blocks the recipe");
        }).thenExecute(() -> supplier.setOrderedToSit(false)).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, groupId[0]);
            helper.assertTrue(status != null && status.terminal().equals("completed"), "Waiting for actual iron pick delivery");
            var audit = status.audit();
            helper.assertTrue(audit.stream().anyMatch(row -> row.phase().equals("material_claimed")
                    && supplier.getUUID().equals(row.maid())), "The idle surface worker must claim the shortage");
            helper.assertTrue(audit.stream().anyMatch(row -> supplier.getUUID().equals(row.maid())
                    && row.detail().contains("\"recipe\":\"minecraft:crafting_table\"")
                    && row.detail().contains("\"item\":\"minecraft:oak_planks\"")), "Supplier must craft the table");
            helper.assertTrue(audit.stream().anyMatch(row -> row.phase().equals("material_handoff")
                    && miner.getUUID().equals(row.maid())
                    && row.detail().equals("minecraft:crafting_table x1 from " + supplier.getUUID())),
                    "The physical table must come from the supplier");
            helper.assertTrue(audit.stream().anyMatch(row -> miner.getUUID().equals(row.maid())
                    && row.detail().contains("\"recipe\":\"minecraft:iron_pickaxe\"")
                    && row.detail().contains("\"crafting_table_used\":true")), "Miner must use the delivered table");
            helper.assertTrue(status.modelCalls() == 0 && owner.getInventory().countItem(Items.IRON_PICKAXE) == 1
                    && AgentGoalDelivery.count(supplier, "minecraft:oak_planks") == 0
                    && AgentGoalDelivery.count(miner, "minecraft:iron_ingot") == 0
                    && AgentGoalDelivery.count(miner, "minecraft:stick") == 0,
                    "The real recipe must consume its inputs and deliver exactly one pickaxe");
        }).thenExecute(() -> {
            maids.forEach(EntityMaid::discard);
            connection.close();
            level.setChunkForced(origin.getX() >> 4, origin.getZ() >> 4, false);
            try {
                policy.setWorld(prior);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenSucceed();
    }

    @GameTest(templateNamespace = "minecraft", template = "bastion/mobs/empty",
            batch = "team_hunt_dependencies", timeoutTicks = 2000)
    public static void rabbitHidePickupByTeammateFeedsVanillaLeatherRecipe(GameTestHelper helper) throws IOException {
        var level = helper.getLevel();
        var origin = new BlockPos(833112, 234, 833112);
        level.setChunkForced(origin.getX() >> 4, origin.getZ() >> 4, true);
        for (int x = -5; x <= 5; x++) for (int z = -5; z <= 5; z++) {
            level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            for (int y = 0; y < 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
        }
        var connection = ProbeOwner.connectWithoutWorldJoin(level, origin.west(3));
        var owner = connection.player();
        var policy = SpaceService.socialPolicy(level.getServer());
        var prior = policy.world();
        var permissions = new SocialPolicyStore.ActivityPermissions(true, true);
        policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE)
                .withFreeWorld(true).withActivityPermissions(permissions));
        var hunter = spawn(helper, level, origin, owner.getUUID());
        var peer = spawn(helper, level, origin.south(2), owner.getUUID());
        var spare = spawn(helper, level, origin.north(3), owner.getUUID());
        peer.setOrderedToSit(true);
        spare.setOrderedToSit(true);
        hunter.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
        var members = new java.util.ArrayList<Actor>();
        for (var maid : List.of(hunter, peer, spare)) {
            String stableId = MaidStableIdHelper.getOrCreateStableId(maid);
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), stableId);
            policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(permissions));
            members.add(Actor.maid(UUID.fromString(stableId)));
        }
        var zero = seededRabbit(helper, level, hunter, origin.east(), false);
        var source = new Rabbit[1];
        var caught = new ItemEntity[1];
        Consumer<MaidPickupEvent.ItemResultPre> allowPeerFirst = event -> {
            if (event.getMaid() != hunter) return;
            if (caught[0] == null && !event.isSimulate() && event.getEntityItem().getItem().is(Items.RABBIT_HIDE)) {
                caught[0] = event.getEntityItem();
            }
            if (event.getEntityItem() == caught[0]) event.setCanceled(true);
        };
        var group = new UUID[1];
        helper.startSequence().thenIdle(5).thenExecute(() -> {
            try {
                var created = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.CREATE,
                        null, 0, "Hunt materials", members));
                helper.assertTrue(created.status() == Status.OK, "The three test maids must form a real group");
                group[0] = created.groups().getFirst().id();
                var previous = GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.SCHEDULING, group[0], 0, "", List.of())).scheduling();
                var enabled = new Scheduling(previous.opening(), Math.max(1, previous.playerRounds()),
                        previous.autonomousRounds());
                GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(),
                        Action.UPDATE_SCHEDULING, group[0], 0, "", List.of(), previous, enabled));
                GroupChatGameTestAccess.handleRequest(owner, new Request(UUID.randomUUID(), Action.SEND, group[0], 0,
                        "【不限感知】带回皮革 x1", List.of()));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, group[0]);
            helper.assertTrue(status != null && status.audit().stream().anyMatch(row ->
                    row.detail().contains(zero.getUUID().toString())
                            && row.detail().contains("hunt_pickup_unconfirmed")), "A zero-hide kill must leave no credit");
            helper.assertTrue(status.audit().stream().noneMatch(row -> row.request().equals("hunt_pickup")),
                    "The real animal kill alone must produce no pickup receipt");
        }).thenExecute(() -> {
            NeoForge.EVENT_BUS.addListener(allowPeerFirst);
            source[0] = seededRabbit(helper, level, hunter, origin.east(), true);
        }).thenWaitUntil(() -> helper.assertTrue(caught[0] != null, "Hunter must pursue a real hide drop"))
        .thenWaitUntil(() -> {
            var drop = caught[0];
            helper.assertTrue(!drop.isRemoved() && !drop.hasPickUpDelay(), "Waiting for the same live hide to become collectible");
            helper.assertTrue(AgentGoalDelivery.count(peer, "minecraft:rabbit_hide") == 0
                    && AgentGoalDelivery.count(hunter, "minecraft:rabbit_hide") == 0,
                    "Neither maid has the hide before the native pickup");
        }).thenExecute(() -> {
            var drop = caught[0];
            peer.setPos(drop.getX(), drop.getY(), drop.getZ() + 0.8);
            helper.assertTrue(peer.pickupItem(drop, false) && drop.isRemoved(), "Peer must pick up the same live drop");
            NeoForge.EVENT_BUS.unregister(allowPeerFirst);
            helper.assertTrue(AgentGoalDelivery.count(peer, "minecraft:rabbit_hide") == 1
                    && AgentGoalDelivery.count(hunter, "minecraft:rabbit_hide") == 0,
                    "The hide must be credited to the peer's real backpack");
            peer.setOrderedToSit(false);
        }).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, group[0]);
            helper.assertTrue(status.audit().stream().anyMatch(row -> row.request().equals("hunt_pickup")
                    && row.maid().equals(peer.getUUID()) && row.detail().contains(caught[0].getUUID().toString())
                    && row.detail().contains(source[0].getUUID().toString())
                    && row.detail().contains(hunter.getUUID().toString())
                    && row.detail().contains("minecraft:leather")), "Peer pickup must retain the order and recipe path");
            helper.assertTrue(AgentGoalDelivery.count(hunter, "minecraft:rabbit_hide") == 1
                    && AgentGoalDelivery.count(peer, "minecraft:rabbit_hide") == 0, "Peer stock must be handed over");
        }).thenExecute(() -> {
            seededRabbit(helper, level, hunter, origin.east(), true);
            seededRabbit(helper, level, hunter, origin.east(2), true);
            seededRabbit(helper, level, hunter, origin.south(2), true);
        }).thenWaitUntil(() -> {
            var status = GroupTeamDelegation.teamStatus(owner, group[0]);
            helper.assertTrue("completed".equals(status.terminal()), "Waiting for the real leather delivery");
            helper.assertTrue(owner.getInventory().countItem(Items.LEATHER) == 1
                    && AgentGoalDelivery.count(hunter, "minecraft:rabbit_hide") == 0, "Vanilla craft must consume the hides");
            helper.assertTrue(status.audit().stream().anyMatch(row -> row.request().equals("craft")
                    && row.detail().contains("\"recipe\":\"minecraft:leather\"")
                    && row.detail().contains("\"input_stock_before\":{\"minecraft:rabbit_hide\":4}")),
                    "The craft receipt must show the four real hides used by the vanilla recipe");
        }).thenIdle(40).thenExecute(() -> {
            helper.assertTrue(owner.getInventory().countItem(Items.LEATHER) == 1,
                    "Completed work must not deliver the leather again");
            for (var maid : List.of(hunter, peer, spare)) maid.discard();
            connection.close();
            level.setChunkForced(origin.getX() >> 4, origin.getZ() >> 4, false);
            try {
                policy.setWorld(prior);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).thenSucceed();
        helper.runAfterDelay(1999, () -> NeoForge.EVENT_BUS.unregister(allowPeerFirst));
    }

    private static Rabbit seededRabbit(GameTestHelper helper, ServerLevel level, EntityMaid hunter,
                                       BlockPos pos, boolean hide) {
        var rabbit = new Rabbit(EntityType.RABBIT, level);
        rabbit.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        rabbit.setNoAi(true);
        var proxy = AgentToolUse.proxy(level, hunter);
        var context = new LootParams.Builder(level)
                .withParameter(LootContextParams.THIS_ENTITY, rabbit)
                .withParameter(LootContextParams.ORIGIN, rabbit.position())
                .withParameter(LootContextParams.DAMAGE_SOURCE, level.damageSources().playerAttack(proxy))
                .withParameter(LootContextParams.ATTACKING_ENTITY, proxy)
                .withParameter(LootContextParams.DIRECT_ATTACKING_ENTITY, proxy)
                .withParameter(LootContextParams.LAST_DAMAGE_PLAYER, proxy)
                .create(LootContextParamSets.ENTITY);
        var table = level.getServer().reloadableRegistries().getLootTable(rabbit.getLootTable());
        // Nearby legacy RNG seeds can all take the same first branch. Spread the search
        // over the seed space while retaining deterministic vanilla loot evaluation.
        var seed = java.util.stream.LongStream.rangeClosed(1, 256)
                .map(value -> value * 0x9E3779B97F4A7C15L).filter(value ->
                table.getRandomItems(context, value).stream().anyMatch(stack -> stack.is(Items.RABBIT_HIDE)) == hide)
                .findFirst().orElseThrow(() -> new IllegalStateException("No vanilla rabbit loot seed at "
                        + pos.toShortString() + " for " + rabbit.getLootTable().location() + ", expected hide=" + hide));
        var tag = rabbit.saveWithoutId(new CompoundTag());
        tag.putString("DeathLootTable", rabbit.getLootTable().location().toString());
        tag.putLong("DeathLootTableSeed", seed);
        rabbit.load(tag);
        helper.assertTrue(level.addFreshEntity(rabbit), "Seeded vanilla rabbit must spawn");
        return rabbit;
    }

    private static EntityMaid spawn(GameTestHelper helper, ServerLevel level, BlockPos pos, UUID owner) {
        var maid = new EntityMaid(level);
        maid.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner);
        maid.setHomeModeEnable(false);
        maid.setTask(TaskManager.getIdleTask());
        maid.setPersistenceRequired();
        maid.setMaidBackpackType(new BigBackpack());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        MaidStableIdHelper.getOrCreateStableId(maid);
        helper.assertTrue(PhoneHelper.hasPhone(maid), "Provision participant must wear a real phone");
        helper.assertTrue(level.addFreshEntity(maid), "Phone-equipped maid must spawn");
        return maid;
    }
}
