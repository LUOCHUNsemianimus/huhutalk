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

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void foregroundRememberedLogReplaced(GameTestHelper h) { new Trial(h, false, false, true).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void foregroundVisibleLogNoStand(GameTestHelper h) { new Trial(h, false, false, false, true).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 700)
    public static void blockedLogObservationRelay(GameTestHelper h) { new Trial(h, false, false, false, true, true).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 1000)
    public static void backgroundKnownLogRelay(GameTestHelper h) { new RelayTrial(h).setup(); }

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

    private static final class RelayTrial {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(821_000, 230, 821_000);
        final BlockPos target = origin.east(40).above();
        final BlockPos other = origin.offset(20, 1, 3);
        final BlockPos ownerStand = origin.offset(-1, 0, 3);
        final java.util.Set<net.minecraft.world.level.pathfinder.Path> navigationPaths = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        EntityMaid maid;
        ServerPlayer owner;
        Phone phone, busyPhone;
        final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> blocks = new java.util.HashMap<>();
        final java.util.List<net.minecraft.world.level.ChunkPos> forcedChunks = new ArrayList<>();
        String goal, actionId;
        int requests, initialCount;
        boolean intermediateMovement, secondRequestMatched;
        long firstRequest = -1;
        boolean terminal;
        net.minecraft.world.phys.Vec3 start;
        net.minecraft.world.phys.Vec3 readinessPosition;
        int readinessStable;

        RelayTrial(GameTestHelper h) { this.h = h; }

        void setup() {
            var level = h.getLevel();
            for (int x = (origin.getX() >> 4) - 1; x <= (target.getX() >> 4) + 1; x++)
                for (int z = (origin.getZ() >> 4) - 1; z <= (origin.getZ() >> 4) + 1; z++) {
                    if (level.setChunkForced(x, z, true)) forcedChunks.add(new net.minecraft.world.level.ChunkPos(x, z));
                    level.getChunk(x, z);
                }
            for (int x = -4; x <= 44; x++) for (int z = -5; z <= 5; z++) {
                put(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) put(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            put(target, Blocks.OAK_LOG.defaultBlockState());
            put(other, Blocks.BIRCH_LOG.defaultBlockState());
            owner = ProbeOwner.register(level);
            h.testInfo.addListener(new net.minecraft.gametest.framework.GameTestListener() {
                public void testStructureLoaded(net.minecraft.gametest.framework.GameTestInfo test) {}
                public void testPassed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testFailed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testAddedForRerun(net.minecraft.gametest.framework.GameTestInfo oldTest, net.minecraft.gametest.framework.GameTestInfo newTest, net.minecraft.gametest.framework.GameTestRunner runner) {}
            });
            owner.setPos(origin.getX() + 37.5, origin.getY(), origin.getZ() + 3.5);
            maid = new EntityMaid(level);
            position(origin.east(38));
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            maid.setOrderedToSit(true);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_AXE), false);
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn relay maid");
            phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), true);
            busyPhone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid), false);
            phone.enableAgentGoal("帮我收集1个铁锭");
            h.runAfterDelay(1, () -> awaitObservation(target, origin.east(38), 0, this::remember));
        }

        void position(BlockPos feet) { maid.setPos(feet.getX() + .5, feet.getY(), feet.getZ() + .5); }
        net.minecraft.server.MinecraftServer server() { return h.getLevel().getServer(); }
        JsonObject observe() { return JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject(); }
        boolean known(BlockPos pos) {
            return AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID()))
                    .matching("log").stream().anyMatch(r -> pos.equals(r.position()));
        }
        void awaitObservation(BlockPos log, BlockPos stand, int waited, Runnable next) {
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            boolean sight = AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), log);
            String state = "wait=" + waited + " registered=" + registered + " feet=" + maid.position()
                    + " owner=" + owner.position() + " eye=" + maid.getEyePosition() + " sight=" + sight + " log=" + log;
            System.out.println("[KnownLogRelay] observation " + state);
            h.assertTrue(!maid.isNoAi() && maid.blockPosition().equals(stand)
                    && maid.position().distanceToSqr(owner.position()) < 36, "Invalid observation stand " + state);
            if (!registered || !maid.onGround()) {
                h.assertTrue(waited < 40, "Observation stand not ready " + state);
                h.runAfterDelay(1, () -> awaitObservation(log, stand, waited + 1, next));
                return;
            }
            h.assertTrue(sight, "Observation log not visible " + state);
            next.run();
        }
        void remember() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Relay goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            h.assertTrue(AgentDecisionLoop.bindGameTestTransport(server(), maid.getUUID(), goal, this::plan), "Transport binding failed");
            assertIronStage(0);
            observe();
            h.assertTrue(known(target), "Far log not learned by observation");
            owner.setPos(origin.getX() + 17.5, origin.getY(), origin.getZ() + 3.5);
            position(origin.offset(18, 0, 3));
            h.runAfterDelay(1, () -> awaitObservation(other, origin.offset(18, 0, 3), 0, this::rememberOther));
        }
        void rememberOther() {
            observe();
            h.assertTrue(known(other) && known(target), "Both observed logs must remain known");
            owner.setPos(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5);
            position(origin);
            h.runAfterDelay(2, () -> start(0));
        }
        void start(int waited) {
            var now = maid.position();
            boolean ready = h.getLevel().getEntity(maid.getUUID()) == maid && maid.onGround()
                    && maid.blockPosition().equals(origin) && maid.getNavigation().isDone()
                    && maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET).isEmpty()
                    && maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.PATH).isEmpty();
            readinessStable = ready && readinessPosition != null && now.distanceToSqr(readinessPosition) < .000001 ? readinessStable + 1 : 0;
            readinessPosition = now;
            if (readinessStable < 2) {
                h.assertTrue(waited < 40, "Relay maid did not settle " + maid.position() + " path=" + maid.getNavigation().getPath());
                h.runAfterDelay(1, () -> start(waited + 1)); return;
            }
            h.assertTrue(HuhuTalkChatCallback.isPhoneChatActive(maid) && requests == 0
                    && AgentDecisionLoop.statusFor(server(), maid.getUUID(), goal).planningRequests() == 0, "Busy gate dispatched during setup");
            start = maid.position();
            var stands = AgentReachInteract.standCandidates(h.getLevel(), target, true, maid.getEyeHeight());
            h.assertTrue(maid.blockPosition().equals(origin) && !stands.isEmpty()
                    && stands.stream().allMatch(p -> maid.blockPosition().distSqr(p) > 32 * 32)
                    && Math.sqrt(maid.getEyePosition().distanceToSqr(target.getCenter())) > AgentResourceAction.MAX_REACH,
                    "Relay preflight start=" + start + " stands=" + stands + " reach=" + AgentResourceAction.MAX_REACH);
            h.assertTrue(known(target) && known(other), "Relay context missing");
            h.assertTrue(maid.blockPosition().distSqr(other) < maid.blockPosition().distSqr(target), "Other known log must remain an available nearer alternative");
            initialCount = count();
            System.out.println("[KnownLogRelay] goal=" + goal + " request=" + AgentGoalService.goalFor(server(), maid.getUUID()).requestText()
                    + " start=" + start + " target=" + target + " other=" + other + " memory="
                    + AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID())).matching("log")
                    + " stands=" + stands + " maxReach=" + AgentResourceAction.MAX_REACH);
            releasePhone(busyPhone);
            maid.setOrderedToSit(false);
            h.assertTrue(!HuhuTalkChatCallback.isPhoneChatActive(maid), "Busy gate did not release");
            h.runAfterDelay(1, () -> check(900));
        }
        void plan(MaidAIChatManager manager, long id, java.util.function.Consumer<String> complete,
                  java.util.function.Consumer<String> fail, LLMCallback callback) {
            requests++;
            System.out.println("[KnownLogRelay] request=" + id + " round=" + requests + " goal=" + goal + " feet=" + maid.position());
            if (requests == 1) {
                h.assertTrue(maid.position().distanceToSqr(start) < 0.0001 && maid.getNavigation().isDone()
                        && maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET).isEmpty()
                        && maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.PATH).isEmpty()
                        && maid.blockPosition().distSqr(target) > 24 * 24,
                        "First plan must begin idle at the distant start: feet=" + maid.position()
                                + " path=" + maid.getNavigation().getPath());
                firstRequest = id;
                complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"gather_log\",\"x\":" + target.getX()
                        + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ() + "}");
            } else if (requests == 2) {
                h.assertTrue(id != firstRequest && AgentDecisionLoop.pendingReview(server(), maid.getUUID(), goal).contains("gather_log")
                        && !AgentGoalService.hasRunningReachInteraction(server(), maid.getUUID(), goal)
                        && !AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal)
                        && maid.position().distanceToSqr(start) < 0.0001 && count() == initialCount
                        && h.getLevel().getBlockState(target).is(Blocks.OAK_LOG), "Review moved or gathered before confirmation");
                complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"gather_log\",\"x\":" + target.getX()
                        + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ() + "}");
            } else {
                var fact = observe().getAsJsonObject("last_resource_action");
                h.assertTrue(fact != null && fact.has("action_id"), "Missing terminal receipt " + fact);
                if (actionId == null) actionId = fact.get("action_id").getAsString();
                h.assertTrue(actionId.equals(fact.get("action_id").getAsString())
                        && goal.equals(fact.get("goal_id").getAsString()) && "gathered".equals(fact.get("reason").getAsString()),
                        "Replanned before matching successful terminal: " + fact);
                var pos = fact.getAsJsonObject("target");
                h.assertTrue(pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY()
                        && pos.get("z").getAsInt() == target.getZ(), "Terminal target changed " + fact);
                h.assertTrue(requests == 3 && id != firstRequest, "Unexpected relay request sequence");
                secondRequestMatched = true;
                complete.accept("{\"action\":\"wait\"}");
            }
        }
        void put(BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
            blocks.putIfAbsent(pos, h.getLevel().getBlockState(pos));
            h.getLevel().setBlockAndUpdate(pos, state);
        }
        void assertIronStage(int logs) {
            var current = AgentGoalService.goalFor(server(), maid.getUUID());
            h.assertTrue(current != null && goal.equals(current.id()) && current.status() == AgentGoal.Status.ACTIVE
                    && AgentGoalService.isSingleIronIngotGoal(current) && current.caveRoute() == null, "Parent goal changed " + current);
            var progress = AgentGoalProgress.evaluate(current.contract(), current.baseline(), current.ownerUuid(),
                    current.maidUuid(), current.id(), java.util.Map.of(), current.deliveries());
            var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
            var prerequisites = AgentFirstIngotPrerequisites.collect(h.getLevel(), maid, current, progress, scan);
            var item = progress.items().get(0);
            h.assertTrue(progress.verified() && !progress.complete() && progress.items().size() == 1
                    && "minecraft:iron_ingot".equals(item.itemId()) && item.required() == 1 && item.remaining() == 1
                    && !item.satisfied() && prerequisites.applicable() && prerequisites.remaining() == 1
                    && prerequisites.woodChain().logsAvailable() == logs, "Iron progress/prerequisites " + progress + " " + prerequisites);
            if (logs == 0) h.assertTrue(prerequisites.woodChain().needsWood()
                    && !prerequisites.hasStoneCapablePickaxe() && !prerequisites.hasIronPickaxe()
                    && AgentScoutObservation.target(prerequisites.hasStoneCapablePickaxe(), prerequisites.hasIronPickaxe(),
                    prerequisites.hasRawIron(), prerequisites.woodChain().needsWood()) == AgentScoutObservation.ResourceTarget.LOG,
                    "Expected wood prerequisite " + prerequisites);
        }
        void check(int remaining) {
            h.assertTrue(AgentGoalService.goalFor(server(), maid.getUUID()) != null
                    && goal.equals(AgentGoalService.goalFor(server(), maid.getUUID()).id()), "Parent goal changed");
            var observation = observe();
            boolean running = AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal);
            var path = maid.getNavigation().getPath();
            if (running && requests == 2) {
                h.assertTrue(AgentDecisionLoop.statusFor(server(), maid.getUUID(), goal).planningRequests() == 2,
                        "Model request during relay");
                if (maid.position().distanceToSqr(start) > 1.0) intermediateMovement = true;
                if (path != null && navigationPaths.add(path))
                    System.out.println("[KnownLogRelay] request=" + firstRequest + " round=" + requests
                            + " path=" + navigationPaths.size() + " feet=" + maid.position());
            }
            var fact = observation.get("last_resource_action");
            if (!terminal && fact != null && fact.isJsonObject()) {
                var result = fact.getAsJsonObject();
                if (actionId == null) actionId = result.get("action_id").getAsString();
                var pos = result.getAsJsonObject("target");
                h.assertTrue(actionId.equals(result.get("action_id").getAsString())
                        && goal.equals(result.get("goal_id").getAsString())
                        && "gather_log".equals(result.get("interaction").getAsString())
                        && pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY()
                        && pos.get("z").getAsInt() == target.getZ()
                        && "gathered".equals(result.get("reason").getAsString())
                        && h.getLevel().getBlockState(target).isAir() && h.getLevel().getBlockState(other).is(Blocks.BIRCH_LOG)
                        && count() == initialCount + 1 && result.get("segments_dispatched").getAsInt() >= 2
                        && result.get("segments_arrived").getAsInt() >= 1 && navigationPaths.size() >= 2
                        && intermediateMovement && maid.position().distanceToSqr(start) > 1.0,
                        "Relay terminal mismatch " + result + " feet=" + maid.position() + " paths=" + navigationPaths.size()
                                + " intermediateMovement=" + intermediateMovement + " requests=" + requests);
                assertIronStage(1);
                terminal = true;
                System.out.println("[KnownLogRelay] goal=" + goal + " action=" + actionId + " firstRequest=" + firstRequest
                        + " requests=" + requests + " feet=" + maid.position() + " terminal=" + result + " paths=" + navigationPaths.size());
            }
            if (terminal && secondRequestMatched) { h.succeed(); return; }
            h.assertTrue(remaining > 0, "Relay timed out action=" + actionId + " feet=" + maid.position() + " requests=" + requests + " observation=" + observation);
            h.runAfterDelay(1, () -> check(remaining - 1));
        }
        int count() { int n = 0; var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.OAK_LOG)) n += bag.getStackInSlot(i).getCount(); return n; }
        void cleanup() {
            if (phone != null && goal != null) AgentGoalService.cancel(phone, goal);
            if (phone != null) releasePhone(phone);
            if (busyPhone != null) releasePhone(busyPhone);
            if (maid != null) maid.discard();
            blocks.forEach((pos, state) -> h.getLevel().setBlockAndUpdate(pos, state));
            forcedChunks.forEach(pos -> h.getLevel().setChunkForced(pos.x, pos.z, false));
            if (owner != null) unregisterOwner(owner);
        }
    }

    private static final class Trial {
        final GameTestHelper h;
        final boolean removed, background, replaced, blocked, continuation;
        BlockPos recommendedStand;
        int continuationRequests;
        boolean relaySubmitted, gatherSubmitted, relayRunning;
        String relayActionId;
        JsonObject relayTerminal;
        Throwable continuationFailure;
        BlockPos startFeet;
        long requestId = -1;
        final java.util.List<Long> laterRequests = new ArrayList<>();
        final java.util.List<com.google.gson.JsonElement> laterReceipts = new ArrayList<>();
        final java.util.List<Boolean> laterRunning = new ArrayList<>();
        int initialCount;
        int requests;
        int initialDamage;
        double startDistance;
        net.minecraft.world.phys.Vec3 startPosition;
        net.minecraft.world.phys.Vec3 readinessPosition;
        int readinessStable;
        boolean segmentDispatched;
        String lastApproach = "";
        AgentResourceMemory.Resource submittedMemory;
        java.util.List<ItemStack> initialInventory;
        ItemStack initialHand;
        final BlockPos origin, target, ownerStand;
        EntityMaid maid;
        ServerPlayer owner;
        Phone phone;
        String goal;
        Trial(GameTestHelper h, boolean removed, boolean background) {
            this(h, removed, background, false);
        }
        Trial(GameTestHelper h, boolean removed, boolean background, boolean replaced) {
            this(h, removed, background, replaced, false);
        }
        Trial(GameTestHelper h, boolean removed, boolean background, boolean replaced, boolean blocked) {
            this(h, removed, background, replaced, blocked, false);
        }
        Trial(GameTestHelper h, boolean removed, boolean background, boolean replaced, boolean blocked, boolean continuation) {
            this.h = h; this.removed = removed; this.background = background; this.replaced = replaced; this.blocked = blocked;
            this.continuation = continuation;
            int index = continuation ? 5 : blocked ? 4 : replaced ? 3 : background ? 2 : removed ? 1 : 0;
            origin = new BlockPos(820_008 + index * 128, 230, 820_008);
            target = origin.east(4).above(); ownerStand = origin.offset(-1, 0, 3);
        }
        void setup() {
            var level = h.getLevel();
            long prepStart = System.nanoTime();
            AgentGameTestCleanup owned = background ? new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> phone, () -> goal) : null;
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                if (owned != null) owned.forceChunk(x, z); else level.setChunkForced(x, z, true);
                level.getChunk(x, z);
            }
            long chunksDone = System.nanoTime();
            for (int x = -3; x <= 9; x++) for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(target, Blocks.OAK_LOG.defaultBlockState());
            if (background) System.out.println("[KnownLog] preparation chunks=9 chunkMs=" + (chunksDone - prepStart) / 1_000_000
                    + " terrainMs=" + (System.nanoTime() - chunksDone) / 1_000_000);
            owner = ProbeOwner.register(level);
            if (!background) h.testInfo.addListener(new net.minecraft.gametest.framework.GameTestListener() {
                public void testStructureLoaded(net.minecraft.gametest.framework.GameTestInfo test) {}
                public void testPassed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testFailed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testAddedForRerun(net.minecraft.gametest.framework.GameTestInfo oldTest, net.minecraft.gametest.framework.GameTestInfo newTest, net.minecraft.gametest.framework.GameTestRunner runner) {}
            });
            owner.setPos(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + (blocked || removed || background ? .1 : .5), origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            if (blocked || removed || background) maid.setOrderedToSit(true);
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
            phone.enableAgentGoal(continuation ? "帮我收集1个铁锭" : "帮我收集2个原木");
            if (blocked || removed || background) h.runAfterDelay(1, () -> awaitBlockedReady(0));
            else if (!removed && !background && !replaced) h.runAfterDelay(1, () -> awaitReady(0));
            else h.runAfterDelay(10, this::start);
        }
        void awaitBlockedReady(int waited) {
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            var now = maid.position();
            boolean ready = registered && maid.onGround() && maid.getNavigation().isDone()
                    && maid.getDeltaMovement().horizontalDistanceSqr() <= 0.0001;
            readinessStable = ready && readinessPosition != null && now.distanceToSqr(readinessPosition) < .000001
                    ? readinessStable + 1 : 0;
            readinessPosition = now;
            String state = "wait=" + waited + " registered=" + registered + " pos=" + now
                    + " grounded=" + maid.onGround() + " navigationDone=" + maid.getNavigation().isDone()
                    + " stable=" + readinessStable;
            h.assertTrue(!maid.isNoAi() && maid.blockPosition().equals(origin), "Invalid blocked start " + state);
            if (!ready || readinessStable < 2) {
                h.assertTrue(waited < 80, "Blocked maid not ready " + state);
                h.runAfterDelay(1, () -> awaitBlockedReady(waited + 1));
                return;
            }
            maid.setOrderedToSit(false);
            start();
        }
        void awaitReady(int waited) {
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            String state = "wait=" + waited + " registered=" + registered + " pos=" + maid.position()
                    + " feet=" + maid.blockPosition() + " grounded=" + maid.onGround() + " ai=" + !maid.isNoAi();
            System.out.println("[KnownLog] readiness " + state);
            h.assertTrue(!maid.isNoAi() && maid.blockPosition().equals(origin), "Invalid start " + state);
            if (!registered || !maid.onGround()) {
                h.assertTrue(waited < 40, "Maid not ready " + state);
                h.runAfterDelay(1, () -> awaitReady(waited + 1));
                return;
            }
            start();
        }
        void assertContext(String stage) {
            if (removed || background || replaced || blocked) return;
            var current = AgentGoalService.goalFor(server(), maid.getUUID());
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            boolean eligible = AgentGoalService.backgroundContext(server(), maid.getUUID(), goal).isPresent();
            String state = "stage=" + stage + " registered=" + registered + " pos=" + maid.position()
                    + " grounded=" + maid.onGround() + " eligible=" + eligible + " goal=" + current;
            System.out.println("[KnownLog] context " + state);
            h.assertTrue(registered && maid.onGround() && eligible, "Invalid target context " + state);
        }
        void start() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            assertContext("observation");
            h.assertTrue(continuation == AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(server(), maid.getUUID())), "Unexpected goal kind");
            h.assertTrue(visible(), "Initial log must be visible");
            if (background || replaced) {
                double initialDistance = distance();
                var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
                System.out.println("[KnownLog] initial feet=" + maid.position() + " eye=" + maid.getEyePosition()
                        + " target=" + target + " distance=" + initialDistance + " scan=" + scan);
                h.assertTrue(initialDistance > AgentResourceAction.MAX_REACH + (background ? .25 : 0)
                        && scan.resources().stream().anyMatch(e -> "log".equals(e.kind()) && target.equals(e.position())),
                        "Initial log must be scanned and out of reach: distance=" + initialDistance + " scan=" + scan);
            }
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
                h.assertTrue(AgentDecisionLoop.bindGameTestTransport(server(), maid.getUUID(), goal, (manager, id, complete, fail, callback) -> {
                    requests++;
                    if (requests == 1) {
                        requestId = id;
                        complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"gather_log\",\"x\":" + target.getX()
                                + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ() + "}");
                    } else {
                        laterRequests.add(id);
                        laterRunning.add(AgentGoalService.hasRunningReachInteraction(server(), maid.getUUID(), goal)
                                || AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal));
                        var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
                        laterReceipts.add(observed.get("last_resource_action"));
                        complete.accept("{\"action\":\"wait\"}");
                    }
                }), "Could not bind planning transport");
                h.runAfterDelay(1, () -> awaitDispatch(100));
                return;
            }
            planning();
            var memory = AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID()));
            h.assertTrue(memory.matching("log").stream().anyMatch(e -> target.equals(e.position())), "Observation must remember log");
            if (blocked) {
                initialInventory = inventorySnapshot();
                initialHand = maid.getMainHandItem().copy();
                for (int x = 2; x <= 6; x++) for (int z = -2; z <= 2; z++)
                    h.getLevel().setBlockAndUpdate(origin.offset(x, -1, z), Blocks.AIR.defaultBlockState());
                h.getLevel().setBlockAndUpdate(target.above(), Blocks.DIRT.defaultBlockState());
                // This support lies outside the interaction stand enumeration, but within real reach.
                if (continuation) h.getLevel().setBlockAndUpdate(origin.offset(1, -1, 0), Blocks.GRASS_BLOCK.defaultBlockState());
                boolean loaded = h.getLevel().hasChunkAt(target);
                boolean sight = visible();
                double submissionDistance = distance();
                System.out.println("[KnownLog] blocked submission loaded=" + loaded + " visible=" + sight
                        + " eyeDistance=" + submissionDistance);
                h.assertTrue(loaded && sight && submissionDistance > AgentResourceAction.MAX_REACH + .2,
                        "Blocked target must remain loaded, visible and out of reach with margin: loaded=" + loaded
                                + " visible=" + sight + " eyeDistance=" + submissionDistance);
                h.assertTrue(AgentReachInteract.standCandidates(h.getLevel(), target, true, maid.getEyeHeight()).isEmpty(), "Expected no usable target stand");
                startFeet = maid.blockPosition(); startPosition = maid.position(); startDistance = distance();
                var receipt = call(target);
                h.assertTrue(receipt.get("ok").getAsBoolean(), "Visible target rejected " + receipt);
                String id = receipt.get("action_id").getAsString();
                submittedMemory = rememberedLog();
                h.assertTrue(submittedMemory != null && "minecraft:oak_log".equals(submittedMemory.id()), "Submission memory missing oak log");
                System.out.println("[KnownLog] blocked action=" + id + " target=" + target + " start=" + startPosition + " distance=" + startDistance);
                h.runAfterDelay(1, () -> await(id, false, 200));
                return;
            }
            for (int y = 0; y <= 1; y++) for (int z = -1; z <= 1; z++)
                h.getLevel().setBlockAndUpdate(origin.offset(2, y, z), Blocks.DIRT.defaultBlockState());
            h.assertTrue(!visible(), "Wall must hide target");
            assertContext("occlusion");
            var unknown = target.east(3);
            JsonObject first = null;
            for (var block : java.util.List.of(Blocks.OAK_LOG, Blocks.STONE)) {
                h.getLevel().setBlockAndUpdate(unknown, block.defaultBlockState());
                h.assertTrue(!AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), unknown), "Unknown target visible");
                assertContext("unknown");
                var result = call(unknown);
                h.assertTrue(!result.get("ok").getAsBoolean() && "target_not_known".equals(result.get("reason").getAsString()), "Unknown target leaked " + result);
                if (first != null) h.assertTrue(first.equals(result), "Hidden block type changed receipt");
                first = result;
            }
            if (removed) h.getLevel().setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
            startFeet = maid.blockPosition();
            startPosition = maid.position();
            startDistance = distance();
            h.assertTrue(startDistance > AgentResourceAction.MAX_REACH, "Foreground target must require approach: " + startDistance);
            h.assertTrue(!visible(), "Submission must require a different stand");
            h.assertTrue(remembered(), "Hidden memory leaked removal");
            assertContext("approach");
            var receipt = call(target);
            h.assertTrue(receipt.get("ok").getAsBoolean(), "Known log rejected " + receipt);
            String id = receipt.get("action_id").getAsString();
            if (replaced) {
                h.getLevel().setBlockAndUpdate(target, Blocks.BIRCH_LOG.defaultBlockState());
                h.assertTrue(!visible(), "Replacement must happen behind wall");
                for (int y = 0; y <= 1; y++) for (int z = -1; z <= 1; z++)
                    h.getLevel().setBlockAndUpdate(origin.offset(2, y, z), Blocks.AIR.defaultBlockState());
                h.assertTrue(visible() && distance() > AgentResourceAction.MAX_REACH, "Replacement must be reobserved before reach");
                planning();
                h.assertTrue(rememberedId("minecraft:birch_log"), "Production observation did not refresh replacement");
                System.out.println("[KnownLog] replacement action=" + id + " target=" + target + " observationStand=" + maid.position() + " block=" + h.getLevel().getBlockState(target));
            }
            System.out.println("[KnownLog] accepted action=" + id + " removed=" + removed + " start=" + maid.position() + " visible=" + visible() + " inventory=" + count());
            h.runAfterDelay(1, () -> await(id, false, 200));
        }
        void awaitDispatch(int left) {
            var current = AgentGoalService.goalFor(server(), maid.getUUID());
            var status = AgentDecisionLoop.statusFor(server(), maid.getUUID(), goal);
            String context = "goal=" + goal + " current=" + current + " requests=" + requests + " status=" + status
                    + " eligible=" + AgentGoalService.backgroundContext(server(), maid.getUUID(), goal).isPresent()
                    + " phoneBusy=" + HuhuTalkChatCallback.isPhoneChatActive(maid)
                    + " navigation=" + AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal)
                    + " externalNavigation=" + AgentGoalService.externalNavigationBusy(server(), maid.getUUID(), goal)
                    + " interaction=" + AgentGoalService.hasRunningReachInteraction(server(), maid.getUUID(), goal)
                    + " feet=" + maid.position();
            h.assertTrue(current != null && goal.equals(current.id()) && !current.status().terminal(), "Goal changed while waiting: " + context);
            if (requestId >= 0) {
                h.assertTrue(requests == 1 && remembered(), "Planning observation must remember the log: " + context);
                System.out.println("[KnownLog] dispatched request=" + requestId + " " + context);
                backgroundAccepted();
                return;
            }
            h.assertTrue(left > 0, "Planning dispatch timed out: " + context);
            h.runAfterDelay(1, () -> awaitDispatch(left - 1));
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
            var parameters = log.codec().parse(JsonOps.INSTANCE, args).result().orElseThrow(
                    () -> new IllegalStateException("Could not decode gather-log arguments: " + args));
            phone.result = null;
            log.onCall("known-log-call", parameters, phone);
            h.assertTrue(phone.result != null, "Missing tool result");
            return JsonParser.parseString(phone.result).getAsJsonObject();
        }
        void await(String id, boolean seen, int remaining) {
            h.assertTrue(!maid.isNoAi() && owner.position().distanceToSqr(ownerStand.getX() + .5, ownerStand.getY(), ownerStand.getZ() + .5) < 0.000001, "Fixture control changed");
            if (background) {
                for (int i = 0; i < laterRequests.size(); i++) {
                    var receipt = laterReceipts.get(i);
                    h.assertTrue(laterRequests.get(i) != requestId && !laterRunning.get(i)
                            && receipt != null && receipt.isJsonObject(), "Premature planning request=" + laterRequests.get(i) + " receipt=" + receipt);
                    var result = receipt.getAsJsonObject();
                    assertBound(result);
                    h.assertTrue(id.equals(result.get("action_id").getAsString())
                            && "gathered".equals(result.get("reason").getAsString()),
                            "Later request lacks matching successful terminal: request=" + laterRequests.get(i) + " receipt=" + result);
                }
            }
            boolean now = visible();
            if (blocked && AgentGoalService.hasRunningReachInteraction(server(), maid.getUUID(), goal)) {
                h.assertTrue(remaining > 0, "Blocked action did not finish: " + id);
                h.runAfterDelay(1, () -> await(id, seen || now, remaining - 1));
                return;
            }
            var memoryBeforeObservation = blocked ? rememberedLog() : null;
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
                if (blocked) {
                    h.assertTrue(now && "blocked".equals(result.get("status").getAsString())
                            && "no_interaction_stand".equals(result.get("reason").getAsString())
                            && "not_reconfirmed".equals(result.get("target_state").getAsString())
                            && result.get("result").isJsonNull() && h.getLevel().getBlockState(target).is(Blocks.OAK_LOG)
                            && count() == initialCount && equippedAxeDamage() == initialDamage
                            && inventoryUnchanged() && ItemStack.matches(initialHand, maid.getMainHandItem())
                            && h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            new net.minecraft.world.phys.AABB(target).inflate(5)).isEmpty(), "Blocked outcome " + detail);
                    h.assertTrue(submittedMemory.equals(memoryBeforeObservation), "Blocked action changed or refreshed target memory before terminal observation: submitted=" + submittedMemory + " terminal=" + memoryBeforeObservation);
                    System.out.println("[KnownLog] blocked action=" + id + " terminal=" + result + " stand=" + maid.position() + " inventory=" + count() + " damage=" + equippedAxeDamage() + " memory=" + memoryBeforeObservation);
                    if (continuation) { beginContinuation(); return; }
                    h.succeed(); return;
                }
                h.assertTrue(seen || now, "Terminal before sight " + detail);
                h.assertTrue(maid.onGround() && !maid.blockPosition().equals(target), "Invalid stand " + detail);
                if (background) {
                    double endDistance = distance();
                    h.assertTrue(segmentDispatched && endDistance < startDistance && endDistance <= AgentResourceAction.MAX_REACH && now,
                            "Background approach did not reach visible target: startDistance=" + startDistance + " endDistance=" + endDistance + " dispatched=" + segmentDispatched + detail);
                    System.out.println("[KnownLog] background distance start=" + startDistance + " end=" + endDistance + " segmentDispatched=" + segmentDispatched);
                } else h.assertTrue(segmentDispatched && maid.position().distanceToSqr(startPosition) > 0.0001
                        && distance() < startDistance && distance() <= AgentResourceAction.MAX_REACH,
                        "Foreground did not move into reach: startDistance=" + startDistance + " endDistance=" + distance() + detail);
                if (replaced) {
                    h.assertTrue("target_removed".equals(result.get("reason").getAsString())
                            && count() == initialCount && result.get("result").isJsonNull()
                            && h.getLevel().getBlockState(target).is(Blocks.BIRCH_LOG)
                            && rememberedId("minecraft:birch_log"), "Replacement mismatch " + detail);
                } else if (removed) {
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
        void beginContinuation() {
            var repeated = call(target);
            h.assertTrue(!repeated.get("ok").getAsBoolean()
                    && "known_log_approach_blocked".equals(repeated.get("reason").getAsString())
                    && !repeated.has("action_id") && !AgentGoalService.hasRunningReachInteraction(server(), maid.getUUID(), goal),
                    "Same-scene repeat must not allocate an action: " + repeated);
            h.assertTrue(AgentDecisionLoop.bindGameTestTransport(server(), maid.getUUID(), goal,
                    (manager, id, complete, fail, callback) -> {
                        continuationRequests++;
                        try {
                            var snapshot = AgentGoalService.captureForPlanning(server(), maid.getUUID(), goal).orElseThrow();
                            var observed = JsonParser.parseString(snapshot.observationJson()).getAsJsonObject();
                            if (!relaySubmitted) {
                                h.assertTrue(snapshot.observationJson().contains("\"x\":" + target.getX()) && remembered(),
                                        "Planning must retain the known target");
                                var options = observed.getAsJsonObject("action_options").getAsJsonArray("options");
                                JsonObject relay = null;
                                for (var element : options) {
                                    var option = element.getAsJsonObject();
                                    if (option.has("wood_step") && "observe_blocked_log".equals(option.get("wood_step").getAsString())) relay = option;
                                    h.assertTrue(!(option.has("interaction") && "gather_log".equals(option.get("interaction").getAsString())
                                            && option.get("x").getAsInt() == target.getX() && option.get("y").getAsInt() == target.getY()
                                            && option.get("z").getAsInt() == target.getZ()), "Blocked approach offered again: " + option);
                                }
                                h.assertTrue(relay != null, "Missing reachable relay: " + options);
                                recommendedStand = new BlockPos(relay.get("x").getAsInt(), relay.get("y").getAsInt(), relay.get("z").getAsInt());
                                h.assertTrue(!recommendedStand.equals(startFeet), "Relay must change feet");
                                complete.accept(relay.toString());
                                relaySubmitted = true;
                                System.out.println("[KnownLogBlockedRelay] submitted request=" + id + " option=" + relay + " target=" + target);
                            } else if (!gatherSubmitted && relayRunning && maid.blockPosition().equals(recommendedStand)
                                    && maid.onGround() && !AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal)) {
                                recordRelayNavigation();
                                h.assertTrue(relayTerminal != null && "arrived".equals(relayTerminal.get("status").getAsString())
                                        && "arrived".equals(relayTerminal.get("reason").getAsString()),
                                        "Missing successful relay terminal: " + relayTerminal);
                                h.assertTrue(visible() && remembered() && distance() <= AgentResourceAction.MAX_REACH,
                                        "Arrived without seeing the retained log in reach: " + maid.position());
                                System.out.println("[KnownLogBlockedRelay] arrived=" + maid.position() + " target=" + target + " request=" + id);
                                complete.accept("{\"action\":\"reach_interact\",\"interaction\":\"gather_log\",\"x\":" + target.getX()
                                        + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ() + "}");
                                gatherSubmitted = true;
                            } else complete.accept("{\"action\":\"wait\"}");
                        } catch (RuntimeException | AssertionError failure) {
                            if (continuationFailure == null) continuationFailure = failure;
                        }
                    }), "Could not bind relay planner");
            releasePhone(phone);
            h.runAfterDelay(1, () -> awaitContinuation(450));
        }
        void recordRelayNavigation() {
            if (!relaySubmitted) return;
            var snapshot = AgentGoalService.navigationSnapshot(server(), maid.getUUID(), goal, recommendedStand, relayActionId);
            if (snapshot.isEmpty()) return;
            var current = JsonParser.parseString(snapshot.get()).getAsJsonObject();
            String id = current.get("action_id").getAsString();
            if (relayActionId == null) relayActionId = id;
            h.assertTrue(relayActionId.equals(id), "Relay action changed: " + current);
            if (!"running".equals(current.get("status").getAsString()) && relayTerminal == null) {
                relayTerminal = current.deepCopy();
                System.out.println("[KnownLogBlockedRelay] action=" + id + " terminal=" + relayTerminal
                        + " targetFeet=" + recommendedStand + " currentFeet=" + maid.blockPosition()
                        + " onGround=" + maid.onGround());
            }
        }
        void awaitContinuation(int remaining) {
            h.assertTrue(continuationFailure == null, "Relay callback failed: " + continuationFailure);
            recordRelayNavigation();
            if (relaySubmitted && AgentGoalService.hasRunningNavigation(server(), maid.getUUID(), goal)) relayRunning = true;
            var observation = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            var fact = observation.get("last_resource_action");
            if (gatherSubmitted && fact != null && fact.isJsonObject()
                    && "gathered".equals(fact.getAsJsonObject().get("reason").getAsString())) {
                h.assertTrue(count() == initialCount + 1 && h.getLevel().getBlockState(target).isAir(),
                        "Relay did not produce real inventory: " + fact);
                System.out.println("[KnownLogBlockedRelay] terminal=" + fact + " inventory=" + count());
                h.succeed(); return;
            }
            h.assertTrue(remaining > 0, "Continuation timed out requests=" + continuationRequests + " submitted=" + relaySubmitted
                    + " running=" + relayRunning + " feet=" + maid.position() + " recommended=" + recommendedStand
                    + " onGround=" + maid.onGround() + " action=" + relayActionId + " terminal=" + relayTerminal
                    + " gatherSubmitted=" + gatherSubmitted + " fact=" + fact);
            h.runAfterDelay(1, () -> awaitContinuation(remaining - 1));
        }
        int count() { int n = 0; var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.OAK_LOG)) n += bag.getStackInSlot(i).getCount(); return n; }
        java.util.List<ItemStack> inventorySnapshot() { var bag = maid.getAvailableBackpackInv(); var items = new ArrayList<ItemStack>(); for (int i = 0; i < bag.getSlots(); i++) items.add(bag.getStackInSlot(i).copy()); return items; }
        boolean inventoryUnchanged() { var bag = maid.getAvailableBackpackInv(); if (bag.getSlots() != initialInventory.size()) return false; for (int i = 0; i < bag.getSlots(); i++) if (!ItemStack.matches(initialInventory.get(i), bag.getStackInSlot(i))) return false; return true; }
        int axeDamage() { var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.WOODEN_AXE)) return bag.getStackInSlot(i).getDamageValue(); return -1; }
        int equippedAxeDamage() { var hand = maid.getMainHandItem(); return hand.is(Items.WOODEN_AXE) ? hand.getDamageValue() : axeDamage(); }
        double distance() { return Math.sqrt(maid.getEyePosition().distanceToSqr(target.getX() + .5, target.getY() + .5, target.getZ() + .5)); }
        boolean remembered() { return AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID())).matching("log").stream().anyMatch(e -> target.equals(e.position())); }
        boolean rememberedId(String id) { return AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID())).matching("log").stream().anyMatch(e -> target.equals(e.position()) && id.equals(e.id())); }
        AgentResourceMemory.Resource rememberedLog() { return AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server(), maid.getUUID())).matching("log").stream().filter(e -> target.equals(e.position())).findFirst().orElse(null); }
        void assertBound(JsonObject action) {
            var pos = action.getAsJsonObject("target");
            h.assertTrue(goal.equals(action.get("goal_id").getAsString()) && "gather_log".equals(action.get("interaction").getAsString())
                    && pos.get("x").getAsInt() == target.getX() && pos.get("y").getAsInt() == target.getY() && pos.get("z").getAsInt() == target.getZ(), "Action binding mismatch " + action);
        }
        boolean visible() { return AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), target); }
        void planning() {
            var observation = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            h.assertTrue(observation.has("ok") && observation.get("ok").getAsBoolean(),
                    "Phone observation failed: " + (observation.has("reason") ? observation.get("reason") : "missing ok"));
        }
        void cleanup() {
            if (phone != null && goal != null) AgentGoalService.cancel(phone, goal);
            if (phone != null) releasePhone(phone);
            if (maid != null) maid.discard();
            if (owner != null) unregisterOwner(owner);
        }
        net.minecraft.server.MinecraftServer server() { return h.getLevel().getServer(); }
    }
}
