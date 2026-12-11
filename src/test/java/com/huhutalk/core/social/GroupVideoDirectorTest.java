package com.huhutalk.core.social;

import org.junit.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class GroupVideoDirectorTest {
    @Test
    public void namedActorCanReturnAsPartOfOneShortPlanWithoutSharingPaymentRequestIds() {
        var run = new GroupVideoDirector(request(GroupDialogueScheduler.Trigger.CONTEXT,
                GroupDialogueScheduler.Source.VIDEO_TRANSCRIPT), 5, 0);
        var actor = UUID.randomUUID();
        var spoken = new GroupChatDirector.Action("continue", actor, 1, "respond", "text");
        var end = new GroupChatDirector.Action("end", null, 0, "", "text");
        assertTrue(run.install(List.of(spoken, spoken, end)));
        assertEquals(List.of(spoken, spoken, end), List.copyOf(run.actions));
        var first = run.nextRequest();
        var second = run.nextRequest();
        assertNotEquals(first.id(), second.id());
        assertEquals(first.scope(), second.scope());
        assertEquals(first.event(), second.event());
        assertFalse(run.expired(TimeUnit.SECONDS.toNanos(150)));
        assertTrue(run.expired(TimeUnit.MINUTES.toNanos(4)));
    }

    @Test
    public void onlyAutonomousTopicsOrAlreadyAnsweredPlayerTopicsMayEndImmediately() {
        var end = List.of(new GroupChatDirector.Action("end", null, 0, "", "text"));
        var player = new GroupVideoDirector(request(GroupDialogueScheduler.Trigger.CONTEXT,
                GroupDialogueScheduler.Source.VIDEO_TRANSCRIPT), 0, 0);
        var idle = new GroupVideoDirector(request(GroupDialogueScheduler.Trigger.IDLE,
                GroupDialogueScheduler.Source.IDLE_EPOCH), 0, 0);
        assertFalse(player.install(end));
        assertTrue(idle.install(end));
        player.turns++;
        assertTrue(player.install(end));
    }

    @Test
    public void invitationIsOnlySpokenActionRegardlessOfEarlierSpeakers() {
        var run = new GroupVideoDirector(request(GroupDialogueScheduler.Trigger.CONTEXT,
                GroupDialogueScheduler.Source.VIDEO_TRANSCRIPT), 0, 0);
        var actor = UUID.randomUUID();
        var other = new GroupChatDirector.Action("continue", UUID.randomUUID(), 15, "suggest a picnic spot", "text");
        var question = new GroupChatDirector.Action("continue", actor, 15, "ask when the player is free", "text");
        var wait = new GroupChatDirector.Action("invite_wait", actor, 0, "wait for the date", "text");
        assertTrue(run.install(List.of(other, question, wait)));
        assertEquals(List.of(wait), List.copyOf(run.actions));
        var otherSpeaker = new GroupChatDirector.Action("invite_wait", other.actorId(), 15, wait.purpose(), "text");
        assertTrue(run.install(List.of(other, question, otherSpeaker)));
        assertEquals(List.of(otherSpeaker), List.copyOf(run.actions));
        assertTrue(run.install(List.of(other, question)));
        assertEquals(List.of(other, question), List.copyOf(run.actions));
    }

    @Test
    public void keepsAudioTagsAndRemovesVisualCuesFromBothAudioAndCaption() {
        var voiced = GroupVideoDirector.Speech.parse("（点头）[giggles]我在这儿呢。（挥手）");
        assertNotNull(voiced);
        assertEquals("[giggles]我在这儿呢。", voiced.audioText());
        assertEquals("我在这儿呢。", voiced.subtitle());
        assertNull(GroupVideoDirector.Speech.parse("（挥手）"));
        assertNull(GroupVideoDirector.Speech.parse("<END>"));
        assertNotNull(GroupVideoDirector.Speech.parse("[giggles]"));
        var direction = GroupVideoDirector.Speech.parse("[curious]（歪头）（抬头擦了把汗）主人，等我一下。");
        assertEquals("[curious]主人，等我一下。", direction.audioText());
        assertEquals("主人，等我一下。", direction.subtitle());
        assertEquals("第一句。 第二句。", GroupVideoDirector.Speech.parse("第一句。\n第二句。").subtitle());
        var localized = GroupVideoDirector.Speech.parse("［ 好奇 ］主人，[轻笑]你哪天有空呀？");
        assertEquals("[curious]主人，[giggles]你哪天有空呀？", localized.audioText());
        assertEquals("主人，你哪天有空呀？", localized.subtitle());
        assertEquals("♪", GroupVideoDirector.Speech.parse("[ GIGGLES ]").subtitle());
        assertEquals("我在找[奖励清单]。", GroupVideoDirector.Speech.parse("[假装很凶]我在找[奖励清单]。").audioText());
        assertNull(GroupVideoDirector.Speech.parse("[whispers]"));
    }

    @Test
    public void videoResolvesFutureReferencesWithoutRelaxingTextPlansOrActorIdentity() {
        var actor = UUID.randomUUID();
        var known = java.util.Set.of(4L);
        String plan = """
                {"actions":[{"action":"continue","actorId":"%s","replyTo":5,"purpose":"react","messageType":"text"}]}
                """.formatted(actor).strip();
        assertNull(GroupChatDirector.decode(plan, java.util.Set.of(actor), known));
        assertEquals(0L, GroupChatDirector.decodeVideo(plan, java.util.Set.of(actor), known, false).getFirst().replyTo());
        assertNull(GroupChatDirector.decodeVideo(plan, java.util.Set.of(UUID.randomUUID()), known, false));
        assertNull(GroupChatDirector.decodeVideo(plan.replace("replyTo\":5", "replyTo\":2"),
                java.util.Set.of(actor), known, false));
    }

    private static GroupDialogueScheduler.Request request(GroupDialogueScheduler.Trigger trigger,
                                                          GroupDialogueScheduler.Source source) {
        return new GroupDialogueScheduler.Request(UUID.randomUUID(),
                new GroupDialogueScheduler.Scope(UUID.randomUUID(), Optional.of(UUID.randomUUID())),
                UUID.randomUUID(), new GroupDialogueScheduler.Event(source, 1), trigger, Optional.empty());
    }
}
