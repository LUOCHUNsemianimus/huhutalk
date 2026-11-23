package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 首铁资源记忆的纯边界：只按目标/维度隔离，条目有界，相近但不是同一格的探索位置也算重复，
 * 失败点只在女仆仍站在原出发点附近时排除，真实到达后清除该点旧失败。
 */
public class AgentResourceMemoryTest {

    private static AgentResourceMemory.Resource resource(String kind, int x, int y, int z,
                                                         int standX, int standY, int standZ) {
        return new AgentResourceMemory.Resource(kind, "minecraft:" + kind,
                new BlockPos(x, y, z), new BlockPos(standX, standY, standZ), 1L);
    }

    @Test
    public void goalAndDimensionChangesClearMemory() {
        AgentResourceMemory.State state = AgentResourceMemory.State
                .empty("goal-a", "minecraft:overworld")
                .observeResources(List.of(resource("iron", 1, 64, 1, 0, 64, 0)), 10L);
        assertEquals(1, state.resources().size());
        assertTrue("同一目标/维度保留线索",
                state.ensure("goal-a", "minecraft:overworld").resources().size() == 1);
        assertTrue("新目标不能复用旧线索",
                state.ensure("goal-b", "minecraft:overworld").resources().isEmpty());
        assertTrue("换维度不能复用旧线索",
                state.ensure("goal-a", "minecraft:the_nether").resources().isEmpty());
    }

    @Test
    public void mergedResourcesAreDeduplicatedAndBounded() {
        AgentResourceMemory.State state = AgentResourceMemory.State
                .empty("goal-a", "minecraft:overworld");
        for (int index = 0; index < AgentResourceMemory.MAX_RESOURCES + 3; index++) {
            state = state.observeResources(List.of(
                    resource("iron", index, 64, 0, index, 64, 1)), index);
        }
        assertEquals(AgentResourceMemory.MAX_RESOURCES, state.resources().size());
        assertFalse("最旧线索应被有界裁剪",
                state.resources().stream().anyMatch(r -> r.position().getX() == 0));

        AgentResourceMemory.State updated = state.observeResources(List.of(
                resource("stone", 5, 64, 0, 5, 64, 2)), 99L);
        assertEquals("同一坐标更新类型而不是重复追加",
                AgentResourceMemory.MAX_RESOURCES, updated.resources().size());
        AgentResourceMemory.Resource same = updated.resources().stream()
                .filter(r -> r.position().getX() == 5).findFirst().orElseThrow();
        assertEquals("stone", same.kind());
        assertEquals(new BlockPos(5, 64, 2), same.stand());
    }

    @Test
    public void nearbyButNotEqualVisitedPositionsStillCountAsRepeat() {
        AgentResourceMemory.State state = AgentResourceMemory.State
                .empty("goal-a", "minecraft:overworld")
                .withVisit(new BlockPos(10, 64, 10));
        assertTrue("同一格是重复", state.isNearVisit(new BlockPos(10, 64, 10)));
        assertTrue("相邻一格也是重复", state.isNearVisit(new BlockPos(11, 64, 10)));
        assertTrue("斜向一格也是重复", state.isNearVisit(new BlockPos(11, 64, 11)));
        assertFalse("超过半径的独立方向仍可探索",
                state.isNearVisit(new BlockPos(14, 64, 10)));
    }

    @Test
    public void failedDestinationIsExcludedOnlyAtTheSameOriginUntilArrival() {
        BlockPos target = new BlockPos(-5, 83, 51);
        BlockPos origin = new BlockPos(3, 83, 51);
        AgentResourceMemory.State state = AgentResourceMemory.State
                .empty("goal-a", "minecraft:overworld")
                .withFailure(target, origin, "path_unreachable", 5L);
        assertTrue("同一目标/同一出发点必须排除",
                state.isFailed(target, origin));
        assertTrue("相邻一格的同一站点也不能绕过排除",
                state.isFailed(target, new BlockPos(4, 83, 51)));
        assertFalse("女仆换了明显不同的出发点后允许新路线",
                state.isFailed(target, new BlockPos(20, 83, 51)));
        assertFalse("其他目标不受影响",
                state.isFailed(new BlockPos(20, 83, 51), origin));

        AgentResourceMemory.State arrived = state.withVisit(target);
        assertFalse("真实到达后清除该点旧失败",
                arrived.isFailed(target, origin));
    }

    @Test
    public void adjacentArrivalPreservesFailureAndExactArrivalClearsOnlyItsOwnTarget() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos target = new BlockPos(8, 64, 0);
        BlockPos adjacent = target.east();
        BlockPos other = target.east(2);
        AgentResourceMemory.State failed = AgentResourceMemory.State.empty("goal", "overworld")
                .withFailure(target, origin, "path_unreachable", 1L)
                .withFailure(other, origin, "path_unreachable", 2L);
        AgentResourceMemory.State approximate = failed.withVisit(adjacent);
        assertEquals(List.of(adjacent), approximate.visits());
        assertEquals(2, approximate.failures().size());
        assertTrue(approximate.isFailed(target, origin));
        assertFalse(approximate.isFailed(target, adjacent));
        AgentResourceMemory.State exact = approximate.withVisit(target);
        assertEquals(1, exact.failures().size());
        assertEquals(other, exact.failures().get(0).target());
    }

    @Test
    public void failuresAreBoundedAndNearestMatchingResourceIsStable() {
        AgentResourceMemory.State state = AgentResourceMemory.State
                .empty("goal-a", "minecraft:overworld");
        for (int index = 0; index < AgentResourceMemory.MAX_FAILURES + 2; index++) {
            state = state.withFailure(new BlockPos(index * 3, 64, 0),
                    new BlockPos(0, 64, 0), "target_too_far", index);
        }
        assertEquals(AgentResourceMemory.MAX_FAILURES, state.failures().size());
        assertFalse(state.isFailed(new BlockPos(0, 64, 0), new BlockPos(0, 64, 0)));
        assertTrue(state.isFailed(
                new BlockPos((AgentResourceMemory.MAX_FAILURES + 1) * 3, 64, 0),
                new BlockPos(0, 64, 0)));

        state = state.observeResources(List.of(
                resource("iron", 8, 64, 0, 7, 64, 0),
                resource("iron", 2, 64, 0, 1, 64, 0)), 10L);
        assertEquals("按坐标稳定返回",
                new BlockPos(2, 64, 0), state.matching("iron").get(1).position());
    }
    @Test
    public void dropsAreDirectedBoundedAndPreservedByCopies() {
        BlockPos high = new BlockPos(0, 70, 0);
        BlockPos low = new BlockPos(1, 68, 0);
        AgentResourceMemory.State state = AgentResourceMemory.State.empty("goal", "overworld")
                .withDrop(high, low, 1).withDrop(low, high, 2)
                .withVisit(low).withFailure(high, low, "blocked", 3)
                .observeResources(List.of(resource("iron", 1, 64, 1, 0, 64, 0)), 4);
        assertEquals(2, state.drops().size());
        assertEquals(high, state.drops().get(0).from());
        assertEquals(low, state.drops().get(1).from());
        state = state.withDrop(high, low, 5).withDrop(high, low.east(), 6)
                .withDrop(high, low.east(2), 7);
        assertEquals(3, state.drops().size());
        assertEquals(5, state.drops().get(0).tick());
        assertTrue(state.ensure("other", "overworld").drops().isEmpty());
        assertTrue(state.ensure("goal", "nether").drops().isEmpty());
    }
}
