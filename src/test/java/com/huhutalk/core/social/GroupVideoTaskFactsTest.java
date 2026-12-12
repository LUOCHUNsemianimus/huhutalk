package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupVideoTaskFactsTest {
    private final UUID owner = UUID.randomUUID();
    private final Member speaker = new Member(Actor.maid(UUID.randomUUID()), "Maid", owner);
    private final Member player = new Member(Actor.player(owner), "Owner", null);
    private final Member guest = new Member(Actor.player(UUID.randomUUID()), "Guest", null);

    @Test
    public void privateSamplesRequireEveryMemberToShareTheOwner() {
        assertTrue(GroupLifeContext.ownerOnly(speaker, Set.of(player, speaker)));
        assertFalse(GroupLifeContext.ownerOnly(speaker, Set.of(player, speaker, guest)));
    }

    @Test
    public void liveWorkProjectionExpiresWhenMembershipOrObservationChanges() {
        var captured = context(Set.of(player, speaker), "farm", 10, 20);
        var input = JsonParser.parseString(captured.appendTo("{\"request\":\"How is work?\"}"))
                .getAsJsonObject();
        assertEquals("How is work?", input.get("request").getAsString());
        assertEquals("farm", input.getAsJsonObject("recentWork").get("topic").getAsString());
        assertFalse(input.has("taskFacts"));
        assertTrue(captured.stillValid(context(Set.of(player, speaker), "farm", 10, 21)));
        assertFalse(captured.stillValid(context(Set.of(speaker), "farm", 10, 21)));
        assertFalse(captured.stillValid(context(Set.of(player, speaker), "mine", 10, 21)));
        assertFalse(captured.stillValid(context(Set.of(player, speaker), "farm", 10, 19)));
    }

    @Test
    public void assignedFactsRequireAnInitialExplicitDirectedUnquotedTranscript() {
        var scope = new GroupDialogueScheduler.Scope(UUID.randomUUID(), Optional.of(UUID.randomUUID()));
        var event = new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.VIDEO_TRANSCRIPT, 1);
        var target = Optional.of(speaker.actor().id());
        var request = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, owner, event,
                GroupDialogueScheduler.Trigger.EXPLICIT, target);
        assertTrue(GroupVideoService.allowsAssignedFacts(request, true, true, true, false));
        assertFalse(GroupVideoService.allowsAssignedFacts(request, false, true, true, false));
        assertFalse(GroupVideoService.allowsAssignedFacts(request, true, false, true, false));
        assertFalse(GroupVideoService.allowsAssignedFacts(request, true, true, false, false));
        assertFalse(GroupVideoService.allowsAssignedFacts(request, true, true, true, true));

        var contextual = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, owner, event,
                GroupDialogueScheduler.Trigger.CONTEXT, Optional.empty());
        assertFalse(GroupVideoService.allowsAssignedFacts(contextual, true, true, true, false));
    }

    @Test
    public void milestonePaymentIdsStayStableAcrossCallsAndSeparateReportFromReply() {
        var receipt = UUID.randomUUID();
        var delivery = new GroupTeamDelegation.TaskMilestone(receipt, "working",
                Map.of("minecraft:stone", 2), Map.of("minecraft:stone", 1));
        var report = new GroupVideoMaidSpeech.Report(UUID.randomUUID(), speaker, receipt, delivery, null);
        var rebuilt = new GroupVideoMaidSpeech.Report(report.order(), speaker, receipt, delivery, null);
        assertEquals(GroupVideoService.milestoneRequestId(report, false, Map.of()),
                GroupVideoService.milestoneRequestId(rebuilt, false, Map.of()));
        assertNotEquals(GroupVideoService.milestoneRequestId(report, false, Map.of()),
                GroupVideoService.milestoneRequestId(report, true, Map.of()));
    }

    @Test
    public void completedReportReceiptPreventsReplayAndUnsentReleaseCanRetry() {
        var receipt = UUID.randomUUID();
        var report = new GroupVideoMaidSpeech.Report(UUID.randomUUID(), speaker, receipt,
                new GroupTeamDelegation.TaskMilestone(receipt, "working", Map.of(), Map.of()), null);
        var id = GroupVideoService.milestoneRequestId(report, false, Map.of());
        var completed = milestoneEntry(id, GroupPaymentService.Status.SUCCEEDED, 2L);
        assertNull(GroupVideoService.milestoneRequestId(report, false, Map.of(id, completed)));
        var released = milestoneEntry(id, GroupPaymentService.Status.RELEASED, null);
        var retry = GroupVideoService.milestoneRequestId(report, false, Map.of(id, released));
        assertNotNull(retry);
        assertNotEquals(id, retry);
        assertEquals(retry, GroupVideoService.milestoneRequestId(report, false, Map.of(id, released)));
        assertNull(GroupVideoService.milestoneRequestId(report, false,
                Map.of(id, released, retry, milestoneEntry(retry, GroupPaymentService.Status.SUCCEEDED, 2L))));
    }

    private GroupPaymentService.Entry milestoneEntry(UUID id, GroupPaymentService.Status status, Long submittedAt) {
        return new GroupPaymentService.Entry(id, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                GroupDialogueScheduler.Trigger.CONTEXT, owner,
                new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.VIDEO_WORK_MILESTONE, 1),
                speaker.actor().id(), GroupPaymentService.PayerType.SPONSOR, owner, 1, 1, 1, "fake",
                GroupPaymentService.Stage.REPLY, "2026-12-12", 10, 1, status, null, 1L, submittedAt, 3L, null);
    }

    private GroupLifeContext context(Set<Member> audience, String task, long first, long last) {
        return new GroupLifeContext(speaker, null, audience, Optional.empty(),
                new GroupLifeContext.Work(task, first, last, "sampled_task_mode"));
    }
}
