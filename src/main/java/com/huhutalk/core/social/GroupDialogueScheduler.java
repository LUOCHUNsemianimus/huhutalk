package com.huhutalk.core.social;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Server-thread state for one group or one incarnation of a group call. */
public final class GroupDialogueScheduler {
    private static final long EXPIRY = Duration.ofSeconds(90).toNanos();
    private static final long UNANSWERED_DELAY = Duration.ofSeconds(15).toNanos();
    private static final long SELF_CHAT_DELAY = Duration.ofSeconds(20).toNanos();

    public record Scope(UUID group, Optional<UUID> call) {
        public Scope {
            Objects.requireNonNull(group);
            Objects.requireNonNull(call);
        }
    }

    static boolean validText(String text, boolean shortReply) {
        if (text.startsWith("<") || text.startsWith("{") || text.startsWith("@")
                || text.codePoints().anyMatch(Character::isISOControl)) return false;
        return !shortReply || text.codePointCount(0, text.length()) <= 18
                && text.strip().replaceFirst("[.!?。！？]$", "").codePoints()
                        .noneMatch(code -> ".!?。！？".indexOf(code) >= 0);
    }

    public enum Source { GROUP_MESSAGE, VIDEO_TRANSCRIPT, UNANSWERED_SEGMENT, IDLE_EPOCH, VIDEO_WORK_MILESTONE }
    public enum Trigger { EXPLICIT, CONTEXT, IDLE }
    public enum Admission { ACCEPTED, DUPLICATE, FULL, STALE_SCOPE, BUSY }
    public enum Removal { EXPIRED, REVOKED, PLAYER_LEFT, SCOPE_CLOSED, DISPLACED_BY_EXPLICIT }

    /**
     * Text uses the persisted group sequence. Video uses a call-wide ordinal assigned
     * in admission order after the adapter validates membership, join generation and
     * the sender's monotonic transcript sequence.
     */
    public record Event(Source source, long sequence) {
        public Event {
            Objects.requireNonNull(source);
            if (sequence <= 0) throw new IllegalArgumentException("Event sequence must be positive");
        }
    }

    public record Request(UUID id, Scope scope, UUID player, Event event, Trigger trigger,
                          Optional<UUID> targetMaid) {
        public Request {
            Objects.requireNonNull(id);
            Objects.requireNonNull(scope);
            Objects.requireNonNull(player);
            Objects.requireNonNull(event);
            Objects.requireNonNull(trigger);
            Objects.requireNonNull(targetMaid);
            boolean automatic = event.source() == Source.UNANSWERED_SEGMENT || event.source() == Source.IDLE_EPOCH;
            if (automatic != (trigger == Trigger.IDLE)
                    || (trigger == Trigger.EXPLICIT) != targetMaid.isPresent()
                    || (event.source() == Source.VIDEO_WORK_MILESTONE
                        && (scope.call().isEmpty() || trigger != Trigger.CONTEXT))
                    || (event.source() == Source.GROUP_MESSAGE && scope.call().isPresent())
                    || ((event.source() == Source.VIDEO_TRANSCRIPT)
                    && scope.call().isEmpty())) {
                throw new IllegalArgumentException("Event, trigger, target and scope must agree");
            }
        }
    }

    public record Invalidated(Request request, Removal reason) {}
    public record Result(Admission admission, List<Invalidated> expired) {}
    public record Observation(Scope scope, Event start, Event end) {}
    public record Dispatch(Optional<Request> request, List<Invalidated> expired,
                           Optional<Observation> observation) {
        public Dispatch(Optional<Request> request, List<Invalidated> expired) {
            this(request, expired, Optional.empty());
        }
    }
    public record RoomState(boolean recognizing, boolean speaking, boolean explicitCandidate,
                            boolean executionHeld) {
        private boolean busy() {
            return recognizing || speaking || explicitCandidate || executionHeld;
        }
    }

    private record Segment(Event start, Event end, UUID player) {}
    private record Pending(List<Request> targets, long acceptedAt) {
        Request request() { return targets.get(0); }
    }

    private final Scope scope;
    private final LongSupplier clock;
    private final Map<UUID, ArrayDeque<Pending>> queues = new LinkedHashMap<>();
    private long lastActivity;
    private long openingThrough = -1;
    private long openingSince;

    private long lastSequence;
    private long idleEpoch = 1;
    private long offeredIdleEpoch;
    private Segment segment;
    private boolean segmentConsumed;
    private int pendingCount;
    private boolean closed;

    /** Initial sequence is the adapter's already-processed watermark, or zero for a new stream. */
    public GroupDialogueScheduler(Scope scope, LongSupplier clock, long initialSequence) {
        this.scope = Objects.requireNonNull(scope);
        this.clock = Objects.requireNonNull(clock);
        if (initialSequence < 0) throw new IllegalArgumentException("Negative initial sequence");
        lastSequence = initialSequence;
        lastActivity = clock.getAsLong();
    }

    boolean greetingReady(RoomState room) {
        return !closed && !room.busy() && pendingCount == 0;
    }

    long remainingOpeningSeconds(long through, long interval) {
        if (openingThrough != through) return -1;
        long remaining = Math.max(0, interval - (clock.getAsLong() - openingSince));
        return (remaining + 999_999_999L) / 1_000_000_000L;
    }

    boolean openingDue(long through, long interval, RoomState room) {
        long now = clock.getAsLong();
        if (openingThrough != through) {
            openingThrough = through;
            openingSince = now;
        }
        return !closed && scope.call().isEmpty() && !room.busy() && pendingCount == 0
                && now - openingSince >= interval;
    }

    void openingAttempted() {
        openingSince = clock.getAsLong();
    }

    public long lastSequence() {
        return lastSequence;
    }

    /** Submit every dispatch-eligible message in stream order, including rejected offers. */
    public Result submit(Request request, RoomState room) {
        return submit(List.of(request), room);
    }

    /** All targets are admitted as one event and share its original deadline. */
    public Result submit(List<Request> targets, RoomState room) {
        targets = List.copyOf(targets);
        Request request = targets.get(0);
        if (targets.stream().anyMatch(target -> !target.event().equals(request.event())
                || !target.scope().equals(request.scope()) || !target.player().equals(request.player())
                || target.trigger() != request.trigger())
                || targets.stream().map(Request::targetMaid).distinct().count() != targets.size()
                || targets.stream().map(Request::id).distinct().count() != targets.size()) {
            throw new IllegalArgumentException("Targets must share one event and have distinct identities");
        }
        if (request.trigger() == Trigger.IDLE) throw new IllegalArgumentException("Use pollIdle");
        long now = clock.getAsLong();
        List<Invalidated> expired = expire(now);
        Admission observed = observe(request.scope(), request.player(), request.event(), now);
        if (observed != Admission.ACCEPTED) return new Result(observed, expired);

        if (request.trigger() == Trigger.CONTEXT && (room.busy() || hasExplicit())) {
            return new Result(Admission.BUSY, expired);
        }
        ArrayDeque<Pending> queue = queues.get(request.player());
        boolean playerFull = queue != null && queue.size() == 2;
        if (pendingCount == 32 || playerFull) {
            Pending displaced = null;
            if (request.trigger() == Trigger.EXPLICIT) {
                displaced = playerFull ? firstPending(queue, Trigger.CONTEXT)
                        : queues.values().stream().map(q -> firstPending(q, Trigger.CONTEXT))
                                .filter(Objects::nonNull).findFirst().orElse(null);
            }
            if (displaced == null) return new Result(Admission.FULL, expired);
            Pending victim = displaced;
            var invalidated = new ArrayList<>(expired);
            invalidated.addAll(remove(pending -> pending == victim, Removal.DISPLACED_BY_EXPLICIT));
            expired = List.copyOf(invalidated);
        }
        queues.computeIfAbsent(request.player(), ignored -> new ArrayDeque<>()).addLast(new Pending(targets, now));
        pendingCount++;
        return new Result(Admission.ACCEPTED, expired);
    }

    /** Poll after the adapter confirms room execution is available. Explicit heads take precedence. */
    public Dispatch poll(RoomState room) {
        List<Invalidated> expired = expire();
        if (room.executionHeld()) return new Dispatch(Optional.empty(), expired);

        Trigger trigger = Trigger.EXPLICIT;
        UUID player = firstPlayer(trigger);
        if (player == null && !room.busy()) {
            trigger = Trigger.CONTEXT;
            player = firstPlayer(trigger);
        }
        if (player == null) return new Dispatch(Optional.empty(), expired);

        ArrayDeque<Pending> queue = queues.remove(player);
        Pending selected = firstPending(queue, trigger);
        queue.remove(selected);
        Request request = selected.request();
        if (selected.targets().size() == 1) {
            pendingCount--;
        } else {
            queue.addFirst(new Pending(selected.targets().subList(1, selected.targets().size()),
                    selected.acceptedAt()));
        }
        if (!queue.isEmpty()) queues.put(player, queue);
        return new Dispatch(Optional.of(request), expired, observation());
    }

    private UUID firstPlayer(Trigger trigger) {
        for (var entry : queues.entrySet()) {
            if (firstPending(entry.getValue(), trigger) != null) return entry.getKey();
        }
        return null;
    }

    private static Pending firstPending(ArrayDeque<Pending> queue, Trigger trigger) {
        for (Pending pending : queue) {
            if (pending.request().trigger() == trigger) return pending;
        }
        return null;
    }

    boolean hasExplicit() {
        return firstPlayer(Trigger.EXPLICIT) != null;
    }

    /** Records ordinary validated traffic without creating a pending paid request. */
    public Admission observe(Scope eventScope, UUID player, Event event) {
        return observe(eventScope, player, event, clock.getAsLong());
    }

    private Admission observe(Scope eventScope, UUID player, Event event, long now) {
        if (closed || !scope.equals(eventScope)) return Admission.STALE_SCOPE;
        Objects.requireNonNull(player);
        Source expected = scope.call().isPresent() ? Source.VIDEO_TRANSCRIPT : Source.GROUP_MESSAGE;
        if (event.source() != expected) throw new IllegalArgumentException("Wrong observation source");
        if (event.sequence() <= lastSequence) return Admission.DUPLICATE;
        lastSequence = event.sequence();
        recordActivity(now);
        if (segment == null) {
            segment = new Segment(event, event, player);
            segmentConsumed = false;
        } else {
            segment = new Segment(segment.start(), event, segment.player());
        }
        return Admission.ACCEPTED;
    }

    public Optional<Observation> observation() {
        return segment == null ? Optional.empty() : Optional.of(new Observation(scope, segment.start(), segment.end()));
    }

    void discardObservation(Observation stale) {
        if (observation().filter(stale::equals).isPresent()) segment = null;
    }

    public void activity() {
        if (!closed) recordActivity(clock.getAsLong());
    }

    private void recordActivity(long now) {
        lastActivity = now;
        idleEpoch++;
    }

    /** Signal a validated public answer to the indicated segment, ignoring late answers to older segments. */
    public boolean publicAnswer(Event segmentStart) {
        return publicAnswer(new Observation(scope, segmentStart, segmentStart));
    }

    public boolean publicAnswer(Observation answered) {
        if (closed || answered == null || observation().filter(answered::equals).isEmpty()) return false;
        activity();
        segment = null;
        return true;
    }

    void publicAnswerThrough(Observation observed, long through, java.util.Map<Long, UUID> remaining) {
        if (closed || segment == null || observed == null || !scope.equals(observed.scope())
                || !segment.start().equals(observed.start()) || through < segment.start().sequence()
                || through > observed.end().sequence()) return;
        if (through >= segment.end().sequence()) {
            publicAnswer(observation().orElseThrow());
            return;
        }
        var first = remaining.entrySet().stream()
                .filter(row -> row.getKey() > through && row.getKey() <= segment.end().sequence())
                .min(java.util.Map.Entry.comparingByKey()).orElse(null);
        if (first != null) {
            segment = new Segment(new Event(segment.start().source(), first.getKey()), segment.end(), first.getValue());
            segmentConsumed = false;
            activity();
        }
    }

    /**
     * Claims one opportunity. The adapter supplies a trusted idle actor and stable request ID
     * for the offered event, applies room toggles and frequency through allowed, and retains
     * responsibility for the existing speech floor.
     */
    public Dispatch pollIdle(RoomState room, Predicate<Event> allowed, UUID idleActor,
                             Function<Event, UUID> requestId) {
        return pollIdle(room, allowed, idleActor, requestId, null);
    }

    Dispatch pollIdle(RoomState room, Predicate<Event> allowed, UUID idleActor,
                      Function<Event, UUID> requestId, java.util.Map<Long, UUID> visiblePlayers) {
        long now = clock.getAsLong();
        List<Invalidated> expired = expire(now);
        if (closed || room.busy() || hasExplicit()) {
            return new Dispatch(Optional.empty(), expired);
        }
        long quiet = now - lastActivity;
        if (segment != null && !segmentConsumed && quiet >= UNANSWERED_DELAY) {
            long sequence = segment.start().sequence();
            UUID player = segment.player();
            if (visiblePlayers != null) {
                var visible = visiblePlayers.entrySet().stream()
                        .filter(row -> row.getKey() >= segment.start().sequence()
                                && row.getKey() <= segment.end().sequence())
                        .max(java.util.Map.Entry.comparingByKey()).orElse(null);
                if (visible == null) {
                    player = null;
                } else {
                    sequence = visible.getKey();
                    player = visible.getValue();
                }
            }
            Event event = new Event(Source.UNANSWERED_SEGMENT, sequence);
            if (player != null && allowed.test(event)) {
                Request request = idleRequest(event, player, requestId);
                segmentConsumed = true;
                return new Dispatch(Optional.of(request), expired, observation());
            }
        }
        if (scope.call().isPresent() && quiet >= SELF_CHAT_DELAY && offeredIdleEpoch != idleEpoch) {
            Event event = new Event(Source.IDLE_EPOCH, idleEpoch);
            if (allowed.test(event)) {
                Request request = idleRequest(event, idleActor, requestId);
                offeredIdleEpoch = idleEpoch;
                return new Dispatch(Optional.of(request), expired, observation());
            }
        }
        return new Dispatch(Optional.empty(), expired);
    }

    private Request idleRequest(Event event, UUID player, Function<Event, UUID> id) {
        return new Request(id.apply(event), scope, player, event, Trigger.IDLE, Optional.empty());
    }

    public List<Invalidated> expire() {
        return expire(clock.getAsLong());
    }

    private List<Invalidated> expire(long now) {
        return remove(pending -> now - pending.acceptedAt() >= EXPIRY, Removal.EXPIRED);
    }

    public List<Invalidated> revoke(UUID requestId) {
        return remove(pending -> pending.request().id().equals(requestId), Removal.REVOKED);
    }

    public List<Invalidated> playerLeft(UUID player) {
        if (segment != null && segment.player().equals(player)) {
            segment = null;
            activity();
        }
        return remove(pending -> pending.request().player().equals(player), Removal.PLAYER_LEFT);
    }

    public List<Invalidated> close() {
        closed = true;
        segment = null;
        return remove(pending -> true, Removal.SCOPE_CLOSED);
    }

    private List<Invalidated> remove(Predicate<Pending> matches, Removal reason) {
        List<Invalidated> removed = new ArrayList<>();
        var iterator = queues.values().iterator();
        while (iterator.hasNext()) {
            ArrayDeque<Pending> queue = iterator.next();
            queue.removeIf(pending -> {
                if (!matches.test(pending)) return false;
                pending.targets().forEach(request -> removed.add(new Invalidated(request, reason)));
                pendingCount--;
                return true;
            });
            if (queue.isEmpty()) iterator.remove();
        }
        return List.copyOf(removed);
    }
}
