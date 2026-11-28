package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 当轮动作清单的纯推导与序列化边界：木镐在包时先 equip 而不是直接提交会失败的探挖，
 * 主手已有镐时给出精确探挖坐标，近处真实石头优先 gather，空炉+粗铁+真实燃料给 smelt，
 * 缺料配方和不可采铁矿不会成为选项，无直接动作时才退回匹配资源站位/探索候选。
 */
public class AgentFirstIngotOptionsTest {
    @Test
    public void blockedLogWithoutDifferentCandidateDoesNotInventRelay() {
        BlockPos feet = new BlockPos(0, 64, 0);
        var memory = AgentResourceMemory.State.empty("goal", "overworld");
        var resource = new AgentResourceMemory.Resource("log", "minecraft:oak_log", feet.east(4), feet, 1);
        assertEquals(null, AgentFirstIngotOptions.blockedLogRelay(feet, null, memory, List.of(resource), null));
        var original = new AgentFirstIngotOptions.Result(true, "no_executable_action", List.of(), false);
        assertEquals(original, AgentFirstIngotOptions.withBlockedLogRelay(original, null));
    }
    @Test
    public void reusesOnlyCloserPreflightNavigationForBlockedLog() {
        BlockPos feet = new BlockPos(0, 64, 0), target = feet.east(4).above();
        var memory = AgentResourceMemory.State.empty("goal", "overworld");
        var log = new AgentResourceMemory.Resource("log", "minecraft:oak_log", target, feet, 1);
        var navigate = new AgentFirstIngotOptions.Option("navigate", "{\"action\":\"navigate\",\"x\":1,\"y\":64,\"z\":2}");
        var direct = new AgentFirstIngotOptions.Option("gather", "{\"action\":\"gather\"}");
        var preflight = new AgentFirstIngotOptions.Result(true, "", List.of(direct, navigate), false);
        var relay = AgentFirstIngotOptions.preflightBlockedLogRelay(feet, memory, List.of(log), preflight);
        assertNotNull(relay);
        assertTrue(relay.json().contains("observe_blocked_log"));
        assertTrue(relay.json().contains("4,65,0"));
        var merged = AgentFirstIngotOptions.withBlockedLogRelay(preflight, relay);
        assertEquals(List.of(direct, relay), merged.options());
        assertEquals(null, AgentFirstIngotOptions.preflightBlockedLogRelay(feet, memory, List.of(log),
                new AgentFirstIngotOptions.Result(true, "", List.of(), false)));
        var away = new AgentFirstIngotOptions.Option("navigate", "{\"action\":\"navigate\",\"x\":-1,\"y\":64,\"z\":0}");
        var same = new AgentFirstIngotOptions.Option("navigate", "{\"action\":\"navigate\",\"x\":0,\"y\":64,\"z\":0}");
        assertEquals(null, AgentFirstIngotOptions.preflightBlockedLogRelay(feet, memory, List.of(log),
                new AgentFirstIngotOptions.Result(true, "", List.of(away, same), false)));
    }

    @Test
    public void productionInputsExcludeProtectedResourcePositionsAcrossStands() {
        BlockPos entrance = new BlockPos(48, 68, 57);
        BlockPos frontier = new BlockPos(53, 66, 57);
        BlockPos firstSupport = new BlockPos(53, 65, 57);
        BlockPos secondSupport = new BlockPos(51, 65, 57);
        var stair = new AgentProspectStair.State("goal-options", entrance, Direction.EAST,
                List.of(new BlockPos(49, 67, 57), new BlockPos(50, 66, 57), secondSupport.above(),
                        new BlockPos(52, 66, 57), frontier), 9, "");
        var goal = AgentGoal.begin("goal-options", java.util.UUID.randomUUID(), "stable",
                java.util.UUID.randomUUID(), net.minecraft.world.level.Level.OVERWORLD, "test", 0,
                AgentGoalProgress.Contract.unverified("test"), AgentGoalProgress.Baseline.of(Map.of()))
                .withProspectStair(stair);
        BlockPos ordinary = new BlockPos(60, 65, 57);
        var memory = AgentResourceMemory.State.empty("goal-options", "minecraft:overworld")
                .observeResources(List.of(
                        new AgentResourceMemory.Resource("stone", "minecraft:stone", firstSupport, frontier, 1),
                        new AgentResourceMemory.Resource("stone", "minecraft:stone", secondSupport, entrance, 1),
                        new AgentResourceMemory.Resource("stone", "minecraft:stone", ordinary, entrance, 1)), 1);
        var scout = new AgentScoutObservation.Scan(0, 0, AgentScoutObservation.ResourceTarget.STONE,
                List.of(new AgentScoutObservation.Approach("stone", "minecraft:stone", firstSupport, entrance),
                        new AgentScoutObservation.Approach("stone", "minecraft:stone", secondSupport, frontier),
                        new AgentScoutObservation.Approach("stone", "minecraft:stone", ordinary, entrance)),
                List.of(), List.of(), List.of());
        var inputs = AgentFirstIngotOptions.filterProtectedResources(scout, memory,
                pos -> AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, pos));
        assertEquals(List.of(ordinary), inputs.memory().resources().stream().map(AgentResourceMemory.Resource::position).toList());
        assertEquals(List.of(ordinary), inputs.scout().approaches().stream().map(AgentScoutObservation.Approach::resource).toList());
        assertTrue(inputs.memory().failures().isEmpty());
        var onlyProtected = AgentFirstIngotOptions.filterProtectedResources(scout,
                AgentResourceMemory.State.empty("goal-options", "minecraft:overworld")
                        .observeResources(memory.resources().subList(0, 2), 1),
                pos -> AgentNavigationRecovery.routeSupportProtected(goal, net.minecraft.world.level.Level.OVERWORLD, pos));
        var emptyScout = new AgentScoutObservation.Scan(0, 0, AgentScoutObservation.ResourceTarget.STONE,
                List.of(), List.of(), List.of(), List.of());
        var inventory = new AgentFirstIngotPrerequisites.Inventory(Map.of(), Map.of(), 36, 36, false);
        var facts = prerequisites(inventory, false, false, false, false, false, false, List.of(stonePickaxeStep(false)));
        var result = AgentFirstIngotOptions.derive(facts, noProspect(), emptyScout, null, List.of(), List.of(),
                null, null, null, null, entrance, onlyProtected.memory(), null);
        assertTrue(result.options().isEmpty());
        assertEquals("no_executable_action", result.reason());
    }

    @Test
    public void knownFarFurnaceOffersHandoffWithoutClaimingItsSlotsAreEmpty() {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(Map.of("minecraft:raw_iron", 1),
                Map.of(), 36, 36, false);
        var facts = prerequisites(inventory, false, false, true, true, true, true, List.of());
        BlockPos furnace = new BlockPos(8, 64, 0);
        var memory = AgentResourceMemory.State.empty("goal-options", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("station", "minecraft:furnace",
                        furnace, furnace.west(), 1L)), 1L);
        var result = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of("minecraft:coal"), List.of(), null, null, null, null,
                new BlockPos(0, 64, 0), memory, null);
        var decision = parse(result.options().getFirst());
        assertEquals("smelt", decision.interaction());
        assertEquals(Integer.valueOf(8), decision.x());
        assertEquals("minecraft:raw_iron", decision.item());
        assertEquals("minecraft:coal", decision.fuel());
    }

    private static final String WOODEN_PICKAXE = "minecraft:wooden_pickaxe";
    private static final String STONE_PICKAXE = "minecraft:stone_pickaxe";
    private static final AgentFirstIngotPrerequisites.FurnaceProbe NO_FURNACE =
            new AgentFirstIngotPrerequisites.FurnaceProbe(0, 0, 0, 0, false);

    private static AgentFirstIngotPrerequisites.Result prerequisites(
            AgentFirstIngotPrerequisites.Inventory inventory, boolean tableUsable,
            boolean furnaceUsable, boolean hasStonePickaxe, boolean hasIronPickaxe,
            boolean hasFuel, boolean hasRawIron, List<AgentFirstIngotPrerequisites.Step> steps) {
        return new AgentFirstIngotPrerequisites.Result(
                true, "", "goal-options", "给我 1 个铁锭", true, 1, inventory,
                new AgentFirstIngotPrerequisites.Station(0, tableUsable ? 1 : 0, false),
                new AgentFirstIngotPrerequisites.Station(0, 0, false),
                furnaceUsable
                        ? new AgentFirstIngotPrerequisites.FurnaceProbe(1, 0, 1, 0, false)
                        : NO_FURNACE,
                tableUsable, furnaceUsable, hasStonePickaxe, hasIronPickaxe, hasFuel,
                hasRawIron, steps, List.of(), false);
    }

    private static AgentProspectAction.Offer prospect(BlockPos target) {
        return new AgentProspectAction.Offer(true, "",
                List.of(new AgentProspectAction.Candidate(target, target, Direction.EAST)),
                0, AgentProspectAction.MAX_TOTAL_BLOCKS, AgentProspectAction.MAX_TOTAL_BLOCKS);
    }

    private static AgentProspectAction.Offer noProspect() {
        return new AgentProspectAction.Offer(false, "direct_stone_available", List.of(),
                0, AgentProspectAction.MAX_TOTAL_BLOCKS, AgentProspectAction.MAX_TOTAL_BLOCKS);
    }

    private static AgentFirstIngotPrerequisites.Step stonePickaxeStep(boolean ready) {
        return new AgentFirstIngotPrerequisites.Step(
                "craft", AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE, STONE_PICKAXE, 1,
                true, true, ready, false,
                List.of(new AgentFirstIngotPrerequisites.Need("minecraft:cobblestone", 3, 0),
                        new AgentFirstIngotPrerequisites.Need("minecraft:stick", 2, 0)),
                "stone pickaxe needs cobblestone");
    }

    private static AgentDecisionLoop.GoalRun.Decision parse(AgentFirstIngotOptions.Option option) {
        AgentDecisionLoop.GoalRun.Decision decision =
                AgentBackgroundPlanner.parseDecision(option.json());
        assertNotNull("清单里的每个动作都必须能被现有 parser 解析: " + option.json(), decision);
        return decision;
    }

    private static void assertAllParse(AgentFirstIngotOptions.Result result) {
        for (AgentFirstIngotOptions.Option option : result.options()) {
            parse(option);
        }
    }

    private static long countAction(AgentFirstIngotOptions.Result result, String action) {
        return result.options().stream().filter(option -> action.equals(option.action())).count();
    }

    @Test
    public void logAdjacentArrivalPreservesFailureAndOffersReachableGather() {
        adjacentArrivalOffersGather(false);
    }

    @Test
    public void ironAdjacentArrivalPreservesFailureAndOffersReachableGather() {
        adjacentArrivalOffersGather(true);
    }

    private static void adjacentArrivalOffersGather(boolean iron) {
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos requested = new BlockPos(8, 64, 0);
        BlockPos feet = requested.east();
        AgentResourceMemory.State memory = AgentResourceMemory.State
                .empty("goal-options", "minecraft:overworld")
                .withFailure(requested, origin, "path_unreachable", 1L).withVisit(feet);
        assertEquals(List.of(feet), memory.visits());
        assertEquals(requested, memory.failures().get(0).target());
        assertTrue(memory.isFailed(requested, origin));
        assertFalse(memory.isFailed(requested, feet));
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of(), iron ? Map.of(STONE_PICKAXE, 1) : Map.of(), 36, 36, false);
        AgentFirstIngotPrerequisites.Result base = prerequisites(inventory, true, false,
                iron, iron, false, false, List.of());
        AgentFirstIngotPrerequisites.WoodPlan wood = iron ? AgentFirstIngotPrerequisites.WoodPlan.NONE
                : new AgentFirstIngotPrerequisites.WoodPlan(true, "pickaxe", 1, 0, 1,
                        0, 0, 0, 1, 0, 1, true);
        AgentFirstIngotPrerequisites.Result facts = new AgentFirstIngotPrerequisites.Result(
                base.applicable(), base.reason(), base.goalId(), base.requestText(),
                base.contractVerified(), base.remaining(), base.inventory(), base.craftingTable(),
                base.furnace(), base.furnaceProbe(), base.tableUsable(), base.furnaceUsable(),
                base.hasStoneCapablePickaxe(), base.hasIronPickaxe(), base.hasFuel(), base.hasRawIron(),
                base.steps(), base.unknown(), base.truncated(), wood, base.tableMemory());
        BlockPos resource = feet.east();
        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(facts, noProspect(),
                null, null, List.of(), List.of(), iron ? null : resource, null,
                iron ? resource : null, null, feet, memory, null);
        assertAllParse(result);
        assertEquals("gather", result.options().get(0).action());
        assertEquals(iron ? AgentResourceAction.Kind.IRON_ORE : AgentResourceAction.Kind.LOG,
                parse(result.options().get(0)).resource());
    }

    @Test
    public void rememberedLogOffersExactReachInteraction() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of(), Map.of(), 36, 36, false);
        AgentFirstIngotPrerequisites.Result base = prerequisites(inventory, true, false,
                false, false, false, false, List.of());
        AgentFirstIngotPrerequisites.WoodPlan wood = new AgentFirstIngotPrerequisites.WoodPlan(
                true, "pickaxe", 1, 0, 1, 0, 0, 0, 1, 0, 1, true);
        AgentFirstIngotPrerequisites.Result facts = new AgentFirstIngotPrerequisites.Result(
                base.applicable(), base.reason(), base.goalId(), base.requestText(), base.contractVerified(),
                base.remaining(), base.inventory(), base.craftingTable(), base.furnace(), base.furnaceProbe(),
                base.tableUsable(), base.furnaceUsable(), base.hasStoneCapablePickaxe(), base.hasIronPickaxe(),
                base.hasFuel(), base.hasRawIron(), base.steps(), base.unknown(), base.truncated(), wood, base.tableMemory());
        BlockPos target = new BlockPos(8, 64, 0);
        AgentResourceMemory.State memory = AgentResourceMemory.State.empty("goal-options", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("log", "minecraft:oak_log",
                        target, target.west(), 1L)), 1L);
        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of(), List.of(), null, null, null, null, new BlockPos(0, 64, 0), memory, null);
        AgentFirstIngotOptions.Option option = result.options().stream()
                .filter(o -> "gather_log".equals(parse(o).interaction())).findFirst().orElseThrow();
        String why = com.google.gson.JsonParser.parseString(option.json()).getAsJsonObject().get("why").getAsString();
        assertTrue(why.contains("exposed log block"));
        assertTrue(why.contains("exact target"));
        assertFalse(why.contains("iron"));
        AgentDecisionLoop.GoalRun.Decision decision = parse(option);
        assertEquals(Integer.valueOf(target.getX()), decision.x());
        assertEquals(Integer.valueOf(target.getY()), decision.y());
        assertEquals(Integer.valueOf(target.getZ()), decision.z());
    }

    private static AgentFirstIngotPrerequisites.Result missingWoodFacts(Map<String, Integer> hand) {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(Map.of(), hand, 36, 36, false);
        var base = prerequisites(inventory, true, false, true, false, false, false,
                List.of(stonePickaxeStep(false)));
        var wood = new AgentFirstIngotPrerequisites.WoodPlan(true, "pickaxe", 1, 0, 1,
                0, 0, 0, 1, 0, 1, true);
        return new AgentFirstIngotPrerequisites.Result(base.applicable(), base.reason(), base.goalId(),
                base.requestText(), base.contractVerified(), base.remaining(), base.inventory(),
                base.craftingTable(), base.furnace(), base.furnaceProbe(), base.tableUsable(),
                base.furnaceUsable(), base.hasStoneCapablePickaxe(), base.hasIronPickaxe(),
                base.hasFuel(), base.hasRawIron(), base.steps(), base.unknown(), base.truncated(),
                wood, base.tableMemory());
    }

    @Test
    public void missingWoodOffersBothReachableStoneAndLog() {
        var facts = missingWoodFacts(Map.of(WOODEN_PICKAXE, 1));
        var result = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of(), List.of(), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0), null);
        assertAllParse(result);
        assertEquals(1, countAction(result, "gather"));
        assertTrue(result.options().stream().anyMatch(o -> parse(o).resource() == AgentResourceAction.Kind.LOG));
        assertTrue(result.options().stream().anyMatch(o -> "gather_stone".equals(parse(o).interaction())));
        var stoneOnly = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of(), List.of(), null, new BlockPos(2, 64, 0), null);
        assertEquals("gather_stone", parse(stoneOnly.options().get(0)).interaction());

        BlockPos woodScout = new BlockPos(6, 64, 0);
        var woodSearch = new AgentScoutObservation.Scan(0, 0, AgentScoutObservation.ResourceTarget.LOG,
                List.of(), List.of(woodScout), List.of(), List.of());
        var parallel = AgentFirstIngotOptions.derive(facts, noProspect(), woodSearch, null,
                List.of(), List.of(), null, new BlockPos(2, 64, 0), null);
        assertAllParse(parallel);
        assertEquals("gather_stone", parse(parallel.options().get(0)).interaction());
        assertEquals(1, countAction(parallel, "navigate"));
        assertTrue(parallel.toJson().contains("\"wood_step\":\"search_for_logs\""));
    }

    @Test
    public void missingWoodUsesRecordedStepBeforeSearchingButKeepsLocalGather() {
        var facts = missingWoodFacts(Map.of(WOODEN_PICKAXE, 1));
        BlockPos current = new BlockPos(3, 60, 0);
        BlockPos preceding = current.west().above();
        var scout = new AgentScoutObservation.Scan(0, 0, AgentScoutObservation.ResourceTarget.LOG,
                List.of(), List.of(current.east(3)), List.of(), List.of());
        var options = AgentFirstIngotOptions.derive(facts, noProspect(), scout, null, List.of(), List.of(),
                null, null, null, null, current, null, null, preceding);
        assertAllParse(options);
        assertTrue(options.toJson().contains("\"wood_step\":\"return_to_surface\""));
        assertFalse(options.toJson().contains("search_for_logs"));
        var logNearby = AgentFirstIngotOptions.derive(facts, noProspect(), scout, null, List.of(), List.of(),
                current.south(), null, null, null, current, null, null, preceding);
        assertTrue(logNearby.options().stream().anyMatch(o -> parse(o).resource() == AgentResourceAction.Kind.LOG));
        assertFalse(logNearby.toJson().contains("return_to_surface"));
    }

    @Test
    public void rememberedStoneUsesAnotherTargetAfterAnApproachIsExhausted() {
        var facts = missingWoodFacts(Map.of(WOODEN_PICKAXE, 1));
        var maid = new BlockPos(0, 64, 0);
        var alternate = maid.east(4);
        var blocked = alternate.north();
        var memory = AgentResourceMemory.State.empty("goal-options", "minecraft:overworld")
                .observeResources(List.of(
                        new AgentResourceMemory.Resource("stone", "minecraft:stone", alternate, maid, 1),
                        new AgentResourceMemory.Resource("stone", "minecraft:stone", blocked, maid, 1)), 1)
                .withFailure(blocked, maid, AgentResourceMemory.STONE_APPROACH_EXHAUSTED, 2);
        var result = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of(), List.of(), null, null, null, null, maid, memory, null);
        var available = result.options().stream().map(AgentFirstIngotOptionsTest::parse)
                .filter(decision -> "gather_stone".equals(decision.interaction())).findFirst().orElseThrow();
        assertEquals(Integer.valueOf(alternate.getX()), available.x());
        assertEquals(Integer.valueOf(alternate.getZ()), available.z());
        assertFalse(memory.isFailed(blocked, maid));
        assertFalse(memory.stoneApproachFailed(blocked, maid.south(4)));
    }

    @Test
    public void missingWoodRetainsLogAlongsideGuardedProspect() {
        var facts = missingWoodFacts(Map.of(WOODEN_PICKAXE, 1));
        var result = AgentFirstIngotOptions.derive(facts, prospect(new BlockPos(2, 63, 0)), null, null,
                List.of(), List.of(), new BlockPos(1, 64, 0), null, null);
        assertAllParse(result);
        assertEquals(1, countAction(result, "gather"));
        assertEquals(1, countAction(result, "prospect"));
    }

    @Test
    public void woodenPickaxeInBackpackEquipsBeforeProspectAndMissingStonePickaxeIsNotOffered() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(WOODEN_PICKAXE, 1), Map.of(),
                        36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, false, false, false,
                List.of(stonePickaxeStep(false)));

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, prospect(new BlockPos(6, 63, 3)), null, null,
                List.of(), List.of(), null, null, null);

        assertEquals("available", result.status());
        assertAllParse(result);
        assertEquals("木镐在包时第一项应是 equip", "equip", result.options().get(0).action());
        AgentDecisionLoop.GoalRun.Decision equip = parse(result.options().get(0));
        assertEquals(AgentDecisionLoop.GoalRun.Action.EQUIP, equip.action());
        assertEquals(WOODEN_PICKAXE, equip.item());
        assertEquals("主手尚未装备时不应直接给出会失败的 prospect", 0,
                countAction(result, "prospect"));
        assertEquals("缺料石镐不是当前可行动作", 0, countAction(result, "craft"));
        assertTrue("列表应保留可复制的当轮建议", result.toJson().contains("\"action\":\"equip\""));
    }

    @Test
    public void equippedPickaxeYieldsExactProspectCoordinate() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(), Map.of(WOODEN_PICKAXE, 1),
                        36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, false, false, false, List.of());
        BlockPos target = new BlockPos(7, 62, -4);

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, prospect(target), null, null,
                List.of(), List.of(), null, null, null);

        assertEquals("available", result.status());
        assertAllParse(result);
        AgentFirstIngotOptions.Option prospect = result.options().stream()
                .filter(option -> "prospect".equals(option.action())).findFirst().orElseThrow();
        AgentDecisionLoop.GoalRun.Decision decision = parse(prospect);
        assertEquals(AgentDecisionLoop.GoalRun.Action.PROSPECT, decision.action());
        assertEquals(Integer.valueOf(target.getX()), decision.x());
        assertEquals(Integer.valueOf(target.getY()), decision.y());
        assertEquals(Integer.valueOf(target.getZ()), decision.z());
        assertEquals("主手已有镐不需要再 equip", 0, countAction(result, "equip"));
    }

    @Test
    public void reachableStoneIsGatheredBeforeProspect() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(), Map.of(WOODEN_PICKAXE, 1),
                        36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, false, false, false, List.of());
        BlockPos stone = new BlockPos(3, 63, 2);

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), null, null,
                List.of(), List.of(), null, stone, null);

        assertEquals("available", result.status());
        assertAllParse(result);
        AgentDecisionLoop.GoalRun.Decision gather = parse(result.options().get(0));
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, gather.action());
        assertEquals("gather_stone", gather.interaction());
        assertEquals(Integer.valueOf(stone.getX()), gather.x());
        assertEquals(Integer.valueOf(stone.getY()), gather.y());
        assertEquals(Integer.valueOf(stone.getZ()), gather.z());
        assertEquals("有近石时不应把探挖排在前面", 0, countAction(result, "prospect"));
    }

    @Test
    public void stonePickaxeDoesNotImplyIronOreIsGatherable() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, true, false, false, List.of());

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), null, null,
                List.of(), List.of(), null, null, null);

        assertEquals("没有真实可见铁矿时不能凭有镐就输出 gather iron_ore",
                0, countAction(result, "gather"));
        assertEquals("empty", result.status());
        assertEquals("no_executable_action", result.reason());
        assertTrue(result.options().isEmpty());
    }

    @Test
    public void emptyFurnaceRawIronAndRealFuelOfferSmeltWithExactCoordinates() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(
                        Map.of("minecraft:raw_iron", 1, "minecraft:coal", 2),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, true, true, true, true, true, List.of());
        BlockPos furnace = new BlockPos(4, 64, 1);

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), null, null,
                List.of("minecraft:charcoal", "minecraft:coal"), List.of(furnace),
                null, null, null);

        assertEquals("available", result.status());
        assertAllParse(result);
        AgentDecisionLoop.GoalRun.Decision smelt = parse(result.options().get(0));
        assertEquals(AgentDecisionLoop.GoalRun.Action.SMELT, smelt.action());
        assertEquals(Integer.valueOf(furnace.getX()), smelt.x());
        assertEquals(Integer.valueOf(furnace.getY()), smelt.y());
        assertEquals(Integer.valueOf(furnace.getZ()), smelt.z());
        assertEquals("minecraft:raw_iron", smelt.item());
        assertEquals("清单给出的燃料必须是背包里真实存在的一种", "minecraft:charcoal",
                smelt.fuel());
    }

    @Test
    public void readyCraftAndPassedPlaceCellBecomeExecutableOptions() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(
                        Map.of("minecraft:oak_planks", 4, "minecraft:furnace", 1,
                                "minecraft:raw_iron", 1),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        AgentFirstIngotPrerequisites.Step stick = new AgentFirstIngotPrerequisites.Step(
                "craft", AgentFirstIngotPrerequisites.STICK_RECIPE, "minecraft:stick", 4,
                false, true, true, false, List.of(
                new AgentFirstIngotPrerequisites.Need("minecraft:oak_planks", 2, 4)),
                "sticks are really missing");
        AgentFirstIngotPrerequisites.Step placeFurnace = new AgentFirstIngotPrerequisites.Step(
                "place", null, "minecraft:furnace", 1, false, false, true, false, List.of(),
                "a real furnace item is in the backpack");
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, true, false, true,
                List.of(stick, placeFurnace));
        BlockPos cell = new BlockPos(2, 64, 2);
        AgentCraftAction.PlaceScan placeScan =
                new AgentCraftAction.PlaceScan(List.of(cell), 0, false);

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), null, placeScan,
                List.of(), List.of(), null, null, null);

        assertAllParse(result);
        assertEquals("craft", result.options().get(0).action());
        assertEquals("minecraft:stick", parse(result.options().get(0)).recipe());
        AgentFirstIngotOptions.Option place = result.options().stream()
                .filter(option -> "place".equals(option.action())).findFirst().orElseThrow();
        AgentDecisionLoop.GoalRun.Decision decision = parse(place);
        assertEquals(AgentDecisionLoop.GoalRun.Action.PLACE, decision.action());
        assertEquals("minecraft:furnace", decision.item());
        assertEquals(Integer.valueOf(cell.getX()), decision.x());
        assertEquals(Integer.valueOf(cell.getY()), decision.y());
        assertEquals(Integer.valueOf(cell.getZ()), decision.z());
    }

    @Test
    public void matchingResourceApproachIsFallbackWhenNoDirectActionExists() {
        var prerequisites = missingWoodFacts(Map.of());
        BlockPos stand = new BlockPos(8, 65, 8);
        AgentScoutObservation.Scan scout = new AgentScoutObservation.Scan(
                8, 0, AgentScoutObservation.ResourceTarget.LOG,
                List.of(new AgentScoutObservation.Approach("log", "minecraft:oak_log",
                        new BlockPos(9, 65, 8), stand)),
                List.of(new BlockPos(10, 65, 10)));

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), scout, null,
                List.of(), List.of(), null, null, null);

        assertEquals("available", result.status());
        assertAllParse(result);
        assertEquals("navigate", result.options().get(0).action());
        assertFalse(result.options().get(0).json().contains("scout_purpose"));
        AgentDecisionLoop.GoalRun.Decision decision = parse(result.options().get(0));
        assertEquals(Integer.valueOf(stand.getX()), decision.x());
        assertEquals(Integer.valueOf(stand.getY()), decision.y());
        assertEquals(Integer.valueOf(stand.getZ()), decision.z());
    }

    @Test
    public void explorationCandidateIsLastResortAndEmptyListStaysHonest() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(), Map.of(), 36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, false, false, false, false, List.of());
        BlockPos candidate = new BlockPos(12, 64, 12);
        AgentScoutObservation.Scan scout = new AgentScoutObservation.Scan(
                8, 0, AgentScoutObservation.ResourceTarget.NONE, List.of(),
                List.of(candidate));

        AgentFirstIngotOptions.Result withCandidate = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), scout, null,
                List.of(), List.of(), null, null, null);
        assertAllParse(withCandidate);
        assertEquals("navigate", withCandidate.options().get(0).action());
        assertTrue(withCandidate.options().get(0).json().contains("\"scout_purpose\":true"));

        AgentFirstIngotOptions.Result empty = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), null, null,
                List.of(), List.of(), null, null, null);
        assertEquals("empty", empty.status());
        assertEquals("no_executable_action", empty.reason());
        assertTrue(empty.options().isEmpty());
        assertFalse(empty.toJson().contains("\"action\":"));
    }

    @Test
    public void caveStandIsMarkedWhileVisibleResourceApproachIsNot() {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of(), Map.of(WOODEN_PICKAXE, 1), 36, 36, false);
        var prerequisites = prerequisites(inventory, true, false, true, false, false, false,
                List.of(stonePickaxeStep(false)));
        BlockPos approach = new BlockPos(2, 64, 2);
        BlockPos cave = new BlockPos(4, 63, 4);
        var scout = new AgentScoutObservation.Scan(8, 0, AgentScoutObservation.ResourceTarget.STONE,
                List.of(new AgentScoutObservation.Approach("stone", "minecraft:stone",
                        new BlockPos(3, 64, 2), approach)), List.of(), List.of(), List.of(cave));
        var result = AgentFirstIngotOptions.derive(prerequisites, noProspect(), scout, null,
                List.of(), List.of(), null, null, null);
        assertAllParse(result);
        assertEquals(2, result.options().size());
        assertFalse(result.options().get(0).json().contains("scout_purpose"));
        assertTrue(result.options().get(1).json().contains("\"scout_purpose\":true"));
    }

    @Test
    public void ironOreAtHandBeatsStockpilingStoneOnceIronCapablePickaxeExists() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, true, false, false, List.of());

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, noProspect(), null, null,
                List.of(), List.of(), null, new BlockPos(3, 63, 2), new BlockPos(4, 63, 2));

        assertAllParse(result);
        assertEquals("石镐已有且露铁在触及内时应先铁，而不是囤圆石",
                "gather", result.options().get(0).action());
        assertEquals(AgentResourceAction.Kind.IRON_ORE,
                parse(result.options().get(0)).resource());
        assertEquals("已有石镐时不应再给圆石采集", 0,
                result.options().stream().filter(option -> "gather_stone".equals(parse(option).interaction()))
                        .count());
    }

    @Test
    public void rememberedIronIsOfferedBeforeProspectingAgainAndFailedPointIsSkipped() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, true, false, false, List.of());
        BlockPos maid = new BlockPos(0, 64, 0);
        BlockPos resource = new BlockPos(8, 64, 0);
        BlockPos stand = new BlockPos(7, 64, 0);
        AgentResourceMemory.State memory = AgentResourceMemory.State
                .empty("goal-options", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("iron",
                        "minecraft:iron_ore", resource, stand, 1L)), 1L);

        AgentFirstIngotOptions.Result withMemory = AgentFirstIngotOptions.derive(
                prerequisites, prospect(new BlockPos(6, 63, 3)), null, null,
                List.of(), List.of(), null, null,
                null, null, maid, memory, null);

        assertAllParse(withMemory);
        assertEquals("已见露铁应提供一次返回并采集的交互提交，而不是直接忘记",
                "reach_interact", withMemory.options().get(0).action());
        AgentDecisionLoop.GoalRun.Decision reach = parse(withMemory.options().get(0));
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, reach.action());
        assertEquals("mine", reach.interaction());
        assertEquals("目标必须是已见矿石本身，并由服务端再找站位",
                Integer.valueOf(resource.getX()), reach.x());
        assertEquals(Integer.valueOf(resource.getY()), reach.y());
        assertEquals(Integer.valueOf(resource.getZ()), reach.z());

        AgentResourceMemory.State failed = memory.withFailure(stand, maid, "path_unreachable", 2L);
        AgentFirstIngotOptions.Result withoutFailed = AgentFirstIngotOptions.derive(
                prerequisites, prospect(new BlockPos(6, 63, 3)), null, null,
                List.of(), List.of(), null, null,
                null, null, maid, failed, null);
        assertAllParse(withoutFailed);
        assertEquals("失败过的同一目标/站点不应再次优先给出，但其它可行动作仍在",
                "prospect", withoutFailed.options().get(0).action());
    }

    @Test
    public void stonePickaxeWithoutFurnaceMaterialsScoutsInsteadOfReturningToTable() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        BlockPos table = new BlockPos(2, 71, 38);
        AgentFirstIngotPrerequisites.TableMemory tableMemory =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, false, false, table);
        AgentFirstIngotPrerequisites.Recipe furnace = new AgentFirstIngotPrerequisites.Recipe(
                AgentFirstIngotPrerequisites.FURNACE_RECIPE, "minecraft:furnace", 1,
                true, false, false, false, List.of(
                new AgentFirstIngotPrerequisites.Need("minecraft:cobblestone", 8, 0)));
        List<AgentFirstIngotPrerequisites.Step> steps = AgentFirstIngotPrerequisites.deriveSteps(
                inventory, false, false, NO_FURNACE, true, true, false, false,
                List.of(furnace), tableMemory, false);
        AgentFirstIngotPrerequisites.Result base = prerequisites(
                inventory, false, false, true, true, false, false, steps);
        AgentFirstIngotPrerequisites.Result withTable = new AgentFirstIngotPrerequisites.Result(
                base.applicable(), base.reason(), base.goalId(), base.requestText(),
                base.contractVerified(), base.remaining(), base.inventory(),
                base.craftingTable(), base.furnace(), base.furnaceProbe(), base.tableUsable(),
                base.furnaceUsable(), base.hasStoneCapablePickaxe(), base.hasIronPickaxe(),
                base.hasFuel(), base.hasRawIron(), base.steps(), base.unknown(),
                base.truncated(), base.woodChain(), tableMemory);
        BlockPos maid = new BlockPos(14, 71, 40);
        BlockPos foothold = new BlockPos(10, 71, 39);
        AgentScoutObservation.Scan scout = new AgentScoutObservation.Scan(
                8, 0, AgentScoutObservation.ResourceTarget.NONE, List.of(), List.of(foothold),
                List.of(new AgentScoutObservation.Foothold(foothold, 4, 4)));

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                withTable, noProspect(), scout, null, List.of(), List.of(),
                null, null, null, null, maid, null, new BlockPos(2, 71, 37));

        assertAllParse(result);
        assertEquals(1, result.options().size());
        assertEquals("navigate", result.options().get(0).action());
        assertTrue(result.options().get(0).json().contains("\"scout_purpose\":true"));
        assertFalse(result.toJson().contains("return to the last real crafting-table"));
        assertEquals(0, countAction(result, "reach_interact"));
    }

    @Test
    public void rememberedTableWithMaterialsOffersOneBoundReachCraft() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(
                        Map.of("minecraft:cobblestone", 3, "minecraft:stick", 2),
                        Map.of(), 36, 36, false);
        AgentFirstIngotPrerequisites.Step stone = new AgentFirstIngotPrerequisites.Step(
                "craft", AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE, STONE_PICKAXE, 1,
                true, false, false, false, List.of(
                new AgentFirstIngotPrerequisites.Need("minecraft:cobblestone", 3, 3),
                new AgentFirstIngotPrerequisites.Need("minecraft:stick", 2, 2)),
                "materials are present but the table is not in reach");
        AgentFirstIngotPrerequisites.Result base = prerequisites(
                inventory, false, false, true, false, false, false, List.of(stone));
        BlockPos table = new BlockPos(2, 71, 38);
        AgentFirstIngotPrerequisites.TableMemory tableMemory =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, false, false, table);
        AgentFirstIngotPrerequisites.Result withTable = new AgentFirstIngotPrerequisites.Result(
                base.applicable(), base.reason(), base.goalId(), base.requestText(),
                base.contractVerified(), base.remaining(), base.inventory(),
                base.craftingTable(), base.furnace(), base.furnaceProbe(), base.tableUsable(),
                base.furnaceUsable(), base.hasStoneCapablePickaxe(), base.hasIronPickaxe(),
                base.hasFuel(), base.hasRawIron(), base.steps(), base.unknown(),
                base.truncated(), base.woodChain(), tableMemory);

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                withTable, noProspect(), null, null, List.of(), List.of(),
                null, null, null, null, new BlockPos(12, 71, 40), null, null);

        assertAllParse(result);
        AgentFirstIngotOptions.Option reach = result.options().stream()
                .filter(option -> "reach_interact".equals(option.action()))
                .findFirst().orElseThrow();
        AgentDecisionLoop.GoalRun.Decision decision = parse(reach);
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, decision.action());
        assertEquals("craft", decision.interaction());
        assertEquals(AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE, decision.recipe());
        assertEquals(Integer.valueOf(table.getX()), decision.x());
        assertEquals(Integer.valueOf(table.getY()), decision.y());
        assertEquals(Integer.valueOf(table.getZ()), decision.z());
    }

    @Test
    public void rememberedIronOffersReachMineForTheExactBlockNotItsStand() {
        AgentFirstIngotPrerequisites.Inventory inventory =
                new AgentFirstIngotPrerequisites.Inventory(Map.of(),
                        Map.of(STONE_PICKAXE, 1), 36, 36, false);
        AgentFirstIngotPrerequisites.Result prerequisites = prerequisites(
                inventory, true, false, true, true, false, false, List.of());
        BlockPos maid = new BlockPos(0, 64, 0);
        BlockPos first = new BlockPos(8, 64, 0);
        BlockPos second = new BlockPos(9, 64, 0);
        BlockPos stand = new BlockPos(7, 64, 0);
        AgentResourceMemory.State memory = AgentResourceMemory.State
                .empty("goal-options", "minecraft:overworld")
                .observeResources(List.of(
                        new AgentResourceMemory.Resource("iron", "minecraft:iron_ore",
                                first, stand, 1L),
                        new AgentResourceMemory.Resource("iron", "minecraft:iron_ore",
                                second, stand, 2L)), 2L);

        AgentFirstIngotOptions.Result result = AgentFirstIngotOptions.derive(
                prerequisites, prospect(new BlockPos(6, 63, 3)), null, null,
                List.of(), List.of(), null, null, null, null, maid, memory, null);

        assertAllParse(result);
        AgentDecisionLoop.GoalRun.Decision decision = parse(result.options().get(0));
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, decision.action());
        assertEquals("mine", decision.interaction());
        assertEquals("并列同种矿也必须绑定到具体方块", Integer.valueOf(first.getX()),
                decision.x());
        assertEquals(Integer.valueOf(first.getY()), decision.y());
        assertEquals(Integer.valueOf(first.getZ()), decision.z());
    }
    @Test
    public void nearbyKnownFurnaceIsOfferedUnlessRouteFailed() {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(Map.of("minecraft:raw_iron", 1), Map.of(), 36, 36, false);
        var facts = prerequisites(inventory, false, false, true, true, true, true, List.of());
        BlockPos origin = new BlockPos(0, 64, 0);
        BlockPos furnace = new BlockPos(2, 64, 0);
        var memory = AgentResourceMemory.State.empty("goal-options", "minecraft:overworld").observeResources(List.of(
                new AgentResourceMemory.Resource("station", "minecraft:furnace", furnace, origin, 1)), 1);
        var offered = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of("minecraft:coal"), List.of(), null, null, null, null, origin, memory, null);
        assertTrue(offered.options().stream().anyMatch(option -> "smelt".equals(parse(option).interaction())));
        var failed = memory.withFailure(furnace, origin, "path_unreachable", 2);
        var excluded = AgentFirstIngotOptions.derive(facts, noProspect(), null, null,
                List.of("minecraft:coal"), List.of(), null, null, null, null, origin, failed, null);
        assertFalse(excluded.options().stream().anyMatch(option -> "smelt".equals(parse(option).interaction())));
        assertEquals(1, failed.matching("station").size());
    }

}
