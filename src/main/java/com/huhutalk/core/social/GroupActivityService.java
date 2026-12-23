package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.core.social.GroupActivity.Consent;
import com.huhutalk.core.social.GroupActivity.End;
import com.huhutalk.core.social.GroupActivity.Member;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.GroupActivity.Plan;
import com.huhutalk.core.social.GroupActivity.Priority;
import com.huhutalk.core.social.GroupActivity.Source;
import com.huhutalk.core.social.SocialPolicyStore.Scope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** World journal for trusted server-side callers. Consent, navigation and restoration are separate operations. */
public final class GroupActivityService {
    private static final Gson JSON = new Gson();
    private static final int SCHEMA = 3;
    private static final byte[] HEADER = ("{\"schema\":" + SCHEMA + ",\"activities\":")
            .getBytes(StandardCharsets.UTF_8);
    private static final byte[] GATHERINGS = ",\"gatherings\":".getBytes(StandardCharsets.UTF_8);

    private record Journal(int schema, Map<UUID, GroupActivity> activities, Map<UUID, Gathering> gatherings) {}

    enum Delivery { GROUP, SPACE, ARCHIVE }

    record Attendance(Scope scope, GroupActivity.Place position, long at) {}

    record Gathering(List<Attendance> present, Set<Delivery> shared, Set<Scope> archived) {
        Gathering {
            present = List.copyOf(present);
            shared = Set.copyOf(shared);
            archived = Set.copyOf(archived);
        }

        List<Scope> attendees() {
            return present.stream().map(Attendance::scope).toList();
        }

        boolean settled(boolean autonomous) {
            return shared.contains(Delivery.GROUP) && (autonomous || shared.contains(Delivery.SPACE))
                    && present.stream().allMatch(attendance -> archived.contains(attendance.scope()));
        }
    }

    private final Path file;
    private final SocialPolicyStore policy;
    private final LongSupplier clock;
    private final Function<Scope, Optional<Original>> observe;
    private Map<UUID, GroupActivity> activities;
    private Map<UUID, Gathering> gatherings;
    private final SocialSnapshotFile.Entries<UUID, GroupActivity> activityJson = new SocialSnapshotFile.Entries<>(JSON);
    private final SocialSnapshotFile.Entries<UUID, Gathering> gatheringJson = new SocialSnapshotFile.Entries<>(JSON);

    public GroupActivityService(Path worldRoot, SocialPolicyStore policy, LongSupplier clock,
                                Function<Scope, Optional<Original>> observe) throws IOException {
        file = worldRoot.resolve("huhutalk_social/group_activities.json");
        this.policy = Objects.requireNonNull(policy);
        this.clock = Objects.requireNonNull(clock);
        this.observe = Objects.requireNonNull(observe);
        String contents;
        try {
            contents = Files.readString(file);
        } catch (NoSuchFileException absent) {
            activities = Map.of();
            gatherings = Map.of();
            return;
        }
        try {
            Journal journal = Objects.requireNonNull(JSON.fromJson(contents, Journal.class));
            activities = Map.copyOf(journal.activities());
            if ((journal.schema() < 1 || journal.schema() > SCHEMA) || activities.entrySet().stream()
                    .anyMatch(entry -> !entry.getKey().equals(entry.getValue().plan().id()))) {
                throw new IOException("Invalid group activity journal");
            }
            gatherings = journal.schema() == 1 ? Map.of() : Map.copyOf(journal.gatherings());
            var recovered = new LinkedHashMap<>(activities);
            recovered.replaceAll((id, activity) -> activity.mining() != null && !activity.terminal()
                    && activity.phase() != Phase.RETURNING ? end(activity, deliveredDiamond(activity)
                    ? End.MINING_COMPLETE : End.SERVER_RELOADED) : activity);
            if (!recovered.equals(activities)) commit(recovered, gatherings);
        } catch (JsonParseException | IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("Unreadable group activity journal", invalid);
        }
    }

    public synchronized Optional<GroupActivity> find(UUID id) {
        return Optional.ofNullable(activities.get(id));
    }

    public synchronized List<GroupActivity> inProgress() {
        return activities.values().stream().filter(activity -> !activity.terminal()).toList();
    }

    synchronized Optional<GroupActivity> latestMining(UUID group) {
        return activities.values().stream()
                .filter(activity -> activity.mining() != null && activity.plan().groupId().equals(group))
                .max(java.util.Comparator.comparingLong(activity -> activity.plan().startsAt()));
    }

    /** All positions come from one server tick, before the group transitions to returning. */
    synchronized boolean recordGathering(UUID id, Map<Scope, GroupActivity.Place> positions) throws IOException {
        var activity = activities.get(id);
        long now = clock.getAsLong();
        if (activity == null || activity.mining() != null || activity.phase() != Phase.ACTIVE
                || now >= activity.plan().endsAt()) return false;
        var destination = activity.plan().destination();
        var observed = activity.members().stream()
                .filter(member -> member.participation() == Participation.ACTIVE)
                .filter(member -> atPlace(positions.get(member.scope()), destination))
                .map(member -> new Attendance(member.scope(), positions.get(member.scope()), now)).toList();
        if (observed.size() < GroupActivity.MIN_PARTICIPANTS) return false;
        var previous = gatherings.get(id);
        if (previous == null) {
            saveGathering(id, new Gathering(observed, Set.of(), Set.of()));
            return true;
        }
        var attendees = previous.attendees();
        var additional = observed.stream().filter(attendance -> !attendees.contains(attendance.scope())).toList();
        if (additional.isEmpty()) return false;
        var present = new ArrayList<>(previous.present());
        present.addAll(additional);
        saveGathering(id, new Gathering(present, previous.shared(), previous.archived()));
        return true;
    }

    private static boolean atPlace(GroupActivity.Place observed, GroupActivity.Place target) {
        if (observed == null || !observed.dimension().equals(target.dimension())) return false;
        double dx = (double) observed.position().x() - target.position().x();
        double dy = (double) observed.position().y() - target.position().y();
        double dz = (double) observed.position().z() - target.position().z();
        return dx * dx + dy * dy + dz * dz <= 2;
    }

    synchronized List<UUID> pendingSettlements() {
        return gatherings.entrySet().stream().filter(entry -> !entry.getValue().settled(activities.get(entry.getKey()).plan().outingOrigin() != null))
                .map(Map.Entry::getKey).filter(id -> activities.get(id).terminal()).toList();
    }

    synchronized List<GroupActivity> outings(UUID group) {
        return activities.values().stream().filter(activity -> activity.plan().outingOrigin() != null
                && activity.plan().groupId().equals(group)).toList();
    }

    synchronized Gathering gathering(UUID id) {
        return gatherings.get(id);
    }

    synchronized void acknowledgeDelivery(UUID id, Delivery delivery, Scope scope) throws IOException {
        var gathering = gatherings.get(id);
        if (gathering == null || !activities.get(id).terminal()) return;
        var shared = new LinkedHashSet<>(gathering.shared());
        var archived = new LinkedHashSet<>(gathering.archived());
        boolean added = delivery == Delivery.ARCHIVE
                ? gathering.attendees().contains(scope) && archived.add(scope) : shared.add(delivery);
        if (added) saveGathering(id, new Gathering(gathering.present(), shared, archived));
    }

    private void saveGathering(UUID id, Gathering gathering) throws IOException {
        var next = new LinkedHashMap<>(gatherings);
        next.put(id, gathering);
        commit(activities, next);
    }

    synchronized boolean observes(Scope scope, UUID entity) {
        return observe.apply(scope).filter(original -> original.entity().equals(entity)).isPresent();
    }

    /** The caller supplies a stable proposal ID and the authorized group roster. */
    public synchronized boolean propose(Plan plan) throws IOException {
        return plan.source() == Source.SIMULATED && propose(plan, null);
    }

    synchronized boolean proposeMining(Plan plan, int budget, int cap) throws IOException {
        return proposeMining(plan, budget, cap, null);
    }

    synchronized boolean proposeDiamond(Plan plan) throws IOException {
        if (plan.endsAt() - plan.startsAt() > GroupMining.DIAMOND_DURATION) return rejectDiamond(plan, "duration");
        if (plan.invitees().size() != 2 || plan.invitees().stream().anyMatch(scope ->
                !scope.owner().equals(plan.organizer().owner()))) return rejectDiamond(plan, "roster_or_owner");
        return proposeMining(plan, GroupMining.diamondFixtureLimit("HUHUTALK_DIAMOND_COOP_CALLS", 0, 12),
                1, GroupActivity.Diamond.preparing());
    }

    private boolean rejectDiamond(Plan plan, String reason) {
        GroupMining.diamondAdmission(plan.id(), "rejected", "journal/" + reason);
        return false;
    }

    private boolean proposeMining(Plan plan, int budget, int cap, GroupActivity.Diamond diamond) throws IOException {
        if (plan.source() != Source.REAL_AGENT) return diamond != null && rejectDiamond(plan, "source");
        var concurrent = inProgress().stream().filter(activity ->
                activity.mining() != null && activity.plan().groupId().equals(plan.groupId())).findFirst().orElse(null);
        if (concurrent != null) return diamond != null && rejectDiamond(plan, "group_busy/" + concurrent.plan().id());
        return propose(plan, new GroupActivity.Mining(-1, budget, 0, cap, Map.of(), Map.of(), diamond));
    }

    private boolean propose(Plan plan, GroupActivity.Mining mining) throws IOException {
        boolean diamond = mining != null && mining.diamond() != null;
        var previous = activities.get(plan.id());
        if (previous != null) {
            if (diamond) return rejectDiamond(plan, "commission_id_already_used");
            return previous.plan().equals(plan);
        }
        if (clock.getAsLong() >= plan.endsAt()) return diamond && rejectDiamond(plan, "expired");
        if (!policy.activityPermissions(plan.organizer()).autonomousOuting()) {
            return diamond && rejectDiamond(plan, "organizer_permission");
        }
        if (observe.apply(plan.organizer()).isEmpty()) return diamond && rejectDiamond(plan, "organizer_unobservable");
        var members = plan.invitees().stream()
                .map(scope -> new Member(scope, Consent.PENDING, Participation.NONE, null, End.NONE)).toList();
        save(new GroupActivity(plan, Phase.PLANNED, End.NONE, members, mining));
        return true;
    }

    synchronized boolean approveOuting(UUID id, Scope organizer, long proposedAt, long departureDelay)
            throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.plan().outingOrigin() == null
                || !activity.plan().organizer().equals(organizer)
                || activity.plan().outingOrigin().proposedAt() != proposedAt
                || activity.phase() != Phase.PLANNED && activity.phase() != Phase.ACTIVE) return false;
        if (!policy.activityPermissions(organizer).autonomousOuting() || observe.apply(organizer).isEmpty()) return false;
        var plan = activity.plan();
        if (!plan.awaitingOwnerApproval()) return true;
        long now = clock.getAsLong();
        if (now >= plan.endsAt()) return false;
        var approved = plan.approveOuting(now, departureDelay);
        save(new GroupActivity(approved, activity.phase(), activity.end(), activity.members(), activity.mining()));
        return true;
    }

    /** Records a decision from the named member. Every eventual participant must accept, including the organizer. */
    public synchronized boolean consent(UUID id, Scope scope, Consent consent) throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.plan().awaitingOwnerApproval()
                || (consent != Consent.ACCEPTED && consent != Consent.DECLINED)) return false;
        var member = member(activity, scope);
        if (member == null) return false;
        if (member.consent() == consent) return true;
        if (member.consent() != Consent.PENDING || activity.phase() != Phase.PLANNED
                || clock.getAsLong() >= activity.plan().endsAt()) return false;
        if (consent == Consent.ACCEPTED && (!policy.activityPermissions(scope).autonomousOuting()
                || observe.apply(scope).isEmpty())) return false;
        replace(activity, member, new Member(scope, consent, Participation.NONE, null, End.NONE));
        return true;
    }

    /** Reserves eligible participants and saves their originals before any external side effect. */
    public synchronized boolean start(UUID id) throws IOException {
        var activity = activities.get(id);
        if (activity == null) return false;
        if (activity.phase() == Phase.ACTIVE) return true;
        var plan = activity.plan();
        long now = clock.getAsLong();
        if (activity.phase() != Phase.PLANNED || plan.awaitingOwnerApproval()
                || now < plan.startsAt() || now >= plan.endsAt()) return false;
        var participants = activity.members().stream()
                .map(member -> admit(plan, member, activity.mining() != null && activity.mining().diamond() != null)).toList();
        if (participants.stream().filter(Member::occupied).count() < GroupActivity.MIN_PARTICIPANTS
                || participants.stream().noneMatch(member -> member.scope().equals(plan.organizer()) && member.occupied())) {
            return false;
        }
        var mining = activity.mining();
        if (mining != null) mining = new GroupActivity.Mining(now, mining.reserved(), 0, mining.cap(), Map.of(), Map.of(), mining.diamond());
        save(new GroupActivity(plan, Phase.ACTIVE, End.NONE, participants, mining));
        return true;
    }

    synchronized boolean debitMiningCall(UUID id, Scope leader) throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.mining() == null || !activity.plan().organizer().equals(leader)
                || activeMember(id, leader).isEmpty()) return false;
        var mining = activity.mining();
        if (mining.used() >= mining.reserved()) return false;
        updateMining(activity, new GroupActivity.Mining(mining.startedAt(), mining.reserved(), mining.used() + 1,
                mining.cap(), mining.rawIron(), mining.trails(), mining.diamond()));
        return true;
    }

    synchronized boolean canDebitMiningCall(UUID id, Scope leader) {
        var activity = activities.get(id);
        return activity != null && activity.mining() != null && activity.plan().organizer().equals(leader)
                && activity.mining().used() < activity.mining().reserved() && activeMember(id, leader).isPresent();
    }

    synchronized boolean beginMiningCall(UUID id, Scope leader, SocialPolicyStore policy,
                                         SocialPolicyStore.Request request, long now,
                                         String provider, String model) throws IOException {
        synchronized (policy) {
            if (!leader.equals(request.scope()) || !request.reference().startsWith(id + "/")
                    || !policy.canBeginMining(request, now) || !debitMiningCall(id, leader)) return false;
            int debited = activities.get(id).mining().used();
            try {
                if (policy.beginMining(request, now, provider, model)) return true;
            } catch (IOException failure) {
                try {
                    if (policy.miningUnsent(request)) rollbackMiningCall(id, leader, debited);
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
            if (policy.miningUnsent(request)) rollbackMiningCall(id, leader, debited);
            return false;
        }
    }

    private void rollbackMiningCall(UUID id, Scope leader, int debited) throws IOException {
        var current = activities.get(id);
        if (current == null || current.phase() != Phase.ACTIVE || !current.plan().organizer().equals(leader)
                || current.mining() == null || current.mining().used() != debited) return;
        var mining = current.mining();
        updateMining(current, new GroupActivity.Mining(mining.startedAt(), mining.reserved(), debited - 1,
                mining.cap(), mining.rawIron(), mining.trails(), mining.diamond()));
    }

    synchronized void recordMining(UUID id, Map<String, Integer> gains, Map<String, List<GroupActivity.Block>> trails)
            throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.phase() != Phase.ACTIVE || activity.mining() == null) return;
        var mining = activity.mining();
        var counts = new LinkedHashMap<>(mining.rawIron());
        gains.forEach((maid, gain) -> counts.merge(maid, gain, Integer::sum));
        var observations = new LinkedHashMap<>(mining.trails());
        observations.putAll(trails);
        updateMining(activity, new GroupActivity.Mining(mining.startedAt(), mining.reserved(), mining.used(),
                mining.cap(), counts, observations, mining.diamond()));
    }

    synchronized void recordDiamond(UUID id, GroupActivity.Diamond diamond) throws IOException {
        var activity = activities.get(id);
        if (activity == null || (activity.phase() != Phase.ACTIVE
                && !(activity.phase() == Phase.PLANNED && !diamond.failure().isEmpty())) || activity.mining() == null
                || activity.mining().diamond() == null) return;
        var mining = activity.mining();
        if (!diamond.equals(mining.diamond()) && !diamond.follows(mining.diamond())) {
            throw new IllegalArgumentException("Invalid diamond activity transition");
        }
        updateMining(activity, new GroupActivity.Mining(mining.startedAt(), mining.reserved(), mining.used(),
                mining.cap(), mining.rawIron(), mining.trails(), diamond));
    }

    private void updateMining(GroupActivity activity, GroupActivity.Mining mining) throws IOException {
        if (!activity.mining().equals(mining)) {
            save(new GroupActivity(activity.plan(), activity.phase(), activity.end(), activity.members(), mining));
        }
    }

    synchronized void finishMining(UUID id, End reason) throws IOException {
        var activity = activities.get(id);
        if (activity != null && reason == End.MINING_COMPLETE && activity.mining() != null
                && activity.mining().diamond() != null && !deliveredDiamond(activity)) return;
        if (activity != null && activity.mining() != null
                && (activity.phase() == Phase.ACTIVE || activity.phase() == Phase.PLANNED)) save(end(activity, reason));
    }

    private static boolean deliveredDiamond(GroupActivity activity) {
        return activity.mining() != null && activity.mining().diamond() != null
                && activity.mining().diamond().stage() == GroupActivity.DiamondStage.DELIVERED;
    }

    private Member admit(Plan plan, Member member, boolean diamond) {
        if (member.consent() != Consent.ACCEPTED) return denyMember(plan, member, diamond, "consent_" + member.consent());
        if (occupied(member.scope())) return denyMember(plan, member, diamond, "member_occupied");
        var original = observe.apply(member.scope()).orElse(null);
        var permissions = policy.activityPermissions(member.scope());
        if (original == null) return denyMember(plan, member, diamond, "member_unobservable");
        if (!permissions.autonomousOuting()) return denyMember(plan, member, diamond, "outing_not_permitted");
        if (original.priority() == Priority.PLAYER || (original.priority() == Priority.WORK && !permissions.pauseWork())) {
            return denyMember(plan, member, diamond, "member_priority_" + original.priority());
        }
        if (!plan.destination().dimension().equals(original.position().dimension())) {
            return denyMember(plan, member, diamond, "different_dimension");
        }
        return new Member(member.scope(), member.consent(), Participation.ACTIVE, original, End.NONE);
    }

    private Member denyMember(Plan plan, Member member, boolean diamond, String reason) {
        if (diamond) GroupMining.diamondAdmission(plan.id(), "departure", member.scope().maidId() + "/journal/" + reason);
        return member;
    }

    private boolean occupied(Scope scope) {
        return activities.values().stream().filter(activity -> !activity.terminal()).flatMap(activity -> activity.members().stream())
                .anyMatch(member -> member.scope().maidId().equals(scope.maidId()) && member.occupied());
    }

    /** Returns the committed original only when the same live maid can still continue on behalf of this activity. */
    public synchronized Optional<Original> activeMember(UUID id, Scope scope) {
        var activity = activities.get(id);
        if (activity == null || activity.phase() != Phase.ACTIVE || clock.getAsLong() >= activity.plan().endsAt()) {
            return Optional.empty();
        }
        var member = member(activity, scope);
        if (member == null || member.participation() != Participation.ACTIVE) return Optional.empty();
        var current = observe.apply(scope);
        return current.isPresent() && loss(activity.plan(), member, current) == End.NONE
                ? Optional.of(member.original()) : Optional.empty();
    }

    synchronized void revokeOuting(UUID id, Scope scope) throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.plan().outingOrigin() == null) return;
        if (activity.phase() != Phase.PLANNED && activity.phase() != Phase.ACTIVE) return;
        if (scope == null || scope.equals(activity.plan().organizer())) {
            save(end(activity, End.PERMISSION_REVOKED));
        } else {
            var member = member(activity, scope);
            if (member != null && member.participation() == Participation.ACTIVE) {
                var roster = replaceMember(activity, member,
                        member.withParticipation(Participation.RETURNING, End.PERMISSION_REVOKED));
                save(keepGroupOrEnd(activity, roster, End.PERMISSION_REVOKED));
            }
        }
    }

    /** The authenticated owner of the organizer can cancel the entire activity. */
    public synchronized boolean cancel(UUID id, UUID owner) throws IOException {
        var activity = activities.get(id);
        if (activity == null || !activity.plan().organizer().owner().equals(owner)) return false;
        if (activity.end() == End.CANCELLED_BY_OWNER) return true;
        if (activity.phase() != Phase.PLANNED && activity.phase() != Phase.ACTIVE) return false;
        save(end(activity, End.CANCELLED_BY_OWNER));
        return true;
    }

    /** The authenticated owner of a member can withdraw that member's participation. */
    public synchronized boolean recall(UUID id, UUID owner, Scope scope) throws IOException {
        var activity = activities.get(id);
        if (activity == null || !scope.owner().equals(owner)) return false;
        var member = member(activity, scope);
        if (member == null) return false;
        if (member.consent() == Consent.WITHDRAWN) return true;
        if (activity.phase() == Phase.PLANNED) {
            replace(activity, member, new Member(scope, Consent.WITHDRAWN, Participation.NONE, null, End.NONE));
            return true;
        }
        if (member.release() == End.RECALLED) return true;
        if (member.participation() != Participation.ACTIVE) return false;
        var members = replaceMember(activity, member, member.withParticipation(Participation.RETURNING, End.RECALLED));
        save(keepGroupOrEnd(activity, members, End.RECALLED));
        return true;
    }

    synchronized void yieldToPlayer(UUID id, Scope scope) throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.phase() != Phase.ACTIVE) return;
        var member = member(activity, scope);
        if (member == null || member.participation() != Participation.ACTIVE) return;
        var members = replaceMember(activity, member, member.withParticipation(Participation.RETURNING, End.PLAYER_PRIORITY));
        save(keepGroupOrEnd(activity, members, End.GROUP_TOO_SMALL));
    }

    /**
     * Acknowledge a completed return, or release ownership after yielding to a newer player command.
     * The caller must compare the original entity and its own activity marker before restoring any state.
     */
    public synchronized boolean acknowledgeReturn(UUID id, Scope scope, Participation outcome) throws IOException {
        return acknowledgeReturn(id, scope, outcome, null);
    }

    synchronized boolean acknowledgeReturn(UUID id, Scope scope, Participation outcome, GroupActivity.Place position)
            throws IOException {
        if (outcome != Participation.RESTORED && outcome != Participation.RELEASED) return false;
        var activity = activities.get(id);
        if (activity == null) return false;
        var member = member(activity, scope);
        if (member == null) return false;
        if (member.participation() == outcome) return true;
        if (member.participation() != Participation.RETURNING) return false;
        if (position != null && outcome == Participation.RESTORED && !atPlace(position, member.original().position())) {
            return false;
        }
        var returned = position == null ? null : new GroupActivity.Return(position, clock.getAsLong());
        var amended = withMember(activity, member, new Member(scope, member.consent(), outcome, member.original(),
                member.release(), returned));
        save(amended.phase() == Phase.RETURNING ? finishIfReturned(amended) : amended);
        return true;
    }

    /** Reconciles loaded or freshly reopened state without replaying consent or external actions. */
    public synchronized void reconcile() throws IOException {
        long now = clock.getAsLong();
        var next = new LinkedHashMap<>(activities);
        boolean changed = false;
        for (var activity : activities.values()) {
            var reconciled = reconcile(activity, now);
            if (!activity.equals(reconciled)) {
                next.put(activity.plan().id(), reconciled);
                changed = true;
            }
        }
        if (changed) commit(next, gatherings);
    }

    private GroupActivity reconcile(GroupActivity activity, long now) {
        var plan = activity.plan();
        if (activity.phase() == Phase.PLANNED) {
            if (now >= plan.endsAt()) return end(activity, End.EXPIRED);
            if (!policy.activityPermissions(plan.organizer()).autonomousOuting()) return end(activity, End.PERMISSION_REVOKED);
        }
        if (activity.phase() != Phase.ACTIVE) return activity;
        if (plan.awaitingOwnerApproval()) return end(activity, End.PERMISSION_REVOKED);
        if (deliveredDiamond(activity)) return end(activity, End.MINING_COMPLETE);
        if (now >= plan.endsAt()) return end(activity, End.SCHEDULE_ENDED);
        var members = activity.members().stream().map(member -> {
            if (member.participation() != Participation.ACTIVE) return member;
            var reason = loss(plan, member, observe.apply(member.scope()));
            return reason == End.NONE ? member : member.withParticipation(Participation.RETURNING, reason);
        }).toList();
        var reason = policy.world().freeWorldActive() ? End.GROUP_TOO_SMALL : End.PERMISSION_REVOKED;
        return keepGroupOrEnd(activity, members, reason);
    }

    private End loss(Plan plan, Member member, Optional<Original> current) {
        var permissions = policy.activityPermissions(member.scope());
        if (!permissions.autonomousOuting() || (member.original().priority() == Priority.WORK && !permissions.pauseWork())) {
            return End.PERMISSION_REVOKED;
        }
        if (current.isEmpty()) return End.NONE; // An unloaded entity can be checked again when it is tracked.
        var observed = current.get();
        if (!observed.entity().equals(member.original().entity()) || observed.priority() == Priority.PLAYER
                || !plan.destination().dimension().equals(observed.position().dimension())) return End.PLAYER_PRIORITY;
        return observed.priority() == Priority.WORK && !permissions.pauseWork() ? End.PERMISSION_REVOKED : End.NONE;
    }

    private static GroupActivity keepGroupOrEnd(GroupActivity activity, List<Member> members, End reason) {
        long remaining = members.stream().filter(member -> member.participation() == Participation.ACTIVE).count();
        boolean leader = activity.mining() == null || members.stream().anyMatch(member ->
                member.scope().equals(activity.plan().organizer()) && member.participation() == Participation.ACTIVE);
        return leader && remaining >= GroupActivity.MIN_PARTICIPANTS
                ? new GroupActivity(activity.plan(), Phase.ACTIVE, End.NONE, members, activity.mining())
                : end(activity, members, reason);
    }

    private static GroupActivity end(GroupActivity activity, End reason) {
        return end(activity, activity.members(), reason);
    }

    private static GroupActivity end(GroupActivity activity, List<Member> roster, End reason) {
        if (reason == End.SCHEDULE_ENDED && activity.mining() != null && activity.mining().diamond() != null) {
            reason = End.EXPIRED;
        }
        End release = reason;
        var members = roster.stream().map(member -> member.participation() == Participation.ACTIVE
                ? member.withParticipation(Participation.RETURNING, release) : member).toList();
        var mining = activity.mining();
        if (mining != null && mining.diamond() != null && reason != End.MINING_COMPLETE && mining.diamond().failure().isEmpty()) {
            mining = new GroupActivity.Mining(mining.startedAt(), mining.reserved(), mining.used(), mining.cap(),
                    mining.rawIron(), mining.trails(), mining.diamond().failed(reason.name().toLowerCase(java.util.Locale.ROOT)));
        }
        return finishIfReturned(new GroupActivity(activity.plan(), Phase.RETURNING, reason, members, mining));
    }

    private static GroupActivity finishIfReturned(GroupActivity activity) {
        if (activity.members().stream().anyMatch(Member::occupied)) return activity;
        var phase = activity.end() == End.SCHEDULE_ENDED || activity.end() == End.MINING_COMPLETE
                ? Phase.FINISHED : Phase.CANCELLED;
        return new GroupActivity(activity.plan(), phase, activity.end(), activity.members(), activity.mining());
    }

    private static Member member(GroupActivity activity, Scope scope) {
        return activity.members().stream().filter(member -> member.scope().equals(scope)).findFirst().orElse(null);
    }

    private void replace(GroupActivity activity, Member previous, Member updated) throws IOException {
        save(withMember(activity, previous, updated));
    }

    private static GroupActivity withMember(GroupActivity activity, Member previous, Member updated) {
        return new GroupActivity(activity.plan(), activity.phase(), activity.end(),
                replaceMember(activity, previous, updated), activity.mining());
    }

    private static List<Member> replaceMember(GroupActivity activity, Member previous, Member updated) {
        return activity.members().stream().map(member -> member.equals(previous) ? updated : member).toList();
    }

    private void save(GroupActivity activity) throws IOException {
        var next = new LinkedHashMap<>(activities);
        next.put(activity.plan().id(), activity);
        commit(next, gatherings);
    }

    private void commit(Map<UUID, GroupActivity> next, Map<UUID, Gathering> nextGatherings) throws IOException {
        var committedActivities = Map.copyOf(next);
        var committedGatherings = Map.copyOf(nextGatherings);
        SocialSnapshotFile.replace(file, ".group-activity-", out -> {
            out.write(HEADER);
            activityJson.write(out, next);
            out.write(GATHERINGS);
            gatheringJson.write(out, nextGatherings);
            out.write('}');
        });
        activities = committedActivities;
        gatherings = committedGatherings;
    }
}
