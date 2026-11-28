package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.HashSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 首铁资源探索的纯逻辑边界：当前前置决定石/铁目标，朝资源站位优先且最近优先，
 * 无可见资源时仍给出方位不同、优先中远的探索候选，以及超预算紧凑观察保留关键坐标
 * 并保持有界。
 */
public class AgentScoutObservationTest {

    @Test
    public void partialPathDoesNotClaimTargetAndRelayMustAdvance() {
        BlockPos start = new BlockPos(19, 75, 63);
        BlockPos target = new BlockPos(26, 77, 70);
        var partial = new net.minecraft.world.level.pathfinder.Path(List.of(
                new net.minecraft.world.level.pathfinder.Node(19, 75, 63),
                new net.minecraft.world.level.pathfinder.Node(26, 71, 70)), target, false);
        assertFalse(AgentScoutObservation.endsAt(partial, target));
        var wrongEnd = new net.minecraft.world.level.pathfinder.Path(List.of(
                new net.minecraft.world.level.pathfinder.Node(26, 71, 70)), target, true);
        assertFalse(AgentScoutObservation.endsAt(wrongEnd, target));
        BlockPos relay = new BlockPos(22, 75, 66);
        assertTrue(AgentScoutObservation.makesProgress(start, target, relay));
        assertFalse(AgentScoutObservation.makesProgress(start, target, start));
        assertFalse(AgentScoutObservation.makesProgress(start, target, new BlockPos(16, 75, 60)));
        var verified = new net.minecraft.world.level.pathfinder.Path(List.of(
                new net.minecraft.world.level.pathfinder.Node(22, 75, 66)), relay, true);
        assertTrue(AgentScoutObservation.endsAt(verified, relay));
    }

    @Test
    public void explorationPrefersOutwardAndCrossingBeforeTruncation() {
        BlockPos homePos = new BlockPos(0, 64, 0);
        AgentGoal.Origin home = new AgentGoal.Origin(net.minecraft.world.level.Level.OVERWORLD, homePos);
        BlockPos maid = new BlockPos(25, 64, 0);
        BlockPos inward = new BlockPos(15, 64, 0);
        BlockPos outward = new BlockPos(35, 64, 0);
        var footholds = List.of(new AgentScoutObservation.Foothold(inward, 0, 10),
                new AgentScoutObservation.Foothold(outward, 7, 10));
        var scan = new AgentScoutObservation.Scan(2, 0, AgentScoutObservation.ResourceTarget.IRON,
                List.of(), List.of(inward), footholds);
        var ranked = AgentScoutObservation.preferAwayFromOrigin(scan, maid, home,
                net.minecraft.world.level.Level.OVERWORLD, null, true);
        assertEquals(outward, ranked.candidates().get(0));
        assertEquals(inward, ranked.candidates().get(1));
        assertEquals(scan, AgentScoutObservation.preferAwayFromOrigin(scan, maid, home,
                net.minecraft.world.level.Level.OVERWORLD, null, false));
        assertEquals(scan, AgentScoutObservation.preferAwayFromOrigin(scan, maid, null,
                net.minecraft.world.level.Level.OVERWORLD, null, true));
        assertEquals(scan, AgentScoutObservation.preferAwayFromOrigin(scan, maid, home,
                net.minecraft.world.level.Level.NETHER, null, true));
        assertEquals(scan, AgentScoutObservation.preferAwayFromOrigin(scan, outward, home,
                net.minecraft.world.level.Level.OVERWORLD, null, true));
    }

    @Test
    public void explorationNearHomePrefersSignificantOutwardMovement() {
        BlockPos maid = new BlockPos(8, 64, 0);
        BlockPos inward = new BlockPos(-2, 64, 0);
        BlockPos outward = new BlockPos(18, 64, 0);
        var scan = new AgentScoutObservation.Scan(2, 0, AgentScoutObservation.ResourceTarget.STONE,
                List.of(), List.of(inward, outward), List.of());
        var home = new AgentGoal.Origin(net.minecraft.world.level.Level.OVERWORLD, new BlockPos(0, 64, 0));
        var ranked = AgentScoutObservation.preferAwayFromOrigin(scan, maid, home,
                net.minecraft.world.level.Level.OVERWORLD, null, true);
        assertEquals(List.of(outward, inward), ranked.candidates());
    }

    @Test
    public void localFallbackRequiresConnectedStepsAndRealMovement() {
        BlockPos origin = new BlockPos(0, 64, 0);
        Set<BlockPos> supported = Set.of(origin.offset(1, 0, 0), origin.offset(2, 0, 0),
                origin.offset(3, 0, 0), origin.offset(0, 0, 2));
        List<BlockPos> result = AgentScoutObservation.localCandidates(origin, List.of(), List.of(),
                (from, to) -> supported.contains(to));
        assertTrue(result.contains(origin.offset(3, 0, 0)));
        assertFalse(result.contains(origin.offset(2, 0, 0)));
        assertFalse("a supported island across a gap is unreachable", result.contains(origin.offset(0, 0, 2)));
        assertTrue(AgentScoutObservation.localCandidates(origin, List.of(origin.offset(3, 0, 0)),
                List.of(), (from, to) -> supported.contains(to)).isEmpty());
    }

    private static AgentScoutObservation.Approach approach(int standX, int standZ,
                                                           int resourceX, int resourceZ) {
        return new AgentScoutObservation.Approach("stone", "minecraft:stone",
                new BlockPos(resourceX, 64, resourceZ), new BlockPos(standX, 64, standZ));
    }

    @Test
    public void targetFollowsTheRealToolStage() {
        assertEquals("没有能挖石的镐时不承诺矿石目标",
                AgentScoutObservation.ResourceTarget.NONE,
                AgentScoutObservation.target(false, false, false));
        assertEquals("木镐阶段需要圆石",
                AgentScoutObservation.ResourceTarget.STONE,
                AgentScoutObservation.target(true, false, false));
        assertEquals("石镐阶段需要铁矿",
                AgentScoutObservation.ResourceTarget.IRON,
                AgentScoutObservation.target(true, true, false));
        assertEquals("已有粗铁后不再以矿物为当前资源目标",
                AgentScoutObservation.ResourceTarget.NONE,
                AgentScoutObservation.target(true, true, true));
        assertEquals("木料链仍缺料时先找可见原木",
                AgentScoutObservation.ResourceTarget.LOG,
                AgentScoutObservation.target(false, false, false, true));
    }

    @Test
    public void nearestResourceApproachWinsAcrossKinds() {
        Vec3 eye = new Vec3(0.5D, 64.5D, 0.5D);
        AgentScoutObservation.Approach farStone = new AgentScoutObservation.Approach(
                "stone", "minecraft:stone", new BlockPos(9, 64, 9), new BlockPos(9, 64, 8));
        AgentScoutObservation.Approach nearLog = new AgentScoutObservation.Approach(
                "log", "minecraft:oak_log", new BlockPos(3, 64, 3), new BlockPos(2, 64, 2));

        List<AgentScoutObservation.Approach> chosen =
                AgentScoutObservation.selectApproaches(List.of(farStone, nearLog), eye, 2);

        assertEquals("近处原木站位必须排在远处石料前面",
                "log", chosen.get(0).kind());
        assertEquals(new BlockPos(2, 64, 2), chosen.get(0).stand());
    }

    @Test
    public void approachCandidatesAreNearestFirstAndBounded() {
        Vec3 eye = new Vec3(0.5D, 64.5D, 0.5D);
        List<AgentScoutObservation.Approach> approaches = List.of(
                approach(4, 1, 4, 2),
                approach(1, 1, 1, 2),
                approach(3, 1, 3, 2),
                approach(2, 1, 2, 2));

        List<AgentScoutObservation.Approach> chosen =
                AgentScoutObservation.selectApproaches(approaches, eye, 3);

        assertEquals("朝资源站位最多三个", 3, chosen.size());
        assertEquals(new BlockPos(1, 64, 1), chosen.get(0).stand());
        assertEquals(new BlockPos(2, 64, 1), chosen.get(1).stand());
        assertEquals(new BlockPos(3, 64, 1), chosen.get(2).stand());
        assertTrue("资源材料 id 必须随候选保留",
                chosen.stream().allMatch(candidate -> "minecraft:stone".equals(candidate.id())));
    }

    @Test
    public void noVisibleResourceKeepsDirectionDiverseMidFarExploration() {
        List<AgentScoutObservation.Foothold> footholds = List.of(
                new AgentScoutObservation.Foothold(new BlockPos(10, 64, 0), 0, 10),
                new AgentScoutObservation.Foothold(new BlockPos(4, 64, 0), 0, 4),
                new AgentScoutObservation.Foothold(new BlockPos(0, 64, 4), 1, 4),
                new AgentScoutObservation.Foothold(new BlockPos(0, 64, 7), 2, 7),
                new AgentScoutObservation.Foothold(new BlockPos(-5, 64, 5), 3, 7),
                new AgentScoutObservation.Foothold(new BlockPos(-7, 64, 0), 4, 7),
                new AgentScoutObservation.Foothold(new BlockPos(-5, 64, -5), 5, 7),
                new AgentScoutObservation.Foothold(new BlockPos(0, 64, -7), 6, 7),
                new AgentScoutObservation.Foothold(new BlockPos(4, 64, -4), 7, 4));

        List<BlockPos> chosen = AgentScoutObservation.selectExplorationCandidates(
                footholds, List.of(), AgentScoutObservation.MAX_CANDIDATES);

        assertEquals("探索候选有界", AgentScoutObservation.MAX_CANDIDATES, chosen.size());
        assertEquals("同一方位优先保留更远站位",
                new BlockPos(10, 64, 0), chosen.get(0));
        assertFalse("不能在同方位保留被提前挤出的近处重复",
                chosen.contains(new BlockPos(4, 64, 0)));
        Set<BlockPos> distinct = new HashSet<>(chosen);
        assertEquals("六个探索候选应来自六个不同方向", chosen.size(), distinct.size());
        assertTrue("中远候选不能被近处候选挤掉", chosen.contains(new BlockPos(-7, 64, 0)));
        assertTrue(chosen.contains(new BlockPos(0, 64, 7)));

        List<BlockPos> withoutFar = AgentScoutObservation.selectExplorationCandidates(
                footholds, List.of(new BlockPos(10, 64, 0)), AgentScoutObservation.MAX_CANDIDATES);
        assertTrue("最近到达的方向应回退到同方位次远候选",
                withoutFar.contains(new BlockPos(4, 64, 0)));
        assertFalse(withoutFar.contains(new BlockPos(10, 64, 0)));
    }

    @Test
    public void explorationDedupeRejectsOneBlockOffsetsNotOnlyExactCoordinates() {
        List<AgentScoutObservation.Foothold> footholds = List.of(
                new AgentScoutObservation.Foothold(new BlockPos(10, 64, 0), 0, 10),
                new AgentScoutObservation.Foothold(new BlockPos(11, 64, 0), 1, 10),
                new AgentScoutObservation.Foothold(new BlockPos(0, 64, 10), 2, 10));

        List<BlockPos> chosen = AgentScoutObservation.selectExplorationCandidates(
                footholds, List.of(new BlockPos(10, 64, 0)), AgentScoutObservation.MAX_CANDIDATES);

        assertFalse("与到达点同一格应被排除", chosen.contains(new BlockPos(10, 64, 0)));
        assertFalse("只差一格的相近到达点也不能绕过去重",
                chosen.contains(new BlockPos(11, 64, 0)));
        assertTrue("另一个方向的独立落脚点仍可探索", chosen.contains(new BlockPos(0, 64, 10)));
    }

    @Test
    public void relayIsInRangeCloserToTargetAndSkipsVisitedPoints() {
        BlockPos maid = new BlockPos(0, 64, 0);
        BlockPos desired = new BlockPos(20, 64, 0);
        BlockPos relay = new BlockPos(9, 64, 0);
        AgentScoutObservation.Scan scan = new AgentScoutObservation.Scan(
                8, 0, AgentScoutObservation.ResourceTarget.NONE, List.of(), List.of(),
                List.of(new AgentScoutObservation.Foothold(relay, 0, 9),
                        new AgentScoutObservation.Foothold(new BlockPos(0, 64, 11), 1, 11)));

        List<BlockPos> relays = AgentScoutObservation.relayCandidates(scan, maid, desired, null, 2);

        assertEquals("只挑明显更接近目标的中继", 1, relays.size());
        assertEquals(relay, relays.get(0));
        assertTrue("中继本身仍在普通导航范围内",
                maid.distSqr(relay) <= AgentNavigation.MAX_TARGET_DISTANCE
                        * AgentNavigation.MAX_TARGET_DISTANCE);

        AgentResourceMemory.State visited = AgentResourceMemory.State
                .empty("goal-a", "minecraft:overworld")
                .withVisit(relay);
        assertTrue("已真实走过的中继不再作为重复路线",
                AgentScoutObservation.relayCandidates(scan, maid, desired, visited, 2).isEmpty());
    }

    @Test
    public void compactObservationKeepsBoundedResourceAndWorkstationCoordinates() {
        AgentScoutObservation.Scan scout = new AgentScoutObservation.Scan(
                24, 0, AgentScoutObservation.ResourceTarget.STONE,
                List.of(approach(11, 11, 11, 12), approach(21, 21, 21, 22),
                        approach(31, 31, 31, 32)),
                List.of(new BlockPos(41, 64, 41), new BlockPos(42, 64, 42),
                        new BlockPos(43, 64, 43), new BlockPos(44, 64, 44),
                        new BlockPos(45, 64, 45), new BlockPos(46, 64, 46)));
        AgentOreObservation.ResourceScan resourceScan = new AgentOreObservation.ResourceScan(
                20, 1, 0, false, false, false, List.of(),
                List.of(new AgentOreObservation.ResourceSample("stone", "minecraft:stone",
                                new BlockPos(51, 64, 51)),
                        new AgentOreObservation.ResourceSample("stone", "minecraft:cobblestone",
                                new BlockPos(52, 64, 52)),
                        new AgentOreObservation.ResourceSample("log", "minecraft:oak_log",
                                new BlockPos(53, 64, 53)),
                        new AgentOreObservation.ResourceSample("station", "minecraft:crafting_table",
                                new BlockPos(54, 64, 54))));
        AgentCraftAction.PlaceScan placeScan = new AgentCraftAction.PlaceScan(
                List.of(new BlockPos(61, 64, 61), new BlockPos(62, 64, 62),
                        new BlockPos(63, 64, 63)), 0, false);

        String compact = AgentGoalObservation.compactCoordinates(scout, resourceScan, placeScan,
                new AgentFirstIngotPrerequisites.TableMemory(true, true, true, true,
                        new BlockPos(70, 64, 70)));

        assertTrue("紧凑观察保留资源阶段",
                compact.contains("\"scout_candidates\":{\"target\":\"stone\""));
        assertTrue("紧凑观察保留工作台记忆位置，避免反复重做工作台",
                compact.contains("\"remembered_crafting_table\":{\"state\":\"remembered_placed\""));
        assertTrue(compact.contains("\"position\":{\"x\":70,\"y\":64,\"z\":70}"));
        assertTrue("紧凑观察保留朝资源站位的具体坐标",
                compact.contains("\"stand\":{\"x\":11,\"y\":64,\"z\":11}"));
        assertTrue("紧凑观察保留已观测材料 id", compact.contains("minecraft:stone"));
        assertFalse("超过条数的朝资源站位被有界裁剪",
                compact.contains("\"stand\":{\"x\":31,\"y\":64,\"z\":31}"));
        assertTrue("紧凑观察保留探索坐标",
                compact.contains("{\"x\":44,\"y\":64,\"z\":44}"));
        assertFalse("超过条数的探索坐标被有界裁剪",
                compact.contains("{\"x\":45,\"y\":64,\"z\":45}"));
        assertTrue("紧凑观察保留资源样本坐标",
                compact.contains("{\"x\":53,\"y\":64,\"z\":53}"));
        assertFalse("超过条数的资源样本被有界裁剪",
                compact.contains("{\"x\":54,\"y\":64,\"z\":54}"));
        assertTrue("紧凑观察保留放置候选坐标",
                compact.contains("{\"x\":62,\"y\":64,\"z\":62}"));
        assertFalse("超过条数的放置候选被有界裁剪",
                compact.contains("{\"x\":63,\"y\":64,\"z\":63}"));
        assertTrue("紧凑字段保持数组/对象类型而不是 unknown 字符串",
                compact.contains("\"resource_approaches\":["));
        assertTrue("紧凑字段保持稳定有界",
                compact.length() < 2048);
    }
    @Test
    public void normalAndCompactMemoryShareConfirmedCoordinates() {
        var furnace = new AgentResourceMemory.Resource("station", "minecraft:furnace",
                new BlockPos(70, 64, 70), new BlockPos(69, 64, 70), 1);
        var memory = AgentResourceMemory.State.empty("goal", "overworld").observeResources(List.of(furnace), 1);
        for (int i = 0; i < 12; i++) memory = memory.observeResources(List.of(
                new AgentResourceMemory.Resource("stone", "minecraft:stone", new BlockPos(i, 64, 0),
                        new BlockPos(i, 64, 1), i)), i + 2);
        var scout = new AgentScoutObservation.Scan(0, 0, AgentScoutObservation.ResourceTarget.STONE,
                List.of(), List.of());
        var scan = new AgentOreObservation.ResourceScan(0, 0, 0, false, false, false, List.of(), List.of());
        var place = new AgentCraftAction.PlaceScan(List.of(), 0, false);
        String compact = "{" + AgentGoalObservation.compactCoordinates(scout, scan, place,
                AgentFirstIngotPrerequisites.TableMemory.NONE, null, memory) + "}";
        StringBuilder normal = new StringBuilder("{");
        AgentGoalObservation.appendResourceMemory(normal, memory, "stone");
        var normalJson = com.google.gson.JsonParser.parseString("{" + normal.substring(2) + "}").getAsJsonObject();
        var compactJson = com.google.gson.JsonParser.parseString(compact).getAsJsonObject();
        var normalFurnace = normalJson.getAsJsonObject("resource_memory").getAsJsonArray("resources").get(0);
        var compactFurnace = compactJson.getAsJsonObject("resource_memory").getAsJsonArray("resources").get(0);
        assertEquals(normalFurnace, compactFurnace);
        var entry = compactFurnace.getAsJsonObject();
        assertEquals("minecraft:furnace", entry.get("id").getAsString());
        assertEquals(70, entry.getAsJsonObject("position").get("x").getAsInt());
        assertEquals(69, entry.getAsJsonObject("stand").get("x").getAsInt());
        assertEquals(2, compactJson.getAsJsonObject("resource_memory").getAsJsonArray("resources").size());
    }
}
