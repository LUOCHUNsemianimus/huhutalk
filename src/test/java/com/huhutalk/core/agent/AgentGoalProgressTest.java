package com.huhutalk.core.agent;

import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 目标契约与只读对账的纯 Java 边界：完整子句冻结、规范数量、起始库存不计数、
 * 只交付起始库存不完成、重复/错误证据最多计一次，以及完成证据的稳定回读。
 */
public class AgentGoalProgressTest {

    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final UUID MAID = UUID.fromString("00000000-0000-0000-0000-0000000000d2");
    private static final String GOAL = "goal-d1";
    private static final String IRON = "minecraft:iron_ingot";
    private static final String WHEAT = "minecraft:wheat";
    private static final String GUNPOWDER = "minecraft:gunpowder";

    private static AgentGoalProgress.Contract contract(String item, int count) {
        return AgentGoalProgress.Contract.verified(
                List.of(new AgentGoalProgress.Requirement(item, count)));
    }

    private static Map<String, Integer> counts(String item, int count) {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put(item, count);
        return map;
    }

    private static AgentGoalProgress.Report evaluate(AgentGoalProgress.Contract contract,
                                                     Map<String, Integer> baseline,
                                                     Map<String, Integer> current,
                                                     List<AgentGoalProgress.Delivery> deliveries) {
        return AgentGoalProgress.evaluate(contract, AgentGoalProgress.Baseline.of(baseline),
                OWNER, MAID, GOAL, current, deliveries);
    }

    @Test
    public void planWithFullWidthSeparatorsFreezesExactlyThreeRequirements() {
        AgentGoalProgress.Contract frozen =
                AgentGoalProgress.freeze("取得 10 铁锭／10 小麦／3 火药");
        assertTrue(frozen.isVerified());
        assertEquals(3, frozen.requirements().size());
        assertEquals(new AgentGoalProgress.Requirement(IRON, 10), frozen.requirements().get(0));
        assertEquals(new AgentGoalProgress.Requirement(WHEAT, 10), frozen.requirements().get(1));
        assertEquals(new AgentGoalProgress.Requirement(GUNPOWDER, 3), frozen.requirements().get(2));
    }

    @Test
    public void negativeQuantitiesNeverFreezeAsPositive() {
        assertFalse(AgentGoalProgress.freeze("取得 -10 铁锭").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 －10 铁锭").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 负10 铁锭").isVerified());
    }

    @Test
    public void extraUnknownRequirementKeepsWholeRequestUnverified() {
        assertFalse(AgentGoalProgress.freeze("取得 10 铁锭顺便做个火炉").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 10 铁锭，制作一个炉子").isVerified());
    }

    @Test
    public void ambiguousOrResidualClausesNeverFreezePartialContract() {
        assertFalse(AgentGoalProgress.freeze("取得 10 铁锭 10 小麦").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 10 铁锭 3").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 10 铁锭和 10 铁锭").isVerified());
    }

    @Test
    public void nonStandardNumeralsAreNotGuessed() {
        assertFalse(AgentGoalProgress.freeze("取得 十十 铁锭").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 二三 铁锭").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 一百二 铁锭").isVerified());
        assertFalse(AgentGoalProgress.freeze("取得 1.5 铁锭").isVerified());
    }

    @Test
    public void supportedNaturalOrdersStillFreeze() {
        assertEquals(10, AgentGoalProgress.freeze("请帮我取得10个铁锭")
                .requirements().get(0).count());
        assertEquals(IRON, AgentGoalProgress.freeze("铁锭 10 块")
                .requirements().get(0).itemId());
        assertEquals(GUNPOWDER, AgentGoalProgress.freeze("拿到 3 火药")
                .requirements().get(0).itemId());
    }

    @Test
    public void startingInventoryDoesNotSatisfyGoal() {
        AgentGoalProgress.Report report = evaluate(contract(IRON, 10),
                counts(IRON, 10), counts(IRON, 10), List.of());
        assertTrue(report.verified());
        assertFalse(report.complete());
        assertEquals(0, report.confirmedTotal());
        assertEquals(10, report.items().get(0).remaining());
    }

    @Test
    public void partialProgressDoesNotComplete() {
        AgentGoalProgress.Report report = evaluate(contract(IRON, 10),
                counts(IRON, 0), counts(IRON, 3), List.of());
        assertFalse(report.complete());
        assertEquals(3, report.confirmedTotal());
        assertEquals(7, report.items().get(0).remaining());
    }

    @Test
    public void deliveringOnlyStartingStockDoesNotComplete() {
        AgentGoalProgress.Delivery delivery = new AgentGoalProgress.Delivery(
                "receipt-start", GOAL, OWNER, MAID, IRON, 1, true);
        AgentGoalProgress.Report report = evaluate(contract(IRON, 1),
                counts(IRON, 1), Map.of(), List.of(delivery));
        assertFalse(report.complete());
        assertEquals(0, report.confirmedTotal());
        assertEquals(1, report.items().get(0).delivered());
    }

    @Test
    public void duplicateEvidenceCountsAtMostOnce() {
        AgentGoalProgress.Delivery first = new AgentGoalProgress.Delivery(
                "receipt-1", GOAL, OWNER, MAID, IRON, 5, true);
        AgentGoalProgress.Delivery duplicate = new AgentGoalProgress.Delivery(
                "receipt-1", GOAL, OWNER, MAID, IRON, 5, true);
        AgentGoalProgress.Report report = evaluate(contract(IRON, 10),
                counts(IRON, 0), Map.of(), List.of(first, duplicate));
        assertFalse(report.complete());
        assertEquals(5, report.confirmedTotal());
        assertEquals(1, report.rejectedEvidence());
    }

    @Test
    public void wrongOwnerMaidGoalItemOrRemovalIsRejected() {
        AgentGoalProgress.Delivery wrongOwner = new AgentGoalProgress.Delivery(
                "receipt-owner", GOAL, UUID.randomUUID(), MAID, IRON, 5, true);
        AgentGoalProgress.Delivery wrongMaid = new AgentGoalProgress.Delivery(
                "receipt-maid", GOAL, OWNER, UUID.randomUUID(), IRON, 5, true);
        AgentGoalProgress.Delivery wrongGoal = new AgentGoalProgress.Delivery(
                "receipt-goal", "goal-other", OWNER, MAID, IRON, 5, true);
        AgentGoalProgress.Delivery wrongItem = new AgentGoalProgress.Delivery(
                "receipt-item", GOAL, OWNER, MAID, WHEAT, 5, true);
        AgentGoalProgress.Delivery notRemoved = new AgentGoalProgress.Delivery(
                "receipt-kept", GOAL, OWNER, MAID, IRON, 5, false);
        AgentGoalProgress.Report report = evaluate(contract(IRON, 10), counts(IRON, 0), Map.of(),
                List.of(wrongOwner, wrongMaid, wrongGoal, wrongItem, notRemoved));
        assertFalse(report.complete());
        assertEquals(0, report.confirmedTotal());
        assertEquals(5, report.rejectedEvidence());
    }

    @Test
    public void signedNetIncreaseCombinesCurrentStockAndVerifiedDelivery() {
        AgentGoalProgress.Delivery delivery = new AgentGoalProgress.Delivery(
                "receipt-real", GOAL, OWNER, MAID, IRON, 2, true);
        AgentGoalProgress.Report report = evaluate(contract(IRON, 3),
                counts(IRON, 1), counts(IRON, 2), List.of(delivery));
        assertTrue(report.complete());
        assertEquals(3, report.confirmedTotal());
        assertEquals(0, report.items().get(0).remaining());
    }

    @Test
    public void completionEvidenceSurvivesSavedDataRoundTripAndCancellationClearsIt() {
        AgentGoalProgress.Contract contract = contract(IRON, 3);
        AgentGoalProgress.Report completed = evaluate(contract, counts(IRON, 0),
                counts(IRON, 3), List.of());
        assertTrue(completed.complete());

        AgentGoal goal = AgentGoal.begin("goal-saved", OWNER, "stable-saved", MAID,
                ResourceKey.create(Registries.DIMENSION,
                        ResourceLocation.tryParse("minecraft:overworld")),
                "取得3铁锭", 100L, contract, AgentGoalProgress.Baseline.of(Map.of()));
        AgentGoal completedGoal = goal.withCompletion(completed.items(), "requirements_met", 200L);
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(completedGoal);
        CompoundTag tag = data.save(new CompoundTag(), null);
        AgentGoal reread = AgentGoalSavedData.load(tag, null).get(MAID);

        assertNotNull(reread);
        assertEquals(AgentGoal.Status.COMPLETED, reread.status());
        AgentGoalProgress.Report rereadReport =
                AgentGoalProgress.completedReport(reread.contract(), reread.completionEvidence());
        assertTrue(rereadReport.complete());
        assertEquals(3, rereadReport.confirmedTotal());

        AgentGoal cancelled = completedGoal.withStatus(
                AgentGoal.Status.CANCELLED, "goal_cancelled", 300L);
        assertTrue(cancelled.completionEvidence().isEmpty());
    }

    @Test
    public void completionEvidenceStaysStableAndTerminalEvidenceNeverCompletes() {
        AgentGoalProgress.Contract contract = contract(IRON, 3);
        AgentGoalProgress.Report completed = evaluate(contract, counts(IRON, 0),
                counts(IRON, 3), List.of());
        assertTrue(completed.complete());

        AgentGoalProgress.Report reread =
                AgentGoalProgress.completedReport(contract, completed.items());
        assertTrue(reread.verified());
        assertTrue(reread.complete());
        assertEquals(3, reread.confirmedTotal());
        assertEquals(3, reread.items().get(0).currentCount());

        AgentGoalProgress.Report terminal = AgentGoalProgress.terminalReport(contract);
        assertFalse(terminal.complete());
        assertEquals(0, terminal.confirmedTotal());

        AgentGoalProgress.Report missing =
                AgentGoalProgress.completedReport(contract, List.of());
        assertFalse(missing.complete());
        assertEquals("completion_evidence_missing", missing.reason());
    }
}
