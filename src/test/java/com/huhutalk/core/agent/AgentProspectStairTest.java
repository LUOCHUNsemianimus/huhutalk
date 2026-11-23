package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 单目标唯一阶梯的纯几何/持久化边界：首个台阶固定入口与方向、相邻台阶只能同方向
 * 下降最多一格、女仆未走到最新台阶不能继续、64 块上限和停止原因跨存档回读不丢失。
 */
public class AgentProspectStairTest {

    private static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID MAID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final ResourceKey<Level> OVERWORLD = ResourceKey.create(Registries.DIMENSION,
            ResourceLocation.tryParse("minecraft:overworld"));

    private static AgentGoal goal(AgentProspectStair.State state) {
        AgentGoalProgress.Contract contract = AgentGoalProgress.Contract.verified(
                List.of(new AgentGoalProgress.Requirement("minecraft:iron_ingot", 1)));
        return AgentGoal.begin("goal-stair", OWNER, "stable-stair", MAID, OVERWORLD,
                "取得1铁锭", 100L, contract, AgentGoalProgress.Baseline.of(Map.of()))
                .withProspectStair(state);
    }

    @Test
    public void firstStepFixesEntranceAndDirectionThenOnlyAdjacentStepsAdvance() {
        BlockPos entrance = new BlockPos(0, 64, 0);
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-stair")
                .start(entrance, Direction.EAST, new BlockPos(1, 63, 0), 2);

        assertTrue(state.started());
        assertEquals(entrance, state.entrance());
        assertEquals(Direction.EAST, state.direction());
        assertEquals(new BlockPos(1, 63, 0), state.nextStand());
        assertEquals(2, state.used());

        AgentProspectStair.State advanced = state.advance(new BlockPos(2, 63, 0), 1);
        assertEquals(3, advanced.used());
        assertEquals(new BlockPos(2, 63, 0), advanced.nextStand());
        assertEquals(2, advanced.steps().size());

        AgentProspectStair.State jumped = state.advance(new BlockPos(3, 62, 0), 1);
        assertEquals("不能跳格", "invalid_stair_step", jumped.stoppedReason());
        assertEquals("跳格不能消耗或新增台阶", state.steps(), jumped.steps());
        AgentProspectStair.State reversed = state.advance(new BlockPos(0, 63, 0), 1);
        assertEquals("不能反向", "invalid_stair_step", reversed.stoppedReason());
        AgentProspectStair.State ascended = state.advance(new BlockPos(2, 64, 0), 1);
        assertEquals("不能升高", "invalid_stair_step", ascended.stoppedReason());
        AgentProspectStair.State dropped = state.advance(new BlockPos(2, 61, 0), 1);
        assertEquals("不能一次下降两格", "invalid_stair_step", dropped.stoppedReason());
    }

    @Test
    public void maidMustActuallyReachTheLatestStepBeforeContinuing() {
        BlockPos entrance = new BlockPos(0, 64, 0);
        BlockPos latest = new BlockPos(1, 63, 0);
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-stair")
                .start(entrance, Direction.EAST, latest, 2);

        assertTrue(state.atNextStand(latest));
        assertFalse("还站在入口时不能把最新台阶当作已到达", state.atNextStand(entrance));
        assertEquals("在入口时先走回最新台阶", latest, state.returnStand(entrance));
        assertEquals("离开阶梯时先回固定入口", entrance,
                state.returnStand(new BlockPos(50, 70, 50)));
        assertNull("尚未开工没有返回点",
                AgentProspectStair.State.fresh("goal-stair").returnStand(entrance));
    }

    @Test
    public void totalBudgetIsHardCappedAt64AndStopReasonIsSticky() {
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-stair");
        for (int index = 0; index < 80; index++) {
            state = state.consume(1);
        }
        assertEquals(AgentProspectStair.MAX_TOTAL_BLOCKS, state.used());
        assertEquals(0, state.remaining());

        AgentProspectStair.State stopped = state.stop("iron_exposed");
        assertTrue(stopped.stopped());
        assertEquals("iron_exposed", stopped.stoppedReason());
        assertEquals("停止不改变已用块数", state.used(), stopped.used());
        assertEquals("停止原因不会被空原因覆盖", stopped, stopped.stop(""));
    }

    @Test
    public void corruptedOrJumpingStepPathIsNotAccepted() {
        BlockPos entrance = new BlockPos(0, 64, 0);
        AgentProspectStair.State sanitized = new AgentProspectStair.State("goal-stair", entrance,
                Direction.EAST, List.of(new BlockPos(5, 60, 5)), 2, "");
        assertTrue("跳跃台阶必须被丢弃", sanitized.steps().isEmpty());
        assertNull(sanitized.nextStand());

        AgentProspectStair.State diagonal = AgentProspectStair.State.fresh("goal-stair")
                .start(entrance, Direction.EAST, new BlockPos(1, 64, 1), 1);
        assertFalse("斜向不算同方向紧邻台阶", diagonal.started());
    }

    @Test
    public void savedStairRoundTripKeepsDirectionStepsAndBudget() {
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-stair")
                .start(new BlockPos(0, 64, 0), Direction.SOUTH, new BlockPos(0, 64, 1), 2)
                .advance(new BlockPos(0, 63, 2), 1)
                .stop("guard:facility_nearby");
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal(state));

        AgentGoal reread = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null)
                .get(MAID);
        assertNotNull(reread);
        AgentProspectStair.State stair = reread.prospectStair();
        assertEquals(3, stair.used());
        assertEquals(Direction.SOUTH, stair.direction());
        assertEquals(new BlockPos(0, 64, 0), stair.entrance());
        assertEquals(2, stair.steps().size());
        assertEquals(new BlockPos(0, 63, 2), stair.nextStand());
        assertTrue(stair.stopped());
        assertEquals("guard:facility_nearby", stair.stoppedReason());
    }

    @Test
    public void recoveryMarkerSurvivesStateChangesAndLegacyNbt() {
        BlockPos entrance = new BlockPos(0, 64, 0);
        AgentProspectStair.State state = AgentProspectStair.State.fresh("goal-stair")
                .markRecoveryUsed().begin(entrance, Direction.EAST)
                .advance(new BlockPos(1, 63, 0), 1).consume(1).stop("stopped");
        assertTrue(state.recoveryUsed());
        assertTrue(state.invalid("invalid").recoveryUsed());
        CompoundTag tag = new CompoundTag();
        AgentProspectStair.save(tag, state);
        assertTrue(AgentProspectStair.load(tag, "goal-stair").recoveryUsed());
        tag.getCompound("prospect_stair").remove("recovery_used");
        assertFalse(AgentProspectStair.load(tag, "goal-stair").recoveryUsed());
        assertFalse(new AgentProspectStair.State("goal-stair", entrance, Direction.EAST,
                List.of(), 0, "").recoveryUsed());
    }

    @Test
    public void exposedIronStopsProspectingInEveryToolStage() {
        assertEquals("木镐阶段当前视野确认露铁也必须停止探挖",
                "iron_exposed", AgentProspectAction.ineligibleReason(true, true, false, 1,
                        true, false, false, true, 0, false, 64, true));
        assertEquals("没有可挖石镐时露铁仍是优先停止事实",
                "iron_exposed", AgentProspectAction.ineligibleReason(true, true, false, 1,
                        false, false, false, true, 0, false, 64, true));
        assertEquals("石镐阶段确认露铁同样停止探挖",
                "iron_exposed", AgentProspectAction.ineligibleReason(true, true, false, 1,
                        true, true, false, false, 0, false, 64, true));
        assertNull("没有露铁时原有准入不变",
                AgentProspectAction.ineligibleReason(true, true, false, 1,
                        true, false, false, false, 0, false, 64, false));
    }

    @Test
    public void legacySaveWithoutStairFieldStartsFreshButStillAt64Cap() {
        AgentGoalProgress.Contract contract = AgentGoalProgress.Contract.verified(
                List.of(new AgentGoalProgress.Requirement("minecraft:iron_ingot", 1)));
        AgentGoal legacy = AgentGoal.begin("goal-legacy", OWNER, "stable-legacy", MAID,
                OVERWORLD, "取得1铁锭", 100L, contract, AgentGoalProgress.Baseline.of(Map.of()));
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(legacy);
        CompoundTag saved = data.save(new CompoundTag(), null);
        // 模拟旧版本目标标签：删除新阶梯字段后回读。
        CompoundTag goalTag = saved.getList("goals", net.minecraft.nbt.Tag.TAG_COMPOUND)
                .getCompound(0);
        goalTag.remove("prospect_stair");

        AgentGoal reread = AgentGoalSavedData.load(saved, null).get(MAID);
        assertNotNull(reread);
        assertFalse("旧存档不能凭空声称已有阶梯", reread.prospectStair().started());
        assertEquals(0, reread.prospectStair().used());
        assertEquals(AgentProspectStair.MAX_TOTAL_BLOCKS, reread.prospectStair().remaining());
    }
}
