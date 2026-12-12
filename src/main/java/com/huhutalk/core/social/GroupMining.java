package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.SystemText;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.agent.AgentGroupMining;
import com.huhutalk.core.social.GroupActivity.Consent;
import com.huhutalk.core.social.GroupActivity.Diamond;
import com.huhutalk.core.social.GroupActivity.DiamondStage;
import com.huhutalk.core.social.GroupActivity.End;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.GroupActivity.Place;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.integration.maid.MaidActivityObservation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Server-side bridge between group membership, the activity journal and physical Agent work. */
public final class GroupMining {
    private static final String PREFIX = "gui.huhutalk.group.mining.";
    private static final int CAP = 3;
    private static final int MODEL_CALLS = 2;
    private static final int DEPARTURE_DELAY = 200;
    private static final int DURATION = 12 * 60 * 20;
    static final int DIAMOND_DURATION = 45 * 60 * 20;
    private static final int MAX_TRAIL = 512;
    private static final int FOLLOW_DISTANCE_SQUARED = 6 * 6;
    private static final int REGROUP_DISTANCE_SQUARED = 8 * 8;
    private static final int REGROUP_TIMEOUT = 200;
    private static final int RENDEZVOUS_TIMEOUT = 30 * 20;
    private static final int RENDEZVOUS_RANGE_SQUARED = 24 * 24;
    private static final int DAMAGE_WINDOW = 100;
    private static final Map<MinecraftServer, Map<UUID, Run>> RUNS = new WeakHashMap<>();

    private GroupMining() {}

    private static final class Run {
        final Map<String, List<GroupActivity.Block>> trails = new LinkedHashMap<>();
        final Map<String, Integer> gains = new LinkedHashMap<>();
        final Map<UUID, MemberRisk> risks = new LinkedHashMap<>();
        AgentGroupMining agent;
        Scope miner;
        BlockPos ore;
        long regroupSince = -1;
        boolean returnRequested;
        boolean helpRequested;
        int consideredMilestone;
        Diamond pendingDiamond;
        final long startedNanos = System.nanoTime();
        final HashSet<String> diamondReviews = new HashSet<>();
        DiamondStage observedStage;
        long lastWorkNanos = startedNanos;
        int workCompleted;
        int rejectionsAtProgress;
        final HashSet<GroupActivity.Block> triedStationStands = new HashSet<>();
        AgentGroupMining.ExpeditionProgress expeditionProgress;
        boolean decisionPending;
        boolean reachedDeliveryCamp;
        boolean rendezvousComplete;
        GroupMiningHandoff rendezvous;
        GroupMiningHandoff handoff;
        GroupMiningHandoff regroup;
    }

    static boolean isDiamondRequest(String text) {
        String goal = text.strip().replaceFirst("[。！.!]+$", "");
        return goal.equals("等找到第一颗钻石就带回来") || goal.equals("一起去找一颗钻石，找到后带回来")
                || goal.equals("一起去找一颗钻石,找到后带回来");
    }

    static int diamondFixtureLimit(String name, int minimum, int normal) {
        if ("diamond-coop".equals(System.getProperty("huhutalk.acceptanceProfile"))) {
            var raw = System.getenv(name);
            if (raw != null) {
                int limit = Integer.parseInt(raw);
                if (limit < minimum || limit > normal) {
                    throw new IllegalArgumentException(name + " must be " + minimum + ".." + normal);
                }
                return limit;
            }
        }
        return normal;
    }

    private static long wallBudget(GroupActivity activity) {
        return java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                (activity.plan().endsAt() - activity.plan().startsAt()) * 50);
    }

    static void requestDiamond(ServerPlayer player, Group group, long sequence) throws IOException {
        var server = player.getServer();
        UUID id = key(group.id(), "diamond/" + sequence);
        if (!server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player
                || group.member(Actor.player(player.getUUID())) == null) {
            diamondAdmission(id, "rejected", "sender_not_authenticated");
            return;
        }
        if (MaidModPresence.isLoaded()) {
            var owned = new LinkedHashMap<Member, Entity>();
            for (var member : group.members()) {
                if (member.actor().kind() != Kind.MAID) continue;
                if (!player.getUUID().equals(member.owner())) {
                    diamondAdmission(id, "candidate", member.actor().id() + "/different_owner");
                    continue;
                }
                var maid = available(server, group, member, true, true, id);
                if (maid != null) owned.put(member, maid);
            }
            String failure = owned.size() < GroupActivity.MIN_PARTICIPANTS
                    ? "insufficient_eligible_members" : "no_shared_rendezvous";
            for (var leader : owned.entrySet()) {
                for (var worker : owned.entrySet()) {
                    if (leader.getKey().equals(worker.getKey())) continue;
                    String pair = leader.getKey().actor().id() + "/" + worker.getKey().actor().id();
                    var head = leader.getValue();
                    var aide = worker.getValue();
                    if (head.level() != aide.level() || head.distanceToSqr(aide) > RENDEZVOUS_RANGE_SQUARED) {
                        diamondAdmission(id, "pair", pair + "/different_dimension_or_too_far");
                        continue;
                    }
                    var oldTarget = MaidPicnicMovement.position(head);
                    diamondAdmission(id, "pair", pair + "/leader_feet_walkable="
                            + MaidPicnicMovement.canWalkTo(aide, oldTarget) + "/" + oldTarget.position());
                    var meeting = rendezvous(id, pair, head, aide);
                    if (meeting == null) continue;
                    long begins = server.overworld().getGameTime() + DEPARTURE_DELAY;
                    var plan = new GroupActivity.Plan(id, GroupActivity.Source.REAL_AGENT, group.id(), scope(leader.getKey()),
                            List.of(scope(leader.getKey()), scope(worker.getKey())), meeting, begins,
                            begins + 20L * diamondFixtureLimit("HUHUTALK_DIAMOND_COOP_SECONDS", 1, DIAMOND_DURATION / 20));
                    var journal = SpaceService.groupActivities(server);
                    if (!journal.proposeDiamond(plan)) {
                        tell(player, "diamond_unavailable");
                        return;
                    }
                    boolean leaderAccepted = journal.consent(id, scope(leader.getKey()), Consent.ACCEPTED);
                    boolean workerAccepted = journal.consent(id, scope(worker.getKey()), Consent.ACCEPTED);
                    if (!leaderAccepted || !workerAccepted) {
                        failure = "journal_consent_denied/leader=" + leaderAccepted + "/worker=" + workerAccepted;
                        stopMining(journal, id, failure);
                        diamondAdmission(id, "rejected", failure);
                        tell(player, "diamond_unavailable");
                        return;
                    }
                    diamondAdmission(id, "planned", pair + "/" + meeting.position());
                    notice(server, group, head, id, "diamond_invited");
                    return;
                }
            }
            diamondAdmission(id, "rejected", failure);
        } else {
            diamondAdmission(id, "rejected", "maid_mod_missing");
        }
        tell(player, "diamond_unavailable");
    }

    private static Place rendezvous(UUID id, String pair, Entity leader, Entity worker) {
        var start = leader.blockPosition();
        var other = worker.blockPosition();
        var middle = new BlockPos(Math.floorDiv(start.getX() + other.getX(), 2),
                Math.floorDiv(start.getY() + other.getY(), 2), Math.floorDiv(start.getZ() + other.getZ(), 2));
        for (var center : List.of(start, middle, other)) {
            var anchor = new Place(leader.level().dimension().location().toString(),
                    new GroupActivity.Block(center.getX(), center.getY(), center.getZ()));
            var place = GroupMiningHandoff.initialRendezvous(leader, worker, anchor);
            if (place != null) {
                diamondAdmission(id, "stand", pair + "/" + place.position());
                return place;
            }
        }
        return null;
    }

    static void diamondAdmission(UUID id, String step, String detail) {
        if (step.equals("stand")) {
            HuhuTalk.LOGGER.debug("Diamond commission {} {}: {}", id, step, detail);
        } else {
            HuhuTalk.LOGGER.info("Diamond commission {} {}: {}", id, step, detail);
        }
        traceWork(id, "diamond_admission_" + step, detail);
    }

    static boolean isCommand(String text) {
        String command = text.stripLeading();
        return MaidModPresence.isLoaded() && (command.equals("/mining")
                || (command.startsWith("/mining") && command.length() > 7
                && Character.isWhitespace(command.charAt(7))));
    }

    static void handle(ServerPlayer player, Group group, long sequence, String body) throws IOException {
        var server = player.getServer();
        var words = body.strip().split("\\s+");
        var journal = SpaceService.groupActivities(server);
        if (!server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player
                || group.member(Actor.player(player.getUUID())) == null) return;
        if (words.length < 2 || words.length > 3) {
            tell(player, "help");
            return;
        }
        String selector = words.length == 3 ? words[2] : null;
        if (words[1].equals("invite")) {
            Member organizer = null;
            for (var member : group.members()) {
                if (member.actor().kind() == Kind.MAID && player.getUUID().equals(member.owner())
                        && matches(member, selector) && available(server, group, member, true) != null) {
                    organizer = member;
                    break;
                }
            }
            tell(player, organizer != null && propose(server, group, organizer, key(group.id(), "proposal/" + sequence), true)
                    ? "invited" : "unavailable");
            return;
        }
        var activity = journal.latestMining(group.id()).orElse(null);
        if (activity == null) {
            tell(player, "unavailable");
            return;
        }
        UUID id = activity.plan().id();
        switch (words[1]) {
            case "status" -> status(player, group, activity);
            case "cancel" -> tell(player, journal.cancel(id, player.getUUID()) ? "updated" : "unavailable");
            case "accept", "decline", "recall" -> {
                boolean updated = false;
                for (var participant : activity.members()) {
                    var member = find(group, participant.scope());
                    if (member == null || !player.getUUID().equals(member.owner()) || !matches(member, selector)) continue;
                    if (words[1].equals("accept") && available(server, group, member, true, activity.mining().diamond() != null) == null) continue;
                    updated |= switch (words[1]) {
                        case "recall" -> journal.recall(id, player.getUUID(), participant.scope());
                        case "accept" -> journal.consent(id, participant.scope(), Consent.ACCEPTED);
                        default -> journal.consent(id, participant.scope(), Consent.DECLINED);
                    };
                }
                tell(player, updated ? "updated" : "unavailable");
            }
            default -> tell(player, "help");
        }
    }

    private static boolean matches(Member member, String selector) {
        return selector == null || member.actor().id().toString().equalsIgnoreCase(selector)
                || member.name().equalsIgnoreCase(selector);
    }

    static boolean autonomousAvailable(MinecraftServer server, Group group, Member organizer, Entity maid,
                                       GroupChatSchedulingSettings settings, SocialPolicyStore policy) throws IOException {
        if (group == null || !GroupPicnic.allowsAutonomous(settings, group, organizer, policy)
                || available(server, group, organizer, false) != maid) return false;
        return SpaceService.groupActivities(server).inProgress().stream().noneMatch(activity ->
                activity.plan().groupId().equals(group.id()))
                && roster(server, group, organizer, false).stream().anyMatch(member ->
                !member.equals(organizer) && !settings.disabledMaids().contains(member.actor().id()));
    }

    static void recordAutonomous(MinecraftServer server, Group group, Member organizer, Message sent) throws IOException {
        if (!sent.sender().equals(organizer.actor())
                || !propose(server, group, organizer, key(group.id(), "proposal/" + sent.sequence()), false)) {
            throw new SecurityException("Mining organizer is no longer eligible");
        }
    }

    private static boolean propose(MinecraftServer server, Group group, Member organizer, UUID id, boolean ownerRequest)
            throws IOException {
        var journal = SpaceService.groupActivities(server);
        Entity leader = available(server, group, organizer, ownerRequest);
        if (leader == null) return false;
        var roster = roster(server, group, organizer, ownerRequest);
        if (roster.size() < GroupActivity.MIN_PARTICIPANTS) return false;
        long start = server.overworld().getGameTime() + DEPARTURE_DELAY;
        var plan = new GroupActivity.Plan(id, GroupActivity.Source.REAL_AGENT, group.id(), scope(organizer),
                roster.stream().map(GroupMining::scope).toList(), MaidPicnicMovement.position(leader), start, start + DURATION);
        if (!journal.proposeMining(plan, MODEL_CALLS, CAP)) return false;
        if (ownerRequest) GroupChatService.sendAsMaid(server, leader, group.id(), key(id, "notice"), SystemText.of(PREFIX + "invited"));
        return true;
    }

    private static List<Member> roster(MinecraftServer server, Group group, Member organizer, boolean ownerRequest)
            throws IOException {
        Entity leader = MaidGroupChatMembers.resolveReplyContact(server, organizer).maid();
        if (leader == null) return List.of();
        var start = MaidPicnicMovement.position(leader);
        var settings = GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false);
        var result = new ArrayList<Member>();
        for (var member : group.members()) {
            if (member.actor().kind() != Kind.MAID || (!ownerRequest && settings.disabledMaids().contains(member.actor().id()))) continue;
            var maid = available(server, group, member, ownerRequest);
            if (maid != null && maid.level() == leader.level() && maid.distanceToSqr(leader) <= 24 * 24
                    && MaidPicnicMovement.canWalkTo(maid, start)) result.add(member);
        }
        return result;
    }

    private static Entity available(MinecraftServer server, Group group, Member member, boolean ownerRequest) throws IOException {
        return available(server, group, member, ownerRequest, false);
    }

    private static Entity available(MinecraftServer server, Group group, Member member, boolean ownerRequest,
                                    boolean diamond) throws IOException {
        return available(server, group, member, ownerRequest, diamond, null);
    }

    private static Entity available(MinecraftServer server, Group group, Member member, boolean ownerRequest,
                                    boolean diamond, UUID diagnostic) throws IOException {
        if (!member.equals(group.member(member.actor())) || member.actor().kind() != Kind.MAID) return null;
        var contact = MaidGroupChatMembers.resolveReplyContact(server, member);
        var maid = contact.maid();
        String rejected = contact.unavailableReason();
        if (maid != null) {
            var policy = SpaceService.socialPolicy(server);
            var permissions = policy.activityPermissions(scope(member));
            var original = MaidActivityObservation.observeGroupActivity(maid);
            if (!MaidPicnicMovement.canLeave(maid)) rejected = "cannot_leave_current_state_or_home";
            else if (MaidGroupChatMembers.busy(server, member, maid)) rejected = "maid_busy";
            else if (!permissions.autonomousOuting()) rejected = "outing_not_permitted";
            else if (!GroupPicnic.accepts(original.priority(), permissions.pauseWork(), null)) {
                rejected = "priority_" + original.priority() + "/pause_work=" + permissions.pauseWork();
            } else if (!ownerRequest && !GroupPicnic.willing(server, policy, member, maid)) rejected = "maid_unwilling";
            else if (!AgentGroupMining.eligible(server, maid, original, diamond)) rejected = "mining_eligibility_denied";
        }
        if (diagnostic != null) {
            diamondAdmission(diagnostic, "candidate", member.actor().id() + "/"
                    + (rejected == null ? "eligible/" + MaidPicnicMovement.position(maid) + "/on_ground=" + maid.onGround()
                    : rejected));
        }
        return rejected == null ? maid : null;
    }

    public static void tick(MinecraftServer server, GroupActivityService journal) throws IOException {
        if (!server.isSameThread()) return;
        var runs = RUNS.computeIfAbsent(server, ignored -> new LinkedHashMap<>());
        long now = server.overworld().getGameTime();
        for (var activity : journal.inProgress()) {
            if (activity.mining() == null) continue;
            var plan = activity.plan();
            var group = GroupChatService.store(server).group(plan.groupId());
            if (activity.phase() == Phase.PLANNED && now >= plan.startsAt()) {
                if (group == null) stopMining(journal, plan.id(), "group_missing");
                else if (!depart(server, journal, activity, group)) stopMining(journal, plan.id(), "departure_admission_failed");
            } else if (activity.phase() == Phase.ACTIVE) {
                work(server, journal, activity, group, runs.computeIfAbsent(plan.id(), ignored -> new Run()), now);
            }
            var current = journal.find(plan.id()).orElseThrow();
            if (current.phase() != Phase.ACTIVE) close(runs.remove(plan.id()));
            returnMembers(server, journal, current);
        }
        runs.entrySet().removeIf(entry -> {
            if (journal.find(entry.getKey()).filter(activity -> activity.phase() == Phase.ACTIVE).isPresent()) return false;
            close(entry.getValue());
            return true;
        });
    }

    private static boolean depart(MinecraftServer server, GroupActivityService journal, GroupActivity activity, Group group)
            throws IOException {
        UUID id = activity.plan().id();
        boolean diamond = activity.mining().diamond() != null;
        for (var participant : activity.members()) {
            var entry = find(group, participant.scope());
            var maid = entry == null ? null : available(server, group, entry, participant.consent() == Consent.ACCEPTED,
                    diamond, diamond ? id : null);
            boolean ready = maid != null && (diamond || MaidPicnicMovement.canWalkTo(maid, activity.plan().destination()));
            if (diamond && entry == null) diamondAdmission(id, "departure", participant.scope().maidId() + "/member_missing");
            if (participant.consent() == Consent.PENDING) {
                var consent = ready ? Consent.ACCEPTED : Consent.DECLINED;
                if (journal.consent(id, participant.scope(), consent) && maid != null) {
                    GroupChatService.sendAsMaid(server, maid, group.id(), key(id, "consent"),
                            SystemText.of(PREFIX + (ready ? "accepted" : "declined")));
                }
            } else if (!ready && participant.consent() == Consent.ACCEPTED) {
                journal.recall(id, participant.scope().owner(), participant.scope());
            }
        }
        return journal.start(id);
    }

    private static void work(MinecraftServer server, GroupActivityService journal, GroupActivity activity,
                             Group group, Run run, long now) throws IOException {
        var id = activity.plan().id();
        if (run.pendingDiamond != null) saveDiamond(journal, id, run, run.pendingDiamond);
        if (!run.gains.isEmpty()) flush(journal, id, run);
        activity = journal.find(id).orElseThrow();
        if (activity.mining().diamond() != null && activity.mining().diamond().stage() != DiamondStage.DELIVERED
                && (now >= activity.plan().endsAt() || System.nanoTime() - run.startedNanos >= wallBudget(activity))) {
            flush(journal, id, run);
            stopMining(journal, id, "diamond_time_budget_exhausted");
            return;
        }
        if (group == null || (run.returnRequested && (activity.mining().diamond() == null
                || activity.mining().diamond().stage().ordinal() < DiamondStage.BRING_BACK.ordinal()))) {
            if (activity.mining().diamond() != null) flush(journal, id, run);
            stopMining(journal, id, group == null ? "group_missing"
                    : run.helpRequested ? "leader_requested_help" : "leader_requested_return");
            if (group != null && run.helpRequested) {
                var organizerScope = activity.plan().organizer();
                var organizer = activity.members().stream()
                        .filter(member -> member.scope().equals(organizerScope)).findFirst().orElseThrow();
                var maid = live(server, organizer);
                if (maid != null) notice(server, group, maid, id, "diamond_help_return");
            }
            return;
        }
        var members = new LinkedHashMap<GroupActivity.Member, Entity>();
        GroupActivity.Member leader = null;
        for (var member : activity.members()) {
            if (member.participation() != Participation.ACTIVE) continue;
            var maid = live(server, member);
            if (maid != null && (!MaidPicnicMovement.matchesOwner(maid, member.scope())
                    || MaidPicnicMovement.hasNewPriority(maid, id, member.original()))) {
                traceWork(id, "member_yielded", member.scope().maidId());
                journal.yieldToPlayer(id, member.scope());
                return;
            }
            if (maid == null || find(group, member.scope()) == null || journal.activeMember(id, member.scope()).isEmpty()
                    || !MaidSocialModel.hasSpacePhone(maid)) {
                String reason = maid == null ? "member_unavailable" : find(group, member.scope()) == null
                        ? "group_membership_lost" : !MaidSocialModel.hasSpacePhone(maid) ? "member_phone_missing"
                        : "activity_authorization_lost";
                stopMining(journal, id, reason + "/" + member.scope().maidId());
                return;
            }
            members.put(member, maid);
            if (member.scope().equals(activity.plan().organizer())) leader = member;
        }
        if (leader == null) {
            stopMining(journal, id, "leader_unavailable");
            return;
        }
        var diamond = activity.mining().diamond();
        boolean expedition = diamond != null && (diamond.stage() != DiamondStage.PREPARE_LEADER || run.rendezvousComplete);
        boolean nativePause = false;
        for (var maid : members.values()) nativePause |= MaidPicnicMovement.pauseForNativeMovement(maid, id);
        if (nativePause) {
            if (run.agent != null) run.agent.pauseMovement();
            run.regroupSince = -1;
            return;
        }
        for (var entry : members.entrySet()) {
            boolean held = expedition
                    ? MaidPicnicMovement.holdExpedition(entry.getValue(), id, entry.getKey().original())
                    : MaidPicnicMovement.holdMining(entry.getValue(), id, entry.getKey().original());
            if (!held) {
                if (MaidPicnicMovement.hasNewPriority(entry.getValue(), id, entry.getKey().original())) {
                    journal.yieldToPlayer(id, entry.getKey().scope());
                }
                return;
            }
            if (activity.mining().diamond() == null
                    || activity.mining().diamond().stage().ordinal() < DiamondStage.BRING_BACK.ordinal()) {
                noteStand(run, activity, entry.getKey(), entry.getValue());
            }
        }
        if (activity.mining().diamond() != null) {
            workDiamond(server, journal, activity, group, run, now, members, leader);
            return;
        }
        var current = activity;
        var miner = remaining(current, leader) > 0 ? leader : members.keySet().stream()
                .filter(member -> remaining(current, member) > 0).findFirst().orElse(null);
        if (miner == null) {
            flush(journal, id, run);
            journal.finishMining(id, End.MINING_COMPLETE);
            return;
        }
        var head = members.get(miner);
        if (!miner.scope().equals(run.miner)) {
            close(run);
            holdPosition(head, id, miner.original());
            run.miner = miner.scope();
            run.ore = null;
            run.regroupSince = -1;
            run.agent = AgentGroupMining.start(server, activity, miner, head);
            traceWork(id, "mining_batch_started", miner.scope().maidId());
        }
        if (run.agent == null) {
            stopMining(journal, id, "miner_agent_binding_failed/" + miner.scope().maidId());
            return;
        }
        boolean together = true;
        var headPosition = MaidPicnicMovement.position(head);
        var trail = run.trails.get(miner.scope().maidId());
        for (var entry : members.entrySet()) {
            if (entry.getKey().equals(miner)) continue;
            var maid = entry.getValue();
            double gap = maid.distanceToSqr(head);
            var original = entry.getKey().original();
            if (run.ore != null && run.ore.distSqr(head.blockPosition()) <= FOLLOW_DISTANCE_SQUARED
                    && nearOre(maid.blockPosition(), run.ore)) {
                stepAside(maid, id, original, head, run.ore);
            } else if (gap > FOLLOW_DISTANCE_SQUARED) {
                follow(maid, id, trail, headPosition);
            } else {
                holdPosition(maid, id, original);
            }
            together &= gap <= REGROUP_DISTANCE_SQUARED;
        }
        if (server.getTickCount() % 20 == 0) flush(journal, id, run);
        advise(server, journal, activity, leader, members.get(leader), run);
        if (!together) {
            run.agent.pauseMovement();
            if (run.regroupSince < 0) run.regroupSince = now;
            if (now - run.regroupSince >= REGROUP_TIMEOUT) {
                flush(journal, id, run);
                stopMining(journal, id, "team_could_not_regroup/" + miner.scope().maidId());
            }
            return;
        }
        run.regroupSince = -1;
        var progress = run.agent.tick(server, activity, miner, remaining(activity, miner), now);
        addGain(run, miner, progress.gained());
        if (progress.confirmedOre() != null && !progress.confirmedOre().equals(run.ore)) {
            traceWork(id, "ore_selected", miner.scope().maidId() + "/" + progress.confirmedOre().toShortString());
        }
        run.ore = progress.confirmedOre();
        if (!run.gains.isEmpty()) flush(journal, id, run);
        if (progress.gained() >= remaining(current, miner) && members.keySet().stream()
                .allMatch(member -> member.equals(miner) || remaining(current, member) <= 0)) {
            journal.finishMining(id, End.MINING_COMPLETE);
        } else if (progress.stopped() != null) {
            flush(journal, id, run);
            stopMining(journal, id, progress.stopped() + "/" + miner.scope().maidId());
        }
    }

    private static void workDiamond(MinecraftServer server, GroupActivityService journal, GroupActivity activity,
                                    Group group, Run run, long now, Map<GroupActivity.Member, Entity> members,
                                    GroupActivity.Member leader) throws IOException {
        var id = activity.plan().id();
        var ledger = activity.mining().diamond();
        var worker = members.keySet().stream().filter(member -> !member.equals(leader)).findFirst().orElse(null);
        if (worker == null) {
            stopMining(journal, id, "diamond_worker_unavailable");
            return;
        }
        var head = members.get(leader);
        var aide = members.get(worker);
        sampleRisk(id, run, head, now);
        sampleRisk(id, run, aide, now);
        if (ledger.stage() == DiamondStage.PREPARE_LEADER && !run.rendezvousComplete) {
            if (run.rendezvous == null) {
                run.rendezvous = new GroupMiningHandoff(run.trails);
                run.rendezvous.includeRendezvous(activity.plan().destination());
            }
            if (run.rendezvous.arrivedAtMeeting(head, aide)) {
                GroupMiningHandoff.stopWalks(activity, leader, head, worker, aide);
                run.rendezvousComplete = true;
                diamondAdmission(id, "rendezvous_arrived", "leader=" + head.blockPosition().toShortString()
                        + "/worker=" + aide.blockPosition().toShortString());
                return;
            }
            var rejected = run.rendezvous.approach(server, activity, leader, head, worker, aide, now);
            if (rejected != null || now - activity.mining().startedAt() >= RENDEZVOUS_TIMEOUT) {
                flush(journal, id, run);
                stopMining(journal, id, "diamond_rendezvous_unreachable/" + (rejected == null ? "timeout" : rejected));
            }
            return;
        }
        if (server.getTickCount() % 20 == 0) flush(journal, id, run);
        if (ledger.stage() != run.observedStage) {
            run.observedStage = ledger.stage();
            run.lastWorkNanos = System.nanoTime();
            traceWork(id, "diamond_stage_entered", ledger.stage().name());
        }

        switch (ledger.stage()) {
            case DELIVERED -> {
                journal.finishMining(id, End.MINING_COMPLETE);
                return;
            }
            case BRING_BACK -> {
                close(run);
                boolean home = true;
                for (var entry : members.entrySet()) {
                    var original = entry.getKey().original();
                    var maid = entry.getValue();
                    if (entry.getKey().equals(leader) && run.reachedDeliveryCamp) {
                        // The leader may take a final short leg to the owner after returning to camp.
                        continue;
                    } else if (atCamp(maid, original)) {
                        holdPosition(maid, id, original);
                    } else {
                        home = false;
                        var peer = entry.getKey().equals(leader) ? aide : head;
                        walkTrailHome(server, activity, entry.getKey(), maid, peer);
                    }
                }
                run.reachedDeliveryCamp |= home;
                if (!home) return;
                if (AgentGroupMining.deliverDiamond(server, activity, leader, head)) {
                    saveDiamond(journal, id, run, new Diamond(DiamondStage.DELIVERED, 3, 3, ledger.ore(), "delivered", ""));
                    journal.finishMining(id, End.MINING_COMPLETE);
                    notice(server, group, head, id, "diamond_delivered");
                } else if (!MaidPicnicMovement.followingMiningLeg(head, id)) {
                    var owner = AgentGroupMining.deliveryApproach(server, leader, head);
                    if (owner != null && MaidPicnicMovement.canWalkTo(head, owner)) {
                        MaidPicnicMovement.followTrail(head, id, leader.original(), owner);
                    }
                }
                return;
            }
            case HANDOFF -> {
                close(run);
                adviseDiamond(server, journal, activity, leader, head, aide, run, now);
                if (run.handoff == null) run.handoff = regroupMeeting(run, activity);
                if (!GroupMiningHandoff.canMeetNow(head, aide)) {
                    String failure = run.handoff.approach(server, activity, leader, head, worker, aide, now);
                    if (failure != null) {
                        flush(journal, id, run);
                        stopMining(journal, id, failure);
                    }
                    return;
                }
                boolean timedOut = run.handoff.waitForTransfer(activity, leader, head, worker, aide, now);
                int handed = ledger.handedOver() + AgentGroupMining.handoff(server, activity, worker, aide,
                        leader, head, 3 - ledger.handedOver());
                if (handed != ledger.handedOver()) {
                    run.handoff.transferProgress(now);
                    traceWork(id, "diamond_iron_moved", worker.scope().maidId() + "/" + leader.scope().maidId()
                            + "/" + (handed - ledger.handedOver()));
                    var stage = handed == 3 ? DiamondStage.CRAFT_PICK : DiamondStage.HANDOFF;
                    saveDiamond(journal, id, run, new Diamond(stage, 3, handed, null, "iron_handoff", ""));
                    if (handed == 3) notice(server, group, aide, id, "diamond_handoff", handed);
                } else if (timedOut) {
                    flush(journal, id, run);
                    stopMining(journal, id, "diamond_handoff_transfer_blocked");
                }
                return;
            }
            default -> { }
        }

        boolean producing = ledger.stage() == DiamondStage.ASSIGNED;
        var miner = producing ? worker : leader;
        var active = members.get(miner);
        var companion = producing ? leader : worker;
        var other = members.get(companion);
        if (!miner.scope().equals(run.miner)) {
            close(run);
            holdPosition(active, id, miner.original());
            run.miner = miner.scope();
            run.agent = AgentGroupMining.start(server, activity, miner, active);
            run.ore = null;
            run.regroupSince = -1;
            run.regroup = null;
            run.triedStationStands.clear();
            run.expeditionProgress = null;
            run.workCompleted = 0;
            run.rejectionsAtProgress = 0;
            if (run.agent != null) {
                traceWork(id, "diamond_movement_assigned", ledger.stage() + "/" + miner.scope().maidId());
                // Give the brain a tick to finish the previous group walk before the Agent installs a route.
                return;
            }
        }
        if (run.agent == null) {
            stopMining(journal, id, "diamond_agent_binding_failed");
            return;
        }
        var at = MaidPicnicMovement.position(active);
        double gap = other.distanceToSqr(active);
        boolean danger = run.risks.get(head.getUUID()).inDanger() || run.risks.get(aide.getUUID()).inDanger();
        boolean preparing = ledger.stage() == DiamondStage.PREPARE_LEADER;
        // Surface supply work can proceed while the other maid walks the same terrain.
        boolean separated = (!preparing || danger) && expeditionSeparated(active, other, danger);
        if (run.regroup != null && !danger && (GroupMiningHandoff.closeForWork(head, aide)
                || run.regroup.arrivedAtMeeting(head, aide))) {
            GroupMiningHandoff.stopWalks(activity, leader, head, worker, aide);
            run.regroup = null;
            run.regroupSince = -1;
            separated = false;
        }
        if (separated || run.regroup != null) {
            run.agent.pauseMovement();
            if (run.regroupSince < 0) {
                run.regroupSince = now;
                traceWork(id, "diamond_regroup_started", at + "/" + MaidPicnicMovement.position(other));
            }
            if (run.regroup == null && now % 10 == 0 && !MaidPicnicMovement.followingMiningLeg(active, id)
                    && !follow(other, id, run.trails.get(miner.scope().maidId()), at)
                    && other.onGround() && active.onGround()) {
                run.regroup = regroupMeeting(run, activity);
            }
            if (run.regroup != null) {
                var failure = run.regroup.approach(server, activity, leader, head, worker, aide, now);
                if (failure != null) {
                    traceWork(id, "diamond_regroup_route_unavailable", failure);
                    run.regroup = null;
                }
            }
            adviseDiamond(server, journal, activity, leader, head, aide, run, now);
            if (now - run.regroupSince >= REGROUP_TIMEOUT * 3) {
                flush(journal, id, run);
                stopMining(journal, id, "diamond_team_could_not_regroup");
            }
            return;
        }
        run.regroupSince = -1;
        if (preparing) {
            boolean handingOff = run.expeditionProgress != null
                    && "waiting_for_peer_wood".equals(run.expeditionProgress.report());
            if (!handingOff && !MaidPicnicMovement.followingMiningLeg(other, id)) {
                if (run.ore != null && nearOre(other.blockPosition(), run.ore)) {
                    stepAside(other, id, companion.original(), active, run.ore);
                } else if (gap > FOLLOW_DISTANCE_SQUARED && now % 5 == 0) {
                    follow(other, id, run.trails.get(miner.scope().maidId()), at, run.ore);
                }
            }
        } else if (gap > FOLLOW_DISTANCE_SQUARED) {
            follow(other, id, run.trails.get(miner.scope().maidId()), at);
        } else if (run.ore != null && nearOre(other.blockPosition(), run.ore)) {
            stepAside(other, id, companion.original(), active, run.ore);
        } else {
            holdPosition(other, id, companion.original());
        }
        if (MaidPicnicMovement.followingMiningLeg(active, id)) return;
        var progress = run.agent.tickExpedition(server, activity, miner, now);
        run.expeditionProgress = progress;
        if (progress.workCompleted() > run.workCompleted) {
            run.workCompleted = progress.workCompleted();
            run.lastWorkNanos = System.nanoTime();
            run.rejectionsAtProgress = progress.rejectedTargets();
        }
        run.ore = progress.workTarget();
        if (isStationSiteFailure(progress.stopped()) && retryStationStand(run, id, active, other, companion)) {
            return;
        }
        if (progress.stopped() != null) {
            flush(journal, id, run);
            stopMining(journal, id, progress.stopped() + "/" + miner.scope().maidId());
            return;
        }
        adviseDiamond(server, journal, activity, leader, head, aide, run, now);
        if (progress.prepared()) {
            saveDiamond(journal, id, run, new Diamond(DiamondStage.ASSIGNED, 0, 0, null, "iron_assigned", ""));
            var workerMember = find(group, worker.scope());
            notice(server, group, head, id, "diamond_assigned", workerMember.name());
        } else if (producing) {
            var stage = progress.produced() == 3 ? DiamondStage.HANDOFF : DiamondStage.ASSIGNED;
            saveDiamond(journal, id, run, new Diamond(stage, progress.produced(), 0, null, progress.report(), ""));
            if (progress.produced() > ledger.produced()) {
                notice(server, group, aide, key(id, "ingot/" + progress.produced()), "diamond_iron_report", progress.produced());
            }
        } else if (progress.crafted()) {
            saveDiamond(journal, id, run, new Diamond(DiamondStage.FIND_DIAMOND, 3, 3, null, "iron_pick_crafted", ""));
            notice(server, group, head, id, "diamond_pick_ready");
        } else if (progress.minedDiamond() != null) {
            var ore = progress.minedDiamond();
            var block = new GroupActivity.Block(ore.getX(), ore.getY(), ore.getZ());
            close(run);
            flush(journal, id, run);
            saveDiamond(journal, id, run, new Diamond(DiamondStage.BRING_BACK, 3, 3, block, "diamond_collected", ""));
            notice(server, group, head, id, "diamond_returning");
        }
    }

    static boolean expeditionSeparated(Entity active, Entity other, boolean danger) {
        // A nearby step or a blocked sightline alone doesn't prevent independent work.
        return active.level() != other.level() || active.distanceToSqr(other) > REGROUP_DISTANCE_SQUARED
                || Math.abs(active.getY() - other.getY()) > 1
                    && !(other instanceof EntityMaid follower
                        && AgentGroupMining.rendezvousPath(follower, active.blockPosition()) != null)
                || danger && !GroupMiningHandoff.canMeetNow(active, other);
    }

    private static GroupMiningHandoff regroupMeeting(Run run, GroupActivity activity) {
        var meeting = new GroupMiningHandoff(run.trails);
        meeting.includeRendezvous(activity.plan().destination());
        return meeting;
    }

    private static boolean isStationSiteFailure(String reason) {
        return "production_table_site_unavailable".equals(reason) || "production_furnace_site_unavailable".equals(reason);
    }

    private static boolean retryStationStand(Run run, UUID id, Entity active, Entity other,
                                             GroupActivity.Member companion) {
        var current = MaidPicnicMovement.position(active);
        var peer = MaidPicnicMovement.position(other).position();
        run.triedStationStands.add(current.position());
        if (run.triedStationStands.size() >= 8) return false;
        var candidates = new ArrayList<>(run.trails.getOrDefault(companion.scope().maidId(), List.of()));
        Collections.reverse(candidates);
        var feet = active.blockPosition();
        for (var pos : BlockPos.withinManhattan(feet, 2, 1, 2)) {
            candidates.add(new GroupActivity.Block(pos.getX(), pos.getY(), pos.getZ()));
        }
        for (var point : candidates) {
            var place = new Place(current.dimension(), point);
            if (!run.triedStationStands.contains(point) && distance(current.position(), point) <= REGROUP_DISTANCE_SQUARED
                    && Math.abs(point.y() - peer.y()) <= 1 && distance(point, peer) <= REGROUP_DISTANCE_SQUARED
                    && tryReturnStand(active, other, id, place)) {
                run.triedStationStands.add(point);
                traceWork(id, "diamond_station_alternate_stand", place.toString());
                return true;
            }
        }
        return false;
    }

    private static void saveDiamond(GroupActivityService journal, UUID id, Run run, Diamond diamond) throws IOException {
        run.pendingDiamond = diamond;
        journal.recordDiamond(id, diamond);
        run.pendingDiamond = null;
    }

    private static void notice(MinecraftServer server, Group group, Entity maid, UUID id, String name, Object... args)
            throws IOException {
        GroupChatService.sendAsMaid(server, maid, group.id(), key(id, name), SystemText.of(PREFIX + name, args));
    }

    private static void advise(MinecraftServer server, GroupActivityService journal, GroupActivity activity,
                               GroupActivity.Member leader, Entity head, Run run) throws IOException {
        int milestone = activity.mining().rawIron().isEmpty() ? 1 : 2;
        if (run.consideredMilestone >= milestone) return;
        run.consideredMilestone = milestone;
        if (server instanceof net.minecraft.gametest.framework.GameTestServer) return;
        long participants = activity.members().stream()
                .filter(member -> member.participation() == Participation.ACTIVE).count();
        int verified = activity.mining().rawIron().values().stream().mapToInt(Integer::intValue).sum();
        String progress = "Mining goal: " + activity.mining().cap() + " raw iron per miner for "
                + participants + " active miners. Verified raw iron acquired so far: " + verified;
        dispatchAdvice(server, journal, activity, leader, head, run, milestone, "iron/" + milestone, null,
                "You are leading a Minecraft group mining outing. Reply only CONTINUE or RETURN.",
                progress + " Decide whether the team should keep working or return early.");
    }

    private static void adviseDiamond(MinecraftServer server, GroupActivityService journal, GroupActivity activity,
                                      GroupActivity.Member leader, Entity head, Entity aide, Run run, long now)
            throws IOException {
        if (run.decisionPending || run.returnRequested
                || activity.mining().used() >= activity.mining().reserved()
                || server instanceof net.minecraft.gametest.framework.GameTestServer) return;
        var ledger = activity.mining().diamond();
        var progress = run.expeditionProgress;
        long clock = System.nanoTime();
        long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(clock - run.startedNanos);
        long sinceWork = java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(clock - run.lastWorkNanos);
        long remaining = Math.min(Math.max(0, (activity.plan().endsAt() - now) / 20),
                Math.max(0, java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(wallBudget(activity)) - elapsed));
        int rejections = progress == null ? 0 : progress.rejectedTargets() - run.rejectionsAtProgress;
        long regroupTicks = run.regroupSince < 0 ? 0 : now - run.regroupSince;
        var leaderRisk = run.risks.get(head.getUUID());
        var workerRisk = run.risks.get(aide.getUUID());
        String signal = diamondReviewSignal(ledger.stage(), ledger.produced(), remaining, sinceWork, rejections,
                regroupTicks, leaderRisk.inDanger() || workerRisk.inDanger());
        if (signal == null) return;
        if (!run.diamondReviews.add(ledger.stage() + "/" + signal)) return;
        var id = activity.plan().id();
        String work = progress == null ? ledger.report() : progress.report();
        String leaderWork = switch (ledger.stage()) {
            case ASSIGNED -> "following and waiting for worker's iron";
            case HANDOFF -> "rendezvous to receive iron";
            default -> work;
        };
        String workerWork = switch (ledger.stage()) {
            case ASSIGNED -> work;
            case HANDOFF -> "rendezvous to hand over verified iron";
            default -> "following and supporting the leader";
        };
        String context = "Review trigger: " + signal + ". Expedition stage: " + ledger.stage()
                + ". Real seconds elapsed: " + elapsed + "; remaining budget in seconds (earlier game or wall deadline): "
                + remaining + ". Leader: " + leaderWork + ", " + leaderRisk.condition(head, now)
                + ". Worker: " + workerWork + ", " + workerRisk.condition(aide, now)
                + ". Worker ingots smelted: " + ledger.produced() + "; handed over: " + ledger.handedOver()
                + ". Seconds since stage start or last completed action: " + sinceWork
                + ". Rejected targets since last progress: " + rejections
                + "; latest rejection: " + (progress != null && rejections > 0 ? progress.lastRejection() : "none")
                + ". Current work target: " + (run.ore == null ? "none verified" : run.ore.toShortString())
                + ". Team distance in blocks: " + Math.round(head.distanceTo(aide)) + "; regroup ticks: " + regroupTicks
                + " (the worker pauses for regrouping beyond 8 blocks).";
        traceWork(id, "diamond_leader_context", context);
        dispatchAdvice(server, journal, activity, leader, head, run, ++run.consideredMilestone,
                "diamond/" + ledger.stage() + "/" + signal, ledger.stage(),
                "Lead this two-maid expedition to bring back the first diamond. "
                            + "A newly started task can normally have zero output. Weigh both members' conditions, "
                            + "recent health trend, verified progress and remaining time. An isolated small fall "
                            + "with stable health and no current hazard is a brief injury. Repeated damage, a mob "
                            + "targeting a member, low health, low air, fire or lava may warrant retreat or help. "
                            + "CONTINUE lets the team proceed on a safe approach, try another checked route after "
                            + "a rejection, or wait for the teammate while separated. RETURN stops work and takes "
                            + "the return trail to camp. HELP asks the owner for assistance and starts the same return. "
                            + "Reply with one word: CONTINUE, RETURN or HELP.",
                context);
    }

    private static void dispatchAdvice(MinecraftServer server, GroupActivityService journal, GroupActivity activity,
                                       GroupActivity.Member leader, Entity head, Run run, int milestone, String trigger,
                                       DiamondStage stage, String instruction, String context) throws IOException {
        UUID id = activity.plan().id();
        Scope scope = leader.scope();
        if (!currentAdvice(server, journal, activity, leader, head, run, milestone, stage)
                || !journal.canDebitMiningCall(id, scope)) return;
        var decision = MaidSocialModel.directDecision(head).orElse(null);
        if (decision == null || !(decision.model() instanceof SocialModel.Tracked model)) return;
        var policy = SpaceService.socialPolicy(server);
        var reservation = policy.reserveMining(scope, id + "/" + trigger, System.currentTimeMillis());
        if (reservation.admission() != SocialPolicyStore.Admission.RESERVED) return;
        var request = reservation.request();
        if (stage != null) run.decisionPending = true;
        try {
            model.request(instruction, context, new SocialModel.DispatchObserver() {
                @Override
                public boolean beforeSend(String provider, String modelName) throws IOException {
                    var selected = MaidSocialModel.directDecision(head).orElse(null);
                    return selected != null && provider.equals(decision.provider()) && modelName.equals(decision.modelName())
                            && provider.equals(selected.provider()) && modelName.equals(selected.modelName())
                            && currentAdvice(server, journal, activity, leader, head, run, milestone, stage)
                            && SpaceService.socialPolicy(server) == policy
                            && journal.beginMiningCall(id, scope, policy, request, System.currentTimeMillis(),
                                    provider, modelName);
                }

                @Override
                public void response(int status, SocialPolicyStore.Usage usage) throws IOException {
                    policy.observeMining(request, status, usage);
                }
            }).whenComplete((reply, failure) -> server.execute(() -> {
                if (stage != null) run.decisionPending = false;
                traceModel(activity, leader, milestone, decision, "response", reply, failure);
                try {
                    boolean usable = failure == null && reply != null && reply.text() != null
                            && reply.status() == SocialPolicyStore.Status.SUCCEEDED
                            && policy.canDeliverMining(request, System.currentTimeMillis())
                            && SpaceService.socialPolicy(server) == policy
                            && currentAdvice(server, journal, activity, leader, head, run, milestone, stage);
                    if (policy.settle(request.id(), usable ? SocialPolicyStore.Status.SUCCEEDED
                                    : SocialPolicyStore.Status.UNKNOWN, usable ? "decision" : "no_usable_decision", null, null)
                            && usable) {
                        String answer = reply.text().strip();
                        run.helpRequested = stage != null && answer.equalsIgnoreCase("HELP");
                        run.returnRequested = run.helpRequested || answer.equalsIgnoreCase("RETURN");
                    }
                } catch (IOException error) {
                    HuhuTalk.LOGGER.warn("Could not settle mining decision {}", request.id(), error);
                }
            }));
        } catch (RuntimeException failure) {
            if (stage != null) run.decisionPending = false;
            traceModel(activity, leader, milestone, decision, "response", null, failure);
            policy.settle(request.id(), SocialPolicyStore.Status.UNKNOWN, "dispatch_error", null, null);
            HuhuTalk.LOGGER.warn("Could not dispatch mining decision {}", id, failure.getClass().getSimpleName());
        } finally {
            policy.releaseMining(request);
        }
    }

    private static boolean currentAdvice(MinecraftServer server, GroupActivityService journal, GroupActivity activity,
                                         GroupActivity.Member leader, Entity head, Run run, int milestone,
                                         DiamondStage stage) throws IOException {
        UUID id = activity.plan().id();
        Scope scope = leader.scope();
        if (!server.isSameThread() || server.isStopped() || SpaceService.groupActivities(server) != journal
                || RUNS.getOrDefault(server, Map.of()).get(id) != run
                || run.consideredMilestone != milestone || run.returnRequested
                || !activity.plan().organizer().equals(scope)
                || !head.isAlive() || live(server, leader) != head || !MaidPicnicMovement.matchesOwner(head, scope)
                || !MaidSocialModel.hasSpacePhone(head)
                || MaidPicnicMovement.hasNewPriority(head, id, leader.original())
                || journal.activeMember(id, scope).filter(leader.original()::equals).isEmpty()) return false;
        var group = GroupChatService.store(server).group(activity.plan().groupId());
        return group != null && find(group, scope) != null
                && (stage == null || journal.find(id).map(GroupActivity::mining)
                        .map(GroupActivity.Mining::diamond).filter(diamond -> diamond.stage() == stage).isPresent());
    }

    static String diamondReviewSignal(DiamondStage stage, int produced, long remaining, long sinceWork,
                                      int rejections, long regroupTicks, boolean danger) {
        if (danger) return "member_in_danger";
        if (remaining < 180) return "budget_running_low";
        if (regroupTicks >= REGROUP_TIMEOUT) return "prolonged_regroup";
        if (rejections >= 3 && sinceWork >= 20) return "repeated_target_failures";
        if (sinceWork >= 90) return "prolonged_no_completed_work";
        if (stage == DiamondStage.HANDOFF || stage == DiamondStage.FIND_DIAMOND) return "verified_stage_transition";
        if (stage == DiamondStage.ASSIGNED && produced > 0) return "verified_ingot_" + produced;
        return null;
    }

    private static void sampleRisk(UUID id, Run run, Entity entity, long now) {
        var risk = run.risks.computeIfAbsent(entity.getUUID(), ignored -> new MemberRisk());
        var previous = risk.hazards;
        boolean hurt = risk.sample(entity, now);
        if (hurt || !risk.hazards.equals(previous)) {
            traceWork(id, "diamond_member_risk", entity.getUUID() + "/" + risk.condition(entity, now));
        }
    }

    static final class DamageTrend {
        private long lastHit;
        private int hits;
        private float loss;
        private String source;

        void observe(long now, float damage, String type) {
            if (now - lastHit >= DAMAGE_WINDOW) {
                hits = 0;
                loss = 0;
            }
            lastHit = now;
            hits++;
            loss += damage;
            source = type;
        }

        boolean worsening(long now, float maxHealth) {
            return now - lastHit < DAMAGE_WINDOW && (hits > 1 || loss >= maxHealth / 4);
        }

        String describe(long now) {
            if (hits == 0) return "no health loss observed during the expedition";
            return "last damage " + source + " " + (now - lastHit) + " ticks ago, "
                    + hits + " hit(s) in the last damage sequence, " + loss + " health lost";
        }
    }

    private static final class MemberRisk {
        private final DamageTrend damage = new DamageTrend();
        private float previousHealth = Float.NaN;
        private String targeting = "";
        private long nextTargetScan;
        private List<String> hazards = List.of();

        boolean sample(Entity entity, long now) {
            var current = new ArrayList<String>();
            if (entity.isOnFire()) current.add("on fire");
            if (entity.isInLava()) current.add("in lava");
            boolean hurt = false;
            if (entity instanceof LivingEntity living) {
                float health = living.getHealth();
                hurt = health < previousHealth;
                if (hurt) {
                    var source = living.getLastDamageSource();
                    var type = source == null ? "unknown" : source.typeHolder().unwrapKey()
                            .map(key -> key.location().toString()).orElse("unknown");
                    if (source != null && source.getEntity() != null) {
                        type += " from " + BuiltInRegistries.ENTITY_TYPE.getKey(source.getEntity().getType());
                    }
                    damage.observe(now, previousHealth - health, type);
                }
                previousHealth = health;
                if (health <= living.getMaxHealth() / 2) current.add("low health");
                if (living.getAirSupply() <= Math.min(100, living.getMaxAirSupply() / 3)) current.add("low air");
                if (damage.worsening(now, living.getMaxHealth())) current.add("recent repeated or substantial health loss");
                if (now >= nextTargetScan) {
                    nextTargetScan = now + 10;
                    targeting = living.level().getEntitiesOfClass(Mob.class, living.getBoundingBox().inflate(16),
                                    mob -> mob.isAlive() && mob.getTarget() == living).stream()
                            .min(Comparator.comparingDouble(living::distanceToSqr))
                            .map(mob -> BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()) + " targeting this member at "
                                    + mob.blockPosition().toShortString()).orElse("");
                }
                if (!targeting.isEmpty()) current.add(targeting);
            }
            hazards = current;
            return hurt;
        }

        boolean inDanger() { return !hazards.isEmpty(); }

        String condition(Entity entity, long now) {
            String health = entity instanceof LivingEntity living
                    ? living.getHealth() + "/" + living.getMaxHealth() + ", air " + living.getAirSupply() : "unknown";
            return "position " + entity.blockPosition().toShortString() + ", health " + health
                    + ", in liquid " + (entity.isInWater() || entity.isInLava()) + ", " + damage.describe(now)
                    + ", current risk indicators " + (hazards.isEmpty() ? "none" : hazards);
        }
    }

    private static void traceModel(GroupActivity activity, GroupActivity.Member leader, int milestone,
                                   MaidSocialModel.DirectDecision decision, String event, SocialModel.Reply reply,
                                   Throwable failure) {
        if (!traceMiningFixture()) return;
        Logger.getLogger("huhutalk.fixture.miningModel").log(Level.FINEST, "Group mining model evidence",
                new Object[]{activity.plan().id(), leader.scope().maidId(), milestone, decision.provider(),
                        decision.modelName(), event, reply, failure == null ? null : failure.getClass().getName()});
    }

    private static void stopMining(GroupActivityService journal, UUID id, String reason) throws IOException {
        var diamond = journal.find(id).map(GroupActivity::mining).map(GroupActivity.Mining::diamond).orElse(null);
        if (diamond != null) journal.recordDiamond(id, diamond.failed(reason));
        journal.finishMining(id, End.MINING_STOPPED);
        HuhuTalk.LOGGER.info("Group mining {} stopped: {}", id, reason);
        traceWork(id, "mining_stopped", reason);
    }

    static void traceWork(UUID id, String event, String detail) {
        if (!traceMiningFixture()) return;
        Logger.getLogger("huhutalk.fixture.miningModel").log(Level.FINEST, "Group mining work evidence",
                new Object[]{id, event, detail});
    }

    private static boolean traceMiningFixture() {
        var profile = System.getProperty("huhutalk.acceptanceProfile");
        return "leader-mining".equals(profile) || "diamond-coop".equals(profile);
    }

    private static int remaining(GroupActivity activity, GroupActivity.Member member) {
        return activity.mining().cap() - activity.mining().rawIron().getOrDefault(member.scope().maidId(), 0);
    }

    private static void addGain(Run run, GroupActivity.Member member, int gained) {
        if (gained > 0) run.gains.merge(member.scope().maidId(), gained, Integer::sum);
    }

    private static void flush(GroupActivityService journal, UUID id, Run run) throws IOException {
        journal.recordMining(id, run.gains, run.trails);
        run.gains.clear();
    }

    private static void noteStand(Run run, GroupActivity activity, GroupActivity.Member member, Entity maid) {
        var position = MaidPicnicMovement.position(maid);
        if (!MaidPicnicMovement.atRendezvous(maid, position)) return;
        String key = member.scope().maidId();
        var trail = run.trails.computeIfAbsent(key, ignored -> new ArrayList<>(
                activity.mining().trails().getOrDefault(key, List.of(member.original().position().position()))));
        var at = position.position();
        int prior = trail.lastIndexOf(at);
        if (prior >= 0) {
            trail.subList(prior + 1, trail.size()).clear();
        } else {
            if (trail.size() == MAX_TRAIL) trail.remove(1);
            trail.add(at);
        }
    }

    private static boolean follow(Entity maid, UUID id, List<GroupActivity.Block> trail, Place head) {
        return follow(maid, id, trail, head, null);
    }

    private static boolean follow(Entity maid, UUID id, List<GroupActivity.Block> trail, Place head, BlockPos resource) {
        var position = MaidPicnicMovement.position(maid);
        if (!position.dimension().equals(head.dimension()) || !maid.onGround()) return false;
        if (MaidPicnicMovement.followingMiningLeg(maid, id)) return true;
        if (trail != null) {
            int nearest = nearestTrailStand(position, trail);
            int probes = 0;
            // Follow the order of the miner's footprints through turns and across floors.
            for (int i = Math.min(trail.size() - 1, nearest + 24); i >= Math.max(0, nearest); i--) {
                var point = trail.get(i);
                if (point.equals(position.position()) || point.equals(head.position())
                        || distance(position.position(), point) > 24 * 24
                        || resource != null && nearOre(new BlockPos(point.x(), point.y(), point.z()), resource)) continue;
                if (MaidPicnicMovement.walkToHandoff(maid, id, new Place(head.dimension(), point))) return true;
                if (++probes == 12) break;
            }
        }
        return resource == null && !head.equals(position) && MaidPicnicMovement.walkToHandoff(maid, id, head);
    }

    private static boolean nearOre(BlockPos stand, BlockPos ore) {
        // Leave a margin for the maid's collision box around the resource safety check.
        return Math.abs(stand.getX() - ore.getX()) <= 3 && Math.abs(stand.getY() - ore.getY()) <= 3
                && Math.abs(stand.getZ() - ore.getZ()) <= 3;
    }

    private static void stepAside(Entity maid, UUID id, Original original, Entity miner, BlockPos ore) {
        var from = maid.blockPosition();
        var minerFeet = miner.blockPosition();
        var candidates = new ArrayList<BlockPos>();
        if (!maid.onGround() || MaidPicnicMovement.followingMiningLeg(maid, id)) return;
        for (int y = -1; y <= 1; y++) {
            for (int x = -4; x <= 4; x++) {
                for (int z = -4; z <= 4; z++) {
                    var stand = from.offset(x, y, z);
                    if (!nearOre(stand, ore) && stand.distSqr(minerFeet) <= FOLLOW_DISTANCE_SQUARED
                            && stand.distSqr(minerFeet) >= 4) candidates.add(stand);
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(from::distSqr));
        for (var stand : candidates) {
            var candidate = new Place(maid.level().dimension().location().toString(),
                    new GroupActivity.Block(stand.getX(), stand.getY(), stand.getZ()));
            if (MaidPicnicMovement.walkToHandoff(maid, id, candidate)) return;
        }
        holdPosition(maid, id, original);
    }

    private static void holdPosition(Entity maid, UUID id, Original original) {
        MaidPicnicMovement.followTrail(maid, id, original, MaidPicnicMovement.position(maid));
    }

    private static void returnMembers(MinecraftServer server, GroupActivityService journal, GroupActivity activity)
            throws IOException {
        UUID id = activity.plan().id();
        boolean expedition = activity.mining().diamond() != null;
        for (var member : activity.members()) {
            if (member.participation() != Participation.RETURNING) continue;
            var maid = live(server, member);
            if (maid == null) continue;
            boolean mayReturn = MaidPicnicMovement.matchesOwner(maid, member.scope()) && member.release() != End.PLAYER_PRIORITY;
            if (mayReturn && id.equals(MaidPicnicMovement.pendingActivity(maid))
                    && !MaidPicnicMovement.hasNewPriority(maid, id, member.original())) {
                if (MaidPicnicMovement.pauseForNativeMovement(maid, id)) continue;
                if (expedition) MaidPicnicMovement.holdExpedition(maid, id, member.original());
                else MaidPicnicMovement.holdMining(maid, id, member.original());
                if (!atCamp(maid, member.original()) && MaidPicnicMovement.position(maid).dimension()
                        .equals(member.original().position().dimension())) {
                    var peer = activity.members().stream().filter(other -> !other.scope().equals(member.scope()))
                            .findFirst().map(other -> live(server, other)).orElse(null);
                    walkTrailHome(server, activity, member, maid, peer);
                    continue;
                }
            }
            var outcome = MaidPicnicMovement.release(maid, id, member.original(), mayReturn);
            if (outcome != Participation.RETURNING) {
                if (expedition && outcome == Participation.RELEASED) traceWork(id, "return_movement_released", member.scope().maidId());
                journal.acknowledgeReturn(id, member.scope(), outcome, MaidPicnicMovement.position(maid));
            }
        }
    }

    private static boolean atCamp(Entity maid, Original original) {
        return maid.onGround() && maid.getBlockY() == original.position().position().y()
                && MaidPicnicMovement.arrived(maid, original.position());
    }

    private static void walkTrailHome(MinecraftServer server, GroupActivity activity,
                                      GroupActivity.Member participant, Entity maid, Entity peer) {
        var id = activity.plan().id();
        var original = participant.original();
        var member = participant.scope().maidId();
        var trails = activity.mining().trails();
        int serverTick = server.getTickCount();
        if (!maid.onGround() || MaidPicnicMovement.followingMiningLeg(maid, id) || serverTick % 5 != 0) return;
        var current = MaidPicnicMovement.position(maid);
        if (!current.dimension().equals(original.position().dimension())) return;
        if (tryReturnStand(maid, peer, id, original.position())) return;
        var own = trails.getOrDefault(member, List.of());
        if (tryReturnTrail(maid, peer, id, current, own, null)) return;
        for (var entry : trails.entrySet()) {
            if (!entry.getKey().equals(member)
                    && tryReturnTrail(maid, peer, id, current, entry.getValue(), original.position().position())) return;
        }
        int nearestOwnStand = nearestTrailStand(current, own);
        if (nearestOwnStand > 0 && tryTrailIntermediate(maid, peer, id, current, own.get(nearestOwnStand - 1))) return;
        if (activity.mining().diamond() != null && serverTick % 10 == 0) {
            var exits = new java.util.LinkedHashSet<BlockPos>();
            var camp = original.position().position();
            exits.add(new BlockPos(camp.x(), camp.y(), camp.z()));
            for (var trail : trails.values()) {
                int nearest = nearestTrailStand(current, trail);
                if (nearest < 0) continue;
                for (int i = Math.max(0, nearest - 24); i < nearest; i++) {
                    var point = trail.get(i);
                    if (distance(current.position(), point) <= 24 * 24) {
                        exits.add(new BlockPos(point.x(), point.y(), point.z()));
                    }
                }
            }
            if (peer != null) exits.remove(peer.blockPosition());
            var repair = AgentGroupMining.clearHandoffTread(server, activity, participant, maid,
                    List.copyOf(exits), java.util.Set.of());
            if (repair != null && (repair.cleared() || serverTick % 200 == 0)) {
                traceWork(id, "return_passage_repair", member + "/" + repair);
            }
        }
        if (serverTick % 200 == 0) traceWork(id, "return_route_unavailable", member + "/" + current.position());
    }

    private static int nearestTrailStand(Place current, List<GroupActivity.Block> trail) {
        int nearest = -1;
        double gap = Double.MAX_VALUE;
        for (int i = 0; i < trail.size(); i++) {
            double candidate = distance(current.position(), trail.get(i));
            if (candidate < gap) {
                gap = candidate;
                nearest = i;
            }
        }
        return nearest;
    }

    private static boolean tryReturnTrail(Entity maid, Entity peer, UUID id, Place current,
                                          List<GroupActivity.Block> trail, GroupActivity.Block camp) {
        int nearest = nearestTrailStand(current, trail);
        if (nearest < 0) return false;
        for (int i = Math.max(0, nearest - 24); i <= nearest; i++) {
            var point = trail.get(i);
            if (distance(current.position(), point) <= 24 * 24
                    && (camp == null || distance(point, camp) < distance(current.position(), camp))
                    && tryReturnStand(maid, peer, id, new Place(current.dimension(), point))) return true;
        }
        // A trail on another floor can be geometrically close at an inaccessible point.
        if (camp == null) return false;
        for (int i = nearest + 1; i < Math.min(trail.size(), nearest + 25); i++) {
            var point = trail.get(i);
            if (distance(current.position(), point) <= 8 * 8
                    && distance(point, camp) < distance(current.position(), camp)
                    && tryReturnStand(maid, peer, id, new Place(current.dimension(), point))) return true;
        }
        return false;
    }

    private static boolean tryReturnStand(Entity maid, Entity peer, UUID id, Place candidate) {
        if (MaidPicnicMovement.position(maid).equals(candidate)
                || (peer != null && MaidPicnicMovement.position(peer).equals(candidate))) return false;
        return MaidPicnicMovement.walkToHandoff(maid, id, candidate);
    }

    private static boolean tryTrailIntermediate(Entity maid, Entity peer, UUID id, Place current,
                                                GroupActivity.Block anchor) {
        var from = current.position();
        if (distance(from, anchor) < 4 || distance(from, anchor) > 24 * 24) return false;
        int dx = anchor.x() - from.x();
        int dy = anchor.y() - from.y();
        int dz = anchor.z() - from.z();
        for (double fraction : new double[] {.5, .25}) {
            int x = from.x() + (int) Math.round(dx * fraction);
            int y = from.y() + (int) Math.round(dy * fraction);
            int z = from.z() + (int) Math.round(dz * fraction);
            for (int lift : new int[] {0, -1, 1}) {
                var tread = new GroupActivity.Block(x, y + lift, z);
                if (distance(tread, anchor) < distance(from, anchor)
                        && tryReturnStand(maid, peer, id, new Place(current.dimension(), tread))) return true;
            }
        }
        return false;
    }

    private static double distance(GroupActivity.Block left, GroupActivity.Block right) {
        double dx = (double) left.x() - right.x();
        double dy = (double) left.y() - right.y();
        double dz = (double) left.z() - right.z();
        return dx * dx + dy * dy + dz * dz;
    }

    private static void close(Run run) {
        if (run != null && run.agent != null) {
            run.agent.close();
            run.agent = null;
        }
    }

    public static void stop(MinecraftServer server) {
        var runs = RUNS.remove(server);
        if (runs != null) runs.values().forEach(GroupMining::close);
        if (MaidModPresence.isLoaded()) MaidPicnicMovement.stopMining(server);
    }

    private static Entity live(MinecraftServer server, GroupActivity.Member member) {
        return MaidPicnicMovement.find(server, member.scope(), member.original());
    }

    private static Scope scope(Member member) {
        return new Scope(member.owner(), member.actor().id().toString());
    }

    private static Member find(Group group, Scope scope) {
        var member = group.member(Actor.maid(UUID.fromString(scope.maidId())));
        return member != null && scope.owner().equals(member.owner()) ? member : null;
    }

    private static UUID key(UUID id, String step) {
        return UUID.nameUUIDFromBytes(("huhutalk:mining/" + id + "/" + step).getBytes(StandardCharsets.UTF_8));
    }

    private static void status(ServerPlayer player, Group group, GroupActivity activity) {
        var mining = activity.mining();
        tell(player, "status", activity.plan().id().toString(), label("phase", activity.phase()), label("end", activity.end()),
                mining.used(), mining.reserved() - mining.used());
        if (mining.diamond() != null) {
            var diamond = mining.diamond();
            tell(player, "diamond_status", label("diamond_stage", diamond.stage()), diamond.produced(), diamond.handedOver());
            if (!diamond.failure().isEmpty()) tell(player, "diamond_failure", diamond.failure());
            for (var participant : activity.members()) {
                var member = find(group, participant.scope());
                if (member == null) continue;
                tell(player, "diamond_member", member.name(), label("participation", participant.participation()),
                        Component.translatable(PREFIX + (activity.plan().organizer().equals(participant.scope()) ? "leader" : "follower")));
            }
            return;
        }
        for (var participant : activity.members()) {
            var member = find(group, participant.scope());
            if (member == null) continue;
            boolean leader = activity.plan().organizer().equals(participant.scope());
            Entity maid = participant.original() == null || !player.getUUID().equals(participant.scope().owner())
                    ? null : live(player.getServer(), participant);
            tell(player, "member", member.name(), Component.translatable(PREFIX + (leader ? "leader" : "follower")),
                    label("consent", participant.consent()), label("participation", participant.participation()),
                    mining.rawIron().getOrDefault(participant.scope().maidId(), 0), mining.cap(),
                    maid == null ? "?" : AgentGroupMining.rawIron(maid));
        }
    }

    private static Component label(String group, Enum<?> value) {
        return Component.translatable(PREFIX + group + "." + value.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static void tell(ServerPlayer player, String key, Object... args) {
        player.sendSystemMessage(Component.translatable(PREFIX + key, args));
    }
}
