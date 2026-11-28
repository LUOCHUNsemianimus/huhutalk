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
    @Test
    public void compactObservationIncludesConsumedStone() {
        var stone = new BlockPos(2, 64, 3);
        var memory = AgentResourceMemory.State.empty("goal", "world").withConsumedStone(stone);
        var scout = new AgentScoutObservation.Scan(0, 0, AgentScoutObservation.ResourceTarget.STONE, List.of(), List.of());
        var scan = new AgentOreObservation.ResourceScan(0, 0, 0, false, false, false, List.of(), List.of());
        var place = new AgentCraftAction.PlaceScan(List.of(), 0, false);
        var json = com.google.gson.JsonParser.parseString("{" + AgentGoalObservation.compactCoordinates(scout, scan, place,
                AgentFirstIngotPrerequisites.TableMemory.NONE, null, memory) + "}").getAsJsonObject();
        var entry = json.getAsJsonObject("resource_memory").getAsJsonArray("consumed_resources").get(0).getAsJsonObject();
        assertEquals("stone", entry.get("kind").getAsString());
        assertEquals(2, entry.getAsJsonObject("position").get("x").getAsInt());
        assertEquals(64, entry.getAsJsonObject("position").get("y").getAsInt());
        assertEquals(3, entry.getAsJsonObject("position").get("z").getAsInt());
    }
    @Test
    public void consumedStoneIsExactBoundedAndSurvivesOtherUpdates() {
        var origin = new BlockPos(0, 64, 0);
        var stone = resource("stone", 2, 64, 0, 0, 64, 0);
        var state = AgentResourceMemory.State.empty("goal", "world")
                .observeResources(List.of(stone), 1).withConsumedStone(stone.position())
                .withVisit(origin).withFailure(origin.east(), origin, "blocked", 2)
                .withDrop(origin, origin.below(), 3).withResources(List.of());
        assertTrue(state.stoneConsumed(stone.position()));
        assertFalse(state.stoneConsumed(stone.position().east()));
        assertTrue(state.resources().isEmpty());
        assertFalse(state.ensure("other", "world").stoneConsumed(stone.position()));
        assertFalse(state.ensure("goal", "other").stoneConsumed(stone.position()));
        state = state.observeResources(List.of(resource("log", 2, 64, 0, 0, 64, 0)), 4);
        assertTrue(state.stoneConsumed(stone.position()));
        state = state.observeResources(List.of(stone), 5);
        assertFalse(state.stoneConsumed(stone.position()));
        for (int i = 0; i <= AgentResourceMemory.MAX_RESOURCES; i++)
            state = state.withConsumedStone(origin.offset(i, 0, 0));
        assertEquals(AgentResourceMemory.MAX_RESOURCES, state.consumedStone().size());
        assertFalse(state.stoneConsumed(origin));
        assertTrue(state.stoneConsumed(origin.east()));
    }

    @Test
    public void relayGeometryRequiresMatchingIdentityOriginAndObservation() {
        BlockPos target = new BlockPos(40, 64, 0);
        BlockPos feet = new BlockPos(0, 64, 0);
        var unloaded = new AgentResourceMemory.ReachGeometry(List.of(), List.of(true), false);
        var loadedEmpty = new AgentResourceMemory.ReachGeometry(List.of(), List.of(true), true);
        var changed = new AgentResourceMemory.ReachGeometry(List.of(), List.of(false), false);
        var memory = AgentResourceMemory.State.empty("goal", "overworld")
                .withLogReachFailure(target, "minecraft:oak_log", feet, unloaded, true);
        assertTrue(memory.logReachFailed(target, "minecraft:oak_log", feet, unloaded));
        assertFalse(memory.logReachFailed(target, "minecraft:oak_log", feet, loadedEmpty));
        assertFalse(memory.logReachFailed(target, "minecraft:oak_log", feet, changed));
        assertFalse(memory.logReachFailed(target, "minecraft:birch_log", feet, unloaded));
        assertFalse(memory.logReachFailed(target.east(), "minecraft:oak_log", feet, unloaded));
        assertFalse(memory.logReachFailed(target, "minecraft:oak_log", feet.east(), unloaded));
        assertFalse(memory.ensure("other", "overworld").logReachFailed(target, "minecraft:oak_log", feet, unloaded));
        var direct = AgentResourceMemory.State.empty("goal", "overworld")
                .withLogReachFailure(target, "minecraft:oak_log", feet, unloaded);
        assertFalse(direct.logReachFailed(target, "minecraft:oak_log", feet, unloaded));
        assertTrue(AgentResourceMemory.UnreachableTable.shouldRecord(true, true, true,
                "relay_no_progress", target, target));
        assertFalse(AgentResourceMemory.UnreachableTable.shouldRecord(true, true, true,
                "relay_no_progress", target, target.east()));
    }

    @Test
    public void stoneApproachAdmissionUsesOriginTargetAndImmediateReach() {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos target = new BlockPos(20, 64, 0);
        var memory = AgentResourceMemory.State.empty("goal", "overworld")
                .withFailure(target, origin, AgentResourceMemory.STONE_APPROACH_EXHAUSTED, 1);
        assertTrue(AgentGoalService.stoneApproachBlocked(memory, target, origin, false));
        assertTrue(AgentGoalService.stoneApproachBlocked(memory, target, origin.east(), false));
        assertFalse(AgentGoalService.stoneApproachBlocked(memory, target, origin.east(20), false));
        assertFalse(AgentGoalService.stoneApproachBlocked(memory, target.east(), origin, false));
        assertFalse(AgentGoalService.stoneApproachBlocked(memory, target, origin, true));
        assertFalse(AgentGoalService.stoneApproachBlocked(memory.ensure("other", "overworld"), target, origin, false));
    }

    @Test
    public void observedReplacementClearsOldLogFailureButSameIdentityDoesNot() {
        var feet = new BlockPos(0, 64, 0);
        var target = feet.east(4);
        var geometry = new AgentResourceMemory.ReachGeometry(List.of(), List.of(true));
        var oak = new AgentResourceMemory.Resource("log", "minecraft:oak_log", target, feet, 1);
        var birch = new AgentResourceMemory.Resource("log", "minecraft:birch_log", target, feet, 2);
        var state = AgentResourceMemory.State.empty("goal", "overworld").observeResources(List.of(oak), 1)
                .withLogReachFailure(target, oak.id(), feet, geometry);
        state = state.observeResources(List.of(oak), 2);
        assertTrue(state.hasLogReachFailure(target, oak.id(), feet));
        state = state.observeResources(List.of(birch), 3).observeResources(List.of(oak), 4);
        assertFalse(state.hasLogReachFailure(target, oak.id(), feet));
    }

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
    @Test
    public void stationsSurviveOrdinaryRefreshAndFailuresDoNotForgetTargets() {
        BlockPos furnace = new BlockPos(4, 64, 0);
        BlockPos origin = BlockPos.ZERO;
        var state = AgentResourceMemory.State.empty("goal", "overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("station", "minecraft:furnace",
                        furnace, origin, 1)), 1).withFailure(furnace, origin, "path_unreachable", 2);
        for (int x = 10; x < 30; x++) {
            state = state.observeResources(List.of(resource("stone", x, 64, 0, 0, 64, 0)), x);
        }
        assertEquals(AgentResourceMemory.MAX_RESOURCES, state.resources().size());
        assertEquals(furnace, state.matching("station").getFirst().position());
        assertTrue(state.isFailed(furnace, origin));
        assertFalse(state.isFailed(furnace, new BlockPos(20, 64, 0)));
    }

    @Test
    public void sameCategoryReplacementHasDifferentIdentity() {
        var old = new AgentResourceMemory.Resource("log", "minecraft:oak_log", BlockPos.ZERO, BlockPos.ZERO, 1);
        assertTrue(AgentResourceMemory.sameIdentity(old, "minecraft:oak_log"));
        assertFalse(AgentResourceMemory.sameIdentity(old, "minecraft:birch_log"));
    }

    @org.junit.Test
    public void boundedSelectionKeepsStationsAndCurrentResourceAcrossRecentStone() {
        var state = AgentResourceMemory.State.empty("goal", "overworld");
        var stand = new BlockPos(1, 64, 1);
        var furnace = new AgentResourceMemory.Resource("station", "minecraft:furnace", new BlockPos(4, 64, 0), stand, 1);
        var table = new AgentResourceMemory.Resource("station", "minecraft:crafting_table", new BlockPos(5, 64, 0), stand, 2);
        var log = new AgentResourceMemory.Resource("log", "minecraft:oak_log", new BlockPos(6, 64, 0), stand, 3);
        state = state.observeResources(List.of(furnace, table, log), 3);
        for (int i = 0; i < 20; i++) {
            state = state.observeResources(List.of(new AgentResourceMemory.Resource("stone", "minecraft:stone",
                    new BlockPos(20 + i, 64, 0), stand, i)), i + 4);
        }
        assertTrue(state.resources().contains(furnace) || state.resources().stream().anyMatch(r -> r.position().equals(furnace.position())));
        assertTrue(state.resources().stream().anyMatch(r -> r.position().equals(table.position())));
        assertTrue(state.resources().stream().anyMatch(r -> r.position().equals(log.position())));
        var compact = state.selectResources(2, "log");
        assertTrue(compact.stream().anyMatch(r -> r.kind().equals("station")));
        assertTrue(compact.stream().anyMatch(r -> r.position().equals(log.position())));
        var normal = state.selectResources(4, "log");
        assertTrue(normal.stream().anyMatch(r -> r.position().equals(furnace.position())));
        assertTrue(normal.stream().anyMatch(r -> r.position().equals(table.position())));
        assertTrue(normal.stream().anyMatch(r -> r.kind().equals("stone")));
    }
    @Test
    public void logReachFailuresAreExactBoundedAndPreservedByProjection() {
        BlockPos feet = new BlockPos(0, 64, 0);
        var geometry = new AgentResourceMemory.ReachGeometry(List.of(feet.east()), List.of(true, false));
        var changed = new AgentResourceMemory.ReachGeometry(List.of(feet.east()), List.of(false, false));
        var state = AgentResourceMemory.State.empty("goal", "overworld")
                .observeResources(List.of(resource("log", 1, 64, 0, 0, 64, 0),
                        resource("log", 2, 64, 0, 0, 64, 0),
                        resource("log", 3, 64, 0, 0, 64, 0)), 1)
                .withVisit(feet).withFailure(feet.east(10), feet, "blocked", 2)
                .withDrop(feet, feet.below(), 3);
        for (int x = 1; x <= 3; x++) {
            state = state.withLogReachFailure(new BlockPos(x, 64, 0), "minecraft:log", feet, geometry);
        }
        assertEquals(3, state.resources().size());
        for (int x = 1; x <= 3; x++) {
            assertTrue(state.logReachFailed(new BlockPos(x, 64, 0), "minecraft:log", feet, geometry));
        }
        BlockPos target = new BlockPos(1, 64, 0);
        assertFalse(state.logReachFailed(target, "minecraft:log", feet.east(), geometry));
        assertFalse(state.logReachFailed(target, "minecraft:birch_log", feet, geometry));
        assertFalse(state.logReachFailed(target, "minecraft:log", feet, changed));
        var projected = AgentFirstIngotOptions.filterProtectedResources(null, state, target::equals).memory();
        assertEquals(2, projected.resources().size());
        assertEquals(state.logReachFailures(), projected.logReachFailures());
        assertEquals(state.visits(), projected.visits());
        assertEquals(state.failures(), projected.failures());
        assertEquals(state.drops(), projected.drops());
        assertTrue(projected.ensure("other", "overworld").logReachFailures().isEmpty());
        assertTrue(projected.ensure("goal", "nether").logReachFailures().isEmpty());
        for (int x = 4; x <= AgentResourceMemory.MAX_FAILURES + 2; x++) {
            state = state.withLogReachFailure(new BlockPos(x, 64, 0), "minecraft:log", feet, geometry);
        }
        assertEquals(AgentResourceMemory.MAX_FAILURES, state.logReachFailures().size());
        assertFalse(state.hasLogReachFailure(target, "minecraft:log", feet));
        assertEquals(3, state.resources().size());
    }

}
