package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.level.block.CropGrowEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentRanchReplanningGameTest {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private static BlockPos worksite(int index) {
        return new BlockPos(834_056 + index * 16_384, 234, 834_056);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_carrot_friendly", timeoutTicks = 700)
    public static void nightZombieSuppliesOneMissingCarrot(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 101, Items.CARROT, true, false, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_potato_friendly", timeoutTicks = 700)
    public static void nightZombieSuppliesOneMissingPotato(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 102, Items.POTATO, true, false, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_carrot_native", timeoutTicks = 700)
    public static void nightZombieNativeCarrotIsNotSupplemented(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 103, Items.CARROT, true, true, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_potato_native", timeoutTicks = 700)
    public static void nightZombieNativePotatoDeliversWithFriendlyOff(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 104, Items.POTATO, false, true, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_potato_disabled", timeoutTicks = 700)
    public static void nightZombieMissingPotatoStaysMissingWithFriendlyOff(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 105, Items.POTATO, false, false, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_beetroot", timeoutTicks = 700)
    public static void nightBeetrootOrderDoesNotHuntZombie(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 106, Items.BEETROOT, true, false, true);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_zombie_spawning_disabled", timeoutTicks = 700)
    public static void nightZombieMissingCropStaysMissingWhenMobSpawningOff(GameTestHelper helper) throws IOException {
        zombieCrop(helper, 107, Items.CARROT, true, false, false);
    }

    private static void zombieCrop(GameTestHelper helper, int site, Item item, boolean friendly,
                                   boolean nativeTarget, boolean mobSpawning) throws IOException {
        var trial = new Trial(helper, worksite(site));
        trial.night();
        setFriendlyResources(trial, friendly);
        var level = trial.level;
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(mobSpawning, level.getServer());
        level.getGameRules().getRule(GameRules.RULE_DOMOBLOOT).set(true, level.getServer());
        var owner = trial.connection.player();
        boolean beetroot = item == Items.BEETROOT;
        boolean supplemented = friendly && mobSpawning && !nativeTarget && !beetroot;
        int expected = nativeTarget || supplemented ? 1 : 0;
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        var hunter = trial.maids.getFirst();
        hunter.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_AXE));
        var zombie = new net.minecraft.world.entity.monster.Zombie(EntityType.ZOMBIE, level);
        trial.spawnLootSource(zombie, hunter, trial.origin.east(2), item, nativeTarget);

        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    helper.assertTrue(level.isNight() && owner.getInventory().countItem(item) == 0
                                    && level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING) == mobSpawning
                                    && level.getGameRules().getBoolean(GameRules.RULE_DOMOBLOOT),
                            "The order must start at night with an empty player inventory");
                    trial.send("带回" + itemId + " x1");
                    hunter.setOrderedToSit(false);
                }).thenWaitUntil(() -> {
                    var status = trial.status();
                    helper.assertTrue(status.assignments().stream().anyMatch(row -> hunter.getUUID().equals(row.maid()))
                                    || !zombie.isAlive(), "The ordinary order must assign the hunter");
                    if (!beetroot) helper.assertTrue(!zombie.isAlive(), "Waiting for the native zombie kill");
                    if (expected > 0) helper.assertTrue(owner.getInventory().countItem(item) == expected,
                            "Waiting for the actual crop in the owner's inventory");
                }).thenIdle(40).thenExecute(() -> {
                    var audit = trial.status().audit();
                    var kills = audit.stream()
                            .filter(row -> row.detail().contains("\"entity_uuid\":\"" + zombie.getUUID() + "\"")
                                    && row.detail().contains("\"killed\":true")).toList();
                    helper.assertTrue(owner.getInventory().countItem(item) == expected
                                    && trial.stock(hunter, item) == 0
                                    && level.getEntitiesOfClass(ItemEntity.class, zombie.getBoundingBox().inflate(8),
                                        drop -> drop.getItem().is(item)).isEmpty(),
                            "The final player and worker inventories must match the permitted crop count");
                    if (beetroot) {
                        helper.assertTrue(zombie.isAlive() && zombie.getHealth() == 1.0F && kills.isEmpty()
                                        && audit.stream().noneMatch(row -> row.detail().contains("friendly_crop_drop")),
                                "A beetroot order must leave the real zombie untouched");
                        LOGGER.info("Night crop order={} zombie={} health={} owner_count=0",
                                itemId, zombie.getUUID(), zombie.getHealth());
                        return;
                    }
                    helper.assertTrue(kills.size() == 1 && !zombie.isAlive(), "Exactly one native kill must be recorded");
                    var kill = JsonParser.parseString(kills.getFirst().detail()).getAsJsonObject()
                            .getAsJsonObject("result");
                    var pickup = kill.getAsJsonObject("pickup");
                    var entities = pickup.getAsJsonArray("entities");
                    helper.assertTrue(kill.get("entity_type").getAsString().equals("minecraft:zombie")
                                    && kill.has("friendly_crop_drop") == supplemented
                                    && (!supplemented || kill.get("friendly_crop_drop").getAsString().equals(itemId))
                                    && pickup.get("proven_items").getAsInt() == expected && entities.size() == expected,
                            "The native kill receipt must reconcile the drop and compensation count");
                    var deliveries = audit.stream().filter(row -> row.request().equals("delivery")).toList();
                    helper.assertTrue(deliveries.size() == expected, "Only a real drop can produce one delivery");
                    if (expected > 0) {
                        var drop = entities.get(0).getAsJsonObject();
                        var delivery = JsonParser.parseString(deliveries.getFirst().detail()).getAsJsonObject();
                        helper.assertTrue(drop.get("item").getAsString().equals(itemId)
                                        && drop.get("initial").getAsInt() == 1 && drop.get("remaining").getAsInt() == 0
                                        && drop.get("inventory_gain").getAsInt() == 1 && drop.get("proven").getAsInt() == 1
                                        && level.getEntity(UUID.fromString(drop.get("uuid").getAsString())) == null
                                        && delivery.get("transferred").getAsInt() == 1
                                        && delivery.get("owner_before").getAsInt() == 0
                                        && delivery.get("owner_after").getAsInt() == 1,
                                "The spawned drop must be collected and reconciled with the physical handoff");
                    }
                    LOGGER.info("Night crop order={} friendly={} mob_spawning={} native_target={} kill={} delivery={} owner_count={}",
                            itemId, friendly, mobSpawning, nativeTarget, kill, deliveries, expected);
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_crop_meal", timeoutTicks = 1000)
    public static void ordinaryWheatUsesStockedBoneMeal(GameTestHelper helper) throws IOException {
        ordinaryStockedWheat(helper, 6, Items.BONE_MEAL);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_crop_bone", timeoutTicks = 1000)
    public static void ordinaryWheatCraftsStockedBone(GameTestHelper helper) throws IOException {
        ordinaryStockedWheat(helper, 7, Items.BONE);
    }

    private static void ordinaryStockedWheat(GameTestHelper helper, int site, Item stock) throws IOException {
        var trial = new Trial(helper, worksite(site));
        var maid = trial.maids.getFirst();
        var crop = trial.wheat(trial.origin.south(2), 6);
        var spare = trial.wheat(crop.east(), 6);
        trial.randomTicks(0);
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(stock));
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("1分钟：带回小麦 x1", maid))
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    boolean bone = stock == Items.BONE;
                    trial.receipt(maid, "intent/farm_acceleration", bone ? "choice=craft_bone_meal" : "choice=use_bone_meal");
                    trial.receipt(maid, null, "\"bone_meal_used\":1", "\"age_after\":7");
                    if (bone) trial.receipt(maid, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"net_gain\":3");
                    helper.assertTrue(trial.stock(maid, Items.BONE) == 0
                                    && trial.stock(maid, Items.BONE_MEAL) == (bone ? 2 : 0),
                            "The inventory must show one application and only the expected recipe yield");
                    helper.assertTrue(List.of(crop, spare).stream().filter(pos ->
                                    trial.level.getBlockState(pos).is(Blocks.WHEAT)
                                            && trial.level.getBlockState(pos).getValue(CropBlock.AGE) == 6).count() == 1,
                            "The unused crop must stay at its original age");
                    trial.assertReleased();
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_crop_wait", timeoutTicks = 1200)
    public static void ordinaryWheatWaitsForNearMaturity(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(8));
        var maid = trial.maids.getFirst();
        var crop = trial.wheat(trial.origin.south(2), 6);
        // Keep this crop at age six during planning while the chunk still receives random ticks.
        trial.holdRandomGrowth(crop);
        trial.randomTicks(1);
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.BONE_MEAL));
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("20分钟：带回小麦 x1", maid))
                .thenWaitUntil(() -> {
                    trial.receipt(maid, "intent/farm_acceleration", "choice=wait_natural_growth");
                    var state = trial.level.getBlockState(crop);
                    helper.assertTrue(state.is(Blocks.WHEAT) && state.getValue(CropBlock.AGE) == 6
                                    && AgentCropAction.hasRandomTicks(trial.level, crop)
                                    && trial.stock(maid, Items.BONE_MEAL) == 1,
                            "The wait decision must leave age-six wheat and the supplied bone meal intact in a ticking chunk");
                })
                .thenExecute(() -> {
                    trial.releaseRandomGrowth();
                    trial.randomTicks(512);
                })
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    helper.assertTrue(trial.stock(maid, Items.BONE_MEAL) == 1
                                    && trial.status().audit().stream().noneMatch(row ->
                                            row.detail().contains("\"bone_meal_used\"") || "hunt_pickup".equals(row.request())),
                            "Random ticks must finish the crop with the supplied bone meal untouched");
                    trial.assertReleased();
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_crop_night_hunt", timeoutTicks = 1800)
    public static void ordinaryWheatHuntsAgainAfterEmptyVanillaLoot(GameTestHelper helper) throws IOException {
        ordinaryNightWheat(helper, false);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_crop_team_hunt", timeoutTicks = 1800)
    public static void ordinaryWheatKeepsFarmerAtFieldWhileTeammateSuppliesBone(GameTestHelper helper) throws IOException {
        ordinaryNightWheat(helper, true);
    }

    private static void ordinaryNightWheat(GameTestHelper helper, boolean team) throws IOException {
        var trial = new Trial(helper, worksite(team ? 10 : 9));
        var farmer = trial.maids.getFirst();
        var hunter = team ? trial.maids.get(1) : farmer;
        trial.night();
        trial.randomTicks(0);
        var field = trial.wheat(trial.origin.south(2), 6);
        hunter.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.IRON_AXE));
        var emptyLoot = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, trial.level);
        var boneLoot = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, trial.level);
        var huntingGround = trial.origin.offset(-3, 0, 1);
        trial.spawnLootSource(emptyLoot, hunter, huntingGround, Items.BONE, false);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("2分钟：带回小麦 x1", farmer))
                .thenWaitUntil(() -> helper.assertTrue(trial.status().assignments().stream()
                        .anyMatch(row -> row.maid().equals(farmer.getUUID()) && row.item().equals("minecraft:wheat")),
                        "Waiting for the designated farmer's wheat lease"))
                .thenExecute(() -> hunter.setOrderedToSit(false))
                .thenWaitUntil(() -> helper.assertTrue(!emptyLoot.isAlive(), "Waiting for the no-bone skeleton kill"))
                .thenExecute(() -> {
                    trial.receipt(hunter, null, emptyLoot.getUUID().toString(), "\"proven_items\":0");
                    if (team) helper.assertTrue(farmer.blockPosition().distSqr(field) <= 9,
                            "The wheat worker must remain at the field during the teammate's hunt");
                    helper.assertTrue(trial.stock(hunter, Items.BONE) == 0
                                    && trial.stock(farmer, Items.BONE_MEAL) == 0
                                    && trial.connection.player().getInventory().countItem(Items.WHEAT) == 0,
                            "A kill with no bone must credit neither fertilizer nor wheat");
                    trial.spawnLootSource(boneLoot, hunter, huntingGround.west(), Items.BONE);
                }).thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    trial.receipt(farmer, "intent/farm_acceleration", team ? "choice=request_team_hunt" : "choice=hunt_for_bone");
                    trial.receipt(hunter, "equip", "minecraft:iron_axe");
                    var pickup = trial.receipt(hunter, "hunt_pickup", boneLoot.getUUID().toString(),
                            "\"item\":\"minecraft:bone\"", "\"inventory_gain\":1");
                    var craft = trial.receipt(farmer, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"net_gain\":3");
                    var applied = trial.receipt(farmer, null, "\"bone_meal_used\":1", "\"age_after\":7");
                    if (team) {
                        var handoff = trial.receipt(farmer, "team_handoff", hunter.getUUID().toString(), "minecraft:bone");
                        helper.assertTrue(pickup.tick() <= handoff.tick() && handoff.tick() <= craft.tick()
                                        && trial.stock(hunter, Items.BONE) == 0
                                        && trial.stock(farmer, Items.BONE) == 0,
                                "The field worker must receive the teammate's actual bone before crafting");
                    }
                    helper.assertTrue(!boneLoot.isAlive() && pickup.tick() <= craft.tick() && craft.tick() <= applied.tick()
                                    && trial.stock(farmer, Items.BONE_MEAL) == 2,
                            "Vanilla loot must become real fertilizer before the owner's wheat delivery");
                }).thenWaitUntil(trial::assertReleased).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_fertilizer_replanning", timeoutTicks = 1800)
    public static void replacesUnreachableTableAndCraftsHuntingAxe(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(0));
        var level = trial.level;
        level.getServer().setDifficulty(Difficulty.NORMAL, true);
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, level.getServer());
        var first = trial.maids.getFirst();
        first.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.OAK_PLANKS, 3));
        first.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.STICK, 2));

        var blocked = trial.origin.offset(5, 3, 0);
        var usable = trial.origin.west(7);
        // Keep the elevated table visible but outside reach from every walkable edge.
        for (var floor : BlockPos.betweenClosed(trial.origin.offset(1, -1, -4), trial.origin.offset(9, -1, 4))) {
            level.setBlockAndUpdate(floor, Blocks.AIR.defaultBlockState());
        }
        level.setBlockAndUpdate(blocked, Blocks.CRAFTING_TABLE.defaultBlockState());
        level.setBlockAndUpdate(blocked.above(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(usable, Blocks.CRAFTING_TABLE.defaultBlockState());
        var crop = trial.origin.offset(-4, 0, 2);
        level.setBlockAndUpdate(crop.below(), Blocks.FARMLAND.defaultBlockState());
        level.setBlockAndUpdate(crop.below().south(), Blocks.WATER.defaultBlockState());
        level.setBlockAndUpdate(crop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 6));
        var skeleton = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, level);
        skeleton.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        trial.spawnLootSource(skeleton, first, trial.origin.offset(-4, 0, -2), Items.BONE);

        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    var blockedStands = AgentReachInteract.standCandidates(level, blocked, false, 1.62D);
                    var usableStands = AgentReachInteract.standCandidates(level, usable, false, 1.62D);
                    helper.assertTrue(blockedStands.isEmpty() && !usableStands.isEmpty(),
                            "The suspended table must lack interaction stands and the working table must have them");
                    LOGGER.info("Hunting axe worksite geometry blocked={} stands={} usable={} stands={}",
                            blocked, blockedStands, usable, usableStands);
                })
                .thenExecute(() -> {
                    trial.send("带回小麦 x1；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥");
                    first.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> {
                    var status = trial.status();
                    helper.assertTrue("completed".equals(status.terminal()), "Waiting for wheat delivery after hunted fertilizer");
                    var crafted = trial.receipt(first, null, "\"reason\":\"crafted\"", target(usable),
                            "\"recipe\":\"minecraft:wooden_axe\"", "\"crafting_table_used\":true", "\"net_gain\":1");
                    var inputs = com.google.gson.JsonParser.parseString(crafted.detail()).getAsJsonObject()
                            .getAsJsonObject("result").getAsJsonArray("consumed");
                    var consumed = new java.util.HashMap<String, Integer>();
                    for (var element : inputs) {
                        var input = element.getAsJsonObject();
                        consumed.merge(input.get("item").getAsString(), input.get("count").getAsInt(), Integer::sum);
                    }
                    helper.assertTrue(consumed.equals(java.util.Map.of("minecraft:oak_planks", 3, "minecraft:stick", 2))
                                    && level.getBlockState(usable).is(Blocks.CRAFTING_TABLE)
                                    && level.mayInteract(trial.connection.player(), usable)
                                    && trial.stock(first, Items.WOODEN_AXE) == 1,
                            "The native axe craft must use the permitted worksite and consume its actual inputs");
                    var pickup = trial.receipt(first, "hunt_pickup", skeleton.getUUID().toString(),
                            "\"item\":\"minecraft:bone\"", "\"inventory_gain\":");
                    var meal = trial.receipt(first, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"consumed\":");
                    var applied = trial.receipt(first, null, "\"bone_meal_used\":", "\"age_after\":7");
                    helper.assertTrue(crafted.tick() <= pickup.tick()
                                    && pickup.tick() <= meal.tick() && meal.tick() <= applied.tick(),
                            "The permitted axe craft must precede native bone pickup, recipe and fertilization");
                    helper.assertTrue(!skeleton.isAlive() && level.getBlockState(crop).isAir()
                                    && trial.connection.player().getInventory().countItem(Items.WHEAT) == 1,
                            "The skeleton was hunted and the fertilized crop reached the owner");
                    trial.assertReleased();
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_hunted_bone_handoff", timeoutTicks = 2400)
    public static void farmerHarvestsWhileTeammateCraftsAndHunts(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(119));
        trial.night();
        trial.randomTicks(1);
        var farmer = trial.maids.getFirst();
        var hunter = trial.maids.get(1);
        farmer.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        hunter.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        farmer.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.WHEAT_SEEDS, 4));
        farmer.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.WOODEN_HOE));
        hunter.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.OAK_PLANKS, 3));
        hunter.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.STICK, 2));
        trial.level.setBlockAndUpdate(trial.origin.west(2), Blocks.CRAFTING_TABLE.defaultBlockState());
        var ripe = trial.wheat(trial.origin.offset(3, 0, 1), 7);
        var plots = List.of(ripe.east().below(), ripe.east(2).below());
        for (var soil : plots) {
            trial.level.setBlockAndUpdate(soil, Blocks.FARMLAND.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.FarmBlock.MOISTURE, 7));
            trial.level.setBlockAndUpdate(soil.south(), Blocks.WATER.defaultBlockState());
        }
        var skeleton = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, trial.level);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.assertWheatPlantingSites(plots);
                    trial.sendWheat("带回小麦 x3；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥", farmer);
                })
                .thenWaitUntil(() -> trial.receipt(farmer, null, "\"reason\":\"harvested\"", "\"backpack_gain\":1"))
                .thenExecute(() -> hunter.setOrderedToSit(false))
                .thenWaitUntil(() -> {
                    trial.receipt(farmer, null, "\"item\":\"minecraft:wheat_seeds\"", "minecraft:wheat");
                    trial.receipt(hunter, null, "\"recipe\":\"minecraft:wooden_axe\"", "\"net_gain\":1");
                    helper.assertTrue(trial.status().assignments().stream().anyMatch(row ->
                                    row.maid().equals(hunter.getUUID()) && row.item().equals("minecraft:bone"))
                                    && trial.stock(farmer, Items.WHEAT) == 1
                                    && trial.connection.player().getInventory().countItem(Items.WHEAT) == 0,
                            "The farmer keeps the early harvest while the unarmed teammate makes a weapon");
                })
                .thenExecute(() -> trial.spawnLootSource(skeleton, hunter, trial.origin.west(4), Items.BONE))
                .thenWaitUntil(() -> {
                    var pickup = trial.receipt(hunter, "hunt_pickup", skeleton.getUUID().toString(), "\"inventory_gain\":1");
                    var handoff = trial.receipt(farmer, "team_handoff", hunter.getUUID().toString(), "\"item\":\"minecraft:bone\"");
                    var craft = trial.receipt(farmer, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"net_gain\":3");
                    var applied = trial.receipt(farmer, null, "\"bone_meal_used\":1", "\"ok\":true");
                    helper.assertTrue(!skeleton.isAlive() && pickup.tick() <= handoff.tick()
                                    && handoff.tick() <= craft.tick() && craft.tick() <= applied.tick(),
                            "The farmer must consume fertilizer made from the hunter's actual vanilla bone");
                    LOGGER.info("Parallel wheat pickup={} handoff={} craft={} fertilizing={}", pickup, handoff, craft, applied);
                    trial.randomTicks(512);
                })
                .thenWaitUntil(() -> trial.assertWheatDelivered(3))
                .thenWaitUntil(trial::assertReleased).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_fertilizer_at_quota", timeoutTicks = 3600)
    public static void farmerAtQuotaWaitsAndRefreshesOneMatureCropForHuntedMeal(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(120));
        trial.night();
        trial.level.setDayTime(6000);
        trial.randomTicks(1);
        var farmer = trial.maids.getFirst();
        var hunter = trial.maids.get(1);
        farmer.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        hunter.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        farmer.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.WHEAT, 2));
        farmer.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.WHEAT_SEEDS, 4));
        hunter.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.OAK_PLANKS, 3));
        hunter.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.STICK, 2));
        trial.level.setBlockAndUpdate(trial.origin.west(2), Blocks.CRAFTING_TABLE.defaultBlockState());
        var first = trial.wheat(trial.origin.offset(3, 0, 1), 7);
        var second = trial.wheat(first.east(), 7);
        var plots = List.of(first, second);
        var skeleton = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, trial.level);
        int[] waitingSeeds = {0};
        long[] waitingSince = {0};
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("带回小麦 x1；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥", farmer))
                .thenWaitUntil(() -> trial.receipt(farmer, null, "\"reason\":\"harvested\"", "\"backpack_gain\":1"))
                .thenExecute(() -> hunter.setOrderedToSit(false))
                .thenWaitUntil(() -> {
                    trial.receipt(farmer, null, "\"item\":\"minecraft:wheat_seeds\"", "\"reason\":\"used_item\"");
                    trial.receipt(hunter, null, "\"recipe\":\"minecraft:wooden_axe\"", "\"net_gain\":1");
                    helper.assertTrue(!trial.level.isNight() && trial.stock(farmer, Items.WHEAT) == 3,
                            "The farmer must hold one net wheat and the hunter must prepare an axe during daylight");
                    trial.randomTicks(512);
                })
                .thenWaitUntil(() -> helper.assertTrue(plots.stream().allMatch(crop -> {
                    var state = trial.level.getBlockState(crop);
                    return state.is(Blocks.WHEAT) && AgentCropAction.mature(state);
                }), "Waiting for the saved wheat to mature naturally"))
                .thenExecute(() -> {
                    trial.randomTicks(1);
                    waitingSeeds[0] = trial.stock(farmer, Items.WHEAT_SEEDS);
                    waitingSince[0] = trial.level.getGameTime();
                })
                .thenIdle(400)
                .thenExecute(() -> {
                    helper.assertTrue(trial.level.getGameTime() - waitingSince[0] >= 400
                                    && trial.stock(farmer, Items.WHEAT) == 3
                                    && trial.stock(farmer, Items.WHEAT_SEEDS) == waitingSeeds[0]
                                    && trial.connection.player().getInventory().countItem(Items.WHEAT) == 0
                                    && plots.stream().allMatch(crop -> trial.level.getBlockState(crop).is(Blocks.WHEAT)
                                            && AgentCropAction.mature(trial.level.getBlockState(crop))),
                            "While waiting for the hunt, both ripe crops and both private stocks must remain stable");
                    LOGGER.info("Wheat quota held gameTicks={} wheat=3 seeds={} maturePlots={}",
                            trial.level.getGameTime() - waitingSince[0], waitingSeeds[0], plots);
                    trial.night();
                    trial.spawnLootSource(skeleton, hunter, trial.origin.west(4), Items.BONE);
                })
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    var pickup = trial.receipt(hunter, "hunt_pickup", skeleton.getUUID().toString(), "\"inventory_gain\":1");
                    var handoff = trial.receipt(farmer, "team_handoff", hunter.getUUID().toString(), "\"item\":\"minecraft:bone\"");
                    var craft = trial.receipt(farmer, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"net_gain\":3");
                    var applied = trial.receipt(farmer, null, "\"bone_meal_used\":1", "\"age_before\":0", "\"ok\":true");
                    var delivery = trial.receipt(farmer, "delivery", "\"transferred\":1");
                    var harvests = trial.status().audit().stream().filter(row -> farmer.getUUID().equals(row.maid())
                            && "native_receipt".equals(row.phase()) && !row.request().startsWith("intent/")
                            && row.detail().contains("\"reason\":\"harvested\"")
                            && row.detail().contains("\"product\":\"minecraft:wheat\"")).toList();
                    helper.assertTrue(!skeleton.isAlive() && harvests.size() == 2 && pickup.tick() <= handoff.tick()
                                    && handoff.tick() <= craft.tick() && craft.tick() <= harvests.getLast().tick()
                                    && harvests.getLast().tick() <= applied.tick() && applied.tick() <= delivery.tick()
                                    && trial.stock(farmer, Items.WHEAT) == 3 && trial.stock(farmer, Items.BONE_MEAL) == 2,
                            "Only one crop may be harvested after the meal is crafted, and only one meal may be spent before delivery");
                    LOGGER.info("Wheat quota pickup={} handoff={} craft={} refresh={} fertilizing={} delivery={}",
                            pickup, handoff, craft, harvests.getLast(), applied, delivery);
                })
                .thenWaitUntil(trial::assertReleased).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_irrigated_without_hoe", timeoutTicks = 6500)
    public static void irrigatedWheatOrderGathersWoodBeforeReturningToTill(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(116));
        var level = trial.level;
        var farmer = trial.maids.getFirst();
        trial.night();
        trial.randomTicks(1);
        farmer.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.WHEAT_SEEDS, 4));
        var soil = trial.origin.offset(2, -1, 1);
        var plots = List.of(soil, soil.east(), soil.south(), soil.east().south());
        plots.forEach(pos -> level.setBlockAndUpdate(pos, Blocks.DIRT.defaultBlockState()));
        var well = soil.north();
        level.setBlockAndUpdate(well, Blocks.WATER.defaultBlockState());
        level.setBlockAndUpdate(well.north(), Blocks.SEA_LANTERN.defaultBlockState());
        level.setBlockAndUpdate(soil.south(2), Blocks.SEA_LANTERN.defaultBlockState());

        // Put the rooted wood beyond local interaction range, with a walkable route from the irrigated field.
        var trunk = trial.origin.east(28);
        var chunks = new AgentGameTestCleanup(helper, () -> null, () -> null, () -> null, () -> null);
        for (int x = trial.origin.getX() >> 4; x <= (trunk.getX() + 3) >> 4; x++) {
            chunks.holdEntityTickingChunk(x, trunk.getZ() >> 4);
        }
        for (var pos : BlockPos.betweenClosed(trial.origin.offset(9, -1, -4), trunk.offset(3, -1, 4))) {
            level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        }
        var roots = List.of(trunk, trunk.south(2), trunk.north(2));
        for (var root : roots) {
            level.setBlockAndUpdate(root.below(), Blocks.DIRT.defaultBlockState());
            for (int y = 0; y < 4; y++) level.setBlockAndUpdate(root.above(y), Blocks.OAK_LOG.defaultBlockState());
            // The placed crown already touches a log. Set its natural leaf distance before random ticks start.
            level.setBlockAndUpdate(root.above(4), Blocks.OAK_LEAVES.defaultBlockState()
                    .setValue(LeavesBlock.DISTANCE, 1));
        }
        var skeleton = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, level);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.assertWheatPlantingSites(plots);
                    helper.assertTrue(level.getFluidState(well).isSource() && plots.stream()
                                    .allMatch(pos -> level.getBlockState(pos).is(Blocks.DIRT)),
                            "The four plots must start as untilled dirt beside the source");
                    for (var maid : trial.maids) {
                        var bag = maid.getAvailableBackpackInv();
                        helper.assertTrue(maid.getMainHandItem().isEmpty() && maid.getOffhandItem().isEmpty()
                                        && IntStream.range(0, bag.getSlots()).allMatch(slot -> {
                                            var stack = bag.getStackInSlot(slot);
                                            return maid == farmer && slot == 0
                                                    ? stack.is(Items.WHEAT_SEEDS) && stack.getCount() == 4
                                                    : stack.isEmpty();
                                        }),
                                "The crew's only starting input must be the farmer's four seeds");
                    }
                    trial.sendWheat("带回小麦 x1；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥", farmer);
                })
                .thenWaitUntil(() -> {
                    var goal = encounterGoal(trial);
                    var data = AgentGoalSavedData.get(level.getServer());
                    // Record the four irrigated soils at the same point as completed field preparation.
                    var access = soil.west().above();
                    helper.assertTrue(AgentScoutObservation.isUsableStand(level, access), "The plot must have a usable access stand");
                    data.putTeamField(goal, "minecraft:wheat", new AgentFarmPlot(access, farmer.getUUID(),
                            plots.stream().map(AgentFarmPlot.Cell::empty).toList(), goal.createdGameTime()), level.getGameTime());
                })
                .thenWaitUntil(() -> {
                    var goal = encounterGoal(trial);
                    var ctx = AgentGoalService.backgroundContext(level.getServer(), farmer.getUUID(), goal.id()).orElseThrow();
                    helper.assertTrue(ctx.maid() == farmer && goal.perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED
                                    && ctx.owner().mayBuild(), "The assigned farmer must have unlimited perception and build permission");
                    var rooted = roots.stream().filter(root -> !AgentNaturalTrunk.findRooted(level, root).isEmpty()).toList();
                    var source = AgentLocationSource.forSearch("minecraft:oak_log");
                    var confirmed = AgentSurfaceObservation.forTeam(ctx).confirmedLocations(ctx, source);
                    helper.assertTrue(rooted.stream().anyMatch(confirmed::contains),
                            "Waiting for rooted oak in the team's observation, roots=" + rooted + " confirmed=" + confirmed);
                    var root = rooted.stream().filter(confirmed::contains).findFirst().orElseThrow();
                    var stand = AgentLocationSearch.woodStand(ctx, root);
                    helper.assertTrue(stand != null && level.mayInteract(ctx.owner(), root)
                                    && farmer.isWithinRestriction(root) && farmer.canDestroyBlock(root),
                            "The observed oak root must be permitted and have a usable stand, root=" + root + " stand=" + stand);
                    var eye = new Vec3(stand.getX() + 0.5, AgentScoutObservation.standHeight(level, stand)
                            + farmer.getEyeHeight(), stand.getZ() + 0.5);
                    helper.assertTrue(AgentToolUse.hit(level, farmer, eye, root, null, AgentResourceAction.MAX_REACH) != null,
                            "The farmer must be able to hit the rooted log from the selected stand");
                    LOGGER.info("Irrigated field rooted={} confirmed={} root={} stand={} perception={} hit=true",
                            rooted, confirmed, root, stand, goal.perceptionMode());
                })
                .thenWaitUntil(() -> {
                    var located = trial.receipt(farmer, "intent/farm_wood", "item=minecraft:oak_log", "stand=");
                    var gathered = trial.receipt(farmer, null, "\"interaction\":\"gather_log\"",
                            "\"item\":\"minecraft:oak_log\"", "\"proven\":1");
                    var crafted = trial.receipt(farmer, null, "\"recipe\":\"minecraft:wooden_hoe\"", "\"net_gain\":1");
                    var tilled = trial.receipt(farmer, null, "\"reason\":\"used_item\"",
                            "\"item\":\"minecraft:wooden_hoe\"", "minecraft:farmland");
                    var planted = trial.receipt(farmer, null, "\"reason\":\"used_item\"",
                            "\"item\":\"minecraft:wheat_seeds\"", "minecraft:wheat");
                    helper.assertTrue(located.tick() <= gathered.tick() && gathered.tick() <= crafted.tick() && crafted.tick() <= tilled.tick()
                                    && tilled.tick() <= planted.tick() && trial.stock(farmer, Items.WOODEN_HOE) == 1
                                    && plots.stream().anyMatch(pos -> {
                                        var crop = level.getBlockState(pos.above());
                                        return level.getBlockState(pos).is(Blocks.FARMLAND) && crop.is(Blocks.WHEAT)
                                                && crop.getValue(CropBlock.AGE) < 7;
                                    }),
                            "The same farmer must gather logs, craft a hoe, till, and have immature wheat before the hunt");
                    LOGGER.info("Irrigated field source={} gather={} hoe={} till={} sow={}", located, gathered, crafted, tilled, planted);
                })
                .thenExecute(() -> trial.spawnLootSource(skeleton, farmer, trial.origin.west(3), Items.BONE))
                .thenWaitUntil(() -> {
                    var pickup = trial.receipt(farmer, "hunt_pickup", skeleton.getUUID().toString(),
                            "\"item\":\"minecraft:bone\"");
                    var crafted = trial.receipt(farmer, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"net_gain\":3");
                    var applied = trial.receipt(farmer, null, "\"bone_meal_used\":1");
                    helper.assertTrue(!skeleton.isAlive() && pickup.tick() <= crafted.tick() && crafted.tick() <= applied.tick(),
                            "The farmer must apply fertilizer crafted from the actual skeleton pickup");
                    LOGGER.info("Irrigated field pickup={} bone meal={} fertilizing={}", pickup, crafted, applied);
                    trial.randomTicks(512);
                })
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    var harvest = trial.receipt(farmer, null, "\"reason\":\"harvested\"", "\"backpack_gain\":1");
                    var delivery = trial.receipt(farmer, "delivery", "\"transferred\":1", "\"owner_after\":1");
                    helper.assertTrue(harvest.tick() <= delivery.tick() && trial.status().audit().stream().noneMatch(row ->
                                    "hunted_fertilizer_no_progress".equals(row.detail())),
                            "The farmer must keep the assignment from gathering through real delivery");
                    LOGGER.info("Irrigated field harvest={} delivery={}", harvest, delivery);
                })
                .thenWaitUntil(trial::assertReleased).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_carrot_stock", timeoutTicks = 1000)
    public static void ordinaryCarrotSpendsStockedBoneMeal(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(111));
        var maid = trial.maids.getFirst();
        trial.randomTicks(0);
        var crop = trial.carrot(trial.origin.south(2), 0);
        assertCarrotTopRay(trial, maid, crop);
        trial.carrot(crop, 6);
        assertCarrotTopRay(trial, maid, crop);
        var spare = trial.carrot(crop.east(), 6);
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.BONE_MEAL));
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("2分钟：带回胡萝卜 x1", maid))
                .thenWaitUntil(() -> {
                    trial.assertDelivered(Items.CARROT, 1);
                    trial.receipt(maid, "intent/farm_acceleration", "choice=use_bone_meal");
                    trial.receipt(maid, null, "\"bone_meal_used\":1", "\"age_before\":6", "\"age_after\":7");
                    trial.receipt(maid, "delivery", "\"item\":\"minecraft:carrot\"", "\"transferred\":1");
                    helper.assertTrue(trial.stock(maid, Items.BONE_MEAL) == 0 && List.of(crop, spare).stream()
                                    .filter(pos -> trial.level.getBlockState(pos).is(Blocks.CARROTS)
                                            && trial.level.getBlockState(pos).getValue(CropBlock.AGE) == 6).count() == 1,
                            "Only one application should be spent on the carrot order");
                    trial.assertReleased();
                }).thenSucceed();
    }

    private static void assertCarrotTopRay(Trial trial, EntityMaid maid, BlockPos crop) {
        var eye = crop.getCenter().add(0, 2, 0);
        var outline = trial.level.getBlockState(crop).getShape(trial.level, crop);
        double top = crop.getY() + outline.max(Direction.Axis.Y);
        var hit = AgentToolUse.hit(trial.level, maid, eye, crop, Direction.UP, AgentResourceAction.MAX_REACH);
        trial.helper.assertTrue(hit != null && hit.getBlockPos().equals(crop) && hit.getDirection() == Direction.UP
                        && Math.abs(hit.getLocation().y - top) < 1.0e-6,
                "The top-face ray must hit the carrot outline at y=" + top);
        var cover = crop.above();
        var previous = trial.level.getBlockState(cover);
        trial.level.setBlockAndUpdate(cover, Blocks.STONE.defaultBlockState());
        try {
            trial.helper.assertTrue(AgentToolUse.hit(trial.level, maid, eye, crop, Direction.UP,
                            AgentResourceAction.MAX_REACH) == null,
                    "The same ray must respect an intervening block");
        } finally {
            trial.level.setBlockAndUpdate(cover, previous);
        }
    }

    @GameTest(template = "workflow_empty", batch = "ranch_carrot_hunt", timeoutTicks = 1800)
    public static void namedCarrotOrderHuntsAndUsesRealBoneMeal(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(112));
        var maid = trial.maids.getFirst();
        trial.night();
        trial.randomTicks(0);
        trial.level.setBlockAndUpdate(trial.origin.west(2), Blocks.CRAFTING_TABLE.defaultBlockState());
        trial.carrot(trial.origin.south(2), 6);
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.OAK_PLANKS, 3));
        maid.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.STICK, 2));
        var skeleton = new net.minecraft.world.entity.monster.Skeleton(EntityType.SKELETON, trial.level);
        trial.spawnLootSource(skeleton, maid, trial.origin.offset(3, 0, -2), Items.BONE);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("带回胡萝卜 x1；过程：请自行制作武器，猎取骷髅的骨头做骨粉给胡萝卜施肥", maid))
                .thenWaitUntil(() -> {
                    trial.assertDelivered(Items.CARROT, 1);
                    var pickup = trial.receipt(maid, "hunt_pickup", skeleton.getUUID().toString(), "\"item\":\"minecraft:bone\"");
                    var meal = trial.receipt(maid, "craft", "\"recipe\":\"minecraft:bone_meal\"");
                    var applied = trial.receipt(maid, null, "\"bone_meal_used\":1", "\"age_after\":7");
                    helper.assertTrue(!skeleton.isAlive() && pickup.tick() <= meal.tick() && meal.tick() <= applied.tick()
                                    && trial.stock(maid, Items.BONE) == 0 && trial.stock(maid, Items.BONE_MEAL) == 2,
                            "The named carrot request must use fertilizer obtained through the native hunt");
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_death_lease", timeoutTicks = 1600)
    public static void unloadedLeaseResumesAndConfirmedDeathReleasesExactlyOnce(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(113));
        var first = trial.maids.getFirst();
        var survivor = trial.maids.get(1);
        var goal = new String[1];
        var reloaded = new EntityMaid[1];
        trial.randomTicks(0);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("带回小麦 x1", first))
                .thenWaitUntil(() -> goal[0] = encounterGoal(trial).id())
                .thenExecute(() -> {
                    var saved = first.saveWithoutId(new CompoundTag());
                    first.setRemoved(net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK);
                    survivor.setOrderedToSit(false);
                    reloaded[0] = new EntityMaid(trial.level);
                    reloaded[0].load(saved);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    assertOnlyLease(trial, first.getUUID(), goal[0]);
                    helper.assertTrue(trial.level.addFreshEntity(reloaded[0]), "The saved entity must rejoin by its original UUID");
                    trial.maids.set(0, reloaded[0]);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    assertOnlyLease(trial, first.getUUID(), goal[0]);
                    helper.assertTrue(AgentAutonomousWork.ownsTask(reloaded[0], encounterGoal(trial)),
                            "Reload must resume the original autonomous work lease");
                    reloaded[0].hurt(trial.level.damageSources().fall(), 1000);
                    helper.assertTrue(reloaded[0].isDeadOrDying(), "The worker must die through native damage");
                })
                .thenWaitUntil(() -> {
                    var status = trial.status();
                    helper.assertTrue(status.assignments().stream().anyMatch(row -> row.maid().equals(survivor.getUUID())
                                    && row.quantity() == 1 && !row.goal().equals(goal[0]))
                                    && status.assignments().stream().noneMatch(row -> row.goal().equals(goal[0])),
                            "Waiting for the survivor to claim exactly the outstanding work");
                })
                .thenExecute(() -> trial.wheat(survivor.blockPosition().south(2), 7))
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenIdle(40)
                .thenExecute(() -> {
                    trial.assertWheatDelivered(1);
                    helper.assertTrue(trial.status().audit().stream().filter(row -> row.phase().equals("released")
                                    && row.request().equals(goal[0]) && row.detail().equals("worker_died")).count() == 1,
                            "The confirmed death must release the old lease exactly once");
                }).thenSucceed();
    }

    private static void assertOnlyLease(Trial trial, UUID worker, String goal) {
        var leases = trial.status().assignments();
        trial.helper.assertTrue(leases.size() == 1 && leases.getFirst().maid().equals(worker)
                        && leases.getFirst().goal().equals(goal), "The same worker and goal must keep the lease");
    }

    @GameTest(template = "workflow_empty", batch = "ranch_mature_field_handoff", timeoutTicks = 1600)
    public static void replacementHarvestsOriginalFieldAfterStandIsBlocked(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(139));
        var first = trial.maids.getFirst();
        var replacement = trial.maids.get(1);
        var feet = trial.origin.south();
        var oldStand = feet.east();
        var crop = feet.offset(5, 0, 2);
        var exit = feet.north();
        String wheat = "minecraft:wheat";
        trial.randomTicks(0);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("2分钟：带回小麦 x1", first))
                .thenWaitUntil(() -> encounterGoal(trial))
                .thenExecute(() -> {
                    var goal = encounterGoal(trial);
                    var data = AgentGoalSavedData.get(trial.level.getServer());
                    trial.wheat(crop, 7);
                    data.putTeamField(goal, wheat, new AgentFarmPlot(oldStand, first.getUUID(),
                            List.of(new AgentFarmPlot.Cell(crop.below(), 7, true)), goal.createdGameTime()),
                            trial.level.getGameTime());
                    // One real bucket stays with the team while the replacement works.
                    trial.maids.get(2).setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BUCKET));
                    for (var pos : BlockPos.betweenClosed(feet.offset(-1, 0, -1), feet.offset(1, 1, 1))) {
                        if (!pos.equals(feet) && !pos.equals(feet.above())) {
                            trial.level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
                        }
                    }
                    first.hurt(trial.level.damageSources().fall(), 1000);
                    helper.assertTrue(first.isDeadOrDying(), "The original caretaker must release the lease by native death");
                    replacement.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> trial.receipt(replacement, "intent/farm_field_retry", "approach stalled"))
                .thenExecute(() -> {
                    var goal = AgentGoalService.goalFor(trial.level.getServer(), replacement.getUUID());
                    var data = AgentGoalSavedData.get(trial.level.getServer());
                    var saved = data.teamField(goal, wheat);
                    helper.assertTrue(saved != null && saved.access().equals(oldStand)
                                    && trial.level.getBlockState(crop).getValue(CropBlock.AGE) == 7
                                    && data.farmPreparation(goal, wheat) == null,
                            "The replacement must retain the mature field while the old stand is unusable");
                    trial.level.removeBlock(exit, false);
                    trial.level.removeBlock(exit.above(), false);
                })
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    var stand = trial.receipt(replacement, "intent/farm_work_stand", "field=" + oldStand.asLong());
                    var harvest = trial.receipt(replacement, null, "\"reason\":\"harvested\"",
                            target(crop), "\"backpack_gain\":1");
                    helper.assertTrue(stand.tick() <= harvest.tick()
                                    && trial.stock(trial.maids.get(2), Items.BUCKET) == 1
                                    && trial.status().audit().stream().noneMatch(row ->
                                            row.request().equals("intent/farm_prepare") || row.detail().contains("minecraft:bucket")
                                                    || row.detail().contains("minecraft:water_bucket")),
                            "The replacement must harvest via a new safe stand with no second bucket request");
                    LOGGER.info("Mature field handoff stand={} harvest={}", stand, harvest);
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_destroyed_field", timeoutTicks = 900)
    public static void destroyedFieldYieldsToAnotherRealCrop(GameTestHelper helper) throws IOException {
        unusableFieldYieldsToAnotherCrop(helper, false);
    }

    @GameTest(template = "workflow_empty", batch = "ranch_restricted_field", timeoutTicks = 900)
    public static void restrictedFieldYieldsWithoutHarvestingProtectedCrop(GameTestHelper helper) throws IOException {
        unusableFieldYieldsToAnotherCrop(helper, true);
    }

    private static void unusableFieldYieldsToAnotherCrop(GameTestHelper helper, boolean restricted) throws IOException {
        var trial = new Trial(helper, worksite(restricted ? 141 : 140));
        var farmer = trial.maids.getFirst();
        var lost = trial.origin.south(3);
        var remaining = trial.origin.east(2);
        trial.randomTicks(0);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> trial.sendWheat("2分钟：带回小麦 x1", farmer))
                .thenWaitUntil(() -> encounterGoal(trial))
                .thenExecute(() -> {
                    var goal = encounterGoal(trial);
                    var data = AgentGoalSavedData.get(trial.level.getServer());
                    trial.wheat(lost, 7);
                    data.putTeamField(goal, "minecraft:wheat", new AgentFarmPlot(lost.west(), farmer.getUUID(),
                            List.of(new AgentFarmPlot.Cell(lost.below(), 7, true)), goal.createdGameTime()),
                            trial.level.getGameTime());
                    if (restricted) {
                        farmer.setHomeModeEnable(true);
                        var schedule = farmer.getSchedulePos();
                        schedule.setHomeModeEnable(farmer, remaining);
                        int radius = net.minecraft.util.Mth.floor(farmer.getRestrictRadius());
                        helper.assertTrue(radius >= 5, "The fixture needs the native home radius for both local stands");
                        var center = remaining.north(radius - 3);
                        schedule.setWorkPos(center);
                        schedule.setIdlePos(center);
                        schedule.setSleepPos(center);
                        schedule.restrictTo(farmer);
                        assertCropRange(trial, farmer, lost, remaining);
                    } else {
                        trial.level.removeBlock(lost, false);
                        trial.level.setBlockAndUpdate(lost.below(), Blocks.STONE.defaultBlockState());
                        trial.wheat(remaining, 7);
                    }
                })
                .thenWaitUntil(() -> {
                    if (restricted) {
                        var rejected = trial.receipt(farmer, "intent/farm_field_abandoned", "reason=no_usable_soil");
                        assertCropRange(trial, farmer, lost, remaining);
                        helper.assertTrue(AgentCropAction.mature(trial.level.getBlockState(lost))
                                        && trial.level.getBlockState(lost).is(Blocks.WHEAT)
                                        && trial.stock(farmer, Items.WHEAT) == 0
                                        && trial.connection.player().getInventory().countItem(Items.WHEAT) == 0,
                                "The protected ripe wheat must stay intact and produce no cargo");
                        LOGGER.info("Wheat denied by native restriction: maid={} center={} radius={} crop={} abandonment={}",
                                farmer.getUUID(), farmer.getRestrictCenter(), farmer.getRestrictRadius(), lost, rejected);
                        trial.wheat(remaining, 7);
                    }
                })
                .thenWaitUntil(() -> trial.assertWheatDelivered(1))
                .thenExecute(() -> {
                    var abandoned = trial.receipt(farmer, "intent/farm_field_abandoned", "reason=no_usable_soil");
                    var harvest = trial.receipt(farmer, null, "\"reason\":\"harvested\"",
                            target(remaining), "\"backpack_gain\":1");
                    helper.assertTrue(abandoned.tick() <= harvest.tick(), "Unusable soil must release its field reservation");
                    if (restricted) {
                        assertCropRange(trial, farmer, lost, remaining);
                        helper.assertTrue(trial.level.getBlockState(lost).is(Blocks.WHEAT)
                                        && AgentCropAction.mature(trial.level.getBlockState(lost)),
                                "The ripe crop beyond the farmer's restriction must remain untouched");
                    }
                    LOGGER.info("Unusable field restricted={} abandonment={} harvest={}", restricted, abandoned, harvest);
                }).thenSucceed();
    }

    private static void assertCropRange(Trial trial, EntityMaid farmer, BlockPos protectedCrop, BlockPos remaining) {
        trial.helper.assertTrue(trial.level.getEntity(farmer.getUUID()) == farmer && farmer.hasRestriction()
                        && !farmer.isWithinRestriction(protectedCrop) && !farmer.isWithinRestriction(protectedCrop.below())
                        && farmer.isWithinRestriction(remaining) && farmer.isWithinRestriction(remaining.below()),
                "The assigned entity must have an effective home restriction excluding the protected soil and crop");
    }

    @GameTest(template = "workflow_empty", batch = "ranch_hunt_handoff", timeoutTicks = 1800)
    public static void replacementInheritsFailedCowApproachAndGetsLeather(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(1));
        var first = trial.maids.getFirst();
        var replacement = trial.maids.get(1);
        for (var maid : List.of(first, replacement)) {
            maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.STONE_AXE));
        }
        var blocked = new net.minecraft.world.entity.animal.Cow(EntityType.COW, trial.level);
        var blockedPos = trial.origin.offset(3, 4, 0);
        encloseCow(trial, blocked, first, blockedPos);
        var alternative = new net.minecraft.world.entity.animal.Cow(EntityType.COW, trial.level);
        UUID[] order = {null};
        String[] released = {null};

        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.send("带回皮革 x1");
                    first.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> {
                    var failed = trial.receipt(first, "intent/route_failure", blocked.getUUID().toString(), "stand=null");
                    var status = trial.status();
                    order[0] = status.order();
                    released[0] = status.assignments().stream().filter(row -> row.maid().equals(first.getUUID()))
                            .findFirst().orElseThrow().goal();
                    var goal = AgentGoalService.goalFor(trial.level.getServer(), first.getUUID());
                    var data = AgentGoalSavedData.get(trial.level.getServer());
                    var restored = AgentGoalSavedData.load(data.save(new CompoundTag(), trial.level.registryAccess()),
                            trial.level.registryAccess());
                    helper.assertTrue(restored.failedOrderRoute(trial.level, goal, blocked.getUUID(), blockedPos,
                                    replacement.blockPosition(), null, failed.tick()) != null,
                            "Reloaded order data must retain the failed route from the replacement's side");
                })
                .thenExecute(() -> {
                    trial.withdrawWorkPermission(first);
                    replacement.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> trial.receipt(replacement, "intent/route_handoff",
                        blocked.getUUID().toString(), first.getUUID().toString()))
                .thenExecute(() -> trial.spawnLootSource(alternative, replacement, trial.origin.south(7), Items.LEATHER))
                .thenWaitUntil(() -> {
                    var status = trial.status();
                    helper.assertTrue("completed".equals(status.terminal()) && order[0].equals(status.order()),
                            "The same order must complete after replacing its worker");
                    var handoff = trial.receipt(replacement, "intent/route_handoff", blocked.getUUID().toString(),
                            first.getUUID().toString());
                    var pickup = trial.receipt(replacement, "hunt_pickup", alternative.getUUID().toString(),
                            "\"item\":\"minecraft:leather\"", "\"inventory_gain\":");
                    helper.assertTrue(handoff.tick() <= pickup.tick() && !released[0].equals(
                                    AgentGoalService.goalFor(trial.level.getServer(), replacement.getUUID()).id()),
                            "A different subgoal must inherit the route and collect the alternative cow's real drop");
                    helper.assertTrue(status.audit().stream().noneMatch(row -> row.maid() != null
                                    && row.maid().equals(replacement.getUUID()) && row.request().equals("intent/hunt/" + blocked.getUUID())),
                            "The replacement must skip the inherited failed approach before dispatch");
                    helper.assertTrue(blocked.isAlive() && blocked.blockPosition().equals(blockedPos)
                                    && blocked.getHealth() == blocked.getMaxHealth() && !alternative.isAlive()
                                    && trial.connection.player().getInventory().countItem(Items.LEATHER) == 1,
                            "Only the alternative cow must be hunted and its leather delivered");
                    LOGGER.info("Cow route handoff={} protectedCow={} replacement={} alternative={} pickup={}",
                            handoff, blocked.position(), replacement.position(), alternative.position(), pickup);
                    trial.assertReleased();
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_friendly_animals", timeoutTicks = 900)
    public static void friendlyBatchHonorsSettingsAndPrioritizesCowUpASlope(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(2));
        var level = trial.level;
        var maid = trial.maids.getFirst();
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.STONE_AXE));
        prepareEncounterGround(trial);
        setFriendlyResources(trial, false);
        var data = AgentEncounterSavedData.get(level);
        var natural = EntityType.COW.create(level);
        helper.assertTrue(natural != null, "The vanilla cow type must be available");
        var camp = trial.origin;
        var pos = camp.east(5).above(2);
        for (var step : BlockPos.betweenClosed(camp.east(3).north(), camp.east(6).south())) {
            level.setBlockAndUpdate(step, Blocks.STONE.defaultBlockState());
            if (step.getX() >= camp.getX() + 4) level.setBlockAndUpdate(step.above(), Blocks.STONE.defaultBlockState());
        }

        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    helper.assertTrue(AgentGroupMining.rendezvousPath(maid, pos) != null,
                            "The fixed camp must provide a reversible path onto the two-step slope");
                    trial.send("带回皮革 x12");
                    maid.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> {
                    var goal = encounterGoal(trial);
                    seedSearch(trial, goal, EntityType.COW);
                    String scope = AgentFriendlyEncounter.scope(goal, EntityType.COW);
                    data.search(scope, level.getGameTime()).ticks = AgentEncounterSavedData.SEARCH_TICKS - 1;
                    var reserve = trial.maids.get(1);
                    var next = AgentGoal.begin(goal.teamOrderPrefix() + UUID.randomUUID(), goal.ownerUuid(),
                            MaidStableIdHelper.getOrCreateStableId(reserve), reserve.getUUID(), goal.dimension(),
                            goal.requestText(), goal.createdGameTime(), goal.contract(), goal.baseline(), goal.origin(),
                            goal.perceptionMode());
                    CompoundTag saved = data.save(new CompoundTag(), level.registryAccess());
                    var reopened = AgentEncounterSavedData.load(saved, level.registryAccess());
                    long sameTick = data.search(scope, level.getGameTime()).lastSearchTick;
                    String replacementScope = AgentFriendlyEncounter.scope(next, EntityType.COW);
                    reopened.advance(replacementScope, sameTick);
                    helper.assertTrue(scope.equals(replacementScope)
                                    && reopened.search(replacementScope, sameTick).ticks == AgentEncounterSavedData.SEARCH_TICKS - 1,
                            "A replacement must restore the order's 3599 ticks without counting the same tick again");
                    reopened.advance(replacementScope, sameTick + 1);
                    helper.assertTrue(reopened.search(replacementScope, sameTick + 1).ticks == AgentEncounterSavedData.SEARCH_TICKS,
                            "Only a distinct tick from the replacement completes the wait");
                    seedSearch(trial, goal, EntityType.COW);
                })
                .thenIdle(35)
                .thenExecute(() -> {
                    var goal = encounterGoal(trial);
                    helper.assertTrue(data.search(AgentFriendlyEncounter.scope(goal, EntityType.COW),
                            level.getGameTime()).batch.isEmpty(), "A disabled world setting must produce zero cow batches");
                    assertNoFriendlyBatch(trial);
                    level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, level.getServer());
                    setFriendlyResources(trial, true);
                })
                .thenIdle(35)
                .thenExecute(() -> {
                    assertNoFriendlyBatch(trial);
                    trial.spawnLootSource(natural, maid, pos, Items.LEATHER);
                    level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, level.getServer());
                })
                .thenWaitUntil(() -> {
                    trial.receipt(maid, "hunt_pickup", natural.getUUID().toString(), "\"item\":\"minecraft:leather\"");
                    assertNoFriendlyBatch(trial);
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_unreachable_cow", timeoutTicks = 9000)
    public static void unreachableCowYieldsAfterRealSearchTicks(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(114));
        var level = trial.level;
        var maid = trial.maids.getFirst();
        prepareEncounterGround(trial);
        setFriendlyResources(trial, true);
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.STONE_AXE));
        var blocked = new net.minecraft.world.entity.animal.Cow(EntityType.COW, level);
        var pen = trial.origin.east(2).below(29);
        encloseCow(trial, blocked, maid, pen);
        var ids = new ArrayList<UUID>();
        var firstSearch = new long[1];
        var lowestFeet = new BlockPos[]{trial.origin};
        var farthestFeet = new BlockPos[]{trial.origin};
        helper.onEachTick(() -> {
            var feet = maid.blockPosition().immutable();
            if (feet.getY() < lowestFeet[0].getY()) lowestFeet[0] = feet;
            if (AgentScoutObservation.horizontalDistanceSquared(trial.origin, feet)
                    > AgentScoutObservation.horizontalDistanceSquared(trial.origin, farthestFeet[0])) farthestFeet[0] = feet;
        });
        var remote = new net.minecraft.world.entity.animal.Cow(EntityType.COW, level);
        var distant = worksite(115);
        level.getChunk(distant);
        var remoteChunks = new AgentGameTestCleanup(helper, () -> null, () -> null, () -> null, () -> null);
        remoteChunks.holdEntityTickingChunk(distant.getX() >> 4, distant.getZ() >> 4);
        level.setBlockAndUpdate(distant.below(), Blocks.STONE.defaultBlockState());
        trial.spawnLootSource(remote, maid, distant, Items.LEATHER);
        remote.setNoGravity(true);
        record CowBirth(Mob cow, long tick) {}
        var births = new HashMap<UUID, CowBirth>();
        trial.entityJoins = event -> {
            if (event.getLevel() == level && !event.loadedFromDisk()
                    && event.getEntity() instanceof Mob mob && mob.getType() == EntityType.COW
                    && mob.blockPosition().distSqr(trial.origin) <= 64 * 64) {
                births.putIfAbsent(mob.getUUID(), new CowBirth(mob, level.getGameTime()));
            }
        };
        NeoForge.EVENT_BUS.addListener(EntityJoinLevelEvent.class, trial.entityJoins);
        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    firstSearch[0] = level.getGameTime();
                    trial.sendWheat("带回皮革 x12", maid);
                })
                .thenWaitUntil(() -> {
                    var goal = encounterGoal(trial);
                    helper.assertTrue(AgentGoalSavedData.get(level.getServer()).teamAnimals(goal).stream()
                                    .anyMatch(sighting -> sighting.uuid().equals(remote.getUUID())),
                            "Waiting for the live distant cow to enter the order's animal memory");
                })
                .thenWaitUntil(() -> {
                    trial.receipt(maid, "intent/journey_start", "target=" + blocked.getUUID(),
                            "destination=" + pen.toShortString());
                })
                .thenWaitUntil(() -> {
                    var goal = encounterGoal(trial);
                    var search = encounterSearch(trial, goal, EntityType.COW);
                    var batch = trial.receipt(maid, "intent/friendly_encounter_batch", "species=minecraft:cow",
                            "scope=" + AgentFriendlyEncounter.scope(goal, EntityType.COW), "searched_ticks=3600");
                    helper.assertTrue(search != null && !search.batch.isEmpty(), "Waiting for the persisted cow batch");
                    var members = search.batch;
                    helper.assertTrue(members.size() == AgentFriendlyEncounter.MAX_GROUP
                                    && java.util.Set.copyOf(members).size() == members.size()
                                    && batch.detail().endsWith(" count=" + members.size() + " entities=" + members),
                            "The complete persisted batch must match the group audit");
                    for (var id : members) {
                        var birth = births.get(id);
                        helper.assertTrue(!id.equals(blocked.getUUID()) && !id.equals(remote.getUUID())
                                        && birth != null && birth.tick() == batch.tick()
                                        && birth.cow().getType() == EntityType.COW,
                                "Expected a new native cow on the batch's world tick: " + id);
                        trial.animals.add(birth.cow());
                    }
                    ids.addAll(members);
                    LOGGER.info("Real cow batch world tick {} members {}", batch.tick(), ids);
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    var audit = trial.status().audit();
                    var batch = trial.receipt(maid, "intent/friendly_encounter_batch", "searched_ticks=3600");
                    helper.assertTrue(batch.tick() - firstSearch[0] >= AgentEncounterSavedData.SEARCH_TICKS,
                            "Search assistance must require at least three minutes of real server ticks");
                    LOGGER.info("Cow search worker={} lowest={} farthest={} enclosed={} remote={} batch={}",
                            maid.getUUID(), lowestFeet[0], farthestFeet[0], blocked.position(), remote.position(), ids);
                    helper.assertTrue(blocked.isAlive() && blocked.blockPosition().equals(pen)
                                    && blocked.getHealth() == blocked.getMaxHealth() && remote.isAlive()
                                    && lowestFeet[0].getY() >= trial.origin.getY()
                                    && audit.stream().noneMatch(r -> r.request().equals("intent/journey_start")
                                            && r.detail().contains(remote.getUUID().toString()))
                                    && audit.stream().filter(r -> r.request().equals("intent/friendly_encounter_batch")).count() == 1
                                    && audit.stream().noneMatch(r -> r.tick() > batch.tick() && r.request().equals("intent/journey_start")
                                            && r.detail().contains(blocked.getUUID().toString())),
                            "Leave both cows untouched, keep the worker on the platform, and allow one bounded batch");
                }).thenSucceed();
    }

    private static void encloseCow(Trial trial, Mob cow, EntityMaid hunter, BlockPos pen) {
        var level = trial.level;
        level.setBlockAndUpdate(pen.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pen.above(2), Blocks.STONE.defaultBlockState());
        for (var direction : Direction.Plane.HORIZONTAL) {
            level.setBlockAndUpdate(pen.relative(direction), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(pen.relative(direction).above(), Blocks.STONE.defaultBlockState());
        }
        trial.spawnLootSource(cow, hunter, pen, Items.LEATHER);
        cow.setNoGravity(true);
        cow.setHealth(cow.getMaxHealth());
    }

    @GameTest(template = "workflow_empty", batch = "ranch_friendly_hostiles", timeoutTicks = 650)
    public static void peacefulWorldRejectsReadySkeletonBatch(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(3));
        var level = trial.level;
        var maid = trial.maids.getFirst();
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.STONE_AXE));
        prepareEncounterGround(trial);
        setFriendlyResources(trial, true);
        level.getServer().setDifficulty(Difficulty.PEACEFUL, true);

        helper.startSequence().thenWaitUntil(trial::ready).thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.send("bring minecraft:bone x8");
                    maid.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> seedSearch(trial, encounterGoal(trial), EntityType.SKELETON))
                .thenIdle(55)
                .thenExecute(() -> {
                    var goal = encounterGoal(trial);
                    var ctx = new AgentGoalService.BackgroundContext(goal, trial.connection.player(), maid, level,
                            level.getGameTime());
                    helper.assertTrue(!AgentFriendlyEncounter.eligible(ctx, EntityType.SKELETON)
                                    && !new AgentFriendlyEncounter().assist(ctx, EntityType.SKELETON, stand -> {
                                        helper.fail("Peaceful difficulty must prevent any skeleton site approach");
                                        return false;
                                    }), "Peaceful difficulty must refuse a fully timed hostile demand");
                    assertNoFriendlyBatch(trial);
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_friendly_wheat_order", timeoutTicks = 6400)
    public static void friendlySkeletonSuppliesBoneForTenWheat(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(4));
        var level = trial.level;
        var maid = trial.maids.getFirst();
        prepareEncounterGround(trial);
        setFriendlyResources(trial, true);
        level.getServer().setDifficulty(Difficulty.NORMAL, true);
        trial.night();
        level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, level.getServer());
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.OAK_PLANKS, 3));
        maid.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.STICK, 2));
        maid.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        level.setBlockAndUpdate(trial.origin.east(2), Blocks.CRAFTING_TABLE.defaultBlockState());
        var crops = new ArrayList<BlockPos>();
        for (int x = -2; x <= 2; x++) for (int z = 3; z <= 4; z++) {
            var crop = trial.origin.offset(x, 0, z);
            level.setBlockAndUpdate(crop.below(), Blocks.FARMLAND.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.FarmBlock.MOISTURE, 7));
            level.setBlockAndUpdate(crop, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, crops.isEmpty() ? 6 : 7));
            crops.add(crop);
        }
        level.setBlockAndUpdate(trial.origin.south(5).below(), Blocks.WATER.defaultBlockState());
        // Give skeletons shaded spawn cells while leaving the field open to the sky.
        for (var roof : BlockPos.betweenClosed(trial.origin.offset(-14, 4, -14), trial.origin.offset(14, 4, 1))) {
            level.setBlockAndUpdate(roof, Blocks.STONE.defaultBlockState());
        }
        var batch = new ArrayList<UUID>();
        helper.startSequence().thenWaitUntil(trial::ready)
                .thenWaitUntil(() -> requireNaturalSpawnCells(trial, EntityType.SKELETON,
                        trial.origin.east(4), trial.origin.west(4), trial.origin.north(4)))
                .thenExecute(trial::createGroup)
                .thenExecute(() -> {
                    trial.send("带回小麦 x10；过程：请自行制作武器，猎取骷髅的骨头做骨粉给小麦施肥");
                    maid.setOrderedToSit(false);
                })
                .thenWaitUntil(() -> {
                    var goal = encounterGoal(trial);
                    var search = encounterSearch(trial, goal, EntityType.SKELETON);
                    helper.assertTrue(search != null && search.ticks > 0,
                            "The real fertilizer order must start accumulating skeleton search after crafting its axe");
                    search.ticks = AgentEncounterSavedData.SEARCH_TICKS - 20;
                    AgentEncounterSavedData.get(level).setDirty();
                    LOGGER.info("Wheat order acceleration: 3580 search ticks, one age-6 and nine ripe crops, no random growth, dark roof, deterministic vanilla bone loot");
                }).thenWaitUntil(() -> captureBatch(trial, maid, EntityType.SKELETON, Items.BONE, batch))
                .thenWaitUntil(() -> {
                    helper.assertTrue("completed".equals(trial.status().terminal())
                                    && trial.status().delivered().getOrDefault("minecraft:wheat", 0) == 10,
                            "Waiting for the ordinary wheat order to deliver ten wheat");
                    var pickup = batchPickup(trial, maid, batch, "minecraft:bone");
                    var meal = trial.receipt(maid, "craft", "\"recipe\":\"minecraft:bone_meal\"", "\"consumed\":");
                    var applied = trial.receipt(maid, null, "\"bone_meal_used\":1", "\"age_after\":7");
                    helper.assertTrue(pickup.tick() <= meal.tick() && meal.tick() <= applied.tick(),
                            "The assisted skeleton's native bone pickup must precede crafting and fertilizing");
                    var fedCrop = crops.getFirst();
                    helper.assertTrue(level.getBlockState(fedCrop).isAir()
                                    && trial.connection.player().getInventory().countItem(Items.WHEAT) == 10
                                    && batch.stream().anyMatch(id -> pickup.detail().contains(id.toString())
                                        && (!(level.getEntity(id) instanceof Mob mob) || !mob.isAlive())),
                            "The assisted skeleton must have died and the fertilized wheat must be in the owner's pack");
                    trial.assertReleased();
                }).thenSucceed();
    }

    @GameTest(template = "workflow_empty", batch = "ranch_friendly_armor_order", timeoutTicks = 2000)
    public static void stationarySearchProducesLeatherHelmetFromAssistedCow(GameTestHelper helper) throws IOException {
        var trial = new Trial(helper, worksite(5));
        var level = trial.level;
        var maid = trial.maids.getFirst();
        prepareEncounterGround(trial);
        level.getGameRules().getRule(GameRules.RULE_DOMOBLOOT).set(true, level.getServer());
        setFriendlyResources(trial, true);
        maid.getAvailableBackpackInv().setStackInSlot(0, new ItemStack(Items.DIAMOND_AXE));
        maid.getAvailableBackpackInv().setStackInSlot(1, new ItemStack(Items.LEATHER, 4));
        level.setBlockAndUpdate(trial.origin.east(3), Blocks.CRAFTING_TABLE.defaultBlockState());
        var barrier = new ArrayList<BlockPos>();
        for (var direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            for (int y = 0; y <= 2; y++) {
                var wall = trial.origin.relative(direction).above(y);
                barrier.add(wall);
                level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
            }
        }
        var batch = new ArrayList<UUID>();
        helper.startSequence().thenWaitUntil(trial::ready)
                .thenWaitUntil(() -> requireNaturalSpawnCells(trial, EntityType.COW,
                        trial.origin.east(4), trial.origin.west(4), trial.origin.north(4), trial.origin.south(4)))
                .thenExecute(trial::createGroup).thenExecute(() -> {
                    trial.send("bring minecraft:leather_helmet x1");
                    maid.setOrderedToSit(false);
                }).thenWaitUntil(() -> {
                    var search = encounterSearch(trial, encounterGoal(trial), EntityType.COW);
                    helper.assertTrue(search != null && search.ticks >= 8
                                    && maid.blockPosition().equals(trial.origin),
                            "The ordinary armor order must accrue search ticks from a stationary worker");
                    search.ticks = AgentEncounterSavedData.SEARCH_TICKS - 20;
                    AgentEncounterSavedData.get(level).setDirty();
                    barrier.forEach(pos -> level.removeBlock(pos, false));
                    var localCows = level.getEntitiesOfClass(net.minecraft.world.entity.animal.Cow.class,
                            new net.minecraft.world.phys.AABB(trial.origin).inflate(16), cow -> cow.isAlive());
                    LOGGER.info("Armor order stationary search proven; accelerated to {} ticks, mobSpawning={}, mobLoot={}, localCows={}",
                            search.ticks, level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING),
                            level.getGameRules().getBoolean(GameRules.RULE_DOMOBLOOT),
                            localCows.stream().map(cow -> cow.getUUID() + "@" + cow.blockPosition().toShortString()).toList());
                }).thenWaitUntil(() -> captureBatch(trial, maid, EntityType.COW, Items.LEATHER, batch))
                .thenWaitUntil(() -> {
                    helper.assertTrue("completed".equals(trial.status().terminal())
                                    && trial.status().delivered().getOrDefault("minecraft:leather_helmet", 0) == 1,
                            "Waiting for the ordinary leather armor delivery");
                    var pickup = batchPickup(trial, maid, batch, "minecraft:leather");
                    var craft = trial.receipt(maid, null, "\"recipe\":\"minecraft:leather_helmet\"",
                            "\"crafting_table_used\":true", "\"net_gain\":1");
                    var receipt = com.google.gson.JsonParser.parseString(craft.detail()).getAsJsonObject();
                    if (receipt.has("result") && receipt.get("result").isJsonObject()
                            && receipt.getAsJsonObject("result").has("consumed")) receipt = receipt.getAsJsonObject("result");
                    int consumed = 0;
                    for (var row : receipt.getAsJsonArray("consumed")) {
                        var input = row.getAsJsonObject();
                        if ("minecraft:leather".equals(input.get("item").getAsString())) consumed += input.get("count").getAsInt();
                    }
                    helper.assertTrue(consumed == 5 && pickup.tick() <= craft.tick()
                                    && trial.connection.player().getInventory().countItem(Items.LEATHER_HELMET) == 1,
                            "Five real hides including assisted loot must be consumed and the crafted helmet delivered");
                    trial.assertReleased();
                }).thenSucceed();
    }

    private static AgentEncounterSavedData.Search encounterSearch(Trial trial, AgentGoal goal, EntityType<?> type) {
        return AgentEncounterSavedData.get(trial.level).search(AgentFriendlyEncounter.scope(goal, type), trial.level.getGameTime());
    }

    private static void captureBatch(Trial trial, EntityMaid maid, EntityType<?> type, Item loot, List<UUID> ids) {
        var goal = encounterGoal(trial);
        var search = encounterSearch(trial, goal, type);
        trial.helper.assertTrue(search != null && !search.batch.isEmpty(), "Waiting for a real assisted "
                + EntityType.getKey(type) + " scope=" + AgentFriendlyEncounter.scope(goal, type)
                + " searched_ticks=" + (search == null ? 0 : search.ticks)
                + " worker_stand=" + maid.blockPosition().toShortString());
        var batch = trial.receipt(maid, "intent/friendly_encounter_batch", "species=" + EntityType.getKey(type),
                "searched_ticks=3600");
        trial.helper.assertTrue(search.batch.stream().allMatch(id ->
                        trial.level.getEntity(id) instanceof Mob mob && mob.getType() == type
                                && batch.detail().contains(id.toString())),
                "The receipt must identify actual entities of the requested species");
        for (var id : search.batch) {
            if (trial.level.getEntity(id) instanceof Mob mob) {
                if (type == EntityType.SKELETON) {
                    // Control unrelated combat and sunlight. The worker still has to reach and kill this entity.
                    mob.setNoAi(true);
                    mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                }
                trial.fixLootSeed(mob, maid, loot);
                trial.animals.add(mob);
            }
            ids.add(id);
        }
    }

    private static GroupTeamDelegation.Audit batchPickup(Trial trial, EntityMaid maid, List<UUID> batch, String item) {
        var pickup = trial.status().audit().stream().filter(audit -> maid.getUUID().equals(audit.maid())
                && "hunt_pickup".equals(audit.request()) && audit.detail().contains("\"item\":\"" + item + "\"")
                && batch.stream().anyMatch(id -> audit.detail().contains(id.toString()))).findFirst().orElse(null);
        trial.helper.assertTrue(pickup != null, "Waiting for a native " + item + " pickup from an assisted entity");
        return pickup;
    }

    private static void prepareEncounterGround(Trial trial) {
        var level = trial.level;
        var origin = trial.origin;
        for (var pos : BlockPos.betweenClosed(origin.offset(-14, -1, -14), origin.offset(14, -1, 14))) {
            level.setBlockAndUpdate(pos, Blocks.GRASS_BLOCK.defaultBlockState());
            level.setBlockAndUpdate(pos.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(pos.above(2), Blocks.AIR.defaultBlockState());
            if (Math.abs(pos.getX() - origin.getX()) == 14 || Math.abs(pos.getZ() - origin.getZ()) == 14) {
                for (int y = 1; y <= 3; y++) level.setBlockAndUpdate(pos.above(y), Blocks.GLASS.defaultBlockState());
            }
        }
        var plains = level.registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS);
        var climate = level.getChunkSource().randomState().sampler();
        for (int x = (origin.getX() - 14) >> 4; x <= (origin.getX() + 14) >> 4; x++) {
            for (int z = (origin.getZ() - 14) >> 4; z <= (origin.getZ() + 14) >> 4; z++) {
                level.getChunk(x, z).fillBiomesFromNoise((quartX, quartY, quartZ, sampler) -> plains, climate);
            }
        }
        level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, level.getServer());
    }

    private static void requireNaturalSpawnCells(Trial trial, EntityType<?> species, BlockPos... cells) {
        for (var cell : cells) {
            var level = trial.level;
            trial.helper.assertTrue(AgentFriendlyEncounter.biomeEntry(level, species, cell) != null
                            && SpawnPlacements.isSpawnPositionOk(species, level, cell)
                            && IntStream.range(0, 16).anyMatch(seed -> SpawnPlacements.checkSpawnRules(
                                    species, level, MobSpawnType.NATURAL, cell,
                                    net.minecraft.util.RandomSource.create(seed * 104729L))),
                    "Waiting for vanilla spawn rules species=" + EntityType.getKey(species)
                            + " stand=" + cell.toShortString() + " sky=" + level.canSeeSky(cell)
                            + " light=" + level.getMaxLocalRawBrightness(cell)
                            + " support=" + level.getBlockState(cell.below()));
        }
    }

    private static AgentGoal encounterGoal(Trial trial) {
        var goal = AgentGoalService.goalFor(trial.level.getServer(), trial.maids.getFirst().getUUID());
        trial.helper.assertTrue(goal != null && goal.isTeamOrder() && !goal.status().terminal(),
                "Waiting for the ordinary group order to assign its first worker");
        return goal;
    }

    private static void seedSearch(Trial trial, AgentGoal goal, EntityType<?> species) {
        String scope = AgentFriendlyEncounter.scope(goal, species);
        var data = AgentEncounterSavedData.get(trial.level);
        long now = trial.level.getGameTime();
        var search = data.search(scope, now);
        if (search == null) {
            data.advance(scope, now - 1);
            search = data.search(scope, now);
        }
        search.ticks = AgentEncounterSavedData.SEARCH_TICKS;
        data.setDirty();
    }

    private static void setFriendlyResources(Trial trial, boolean enabled) {
        try {
            trial.policy.setWorld(trial.policy.world().withFriendlyResources(enabled));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static void assertNoFriendlyBatch(Trial trial) {
        trial.helper.assertTrue(trial.status().audit().stream()
                        .noneMatch(audit -> audit.request().equals("intent/friendly_encounter_batch")),
                "No assistance batch should have been attempted");
    }

    private static String target(BlockPos pos) {
        return "\"target\":{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
    }

    private static final class Trial implements GameTestListener {
        final GameTestHelper helper;
        final ServerLevel level;
        final BlockPos origin;
        final ProbeOwner.Connected connection;
        final SocialPolicyStore policy;
        final SocialPolicyStore.WorldPolicy priorPolicy;
        final Difficulty priorDifficulty;
        final long priorDayTime;
        final int priorRandomTicks;
        final boolean priorMobSpawning;
        final boolean priorMobLoot;
        final List<EntityMaid> maids = new ArrayList<>();
        final List<Mob> animals = new ArrayList<>();
        final List<Actor> members = new ArrayList<>();
        UUID group;
        boolean changedDayTime;
        private Consumer<CropGrowEvent.Pre> growthHold;
        private Consumer<EntityJoinLevelEvent> entityJoins;

        Trial(GameTestHelper helper, BlockPos origin) throws IOException {
            this.helper = helper;
            this.origin = origin;
            level = helper.getLevel();
            priorDifficulty = level.getDifficulty();
            priorDayTime = level.getDayTime();
            priorRandomTicks = level.getGameRules().getInt(GameRules.RULE_RANDOMTICKING);
            priorMobSpawning = level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);
            priorMobLoot = level.getGameRules().getBoolean(GameRules.RULE_DOMOBLOOT);
            policy = SpaceService.socialPolicy(level.getServer());
            priorPolicy = policy.world();
            connection = ProbeOwner.connect(level, origin.north(2));
            helper.testInfo.addListener(this);
            var chunks = new AgentGameTestCleanup(helper, () -> null, () -> null, () -> null, () -> null);
            for (int x = (origin.getX() - 10) >> 4; x <= (origin.getX() + 10) >> 4; x++) {
                for (int z = (origin.getZ() - 10) >> 4; z <= (origin.getZ() + 10) >> 4; z++) {
                    chunks.holdEntityTickingChunk(x, z);
                }
            }
            for (var floor : BlockPos.betweenClosed(origin.offset(-10, -1, -10), origin.offset(10, -1, 10))) {
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
            }
            var owner = connection.player();
            var activity = new SocialPolicyStore.ActivityPermissions(true, true);
            policy.setWorld(priorPolicy.withActivity(SocialPolicyStore.Activity.ACTIVE)
                    .withFreeWorld(true).withActivityPermissions(activity));
            for (int z : new int[]{0, 1, -1}) {
                var maid = new EntityMaid(level);
                maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + z + .5);
                maid.setTame(true, true);
                maid.setOwnerUUID(owner.getUUID());
                maid.setMaidBackpackType(new BigBackpack());
                maid.setTask(TaskManager.getIdleTask());
                maid.setHomeModeEnable(false);
                maid.setOrderedToSit(true);
                maid.setPersistenceRequired();
                maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
                String stableId = MaidStableIdHelper.getOrCreateStableId(maid);
                members.add(Actor.maid(UUID.fromString(stableId)));
                var scope = new SocialPolicyStore.Scope(owner.getUUID(), stableId);
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(activity));
                helper.assertTrue(level.addFreshEntity(maid), "The crew must join the level");
                maids.add(maid);
            }
        }

        void spawnLootSource(Mob animal, EntityMaid hunter, BlockPos pos, Item expected) {
            spawnLootSource(animal, hunter, pos, expected, true);
        }

        void spawnLootSource(Mob animal, EntityMaid hunter, BlockPos pos, Item expected, boolean hasLoot) {
            animal.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
            animal.setNoAi(true);
            animal.setPersistenceRequired();
            animal.setHealth(1);
            fixLootSeed(animal, hunter, expected, hasLoot);
            helper.assertTrue(level.addFreshEntity(animal), "The vanilla loot source must join the level");
            animals.add(animal);
        }

        void fixLootSeed(Mob animal, EntityMaid hunter, Item expected) {
            fixLootSeed(animal, hunter, expected, true);
        }

        void fixLootSeed(Mob animal, EntityMaid hunter, Item expected, boolean hasLoot) {
            var proxy = AgentToolUse.proxy(level, hunter);
            var context = new LootParams.Builder(level).withParameter(LootContextParams.THIS_ENTITY, animal)
                    .withParameter(LootContextParams.ORIGIN, animal.position())
                    .withParameter(LootContextParams.DAMAGE_SOURCE, level.damageSources().playerAttack(proxy))
                    .withParameter(LootContextParams.ATTACKING_ENTITY, proxy)
                    .withParameter(LootContextParams.DIRECT_ATTACKING_ENTITY, proxy)
                    .withParameter(LootContextParams.LAST_DAMAGE_PLAYER, proxy)
                    .create(LootContextParamSets.ENTITY);
            var table = level.getServer().reloadableRegistries().getLootTable(animal.getLootTable());
            long seed = java.util.stream.LongStream.rangeClosed(1, 256).map(i -> i * 0x9E3779B97F4A7C15L)
                    .filter(i -> table.getRandomItems(context, i).stream().anyMatch(stack -> stack.is(expected)) == hasLoot)
                    .findFirst().orElseThrow();
            var tag = animal.saveWithoutId(new CompoundTag());
            tag.putString("DeathLootTable", animal.getLootTable().location().toString());
            tag.putLong("DeathLootTableSeed", seed);
            animal.load(tag);
        }

        void night() {
            changedDayTime = true;
            level.getServer().setDifficulty(Difficulty.NORMAL, true);
            level.setDayTime(18_000);
        }

        void randomTicks(int speed) {
            level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(speed, level.getServer());
        }

        void assertWheatPlantingSites(List<BlockPos> plots) {
            for (var soil : plots) {
                helper.assertTrue(level.isPositionEntityTicking(soil) && AgentCropAction.hasRandomTicks(level, soil)
                                && AgentCropAction.fieldSite(level, soil, "minecraft:wheat"),
                        "The wheat plot must be a valid field site in a ticking chunk at " + soil.toShortString());
            }
        }

        void holdRandomGrowth(BlockPos crop) {
            growthHold = event -> {
                if (event.getLevel() == level && event.getPos().equals(crop)) {
                    event.setResult(CropGrowEvent.Pre.Result.DO_NOT_GROW);
                }
            };
            NeoForge.EVENT_BUS.addListener(CropGrowEvent.Pre.class, growthHold);
        }

        void releaseRandomGrowth() {
            if (growthHold != null) {
                NeoForge.EVENT_BUS.unregister(growthHold);
                growthHold = null;
            }
        }

        BlockPos wheat(BlockPos crop, int age) {
            return crop(crop, Blocks.WHEAT, age);
        }

        BlockPos carrot(BlockPos crop, int age) {
            return crop(crop, Blocks.CARROTS, age);
        }

        private BlockPos crop(BlockPos crop, net.minecraft.world.level.block.Block block, int age) {
            level.setBlockAndUpdate(crop.below(), Blocks.FARMLAND.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.FarmBlock.MOISTURE, 7));
            level.setBlockAndUpdate(crop, block.defaultBlockState().setValue(CropBlock.AGE, age));
            level.setBlockAndUpdate(crop.south().below(), Blocks.WATER.defaultBlockState());
            return crop;
        }

        void sendWheat(String order, EntityMaid farmer) {
            send(order);
            farmer.setOrderedToSit(false);
        }

        void assertWheatDelivered(int quantity) {
            assertDelivered(Items.WHEAT, quantity);
        }

        void assertDelivered(Item item, int quantity) {
            var status = status();
            helper.assertTrue("completed".equals(status.terminal())
                            && status.delivered().getOrDefault(BuiltInRegistries.ITEM.getKey(item).toString(), 0) == quantity
                            && connection.player().getInventory().countItem(item) == quantity,
                    "Waiting for the group order and connected player's physical crop delivery");
        }

        int stock(EntityMaid maid, Item item) {
            int held = AgentGoalDelivery.count(maid, BuiltInRegistries.ITEM.getKey(item).toString());
            for (var hand : net.minecraft.world.InteractionHand.values()) {
                var stack = maid.getItemInHand(hand);
                if (stack.is(item)) held += stack.getCount();
            }
            return held;
        }

        void ready() {
            helper.assertTrue(maids.stream().allMatch(maid -> level.isPositionEntityTicking(maid.blockPosition())
                            && level.getEntity(maid.getUUID()) == maid && maid.tickCount > 0 && maid.onGround()),
                    "Waiting for the crew to tick on the test platform");
            GroupChatGameTestAccess.requireCommissionContacts(helper, connection.player(), members);
        }

        void createGroup() {
            try {
                var reply = GroupChatGameTestAccess.handleRequest(connection.player(), new Request(UUID.randomUUID(),
                        Action.CREATE, null, 0, "Ranch replanning", members));
                helper.assertTrue(reply.status() == Status.OK && reply.groups().size() == 1,
                        "The group must be created with the authenticated crew");
                group = reply.groups().getFirst().id();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        void send(String order) {
            try {
                var reply = GroupChatGameTestAccess.handleRequest(connection.player(), new Request(UUID.randomUUID(),
                        Action.SEND, group, 0, "【不限感知】" + order, List.of()));
                helper.assertTrue(reply.status() == Status.OK, "The group command must be accepted");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        void withdrawWorkPermission(EntityMaid maid) {
            var scope = new SocialPolicyStore.Scope(connection.player().getUUID(),
                    MaidStableIdHelper.getOrCreateStableId(maid));
            try {
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(
                        new SocialPolicyStore.ActivityPermissions(false, false)));
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        GroupTeamDelegation.TeamStatus status() {
            var status = GroupTeamDelegation.teamStatus(connection.player(), group);
            helper.assertTrue(status != null, "Waiting for the saved order");
            return status;
        }

        GroupTeamDelegation.Audit receipt(EntityMaid maid, String request, String... evidence) {
            var row = status().audit().stream().filter(audit -> maid.getUUID().equals(audit.maid())
                            && "native_receipt".equals(audit.phase()) && (request == null
                                ? !audit.request().startsWith("intent/") : request.equals(audit.request()))
                            && java.util.Arrays.stream(evidence).allMatch(audit.detail()::contains))
                    .findFirst().orElse(null);
            helper.assertTrue(row != null, "Waiting for " + request + " " + List.of(evidence));
            return row;
        }

        void assertReleased() {
            var status = status();
            for (var maid : maids) {
                helper.assertTrue(maid.getTask() == TaskManager.getIdleTask()
                                && status.assignments().stream().noneMatch(row -> row.maid().equals(maid.getUUID())),
                        "The maid must be back on her native task: " + maid.getUUID());
            }
        }

        private void logFailure(GameTestInfo test) {
            var owner = connection.player();
            var status = group == null ? null : GroupTeamDelegation.teamStatus(owner, group);
            var order = status == null ? "none" : status.order() + " terminal=" + status.terminal()
                    + " requested=" + status.requested() + " delivered=" + status.delivered()
                    + " assignments=" + status.assignments();
            var recent = status == null ? List.of() : status.audit().stream()
                    .skip(Math.max(0, status.audit().size() - 10))
                    .map(row -> row.tick() + " " + row.maid() + " " + row.phase() + " " + row.request()
                            + " " + row.detail().substring(0, Math.min(240, row.detail().length()))).toList();
            var ownerBag = owner.getInventory();
            var crew = maids.stream().map(maid -> {
                var bag = maid.getAvailableBackpackInv();
                return maid.getUUID() + " feet=" + maid.blockPosition().toShortString() + " ticks=" + maid.tickCount
                        + " entityTicking=" + level.isPositionEntityTicking(maid.blockPosition())
                        + " resolved=" + (level.getEntity(maid.getUUID()) == maid)
                        + " task=" + maid.getTask().getUid() + " sitting=" + maid.isOrderedToSit()
                        + " main=" + maid.getMainHandItem() + " bag=" + stacks(bag.getSlots(), bag::getStackInSlot);
            }).toList();
            LOGGER.info("Ranch replanning failure: {}. group={} order={} ownerBag={} crew={} animals={} recent={}",
                    test.getError().getMessage(), group, order, stacks(ownerBag.getContainerSize(), ownerBag::getItem),
                    crew, animals.stream().map(animal -> animal.getUUID() + " alive=" + animal.isAlive()
                            + " feet=" + animal.blockPosition().toShortString()).toList(), recent);
        }

        private static List<String> stacks(int slots, java.util.function.IntFunction<ItemStack> stackAt) {
            return IntStream.range(0, slots).mapToObj(stackAt)
                    .filter(stack -> !stack.isEmpty()).limit(12)
                    .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()) + " x" + stack.getCount()).toList();
        }

        private void cleanup() {
            try {
                var status = group == null ? null : GroupTeamDelegation.teamStatus(connection.player(), group);
                if (status != null && status.terminal().isEmpty()) send("cancel");
            } finally {
                restoreFixture();
            }
        }

        private void restoreFixture() {
            releaseRandomGrowth();
            if (entityJoins != null) NeoForge.EVENT_BUS.unregister(entityJoins);
            try {
                policy.setWorld(priorPolicy);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } finally {
                level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(priorRandomTicks, level.getServer());
                level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(priorMobSpawning, level.getServer());
                level.getGameRules().getRule(GameRules.RULE_DOMOBLOOT).set(priorMobLoot, level.getServer());
                if (level.getDifficulty() != priorDifficulty) level.getServer().setDifficulty(priorDifficulty, true);
                if (changedDayTime) level.setDayTime(priorDayTime);
                maids.forEach(EntityMaid::discard);
                animals.forEach(Mob::discard);
                connection.close();
            }
        }

        @Override public void testStructureLoaded(GameTestInfo test) {}
        @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        @Override public void testFailed(GameTestInfo test, GameTestRunner runner) {
            try {
                logFailure(test);
            } finally {
                cleanup();
            }
        }
        @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
    }
}
