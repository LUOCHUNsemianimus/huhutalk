package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import org.junit.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.huhutalk.core.social.GroupDialogueScheduler.*;
import static org.junit.Assert.*;

public class GroupDialogueSchedulerTest {
    private static final UUID GROUP = new UUID(0, 1);
    private static final UUID CALL = new UUID(0, 2);
    private static final UUID ALICE = new UUID(0, 3);
    private static final UUID BOB = new UUID(0, 4);
    private static final UUID MAID = new UUID(0, 5);
    private static final Scope TEXT = new Scope(GROUP, Optional.empty());
    private static final Scope VIDEO = new Scope(GROUP, Optional.of(CALL));
    private static final RoomState FREE = new RoomState(false, false, false, false);

    private long now;

    @Test public void newerPlayerPlanDisplacesOrdinaryWorkAndExplicitRunsFirst() {
        var scheduler = new GroupDialogueScheduler(TEXT, () -> now, 0);
        var old = new Event(Source.GROUP_MESSAGE, 1);
        var context = new Event(Source.GROUP_MESSAGE, 2);
        var explicit = new Event(Source.GROUP_MESSAGE, 3);
        assertEquals(Admission.ACCEPTED, scheduler.submit(
                new Request(UUID.randomUUID(), TEXT, ALICE, old, Trigger.CONTEXT, Optional.empty()), FREE).admission());
        scheduler.supersedePlayerPlan(context);
        var latest = new Request(UUID.randomUUID(), TEXT, BOB, context, Trigger.CONTEXT, Optional.empty());
        assertEquals(Admission.ACCEPTED, scheduler.submit(latest, FREE).admission());
        var named = new Request(UUID.randomUUID(), TEXT, ALICE, explicit, Trigger.EXPLICIT, Optional.of(MAID));
        assertEquals(Admission.ACCEPTED, scheduler.submit(named, FREE).admission());
        assertEquals(named, scheduler.poll(FREE).request().orElseThrow());
        assertEquals(latest, scheduler.poll(FREE).request().orElseThrow());
        assertTrue(scheduler.poll(FREE).request().isEmpty());
    }

    @Test public void workMilestonesUseCallOnlyContextWithoutTranscriptAdmission() {
        var event = new Event(Source.VIDEO_WORK_MILESTONE, 1);
        var request = new Request(UUID.randomUUID(), VIDEO, ALICE, event, Trigger.CONTEXT, Optional.empty());
        assertEquals(event, request.event());
        assertThrows(IllegalArgumentException.class,
                () -> new Request(request.id(), TEXT, ALICE, event, Trigger.CONTEXT, Optional.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> new Request(request.id(), VIDEO, ALICE, event, Trigger.EXPLICIT, Optional.of(MAID)));
        assertFalse(GroupVideoService.validReply("  <END> ", false));
    }

    @Test public void inFlightOpeningComparesEffectiveGroupPermissionAndInterval() {
        var submitted = new GroupChatSchedulingSettings(true, 2, 2, Set.of(GROUP, CALL),
                Set.of(), Set.of(), Map.of());
        var unrelatedChanges = new GroupChatSchedulingSettings(true, 2, 2, Set.of(GROUP, CALL),
                Set.of(), Set.of(MAID), Map.of(CALL, new Scheduling(false, 3, 1)),
                null, Map.of(CALL, new TextProfile(3, 2)), 30);
        assertTrue(GroupChatScheduler.sameEnabledOpening(GROUP, submitted, unrelatedChanges));

        var closed = new GroupChatSchedulingSettings(true, 2, 2, Set.of(GROUP, CALL),
                Set.of(), Set.of(), Map.of(GROUP, new Scheduling(false, 2, 2)));
        assertFalse(GroupChatScheduler.sameEnabledOpening(GROUP, submitted, closed));

        var longerInterval = new GroupChatSchedulingSettings(true, 2, 2, Set.of(GROUP, CALL),
                Set.of(), Set.of(), Map.of(), null, Map.of(), 45);
        assertFalse(GroupChatScheduler.sameEnabledOpening(GROUP, submitted, longerInterval));
    }

    @Test public void textOpeningObservesTheCommittedWatermarkAndAttemptTime() {
        var scheduler = new GroupDialogueScheduler(TEXT, () -> now, 0);
        var free = new RoomState(false, false, false, false);
        var busy = new RoomState(false, false, false, true);
        long interval = Duration.ofSeconds(30).toNanos();
        assertFalse(scheduler.openingDue(0, interval, free));
        now = interval - 1;
        assertFalse(scheduler.openingDue(0, interval, free));
        now++;
        assertFalse(scheduler.openingDue(0, interval, busy));
        assertTrue(scheduler.openingDue(0, interval, free));
        scheduler.openingAttempted();
        assertFalse(scheduler.openingDue(0, interval, free));
        now += interval;
        assertFalse(scheduler.openingDue(1, interval, free));
        now += interval;
        assertTrue(scheduler.openingDue(1, interval, free));
        var call = new GroupDialogueScheduler(new Scope(GROUP, Optional.of(CALL)), () -> now, 0);
        assertFalse(call.openingDue(1, interval, free));
        now += interval;
        assertFalse(call.openingDue(1, interval, free));
    }

    @Test
    public void multiTargetEventRotatesAndKeepsItsOriginalDeadline() {
        var scheduler = scheduler(TEXT);
        var first = explicit(TEXT, ALICE, 1);
        var nextTarget = new Request(new UUID(7, 8), TEXT, ALICE, first.event(),
                Trigger.EXPLICIT, Optional.of(new UUID(7, 9)));
        var anotherPlayer = explicit(TEXT, BOB, 2);
        var later = explicit(TEXT, ALICE, 3);
        assertEquals(Admission.ACCEPTED, scheduler.submit(java.util.List.of(first, nextTarget), FREE).admission());
        assertEquals(Admission.ACCEPTED, scheduler.submit(anotherPlayer, FREE).admission());
        assertEquals(Admission.ACCEPTED, scheduler.submit(later, FREE).admission());
        time(89_999);
        assertEquals(Optional.of(first), scheduler.poll(FREE).request());
        assertEquals(Admission.FULL, scheduler.submit(explicit(TEXT, ALICE, 4), FREE).admission());
        assertEquals(Admission.DUPLICATE, scheduler.submit(java.util.List.of(first, nextTarget), FREE).admission());
        assertEquals(Optional.of(anotherPlayer), scheduler.poll(FREE).request());
        assertEquals(Optional.of(nextTarget), scheduler.poll(FREE).request());
        time(90_000);
        assertEquals(java.util.List.of(new Invalidated(later, Removal.EXPIRED)), scheduler.expire());
    }

    @Test
    public void explicitRequestsRotateWithoutReorderingPlayerQueues() {
        var scheduler = scheduler(TEXT);
        var first = explicit(TEXT, ALICE, 1);
        var second = explicit(TEXT, ALICE, 2);
        var third = explicit(TEXT, BOB, 3);
        assertEquals(Admission.ACCEPTED, scheduler.submit(first, FREE).admission());
        assertEquals(Admission.ACCEPTED, scheduler.submit(second, FREE).admission());
        assertEquals(Admission.ACCEPTED, scheduler.submit(third, FREE).admission());
        assertEquals(Admission.FULL, scheduler.submit(explicit(TEXT, ALICE, 4), FREE).admission());
        assertEquals(Optional.of(first), scheduler.poll(FREE).request());
        assertEquals(Admission.DUPLICATE, scheduler.submit(explicit(TEXT, ALICE, 4), FREE).admission());
        assertEquals(Optional.of(third), scheduler.poll(FREE).request());
        assertEquals(Optional.of(second), scheduler.poll(FREE).request());
    }

    @Test
    public void totalCapacityExpiryAndWatermarkSurviveRejectedEvents() {
        var scheduler = scheduler(TEXT);
        for (int i = 1; i <= 32; i++) {
            assertEquals(Admission.ACCEPTED,
                    scheduler.submit(explicit(TEXT, new UUID(1, i), i), FREE).admission());
        }
        var overflow = explicit(TEXT, BOB, 33);
        assertEquals(Admission.FULL, scheduler.submit(overflow, FREE).admission());
        time(89_999);
        assertTrue(scheduler.expire().isEmpty());
        time(90_000);
        var replay = scheduler.submit(overflow, FREE);
        assertEquals(Admission.DUPLICATE, replay.admission());
        assertEquals(32, replay.expired().size());
        for (int i = 0; i < 32; i++) {
            assertEquals(Removal.EXPIRED, replay.expired().get(i).reason());
            assertEquals(i + 1, replay.expired().get(i).request().event().sequence());
        }
        var restored = new GroupDialogueScheduler(TEXT, () -> now, scheduler.lastSequence());
        assertEquals(Admission.DUPLICATE, restored.submit(overflow, FREE).admission());
        assertEquals(Admission.ACCEPTED, restored.submit(explicit(TEXT, BOB, 34), FREE).admission());
    }

    @Test
    public void roomGatesContextAndDispatchPrioritizesExplicit() {
        var scheduler = scheduler(VIDEO);
        var context = context(1);
        var explicit = explicit(VIDEO, BOB, 2);
        assertEquals(Admission.ACCEPTED, scheduler.submit(context, FREE).admission());
        assertEquals(Admission.ACCEPTED, scheduler.submit(explicit, FREE).admission());
        assertEquals(Admission.BUSY, scheduler.submit(context(3), FREE).admission());
        assertTrue(scheduler.poll(new RoomState(false, false, false, true)).request().isEmpty());
        assertEquals(Optional.of(explicit), scheduler.poll(new RoomState(true, true, true, false)).request());
        assertTrue(scheduler.poll(new RoomState(true, false, false, false)).request().isEmpty());
        assertEquals(Optional.of(context), scheduler.poll(FREE).request());
    }

    @Test
    public void segmentIsConsumedOnceAndActivityMovesBothThresholds() {
        var scheduler = scheduler(VIDEO);
        var first = context(1);
        scheduler.submit(first, FREE);
        time(14_999);
        assertTrue(idle(scheduler, FREE).isEmpty());
        scheduler.activity();
        time(29_998);
        assertTrue(idle(scheduler, FREE).isEmpty());
        time(29_999);
        assertEquals(new Event(Source.UNANSWERED_SEGMENT, 1), idle(scheduler, FREE).orElseThrow().event());
        for (int tick = 0; tick < 16; tick++) {
            now += Duration.ofMillis(50).toNanos();
            assertTrue(idle(scheduler, FREE).isEmpty());
        }
        time(30_800);
        var later = context(2);
        assertEquals(Admission.ACCEPTED, scheduler.submit(later, FREE).admission());
        time(50_799);
        assertTrue(idle(scheduler, FREE).isEmpty());
        time(50_800);
        assertEquals(Source.IDLE_EPOCH, idle(scheduler, FREE).orElseThrow().event().source());
        assertTrue(idle(scheduler, FREE).isEmpty());
        assertFalse(scheduler.publicAnswer(first.event()));
        assertTrue(scheduler.publicAnswer(scheduler.observation().orElseThrow()));
        scheduler.submit(context(3), FREE);
        assertFalse(scheduler.publicAnswer(first.event()));
        time(65_800);
        assertEquals(new Event(Source.UNANSWERED_SEGMENT, 3), idle(scheduler, FREE).orElseThrow().event());
    }

    @Test
    public void idleEpochCanBeOfferedWithoutAnyTranscript() {
        var scheduler = scheduler(VIDEO);
        time(19_999);
        assertTrue(idle(scheduler, FREE).isEmpty());
        time(20_000);
        var dispatch = scheduler.pollIdle(FREE, event -> true, BOB, this::idleId, java.util.Map.of());
        assertEquals(Source.IDLE_EPOCH, dispatch.request().orElseThrow().event().source());
        assertTrue(dispatch.observation().isEmpty());
        assertTrue(idle(scheduler, FREE).isEmpty());
    }

    @Test
    public void idleRespectsEveryRoomGateAndPolicyWithoutConsumingCandidate() {
        var scheduler = scheduler(VIDEO);
        var explicit = explicit(VIDEO, ALICE, 1);
        scheduler.submit(explicit, FREE);
        time(15_000);
        assertTrue(idle(scheduler, FREE).isEmpty());
        assertEquals(Optional.of(explicit), scheduler.poll(FREE).request());
        assertTrue(idle(scheduler, new RoomState(true, false, false, false)).isEmpty());
        assertTrue(idle(scheduler, new RoomState(false, true, false, false)).isEmpty());
        assertTrue(idle(scheduler, new RoomState(false, false, true, false)).isEmpty());
        assertTrue(idle(scheduler, new RoomState(false, false, false, true)).isEmpty());
        assertTrue(scheduler.pollIdle(FREE, event -> false, BOB, this::idleId).request().isEmpty());
        assertEquals(Source.UNANSWERED_SEGMENT, idle(scheduler, FREE).orElseThrow().event().source());
    }

    @Test
    public void staleScopeExitAndRevocationReturnSpecificResults() {
        var scheduler = scheduler(VIDEO);
        var old = new Scope(GROUP, Optional.of(new UUID(0, 6)));
        assertEquals(Admission.STALE_SCOPE, scheduler.submit(explicit(old, ALICE, 99), FREE).admission());
        var first = explicit(VIDEO, ALICE, 1);
        var second = explicit(VIDEO, BOB, 2);
        var third = explicit(VIDEO, BOB, 3);
        scheduler.submit(first, FREE);
        scheduler.submit(second, FREE);
        scheduler.submit(third, FREE);
        assertEquals(new Invalidated(first, Removal.PLAYER_LEFT), scheduler.playerLeft(ALICE).getFirst());
        assertEquals(new Invalidated(second, Removal.REVOKED), scheduler.revoke(second.id()).getFirst());
        assertEquals(new Invalidated(third, Removal.SCOPE_CLOSED), scheduler.close().getFirst());
        assertEquals(Admission.STALE_SCOPE, scheduler.submit(explicit(VIDEO, BOB, 4), FREE).admission());
        assertTrue(scheduler.poll(FREE).request().isEmpty());
    }

    @Test
    public void mixedPlayerQueuePreservesExplicitPriorityAndRotation() {
        var scheduler = scheduler(VIDEO);
        var context = context(1);
        var first = explicit(VIDEO, ALICE, 2);
        var second = explicit(VIDEO, ALICE, 3);
        var bob = explicit(VIDEO, BOB, 4);
        scheduler.submit(context, FREE);
        scheduler.submit(first, FREE);
        var busy = new RoomState(false, false, true, false);
        assertEquals(new Invalidated(context, Removal.DISPLACED_BY_EXPLICIT),
                scheduler.submit(second, busy).expired().getFirst());
        scheduler.submit(bob, FREE);
        assertEquals(Optional.of(first), scheduler.poll(busy).request());
        assertEquals(Optional.of(bob), scheduler.poll(busy).request());
        assertEquals(Optional.of(second), scheduler.poll(busy).request());

        var remainingContext = context(5);
        scheduler.submit(remainingContext, FREE);
        var next = explicit(VIDEO, ALICE, 6);
        assertTrue(scheduler.submit(next, busy).expired().isEmpty());
        assertEquals(Optional.of(next), scheduler.poll(busy).request());
        assertEquals(Optional.of(remainingContext), scheduler.poll(FREE).request());
    }

    @Test
    public void explicitCanDisplaceContextAtGlobalCapacity() {
        var scheduler = scheduler(VIDEO);
        var context = context(1);
        scheduler.submit(context, FREE);
        for (int i = 2; i <= 32; i++) scheduler.submit(explicit(VIDEO, new UUID(1, i), i), FREE);
        var result = scheduler.submit(explicit(VIDEO, BOB, 33), FREE);
        assertEquals(Admission.ACCEPTED, result.admission());
        assertEquals(java.util.List.of(new Invalidated(context, Removal.DISPLACED_BY_EXPLICIT)), result.expired());
        assertEquals(Admission.FULL, scheduler.submit(explicit(VIDEO, BOB, 34), FREE).admission());
    }

    @Test
    public void ordinaryTextOffersOnceAndLateAnswerCannotClearNewTail() {
        var scheduler = scheduler(TEXT);
        var start = new Event(Source.GROUP_MESSAGE, 1);
        var end = new Event(Source.GROUP_MESSAGE, 2);
        assertEquals(Admission.ACCEPTED, scheduler.observe(TEXT, ALICE, start));
        assertTrue(scheduler.poll(FREE).request().isEmpty());
        time(14_999);
        assertTrue(idle(scheduler, FREE).isEmpty());
        time(15_000);
        var judged = scheduler.pollIdle(FREE, event -> true, BOB, this::idleId);
        assertEquals(new Event(Source.UNANSWERED_SEGMENT, 1), judged.request().orElseThrow().event());
        assertEquals(new Observation(TEXT, start, start), judged.observation().orElseThrow());
        scheduler.observe(TEXT, BOB, end);
        assertFalse(scheduler.publicAnswer(judged.observation().orElseThrow()));
        assertEquals(new Observation(TEXT, start, end), scheduler.observation().orElseThrow());
        time(40_000);
        assertTrue(idle(scheduler, FREE).isEmpty());
        assertTrue(scheduler.publicAnswer(scheduler.observation().orElseThrow()));
        time(60_000);
        assertTrue(idle(scheduler, FREE).isEmpty());
    }

    @Test
    public void resolvedObservationSkipsUnansweredClaimAndAllowsNextQuestion() {
        var scheduler = scheduler(TEXT);
        var statement = new Event(Source.GROUP_MESSAGE, 1);
        scheduler.observe(TEXT, ALICE, statement);
        var observed = scheduler.observation().orElseThrow();
        scheduler.publicAnswerThrough(observed, statement.sequence(), java.util.Map.of(1L, ALICE));

        time(15_000);
        assertTrue(idle(scheduler, FREE).isEmpty());
        scheduler.observe(TEXT, BOB, new Event(Source.GROUP_MESSAGE, 2));
        time(29_999);
        assertTrue(idle(scheduler, FREE).isEmpty());
        time(30_000);
        var request = idle(scheduler, FREE).orElseThrow();
        assertEquals(new Event(Source.UNANSWERED_SEGMENT, 2), request.event());
        assertEquals(BOB, request.player());
    }

    @Test
    public void ordinaryObservationOutlivesPendingWorkAndCanUseRemainingParticipant() {
        var scheduler = scheduler(TEXT);
        var first = new Event(Source.GROUP_MESSAGE, 1);
        var second = new Event(Source.GROUP_MESSAGE, 2);
        scheduler.observe(TEXT, ALICE, first);
        time(100_000);
        scheduler.observe(TEXT, BOB, second);
        time(115_000);
        var judged = scheduler.pollIdle(FREE, event -> true, BOB, this::idleId, java.util.Map.of(2L, BOB));
        assertEquals(BOB, judged.request().orElseThrow().player());
        assertEquals(first, judged.observation().orElseThrow().start());
        var tail = new Event(Source.GROUP_MESSAGE, 3);
        time(210_000);
        scheduler.observe(TEXT, BOB, tail);
        time(230_000);
        assertTrue(scheduler.pollIdle(FREE, event -> true, BOB, this::idleId,
                java.util.Map.of(3L, BOB)).request().isEmpty());
        scheduler.publicAnswerThrough(judged.observation().orElseThrow(), 2, java.util.Map.of(3L, BOB));
        assertEquals(tail, scheduler.observation().orElseThrow().start());
        time(245_000);
        assertTrue(scheduler.pollIdle(FREE, event -> true, BOB, this::idleId,
                java.util.Map.of(3L, BOB)).request().isPresent());
    }

    private GroupDialogueScheduler scheduler(Scope scope) {
        return new GroupDialogueScheduler(scope, () -> now, 0);
    }

    private void time(long millis) {
        now = Duration.ofMillis(millis).toNanos();
    }

    private Request explicit(Scope scope, UUID player, long sequence) {
        Source source = scope.call().isPresent() ? Source.VIDEO_TRANSCRIPT : Source.GROUP_MESSAGE;
        return new Request(new UUID(2, sequence), scope, player, new Event(source, sequence),
                Trigger.EXPLICIT, Optional.of(MAID));
    }

    private Request context(long sequence) {
        return new Request(new UUID(2, sequence), VIDEO, ALICE, new Event(Source.VIDEO_TRANSCRIPT, sequence),
                Trigger.CONTEXT, Optional.empty());
    }

    private Optional<Request> idle(GroupDialogueScheduler scheduler, RoomState room) {
        return scheduler.pollIdle(room, event -> true, BOB, this::idleId).request();
    }

    private UUID idleId(Event event) {
        return new UUID(event.source().ordinal(), event.sequence());
    }
}
