package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 探挖准入的纯判定边界：可放行白名单、玩家修改/旧区块未知、局部设施与危险、视线与触及，
 * 以及新生区块见证的卸载/服务器隔离。这里不模拟真实世界，也不宣称任何自然首铁已经可挖；
 * 真实方块与 GameTest 动作仍由下一卡接入后再验收。
 */
public class AgentProspectGuardTest {

    @Test
    public void orderSurfaceBoundaryIsHorizontalAndConservative() {
        var dimension = net.minecraft.world.level.Level.OVERWORLD;
        var origin = new AgentGoal.Origin(dimension, new BlockPos(-100, 70, -200));
        assertFalse(AgentProspectGuard.surfaceCheck(origin, dimension, new BlockPos(-68, -64, -200)).allowed());
        assertTrue(AgentProspectGuard.surfaceCheck(origin, dimension, new BlockPos(-67, 300, -200)).allowed());
        assertFalse(AgentProspectGuard.surfaceCheck(origin, dimension, new BlockPos(-76, 0, -180)).allowed());
        assertTrue(AgentProspectGuard.surfaceCheck(origin, dimension, new BlockPos(-76, 0, -178)).allowed());
        assertFalse(AgentProspectGuard.surfaceCheck(null, dimension, BlockPos.ZERO).allowed());
        assertFalse(AgentProspectGuard.surfaceCheck(origin, net.minecraft.world.level.Level.NETHER, BlockPos.ZERO).allowed());
    }

    private static final AgentProspectGuard.Place READY_PLACE =
            new AgentProspectGuard.Place(true, true, true, true);
    private static final AgentProspectGuard.Access READY_ACCESS =
            new AgentProspectGuard.Access(true, true);

    private static AgentProspectGuard.Facts safe(AgentProspectGuard.Source source,
                                                 AgentProspectGuard.TargetKind target) {
        return new AgentProspectGuard.Facts(READY_PLACE, source, target, READY_ACCESS,
                AgentProspectGuard.Hazards.NONE);
    }

    private static AgentProspectGuard.Facts withPlace(AgentProspectGuard.Place place) {
        return new AgentProspectGuard.Facts(place, AgentProspectGuard.Source.KNOWN_NEW,
                AgentProspectGuard.TargetKind.STONE, READY_ACCESS,
                AgentProspectGuard.Hazards.NONE);
    }

    private static AgentProspectGuard.Facts withAccess(boolean inReach, boolean visible) {
        return new AgentProspectGuard.Facts(READY_PLACE, AgentProspectGuard.Source.KNOWN_NEW,
                AgentProspectGuard.TargetKind.STONE, new AgentProspectGuard.Access(inReach, visible),
                AgentProspectGuard.Hazards.NONE);
    }

    private static AgentProspectGuard.Facts withHazards(AgentProspectGuard.Hazards hazards) {
        return new AgentProspectGuard.Facts(READY_PLACE, AgentProspectGuard.Source.KNOWN_NEW,
                AgentProspectGuard.TargetKind.STONE, READY_ACCESS, hazards);
    }

    private static void assertDenied(String reason, AgentProspectGuard.Facts facts) {
        AgentProspectGuard.Decision decision = AgentProspectGuard.evaluate(facts);
        assertFalse("应拒绝: " + reason, decision.allowed());
        assertEquals(reason, decision.reason());
    }

    @Test
    public void clearanceOnlyMasksDropForVerifiedDescendingEdge() {
        BlockPos from = new BlockPos(0, 65, 0), destination = new BlockPos(1, 64, 0);
        BlockPos obstacle = destination.above(2);
        var drop = withHazards(new AgentProspectGuard.Hazards(false, false, false, false, true, false, false));
        assertTrue(AgentProspectGuard.evaluateClearance(drop, from, obstacle, destination, true, true).allowed());
        assertEquals("deep_drop_below", AgentProspectGuard.evaluate(drop).reason());
        assertEquals("deep_drop_below", AgentProspectGuard.evaluateClearance(drop, from, obstacle, destination, false, true).reason());
        assertEquals("deep_drop_below", AgentProspectGuard.evaluateClearance(drop, from, obstacle, destination, true, false).reason());
        assertEquals("deep_drop_below", AgentProspectGuard.evaluateClearance(drop, from, obstacle.above(), destination, true, true).reason());
        assertEquals("deep_drop_below", AgentProspectGuard.evaluateClearance(drop, destination, obstacle, from, true, true).reason());
        assertEquals("deep_drop_below", AgentProspectGuard.evaluateClearance(drop, from.offset(1, 0, 0), obstacle, destination, true, true).reason());
        for (var hazard : List.of(
                new AgentProspectGuard.Hazards(true, false, false, false, true, false, false),
                new AgentProspectGuard.Hazards(false, true, false, false, true, false, false),
                new AgentProspectGuard.Hazards(false, false, true, false, true, false, false),
                new AgentProspectGuard.Hazards(false, false, false, true, true, false, false),
                new AgentProspectGuard.Hazards(false, false, false, false, true, true, false),
                new AgentProspectGuard.Hazards(false, false, false, false, true, false, true))) {
            assertFalse(AgentProspectGuard.evaluateClearance(withHazards(hazard), from, obstacle, destination, true, true).allowed());
        }
        for (var source : List.of(AgentProspectGuard.Source.UNKNOWN, AgentProspectGuard.Source.PLAYER_MODIFIED)) {
            var facts = new AgentProspectGuard.Facts(READY_PLACE, source, AgentProspectGuard.TargetKind.STONE,
                    READY_ACCESS, drop.hazards());
            assertFalse(AgentProspectGuard.evaluateClearance(facts, from, obstacle, destination, true, true).allowed());
        }
    }

    @Test
    public void knownNewNaturalEarthAndStoneAreAllowed() {
        for (AgentProspectGuard.TargetKind kind : AgentProspectGuard.TargetKind.values()) {
            AgentProspectGuard.Decision decision = AgentProspectGuard.evaluate(
                    safe(AgentProspectGuard.Source.KNOWN_NEW, kind));
            assertTrue("已知新生区块中的天然白名单应通过: " + kind, decision.allowed());
            assertEquals("allowed", decision.reason());
        }
    }

    @Test
    public void buildingStoneAndOtherBlocksAreNotInTheNaturalWhitelist() {
        assertNull("圆石是玩家建筑材，不能只凭外观放行",
                AgentProspectGuard.TargetKind.fromId("minecraft:cobblestone"));
        assertNull(AgentProspectGuard.TargetKind.fromId("minecraft:stone_bricks"));
        assertNull(AgentProspectGuard.TargetKind.fromId("minecraft:deepslate_bricks"));
        assertNull(AgentProspectGuard.TargetKind.fromId("minecraft:cobbled_deepslate"));
        assertNull("矿物发现不属于本守卫的白名单",
                AgentProspectGuard.TargetKind.fromId("minecraft:iron_ore"));
        assertDenied("target_not_natural_whitelist",
                safe(AgentProspectGuard.Source.KNOWN_NEW, null));
    }

    @Test
    public void playerPlacedStoneAndUnknownOldChunksAreRejected() {
        assertDenied("player_placed_or_modified", safe(
                AgentProspectGuard.Source.PLAYER_MODIFIED, AgentProspectGuard.TargetKind.STONE));
        assertDenied("source_unknown", safe(
                AgentProspectGuard.Source.UNKNOWN, AgentProspectGuard.TargetKind.STONE));
    }

    @Test
    public void unloadedOrUncertainWorldStateIsRejected() {
        assertDenied("maid_wrong_level", withPlace(
                new AgentProspectGuard.Place(false, true, true, true)));
        assertDenied("target_outside_build_height", withPlace(
                new AgentProspectGuard.Place(true, false, true, true)));
        assertDenied("target_chunk_unloaded", withPlace(
                new AgentProspectGuard.Place(true, true, false, true)));
        assertDenied("surroundings_unknown", withPlace(
                new AgentProspectGuard.Place(true, true, true, false)));
        assertDenied("facts_unavailable", null);
    }

    @Test
    public void dangerousTerrainAndNearbyFacilitiesAreRejected() {
        assertDenied("target_supports_maid", withHazards(new AgentProspectGuard.Hazards(
                true, false, false, false, false, false, false)));
        assertDenied("target_is_ceiling_over_maid", withHazards(new AgentProspectGuard.Hazards(
                false, true, false, false, false, false, false)));
        assertDenied("liquid_adjacent", withHazards(new AgentProspectGuard.Hazards(
                false, false, true, false, false, false, false)));
        assertDenied("falling_block_above", withHazards(new AgentProspectGuard.Hazards(
                false, false, false, true, false, false, false)));
        assertDenied("deep_drop_below", withHazards(new AgentProspectGuard.Hazards(
                false, false, false, false, true, false, false)));
        assertDenied("entity_nearby", withHazards(new AgentProspectGuard.Hazards(
                false, false, false, false, false, true, false)));
        assertDenied("facility_nearby", withHazards(new AgentProspectGuard.Hazards(
                false, false, false, false, false, false, true)));
    }

    @Test
    public void outOfReachOrInvisibleTargetsAreRejected() {
        assertDenied("target_out_of_reach", withAccess(false, true));
        assertDenied("target_not_visible", withAccess(true, false));
        assertDenied("target_out_of_reach", withAccess(false, false));
    }

    @Test
    public void chunkLedgerForgetsUnloadedChunksAndIsolatesWorlds() {
        AgentProspectGuard.ChunkLedger ledger = new AgentProspectGuard.ChunkLedger();
        Object overworld = new Object();
        Object anotherServerOrDimension = new Object();
        long chunk = new ChunkPos(0, 0).toLong();

        assertEquals(AgentProspectGuard.Source.UNKNOWN, ledger.source(overworld, chunk));
        ledger.markNew(overworld, chunk);
        assertEquals(AgentProspectGuard.Source.KNOWN_NEW, ledger.source(overworld, chunk));
        assertEquals("另一服务器/维度不能继承相同区块坐标的见证",
                AgentProspectGuard.Source.UNKNOWN,
                ledger.source(anotherServerOrDimension, chunk));

        ledger.markNew(anotherServerOrDimension, chunk);
        ledger.markPlayerPlaced(overworld, chunk);
        assertEquals(AgentProspectGuard.Source.PLAYER_MODIFIED,
                ledger.source(overworld, chunk));
        assertEquals(AgentProspectGuard.Source.KNOWN_NEW,
                ledger.source(anotherServerOrDimension, chunk));

        // 卸载即失去连续见证；重新加载的旧区块不再被当作新生。
        ledger.forget(overworld, chunk);
        assertEquals(AgentProspectGuard.Source.UNKNOWN, ledger.source(overworld, chunk));
        assertEquals(AgentProspectGuard.Source.KNOWN_NEW,
                ledger.source(anotherServerOrDimension, chunk));

        ledger.clear(anotherServerOrDimension);
        assertEquals(AgentProspectGuard.Source.UNKNOWN,
                ledger.source(anotherServerOrDimension, chunk));
    }

    @Test
    public void playerPlacementNearAChunkBoundaryPoisonsTheProspectArea() {
        AgentProspectGuard.ChunkLedger ledger = new AgentProspectGuard.ChunkLedger();
        Object level = new Object();
        long targetChunk = new ChunkPos(0, 0).toLong();
        long neighborChunk = new ChunkPos(1, 0).toLong();

        ledger.markNew(level, targetChunk);
        ledger.markPlayerPlaced(level, neighborChunk);

        assertEquals(AgentProspectGuard.Source.KNOWN_NEW, ledger.source(level, targetChunk));
        assertTrue("相邻区块贴边放置也必须让目标区域拒绝",
                ledger.playerModifiedNear(level, targetChunk, 1));
        assertFalse("只查目标区块本身时不能假设贴边放置已被发现",
                ledger.playerModifiedNear(level, targetChunk, 0));
    }

    @Test
    public void multiPlaceSnapshotsAcrossChunksMarkEveryReplacedChunk() {
        AgentProspectGuard.ChunkLedger ledger = new AgentProspectGuard.ChunkLedger();
        Object level = new Object();
        long firstChunk = new ChunkPos(0, 0).toLong();
        long secondChunk = new ChunkPos(1, 0).toLong();
        long farChunk = new ChunkPos(2, 0).toLong();
        ledger.markNew(level, firstChunk);
        ledger.markNew(level, secondChunk);
        ledger.markNew(level, farChunk);

        // 模拟 EntityMultiPlaceEvent#getReplacedBlockSnapshots 的多格坐标：只登记最后
        // 一格会漏掉第一格所在区块，因此逐格登记后两个目标区块都必须被污染。
        AgentProspectGuard.markPlayerPlacements(ledger, level,
                List.of(new BlockPos(1, 64, 0), new BlockPos(20, 64, 0)));

        assertEquals(AgentProspectGuard.Source.PLAYER_MODIFIED,
                ledger.source(level, firstChunk));
        assertEquals(AgentProspectGuard.Source.PLAYER_MODIFIED,
                ledger.source(level, secondChunk));
        assertEquals("未出现在快照中的区块不能被误标",
                AgentProspectGuard.Source.KNOWN_NEW,
                ledger.source(level, farChunk));
    }
}
