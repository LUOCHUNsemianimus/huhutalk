package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * “到达并交互”句柄的纯状态边界：目标/代次绑定、有限站位和段数、单次交互、终态一次收口，
 * 以及解析器对两种合法交互和缺配方请求的拒绝。真实导航、合成、破坏、掉落和背包变化
 * 仍在服务端适配入口执行，本测试不冒充 GameTest。
 */
public class AgentReachInteractTest {

    @Test
    public void unboundInteractionsSharePhoneAndBackgroundEligibility() {
        for (var interaction : AgentReachInteract.Interaction.values()) {
            boolean bound = interaction == AgentReachInteract.Interaction.MILK
                    || interaction == AgentReachInteract.Interaction.HUNT || interaction.singleBlockOrder();
            assertEquals(!bound, interaction.permitsUnboundRequest());
            assertEquals(!bound, List.of(AgentReachInteract.Interaction.unboundInteractionIds().split(", "))
                    .contains(interaction.id()));
        }
    }
    @Test
    public void phoneSchemaMakesInteractionInputsConditional() {
        var tool = new AgentReachInteractTool();
        var schema = new GsonBuilder().create().toJsonTree(
                tool.parameters(ObjectParameter.create(), null)).getAsJsonObject();
        var required = schema.getAsJsonArray("required");
        assertEquals("Goal ID is the only unconditional field; numbered targets may omit coordinates",
                Set.of("goal_id"),
                StreamSupport.stream(required.spliterator(), false)
                        .map(element -> element.getAsString()).collect(Collectors.toSet()));
        var properties = schema.getAsJsonObject("properties");
        for (String name : List.of("interaction", "x", "y", "z", "kind", "number")) {
            assertTrue(name + " must stay in the parameter set", properties.has(name));
        }
        for (String name : List.of("recipe", "item", "fuel")) {
            assertEquals("string", properties.getAsJsonObject(name).get("type").getAsString());
        }
        assertEquals("huhutalk_agent_reach_interact", tool.id());
    }

    @Test
    public void phoneCodecKeepsOldRequestsAndPassesSmeltInputs() {
        var codec = new AgentReachInteractTool().codec();
        var mine = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"goal_id\":\"g\",\"interaction\":\"mine\",\"x\":1,\"y\":2,\"z\":3}" )).getOrThrow();
        assertEquals("mine", mine.interaction());
        assertEquals("", mine.recipe());
        assertEquals("", mine.item());
        assertEquals("", mine.fuel());
        var craft = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"goal_id\":\"g\",\"interaction\":\"craft\",\"x\":1,\"y\":2,\"z\":3,\"recipe\":\"minecraft:stick\"}" )).getOrThrow();
        assertEquals("minecraft:stick", craft.recipe());
        assertEquals("", craft.item());
        assertEquals("", craft.fuel());
        var smelt = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"goal_id\":\"g\",\"interaction\":\"smelt\",\"x\":1,\"y\":2,\"z\":3,\"item\":\"minecraft:raw_iron\",\"fuel\":\"minecraft:coal\"}" )).getOrThrow();
        assertEquals("minecraft:raw_iron", smelt.item());
        assertEquals("minecraft:coal", smelt.fuel());
    }

    @Test
    public void phoneCodecAcceptsNumberedTargetsWithoutCoordinates() {
        var codec = new AgentReachInteractTool().codec();
        var oak = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"goal_id\":\"g\",\"kind\":\"oak\",\"number\":1}")).getOrThrow();
        assertEquals("oak", oak.kind());
        assertEquals(1, oak.number().intValue());
        assertEquals("", oak.interaction());
        assertNull(oak.x());
        assertNull(oak.y());
        assertNull(oak.z());
        var workstation = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"goal_id\":\"g\",\"kind\":\"workstation\",\"number\":1,"
                        + "\"recipe\":\"minecraft:furnace\",\"x\":3,\"y\":64,\"z\":-3}")).getOrThrow();
        assertEquals("workstation", workstation.kind());
        assertEquals("minecraft:furnace", workstation.recipe());
        assertEquals(3, workstation.x().intValue());
        assertEquals("", workstation.interaction());
    }

    @Test
    public void furnaceReachRequiresBoundInputsAndTheExactKnownFurnace() {
        BlockPos furnace = new BlockPos(8, 64, 0);
        var memory = AgentResourceMemory.State.empty("goal", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource(
                        "station", "minecraft:furnace", furnace, furnace.west(), 1L)), 1L);
        assertTrue(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.SMELT,
                furnace, null, memory, null));
        assertFalse(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.SMELT,
                furnace.east(), null, memory, furnace.east()));
        assertNull(AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"reach_interact\",\"interaction\":\"smelt\",\"x\":8,\"y\":64,\"z\":0}"));
        var decision = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"reach_interact\",\"interaction\":\"smelt\",\"x\":8,\"y\":64,\"z\":0,"
                        + "\"item\":\"minecraft:raw_iron\",\"fuel\":\"minecraft:coal\"}");
        assertNotNull(decision);
        assertEquals("minecraft:raw_iron", decision.item());
        assertEquals("minecraft:coal", decision.fuel());
    }

    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    public void relayProgressUsesActualFeetAndFixedTarget() {
        var action = craft(new BlockPos(40, 64, 0), "minecraft:stick");
        BlockPos start = new BlockPos(0, 64, 0);
        BlockPos first = new BlockPos(10, 64, 0);
        action.relayAttempt(first);
        action.bindRelaySegment(true, start);
        action.observeRelayArrival(AgentNavigation.Status.ARRIVED, new BlockPos(0, 64, 1));
        assertFalse(action.permitsRelay(first));
        assertFalse(action.permitsRelay(new BlockPos(0, 64, 2)));
        assertTrue(action.permitsRelay(new BlockPos(5, 64, 0)));
        action.bindRelaySegment(true, new BlockPos(0, 64, 1));
        action.observeRelayArrival(AgentNavigation.Status.ARRIVED, new BlockPos(5, 64, 0));
        assertTrue(action.permitsRelay(new BlockPos(5, 64, 1)));
        action.bindRelaySegment(true, new BlockPos(5, 64, 0));
        action.observeRelayArrival(AgentNavigation.Status.ARRIVED, new BlockPos(5, 64, 1));
        action.bindRelaySegment(true, new BlockPos(5, 64, 1));
        action.observeRelayArrival(AgentNavigation.Status.ARRIVED, new BlockPos(5, 64, 1));
        assertFalse(action.relayAvailable());
        assertTrue(craft(new BlockPos(50, 64, 0), "minecraft:stick").relayAvailable());
    }

    @Test
    public void emptyRelayScanDistinguishesExhaustionAndDirectFailure() {
        var action = craft(new BlockPos(40, 64, 0), "minecraft:stick");
        assertFalse(AgentGoalService.chooseBoundRelay(action, List.of()).progressRejected());
        BlockPos feet = new BlockPos(0, 64, 0);
        for (int i = 0; i < 3; i++) {
            action.bindRelaySegment(true, feet);
            action.observeRelayArrival(AgentNavigation.Status.ARRIVED, feet);
        }
        assertTrue(AgentGoalService.chooseBoundRelay(action, List.of()).progressRejected());
        assertEquals("relay_no_progress", AgentGoalService.reachFailureReason(true, 0, true));
        assertEquals("all_stands_failed", AgentGoalService.reachFailureReason(true, 1, false));
        assertEquals("no_interaction_stand", AgentGoalService.reachFailureReason(false, 0, false));
    }

    @Test
    public void relayRejectionRequiresObservedLackOfProgress() {
        var action = craft(new BlockPos(40, 64, 0), "minecraft:stick");
        BlockPos start = new BlockPos(0, 64, 0);
        BlockPos candidate = new BlockPos(-1, 64, 0);
        assertFalse(action.relayProgressRejects(candidate));
        action.bindRelaySegment(true, start);
        action.observeRelayArrival(AgentNavigation.Status.ARRIVED, null);
        assertFalse(action.relayProgressRejects(candidate));
        action.bindRelaySegment(true, start);
        action.observeRelayArrival(AgentNavigation.Status.ARRIVED, start);
        assertTrue(action.relayProgressRejects(candidate));
        assertFalse(action.relayProgressRejects(new BlockPos(1, 64, 0)));
    }

    private static AgentReachInteract craft(BlockPos table, String recipe) {
        return new AgentReachInteract("action-1", "goal-1", MAID, Level.OVERWORLD,
                AgentReachInteract.Interaction.CRAFT, table, recipe, 100L);
    }

    private static AgentReachInteract mine(BlockPos ore) {
        return new AgentReachInteract("action-2", "goal-1", MAID, Level.OVERWORLD,
                AgentReachInteract.Interaction.MINE, ore, "", 100L);
    }

    @Test
    public void acceptedHandleBindsExactTargetDimensionAndRecipe() {
        BlockPos table = new BlockPos(2, 71, 38);
        AgentReachInteract action = craft(table, "minecraft:stone_pickaxe");

        assertEquals("action-1", action.actionId());
        assertEquals("goal-1", action.goalId());
        assertEquals(MAID, action.maidUuid());
        assertEquals(table, action.target());
        assertTrue(action.running());

        String json = action.acceptedJson();
        assertTrue(json.contains("\"status\":\"accepted\""));
        assertTrue(json.contains("\"action_id\":\"action-1\""));
        assertTrue(json.contains("\"interaction\":\"craft\""));
        assertTrue(json.contains("\"recipe\":\"minecraft:stone_pickaxe\""));
        assertTrue(json.contains("\"x\":2"));
        assertTrue(json.contains("\"y\":71"));
        assertTrue(json.contains("\"z\":38"));
        assertTrue(json.contains("minecraft:overworld"));
    }

    @Test
    public void standAttemptsAreBoundedAndDuplicatesDoNotConsumeTheBudget() {
        AgentReachInteract action = mine(new BlockPos(8, 64, 0));
        BlockPos first = new BlockPos(7, 64, 0);
        BlockPos second = new BlockPos(8, 64, 1);
        BlockPos third = new BlockPos(9, 64, 0);
        BlockPos fourth = new BlockPos(8, 64, -1);

        assertTrue(action.tryStand(first));
        assertFalse("同一坐标重复提交不能消耗第二个名额", action.tryStand(first));
        assertTrue(action.tryStand(second));
        assertTrue(action.tryStand(third));
        assertFalse("超过上限后必须由调用方稳定收口", action.tryStand(fourth));
        assertEquals(AgentReachInteract.MAX_STAND_ATTEMPTS, action.standsTried());
        assertTrue(action.triedStand(first));
        assertFalse(action.triedStand(fourth));
    }

    @Test
    public void segmentsAndInteractionAreOneShot() {
        AgentReachInteract action = mine(new BlockPos(8, 64, 0));
        for (int index = 0; index < AgentReachInteract.MAX_SEGMENTS; index++) {
            assertTrue(action.canStartSegment());
            action.countSegment();
        }
        assertFalse("段数用尽后不能无界规划", action.canStartSegment());
        assertEquals(AgentReachInteract.MAX_SEGMENTS, action.segments());

        assertTrue("首次进入真实交互入口", action.beginInteraction());
        assertFalse("同一动作不能第二次合成或破坏", action.beginInteraction());
    }

    @Test
    public void terminalStateIsWrittenOnceAndKeepsStableReason() {
        AgentReachInteract action = mine(new BlockPos(8, 64, 0));
        action.finish(AgentReachInteract.Status.SUCCEEDED, "mined", 160L);
        assertFalse(action.running());
        assertEquals(AgentReachInteract.Status.SUCCEEDED, action.status());
        assertEquals("mined", action.reason());
        assertTrue(action.expired(100L + AgentReachInteract.TIMEOUT_TICKS + 1L));

        action.finish(AgentReachInteract.Status.BLOCKED, "target_removed", 170L);
        assertEquals("已结束句柄不能被第二个终态改写",
                AgentReachInteract.Status.SUCCEEDED, action.status());
        assertEquals("mined", action.reason());

        String json = action.toJson(170L);
        assertTrue(json.contains("\"status\":\"succeeded\""));
        assertTrue(json.contains("\"reason\":\"mined\""));
        assertTrue(json.contains("\"action_id\":\"action-2\""));
    }

    @Test
    public void twoAdjacentOreTargetsRemainDistinctExactBindings() {
        BlockPos first = new BlockPos(-4, 62, 9);
        BlockPos second = first.east();
        AgentReachInteract firstAction = mine(first);
        AgentReachInteract secondAction = mine(second);

        assertEquals(first, firstAction.target());
        assertEquals(second, secondAction.target());
        assertFalse(firstAction.target().equals(secondAction.target()));
        assertTrue(firstAction.acceptedJson().contains("\"x\":-4"));
        assertTrue(secondAction.acceptedJson().contains("\"x\":-3"));
        assertTrue(secondAction.acceptedJson().contains("\"z\":9"));
    }

    private static AgentOreObservation.ResourceScan scan(
            List<AgentOreObservation.Sample> ores,
            List<AgentOreObservation.ResourceSample> resources) {
        return new AgentOreObservation.ResourceScan(0, 0, 0, false, false, false,
                ores, resources);
    }

    @Test
    public void logAuthorizationRequiresExactSeenLog() {
        BlockPos log = new BlockPos(4, 64, 4);
        AgentOreObservation.ResourceScan visible = scan(List.of(), List.of(
                new AgentOreObservation.ResourceSample("log", "minecraft:oak_log", log),
                new AgentOreObservation.ResourceSample("stone", "minecraft:stone", log.east())));
        AgentResourceMemory.State memory = AgentResourceMemory.State.empty("goal-1", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("log", "minecraft:oak_log",
                        log, log.west(), 1L)), 1L);
        assertTrue(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.GATHER_LOG, log, visible, null, null));
        assertTrue(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.GATHER_LOG, log, null, memory, null));
        assertFalse(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.GATHER_LOG, log.east(), visible, memory, null));
        assertFalse(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.GATHER_LOG, log.north(), visible, memory, null));
    }

    @Test
    public void acceptedEvidenceSurvivesRefreshAndEviction() {
        BlockPos target = new BlockPos(4, 64, 4);
        var unrelated = AgentResourceMemory.State.empty("goal-1", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("stone", "minecraft:stone",
                        target, target.west(), 1)), 1);
        var oak = scan(List.of(), List.of(new AgentOreObservation.ResourceSample("log", "minecraft:oak_log", target)));
        String id = AgentReachInteract.knownTargetId(AgentReachInteract.Interaction.GATHER_LOG, target, oak, unrelated, null);
        assertEquals("minecraft:oak_log", id);
        var action = new AgentReachInteract("a", "goal-1", MAID, Level.OVERWORLD,
                AgentReachInteract.Interaction.GATHER_LOG, target, "", null, null, null, null, id, 1);
        var refreshed = unrelated.observeResources(List.of(new AgentResourceMemory.Resource("log", "minecraft:birch_log",
                target, target.west(), 2)), 2);
        assertEquals("minecraft:birch_log", AgentReachInteract.knownTargetId(
                AgentReachInteract.Interaction.GATHER_LOG, target, null, refreshed, null));
        for (int n = 0; n <= AgentResourceMemory.MAX_RESOURCES; n++) {
            refreshed = refreshed.observeResources(List.of(new AgentResourceMemory.Resource("log", "minecraft:oak_log",
                    target.east(n + 1), target.west(), n + 3)), n + 3);
        }
        assertNull(AgentReachInteract.knownTargetId(AgentReachInteract.Interaction.GATHER_LOG, target, null, refreshed, null));
        assertTrue(AgentResourceMemory.sameIdentity(action.boundBlockId(), "minecraft:oak_log"));
        assertFalse(AgentResourceMemory.sameIdentity(action.boundBlockId(), "minecraft:birch_log"));
    }

    @Test
    public void receiptDistinguishesRejectedSubmittedAndArrivedSegments() {
        AgentReachInteract action = mine(new BlockPos(8, 64, 0));
        action.countSegment();
        action.segmentRejected("path_unreachable");
        assertTrue(action.toJson(101).contains("\"segments_dispatched\":0,\"segments_arrived\":0,\"segment_classification\":\"none_dispatched\""));
        action.countSegment();
        action.segmentDispatched();
        action.segmentFinished(AgentNavigation.Status.BLOCKED, "navigation_failed");
        assertTrue(action.toJson(102).contains("\"segments_dispatched\":1,\"segments_arrived\":0,\"segment_classification\":\"dispatched_not_arrived\""));
        action.countSegment();
        action.segmentDispatched();
        action.segmentFinished(AgentNavigation.Status.ARRIVED, "arrived");
        action.finish(AgentReachInteract.Status.BLOCKED, "target_removed", 103);
        assertTrue(action.toJson(103).contains("\"segments_dispatched\":2,\"segments_arrived\":1,\"segment_classification\":\"arrived\""));
        assertFalse(action.beginInteraction());
    }

    @Test
    public void unseenTargetGetsOneGenericRejectionBeforeAnyBlockTypeLookup() {
        BlockPos target = new BlockPos(4, 58, 4);
        AgentOreObservation.ResourceScan empty = scan(List.of(), List.of());
        AgentResourceMemory.State emptyMemory = AgentResourceMemory.State
                .empty("goal-1", "minecraft:overworld");

        assertFalse("未见铁矿不能仅凭坐标被领取",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        target, empty, emptyMemory, null));
        assertFalse("同一未见的普通石/任何方块也不能得到不同授权",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                        target, empty, emptyMemory, null));

        AgentOreObservation.ResourceScan oreOnly = scan(
                List.of(new AgentOreObservation.Sample("minecraft:iron_ore", target)),
                List.of());
        assertTrue(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                target, oreOnly, emptyMemory, null));
        assertFalse("当前可见铁矿不能冒充工作台授权",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                        target, oreOnly, emptyMemory, null));

        AgentOreObservation.ResourceScan tableOnly = scan(List.of(),
                List.of(new AgentOreObservation.ResourceSample("station",
                        "minecraft:crafting_table", target)));
        assertTrue(AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                target, tableOnly, emptyMemory, null));
        assertFalse("当前可见工作台不能冒充铁矿授权",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        target, tableOnly, emptyMemory, null));
    }

    @Test
    public void rememberedIronAuthorizesOnlyExactSameGoalAndDimensionCoordinate() {
        BlockPos seen = new BlockPos(-3, 41, 8);
        BlockPos unseen = new BlockPos(-2, 41, 8);
        AgentResourceMemory.State memory = AgentResourceMemory.State
                .empty("goal-1", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("iron",
                        "minecraft:iron_ore", seen, new BlockPos(-4, 41, 8), 1L)), 1L);
        AgentOreObservation.ResourceScan empty = scan(List.of(), List.of());

        assertTrue("同一记忆坐标可授权走回复核",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        seen, empty, memory, null));
        assertFalse("相邻但未目击的坐标不能借同一条记忆授权",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        unseen, empty, memory, null));
        assertFalse("换目标后的记忆必须为空",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        seen, empty, memory.ensure("goal-2", "minecraft:overworld"), null));
        assertFalse("换维度后的记忆必须为空",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        seen, empty, memory.ensure("goal-1", "minecraft:the_nether"), null));

        AgentResourceMemory.State log = AgentResourceMemory.State
                .empty("goal-1", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("log",
                        "minecraft:oak_log", seen, new BlockPos(-4, 41, 8), 1L)), 1L);
        assertFalse("同类位置但不同资源种类不能授权采集铁矿",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        seen, empty, log, null));
    }

    @Test
    public void rememberedTableAuthorizesOnlyExactCraftTarget() {
        BlockPos table = new BlockPos(2, 71, 38);
        AgentOreObservation.ResourceScan empty = scan(List.of(), List.of());
        AgentResourceMemory.State emptyMemory = AgentResourceMemory.State
                .empty("goal-1", "minecraft:overworld");

        assertTrue("自己放置且绑定当前目标的台可授权",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                        table, empty, emptyMemory, table));
        assertFalse("其它坐标不能借自放台授权",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                        table.east(), empty, emptyMemory, table));
        assertFalse("自放台不能授权铁矿采集",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.MINE,
                        table, empty, emptyMemory, table));

        AgentResourceMemory.State station = AgentResourceMemory.State
                .empty("goal-1", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("station",
                        "minecraft:crafting_table", table, new BlockPos(2, 71, 37), 1L)), 1L);
        assertTrue("同目标记忆中的工作台目击可授权走回复核",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                        table, empty, station, null));

        AgentResourceMemory.State furnace = AgentResourceMemory.State
                .empty("goal-1", "minecraft:overworld")
                .observeResources(List.of(new AgentResourceMemory.Resource("station",
                        "minecraft:furnace", table, new BlockPos(2, 71, 37), 1L)), 1L);
        assertFalse("同位置的熔炉目击不能授权指定工作台制作",
                AgentReachInteract.knownTarget(AgentReachInteract.Interaction.CRAFT,
                        table, empty, furnace, null));
    }

    @Test
    public void parserAcceptsBothReachInteractionsAndRejectsMissingCraftRecipe() {
        AgentDecisionLoop.GoalRun.Decision craft = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"reach_interact\",\"interaction\":\"craft\",\"x\":2,\"y\":71,"
                        + "\"z\":38,\"recipe\":\"minecraft:stone_pickaxe\"}");
        assertNotNull(craft);
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, craft.action());
        assertEquals("craft", craft.interaction());
        assertEquals("minecraft:stone_pickaxe", craft.recipe());

        AgentDecisionLoop.GoalRun.Decision mine = AgentBackgroundPlanner.parseDecision(
                "{\"action\":\"reach_interact\",\"interaction\":\"mine\",\"x\":8,\"y\":64,\"z\":0}");
        assertNotNull(mine);
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, mine.action());
        assertEquals("mine", mine.interaction());
        assertNull(mine.recipe());

        assertNull("craft 必须携带真实配方 id",
                AgentBackgroundPlanner.parseDecision(
                        "{\"action\":\"reach_interact\",\"interaction\":\"craft\",\"x\":2,"
                                + "\"y\":71,\"z\":38}"));
        assertNull("未知交互类型不能进入执行器",
                AgentBackgroundPlanner.parseDecision(
                        "{\"action\":\"reach_interact\",\"interaction\":\"use\",\"x\":2,"
                                + "\"y\":71,\"z\":38}"));
    }
}
