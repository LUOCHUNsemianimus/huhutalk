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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentReturnToOwnerGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void returnToOwner(GameTestHelper h) { new Trial(h).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void backgroundReturnToOwner(GameTestHelper h) { new Trial(h, 1).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void backgroundReturnBusy(GameTestHelper h) { new Trial(h, 2).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void backgroundReturnOwnerChanged(GameTestHelper h) { new Trial(h, 3).setup(); }
    private static final class Phone extends HuhuTalkChatCallback {
        String result;
        Phone(MaidAIChatManager manager, ServerPlayer owner, String id, boolean background) { super(manager, new ArrayList<>(), owner, id, false, null, background); }
        @Override public LLMCallback addToolResult(String value, String id) { result = value; return super.addToolResult(value, id); }
    }
    private static final class Trial {
        final GameTestHelper h; final int mode; final BlockPos origin;
        final BlockPos ownerStand;
        EntityMaid maid; ServerPlayer owner; Phone phone; String goal; double start; long requestId = -1;
        java.util.function.Consumer<String> pending;
        Trial(GameTestHelper h) { this(h, 0); }
        Trial(GameTestHelper h, int mode) { this.h = h; this.mode = mode;
            origin = new BlockPos(823000 + mode * 128, 230, 823000); ownerStand = origin.east(8); }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx-1; x <= cx+1; x++) for (int z = cz-1; z <= cz+1; z++) { level.setChunkForced(x,z,true); level.getChunk(x,z); }
            for (int x = -4; x <= 12; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x,-1,z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x,y,z), Blocks.AIR.defaultBlockState());
            }
            owner = ProbeOwner.register(level); owner.setPos(ownerStand.getX()+.5, ownerStand.getY(), ownerStand.getZ()+.5);
            maid = new EntityMaid(level); maid.setPos(origin.getX()+.5, origin.getY(), origin.getZ()+.5);
            maid.setTame(true,true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false); maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack()); maid.getMaidBauble().setStackInSlot(0,new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid), "Maid spawn failed");
            phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), mode != 0);
            phone.enableAgentGoal("帮我收集木头"); h.runAfterDelay(10,this::start);
        }
        void start() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun); goal = begun.get("goal_id").getAsString();
            start = maid.position().distanceTo(owner.position()); h.assertTrue(start > 3, "Start too near");
            if (mode != 0) {
                h.assertTrue(!HuhuTalkChatCallback.isPhoneChatActive(maid), "Background session active");
                AgentDecisionLoop.tickGoal(h.getLevel().getServer(), maid.getUUID(), goal, (manager, id, complete, fail, callback) -> {
                    requestId = id; pending = complete;
                });
                var planning = AgentDecisionLoop.statusFor(h.getLevel().getServer(), maid.getUUID(), goal);
                h.assertTrue(requestId >= 0 && pending != null && planning != null && planning.inFlight(), "Planning request missing " + planning);
                System.out.println("[BackgroundReturn] request=" + requestId + " goal=" + goal + " planning=" + planning);
                if (mode == 2) {
                    var receipt = JsonParser.parseString(AgentGoalService.returnToOwner(phone, goal)).getAsJsonObject();
                    h.assertTrue(receipt.get("ok").getAsBoolean(), "Foreground action rejected " + receipt);
                    String id = receipt.get("action_id").getAsString();
                    var path = maid.getNavigation().getPath();
                    var before = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("action");
                    h.assertTrue(path != null && before != null && id.equals(before.get("action_id").getAsString()), "Foreground path missing " + before);
                    pending.accept("{\"action\":\"return_to_owner\"}");
                    h.runAfterDelay(1, () -> {
                        var action = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("action");
                        var status = AgentDecisionLoop.statusFor(h.getLevel().getServer(), maid.getUUID(), goal);
                        h.assertTrue(status != null && !status.inFlight() && "deferred_busy".equals(status.reason()), "Busy planning state " + status);
                        h.assertTrue(action != null && id.equals(action.get("action_id").getAsString()) && maid.getNavigation().getPath() == path, "Busy action or path overwritten " + action);
                        System.out.println("[BackgroundReturn] request=" + requestId + " goal=" + goal + " action=" + action + " planning=" + status + " pathIdentity=" + System.identityHashCode(path)); h.succeed();
                    }); return;
                }
                if (mode == 3) {
                    ServerPlayer other = ProbeOwner.register(h.getLevel());
                    other.setPos(ownerStand.getX()+.5, ownerStand.getY(), ownerStand.getZ()+2.5);
                    var path = maid.getNavigation().getPath();
                    var before = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                    h.assertTrue(before.get("action").isJsonNull(), "Unexpected prior action " + before);
                    maid.setOwnerUUID(other.getUUID());
                    pending.accept("{\"action\":\"return_to_owner\"}");
                    var status = AgentDecisionLoop.statusFor(h.getLevel().getServer(), maid.getUUID(), goal);
                    var after = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                    h.assertTrue(status != null && !status.inFlight() && "goal_invalidated".equals(status.reason()), "Owner change planning state " + status);
                    h.assertTrue(AgentGoalService.backgroundContext(h.getLevel().getServer(), maid.getUUID(), goal).isEmpty()
                            && maid.getNavigation().getPath() == path && (path == null || maid.getNavigation().isDone()), "Old authorization wrote navigation");
                    h.assertTrue(!after.has("goal") || !"completed".equals(after.getAsJsonObject("goal").get("status").getAsString()), "Goal incorrectly completed " + after);
                    System.out.println("[BackgroundReturn] request=" + requestId + " goal=" + goal + " planning=" + status + " before=" + before + " after=" + after + " pathIdentity=" + System.identityHashCode(path)); h.succeed(); return;
                }
                pending.accept("{\"action\":\"return_to_owner\"}");
                h.runAfterDelay(1, () -> {
                    var status = AgentDecisionLoop.statusFor(h.getLevel().getServer(), maid.getUUID(), goal);
                    h.assertTrue(status != null && "navigation_accepted".equals(status.reason()), "Background rejected " + status);
                    var action = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("action");
                    h.assertTrue(action != null && goal.equals(action.get("goal_id").getAsString()), "Missing navigation action " + action);
                    System.out.println("[BackgroundReturn] request=" + requestId + " goal=" + goal + " receipt=" + action + " planning=" + status);
                    await(action.get("action_id").getAsString(), 220);
                }); return;
            }
            var tool = ToolRegister.getTool("huhutalk_agent_return_to_owner");
            h.assertTrue(tool instanceof AgentReturnToOwnerTool, "Tool missing");
            var returnTool = (AgentReturnToOwnerTool) tool;
            var args = new JsonObject(); args.addProperty("goal_id",goal);
            var params = returnTool.codec().parse(JsonOps.INSTANCE,args).result().orElseThrow();
            returnTool.onCall("return",params,phone);
            var receipt = JsonParser.parseString(phone.result).getAsJsonObject();
            h.assertTrue(receipt.get("ok").getAsBoolean(), "Return rejected " + receipt);
            await(receipt.get("action_id").getAsString(),220);
        }
        void await(String id, int remaining) {
            h.assertTrue(!maid.isNoAi() && owner.position().distanceToSqr(ownerStand.getX()+.5,ownerStand.getY(),ownerStand.getZ()+.5) < .000001, "Fixture changed");
            var observation = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            var action = observation.getAsJsonObject("action");
            h.assertTrue(action != null && id.equals(action.get("action_id").getAsString()), "Action changed " + observation);
            if ("arrived".equals(action.get("status").getAsString())) {
                double distance = maid.position().distanceTo(owner.position());
                h.assertTrue(distance < start && distance <= 3 && goal.equals(observation.getAsJsonObject("goal").get("id").getAsString())
                        && (mode == 0 || "active".equals(observation.getAsJsonObject("goal").get("status").getAsString())), "Arrival invalid " + observation);
                System.out.println("[BackgroundReturn] request=" + requestId + " goal=" + goal + " action=" + action + " start=" + start + " end=" + distance + " goalStatus=" + observation.getAsJsonObject("goal").get("status"));
                h.succeed(); return;
            }
            h.assertTrue(remaining > 0 && "running".equals(action.get("status").getAsString()), "Return failed " + observation);
            h.runAfterDelay(1,() -> await(id,remaining-1));
        }
    }
}
