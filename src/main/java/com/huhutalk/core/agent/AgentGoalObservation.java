package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 只读、有界的服务端观察。只访问女仆所在已加载维度的附近区块，不触发加载、
 * 不扫描全服、不读取玩家私有信息，也不产生任何“完成/进度”状态。
 */
final class AgentGoalObservation {

    /** 水平观察半径（格）。 */
    private static final int RADIUS = 4;
    /** 背包与线索列表的输出条数上限。 */
    private static final int MAX_ITEM_TYPES = 24;
    /** 单次最多读取的背包槽位，避免异常大的处理器放大成本。 */
    static final int MAX_BACKPACK_SLOTS = 64;
    /** 单次工具结果的硬输出上限（字符）；新增配方/熔炉事实后仍保持有界。 */
    static final int MAX_OUTPUT_CHARS = 8192;
    /** 观察中最多展示的持久交付收据条数；超出只标记截断，不影响库存/进度计数。 */
    private static final int MAX_DELIVERY_RECEIPTS = 16;

    private AgentGoalObservation() {
    }

    static String build(AgentGoal goal, EntityMaid maid,
                        AgentNavigation action, AgentNavigation terminal,
                        String resourceActionJson, String activeSmeltJson,
                        AgentGoalProgress.Report progress) {
        return build(goal, maid, action, terminal, resourceActionJson, activeSmeltJson,
                progress, null, null, null);
    }

    static String build(AgentGoal goal, EntityMaid maid,
                        AgentNavigation action, AgentNavigation terminal,
                        String resourceActionJson, String activeSmeltJson,
                        AgentGoalProgress.Report progress, BlockPos rememberedTable) {
        return build(goal, maid, action, terminal, resourceActionJson, activeSmeltJson,
                progress, rememberedTable, null, null);
    }

    static String build(AgentGoal goal, EntityMaid maid,
                        AgentNavigation action, AgentNavigation terminal,
                        String resourceActionJson, String activeSmeltJson,
                        AgentGoalProgress.Report progress, BlockPos rememberedTable,
                        AgentProspectStair.State prospectStair,
                        AgentReachInteract reachAction) {
        return build(goal, maid, action, terminal, resourceActionJson, activeSmeltJson, progress,
                rememberedTable, prospectStair, reachAction, false);
    }

    static String build(AgentGoal goal, EntityMaid maid,
                        AgentNavigation action, AgentNavigation terminal,
                        String resourceActionJson, String activeSmeltJson,
                        AgentGoalProgress.Report progress, BlockPos rememberedTable,
                        AgentProspectStair.State prospectStair,
                        AgentReachInteract reachAction, boolean planning) {
        return build(goal, maid, action, terminal, resourceActionJson, activeSmeltJson, progress,
                rememberedTable, prospectStair, reachAction, planning, null);
    }

    static String build(AgentGoal goal, EntityMaid maid,
                        AgentNavigation action, AgentNavigation terminal,
                        String resourceActionJson, String activeSmeltJson,
                        AgentGoalProgress.Report progress, BlockPos rememberedTable,
                        AgentProspectStair.State prospectStair,
                        AgentReachInteract reachAction, boolean planning, AgentCaveRouteAction caveAction) {
        if (!(maid.level() instanceof ServerLevel level)) {
            return AgentGoalJson.error("chunk_unavailable");
        }
        BlockPos origin = maid.blockPosition();
        if (!level.hasChunkAt(origin)) {
            return AgentGoalJson.error("chunk_unavailable");
        }

        if (AgentDecisionLoop.returnUnverified(goal)) {
            String failure = caveAction == null ? null : caveAction.failedReturnJson(goal);
            AgentNavigation recovery = caveAction == null || caveAction.heldRecoveryId == null ? null
                    : action != null && caveAction.heldRecoveryId.equals(action.actionId()) ? action
                    : terminal != null && caveAction.heldRecoveryId.equals(terminal.actionId()) ? terminal : null;
            return heldReturnObservation(goal, origin, failure, caveAction != null && caveAction.heldRecoveryId == null,
                    recovery == null ? null : recovery.toJson(level.getGameTime()));
        }

        StringBuilder json = new StringBuilder(1024);
        TreeSet<String> unknown = new TreeSet<>();
        // 与后台/期限判断使用同一主世界绝对游戏刻，避免跨维度 clock 差异。
        long now = level.getServer() == null
                ? level.getGameTime() : level.getServer().overworld().getGameTime();
        long ageTicks = Math.max(0L, now - goal.createdGameTime());
        String prospectStairs = AgentGoalService.prospectStairsSummary(level.getServer(), goal);

        String stage = goal.status().terminal() ? goal.status().jsonName() : progress.stage();
        json.append("{\"ok\":true,\"goal\":{\"id\":\"").append(AgentGoalJson.escape(goal.id()))
                .append("\",\"perception_mode\":\"").append(goal.perceptionMode().id())
                .append("\",\"status\":\"").append(goal.status().jsonName())
                .append("\",\"stage\":\"").append(AgentGoalJson.escape(stage))
                .append("\",\"request\":\"").append(AgentGoalJson.escape(goal.requestText()))
                .append("\",\"dimension\":\"").append(AgentGoalJson.escape(goal.dimension().location().toString()))
                .append("\",\"age_ticks\":").append(ageTicks)
                .append(",\"status_reason\":\"").append(AgentGoalJson.escape(goal.statusReason()))
                .append("\",\"blocked_reason\":");
        if (goal.status().terminal()) {
            appendNullable(json, goal.statusReason());
        } else {
            appendNullable(json, progress.blockedReason());
        }
        appendCaveRoute(json, goal.caveRoute());
        appendContract(json, goal.contract());
        appendProgress(json, progress, goal.deliveries());
        AgentSingleBlockOrder.appendObservation(json, goal);
        appendCaveLanding(json, goal.caveRoute());
        json.append('}');

        json.append(",\"maid\":{\"uuid\":\"").append(AgentGoalJson.escape(maid.getUUID().toString()))
                .append("\",\"stable_id\":\"").append(AgentGoalJson.escape(goal.stableId()))
                .append("\",\"dimension\":\"").append(AgentGoalJson.escape(level.dimension().location().toString()))
                .append("\",\"position\":{\"x\":").append(origin.getX())
                .append(",\"y\":").append(origin.getY())
                .append(",\"z\":").append(origin.getZ()).append('}')
                .append(",\"day\":").append(level.isDay())
                .append(",\"local_light\":").append(level.getMaxLocalRawBrightness(origin))
                .append(",\"health\":{\"current\":").append(round(maid.getHealth()))
                .append(",\"max\":").append(round(maid.getMaxHealth())).append("}}");

        // 活动动作优先；没有活动动作时展示最近一次 terminal summary；都没有时为 null。
        json.append(",\"action\":");
        AgentNavigation shown = action != null && goal.id().equals(action.goalId()) ? action
                : terminal != null && goal.id().equals(terminal.goalId()) ? terminal : null;
        if (shown == null) {
            json.append("null");
        } else {
            json.append(shown.toJson(now));
        }
        json.append(",\"reach_interact_action\":")
                .append(reachAction == null || !reachAction.matches(goal)
                        ? "null" : reachAction.toJson(now));
        json.append(",\"prospect_stairs\":").append(prospectStairs);

        // 观察数据先按同一轮世界状态算好，普通与紧凑输出共用，避免超预算时重扫世界。
        AgentOreObservation.ResourceScan scan =
                AgentOreObservation.scanResources(level, origin, maid.getEyePosition(), AgentGoalService.isTeamGoal(goal));
        var places = AgentGoalService.observePlaces(goal, maid, scan);
        String bedPlace = AgentPlaceMemory.json(places, level, origin, maid.getEyePosition(), maid.getEyeHeight());
        // 首铁前置在规划快照中按当前背包/主手、已观测工作站和同一配方数据重算。
        // 最近动作回执只保留在顶层 last_resource_action，不在前置 JSON 中重复整份大对象。
        AgentFirstIngotPrerequisites.Result prerequisites =
                AgentFirstIngotPrerequisites.collect(level, maid, goal, progress, scan,
                        places == null ? rememberedTable : places.table());
        AgentScoutObservation.ResourceTarget scoutTarget = AgentScoutObservation.target(
                prerequisites.hasStoneCapablePickaxe(), prerequisites.hasIronPickaxe(),
                prerequisites.hasRawIron(), prerequisites.woodChain().needsWood());
        // 只复用本目标曾真实见过/到过的位置；换目标或换维度时记忆为空。
        AgentResourceMemory.State resourceMemory =
                AgentGoalService.resourceMemoryFor(maid, goal);
        AgentScoutObservation.Scan scout = AgentScoutObservation.scan(level, origin,
                maid.getEyePosition(),
                AgentDecisionLoop.recentArrivals(level.getServer(), maid.getUUID(), goal.id()),
                resourceMemory.visits(), scoutTarget,
                prospectStair != null && goal.id().equals(prospectStair.goalId()) ? prospectStair : null);
        scout = AgentScoutObservation.preferAwayFromOrigin(scout, origin, goal.origin(),
                level.dimension(), resourceMemory, prerequisites.applicable());
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        var sightRanges = AgentSearchObservation.ranges(level, owner);
        var sightTarget = AgentSearchObservation.target(scoutTarget, progress);
        var distantSight = AgentSearchObservation.preciseResources(level, origin, maid.getEyePosition(),
                sightRanges.precise(), sightTarget, pos -> AgentLookAround.inSector(maid.getEyePosition(), pos, maid.getYHeadRot()));
        if (scout.approaches().isEmpty() && !distantSight.resources().isEmpty()) {
            var seen = distantSight.resources().get(0).position();
            var preferred = AgentScoutObservation.relayCandidates(scout, origin, seen, resourceMemory, 4);
            if (!preferred.isEmpty()) {
                var ordered = new java.util.LinkedHashSet<>(preferred);
                ordered.addAll(scout.candidates());
                scout = new AgentScoutObservation.Scan(scout.columnsSampled(), scout.unloadedColumns(),
                        scout.target(), scout.approaches(), ordered.stream().limit(AgentScoutObservation.MAX_CANDIDATES).toList(),
                        scout.footholds(), scout.caveStands());
            }
        }
        if (planning && goal.dimension().equals(level.dimension())) {
            AgentDecisionLoop.confirmScoutObservation(level.getServer(), maid.getUUID(), goal.id(),
                    level.dimension().location().toString(), origin);
        }
        resourceMemory = AgentGoalService.rememberObservation(goal, maid, scan, scout, distantSight, sightTarget);
        // 编号只为本轮真实识别出的工作台/原木等对象签发；普通与紧凑输出共用同一快照。
        AgentKnownTargetReference.Registry knownTargets = AgentGoalService.rememberKnownTargets(
                goal, maid, places == null ? rememberedTable : places.table(), resourceMemory);
        var consumedMemory = resourceMemory;
        scout = new AgentScoutObservation.Scan(scout.columnsSampled(), scout.unloadedColumns(), scout.target(),
                scout.approaches().stream().filter(a -> !("stone".equals(a.kind())
                        && consumedMemory.stoneConsumed(a.resource()))).toList(),
                scout.candidates(), scout.footholds(), scout.caveStands());
        prerequisites = AgentFirstIngotPrerequisites.withMemory(prerequisites, resourceMemory);
        // 放置候选与执行共享同一套触及/可见/可替换/实体碰撞校验；不可用时诚实给空列表。
        AgentCraftAction.PlaceScan placeScan =
                AgentCraftAction.scanPlaceCandidates(level, maid, unknown);
        // 探挖候选只来自当轮守卫放行的少量可见自然土石；不输出任何隐藏矿物或方块名称。
        AgentProspectAction.Offer prospect = AgentProspectAction.offer(
                level, maid, goal, progress, prerequisites, scan, prospectStair, scout.caveStands());
        if (prerequisites.applicable()) {
            var inputs = AgentFirstIngotOptions.filterProtectedResources(scout, resourceMemory,
                    pos -> AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), pos));
            scout = inputs.scout();
            resourceMemory = inputs.memory();
        }
        boolean yieldedStair = AgentGoalService.yieldedStair(goal, maid, prospect, planning);
        if (yieldedStair && prospectStair != null) {
            AgentScoutRoutes retreatRoutes = new AgentScoutRoutes(level, maid, goal.caveRoute() == null);
            prospect = AgentProspectAction.yieldedOffer(prospect, prospectStair, resourceMemory,
                    origin, maid.onGround(), retreatRoutes::reachable);
        }
        if (yieldedStair && prospectStair != null && prospect.returnStand() == null) {
            AgentProspectStair.State stair = prospectStair;
            AgentResourceMemory.State currentMemory = resourceMemory;
            List<BlockPos> unexplored = scout.candidates().stream()
                    .filter(pos -> !pos.equals(stair.entrance()) && !stair.steps().contains(pos)
                            && !currentMemory.isNearVisit(pos)).toList();
            List<BlockPos> caves = scout.caveStands().stream()
                    .filter(pos -> !pos.equals(stair.entrance()) && !stair.steps().contains(pos)
                            && !currentMemory.isNearVisit(pos)).toList();
            scout = new AgentScoutObservation.Scan(scout.columnsSampled(), scout.unloadedColumns(),
                    scout.target(), scout.approaches(), unexplored, scout.footholds(), caves);
            prospect = new AgentProspectAction.Offer(prospect.available(), prospect.reason(),
                    prospect.candidates(), prospect.used(), prospect.max(), prospect.remaining(), null, prospect.stair());
        }
        String prospectJson = prospect.toJson();
        // 记忆工作台若超出单步导航范围，选项只能给段内真实落脚中继；抵近则给台旁可站格。
        AgentFirstIngotPrerequisites.TableMemory tableMemory = prerequisites.tableMemory();
        BlockPos tableStand = tableMemory.position() == null ? null
                : AgentScoutObservation.nearestUsableStand(level, maid, tableMemory.position(),
                resourceMemory.visits(), 2);
        // 当轮可直接复制的短清单：只复用上面已经算出的前置、资源、探挖与放置事实，
        // 不重扫世界；普通与 compact 输出共用同一份结果。
        var observedMemory = resourceMemory;
        var blockedLogs = observedMemory.matching("log").stream()
                .filter(r -> AgentGoalService.knownLogApproachBlocked(level, maid, observedMemory,
                        r.position(), r.id())).toList();
        var blockedPositions = blockedLogs.stream().map(AgentResourceMemory.Resource::position)
                .collect(java.util.stream.Collectors.toSet());
        var planningMemory = resourceMemory.withResources(resourceMemory.resources().stream()
                .filter(r -> !"log".equals(r.kind()) || !blockedPositions.contains(r.position())).toList());
        var planningScout = new AgentScoutObservation.Scan(scout.columnsSampled(), scout.unloadedColumns(),
                scout.target(), scout.approaches().stream()
                .filter(a -> !"log".equals(a.kind()) || !blockedPositions.contains(a.resource())).toList(),
                scout.candidates(), scout.footholds(), scout.caveStands());
        AgentFirstIngotOptions.Result actionOptions = AgentFirstIngotOptions.collect(
                level, maid, goal, prerequisites, scan, prospect, planningScout, placeScan,
                planningMemory, tableStand);
        if (actionOptions.applicable() || !blockedLogs.isEmpty()) {
            AgentScoutRoutes routes = new AgentScoutRoutes(level, maid, goal.caveRoute() == null);
            var logRelay = AgentFirstIngotOptions.blockedLogRelay(origin, scout, resourceMemory, blockedLogs, routes);
            actionOptions = AgentFirstIngotOptions.preflight(actionOptions, routes, resourceMemory);
            if (logRelay == null) logRelay = AgentFirstIngotOptions.preflightBlockedLogRelay(
                    origin, resourceMemory, blockedLogs, actionOptions);
            actionOptions = AgentFirstIngotOptions.withBlockedLogRelay(actionOptions, logRelay);
            scout = planningScout;
            List<AgentScoutObservation.Approach> reachableApproaches = new ArrayList<>();
            for (AgentScoutObservation.Approach approach : scout.approaches()) {
                if (!resourceMemory.isFailed(approach.stand(), origin)
                        && routes.reachable(approach.stand())) reachableApproaches.add(approach);
            }
            List<BlockPos> reachableCandidates = new ArrayList<>();
            for (BlockPos candidate : scout.candidates()) {
                if (!resourceMemory.isFailed(candidate, origin)
                        && routes.reachable(candidate)) reachableCandidates.add(candidate);
            }
            if (actionOptions.options().isEmpty() && reachableCandidates.isEmpty() && goal.caveRoute() == null) {
                for (AgentScoutObservation.Foothold foothold : scout.footholds()) {
                    BlockPos candidate = foothold.position();
                    if (!resourceMemory.isFailed(candidate, origin) && routes.reachable(candidate)) {
                        reachableCandidates.add(candidate);
                        break;
                    }
                }
            }
            scout = new AgentScoutObservation.Scan(scout.columnsSampled(), scout.unloadedColumns(),
                    scout.target(), reachableApproaches, reachableCandidates, scout.footholds(), scout.caveStands());
            if (actionOptions.options().isEmpty() && !reachableCandidates.isEmpty()) {
                actionOptions = AgentFirstIngotOptions.explore(actionOptions, reachableCandidates.get(0));
            }
        }
        BlockPos recoveryCandidate = AgentGoalService.recoveryCandidate(level, maid, goal, resourceMemory);
        boolean recoveryExecutable = recoveryCandidate != null && actionOptions.applicable();
        actionOptions = AgentFirstIngotOptions.withRecovery(actionOptions, recoveryCandidate);
        String routeDiagnosis = routeDiagnosis(level, goal, origin, resourceMemory, recoveryExecutable);
        String directionalDrops = directionalDrops(level, maid, goal, resourceMemory, now);
        String searchEnvironment = AgentSearchObservation.environment(level, origin, maid.getEyePosition(),
                sightRanges, sightTarget, distantSight);
        // 短清单紧跟当前动作，模型在长环境观察之前先看到本轮真正可以提交的选择。
        json.append(",\"action_options\":").append(actionOptions.toJson());
        json.append(",\"route_diagnosis\":").append(routeDiagnosis)
                    .append(",\"directional_drops\":").append(directionalDrops)
                    .append(",\"search_environment\":").append(searchEnvironment)
                    .append(",\"surface_search_finished\":").append(goal.prospectStair().surfaceSearchFinished());

        json.append(",\"pickaxe_reserve\":").append(AgentPickaxeReserve.observation(level, maid, actionOptions, prospect.remaining()));
        appendMainHand(json, maid);
        appendBackpack(json, maid, unknown);
        appendNearby(json, level, origin, unknown);
        AgentCraftAction.appendPlaceCandidates(json, placeScan);
        appendScoutCandidates(json, scout, unknown);
        appendResourceMemory(json, resourceMemory, scout.target().jsonName());
        json.append(",\"known_targets\":").append(knownTargets.toJson());
        json.append(",\"prospect_candidates\":").append(prospectJson);
        json.append(",\"bed_place\":").append(bedPlace);
        appendResources(json, scan, unknown);
        appendOres(json, scan.ironScan(), unknown);
        var production = new StringBuilder();
        if (AgentGoalService.isTeamGoal(goal)) {
            AgentAnimalAction.appendObserved(production, level, maid);
            AgentCropAction.appendObserved(production, level, maid);
            com.huhutalk.core.social.GroupTeamDelegation.appendMaterials(production, level.getServer(), goal.id(), maid.getUUID());
        }
        AgentCraftAction.appendCraftable(production, level, maid, goal, unknown);
        json.append(production);
        json.append(",\"first_ingot_prerequisites\":").append(prerequisites.toJson(false));
        // 最近一次生产动作与当前熔炉任务都是服务端真实事实；旧目标结果由服务层清空。
        json.append(",\"last_resource_action\":")
                .append(resourceActionJson == null ? "null" : resourceActionJson);
        json.append(",\"active_smelt\":")
                .append(activeSmeltJson == null ? "null" : activeSmeltJson);

        // 后台续跑的当前状态：waiting/blocked 明确展示，不能把没有动作的目标表现为正在工作。
        AgentDecisionLoop.Status decision = level.getServer() == null ? null
                : AgentDecisionLoop.statusFor(level.getServer(), maid.getUUID(), goal.id());
        json.append(",\"decision\":")
                .append(decision == null ? "{\"status\":\"unknown\"}" : decision.toJson());

        json.append(",\"unknown\":[");
        boolean first = true;
        for (String entry : unknown) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('"').append(AgentGoalJson.escape(entry)).append('"');
        }
        json.append("]}");

        String result = json.toString();
        if (result.length() > MAX_OUTPUT_CHARS) {
            // 超长时先省略环境字段；授权目标原话、冻结契约与每项数量/进度仍保留，
            // 并明确标记环境观察被截断。
            StringBuilder minimal = new StringBuilder(512);
            minimal.append("{\"ok\":true,\"truncated\":true,\"goal\":{\"id\":\"")
                    .append(AgentGoalJson.escape(goal.id()))
                    .append("\",\"perception_mode\":\"").append(goal.perceptionMode().id())
                    .append("\",\"status\":\"").append(goal.status().jsonName())
                    .append("\",\"stage\":\"").append(AgentGoalJson.escape(stage))
                    .append("\",\"request\":\"").append(AgentGoalJson.escape(goal.requestText()))
                    .append("\",\"status_reason\":\"")
                    .append(AgentGoalJson.escape(goal.statusReason())).append('"');
            appendCaveRoute(minimal, goal.caveRoute());
            appendContract(minimal, goal.contract());
            appendProgress(minimal, progress, goal.deliveries());
            AgentSingleBlockOrder.appendObservation(minimal, goal);
            appendCaveLanding(minimal, goal.caveRoute());
            minimal.append("},\"maid\":{\"dimension\":\"")
                    .append(AgentGoalJson.escape(level.dimension().location().toString()))
                    .append("\",\"position\":{\"x\":").append(origin.getX())
                    .append(",\"y\":").append(origin.getY()).append(",\"z\":").append(origin.getZ())
                    .append("},\"health\":{\"current\":").append(round(maid.getHealth()))
                    .append(",\"max\":").append(round(maid.getMaxHealth()))
                    .append("}},\"action\":").append(shown == null ? "null" : shown.toJson(now))
                    .append(",\"action_options\":")
                    .append(actionOptions.toJson())
                    .append(",\"navigation_recovery\":").append(shown == null ? "null" : shown.recoverySummary())
                    .append(",\"route_diagnosis\":").append(routeDiagnosis)
                    .append(",\"search_environment\":").append(searchEnvironment)
                    .append(",\"surface_search_finished\":").append(goal.prospectStair().surfaceSearchFinished())
                    .append(",\"prospect_stairs\":").append(prospectStairs)
                    .append(",\"directional_drops\":").append(directionalDrops)
                    .append(",\"pickaxe_reserve\":").append(AgentPickaxeReserve.observation(level, maid, actionOptions, prospect.remaining()))
                    .append(",\"nearby\":\"unknown\",")
                    .append(compactCoordinates(scout, scan, placeScan,
                            prerequisites.tableMemory(), prospectJson, resourceMemory, knownTargets))
                    .append(",\"bed_place\":").append(bedPlace)
                    .append(",\"ores\":\"unknown\",")
                    .append("\"active_smelt\":\"unknown\",\"first_ingot_prerequisites\":")
                    .append(prerequisites.toJson(true))
                    .append(",\"last_resource_action\":")
                    .append(resourceActionJson == null ? "null" : resourceActionJson);
            if (AgentGoalService.isTeamGoal(goal)) {
                appendMainHand(minimal, maid);
                appendBackpack(minimal, maid, unknown);
                minimal.append(production);
            } else {
                minimal.append(",\"backpack\":\"unknown\",\"craftable\":\"unknown\"");
            }
            minimal.append(",\"unknown\":[\"observation_truncated\"]}");
            return minimal.toString();
        }
        return result;
    }

    static boolean nearDrop(BlockPos origin, BlockPos lower) {
        if (origin.getY() != lower.getY()) return false;
        long dx = (long) origin.getX() - lower.getX(), dz = (long) origin.getZ() - lower.getZ();
        if (Math.abs(dx) > 4 || Math.abs(dz) > 4) return false;
        return dx * dx + dz * dz <= 16;
    }

    static BlockPos dropMiddle(BlockPos upper, BlockPos lower) {
        long dx = (long) upper.getX() - lower.getX(), dz = (long) upper.getZ() - lower.getZ();
        if ((long) upper.getY() - lower.getY() != 2 || !((Math.abs(dx) == 2 && dz == 0) || (Math.abs(dz) == 2 && dx == 0))) return null;
        return lower.offset((int) (dx / 2), 1, (int) (dz / 2));
    }

    private static String directionalDrops(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                           AgentResourceMemory.State memory, long now) {
        StringBuilder out = new StringBuilder("[");
        for (AgentResourceMemory.Drop drop : memory.drops()) {
            if (out.length() > 1) out.append(',');
            BlockPos upper = drop.from(), lower = drop.to();
            String advice = "reobserve";
            BlockPos candidate = null;
            if (now >= drop.tick() && now - drop.tick() <= 1200 && nearDrop(maid.blockPosition(), lower)
                    && AgentNavigation.isChunkLoaded(level, upper) && AgentNavigation.isChunkLoaded(level, lower)
                    && AgentScoutObservation.isUsableStand(level, upper) && AgentScoutObservation.isUsableStand(level, lower)) {
                advice = "find_alternate_ascent";
                BlockPos middle = dropMiddle(upper, lower);
                if (middle != null && visibleDropMiddle(level, maid.getEyePosition(), middle)
                        && AgentGoalService.isSingleIronIngotGoal(goal)) {
                    AgentNavigationRecovery.Diagnosis diagnosis = AgentNavigationRecovery.diagnoseOrdinary(level, lower, middle);
                    boolean margin = AgentNavigationRecovery.ordinaryLandingMarginSafe(level, lower, middle);
                    if (margin && diagnosis != null && "missing_support".equals(diagnosis.category())
                            && AgentCraftAction.canPlaceRecoverySupport(level, maid, middle.below())) {
                        advice = "consider_support"; candidate = middle.below();
                    } else if (margin && diagnosis != null && "possible_clearance".equals(diagnosis.category())
                            && AgentProspectAction.canConsiderOrdinaryClearance(level, maid, goal, diagnosis.obstacle())) {
                        advice = "consider_clearance"; candidate = diagnosis.obstacle();
                    }
                }
            }
            out.append("{\"from\":").append(AgentNavigation.positionJson(upper))
                    .append(",\"to\":").append(AgentNavigation.positionJson(lower))
                    .append(",\"method\":\"drop\",\"one_way\":true,\"return_advice\":\"")
                    .append(advice).append("\",\"candidate\":").append(AgentNavigation.positionJson(candidate)).append('}');
        }
        return out.append(']').toString();
    }

    private static boolean visibleDropMiddle(ServerLevel level, Vec3 eye, BlockPos middle) {
        for (BlockPos pos : List.of(middle.below(), middle, middle.above())) {
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || !AgentNavigation.isChunkLoaded(level, pos)
                    || !AgentOreObservation.isVisibleTarget(level, eye, pos)) return false;
        }
        return true;
    }

    private static String routeDiagnosis(ServerLevel level, AgentGoal goal, BlockPos origin,
                                         AgentResourceMemory.State memory, boolean recoveryExecutable) {
        AgentNavigationRecovery.Diagnosis result = diagnoseRoute(level, goal, origin, memory);
        if (result == null) return "null";
        StringBuilder json = new StringBuilder("{\"from\":");
        appendPosition(json, result.from());
        json.append(",\"destination\":"); appendPosition(json, result.destination());
        json.append(",\"obstacle\":");
        if (result.obstacle() == null) json.append("null"); else appendPosition(json, result.obstacle());
        return json.append(",\"category\":\"").append(result.category())
                .append("\",\"proposed_action\":\"").append(result.proposedAction())
                .append("\",\"executable\":").append(recoveryExecutable).append('}').toString();
    }

    static AgentNavigationRecovery.Diagnosis diagnoseRoute(ServerLevel level, AgentGoal goal,
                                                              BlockPos origin, AgentResourceMemory.State memory) {
        if (!goal.dimension().equals(level.dimension()) || goal.status().terminal()) return null;
        AgentResourceMemory.Failure failure = null;
        for (int i = memory.failures().size() - 1; i >= 0; i--) {
            AgentResourceMemory.Failure candidate = memory.failures().get(i);
            if (origin.equals(candidate.from()) && ("no_path".equals(candidate.reason())
                    || "path_unreachable".equals(candidate.reason()) || "navigation_failed".equals(candidate.reason())
                    || "path_ended_before_target".equals(candidate.reason()) || "timeout".equals(candidate.reason())
                    || "route_support_missing".equals(candidate.reason()))
                    && AgentNavigationRecovery.registeredEdge(goal, origin, candidate.target())) { failure = candidate; break; }
        }
        if (failure == null) return null;
        BlockPos target = failure.target();
        boolean loaded = true;
        for (BlockPos pos : java.util.List.of(origin.below(), origin, origin.above(), target.below(), target, target.above(), target.above(2))) {
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || !AgentNavigation.isChunkLoaded(level, pos)) { loaded = false; break; }
        }
        if (!loaded) {
            return AgentNavigationRecovery.classify(origin, target, true, false,
                    false, false, false, false, false, false, false);
        }
        BlockState feet = level.getBlockState(target), head = level.getBlockState(target.above());
        BlockState support = level.getBlockState(target.below()), transition = level.getBlockState(target.above(2));
        boolean open = transition.isAir() && transition.getFluidState().isEmpty();
        return AgentNavigationRecovery.classify(origin, target, true, true,
                AgentScoutObservation.isUsableStand(level, origin), feet.isAir() && feet.getFluidState().isEmpty(),
                head.isAir() && head.getFluidState().isEmpty(), support.isAir() && support.getFluidState().isEmpty(),
                AgentScoutObservation.isUsableStand(level, target), open,
                transition.isSolid() && transition.getFluidState().isEmpty());
    }

    /** 冻结契约原样输出；未核验时不携带部分要求。 */
    private static void appendContract(StringBuilder json, AgentGoalProgress.Contract contract) {
        json.append(",\"contract\":{\"status\":\"")
                .append(AgentGoalJson.escape(contract.status()))
                .append("\",\"reason\":\"").append(AgentGoalJson.escape(contract.reason()))
                .append("\",\"requirements\":[");
        boolean first = true;
        for (AgentGoalProgress.Requirement requirement : contract.requirements()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"item\":\"").append(AgentGoalJson.escape(requirement.itemId()))
                    .append("\",\"required\":").append(requirement.count());
            if (!requirement.storedEnchantments().isEmpty()) {
                json.append(",\"stored_enchantments\":{");
                boolean firstEnchantment = true;
                for (var entry : requirement.storedEnchantments().entrySet()) {
                    if (!firstEnchantment) json.append(',');
                    firstEnchantment = false;
                    json.append('"').append(AgentGoalJson.escape(entry.getKey())).append("\":").append(entry.getValue());
                }
                json.append('}');
            }
            json.append('}');
        }
        json.append("]}");
    }

    /**
     * 服务端对账结果；verified=false 表示当前进度缺少有效证据，不是已完成。
     * 交付证据直接来自目标记录中持久化的收据，观察只读展示，不重新转移物品。
     */
    static void appendProgress(StringBuilder json, AgentGoalProgress.Report progress,
                                       List<AgentGoalProgress.Delivery> deliveries) {
        List<AgentGoalProgress.Delivery> receipts = new ArrayList<>();
        if (deliveries != null) {
            for (AgentGoalProgress.Delivery delivery : deliveries) {
                if (delivery != null && delivery.count() > 0
                        && delivery.removedFromInventory()
                        && delivery.evidenceId() != null && !delivery.evidenceId().isBlank()
                        && delivery.itemId() != null && !delivery.itemId().isBlank()) {
                    receipts.add(delivery);
                }
            }
        }
        int shown = Math.min(receipts.size(), MAX_DELIVERY_RECEIPTS);
        json.append(",\"progress\":{\"verified\":").append(progress.verified())
                .append(",\"reason\":\"").append(AgentGoalJson.escape(progress.reason()))
                .append("\",\"count_scope\":\"").append(AgentGoalJson.escape(AgentGoalProgress.COUNT_SCOPE))
                .append("\",\"delivery_evidence\":\"")
                .append(receipts.isEmpty() ? "no_server_receipts" : "server_receipts")
                .append("\",\"delivery_receipt_count\":").append(receipts.size())
                .append(",\"delivery_receipts_truncated\":")
                .append(receipts.size() > MAX_DELIVERY_RECEIPTS)
                .append(",\"delivery_receipts\":[");
        for (int index = 0; index < shown; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentGoalProgress.Delivery receipt = receipts.get(index);
            json.append("{\"evidence\":\"").append(AgentGoalJson.escape(receipt.evidenceId()))
                    .append("\",\"item\":\"").append(AgentGoalJson.escape(receipt.itemId()))
                    .append("\",\"count\":").append(receipt.count()).append('}');
        }
        json.append("],\"required_total\":").append(progress.requiredTotal())
                .append(",\"confirmed_total\":").append(progress.confirmedTotal())
                .append(",\"complete\":").append(progress.complete())
                .append(",\"rejected_evidence\":").append(progress.rejectedEvidence())
                .append(",\"items\":[");
        boolean first = true;
        for (AgentGoalProgress.ItemProgress item : progress.items()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"item\":\"").append(AgentGoalJson.escape(item.itemId()))
                    .append("\",\"required\":").append(item.required())
                    .append(",\"start_count\":").append(item.startCount())
                    .append(",\"current_count\":").append(item.currentCount())
                    .append(",\"delivered\":").append(item.delivered())
                    .append(",\"confirmed\":").append(item.confirmed())
                    .append(",\"remaining\":").append(item.remaining())
                    .append(",\"satisfied\":").append(item.satisfied()).append('}');
        }
        json.append("]}");
    }

    private static void appendNullable(StringBuilder json, String value) {
        if (value == null || value.isBlank()) {
            json.append("null");
        } else {
            json.append('"').append(AgentGoalJson.escape(value)).append('"');
        }
    }

    /** 只读当前主手真实物品；空手也明确输出，便于模型先 equip 再 gather。 */
    private static void appendMainHand(StringBuilder json, EntityMaid maid) {
        ItemStack stack = maid.getMainHandItem();
        json.append(",\"main_hand\":{\"id\":\"")
                .append(stack.isEmpty() ? ""
                        : AgentGoalJson.escape(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()))
                .append("\",\"count\":").append(stack.getCount())
                .append(",\"damage\":").append(stack.isEmpty() ? -1 : stack.getDamageValue())
                .append(",\"max_damage\":").append(stack.isEmpty() ? -1 : stack.getMaxDamage())
                .append('}');
    }

    private static void appendBackpack(StringBuilder json, EntityMaid maid, TreeSet<String> unknown) {
        Object maybeHandler = maid.getAvailableBackpackInv();
        if (!(maybeHandler instanceof IItemHandler handler)) {
            json.append(",\"backpack\":\"unknown\"");
            unknown.add("backpack");
            return;
        }
        int totalSlots = handler.getSlots();
        int slotsToRead = Math.min(totalSlots, MAX_BACKPACK_SLOTS);
        boolean slotsTruncated = totalSlots > MAX_BACKPACK_SLOTS;
        Map<String, Integer> counts = new HashMap<>();
        int totalItems = 0;
        for (int slot = 0; slot < slotsToRead; slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (stack.isEmpty()) {
                continue;
            }
            totalItems += stack.getCount();
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
        });
        boolean truncated = entries.size() > MAX_ITEM_TYPES;
        if (truncated) {
            unknown.add("backpack.more_item_types");
        }
        if (slotsTruncated) {
            unknown.add("backpack.more_slots");
        }
        json.append(",\"backpack\":{\"slots_read\":").append(slotsToRead)
                .append(",\"slots_total\":").append(totalSlots)
                .append(",\"total_items\":").append(totalItems)
                .append(",\"distinct_types\":").append(counts.size())
                .append(",\"items\":[");
        int limit = Math.min(entries.size(), MAX_ITEM_TYPES);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                json.append(',');
            }
            Map.Entry<String, Integer> entry = entries.get(i);
            json.append("{\"id\":\"").append(AgentGoalJson.escape(entry.getKey()))
                    .append("\",\"count\":").append(entry.getValue()).append('}');
        }
        json.append("],\"truncated\":").append(truncated || slotsTruncated).append('}');
    }

    /**
     * 逐列采样女仆脚部周围已加载区块的原始方块状态：脚部/头部是否为空、脚部流体类型。
     * 只读取方块自身保存的状态，不把 {@link ServerLevel} 传给支撑、碰撞或形状方法，
     * 避免这些方法访问相邻位置而触发区块加载；结果不推断可行走、路径或可达性。
     */
    private static void appendNearby(StringBuilder json, ServerLevel level, BlockPos origin,
                                     TreeSet<String> unknown) {
        int columns = 0;
        int unavailable = 0;
        int feetAir = 0;
        int headAir = 0;
        int lava = 0;
        int water = 0;

        for (int dx = -RADIUS; dx <= RADIUS; dx++) {
            for (int dz = -RADIUS; dz <= RADIUS; dz++) {
                if (dx * dx + dz * dz > RADIUS * RADIUS) {
                    continue;
                }
                BlockPos feetPos = origin.offset(dx, 0, dz);
                BlockPos groundPos = feetPos.below();
                BlockPos headPos = feetPos.above();
                if (!level.hasChunkAt(groundPos) || !level.hasChunkAt(feetPos)
                        || !level.hasChunkAt(headPos)) {
                    unavailable++;
                    continue;
                }
                columns++;
                BlockState feet = level.getBlockState(feetPos);
                BlockState head = level.getBlockState(headPos);
                if (feet.isAir()) {
                    feetAir++;
                }
                if (head.isAir()) {
                    headAir++;
                }
                FluidState fluid = feet.getFluidState();
                if (fluid.is(FluidTags.LAVA)) {
                    lava++;
                } else if (fluid.is(FluidTags.WATER)) {
                    water++;
                }
            }
        }

        if (unavailable > 0) {
            unknown.add("nearby.chunks");
        }
        json.append(",\"nearby\":{\"radius\":").append(RADIUS)
                .append(",\"columns_sampled\":").append(columns)
                .append(",\"columns_unavailable\":").append(unavailable)
                .append(",\"feet_air_samples\":").append(feetAir)
                .append(",\"head_air_samples\":").append(headAir)
                .append(",\"lava_samples\":").append(lava)
                .append(",\"water_samples\":").append(water)
                .append(",\"sample_semantics\":\"raw loaded block-state samples around the maid's ")
                .append("foot level; not a path, walkability, support, or collision result\"}");
    }

    /**
     * 追加少量已加载、可见且有支撑的探索落脚候选，以及当前阶段朝真实可见资源的安全站位。
     * 候选只用于扩大观察方向，不是可达或保留承诺；模型选择后仍走普通 navigate 的原有
     * 路径、距离、预算和回执。埋藏或被遮挡的资源样本不会出现在这里。
     */
    private static void appendScoutCandidates(StringBuilder json, AgentScoutObservation.Scan scan,
                                              TreeSet<String> unknown) {
        if (scan.unloadedColumns() > 0) {
            unknown.add("scout_candidates.chunks");
        }
        json.append(",\"scout_candidates\":{\"target\":\"")
                .append(scan.target().jsonName())
                .append("\",\"min_distance\":")
                .append(AgentScoutObservation.MIN_DISTANCE)
                .append(",\"max_distance\":").append(AgentScoutObservation.MAX_DISTANCE)
                .append(",\"max_candidates\":").append(AgentScoutObservation.MAX_CANDIDATES)
                .append(",\"max_approaches\":").append(AgentScoutObservation.MAX_APPROACHES)
                .append(",\"columns_sampled\":").append(scan.columnsSampled())
                .append(",\"unloaded_columns\":").append(scan.unloadedColumns())
                .append(",\"candidates\":[");
        boolean first = true;
        for (BlockPos pos : scan.candidates()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            appendPosition(json, pos);
        }
        json.append("],\"resource_approaches\":[");
        first = true;
        for (AgentScoutObservation.Approach approach : scan.approaches()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(approach.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(approach.id()))
                    .append("\",\"target\":");
            appendPosition(json, approach.resource());
            json.append(",\"stand\":");
            appendPosition(json, approach.stand());
            json.append('}');
        }
        json.append("],\"sample_semantics\":\"bounded loaded surface footholds with empty feet/head, ")
                .append("solid non-fluid support, no obvious dangerous floor, and a conservative ")
                .append("line of sight from the maid's eyes; resource_approaches list only exposed ")
                .append("blocks of the current target kind (stone after a wooden pickaxe, iron ore ")
                .append("with a stone pickaxe) that are visible from the maid's eyes and from a ")
                .append("nearby safe stand within the same exploration range; buried or occluded ")
                .append("blocks are never listed; not reachable, walkable, reserved, or ")
                .append("path-validated; navigation still checks the route\"}");
    }

    static String compactCoordinates(AgentScoutObservation.Scan scout,
                                     AgentOreObservation.ResourceScan scan,
                                     AgentCraftAction.PlaceScan placeScan) {
        return compactCoordinates(scout, scan, placeScan, AgentFirstIngotPrerequisites.TableMemory.NONE,
                null);
    }

    /**
     * 超过完整输出预算时的紧凑关键坐标块。复用同一轮已经算出的探索、资源、放置与
     * 工作台记忆，不重扫世界；只裁剪条数，保持与普通观察相同的对象/数组类型。
     */
    static String compactCoordinates(AgentScoutObservation.Scan scout,
                                     AgentOreObservation.ResourceScan scan,
                                     AgentCraftAction.PlaceScan placeScan,
                                     AgentFirstIngotPrerequisites.TableMemory tableMemory) {
        return compactCoordinates(scout, scan, placeScan, tableMemory, null);
    }

    /**
     * 紧凑输出仍保留当轮探挖候选；候选本身已由服务端守卫与当轮预算筛过，不重扫世界。
     */
    static String compactCoordinates(AgentScoutObservation.Scan scout,
                                     AgentOreObservation.ResourceScan scan,
                                     AgentCraftAction.PlaceScan placeScan,
                                     AgentFirstIngotPrerequisites.TableMemory tableMemory,
                                     String prospectJson) {
        return compactCoordinates(scout, scan, placeScan, tableMemory, prospectJson, null);
    }

    /**
     * 紧凑输出仍保留当轮探挖候选与目标内已见资源记忆；候选本身已由服务端守卫与当轮预算
     * 筛过，记忆条目也有固定上限，不重扫世界。
     */
    static String compactCoordinates(AgentScoutObservation.Scan scout,
                                     AgentOreObservation.ResourceScan scan,
                                     AgentCraftAction.PlaceScan placeScan,
                                     AgentFirstIngotPrerequisites.TableMemory tableMemory,
                                     String prospectJson,
                                     AgentResourceMemory.State resourceMemory) {
        return compactCoordinates(scout, scan, placeScan, tableMemory, prospectJson, resourceMemory, null);
    }

    /**
     * 紧凑输出仍保留已发布编号，确保截断观察里模型看到的号码与完整观察一致；
     * 编号快照由同一轮普通输出计算，不重扫世界。
     */
    static String compactCoordinates(AgentScoutObservation.Scan scout,
                                     AgentOreObservation.ResourceScan scan,
                                     AgentCraftAction.PlaceScan placeScan,
                                     AgentFirstIngotPrerequisites.TableMemory tableMemory,
                                     String prospectJson,
                                     AgentResourceMemory.State resourceMemory,
                                     AgentKnownTargetReference.Registry knownTargets) {
        StringBuilder json = new StringBuilder(512);
        int scoutLimit = Math.min(scout.candidates().size(), 4);
        int approachLimit = Math.min(scout.approaches().size(), 2);
        json.append("\"scout_candidates\":{\"target\":\"")
                .append(scout.target().jsonName()).append("\",\"candidates\":[");
        for (int index = 0; index < scoutLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            appendPosition(json, scout.candidates().get(index));
        }
        json.append("],\"resource_approaches\":[");
        for (int index = 0; index < approachLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentScoutObservation.Approach approach = scout.approaches().get(index);
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(approach.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(approach.id()))
                    .append("\",\"target\":");
            appendPosition(json, approach.resource());
            json.append(",\"stand\":");
            appendPosition(json, approach.stand());
            json.append('}');
        }
        json.append("]}");

        int resourceLimit = Math.min(scan.resources().size(), 3);
        json.append(",\"resources\":{\"samples\":[");
        for (int index = 0; index < resourceLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentOreObservation.ResourceSample sample = scan.resources().get(index);
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(sample.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(sample.id()))
                    .append("\",\"position\":");
            appendPosition(json, sample.position());
            json.append('}');
        }
        json.append("]}");

        int placeLimit = Math.min(placeScan.candidates().size(), 2);
        json.append(",\"place_candidates\":{\"skipped_no_item\":")
                .append(placeScan.skippedNoItem()).append(",\"candidates\":[");
        for (int index = 0; index < placeLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            appendPosition(json, placeScan.candidates().get(index));
        }
        json.append("]}");
        // 紧凑输出仍保留工作台记忆：离开已放工作台时优先回到已知坐标核验，
        // 而不是把剩余木板反复用来重做一台。
        json.append(",\"remembered_crafting_table\":");
        AgentFirstIngotPrerequisites.appendTableMemory(json,
                tableMemory == null ? AgentFirstIngotPrerequisites.TableMemory.NONE : tableMemory);
        json.append(",\"prospect_candidates\":")
                .append(prospectJson == null ? "{\"status\":\"unknown\"}" : prospectJson);
        appendCompactResourceMemory(json, resourceMemory, scout.target().jsonName());
        json.append(",\"known_targets\":").append(knownTargets == null ? "[]" : knownTargets.toJson());
        return json.toString();
    }

    /**
     * 目标内已见资源/已走站点/已失败导航的有界记忆。条目只来自真实的当轮视线与真实到达
     * 回执；它不代表资源仍在或可采，返回后仍须当前视线复核。
     */
    static void appendResourceMemory(StringBuilder json,
                                     AgentResourceMemory.State memory, String targetKind) {
        AgentResourceMemory.State state = memory == null
                ? AgentResourceMemory.State.empty(null, null) : memory;
        var selected = state.selectResources(4, targetKind);
        int resourceLimit = selected.size();
        int visitLimit = Math.min(state.visits().size(), 4);
        int failureLimit = Math.min(state.failures().size(), 3);
        json.append(",\"resource_memory\":{\"goal_scoped\":true,\"resources\":[");
        for (int index = 0; index < resourceLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentResourceMemory.Resource resource = selected.get(index);
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(resource.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(resource.id()))
                    .append("\",\"position\":");
            appendPosition(json, resource.position());
            json.append(",\"stand\":");
            appendPosition(json, resource.stand());
            json.append('}');
        }
        appendConsumedStone(json, state);
        json.append(",\"visited\":[");
        for (int index = 0; index < visitLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            appendPosition(json, state.visits().get(state.visits().size() - visitLimit + index));
        }
        json.append("],\"failed_destinations\":[");
        for (int index = 0; index < failureLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentResourceMemory.Failure failure = state.failures()
                    .get(state.failures().size() - failureLimit + index);
            json.append("{\"target\":");
            appendPosition(json, failure.target());
            json.append(",\"from\":");
            appendPosition(json, failure.from());
            json.append(",\"reason\":\"").append(AgentGoalJson.escape(failure.reason()))
                    .append("\"}");
        }
        json.append("],\"sample_semantics\":\"only resources previously confirmed by a real line ")
                .append("of sight from a real maid stand, real arrived exploration stands, and real ")
                .append("navigation failures; bounded per goal and cleared on goal/dimension change; ")
                .append("remembered coordinates are return-to-observe only and are never mined without ")
                .append("a fresh current sight check; hidden blocks are never recorded\"}");
    }

    private static void appendConsumedStone(StringBuilder json, AgentResourceMemory.State state) {
        json.append("],\"consumed_resources\":[");
        for (int i = 0; i < state.consumedStone().size(); i++) {
            if (i > 0) json.append(',');
            json.append("{\"kind\":\"stone\",\"position\":");
            appendPosition(json, state.consumedStone().get(i));
            json.append('}');
        }
        json.append(']');
    }

    /** 超预算紧凑输出中的同一记忆，只保留更少条目；不重算世界。 */
    private static void appendCompactResourceMemory(StringBuilder json,
                                                    AgentResourceMemory.State memory, String targetKind) {
        AgentResourceMemory.State state = memory == null
                ? AgentResourceMemory.State.empty(null, null) : memory;
        var selected = state.selectResources(2, targetKind);
        int resourceLimit = selected.size();
        json.append(",\"resource_memory\":{\"resources\":[");
        for (int index = 0; index < resourceLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            AgentResourceMemory.Resource resource = selected.get(index);
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(resource.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(resource.id()))
                    .append("\",\"position\":");
            appendPosition(json, resource.position());
            json.append(",\"stand\":");
            appendPosition(json, resource.stand());
            json.append('}');
        }
        int visitLimit = Math.min(state.visits().size(), 2);
        appendConsumedStone(json, state);
        json.append(",\"visited\":[");
        for (int index = 0; index < visitLimit; index++) {
            if (index > 0) {
                json.append(',');
            }
            appendPosition(json, state.visits().get(state.visits().size() - visitLimit + index));
        }
        json.append("]}");
    }

    static String heldReturnObservation(AgentGoal goal, BlockPos feet, String failedReturnJson) {
        return heldReturnObservation(goal, feet, failedReturnJson, failedReturnJson != null, null);
    }

    static String heldReturnObservation(AgentGoal goal, BlockPos feet, String failedReturnJson, boolean available, String recoveryJson) {
        StringBuilder json = new StringBuilder(512);
        json.append("{\"ok\":true,\"goal\":{\"id\":\"").append(AgentGoalJson.escape(goal.id()))
                .append("\",\"perception_mode\":\"").append(goal.perceptionMode().id())
                .append("\",\"request\":\"").append(AgentGoalJson.escape(goal.requestText())).append('"');
        appendCaveRoute(json, goal.caveRoute());
        json.append("},\"maid\":{\"dimension\":\"")
                .append(AgentGoalJson.escape(goal.dimension().location().toString()))
                .append("\",\"position\":");
        appendPosition(json, feet);
        json.append("},\"failed_action\":");
        if (failedReturnJson != null) {
            json.append(failedReturnJson);
        } else {
            json.append("{\"status\":\"unknown\"}");
        }
        json.append(",\"recovery_action\":").append(recoveryJson == null ? "null" : recoveryJson);
        json.append(",\"action_options\":{\"status\":\"available\",\"reason\":\"cave_return_unverified\",\"options\":[{\"action\":\"wait\",\"reason\":\"cave_return_unverified\"}");
        if (available && failedReturnJson != null && goal.caveRoute() != null
                && "cave_return_unreachable".equals(goal.caveRoute().returnReason())
                && !goal.caveRoute().route().isEmpty()) {
            BlockPos tail = goal.caveRoute().route().get(goal.caveRoute().route().size() - 1);
            json.append(",{\"action\":\"navigate\",\"x\":").append(tail.getX())
                    .append(",\"y\":").append(tail.getY()).append(",\"z\":").append(tail.getZ()).append('}');
        }
        return json.append("],\"truncated\":false}}").toString();
    }

    private static void appendCaveRoute(StringBuilder json, AgentCaveRoute route) {
        if (route == null) return;
        json.append(",\"cave_phase\":\"").append(route.phase().name())
                .append("\",\"cave_area_remaining\":").append(route.remainingAreaTicks())
                .append(",\"cave_return_reason\":\"").append(AgentGoalJson.escape(route.returnReason())).append('"')
                .append(",\"cave_route_tail\":");
        appendPosition(json, route.route().get(route.route().size() - 1));
    }

    private static void appendCaveLanding(StringBuilder json, AgentCaveRoute route) {
        AgentCaveRoute.Landing landing = route == null ? null : route.latestLanding();
        if (landing == null) return;
        json.append(",\"cave_landing\":{\"from\":");
        appendPosition(json, landing.from());
        json.append(",\"expected\":");
        appendPosition(json, landing.expected());
        json.append(",\"actual\":");
        appendPosition(json, landing.actual());
        json.append(",\"return_path\":\"unverified\"}");
    }

    private static void appendPosition(StringBuilder json, BlockPos pos) {
        json.append("{\"x\":").append(pos.getX())
                .append(",\"y\":").append(pos.getY())
                .append(",\"z\":").append(pos.getZ()).append('}');
    }

    /**
     * 追加有界、保守可见的原木/石头/工作台熔炉样本。只输出已加载区块中与女仆眼睛之间
     * 满足空气通道的方块；遮挡样本不输出，也不提供候选计数。
     */
    private static void appendResources(StringBuilder json, AgentOreObservation.ResourceScan scan,
                                        TreeSet<String> unknown) {
        if (scan.unloadedPositions() > 0) {
            unknown.add("resources.chunks");
        }
        if (scan.scanTruncated()) {
            unknown.add("resources.more_positions");
        }
        if (scan.resourcesTruncated()) {
            unknown.add("resources.more_visible");
        }
        if (scan.partial()) {
            unknown.add("resources.partial");
        }
        json.append(",\"resources\":{\"horizontal_radius\":").append(AgentOreObservation.HORIZONTAL_RADIUS)
                .append(",\"vertical_radius\":").append(AgentOreObservation.VERTICAL_RADIUS)
                .append(",\"max_logs\":").append(AgentOreObservation.MAX_LOGS)
                .append(",\"max_stone\":").append(AgentOreObservation.MAX_STONE)
                .append(",\"max_stations\":").append(AgentOreObservation.MAX_STATIONS)
                .append(",\"positions_inspected\":").append(scan.positionsInspected())
                .append(",\"chunks_read\":").append(scan.chunksRead())
                .append(",\"unloaded_positions\":").append(scan.unloadedPositions())
                .append(",\"samples\":[");
        boolean first = true;
        for (AgentOreObservation.ResourceSample sample : scan.resources()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            BlockPos pos = sample.position();
            json.append("{\"kind\":\"").append(AgentGoalJson.escape(sample.kind()))
                    .append("\",\"id\":\"").append(AgentGoalJson.escape(sample.id()))
                    .append("\",\"position\":{\"x\":").append(pos.getX())
                    .append(",\"y\":").append(pos.getY())
                    .append(",\"z\":").append(pos.getZ()).append("}}");
        }
        json.append("],\"sample_semantics\":\"bounded loaded log/vanilla-stone/observed-ore/crafting-table/")
                .append("furnace block states with a clear conservative air corridor from the ")
                .append("maid's eyes; occluded samples are omitted; not reachable or obtained\"}");
    }

    /**
     * 追加有界铁矿发现结果。只包含已加载区块中、且与女仆眼睛之间满足保守空气通道的样本；
     * 被遮挡或无法确认视线的方块不会出现，也不产生候选/遮挡计数。只有采样位置所在区块
     * 未加载或触发固定预算时才通过 unknown 明确标记缺失信息。
     */
    private static void appendOres(StringBuilder json, AgentOreObservation.Scan scan,
                                   TreeSet<String> unknown) {
        if (scan.unloadedPositions() > 0) {
            unknown.add("ores.chunks");
        }
        if (scan.scanTruncated()) {
            unknown.add("ores.more_positions");
        }
        if (scan.resultsTruncated()) {
            unknown.add("ores.more_visible");
        }
        if (scan.partial()) {
            unknown.add("ores.partial");
        }
        json.append(",\"ores\":{\"horizontal_radius\":").append(AgentOreObservation.HORIZONTAL_RADIUS)
                .append(",\"vertical_radius\":").append(AgentOreObservation.VERTICAL_RADIUS)
                .append(",\"positions_inspected\":").append(scan.positionsInspected())
                .append(",\"max_positions\":").append(AgentOreObservation.MAX_POSITIONS)
                .append(",\"chunks_read\":").append(scan.chunksRead())
                .append(",\"max_samples\":").append(AgentOreObservation.MAX_RESULTS)
                .append(",\"unloaded_positions\":").append(scan.unloadedPositions())
                .append(",\"partial\":").append(scan.partial())
                .append(",\"samples\":[");
        boolean first = true;
        for (AgentOreObservation.Sample sample : scan.samples()) {
            if (!first) {
                json.append(',');
            }
            first = false;
            BlockPos pos = sample.position();
            json.append("{\"id\":\"").append(AgentGoalJson.escape(sample.id()))
                    .append("\",\"position\":{\"x\":").append(pos.getX())
                    .append(",\"y\":").append(pos.getY())
                    .append(",\"z\":").append(pos.getZ()).append("}}");
        }
        json.append("],\"sample_semantics\":\"loaded iron-ore block states with a clear conservative ")
                .append("air corridor from the maid's eyes; occluded or unconfirmed lines are ")
                .append("omitted without a candidate count; not reachable, mineable, reserved, or ")
                .append("obtained\"}");
    }

    private static double round(float value) {
        return Math.round(value * 10.0F) / 10.0D;
    }
}
