package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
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
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentKnownLogGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void foregroundRememberedLog(GameTestHelper h) { new Trial(h, false, false).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void foregroundRememberedLogRemoved(GameTestHelper h) { new Trial(h, true, false).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void backgroundPlannedLog(GameTestHelper h) { new Trial(h, false, true).setup(); }

    private static final class Phone extends HuhuTalkChatCallback {
        String result;
        Phone(MaidAIChatManager manager, ServerPlayer owner, String stableId, boolean background) {
            super(manager, new ArrayList<>(), owner, stableId, false, null, background);
        }
        @Override public LLMCallback addToolResult(String value, String id) {
            result = value;
            return super.addToolResult(value, id);
        }
    }

    private static final class Trial {
        final GameTestHelper h;
        final boolean removed, background;
        BlockPos startFeet;
        long requestId = -1;
        int initialCount;
        int initialDamage;
        double startDistance;
        boolean segmentDispatched;
        String lastApproach = "";
        final BlockPos origin, target, ownerStand;
        EntityMaid maid;
        ServerPlayer owner;
        Phone phone;
        String goal;
        Trial(GameTestHelper h, boolean removed, boolean background) {
            this.h = h; this.removed = removed; this.background = background;
            int index = background ? 2 : removed ? 1 : 0;
            origin = new BlockPos(820_008 + index * 128, 230, 820_008);
            target = origin.east(4).above(); ownerStand = origin.offset(-1, 0, 3);
        }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -3; x <= 9; x++) for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(target, Blocks.OAK_LOG.defaultBlockState());
            owner = ProbeOwner.register(level);
            owner.setPos(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_AXE), false);
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            System.out.println("[KnownLog] fixture removed=" + removed + " background=" + background
                    + " origin=" + origin + " target=" + target + " spawned=" + maid.position()
                    + " ownerStand=" + ownerStand + " owner=" + owner.position()
                    + " reachDistance=" + Math.sqrt(maid.getEyePosition().distanceToSqr(target.getX() + .5, target.getY() + .5, target.getZ() + .5))
                    + " maxReach=" + AgentResourceAction.MAX_REACH
                    + " stands=" + AgentReachInteract.standCandidates(level, target, true, maid.getEyeHeight()));
            phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), background);
            phone.enableAgentGoal("帮我收集2个原木");
            h.runAfterDelay(10, this::start);
        }
        void start() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            h.assertTrue(!AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(server(), maid.getUUID())), "Expected non-iron goal");
            h.assertTrue(visible(), "Initial log must be visible");
            initialCount = count();
            initialDamage = axeDamage();
            h.assertTrue(initialDamage >= 0, "Initial backpack wooden axe missing");
            if (background) {
                h.assertTrue(!HuhuTalkChatCallback.isPhoneChatActive(maid), "Background phone session must be inactive");
                startFeet = maid.blockPosition();
                startDistance = distance();
                h.assertTrue(startDistance > AgentResourceAction.MAX_REACH, "Background target must require approach: " + startDistance);
                var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
                h.assertTrue(scan.resources().stream().anyMatch(e -> "log".equals(e.kind()) && target.equals(e.position())), "Production scan missing log: " + scan);
                System.out.println("[KnownLog] production scan=" + scan + " initialDistance=" + startDistance);
                AgentDecisionLoop.tickGoal(server(), maid.getUUID(), goal, (manager, id, complete, fail, callback) -> {
                    requestId = id;
                    complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"gather_log\",\"x\":" + target.getX()
                            + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ() + "}");
                });
                h.assertTrue(requestId >= 0, "Real planning request was not dispatched");
                h.assertTrue(remembered(), "Planning observation must remember the log");
                System.out.println("[KnownLog] planning memory contains log=" + target + " request=" + requestId);
                h.runAfterDelay(1, this::backgroundAccepted);
                return;
            }
            planning();
            var memory = AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID()));
            h.assertTrue(memory.matching("log").stream().anyMatch(e -> target.equals(e.position())), "Observation must remember log");
            for (int y = 0; y <= 1; y++) for (int z = -1; z <= 1; z++)
                h.getLevel().setBlockAndUpdate(origin.offset(2, y, z), Blocks.DIRT.defaultBlockState());
            h.assertTrue(!visible(), "Wall must hide target");
            var unknown = target.east(3);
            JsonObject first = null;
            for (var block : java.util.List.of(Blocks.OAK_LOG, Blocks.STONE)) {
                h.getLevel().setBlockAndUpdate(unknown, block.defaultBlockState());
                h.assertTrue(!AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), unknown), "Unknown target visible");
                var result = call(unknown);
                h.assertTrue(!result.get("ok").getAsBoolean() && "target_not_known".equals(result.get("reason").getAsString()), "Unknown target leaked " + result);
                if (first != null) h.assertTrue(first.equals(result), "Hidden block type changed receipt");
                first = result;
            }
            if (removed) h.getLevel().setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
            startFeet = maid.blockPosition();
            h.assertTrue(!visible(), "Submission must require a different stand");
            h.assertTrue(remembered(), "Hidden memory leaked removal");
            var receipt = call(target);
            h.assertTrue(receipt.get("ok").getAsBoolean(), "Known log rejected " + receipt);
            String id = receipt.get("action_id").getAsString();
            System.out.println("[KnownLog] accepted action=" + id + " removed=" + removed + " start=" + maid.position() + " visible=" + visible() + " inventory=" + count());
            h.runAfterDelay(1, () -> await(id, false, 200));
        }
        void backgroundAccepted() {
            var status = AgentDecisionLoop.statusFor(server(), maid.getUUID(), goal);
            h.assertTrue(status != null && "reach_interact_started".equals(status.reason()), "Planner did not accept: " + status);
            var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            var action = observed.getAsJsonObject("reach_interact_action");
            h.assertTrue(action != null, "Missing dispatched action " + observed);
            assertBound(action);
            String id = action.get("action_id").getAsString();
            h.assertTrue(!id.isBlank(), "Missing action ID");
            System.out.println("[KnownLog] request=" + requestId + " action=" + id + " target=" + target + " accepted=" + status + " observation=" + action + " start=" + startFeet);
            await(id, false, 200);
        }
        JsonObject call(BlockPos pos) {
            var tool = ToolRegister.getTool("huhutalk_agent_gather_log");
            h.assertTrue(tool instanceof AgentGatherLogTool, "Registered log tool missing");
            var log = (AgentGatherLogTool) tool;
            JsonObject args = new JsonObject(); args.addProperty("goal_id", goal);
            args.addProperty("x", pos.getX()); args.addProperty("y", pos.getY()); args.addProperty("z", pos.getZ());
            var parameters = log.codec().parse(JsonOps.INSTANCE, args).result().orElseThrow();
            phone.result = null;
            log.onCall("known-log-call", parameters, phone);
            h.assertTrue(phone.result != null, "Missing tool result");
            return JsonParser.parseString(phone.result).getAsJsonObject();
        }
        void await(String id, boolean seen, int remaining) {
            h.assertTrue(!maid.isNoAi() && owner.position().distanceToSqr(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5) < 0.000001, "Fixture control changed");
            boolean now = visible();
            var observation = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            var active = observation.get("reach_interact_action");
            if (active != null && active.isJsonObject() && id.equals(active.getAsJsonObject().get("action_id").getAsString())
                    && active.getAsJsonObject().get("segments_dispatched").getAsInt() > 0) segmentDispatched = true;
            String approach = maid.blockPosition() + " sight=" + now + " action=" + active;
            if (!approach.equals(lastApproach)) {
                System.out.println("[KnownLog] approach action=" + id + " feet=" + maid.blockPosition()
                        + " eye=" + maid.getEyePosition() + " eyeHeight=" + maid.getEyeHeight()
                        + " sight=" + now + " active=" + active);
                lastApproach = approach;
            }
            var fact = observation.get("last_resource_action");
            if (removed && !seen && !now) h.assertTrue(remembered(), "Hidden removal changed production memory");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id") && id.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                var result = fact.getAsJsonObject();
                assertBound(result);
                String detail = " feet=" + maid.blockPosition() + " position=" + maid.position() + " visible=" + now
                        + " previouslyVisible=" + seen + " terminal=" + result + " startFeet=" + startFeet
                        + " onGround=" + maid.onGround() + " stands="
                        + AgentReachInteract.standCandidates(h.getLevel(), target, true, maid.getEyeHeight());
                h.assertTrue(seen || now, "Terminal before sight " + detail);
                h.assertTrue(maid.onGround() && !maid.blockPosition().equals(target), "Invalid stand " + detail);
                if (background) {
                    double endDistance = distance();
                    h.assertTrue(segmentDispatched && endDistance < startDistance && endDistance <= AgentResourceAction.MAX_REACH && now,
                            "Background approach did not reach visible target: startDistance=" + startDistance + " endDistance=" + endDistance + " dispatched=" + segmentDispatched + detail);
                    System.out.println("[KnownLog] background distance start=" + startDistance + " end=" + endDistance + " segmentDispatched=" + segmentDispatched);
                } else h.assertTrue(!maid.blockPosition().equals(startFeet), "Foreground stand unchanged " + detail);
                if (removed) {
                    h.assertTrue("target_removed".equals(result.get("reason").getAsString()) && count() == initialCount && result.get("result").isJsonNull(), "Removal mismatch " + detail);
                    h.assertTrue(!remembered(), "Stale memory retained");
                } else {
                    int finalDamage = equippedAxeDamage();
                    var actionResult = result.getAsJsonObject("result");
                    h.assertTrue(actionResult != null && actionResult.has("tool") && actionResult.get("tool").isJsonObject(), "Missing tool receipt " + detail);
                    var tool = actionResult.getAsJsonObject("tool");
                    h.assertTrue("gathered".equals(result.get("reason").getAsString()) && count() == initialCount + 1
                            && finalDamage >= 0 && finalDamage > initialDamage && h.getLevel().getBlockState(target).isAir()
                            && tool.has("item") && "minecraft:wooden_axe".equals(tool.get("item").getAsString())
                            && tool.has("damage_before") && tool.get("damage_before").getAsInt() == initialDamage
                            && tool.has("damage_after") && tool.get("damage_after").getAsInt() == finalDamage,
                            "Gather mismatch damage=" + initialDamage + "->" + finalDamage + detail);
                }
                System.out.println("[KnownLog] request=" + requestId + " action=" + id + " terminal=" + result + " stand=" + maid.position() + " visible=" + now + " inventory=" + count() + " block=" + h.getLevel().getBlockState(target));
                h.succeed(); return;
            }
            h.assertTrue(remaining > 0, "No terminal " + fact + " position=" + maid.position());
            h.runAfterDelay(1, () -> await(id, seen || now, remaining - 1));
        }
        int count() { int n = 0; var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.OAK_LOG)) n += bag.getStackInSlot(i).getCount(); return n; }
        int axeDamage() { var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.WOODEN_AXE)) return bag.getStackInSlot(i).getDamageValue(); return -1; }
        int equippedAxeDamage() { var hand = maid.getMainHandItem(); return hand.is(Items.WOODEN_AXE) ? hand.getDamageValue() : axeDamage(); }
        double distance() { return Math.sqrt(maid.getEyePosition().distanceToSqr(target.getX() + .5, target.getY() + .5, target.getZ() + .5)); }
        boolean remembered() { return AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID())).matching("log").stream().anyMatch(e -> target.equals(e.position())); }
        void assertBound(JsonObject action) {
            var pos = action.getAsJsonObject("target");
            h.assertTrue(goal.equals(action.get("goal_id").getAsString()) && "gather_log".equals(action.get("interaction").getAsString())
                    && pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY() && pos.get("z").getAsInt() == target.getZ(), "Action binding mismatch " + action);
        }
        boolean visible() { return AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), target); }
        void planning() { AgentGoalService.captureForPlanning(server(), maid.getUUID(), goal).orElseThrow(); }
        net.minecraft.server.MinecraftServer server() { return h.getLevel().getServer(); }
    }
}
