package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Scope;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable world state for a group outing. Schedule times use overworld game ticks. */
public record GroupActivity(Plan plan, Phase phase, End end, List<Member> members) {
    public static final int MIN_PARTICIPANTS = 2;

    public enum Source { SIMULATED, REAL_AGENT }
    public enum Phase { PLANNED, ACTIVE, RETURNING, FINISHED, CANCELLED }
    public enum End {
        NONE, SCHEDULE_ENDED, CANCELLED_BY_OWNER, RECALLED, PERMISSION_REVOKED, PLAYER_PRIORITY, GROUP_TOO_SMALL, EXPIRED
    }
    public enum Consent { PENDING, ACCEPTED, DECLINED, WITHDRAWN }
    public enum Participation { NONE, ACTIVE, RETURNING, RESTORED, RELEASED }
    public enum Priority { FREE, WORK, PLAYER }

    public record Block(int x, int y, int z) {}

    public record Place(String dimension, Block position) {
        public Place {
            if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("Missing dimension");
            Objects.requireNonNull(position);
        }
    }

    public record Plan(UUID id, Source source, UUID groupId, Scope organizer, List<Scope> invitees,
                       Place destination, long startsAt, long endsAt) {
        public Plan {
            Objects.requireNonNull(id);
            Objects.requireNonNull(source);
            Objects.requireNonNull(groupId);
            Objects.requireNonNull(organizer);
            Objects.requireNonNull(destination);
            invitees = List.copyOf(invitees);
            var ids = new HashSet<String>();
            for (Scope scope : invitees) {
                if (!ids.add(scope.maidId())) throw new IllegalArgumentException("Duplicate activity member");
            }
            if (!invitees.contains(organizer) || invitees.size() < MIN_PARTICIPANTS || startsAt < 0
                    || endsAt <= startsAt) throw new IllegalArgumentException("Invalid group activity plan");
        }
    }

    /** Captured when the service commits participation, before the caller can change entity state. */
    public record Original(UUID entity, Place position, String taskId, String schedule, boolean homeMode,
                           boolean sitting, boolean followingOwner, Block restriction, float restrictionRadius,
                           Block work, Block idle, Block sleep, Priority priority, String scheduleMode) {
        public Original(UUID entity, Place position, String taskId, String schedule, boolean homeMode,
                        boolean sitting, boolean followingOwner, Block restriction, float restrictionRadius,
                        Block work, Block idle, Block sleep, Priority priority) {
            this(entity, position, taskId, schedule, homeMode, sitting, followingOwner, restriction, restrictionRadius,
                    work, idle, sleep, priority, null);
        }

        public Original {
            Objects.requireNonNull(entity);
            Objects.requireNonNull(position);
            Objects.requireNonNull(taskId);
            Objects.requireNonNull(schedule);
            Objects.requireNonNull(priority);
        }
    }

    public record Return(Place position, long at) {
        public Return { Objects.requireNonNull(position); }
    }

    public record Member(Scope scope, Consent consent, Participation participation, Original original, End release,
                         Return returned) {
        public Member(Scope scope, Consent consent, Participation participation, Original original, End release) {
            this(scope, consent, participation, original, release, null);
        }

        public Member {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(consent);
            Objects.requireNonNull(participation);
            Objects.requireNonNull(release);
            if (participation == Participation.NONE || participation == Participation.ACTIVE) {
                if (release != End.NONE) throw new IllegalArgumentException("Unexpected release reason");
            } else if (release == End.NONE) {
                throw new IllegalArgumentException("Missing release reason");
            }
            if (participation == Participation.NONE ? original != null : original == null || consent != Consent.ACCEPTED) {
                throw new IllegalArgumentException("Invalid participation snapshot");
            }
            if (returned != null && participation != Participation.RESTORED && participation != Participation.RELEASED) {
                throw new IllegalArgumentException("Unexpected return observation");
            }
        }

        boolean occupied() {
            return participation == Participation.ACTIVE || participation == Participation.RETURNING;
        }

        Member withParticipation(Participation next, End reason) {
            return new Member(scope, consent, next, original, reason);
        }
    }

    public GroupActivity {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(phase);
        Objects.requireNonNull(end);
        members = List.copyOf(members);
        if (!plan.invitees().equals(members.stream().map(Member::scope).toList())) {
            throw new IllegalArgumentException("Activity members do not match the plan");
        }
        long active = members.stream().filter(member -> member.participation() == Participation.ACTIVE).count();
        boolean occupied = members.stream().anyMatch(Member::occupied);
        boolean valid = switch (phase) {
            case PLANNED -> end == End.NONE && members.stream().allMatch(member -> member.participation() == Participation.NONE);
            case ACTIVE -> end == End.NONE && active >= MIN_PARTICIPANTS;
            case RETURNING -> end != End.NONE && active == 0;
            case FINISHED -> end == End.SCHEDULE_ENDED && !occupied;
            case CANCELLED -> end != End.NONE && end != End.SCHEDULE_ENDED && !occupied;
        };
        if (!valid) throw new IllegalArgumentException("Invalid activity phase");
    }

    public boolean terminal() {
        return phase == Phase.FINISHED || phase == Phase.CANCELLED;
    }
}
