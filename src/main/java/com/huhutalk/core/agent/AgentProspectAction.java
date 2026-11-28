package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 首铁目标的有界真实探挖阶梯。
 *
 * <p>只有服务端当轮重新计算出的少量“可见、安全、紧邻水平一步”候选可以被模型选择。
 * 第一个候选一旦真实破坏，入口与水平方向立即固定；此后只能沿着同一方向、从上一条已开
 * 台阶继续。每个阶梯单元先清前侧当前可见的头部挡块，再清脚部台阶，最多两块，且逐格
 * 重新执行 {@link AgentProspectGuard}；破坏、掉落、拾取和主手耐久全部复用
 * {@link AgentResourceAction#breakAndCollect} 的单块真实路径，不直接发放物品、不透视、
 * 不扫描隐藏矿物。</p>
 *
 * <p>总预算、入口、方向和已开台阶由 {@link AgentProspectStair.State} 按目标保存；女仆没有
 * 实际走到最新台阶之前不会再产生下一段挖掘候选，只给出回到入口/最新台阶的导航建议。
 * 露铁、设施、液体、落块、深坑、未知来源或任何守卫拒绝都会在真实回执后停止。</p>
 */
final class AgentProspectAction {

    /** 每个阶梯单元最多先清头部挡块、再清脚部台阶。 */
    static final int MAX_BLOCKS_PER_ACTION = AgentProspectStair.MAX_BLOCKS_PER_UNIT;
    /** 单目标探挖总预算（块）；等待、取消或重规划都不能重置它。 */
    static final int MAX_TOTAL_BLOCKS = AgentProspectStair.MAX_TOTAL_BLOCKS;
    /** 观察中最多展示的候选数。 */
    static final int MAX_CANDIDATES = 3;
    /** 单轮最多执行守卫检查的候选数，控制观察成本。 */
    static final int MAX_CANDIDATE_CHECKS = 8;
    private static final String COBBLESTONE = "minecraft:cobblestone";
    private static final String STONE = "minecraft:stone";
    private static final String DEEPSLATE = "minecraft:deepslate";
    private static final String COBBLED_DEEPSLATE = "minecraft:cobbled_deepslate";

    private AgentProspectAction() {
    }

    /** One guarded natural block, using the same tool and collection path as prospecting. */
    static AgentResourceAction.Outcome clearanceRecovery(ServerLevel level, EntityMaid maid,
                                                          AgentGoal goal, BlockPos target) {
        String rejection = clearanceRecoveryRejection(level, maid, goal, target);
        if (rejection != null) return AgentResourceAction.Outcome.fail(rejection, goal.id());
        var equipped = equipClearanceTool(maid, goal, loadedState(level, target));
        if (equipped != null) return equipped;
        rejection = clearanceRecoveryRejection(level, maid, goal, target);
        BlockState original = loadedState(level, target);
        if (rejection != null) return AgentResourceAction.Outcome.fail(rejection, goal.id());
        if (!suitableTool(maid.getMainHandItem(), original)) return AgentResourceAction.Outcome.fail("wrong_tool", goal.id());
        return AgentResourceAction.breakAndCollect(level, maid, goal, target, original, maid.getMainHandItem(),
                "prospected", null, SEMANTICS).outcome();
    }

    static boolean canConsiderOrdinaryClearance(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        BlockState state = loadedState(level, target);
        if (state == null || !isProspectableMaterial(state)
                || maid.getEyePosition().distanceToSqr(target.getCenter()) > AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                || !AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target)
                || !AgentProspectGuard.check(level, maid, goal, target).allowed()) return false;
        return suitableTool(maid.getMainHandItem(), state) || clearanceToolId(maid, state) != null;
    }

    static AgentResourceAction.Outcome ordinaryClearance(ServerLevel level, EntityMaid maid,
                                                          AgentGoal goal, BlockPos target) {
        AgentProspectGuard.Decision guard = AgentProspectGuard.check(level, maid, goal, target);
        if (!guard.allowed()) return AgentResourceAction.Outcome.fail("guard:" + guard.reason(), goal.id());
        BlockState original = loadedState(level, target);
        if (original == null || original.isAir() || !isProspectableMaterial(original))
            return AgentResourceAction.Outcome.fail("target_not_natural_whitelist", goal.id());
        var equipped = equipClearanceTool(maid, goal, original);
        if (equipped != null) return equipped;
        guard = AgentProspectGuard.check(level, maid, goal, target);
        if (!guard.allowed()) return AgentResourceAction.Outcome.fail("guard:" + guard.reason(), goal.id());
        BlockState current = loadedState(level, target);
        if (!original.equals(current) || !suitableTool(maid.getMainHandItem(), current))
            return AgentResourceAction.Outcome.fail("wrong_tool", goal.id());
        return AgentResourceAction.breakAndCollect(level, maid, goal, target, current, maid.getMainHandItem(),
                "prospected", null, "ordinary navigation clears at most one block; landing and retry have separate receipts").outcome();
    }

    static String clearanceRecoveryRejection(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        if (level != null && AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target))
            return "route_support_protected";
        AgentProspectGuard.Decision guard = AgentProspectGuard.checkClearance(level, maid, goal, target, target.below(2));
        if (!guard.allowed()) return "guard:" + guard.reason();
        BlockState original = loadedState(level, target);
        if (original == null || original.isAir() || !isProspectableMaterial(original)) return "target_not_natural_whitelist";
        if (!suitableTool(maid.getMainHandItem(), original) && clearanceToolId(maid, original) == null) return "wrong_tool";
        return null;
    }

    private static boolean suitableTool(ItemStack tool, BlockState state) {
        return state != null && !tool.isEmpty() && tool.getDestroySpeed(state) > 1.0F
                && (!state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state));
    }

    private static String clearanceToolId(EntityMaid maid, BlockState state) {
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return null;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (!suitableTool(stack, state)) continue;
            var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            // equip selects the first matching ID, so inspect that exact slot.
            if (AgentResourceAction.findItemSlot(inventory, id) == slot
                    && suitableTool(inventory.extractItem(slot, 1, true), state)) return id.toString();
        }
        return null;
    }

    private static AgentResourceAction.Outcome equipClearanceTool(EntityMaid maid, AgentGoal goal, BlockState state) {
        if (suitableTool(maid.getMainHandItem(), state)) return null;
        String item = clearanceToolId(maid, state);
        if (item == null) return AgentResourceAction.Outcome.fail("wrong_tool", goal.id());
        var outcome = AgentResourceAction.equip(maid, goal, item);
        return outcome.ok() ? null : outcome;
    }

    /** 一个真实候选：第一块要挖的格、清空后的下一站位，以及唯一水平方向。 */
    record Candidate(BlockPos target, BlockPos stand, Direction direction) {
    }

    /**
     * 本轮观察/执行共享的候选结论；拒绝只给稳定原因，不泄露方块名称或隐藏矿物。
     * {@code returnStand} 非空表示女仆离开了固定阶梯，应先走回该已开站位再继续。
     */
    record Offer(boolean available, String reason, List<Candidate> candidates,
                 int used, int max, int remaining, BlockPos returnStand,
                 AgentProspectStair.State stair) {
        Offer {
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }

        Offer(boolean available, String reason, List<Candidate> candidates,
              int used, int max, int remaining) {
            this(available, reason, candidates, used, max, remaining, null, null);
        }

        Offer(boolean available, String reason, List<Candidate> candidates,
              int used, int max, int remaining, BlockPos returnStand) {
            this(available, reason, candidates, used, max, remaining, returnStand, null);
        }

        String toJson() {
            StringBuilder json = new StringBuilder(768);
            json.append("{\"status\":\"").append(available ? "available" : "unavailable")
                    .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason))
                    .append("\",\"budget\":{\"used\":").append(used)
                    .append(",\"max\":").append(max)
                    .append(",\"remaining\":").append(remaining)
                    .append("},\"max_blocks_per_action\":").append(MAX_BLOCKS_PER_ACTION)
                    .append(",\"stair\":")
                    .append(stair == null ? "{\"started\":false}" : stair.toJson())
                    .append(",\"return_stand\":")
                    .append(returnStand == null ? "null" : positionJson(returnStand))
                    .append(",\"candidates\":[");
            for (int index = 0; index < candidates.size(); index++) {
                if (index > 0) {
                    json.append(',');
                }
                Candidate candidate = candidates.get(index);
                json.append("{\"x\":").append(candidate.target().getX())
                        .append(",\"y\":").append(candidate.target().getY())
                        .append(",\"z\":").append(candidate.target().getZ())
                        .append(",\"stand\":{\"x\":").append(candidate.stand().getX())
                        .append(",\"y\":").append(candidate.stand().getY())
                        .append(",\"z\":").append(candidate.stand().getZ())
                        .append("}}");
            }
            json.append("],\"sample_semantics\":\"one connected staircase per first-iron goal; ")
                    .append("a blocked direction can turn from the last confirmed stand; each offered unit opens at most two visible natural ")
                    .append("whitelist blocks (front head block first, then the foot step); the model ")
                    .append("must pick one offered candidate; after a real break the maid must actually ")
                    .append("walk to next_stand before another unit is offered; hidden or occluded ")
                    .append("resources are never listed; every dig is rechecked by the server guard ")
                    .append("and uses real drops, pickup, and main-hand durability; total real breaks ")
                    .append("are capped at ").append(MAX_TOTAL_BLOCKS)
                    .append(" per goal and survive reload\"}");
            return json.toString();
        }
    }

    /** 结果回执；{@code blocksUsed} 是真实破坏成功的格数。 */
    record Result(boolean ok, String reason, String json, int blocksUsed,
                  AgentProspectStair.State state) {

        static Result fail(String reason, String goalId, AgentProspectStair.State state) {
            AgentProspectStair.State safe = state == null
                    ? AgentProspectStair.State.fresh(goalId) : state;
            return new Result(false, reason, failureJson(goalId, reason, safe), 0, safe);
        }
    }

    /**
     * 当轮可用的探挖候选。只有已核验的单铁锭目标、仍有缺口、当前有采石工具、木料链不欠料、
     * 且没有可直接采的当前资源时才产生候选。第一个候选决定入口/方向；之后只沿同一方向，
     * 且必须在女仆真正走到最新台阶后才会给出下一段。
     */
    static Offer offer(ServerLevel level, EntityMaid maid, AgentGoal goal,
                       AgentGoalProgress.Report report,
                       AgentFirstIngotPrerequisites.Result prerequisites,
                       AgentOreObservation.ResourceScan scan, AgentProspectStair.State stair) {
        return offer(level, maid, goal, report, prerequisites, scan, stair, null, null);
    }

    static Offer offer(ServerLevel level, EntityMaid maid, AgentGoal goal,
                       AgentGoalProgress.Report report,
                       AgentFirstIngotPrerequisites.Result prerequisites,
                       AgentOreObservation.ResourceScan scan, AgentProspectStair.State stair,
                       List<BlockPos> caveStands) {
        return offer(level, maid, goal, report, prerequisites, scan, stair, caveStands, null);
    }

    static Offer offer(ServerLevel level, EntityMaid maid, AgentGoal goal,
                       AgentGoalProgress.Report report,
                       AgentFirstIngotPrerequisites.Result prerequisites,
                       AgentOreObservation.ResourceScan scan, AgentProspectStair.State stair,
                       List<BlockPos> caveStands, BlockPos shaft) {
        int max = MAX_TOTAL_BLOCKS;
        AgentProspectStair.State state = stair == null || goal == null
                || !goal.id().equals(stair.goalId())
                ? AgentProspectStair.State.fresh(goal == null ? null : goal.id()) : stair;
        int used = state.used();
        int remaining = state.remaining();
        if (level == null || maid == null || goal == null || report == null
                || prerequisites == null || scan == null) {
            return unavailable("facts_unavailable", state);
        }
        if (goal.status().terminal()) {
            return unavailable("goal_not_active", state);
        }
        BlockPos maidPos = maid.blockPosition();
        AgentResourceMemory.State memory = AgentGoalService.resourceMemoryFor(maid, goal);
        if (state.started() && state.stopped()
                && (!state.mayTryOtherDirection() || !maidPos.equals(state.frontStand()))) {
            return retreatOffer(level, state, memory, maidPos, "stair_stopped:" + state.stoppedReason());
        }
        AgentProspectGuard.Decision surface = AgentProspectGuard.surfaceCheck(
                goal.origin(), level.dimension(), maid.blockPosition());
        boolean canRelocate = state.surfaceSearchFinished() && !state.started()
                && "order_surface_protected".equals(surface.reason());
        if (!surface.allowed() && !canRelocate) return unavailable(surface.reason(), state);
        boolean qualified = state.surfaceSearchFinished() || AgentDecisionLoop.prospectQualified(level.getServer(), maid.getUUID(),
                goal.id(), level.dimension().location().toString());
        if (!qualified) return unavailable("scout_observation_required", state);
        boolean ironPhase = prerequisites.hasIronPickaxe();
        AgentResourceAction.Kind needed = ironPhase
                ? AgentResourceAction.Kind.IRON_ORE : AgentResourceAction.Kind.STONE;
        BlockPos reachable = AgentGoalService.reachableResourceTarget(maid, goal, needed, scan);
        int stoneMaterials = countStoneMaterials(prerequisites.inventory());
        boolean exposedIron = ironExposed(scan);
        String reason = ineligibleReason(prerequisites.applicable(),
                prerequisites.contractVerified(), report.complete(), prerequisites.remaining(),
                prerequisites.hasStoneCapablePickaxe(), ironPhase, prerequisites.hasRawIron(),
                prerequisites.woodChain().needsWood(), stoneMaterials, reachable != null,
                state.started() ? Math.max(1, remaining) : remaining, exposedIron);
        if (reason != null) {
            return unavailable(reason, state);
        }
        List<BlockPos> caves = caveStands == null
                ? AgentCaveObservation.scan(level, maid.blockPosition(), maid.getEyePosition(), state) : caveStands;
        boolean naturalEntrance = caves.stream().anyMatch(pos -> AgentCaveObservation.isNaturalCandidate(pos, state)
                && !memory.isFailed(pos, maid.blockPosition()));
        if (naturalEntrance && (!state.started() || !maidPos.equals(state.frontStand()))) {
            return unavailable("natural_entrance_available", state);
        }
        if (!state.started() && (state.used() > 0 || state.stopped())) {
            // 旧版/损坏记录已经花掉破坏额度但没有可靠入口：不得当作全新阶梯在其他地方
            // 重新开坑，保守停止并保留已用块数。
            return unavailable("prospect_history_unknown", state);
        }
        if (!surface.allowed()) return unavailable(surface.reason(), state);

        if (state.started() && (state.remainingSlots() == 0 || remaining == 0)) {
            if (naturalEntrance) return unavailable("natural_entrance_available", state);
            return retreatOffer(level, state, memory, maidPos,
                    remaining == 0 ? "prospect_budget_exhausted" : "stair_landing_limit");
        }

        if (!state.started()) {
            List<Candidate> candidates = startCandidates(level, maid, goal, maidPos, state);
            if (shaft != null) candidates = rankShaftCandidates(candidates, maidPos, shaft, state.direction());
            if (candidates.isEmpty()) {
                return unavailable("no_safe_opening", state);
            }
            return new Offer(true, "", candidates, used, max, remaining, null, state);
        }

        BlockPos front = state.frontStand();
        if (front == null || !front.equals(maidPos)) {
            return returnOffer(state, memory, maidPos);
        }
        Candidate next = shaft == null ? nextCandidate(level, maid, goal, front, state)
                : nextShaftCandidate(level, maid, goal, front, state, shaft);
        if (next == null) {
            return retreatOffer(level, state, memory, maidPos, "stair_blocked");
        }
        if (naturalEntrance) return new Offer(false, "natural_entrance_available", List.of(next),
                used, max, remaining, null, state);
        return new Offer(true, "", List.of(next), used, max, remaining, null, state);
    }

    private static Offer retreatOffer(ServerLevel level, AgentProspectStair.State state,
                                      AgentResourceMemory.State memory, BlockPos feet, String reason) {
        return retreatOffer(state, memory, feet, reason, pos -> AgentScoutObservation.isUsableStand(level, pos));
    }

    static Offer retreatOffer(AgentProspectStair.State state, AgentResourceMemory.State memory,
                              BlockPos feet, String reason, java.util.function.Predicate<BlockPos> usable) {
        BlockPos previous = state.previousStand(feet);
        if (previous != null && usable.test(previous) && (memory == null || !memory.isFailed(previous, feet))) {
            return new Offer(false, reason, List.of(), state.used(), MAX_TOTAL_BLOCKS, state.remaining(),
                    previous, state);
        }
        return unavailable(feet.equals(state.entrance()) ? "stair_blocked_at_entrance" : reason, state);
    }

    static Offer yieldedOffer(Offer offer, AgentProspectStair.State stair, AgentResourceMemory.State memory,
                              BlockPos feet, boolean grounded, java.util.function.Predicate<BlockPos> usable) {
        if (stair == null || feet == null || !("return_to_stair".equals(offer.reason())
                || "return_stand_recently_failed".equals(offer.reason())
                || "stair_blocked".equals(offer.reason()))) return offer;
        boolean confirmed = !stair.pendingLanding() || !feet.equals(stair.nextStand());
        return retreatOffer(stair, memory, feet, "stair_yielded",
                pos -> grounded && confirmed && usable.test(pos));
    }

    static Offer returnOffer(AgentProspectStair.State state, AgentResourceMemory.State memory,
                             BlockPos maidPos) {
        if (state.stopped()) return unavailable("stair_stopped:" + state.stoppedReason(), state);
        BlockPos stand = state.returnStand(maidPos);
        boolean failed = memory != null && memory.isFailed(stand, maidPos);
        return new Offer(false, failed ? "return_stand_recently_failed" : "return_to_stair",
                List.of(), state.used(), MAX_TOTAL_BLOCKS, state.remaining(),
                failed ? null : stand, state);
    }

    private static Offer unavailable(String reason, AgentProspectStair.State state) {
        return new Offer(false, reason, List.of(), state.used(), MAX_TOTAL_BLOCKS,
                state.remaining(), null, state);
    }

    /**
     * 纯准入判据，便于离线测试。{@code reachableNeeded} 表示当前阶段真正需要的资源
     * 已经有一个可直接采的可见目标；有它时普通 gather 才是正确动作。
     */
    static String ineligibleReason(boolean applicable, boolean contractVerified, boolean complete,
                                   int remaining, boolean hasStoneCapablePickaxe,
                                   boolean hasIronPickaxe, boolean hasRawIron,
                                   boolean woodNeeded, int stoneMaterials,
                                   boolean reachableNeeded, int budgetRemaining) {
        return ineligibleReason(applicable, contractVerified, complete, remaining,
                hasStoneCapablePickaxe, hasIronPickaxe, hasRawIron, woodNeeded, stoneMaterials,
                reachableNeeded, budgetRemaining, false);
    }

    /**
     * 任一阶段只要当前视野真的确认了露铁，就先停探挖；木镐阶段也不能因为暂时缺镐而继续
     * 在别处开挖。普通采石/采集不受影响，仍由各自动作复核。
     */
    static String ineligibleReason(boolean applicable, boolean contractVerified, boolean complete,
                                   int remaining, boolean hasStoneCapablePickaxe,
                                   boolean hasIronPickaxe, boolean hasRawIron,
                                   boolean woodNeeded, int stoneMaterials,
                                   boolean reachableNeeded, int budgetRemaining,
                                   boolean exposedIron) {
        if (!applicable || !contractVerified) {
            return "not_first_ingot_goal";
        }
        if (complete || remaining <= 0) {
            return "goal_complete";
        }
        if (exposedIron) {
            return "iron_exposed";
        }
        if (!hasStoneCapablePickaxe) {
            return "pickaxe_required";
        }
        if (budgetRemaining <= 0) {
            return "prospect_budget_exhausted";
        }
        if (hasIronPickaxe) {
            return hasRawIron ? "raw_iron_available"
                    : reachableNeeded ? "direct_iron_available" : null;
        }
        if (stoneMaterials >= 3) {
            return "stone_available_for_pickaxe";
        }
        return reachableNeeded ? "direct_stone_available" : null;
    }

    /**
     * 第一段阶梯候选：只从女仆当前站位的四个紧邻水平方向生成。每个候选先验证头部与脚部
     * 几何，再把“第一块要挖的格”交给模型；模型选择后入口和方向才固定。
     */
    static boolean canStartAtShaft(ServerLevel level, EntityMaid maid, AgentGoal goal) {
        BlockPos feet = maid.blockPosition();
        var stair = goal.prospectStair();
        return !stair.started() && !stair.stopped()
                && AgentProspectGuard.surfaceCheck(goal.origin(), level.dimension(), feet).allowed()
                && !startCandidates(level, maid, goal, feet, stair).isEmpty();
    }

    private static List<Candidate> startCandidates(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                                   BlockPos front,
                                                   AgentProspectStair.State state) {
        List<Candidate> accepted = new ArrayList<>(MAX_CANDIDATES);
        BlockPos shaft = AgentCaveObservation.adjacentShaft(level, front, maid.getEyePosition(), state);
        int checks = 0;
        for (int drop : new int[]{-1, 0}) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                if (checks >= MAX_CANDIDATE_CHECKS || shaft == null && accepted.size() >= MAX_CANDIDATES) {
                    return List.copyOf(accepted);
                }
                checks++;
                Candidate candidate = unitCandidate(level, maid, goal, front, direction, drop, state);
                if (candidate != null) {
                    accepted.add(candidate);
                }
            }
        }
        accepted.sort(Comparator
                .comparingInt((Candidate candidate) -> candidate.stand().getY())
                .thenComparingDouble(candidate -> shaft == null ? 0.0 : candidate.stand().distSqr(shaft))
                .thenComparingDouble(candidate -> maid.getEyePosition().distanceToSqr(
                        Vec3.atCenterOf(candidate.target())))
                .thenComparing(candidate -> candidate.target().asLong()));
        return List.copyOf(accepted.subList(0, Math.min(accepted.size(), MAX_CANDIDATES)));
    }

    private static Candidate nextShaftCandidate(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                                BlockPos front, AgentProspectStair.State state, BlockPos shaft) {
        List<Candidate> candidates = new ArrayList<>();
        for (int drop : new int[]{-1, 0}) for (Direction direction : Direction.Plane.HORIZONTAL) {
            Candidate candidate = unitCandidate(level, maid, goal, front, direction, drop, state);
            if (candidate != null) candidates.add(candidate);
        }
        List<Candidate> ranked = rankShaftCandidates(candidates, front, shaft, state.direction());
        return ranked.isEmpty() ? null : ranked.getFirst();
    }

    static List<Candidate> rankShaftCandidates(List<Candidate> candidates, BlockPos front,
                                                        BlockPos shaft, Direction heading) {
        var ranked = new ArrayList<>(candidates);
        int currentDistance = Math.abs(front.getX() - shaft.getX()) + Math.abs(front.getZ() - shaft.getZ());
        ranked.sort(Comparator.comparingInt((Candidate c) ->
                        Math.abs(c.stand().getX() - shaft.getX()) + Math.abs(c.stand().getZ() - shaft.getZ())
                                > currentDistance ? 1 : 0)
                .thenComparingInt(c -> c.stand().getY())
                .thenComparingInt(c -> Math.abs(c.stand().getX() - shaft.getX())
                        + Math.abs(c.stand().getZ() - shaft.getZ()))
                .thenComparingInt(c -> -(c.direction().getStepX() * Integer.signum(shaft.getX() - front.getX())
                        + c.direction().getStepZ() * Integer.signum(shaft.getZ() - front.getZ())))
                .thenComparingInt(c -> c.direction() == heading ? 0 : 1)
                .thenComparingLong(c -> c.target().asLong()));
        return List.copyOf(ranked);
    }

    enum Rejection { NONE, GEOMETRY, UNLOADED, MATERIAL, SUPPORT, BUDGET, REACH_OR_SIGHT, GUARD }
    record UnitResult(Candidate candidate, Rejection rejection) { }

    static UnitResult firstAllowed(UnitResult downward, UnitResult horizontal) {
        return downward.candidate() != null ? downward : horizontal;
    }

    /** Try a connected turn only when neither straight continuation is usable. */
    private static Candidate nextCandidate(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos front,
                                           AgentProspectStair.State state) {
        UnitResult down = evaluateUnit(level, maid, goal, front, state.direction(), -1, state);
        if (down.candidate() != null) return down.candidate();
        UnitResult flat = evaluateUnit(level, maid, goal, front, state.direction(), 0, state);
        if (flat.candidate() != null) return flat.candidate();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            if (direction == state.direction()) continue;
            UnitResult otherDown = evaluateUnit(level, maid, goal, front, direction, -1, state);
            if (otherDown.candidate() != null) return otherDown.candidate();
            UnitResult otherFlat = evaluateUnit(level, maid, goal, front, direction, 0, state);
            if (otherFlat.candidate() != null) return otherFlat.candidate();
        }
        return null;
    }

    /**
     * 验证一个阶梯单元并返回“第一块要挖的格”。脚部必须是可破坏的自然土石；头部可以是
     * 空气，或同样属于自然白名单、且会被先清掉；脚部下方必须真实可站立。是否真的要破坏
     * 头部/脚部仍由执行时的逐块守卫、视线、触及和工具判断。
     */
    private static Candidate unitCandidate(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos front,
                                           Direction direction, int drop,
                                           AgentProspectStair.State state) {
        return evaluateUnit(level, maid, goal, front, direction, drop, state).candidate();
    }

    private static UnitResult evaluateUnit(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos front,
                                           Direction direction, int drop, AgentProspectStair.State state) {
        if (direction == null || (drop != 0 && drop != -1)) {
            return new UnitResult(null, Rejection.GEOMETRY);
        }
        BlockPos horizontal = front.relative(direction);
        BlockPos stand = drop == -1 ? horizontal.below() : horizontal;
        BlockPos head = stand.above();
        if (stand.equals(state.entrance()) || state.steps().contains(stand)
                || state.steps().contains(head) || head.equals(state.entrance())
                || state.abandonedStands().contains(stand) || state.abandonedStands().contains(head)
                || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), stand)
                || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), head))
            return new UnitResult(null, Rejection.GEOMETRY);
        if (!AgentProspectStair.isNextStep(front, stand, direction)
                || !level.isInWorldBounds(stand) || !level.getWorldBorder().isWithinBounds(stand)
                || !level.isInWorldBounds(head) || !level.getWorldBorder().isWithinBounds(head)) {
            return new UnitResult(null, Rejection.GEOMETRY);
        }
        BlockState standState = loadedState(level, stand);
        BlockState headState = loadedState(level, head);
        if (standState == null || headState == null)
            return new UnitResult(null, Rejection.UNLOADED);
        if (standState.isAir() || !isProspectableMaterial(standState)
                || (!headState.isAir() && !isProspectableMaterial(headState))) {
            return new UnitResult(null, Rejection.MATERIAL);
        }
        if (loadedState(level, stand.below()) == null) return new UnitResult(null, Rejection.UNLOADED);
        if (!standClearable(level, stand, head)) {
            return new UnitResult(null, Rejection.SUPPORT);
        }
        BlockPos first = headState.isAir() ? stand : head;
        int needed = headState.isAir() ? 1 : 2;
        if (state.used() + needed > MAX_TOTAL_BLOCKS) {
            return new UnitResult(null, Rejection.BUDGET);
        }
        double reachSqr = AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH;
        Vec3 eye = maid.getEyePosition();
        if (eye.distanceToSqr(first.getCenter()) > reachSqr
                || eye.distanceToSqr(stand.getCenter()) > reachSqr
                || !AgentOreObservation.isVisibleTarget(level, eye, first)) {
            return new UnitResult(null, Rejection.REACH_OR_SIGHT);
        }
        AgentProspectGuard.Decision guard = AgentProspectGuard.check(level, maid, goal, first);
        if (!guard.allowed()) {
            return new UnitResult(null, Rejection.GUARD);
        }
        return new UnitResult(new Candidate(first.immutable(), stand.immutable(), direction), Rejection.NONE);
    }

    /**
     * 执行一次阶梯单元：最多先清头部挡块、再清脚部台阶。调用方已复用目标/维度/触及/区块/
     * 串行校验；这里再以当轮重新计算的候选确认所选坐标，并逐格复核守卫、工具、视线、
     * 下一站位和预算。
     */
    static Result execute(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos requested,
                          Offer offer, AgentProspectStair.State stair) {
        if (goal == null) {
            return new Result(false, "no_active_goal",
                    "{\"ok\":false,\"action\":\"prospect\",\"reason\":\"no_active_goal\"}", 0,
                    AgentProspectStair.State.fresh(null));
        }
        if (stair == null || !goal.id().equals(stair.goalId())) {
            return Result.fail("prospect_stair_mismatch", goal.id(), stair);
        }
        if (stair.remainingSlots() == 0) {
            return Result.fail("stair_landing_limit", goal.id(), stair);
        }
        if (requested == null) {
            return Result.fail("invalid_response", goal.id(), stair);
        }
        if (!offer.available()) {
            return Result.fail(offer.reason(), goal.id(), stair);
        }
        Candidate selected = null;
        for (Candidate candidate : offer.candidates()) {
            if (candidate.target().equals(requested)) {
                selected = candidate;
                break;
            }
        }
        if (selected == null) {
            return Result.fail("prospect_target_not_offered", goal.id(), stair);
        }
        BlockPos front = stair.started() ? stair.frontStand() : maid.blockPosition();
        if (front == null || !front.equals(maid.blockPosition())) {
            return Result.fail("return_to_stair", goal.id(), stair);
        }

        ItemStack tool = maid.getMainHandItem();
        if (tool.isEmpty() || !tool.is(ItemTags.PICKAXES)) {
            return Result.fail("requires_main_hand_pickaxe", goal.id(), stair);
        }

        BlockPos maidPos = maid.blockPosition();
        BlockPos stand = selected.stand();
        BlockState standBefore = loadedState(level, stand);
        if (standBefore == null || standBefore.isAir() || !isProspectableMaterial(standBefore)) {
            return Result.fail("prospect_target_not_solid", goal.id(), stair);
        }
        List<BlockPos> order = new ArrayList<>(MAX_BLOCKS_PER_ACTION);
        order.add(selected.target());
        if (!selected.target().equals(stand)) {
            order.add(stand);
        }

        int blocks = 0;
        int proven = 0;
        int gained = 0;
        int damageBefore = tool.getDamageValue();
        int damageAfter = damageBefore;
        boolean toolBroke = false;
        boolean standOpened = false;
        String stopReason = "";
        StringBuilder blockJson = new StringBuilder(256);
        AgentProspectStair.State working = stair;

        for (BlockPos current : order) {
            if (working.remaining() <= 0) {
                stopReason = "prospect_budget_exhausted";
                break;
            }
            if (!isPlannedBlock(front, stand, current, selected.direction())) {
                stopReason = "not_same_direction";
                break;
            }
            if (!level.isInWorldBounds(current) || !level.getWorldBorder().isWithinBounds(current)) {
                stopReason = "target_out_of_bounds";
                break;
            }
            BlockState original = loadedState(level, current);
            if (original == null || original.isAir()) {
                stopReason = "opening_already_clear";
                break;
            }
            if (current.equals(stand) && !standSafeAfterRemoval(level, stand)) {
                stopReason = "no_safe_stand";
                break;
            }
            AgentProspectGuard.Decision guard = AgentProspectGuard.check(level, maid, goal, current);
            if (!guard.allowed()) {
                stopReason = "guard:" + guard.reason();
                break;
            }
            if (maid.getEyePosition().distanceToSqr(current.getCenter())
                    > AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH) {
                stopReason = "target_out_of_reach";
                break;
            }
            if (!AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), current)) {
                stopReason = "target_not_visible";
                break;
            }
            if (!prospectToolAllowed(tool, original)) {
                stopReason = "wrong_tool";
                break;
            }

            AgentResourceAction.Break broken = AgentResourceAction.breakAndCollect(
                    level, maid, goal, current, original, tool, "prospected", null, SEMANTICS);
            if (!broken.outcome().ok()) {
                if (blocks == 0) {
                    return Result.fail(broken.outcome().reason(), goal.id(), stair);
                }
                stopReason = "break:" + broken.outcome().reason();
                break;
            }

            blocks++;
            working = working.consume(1);
            proven += broken.provenItems();
            gained += broken.gainedItems();
            damageAfter = broken.damageAfter();
            toolBroke = broken.toolBroke();
            if (current.equals(stand)) {
                standOpened = true;
            }
            if (blocks > 1) {
                blockJson.append(',');
            }
            blockJson.append("{\"target\":{\"x\":").append(current.getX())
                    .append(",\"y\":").append(current.getY())
                    .append(",\"z\":").append(current.getZ())
                    .append("},\"block_before\":\"")
                    .append(AgentGoalJson.escape(broken.blockBefore()))
                    .append("\",\"block_after\":\"")
                    .append(AgentGoalJson.escape(broken.blockAfter()))
                    .append("\",\"proven_items\":").append(broken.provenItems())
                    .append(",\"inventory_gain\":").append(broken.gainedItems())
                    .append(",\"damage_before\":").append(broken.damageBefore())
                    .append(",\"damage_after\":").append(broken.damageAfter())
                    .append(",\"tool_broke\":").append(broken.toolBroke()).append('}');
            if (toolBroke) {
                stopReason = "tool_broke";
                break;
            }
            if (ironExposed(AgentOreObservation.scan(level, maidPos, maid.getEyePosition()))) {
                stopReason = "iron_exposed";
                break;
            }
        }

        if (blocks == 0) {
            return Result.fail(stopReason.isEmpty() ? "prospect_rejected" : stopReason,
                    goal.id(), stair);
        }

        // 入口和方向在第一块真实破坏后立即固定，即使脚部台阶因风险没有开出。
        if (!working.started()) {
            working = working.begin(front, selected.direction());
        }
        if (standOpened) {
            working = working.started()
                    ? working.advance(stand, selected.direction(), 0)
                    : working.start(front, selected.direction(), stand, 0);
        }
        if (stopReason.isEmpty()) {
            stopReason = standOpened ? "step_opened" : "head_only";
        }
        if (!stopReason.equals("step_opened") && !stopReason.equals("head_only")) {
            working = working.stop(stopReason);
        }

        String json = "{\"ok\":true,\"status\":\"prospected\",\"goal_id\":\""
                + AgentGoalJson.escape(goal.id())
                + "\",\"budget\":{\"used\":" + working.used()
                + ",\"max\":" + MAX_TOTAL_BLOCKS
                + ",\"remaining\":" + working.remaining()
                + "},\"blocks_used\":" + blocks
                + ",\"blocks\":[" + blockJson + "]"
                + ",\"stop_reason\":\"" + AgentGoalJson.escape(stopReason)
                + "\",\"stair\":" + working.toJson()
                + ",\"net_pickup\":{\"proven_items\":" + proven
                + ",\"inventory_gain\":" + gained + "}"
                + ",\"tool\":{\"damage_before\":" + damageBefore
                + ",\"damage_after\":" + damageAfter
                + ",\"broke\":" + toolBroke + "}"
                + ",\"next_stand\":"
                + (working.nextStand() == null ? "null" : positionJson(working.nextStand()))
                + ",\"semantics\":\"" + AgentGoalJson.escape(SEMANTICS) + "\"}";
        return new Result(true, "", json, blocks, working);
    }

    /** 只允许破坏已计划单元里的头部挡块或脚部台阶，绝不允许第三个位置。 */
    private static boolean isPlannedBlock(BlockPos front, BlockPos stand, BlockPos current,
                                          Direction direction) {
        if (current == null || stand == null) {
            return false;
        }
        boolean head = current.equals(stand.above());
        boolean foot = current.equals(stand);
        return (head || foot) && AgentProspectStair.isNextStep(front, stand, direction);
    }

    /** 一个候选相对女仆的水平错位：同层开口或下一层阶梯，绝不垂直挖脚下/头顶。 */
    static boolean isSafeOpeningOffset(int dx, int dy, int dz) {
        if (dx == 0 && dz == 0) {
            return false;
        }
        return dy == 0 || dy == -1;
    }

    /**
     * 候选的便宜材质门槛：只认守卫定义的自然土石白名单。空气、玩家建筑石料和其他方块
     * 不进入守卫检查队列；真正的自然来源/设施/危险判定仍由 {@link AgentProspectGuard}
     * 在昂贵检查中完成。暴露为纯 ID 判据便于离线测试空气不会占用检查名额。
     */
    static boolean isProspectableMaterialId(String id) {
        return AgentProspectGuard.TargetKind.fromId(id) != null;
    }

    private static boolean isProspectableMaterial(BlockState state) {
        return state != null && !state.isAir() && !state.hasBlockEntity()
                && isProspectableMaterialId(
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }

    /** 斜向候选归到主轴方向；阶梯只使用正交水平方向。 */
    static Direction horizontalDirection(int dx, int dz) {
        if (dx == 0 && dz == 0) {
            return null;
        }
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        }
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    static String prepareBatchTool(ServerLevel level, EntityMaid maid, AgentGoal goal, Candidate candidate) {
        BlockState first = loadedState(level, candidate.target());
        BlockState foot = loadedState(level, candidate.stand());
        if (first == null || foot == null) return "target_chunk_unloaded";
        int blocks = candidate.target().equals(candidate.stand()) ? 1 : 2;
        ItemStack main = maid.getMainHandItem();
        if (batchToolReady(main, first, foot, blocks)) return null;
        int slot = AgentPickaxeReserve.findStair(AgentCraftAction.backpack(maid), blocks, first, foot);
        if (slot >= 0) {
            var equipped = AgentResourceAction.equipSlot(maid, goal, slot);
            if (!equipped.ok()) return equipped.reason();
            return batchToolReady(maid.getMainHandItem(), first, foot, blocks) ? null : "prospect_tool_changed";
        }
        if (!main.is(ItemTags.PICKAXES)) return "requires_main_hand_pickaxe";
        return prospectToolAllowed(main, first) && prospectToolAllowed(main, foot) ? "tool_durability_low" : "wrong_tool";
    }

    private static boolean batchToolReady(ItemStack tool, BlockState first, BlockState foot, int blocks) {
        return AgentPickaxeReserve.stairReady(tool, blocks, first, foot);
    }

    private static boolean prospectToolAllowed(ItemStack tool, BlockState state) {
        if (tool.isEmpty() || !tool.is(ItemTags.PICKAXES)) {
            return false;
        }
        return !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
    }

    /**
     * 脚部台阶清空后是否可站立：脚下真实固体、无流体、非危险；头部空气或即将被本单元
     * 清除的自然土石。只读当前已加载区块。
     */
    private static boolean standClearable(ServerLevel level, BlockPos stand, BlockPos headToClear) {
        BlockState below = loadedState(level, stand.below());
        BlockState head = loadedState(level, headToClear);
        if (below == null || head == null) {
            return false;
        }
        if (below.isAir() || !below.isSolid()
                || !below.getFluidState().isEmpty() || dangerous(below)) {
            return false;
        }
        return head.isAir() || isProspectableMaterial(head);
    }

    private static boolean standSafeAfterRemoval(ServerLevel level, BlockPos target) {
        BlockState below = loadedState(level, target.below());
        BlockState head = loadedState(level, target.above());
        if (below == null || head == null) {
            return false;
        }
        return !below.isAir() && below.isSolid()
                && below.getFluidState().isEmpty() && !dangerous(below)
                && head.isAir() && head.getFluidState().isEmpty();
    }

    private static boolean dangerous(BlockState state) {
        return state.getFluidState().is(FluidTags.LAVA)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POWDER_SNOW);
    }

    private static boolean ironExposed(AgentOreObservation.ResourceScan scan) {
        return scan != null && !scan.ores().isEmpty();
    }

    private static boolean ironExposed(AgentOreObservation.Scan scan) {
        return scan != null && !scan.samples().isEmpty();
    }

    private static int countStoneMaterials(AgentFirstIngotPrerequisites.Inventory inventory) {
        if (inventory == null) {
            return 0;
        }
        return inventory.backpackCount(COBBLESTONE) + inventory.backpackCount(STONE)
                + inventory.backpackCount(DEEPSLATE) + inventory.backpackCount(COBBLED_DEEPSLATE)
                + inventory.mainHandCount(COBBLESTONE) + inventory.mainHandCount(STONE)
                + inventory.mainHandCount(DEEPSLATE)
                + inventory.mainHandCount(COBBLED_DEEPSLATE);
    }

    /** 只读当前已加载区块；未加载位置返回 null，绝不触发生成或加载。 */
    private static BlockState loadedState(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? null : chunk.getBlockState(pos);
    }

    private static String failureJson(String goalId, String reason,
                                      AgentProspectStair.State state) {
        int used = state == null ? 0 : state.used();
        int remaining = state == null ? MAX_TOTAL_BLOCKS : state.remaining();
        return "{\"ok\":false,\"action\":\"prospect\",\"goal_id\":\""
                + AgentGoalJson.escape(goalId == null ? "" : goalId)
                + "\",\"reason\":\"" + AgentGoalJson.escape(reason)
                + "\",\"budget\":{\"used\":" + used + ",\"max\":" + MAX_TOTAL_BLOCKS
                + ",\"remaining\":" + remaining + "},\"stair\":"
                + (state == null ? "{\"started\":false}" : state.toJson()) + "}";
    }

    private static String positionJson(BlockPos pos) {
        return "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
    }

    private static final String SEMANTICS = "one connected walkable staircase per first-iron goal: at "
            + "most " + MAX_BLOCKS_PER_ACTION + " real natural whitelist blocks per unit (front "
            + "head clearance first, then the foot step), one horizontal direction per unit, at most one "
            + "block drop per step, no vertical shaft and no underfoot/ceiling dig; every block is "
            + "rechecked by the server guard and uses real destroy, drops, pickup, and main-hand "
            + "durability; the maid must actually walk to next_stand before the next unit; total "
            + "real breaks are capped at " + MAX_TOTAL_BLOCKS + " per goal and persisted; exposed "
            + "iron, facilities, liquid, falling blocks, deep drops, unknown source, or any guard "
            + "denial stops advancement with a real receipt; no hidden-ore scan and no direct item "
            + "grant";
}
