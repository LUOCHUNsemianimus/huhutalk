package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentWalkTargetOwnershipGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void samePositionReplacementSurvivesCancel(GameTestHelper h) {
        new Trial(h, false, 832_000).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void ownedTargetIsReleased(GameTestHelper h) {
        new Trial(h, true, 832_128).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void ownerMemoryDoesNotClaimExternalPath(GameTestHelper h) {
        new Trial(h, false, 832_256, true).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void emptyTargetDoesNotClaimExternalPath(GameTestHelper h) {
        new Trial(h, false, 832_384, false, true).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void retainedTargetDoesNotClaimExternalPath(GameTestHelper h) {
        new Trial(h, false, 832_512, false, true, true).setup();
    }

    private static final class Trial {
        final GameTestHelper h;
        final boolean owned;
        final boolean ownerMemory;
        final boolean emptyTarget;
        final boolean retainTarget;
        final BlockPos origin, target;
        EntityMaid maid;
        ServerPlayer owner;
        HuhuTalkChatCallback callback;
        String goalId;
        net.minecraft.resources.ResourceLocation previousTask;
        Vec3 previous;
        int stable;

        Trial(GameTestHelper h, boolean owned, int x) {
            this(h, owned, x, false);
        }

        Trial(GameTestHelper h, boolean owned, int x, boolean ownerMemory) {
            this(h, owned, x, ownerMemory, false);
        }

        Trial(GameTestHelper h, boolean owned, int x, boolean ownerMemory, boolean emptyTarget) {
            this(h, owned, x, ownerMemory, emptyTarget, false);
        }

        Trial(GameTestHelper h, boolean owned, int x, boolean ownerMemory, boolean emptyTarget, boolean retainTarget) {
            this.h = h;
            this.emptyTarget = emptyTarget;
            this.retainTarget = retainTarget;
            this.ownerMemory = ownerMemory;
            this.owned = owned;
            origin = new BlockPos(x, 250, 832_000);
            target = origin.east(12);
        }

        void setup() {
            AgentGameTestCleanup cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> goalId);
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                cleanup.forceChunk(x, z);
                level.getChunk(x, z);
            }
            for (int x = -4; x <= 16; x++) for (int z = -7; z <= 7; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y <= 4; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            h.runAfterDelay(5, this::spawn);
        }

        void spawn() {
            var level = h.getLevel();
            owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - 1.5, origin.getY(), origin.getZ() + 3.5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY() + .025, origin.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setHomeModeEnable(false);
            maid.setOrderedToSit(true);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI required");
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            h.runAfterDelay(1, () -> awaitStart(40));
        }

        void awaitStart(int left) {
            Vec3 now = maid.position();
            boolean ready = maid.onGround() && !maid.isInWater() && maid.blockPosition().equals(origin)
                    && AgentScoutObservation.isUsableStand(h.getLevel(), origin)
                    && AgentScoutObservation.isUsableStand(h.getLevel(), target);
            stable = ready && previous != null && now.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = now;
            if (stable < 2) {
                h.assertTrue(left > 0, "Stable dry start unavailable " + now);
                h.runAfterDelay(1, () -> awaitStart(left - 1));
                return;
            }
            maid.setOrderedToSit(false);
            var server = h.getLevel().getServer();
            previousTask = maid.getTask().getUid();
            callback.enableAgentGoal(owned ? "帮我收集2个圆石" : "寻找矿洞并撤离");
            var begun = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goalId = begun.get("goal_id").getAsString();
            var goal = AgentGoalService.goalFor(server, maid.getUUID());
            h.assertTrue(goal != null && !AgentGoalService.isSingleIronIngotGoal(goal), "Non-iron goal required");
            if (owned) {
                maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                AgentWorkWalk.setTarget(server, maid, goal, target, false);
                var work = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
                h.assertTrue(work != null && target.equals(work.getTarget().currentBlockPosition()), "Work target missing");
                AgentWorkWalk.release(server, maid.getUUID(), maid);
                h.assertTrue(maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty(), "Owned target was not cleared");
                h.succeed();
                return;
            }
            var attempt = AgentGoalService.navigateForGoal(server, maid.getUUID(), goalId,
                    target.getX(), target.getY(), target.getZ());
            h.assertTrue(attempt.ok(), "Navigation rejected " + attempt.reason());
            AgentNavigation action = activeAction();
            WalkTarget work = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
            h.assertTrue(goal.caveRoute() != null && action != null && action.running() && action.usesWalkTarget()
                    && action.ownsWalkTarget(maid) && work != null
                    && target.equals(work.getTarget().currentBlockPosition()), "Production work action missing");
            h.runAfterDelay(1, () -> awaitMoving(120, action, work));
        }

        void awaitMoving(int left, AgentNavigation action, WalkTarget work) {
            var level = h.getLevel();
            var nav = maid.getNavigation();
            Path path = nav.getPath();
            Path brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
            h.assertTrue(activeAction() == action && action.running() && action.usesWalkTarget()
                    && action.ownsWalkTarget(maid), "Production work action changed before cancellation");
            if (path == null || brainPath != path || nav.isDone() || maid.getX() <= origin.getX() + 1.2) {
                h.assertTrue(left > 0, "Brain-driven work path or movement unavailable");
                h.runAfterDelay(1, () -> awaitMoving(left - 1, action, work));
                return;
            }
            h.assertTrue(maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == work
                    && target.equals(path.getTarget()), "Brain work target and path differ");
            if (ownerMemory) {
                var cancelled = JsonParser.parseString(AgentGoalService.cancel(callback, goalId)).getAsJsonObject();
                h.assertTrue(cancelled.get("ok").getAsBoolean(), "Cancellation failed " + cancelled);
                assertCancelled(action);
                var follow = new WalkTarget(new EntityTracker(owner, false), 1.0F, 1);
                maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, follow);
                Path external = nav.createPath(target, 0);
                h.assertTrue(external != null && nav.moveTo(external, 1.0), "External path unavailable");
                external = nav.getPath();
                h.assertTrue(external != null && !nav.isDone() && target.equals(external.getTarget())
                        && !target.equals(owner.blockPosition()), "Independent external path required");
                var access = (NativePathObservationAccess) nav;
                long writes = access.huhutalk$pathWriteCount();
                Path brainBefore = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
                Vec3 start = maid.position();
                AgentAutonomousWork.reconcile(maid);
                assertCancelled(action);
                h.assertTrue(maid.getTask() == TaskAutonomousWork.INSTANCE && maid.getNavigation() == nav
                        && nav.getPath() == external && !nav.isDone()
                        && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == follow
                        && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == brainBefore
                        && access.huhutalk$pathWriteCount() == writes,
                        "Reconcile changed independent active navigation");
                h.runAfterDelay(1, () -> observeOwnerMemory(action, start, 1));
                return;
            }
            if (emptyTarget) {
                if (!retainTarget) {
                    maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                }
                BlockPos externalDestination = target.south(3);
                Path externalPath = nav.createPath(externalDestination, 0);
                h.assertTrue(externalPath != null && nav.moveTo(externalPath, 1.0), "External path unavailable");
                externalPath = nav.getPath();
                h.assertTrue(externalPath != null && externalPath != path && !nav.isDone()
                        && externalDestination.equals(externalPath.getTarget()), "Independent active path required");
                maid.getBrain().setMemory(MemoryModuleType.PATH, externalPath);
                h.assertTrue(!retainTarget || maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == work,
                        "Original work target must remain until cancellation");
                var access = (NativePathObservationAccess) nav;
                long writes = access.huhutalk$pathWriteCount();
                long tick = level.getGameTime();
                Vec3 start = maid.position();
                var cancelled = JsonParser.parseString(AgentGoalService.cancel(callback, goalId)).getAsJsonObject();
                h.assertTrue(cancelled.get("ok").getAsBoolean(), "Cancellation failed " + cancelled);
                assertCancelled(action);
                h.assertTrue(level.getGameTime() == tick && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                        && nav.getPath() == externalPath && !nav.isDone()
                        && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == externalPath
                        && access.huhutalk$pathWriteCount() == writes,
                        "Same-tick cancellation changed independent path");
                System.out.println("[WalkOwnership] empty target cancel tick=" + tick + " path="
                        + System.identityHashCode(externalPath) + " writes=" + writes + " start=" + start);
                WalkTarget external = new WalkTarget(externalDestination, 1.0F, 1);
                maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, external);
                System.out.println("[WalkOwnership] external controller installed WALK_TARGET after same-tick assertions");
                h.runAfterDelay(1, () -> observeExternal(action, external, start, 1, externalDestination));
                return;
            }
            WalkTarget external = new WalkTarget(target, 1.0F, 1);
            maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, external);
            var access = (NativePathObservationAccess) nav;
            long writes = access.huhutalk$pathWriteCount();
            long tick = level.getGameTime();
            Vec3 start = maid.position();
            var cancelled = JsonParser.parseString(AgentGoalService.cancel(callback, goalId)).getAsJsonObject();
            h.assertTrue(cancelled.get("ok").getAsBoolean(), "Cancellation failed " + cancelled);
            assertCancelled(action);
            h.assertTrue(level.getGameTime() == tick && external != work
                    && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == external
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null) == brainPath
                    && nav.getPath() == path && access.huhutalk$pathWriteCount() == writes,
                    "Same-tick cancellation changed external target or existing path");
            System.out.println("[WalkOwnership] cancel tick=" + tick + " work=" + System.identityHashCode(work)
                    + " external=" + System.identityHashCode(external) + " path=" + System.identityHashCode(path)
                    + " writes=" + writes + " start=" + start);
            h.runAfterDelay(1, () -> observeExternal(action, external, start, 1, target));
        }

        void observeExternal(AgentNavigation action, WalkTarget external, Vec3 start, int elapsed, BlockPos destination) {
            var nav = maid.getNavigation();
            Path path = nav.getPath();
            Path brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
            WalkTarget current = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
            assertCancelled(action);
            System.out.println("[WalkOwnership] after=" + elapsed + " target=" + System.identityHashCode(current)
                    + " path=" + System.identityHashCode(path) + " brainPath=" + System.identityHashCode(brainPath)
                    + " writes=" + ((NativePathObservationAccess) nav).huhutalk$pathWriteCount()
                    + " position=" + maid.position());
            h.assertTrue(current == external && path != null && brainPath == path
                    && destination.equals(path.getTarget()) && !nav.isDone(),
                    "Continued external Brain navigation cannot be established at tick " + elapsed);
            if (elapsed < 2) {
                h.runAfterDelay(1, () -> observeExternal(action, external, start, elapsed + 1, destination));
                return;
            }
            h.assertTrue(maid.position().distanceToSqr(start) > .0001 && maid.getX() > start.x,
                    "External navigation did not move toward target: " + maid.position());
            h.assertTrue(maid.getTask() == TaskAutonomousWork.INSTANCE, "Original task restored while external navigation was active");
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getBrain().eraseMemory(MemoryModuleType.PATH);
            nav.stop();
            h.runAfterDelay(1, () -> awaitRestored(action, 20));
        }

        void observeOwnerMemory(AgentNavigation action, Vec3 start, int elapsed) {
            assertCancelled(action);
            var nav = maid.getNavigation();
            System.out.println("[WalkOwnership] owner memory after=" + elapsed + " path="
                    + System.identityHashCode(nav.getPath()) + " writes="
                    + ((NativePathObservationAccess) nav).huhutalk$pathWriteCount() + " position=" + maid.position());
            if (elapsed < 2) {
                h.runAfterDelay(1, () -> observeOwnerMemory(action, start, elapsed + 1));
                return;
            }
            h.assertTrue(maid.position().distanceToSqr(start) > .0001, "Navigation did not continue moving");
            h.assertTrue(maid.getTask() == TaskAutonomousWork.INSTANCE, "Task restored during active navigation");
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getBrain().eraseMemory(MemoryModuleType.PATH);
            nav.stop();
            h.runAfterDelay(1, () -> awaitRestored(action, 20));
        }

        void awaitRestored(AgentNavigation action, int left) {
            assertCancelled(action);
            if (!maid.getTask().getUid().equals(previousTask)) {
                h.assertTrue(left > 0, "Original task was not restored after external navigation released");
                h.runAfterDelay(1, () -> awaitRestored(action, left - 1));
                return;
            }
            h.succeed();
        }

        void assertCancelled(AgentNavigation action) {
            var server = h.getLevel().getServer();
            var goal = AgentGoalService.goalFor(server, maid.getUUID());
            h.assertTrue(action.status() == AgentNavigation.Status.CANCELLED
                    && goal != null && goal.id().equals(goalId) && goal.status() == AgentGoal.Status.CANCELLED
                    && !AgentGoalService.hasRunningNavigation(server, maid.getUUID(), goalId),
                    "Original action or goal is not cancelled");
        }

        AgentNavigation activeAction() {
            try {
                var method = AgentGoalService.class.getDeclaredMethod("existingState", net.minecraft.server.MinecraftServer.class);
                method.setAccessible(true);
                Object state = method.invoke(null, h.getLevel().getServer());
                var field = state.getClass().getDeclaredField("actions");
                field.setAccessible(true);
                return (AgentNavigation) ((java.util.Map<?, ?>) field.get(state)).get(maid.getUUID());
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
    }
}
