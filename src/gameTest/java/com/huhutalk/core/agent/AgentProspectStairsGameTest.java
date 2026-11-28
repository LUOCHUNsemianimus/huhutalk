package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentProspectStairsGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 510)
    public static void oneProspectStairsCallCompletesThreeSteps(GameTestHelper helper) {
        new Trial(helper, Mode.COMPLETE).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 510)
    public static void prospectStairsCancelDoesNotCountAnUnconfirmedStep(GameTestHelper helper) {
        new Trial(helper, Mode.CANCEL).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 510)
    public static void prospectStairsStopsBeforeToolBreaks(GameTestHelper helper) {
        new Trial(helper, Mode.WORN).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 510)
    public static void prospectStairsUsesAnExistingBackpackPick(GameTestHelper helper) {
        new Trial(helper, Mode.BACKPACK).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 510)
    public static void prospectStairsSelectsGoodSameIdSlot(GameTestHelper helper) {
        new Trial(helper, Mode.SAME_ID).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 650)
    public static void fourthStairRecoversAndContinues(GameTestHelper helper) {
        new Trial(helper, Mode.CLEARANCE).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 650)
    public static void openedWetTransitionReroutesFromTheConfirmedStep(GameTestHelper helper) {
        new Trial(helper, Mode.WET_TRANSITION).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 710)
    public static void finishedSurfaceSearchLeavesProtectedAreaAndDigs(GameTestHelper helper) {
        new Trial(helper, Mode.SURFACE_EGRESS).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 510)
    public static void mixedDirtAndStoneStairsUsePickaxe(GameTestHelper helper) {
        new Trial(helper, Mode.MIXED).setup();
    }

    private enum Mode { MIXED, COMPLETE, CANCEL, WORN, BACKPACK, SAME_ID, CLEARANCE, WET_TRANSITION, SURFACE_EGRESS }

    private static final class Trial {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final BlockPos entrance;
        private final Mode mode;
        private ServerPlayer owner;
        private EntityMaid maid;
        private HuhuTalkChatCallback callback;
        private String id;
        private BlockPos orderOrigin;
        private int planningAtBatchStart;

        Trial(GameTestHelper helper, Mode mode) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.mode = mode;
            entrance = new BlockPos(881_608, 64, 881_608 + 128 * mode.ordinal());
        }

        void setup() {
            long prepStart = System.nanoTime();
            var cleanup = new AgentGameTestCleanup(helper, () -> owner, () -> maid, () -> callback, () -> id);
            // The owner starts at most 40 blocks west; terrain and egress fit through east chunk +1.
            for (int dx = -2; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                int x = (entrance.getX() >> 4) + dx;
                int z = (entrance.getZ() >> 4) + dz;
                cleanup.forceChunk(x, z);
                level.getChunk(x, z);
            }
            long chunksDone = System.nanoTime();
            int east = mode == Mode.SURFACE_EGRESS ? 22 : 7;
            for (int x = -7; x <= east; x++) for (int z = -7; z <= 7; z++) for (int y = -7; y <= 3; y++) {
                var block = y < 0 ? Blocks.STONE : Blocks.AIR;
                if (transitionTerrain() && y >= -3 && y < 0) {
                    block = y == -1 ? Blocks.GRASS_BLOCK : Blocks.DIRT;
                }
                level.setBlock(entrance.offset(x, y, z), block.defaultBlockState(), 2);
            }
            if (mode == Mode.MIXED) {
                level.setBlock(entrance.east().below(), Blocks.DIRT.defaultBlockState(), 2);
                level.setBlock(entrance.east(), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
            }
            if (mode == Mode.WET_TRANSITION) {
                level.setBlock(entrance.east(4).below(2).south(), Blocks.WATER.defaultBlockState(), 2);
            }
            System.out.println("[ProspectStairs] preparation mode=" + mode + " chunks=12 chunkMs="
                    + (chunksDone - prepStart) / 1_000_000 + " terrainMs=" + (System.nanoTime() - chunksDone) / 1_000_000);
            owner = ProbeOwner.register(level);
            owner.setPos(entrance.getX() - 1.5, entrance.getY(), entrance.getZ() + .5);
            maid = new EntityMaid(level);
            maid.setPos(entrance.getX() + .5, entrance.getY() + .02, entrance.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            ItemStack pick = new ItemStack(Items.STONE_PICKAXE);
            if (mode == Mode.WORN) pick.setDamageValue(pick.getMaxDamage() - 1);
            maid.setItemSlot(EquipmentSlot.MAINHAND, (mode == Mode.BACKPACK || mode == Mode.SAME_ID) ? new ItemStack(Items.STONE_AXE) : pick);
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.OAK_PLANKS, 8), false);
            if (mode == Mode.BACKPACK) maid.getAvailableBackpackInv().insertItem(1, pick, false);
            if (mode == Mode.SAME_ID) {
                ItemStack worn = new ItemStack(Items.STONE_PICKAXE);
                worn.setDamageValue(worn.getMaxDamage() - 1);
                maid.getAvailableBackpackInv().insertItem(1, worn, false);
                maid.getAvailableBackpackInv().insertItem(2, pick, false);
            }
            if (transitionTerrain()) maid.getAvailableBackpackInv().insertItem(2, new ItemStack(Items.WOODEN_SHOVEL), false);
            helper.assertTrue(level.addFreshEntity(maid), "Could not spawn the test maid");
            awaitGround(80);
        }

        private void awaitGround(int remaining) {
            if (!maid.onGround() || !entrance.equals(maid.blockPosition())) {
                helper.assertTrue(remaining > 0, "Fixture must begin on the entrance");
                helper.runAfterDelay(1, () -> awaitGround(remaining - 1));
                return;
            }
            double distance = mode == Mode.SURFACE_EGRESS ? 27.5 : 39.5;
            owner.setPos(entrance.getX() - distance, entrance.getY(), entrance.getZ() + .5);
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("帮我收集1个铁锭");
            var begun = parse(AgentGoalService.begin(callback));
            helper.assertTrue(begun.get("ok").getAsBoolean(), begun.toString());
            id = begun.get("goal_id").getAsString();
            assumeCompletedSurfaceSearch();
            if (mode == Mode.SURFACE_EGRESS) {
                var goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
                orderOrigin = goal.origin().position();
                helper.assertTrue(!AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), entrance).allowed(),
                        "Fixture must begin in the order's protected area");
                System.out.println("[ProspectStairs] egress preflight origin=" + orderOrigin + " feet=" + maid.position()
                        + " observation=" + AgentGoalService.observe(callback));
                releasePhone();
                AgentDecisionLoop.resumeAfterCave(level.getServer(), goal, maid);
                helper.runAfterDelay(1, () -> awaitEgress(400));
                return;
            }
            if (transitionTerrain()) {
                BlockPos first = entrance.east().below();
                var result = AgentGoalService.prospectForGoal(level.getServer(), maid.getUUID(), id,
                        first.getX(), first.getY(), first.getZ());
                helper.assertTrue(result.ok() && result.navigation() != null && result.navigation().ok(),
                        "Expected a real first step to fix the starting direction: " + result.reason());
                startAfterFirst(first, 120);
                return;
            }
            startBatch();
        }

        private void startAfterFirst(BlockPos first, int left) {
            if (maid.onGround() && first.equals(maid.blockPosition())
                    && !AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), id)) {
                startBatch();
                return;
            }
            helper.assertTrue(left > 0, "First exact stair did not arrive");
            helper.runAfterDelay(1, () -> startAfterFirst(first, left - 1));
        }

        private void startBatch() {
            int steps = transitionTerrain() ? 4 : 3;
            var accepted = parse(AgentGoalService.prospectStairs(callback, id, steps));
            helper.assertTrue(accepted.get("ok").getAsBoolean() && "running".equals(text(accepted, "status")),
                    "Phone entry must accept one batch: " + accepted);
            var duplicate = parse(AgentGoalService.prospectStairs(callback, id, 3));
            helper.assertTrue(!duplicate.get("ok").getAsBoolean(), "A second batch must be refused");
            releasePhone();
            helper.runAfterDelay(1, this::observe);
        }

        private void releasePhone() {
            try {
                var release = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                release.setAccessible(true);
                release.invoke(callback);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private void awaitEgress(int remaining) {
            var server = level.getServer();
            var goal = AgentGoalService.goalFor(server, maid.getUUID());
            if (remaining % 40 == 0 || remaining == 1) {
                System.out.println("[ProspectStairs] egress remaining=" + remaining + " origin=" + orderOrigin
                        + " feet=" + maid.position() + " guard="
                        + AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), maid.blockPosition())
                        + " planner=" + AgentDecisionLoop.statusFor(server, maid.getUUID(), id)
                        + " runningNavigation=" + AgentGoalService.hasRunningNavigation(server, maid.getUUID(), id)
                        + " nativePath=" + maid.getNavigation().getPath()
                        + " brainPath=" + maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.PATH)
                        + " observation=" + AgentGoalService.observe(callback));
            }
            // Supply the existing stair request once the normal background loop has moved.
            if (maid.onGround() && !AgentGoalService.hasRunningNavigation(server, maid.getUUID(), id)
                    && AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), maid.blockPosition()).allowed()) {
                BlockPos outside = maid.blockPosition();
                var planner = AgentDecisionLoop.statusFor(server, maid.getUUID(), id);
                planningAtBatchStart = planner == null ? 0 : planner.planningRequests();
                var accepted = AgentGoalService.prospectStairsForGoal(server, maid.getUUID(), id, 1);
                helper.assertTrue(accepted.ok(), "Prospect batch did not start after egress: " + accepted.reason());
                System.out.println("[ProspectStairs] egress order=" + orderOrigin + " initial=" + entrance
                        + " landed=" + outside);
                helper.runAfterDelay(1, this::observe);
                return;
            }
            helper.assertTrue(remaining > 0, "No actual egress from " + orderOrigin + ", feet " + maid.blockPosition());
            helper.runAfterDelay(1, () -> awaitEgress(remaining - 1));
        }
        @SuppressWarnings("unchecked")
        private void assumeCompletedSurfaceSearch() {
            try {
                var method = AgentGoalService.class.getDeclaredMethod("existingState", net.minecraft.server.MinecraftServer.class);
                method.setAccessible(true);
                Object state = method.invoke(null, level.getServer());
                var field = state.getClass().getDeclaredField("goals");
                field.setAccessible(true);
                var goals = (Map<UUID, AgentGoal>) field.get(state);
                AgentGoal goal = goals.get(maid.getUUID());
                goals.put(maid.getUUID(), goal.withProspectStair(goal.prospectStair().afterSurfaceSearch()));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private void observe() {
            var server = level.getServer();
            AgentGoal goal = AgentGoalService.goalFor(server, maid.getUUID());
            JsonObject batch = parse(AgentGoalService.prospectStairsSummary(server, goal));
            int confirmed = batch.get("confirmed").getAsInt();
            int used = batch.get("blocks_used").getAsInt();
            if ("running".equals(text(batch, "status"))) {
                var planner = AgentDecisionLoop.statusFor(server, maid.getUUID(), id);
                helper.assertTrue(planner == null || planner.planningRequests() == planningAtBatchStart,
                        "The background planner ran while the batch owned its steps");
                if (mode == Mode.CANCEL && batch.has("pending_stand")) {
                    helper.assertTrue(confirmed == 0 && used > 0, "Opened step was counted before landing");
                    helper.assertTrue(parse(AgentGoalService.cancel(callback, id)).get("ok").getAsBoolean(),
                            "Owner cancellation failed");
                    helper.runAfterDelay(10, () -> finishCancelled(used));
                } else {
                    helper.runAfterDelay(1, this::observe);
                }
                return;
            }
            if (mode == Mode.SURFACE_EGRESS) {
                var stair = goal.prospectStair();
                helper.assertTrue("completed".equals(text(batch, "status")) && confirmed == 1 && used > 0
                                && maid.onGround() && maid.blockPosition().equals(stair.nextStand())
                                && AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), stair.entrance()).allowed()
                                && level.getBlockState(entrance.below()).is(Blocks.STONE),
                        "Expected a real dig and safe arrival outside the protected area: " + batch);
            } else if (mode == Mode.WET_TRANSITION) {
                var stair = goal.prospectStair();
                BlockPos third = entrance.east(3).below(3);
                BlockPos wet = entrance.east(4).below(4);
                helper.assertTrue("completed".equals(text(batch, "status")) && confirmed == 4
                        && batch.get("reroutes").getAsInt() == 1 && stair.abandonedStands().equals(List.of(wet))
                        && stair.steps().get(2).equals(third) && !stair.steps().get(3).equals(wet)
                        && maid.onGround() && maid.blockPosition().equals(stair.nextStand()),
                        "Expected the same batch to turn and walk past the unsafe fourth step: " + batch + " " + stair.toJson());
                helper.assertTrue(level.getBlockState(wet).isAir() && level.getBlockState(wet.above(2)).is(Blocks.DIRT)
                        && AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), wet.below())
                        && level.getBlockState(wet.below()).isSolid() && level.getFluidState(wet.above(2).south()).isSource(),
                        "The exposed branch, sealed water and protected support must remain accounted for");
            } else if (mode == Mode.CLEARANCE) {
                var stair = goal.prospectStair();
                BlockPos third = entrance.east(3).below(3);
                BlockPos fourth = entrance.east(4).below(4);
                BlockPos fifth = entrance.east(5).below(5);
                helper.assertTrue("completed".equals(text(batch, "status")) && confirmed == 4
                        && stair.clearanceRecoveryStands().containsAll(List.of(third, fourth))
                        && stair.steps().get(3).equals(fourth) && maid.onGround() && maid.blockPosition().equals(fifth),
                        "Expected recovery on two consecutive edges and automatic travel past the fourth step: "
                                + batch + " " + stair.toJson());
                helper.assertTrue(level.getBlockState(third.below()).isSolid()
                        && level.getBlockState(fourth.below()).isSolid()
                        && AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), fourth.below())
                        && level.getBlockState(fourth.above(2)).isAir(),
                        "Only the transition block should be cleared; the return support must stay protected");
            } else if (mode == Mode.MIXED || mode == Mode.COMPLETE || mode == Mode.BACKPACK || mode == Mode.SAME_ID) {
                helper.assertTrue("completed".equals(text(batch, "status")) && confirmed == 3 && used >= 3
                        && goal.prospectStair().steps().size() == 3 && maid.onGround()
                        && maid.blockPosition().equals(goal.prospectStair().nextStand()),
                        "Expected three real arrivals from one call: " + batch + " " + goal.prospectStair().toJson());
                if (mode == Mode.MIXED) helper.assertTrue(level.getBlockState(entrance.east().below()).isAir()
                        && level.getBlockState(entrance.east()).isAir()
                        && level.getBlockState(entrance.east(2).below(2)).isAir()
                        && maid.getMainHandItem().getDamageValue() > 0,
                        "Mixed dirt/grass and stone must actually be broken with pickaxe wear");
                if (mode == Mode.SAME_ID) helper.assertTrue(maid.getMainHandItem().is(Items.STONE_PICKAXE)
                        && maid.getMainHandItem().getDamageValue() > 0
                        && maid.getAvailableBackpackInv().getStackInSlot(1).getDamageValue() == pickMaxDamageMinusOne(),
                        "The good same-ID pick must be used while the worn one remains in slot 1");
                if (mode == Mode.BACKPACK) helper.assertTrue(maid.getMainHandItem().is(Items.STONE_PICKAXE)
                        && maid.getAvailableBackpackInv().getStackInSlot(1).is(Items.STONE_AXE),
                        "The existing backpack pick must swap with the original held axe");
            } else {
                helper.assertTrue(mode == Mode.WORN && "blocked".equals(text(batch, "status"))
                        && "tool_durability_low".equals(text(batch, "reason")) && confirmed == 0 && used == 0
                        && maid.getMainHandItem().getDamageValue() == maid.getMainHandItem().getMaxDamage() - 1,
                        "A worn pick must stop before any break: " + batch);
            }
            System.out.println("[ProspectStairs] " + mode + " " + batch);
            if (mode == Mode.SURFACE_EGRESS) AgentGoalService.cancel(callback, id);
            helper.succeed();
        }

        private int pickMaxDamageMinusOne() { return new ItemStack(Items.STONE_PICKAXE).getMaxDamage() - 1; }

        private boolean transitionTerrain() {
            return mode == Mode.CLEARANCE || mode == Mode.WET_TRANSITION;
        }

        private void finishCancelled(int spent) {
            var goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            var batch = parse(AgentGoalService.prospectStairsSummary(level.getServer(), goal));
            helper.assertTrue("cancelled".equals(text(batch, "status")) && batch.get("confirmed").getAsInt() == 0
                    && batch.get("blocks_used").getAsInt() == spent && goal.prospectStair().used() == spent,
                    "Cancellation must leave real edits accounted for: " + batch);
            System.out.println("[ProspectStairs] CANCEL " + batch);
            helper.succeed();
        }
    }

    private static JsonObject parse(String value) {
        return JsonParser.parseString(value).getAsJsonObject();
    }

    private static String text(JsonObject value, String key) {
        return value.get(key).getAsString();
    }
}
