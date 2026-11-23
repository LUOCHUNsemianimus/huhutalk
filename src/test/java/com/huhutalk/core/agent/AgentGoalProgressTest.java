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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 目标契约与只读对账的纯 Java 边界：完整子句冻结、规范数量、起始库存不计数、
 * 只交付起始库存不完成、重复/错误证据最多计一次，以及完成证据的稳定回读。
 */
public class AgentGoalProgressTest {
    @Test
    public void trustsOnlyTheSingleMilkBucketContractForTheMilkAdapter() {
        assertTrue(AgentAnimalAction.isMilkGoal(AgentGoalProgress.freeze("帮我获取1桶牛奶")));
        assertFalse(AgentAnimalAction.isMilkGoal(AgentGoalProgress.freeze("帮我获取2桶牛奶")));
        assertFalse(AgentAnimalAction.isMilkGoal(AgentGoalProgress.freeze("帮我获取1个铁锭")));
    }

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
    public void orderOriginIsFrozenAndSurvivesReplacementAndReload() {
        var mutable = new net.minecraft.core.BlockPos.MutableBlockPos(-50, 80, 100);
        var origin = new AgentGoal.Origin(net.minecraft.world.level.Level.OVERWORLD, mutable);
        AgentGoal first = AgentGoal.begin("first", OWNER, "stable", MAID,
                net.minecraft.world.level.Level.OVERWORLD, "iron", 1L,
                contract(IRON, 1), AgentGoalProgress.Baseline.of(Map.of()), origin);
        mutable.set(0, 0, 0);
        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(first.withStatus(AgentGoal.Status.CANCELLED, "cancelled", 2L));
        AgentGoal restored = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null).get(MAID);
        assertEquals(new net.minecraft.core.BlockPos(-50, 80, 100), restored.origin().position());
        AgentGoal second = AgentGoal.begin("second", OWNER, "stable", MAID,
                net.minecraft.world.level.Level.OVERWORLD, "iron", 3L,
                contract(IRON, 1), AgentGoalProgress.Baseline.of(Map.of()),
                new AgentGoal.Origin(net.minecraft.world.level.Level.OVERWORLD, new net.minecraft.core.BlockPos(90, 70, 90)));
        data.put(second);
        assertEquals(second.origin(), AgentGoalSavedData.load(data.save(new CompoundTag(), null), null).get(MAID).origin());
        AgentGoal legacy = AgentGoal.begin("legacy", OWNER, "stable", MAID,
                net.minecraft.world.level.Level.OVERWORLD, "iron", 4L,
                contract(IRON, 1), AgentGoalProgress.Baseline.of(Map.of()));
        data.put(legacy);
        assertNull(AgentGoalSavedData.load(data.save(new CompoundTag(), null), null).get(MAID).origin());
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
    public void activeGoalReachedCountsNeverDisplayAsCompleted() {
        AgentGoalProgress.Report reached = evaluate(contract(IRON, 3),
                counts(IRON, 0), counts(IRON, 3), List.of());
        assertTrue(reached.complete());

        AgentGoalProgress.Report pending = AgentGoalProgress.pendingVerification(reached);
        assertTrue(pending.verified());
        assertFalse(pending.complete());
        assertEquals(AgentGoalProgress.STAGE_VERIFYING, pending.stage());
        assertEquals("requirements_reached_pending_verification", pending.reason());
        // 数量事实保留，但整体完成只能由服务端冻结证据后给出。
        assertEquals(3, pending.confirmedTotal());
        assertEquals(3, pending.items().get(0).currentCount());
        assertEquals(0, pending.items().get(0).remaining());
    }

    @Test
    public void incompleteProgressIsUnchangedByPendingVerificationDisplay() {
        AgentGoalProgress.Report partial = evaluate(contract(IRON, 10),
                counts(IRON, 0), counts(IRON, 3), List.of());
        AgentGoalProgress.Report pending = AgentGoalProgress.pendingVerification(partial);
        assertFalse(pending.complete());
        assertEquals(AgentGoalProgress.STAGE_COLLECTING, pending.stage());
        assertEquals(partial, pending);
        assertNull(AgentGoalProgress.pendingVerification(null));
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

    @Test
    public void planningBudgetSurvivesCancellationAndSavedDataRoundTrip() {
        AgentGoalProgress.Contract contract = contract(IRON, 1);
        AgentGoal goal = AgentGoal.begin("goal-budget", OWNER, "stable-budget", MAID,
                ResourceKey.create(Registries.DIMENSION,
                        ResourceLocation.tryParse("minecraft:overworld")),
                "取得1铁锭", 100L, contract, AgentGoalProgress.Baseline.of(Map.of()))
                .withPlanningBudget(new AgentFirstIngotBudget.Progress(45,
                        java.util.Set.of(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE,
                                AgentFirstIngotBudget.Milestone.FURNACE)));
        AgentGoal cancelled = goal.withStatus(AgentGoal.Status.CANCELLED,
                "goal_cancelled", 200L);

        AgentGoalSavedData data = new AgentGoalSavedData();
        data.put(cancelled);
        AgentGoal reread = AgentGoalSavedData.load(data.save(new CompoundTag(), null), null)
                .get(MAID);
        assertNotNull(reread);
        assertEquals(AgentGoal.Status.CANCELLED, reread.status());
        assertEquals("取消回调不得重置同一目标用量", 45, reread.planningBudget().used());
        assertEquals("已认领里程碑不得因取消回落", 80, reread.planningBudget().limit());
        assertTrue(reread.planningBudget().claimed()
                .contains(AgentFirstIngotBudget.Milestone.WOODEN_PICKAXE));
        assertTrue(reread.planningBudget().claimed()
                .contains(AgentFirstIngotBudget.Milestone.FURNACE));
    }

    @Test
    public void navigationDispositionBindsCurrentGoalBeforeInvalidation() {
        // 旧代次动作一律只结束自己，即使目标已到期或维度/实体暂时不可用。
        assertEquals(AgentGoalService.NavigationDisposition.STALE,
                AgentGoalService.navigationDisposition(false, true, true, null));
        assertEquals(AgentGoalService.NavigationDisposition.STALE,
                AgentGoalService.navigationDisposition(false, false, false, "goal_expired"));

        // 当前目标遇到维度/实体暂时不可用或临时在线/手机状态时保留目标。
        assertEquals(AgentGoalService.NavigationDisposition.TEMPORARY_UNAVAILABLE,
                AgentGoalService.navigationDisposition(true, false, false, null));
        assertEquals(AgentGoalService.NavigationDisposition.TEMPORARY_UNAVAILABLE,
                AgentGoalService.navigationDisposition(true, true, false, null));
        assertEquals(AgentGoalService.NavigationDisposition.TEMPORARY_UNAVAILABLE,
                AgentGoalService.navigationDisposition(true, true, true, "owner_unavailable"));
        assertEquals(AgentGoalService.NavigationDisposition.TEMPORARY_UNAVAILABLE,
                AgentGoalService.navigationDisposition(true, true, true, "phone_unavailable"));
        assertEquals(AgentGoalService.NavigationDisposition.TEMPORARY_UNAVAILABLE,
                AgentGoalService.navigationDisposition(true, true, true, "dimension_mismatch"));

        // 已确认的归属/身份失效与到期才进入持久终态。
        assertEquals(AgentGoalService.NavigationDisposition.PERMANENT_INVALIDATION,
                AgentGoalService.navigationDisposition(true, true, true, "owner_changed"));
        assertEquals(AgentGoalService.NavigationDisposition.PERMANENT_INVALIDATION,
                AgentGoalService.navigationDisposition(true, true, true, "stable_id_mismatch"));
        assertEquals(AgentGoalService.NavigationDisposition.PERMANENT_INVALIDATION,
                AgentGoalService.navigationDisposition(true, true, true, "entity_mismatch"));
        assertEquals(AgentGoalService.NavigationDisposition.EXPIRED,
                AgentGoalService.navigationDisposition(true, true, true, "goal_expired"));
        assertEquals(AgentGoalService.NavigationDisposition.TERMINAL_GOAL,
                AgentGoalService.navigationDisposition(true, true, true, "goal_not_active"));
        assertEquals(AgentGoalService.NavigationDisposition.CURRENT,
                AgentGoalService.navigationDisposition(true, true, true, null));
    }

    @Test
    public void terminalExpiryAndInvalidationSurviveSameProcessRoundTrip() {
        AgentGoalProgress.Contract contract = contract(IRON, 3);
        AgentGoal goal = AgentGoal.begin("goal-terminal", OWNER, "stable-terminal", MAID,
                ResourceKey.create(Registries.DIMENSION,
                        ResourceLocation.tryParse("minecraft:overworld")),
                "取得3铁锭", 100L, contract, AgentGoalProgress.Baseline.of(Map.of()));

        AgentGoal expired = goal.withStatus(AgentGoal.Status.EXPIRED, "goal_expired", 200L);
        AgentGoalSavedData expiredData = new AgentGoalSavedData();
        expiredData.put(expired);
        AgentGoal rereadExpired = AgentGoalSavedData.load(
                expiredData.save(new CompoundTag(), null), null).get(MAID);
        assertNotNull(rereadExpired);
        assertEquals(AgentGoal.Status.EXPIRED, rereadExpired.status());
        assertEquals("goal_expired", rereadExpired.statusReason());
        assertEquals(200L, rereadExpired.endedGameTime());
        assertTrue(rereadExpired.status().terminal());

        AgentGoal invalidated = goal.withStatus(
                AgentGoal.Status.INVALIDATED, "owner_changed", 300L);
        AgentGoalSavedData invalidatedData = new AgentGoalSavedData();
        invalidatedData.put(invalidated);
        AgentGoal rereadInvalidated = AgentGoalSavedData.load(
                invalidatedData.save(new CompoundTag(), null), null).get(MAID);
        assertNotNull(rereadInvalidated);
        assertEquals(AgentGoal.Status.INVALIDATED, rereadInvalidated.status());
        assertEquals("owner_changed", rereadInvalidated.statusReason());
        assertEquals(300L, rereadInvalidated.endedGameTime());
        assertTrue(rereadInvalidated.status().terminal());
    }
}
