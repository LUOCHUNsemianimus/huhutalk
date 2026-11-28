package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Exercise a real cave action at a controlled water-edge landing and trace normal TLM recall. */
@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentCaveWaterRecoveryGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 600)
    public static void cancelledGoalNativeFollowCaller(GameTestHelper h) { new Trial(h, false, false).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 600)
    public static void caveSurfaceWaterLandingContinues(GameTestHelper h) { new Trial(h, true, false).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 600)
    public static void caveSurfaceWaterLandingWaitsForContact(GameTestHelper h) { new Trial(h, true, true).setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final boolean recover;
        final boolean airborneStart;
        final BlockPos origin;
        final BlockPos wet;
        final BlockPos target;
        ServerPlayer owner;
        ObservedMaid maid;
        HuhuTalkChatCallback callback;
        Vec3 ownerPosition;
        String goal;
        Object state;
        AgentCaveRouteAction cave;
        AgentNavigation action;
        BlockPos initialStand;
        int searchBudget;
        boolean observedAirborne;

        Trial(GameTestHelper h, boolean recover, boolean airborneStart) {
            this.h = h;
            this.recover = recover;
            this.airborneStart = airborneStart;
            origin = new BlockPos(840_000, 63, airborneStart ? 840_320 : recover ? 840_160 : 840_000);
            wet = origin.east(recover ? 86 : 80);
            target = wet.west();
        }

        void setup() {
            AgentGameTestCleanup cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> goal);
            ServerLevel level = h.getLevel();
            for (int x = (origin.getX() >> 4) - 1; x <= (wet.getX() >> 4) + 1; x++)
                for (int z = (origin.getZ() >> 4) - 1; z <= (origin.getZ() >> 4) + 1; z++) {
                    cleanup.forceChunk(x, z);
                    level.getChunk(x, z);
                }
            for (int x = -4; x <= 90; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -2, z), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(wet.below(), Blocks.WATER.defaultBlockState());
            level.setBlockAndUpdate(target.below(), Blocks.GRAVEL.defaultBlockState());
            h.runAfterDelay(5, this::spawn);
        }

        void spawn() {
            var level = h.getLevel();
            initialStand = recover ? target.west(5) : origin.east(2);
            owner = ProbeOwner.register(level);
            BlockPos ownerStart = recover ? initialStand.west(2) : origin;
            owner.setPos(ownerStart.getX() + .5, ownerStart.getY(), ownerStart.getZ() + .5);
            ownerPosition = owner.position();
            maid = new ObservedMaid(level);
            maid.setPos(initialStand.getX() + .5, initialStand.getY() + .025, initialStand.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setHomeModeEnable(false);
            if (recover) maid.setOrderedToSit(true);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI required");
            if (recover) {
                h.runAfterDelay(1, () -> awaitDryStart(60));
            } else {
                begin();
            }
        }

        void awaitDryStart(int left) {
            if (maid.onGround() && maid.blockPosition().equals(initialStand)) {
                maid.setOrderedToSit(false);
                begin();
                return;
            }
            h.assertTrue(left > 0, "Dry start did not settle at " + initialStand + ", actual " + maid.position());
            h.runAfterDelay(1, () -> awaitDryStart(left - 1));
        }

        void begin() {
            var level = h.getLevel();
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("寻找矿洞并撤离");
            var begun = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal rejected " + begun);
            goal = begun.get("goal_id").getAsString();
            var actual = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            h.assertTrue(actual != null && actual.caveRoute() != null && !actual.status().terminal(), "Real active cave goal required");
            if (recover) {
                startSurfaceLeg(level, actual);
                return;
            }
            var cancelled = JsonParser.parseString(AgentGoalService.cancel(callback, goal)).getAsJsonObject();
            h.assertTrue(cancelled.get("ok").getAsBoolean(), "Goal cancellation failed " + cancelled);
            actual = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            h.assertTrue(actual != null && actual.status() == AgentGoal.Status.CANCELLED, "Goal was not cancelled");
            // Controlled placement, not a production navigation or teleport receipt.
            maid.setPos(wet.getX() + .5, wet.getY(), wet.getZ() + .5);
            maid.setDeltaMovement(0, 0, 0);
            h.assertTrue(maid.distanceTo(owner) > 70 && level.getFluidState(wet.below()).isSource(), "Far shallow-water geometry required");
            System.out.println("[CaveWater] test placement tick=" + level.getGameTime() + " feet=" + maid.blockPosition()
                    + " y=" + maid.getY() + " below=" + level.getFluidState(wet.below()) + " owner=" + ownerPosition
                    + " cancelledGoal=" + goal + " no owner movement, item recall, or chunk unload");
            h.runAfterDelay(1, () -> sample(400));
        }

        void startSurfaceLeg(ServerLevel level, AgentGoal actual) {
            searchBudget = actual.caveRoute().remainingSearchTicks();
            try {
                var release = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                release.setAccessible(true);
                release.invoke(callback);
                var existing = AgentGoalService.class.getDeclaredMethod("existingState", MinecraftServer.class);
                existing.setAccessible(true);
                state = existing.invoke(null, level.getServer());
                cave = stateEntry("caveActions", AgentCaveRouteAction.class);
                var dispatch = AgentGoalService.class.getDeclaredMethod("startSurfaceCaveScout", state.getClass(),
                        ServerLevel.class, EntityMaid.class, AgentGoal.class, AgentCaveRouteAction.class, List.class, long.class);
                dispatch.setAccessible(true);
                h.assertTrue(Boolean.TRUE.equals(dispatch.invoke(null, state, level, maid, actual, cave,
                        List.of(target), level.getGameTime())), "Production surface leg was not dispatched");
                action = stateEntry("actions", AgentNavigation.class);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
            h.assertTrue(cave.surfaceMove && action.ownsWalkTarget(maid) && action.actionId().equals(cave.actionId),
                    "Expected a real work-walk surface action");
            // Recreate the sampled end of the Brain leg. Production ticks own all recovery and settlement from here.
            owner.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            ownerPosition = owner.position();
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getBrain().eraseMemory(MemoryModuleType.PATH);
            maid.getNavigation().stop();
            maid.setPos(wet.getX() + .1, wet.getY() + (airborneStart ? .5 : 0), wet.getZ() + .5);
            if (airborneStart) maid.setOnGround(false);
            maid.setDeltaMovement(0, -.04, 0);
            cave.landingStart = level.getGameTime();
            cave.observedDescent = true;
            h.assertTrue(maid.blockPosition().equals(wet) && level.getFluidState(wet.below()).isSource()
                    && !AgentScoutObservation.isUsableStand(level, wet), "Wet feet above source without safe footing required");
            h.runAfterDelay(1, () -> sampleRecovery(180));
        }

        <T> T stateEntry(String name, Class<T> type) {
            try {
                var field = state.getClass().getDeclaredField(name);
                field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(state)).get(maid.getUUID()));
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }

        void sampleRecovery(int left) {
            var level = h.getLevel();
            var current = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            long now = level.getGameTime();
            h.assertTrue(current != null && current.id().equals(goal) && current.status() == AgentGoal.Status.ACTIVE,
                    "Surface leg ended the goal " + (current == null ? "missing" : current.statusReason())
                            + ": " + action.toJson(now));
            h.assertTrue(current.caveRoute().remainingSearchTicks() <= searchBudget && maid.calls == 0
                    && maid.distanceTo(owner) > 70 && owner.position().equals(ownerPosition), "Budget or owner-follow changed");
            if (airborneStart && !maid.onGround() && !maid.isInWater() && maid.blockPosition().equals(wet)) {
                observedAirborne = true;
                h.assertTrue(action.running() && !action.hasNativeRecovery(),
                        "Recovery used an attempt before ground or water contact: " + action.toJson(now));
            }
            BlockPos confirmed = current.caveRoute().route().getLast();
            if (!action.running() && !confirmed.equals(initialStand)) {
                h.assertTrue(action.surfaceSwim() && action.toJson(now).contains("surface_landing_recovered")
                        && AgentScoutObservation.isUsableStand(level, confirmed) && confirmed.distSqr(wet) <= 3
                        && current.caveRoute().phase() == AgentCaveRoute.Phase.SEARCHING
                        && current.caveRoute().remainingSearchTicks() < searchBudget
                        && (!airborneStart || observedAirborne),
                        "Expected the same surface action to confirm a real shore and continue: " + action.toJson(now));
                System.out.println("[CaveWater] recovered goal=" + goal + " action=" + action.actionId()
                        + " shore=" + confirmed + " budget=" + current.caveRoute().remainingSearchTicks()
                        + "/" + searchBudget + " receipt=" + action.toJson(now));
                h.succeed();
                return;
            }
            h.assertTrue(left > 0, "No confirmed shore: " + action.toJson(now) + " feet=" + maid.position());
            h.runAfterDelay(1, () -> sampleRecovery(left - 1));
        }

        void sample(int left) {
            h.assertTrue(owner.position().equals(ownerPosition) && !maid.isNoAi() && maid.isAlive(), "Owner or maid changed");
            if (maid.success) {
                h.assertTrue(maid.calls > 0 && maid.caller != null && maid.distanceTo(owner) < 70,
                        "Native teleport did not move to owner");
                System.out.println("[CaveWater] positive control completed tick=" + h.getLevel().getGameTime()
                        + " caller=" + maid.caller + " goal=" + AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID()).status());
                h.succeed();
                return;
            }
            h.assertTrue(left > 0, "Native follow teleport not observed; calls=" + maid.calls + " pos=" + maid.position());
            h.runAfterDelay(1, () -> sample(left - 1));
        }
    }

    private static final class ObservedMaid extends EntityMaid {
        int calls;
        boolean success;
        String caller;
        ObservedMaid(ServerLevel level) { super(level); }

        @Override public boolean teleportToOwner(LivingEntity owner) {
            calls++;
            caller = StackWalker.getInstance().walk(frames -> frames.skip(1)
                    .map(frame -> frame.getClassName() + "#" + frame.getMethodName()).findFirst().orElse("unknown"));
            var server = ((ServerLevel) level()).getServer();
            var goal = AgentGoalService.goalFor(server, getUUID());
            System.out.println("[CaveWater] teleport before tick=" + level().getGameTime() + " caller=" + caller
                    + " pos=" + position() + " feet=" + blockPosition() + " onGround=" + onGround()
                    + " inWater=" + isInWater() + " touching=" + AgentFluidEgress.touching((ServerLevel) level(), this)
                    + " feetFluid=" + level().getFluidState(blockPosition()) + " belowFluid=" + level().getFluidState(blockPosition().below())
                    + " underwater=" + isUnderWater() + " breathing=" + getSwimManager().isGoingToBreath()
                    + " goal=" + (goal == null ? "none" : goal.status()) + " ownerDistance=" + distanceTo(owner));
            boolean result = super.teleportToOwner(owner);
            success |= result;
            System.out.println("[CaveWater] teleport after tick=" + level().getGameTime() + " result=" + result
                    + " pos=" + position() + " feet=" + blockPosition());
            return result;
        }
    }
}
