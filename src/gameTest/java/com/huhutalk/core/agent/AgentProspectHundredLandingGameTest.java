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
public final class AgentProspectHundredLandingGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 30000)
    public static void hundredRealLandingsAndRetreat(GameTestHelper helper) {
        new Trial(helper).setup();
    }

    private static final class Trial {
        final GameTestHelper h;
        final ServerLevel level;
        final BlockPos entrance = new BlockPos(884_008, 160, 884_008);
        ServerPlayer owner;
        EntityMaid maid;
        HuhuTalkChatCallback callback;
        String id;
        String action;
        BlockPos target;
        int checkpoint;
        int used;
        int damage;

        Trial(GameTestHelper helper) { h = helper; level = helper.getLevel(); }

        void setup() {
            var cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> id);
            for (int cx = (entrance.getX() - 48) >> 4; cx <= (entrance.getX() + 110) >> 4; cx++)
                for (int cz = (entrance.getZ() - 8) >> 4; cz <= (entrance.getZ() + 8) >> 4; cz++) {
                    cleanup.forceChunk(cx, cz); level.getChunk(cx, cz);
                }
            h.assertTrue(entrance.getY() - 108 > level.getMinBuildHeight(), "Insufficient world height");
            // Solid continuous scan margin around the descending line, with an open entrance surface.
            for (int x = -7; x <= 108; x++) for (int z = -7; z <= 7; z++)
                for (int y = -108; y <= 3; y++) {
                    boolean solid = y < 0 && y >= -Math.max(8, x + 8);
                    level.setBlock(entrance.offset(x, y, z), (solid ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
                }
            owner = ProbeOwner.register(level);
            owner.setPos(entrance.getX() - 1.5, entrance.getY(), entrance.getZ() + .5);
            maid = new EntityMaid(level);
            maid.setPos(entrance.getX() + .5, entrance.getY() + .02, entrance.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_PICKAXE));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.OAK_PLANKS, 8), false);
            h.assertTrue(level.addFreshEntity(maid), "Cannot spawn maid");
            awaitGround(80);
        }

        void awaitGround(int left) {
            if (!maid.onGround() || !entrance.equals(maid.blockPosition())) {
                h.assertTrue(left > 0, "Entrance landing failed feet=" + maid.blockPosition());
                h.runAfterDelay(1, () -> awaitGround(left - 1)); return;
            }
            owner.setPos(entrance.getX() - 39.5, entrance.getY(), entrance.getZ() + .5);
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("帮我收集1个铁锭");
            JsonObject begun = parse(AgentGoalService.begin(callback));
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal rejected " + begun);
            id = begun.get("goal_id").getAsString();
            var goal = goal();
            h.assertTrue(goal.origin().position().distSqr(entrance) > 32 * 32
                    && AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), entrance).allowed(), "Protected entrance");
            assumeSurfaceSearch();
            System.out.println("[HundredStairs] fixed script assumes completed surface search goal=" + id);
            BlockPos first = entrance.east().below();
            var result = AgentGoalService.prospectForGoal(level.getServer(), maid.getUUID(), id,
                    first.getX(), first.getY(), first.getZ());
            h.assertTrue(result.ok() && result.navigation() != null && result.navigation().ok(), "First action failed " + result);
            releasePhone();
            h.runAfterDelay(1, () -> awaitFirst(first, 300));
        }

        void awaitFirst(BlockPos first, int left) {
            if (maid.onGround() && first.equals(maid.blockPosition())
                    && !AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), id)) {
                startBatch(33); return;
            }
            h.assertTrue(left > 0, "First action failed feet=" + maid.blockPosition());
            h.runAfterDelay(1, () -> awaitFirst(first, left - 1));
        }

        void startBatch(int next) {
            checkpoint = next;
            int count = next - goal().prospectStair().steps().size();
            var result = AgentGoalService.prospectStairsForGoal(level.getServer(), maid.getUUID(), id, count);
            h.assertTrue(result.ok(), "Batch start failed checkpoint=" + next + " feet=" + maid.blockPosition() + " reason=" + result.reason());
            h.runAfterDelay(1, () -> observeBatch(12000));
        }

        void observeBatch(int left) {
            var stair = goal().prospectStair();
            JsonObject batch = parse(AgentGoalService.prospectStairsSummary(level.getServer(), goal()));
            if ("running".equals(batch.get("status").getAsString())) {
                h.assertTrue(left > 0, "Batch timeout checkpoint=" + checkpoint + " feet=" + maid.blockPosition() + " batch=" + batch);
                h.runAfterDelay(1, () -> observeBatch(left - 1)); return;
            }
            BlockPos expected = entrance.east(checkpoint).below(checkpoint);
            int changed = countChanged(checkpoint);
            int actualDamage = maid.getMainHandItem().getDamageValue();
            h.assertTrue("completed".equals(batch.get("status").getAsString()) && stair.steps().size() == checkpoint
                    && expected.equals(stair.nextStand()) && expected.equals(maid.blockPosition()) && maid.onGround()
                    && level.getBlockState(expected).isAir() && level.getBlockState(expected.above()).isAir()
                    && level.getBlockState(expected.below()).isSolid() && changed == stair.used()
                    && actualDamage == changed && maid.getMainHandItem().is(Items.DIAMOND_PICKAXE),
                    "Landing failed checkpoint=" + checkpoint + " feet=" + maid.blockPosition() + " changed=" + changed
                            + " damage=" + actualDamage + " batch=" + batch + " stair=" + stair.toJson());
            System.out.println("[HundredStairs] checkpoint=" + checkpoint + " feet=" + maid.blockPosition()
                    + " confirmed=" + stair.steps().size() + " broken=" + changed + " damage=" + actualDamage + " batch=" + batch);
            if (checkpoint < 100) { startBatch(checkpoint == 33 ? 64 : 100); return; }
            used = stair.used(); damage = actualDamage;
            h.assertTrue(level.getBlockState(entrance.east(101).below(101)).is(Blocks.STONE), "Step 101 already excavated");
            retreat();
        }

        int countChanged(int through) {
            int count = 0;
            // Each route column began as stone below the surface; count every removed fixture stone.
            for (int x = 1; x <= through + 1; x++) for (int z = -7; z <= 7; z++)
                for (int y = -108; y < 0; y++) if (y >= -Math.max(8, x + 8)
                        && level.getBlockState(entrance.offset(x, y, z)).isAir()) count++;
            return count;
        }

        void retreat() {
            var stair = goal().prospectStair();
            if (maid.blockPosition().equals(entrance)) {
                h.assertTrue(stair.steps().size() == 100 && stair.used() == used && countChanged(100) == used
                        && maid.getMainHandItem().getDamageValue() == damage
                        && level.getBlockState(entrance.east(101).below(101)).is(Blocks.STONE), "Retreat changed excavation");
                System.out.println("[HundredStairs] returned entrance=" + entrance + " confirmed=100 broken=" + used + " damage=" + damage);
                h.succeed(); return;
            }
            var captured = AgentGoalService.captureForPlanning(level.getServer(), maid.getUUID(), id).orElseThrow();
            JsonObject observation = parse(captured.observationJson()).getAsJsonObject("prospect_candidates");
            h.assertTrue(observation != null && observation.has("return_stand") && observation.get("return_stand").isJsonObject(),
                    "No retreat suggestion feet=" + maid.blockPosition() + " observation=" + observation);
            JsonObject pos = observation.getAsJsonObject("return_stand");
            target = new BlockPos(pos.get("x").getAsInt(), pos.get("y").getAsInt(), pos.get("z").getAsInt());
            h.assertTrue(target.equals(stair.previousStand(maid.blockPosition())), "Wrong retreat suggestion " + observation);
            var attempt = AgentGoalService.navigateForGoal(level.getServer(), maid.getUUID(), id,
                    target.getX(), target.getY(), target.getZ(), true);
            h.assertTrue(attempt.ok() && attempt.actionId() != null, "Retreat rejected feet=" + maid.blockPosition() + " target=" + target + " reason=" + attempt.reason());
            action = attempt.actionId();
            h.runAfterDelay(1, () -> awaitRetreat(300));
        }

        void awaitRetreat(int left) {
            h.assertTrue(goal().prospectStair().steps().size() == 100 && goal().prospectStair().used() == used,
                    "Retreat changed progress action=" + action + " feet=" + maid.blockPosition());
            if (!AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), id)) {
                var receipt = AgentGoalService.navigationSnapshot(level.getServer(), maid.getUUID(), id, target, action);
                h.assertTrue(receipt.isPresent() && "arrived".equals(parse(receipt.orElseThrow()).get("status").getAsString())
                                && maid.onGround() && target.equals(maid.blockPosition()),
                        "Retreat failed goal=" + id + " action=" + action + " target=" + target + " feet=" + maid.blockPosition() + " receipt=" + receipt);
                System.out.println("[HundredStairs] retreat goal=" + id + " action=" + action + " feet=" + maid.blockPosition());
                retreat(); return;
            }
            h.assertTrue(left > 0, "Retreat timeout goal=" + id + " action=" + action + " feet=" + maid.blockPosition());
            h.runAfterDelay(1, () -> awaitRetreat(left - 1));
        }

        AgentGoal goal() {
            AgentGoal goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            h.assertTrue(goal != null && id.equals(goal.id()) && !goal.status().terminal(), "Goal lost id=" + id + " feet=" + maid.blockPosition());
            return goal;
        }
        @SuppressWarnings("unchecked")
        void assumeSurfaceSearch() {
            try {
                var method = AgentGoalService.class.getDeclaredMethod("existingState", net.minecraft.server.MinecraftServer.class);
                method.setAccessible(true);
                Object state = method.invoke(null, level.getServer());
                var field = state.getClass().getDeclaredField("goals"); field.setAccessible(true);
                var goals = (Map<UUID, AgentGoal>) field.get(state);
                AgentGoal goal = goals.get(maid.getUUID());
                goals.put(maid.getUUID(), goal.withProspectStair(goal.prospectStair().afterSurfaceSearch()));
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
        void releasePhone() {
            try {
                var method = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                method.setAccessible(true); method.invoke(callback);
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
    }
    private static JsonObject parse(String json) { return JsonParser.parseString(json).getAsJsonObject(); }
}
