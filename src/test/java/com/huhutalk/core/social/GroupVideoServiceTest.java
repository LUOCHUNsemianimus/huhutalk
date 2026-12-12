package com.huhutalk.core.social;

import org.junit.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupVideoServiceTest {
    @Test
    public void ordinaryJudgmentUsesOneVisibleQuoteAndEligibleSpeaker() {
        var player = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var group = UUID.randomUUID();
        var request = new GroupDialogueScheduler.Request(UUID.randomUUID(),
                new GroupDialogueScheduler.Scope(group, java.util.Optional.of(UUID.randomUUID())),
                player, new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.VIDEO_TRANSCRIPT, 4),
                GroupDialogueScheduler.Trigger.CONTEXT, java.util.Optional.empty());
        var run = new GroupVideoDirector(request, 0, 0);
        var actors = Map.of(maid, new GroupChatWorldSnapshot.ActorObservation(
                GroupChatWorldSnapshot.Readiness.UNKNOWN, null, GroupChatWorldSnapshot.Behavior.UNKNOWN,
                null, null, null, null));
        var lines = Map.of(4L, new GroupVideoService.VisibleTranscript(player, "hello", 0, true, Set.of()));
        var settings = new GroupChatSchedulingSettings.OrdinaryScope(1,
                com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode.SELECTED, java.util.List.of(maid));
        var input = new GroupVideoService.DirectorInput(Map.of(), lines, actors, settings,
                Map.of(maid, new GroupVideoService.Role(player, "Maid", "", "")));
        var smart = new GroupVideoService.DirectorInput(Map.of(), lines, actors);
        String silent = "{\"kind\":\"silent\",\"candidate\":null,\"quote\":null}";
        String selected = "{\"kind\":\"interject\",\"candidate\":0,\"quote\":4}";
        assertTrue(run.validPlan(silent, input));
        assertFalse(run.installJudgment(silent, input));
        assertFalse(run.validPlan(selected, smart));
        assertFalse(run.validPlan(selected.replace(":0", ":1"), input));
        assertFalse(run.validPlan(selected.replace(":4", ":5"), input));
        assertTrue(run.installJudgment(selected, input));
        assertEquals(maid, run.nextAction(0).actorId());
        assertEquals(4L, run.nextAction(0).replyTo());
        run.completed("spoken", 0);
        assertNull(run.nextAction(0));
    }

    @Test
    public void directedTranscriptCanBeQuotedButStaysOutOfDirectorContext() {
        var window = new GroupVideoService.TranscriptWindow();
        var player = UUID.randomUUID();
        var join = UUID.randomUUID();
        long directed = window.append(
                new GroupVideoService.VisibleTranscript(player, "direct request", 0, true, Set.of(join)), true);
        long context = window.append(
                new GroupVideoService.VisibleTranscript(player, "context", directed, true, Set.of(join)));

        assertTrue(window.allowsQuote(directed, join));
        assertFalse(window.allowsQuote(directed, UUID.randomUUID()));
        var lines = window.directorLines(Map.of(player, join));
        assertEquals(Set.of(context), lines.keySet());
        assertEquals(0, lines.get(context).quote());
    }

    @Test
    public void restrictedInputAndPrivateCaptionStayOutOfReusableTranscript() {
        var window = new GroupVideoService.TranscriptWindow();
        var player = UUID.randomUUID();
        var join = UUID.randomUUID();
        var otherPlayer = UUID.randomUUID();
        var otherJoin = UUID.randomUUID();
        var audience = Set.of(join, otherJoin);
        var joined = Map.of(player, join, otherPlayer, otherJoin);
        long request = window.append(new GroupVideoService.VisibleTranscript(
                player, "share private: example", 0, true, audience));
        assertTrue(window.allowsQuote(request, otherJoin));
        window.restrict(request);
        long caption = window.privateCaptionSequence();
        window.confirmSpoken(caption);
        long ordinary = window.append(new GroupVideoService.VisibleTranscript(
                player, "ordinary call speech", request, true, audience));

        assertFalse(window.allowsQuote(request, join));
        assertFalse(window.allowsQuote(caption, join));
        assertEquals(Set.of(ordinary), window.directorLines(joined).keySet());
        assertEquals(0, window.directorLines(joined).get(ordinary).quote());
        assertTrue(window.directorLines(Map.of(player, join, otherPlayer, UUID.randomUUID())).isEmpty());
    }

    @Test
    public void newestTranscriptReplacesWaitingWorkAndCutoffInvalidatesOldSpeech() {
        var floor = new GroupVideoSpeechFloor<String, Void>(() -> 0);
        var actor = UUID.randomUUID();
        var old = floor.start(null, actor, 100);
        assertTrue(floor.advance(old, GroupVideoSpeechFloor.Phase.PREPARING,
                GroupVideoSpeechFloor.Phase.MODEL, 100));
        long generation = floor.generation();

        assertSame(old, floor.cancelSpeech());
        floor.offer("superseded transcript");
        floor.offer("current transcript");

        assertEquals(generation + 1, floor.generation());
        assertFalse(floor.advance(old, GroupVideoSpeechFloor.Phase.MODEL,
                GroupVideoSpeechFloor.Phase.TTS, 100));
        assertEquals("current transcript", floor.takeWaiting());
        assertNull(floor.takeWaiting());
    }
}
