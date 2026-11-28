package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import net.minecraft.core.Direction;
import net.minecraft.core.Direction.Axis;
import net.minecraft.world.level.block.RotatedPillarBlock;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.GameRules;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.living.LivingDestroyBlockEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentToolUseGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void till(GameTestHelper h) { new Trial(h, 0).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void maidDenied(GameTestHelper h) { new Trial(h, 1).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void proxyDenied(GameTestHelper h) { new Trial(h, 2).run(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void parentApproach(GameTestHelper h) { new Trial(h, 3).run(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void phoneStripLog(GameTestHelper h) { new Trial(h, 4).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void backgroundMakePath(GameTestHelper h) { new Trial(h, 5).run(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 800)
    public static void effectTrampled(GameTestHelper h) { new Trial(h, 6).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 800)
    public static void singleClickTrampled(GameTestHelper h) { new Trial(h, 7).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void toolScopeAndMemory(GameTestHelper h) { new Trial(h, 8).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 800)
    public static void trampleRetryPermissionRevoked(GameTestHelper h) { new Trial(h, 9).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 800)
    public static void trampleRetryHoeRemoved(GameTestHelper h) { new Trial(h, 10).run(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void duplicatePhoneToolSubmission(GameTestHelper h) { new Trial(h, 11).run(); }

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
        final GameTestHelper h; final int mode; final BlockPos origin, target;
        net.minecraft.world.phys.Vec3 previousParentStartPos;
        int stableParentStartTicks;
        Trial(GameTestHelper h, int mode) {
            this.h = h; this.mode = mode; origin = new BlockPos(830_008 + mode * 128, 230, 830_008);
            target = mode == 4 ? origin.east(2) : origin.east(mode == 3 ? 6 : 2).below();
        }
        void run() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -4; x <= 10; x++) for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            if (mode == 4) level.setBlockAndUpdate(target, Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Axis.X));
            if (mode == 5) level.setBlockAndUpdate(target, Blocks.GRASS_BLOCK.defaultBlockState());
            ServerPlayer owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - 2.5, origin.getY(), origin.getZ() + 2.5);
            EntityMaid maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            InteractionHand hand = mode == 5 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            maid.setItemInHand(hand, new ItemStack(mode == 4 ? Items.IRON_AXE : mode == 5 ? Items.IRON_SHOVEL : Items.IRON_HOE));
            h.assertTrue(level.addFreshEntity(maid), "Spawn failed");
            var phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), mode == 5);
            phone.enableAgentGoal(mode == 4 ? "给原木去皮" : mode == 5 ? "铺一条土径" : "耕地");
            if (mode == 8) {
                h.runAfterDelay(8, () -> awaitMaidRegistered(maid, () -> scopeAndMemory(phone, maid, owner), 0));
                return;
            }
            if (mode >= 6) {
                for (int y = 4; y <= 20; y++) level.setBlockAndUpdate(target.above(y), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(target.offset(0, 0, 3), Blocks.WATER.defaultBlockState());
                h.runAfterDelay(8, () -> awaitMaidRegistered(maid, () -> startTrample(phone, maid), 0));
                return;
            }
            if (mode >= 4) {
                var inventory = owner.getInventory().items.stream().map(ItemStack::copy).toList();
                h.runAfterDelay(8, () -> awaitMaidRegistered(maid, () -> startEntry(phone, maid, owner, hand, inventory), 0));
                return;
            }
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            AgentGoal goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            ItemStack tool = maid.getMainHandItem();
            var inventory = owner.getInventory().items.stream().map(ItemStack::copy).toList();
            if (mode == 3) {
                h.assertTrue(AgentToolUse.hit(level, maid, target, null) == null, "Target initially in reach");
                h.runAfterDelay(8, () -> awaitParentReady(phone, maid, owner, tool, goal.id(), 0));
                return;
            }
            h.assertTrue(AgentToolUse.hit(level, maid, target, null) != null, "Target not reachable");
            int[] events = {0};
            Consumer<LivingDestroyBlockEvent> maidGuard = event -> {
                if (mode == 1 && event.getEntity() == maid && event.getPos().equals(target)) { events[0]++; event.setCanceled(true); }
            };
            Consumer<PlayerInteractEvent.RightClickBlock> proxyGuard = event -> {
                if (mode == 2 && event.getEntity() instanceof FakePlayer && event.getPos().equals(target)) { events[0]++; event.setCanceled(true); }
            };
            NeoForge.EVENT_BUS.addListener(LivingDestroyBlockEvent.class, maidGuard);
            NeoForge.EVENT_BUS.addListener(PlayerInteractEvent.RightClickBlock.class, proxyGuard);
            AgentResourceAction.Outcome result;
            try { result = AgentToolUse.use(level, maid, goal, target, InteractionHand.MAIN_HAND, null, ""); }
            finally { NeoForge.EVENT_BUS.unregister(maidGuard); NeoForge.EVENT_BUS.unregister(proxyGuard); }
            h.assertTrue(mode == 0 ? result.ok() : !result.ok() && events[0] == 1, "Unexpected result " + result);
            h.assertTrue(level.getBlockState(target).is(mode == 0 ? Blocks.FARMLAND : Blocks.DIRT), "Wrong block");
            h.assertTrue(maid.getMainHandItem() == tool && tool.getDamageValue() == (mode == 0 ? 1 : 0), "Wrong tool effect");
            for (int i = 0; i < inventory.size(); i++) h.assertTrue(ItemStack.matches(inventory.get(i), owner.getInventory().items.get(i)), "Owner inventory changed");
            h.succeed();
        }
        void awaitMaidRegistered(EntityMaid maid, Runnable start, int waited) {
            if (h.getLevel().getEntity(maid.getUUID()) == maid) {
                start.run();
                return;
            }
            h.assertTrue(waited < 40, "Maid not registered after startup wait: " + maid.getUUID());
            h.runAfterDelay(1, () -> awaitMaidRegistered(maid, start, waited + 1));
        }
        void awaitParentReady(Phone phone, EntityMaid maid, ServerPlayer owner, ItemStack tool, String goalId, int waited) {
            var level = h.getLevel();
            var server = level.getServer();
            var live = level.getEntity(maid.getUUID());
            boolean context = live == maid && AgentGoalService.backgroundContext(server, maid.getUUID(), goalId).isPresent();
            var position = maid.position();
            var feet = maid.blockPosition();
            var support = level.getBlockState(feet.below());
            boolean usable = AgentScoutObservation.isUsableStand(level, feet);
            boolean stationary = previousParentStartPos != null && position.distanceToSqr(previousParentStartPos) < 0.000001;
            boolean ready = context && feet.equals(origin) && maid.onGround() && !maid.isInWater()
                    && !maid.isNoAi() && usable && AgentToolUse.hit(level, maid, target, null) == null;
            stableParentStartTicks = ready && stationary ? stableParentStartTicks + 1 : 0;
            if (stableParentStartTicks < 2) {
                var current = AgentGoalService.goalFor(server, maid.getUUID());
                var activeOwner = server.getPlayerList().getPlayer(owner.getUUID());
                String invalid = current == null ? "no_goal" : AgentGoalService.invalidReasonForTick(
                        current, maid, server, server.overworld().getGameTime());
                h.assertTrue(waited < 40, "Parent start not ready: ticks=" + waited + " dimension=" + level.dimension().location()
                        + " origin=" + origin + " target=" + target + " feet=" + feet + " pos=" + position
                        + " onGround=" + maid.onGround() + " inWater=" + maid.isInWater() + " normalAi=" + !maid.isNoAi()
                        + " velocity=" + maid.getDeltaMovement() + " support=" + support + " usable=" + usable
                        + " chunkLoaded=" + level.hasChunkAt(feet) + " stationary=" + stationary
                        + " stableTicks=" + stableParentStartTicks + " context=" + context + " expectedGoal=" + goalId
                        + " currentGoal=" + (current == null ? null : current.id())
                        + " status=" + (current == null ? null : current.status()) + " invalid=" + invalid
                        + " activeOwner=" + activeOwner + " live=" + live + " expectedMaid=" + maid
                        + " ownerOp=" + server.getPlayerList().isOp(owner.getGameProfile())
                        + " ownerMayInteract=" + level.mayInteract(owner, target));
                previousParentStartPos = position;
                h.runAfterDelay(1, () -> awaitParentReady(phone, maid, owner, tool, goalId, waited + 1));
                return;
            }
            var accepted = AgentGoalService.reachToolForGoal(server, maid.getUUID(), goalId,
                    target.getX(), target.getY(), target.getZ(),
                    new AgentReachInteract.ToolRequest(InteractionHand.MAIN_HAND, Direction.UP, "minecraft:iron_hoe"));
            h.assertTrue(accepted.ok(), "Parent rejected " + accepted.reason());
            String action = JsonParser.parseString(accepted.json()).getAsJsonObject().get("action_id").getAsString();
            awaitParent(phone, maid, tool, goalId, action, 300);
        }
        void scopeAndMemory(Phone phone, EntityMaid maid, ServerPlayer owner) {
            var level = h.getLevel();
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            AgentGoal goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            ItemStack tool = maid.getMainHandItem();
            var request = new AgentReachInteract.ToolRequest(InteractionHand.MAIN_HAND, null, "minecraft:iron_hoe");
            BlockPos unknown = origin.east(30).below();
            var rejected = AgentGoalService.reachToolForGoal(level.getServer(), maid.getUUID(), goal.id(),
                    unknown.getX(), unknown.getY(), unknown.getZ(), request);
            h.assertTrue(!rejected.ok() && "target_not_known".equals(rejected.reason()) && tool.getDamageValue() == 0,
                    "Unknown target accepted " + rejected);
            level.setBlockAndUpdate(target, Blocks.CHEST.defaultBlockState());
            var chest = AgentToolUse.use(level, maid, goal, target, InteractionHand.MAIN_HAND, null, "minecraft:iron_hoe");
            h.assertTrue(!chest.ok() && level.getBlockState(target).is(Blocks.CHEST)
                    && tool.getDamageValue() == 0 && owner.containerMenu == owner.inventoryMenu, "Container changed " + chest);
            level.setBlockAndUpdate(target, Blocks.DIRT.defaultBlockState());
            maid.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            var empty = AgentToolUse.use(level, maid, goal, target, InteractionHand.MAIN_HAND, null, "minecraft:iron_hoe");
            h.assertTrue(!empty.ok() && level.getBlockState(target).is(Blocks.DIRT) && tool.getDamageValue() == 0,
                    "Missing tool accepted " + empty);
            maid.setItemInHand(InteractionHand.MAIN_HAND, tool);
            h.assertTrue(AgentToolUse.hit(level, maid, target, null) != null, "Target not visible");
            var accepted = AgentGoalService.reachToolForGoal(level.getServer(), maid.getUUID(), goal.id(),
                    target.getX(), target.getY(), target.getZ(), request);
            var memory = AgentGoalService.resourceMemoryFor(maid, goal);
            h.assertTrue(accepted.ok() && memory.resources().stream().anyMatch(r -> r.position().equals(target)
                    && "tool_block".equals(r.kind()) && "minecraft:dirt".equals(r.id())
                    && r.stand().equals(maid.blockPosition()) && r.seenTick() == level.getServer().overworld().getGameTime()),
                    "Observed target missing from memory " + memory);
            h.succeed();
        }
        void startTrample(Phone phone, EntityMaid maid) {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            String goal = begun.get("goal_id").getAsString();
            h.assertTrue(AgentToolUse.hit(h.getLevel(), maid, target, Direction.UP) != null, "Top face unavailable");
            var registered = ToolRegister.getTool("huhutalk_agent_reach_interact");
            h.assertTrue(registered instanceof AgentReachInteractTool, "Registered reach tool missing");
            var reach = (AgentReachInteractTool) registered;
            var args = new JsonObject();
            args.addProperty("goal_id", goal); args.addProperty("interaction", "use_item_on_block");
            args.addProperty("x", target.getX()); args.addProperty("y", target.getY()); args.addProperty("z", target.getZ());
            args.addProperty("item", "minecraft:iron_hoe"); args.addProperty("hand", "main_hand"); args.addProperty("face", "up");
            if (mode == 6 || mode == 9 || mode == 10) args.addProperty("expected_block", "minecraft:farmland");
            var parsed = reach.codec().parse(JsonOps.INSTANCE, args);
            h.assertTrue(parsed.result().isPresent(), "Codec rejected " + parsed.error());
            reach.onCall("trample", parsed.result().orElseThrow(), phone);
            var accepted = JsonParser.parseString(phone.result).getAsJsonObject();
            h.assertTrue(accepted.get("ok").getAsBoolean(), "Tool rejected " + accepted);
            boundEntry(goal, accepted);
            if (mode == 11) {
                reach.onCall("duplicate", parsed.result().orElseThrow(), phone);
                var duplicate = JsonParser.parseString(phone.result).getAsJsonObject();
                h.assertTrue(!duplicate.get("ok").getAsBoolean() || (duplicate.has("action_id")
                        && accepted.get("action_id").getAsString().equals(duplicate.get("action_id").getAsString())),
                        "Duplicate created another action " + duplicate);
                awaitDuplicate(phone, maid, goal, accepted.get("action_id").getAsString(), maid.getMainHandItem(), 200);
                return;
            }
            awaitFirst(phone, maid, goal, accepted.get("action_id").getAsString(), maid.getMainHandItem(), 300);
        }
        void awaitDuplicate(Phone phone, EntityMaid maid, String goal, String id, ItemStack tool, int left) {
            h.runAfterDelay(1, () -> {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                var fact = observed.get("last_resource_action");
                if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                        && id.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                    var result = fact.getAsJsonObject(); boundEntry(goal, result);
                    h.assertTrue("succeeded".equals(result.get("status").getAsString())
                            && h.getLevel().getBlockState(target).is(Blocks.FARMLAND)
                            && maid.getMainHandItem() == tool && tool.getDamageValue() == 1,
                            "Duplicate side effects " + result);
                    h.succeed(); return;
                }
                h.assertTrue(left > 0, "Duplicate action did not finish " + observed);
                awaitDuplicate(phone, maid, goal, id, tool, left - 1);
            });
        }
        void awaitFirst(Phone phone, EntityMaid maid, String goal, String id, ItemStack tool, int left) {
            h.runAfterDelay(1, () -> {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                var fact = observed.get("last_resource_action");
                boolean terminal = fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                        && id.equals(fact.getAsJsonObject().get("action_id").getAsString());
                if (h.getLevel().getBlockState(target).is(Blocks.FARMLAND) && (mode == 6 || mode == 9 || mode == 10 || terminal)) {
                    h.assertTrue(maid.getMainHandItem() == tool && tool.getDamageValue() == 1, "First actual damage missing");
                    JsonObject old = terminal ? fact.getAsJsonObject().deepCopy() : null;
                    if (mode == 7) {
                        boundEntry(goal, old);
                        h.assertTrue("succeeded".equals(old.get("status").getAsString()) && "used_item".equals(old.get("reason").getAsString()), "Single click not terminal " + old);
                    }
                    Cow cow = EntityType.COW.create(h.getLevel());
                    h.assertTrue(cow != null, "Cow creation failed");
                    cow.setPos(target.getX() + .5, target.getY() + 7, target.getZ() + .5);
                    h.assertTrue(h.getLevel().addFreshEntity(cow), "Cow spawn failed");
                    TrampleWitness witness = new TrampleWitness(cow);
                    NeoForge.EVENT_BUS.addListener(BlockEvent.FarmlandTrampleEvent.class, witness.listener);
                    if (mode == 9) NeoForge.EVENT_BUS.addListener(PlayerInteractEvent.RightClickBlock.class, witness.guard);
                    if (mode == 10) maid.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    awaitTrample(phone, maid, goal, id, tool, cow, old, witness, 100);
                    return;
                }
                h.assertTrue(left > 0, "First action missing " + observed);
                awaitFirst(phone, maid, goal, id, tool, left - 1);
            });
        }
        final class TrampleWitness {
            int count; float distance; BlockPos position;
            int denied;
            final Consumer<BlockEvent.FarmlandTrampleEvent> listener;
            final Consumer<PlayerInteractEvent.RightClickBlock> guard = event -> {
                if (event.getLevel() == h.getLevel() && event.getEntity() instanceof FakePlayer && event.getPos().equals(target)) {
                    denied++; event.setCanceled(true);
                }
            };
            TrampleWitness(Cow cow) {
                listener = event -> {
                    if (event.getLevel() == h.getLevel() && event.getEntity() == cow && event.getPos().equals(target)) {
                        count++; distance = event.getFallDistance(); position = event.getPos().immutable();
                        System.out.println("GameTest farmland trample cow=" + cow.getUUID() + details(cow));
                    }
                };
            }
            String details(Cow cow) {
                return " events=" + count + " drop=" + distance + " eventPos=" + position
                        + " cowPos=" + cow.position() + " onGround=" + cow.onGround() + " fallDistance=" + cow.fallDistance
                        + " mobGriefing=" + h.getLevel().getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
            }
        }
        void awaitTrample(Phone phone, EntityMaid maid, String goal, String id, ItemStack tool, Cow cow, JsonObject old, TrampleWitness witness, int left) {
            h.runAfterDelay(1, () -> {
                boolean waiting = false;
                try {
                    var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                    var fact = observed.get("last_resource_action");
                    boolean dirt = h.getLevel().getBlockState(target).is(Blocks.DIRT);
                    boolean rollback = fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("tool_observations")
                            && fact.getAsJsonObject().getAsJsonArray("tool_observations").toString().contains("\"block\":\"minecraft:dirt\",\"rollback\":true");
                    h.assertTrue(witness.count <= 1, "Multiple trample events" + witness.details(cow));
                    if (witness.count == 1 && (dirt || ((mode == 6 || mode == 9 || mode == 10) && rollback))) {
                        cow.discard();
                        if (mode == 6) awaitEffect(phone, maid, goal, id, tool, 300);
                        else if (mode == 9 || mode == 10) {
                            NeoForge.EVENT_BUS.unregister(witness.listener);
                            awaitRevoked(phone, maid, goal, id, tool, witness, 200);
                            waiting = true;
                        }
                        else { h.assertTrue(dirt, "No actual dirt after trampling" + witness.details(cow)); awaitSingle(phone, maid, id, tool, old, 40); }
                        return;
                    }
                    h.assertTrue(left > 0, "Cow did not trample " + observed + witness.details(cow));
                    awaitTrample(phone, maid, goal, id, tool, cow, old, witness, left - 1);
                    waiting = true;
                } finally {
                    if (!waiting) NeoForge.EVENT_BUS.unregister(witness.listener);
                    if (!waiting && mode == 9) NeoForge.EVENT_BUS.unregister(witness.guard);
                }
            });
        }
        void awaitRevoked(Phone phone, EntityMaid maid, String goal, String id, ItemStack tool, TrampleWitness witness, int left) {
            h.runAfterDelay(1, () -> {
                boolean waiting = false;
                try {
                    var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                    var fact = observed.get("last_resource_action");
                    h.assertTrue(tool.getDamageValue() == 1 && h.getLevel().getBlockState(target).is(Blocks.DIRT),
                            "Revoked retry changed block or tool " + observed);
                    if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                            && id.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                        var result = fact.getAsJsonObject(); boundEntry(goal, result);
                        h.assertTrue("blocked".equals(result.get("status").getAsString())
                                && result.get("tool_attempts").getAsInt() == 2
                                && (mode != 9 || witness.denied == 1)
                                && (mode != 10 || maid.getMainHandItem().isEmpty()), "Retry evidence " + result + " denied=" + witness.denied);
                        System.out.println("[ToolRetry] mode=" + mode + " denied=" + witness.denied + " result=" + result);
                        h.succeed(); return;
                    }
                    h.assertTrue(left > 0, "Revoked retry did not finish " + observed);
                    awaitRevoked(phone, maid, goal, id, tool, witness, left - 1); waiting = true;
                } finally {
                    if (!waiting && mode == 9) NeoForge.EVENT_BUS.unregister(witness.guard);
                }
            });
        }
        void awaitEffect(Phone phone, EntityMaid maid, String goal, String id, ItemStack tool, int left) {
            h.runAfterDelay(1, () -> {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                var fact = observed.get("last_resource_action");
                if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                        && id.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                    var action = fact.getAsJsonObject(); boundEntry(goal, action);
                    var results = action.getAsJsonArray("tool_results");
                    h.assertTrue("effect_confirmed".equals(action.get("reason").getAsString())
                            && "succeeded".equals(action.get("status").getAsString()) && action.get("tool_attempts").getAsInt() == 2
                            && results.size() == 2 && action.getAsJsonArray("tool_observations").toString().contains("\"block\":\"minecraft:dirt\",\"rollback\":true")
                            && results.get(0).getAsJsonObject().get("damage_before").getAsInt() == 0
                            && results.get(0).getAsJsonObject().get("damage_after").getAsInt() == 1
                            && results.get(1).getAsJsonObject().get("damage_before").getAsInt() == 1
                            && results.get(1).getAsJsonObject().get("damage_after").getAsInt() == 2
                            && results.get(1).getAsJsonObject().get("block_before").getAsString().contains("minecraft:dirt")
                            && maid.getMainHandItem() == tool && tool.getDamageValue() == 2
                            && h.getLevel().getBlockState(target).is(Blocks.FARMLAND), "Effect proof mismatch " + action);
                    h.succeed(); return;
                }
                h.assertTrue(left > 0, "Effect did not finish " + observed);
                awaitEffect(phone, maid, goal, id, tool, left - 1);
            });
        }
        void awaitSingle(Phone phone, EntityMaid maid, String id, ItemStack tool, JsonObject old, int left) {
            h.runAfterDelay(1, () -> {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.DIRT) && maid.getMainHandItem() == tool
                        && tool.getDamageValue() == 1 && old.equals(observed.get("last_resource_action")), "Single click history changed " + observed);
                if (left == 1) { h.succeed(); return; }
                awaitSingle(phone, maid, id, tool, old, left - 1);
            });
        }
        void startEntry(Phone phone, EntityMaid maid, ServerPlayer owner, InteractionHand hand, List<ItemStack> inventory) {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            String goal = begun.get("goal_id").getAsString();
            var server = h.getLevel().getServer();
            h.assertTrue(AgentGoalService.backgroundContext(server, maid.getUUID(), goal).isPresent(), "Context unavailable");
            var hit = AgentToolUse.hit(h.getLevel(), maid, target, mode == 5 ? Direction.UP : null);
            h.assertTrue(hit != null && (mode != 5 || hit.getDirection() == Direction.UP), "Actual face unavailable");
            var snapshot = AgentGoalService.captureForPlanning(server, maid.getUUID(), goal).orElseThrow();
            if (mode == 5) {
                var menu = JsonParser.parseString(snapshot.observationJson()).getAsJsonObject().getAsJsonObject("action_options");
                if (menu.has("options")) for (var entry : menu.getAsJsonArray("options")) {
                    var option = entry.getAsJsonObject();
                    h.assertTrue(!(option.has("interaction") && "use_item_on_block".equals(option.get("interaction").getAsString())
                            && option.has("x") && option.has("y") && option.has("z")
                            && option.get("x").getAsInt() == target.getX() && option.get("y").getAsInt() == target.getY()
                            && option.get("z").getAsInt() == target.getZ()), "Unexpected menu requirement " + menu);
                }
                h.assertTrue(!HuhuTalkChatCallback.isPhoneChatActive(maid), "Background session active");
                long[] request = {-1};
                AgentDecisionLoop.tickGoal(server, maid.getUUID(), goal, (manager, id, complete, fail, callback) -> {
                    request[0] = id;
                    complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"use_item_on_block\",\"x\":" + target.getX()
                            + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ()
                            + ",\"item\":\"minecraft:iron_shovel\",\"hand\":\"off_hand\",\"face\":\"up\"}");
                });
                h.assertTrue(request[0] >= 0, "Planning request missing");
                h.runAfterDelay(1, () -> {
                    var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                    var element = observed.get("reach_interact_action");
                    var action = element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
                    if (action == null) {
                        var fact = observed.get("last_resource_action");
                        h.assertTrue(fact != null && fact.isJsonObject(), "Missing reach action and terminal receipt " + observed);
                        action = fact.getAsJsonObject();
                        h.assertTrue("succeeded".equals(action.get("status").getAsString())
                                && "used_item".equals(action.get("reason").getAsString()), "Unexpected terminal receipt " + action);
                    } else {
                        var status = AgentDecisionLoop.statusFor(server, maid.getUUID(), goal);
                        h.assertTrue(status != null && "reach_interact_started".equals(status.reason()), "Planner rejected " + status);
                    }
                    acceptedEntry(phone, maid, owner, hand, inventory, goal, action);
                });
            } else {
                var tool = ToolRegister.getTool("huhutalk_agent_reach_interact");
                h.assertTrue(tool instanceof AgentReachInteractTool, "Registered reach tool missing");
                var reach = (AgentReachInteractTool) tool;
                var args = new JsonObject(); args.addProperty("goal_id", goal); args.addProperty("interaction", "use_item_on_block");
                args.addProperty("x", target.getX()); args.addProperty("y", target.getY()); args.addProperty("z", target.getZ());
                args.addProperty("item", "minecraft:iron_axe");
                var parsed = reach.codec().parse(JsonOps.INSTANCE, args);
                h.assertTrue(parsed.result().isPresent(), "Codec rejected " + parsed.error());
                reach.onCall("strip-log", parsed.result().orElseThrow(), phone);
                var action = JsonParser.parseString(phone.result).getAsJsonObject();
                h.assertTrue(action.get("ok").getAsBoolean(), "Tool rejected " + action);
                acceptedEntry(phone, maid, owner, hand, inventory, goal, action);
            }
        }
        void acceptedEntry(Phone phone, EntityMaid maid, ServerPlayer owner, InteractionHand hand, List<ItemStack> inventory, String goal, JsonObject action) {
            boundEntry(goal, action);
            awaitEntry(phone, maid, owner, hand, inventory, goal, action.get("action_id").getAsString(), maid.getItemInHand(hand), 240);
        }
        void boundEntry(String goal, JsonObject action) {
            var pos = action.getAsJsonObject("target");
            h.assertTrue(goal.equals(action.get("goal_id").getAsString()) && "use_item_on_block".equals(action.get("interaction").getAsString())
                    && pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY()
                    && pos.get("z").getAsInt() == target.getZ(), "Binding mismatch " + action);
        }
        void awaitEntry(Phone phone, EntityMaid maid, ServerPlayer owner, InteractionHand hand, List<ItemStack> inventory,
                        String goal, String id, ItemStack tool, int left) {
            h.runAfterDelay(1, () -> {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                var fact = observed.get("last_resource_action");
                if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                        && id.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                    var action = fact.getAsJsonObject(); boundEntry(goal, action);
                    var result = action.getAsJsonObject("result");
                    h.assertTrue("succeeded".equals(action.get("status").getAsString()) && result != null
                            && result.get("ok").getAsBoolean() && owner.getUUID().toString().equals(result.get("owner_uuid").getAsString())
                            && !owner.getUUID().toString().equals(result.get("proxy_uuid").getAsString())
                            && hand.toString().equals(result.get("hand").getAsString())
                            && (mode != 5 || Direction.UP.getName().equals(result.get("face").getAsString())), "Native receipt mismatch " + action);
                    var state = h.getLevel().getBlockState(target);
                    h.assertTrue(mode == 4 ? state.is(Blocks.STRIPPED_OAK_LOG) && state.getValue(RotatedPillarBlock.AXIS) == Axis.X
                            : state.is(Blocks.DIRT_PATH), "Wrong native block " + state);
                    h.assertTrue(maid.getItemInHand(hand) == tool && tool.getDamageValue() == 1, "Wrong tool effect");
                    for (int i = 0; i < inventory.size(); i++) h.assertTrue(ItemStack.matches(inventory.get(i), owner.getInventory().items.get(i)), "Owner inventory changed");
                    h.succeed(); return;
                }
                h.assertTrue(left > 0, "No entry result " + observed);
                awaitEntry(phone, maid, owner, hand, inventory, goal, id, tool, left - 1);
            });
        }
        void awaitParent(HuhuTalkChatCallback phone, EntityMaid maid, ItemStack tool, String goal, String action, int left) {
            h.runAfterDelay(1, () -> {
                var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                var fact = observed.get("last_resource_action");
                if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                        && action.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                    var result = fact.getAsJsonObject();
                    h.assertTrue(goal.equals(result.get("goal_id").getAsString())
                            && "succeeded".equals(result.get("status").getAsString())
                            && result.get("segments_dispatched").getAsInt() > 0
                            && h.getLevel().getBlockState(target).is(Blocks.FARMLAND)
                            && maid.getMainHandItem() == tool && tool.getDamageValue() == 1,
                            "Wrong parent result " + result);
                    h.succeed(); return;
                }
                h.assertTrue(left > 0, "No parent result " + observed);
                awaitParent(phone, maid, tool, goal, action, left - 1);
            });
        }
    }
}
