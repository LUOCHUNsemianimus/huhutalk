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
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentFluidEgressGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void leavesContactedLavaForAdjacentDryStand(GameTestHelper h) { new Trial(h).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void dynamicSupportLossLavaTimeline(GameTestHelper h) { new FallTimeline(h).setup(); }

    private static final class FallTimeline {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(813_000, 230, 813_000), target = origin.east(10);
        EntityMaid maid;
        net.minecraft.server.level.ServerPlayer owner;
        net.minecraft.world.phys.Vec3 ownerPos, previous, start;
        HuhuTalkChatCallback callback;
        String goal, action;
        Object originalNav, originalPath;
        BlockPos removed, shore;
        int stable, contactSamples;
        boolean identityKnown = true;
        long acceptedTick, removedTick, contactTick = -1, physicalDescentTick = -1, observedWrites = -1;
        double removalY;
        boolean sawWindow, sawDescent;

        FallTimeline(GameTestHelper h) { this.h = h; }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -3; x <= 14; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -3, z), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, -2, z), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            for (int x = 1; x <= 8; x++) for (int z = -1; z <= 1; z++)
                level.setBlockAndUpdate(origin.offset(x, -2, z), Blocks.LAVA.defaultBlockState());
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
            maid.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 600));
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI required");
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("帮我收集2个圆石");
            var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(result.get("ok").getAsBoolean(), "Goal failed " + result);
            goal = result.get("goal_id").getAsString();
            h.runAfterDelay(1, () -> awaitStart(0));
        }
        void awaitStart(int waited) {
            var level = h.getLevel();
            var position = maid.position();
            boolean ready = maid.onGround() && maid.blockPosition().equals(origin) && AgentFluidEgress.dry(level, maid)
                    && AgentScoutObservation.isUsableStand(level, origin) && AgentScoutObservation.isUsableStand(level, target);
            stable = ready && previous != null && position.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = position;
            if (stable < 2) {
                h.assertTrue(waited < 40, "Stable dry start timeout pos=" + position + " ready=" + ready);
                h.runAfterDelay(1, () -> awaitStart(waited + 1)); return;
            }
            var accepted = AgentGoalService.navigateForGoal(level.getServer(), maid.getUUID(), goal,
                    target.getX(), target.getY(), target.getZ());
            h.assertTrue(accepted.ok() && accepted.actionId() != null, "Dry navigation rejected " + accepted.reason());
            action = accepted.actionId(); acceptedTick = level.getGameTime(); start = position;
            originalNav = maid.getNavigation(); originalPath = maid.getNavigation().getPath();
            h.assertTrue(originalPath != null && originalNav instanceof NativePathObservationAccess, "Original path identity unavailable");
            trace("accepted");
            h.runAfterDelay(1, () -> sample(240));
        }
        void sample(int left) {
            var level = h.getLevel();
            trace("tick");
            h.assertTrue(owner.position().equals(ownerPos) && maid.isAlive() && !maid.isNoAi()
                    && owner.getUUID().equals(maid.getOwnerUUID()), "Owner or normal maid changed");
            var feet = maid.blockPosition().immutable();
            if (removed == null && maid.onGround() && maid.position().distanceToSqr(start) > .25
                    && AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)
                    && feet.getX() >= origin.getX() + 1 && feet.getX() <= origin.getX() + 8
                    && feet.getZ() == origin.getZ() && Math.abs(maid.getX() - (feet.getX() + .5)) < .18
                    && Math.abs(maid.getZ() - (feet.getZ() + .5)) < .18) {
                removed = feet.below(); shore = feet.south();
                h.assertTrue(level.getBlockState(removed).is(Blocks.DIRT)
                        && level.getFluidState(removed.below()).is(FluidTags.LAVA)
                        && AgentScoutObservation.isUsableStand(level, shore), "Expected buried lava and adjacent dry stand");
                removedTick = level.getGameTime(); removalY = maid.getY();
                h.assertTrue(removedTick > acceptedTick, "Support changed before dry acceptance");
                trace("before-removal");
                level.setBlockAndUpdate(removed, Blocks.AIR.defaultBlockState());
                trace("after-removal");
            }
            if (removed != null && physicalDescentTick < 0 && !maid.onGround() && maid.getY() < removalY)
                physicalDescentTick = level.getGameTime();
            boolean contact = AgentFluidEgress.touching(level, maid) != null
                    && level.getFluidState(feet).is(FluidTags.LAVA);
            if (contact) {
                if (contactTick < 0) contactTick = level.getGameTime();
                contactSamples++;
            }
            var receipt = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject().getAsJsonObject("action");
            if (receipt != null && receipt.has("fall_observation")) {
                var fall = receipt.getAsJsonObject("fall_observation");
                long loss = fall.get("start_tick").getAsLong(), descent = fall.get("descent_tick").getAsLong();
                long recordedContact = fall.get("contact_tick").getAsLong(), writes = fall.get("writes").getAsLong();
                h.assertTrue(identityKnown && removed != null && loss >= removedTick
                        && originalNav == maid.getNavigation(), "Fall lost action or navigation identity " + receipt);
                if (observedWrites < 0) observedWrites = writes;
                h.assertTrue(writes == observedWrites, "Fall write generation changed " + receipt);
                if ("running".equals(receipt.get("status").getAsString())) {
                    var actual = AgentNativePathBinding.before(maid.getNavigation());
                    h.assertTrue(actual != null && actual.path() == null && actual.writes() == writes,
                            "Fall did not retain empty path and write generation");
                    sawWindow = true;
                    if (descent >= 0) sawDescent = true;
                } else {
                    h.assertTrue(sawWindow && sawDescent && physicalDescentTick > removedTick
                            && contactTick >= physicalDescentTick && descent > loss
                            && recordedContact >= descent && recordedContact >= contactTick
                            && "blocked".equals(receipt.get("status").getAsString())
                            && "native_recovery_unsafe_route".equals(receipt.get("reason").getAsString())
                            && AgentScoutObservation.isUsableStand(level, shore), "Invalid fall receipt timeline " + receipt);
                    System.out.println("[FluidFall] complete accepted=" + acceptedTick + " removed=" + removedTick
                            + " contact=" + contactTick + " receipt=" + receipt);
                    h.succeed(); return;
                }
            }
            h.assertTrue(left > 0, "Fluid fall timeout removed=" + removed + " contactTick=" + contactTick);
            h.runAfterDelay(1, () -> sample(left - 1));
        }
        void trace(String phase) {
            var level = h.getLevel(); var nav = maid.getNavigation();
            var access = nav instanceof NativePathObservationAccess a ? a : null;
            var evidence = access == null ? null : access.huhutalk$currentPathObservation();
            var observation = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
            var receipt = observation.getAsJsonObject("action");
            boolean sameAction = receipt != null && receipt.has("action_id") && action.equals(receipt.get("action_id").getAsString())
                    && receipt.has("goal_id") && goal.equals(receipt.get("goal_id").getAsString())
                    && receipt.has("target") && receipt.get("target").isJsonObject()
                    && receipt.getAsJsonObject("target").has("x") && receipt.getAsJsonObject("target").has("y")
                    && receipt.getAsJsonObject("target").has("z")
                    && target.equals(new BlockPos(receipt.getAsJsonObject("target").get("x").getAsInt(),
                    receipt.getAsJsonObject("target").get("y").getAsInt(), receipt.getAsJsonObject("target").get("z").getAsInt()));
            identityKnown &= sameAction;
            System.out.println("[FluidFall] phase=" + phase + " tick=" + level.getGameTime() + " target=" + target
                    + " action=" + action + " sameAction=" + sameAction + " feet=" + maid.blockPosition() + " pos=" + maid.position()
                    + " onGround=" + maid.onGround() + " water=" + maid.isInWater() + " lava=" + maid.isInLava()
                    + " feetFluid=" + level.getFluidState(maid.blockPosition()) + " touching=" + AgentFluidEgress.touching(level, maid)
                    + " running=" + AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)
                    + " nav=" + identity(nav) + " originalNav=" + identity(originalNav)
                    + " path=" + identity(nav.getPath()) + " originalPath=" + identity(originalPath)
                    + " writes=" + (access == null ? "unavailable" : access.huhutalk$pathWriteCount())
                    + " sync=" + (evidence == null ? "null" : evidence.source() + ":" + identity(evidence.oldPath())
                    + "->" + identity(evidence.newPath()) + "@" + evidence.tick() + "/" + evidence.sequence() + "/" + evidence.writesBefore())
                    + " brainPath=" + identity(maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null))
                    + " walkTarget=" + identity(maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null))
                    + " externalBusy=" + AgentGoalService.externalNavigationBusy(level.getServer(), maid.getUUID(), goal)
                    + " underwater=" + maid.isUnderWater() + " breathing=" + maid.getSwimManager().isGoingToBreath()
                    + " receipt=" + receipt);
        }
        String identity(Object value) { return value == null ? "null" : value.getClass().getName() + "@" + System.identityHashCode(value); }
    }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(812_008, 230, 812_008);
        final BlockPos target = origin.east().above();
        EntityMaid maid;
        net.minecraft.server.level.ServerPlayer owner;
        net.minecraft.world.phys.Vec3 ownerPos;
        HuhuTalkChatCallback callback;
        String goal, action;

        Trial(GameTestHelper h) { this.h = h; }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -4; x <= 5; x++) for (int z = -4; z <= 4; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, 0, z), Blocks.DIRT.defaultBlockState());
                for (int y = 1; y <= 4; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(origin, Blocks.LAVA.defaultBlockState());
            h.runAfterDelay(5, this::spawn);
        }
        void spawn() {
            var level = h.getLevel();
            owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - 1.5, origin.getY() + 1, origin.getZ() + 3.5); ownerPos = owner.position();
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired(); maid.setHomeModeEnable(false);
            maid.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 600));
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            require(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI required");
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("帮我收集2个圆石");
            var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            require(result.get("ok").getAsBoolean(), "Goal failed " + result);
            goal = result.get("goal_id").getAsString();
            h.runAfterDelay(1, this::start);
        }
        void start() {
            var level = h.getLevel();
            require(maid.blockPosition().equals(origin) && level.getFluidState(origin).is(FluidTags.LAVA)
                    && AgentFluidEgress.touching(level, maid) != null && !AgentFluidEgress.dry(level, maid)
                    && AgentScoutObservation.isUsableStand(level, target),
                    "Expected actual lava contact and adjacent dry stand: " + maid.position());
            var accepted = AgentGoalService.navigateForGoal(level.getServer(), maid.getUUID(), goal,
                    target.getX(), target.getY(), target.getZ());
            require(accepted.ok(), "Egress navigation rejected " + accepted.reason());
            action = accepted.actionId();
            System.out.println("[FluidEgress] contact=" + maid.position() + " target=" + target + " goal=" + goal + " action=" + action);
            h.runAfterDelay(1, () -> sample(240));
        }
        void require(boolean condition, String message) {
            if (condition) return;
            var path = maid.getNavigation().createPath(target, 0);
            System.out.println("[FluidEgress] failure=" + message + " entity=" + maid.position()
                    + " target=" + target + " canReach=" + (path != null && path.canReach()));
            if (path != null) for (int i = 0; i < path.getNodeCount(); i++)
                System.out.println("[FluidEgress] node[" + i + "]=" + path.getNode(i).asBlockPos());
            maid.discard();
            h.assertTrue(false, message);
        }
        void sample(int left) {
            var level = h.getLevel();
            h.assertTrue(owner.position().equals(ownerPos) && !maid.isNoAi() && maid.isAlive()
                    && owner.getUUID().equals(maid.getOwnerUUID()), "Owner or normal maid changed");
            var observation = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
            if (!AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)) {
                var a = observation.getAsJsonObject("action");
                h.assertTrue(a != null && action.equals(a.get("action_id").getAsString())
                        && goal.equals(a.get("goal_id").getAsString()) && target.equals(pos(a.getAsJsonObject("target")))
                        && "arrived".equals(a.get("status").getAsString()) && "arrived".equals(a.get("reason").getAsString())
                        && maid.blockPosition().equals(target) && maid.onGround() && AgentFluidEgress.dry(level, maid)
                        && AgentScoutObservation.isUsableStand(level, target),
                        "Expected same-action dry arrival: feet=" + maid.position() + " receipt=" + a);
                h.runAfterDelay(5, () -> stable(a));
                return;
            }
            h.assertTrue(left > 0, "Egress timeout feet=" + maid.position() + " observation=" + observation);
            h.runAfterDelay(1, () -> sample(left - 1));
        }
        void stable(JsonObject receipt) {
            var level = h.getLevel();
            var later = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject().getAsJsonObject("action");
            h.assertTrue(maid.isAlive() && maid.onGround() && maid.blockPosition().equals(target)
                    && AgentFluidEgress.dry(level, maid) && AgentScoutObservation.isUsableStand(level, target)
                    && !AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)
                    && later != null && action.equals(later.get("action_id").getAsString())
                    && "arrived".equals(later.get("status").getAsString()), "Arrival did not remain stable " + later);
            System.out.println("[FluidEgress] stable feet=" + maid.position() + " receipt=" + receipt);
            h.succeed();
        }
        BlockPos pos(JsonObject p) { return new BlockPos(p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt()); }
    }
}
