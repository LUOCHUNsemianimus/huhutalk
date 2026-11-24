package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentFixedAreaIronRetest {
    @GameTest(template = "workflow_empty", timeoutTicks = 650)
    public static void makesIronWithCurrentInteractions(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO).above(5);
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) {
                    level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        BlockPos table = origin.south(2);
        BlockPos furnace = origin.north(2);
        BlockPos ore = origin.west(2).above();
        List<BlockPos> logs = List.of(origin.east(2).above(), origin.east(2).above(2), origin.east(2));
        for (BlockPos log : logs) level.setBlockAndUpdate(log, Blocks.OAK_LOG.defaultBlockState());
        List<BlockPos> stones = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                BlockPos position = origin.offset(x, 1, z);
                if ((Math.abs(x) != 2 && Math.abs(z) != 2) || position.equals(ore)
                        || position.equals(logs.getFirst())
                        || (x == 0 && Math.abs(z) == 2)) {
                    continue;
                }
                stones.add(position);
                level.setBlockAndUpdate(position, Blocks.STONE.defaultBlockState());
            }
        }
        stones.sort(Comparator.comparingDouble(pos -> pos.distSqr(origin)));
        level.setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());

        var owner = ProbeOwner.register(level);
        var ownerStand = origin.offset(0, 0, 3);
        owner.setPos(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5);
        var maid = new EntityMaid(level);
        maid.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setHomeModeEnable(false);
        maid.setPersistenceRequired();
        maid.setMaidBackpackType(new BigBackpack());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        var bag = maid.getAvailableBackpackInv();
        var starter = List.of(Items.WOODEN_AXE, Items.WOODEN_PICKAXE, Items.WOODEN_SHOVEL,
                Items.WOODEN_HOE, Items.WOODEN_SWORD);
        for (int i = 0; i < starter.size(); i++) bag.insertItem(i, new ItemStack(starter.get(i)), false);
        bag.insertItem(starter.size(), new ItemStack(Items.WHITE_WOOL, 64), false);
        helper.assertTrue(level.addFreshEntity(maid), "Could not add first-ingot probe maid");
        var callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                MaidStableIdHelper.getOrCreateStableId(maid));
        callback.enableAgentGoal("帮我收集1个铁锭");
        String goal = JsonParser.parseString(AgentGoalService.begin(callback))
                .getAsJsonObject().get("goal_id").getAsString();

        helper.runAfterDelay(15, () -> {
            var steps = new Steps(helper, level.getServer(), maid, callback, goal, table, furnace, owner, ownerStand);
            steps.collectAndSmelt(logs, stones, ore);
        });
    }

    private record Steps(GameTestHelper helper, MinecraftServer server, EntityMaid maid,
                         HuhuTalkChatCallback callback, String goal,
                         BlockPos table, BlockPos furnace, net.minecraft.server.level.ServerPlayer owner, BlockPos ownerStand) {
        void collectAndSmelt(List<BlockPos> logs, List<BlockPos> stones, BlockPos ore) {
            checkControl();
            for (int i = 0; i < logs.size(); i++) gather(AgentResourceAction.Kind.LOG);
            helper.assertTrue(count(Items.OAK_LOG) == 3
                            && logs.stream().allMatch(pos -> helper.getLevel().getBlockState(pos).isAir()),
                    "Expected three broken logs and three real items in the backpack");
            for (int i = 0; i < logs.size(); i++) craft("minecraft:oak_planks");
            craft("minecraft:stick");
            craft("minecraft:crafting_table");
            place("minecraft:crafting_table", table);
            helper.assertTrue(helper.getLevel().getBlockState(table).is(Blocks.CRAFTING_TABLE)
                            && count(Items.CRAFTING_TABLE) == 0,
                    "Real crafting table placement must consume the backpack item");
            System.out.println("[FixedAreaIron] logs=3 workbench_placed=" + table.toShortString());
            gatherStones(3, () -> {
                helper.assertTrue(count(Items.COBBLESTONE) == 3 && stones.stream()
                                .filter(pos -> helper.getLevel().getBlockState(pos).isAir()).count() == 3,
                        "Expected three real stones mined and collected");
                System.out.println("[FixedAreaIron] cobblestone_before_pick=3");
                submit("craft", table, "minecraft:stone_pickaxe", null, null, "crafted", () -> {
                    helper.assertTrue(count(Items.STONE_PICKAXE) == 1 && count(Items.COBBLESTONE) == 0,
                            "Expected workbench to consume three cobblestone and yield a stone pickaxe");
                    System.out.println("[FixedAreaIron] workbench_crafted_stone_pickaxe=1");
                    submit("mine", ore, null, null, null, "mined", () -> {
                        helper.assertTrue(count(Items.RAW_IRON) == 1 && helper.getLevel().getBlockState(ore).isAir(),
                                "Expected a broken ore block and one raw iron in the backpack");
                        System.out.println("[FixedAreaIron] raw_iron=1");
                        gatherStones(8, () -> {
                            helper.assertTrue(count(Items.COBBLESTONE) == 8 && stones.stream()
                                            .filter(pos -> helper.getLevel().getBlockState(pos).isAir()).count() == 11,
                                    "Expected eight further stones for the furnace");
                            submit("craft", table, "minecraft:furnace", null, null, "crafted", this::runFurnace);
                        });
                    });
                });
            });
        }

        void gatherStones(int remaining, Runnable next) {
            if (remaining == 0) {
                next.run();
                return;
            }
            var snapshot = AgentGoalService.captureForPlanning(server, maid.getUUID(), goal).orElseThrow();
            var menu = JsonParser.parseString(snapshot.observationJson()).getAsJsonObject()
                    .getAsJsonObject("action_options");
            var option = menu.getAsJsonArray("options").asList().stream().map(e -> e.getAsJsonObject())
                    .filter(o -> o.has("interaction") && "gather_stone".equals(o.get("interaction").getAsString()))
                    .findFirst().orElse(null);
            helper.assertTrue(option != null, "No exact gather_stone for " + remaining + " remaining: " + menu);
            BlockPos pos = new BlockPos(option.get("x").getAsInt(), option.get("y").getAsInt(),
                    option.get("z").getAsInt());
            int before = count(Items.COBBLESTONE);
            submit("gather_stone", pos, null, null, null, "gathered", () -> {
                helper.assertTrue(count(Items.COBBLESTONE) == before + 1
                                && helper.getLevel().getBlockState(pos).isAir(),
                        "Gather did not break the selected stone and collect exactly one drop " + pos);
                gatherStones(remaining - 1, next);
            });
        }

        void runFurnace() {
            helper.assertTrue(count(Items.COBBLESTONE) == 0 && count(Items.FURNACE) == 1,
                    "Expected real recipe to consume eight stone and yield a furnace");
            place("minecraft:furnace", furnace);
            helper.assertTrue(count(Items.FURNACE) == 0
                            && helper.getLevel().getBlockEntity(furnace) instanceof AbstractFurnaceBlockEntity,
                    "Expected furnace block entity and consumed backpack furnace");
            submit("smelt", furnace, null, "minecraft:raw_iron", "minecraft:oak_planks", "smelting_started", () -> {
                helper.assertTrue(count(Items.IRON_INGOT) == 0 && count(Items.RAW_IRON) == 0,
                        "The vanilla furnace must wait for the cycle after accepting the raw iron");
                System.out.println("[FixedAreaIron] furnace_placed_and_started=" + furnace.toShortString());
                helper.succeedWhen(() -> {
                    checkControl();
                    helper.assertTrue(count(Items.IRON_INGOT) == 1, "Waiting for one actual iron ingot in the backpack");
                    JsonObject observed = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
                    helper.assertTrue("completed".equals(observed.getAsJsonObject("goal").get("status").getAsString()),
                            "Waiting for server inventory verification");
                    var progress = observed.getAsJsonObject("goal").getAsJsonObject("progress");
                    helper.assertTrue(progress.get("verified").getAsBoolean()
                                    && progress.get("confirmed_total").getAsInt() == 1,
                            "Expected a frozen inventory verification " + progress);
                    var furnaceEntity = (AbstractFurnaceBlockEntity) helper.getLevel().getBlockEntity(furnace);
                    helper.assertTrue(furnaceEntity.getItem(0).isEmpty() && furnaceEntity.getItem(2).isEmpty(),
                            "Expected the input consumed and output transferred to the backpack");
                    helper.assertTrue(count(Items.WHITE_WOOL) == 64, "The fixture should preserve unused wool");
                    System.out.println("[FixedAreaIron] verified_ingot=1 " + progress);
                });
            });
        }

        void submit(String interaction, BlockPos target, String recipe, String item, String fuel,
                    String expected, Runnable next) {
            checkControl();
            var accepted = AgentGoalService.reachInteractForGoal(server, maid.getUUID(), goal,
                    interaction, target.getX(), target.getY(), target.getZ(), recipe, item, fuel);
            helper.assertTrue(accepted.ok(), "Could not submit " + interaction + " " + accepted.reason());
            String action = JsonParser.parseString(accepted.json()).getAsJsonObject().get("action_id").getAsString();
            helper.runAfterDelay(1, () -> await(action, expected, next, 60));
        }

        void await(String id, String expected, Runnable next, int left) {
            checkControl();
            var observed = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
            var last = observed.get("last_resource_action");
            if (last != null && last.isJsonObject() && last.getAsJsonObject().has("action_id")
                    && id.equals(last.getAsJsonObject().get("action_id").getAsString())) {
                helper.assertTrue(expected.equals(last.getAsJsonObject().get("reason").getAsString()),
                        "Wrong action terminal " + last);
                next.run();
                return;
            }
            helper.assertTrue(left > 0, "No receipt for " + expected + " latest=" + last);
            helper.runAfterDelay(1, () -> await(id, expected, next, left - 1));
        }

        void checkControl() {
            helper.assertTrue(!maid.isNoAi(), "The maid must retain normal AI");
            helper.assertTrue(owner.blockPosition().equals(ownerStand), "The owner moved in the fixture");
        }

        void gather(AgentResourceAction.Kind resource) {
            var result = AgentGoalService.gatherForGoal(server, maid.getUUID(), goal, resource);
            helper.assertTrue(result.ok(), "Could not gather a visible " + resource + " " + result);
        }

        void craft(String name) {
            var result = AgentGoalService.craftForGoal(server, maid.getUUID(), goal, name);
            helper.assertTrue(result.ok(), "Craft failed " + name + " " + result);
        }

        void place(String name, BlockPos pos) {
            var result = AgentGoalService.placeForGoal(server, maid.getUUID(), goal,
                    name, pos.getX(), pos.getY(), pos.getZ());
            helper.assertTrue(result.ok(), "Placement failed at " + pos + " " + result);
        }

        int count(Item item) {
            var inv = maid.getAvailableBackpackInv();
            int total = 0;
            for (int i = 0; i < inv.getSlots(); i++) {
                ItemStack stack = inv.getStackInSlot(i);
                if (stack.is(item)) total += stack.getCount();
            }
            return total;
        }
    }
}
