package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentDirectedSearchGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 120)
    public static void distantPrecisionFindsTreesAndRespectsOcclusion(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = new BlockPos(864_000, 172, 864_000);
        BlockPos log = origin.east(22);
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            int cx = (origin.getX() >> 4) + x;
            int cz = (origin.getZ() >> 4) + z;
            level.setChunkForced(cx, cz, true);
            level.getChunk(cx, cz);
        }
        level.setBlock(log, Blocks.BIRCH_LOG.defaultBlockState(), 2);
        var eye = origin.getBottomCenter().add(0, 1.4, 0);
        var target = AgentScoutObservation.ResourceTarget.LOG;
        helper.assertTrue(AgentSearchObservation.preciseResources(level, origin, eye, 16, target).resources().isEmpty(),
                "A tree outside the configured precise radius should not appear");
        helper.assertTrue(AgentSearchObservation.preciseResources(level, origin, eye, 32, target).resources()
                        .stream().anyMatch(resource -> resource.position().equals(log)),
                "Precise sight should identify the log 22 blocks away");
        for (int y = -1; y <= 3; y++) for (int z = -2; z <= 2; z++)
            level.setBlock(origin.offset(11, y, z), Blocks.STONE.defaultBlockState(), 2);
        helper.assertTrue(AgentSearchObservation.preciseResources(level, origin, eye, 32, target).resources().isEmpty(),
                "The opaque wall should hide the same log");
        System.out.println("[DistanceSight] 22-block log outside 16, visible within 32, hidden by wall");
        helper.succeed();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 120)
    public static void renderedBiomeClueIsVisibleAndContainsNoResource(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = new BlockPos(864_128, 172, 864_128);
        BlockPos canopy = origin.east(48);
        for (int x = 0; x <= 3; x++) {
            int cx = (origin.getX() >> 4) + x;
            int cz = origin.getZ() >> 4;
            level.setChunkForced(cx, cz, true);
            level.getChunk(cx, cz);
        }
        var registry = level.registryAccess().registryOrThrow(Registries.BIOME);
        var plains = registry.getHolderOrThrow(Biomes.PLAINS);
        var forest = registry.getHolderOrThrow(Biomes.FOREST);
        var climate = level.getChunkSource().randomState().sampler();
        for (int x = 0; x <= 3; x++) {
            var biome = x == 3 ? forest : plains;
            level.getChunk((origin.getX() >> 4) + x, origin.getZ() >> 4)
                    .fillBiomesFromNoise((qx, qy, qz, sampler) -> biome, climate);
        }
        level.setBlock(canopy, Blocks.OAK_LOG.defaultBlockState(), 2);
        var eye = origin.getBottomCenter().add(0, 1.4, 0);
        var target = AgentScoutObservation.ResourceTarget.LOG;
        var exact = AgentSearchObservation.preciseResources(level, origin, eye, 32, target);
        String near = AgentSearchObservation.environment(level, origin, eye,
                AgentSearchObservation.ranges(2, 8, 2), target, exact);
        String far = AgentSearchObservation.environment(level, origin, eye,
                AgentSearchObservation.ranges(2, 8, 4), target, exact);
        helper.assertTrue(!near.contains("minecraft:forest") && far.contains("minecraft:forest")
                        && far.contains("\"direction\":\"east\"") && !far.contains("minecraft:oak_log"),
                "Only the larger render distance should expose the forest direction: " + far);
        for (int y = level.getMinBuildHeight(); y <= origin.getY() + 3; y++)
            for (int z = -2; z <= 2; z++)
                level.setBlock(origin.offset(24, 0, z).atY(y), Blocks.STONE.defaultBlockState(), 2);
        helper.assertTrue(!AgentSearchObservation.environment(level, origin, eye,
                AgentSearchObservation.ranges(2, 8, 4), target, exact).contains("minecraft:forest"),
                "Occluded forest should not be used as a biome hint");
        System.out.println("[DistanceSight] forest at 48 visible only as an east biome clue and hidden by wall");
        helper.succeed();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 1200)
    public static void visibleVerticalShaftApproachesRimBeforeProspecting(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos start = new BlockPos(862_000, 165, 862_000);
        BlockPos rim = start.east(6);
        BlockPos opening = rim.east();
        for (int dx = -3; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            int chunkX = (start.getX() >> 4) + dx;
            int chunkZ = (start.getZ() >> 4) + dz;
            level.setChunkForced(chunkX, chunkZ, true);
            level.getChunk(chunkX, chunkZ);
        }
        for (int x = -3; x <= 12; x++) for (int z = -4; z <= 4; z++) {
            for (int y = -9; y <= 3; y++) level.setBlock(start.offset(x, y, z),
                    (y < 0 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
        }
        for (int y = -6; y <= -1; y++) {
            level.setBlock(opening.offset(0, y, 0), Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(opening.east().offset(0, y, 0), Blocks.STONE.defaultBlockState(), 2);
            level.setBlock(opening.north().offset(0, y, 0), Blocks.STONE.defaultBlockState(), 2);
            level.setBlock(opening.south().offset(0, y, 0), Blocks.STONE.defaultBlockState(), 2);
        }
        level.setBlock(opening.below(7), Blocks.STONE.defaultBlockState(), 2);
        // A supported descending approach and a roofed, dry chamber beyond the shaft wall.
        for (int y = -4; y <= -3; y++)
            level.setBlock(start.offset(9, y, -1), Blocks.AIR.defaultBlockState(), 2);
        for (int x = 10; x <= 12; x++) for (int z = -2; z <= 0; z++)
            for (int y = -5; y <= -4; y++)
                level.setBlock(start.offset(x, y, z), Blocks.AIR.defaultBlockState(), 2);
        var owner = ProbeOwner.register(level);
        owner.setPos(start.getX() - 38.5, start.getY(), start.getZ() + .5);
        var maid = new EntityMaid(level);
        maid.setPos(start.getX() + .5, start.getY() + .03, start.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_PICKAXE));
        maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.OAK_PLANKS, 8), false);
        final HuhuTalkChatCallback[] session = new HuhuTalkChatCallback[1];
        final String[] goalId = new String[1];
        helper.testInfo.addListener(new net.minecraft.gametest.framework.GameTestListener() {
            private void cleanup() {
                if (session[0] != null && goalId[0] != null) AgentGoalService.cancel(session[0], goalId[0]);
                if (session[0] != null) releasePhone(session[0]);
                maid.discard();
                unregisterOwner(owner);
            }
            public void testStructureLoaded(net.minecraft.gametest.framework.GameTestInfo test) {}
            public void testPassed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
            public void testFailed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
            public void testAddedForRerun(net.minecraft.gametest.framework.GameTestInfo oldTest, net.minecraft.gametest.framework.GameTestInfo newTest, net.minecraft.gametest.framework.GameTestRunner runner) {}
        });
        helper.assertTrue(level.addFreshEntity(maid), "Could not spawn the shaft scout");
        startShaftSearch(helper, owner, maid, rim, opening, 60, session, goalId);
    }

    private static void startShaftSearch(GameTestHelper helper, net.minecraft.server.level.ServerPlayer owner,
                                         EntityMaid maid, BlockPos rim, BlockPos opening, int left,
                                         HuhuTalkChatCallback[] session, String[] goalId) {
        if (!maid.onGround()) {
            helper.assertTrue(left > 0, "Shaft scout did not reach the ground");
            helper.runAfterDelay(1, () -> startShaftSearch(helper, owner, maid, rim, opening, left - 1, session, goalId));
            return;
        }
        ServerLevel level = helper.getLevel();
        var hint = AgentCaveObservation.descentApproach(level, maid.blockPosition(), maid.getEyePosition(), null, pos -> true);
        helper.assertTrue(new AgentCaveObservation.Approach(rim, opening, true).equals(hint),
                "The exposed shaft should offer the rim: " + hint);
        var callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                MaidStableIdHelper.getOrCreateStableId(maid));
        session[0] = callback;
        callback.enableAgentGoal("帮我收集1个铁锭");
        var begin = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
        helper.assertTrue(begin.get("ok").getAsBoolean(), begin.toString());
        String id = begin.get("goal_id").getAsString();
        goalId[0] = id;
        helper.assertTrue(AgentGoalService.maybeStartFirstIngotCave(level.getServer(), maid.getUUID(), id),
                "Could not start the surface search");
        releasePhone(callback);
        observeShaftHandoff(helper, maid, id, rim, 300);
    }

    private static void observeShaftHandoff(GameTestHelper helper, EntityMaid maid, String id,
                                            BlockPos rim, int left) {
        var server = helper.getLevel().getServer();
        var goal = AgentGoalService.goalFor(server, maid.getUUID());
        helper.assertTrue(left > 0 && goal != null && goal.id().equals(id) && !goal.status().terminal()
                        && maid.getY() >= rim.getY(),
                "Shaft scout fell or never reached a safe rim: " + maid.position());
        if (!goal.prospectStair().surfaceSearchFinished()) {
            helper.runAfterDelay(1, () -> observeShaftHandoff(helper, maid, id, rim, left - 1));
            return;
        }
        helper.assertTrue(maid.onGround() && maid.blockPosition().equals(rim) && goal.prospectStair().used() == 0,
                "The same goal must hand off at the rim without an automatic fall or dig");
        System.out.println("[DirectedSearch] shaft opening=" + rim.east() + " rim=" + rim + " goal=" + id);
        var start = AgentGoalService.prospectStairsForGoal(server, maid.getUUID(), id, 8);
        helper.assertTrue(start.ok(), "Existing guarded stair request must work from the rim: " + start.reason());
        helper.runAfterDelay(1, () -> observeShaftStep(helper, maid, id, rim, 0, 800));
    }

    private static void observeShaftStep(GameTestHelper helper, EntityMaid maid, String id, BlockPos rim,
                                         int lastConfirmed, int left) {
        var server = helper.getLevel().getServer();
        var goal = AgentGoalService.goalFor(server, maid.getUUID());
        helper.assertTrue(left > 0 && goal != null && goal.id().equals(id) && !goal.status().terminal(),
                "The same goal must survive shaft descent and cave entry");
        var batch = JsonParser.parseString(AgentGoalService.prospectStairsSummary(server, goal)).getAsJsonObject();
        int confirmed = batch.get("confirmed").getAsInt();
        if (confirmed > lastConfirmed) {
            helper.assertTrue(confirmed == lastConfirmed + 1 && maid.onGround()
                            && maid.blockPosition().equals(goal.prospectStair().nextStand()),
                    "Each count must be a real supported stair landing: " + batch);
            System.out.println("[DirectedSearch] shaft batch=" + confirmed + " stand=" + maid.blockPosition()
                    + " opening=" + rim.east() + " goal=" + id);
            lastConfirmed = confirmed;
        }
        BlockPos feet = maid.blockPosition();
        BlockPos chamber = rim.offset(4, -5, 0);
        if (goal.caveRoute() != null && maid.onGround() && feet.getX() >= chamber.getX()
                && feet.getY() == chamber.getY() && Math.abs(feet.getZ() - chamber.getZ()) <= 2) {
            helper.assertTrue(!AgentGoalService.redirectSurfaceIronLook(
                    AgentGoalService.backgroundContext(server, maid.getUUID(), id).orElseThrow()).applies(),
                    "Cave entry must preserve ordinary iron observation");
            helper.assertTrue(confirmed >= 3 && !helper.getLevel().getBlockState(feet.above(2)).isAir()
                            && helper.getLevel().getFluidState(feet).isEmpty(),
                    "Cave entry must follow three confirmed steps into a roofed dry chamber: " + batch);
            System.out.println("[DirectedSearch] shaft cave arrived=" + feet + " batch=" + confirmed + " goal=" + id);
            helper.succeed();
            return;
        }
        helper.assertTrue(AgentGoalService.hasRunningProspectStairs(server, maid.getUUID(), id)
                        || goal.caveRoute() != null,
                "Batch stopped before real cave entry: " + batch);
        int seen = lastConfirmed;
        helper.runAfterDelay(1, () -> observeShaftStep(helper, maid, id, rim, seen, left - 1));
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 120)
    public static void distantOpeningMustBeVisible(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos start = new BlockPos(860_160, 63, 860_160);
        BlockPos opening = start.offset(20, -3, 0);
        for (int x = 0; x <= 1; x++) {
            int chunkX = (start.getX() >> 4) + x;
            int chunkZ = start.getZ() >> 4;
            level.setChunkForced(chunkX, chunkZ, true);
            level.getChunk(chunkX, chunkZ);
        }
        for (int x = 0; x <= 20; x++) for (int dy = -4; dy <= 3; dy++) {
            level.setBlock(start.offset(x, dy, 0), Blocks.AIR.defaultBlockState(), 2);
        }
        level.setBlock(opening.below(), Blocks.STONE.defaultBlockState(), 2);
        level.setBlock(opening.above(2), Blocks.STONE.defaultBlockState(), 2);
        Vec3 eye = start.getBottomCenter().add(0, 1.4, 0);
        helper.assertTrue(opening.equals(AgentCaveObservation.visibleEntranceHint(level, start, eye, null))
                && AgentCaveObservation.scanPaths(level, start, eye, null).isEmpty(),
                "Expected a visible distant opening without a confirmed near route");
        for (int dy = -4; dy <= 3; dy++) {
            level.setBlock(start.offset(10, dy, 0), Blocks.STONE.defaultBlockState(), 2);
        }
        helper.assertTrue(AgentCaveObservation.visibleEntranceHint(level, start, eye, null) == null,
                "An opaque wall must hide the distant opening");
        helper.succeed();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 1580)
    public static void directedSurfaceSearchHandsOffSameGoal(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos start = new BlockPos(860_000, 63, 860_000);
        final net.minecraft.server.level.ServerPlayer[] ownerRef = new net.minecraft.server.level.ServerPlayer[1];
        final EntityMaid[] maidRef = new EntityMaid[1];
        final HuhuTalkChatCallback[] session = new HuhuTalkChatCallback[1];
        final String[] goalId = new String[1];
        var cleanup = new AgentGameTestCleanup(helper, () -> ownerRef[0], () -> maidRef[0],
                () -> session[0], () -> goalId[0]);
        for (int x = -2; x <= 8; x++) for (int z = -1; z <= 1; z++) {
            int chunkX = (start.getX() >> 4) + x;
            int chunkZ = (start.getZ() >> 4) + z;
            cleanup.forceChunk(chunkX, chunkZ);
            level.getChunk(chunkX, chunkZ);
        }
        for (int x = -12; x <= 124; x++) for (int z = -5; z <= 5; z++) {
            for (int dy = -3; dy <= 2; dy++) {
                level.setBlock(start.offset(x, dy, z), (dy < 0 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
            }
        }
        var owner = ownerRef[0] = ProbeOwner.register(level);
        owner.setPos(start.getX() - 2.5, start.getY(), start.getZ() + .5);
        var maid = maidRef[0] = new EntityMaid(level);
        maid.setPos(start.getX() + .5, start.getY() + .03, start.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setPersistenceRequired();
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_PICKAXE));
        maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.OAK_PLANKS, 8), false);
        helper.assertTrue(level.addFreshEntity(maid), "Could not spawn search maid");
        awaitGround(helper, owner, maid, 80, session, goalId);
    }

    private static void awaitGround(GameTestHelper helper, net.minecraft.server.level.ServerPlayer owner,
                                    EntityMaid maid, int left, HuhuTalkChatCallback[] session, String[] goalId) {
        if (!maid.onGround()) {
            helper.assertTrue(left > 0, "Search fixture did not reach the ground");
            helper.runAfterDelay(1, () -> awaitGround(helper, owner, maid, left - 1, session, goalId));
            return;
        }
        var callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                MaidStableIdHelper.getOrCreateStableId(maid));
        session[0] = callback;
        callback.enableAgentGoal("帮我收集1个铁锭");
        var begin = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
        helper.assertTrue(begin.get("ok").getAsBoolean(), begin.toString());
        String id = begin.get("goal_id").getAsString();
        goalId[0] = id;
        var server = helper.getLevel().getServer();
        final int[] requests = {0};
        final BlockPos[] before = {null};
        final RuntimeException[] transportFailure = {null};
        helper.assertTrue(AgentDecisionLoop.bindGameTestTransport(server, maid.getUUID(), id,
                (manager, requestId, complete, fail, planner) -> {
                    if (transportFailure[0] != null) return;
                    try {
                        requests[0]++;
                        if (requests[0] == 1) {
                            before[0] = maid.blockPosition();
                            BlockPos exposed = before[0].east(2);
                            var prior = helper.getLevel().getBlockState(exposed);
                            helper.getLevel().setBlock(exposed, Blocks.IRON_ORE.defaultBlockState(), 2);
                            helper.assertTrue(!AgentGoalService.redirectSurfaceIronLook(
                                            AgentGoalService.backgroundContext(server, maid.getUUID(), id).orElseThrow()).applies(),
                                    "Visible iron must preserve ordinary iron observation");
                            helper.getLevel().setBlock(exposed, prior, 2);
                            complete.accept("{\"goal_id\":\"" + id + "\",\"subgoal\":\"find iron\",\"action\":\"look_around\",\"resource\":\"iron_ore\"}");
                            return;
                        }
                        helper.assertTrue(requests[0] == 2 && maid.blockPosition().equals(before[0])
                                        && AgentGoalService.goalFor(server, maid.getUUID()).prospectStair().used() == 0,
                                "The rejected old sweep must not move or dig");
                        String prompt = planner.getMessages().stream().filter(m -> "USER".equals(m.role().name()))
                                .reduce((a, b) -> b).orElseThrow().message();
                        String prefix = "Latest bounded observation JSON:\n";
                        int from = prompt.indexOf(prefix);
                        int to = prompt.indexOf("\nPrevious server step/reason:", from + prefix.length());
                        helper.assertTrue(from >= 0 && to > from && prompt.contains("surface_search_finished_choose_offered_action"),
                                "The new request must report the rejection");
                        var observation = JsonParser.parseString(prompt.substring(from + prefix.length(), to)).getAsJsonObject();
                        var suggestion = observation.getAsJsonObject("surface_search_next");
                        helper.assertTrue(suggestion != null && "available".equals(suggestion.get("status").getAsString()),
                                "The new request must contain an available action: " + observation);
                        var choice = suggestion.getAsJsonObject("action");
                        helper.assertTrue("prospect".equals(choice.get("action").getAsString()), "Expected the guarded dig option: " + choice);
                        complete.accept("{\"goal_id\":\"" + id + "\",\"subgoal\":\"prospect for iron\",\"action\":\"prospect\",\"x\":"
                                + choice.get("x").getAsInt() + ",\"y\":" + choice.get("y").getAsInt()
                                + ",\"z\":" + choice.get("z").getAsInt() + "}");
                    } catch (RuntimeException failure) {
                        transportFailure[0] = failure;
                        helper.runAfterDelay(1, () -> { throw failure; });
                    }
                }), "Could not bind scripted planner");
        helper.assertTrue(AgentGoalService.maybeStartFirstIngotCave(server, maid.getUUID(), id),
                "The server should start a short search with an available stone pickaxe");
        AgentGoal active = AgentGoalService.goalFor(server, maid.getUUID());
        helper.assertTrue(active.caveRoute().remainingSearchTicks() == AgentCaveRoute.SHORT_SEARCH_TICKS,
                "The short search should start with its configured budget");
        releasePhone(callback);
        sample(helper, maid, id, active.caveRoute().searchOrigin(), 0, requests, transportFailure);
    }

    @SuppressWarnings("unchecked")
    private static void unregisterOwner(net.minecraft.server.level.ServerPlayer owner) {
        try {
            var field = net.minecraft.server.players.PlayerList.class.getDeclaredField("playersByUUID");
            field.setAccessible(true);
            ((java.util.Map<java.util.UUID, net.minecraft.server.level.ServerPlayer>) field.get(owner.getServer().getPlayerList())).remove(owner.getUUID(), owner);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static void releasePhone(HuhuTalkChatCallback callback) {
        try {
            var release = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
            release.setAccessible(true);
            release.invoke(callback);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sample(GameTestHelper helper, EntityMaid maid, String id, BlockPos start, int furthest, int[] requests, RuntimeException[] transportFailure) {
        if (transportFailure[0] != null) throw transportFailure[0];
        var server = helper.getLevel().getServer();
        AgentGoal goal = AgentGoalService.goalFor(server, maid.getUUID());
        helper.assertTrue(goal != null && goal.id().equals(id) && goal.status() == AgentGoal.Status.ACTIVE,
                "The same goal should remain active: " + (goal == null ? "missing" : goal.statusReason()));
        BlockPos feet = maid.blockPosition();
        int extent = Math.max(furthest, Math.abs(feet.getX() - start.getX()));
        if (goal.caveRoute() != null) {
            helper.assertTrue(goal.caveRoute().searchOrigin().equals(start), "The search origin moved");
            helper.runAfterDelay(1, () -> sample(helper, maid, id, start, extent, requests, transportFailure));
            return;
        }
        helper.assertTrue(goal.prospectStair().surfaceSearchFinished() && extent >= 40,
                "Expected a real outward search before the handoff, extent=" + extent);
        if (goal.prospectStair().used() == 0) {
            helper.runAfterDelay(1, () -> sample(helper, maid, id, start, extent, requests, transportFailure));
            return;
        }
        helper.assertTrue(requests[0] == 2 && goal.prospectStair().surfaceSearchFinished(),
                "A second model choice must precede the real guarded dig");
        helper.succeed();
    }
}
