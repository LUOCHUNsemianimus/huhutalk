package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentNativeRecoveryGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void dryObstacleRecomputesAndArrives(GameTestHelper h) { new Trial(h).setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(811_000, 250, 811_000), target = origin.east(10);
        final Set<BlockPos> samples = new HashSet<>();
        EntityMaid maid;
        net.minecraft.server.level.ServerPlayer owner;
        net.minecraft.world.phys.Vec3 ownerPos;
        HuhuTalkChatCallback callback;
        String goal, action;
        Object nav;
        Path oldPath, replacement;
        BlockPos obstacle, eventFeet;
        long eventTick;
        boolean detour;
        net.minecraft.world.phys.Vec3 previousStartPos;
        int stableStartTicks;

        Trial(GameTestHelper h) { this.h = h; }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -3; x <= 14; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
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
            var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(result.get("ok").getAsBoolean(), "Goal failed " + result);
            goal = result.get("goal_id").getAsString();
            h.runAfterDelay(1, () -> awaitStart(1));
        }
        void awaitStart(int waited) {
            var level = h.getLevel();
            var position = maid.position();
            var feet = maid.blockPosition();
            boolean originUsable = AgentScoutObservation.isUsableStand(level, origin);
            boolean targetUsable = AgentScoutObservation.isUsableStand(level, target);
            boolean ownerStill = owner.position().equals(ownerPos);
            boolean ready = maid.onGround() && !maid.isInWater() && feet.equals(origin) && originUsable && targetUsable;
            boolean stationary = previousStartPos != null && position.distanceToSqr(previousStartPos) < 0.000001;
            stableStartTicks = ready && stationary ? stableStartTicks + 1 : 0;
            String state = "waitTicks=" + waited + " feet=" + feet + " pos=" + position
                    + " onGround=" + maid.onGround() + " inWater=" + maid.isInWater()
                    + " origin=" + origin + " originUsable=" + originUsable + " target=" + target
                    + " targetUsable=" + targetUsable + " stationary=" + stationary
                    + " stableTicks=" + stableStartTicks + " ownerPos=" + owner.position()
                    + " ownerStart=" + ownerPos + " ownerStill=" + ownerStill
                    + " normalAi=" + !maid.isNoAi() + " ownerMatches=" + owner.getUUID().equals(maid.getOwnerUUID());
            System.out.println("[DryRecovery] start " + state);
            h.assertTrue(ownerStill && !maid.isNoAi() && owner.getUUID().equals(maid.getOwnerUUID()),
                    "Owner or AI changed during dry start: " + state);
            if (stableStartTicks < 2) {
                h.assertTrue(waited < 40, "Dry stands required after bounded wait: " + state);
                previousStartPos = position;
                h.runAfterDelay(1, () -> awaitStart(waited + 1));
                return;
            }
            var accepted = AgentGoalService.navigateForGoal(level.getServer(), maid.getUUID(), goal, target.getX(), target.getY(), target.getZ());
            h.assertTrue(accepted.ok(), "Navigation rejected " + accepted.reason());
            action = accepted.actionId(); nav = maid.getNavigation(); oldPath = maid.getNavigation().getPath();
            h.assertTrue(oldPath != null, "Original path missing");
            h.runAfterDelay(1, () -> sample(240));
        }
        void sample(int left) {
            var level = h.getLevel();
            var feet = maid.blockPosition().immutable(); samples.add(feet);
            h.assertTrue(owner.position().equals(ownerPos) && !maid.isNoAi() && owner.getUUID().equals(maid.getOwnerUUID())
                    && nav == maid.getNavigation(), "Owner, AI or navigator changed");
            if (obstacle == null && maid.getX() > origin.getX() + 1.2) {
                h.assertTrue(maid.getNavigation().getPath() == oldPath, "Original path changed before obstacle");
                for (int i = oldPath.getNextNodeIndex(); i < oldPath.getNodeCount(); i++) {
                    var candidate = oldPath.getNode(i).asBlockPos();
                    if (candidate.getX() >= origin.getX() + 5 && candidate.getX() <= origin.getX() + 7
                            && candidate.getY() == origin.getY() && Math.abs(candidate.getZ() - origin.getZ()) <= 1) {
                        obstacle = candidate.immutable(); break;
                    }
                }
                h.assertTrue(obstacle != null && level.getBlockState(obstacle).isAir() && level.getBlockState(obstacle.above()).isAir(), "Future path node unavailable");
                System.out.println("[DryRecovery] before nav=" + System.identityHashCode(nav) + " path=" + System.identityHashCode(oldPath) + " feet=" + feet + " obstacle=" + obstacle);
                level.setBlockAndUpdate(obstacle, Blocks.DIRT.defaultBlockState());
                level.setBlockAndUpdate(obstacle.above(), Blocks.DIRT.defaultBlockState());
                var access = maid.getNavigation() instanceof NativePathObservationAccess a ? a : null;
                var evidence = access == null ? null : access.huhutalk$currentPathObservation();
                h.assertTrue(level.getBlockState(obstacle).is(Blocks.DIRT) && level.getBlockState(obstacle.above()).is(Blocks.DIRT)
                        && evidence != null && evidence.source() == NativePathObservation.Source.RECOMPUTE && evidence.oldPath() == oldPath,
                        "Real obstacle did not cause original native recompute");
                replacement = evidence.newPath(); eventFeet = feet; eventTick = evidence.tick();
                System.out.println("[DryRecovery] after nav=" + System.identityHashCode(nav) + " path=" + System.identityHashCode(replacement) + " feet=" + eventFeet + " tick=" + eventTick);
            }
            if (obstacle != null && Math.abs(feet.getZ() - obstacle.getZ()) >= 1 && feet.getX() >= obstacle.getX() - 1) detour = true;
            var observation = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
            if (!AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)) {
                var a = observation.getAsJsonObject("action");
                var change = a.getAsJsonObject("native_path_change"); var recovery = a.getAsJsonObject("native_recovery");
                double dx = maid.getX() - (target.getX() + .5), dz = maid.getZ() - (target.getZ() + .5);
                h.assertTrue(obstacle != null && eventFeet != null && detour && action.equals(a.get("action_id").getAsString())
                        && goal.equals(a.get("goal_id").getAsString()) && target.equals(pos(a.getAsJsonObject("target")))
                        && "arrived".equals(a.get("status").getAsString()) && "arrived".equals(a.get("reason").getAsString())
                        && a.get("timeout_ticks").getAsInt() == AgentNavigation.TIMEOUT_TICKS && a.get("elapsed_ticks").getAsInt() <= AgentNavigation.TIMEOUT_TICKS
                        && change != null && "recompute".equals(change.get("source").getAsString())
                        && eventTick == change.get("tick").getAsLong() && eventFeet.equals(pos(change.getAsJsonObject("feet")))
                        && recovery != null && recovery.get("attempts").getAsInt() >= 1 && recovery.get("attempts").getAsInt() <= 2
                        && "installed".equals(recovery.get("result").getAsString()) && samples.contains(pos(recovery.getAsJsonObject("from")))
                        && maid.onGround() && !maid.isInWater() && AgentScoutObservation.isUsableStand(level, feet)
                        && dx * dx + dz * dz <= 2.25 && Math.abs(maid.getY() - target.getY()) <= 1.5,
                        "Expected same-action dry detour and arrival feet=" + feet + " receipt=" + a);
                System.out.println("[DryRecovery] obstacle=" + obstacle + " feet=" + feet + " samples=" + samples + " receipt=" + a);
                h.succeed(); return;
            }
            h.assertTrue(left > 0, "Dry recovery timeout " + observation);
            h.runAfterDelay(1, () -> sample(left - 1));
        }
        BlockPos pos(JsonObject p) { return new BlockPos(p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt()); }
    }
}
