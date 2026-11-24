package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentSharedStandProbe {
    @GameTest(template = "workflow_empty", timeoutTicks = 500)
    public static void remembersDetoursAndRevalidates(GameTestHelper helper) {
        new Trial(helper).setup();
    }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin;
        final BlockPos stone;
        EntityMaid maid;
        HuhuTalkChatCallback callback;
        String goal;

        Trial(GameTestHelper h) {
            this.h = h;
            var p = h.absolutePos(BlockPos.ZERO);
            origin = new BlockPos((p.getX() >> 4) * 16 + 4, 230, (p.getZ() >> 4) * 16 + 8);
            stone = origin.east(4).above();
        }

        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) {
                for (int z = cz - 1; z <= cz + 1; z++) {
                    level.setChunkForced(x, z, true);
                    level.getChunk(x, z);
                }
            }
            for (int x = -3; x <= 9; x++) {
                for (int z = -4; z <= 4; z++) {
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                    if (z == 0 && (x >= -3 && x < 0 || x == 4)) {
                        level.setBlockAndUpdate(origin.offset(x, 0, z), Blocks.SHORT_GRASS.defaultBlockState());
                    }
                }
            }
            h.runAfterDelay(10, this::spawn);
        }

        void spawn() {
            var level = h.getLevel();
            var owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - 0.5, origin.getY(), origin.getZ() + 3.5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setHomeModeEnable(false);
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_PICKAXE), false);
            maid.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.WHITE_WOOL, 16), false);
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Real maid with normal AI required");
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("\u5e2e\u6211\u6536\u96c62\u4e2a\u5706\u77f3");
            h.runAfterDelay(5, () -> {
                var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
                h.assertTrue(result.get("ok").getAsBoolean(), "Goal failed " + result);
                goal = result.get("goal_id").getAsString();
                proveStandAndNavigation();
            });
        }

        void proveStandAndNavigation() {
            var level = h.getLevel();
            var dryGrass = origin.west(3);
            h.assertTrue(AgentScoutObservation.isUsableStand(level, dryGrass), "Supported grass should be standable");
            h.assertTrue(new AgentScoutRoutes(level, maid, true).reachable(dryGrass),
                    "Native preflight should accept a supported grass destination");
            var scan = AgentScoutObservation.scan(level, maid.blockPosition(), maid.getEyePosition(),
                    List.of(), AgentScoutObservation.ResourceTarget.NONE);
            h.assertTrue(scan.footholds().stream().anyMatch(foot -> level.getBlockState(foot.position()).is(Blocks.SHORT_GRASS)),
                    "Scout scan should include supported grass footholds");
            var checks = List.of(Blocks.STONE, Blocks.WATER, Blocks.LAVA, Blocks.POWDER_SNOW);
            var negative = origin.offset(7, 0, 4);
            for (var blocked : checks) {
                level.setBlockAndUpdate(negative, blocked.defaultBlockState());
                h.assertTrue(!AgentScoutObservation.isUsableStand(level, negative), "Unsafe feet accepted " + blocked);
            }
            level.setBlockAndUpdate(negative, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(negative.above(), Blocks.STONE.defaultBlockState());
            h.assertTrue(!AgentScoutObservation.isUsableStand(level, negative), "Head collision accepted");
            level.setBlockAndUpdate(negative.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(negative.below(), Blocks.AIR.defaultBlockState());
            h.assertTrue(!AgentScoutObservation.isUsableStand(level, negative), "Unsupported space accepted");
            var attempt = AgentGoalService.navigateForGoal(server(), maid.getUUID(), goal,
                    dryGrass.getX(), dryGrass.getY(), dryGrass.getZ());
            h.assertTrue(attempt.ok(), "Normal navigation did not start " + attempt.reason());
            h.runAfterDelay(1, () -> waitForDryArrival(dryGrass, 85));
        }

        void waitForDryArrival(BlockPos dryGrass, int remaining) {
            if (!AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal)) {
                h.assertTrue(maid.onGround() && maid.blockPosition().distSqr(dryGrass) <= 1.0D
                        && h.getLevel().getBlockState(maid.blockPosition()).is(Blocks.SHORT_GRASS),
                        "Expected real movement onto grass " + maid.position());
                System.out.println("[SharedStand] scout and native preflight accepted grass; ordinary maid walked onto it");
                maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
                maid.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                h.runAfterDelay(5, () -> {
                    for (int x = -3; x <= 9; x++) {
                        for (int z = -4; z <= 4; z++) {
                            if (x == 7 && z == 4) continue;
                            h.getLevel().setBlockAndUpdate(origin.offset(x, 0, z), Blocks.SHORT_GRASS.defaultBlockState());
                        }
                    }
                    testStone(false);
                });
                return;
            }
            h.assertTrue(remaining > 0, "Navigation timed out at " + maid.position());
            h.runAfterDelay(1, () -> waitForDryArrival(dryGrass, remaining - 1));
        }

        void testStone(boolean remove) {
            var level = h.getLevel();
            level.setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
            h.assertTrue(visible(), "Stone must be initially seen from " + maid.position());
            h.assertTrue(AgentReachInteract.standCandidates(level, stone, true, maid.getEyeHeight())
                    .stream().anyMatch(pos -> level.getBlockState(pos).is(Blocks.SHORT_GRASS)),
                    "Reach candidate generation should include supported grass");
            h.assertTrue(!AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(server(), maid.getUUID()))
                    && !offered(planning().getAsJsonObject("action_options")),
                    "The control goal and recommendation must be independent of first iron");
            var known = AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID()));
            h.assertTrue(known.matching("stone").stream().anyMatch(entry -> stone.equals(entry.position())),
                    "Visible stone must enter goal memory");
            wall(true);
            h.assertTrue(!visible(), "Dirt must break line of sight to all stone faces");
            if (remove) level.setBlockAndUpdate(stone, Blocks.AIR.defaultBlockState());
            var menu = planning().getAsJsonObject("action_options");
            h.assertTrue(!offered(menu), "Test requires the remembered target to be off-menu " + menu);
            var unknown = stone.east(3);
            level.setBlockAndUpdate(unknown, Blocks.STONE.defaultBlockState());
            h.assertTrue(!AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), unknown),
                    "Unknown test stone must be genuinely occluded");
            var unknownReceipt = JsonParser.parseString(AgentGoalService.gatherKnownStone(callback, goal,
                    unknown.getX(), unknown.getY(), unknown.getZ())).getAsJsonObject();
            h.assertTrue(!unknownReceipt.get("ok").getAsBoolean()
                    && "target_not_known".equals(unknownReceipt.get("reason").getAsString()), "Unknown target accepted");
            level.setBlockAndUpdate(unknown, Blocks.AIR.defaultBlockState());
            var hidden = origin.east(3).above();
            var active = AgentGoalService.goalFor(server(), maid.getUUID());
            for (var block : List.of(Blocks.IRON_ORE, Blocks.AIR, Blocks.FURNACE)) {
                level.setBlockAndUpdate(hidden, block.defaultBlockState());
                var mine = JsonParser.parseString(AgentGoalService.mine(callback, goal,
                        hidden.getX(), hidden.getY(), hidden.getZ())).getAsJsonObject();
                var furnace = AgentFurnaceAction.start(level, maid, active, hidden, "minecraft:raw_iron", "minecraft:coal");
                h.assertTrue("target_not_visible".equals(mine.get("reason").getAsString())
                        && "target_not_visible".equals(furnace.reason()), "Hidden variant disclosed " + mine);
            }
            level.setBlockAndUpdate(hidden, Blocks.AIR.defaultBlockState());
            maid.setYRot(90);
            var accepted = JsonParser.parseString(AgentGoalService.gatherKnownStone(callback, goal,
                    stone.getX(), stone.getY(), stone.getZ())).getAsJsonObject();
            h.assertTrue(accepted.get("ok").getAsBoolean(), "Off-menu remembered stone rejected " + accepted);
            var id = accepted.get("action_id").getAsString();
            System.out.println("[SharedStand] accepted behind dirt after " + (remove ? "hidden removal" : "occlusion"));
            h.runAfterDelay(1, () -> waitForTerminal(id, remove, false, 160));
        }

        void waitForTerminal(String id, boolean remove, boolean reobserved, int remaining) {
            boolean nowVisible = visible();
            var observed = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject()) {
                var result = fact.getAsJsonObject();
                if (result.has("action_id") && id.equals(result.get("action_id").getAsString())) {
                    String reason = result.get("reason").getAsString();
                    h.assertTrue(reobserved || nowVisible,
                            "Terminal before real line of sight at " + maid.position() + " " + result);
                    h.assertTrue(h.getLevel().getBlockState(origin.offset(2, 1, 0)).is(Blocks.DIRT),
                            "Maid must leave the dirt barrier intact");
                    h.assertTrue(maid.onGround() && !maid.blockPosition().equals(stone), "Expected a safe interaction stand");
                    h.assertTrue(Math.abs(maid.getZ() - origin.getZ() - .5) > 1
                            || maid.getX() > origin.getX() + 2.5, "Expected a physical detour around dirt");
                    if (remove) {
                        h.assertTrue("target_removed".equals(reason) && "removed".equals(result.get("target_state").getAsString())
                                && result.has("next_capabilities") && cobble() == 1,
                                "Expected reobserved removal and no additional drops " + result);
                        h.assertTrue(!offered(planning().getAsJsonObject("action_options")),
                                "Reobserved removal must clear the remembered option");
                        System.out.println("[SharedStand] removal reported only after real sight " + maid.position());
                        h.succeed();
                        return;
                    }
                    h.assertTrue("gathered".equals(reason) && cobble() == 1
                            && h.getLevel().getBlockState(stone).isAir(), "Expected one real cobblestone " + result);
                    System.out.println("[SharedStand] real cobblestone from stand " + maid.position());
                    wall(false);
                    // Reset the fixture between the independent observations.
                    maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
                    maid.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    h.runAfterDelay(5, () -> testStone(true));
                    return;
                }
            }
            h.assertTrue(remaining > 0, "No terminal at " + maid.position() + " last=" + fact);
            h.runAfterDelay(1, () -> waitForTerminal(id, remove, reobserved || nowVisible, remaining - 1));
        }

        void wall(boolean placed) {
            for (int y = 0; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    h.getLevel().setBlockAndUpdate(origin.offset(2, y, z),
                            (placed ? Blocks.DIRT : y == 0 ? Blocks.SHORT_GRASS : Blocks.AIR).defaultBlockState());
                }
            }
        }

        boolean visible() {
            return AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), stone);
        }

        boolean offered(JsonObject menu) {
            if (!menu.has("options")) return false;
            for (var entry : menu.getAsJsonArray("options")) {
                var option = entry.getAsJsonObject();
                if (option.has("interaction") && "gather_stone".equals(option.get("interaction").getAsString())
                        && option.get("x").getAsInt() == stone.getX() && option.get("y").getAsInt() == stone.getY()
                        && option.get("z").getAsInt() == stone.getZ()) {
                    return true;
                }
            }
            return false;
        }

        int cobble() {
            int n = 0;
            var bag = maid.getAvailableBackpackInv();
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                var stack = bag.getStackInSlot(slot);
                if (stack.is(Items.COBBLESTONE)) n += stack.getCount();
            }
            return n;
        }

        JsonObject planning() {
            return JsonParser.parseString(AgentGoalService.captureForPlanning(server(), maid.getUUID(), goal)
                    .orElseThrow().observationJson()).getAsJsonObject();
        }

        MinecraftServer server() {
            return h.getLevel().getServer();
        }
    }
}

