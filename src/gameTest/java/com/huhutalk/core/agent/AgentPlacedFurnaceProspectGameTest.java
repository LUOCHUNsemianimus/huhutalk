package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentPlacedFurnaceProspectGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 1800)
    public static void placedFurnaceSurvivesSearchAndProspect(GameTestHelper h) {
        new Trial(h).setup();
    }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(866_000, 63, 866_000);
        BlockPos furnace;
        EntityMaid maid;
        ServerPlayer owner;
        AgentKnownFurnaceGameTest.Phone phone;
        String goal;
        int requests;
        long requestId = -1;
        BlockPos dug, beforeStand;
        int beforeBudget, furthest;

        Trial(GameTestHelper h) { this.h = h; }

        void setup() {
            var level = h.getLevel();
            for (int x = -2; x <= 8; x++) for (int z = -1; z <= 1; z++) {
                int cx = (origin.getX() >> 4) + x, cz = (origin.getZ() >> 4) + z;
                level.setChunkForced(cx, cz, true);
                level.getChunk(cx, cz);
            }
            for (int x = -12; x <= 124; x++) for (int z = -5; z <= 5; z++)
                for (int y = -3; y <= 2; y++)
                    level.setBlock(origin.offset(x, y, z), (y < 0 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
            owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - 2.5, origin.getY(), origin.getZ() + .5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY() + .03, origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false); maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_PICKAXE));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.FURNACE), false);
            maid.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.OAK_PLANKS, 8), false);
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            phone = new AgentKnownFurnaceGameTest.Phone(maid.getAiChatManager(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid), true);
            h.testInfo.addListener(new net.minecraft.gametest.framework.GameTestListener() {
                void cleanup() {
                    if (goal != null) AgentGoalService.cancel(phone, goal);
                    releasePhone(phone);
                    maid.discard();
                    unregisterOwner(owner);
                    for (int x = -2; x <= 8; x++) for (int z = -1; z <= 1; z++)
                        level.setChunkForced((origin.getX() >> 4) + x, (origin.getZ() >> 4) + z, false);
                }
                public void testStructureLoaded(net.minecraft.gametest.framework.GameTestInfo test) {}
                public void testPassed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testFailed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testAddedForRerun(net.minecraft.gametest.framework.GameTestInfo oldTest, net.minecraft.gametest.framework.GameTestInfo newTest, net.minecraft.gametest.framework.GameTestRunner runner) {}
            });
            phone.enableAgentGoal("帮我收集1个铁锭");
            h.runAfterDelay(1, () -> ready(80));
        }

        void ready(int left) {
            if (h.getLevel().getEntity(maid.getUUID()) != maid || !maid.onGround()) {
                h.assertTrue(left > 0, "Maid not registered and grounded: " + maid.position());
                h.runAfterDelay(1, () -> ready(left - 1));
                return;
            }
            var server = h.getLevel().getServer();
            var begin = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begin.get("ok").getAsBoolean(), "Goal failed " + begin);
            goal = begin.get("goal_id").getAsString();
            var level = h.getLevel();
            var eye = maid.getEyePosition();
            var candidates = AgentCraftAction.scanPlaceCandidates(level, maid, new java.util.TreeSet<>());
            for (BlockPos candidate : candidates.candidates()) {
                boolean support = level.getBlockState(candidate.below()).isFaceSturdy(level, candidate.below(), net.minecraft.core.Direction.UP);
                boolean visible = AgentOreObservation.isVisibleTarget(level, eye, candidate.below());
                boolean clear = !maid.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(candidate));
                System.out.println("[PlacedFurnace] eye=" + eye + " candidate=" + candidate
                        + " support=" + support + " supportVisible=" + visible + " bodyClear=" + clear);
                if (furnace == null && support && visible && clear && level.getBlockState(candidate).isAir()) furnace = candidate;
            }
            h.assertTrue(furnace != null, "No supported visible nonintersecting production placement candidate: eye="
                    + eye + " candidates=" + candidates);
            var placed = AgentGoalService.placeForGoal(server, maid.getUUID(), goal,
                    "minecraft:furnace", furnace.getX(), furnace.getY(), furnace.getZ());
            h.assertTrue(placed.ok(), "Real placement rejected " + placed.reason());
            var receipt = JsonParser.parseString(placed.json()).getAsJsonObject();
            h.assertTrue("placed".equals(receipt.get("status").getAsString())
                    && goal.equals(receipt.get("goal_id").getAsString())
                    && "minecraft:furnace".equals(receipt.get("block").getAsString())
                    && h.getLevel().getBlockState(furnace).is(Blocks.FURNACE)
                    && maid.getAvailableBackpackInv().getStackInSlot(0).isEmpty(), "Placement mismatch " + receipt);
            var memory = AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server, maid.getUUID()));
            h.assertTrue(goal.equals(memory.goalId()) && memory.resources().stream().anyMatch(resource ->
                    "minecraft:furnace".equals(resource.id()) && furnace.equals(resource.position())),
                    "Placement receipt did not record furnace: " + memory);
            h.assertTrue(!AgentDecisionLoop.bindGameTestTransport(server, maid.getUUID(), goal + "-old", this::plan),
                    "An unrelated goal accepted the transport");
            h.assertTrue(AgentDecisionLoop.bindGameTestTransport(server, maid.getUUID(), goal, this::plan),
                    "Could not bind goal transport");
            System.out.println("[PlacedFurnace] goal=" + goal + " furnace=" + furnace + " placement=" + receipt);
            h.assertTrue(AgentGoalService.maybeStartFirstIngotCave(server, maid.getUUID(), goal), "Could not start real surface search");
            releasePhone(phone);
            sample(0, 1600);
        }

        void sample(int furthest, int left) {
            var server = h.getLevel().getServer();
            var current = AgentGoalService.goalFor(server, maid.getUUID());
            h.assertTrue(left > 0 && current != null && goal.equals(current.id()) && !current.status().terminal(),
                    "Search did not retain goal: " + current + " pos=" + maid.position());
            int extent = Math.max(furthest, Math.abs(maid.blockPosition().getX() - origin.getX()));
            this.furthest = extent;
            if (dug != null) {
                verify(120);
                return;
            }
            h.runAfterDelay(1, () -> sample(extent, left - 1));
        }

        void plan(com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager manager,
                  long id, java.util.function.Consumer<String> complete, java.util.function.Consumer<String> fail,
                  com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback callback) {
            h.runAfterDelay(1, () -> planScheduled(id, complete, callback));
        }

        void planScheduled(long id, java.util.function.Consumer<String> complete,
                           com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback callback) {
            var server = h.getLevel().getServer();
            var current = AgentGoalService.goalFor(server, maid.getUUID());
            requests++; requestId = id;
            h.assertTrue(requests == 1 && current != null && goal.equals(current.id())
                    && current.caveRoute() == null && current.prospectStair().surfaceSearchFinished()
                    && Math.max(furthest, Math.abs(maid.blockPosition().getX() - origin.getX())) >= 40 && maid.onGround(),
                    "First request must be the real search handoff: " + current + " pos=" + maid.position());
            beforeStand = maid.blockPosition();
            double distance = Math.sqrt(maid.getEyePosition().distanceToSqr(furnace.getCenter()));
            var scan = AgentOreObservation.scanResources(h.getLevel(), beforeStand, maid.getEyePosition());
            h.assertTrue(distance > 32 && distance > AgentResourceAction.MAX_REACH
                    && h.getLevel().getBlockState(furnace).is(Blocks.FURNACE)
                    && scan.resources().stream().noneMatch(r -> furnace.equals(r.position())),
                    "Original furnace must exist beyond scanning and reach: distance=" + distance + " scan=" + scan);
            String prompt = callback.getMessages().stream().filter(message -> "USER".equals(message.role().name()))
                    .reduce((first, second) -> second).orElseThrow().message();
            String prefix = "Latest bounded observation JSON:\n";
            String suffix = "\nPrevious server step/reason:";
            int from = prompt.indexOf(prefix), to = prompt.indexOf(suffix, from + prefix.length());
            h.assertTrue(from >= 0 && to > from, "Missing actual planning observation");
            JsonObject observation = JsonParser.parseString(prompt.substring(from + prefix.length(), to)).getAsJsonObject();
            assertKnown(observation);
            var prereq = observation.getAsJsonObject("first_ingot_prerequisites");
            var station = prereq.getAsJsonObject("workstations");
            h.assertTrue(station.get("known_furnace").getAsBoolean()
                    && station.getAsJsonObject("furnace").get("observed_placed_blocks").getAsInt() == 0
                    && prereq.getAsJsonObject("furnace_states").get("empty_in_reach").getAsInt() == 0
                    && prereq.getAsJsonObject("checklist").get("furnace").getAsInt() == 1,
                    "Remote furnace prerequisite mismatch " + prereq);
            for (var e : prereq.getAsJsonArray("steps")) {
                var step = e.getAsJsonObject();
                String action = step.get("action").getAsString();
                String item = step.get("item").getAsString();
                h.assertTrue(!("minecraft:furnace".equals(item) && ("craft".equals(action) || "place".equals(action)))
                        && !("gather".equals(action) && "minecraft:cobblestone".equals(item)), "Unexpected furnace rebuilding step " + step);
            }
            var options = observation.getAsJsonObject("action_options");
            if (options.has("options")) for (var element : options.getAsJsonArray("options")) {
                var option = element.getAsJsonObject();
                String action = option.get("action").getAsString();
                String item = option.has("item") ? option.get("item").getAsString() : "";
                String recipe = option.has("recipe") ? option.get("recipe").getAsString() : "";
                h.assertTrue(!("place".equals(action) && "minecraft:furnace".equals(item))
                        && !("craft".equals(action) && "minecraft:furnace".equals(recipe))
                        && !("gather".equals(action) && "stone".equals(option.has("resource") ? option.get("resource").getAsString() : ""))
                        && !("reach_interact".equals(action) && option.has("interaction")
                        && "gather_stone".equals(option.get("interaction").getAsString())),
                        "Unexpected rebuilding option " + option);
            }
            var candidates = observation.getAsJsonObject("prospect_candidates");
            h.assertTrue("available".equals(candidates.get("status").getAsString()), "No legal prospect " + candidates);
            var candidate = candidates.getAsJsonArray("candidates").get(0).getAsJsonObject();
            dug = new BlockPos(candidate.get("x").getAsInt(), candidate.get("y").getAsInt(), candidate.get("z").getAsInt());
            h.assertTrue(!h.getLevel().getBlockState(dug).isAir(), "Candidate already empty");
            beforeBudget = current.prospectStair().used();
            System.out.println("[PlacedFurnace] furnace=" + furnace + " remote=" + maid.position() + " distance=" + distance
                    + " observation=" + observation + " candidate=" + candidate);
            complete.accept("{\"action\":\"prospect\",\"x\":" + dug.getX() + ",\"y\":" + dug.getY() + ",\"z\":" + dug.getZ() + "}");
        }

        void verify(int left) {
            var server = h.getLevel().getServer();
            var current = AgentGoalService.goalFor(server, maid.getUUID());
            var observation = snapshot();
            if (!h.getLevel().getBlockState(dug).isAir()) {
                h.assertTrue(left > 0, "Prospect did not execute: " + AgentDecisionLoop.statusFor(server, maid.getUUID(), goal) + " observation=" + observation);
                h.runAfterDelay(1, () -> verify(left - 1));
                return;
            }
            h.assertTrue(requests == 1 && current != null && goal.equals(current.id()) && current.prospectStair().used() > beforeBudget
                    && current.prospectStair().used() <= AgentProspectAction.MAX_TOTAL_BLOCKS
                    && maid.position().distanceToSqr(furnace.getCenter()) > 32 * 32
                    && h.getLevel().getBlockState(furnace).is(Blocks.FURNACE), "Real dig accounting failed " + observation);
            var receipt = observation.getAsJsonObject("last_resource_action");
            h.assertTrue(receipt != null && receipt.get("ok").getAsBoolean()
                    && "prospected".equals(receipt.get("status").getAsString())
                    && goal.equals(receipt.get("goal_id").getAsString())
                    && receipt.get("blocks_used").getAsInt() == current.prospectStair().used() - beforeBudget,
                    "Missing prospect receipt " + observation);
            assertKnown(observation);
            System.out.println("[PlacedFurnace] request=" + requestId + " requests=" + requests + " start=" + beforeStand
                    + " actual=" + maid.position() + " dug=" + dug + " budget=" + beforeBudget + "->"
                    + current.prospectStair().used() + " receipt=" + receipt);
            h.succeed();
        }

        JsonObject snapshot() {
            return JsonParser.parseString(AgentGoalService.captureForPlanning(h.getLevel().getServer(), maid.getUUID(), goal)
                    .orElseThrow().observationJson()).getAsJsonObject();
        }

        void assertKnown(JsonObject observation) {
            boolean found = false;
            for (var element : observation.getAsJsonObject("resource_memory").getAsJsonArray("resources")) {
                var resource = element.getAsJsonObject();
                var pos = resource.getAsJsonObject("position");
                if ("minecraft:furnace".equals(resource.get("id").getAsString())
                        && pos.get("x").getAsInt() == furnace.getX() && pos.get("y").getAsInt() == furnace.getY()
                        && pos.get("z").getAsInt() == furnace.getZ()) found = true;
            }
            h.assertTrue(found, "Missing real placed furnace memory " + observation);
        }
    }

    private static void releasePhone(HuhuTalkChatCallback callback) {
        try {
            var method = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
            method.setAccessible(true);
            method.invoke(callback);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    @SuppressWarnings("unchecked")
    private static void unregisterOwner(ServerPlayer owner) {
        try {
            var field = net.minecraft.server.players.PlayerList.class.getDeclaredField("playersByUUID");
            field.setAccessible(true);
            ((java.util.Map<java.util.UUID, ServerPlayer>) field.get(owner.getServer().getPlayerList())).remove(owner.getUUID(), owner);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
