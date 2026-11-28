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
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentRiverCrossingBaselineGameTest {
    @GameTest(template = "river", timeoutTicks = 450)
    public static void navigate(GameTestHelper h) { new Trial(h).setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin, start, far;
        EntityMaid maid;
        ServerPlayer owner;
        HuhuTalkChatCallback callback;
        String goal, action;
        boolean water, enteredWater, landed, snapshotSeen;
        Object lastNav, lastPath, lastEvent;
        long lastWrites = Long.MIN_VALUE;
        boolean lastDone;
        Object initialProbeNav;
        String lastDryProbe;
        boolean probeStarted;
        int probeSamples;

        Trial(GameTestHelper h) {
            this.h = h;
            origin = h.absolutePos(BlockPos.ZERO).above();
            start = origin.offset(33, 14, 22);
            far = origin.offset(33, 14, 34);
        }
        void setup() {
            var cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> goal);
            for (int x = (start.getX() >> 4) - 2; x <= (start.getX() >> 4) + 2; x++)
                for (int z = (start.getZ() >> 4) - 2; z <= (start.getZ() >> 4) + 2; z++) {
                    cleanup.forceChunk(x, z);
                    h.getLevel().getChunk(x, z);
                }
            owner = ProbeOwner.register(h.getLevel());
            owner.setPos(start.getX() + .5, start.getY(), start.getZ() - 2.5);
            maid = new EntityMaid(h.getLevel());
            maid.setPos(start.getX() + .5, start.getY(), start.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired(); maid.setHomeModeEnable(false);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(h.getLevel().addFreshEntity(maid) && !maid.isNoAi(), "Normal maid required");
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("收集木头");
            h.runAfterDelay(5, this::begin);
        }
        void begin() {
            var level = h.getLevel();
            h.assertTrue(start.equals(origin.offset(33, 14, 22)) && far.equals(origin.offset(33, 14, 34))
                    && far.equals(start.offset(0, 0, 12)), "Structure origin mapping mismatch: origin=" + origin
                    + " start=" + start + " far=" + far);
            h.assertTrue(level.getBlockState(start.below()).is(Blocks.SAND)
                    && level.getBlockState(far.below()).is(Blocks.GRASS_BLOCK)
                    && level.getBlockState(start).isAir() && level.getBlockState(start.above()).isAir()
                    && level.getBlockState(far).isAir() && level.getBlockState(far.above()).isAir(),
                    "Shore support or clearance mismatch: start=" + start + " far=" + far);
            h.assertTrue(maid.blockPosition().equals(start) && maid.onGround() && !maid.isInWater()
                    && AgentScoutObservation.isUsableStand(level, start), "Start is not the occupied dry shore: feet="
                    + maid.blockPosition() + " ground=" + maid.onGround());
            h.assertTrue(AgentScoutObservation.isUsableStand(level, far) && level.getFluidState(far).isEmpty(),
                    "Far target is not a dry foothold: " + far);
            int run = 0, longest = 0;
            for (int z = start.getZ() + 1; z < far.getZ(); z++) {
                var pos = new BlockPos(start.getX(), start.getY(), z);
                boolean wet = level.getFluidState(pos).is(FluidTags.WATER)
                        || level.getFluidState(pos.below()).is(FluidTags.WATER);
                run = wet ? run + 1 : 0;
                longest = Math.max(longest, run);
            }
            h.assertTrue(longest >= 2, "No continuous water surface between shore feet: longest=" + longest);
            System.out.println("[RiverBaseline] origin=" + origin + " start=" + start + " far=" + far
                    + " continuousWater=" + longest);
            var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(result.get("ok").getAsBoolean(), "Goal setup: " + result);
            goal = result.get("goal_id").getAsString();
            var attempt = AgentGoalService.navigateForGoal(level.getServer(), maid.getUUID(), goal,
                    far.getX(), far.getY(), far.getZ());
            System.out.println("[RiverBaseline] receipt=" + attempt);
            if (!attempt.ok()) {
                String reason = attempt.reason();
                h.assertTrue(reason != null && !reason.isBlank(), "Rejected without a readable reason");
                System.out.println("[RiverBaseline] outcome=" + (reason.startsWith("surface_path_") ? "water_route_rejected" : "other_rejection")
                        + " reason=" + reason + " terminalFeet=" + maid.blockPosition());
                h.assertTrue(false, "Navigation rejected: " + reason); return;
            }
            action = attempt.actionId();
            h.assertTrue(action != null && !action.isBlank(), "Accepted navigation missing action_id: " + attempt);
            sample(350);
        }
        void sample(int remaining) {
            var level = h.getLevel();
            var feet = maid.blockPosition();
            enteredWater |= maid.isInWater();
            if (!water && (maid.isInWater() || level.getFluidState(feet).is(FluidTags.WATER))) {
                water = true;
                System.out.println("[RiverBaseline] firstWater=" + feet + " fluid=" + level.getFluidState(feet)
                        + " below=" + level.getFluidState(feet.below()) + " flow=" + AgentSurfaceSwim.flow(level, feet));
            }
            if (water && !landed && feet.getZ() >= far.getZ() && maid.onGround() && !maid.isInWater()
                    && AgentScoutObservation.isUsableStand(level, feet)) {
                landed = true;
                System.out.println("[RiverBaseline] firstFarDry=" + feet);
            }
            var nav = maid.getNavigation();
            var access = nav instanceof NativePathObservationAccess a ? a : null;
            var event = access == null ? null : access.huhutalk$currentPathObservation();
            long writes = access == null ? -1 : access.huhutalk$pathWriteCount();
            if (nav != lastNav || nav.getPath() != lastPath || writes != lastWrites || nav.isDone() != lastDone
                    || !java.util.Objects.equals(event, lastEvent)) {
                System.out.println("[RiverBaseline] path tick=" + level.getGameTime() + " feet=" + feet
                        + " nav=" + identity(nav) + " path=" + identity(nav.getPath()) + " done=" + nav.isDone()
                        + " writes=" + (access == null ? "missing" : writes)
                        + " event=" + (access == null ? "missing" : event));
                lastNav = nav; lastPath = nav.getPath(); lastWrites = writes; lastDone = nav.isDone(); lastEvent = event;
            }
            var snapshot = AgentGoalService.navigationSnapshot(level.getServer(), maid.getUUID(), goal, far, action);
            if (snapshot.isEmpty()) {
                System.out.println("[RiverBaseline] outcome=terminal_unreadable action=" + action
                        + " terminalFeet=" + feet + " water=" + water + " farDry=" + landed);
                h.assertTrue(false, "Navigation snapshot missing or handle changed: action=" + action
                        + " goal=" + goal + " target=" + far + " feet=" + feet); return;
            }
            if (snapshot.isPresent()) {
                snapshotSeen = true;
                var current = JsonParser.parseString(snapshot.get()).getAsJsonObject();
                h.assertTrue(current.has("action_id") && action.equals(current.get("action_id").getAsString())
                        && current.has("status") && current.has("reason"), "Unreadable navigation snapshot: " + current);
                String status = current.get("status").getAsString();
                String probe = probeSample();
                if (initialProbeNav == null) initialProbeNav = nav;
                if (!probeStarted && (water || nav != initialProbeNav)) {
                    probeStarted = true;
                    System.out.println("[RiverBaseline] probe phase=last_dry "
                            + (lastDryProbe == null ? "missing=no_prior_dry_sample" : lastDryProbe));
                }
                if (probeStarted && probeSamples < 40) {
                    System.out.println("[RiverBaseline] probe phase=window " + probe);
                    probeSamples++;
                } else if (!probeStarted) {
                    lastDryProbe = probe;
                }
                if (!"running".equals(status))
                    System.out.println("[RiverBaseline] probe phase=terminal " + probe);
                if (!"running".equals(status)) {
                    String reason = current.get("reason").getAsString();
                    String outcome = "arrived".equals(status) ? (water ? "arrived_after_water" : "arrived_without_water")
                            : "navigation_replaced".equals(reason) ? "external_replacement" : "terminal_" + status;
                    System.out.println("[RiverBaseline] outcome=" + outcome + " terminal=" + current
                            + " terminalFeet=" + feet + " water=" + water + " farDry=" + landed);
                    h.assertTrue("arrived".equals(status), "Navigation did not arrive: " + current);
                    h.assertTrue(enteredWater, "Navigation arrived without entity entering water: " + current);
                    h.assertTrue(feet.equals(far) && maid.onGround() && !maid.isInWater()
                                    && level.getFluidState(feet).isEmpty()
                                    && AgentScoutObservation.isUsableStand(level, feet),
                            "Navigation arrived without occupying dry target: feet=" + feet + " target=" + far
                                    + " ground=" + maid.onGround() + " inWater=" + maid.isInWater()
                                    + " terminal=" + current);
                    h.succeed(); return;
                }
            }
            if (remaining == 0) {
                System.out.println("[RiverBaseline] probe phase=timeout " + probeSample());
                String failure = snapshot.isEmpty() ? "terminal_unreadable" : "navigation_timeout";
                System.out.println("[RiverBaseline] outcome=" + failure + " snapshotSeen=" + snapshotSeen
                        + " terminalFeet=" + feet + " water=" + water + " farDry=" + landed);
                h.assertTrue(false, failure + " action=" + action + " feet=" + feet); return;
            }
            h.runAfterDelay(1, () -> sample(remaining - 1));
        }
        String probeSample() {
            var level = h.getLevel();
            var nav = maid.getNavigation();
            var path = nav.getPath();
            var control = maid.getMoveControl();
            var feet = maid.blockPosition();
            var eye = BlockPos.containing(maid.getEyePosition());
            boolean activePath = path != null && !path.isDone();
            return "action=" + action + " tick=" + level.getGameTime() + " pos=" + maid.position()
                    + " feetY=" + maid.getY() + " eyeY=" + maid.getEyeY()
                    + " feetWaterSurfaceY=" + waterSurface(feet) + " eyeWaterSurfaceY=" + waterSurface(eye)
                    + " nav=" + identity(nav) + " path=" + identity(path) + " navDone=" + nav.isDone()
                    + " cursor=" + (path == null ? "missing=no_path" : path.getNextNodeIndex() + "/" + path.getNodeCount())
                    + " nextNode=" + (activePath ? path.getNextNode().asBlockPos() : "missing=path_absent_or_ended")
                    + " control=" + identity(control) + " controlHasWanted=" + control.hasWanted()
                    + " controlWantedY=" + (activePath && !nav.isDone() && control.hasWanted()
                            ? Double.toString(control.getWantedY()) : "missing=no_active_path_or_move_target")
                    + " controlState=read_only controlSetEvent=missing=not_observable";
        }
        String waterSurface(BlockPos pos) {
            var fluid = h.getLevel().getFluidState(pos);
            return fluid.is(FluidTags.WATER) ? Double.toString(pos.getY() + (double) fluid.getHeight(h.getLevel(), pos))
                    : "missing=no_water_at_position";
        }
        String identity(Object value) { return value == null ? "null" : value.getClass().getName() + "@" + System.identityHashCode(value); }
    }
}
