package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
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
public final class AgentProspectTurnGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void partialWetStepTurnsFromConfirmedStand(GameTestHelper helper) {
        new Trial(helper, false).setup();
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void unreachableStepTurnsFromConfirmedStand(GameTestHelper helper) {
        new Trial(helper, true).setup();
    }

    private static final class Trial {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final MinecraftServer server;
        private final BlockPos entrance;
        private final BlockPos first;
        private final BlockPos wetFoot;
        private final BlockPos water;
        private EntityMaid maid;
        private ServerPlayer owner;
        private String goalId;
        private HuhuTalkChatCallback callback;
        private net.minecraft.world.phys.Vec3 previous;
        private int stable;
        private AgentGoalService.ResourceAttempt firstAction;
        private final boolean unreachable;

        Trial(GameTestHelper helper, boolean unreachable) {
            this.helper = helper;
            this.unreachable = unreachable;
            entrance = new BlockPos(872_008, 64, unreachable ? 872_136 : 872_008);
            first = entrance.north().below();
            wetFoot = first.north().below();
            water = wetFoot.west();
            level = helper.getLevel();
            server = level.getServer();
        }

        void setup() {
            var cleanup = new AgentGameTestCleanup(helper, () -> owner, () -> maid, () -> callback, () -> goalId);
            for (int dx = -3; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                int x = (entrance.getX() >> 4) + dx;
                int z = (entrance.getZ() >> 4) + dz;
                cleanup.forceChunk(x, z);
                level.getChunk(x, z);
            }
            for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) for (int y = -5; y <= 3; y++) {
                level.setBlock(entrance.offset(x, y, z), (y < 0 ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
            }
            if (!unreachable) level.setBlock(water, Blocks.WATER.defaultBlockState(), 2);
            owner = ProbeOwner.register(level);
            owner.setPos(entrance.getX() - 1.5, entrance.getY(), entrance.getZ() + .5);
            maid = new EntityMaid(level);
            maid.setPos(entrance.getX() + .5, entrance.getY() + .02, entrance.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired();
            maid.setHomeModeEnable(false);
            maid.setOrderedToSit(true);
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_PICKAXE));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.OAK_PLANKS, 8), false);
            helper.assertTrue(level.addFreshEntity(maid), "Could not spawn the test maid");
            helper.runAfterDelay(1, () -> awaitStart(80));
        }

        void awaitStart(int left) {
            var now = maid.position();
            boolean ready = level.getEntity(maid.getUUID()) == maid && !maid.isNoAi() && maid.onGround()
                    && !maid.isInWater() && !maid.isInLava() && entrance.equals(maid.blockPosition())
                    && AgentScoutObservation.isUsableStand(level, entrance) && maid.getNavigation().isDone()
                    && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                    && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty();
            stable = ready && previous != null && now.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = now;
            if (stable < 2) {
                helper.assertTrue(left > 0, "Dry start did not settle: " + context());
                helper.runAfterDelay(1, () -> awaitStart(left - 1));
                return;
            }
            maid.setOrderedToSit(false);
            begin();
        }

        void begin() {
            owner.setPos(entrance.getX() - 39.5, entrance.getY(), entrance.getZ() + .5);
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("帮我收集1个铁锭");
            var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            helper.assertTrue(result.get("ok").getAsBoolean(), result.toString());
            goalId = result.get("goal_id").getAsString();
            assumeCompletedSurfaceSearch();
            firstAction = AgentGoalService.prospectForGoal(server, maid.getUUID(), goalId,
                    first.getX(), first.getY(), first.getZ());
            String dispatch = "action=" + firstAction + " " + context();
            System.out.println("[ProspectTurn] first dispatch " + dispatch);
            helper.assertTrue(firstAction.ok(), "First excavation failed: " + dispatch);
            helper.assertTrue(firstAction.navigation() != null && firstAction.navigation().ok(),
                    "First navigation rejected: " + dispatch);
            waitAt(first, 100, unreachable ? this::openUnreachableStep : this::openWetHead);
        }

        void openUnreachableStep() {
            level.setBlock(wetFoot.above(2), Blocks.STONE_SLAB.defaultBlockState(), 2);
            int used = stair().used();
            int damage = maid.getMainHandItem().getDamageValue();
            var candidates = prospectObservation().getAsJsonArray("candidates");
            com.google.gson.JsonObject chosen = null;
            for (var element : candidates) {
                var candidate = element.getAsJsonObject();
                if (wetFoot.equals(position(candidate.getAsJsonObject("stand")))) chosen = candidate;
            }
            helper.assertTrue(chosen != null, "Expected the obstructed step to be offered: " + prospectObservation());
            BlockPos target = position(chosen);
            var action = AgentGoalService.prospectForGoal(server, maid.getUUID(), goalId,
                    target.getX(), target.getY(), target.getZ());
            System.out.println("[ProspectTurn] unreachable action=" + action + " " + context());
            helper.assertTrue(action.ok() && action.navigation() != null && !action.navigation().ok()
                    && ("no_path".equals(action.navigation().reason())
                    || "path_unreachable".equals(action.navigation().reason())), "Expected native synchronous rejection: " + action);
            var after = stair();
            helper.assertTrue(first.equals(maid.blockPosition()) && maid.onGround()
                    && level.getBlockState(wetFoot).isAir() && after.used() > used
                    && maid.getMainHandItem().getDamageValue() > damage
                    && first.equals(after.nextStand()) && after.abandonedStands().contains(wetFoot)
                    && entrance.equals(after.previousStand(first)), "Rejected tail must preserve excavation and route: " + after.toJson());
            var next = prospectObservation().getAsJsonArray("candidates").get(0).getAsJsonObject();
            BlockPos turned = position(next.getAsJsonObject("stand"));
            helper.assertTrue(!wetFoot.equals(turned), "Rejected stand was offered again");
            dig(position(next));
            waitAt(turned, 100, () -> {
                var finished = stair();
                helper.assertTrue(first.equals(finished.previousStand(turned))
                        && entrance.equals(finished.previousStand(first)) && finished.used() > after.used(),
                        "Turn must land on a new route: " + finished.toJson());
                System.out.println("[ProspectTurn] rejected=" + wetFoot + " turned=" + turned + " used=" + finished.used());
                helper.succeed();
            });
        }

        @SuppressWarnings("unchecked")
        void assumeCompletedSurfaceSearch() {
            try {
                var existing = AgentGoalService.class.getDeclaredMethod("existingState", MinecraftServer.class);
                existing.setAccessible(true);
                Object state = existing.invoke(null, server);
                var field = state.getClass().getDeclaredField("goals");
                field.setAccessible(true);
                var goals = (Map<UUID, AgentGoal>) field.get(state);
                AgentGoal goal = goals.get(maid.getUUID());
                goals.put(maid.getUUID(), goal.withProspectStair(goal.prospectStair().afterSurfaceSearch()));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        void openWetHead() {
            dig(wetFoot.above());
            AgentProspectStair.State stopped = stair();
            helper.assertTrue(stopped.used() == 2 && first.equals(stopped.nextStand())
                    && "guard:liquid_adjacent".equals(stopped.stoppedReason())
                    && level.getBlockState(wetFoot.above()).isAir() && level.getBlockState(wetFoot).is(Blocks.STONE),
                    "Only the upper block should be opened: " + stopped.toJson());
            setSides(Blocks.OBSIDIAN);
            var retreat = prospectObservation();
            var returnStand = retreat.getAsJsonObject("return_stand");
            helper.assertTrue("unavailable".equals(retreat.get("status").getAsString())
                    && returnStand != null && entrance.equals(position(returnStand)), "Expected the confirmed retreat: " + retreat);
            setSides(Blocks.STONE);
            var prospect = prospectObservation();
            helper.assertTrue("available".equals(prospect.get("status").getAsString()), prospect.toString());
            var candidate = prospect.getAsJsonArray("candidates").get(0).getAsJsonObject();
            var stand = candidate.getAsJsonObject("stand");
            BlockPos turned = position(stand);
            helper.assertTrue(turned.getX() != first.getX(), "Expected a side step rather than continuing into the water");
            dig(position(candidate));
            waitAt(turned, 100, () -> finish(turned));
        }

        private void setSides(net.minecraft.world.level.block.Block block) {
            for (BlockPos side : List.of(first.east(), first.west())) {
                level.setBlock(side, block.defaultBlockState(), 2);
                level.setBlock(side.below(), block.defaultBlockState(), 2);
            }
        }

        private com.google.gson.JsonObject prospectObservation() {
            var observation = AgentGoalService.captureForPlanning(server, maid.getUUID(), goalId).orElseThrow();
            return JsonParser.parseString(observation.observationJson()).getAsJsonObject()
                    .getAsJsonObject("prospect_candidates");
        }

        void finish(BlockPos turned) {
            var finished = stair();
            helper.assertTrue(!finished.stopped() && finished.direction() != Direction.NORTH
                    && finished.previousStand(turned).equals(first) && finished.previousStand(first).equals(entrance)
                    && finished.used() > 2 && level.getBlockState(wetFoot).is(Blocks.STONE)
                    && level.getFluidState(water).isSource() && level.getBlockState(entrance.below()).is(Blocks.STONE),
                    "Turn must preserve the budget, old footholds and solid wall at the water: " + finished.toJson());
            System.out.println("[ProspectTurn] first=" + first + " wetFoot=" + wetFoot + " water=" + water
                    + " turned=" + turned + " used=" + finished.used());
            helper.succeed();
        }

        void dig(BlockPos block) {
            var action = AgentGoalService.prospectForGoal(server, maid.getUUID(), goalId,
                    block.getX(), block.getY(), block.getZ());
            helper.assertTrue(action.ok(), "Could not prospect " + block + ": " + action.reason());
        }

        AgentProspectStair.State stair() {
            AgentGoal goal = AgentGoalService.goalFor(server, maid.getUUID());
            helper.assertTrue(goalId.equals(goal.id()) && goal.status() == AgentGoal.Status.ACTIVE,
                    "The prospect must keep the original goal active");
            return goal.prospectStair();
        }

        void waitAt(BlockPos target, int left, Runnable next) {
            if (maid.onGround() && target.equals(maid.blockPosition())
                    && (goalId == null || !AgentGoalService.hasRunningNavigation(server, maid.getUUID(), goalId))) {
                next.run();
                return;
            }
            helper.assertTrue(left > 0, "Navigation did not reach " + target + ": firstAction=" + firstAction
                    + " observation=" + (callback == null ? null : AgentGoalService.observe(callback)) + " " + context());
            helper.runAfterDelay(1, () -> waitAt(target, left - 1, next));
        }

        String context() {
            return "feet=" + maid.position() + " block=" + maid.blockPosition() + " grounded=" + maid.onGround()
                    + " velocity=" + maid.getDeltaMovement() + " nativeDone=" + maid.getNavigation().isDone()
                    + " nativePath=" + maid.getNavigation().getPath()
                    + " walkTarget=" + maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                    + " brainPath=" + maid.getBrain().getMemory(MemoryModuleType.PATH)
                    + " ownedNavigation=" + (goalId != null && AgentGoalService.hasRunningNavigation(server, maid.getUUID(), goalId));
        }

        private static BlockPos position(com.google.gson.JsonObject json) {
            return new BlockPos(json.get("x").getAsInt(), json.get("y").getAsInt(), json.get("z").getAsInt());
        }
    }
}
