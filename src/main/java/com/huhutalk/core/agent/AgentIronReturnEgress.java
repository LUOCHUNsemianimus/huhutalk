package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.pathfinder.Path;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.Predicate;

/** Repairs a dry staircase back to a supported stand on the recorded outbound trail. */
final class AgentIronReturnEgress {
    private static final int MAX_EXITS = 4;
    private static final int MAX_EDITS = 72;
    private static final int MAX_REJECTED_EDGES = 32;
    private static final int REPLAN_DELAY = 40;

    record Decision(Path path, String reason) {}
    private record Edge(BlockPos from, BlockPos to) {}

    private final ArrayDeque<BlockPos> route = new ArrayDeque<>();
    private final HashSet<Edge> rejected = new HashSet<>();
    private BlockPos exit;
    private BlockPos searchStart;
    private int nextAnchor;
    private List<BlockPos> searchAnchors = List.of();
    private int anchorsLeft;
    private Edge walking;
    private long nextSearch;
    private int edits;
    private String waitingReason = "egress_no_supported_route";

    boolean active() {
        return !route.isEmpty();
    }

    void settleStep(EntityMaid maid, long now) {
        if (walking == null) return;
        if (walking.to().equals(maid.blockPosition())) {
            route.removeFirst();
        } else {
            reject(maid, walking, null, "egress_step_not_reached", now);
        }
        walking = null;
    }

    void resetRoute() {
        route.clear();
        walking = null;
    }

    Decision next(AgentIronReturnState trip, EntityMaid maid, ServerLevel level, ServerPlayer owner,
                  AgentGoal goal, long now) {
        return next(trip.trail(), null, trip.productionFurnace(), maid, level, owner, goal, now, true, pos -> false);
    }

    Decision next(List<BlockPos> anchors, BlockPos ownTable, BlockPos ownFurnace, EntityMaid maid, ServerLevel level,
                  ServerPlayer owner, AgentGoal goal, long now, boolean ascendingOnly,
                  Predicate<BlockPos> protectedSupport) {
        BlockPos feet = maid.blockPosition();
        if (!AgentScoutObservation.MaidFooting.isGroundedStand(level, maid)) return waitFor("egress_unsafe_footing");
        String item = AgentCraftAction.recoverySupportItem(maid);
        boolean canEdit = edits < MAX_EDITS;
        if (route.isEmpty()) {
            if (now < nextSearch) return waitFor(waitingReason);
            nextSearch = now + REPLAN_DELAY;
            if (!plan(anchors, ownTable, ownFurnace, maid, level, owner, feet, item != null, canEdit,
                    ascendingOnly, protectedSupport)) {
                // A transient protection, obstruction or failed walk can change while the maid is waiting.
                if (!ascendingOnly && anchorsLeft > 0) {
                    waitingReason = "egress_search_pending";
                } else {
                    rejected.clear();
                    waitingReason = canEdit ? "egress_no_supported_route" : "egress_edit_budget_exhausted";
                }
                return waitFor(waitingReason);
            }
        }

        var edge = new Edge(feet, route.getFirst());
        var step = AgentProductionRoute.egressStep(level, feet, edge.to(), exit, true, item != null);
        if (step == null || !maid.isWithinRestriction(edge.to()) || !level.mayInteract(owner, edge.to())) {
            return reject(maid, edge, null, "egress_terrain_changed", now);
        }
        BlockPos support = step.supportToPlace();
        if (support != null) {
            if (!canEdit || !mayPlace(level, maid, owner, support)) {
                return reject(maid, edge, support, "egress_support_denied", now);
            }
            var outcome = AgentCraftAction.placeBasic(level, maid, goal, item, support);
            if (!outcome.ok()) return reject(maid, edge, support, outcome.reason(), now);
            return edited(maid, edge, support, item, "egress_placed_support");
        }
        if (!step.clearance().isEmpty()) {
            if (!canEdit) return reject(maid, edge, null, "egress_edit_budget_exhausted", now);
            for (BlockPos cell : step.clearance()) {
                if (protectedSupport.test(cell) || !mayCut(level, maid, owner, cell, ownTable, ownFurnace)) continue;
                var before = AgentProductionRoute.loaded(level, cell);
                var outcome = AgentResourceAction.breakRegisteredBlock(level, maid, goal, cell, before);
                if (!outcome.ok()) return reject(maid, edge, cell, outcome.reason(), now);
                return edited(maid, edge, cell, BuiltInRegistries.BLOCK.getKey(before.getBlock()).toString(), "egress_cut");
            }
            return reject(maid, edge, step.clearance().getFirst(), "egress_clearance_denied", now);
        }

        Path path = AgentMaterialRun.pathTo(maid, level, edge.to(), true);
        if (path == null || !AgentMaterialRun.reversible(level, path, maid)) {
            return reject(maid, edge, null, "egress_step_unreachable", now);
        }
        walking = edge;
        return new Decision(path, "egress_walking");
    }

    private boolean plan(List<BlockPos> trail, BlockPos ownTable, BlockPos ownFurnace, EntityMaid maid, ServerLevel level,
                         ServerPlayer owner, BlockPos feet, boolean hasSupportItem, boolean canEdit,
                         boolean ascendingOnly, Predicate<BlockPos> protectedSupport) {
        int probes = 0;
        var safeSites = new HashMap<BlockPos, Boolean>();
        if (trail.isEmpty()) return false;
        if (!feet.equals(searchStart) || !searchAnchors.equals(trail)) {
            searchStart = feet;
            searchAnchors = trail;
            nextAnchor = 0;
            anchorsLeft = trail.size();
        }
        if (anchorsLeft == 0) anchorsLeft = trail.size();
        // Rotate the bounded probe window so disconnected surface stands cannot starve nearer exits.
        while (anchorsLeft > 0 && probes < MAX_EXITS) {
            BlockPos anchor = trail.get(nextAnchor);
            if (++nextAnchor == trail.size()) nextAnchor = 0;
            anchorsLeft--;
            if (anchor.equals(feet) || (ascendingOnly && anchor.getY() <= feet.getY())
                    || !maid.isWithinRestriction(anchor) || !level.mayInteract(owner, anchor)
                    || !AgentScoutObservation.isUsableStand(level, anchor)) continue;
            if (AgentProductionRoute.horizontal(feet, anchor) > 24 || Math.abs(anchor.getY() - feet.getY()) > 32) continue;
            probes++;
            route.addAll(AgentProductionRoute.planToStand(feet, anchor, (from, to) -> {
                if ((ascendingOnly && to.getY() > anchor.getY()) || rejected.contains(new Edge(from, to))
                        || !maid.isWithinRestriction(to) || !level.mayInteract(owner, to)) return null;
                boolean first = from.equals(feet);
                var step = AgentProductionRoute.egressStep(level, from, to, anchor, first, hasSupportItem && canEdit);
                if (step == null || (!canEdit && !step.clearance().isEmpty())) return null;
                for (BlockPos cell : step.clearance()) {
                    if (!safeSites.computeIfAbsent(cell, pos -> !protectedSupport.test(pos)
                            && maid.isWithinRestriction(pos) && level.mayInteract(owner, pos)
                            && AgentProspectGuard.productionSiteClear(level, maid, pos, ownTable, ownFurnace))) return null;
                }
                if (step.supportToPlace() != null && !(first ? mayPlace(level, maid, owner, step.supportToPlace())
                        : level.mayInteract(owner, step.supportToPlace()))) return null;
                if (first && step.supportToPlace() == null && !step.clearance().isEmpty()
                        && step.clearance().stream().noneMatch(cell -> mayCut(level, maid, owner, cell, ownTable, ownFurnace))) return null;
                return step;
            }));
            if (!route.isEmpty()) {
                exit = anchor;
                HuhuTalk.LOGGER.info("Iron return egress maid={} feet={} next={} exit={} steps={}", maid.getUUID(),
                        feet.toShortString(), route.getFirst().toShortString(), exit.toShortString(), route.size());
                return true;
            }
        }
        return false;
    }

    private static boolean mayCut(ServerLevel level, EntityMaid maid, ServerPlayer owner, BlockPos cell,
                                  BlockPos ownTable, BlockPos ownFurnace) {
        return AgentProductionRoute.clearable(level, cell) && maid.isWithinRestriction(cell)
                && level.mayInteract(owner, cell)
                && AgentProspectGuard.productionSiteClear(level, maid, cell, ownTable, ownFurnace)
                && AgentToolUse.hit(level, maid, cell, null) != null && maid.canDestroyBlock(cell);
    }

    private static boolean mayPlace(ServerLevel level, EntityMaid maid, ServerPlayer owner, BlockPos support) {
        return maid.isWithinRestriction(support) && level.mayInteract(owner, support)
                && AgentCraftAction.canPlaceRecoverySupport(level, maid, support);
    }

    private Decision edited(EntityMaid maid, Edge edge, BlockPos cell, String block, String action) {
        edits++;
        HuhuTalk.LOGGER.info("Iron return egress maid={} feet={} next={} cell={} block={} action={} edits={}",
                maid.getUUID(), edge.from().toShortString(), edge.to().toShortString(), cell.toShortString(), block, action, edits);
        return waitFor(action);
    }

    private Decision reject(EntityMaid maid, Edge edge, BlockPos cell, String reason, long now) {
        if (rejected.size() == MAX_REJECTED_EDGES) rejected.clear();
        if (rejected.add(edge)) {
            HuhuTalk.LOGGER.info("Iron return egress maid={} feet={} next={} cell={} blocked={}", maid.getUUID(),
                    edge.from().toShortString(), edge.to().toShortString(), cell, reason);
        }
        resetRoute();
        nextSearch = now;
        return waitFor(reason);
    }

    private static Decision waitFor(String reason) {
        return new Decision(null, reason);
    }
}
