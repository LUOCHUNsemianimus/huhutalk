package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonArray;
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
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * 两个定向固定宿主试验：编号工作台#1 偏报 3 格制作熔炉，以及编号橡木#1 约 100 格长途采集。
 *
 * <p>试验只用正常生产入口：先经真实观察发布编号，再由已注册的模型工具 codec/onCall
 * 消费 kind+number（工作台另带错误坐标提示）。意图发出后不传送、不改 AI 路径、不发结果物，
 * 只轮询观察，记录同一 action ID 的分段、脚格净进展与终态原因。</p>
 */
@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentNumberedTargetGameTest {

    @GameTest(template = "workflow_empty", timeoutTicks = 2800)
    public static void numberedWorkstationCraftFurnace(GameTestHelper h) { new Trial(h, true).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 3600)
    public static void numberedOakLongApproach(GameTestHelper h) { new Trial(h, false).setup(); }

    private static final class Phone extends HuhuTalkChatCallback {
        String result;
        Phone(MaidAIChatManager manager, ServerPlayer owner, String id) {
            super(manager, new ArrayList<>(), owner, id, false, null, false);
        }
        @Override public LLMCallback addToolResult(String value, String id) {
            result = value;
            return super.addToolResult(value, id);
        }
    }

    private static final class Trial {
        final GameTestHelper h;
        final boolean workstation;
        final String kind;
        final BlockPos origin;
        final BlockPos target;
        final BlockPos ownerDepart;
        final BlockPos ownerNearTarget;
        EntityMaid maid;
        ServerPlayer owner;
        Phone phone;
        String goal;
        String submittedId;
        double startFootDistance;
        boolean dispatched;
        final Set<String> actionIds = new HashSet<>();
        AgentGameTestCleanup cleanup;

        Trial(GameTestHelper h, boolean workstation) {
            this.h = h;
            this.workstation = workstation;
            this.kind = workstation ? "workstation" : "oak";
            this.origin = new BlockPos(workstation ? 824_000 : 825_000, 230, 824_000);
            this.target = origin.east(workstation ? 30 : 100);
            this.ownerDepart = origin.west(2);
            this.ownerNearTarget = target.west(3);
        }

        void setup() {
            var level = h.getLevel();
            cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> phone, () -> goal);
            int minX = Math.min(origin.getX(), target.getX()) - 6;
            int maxX = Math.max(origin.getX(), target.getX()) + 6;
            int chunkZ = origin.getZ() >> 4;
            for (int cx = (minX >> 4) - 1; cx <= (maxX >> 4) + 1; cx++) {
                for (int cz = chunkZ - 1; cz <= chunkZ + 1; cz++) {
                    cleanup.forceChunk(cx, cz);
                    level.getChunk(cx, cz);
                }
            }
            for (int x = minX; x <= maxX; x++) {
                for (int z = origin.getZ() - 5; z <= origin.getZ() + 5; z++) {
                    level.setBlockAndUpdate(new BlockPos(x, origin.getY() - 1, z),
                            Blocks.GRASS_BLOCK.defaultBlockState());
                    for (int y = 0; y <= 3; y++) {
                        level.setBlockAndUpdate(new BlockPos(x, origin.getY() + y, z),
                                Blocks.AIR.defaultBlockState());
                    }
                }
            }
            level.setBlockAndUpdate(target, workstation
                    ? Blocks.CRAFTING_TABLE.defaultBlockState()
                    : Blocks.OAK_LOG.defaultBlockState());

            owner = ProbeOwner.register(level);
            owner.setPos(ownerDepart.getX() + .5, ownerDepart.getY(), ownerDepart.getZ() + .5);
            maid = new EntityMaid(level);
            position(origin);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            var bag = maid.getAvailableBackpackInv();
            if (workstation) {
                bag.insertItem(0, new ItemStack(Items.COBBLESTONE, 8), false);
            } else {
                bag.insertItem(0, new ItemStack(Items.WOODEN_AXE), false);
            }
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn numbered-target maid");
            phone = new Phone(maid.getAiChatManager(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            phone.enableAgentGoal(workstation ? "帮我制作熔炉" : "帮我收集2个原木");
            System.out.println("[NumberedTarget] fixture kind=" + kind + " origin=" + origin
                    + " target=" + target + " distance=" + Math.sqrt(origin.distSqr(target))
                    + " inventoryCobble=" + count(Items.COBBLESTONE)
                    + " inventoryLog=" + count(Items.OAK_LOG));
            h.runAfterDelay(2, this::beginGoal);
        }

        void beginGoal() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Numbered goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            System.out.println("[NumberedTarget] goal=" + goal + " kind=" + kind
                    + " goalMaid=" + maid.getUUID() + " owner=" + owner.getUUID());
            // 布置阶段允许定位：先在真实目标旁观察，再回到 30/100 格外的出发脚格。
            owner.setPos(ownerNearTarget.getX() + .5, ownerNearTarget.getY(),
                    ownerNearTarget.getZ() + .5);
            maid.getNavigation().stop();
            position(target.west(2));
            h.runAfterDelay(2, this::observeNearTarget);
        }

        void observeNearTarget() {
            var observed = observe();
            assertKnown(observed, "near-target");
            System.out.println("[NumberedTarget] near-target observation known_targets="
                    + observed.getAsJsonArray("known_targets") + " feet=" + maid.blockPosition());
            owner.setPos(ownerDepart.getX() + .5, ownerDepart.getY(), ownerDepart.getZ() + .5);
            maid.getNavigation().stop();
            position(origin);
            maid.setDeltaMovement(0, 0, 0);
            h.runAfterDelay(2, this::submitIntent);
        }

        void submitIntent() {
            h.assertTrue(maid.blockPosition().equals(origin), "Maid did not start at " + origin
                    + " feet=" + maid.blockPosition());
            var observed = observe();
            assertKnown(observed, "depart");
            startFootDistance = Math.sqrt(maid.blockPosition().distSqr(target));
            h.assertTrue(startFootDistance > (workstation ? 24 : 90),
                    "Start must be outside the target area: " + startFootDistance);

            var tool = ToolRegister.getTool("huhutalk_agent_reach_interact");
            h.assertTrue(tool instanceof AgentReachInteractTool, "Registered reach tool missing");
            var reach = (AgentReachInteractTool) tool;
            JsonObject args = new JsonObject();
            args.addProperty("goal_id", goal);
            args.addProperty("kind", kind);
            args.addProperty("number", 1);
            if (workstation) {
                // 模型偏报 3 格；服务端必须以已发布编号的真实坐标为准。
                args.addProperty("recipe", "minecraft:furnace");
                args.addProperty("x", target.getX() + 3);
                args.addProperty("y", target.getY());
                args.addProperty("z", target.getZ());
            }
            var parsed = reach.codec().parse(JsonOps.INSTANCE, args);
            h.assertTrue(parsed.result().isPresent(), "Numbered codec rejected " + args
                    + " error=" + parsed.error());
            System.out.println("[NumberedTarget] model-protocol input kind=" + kind + " args=" + args);
            reach.onCall("numbered-target", parsed.result().orElseThrow(), phone);
            h.assertTrue(phone.result != null, "Missing tool result");
            var receipt = JsonParser.parseString(phone.result).getAsJsonObject();
            h.assertTrue(receipt.get("ok").getAsBoolean(), "Numbered intent rejected " + receipt);
            submittedId = receipt.get("action_id").getAsString();
            actionIds.add(submittedId);
            assertIdentity(receipt, "accepted");
            System.out.println("[NumberedTarget] accepted action=" + submittedId
                    + " start=" + maid.position() + " startFootDistance=" + startFootDistance
                    + " receipt=" + receipt);
            h.runAfterDelay(1, () -> await(3600));
        }

        void await(int remaining) {
            h.assertTrue(!"".equals(submittedId), "No submitted action id");
            var observed = observe();
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                    && submittedId.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                terminal(fact.getAsJsonObject());
                return;
            }
            var active = observed.get("reach_interact_action");
            if (active != null && active.isJsonObject()) {
                var action = active.getAsJsonObject();
                String id = action.get("action_id").getAsString();
                h.assertTrue(submittedId.equals(id),
                        "A second interaction intent appeared mid-approach: submitted="
                                + submittedId + " active=" + id + " observation=" + observed);
                actionIds.add(id);
                if (action.get("segments_dispatched").getAsInt() > 0) {
                    dispatched = true;
                }
                System.out.println("[NumberedTarget] running action=" + id
                        + " segments=" + action.get("segments").getAsInt()
                        + " dispatched=" + action.get("segments_dispatched").getAsInt()
                        + " arrived=" + action.get("segments_arrived").getAsInt()
                        + " lastFailure=" + action.get("last_segment_failure")
                        + " feet=" + maid.blockPosition() + " goal=" + goal);
            }
            h.assertTrue(remaining > 0, "Timed out waiting for numbered terminal. "
                    + summarize(observed));
            h.runAfterDelay(2, () -> await(remaining - 2));
        }

        void terminal(JsonObject fact) {
            assertIdentity(fact, "terminal");
            h.assertTrue(dispatched, "No native navigation segment was dispatched " + fact);
            h.assertTrue(actionIds.size() == 1, "Interaction id changed: " + actionIds);
            double endDistance = Math.sqrt(maid.getEyePosition().distanceToSqr(target.getCenter()));
            double footProgress = startFootDistance - Math.sqrt(maid.blockPosition().distSqr(target));
            h.assertTrue(footProgress > (workstation ? 10 : 25),
                    "Insufficient net foot progress: start=" + startFootDistance
                            + " endFeet=" + Math.sqrt(maid.blockPosition().distSqr(target))
                            + " feet=" + maid.blockPosition() + " fact=" + fact);
            h.assertTrue(endDistance <= AgentResourceAction.MAX_REACH + 0.5,
                    "Did not reach the interaction stand: eyeDistance=" + endDistance
                            + " feet=" + maid.blockPosition() + " fact=" + fact);
            if (workstation) {
                h.assertTrue("crafted".equals(fact.get("reason").getAsString()),
                        "Workstation intent did not craft: " + fact);
                h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.CRAFTING_TABLE),
                        "Crafting table changed unexpectedly " + h.getLevel().getBlockState(target));
                h.assertTrue(count(Items.FURNACE) == 1,
                        "Expected net +1 furnace, got " + count(Items.FURNACE) + " fact=" + fact);
                h.assertTrue(count(Items.COBBLESTONE) == 0,
                        "Expected exactly 8 cobblestone consumed, got " + count(Items.COBBLESTONE)
                                + " fact=" + fact);
            } else {
                h.assertTrue("gathered".equals(fact.get("reason").getAsString()),
                        "Oak intent did not gather: " + fact);
                h.assertTrue(h.getLevel().getBlockState(target).isAir(),
                        "Oak block still present " + h.getLevel().getBlockState(target));
                h.assertTrue(count(Items.OAK_LOG) >= 1,
                        "Gathered oak did not enter backpack: " + count(Items.OAK_LOG)
                                + " fact=" + fact);
            }
            System.out.println("[NumberedTarget] PASS kind=" + kind + " action=" + submittedId
                    + " startFootDistance=" + startFootDistance + " footProgress=" + footProgress
                    + " eyeDistance=" + endDistance + " furnace=" + count(Items.FURNACE)
                    + " cobble=" + count(Items.COBBLESTONE) + " oak=" + count(Items.OAK_LOG)
                    + " final=" + fact);
            h.succeed();
        }

        void assertIdentity(JsonObject json, String stage) {
            h.assertTrue(json.has("target_number") && json.get("target_number").getAsInt() == 1,
                    stage + " missing target_number=1: " + json);
            h.assertTrue(json.has("target_kind") && kind.equals(json.get("target_kind").getAsString()),
                    stage + " target_kind mismatch: " + json);
            h.assertTrue(json.has("position_source")
                            && "numbered_lookup".equals(json.get("position_source").getAsString()),
                    stage + " position_source mismatch: " + json);
            h.assertTrue(json.has("target_selection")
                            && (workstation ? "hint_corrected" : "no_hint")
                            .equals(json.get("target_selection").getAsString()),
                    stage + " target_selection mismatch: " + json);
            h.assertTrue(workstation ? "craft".equals(json.get("interaction").getAsString())
                            : "gather_log".equals(json.get("interaction").getAsString()),
                    stage + " interaction mismatch: " + json);
            var pos = json.getAsJsonObject("target");
            h.assertTrue(pos.get("x").getAsInt() == target.getX()
                            && pos.get("y").getAsInt() == target.getY()
                            && pos.get("z").getAsInt() == target.getZ(),
                    stage + " resolved target is not the published block: " + json
                            + " expected=" + target);
        }

        void assertKnown(JsonObject observed, String stage) {
            h.assertTrue(observed.has("ok") && observed.get("ok").getAsBoolean(),
                    stage + " observation failed: " + observed);
            JsonArray known = observed.getAsJsonArray("known_targets");
            h.assertTrue(known != null, stage + " missing known_targets: " + observed);
            boolean found = false;
            for (var entry : known) {
                var object = entry.getAsJsonObject();
                if (kind.equals(object.get("kind").getAsString())
                        && object.get("number").getAsInt() == 1
                        && object.get("x").getAsInt() == target.getX()
                        && object.get("y").getAsInt() == target.getY()
                        && object.get("z").getAsInt() == target.getZ()) {
                    found = true;
                }
            }
            h.assertTrue(found, stage + " did not publish " + kind + "#1 at " + target
                    + " known_targets=" + known);
        }

        JsonObject observe() {
            String json = AgentGoalService.observe(phone);
            h.assertTrue(json != null && !json.isBlank(), "Empty observation");
            var parsed = JsonParser.parseString(json).getAsJsonObject();
            h.assertTrue(parsed.has("ok") && parsed.get("ok").getAsBoolean(),
                    "Observation error: " + json);
            return parsed;
        }

        String summarize(JsonObject observed) {
            var active = observed.get("reach_interact_action");
            var fact = observed.get("last_resource_action");
            return " goal=" + goal + " kind=" + kind + " feet=" + maid.blockPosition()
                    + " target=" + target + " startFootDistance=" + startFootDistance
                    + " dispatched=" + dispatched + " ids=" + actionIds
                    + " active=" + active + " last=" + fact
                    + " goalState=" + AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID());
        }

        void position(BlockPos feet) {
            maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5);
        }

        int count(Item item) {
            int total = 0;
            var bag = maid.getAvailableBackpackInv();
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                if (bag.getStackInSlot(slot).is(item)) {
                    total += bag.getStackInSlot(slot).getCount();
                }
            }
            return total;
        }
    }
}
