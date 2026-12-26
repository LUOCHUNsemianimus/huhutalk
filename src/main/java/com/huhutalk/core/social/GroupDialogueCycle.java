package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

record GroupDialogueCycle(UUID id, Event trigger, String profile, long version, long committedThrough,
                          String topic, List<Actor> candidates, int successfulTurns, State state,
                          UUID paymentOperation, long triggerSequence, UUID replyRequest,
                          Quota quota, Actor pendingActor) {
    static final String EXPLICIT_TEXT = "explicit-text";
    static final String SMART_INPUT = "smart-input";

    boolean smartInput(long sequence) {
        return SMART_INPUT.equals(profile) && triggerSequence == sequence;
    }

    static final String PUBLIC_MENTIONS = "public-mentions";

    static final String ORDINARY_CONTEXT = "ordinary-context";

    boolean ordinaryContext() {
        return ORDINARY_CONTEXT.equals(profile);
    }

    boolean pooledPublic() {
        return publicMentions() || ordinaryContext();
    }

    static final String HIGH_PROFILE = "high-profile";

    boolean highProfile() {
        return HIGH_PROFILE.equals(profile);
    }

    static final String JOIN = "join-greeting";

    boolean joined() {
        return JOIN.equals(profile);
    }

    static final String IDLE_OPENING = "idle-opening";

    static Event openingEvent(UUID group, long through) {
        return new Event(group, UUID.nameUUIDFromBytes(
                (group + ":" + IDLE_OPENING + ":" + through).getBytes(StandardCharsets.UTF_8)));
    }

    static final String SMART_IDLE = "smart-idle-cycle";

    boolean smartIdle() {
        return SMART_IDLE.equals(profile);
    }

    static final String IDLE_TEXT = "idle-text-cycle";

    static final String HIGH_IDLE = "high-idle-text-cycle";

    boolean highIdle() {
        return HIGH_IDLE.equals(profile);
    }

    boolean idleText() {
        return IDLE_TEXT.equals(profile) || smartIdle() || highIdle();
    }

    UUID idleStep() {
        return UUID.nameUUIDFromBytes((id + ":reply:" + version).getBytes(StandardCharsets.UTF_8));
    }

    boolean idleOpening() {
        return IDLE_OPENING.equals(profile);
    }

    static Event publicMentionEvent(UUID group, long sequence) {
        return new Event(group, UUID.nameUUIDFromBytes(
                (group + ":" + PUBLIC_MENTIONS + ":" + sequence).getBytes(StandardCharsets.UTF_8)));
    }

    boolean publicMentions() {
        return PUBLIC_MENTIONS.equals(profile);
    }

    GroupDialogueCycle {
        Objects.requireNonNull(id);
        Objects.requireNonNull(trigger);
        Objects.requireNonNull(profile);
        Objects.requireNonNull(topic);
        Objects.requireNonNull(state);
        candidates = List.copyOf(candidates);
        if (profile.isBlank() || version <= 0 || committedThrough < 0 || successfulTurns < 0
                || quota == null && successfulTurns > 0 && (paymentOperation == null || candidates.size() != 1)
                || JOIN.equals(profile) && (quota == null || quota.turnsPerActor() != 1
                    || !id.equals(trigger.id()) || triggerSequence != 0
                    || state == State.WAITING_FOR_PLAYER)
                || (IDLE_TEXT.equals(profile) || SMART_IDLE.equals(profile) || HIGH_IDLE.equals(profile)) && (quota == null || !id.equals(trigger.id()) || triggerSequence != 0)
                || (HIGH_PROFILE.equals(profile) || HIGH_IDLE.equals(profile)) && (quota == null || !quota.unbounded())
                || quota != null && quota.unbounded() && !(HIGH_PROFILE.equals(profile)
                        || HIGH_IDLE.equals(profile) || ORDINARY_CONTEXT.equals(profile))
                || HIGH_PROFILE.equals(profile) && (triggerSequence <= 0 || triggerSequence > committedThrough)
                || quota != null && (candidates.isEmpty() || !quota.unbounded() && candidates.size() > quota.candidateLimit()
                    || new HashSet<>(candidates).size() != candidates.size()
                    || successfulTurns != quota.used().values().stream().mapToLong(Integer::longValue).sum()
                    || !candidates.stream().map(Actor::id).toList().containsAll(quota.used().keySet())
                    || (pendingActor == null) != (paymentOperation == null)
                    || pendingActor != null && (state != State.CONTINUING || replyRequest == null
                        || (JOIN.equals(profile) || IDLE_TEXT.equals(profile) || SMART_IDLE.equals(profile) || HIGH_IDLE.equals(profile) ? triggerSequence != 0 : triggerSequence <= 0)
                        || !candidates.contains(pendingActor)
                        || !quota.hasTurn(pendingActor)))) {
            throw new IllegalArgumentException("Invalid group dialogue cycle");
        }
    }

    GroupDialogueCycle(UUID id, Event trigger, String profile, long version, long committedThrough,
                       String topic, List<Actor> candidates, int successfulTurns, State state) {
        this(id, trigger, profile, version, committedThrough, topic, candidates, successfulTurns, state, null, 0, null, null, null);
    }

    GroupDialogueCycle(UUID id, Event trigger, String profile, long version, long committedThrough,
                       String topic, List<Actor> candidates, int successfulTurns, State state,
                       UUID paymentOperation, long triggerSequence, UUID replyRequest) {
        this(id, trigger, profile, version, committedThrough, topic, candidates, successfulTurns, state,
                paymentOperation, triggerSequence, replyRequest, null, null);
    }

    record Quota(int candidateLimit, int turnsPerActor, Map<UUID, Integer> used, boolean unbounded,
                 Integer ordinaryN) {
        Quota(int candidateLimit, int turnsPerActor, Map<UUID, Integer> used, boolean unbounded) {
            this(candidateLimit, turnsPerActor, used, unbounded, null);
        }

        Quota(int candidateLimit, int turnsPerActor, Map<UUID, Integer> used) {
            this(candidateLimit, turnsPerActor, used, false);
        }

        static Quota withoutLimits() {
            return new Quota(0, 0, Map.of(), true);
        }

        boolean hasTurn(Actor actor) {
            return unbounded || used.getOrDefault(actor.id(), 0) < turnsPerActor;
        }

        Quota {
            used = Map.copyOf(used);
            if ((unbounded ? candidateLimit != 0 || turnsPerActor != 0 : candidateLimit <= 0 || turnsPerActor <= 0)
                    || used.values().stream().anyMatch(count -> count <= 0 || !unbounded && count > turnsPerActor)) {
                throw new IllegalArgumentException("Invalid dialogue quota");
            }
        }
    }

    Actor replyActor() {
        return quota == null && candidates.size() == 1 ? candidates.get(0) : pendingActor;
    }

    boolean mayBind(Actor actor) {
        return quota != null && state == State.CONTINUING && pendingActor == null
                && candidates.contains(actor) && quota.hasTurn(actor);
    }

    GroupDialogueCycle bind(Actor actor, UUID operation, UUID request, long source) {
        return new GroupDialogueCycle(id, trigger, profile, version + 1, committedThrough, topic, candidates,
                successfulTurns, state, operation, source, request, quota, actor);
    }

    // The caller supplies a stable ID for the originating event and checks source authorization.
    record Event(UUID group, UUID id) {
        Event {
            Objects.requireNonNull(group);
            Objects.requireNonNull(id);
        }
    }

    record Snapshot(UUID group, GroupDialogueCycle cycle, long ledgerThrough) {}

    enum State {
        CONTINUING, WAITING_FOR_PLAYER, ENDED, CANCELLED, SUPERSEDED;

        boolean active() {
            return this == CONTINUING || this == WAITING_FOR_PLAYER;
        }
    }

    UUID activeRequest() {
        return replyRequest == null ? trigger.id() : replyRequest;
    }

    GroupDialogueCycle completeReply(long through, boolean waitForPlayer) {
        if (quota != null) {
            var used = new HashMap<>(quota.used());
            used.merge(pendingActor.id(), 1, Integer::sum);
            boolean exhausted = !quota.unbounded() && candidates.stream()
                    .allMatch(actor -> used.getOrDefault(actor.id(), 0) == quota.turnsPerActor());
            State next = waitForPlayer && (smartIdle() || ordinaryContext()) ? State.WAITING_FOR_PLAYER
                    : exhausted ? State.ENDED : waitForPlayer ? State.WAITING_FOR_PLAYER : State.CONTINUING;
            return new GroupDialogueCycle(id, trigger, profile, version + 1, through, topic, candidates,
                    successfulTurns + 1, next, null, highProfile() ? triggerSequence : 0, null,
                    new Quota(quota.candidateLimit(), quota.turnsPerActor(), used, quota.unbounded(), quota.ordinaryN()), null);
        }
        return new GroupDialogueCycle(id, trigger, profile, version + 1, through, topic, candidates,
                successfulTurns + 1, waitForPlayer ? State.WAITING_FOR_PLAYER : State.ENDED,
                paymentOperation, triggerSequence, replyRequest);
    }

    GroupDialogueCycle advance(State next, long through) {
        return advance(next, through, triggerSequence);
    }

    GroupDialogueCycle advance(State next, long through, long source) {
        if (quota != null) {
            return new GroupDialogueCycle(id, trigger, profile, version + 1, through, topic, candidates,
                    successfulTurns, next, null, highProfile() ? source : 0, null, quota, null);
        }
        return new GroupDialogueCycle(id, trigger, profile, version + 1, through, topic, candidates, successfulTurns, next,
                paymentOperation, triggerSequence, replyRequest);
    }
}
