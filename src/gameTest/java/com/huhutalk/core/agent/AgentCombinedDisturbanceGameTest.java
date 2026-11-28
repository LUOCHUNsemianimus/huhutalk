package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentCombinedDisturbanceGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void explosionsDuringRecoveryCooldown(GameTestHelper h) { new Trial(h, false, 831_000).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void externalPathYieldsThenResumes(GameTestHelper h) { new Trial(h, true, 831_128).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void externalPathSurvivesCancellation(GameTestHelper h) { new Trial(h, true, 831_256, true).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void completedExternalPathResumes(GameTestHelper h) { new Trial(h, true, 831_384, false, true).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void samePathWriteImmediatelyCancelled(GameTestHelper h) { new Trial(h, true, 831_512, false, false, true).setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final boolean external, cancelExternal, naturalRelease, sameTickCancel;
        final BlockPos origin, target;
        EntityMaid maid;
        ServerPlayer owner;
        Vec3 ownerPos, previous;
        HuhuTalkChatCallback callback;
        String goal, action;
        Path original, externalPath;
        long firstTick = -1, recoveryTick = -1, externalWrites;
        Vec3 beforeBlast, afterBlast, velocity;
        int blasts, stable, externalTicks;
        boolean obstacle, externalObserved, released, resumed;

        Trial(GameTestHelper h, boolean external, int x) {
            this(h, external, x, false);
        }
        Trial(GameTestHelper h, boolean external, int x, boolean cancelExternal) {
            this(h, external, x, cancelExternal, false);
        }
        Trial(GameTestHelper h, boolean external, int x, boolean cancelExternal, boolean naturalRelease) {
            this(h, external, x, cancelExternal, naturalRelease, false);
        }
        Trial(GameTestHelper h, boolean external, int x, boolean cancelExternal, boolean naturalRelease, boolean sameTickCancel) {
            this.h = h; this.external = external; this.cancelExternal = cancelExternal; this.naturalRelease = naturalRelease;
            this.sameTickCancel = sameTickCancel;
            origin = new BlockPos(x, 250, 831_000); target = origin.east(12);
        }
        void setup() {
            AgentGameTestCleanup cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> goal);
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                cleanup.forceChunk(x, z); level.getChunk(x, z);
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
            owner.setPos(origin.getX() - 1.5, origin.getY(), origin.getZ() + 3.5); ownerPos = owner.position();
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY() + .025, origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired(); maid.setHomeModeEnable(false);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI required");
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("帮我收集2个圆石");
            var begun = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            h.runAfterDelay(1, () -> awaitStart(40));
        }
        void awaitStart(int left) {
            Vec3 now = maid.position();
            boolean ready = maid.onGround() && !maid.isInWater() && maid.blockPosition().equals(origin)
                    && AgentScoutObservation.isUsableStand(h.getLevel(), origin) && AgentScoutObservation.isUsableStand(h.getLevel(), target);
            stable = ready && previous != null && now.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = now;
            if (stable < 2) {
                h.assertTrue(left > 0, "Stable start unavailable " + now);
                h.runAfterDelay(1, () -> awaitStart(left - 1)); return;
            }
            var accepted = AgentGoalService.navigateForGoal(h.getLevel().getServer(), maid.getUUID(), goal,
                    target.getX(), target.getY(), target.getZ());
            h.assertTrue(accepted.ok(), "Navigation rejected " + accepted.reason());
            action = accepted.actionId(); original = maid.getNavigation().getPath();
            h.assertTrue(original != null, "Original native path missing");
            h.runAfterDelay(1, () -> sample(240));
        }
        JsonObject observed() { return JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject(); }
        void blast() {
            beforeBlast = maid.position();
            float health = maid.getHealth();
            h.getLevel().explode(null, maid.getX(), maid.getY() + .5, maid.getZ() - 1.0, 1.0F, Level.ExplosionInteraction.NONE);
            velocity = maid.getDeltaMovement();
            long tick = h.getLevel().getGameTime();
            if (blasts == 0) firstTick = tick;
            blasts++;
            h.assertTrue(maid.isAlive() && maid.getHealth() > 0 && Math.abs(velocity.z) > .01,
                    "Explosion did not impart lateral velocity or maid died health=" + health + " velocity=" + velocity);
            System.out.println("[CombinedDisturbance] blast=" + blasts + " tick=" + tick + " delta=" + (tick - firstTick)
                    + " before=" + beforeBlast + " velocity=" + velocity + " health=" + maid.getHealth());
        }
        void sample(int left) {
            var level = h.getLevel();
            var nav = maid.getNavigation();
            var access = (NativePathObservationAccess) nav;
            var observation = observed();
            var a = observation.getAsJsonObject("action");
            h.assertTrue(owner.position().equals(ownerPos) && !maid.isNoAi() && maid.isAlive()
                    && owner.getUUID().equals(maid.getOwnerUUID()), "Fixture changed " + observation);
            if (beforeBlast != null) {
                afterBlast = maid.position();
                h.assertTrue(afterBlast.z - beforeBlast.z > .005, "No actual lateral world displacement before=" + beforeBlast + " after=" + afterBlast + " velocity=" + velocity);
                System.out.println("[CombinedDisturbance] blast=" + blasts + " actual=" + afterBlast + " displacement=" + afterBlast.subtract(beforeBlast));
                beforeBlast = null;
            }
            if (a != null && a.has("native_recovery") && !a.get("native_recovery").isJsonNull() && recoveryTick < 0) {
                recoveryTick = level.getGameTime();
                System.out.println("[CombinedDisturbance] recovery tick=" + recoveryTick + " receipt=" + a);
            }
            if (AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)) {
                h.assertTrue(a != null && action.equals(a.get("action_id").getAsString()), "Running action changed " + observation);
                if (!external && !obstacle && maid.getX() > origin.getX() + 1.2) {
                    BlockPos block = null;
                    for (int i = original.getNextNodeIndex(); i < original.getNodeCount(); i++) {
                        BlockPos p = original.getNode(i).asBlockPos();
                        if (p.getX() >= origin.getX() + 6 && p.getX() <= origin.getX() + 8 && p.getY() == origin.getY()) { block = p; break; }
                    }
                    h.assertTrue(block != null && nav.getPath() == original, "Original future path unavailable");
                    blast();
                    level.setBlockAndUpdate(block, Blocks.DIRT.defaultBlockState());
                    level.setBlockAndUpdate(block.above(), Blocks.DIRT.defaultBlockState());
                    var evidence = access.huhutalk$currentPathObservation();
                    h.assertTrue(evidence != null && evidence.source() == NativePathObservation.Source.RECOMPUTE && evidence.oldPath() == original,
                            "Obstacle did not cause native recompute");
                    obstacle = true;
                } else if (!external && blasts == 1 && recoveryTick >= 0) {
                    h.assertTrue(level.getGameTime() - recoveryTick < 20 && level.getGameTime() > firstTick, "Second blast outside cooldown");
                    blast();
                } else if (sameTickCancel && externalPath == null && maid.getX() > origin.getX() + 1.2) {
                    h.assertTrue(nav.getPath() == original && !nav.isDone(), "Original path is not actively held");
                    long before = access.huhutalk$pathWriteCount();
                    long tick = level.getGameTime();
                    Vec3 position = maid.position();
                    h.assertTrue(nav.moveTo(original, 1.0), "Same-path external moveTo failed");
                    externalPath = nav.getPath(); externalWrites = access.huhutalk$pathWriteCount();
                    h.assertTrue(externalPath == original && externalWrites > before, "Same-path external write missing");
                    System.out.println("[CombinedDisturbance] same-path target=" + target + " action=" + action
                            + " tick=" + tick + " position=" + position + " path=" + System.identityHashCode(original)
                            + " writes=" + before + "->" + externalWrites);
                    var cancelled = JsonParser.parseString(AgentGoalService.cancel(callback, goal)).getAsJsonObject();
                    h.assertTrue(cancelled.get("ok").getAsBoolean(), "Cancellation failed " + cancelled);
                    assertSamePathAfterCancel(tick, 0);
                    h.runAfterDelay(1, () -> {
                        assertSamePathAfterCancel(tick, 1);
                        h.runAfterDelay(1, () -> { assertSamePathAfterCancel(tick, 2); h.succeed(); });
                    });
                    return;
                } else if (external && externalPath == null && maid.getX() > origin.getX() + 1.2) {
                    long before = access.huhutalk$pathWriteCount();
                    h.assertTrue(nav.moveTo(origin.getX() + 2.5, origin.getY(), origin.getZ() + 5.5, 1.0), "External moveTo failed");
                    externalPath = nav.getPath(); externalWrites = access.huhutalk$pathWriteCount();
                    h.assertTrue(externalPath != null && externalPath != original && externalWrites > before, "External path write missing");
                    System.out.println("[CombinedDisturbance] external write tick=" + level.getGameTime() + " path=" + System.identityHashCode(externalPath) + " writes=" + before + "->" + externalWrites);
                } else if (external && externalPath != null && !released) {
                    h.assertTrue(nav.getPath() == externalPath && access.huhutalk$pathWriteCount() == externalWrites,
                            "Agent did not yield to external path " + observation);
                    externalObserved = true;
                    externalTicks++;
                    if (externalTicks < 5) {
                        h.runAfterDelay(1, () -> sample(left - 1)); return;
                    }
                    if (cancelExternal) {
                        var cancelled = JsonParser.parseString(AgentGoalService.cancel(callback, goal)).getAsJsonObject();
                        h.assertTrue(cancelled.get("ok").getAsBoolean(), "Cancellation failed " + cancelled);
                        h.runAfterDelay(2, () -> {
                            h.assertTrue(nav.getPath() == externalPath && access.huhutalk$pathWriteCount() == externalWrites
                                    && !AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal),
                                    "Cancelled action reclaimed external navigation");
                            h.succeed();
                        });
                        return;
                    }
                    if (naturalRelease && !nav.isDone()) {
                        h.runAfterDelay(1, () -> sample(left - 1)); return;
                    }
                    System.out.println("[CombinedDisturbance] external observed tick=" + level.getGameTime() + " position=" + maid.position() + " receipt=" + a);
                    if (!naturalRelease) nav.stop();
                    released = true;
                } else if (external && released && nav.getPath() != null && nav.getPath() != externalPath && !nav.isDone()) {
                    resumed = true;
                    System.out.println("[CombinedDisturbance] resumed tick=" + level.getGameTime() + " path=" + System.identityHashCode(nav.getPath()) + " writes=" + access.huhutalk$pathWriteCount());
                }
                h.assertTrue(left > 0, "Navigation timed out " + observation);
                h.runAfterDelay(1, () -> sample(left - 1)); return;
            }
            h.assertTrue(a != null, "Missing terminal receipt " + observation);
            double dx = maid.getX() - (target.getX() + .5), dz = maid.getZ() - (target.getZ() + .5);
            h.assertTrue(action.equals(a.get("action_id").getAsString()) && goal.equals(a.get("goal_id").getAsString())
                    && target.equals(pos(a.getAsJsonObject("target"))) && "arrived".equals(a.get("status").getAsString())
                    && "arrived".equals(a.get("reason").getAsString()) && a.get("timeout_ticks").getAsInt() == 200
                    && a.get("elapsed_ticks").getAsInt() <= 200 && maid.onGround() && !maid.isInWater()
                    && AgentScoutObservation.isUsableStand(level, maid.blockPosition()) && dx * dx + dz * dz <= 2.25
                    && Math.abs(maid.getY() - target.getY()) <= 1.5, "Expected same action actual arrival " + a + " position=" + maid.position());
            if (external) h.assertTrue(externalObserved && released && resumed, "External handoff incomplete " + a);
            else {
                var recovery = a.getAsJsonObject("native_recovery");
                h.assertTrue(blasts == 2 && obstacle && recoveryTick >= 0 && recovery != null
                        && recovery.get("attempts").getAsInt() >= 1 && recovery.get("attempts").getAsInt() <= 2,
                        "Explosion or recovery evidence missing " + a);
            }
            System.out.println("[CombinedDisturbance] final external=" + external + " position=" + maid.position() + " receipt=" + a);
            h.succeed();
        }
        void assertSamePathAfterCancel(long writeTick, int elapsed) {
            var level = h.getLevel();
            var nav = maid.getNavigation();
            var access = (NativePathObservationAccess) nav;
            var observation = observed();
            var receipt = observation.getAsJsonObject("action");
            System.out.println("[CombinedDisturbance] same-path cancellation tick=" + level.getGameTime()
                    + " position=" + maid.position() + " path=" + System.identityHashCode(nav.getPath())
                    + " writes=" + access.huhutalk$pathWriteCount() + " receipt=" + observation);
            h.assertTrue(level.getGameTime() >= writeTick + elapsed && nav.getPath() == externalPath
                    && access.huhutalk$pathWriteCount() == externalWrites
                    && !AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)
                    && receipt != null && action.equals(receipt.get("action_id").getAsString())
                    && "cancelled".equals(receipt.get("status").getAsString()),
                    "Cancellation changed external ownership or action receipt " + observation);
        }
        BlockPos pos(JsonObject p) { return new BlockPos(p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt()); }
    }
}
