package com.huhutalk.core.agent;

import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 编号目标的纯边界：工作台与原木可按类型各自从 1 开始并稳定存在；解析必须同时匹配
 * 类型与编号；被替换的旧号只过期、不回收；注册表按女仆/目标/维度隔离。
 */
public class AgentNumberedTargetTest {

    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final String GOAL = "goal-1";
    private static final String DIM = "minecraft:overworld";

    private static AgentResourceMemory.Resource log(BlockPos pos, String id, long tick) {
        return new AgentResourceMemory.Resource("log", id, pos, BlockPos.ZERO, tick);
    }

    private static AgentKnownTargetReference.Registry observe(BlockPos table,
                                                              AgentResourceMemory.State memory) {
        return AgentKnownTargetReference.Registry.empty(MAID, GOAL, DIM)
                .observe(AgentKnownTargetReference.candidates(table, memory));
    }

    @Test
    public void workstationAndOakCanBothBeNumberOneAndStayStable() {
        BlockPos table = new BlockPos(10, 64, 10);
        BlockPos oak = new BlockPos(5, 64, 5);
        var memory = AgentResourceMemory.State.empty(GOAL, DIM)
                .observeResources(List.of(log(oak, "minecraft:oak_log", 1)), 1);
        var registry = observe(table, memory);

        var workstation = registry.resolve(1, AgentKnownTargetReference.PURPOSE_WORKSTATION);
        var oakNumber = registry.resolve(1, AgentKnownTargetReference.PURPOSE_LOG);
        assertTrue("工作台#1 应可解析", workstation.ok());
        assertTrue("原木#1 应可解析", oakNumber.ok());
        assertEquals("workstation", workstation.binding().kind());
        assertEquals(table, workstation.binding().position());
        assertEquals("minecraft:crafting_table", workstation.binding().id());
        assertEquals("oak", oakNumber.binding().kind());
        assertEquals("minecraft:oak_log", oakNumber.binding().id());
        assertEquals(oak, oakNumber.binding().position());

        // 候选顺序变化、重复观察都不能改号。
        var reordered = AgentKnownTargetReference.Registry.empty(MAID, GOAL, DIM)
                .observe(List.of(
                        new AgentKnownTargetReference.Candidate("log", "minecraft:oak_log",
                                AgentKnownTargetReference.PURPOSE_LOG, oak),
                        new AgentKnownTargetReference.Candidate("workstation", "minecraft:crafting_table",
                                AgentKnownTargetReference.PURPOSE_WORKSTATION, table)))
                .observe(AgentKnownTargetReference.candidates(table, memory));
        assertEquals(table, reordered.resolve(1, AgentKnownTargetReference.PURPOSE_WORKSTATION)
                .binding().position());
        assertEquals(oak, reordered.resolve(1, AgentKnownTargetReference.PURPOSE_LOG)
                .binding().position());
        assertEquals(2, reordered.published().size());
    }

    @Test
    public void numberingRestartsPerKindSoOakDoesNotConsumeWorkstationNumber() {
        BlockPos table = new BlockPos(1, 64, 1);
        BlockPos oak = new BlockPos(2, 64, 2);
        BlockPos secondOak = new BlockPos(3, 64, 3);
        var memory = AgentResourceMemory.State.empty(GOAL, DIM)
                .observeResources(List.of(
                        log(oak, "minecraft:oak_log", 1),
                        log(secondOak, "minecraft:oak_log", 2)), 2);
        var registry = observe(table, memory);

        assertEquals(1, registry.resolve(1, AgentKnownTargetReference.PURPOSE_WORKSTATION)
                .binding().number());
        assertEquals(oak, registry.resolve(1, AgentKnownTargetReference.PURPOSE_LOG)
                .binding().position());
        assertEquals(secondOak, registry.resolve(2, AgentKnownTargetReference.PURPOSE_LOG)
                .binding().position());
    }

    @Test
    public void resolveRequiresTypeAndNumberAndNeverGuesses() {
        BlockPos table = new BlockPos(4, 64, 4);
        BlockPos oak = new BlockPos(6, 64, 6);
        var registry = observe(table, AgentResourceMemory.State.empty(GOAL, DIM)
                .observeResources(List.of(log(oak, "minecraft:oak_log", 1)), 1));

        assertEquals("target_number_required", registry.resolve(null,
                AgentKnownTargetReference.PURPOSE_LOG).failure());
        assertEquals("target_number_required", registry.resolve(0,
                AgentKnownTargetReference.PURPOSE_LOG).failure());
        assertEquals("unknown_target_number", registry.resolve(9,
                AgentKnownTargetReference.PURPOSE_LOG).failure());
        assertEquals("target_number_type_mismatch", registry.resolve(1, "mine")
                .failure());
        assertTrue("类型与编号匹配时成功", registry.resolve(1,
                AgentKnownTargetReference.PURPOSE_LOG).ok());
    }

    @Test
    public void replacedObjectExpiresOldNumberWithoutReusingIt() {
        BlockPos oak = new BlockPos(7, 64, 7);
        var registry = observe(null, AgentResourceMemory.State.empty(GOAL, DIM)
                .observeResources(List.of(log(oak, "minecraft:oak_log", 1)), 1));
        assertEquals(1, registry.resolve(1, AgentKnownTargetReference.PURPOSE_LOG)
                .binding().number());

        // 同一坐标换成桦木：旧号过期占位，新对象拿下一个号而不是复用 #1。
        var birchMemory = AgentResourceMemory.State.empty(GOAL, DIM)
                .observeResources(List.of(log(oak, "minecraft:birch_log", 2)), 2);
        var replaced = registry.observe(AgentKnownTargetReference.candidates(null, birchMemory));
        assertEquals("target_number_expired", replaced.resolve(1,
                AgentKnownTargetReference.PURPOSE_LOG).failure());
        var current = replaced.resolve(2, AgentKnownTargetReference.PURPOSE_LOG);
        assertTrue(current.ok());
        assertEquals("minecraft:birch_log", current.binding().id());
        assertEquals(2, current.binding().number());

        // 变回橡木仍拿 #3，原 #1 不回收给任何其他物体。
        var restored = replaced.observe(AgentKnownTargetReference.candidates(null,
                AgentResourceMemory.State.empty(GOAL, DIM)
                        .observeResources(List.of(log(oak, "minecraft:oak_log", 3)), 3)));
        assertEquals("target_number_expired", restored.resolve(1,
                AgentKnownTargetReference.PURPOSE_LOG).failure());
        assertEquals("minecraft:oak_log", restored.resolve(3,
                AgentKnownTargetReference.PURPOSE_LOG).binding().id());
        assertEquals(3, restored.published().size());
    }

    @Test
    public void registryIsScopedByMaidGoalAndDimension() {
        var registry = AgentKnownTargetReference.Registry.empty(MAID, GOAL, DIM);
        assertTrue(registry.matches(MAID, GOAL, DIM));
        assertFalse(registry.matches(UUID.randomUUID(), GOAL, DIM));
        assertFalse(registry.matches(MAID, "other-goal", DIM));
        assertFalse(registry.matches(MAID, GOAL, "minecraft:the_nether"));
        assertFalse(registry.matches(null, GOAL, DIM));
        assertTrue("空表不猜测对象", registry.resolve(1,
                AgentKnownTargetReference.PURPOSE_WORKSTATION).failure().equals("unknown_target_number"));
    }

    @Test
    public void publishedJsonCarriesTypeNumberPositionAndStatus() {
        BlockPos table = new BlockPos(9, 64, 9);
        BlockPos oak = new BlockPos(8, 64, 8);
        var registry = observe(table, AgentResourceMemory.State.empty(GOAL, DIM)
                .observeResources(List.of(log(oak, "minecraft:oak_log", 1)), 1));
        String json = registry.toJson();
        assertTrue(json.contains("\"number\":1"));
        assertTrue(json.contains("\"kind\":\"workstation\""));
        assertTrue(json.contains("\"purpose\":\"craft\""));
        assertTrue(json.contains("\"status\":\"known\""));
        assertTrue(json.contains("\"x\":9"));
        assertTrue(json.contains("\"kind\":\"oak\""));
        var parsed = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
        assertEquals(2, parsed.size());
        assertNotNull(parsed.get(0).getAsJsonObject().get("number"));
    }

    @Test
    public void modelKindBindsPurposeAndInteraction() {
        assertEquals("workstation", AgentKnownTargetReference.ModelKind.WORKSTATION.id());
        assertEquals(AgentKnownTargetReference.PURPOSE_WORKSTATION,
                AgentKnownTargetReference.ModelKind.WORKSTATION.purpose());
        assertEquals(AgentReachInteract.Interaction.CRAFT,
                AgentKnownTargetReference.ModelKind.WORKSTATION.interaction());
        assertEquals("oak", AgentKnownTargetReference.ModelKind.OAK.id());
        assertEquals(AgentKnownTargetReference.PURPOSE_LOG,
                AgentKnownTargetReference.ModelKind.OAK.purpose());
        assertEquals(AgentReachInteract.Interaction.GATHER_LOG,
                AgentKnownTargetReference.ModelKind.OAK.interaction());
        assertNull("未发布类型不得猜测", AgentKnownTargetReference.ModelKind.fromId("furnace"));
        assertNull(AgentKnownTargetReference.ModelKind.fromId(null));
    }

    @Test
    public void coordinateHintsAreOptionalCompleteAndCorrectedToBinding() {
        var resolved = new BlockPos(10, 64, -3);
        assertEquals("no_hint", AgentGoalService.numberedHintSelection(resolved, null, null, null));
        assertEquals("hint_matched",
                AgentGoalService.numberedHintSelection(resolved, 10, 64, -3));
        assertEquals("hint_corrected",
                AgentGoalService.numberedHintSelection(resolved, 3, 64, -3));
        assertNull("只给一部分必须拒绝",
                AgentGoalService.numberedHintSelection(resolved, 0, null, null));
        assertNull(AgentGoalService.numberedHintSelection(resolved, 10, 64, null));
        assertNull(AgentGoalService.numberedHintSelection(null, null, null, null));
    }

    @Test
    public void reachToolCodecAcceptsNumberedWithoutCoordinatesAndOldForm() {
        var codec = new AgentReachInteractTool().codec();
        var numbered = com.google.gson.JsonParser.parseString(
                "{\"goal_id\":\"g\",\"kind\":\"oak\",\"number\":1}").getAsJsonObject();
        var parsedNumbered = codec.parse(JsonOps.INSTANCE, numbered).result().orElseThrow();
        assertEquals("oak", parsedNumbered.kind());
        assertEquals(1, parsedNumbered.number().intValue());
        assertNull(parsedNumbered.x());
        assertNull(parsedNumbered.y());
        assertNull(parsedNumbered.z());

        var old = com.google.gson.JsonParser.parseString(
                "{\"goal_id\":\"g\",\"interaction\":\"gather_log\",\"x\":0,\"y\":64,\"z\":-3}")
                .getAsJsonObject();
        var parsedOld = codec.parse(JsonOps.INSTANCE, old).result().orElseThrow();
        assertEquals("gather_log", parsedOld.interaction());
        assertEquals(0, parsedOld.x().intValue());
        assertEquals(64, parsedOld.y().intValue());
        assertEquals(-3, parsedOld.z().intValue());
        assertNull(parsedOld.number());
    }

    @Test
    public void numberedDecisionCarriesBindingWithoutRequiringCoordinates() {
        var decision = AgentDecisionLoop.GoalRun.Decision.reachInteractNumber(
                "gather_log", "oak", 1, null, null, null, null, null, null);
        assertEquals(AgentDecisionLoop.GoalRun.Action.REACH_INTERACT, decision.action());
        assertEquals(1, decision.targetNumber().intValue());
        assertEquals("oak", decision.targetKind());
        assertEquals("gather_log", decision.interaction());
        assertNull(decision.x());

        var hinted = AgentDecisionLoop.GoalRun.Decision.reachInteractNumber(
                "craft", "workstation", 1, 0, 64, 0, "minecraft:stick", null, null);
        assertEquals(0, hinted.x().intValue());
        assertEquals("minecraft:stick", hinted.recipe());
    }
}
