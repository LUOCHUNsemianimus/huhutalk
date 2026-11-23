package com.huhutalk.core.agent;

import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * 首铁预算的纯边界：40 起步、四个不同里程碑各一次、重复不加、120 硬上限、
 * 第 40 次后的有效里程延长、存档往返以及老存档的保守恢复。
 */
public class AgentFirstIngotBudgetTest {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-0000000000e2");
    private static final String GOAL = "goal-e1";

    private static AgentFirstIngotBudget.Progress progress() {
        return AgentFirstIngotBudget.Progress.fresh();
    }

    @Test
    public void startsAtFortyAndEachDistinctMilestoneAddsTwentyUpToHardCap() {
        AgentFirstIngotBudget.Progress value = progress();
        assertEquals(40, AgentFirstIngotBudget.BASE_LIMIT);
        assertEquals(40, value.limit());
        assertTrue(value.canReserve());

        value = value.claim(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
        assertEquals(60, value.limit());
        value = value.claim(AgentFirstIngotBudget.Milestone.STONE_PICKAXE);
        assertEquals(80, value.limit());
        value = value.claim(AgentFirstIngotBudget.Milestone.FURNACE);
        assertEquals(100, value.limit());
        value = value.claim(AgentFirstIngotBudget.Milestone.RAW_IRON);
        assertEquals(120, value.limit());
        assertEquals(4, value.claimed().size());
    }

    @Test
    public void duplicateMilestoneNeverGrantsASecondBonus() {
        AgentFirstIngotBudget.Progress once =
                progress().claim(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
        AgentFirstIngotBudget.Progress twice =
                once.claim(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
        assertSame("重复认领必须原样返回，不产生新额度", once, twice);
        assertEquals(60, twice.limit());
        assertEquals(1, twice.claimed().size());
    }

    @Test
    public void reservationStopsExactlyAtLimitAndTheFortiethMilestoneStillExtends() {
        AgentFirstIngotBudget.Progress value = progress();
        for (int index = 0; index < 40; index++) {
            assertTrue("第 " + (index + 1) + " 次仍在基础额度内", value.canReserve());
            value = value.reserve();
        }
        assertEquals(40, value.used());
        assertFalse("第 40 次后必须先等动作结果", value.canReserve());
        assertSame(value, value.reserve());

        // 第 40 次提交的真实里程碑将上限提高到 60，下一轮可以继续。
        AgentFirstIngotBudget.Progress extended =
                value.claim(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE);
        assertEquals(40, extended.used());
        assertEquals(60, extended.limit());
        assertTrue(extended.canReserve());
        AgentFirstIngotBudget.Progress next = extended.reserve();
        assertEquals(41, next.used());
    }

    @Test
    public void hardCapCannotBeExceededByAnyReservation() {
        AgentFirstIngotBudget.Progress value = progress()
                .claim(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE)
                .claim(AgentFirstIngotBudget.Milestone.STONE_PICKAXE)
                .claim(AgentFirstIngotBudget.Milestone.FURNACE)
                .claim(AgentFirstIngotBudget.Milestone.RAW_IRON);
        assertEquals(120, value.limit());
        for (int index = 0; index < 120; index++) {
            value = value.reserve();
        }
        assertEquals(120, value.used());
        assertFalse(value.canReserve());
        assertSame(value, value.reserve());
        assertEquals(0, value.remaining());
    }

    @Test
    public void progressSurvivesGoalSavedDataRoundTrip() {
        AgentGoal goal = AgentGoal.begin(GOAL, OWNER, "stable-e1", MAID,
                ResourceKey.create(Registries.DIMENSION,
                        ResourceLocation.tryParse("minecraft:overworld")),
                "取得1铁锭", 100L, AgentGoalProgress.Contract.unverified("test"),
                AgentGoalProgress.Baseline.of(Map.of()))
                .withPlanningBudget(new AgentFirstIngotBudget.Progress(57,
                        EnumSet.of(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE,
                                AgentFirstIngotBudget.Milestone.STONE_PICKAXE)));
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal);
        CompoundTag tag = data.save(new CompoundTag(), null);
        AgentGoal reread = AgentGoalSavedData.load(tag, null).get(MAID);

        assertNotNull(reread);
        assertEquals(57, reread.planningBudget().used());
        assertEquals(80, reread.planningBudget().limit());
        assertTrue(reread.planningBudget().claimed()
                .contains(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE));
        assertTrue(reread.planningBudget().claimed()
                .contains(AgentFirstIngotBudget.Milestone.STONE_PICKAXE));
        assertFalse(reread.planningBudget().claimed()
                .contains(AgentFirstIngotBudget.Milestone.RAW_IRON));
    }

    @Test
    public void legacySaveWithoutBudgetStaysAtConservativeForty() {
        // 老存档没有 planning_budget 复合标签：恢复为 0/40/未认领，不赠送任何奖励。
        assertEquals(0, AgentFirstIngotBudget.load(new CompoundTag()).used());
        assertEquals(40, AgentFirstIngotBudget.load(new CompoundTag()).limit());

        AgentGoal goal = AgentGoal.begin(GOAL, OWNER, "stable-e1", MAID,
                ResourceKey.create(Registries.DIMENSION,
                        ResourceLocation.tryParse("minecraft:overworld")),
                "取得1铁锭", 100L, AgentGoalProgress.Contract.unverified("test"),
                AgentGoalProgress.Baseline.of(Map.of()));
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(goal);
        CompoundTag tag = data.save(new CompoundTag(), null);
        ListTag goals = tag.getList("goals", Tag.TAG_COMPOUND);
        assertEquals(1, goals.size());
        goals.getCompound(0).remove("planning_budget");

        AgentGoal reread = AgentGoalSavedData.load(tag, null).get(MAID);
        assertNotNull(reread);
        assertEquals(0, reread.planningBudget().used());
        assertEquals(40, reread.planningBudget().limit());
        assertTrue(reread.planningBudget().claimed().isEmpty());
    }

    @Test
    public void unknownMilestoneIdIsIgnoredAndCannotInflateLimit() {
        CompoundTag goalTag = new CompoundTag();
        CompoundTag budget = new CompoundTag();
        budget.putInt("used", 40);
        budget.putInt("limit", 120);
        ListTag claimed = new ListTag();
        claimed.add(StringTag.valueOf("wooden_pickaxe"));
        claimed.add(StringTag.valueOf("player_gift"));
        budget.put("claimed", claimed);
        goalTag.put("planning_budget", budget);

        AgentFirstIngotBudget.Progress value = AgentFirstIngotBudget.load(goalTag);
        assertEquals(40, value.used());
        assertEquals(60, value.limit());
        assertEquals(1, value.claimed().size());
        assertEquals("未知历史不能凭存档里的旧上限字段送额度", 20, value.remaining());
        assertTrue("只保留一个合法里程碑的 20 次奖励", value.canReserve());
    }
}
