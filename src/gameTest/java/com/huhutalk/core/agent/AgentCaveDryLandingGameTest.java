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
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentCaveDryLandingGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 500)
    public static void dryEdgeLandingContinuesSameGoal(GameTestHelper h) { new Trial(h, false).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 500)
    public static void dryEdgeLandingHurtDoesNotRecordRoute(GameTestHelper h) { new Trial(h, true).setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final boolean hurt;
        final BlockPos start, target, gap, support;
        EntityMaid maid;
        ServerPlayer owner;
        HuhuTalkChatCallback callback;
        Object state;
        AgentCaveRouteAction cave;
        AgentNavigation action;
        String goalId;
        int budget;
        boolean fell, edge, injected;
        Vec3 last;
        Vec3 readinessPosition;
        int stable;

        Trial(GameTestHelper h, boolean hurt) {
            this.h = h;
            this.hurt = hurt;
            start = new BlockPos(841_000, 90, hurt ? 841_160 : 841_000);
            target = start.east(6);
            gap = target.east();
            support = gap.east();
        }

        void setup() {
            AgentGameTestCleanup cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> goalId);
            ServerLevel level = h.getLevel();
            for (int x = (start.getX() >> 4) - 1; x <= (support.getX() >> 4) + 1; x++)
                for (int z = (start.getZ() >> 4) - 1; z <= (start.getZ() >> 4) + 1; z++) {
                    cleanup.forceChunk(x, z);
                    level.getChunk(x, z);
                }
            for (int x = -8; x <= 18; x++) for (int z = -8; z <= 8; z++) {
                level.setBlockAndUpdate(start.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                for (int y = 0; y <= 5; y++) level.setBlockAndUpdate(start.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(gap.below(), Blocks.AIR.defaultBlockState());
            h.runAfterDelay(5, this::spawn);
        }

        void spawn() {
            var level = h.getLevel();
            owner = ProbeOwner.register(level);
            owner.setPos(start.getX() - 1.5, start.getY(), start.getZ() + 1.5);
            maid = new EntityMaid(level);
            maid.setPos(start.getX() + .5, start.getY() + .025, start.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setHomeModeEnable(false);
            maid.setOrderedToSit(true);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI required");
            h.runAfterDelay(1, () -> awaitStart(60));
        }

        void awaitStart(int left) {
            Vec3 now = maid.position();
            boolean ready = h.getLevel().getEntity(maid.getUUID()) == maid && maid.onGround()
                    && maid.blockPosition().equals(start) && AgentScoutObservation.isUsableStand(h.getLevel(), start)
                    && maid.getNavigation().isDone() && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty();
            stable = ready && readinessPosition != null && now.distanceToSqr(readinessPosition) < .000001 ? stable + 1 : 0;
            readinessPosition = now;
            if (stable < 2) {
                h.assertTrue(left > 0, "Start did not settle " + context());
                h.runAfterDelay(1, () -> awaitStart(left - 1));
                return;
            }
            maid.setOrderedToSit(false);
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("寻找矿洞并撤离");
            var begun = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal rejected " + begun);
            goalId = begun.get("goal_id").getAsString();
            var goal = AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID());
            budget = goal.caveRoute().remainingSearchTicks();
            try {
                var release = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                release.setAccessible(true);
                release.invoke(callback);
                var existing = AgentGoalService.class.getDeclaredMethod("existingState", MinecraftServer.class);
                existing.setAccessible(true);
                state = existing.invoke(null, h.getLevel().getServer());
                cave = entry("caveActions", AgentCaveRouteAction.class);
                var dispatch = AgentGoalService.class.getDeclaredMethod("startSurfaceCaveScout", state.getClass(),
                        ServerLevel.class, EntityMaid.class, AgentGoal.class, AgentCaveRouteAction.class, List.class, long.class);
                dispatch.setAccessible(true);
                boolean accepted = Boolean.TRUE.equals(dispatch.invoke(null, state, h.getLevel(), maid, goal, cave,
                        List.of(target), h.getLevel().getGameTime()));
                h.assertTrue(accepted, "Cave leg rejected " + context());
                action = entry("actions", AgentNavigation.class);
            } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
            h.assertTrue(action.ownsWalkTarget(maid) && action.actionId().equals(cave.actionId), "Accepted action missing");
            // Set up the sampled in-flight position; every descent, collision and terminal is produced by engine ticks.
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getBrain().eraseMemory(MemoryModuleType.PATH);
            maid.getNavigation().stop();
            maid.setPos(gap.getX() + .9, gap.getY() + 1.25, gap.getZ() + .5);
            maid.setOnGround(false);
            maid.setDeltaMovement(0, -.04, 0);
            owner.setPos(start.getX() - 75.5, start.getY(), start.getZ() + .5);
            last = maid.position();
            h.runAfterDelay(1, () -> observe(140));
        }

        String context() {
            return "pos=" + maid.position() + " velocity=" + maid.getDeltaMovement()
                    + " registered=" + (h.getLevel().getEntity(maid.getUUID()) == maid)
                    + " grounded=" + maid.onGround() + " nativeDone=" + maid.getNavigation().isDone()
                    + " nativePath=" + maid.getNavigation().getPath()
                    + " walk=" + maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                    + " brainPath=" + maid.getBrain().getMemory(MemoryModuleType.PATH);
        }

        <T> T entry(String name, Class<T> type) {
            try {
                var field = state.getClass().getDeclaredField(name);
                field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(state)).get(maid.getUUID()));
            } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        }

        void observe(int left) {
            var level = h.getLevel();
            var goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            h.assertTrue(goal != null && goal.id().equals(goalId) && !maid.isNoAi(), "Goal identity or AI changed");
            if (!maid.onGround() && maid.getY() < last.y) fell = true;
            if (maid.onGround() && maid.blockPosition().equals(gap)
                    && !AgentScoutObservation.isUsableStand(level, gap)
                    && AgentFallSupport.supportingStand(level, maid) != null) edge = true;
            last = maid.position();
            if (hurt && fell && cave.observedDescent && !injected) {
                injected = true;
                h.assertTrue(maid.hurt(level.damageSources().generic(), 1.0F), "Damage not applied");
            }
            if (hurt && injected && !action.running()) {
                h.assertTrue(action.toJson(level.getGameTime()).contains("cave_landing_hurt")
                        && goal.caveRoute().landings().isEmpty() && goal.caveRoute().route().equals(List.of(start)),
                        "Damage must stop without recording a route: " + action.toJson(level.getGameTime()));
                h.succeed();
                return;
            }
            if (!hurt && !action.running() && goal.caveRoute() != null
                    && !goal.caveRoute().landings().isEmpty()) {
                var landing = goal.caveRoute().latestLanding();
                var next = entry("actions", AgentNavigation.class);
                h.assertTrue(fell && edge && AgentScoutObservation.isUsableStand(level, landing.actual())
                        && landing.expected().equals(target) && landing.actual().equals(support)
                        && goal.status() == AgentGoal.Status.ACTIVE && goal.caveRoute().remainingSearchTicks() < budget,
                        "Expected a confirmed real landing: " + action.toJson(level.getGameTime()));
                if (next != null && !next.actionId().equals(action.actionId())) {
                    System.out.println("[CaveDry] goal=" + goalId + " action=" + action.actionId()
                            + " next=" + next.actionId() + " landing=" + landing + " receipt=" + action.toJson(level.getGameTime()));
                    h.succeed();
                    return;
                }
            }
            h.assertTrue(left > 0 && (hurt || goal.status() == AgentGoal.Status.ACTIVE),
                    "Landing did not continue: " + action.toJson(level.getGameTime()) + " pos=" + maid.position());
            h.runAfterDelay(1, () -> observe(left - 1));
        }
    }
}
