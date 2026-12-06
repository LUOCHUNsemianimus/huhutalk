package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Scope;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable world state for a group outing. Schedule times use overworld game ticks. */
public record GroupActivity(Plan plan, Phase phase, End end, List<Member> members, Mining mining) {
    public static final int MIN_PARTICIPANTS = 2;

    public enum Source { SIMULATED, REAL_AGENT }
    public enum Phase { PLANNED, ACTIVE, RETURNING, FINISHED, CANCELLED }
    public enum End {
        NONE, SCHEDULE_ENDED, CANCELLED_BY_OWNER, RECALLED, PERMISSION_REVOKED, PLAYER_PRIORITY, GROUP_TOO_SMALL, EXPIRED,
        MINING_COMPLETE, MINING_STOPPED, SERVER_RELOADED
    }
    public enum Consent { PENDING, ACCEPTED, DECLINED, WITHDRAWN }
    public enum Participation { NONE, ACTIVE, RETURNING, RESTORED, RELEASED }
    public enum Priority { FREE, WORK, PLAYER }

    public record Block(int x, int y, int z) {}

    /** The activity ID is also the Agent goal ID. Scope keys are stable maid UUID strings. */
    public record Mining(long startedAt, int reserved, int used, int cap,
                         java.util.Map<String, Integer> rawIron, java.util.Map<String, List<Block>> trails,
                         Diamond diamond) {
        public Mining(long startedAt, int reserved, int used, int cap,
                      java.util.Map<String, Integer> rawIron, java.util.Map<String, List<Block>> trails) {
            this(startedAt, reserved, used, cap, rawIron, trails, null);
        }

        public Mining {
            rawIron = java.util.Map.copyOf(rawIron);
            var copied = new java.util.LinkedHashMap<String, List<Block>>();
            trails.forEach((maid, trail) -> copied.put(maid, List.copyOf(trail)));
            trails = java.util.Map.copyOf(copied);
            if (startedAt < -1 || used < 0 || reserved < used || cap < 1
                    || rawIron.values().stream().anyMatch(count -> count < 0 || count > cap)) {
                throw new IllegalArgumentException("Invalid mining ledger");
            }
        }
    }

    public enum DiamondStage { PREPARE_LEADER, ASSIGNED, HANDOFF, CRAFT_PICK, FIND_DIAMOND, BRING_BACK, DELIVERED }

    /** The organizer is the leader and crafting recipient. The second invitee produces the ingots. */
    public record Diamond(DiamondStage stage, int produced, int handedOver, Block ore, String report, String failure) {
        public Diamond {
            Objects.requireNonNull(stage);
            Objects.requireNonNull(report);
            Objects.requireNonNull(failure);
            if (produced < 0 || produced > 3 || handedOver < 0 || handedOver > produced
                    || (stage.ordinal() >= DiamondStage.HANDOFF.ordinal() && produced != 3)
                    || (stage.ordinal() >= DiamondStage.CRAFT_PICK.ordinal() && handedOver != 3)
                    || (stage.ordinal() >= DiamondStage.BRING_BACK.ordinal() && ore == null)) {
                throw new IllegalArgumentException("Invalid diamond work receipt");
            }
        }

        static Diamond preparing() { return new Diamond(DiamondStage.PREPARE_LEADER, 0, 0, null, "preparing", ""); }

        Diamond failed(String reason) { return new Diamond(stage, produced, handedOver, ore, report, reason); }

        boolean follows(Diamond previous) {
            return previous.failure().isEmpty() && stage.ordinal() >= previous.stage().ordinal()
                    && stage.ordinal() <= previous.stage().ordinal() + 1
                    && produced >= previous.produced() && produced <= previous.produced() + 1
                    && handedOver >= previous.handedOver()
                    && (previous.ore() == null || previous.ore().equals(ore));
        }
    }

    public record Place(String dimension, Block position) {
        public Place {
            if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("Missing dimension");
            Objects.requireNonNull(position);
        }
    }

    public record OutingOrigin(UUID cycle, long sequence, long proposedAt, Long ownerApprovedAt) {
        public OutingOrigin(UUID cycle, long sequence, long proposedAt) {
            this(cycle, sequence, proposedAt, null);
        }

        public OutingOrigin {
            if (cycle == null || sequence <= 0 || proposedAt < 0
                    || ownerApprovedAt != null && ownerApprovedAt < proposedAt) {
                throw new IllegalArgumentException("Invalid outing source");
            }
        }
    }

    public record Plan(UUID id, Source source, UUID groupId, Scope organizer, List<Scope> invitees,
                       Place destination, long startsAt, long endsAt, OutingOrigin outingOrigin) {
        public Plan(UUID id, Source source, UUID groupId, Scope organizer, List<Scope> invitees,
                    Place destination, long startsAt, long endsAt) {
            this(id, source, groupId, organizer, invitees, destination, startsAt, endsAt, null);
        }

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

        public boolean awaitingOwnerApproval() {
            return outingOrigin != null && outingOrigin.ownerApprovedAt() == null;
        }

        Plan approveOuting(long now, long departureDelay) {
            if (!awaitingOwnerApproval()) throw new IllegalStateException("No pending outing approval");
            long duration = endsAt - startsAt;
            long start = Math.addExact(now, departureDelay);
            return new Plan(id, source, groupId, organizer, invitees, destination, start,
                    Math.addExact(start, duration),
                    new OutingOrigin(outingOrigin.cycle(), outingOrigin.sequence(), outingOrigin.proposedAt(), now));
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

    public GroupActivity(Plan plan, Phase phase, End end, List<Member> members) {
        this(plan, phase, end, members, null);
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
            case FINISHED -> (end == End.SCHEDULE_ENDED || end == End.MINING_COMPLETE) && !occupied;
            case CANCELLED -> end != End.NONE && end != End.SCHEDULE_ENDED && end != End.MINING_COMPLETE && !occupied;
        };
        if (!valid || ((plan.source() == Source.REAL_AGENT) != (mining != null))) {
            throw new IllegalArgumentException("Invalid activity phase or source");
        }
    }

    public boolean terminal() {
        return phase == Phase.FINISHED || phase == Phase.CANCELLED;
    }
}
