package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentKnownFurnaceGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 650)
    public static void foregroundKnownFurnace(GameTestHelper h) { new Trial(h, false, 823_008).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 650)
    public static void backgroundKnownFurnace(GameTestHelper h) { new Trial(h, true, 823_136).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 650)
    public static void batchFurnaceCollectsThreeIngotsOneAtATime(GameTestHelper h) {
        var level = h.getLevel();
        var feet = h.absolutePos(new BlockPos(1, 1, 1));
        var target = feet.east(2);
        level.setBlockAndUpdate(feet.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(target.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(target, Blocks.FURNACE.defaultBlockState());
        var maid = new EntityMaid(level);
        maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
        maid.setNoAi(true);
        maid.setMaidBackpackType(new BigBackpack());
        h.assertTrue(level.addFreshEntity(maid), "Could not spawn batch worker");
        var bag = maid.getAvailableBackpackInv();
        bag.setStackInSlot(0, new ItemStack(Items.RAW_IRON, 2));
        bag.setStackInSlot(1, new ItemStack(Items.RAW_IRON, 2));
        bag.setStackInSlot(2, new ItemStack(Items.OAK_PLANKS));
        var order = new AgentMaterialRun.Order("minecraft:iron_ingot", 3, null);
        var goal = AgentGoal.begin("batch-furnace", java.util.UUID.randomUUID(), MaidStableIdHelper.getOrCreateStableId(maid),
                maid.getUUID(), level.dimension(), "Batch furnace test", level.getGameTime(), order.contract(),
                AgentGoalProgress.Baseline.of(java.util.Map.of(order.item(), 0)),
                new AgentGoal.Origin(level.dimension(), feet), AgentGoal.PerceptionMode.UNLIMITED);
        var furnace = (AbstractFurnaceBlockEntity) level.getBlockEntity(target);
        var fuel = new ItemStack(Items.OAK_PLANKS);

        var refused = AgentFurnaceAction.startBatch(level, maid, goal, target, "minecraft:raw_iron", 3, fuel, 2);
        h.assertTrue(!refused.ok() && bag.getStackInSlot(0).getCount() == 2 && bag.getStackInSlot(1).getCount() == 2
                && bag.getStackInSlot(2).getCount() == 1 && furnace.getItem(0).isEmpty(), "Incomplete fuel committed");
        bag.setStackInSlot(3, new ItemStack(Items.OAK_PLANKS, 2));
        var start = AgentFurnaceAction.startBatch(level, maid, goal, target, "minecraft:raw_iron", 3, fuel, 2);
        h.assertTrue(start.ok(), "Batch start failed " + start.reason());
        h.assertTrue(bag.getStackInSlot(0).isEmpty() && bag.getStackInSlot(1).getCount() == 1
                && bag.getStackInSlot(2).isEmpty() && bag.getStackInSlot(3).getCount() == 1
                && furnace.getItem(0).getCount() == 3 && furnace.getItem(1).getCount() == 2,
                "Input or fuel was withdrawn incorrectly");

        h.runAfterDelay(610, () -> {
            h.assertTrue(furnace.getItem(2).getCount() == 3 && AgentIronProduction.countVanillaIngots(bag) == 0,
                    "Vanilla furnace did not complete the batch");
            for (int collected = 0; collected < 3; collected++) {
                var result = AgentFurnaceAction.tick(level, maid, start.job(), level.getGameTime(), collected);
                h.assertTrue("collected".equals(result.reason()) && AgentIronProduction.countVanillaIngots(bag) == collected + 1
                        && furnace.getItem(2).getCount() == 2 - collected, "One-ingot pickup failed " + result.json());
            }
            h.assertTrue(furnace.getItem(0).isEmpty() && furnace.getItem(1).isEmpty(), "Batch left submitted materials behind");
            maid.discard();
            h.succeed();
        });
    }

    static final class Phone extends HuhuTalkChatCallback {
        String result;
        Phone(MaidAIChatManager manager, ServerPlayer owner, String id, boolean background) {
            super(manager, new ArrayList<>(), owner, id, false, null, background);
        }
        @Override public LLMCallback addToolResult(String value, String id) {
            result = value; return super.addToolResult(value, id);
        }
    }
    private static final class Trial {
        final GameTestHelper h; final boolean background;
        final BlockPos origin, target, ownerStand;
        EntityMaid maid; ServerPlayer owner; Phone phone; String goal, reachId, jobId;
        long requestId = -1; double startDistance; boolean dispatched, lit;
        net.minecraft.world.phys.Vec3 previous; int stable;
        Trial(GameTestHelper h, boolean background, int x) {
            this.h = h; this.background = background;
            origin = new BlockPos(x, 230, 823_008); target = origin.east(4).above();
            ownerStand = background ? origin.west(2) : origin.offset(-1, 0, 3);
        }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -4; x <= 9; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(target, Blocks.FURNACE.defaultBlockState());
            owner = ProbeOwner.register(level); owner.setPos(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5);
            maid = new EntityMaid(level); maid.setPos(origin.getX() + (background ? .1 : .5), origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            if (background) maid.setOrderedToSit(true);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.RAW_IRON), false);
            maid.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.OAK_PLANKS), false);
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), background);
            phone.enableAgentGoal("帮我制作石镐");
            h.runAfterDelay(1, () -> awaitReady(0));
        }
        void awaitReady(int waited) {
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            String context = "registered=" + registered + " grounded=" + maid.onGround()
                    + " maid=" + maid.position() + " feet=" + maid.blockPosition() + " origin=" + origin
                    + " target=" + target + " relative=" + target.subtract(maid.blockPosition())
                    + " distance=" + distance() + " visible="
                    + AgentOreObservation.isVisibleTarget(h.getLevel(), maid.getEyePosition(), target);
            System.out.println("[KnownFurnace] readiness tick=" + waited + " " + context);
            h.assertTrue(!maid.isNoAi() && maid.blockPosition().equals(origin), "Invalid fixture " + context);
            var now = maid.position();
            boolean ready = registered && maid.onGround() && (!background || (waited >= 5 && !maid.isInWater()
                    && !maid.isInLava() && maid.getNavigation().isDone()
                    && maid.getDeltaMovement().horizontalDistanceSqr() <= 0.0001));
            stable = ready && previous != null && now.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = now;
            if (!ready || (background && stable < 2)) {
                h.assertTrue(waited < 80, "Maid not ready " + context);
                h.runAfterDelay(1, () -> awaitReady(waited + 1));
                return;
            }
            if (background) maid.setOrderedToSit(false);
            start();
        }
        void start() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString(); startDistance = distance();
            h.assertTrue(!AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID())), "Expected ordinary goal");
            h.assertTrue(startDistance > AgentResourceAction.MAX_REACH + (background ? 0.25 : 0), "Target must require approach with margin " + startDistance);
            var furnace = (AbstractFurnaceBlockEntity) h.getLevel().getBlockEntity(target);
            h.assertTrue(furnace != null && furnace.getItem(0).isEmpty() && furnace.getItem(1).isEmpty() && furnace.getItem(2).isEmpty(), "Expected empty furnace");
            var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
            h.assertTrue(scan.resources().stream().anyMatch(e -> target.equals(e.position()) && "minecraft:furnace".equals(e.id())), "Production scan missing furnace: maid=" + maid.position() + " target=" + target + " relative=" + target.subtract(maid.blockPosition()) + " visible=" + AgentOreObservation.isVisibleTarget(h.getLevel(), maid.getEyePosition(), target) + " scan=" + scan);
            var snapshot = AgentGoalService.captureForPlanning(h.getLevel().getServer(), maid.getUUID(), goal).orElseThrow();
            System.out.println("[KnownFurnace] background=" + background + " goal=" + goal + " scan=" + scan + " observation=" + snapshot.observationJson());
            if (background) {
                h.assertTrue(!HuhuTalkChatCallback.isPhoneChatActive(maid), "Background session active");
                AgentDecisionLoop.tickGoal(h.getLevel().getServer(), maid.getUUID(), goal, (manager, id, complete, fail, callback) -> {
                    requestId = id;
                    complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"smelt\",\"x\":" + target.getX()
                            + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ()
                            + ",\"item\":\"minecraft:raw_iron\",\"fuel\":\"minecraft:oak_planks\"}");
                });
                h.assertTrue(requestId >= 0, "Planning request missing");
                h.runAfterDelay(1, this::backgroundAccepted);
            } else {
                var tool = ToolRegister.getTool("huhutalk_agent_reach_interact");
                h.assertTrue(tool instanceof AgentReachInteractTool, "Registered reach tool missing");
                var reach = (AgentReachInteractTool) tool;
                var args = new JsonObject(); args.addProperty("goal_id", goal); args.addProperty("interaction", "smelt");
                args.addProperty("item", "minecraft:raw_iron"); args.addProperty("fuel", "minecraft:oak_planks");
                args.addProperty("x", target.getX()); args.addProperty("y", target.getY()); args.addProperty("z", target.getZ());
                var parsed = reach.codec().parse(JsonOps.INSTANCE, args);
                h.assertTrue(parsed.result().isPresent(), "Codec rejected " + args + " " + parsed.error());
                reach.onCall("known-furnace", parsed.result().orElseThrow(), phone);
                var receipt = JsonParser.parseString(phone.result).getAsJsonObject();
                h.assertTrue(receipt.get("ok").getAsBoolean(), "Interaction rejected " + receipt);
                accepted(receipt);
            }
        }
        void backgroundAccepted() {
            var status = AgentDecisionLoop.statusFor(h.getLevel().getServer(), maid.getUUID(), goal);
            h.assertTrue(status != null && "reach_interact_started".equals(status.reason()), "Planner rejected " + status);
            var action = observe().getAsJsonObject("reach_interact_action");
            h.assertTrue(action != null, "Missing reach action " + status); accepted(action);
        }
        void accepted(JsonObject action) {
            bound(action); reachId = action.get("action_id").getAsString();
            System.out.println("[KnownFurnace] request=" + requestId + " goal=" + goal + " reach=" + action + " start=" + startDistance);
            awaitReach(240);
        }
        void awaitReach(int remaining) {
            control(); var observed = observe(); var active = observed.get("reach_interact_action");
            if (active != null && active.isJsonObject() && reachId.equals(active.getAsJsonObject().get("action_id").getAsString())
                    && active.getAsJsonObject().get("segments_dispatched").getAsInt() > 0) dispatched = true;
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id") && reachId.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                var result = fact.getAsJsonObject(); bound(result);
                h.assertTrue("smelting_started".equals(result.get("reason").getAsString()), "Reach terminal " + result);
                h.assertTrue(dispatched && distance() < startDistance && distance() <= AgentResourceAction.MAX_REACH, "Approach missing " + result);
                var started = result.getAsJsonObject("result");
                h.assertTrue(started != null && "smelting_started".equals(started.get("status").getAsString()) && goal.equals(started.get("goal_id").getAsString()), "Furnace handoff " + result);
                jobId = started.get("action_id").getAsString();
                var job = observed.getAsJsonObject("active_smelt");
                h.assertTrue(job != null && jobId.equals(job.get("action_id").getAsString()), "Missing furnace job " + observed);
                var furnace = (AbstractFurnaceBlockEntity) h.getLevel().getBlockEntity(target);
                h.assertTrue(count(Items.RAW_IRON) == 0 && count(Items.OAK_PLANKS) == 0 && count(Items.IRON_INGOT) == 0
                        && furnace.getItem(0).is(Items.RAW_IRON) && furnace.getItem(2).isEmpty(), "Expected pending real input " + observed);
                h.assertTrue(!"completed".equals(observed.getAsJsonObject("goal").get("status").getAsString()), "Goal prematurely completed " + observed);
                System.out.println("[KnownFurnace] request=" + requestId + " reach=" + result + " job=" + job + " end=" + distance());
                awaitSmelt(350); return;
            }
            h.assertTrue(remaining > 0, "No reach terminal " + observed);
            h.runAfterDelay(1, () -> awaitReach(remaining - 1));
        }
        void awaitSmelt(int remaining) {
            control(); var observed = observe();
            var furnace = (AbstractFurnaceBlockEntity) h.getLevel().getBlockEntity(target);
            if (h.getLevel().getBlockState(target).getValue(FurnaceBlock.LIT)) lit = true;
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id") && jobId.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                var result = fact.getAsJsonObject();
                h.assertTrue("smelted".equals(result.get("status").getAsString()) && goal.equals(result.get("goal_id").getAsString()), "Furnace terminal " + result);
                var pickup = result.getAsJsonObject("pickup");
                h.assertTrue(lit && count(Items.RAW_IRON) == 0 && count(Items.OAK_PLANKS) == 0 && count(Items.IRON_INGOT) == 1
                        && furnace.getItem(0).isEmpty() && furnace.getItem(1).isEmpty() && furnace.getItem(2).isEmpty()
                        && "collected".equals(pickup.get("status").getAsString()) && pickup.get("proven_items").getAsInt() == 1,
                        "Actual smelt or pickup missing " + result);
                h.assertTrue(!"completed".equals(observed.getAsJsonObject("goal").get("status").getAsString()), "Goal prematurely completed " + observed);
                System.out.println("[KnownFurnace] request=" + requestId + " goal=" + goal + " reach_id=" + reachId + " job_id=" + jobId + " lit=" + lit + " terminal=" + result + " goal_state=" + observed.getAsJsonObject("goal"));
                h.succeed(); return;
            }
            h.assertTrue(remaining > 0, "No furnace terminal " + observed);
            h.runAfterDelay(1, () -> awaitSmelt(remaining - 1));
        }
        JsonObject observe() { return JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject(); }
        void control() { h.assertTrue(!maid.isNoAi() && owner.position().distanceToSqr(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5) < .000001, "Fixture control changed"); }
        int count(Item item) { int n = 0; var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(item)) n += bag.getStackInSlot(i).getCount(); return n; }
        double distance() { return Math.sqrt(maid.getEyePosition().distanceToSqr(target.getCenter())); }
        void bound(JsonObject result) {
            var pos = result.getAsJsonObject("target");
            h.assertTrue(goal.equals(result.get("goal_id").getAsString()) && "smelt".equals(result.get("interaction").getAsString())
                    && pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY() && pos.get("z").getAsInt() == target.getZ(), "Binding mismatch " + result);
        }
    }
}
