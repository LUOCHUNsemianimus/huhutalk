package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.agent.AgentGroupMining;
import com.huhutalk.core.social.GroupActivity.Block;
import com.huhutalk.core.social.GroupActivity.Place;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Finds distinct, mutually visible stands near the two recorded mining trails. */
final class GroupMiningHandoff {
    private static final int RANGE_SQUARED = 24 * 24;
    private static final int MAX_PAIRS = 192;
    private static final int PAIRS_PER_TICK = 4;
    private static final int MAX_LEGS = 4;
    private static final int LEG_TICKS = 12 * 20;

    private final LinkedHashSet<BlockPos> trail = new LinkedHashSet<>();
    private final HashSet<MiningMeeting> tried = new HashSet<>();
    private final HashSet<BlockPos> supports = new HashSet<>();
    private final Map<BlockPos, Boolean> leaderPaths = new HashMap<>();
    private final Map<BlockPos, Boolean> workerPaths = new HashMap<>();
    private List<MiningMeeting> candidates = List.of();
    private int next;
    private MiningMeeting meeting;
    private long legEnds;
    private boolean leaderStarted;
    private boolean workerStarted;
    private long readySince = -1;

    void includeRendezvous(Place anchor) {
        var point = anchor.position();
        var stand = new BlockPos(point.x(), point.y(), point.z());
        for (var pos : BlockPos.withinManhattan(stand, 2, 1, 2)) trail.add(pos.immutable());
    }

    boolean arrivedAtMeeting(Entity head, Entity aide) {
        return meeting != null && MiningMeeting.nearStand(head.position(), meeting.leader())
                && MiningMeeting.nearStand(aide.position(), meeting.worker()) && canMeetNow(head, aide);
    }

    static boolean closeForWork(Entity head, Entity aide) {
        return head instanceof EntityMaid leader && aide instanceof EntityMaid worker
                && head.distanceToSqr(aide) <= 2.25 && AgentGroupMining.safeVisibleStands(leader, worker);
    }

    static Place initialRendezvous(Entity head, Entity aide, Place anchor) {
        if (!(head instanceof EntityMaid leader) || !(aide instanceof EntityMaid worker)) return null;
        var search = new GroupMiningHandoff(Map.of());
        search.includeRendezvous(anchor);
        var choices = search.candidates(leader, worker);
        for (var pair : choices.stream().limit(24).toList()) {
            if (visible(leader, worker, pair) && reachable(leader, pair.leader(), search.leaderPaths)
                    && reachable(worker, pair.worker(), search.workerPaths)) return place(head, pair.leader());
        }
        // A protected, usable pair can be reconsidered with the live passage repair after departure.
        return choices.stream().filter(pair -> visible(leader, worker, pair))
                .findFirst().map(pair -> place(head, pair.leader())).orElse(null);
    }

    GroupMiningHandoff(Map<String, List<Block>> trails) {
        for (var points : trails.values()) {
            for (var point : points) {
                var stand = new BlockPos(point.x(), point.y(), point.z());
                trail.add(stand);
                supports.add(stand.below());
            }
        }
    }

    static boolean canMeetNow(Entity leader, Entity worker) {
        return leader instanceof EntityMaid head && worker instanceof EntityMaid aide
                && AgentGroupMining.canHandoffAtCurrentStands(aide, head);
    }

    boolean waitForTransfer(GroupActivity activity, GroupActivity.Member leader, Entity head,
                            GroupActivity.Member worker, Entity aide, long now) {
        if (readySince < 0) {
            readySince = now;
            stopWalks(activity, leader, head, worker, aide);
            meeting = null;
            candidates = List.of();
        }
        return now - readySince >= 100;
    }

    void transferProgress(long now) {
        readySince = now;
    }

    String approach(MinecraftServer server, GroupActivity activity, GroupActivity.Member leader, Entity head,
                    GroupActivity.Member worker, Entity aide, long now) {
        readySince = -1;
        if (!(head instanceof EntityMaid leadMaid) || !(aide instanceof EntityMaid workMaid)
                || head.level() != aide.level()) return "diamond_handoff_no_path/different_level_or_member";

        var id = activity.plan().id();
        if (meeting == null && (MaidPicnicMovement.followingMiningLeg(head, id)
                || MaidPicnicMovement.followingMiningLeg(aide, id))) return null;
        if (meeting != null && now < legEnds) {
            if (!leaderStarted) leaderStarted = MaidPicnicMovement.walkToHandoff(head, id, place(head, meeting.leader()));
            if (!workerStarted) workerStarted = MaidPicnicMovement.walkToHandoff(aide, id, place(aide, meeting.worker()));
            return null;
        }
        if (meeting != null) {
            GroupMining.traceWork(id, "diamond_handoff_leg_expired", meeting.toString());
            meeting = null;
            candidates = List.of();
        }
        if (candidates.isEmpty()) {
            if (!head.onGround() || !aide.onGround()) return null;
            stopWalks(activity, leader, head, worker, aide);
            candidates = tried.size() < MAX_LEGS ? candidates(leadMaid, workMaid) : List.of();
            leaderPaths.clear();
            workerPaths.clear();
            next = 0;
        }
        for (int probe = 0; probe < PAIRS_PER_TICK && next < candidates.size(); probe++) {
            var candidate = candidates.get(next++);
            if (!visible(leadMaid, workMaid, candidate)
                    || !reachable(leadMaid, candidate.leader(), leaderPaths)
                    || !reachable(workMaid, candidate.worker(), workerPaths)) continue;
            meeting = candidate;
            tried.add(meeting);
            legEnds = now + LEG_TICKS;
            leaderStarted = false;
            workerStarted = false;
            GroupMining.traceWork(id, "diamond_handoff_route", meeting.toString());
            return null;
        }
        if (next < candidates.size()) return null;
        var workerRepair = repair(server, activity, worker, workMaid, leadMaid, leaderPaths);
        var leaderRepair = unavailable(workerRepair)
                ? repair(server, activity, leader, leadMaid, workMaid, workerPaths) : null;
        if (!unavailable(workerRepair) || !unavailable(leaderRepair)) {
            candidates = List.of();
            return null;
        }
        return "diamond_handoff_no_path/pairs_checked=" + next + "/legs=" + tried.size()
                + "/worker=" + workerRepair + "/leader=" + leaderRepair;
    }

    private AgentGroupMining.HandoffClearance repair(MinecraftServer server, GroupActivity activity,
                                                      GroupActivity.Member member, EntityMaid mover, EntityMaid peer,
                                                      Map<BlockPos, Boolean> peerPaths) {
        var result = AgentGroupMining.clearHandoffTread(server, activity, member, mover,
                nearbyExits(mover, peer, peerPaths), supports);
        if (result != null) GroupMining.traceWork(activity.plan().id(), "diamond_passage_repair",
                result.cell().toShortString() + "/" + result.reason());
        return result;
    }

    private static boolean unavailable(AgentGroupMining.HandoffClearance repair) {
        return repair == null || repair.reason().startsWith("egress_no_supported_route")
                || repair.reason().startsWith("egress_edit_budget_exhausted");
    }

    private List<MiningMeeting> candidates(EntityMaid head, EntityMaid aide) {
        var leader = head.blockPosition();
        var worker = aide.blockPosition();
        var anchors = new LinkedHashSet<>(trail);
        anchors.add(leader);
        anchors.add(worker);
        var pairs = new HashSet<MiningMeeting>();
        for (var anchor : anchors) {
            if (!nearBoth(anchor, leader, worker)) continue;
            for (var direction : Direction.Plane.HORIZONTAL) {
                for (int dy = -1; dy <= 1; dy++) {
                    var neighbor = anchor.relative(direction).offset(0, dy, 0);
                    if (!nearBoth(neighbor, leader, worker)) continue;
                    pairs.add(new MiningMeeting(anchor, neighbor));
                    pairs.add(new MiningMeeting(neighbor, anchor));
                }
            }
        }
        var leaderStands = new HashMap<BlockPos, Boolean>();
        var workerStands = new HashMap<BlockPos, Boolean>();
        return pairs.stream().filter(pair -> !tried.contains(pair))
                .filter(pair -> !pair.leader().equals(worker) && !pair.worker().equals(leader))
                .filter(pair -> leaderStands.computeIfAbsent(pair.leader(), pos -> AgentGroupMining.rendezvousStand(head, pos))
                        && workerStands.computeIfAbsent(pair.worker(), pos -> AgentGroupMining.rendezvousStand(aide, pos)))
                .sorted(Comparator.comparingDouble((MiningMeeting pair) ->
                                leader.distSqr(pair.leader()) + worker.distSqr(pair.worker()))
                        .thenComparingLong(pair -> pair.leader().asLong())
                        .thenComparingLong(pair -> pair.worker().asLong()))
                .limit(MAX_PAIRS).toList();
    }

    private List<BlockPos> nearbyExits(Entity mover, EntityMaid peer, Map<BlockPos, Boolean> peerPaths) {
        var exits = new LinkedHashSet<BlockPos>();
        var feet = peer.blockPosition();
        for (var direction : Direction.Plane.HORIZONTAL) {
            for (int dy = -1; dy <= 1; dy++) exits.add(feet.relative(direction).offset(0, dy, 0));
        }
        exits.addAll(trail);
        exits.add(feet);
        return exits.stream().filter(stand -> nearBoth(stand, mover.blockPosition(), feet))
                .sorted(Comparator.comparingDouble(mover.blockPosition()::distSqr))
                .limit(24).filter(stand -> reachable(peer, stand, peerPaths)).toList();
    }

    private static boolean nearBoth(BlockPos point, BlockPos leader, BlockPos worker) {
        return point.distSqr(leader) <= RANGE_SQUARED && point.distSqr(worker) <= RANGE_SQUARED;
    }

    private static boolean reachable(EntityMaid maid, BlockPos stand, Map<BlockPos, Boolean> cache) {
        return cache.computeIfAbsent(stand, pos -> maid.blockPosition().equals(pos)
                ? maid.onGround() && AgentGroupMining.rendezvousStand(maid, pos)
                : AgentGroupMining.rendezvousPath(maid, pos) != null);
    }

    private static boolean visible(EntityMaid leader, EntityMaid worker, MiningMeeting pair) {
        if (!leader.level().hasChunkAt(pair.leader()) || !worker.level().hasChunkAt(pair.worker())) return false;
        var from = Vec3.atBottomCenterOf(pair.worker()).add(0, worker.getEyeHeight(), 0);
        var to = Vec3.atBottomCenterOf(pair.leader()).add(0, leader.getEyeHeight(), 0);
        return worker.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, worker)).getType() == HitResult.Type.MISS;
    }

    static void stopWalks(GroupActivity activity, GroupActivity.Member leader, Entity head,
                                  GroupActivity.Member worker, Entity aide) {
        var id = activity.plan().id();
        MaidPicnicMovement.followTrail(head, id, leader.original(), MaidPicnicMovement.position(head));
        MaidPicnicMovement.followTrail(aide, id, worker.original(), MaidPicnicMovement.position(aide));
    }

    private static Place place(Entity maid, BlockPos pos) {
        return new Place(maid.level().dimension().location().toString(), new Block(pos.getX(), pos.getY(), pos.getZ()));
    }
}

record MiningMeeting(BlockPos leader, BlockPos worker) {
    static boolean nearStand(Vec3 feet, BlockPos stand) {
        double x = feet.x - (stand.getX() + .5);
        double z = feet.z - (stand.getZ() + .5);
        return x * x + z * z <= .8 * .8 && Math.abs(feet.y - stand.getY()) <= .5;
    }
}
