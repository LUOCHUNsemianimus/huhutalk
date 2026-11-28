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
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentKnownResourceGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void foregroundKnownIron(GameTestHelper h) { new Trial(h, false, false, 822_008).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void backgroundKnownCraftingTable(GameTestHelper h) { new Trial(h, true, true, 822_136).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void backgroundKnownIron(GameTestHelper h) { new Trial(h, false, true, 822_264).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void foregroundKnownCraftingTable(GameTestHelper h) { new Trial(h, true, false, 822_392).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void materialsCraftThenGatherStone(GameTestHelper h) { new Trial(h, true, false, 822_520, false).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void missingMaterialsLeaveStoneAndEquipment(GameTestHelper h) { new Trial(h, true, false, 822_648, true).setup(); }

    private static final class Phone extends HuhuTalkChatCallback {
        String result;
        Phone(MaidAIChatManager manager, ServerPlayer owner, String id, boolean background) {
            super(manager, new ArrayList<>(), owner, id, false, null, background);
        }
        @Override public LLMCallback addToolResult(String value, String id) {
            result = value; return super.addToolResult(value, id);
        }
    }
    private static final class Trial {
        final GameTestHelper h;
        final boolean craft, background;
        final Boolean missingMaterials;
        final BlockPos origin, target, ownerStand;
        EntityMaid maid; ServerPlayer owner; Phone phone; String goal;
        long requestId = -1; double startDistance; boolean dispatched;
        net.minecraft.world.phys.Vec3 previous; int stable;
        Trial(GameTestHelper h, boolean craft, boolean background, int x) {
            this(h, craft, background, x, null);
        }
        Trial(GameTestHelper h, boolean craft, boolean background, int x, Boolean missingMaterials) {
            this.h = h; this.craft = craft; this.background = background; this.missingMaterials = missingMaterials;
            origin = new BlockPos(x, 230, 822_008);
            target = missingMaterials != null ? origin.east(2) : (background ? origin.east(4) : origin.east(4).above());
            ownerStand = background ? origin.west(2) : origin.offset(-1, 0, 3);
        }
        void setup() {
            var level = h.getLevel();
            var cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> phone, () -> goal);
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                cleanup.forceChunk(x, z); level.getChunk(x, z);
            }
            for (int x = -4; x <= 9; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(target, (craft ? Blocks.CRAFTING_TABLE : Blocks.IRON_ORE).defaultBlockState());
            if (missingMaterials != null) level.setBlockAndUpdate(origin.south(2).above(), Blocks.STONE.defaultBlockState());
            owner = ProbeOwner.register(level); owner.setPos(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5);
            maid = new EntityMaid(level); maid.setPos(origin.getX() + (background ? .1 : .5), origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            var bag = maid.getAvailableBackpackInv();
            if (craft) { bag.insertItem(0, new ItemStack(Items.COBBLESTONE, Boolean.TRUE.equals(missingMaterials) ? 2 : 3), false); bag.insertItem(1, new ItemStack(Items.STICK, 2), false); }
            else {
                ItemStack worn = new ItemStack(Items.STONE_PICKAXE);
                worn.setDamageValue(worn.getMaxDamage() - 1);
                bag.insertItem(0, worn, false);
                bag.insertItem(1, new ItemStack(Items.STONE_PICKAXE), false);
            }
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), background);
            phone.enableAgentGoal(missingMaterials != null ? "帮我收集圆石" : (craft ? "帮我制作石镐" : "帮我收集粗铁"));
            h.runAfterDelay(background ? 1 : 10, background ? () -> awaitStable(80) : this::start);
        }
        void awaitStable(int left) {
            var now = maid.position();
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            boolean visible = AgentOreObservation.isVisibleTarget(h.getLevel(), maid.getEyePosition(), target);
            String context = "registered=" + registered + " grounded=" + maid.onGround() + " maid=" + now
                    + " feet=" + maid.blockPosition() + " origin=" + origin + " target=" + target
                    + " relative=" + target.subtract(maid.blockPosition()) + " eyeDistance=" + distance()
                    + " visible=" + visible + " navigationDone=" + maid.getNavigation().isDone() + " velocity=" + maid.getDeltaMovement();
            System.out.println("[KnownResource] background readiness left=" + left + " " + context);
            h.assertTrue(!maid.isNoAi() && maid.blockPosition().equals(origin), "Invalid background fixture " + context);
            boolean ready = registered && maid.onGround() && !maid.isInWater() && !maid.isInLava()
                    && maid.getNavigation().isDone() && maid.getDeltaMovement().horizontalDistanceSqr() <= 0.0001
                    && AgentScoutObservation.isUsableStand(h.getLevel(), maid.blockPosition());
            stable = ready && previous != null && now.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = now;
            if (stable < 2) {
                h.assertTrue(left > 0, "Background start did not settle: " + context);
                h.runAfterDelay(1, () -> awaitStable(left - 1));
                return;
            }
            BlockPos stand = origin.offset(3, 0, 0);
            var candidates = AgentReachInteract.standCandidates(h.getLevel(), target, !craft, 1.62D);
            var route = AgentNavigation.createPath(maid, h.getLevel(), stand, true);
            System.out.println("[KnownResource] background fixture " + context + " stand=" + stand
                    + " candidates=" + candidates + " routeOk=" + route.ok() + " routeReason=" + route.failureReason());
            h.assertTrue(visible, "Background target not visible " + context);
            h.assertTrue(distance() > AgentResourceAction.MAX_REACH + 0.25, "Background target requires approach with margin " + context);
            h.assertTrue(candidates.contains(stand), "Expected supported background stand " + stand + " candidates=" + candidates);
            h.assertTrue(route.ok(), "Expected reachable background stand " + stand + " reason=" + route.failureReason());
            start();
        }
        void start() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            if (craft) {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                var table = observed.getAsJsonObject("first_ingot_prerequisites").getAsJsonObject("workstations")
                        .getAsJsonObject("remembered_crafting_table");
                var position = table.getAsJsonObject("position");
                h.assertTrue(table.get("known").getAsBoolean() && table.get("is_table").getAsBoolean()
                        && position.get("x").getAsInt() == target.getX() && position.get("y").getAsInt() == target.getY()
                        && position.get("z").getAsInt() == target.getZ(), "same observation table memory " + table);
            }
            if (missingMaterials != null) { directPreparation(); return; }
            var reserve = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("pickaxe_reserve");
            if (!craft) h.assertTrue(reserve.getAsJsonArray("backpack").size() == 2
                    && reserve.getAsJsonArray("backpack").get(1).getAsJsonObject().get("iron_ore").getAsBoolean(),
                    "Existing reserve must be observable: " + reserve);
            startDistance = distance();
            h.assertTrue(startDistance > AgentResourceAction.MAX_REACH, "Target must require approach " + startDistance);
            var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
            h.assertTrue(craft ? scan.resources().stream().anyMatch(e -> target.equals(e.position()) && "minecraft:crafting_table".equals(e.id()))
                    : scan.ores().stream().anyMatch(e -> target.equals(e.position())), "Bounded production scan missing target " + scan);
            if (background) {
                h.assertTrue(!HuhuTalkChatCallback.isPhoneChatActive(maid), "Background session active");
                if (!craft) {
                    h.assertTrue(!AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID())), "Expected ordinary non-first-iron goal");
                    var planning = JsonParser.parseString(AgentGoalService.captureForPlanning(h.getLevel().getServer(), maid.getUUID(), goal)
                            .orElseThrow().observationJson()).getAsJsonObject();
                    var menu = planning.getAsJsonObject("action_options");
                    if (menu.has("options")) for (var entry : menu.getAsJsonArray("options")) {
                        var option = entry.getAsJsonObject();
                        h.assertTrue(!(option.has("interaction") && "mine".equals(option.get("interaction").getAsString())
                                && option.has("x") && option.has("y") && option.has("z")
                                && option.get("x").getAsInt() == target.getX() && option.get("y").getAsInt() == target.getY()
                                && option.get("z").getAsInt() == target.getZ()), "Target unexpectedly recommended " + menu);
                    }
                    h.assertTrue(AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID()))
                            .matching("iron").stream().anyMatch(e -> target.equals(e.position())), "Planning observation did not remember iron");
                    System.out.println("[KnownResource] non-first-iron planning options=" + menu + " scan=" + scan);
                }
                AgentDecisionLoop.tickGoal(h.getLevel().getServer(), maid.getUUID(), goal, (manager, id, complete, fail, callback) -> {
                    requestId = id;
                    complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"" + (craft ? "craft" : "mine") + "\",\"x\":" + target.getX()
                            + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ()
                            + (craft ? ",\"recipe\":\"minecraft:stone_pickaxe\"}" : "}"));
                });
                h.assertTrue(requestId >= 0, "Planning request missing");
                h.runAfterDelay(1, this::backgroundAccepted);
            } else {
                var captured = AgentGoalService.captureForPlanning(h.getLevel().getServer(), maid.getUUID(), goal);
                if (!craft) {
                    var currentGoal = AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID());
                    String context = " goal=" + goal + " maid=" + maid.getUUID() + " maidPos=" + maid.position()
                            + " owner=" + owner.getUUID() + " ownerPos=" + owner.position()
                            + " ownerAlive=" + owner.isAlive() + " phoneActive=" + HuhuTalkChatCallback.isPhoneChatActive(maid)
                            + " currentGoal=" + currentGoal + " target=" + target + " scan=" + scan;
                    h.assertTrue(captured.isPresent(), "[KnownResource] foreground-iron captureForPlanning EMPTY" + context);
                    var snapshot = captured.orElseThrow();
                    var memory = AgentGoalService.resourceMemoryFor(maid, currentGoal);
                    h.assertTrue(memory.matching("iron").stream().anyMatch(e -> target.equals(e.position())),
                            "[KnownResource] foreground-iron captureForPlanning missing observed iron" + context
                                    + " snapshot=" + snapshot.observationJson() + " memory=" + memory);
                    System.out.println("[KnownResource] foreground-iron captureForPlanning OK" + context
                            + " snapshotGoal=" + snapshot.goalId() + " snapshotMaid=" + snapshot.maidId() + " memory=" + memory);
                } else captured.orElseThrow();
                var tool = ToolRegister.getTool("huhutalk_agent_reach_interact");
                h.assertTrue(tool instanceof AgentReachInteractTool, "Registered reach tool missing");
                var reach = (AgentReachInteractTool) tool;
                var args = new JsonObject(); args.addProperty("goal_id", goal); args.addProperty("interaction", craft ? "craft" : "mine");
                if (craft) args.addProperty("recipe", "minecraft:stone_pickaxe");
                args.addProperty("x", target.getX()); args.addProperty("y", target.getY()); args.addProperty("z", target.getZ());
                var parsed = reach.codec().parse(JsonOps.INSTANCE, args);
                if (!craft) {
                    h.assertTrue(parsed.result().isPresent(), "[KnownResource] foreground-iron codec FAILED goal=" + goal
                            + " maid=" + maid.getUUID() + " maidPos=" + maid.position() + " target=" + target
                            + " args=" + args + " error=" + parsed.error());
                    System.out.println("[KnownResource] foreground-iron codec OK goal=" + goal + " maid=" + maid.getUUID()
                            + " maidPos=" + maid.position() + " target=" + target + " args=" + args);
                }
                var params = parsed.result().orElseThrow();
                reach.onCall("known-resource", params, phone);
                var receipt = JsonParser.parseString(phone.result).getAsJsonObject();
                h.assertTrue(receipt.get("ok").getAsBoolean(), "Interaction rejected " + receipt);
                bound(receipt);
                System.out.println("[KnownResource] foreground goal=" + goal + " started=" + receipt + " start=" + startDistance);
                await(receipt.get("action_id").getAsString(), 220);
            }
        }
        void directPreparation() {
            var server = h.getLevel().getServer();
            var reserve = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("pickaxe_reserve");
            h.assertTrue(reserve.get("table_available").getAsBoolean()
                    && reserve.getAsJsonObject("recipe_materials").get("stone_pickaxe").getAsBoolean() == !missingMaterials
                    && reserve.getAsJsonArray("backpack").isEmpty(), "Preparation observation " + reserve);
            var crafted = AgentGoalService.craftForGoal(server, maid.getUUID(), goal, "minecraft:stone_pickaxe");
            BlockPos stone = origin.south(2).above();
            if (missingMaterials) {
                h.assertTrue(!crafted.ok() && count(Items.COBBLESTONE) == 2 && count(Items.STICK) == 2
                        && maid.getMainHandItem().isEmpty() && h.getLevel().getBlockState(stone).is(Blocks.STONE),
                        "Missing ingredients must fail without mutation: " + crafted.reason());
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                h.assertTrue(observed.getAsJsonObject("last_resource_action") != null, "Failure must be observable: " + observed);
            } else {
                h.assertTrue(crafted.ok() && count(Items.COBBLESTONE) == 0 && count(Items.STICK) == 0
                        && count(Items.STONE_PICKAXE) == 1, "Real crafting failed: " + crafted.reason());
                var gathered = AgentGoalService.gatherForGoal(server, maid.getUUID(), goal, stone.getX(), stone.getY(), stone.getZ());
                h.assertTrue(gathered.ok() && h.getLevel().getBlockState(stone).isAir()
                        && maid.getMainHandItem().is(Items.STONE_PICKAXE) && maid.getMainHandItem().getDamageValue() > 0,
                        "Crafted pick must be equipped and used on stone: " + gathered.reason());
            }
            h.succeed();
        }
        void backgroundAccepted() {
            var status = AgentDecisionLoop.statusFor(h.getLevel().getServer(), maid.getUUID(), goal);
            h.assertTrue(status != null && "reach_interact_started".equals(status.reason()), "Planner rejected " + status);
            var action = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject().getAsJsonObject("reach_interact_action");
            h.assertTrue(action != null, "Missing reach action"); bound(action);
            System.out.println("[KnownResource] request=" + requestId + " goal=" + goal + " decision=" + status + " started=" + action + " start=" + startDistance + " position=" + maid.position() + " target=" + target);
            await(action.get("action_id").getAsString(), 220);
        }
        void await(String id, int remaining) {
            h.assertTrue(!maid.isNoAi() && owner.position().distanceToSqr(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5) < .000001, "Fixture control changed");
            var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            var active = observed.get("reach_interact_action");
            if (active != null && active.isJsonObject() && id.equals(active.getAsJsonObject().get("action_id").getAsString())
                    && active.getAsJsonObject().get("segments_dispatched").getAsInt() > 0) dispatched = true;
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id") && id.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                var result = fact.getAsJsonObject(); bound(result);
                h.assertTrue(dispatched && distance() < startDistance && distance() <= AgentResourceAction.MAX_REACH, "Approach missing " + result);
                if (craft) h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.CRAFTING_TABLE) && "crafted".equals(result.get("reason").getAsString()) && count(Items.COBBLESTONE) == 0
                        && count(Items.STICK) == 0 && count(Items.STONE_PICKAXE) == 1, "Craft outcome " + result);
                else h.assertTrue("mined".equals(result.get("reason").getAsString()) && h.getLevel().getBlockState(target).isAir()
                        && count(Items.RAW_IRON) >= 1 && maid.getMainHandItem().is(Items.STONE_PICKAXE)
                        && maid.getMainHandItem().getDamageValue() > 0
                        && maid.getAvailableBackpackInv().getStackInSlot(0).getDamageValue()
                            == new ItemStack(Items.STONE_PICKAXE).getMaxDamage() - 1, "Mine outcome " + result);
                System.out.println("[KnownResource] request=" + requestId + " action=" + id + " start=" + startDistance + " end=" + distance() + " result=" + result);
                h.succeed(); return;
            }
            h.assertTrue(remaining > 0, "No terminal " + observed);
            h.runAfterDelay(1, () -> await(id, remaining - 1));
        }
        int count(Item item) { int n = 0; var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(item)) n += bag.getStackInSlot(i).getCount(); return n; }
        double distance() { return Math.sqrt(maid.getEyePosition().distanceToSqr(target.getCenter())); }
        void bound(JsonObject result) {
            var pos = result.getAsJsonObject("target");
            h.assertTrue(goal.equals(result.get("goal_id").getAsString()) && (craft ? "craft" : "mine").equals(result.get("interaction").getAsString())
                    && pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY() && pos.get("z").getAsInt() == target.getZ(), "Binding mismatch " + result);
        }
    }
}
