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
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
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
    private static final int SCHEMA = 2;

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

        boolean settled() {
            return shared.contains(Delivery.GROUP) && shared.contains(Delivery.SPACE)
                    && present.stream().allMatch(attendance -> archived.contains(attendance.scope()));
        }
    }

    private final Path file;
    private final SocialPolicyStore policy;
    private final LongSupplier clock;
    private final Function<Scope, Optional<Original>> observe;
    private Map<UUID, GroupActivity> activities;
    private Map<UUID, Gathering> gatherings;

    public GroupActivityService(Path worldRoot, SocialPolicyStore policy, LongSupplier clock,
                                Function<Scope, Optional<Original>> observe) throws IOException {
        file = worldRoot.resolve("huhutalk_social/group_activities.json");
        this.policy = Objects.requireNonNull(policy);
        this.clock = Objects.requireNonNull(clock);
        this.observe = Objects.requireNonNull(observe);
        try {
            Journal journal = Objects.requireNonNull(JSON.fromJson(Files.readString(file), Journal.class));
            activities = Map.copyOf(journal.activities());
            if ((journal.schema() != 1 && journal.schema() != SCHEMA) || activities.entrySet().stream()
                    .anyMatch(entry -> !entry.getKey().equals(entry.getValue().plan().id()))) {
                throw new IOException("Invalid group activity journal");
            }
            gatherings = journal.schema() == 1 ? Map.of() : Map.copyOf(journal.gatherings());
        } catch (NoSuchFileException absent) {
            activities = Map.of();
            gatherings = Map.of();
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

    /** All positions come from one server tick, before the group transitions to returning. */
    synchronized boolean recordGathering(UUID id, Map<Scope, GroupActivity.Place> positions) throws IOException {
        var activity = activities.get(id);
        long now = clock.getAsLong();
        if (activity == null || activity.phase() != Phase.ACTIVE || now >= activity.plan().endsAt()) return false;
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
        return gatherings.entrySet().stream().filter(entry -> !entry.getValue().settled())
                .map(Map.Entry::getKey).filter(id -> activities.get(id).terminal()).toList();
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
        var previous = activities.get(plan.id());
        if (previous != null) return previous.plan().equals(plan);
        if (plan.source() != Source.SIMULATED || clock.getAsLong() >= plan.endsAt()
                || !policy.activityPermissions(plan.organizer()).autonomousOuting()
                || observe.apply(plan.organizer()).isEmpty()) return false;
        var members = plan.invitees().stream()
                .map(scope -> new Member(scope, Consent.PENDING, Participation.NONE, null, End.NONE)).toList();
        save(new GroupActivity(plan, Phase.PLANNED, End.NONE, members));
        return true;
    }

    /** Records a decision from the named member. Every eventual participant must accept, including the organizer. */
    public synchronized boolean consent(UUID id, Scope scope, Consent consent) throws IOException {
        var activity = activities.get(id);
        if (activity == null || (consent != Consent.ACCEPTED && consent != Consent.DECLINED)) return false;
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
        if (activity.phase() != Phase.PLANNED || now < plan.startsAt() || now >= plan.endsAt()) return false;
        var participants = activity.members().stream().map(member -> admit(plan, member)).toList();
        if (participants.stream().filter(Member::occupied).count() < GroupActivity.MIN_PARTICIPANTS
                || participants.stream().noneMatch(member -> member.scope().equals(plan.organizer()) && member.occupied())) {
            return false;
        }
        save(new GroupActivity(plan, Phase.ACTIVE, End.NONE, participants));
        return true;
    }

    private Member admit(Plan plan, Member member) {
        if (member.consent() != Consent.ACCEPTED || occupied(member.scope())) return member;
        var original = observe.apply(member.scope()).orElse(null);
        var permissions = policy.activityPermissions(member.scope());
        if (original == null || !permissions.autonomousOuting() || original.priority() == Priority.PLAYER
                || (original.priority() == Priority.WORK && !permissions.pauseWork())
                || !plan.destination().dimension().equals(original.position().dimension())) return member;
        return new Member(member.scope(), member.consent(), Participation.ACTIVE, original, End.NONE);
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
        save(keepGroupOrEnd(activity.plan(), members, End.RECALLED));
        return true;
    }

    synchronized void yieldToPlayer(UUID id, Scope scope) throws IOException {
        var activity = activities.get(id);
        if (activity == null || activity.phase() != Phase.ACTIVE) return;
        var member = member(activity, scope);
        if (member == null || member.participation() != Participation.ACTIVE) return;
        var members = replaceMember(activity, member, member.withParticipation(Participation.RETURNING, End.PLAYER_PRIORITY));
        save(keepGroupOrEnd(activity.plan(), members, End.GROUP_TOO_SMALL));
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
        if (now >= plan.endsAt()) return end(activity, End.SCHEDULE_ENDED);
        var members = activity.members().stream().map(member -> {
            if (member.participation() != Participation.ACTIVE) return member;
            var reason = loss(plan, member, observe.apply(member.scope()));
            return reason == End.NONE ? member : member.withParticipation(Participation.RETURNING, reason);
        }).toList();
        var reason = policy.world().freeWorldActive() ? End.GROUP_TOO_SMALL : End.PERMISSION_REVOKED;
        return keepGroupOrEnd(plan, members, reason);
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

    private static GroupActivity keepGroupOrEnd(Plan plan, List<Member> members, End reason) {
        long remaining = members.stream().filter(member -> member.participation() == Participation.ACTIVE).count();
        return remaining >= GroupActivity.MIN_PARTICIPANTS ? new GroupActivity(plan, Phase.ACTIVE, End.NONE, members)
                : end(plan, members, reason);
    }

    private static GroupActivity end(GroupActivity activity, End reason) {
        return end(activity.plan(), activity.members(), reason);
    }

    private static GroupActivity end(Plan plan, List<Member> roster, End reason) {
        var members = roster.stream().map(member -> member.participation() == Participation.ACTIVE
                ? member.withParticipation(Participation.RETURNING, reason) : member).toList();
        return finishIfReturned(new GroupActivity(plan, Phase.RETURNING, reason, members));
    }

    private static GroupActivity finishIfReturned(GroupActivity activity) {
        if (activity.members().stream().anyMatch(Member::occupied)) return activity;
        var phase = activity.end() == End.SCHEDULE_ENDED ? Phase.FINISHED : Phase.CANCELLED;
        return new GroupActivity(activity.plan(), phase, activity.end(), activity.members());
    }

    private static Member member(GroupActivity activity, Scope scope) {
        return activity.members().stream().filter(member -> member.scope().equals(scope)).findFirst().orElse(null);
    }

    private void replace(GroupActivity activity, Member previous, Member updated) throws IOException {
        save(withMember(activity, previous, updated));
    }

    private static GroupActivity withMember(GroupActivity activity, Member previous, Member updated) {
        return new GroupActivity(activity.plan(), activity.phase(), activity.end(), replaceMember(activity, previous, updated));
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
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".group-activity-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(new Journal(SCHEMA, next, nextGatherings)));
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            activities = Map.copyOf(next);
            gatherings = Map.copyOf(nextGatherings);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
